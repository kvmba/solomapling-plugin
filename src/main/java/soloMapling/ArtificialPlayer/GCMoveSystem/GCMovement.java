package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.constants.game.CharacterStance;
import org.gms.extension.event.MonsterAttackEvent;
import org.gms.net.packet.Packet;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Rope;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotDashBurst;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMountSystem.BotMount;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/*
 * Public façade for GCMoveSystem — the GreenCat dynamic (calculation-based) movement engine.
 * This is the only public class in the package; everything below it (physics, nav,
 * graph baking, packet emission) is package-private plumbing.
 *
 * Two capabilities, both fire-and-forget and non-blocking:
 * 
 *   .move(Character, int, int) — walk/jump/climb to a point on the current map.
 *   .follow(Character, Character) — dynamically tail a character.
 * 
 * Both drive a raw org.gms.client.Character, so any BotSM subtype calls them via
 * getChr(), exactly like the recorded-path MovementCommands. The two engines
 * coexist via the shared MovementCommands movement lock (acquired on enable, released on
 * disable).
 */
// Ported from GreenCatMS. Credit: NutNNut.
public final class GCMovement {
    private GCMovement() {
    }

    private static final Map<Integer, BotMovementState> STATES = new ConcurrentHashMap<>();
    private static final Map<Integer, Runnable> ARRIVAL_CALLBACKS = new ConcurrentHashMap<>();
    private static final Map<Integer, Runnable> FAILURE_CALLBACKS = new ConcurrentHashMap<>();

    // ── Lifecycle ───────────────────────────────────────────────────────────

    /* Put a bot under dynamic control: build its profile, warm the map graph, start the tick. */
    public static boolean enable(Character bot) {
        return enable(bot, false);
    }

    /** Picks up the airborne spawn frame already sent by {@link #placeOnMap}. */
    public static boolean enableOnArrival(Character bot) {
        return enable(bot, true);
    }

    private static boolean enable(Character bot, boolean arriving) {
        if (bot == null || bot.isAwayFromWorld()) {
            return false;
        }
        ObserverTracker.ensureStarted(); // LOD observability poll (idempotent)
        for (;;) {
            BotMovementState resumed = STATES.get(bot.getId());
            if (resumed != null) {
                resumed.lock.lock();
                try {
                    if (STATES.get(bot.getId()) != resumed) continue;
                    if (resumed.bot != bot || bot.isAwayFromWorld()) return false;
                    resumed.disableAfterLanding = false;
                    return true;
                } finally {
                    resumed.lock.unlock();
                }
            }
            BotMovementState st = new BotMovementState(bot, null);
            // Acquire BEFORE touching the avatar or starting a driver. The state itself is the
            // session's lease token; a stale teardown cannot release a newer session's lock.
            if (!MovementCommands.tryAcquireMovementLock(bot, st)) return false;
            st.lock.lock();
            boolean started = false;
            try {
                if (STATES.putIfAbsent(bot.getId(), st) != null) continue;
                // Despawn can now find and lock this session, including while it is starting.
                if (bot.isAwayFromWorld()) return false;
                st.movementProfile = BotMovementProfile.fromCharacter(bot);
                if (arriving) {
                    GCMovementDriver.onMapChange(st, bot);
                } else if (bot.getMap() != null) {
                    st.lastMap = bot.getMap();
                    Point cur = bot.getPosition();
                    Point ground = BotPhysicsEngine.findGroundPoint(bot.getMap(), new Point(cur.x, cur.y - 1));
                    BotPhysicsEngine.teleportTo(st, bot, settledPoint(cur, ground));
                    BotMovementManager.resetEntryStateAfterTeleport(st);
                    BotNavigationGraphProvider.warmGraphAsync(bot.getMap(), st.movementProfile);
                }
                GCMovementDriver.start(st);
                started = true;
                return true;
            } finally {
                try {
                    if (!started) {
                        if (STATES.get(bot.getId()) == st) releaseState(st, bot);
                        else MovementCommands.releaseMovementLock(bot, st);
                    }
                } finally {
                    st.lock.unlock();
                }
            }
        }
    }

    /* Remove a bot from dynamic control and release the shared movement lock. */
    public static void disable(Character bot) {
        disable(bot, false);
    }

    /** Release temporary control only if no newer movement order has taken it over. */
    public static void disableIfIdle(Character bot) {
        disable(bot, true);
    }

    private static void disable(Character bot, boolean onlyIfIdle) {
        BotMovementState st = stateOf(bot);
        if (st != null) {
            st.lock.lock();
            try {
                if (STATES.get(bot.getId()) != st) return;
                if (onlyIfIdle && (st.moveTarget != null || st.following || st.grinding || st.resting
                        || isFollowing(bot) || isTraveling(bot) || isFidgeting(bot))) return;
                GCFollow.cancel(bot);
                GCTravel.cancel(bot);
                GCFidget.cancel(bot);
                if (bot.isAwayFromWorld() || bot.getMap() == null) {
                    releaseState(st, bot);
                    return;
                }
                // Keep the live state AND lease through a natural landing. Removing/reinserting
                // here allowed enable() to publish a second driver in the handover gap.
                if (st.inAir || st.portalDropAtMs > 0L || st.lastMap != bot.getMap()) {
                    st.disableAfterLanding = true;
                    clearMoveIntent(bot);
                    st.following = false;
                    return;
                }
                // A rope hang is a legitimate resting pose; never settle it onto invented ground.
                if (!st.climbing) {
                    settleGroundedOnDisable(st, bot);
                }
                finishDisable(st, bot);
            } finally {
                st.lock.unlock();
            }
        }
    }

    /* Shared tail of .disable(): stop the driver and release the lock the old engine needs. */
    private static void finishDisable(BotMovementState st, Character bot) {
        // 会话终点 = 下一 tick 不会再来。若 burst 仍在窗口期,这里补跑本该由下一 tick 执行的
        // 停止边沿:BotDashBurst 先释放 burst,随后的光环 tick 才会走取消分支广播
        // cancelForeignBuff。缺了这两行,move->disable 型 bot(到达回调内即 disable 交还会话:
        // GachaBot / SocialBot / FollowerBot 等)停下后疾驰光环滞留,直到下次 enable 的首个
        // tick、换图或 despawn 才消失 —— 停止移动未取消疾驰的报告。
        // finishDeferredDisable(空中延迟交接)也收敛到这里;对无疾驰 bot 是一次缓存查询即早退。
        BotDashBurst.tickMovement(bot, bot.getPosition().x, MovementClock.nowMs(), true);
        soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState.tickMovement(bot);
        releaseState(st, bot);
    }

    private static void releaseState(BotMovementState st, Character bot) {
        GCMovementDriver.stop(st);
        ARRIVAL_CALLBACKS.remove(bot.getId());
        FAILURE_CALLBACKS.remove(bot.getId());
        STATES.remove(bot.getId(), st);
        MovementCommands.releaseMovementLock(bot, st, st.attackMovementLockUntilMs);
    }

    /*
     * Driver hook: a disable() deferred by an airborne bot has now landed. Settle the stance and
     * finish the handover, so the bot is left standing on the floor exactly as a real player would
     * be after the drop - no forced snap, no mid-air freeze.
     */
    static void finishDeferredDisable(BotMovementState st) {
        Character bot = st.bot;
        st.lock.lock();
        try {
            if (STATES.get(bot.getId()) != st || !st.disableAfterLanding || st.inAir) return;
            // A fall can end by grabbing a rope instead of touching down.
            if (!st.climbing) settleGroundedOnDisable(st, bot);
            finishDisable(st, bot);
        } finally {
            st.lock.unlock();
        }
    }

    /* Idle stance + one last frame for a bot that is standing when its session ends. */
    private static void settleGroundedOnDisable(BotMovementState st, Character bot) {
        // The settle is the LAST thing this bot's movement session does, so it must leave the bot on
        // real ground, not merely in a standing pose. A session can end while the bot is still above its
        // floor: the arrival float starts at the raised spawn y and arms the drop with inAir still
        // false, and the off-map recovery teleports to the VR-top fallback when nothing is below. Settling
        // there left the bot in mid-air with the driver stopped and its state removed - nothing left to
        // drop it: the "bot frozen in the air" report. Re-resolve the floor under it exactly as enable()
        // does on entry (the shared settledPoint rule), so the two can never drift.
        MapleMap map = bot.getMap();
        if (map != null) {
            Point position = bot.getPosition();
            Point ground = BotPhysicsEngine.findGroundPoint(map, new Point(position.x, position.y - 1));
            Point settled = settledPoint(position, ground);
            if (!settled.equals(position)) {
                BotPhysicsEngine.teleportTo(st, bot, settled);
            }
        }
        BotPhysicsEngine.idleOnGround(st, bot);
        BotMovementManager.broadcastMovement(st);
    }

    /**
     * Where a session-final settle should leave the bot: the ground under it when there is any, else
     * where it already is. Pure so the rule is unit-testable without a map (a real {@code MapleMap}
     * cannot be constructed in a test - see GroundSwayTest), and so the "never invent a position" half
     * of it is pinned: a null ground (nothing below) keeps the current point.
     */
    static Point settledPoint(Point position, Point ground) {
        return ground != null ? ground : position;
    }

    public static boolean isEnabled(Character bot) {
        return stateOf(bot) != null;
    }

    /* Package-private snapshot of the enabled dynamic states (for LodMetrics reporting). */
    static java.util.Collection<BotMovementState> enabledStates() {
        return new java.util.ArrayList<>(STATES.values());
    }

    // ── Commands ────────────────────────────────────────────────────────────

    /* Walk/jump/climb to (x,y) on the bot's current map, then idle. */
    public static void move(Character bot, int x, int y) {
        move(bot, x, y, null);
    }

    /* As .move(Character, int, int) with an arrival callback. */
    public static void move(Character bot, int x, int y, Runnable onArrival) {
        move(bot, x, y, onArrival, null);
    }

    public static void move(Character bot, int x, int y, Runnable onArrival, Runnable onFailure) {
        if (!enable(bot)) return;
        BotMovementState st = stateOf(bot);
        if (st == null) {
            return;
        }
        st.lock.lock();
        try {
            if (st.tickStopped) return;
            GCFollow.cancel(bot);
            GCTravel.cancel(bot);
            setMoveTarget(st, x, y, onArrival);
            if (onFailure != null) FAILURE_CALLBACKS.put(bot.getId(), onFailure);
        } finally {
            st.lock.unlock();
        }
    }

    static BotMovementState stateOf(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        return st != null && st.bot == bot ? st : null;
    }

    /** The controller thread only queues the action. Movement ticks own hit detection and HP. */
    public static void onMonsterAttack(MonsterAttackEvent attack) {
        BotContactDamage.PendingAttack pending = null;
        for (Character bot : attack.map().getAllPlayers()) {
            BotMovementState st = stateOf(bot);
            if (st == null || st.tickStopped || st.resting || bot.getChair() > 0 || bot.getHp() <= 0) continue;
            if (pending == null) pending = new BotContactDamage.PendingAttack(attack, MovementClock.nowMs());
            st.pendingMobAttacks.add(pending);
        }
    }

    /** Pull a background movement deadline forward without starting a second tick chain. */
    public static void wake(Character bot) {
        BotMovementState st = stateOf(bot);
        if (st != null) GCMovementDriver.wake(st);
    }

    // A travel poll is already the active command producer; do not cancel it on each hop.
    static void moveForTravel(Character bot, int x, int y) {
        moveForTravel(bot, x, y, false);
    }

    static void climbForTravel(Character bot, Point rung) {
        moveForTravel(bot, rung.x, rung.y, true);
    }

    private static void moveForTravel(Character bot, int x, int y, boolean onRope) {
        BotMovementState st = stateOf(bot);
        if (st == null) return;
        st.lock.lock();
        try {
            if (!st.tickStopped) setMoveTarget(st, x, y, null, false, false, onRope);
        } finally {
            st.lock.unlock();
        }
    }

    private static final String WANDER_SOURCE = "wander";

    /** Deck strolls belong to the current voyage; unlike a new command they must not cancel it. */
    public static void wanderTo(Character bot, int x, int y) {
        wanderTo(bot, x, y, () -> true);
    }

    public static void wanderTo(Character bot, int x, int y, BooleanSupplier stillWandering) {
        wanderTo(bot, x, y, stillWandering, null);
    }

    public static void wanderTo(Character bot, int x, int y, BooleanSupplier stillWandering, Runnable onFailure) {
        BotMovementState st = stateOf(bot);
        if (st == null) return;
        st.lock.lock();
        try {
            // Recheck under the same lock that stops movement or starts the next trip.
            if (st.tickStopped || !stillWandering.getAsBoolean()) return;
            if (GCTravel.isWaitingForTransit(bot)) moveForTravel(bot, x, y);
            else move(bot, x, y, null, onFailure);
            st.moveTargetSource = WANDER_SOURCE;
        } finally {
            st.lock.unlock();
        }
    }

    /** Reconcile a chase against the live driver goal atomically with arrival/abandonment. */
    public static void moveIfTargetChanged(Character bot, int x, int y, int epsilonPx) {
        moveIfTargetChanged(bot, x, y, epsilonPx, null);
    }

    public static void moveIfTargetChanged(Character bot, int x, int y, int epsilonPx, Runnable onArrival) {
        if (!enable(bot)) return;
        BotMovementState st = stateOf(bot);
        if (st == null) {
            return;
        }
        st.lock.lock();
        try {
            if (st.tickStopped) return;
            GCFollow.cancel(bot);
            GCTravel.cancel(bot);
            Point current = st.moveTarget;
            if (current == null || st.moveTargetMap != bot.getMap() || WANDER_SOURCE.equals(st.moveTargetSource)
                    || Math.abs(current.x - x) >= epsilonPx || Math.abs(current.y - y) >= epsilonPx) {
                setMoveTarget(st, x, y, onArrival);
            }
        } finally {
            st.lock.unlock();
        }
    }

    /**
     * Reconcile a goal that TRACKS something alive (a mob's floor point).
     *
     * <p>Differs from {@link #moveIfTargetChanged} in what a sliding goal means. A walking mob moves
     * its floor point every combat beat, and the generic path treats every such move as a fresh order,
     * which restarts the no-progress clock - re-arming the very watchdog that exists to give a wedged
     * chase up. A tracked order keeps that clock running instead; only a leap beyond {@code leashPx}
     * (the mob teleported, a knockback put the bot on another floor, the chase switched target) counts
     * as a new order.
     *
     * @return the goal the driver now holds for this order, so the caller can retract exactly that one.
     */
    public static Point moveTracking(Character bot, int x, int y, int leashPx) {
        if (!enable(bot)) return null;
        BotMovementState st = stateOf(bot);
        if (st == null) {
            return null;
        }
        st.lock.lock();
        try {
            if (st.tickStopped) return null;
            GCFollow.cancel(bot);
            GCTravel.cancel(bot);
            Point current = st.moveTarget;
            // The chase dead-band is deliberately ONE pixel, not the generic RETARGET_EPS: a tracked
            // goal lags by whatever band it is given. At 16px the goal sat up to 16px behind a walking
            // mob, the bot walked to that stale pixel, the 8px arrival stood it down, and it waited
            // there until the mob had drifted clear again - a slower version of the same step-stop
            // cycle. Only an unchanged pixel is skipped, which keeps this cheap in the common case.
            boolean sameOrder = st.moveTargetTracking && current != null
                    && st.moveTargetMap == bot.getMap()
                    && Math.abs(current.x - x) <= leashPx
                    && Math.abs(current.y - y) <= leashPx;
            if (sameOrder && current.x == x && current.y == y) {
                return new Point(current); // unchanged goal: clock untouched
            }
            setMoveTarget(st, x, y, null, sameOrder, true, false);
            return new Point(st.moveTarget);
        } finally {
            st.lock.unlock();
        }
    }

    /**
     * Cancel the live move ONLY if its goal is still {@code goal} (within one px).
     *
     * <p>For a producer that must retract its OWN order without disturbing one that superseded it.
     *
     * @return true when this call was the one that released the order
     */
    public static boolean stopIfTarget(Character bot, Point goal) {
        return stopIfTarget(bot, goal, false);
    }

    /** A real order can take over the very same pixel while a wander is in flight. */
    public static boolean stopWanderIfTarget(Character bot, Point goal) {
        return stopIfTarget(bot, goal, true);
    }

    private static boolean stopIfTarget(Character bot, Point goal, boolean wanderOnly) {
        if (bot == null || goal == null) {
            return false;
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) {
            return false;
        }
        st.lock.lock();
        try {
            if (st.tickStopped || st.moveTarget == null || st.moveTargetMap != bot.getMap()
                    || (wanderOnly && !WANDER_SOURCE.equals(st.moveTargetSource))
                    || Math.abs(st.moveTarget.x - goal.x) > 1
                    || Math.abs(st.moveTarget.y - goal.y) > 1) {
                return false; // a pickup / park / follow replaced our order - leave it alone
            }
            GCFollow.cancel(bot);
            GCTravel.cancel(bot);
            clearMoveIntent(bot);
            st.following = false;
            st.owner = null;
            return true;
        } finally {
            st.lock.unlock();
        }
    }

    // Caller holds the same lock as the physics tick: never publish half a move or lose a new
    // target/callback to the previous move's arrival while the combat thread is issuing it.
    private static void setMoveTarget(BotMovementState st, int x, int y, Runnable onArrival) {
        setMoveTarget(st, x, y, onArrival, false, false, false);
    }

    /**
     * @param keepProgress a live-body chase that merely slid: keep the running no-progress clock.
     *     False only for a genuinely NEW order, which legitimately restarts the clock.
     * @param tracking marks the order as a chase for its whole life, so contact stands the movement
     *     down instead of retiring it. True from the FIRST order of a chase (unlike keepProgress).
     */
    private static void setMoveTarget(BotMovementState st, int x, int y, Runnable onArrival,
                                      boolean keepProgress, boolean tracking, boolean onRope) {
        MapleMap map = st.bot.getMap();
        boolean changed = st.moveTarget == null || st.moveTargetMap != map
                || st.moveTarget.x != x || st.moveTarget.y != y || st.moveTargetOnRope != onRope;
        st.climbPositionHeld = false;
        FAILURE_CALLBACKS.remove(st.bot.getId());
        st.following = false;
        st.farmAnchor = null;
        st.farmAnchorMapId = -1;
        st.moveTarget = new Point(x, y);
        st.moveTargetMap = map;
        st.moveTargetPrecise = true;
        st.moveTargetOnRope = onRope;
        st.moveTargetSource = "gcmove";
        st.moveTargetTracking = tracking;
        if (changed && !keepProgress) {
            st.trapWarning = null;
            st.resetMoveLoops();
            st.moveBestDist = Integer.MAX_VALUE;
            st.moveProgressAtMs = MovementClock.nowMs();
            st.moveProgressGoal = null;
            st.navProgressBestDist = Integer.MAX_VALUE;
        }
        if (onArrival != null) {
            ARRIVAL_CALLBACKS.put(st.bot.getId(), onArrival);
        } else {
            ARRIVAL_CALLBACKS.remove(st.bot.getId());
        }
        if (changed) {
            st.coarsePlan = null; // the same pixel can be a different target when it is on a rope
            st.coarseRetryAtMs = 0L;
            GCMovementDriver.wake(st);
        }
    }

    /* Anchor at (x,y): walk there and hold position (sentry). */
    public static void farmHere(Character bot, int x, int y) {
        if (bot == null) {
            return;
        }
        enable(bot);
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) {
            return;
        }
        st.lock.lock();
        try {
            if (st.tickStopped) return;
            GCFollow.cancel(bot);
            GCTravel.cancel(bot);
            setMoveTarget(st, x, y, null);
            st.farmAnchor = new Point(x, y);
            st.farmAnchorMapId = bot.getMapId();
        } finally {
            st.lock.unlock();
        }
    }

    /* Dynamically tail a character — including ACROSS maps (travels to the target's map when they
     *  portal away, then resumes following on arrival). */
    public static void follow(Character bot, Character target) {
        if (bot == null || target == null) {
            return;
        }
        GCFollow.start(bot, target);
    }

    public static boolean isFollowing(Character bot) {
        return GCFollow.isFollowing(bot);
    }

    /* Cancel the current move/follow/travel; the bot idles in place (stays under dynamic control). */
    public static void stop(Character bot) {
        if (bot == null) {
            return;
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (st.tickStopped) return;
                GCFollow.cancel(bot);
                GCTravel.cancel(bot);
                clearMoveIntent(bot);
                st.following = false;
                st.owner = null;
            } finally {
                st.lock.unlock();
            }
        }
    }

    /**
     * How far above the arrival portal a character is put on the first frame of a map change.
     *
     * <p>This is NOT a tunable - it is the host's own entering-field raise. {@code
     * PacketCreator.spawnPlayerMapObject} writes {@code position.y - 42} and the JUMP stance into every
     * {@code SPAWN_PLAYER} packet sent with {@code enteringField}, which is exactly the packet a room
     * receives when someone warps in. A real player keeps that height: the same packet carries
     * foothold 0 for them, so the client just lets them fall.
     *
     * <p>A bot lost it. That packet fills the foothold field with the bot's real foothold id (so the
     * sprite renders on the right layer), and the client SNAPS a sprite onto a foothold id it is given
     * - so every arriving bot was pulled back down to the floor while the player beside it stayed up.
     * The reported "the bot is not raised at first, then gets pulled up later". The dynamic engine's
     * arrival float then used a second, unrelated number (60px above the FLOOR), so the frame the room
     * had already seen and the frame the drop started from disagreed by a different amount per room.
     *
     * <p>Now {@link #enterPortal} arms the jump pose before the warp - which is what makes the host
     * emit foothold 0 and leaves the bot up there like a player - and the float starts at this same
     * raised y. Note the limit of that: a warp driven by a HOST script (the stage-2 trap box's
     * {@code rm.warpMap}, the bonus stage's {@code clearPQ}) never passes through {@code enterPortal},
     * so those arrivals still get the foothold snapped back; nothing in the plugin sits between those
     * scripts and {@code MapleMap.addPlayer}.
     */
    static final int ENTRY_RAISE_PX = 42;

    /**
     * The point a bot is shown at on the first frame after a map change: the arrival portal raised by
     * {@link #ENTRY_RAISE_PX}, which is the y the host's entering-field packet already put on the wire.
     * Pure so the contract is unit-testable without a live map (see {@code GroundSwayTest}).
     */
    static Point entrySpawnPoint(Point spawn) {
        return new Point(spawn.x, spawn.y - ENTRY_RAISE_PX);
    }

    /** Warp across maps without racing physics or giving the raised spawn frame a ground foothold. */
    public static void changeMap(Character bot, MapleMap target, Portal portal) {
        transferMap(bot, () -> {
            MapleMap before = bot.getMap();
            if (before == target) return false; // another admitted warp already brought this bot here
            bot.changeMap(target, portal);
            return bot.getMap() != before;
        });
    }

    /** Keep the host's map-id resolution and random spawn selection for an ordinary warp. */
    public static void changeMap(Character bot, int mapId) {
        transferMap(bot, () -> {
            MapleMap before = bot.getMap();
            bot.changeMap(mapId);
            return bot.getMap() != before;
        });
    }

    /** Manual spawn/OPQ placement must retain this exact map instance, even without an EventInstance. */
    public static void placeOnMap(Character bot, Point position, MapleMap map) {
        transferMap(bot, () -> {
            if (bot.getMap() == map) map.removePlayer(bot);
            bot.setMap(map);
            bot.setPosition(position);
            map.addPlayer(bot);
            return true; // even a same-map, same-point placement emitted a new spawn
        });
        if (!isEnabled(bot)) bot.setStance(CharacterStance.STAND_LEFT_STANCE);
        // Publish HP after the physical entry is finalized, even if this separate notification fails.
        bot.updatePartyMemberHP();
    }

    private static void transferMap(Character bot, BooleanSupplier transfer) {
        // Carnival rescue/evacuation also carries real party members; leave their client-owned pose alone.
        if (!BotHelpers.isBot(bot)) {
            transfer.getAsBoolean();
            return;
        }
        BotMovementState st = stateOf(bot);
        ReentrantLock lock = st != null ? st.lock : MovementCommands.movementStateLock(bot);
        if (lock == null) return;
        lock.lock();
        try {
            if (bot.isAwayFromWorld() || (st != null && st.tickStopped)) return;
            MapleMap before = bot.getMap();
            Point positionBefore = bot.getPosition();
            int stanceBefore = bot.getStance();
            boolean entered = false;
            Throwable transferFailure = null;
            // The host chooses the spawn foothold from Character.stance, not the packet's entry pose.
            bot.setStance(bot.isFacingLeft()
                    ? CharacterStance.JUMP_LEFT_STANCE : CharacterStance.JUMP_RIGHT_STANCE);
            try {
                entered = transfer.getAsBoolean();
            } catch (RuntimeException | Error failure) {
                transferFailure = failure;
                throw failure;
            } finally {
                bot.setStance(stanceBefore);
                if (st != null && (entered || bot.getMap() != before
                        || !bot.getPosition().equals(positionBefore))) {
                    try {
                        // Also reconcile a partial transfer that threw after changing the map/position.
                        if (bot.getMap() == before) clearMoveIntent(bot);
                        GCMovementDriver.onMapChange(st, bot);
                        GCMovementDriver.wake(st);
                    } catch (RuntimeException | Error failure) {
                        if (transferFailure == null) throw failure;
                        transferFailure.addSuppressed(failure);
                    }
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Use the nearby standing surface, not the artwork origin, as the walk goal. Kerning's first
     * exit is drawn 9px above the floor. Keep the original goal for genuinely aerial portals.
     */
    public static Point portalApproachPoint(MapleMap map, Portal portal) {
        Point entrance = portal.getPosition();
        // Amoria's gate trigger sits inside the wall. Stand on the near side of the gate,
        // rather than trying to reach its artwork position below the wall's top.
        Point probe = "apqDoor".equals(portal.getScriptName())
                ? new Point(entrance.x - 20, entrance.y) : entrance;
        Point ground = BotPhysicsEngine.findGroundPoint(map, probe);
        return ground != null && Math.abs(ground.y - entrance.y) <= 32 ? ground : entrance;
    }

    /** Match the coarse driver's 12px arrival box as well as precise walking. */
    public static boolean withinArrivalBox(Point position, Point approach) {
        return Math.abs(position.x - approach.x) <= GCMovementDriver.COARSE_ARRIVE_PX
                && Math.abs(position.y - approach.y) <= GCMovementDriver.COARSE_ARRIVE_PX;
    }

    /** Enter a scripted quest portal without racing the physics tick, including same-map warps. */
    public static void enterPortal(Character bot, Portal portal) {
        if (bot == null || portal == null || bot.getClient() == null || bot.getMap() == null) return;
        BotMovementState st = stateOf(bot);
        ReentrantLock lock = st != null ? st.lock : MovementCommands.movementStateLock(bot);
        if (lock == null) return;
        lock.lock();
        try {
            if (bot.isAwayFromWorld() || (st != null && st.tickStopped)) return;
            MapleMap map = bot.getMap();
            Point before = new Point(bot.getPosition());
            if (map.getPortal(portal.getId()) != portal || !portal.getPortalStatus()
                    || !(withinArrivalBox(before, portal.getPosition())
                    || withinArrivalBox(before, portalApproachPoint(map, portal)))) return;
            // Arm the jump pose before the warp so the host's SPAWN_PLAYER omits the foothold and the
            // client cannot snap the bot back down (see ENTRY_RAISE_PX). Only a bot under dynamic
            // control: its next driver tick re-derives the real pose through resolveStance, whereas a
            // bot with no session would be left standing in the jump pose forever.
            int stanceBefore = bot.getStance();
            if (st != null) {
                bot.setStance(bot.isFacingLeft()
                        ? CharacterStance.JUMP_LEFT_STANCE : CharacterStance.JUMP_RIGHT_STANCE);
            }
            portal.enterPortal(bot.getClient());
            if (st == null) {
                return; // no session to re-seed (the pre-existing recorded-path contract)
            }
            if (bot.getMap() == map && bot.getPosition().equals(before)) {
                bot.setStance(stanceBefore); // the stage gate refused the door - undo the entry pose
                return;
            }
            clearMoveIntent(bot);
            // Map changes are re-seeded by the driver. Same-map portals need the same
            // physics reset now, or the next tick restores the pre-portal shadow position.
            if (bot.getMap() == map) {
                BotPhysicsEngine.teleportTo(st, bot, bot.getPosition());
                BotMovementManager.resetEntryStateAfterTeleport(st);
                BotMovementManager.broadcastMovement(st);
            } else {
                // Hand the pose back NOW, not on the next driver tick. The host does not reset a
                // stance on a map change (changeMapInternal only setPosition), and an unobserved
                // room's driver ticks once a second (four when idle) - so a player walking in
                // within that window would receive sendSpawnData's enteringField=false frame,
                // which writes chr.getStance() verbatim and would show the bot hovering in a jump
                // pose. The entry pose has done its job (the host already omitted the foothold on
                // this map's SPAWN_PLAYER).
                bot.setStance(stanceBefore);
            }
        } finally {
            lock.unlock();
        }
    }

    /* Hard-teleport the bot to solid ground at/under (x,y) on its current map, resetting nav state so the
     * driver resumes cleanly from the new spot. For recovery when a bot is wedged and can't path out.
     *
     * Visible cuts are rendered as a blink (vanish at the origin, reappear at the destination) rather
     * than a plain position update — recovery snaps used to go out as a single absolute fragment, which
     * the client applies in one frame as a silent sprite jump: the "the bot just teleported" glitch.
     * Sub-frame corrections and unobserved maps still take the cheap plain path. */
    public static void teleportTo(Character bot, int x, int y) {
        if (bot == null) {
            return;
        }
        enable(bot);
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) {
            return;
        }
        st.lock.lock();
        try {
            if (st.tickStopped) return;
            Point origin = bot.getPosition();
            Point ground = BotPhysicsEngine.findGroundPoint(bot.getMap(), new Point(x, y));
            Point dest = (ground != null) ? ground : new Point(x, y);
            BotPhysicsEngine.teleportTo(st, bot, dest);
            BotMovementManager.resetEntryStateAfterTeleport(st);
            switch (TeleportCutPolicy.choose(ObserverTracker.isActiveMap(bot.getMap()), origin, dest)) {
                case ANIMATED -> GCMovementSkills.teleportCut(st, bot, origin, dest);
                case NONE -> {
                    // Leave the snapshot stale so the first observed tick re-announces it.
                    BotMovementManager.invalidateBroadcastSnapshot(st);
                }
                default -> BotMovementManager.broadcastMovement(st);
            }
        } finally {
            st.lock.unlock();
        }
    }

    /* Flag the bot as combat-alerted so it renders the 5s ALERT pose. The observing client already starts
     * its own alert timer when it renders our attack packet; this keeps the bot's OWN movement broadcasts
     * carrying ALERT instead of STAND for the duration, so a following idle/move packet doesn't cancel the
     * pose. Called by the attack layer after each swing. No-op if the bot isn't under GC control. */
    public static void markAlerted(Character bot) {
        if (bot == null) {
            return;
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                BotContactDamage.markAlerted(st);
            } finally {
                st.lock.unlock();
            }
        }
    }

    /** Commit an active attack under the physics lock; passive contact retaliation bypasses this path. */
    public static boolean broadcastActiveAttack(Character bot, Packet packet, int durationMs) {
        return broadcastAction(bot, packet, durationMs, false);
    }

    /** A standing cast must start on the ground, but is not an attack that breaks stealth. */
    public static boolean broadcastStationaryCast(Character bot, Packet packet, int durationMs) {
        return broadcastAction(bot, packet, durationMs, true);
    }

    private static boolean broadcastAction(Character bot, Packet packet, int durationMs, boolean stationaryCast) {
        if (bot == null) return false;
        BotMovementState st = stateOf(bot);
        ReentrantLock lock = st != null ? st.lock : MovementCommands.movementStateLock(bot);
        if (lock == null) return false;
        lock.lock();
        try {
            if (bot.isAwayFromWorld() || bot.getMap() == null) return false;
            if (st != null) {
                if (st.tickStopped || st.climbing || st.isPortalArriving()) return false;
                if (stationaryCast && !isGrounded(st)) return false;
            } else {
                int stance = bot.getStance();
                if (CharacterStance.isClimbing(stance) || stationaryCast && (CharacterStance.isJumping(stance)
                        || CharacterStance.isSwimming(stance) || CharacterStance.isWalking(stance))) return false;
            }
            long until = MovementClock.nowMs() + durationMs;
            if (st == null && !MovementCommands.tryStartAttack(bot, until)) return false;
            BotMount.cancelForAction(bot);
            if (!stationaryCast) BotAuraState.cancelHidesForAction(bot);
            if (st != null) {
                st.attackMovementLockUntilMs = Math.max(st.attackMovementLockUntilMs, until);
                clearCoarsePlan(st);
                if (stationaryCast) {
                    // Mages can blink through an attack, but not through a stationary buff.
                    st.teleportUseCooldownUntilMs = Math.max(st.teleportUseCooldownUntilMs, until);
                } else {
                    BotContactDamage.markAlerted(st);
                }
                if (isGrounded(st)) {
                    BotPhysicsEngine.idleOnGround(st, bot);
                    BotMovementManager.broadcastMovement(st); // stop frame must precede the action
                }
            }
            bot.getMap().broadcastMessage(bot, packet, false);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** Apply a skill's self-displacement without releasing its movement hold or replacing the move goal. */
    public static void displaceOnHit(Character bot, MapleMap map, Point target) {
        BotMovementState st = stateOf(bot);
        ReentrantLock lock = st != null ? st.lock : MovementCommands.movementStateLock(bot);
        if (lock == null) return;
        lock.lock();
        try {
            if (bot.isAwayFromWorld() || bot.getMap() != map || !bot.isAlive()
                    || map.getMapObject(bot.getObjectId()) != bot) return;
            if (st != null ? st.tickStopped || st.climbing || st.isPortalArriving()
                    : MovementCommands.isBotMoving(bot) || CharacterStance.isClimbing(bot.getStance())) return;

            Point ground = BotPhysicsEngine.findGroundPoint(map, target);
            if (st == null) {
                // A bot without a physics tick needs to finish on the ground.
                Point destination = ground != null ? ground : target;
                Foothold fh = BotPhysicsEngine.findGroundFoothold(map, destination);
                int stance = bot.isFacingLeft() ? CharacterStance.STAND_LEFT_STANCE : CharacterStance.STAND_RIGHT_STANCE;
                bot.setPosition(destination);
                bot.setStance(stance);
                BotMovementManager.sendMovementPacket(bot, new BotPhysicsEngine.MovementSnapshot(0, 0, stance),
                        fh != null ? fh.getId() : 0);
                return;
            }

            boolean airborne = ground == null || Math.abs(ground.y - target.y) > BotPhysicsEngine.GROUND_LINE_SLACK_PX;
            long attackUntilMs = st.attackMovementLockUntilMs;
            BotPhysicsEngine.teleportTo(st, bot, airborne ? target : ground, airborne);
            BotMovementManager.resetEntryStateAfterTeleport(st);
            clearCoarsePlan(st); // a late impact can interrupt a walk that resumed after the attack
            st.attackMovementLockUntilMs = attackUntilMs;
            BotMovementManager.broadcastMovement(st);
        } finally {
            lock.unlock();
        }
    }

    private static void clearCoarsePlan(BotMovementState st) {
        st.coarsePlan = null;
        st.coarsePlanTarget = null;
        st.coarseRetryAtMs = 0L;
        st.coarseActive = false;
        st.coarseRegionId = -1;
    }

    public static boolean isAttacking(Character bot) {
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) return MovementCommands.isAttacking(bot);
        st.lock.lock();
        try {
            return MovementClock.nowMs() < st.attackMovementLockUntilMs;
        } finally {
            st.lock.unlock();
        }
    }

    /* Mage blink toward a point on the current map: pick a same-ledge landing up to ~150px toward it and
     * broadcast the teleport (or blink down to a lower platform). Returns true if it blinked, false if there's
     * no valid landing (caller walks). The caller (MovementStylePolicy / grind approach) decides who may
     * teleport — no MP/skill checks here (bots are decoration). */
    public static boolean teleport(Character bot, int targetX, int targetY) {
        if (bot == null) {
            return false;
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) return false;
        st.lock.lock();
        try {
            return !st.tickStopped && MovementClock.nowMs() >= st.teleportUseCooldownUntilMs
                    && GCMovementSkills.execTeleport(st, bot, targetX, targetY);
        } finally {
            st.lock.unlock();
        }
    }

    /* Thief flash-jump (air dash) toward a target X on the current map. scaleCap = the bot's level-tier
     * dash cap (FlashJumpTiers; 1 = full maxed dash) — the platform fit may downshift under it so a small
     * platform gets a short dash. Returns true if it dashed, false if no arc fits (caller walks). */
    public static boolean flashJump(Character bot, int targetX, float scaleCap) {
        if (bot == null) {
            return false;
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) return false;
        st.lock.lock();
        try {
            return !st.tickStopped && GCMovementSkills.execFlashJump(st, bot, targetX, scaleCap);
        } finally {
            st.lock.unlock();
        }
    }

    /* Dev/calibration (the !gcmove fj hook): fire one flash jump toward dir (+1/-1) at an exact scale,
     * bypassing the level cap and platform fit, so real dash travel can be measured on flat ground. */
    public static boolean debugFlashJump(Character bot, int dir, float scale) {
        if (bot == null) {
            return false;
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) return false;
        st.lock.lock();
        try {
            return !st.tickStopped && GCMovementSkills.execFlashJumpForced(st, bot, dir, scale);
        } finally {
            st.lock.unlock();
        }
    }

    /* The bot's current facing under dynamic control: true = facing left, false = right, or null when it
     * isn't GC-driven. Used by the grind brain's turn-around micro-beat (face+step before swinging). */
    public static Boolean isFacingLeft(Character bot) {
        if (bot == null) {
            return null;
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st == null) return null;
        st.lock.lock();
        try {
            return st.facingDir < 0;
        } finally {
            st.lock.unlock();
        }
    }

    // ── Package helpers (used by GCTravel / GCFollow) ────────────────────────

    /* Clear only the move/farm target + nav (NOT follow or travel). GCTravel uses this between hops
     *  and on arrival so it never tears down an active follow session.
     *
     *  <p>An on-rope bot becomes an EXPLICIT rope hold: {@code stop()} means "idle in place", and on a
     *  rope idling in place is hanging on it ({@code shouldHoldClimbIdle}). This is why every caller
     *  that judges "arrived" must do so on a SETTLED body ({@link #isSettled}) — see the 玩具塔
     *  ladder report: an arrival fired mid jump-grab arc cleared the goal and then the bot grabbed the
     *  rope on the next tick, i.e. a climb with no goal at all.</p> */
    static void clearMoveIntent(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) {
            return;
        }
        st.lock.lock();
        try {
            if (st.tickStopped) return;
            st.climbPositionHeld = st.climbing;
            st.trapWarning = null;
            st.moveTarget = null;
            st.moveTargetMap = null;
            st.moveTargetPrecise = false;
            st.moveTargetTracking = false;
            st.farmAnchor = null;
            st.farmAnchorMapId = -1;
            BotMovementManager.clearNavigationState(st);
            ARRIVAL_CALLBACKS.remove(bot.getId());
            FAILURE_CALLBACKS.remove(bot.getId());
        } finally {
            st.lock.unlock();
        }
    }

    /* GCFollow: target is on the bot's map — arm same-map follow (the driver does the walking). */
    static void armSameMapFollow(Character bot, Character target) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null || target == null) {
            return;
        }
        st.lock.lock();
        try {
            if (st.tickStopped) return;
            st.climbPositionHeld = false;
            st.owner = target;
            st.followTargetId = target.getId();
            st.following = true;
            st.moveTarget = null;
            st.moveTargetPrecise = false;
            st.moveTargetTracking = false;
            st.farmAnchor = null;
            st.farmAnchorMapId = -1;
            ARRIVAL_CALLBACKS.remove(bot.getId());
            FAILURE_CALLBACKS.remove(bot.getId());
        } finally {
            st.lock.unlock();
        }
    }

    /* GCFollow: target is on another map — pause same-map follow while the bot travels there. */
    static void pauseFollowForTravel(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                st.following = false;
            } finally {
                st.lock.unlock();
            }
        }
    }

    /* GCFollow: the follow session ended (target gone) — clear follow state. */
    static void endFollowState(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                st.following = false;
                st.owner = null;
            } finally {
                st.lock.unlock();
            }
        }
    }

    // ── Cross-map travel (GCTravel) ─────────────────────────────────────────

    /* Travel to another map by chaining GCMove-to-portal + portal entry (warp special hops). */
    public static void travel(Character bot, int destMapId) {
        travel(bot, destMapId, null);
    }

    /* As .travel(Character, int) with a success/fail callback fired on arrival/abort. */
    public static void travel(Character bot, int destMapId, java.util.function.Consumer<Boolean> onDone) {
        if (!enable(bot)) {
            if (onDone != null) onDone.accept(false);
            return;
        }
        BotMovementState st = stateOf(bot);
        if (st == null) return;
        st.lock.lock();
        try {
            if (st.tickStopped) return;
            GCFollow.cancel(bot);
            GCTravel.travel(bot, destMapId, onDone);
        } finally {
            st.lock.unlock();
        }
    }

    public static boolean isTraveling(Character bot) {
        return GCTravel.isTraveling(bot);
    }

    /*
     * True while a trip is parked for a scheduled ride rather than walking: waiting for boarding to
     * open, or standing on the deck mid-crossing. A boarding wait can run minutes, so callers that
     * treat stillness as a stall must exempt it rather than cancel the trip.
     */
    public static boolean isWaitingForTransit(Character bot) {
        return GCTravel.isWaitingForTransit(bot);
    }

    /* Maps reachable by walking through ONE portal from mapId (the visually-adjacent maps). Empty
     * until the world graph happens to exist — this never triggers the graph build, so callers get
     * "nowhere to go" rather than paying a multi-second scan. Excludes taxi/scripted hops: these are
     * the neighbours a bot can reach by physically stepping through a portal. */
    public static int[] walkableNeighbors(int mapId) {
        return GCWorldGraph.portalNeighbors(mapId);
    }

    /**
     * Abandon an in-flight trip, with the same teardown and the same {@code ok=false} report an
     * ordinary failed hop gets.
     *
     * <p>This is the entry every EXTERNAL aborter uses (a travel watchdog, a controller giving up,
     * teardown). The {@code ok -> ...} callback handed to {@code travel()} is what clears the
     * caller's own waiting state, so dropping the trip without it stranded that state permanently:
     * a TownWandererBot stayed {@code traveling} and therefore never counted as available for
     * ambient actions again, and a SocialBot stayed {@code strolling} — which also skipped the
     * {@code GCMovement.disable()} that releases the shared movement lock.
     *
     * <p>The caller must NOT hold the bot's movement lock: the callback may take the bot's
     * macro lock (TrainingBot's moveDone/enterPhase, SocialBot's strollHome).
     */
    public static void cancelTravel(Character bot) {
        GCTravel.cancelAndFinish(bot);
    }

    /*
     * Travel to another map and then walk to (x,y) on it — e.g. "come to where I am".
     * Cross-map hops + final in-map navigation in one call. Captures nothing itself; the caller
     * passes the destination point (typically the commanding player's position at command time).
     */
    public static void travelTo(Character bot, int mapId, int x, int y) {
        travelTo(bot, mapId, x, y, null);
    }

    public static void travelTo(Character bot, int mapId, int x, int y, java.util.function.Consumer<Boolean> onDone) {
        if (bot == null) {
            return;
        }
        Runnable arrive = onDone == null ? null : () -> onDone.accept(true);
        if (bot.getMap() != null && bot.getMapId() == mapId) {
            move(bot, x, y, arrive); // already on the map — just navigate to the spot
            return;
        }
        travel(bot, mapId, ok -> {
            if (ok) {
                move(bot, x, y, arrive); // arrived on the destination map — now walk to the spot
            } else if (onDone != null) {
                onDone.accept(false);
            }
        });
    }

    /* Diagnostic: the portal-hop route from the bot's current map to destMapId (no movement). */
    public static String routeReport(Character bot, int destMapId) {
        if (bot == null || bot.getMap() == null) {
            return "GCTravel: no map.";
        }
        int from = bot.getMapId();
        long startedAt = System.nanoTime();
        java.util.List<Integer> route = GCWorldGraph.route(from, destMapId, 12);
        long ms = (System.nanoTime() - startedAt) / 1_000_000L;
        if (route == null) {
            return String.format("GCTravel route %d -> %d: NONE (warp; %d maps indexed, %dms)",
                    from, destMapId, GCWorldGraph.mapCount(), ms);
        }
        if (route.isEmpty()) {
            return "GCTravel: already on map " + destMapId;
        }
        return String.format("GCTravel route %d -> %d: %d hops %s (%dms)",
                from, destMapId, route.size(), route, ms);
    }

    public static boolean isMoving(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) {
            return false;
        }
        st.lock.lock();
        try {
            return st.moveTarget != null || st.following || st.inAir || st.climbing
                    || st.navEdge != null || st.portalDropAtMs > 0L;
        } finally {
            st.lock.unlock();
        }
    }

    /*
     * True while the driver still holds a MOVE TARGET for this bot (a GCMovement.move/farmHere goal
     * that has not been reached or abandoned). This says nothing about WHO issued it: recurring
     * low-priority walks yield to any live goal; a chase must use moveIfTargetChanged instead.
     */
    public static boolean hasMoveTarget(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) {
            return false;
        }
        st.lock.lock();
        try {
            return st.moveTarget != null;
        } finally {
            st.lock.unlock();
        }
    }

    /* Field-trace accessors (the !gcmove trace path log): the driver's own last nav decision,
     * the committed edge summary, and the edge block reason. Package state exposed read-only. */
    public static String navDecision(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        return st != null ? st.lastNavDecision : "-";
    }

    public static String navEdgeSummary(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null || st.navEdge == null) {
            return "-";
        }
        return st.navEdge.type + "@" + st.navEdge.fromRegionId + "->" + st.navEdge.toRegionId
                + " sx=" + st.navEdge.launchStepX;
    }

    public static String edgeBlockReason(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        return (st != null && st.lastEdgeBlockReason != null) ? st.lastEdgeBlockReason : "-";
    }

    /* True while the bot is on a rope/ladder. The dynamic state owns the pose when enabled;
     * recorded movement and a disabled rope hang use Character.stance instead. */
    public static boolean isClimbing(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) return bot != null && CharacterStance.isClimbing(bot.getStance());
        st.lock.lock();
        try {
            return st.climbing;
        } finally {
            st.lock.unlock();
        }
    }

    /* True while a climber is holding its position on purpose and every climb-stall net must stand
     * down for it.
     *
     * <p>Two shapes qualify:
     * <ul>
     *   <li>an explicit rest hang ({@code resting}) — a grind break's rope nap, ended by
     *       GrindBreakRoutine itself;</li>
     *   <li>a hold on a bot that is NOT grinding ({@code climbPositionHeld && !grinding}) — a GM
     *       {@code !gcmove stop}, a travel/reach arrival on a rope, a PQ bot reaching its goal.</li>
     * </ul>
     *
     * <p>A GRINDING bot is deliberately excluded from the second shape even while held. GrindBrain
     * early-returns on {@code isClimbing}, so it never re-issues a goal; if the grind layer's own
     * stall net also stood down, a mid-rope arrival would leave the bot hanging with no writer and
     * no watchdog until the 60s macro bail. Keeping the grind net armed is what
     * {@code shouldHoldClimbIdle}'s {@code !grinding} clause already encodes. */
    public static boolean isHoldingClimb(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) {
            return false;
        }
        st.lock.lock();
        try {
            return st.climbing && (st.resting || (st.climbPositionHeld && !st.grinding));
        } finally {
            st.lock.unlock();
        }
    }

    /** From a map change through the portal hold and fall, until physics lands or starts swimming. */
    public static boolean isPortalArriving(Character bot) {
        BotMovementState st = stateOf(bot);
        if (st == null) return false;
        st.lock.lock();
        try {
            return st.isPortalArriving();
        } finally {
            st.lock.unlock();
        }
    }

    /**
     * The rope/ladder fh (wire value) when {@code chr} is currently on one, else 0.
     * A real client tests {@code fh & 0x8000} to tell "on a rope" from "on ground" and binds the
     * character to that rope (and takes the rope's page). So the value is the rope's
     * two's-complement NEGATIVE 1-based index — {@code (-idx) & 0xFFFF} — NOT {@code 0x8000 | idx},
     * which decodes to 32767 and silently means "no rope". Base 1 because
     * FootholdTree_FindLadderOrRope rejects index 0.
     *
     * <p>Exposed so the recorded-path engine (MovementCommands.findFootHoldId) sends the same rope
     * encoding the movement engine broadcasts with (BotMovementManager.resolveBroadcastFhId) instead
     * of a plain ground id while climbing — a positive id lets the client snap the character onto
     * that foothold, i.e. "nailed to the ground" off the rope.
     *
     * <p>Unlike the movement engine, which holds the rope in its state ({@code entry.climbRope}),
     * this resolves the rope from the character's own climbing stance + position, because the
     * recorded-path engine's characters are not under GC control and have no such state.
     */
    public static int ropeFh(Character chr) {
        // Gate on the climbing stance first: the common (non-climbing) case must not touch the map or
        // allocate the getRopes() wrapper. The pure core re-checks the stance for its direct callers.
        if (chr == null || !CharacterStance.isClimbing(chr.getStance())) {
            return 0;
        }
        MapleMap map = chr.getMap();
        Point pos = chr.getPosition();
        return ropeFh(chr.getStance(), pos.x, pos.y, map == null ? null : map.getRopes());
    }

    /**
     * Pure core of {@link #ropeFh(Character)} — no engine objects, so it is unit-testable. Returns
     * the two's-complement negative 1-based index of the rope/ladder the point sits on, or 0 when
     * the point is not climbing or not on a rope column.
     */
    static int ropeFh(int stance, int x, int y, List<Rope> ropes) {
        if (!CharacterStance.isClimbing(stance) || ropes == null) {
            return 0;
        }
        for (int i = 0; i < ropes.size(); i++) {
            Rope rope = ropes.get(i);
            if (Math.abs(x - rope.x()) <= BotPhysicsEngine.cfg.ROPE_GRAB_X
                    && y >= rope.topY() && y <= rope.bottomY()) {
                return (-(i + 1)) & 0xFFFF; // 1-based two's complement; client rejects index 0
            }
        }
        return 0;
    }

    /* True while the bot is standing on solid ground under GC control: not airborne, not swimming, not on
     * a rope. The physics pose is authoritative for a GC-driven bot. False when the bot isn't under GC
     * control (the old recorded engine owns it). Pose-pinning commands (a chair) gate on this so they never
     * fire mid-swim/mid-fall — see MovementCommands.botSitChair. */
    public static boolean isGrounded(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) return false;
        st.lock.lock();
        try {
            return isGrounded(st);
        } finally {
            st.lock.unlock();
        }
    }

    static boolean isGrounded(BotMovementState st) {
        return st != null && !st.inAir && !st.swimming && !st.climbing;
    }

    /* True when an "I have arrived" test may trust the bot's current position: the bot is neither on a
     * rope nor inside a land jump/fall arc. A swimmer carries inAir for its whole session (the swim
     * integrator sets it together with swimming), so swimming is not a flight here.
     *
     * <p>This is the movement layer's OWN arrival predicate (see GCMovementDriver.reachedMoveTarget),
     * exposed so the decision layer can't disagree with it. A spot's arrival band is generous
     * vertically (±120px, for sloped/stacked anchors), and a jump-grab toward a rope is routinely
     * inside it while still mid-arc: stopping there cleared the move target, and the following ticks
     * grabbed the rope with nothing left to climb for — a goal-less climber only the stall nets could
     * release (the 玩具塔 ladder "hangs on the rope, lets go, then teleports home" report).</p> */
    public static boolean isSettled(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) {
            return true; // not under GC control: no flight/climb of ours to distrust
        }
        st.lock.lock();
        try {
            return !st.climbing && (!st.inAir || st.swimming);
        } finally {
            st.lock.unlock();
        }
    }

    /* Mark the bot as actively grinding so the movement layer's grind-specific guards engage — chiefly
     * it stops idle-hanging on a rope (shouldHoldClimbIdle) and instead dismounts to keep fighting.
     * Set on GRIND entry, cleared when the bot leaves the grind. */
    public static void setGrinding(Character bot, boolean grinding) {
        if (bot == null) {
            return;
        }
        if (grinding) {
            enable(bot); // ensure a state exists to carry the flag
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                st.grinding = grinding;
            } finally {
                st.lock.unlock();
            }
        }
    }

    public static boolean isGrinding(Character bot) {
        BotMovementState st = stateOf(bot);
        return st != null && st.grinding;
    }

    /* Mark the bot as holding an explicit rest hang on a rope (a grind break's rope rest). While set, the
     * climb-idle hold stays engaged regardless of the grind guard, and the driver freezes the hang so no
     * nav / player-reaction / fidget layer can dislodge it. The bot must already be on the rope (isClimbing)
     * when this is set true; clear it before dismounting. No-op if the bot isn't under GC control when
     * clearing. */
    public static void setRestHold(Character bot, boolean resting) {
        if (bot == null) {
            return;
        }
        if (resting) {
            enable(bot); // ensure a state exists to carry the flag
        }
        BotMovementState st = STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (st.resting != resting) {
                    st.resting = resting;
                    GCMovementDriver.wake(st);
                }
            } finally {
                st.lock.unlock();
            }
        }
    }

    public static boolean isResting(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        return st != null && st.resting;
    }

    /* Jump off the rope/ladder the bot is on, biased toward dx (-1 left, +1 right, 0 straight off).
     * No-op if not currently climbing. Used by grind recovery to dismount instead of hanging. */
    public static void dismountRope(Character bot, int dx) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (!st.tickStopped && st.climbing) BotMovementManager.jumpOffRope(st, bot, dx);
            } finally {
                st.lock.unlock();
            }
        }
    }

    /* True while the bot is climbing a rope/ladder as part of a committed navigation edge — i.e. the
     * driver is intentionally routing it up/down to another ledge (relocating to a fresh grind section,
     * approaching an upper-ledge mob), NOT hanging idle on a rope. Grind recovery uses this to leave a
     * deliberate traversal climb alone instead of fighting it, which would thrash mount/dismount. */
    public static boolean isNavigatingClimb(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) return false;
        st.lock.lock();
        try {
            return st.climbing && st.navEdge != null;
        } finally {
            st.lock.unlock();
        }
    }

    // ── Idle fidget primitives (organic liveliness) ─────────────────────────

    /* A standing hop in place. */
    public static void jumpInPlace(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (!st.tickStopped && !st.inAir && !st.climbing
                        && MovementClock.nowMs() >= st.attackMovementLockUntilMs) {
                    BotMovementManager.initiateJump(st, bot, 0);
                }
            } finally {
                st.lock.unlock();
            }
        }
    }

    // ours: a directional (arced) engage hop toward dx (-1 left / +1 right; 0 = vertical). Unlike
    // jumpInPlace (always vertical), a non-zero dx launches a real moving arc — the manager/physics
    // already carry the ±walkStep horizontal velocity. Used by the grind brain's jump-attack so
    // thieves close/kite in an arc instead of pogo-ing. No-op if already airborne or on a rope.
    public static void jumpToward(Character bot, int dx) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (!st.tickStopped && !st.inAir && !st.climbing
                        && MovementClock.nowMs() >= st.attackMovementLockUntilMs) {
                    BotMovementManager.initiateJump(st, bot, dx);
                }
            } finally {
                st.lock.unlock();
            }
        }
    }

    /* Flip the bot's facing (left↔right) while idle; the driver renders the new stand stance. */
    public static void turnAround(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (st.tickStopped) return;
                st.facingDir = -st.facingDir;
            } finally {
                st.lock.unlock();
            }
        }
    }

    /* Face a direction (true = left) and broadcast the new idle stance immediately. Broadcasting now
     * (rather than waiting for the next tick) means the turn shows before whatever the caller does next
     * - e.g. an attack swing - and the client's last-movement stance is the new facing, so it won't snap
     * back the instant the swing ends. No-op if the bot isn't under dynamic control. */
    public static void face(Character bot, boolean left) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (st.tickStopped) return;
                st.facingDir = left ? -1 : 1;
                BotMovementManager.broadcastMovement(st);
            } finally {
                st.lock.unlock();
            }
        }
    }

    /** One coherent driver snapshot for the field chase trace; never runs an extra path search. */
    public static String movementStateReport(Character bot) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st == null) {
            return "disabled";
        }
        st.lock.lock();
        try {
            return "pos=" + bot.getPosition() + " move=" + st.moveTarget
                    + " nav=" + st.lastNavDecision + " edge=" + navEdgeSummary(bot)
                    + " block=" + st.lastEdgeBlockReason + " air=" + st.inAir
                    + " climb=" + st.climbing + " vel=" + st.movementVelX + "," + st.movementVelY
                    + " profile=" + st.movementProfile + " warmup=" + st.graphWarmupFallback
                    + " progressAgeMs=" + (MovementClock.nowMs() - st.moveProgressAtMs);
        } finally {
            st.lock.unlock();
        }
    }

    /* Crouch/duck for durationMs (the driver holds the prone pose while idle). */
    public static void duck(Character bot, int durationMs) {
        BotMovementState st = bot == null ? null : STATES.get(bot.getId());
        if (st != null) {
            st.lock.lock();
            try {
                if (!st.tickStopped && !st.inAir && !st.climbing) {
                    st.duckUntilMs = MovementClock.nowMs() + Math.max(1, durationMs);
                }
            } finally {
                st.lock.unlock();
            }
        }
    }

    /* A small step to (x,y) (used by the auto-fidget for nudges / wander-and-return). */
    public static void nudgeTo(Character bot, int x, int y) {
        move(bot, x, y);
    }

    /* Toggle idle auto-fidget (turn / duck / hop / small wander near its rest spot, returns home). */
    public static void setFidget(Character bot, boolean on) {
        if (bot == null) {
            return;
        }
        if (on) {
            enable(bot);
            GCFidget.start(bot);
        } else {
            GCFidget.cancel(bot);
        }
    }

    public static boolean isFidgeting(Character bot) {
        return GCFidget.isActive(bot);
    }

    // ── Observability (LOD tier gate for callers) ───────────────────────────

    /*
     * True when a real player is on mapId — i.e. the map is "observed" (FULL tier). This is
     * the public gate other systems use to decide REAL vs ABSTRACT behavior (e.g. a training bot runs
     * real combat only on observed maps). Wraps the package-private ObserverTracker; never
     * forces the observer poll to start (it is started by .enable).
     */
    public static boolean isMapObserved(MapleMap map) {
        return ObserverTracker.isFull(map);
    }

    /* The oid of the mob that last actually hurt this bot (still inside its retaliation memory
     * window), or -1. Fed by BotContactDamage.applyMobHit; the grind brain's retaliate-when-hit
     * beat turns it into a fight target. Primitives on purpose - the register itself is internal. */
    public static int lastAttackerOid(Character bot) {
        if (bot == null) {
            return -1;
        }
        BotContactDamage.Attacker a = BotContactDamage.lastAttacker(bot.getId());
        return (a != null) ? a.mobOid() : -1;
    }

    /* Release a despawned bot's last-attacker register (the per-bot clearBot hook chain). */
    public static void clearBotContactState(int botId) {
        BotContactDamage.clearBot(botId);
    }

    /* Forget a live bot's last attacker once the grind layer has acted on it (vendetta over). */
    public static void forgetLastAttacker(Character bot) {
        if (bot != null) {
            BotContactDamage.clearBot(bot.getId());
        }
    }

    /*
     * Force mapId to FULL ("observed") immediately for a short window, regardless of the ~1s observer
     * poll - so visible movement / combat / broadcast resume the same tick a real player arrives,
     * instead of up to one poll later. Used by BotMapEntryResponder when a real player enters a map.
     */
    public static void markObservedNow(MapleMap map) {
        ObserverTracker.markObservedNow(map, true);
    }

    /*
     * This map's current LOD tier as a label: "full" (a real player is here), "halo" (a real player is on
     * a portal-adjacent map), "dwell" (recently observed, still held at full physics by the hysteresis
     * window), or "coarse" (unobserved). Diagnostics — see !gcmove lod train.
     */
    public static String lodTier(MapleMap map) {
        if (ObserverTracker.isFull(map)) {
            return "full";
        }
        if (ObserverTracker.isHalo(map)) {
            return "halo";
        }
        if (ObserverTracker.isActiveMap(map)) {
            return "dwell";
        }
        return "coarse";
    }

    /* Snapshot of the maps currently FULL (a real player present). Diagnostics only. */
    public static java.util.Set<Integer> observedFullMaps() {
        return ObserverTracker.fullMaps();
    }

    /* Snapshot of the maps currently HALO (portal-adjacent to a real player). Diagnostics only. */
    public static java.util.Set<Integer> observedHaloMaps() {
        return ObserverTracker.haloMaps();
    }

    // ── Spatial terrain queries (generic nav-graph reads; used by grind-spot finding, placement, …) ──

    /** Left and right limits of standable terrain, clipped to the playable map area. */
    public static Point standableXBounds(MapleMap map) {
        return BotPhysicsEngine.standableXBounds(map);
    }

    /** Pixels needed to clear touching monsters on this ledge, or zero if the way is clear. */
    public static int distancePastTouchingMobs(MapleMap map, Point pos, int regionId, int dir) {
        return BotContactDamage.distancePastTouchingMobs(map, pos, regionId, dir);
    }

    /* A walkable ground ledge: a baked nav-graph region's id + bounds + center. */
    public record Ledge(int regionId, int minX, int maxX, int centerX, int centerY) {
    }

    /* Every walkable ground ledge on the map (ropes/ladders excluded). Empty if the graph isn't baked. */
    public static List<Ledge> walkableLedges(MapleMap map) {
        BotNavigationGraph g = BotNavigationGraphProvider.getGraph(map);
        if (g == null) {
            return List.of();
        }
        List<Ledge> out = new java.util.ArrayList<>();
        for (BotNavigationGraph.Region r : g.regions) {
            if (r.isRopeRegion || r.isLadder) {
                continue;
            }
            Point c = r.centerPoint();
            out.add(new Ledge(r.id, r.minX, r.maxX, c.x, c.y));
        }
        return out;
    }

    /* The ledge (region id) under (x,y), or -1 if none. */
    public static int regionIdAt(MapleMap map, int x, int y) {
        BotNavigationGraph g = BotNavigationGraphProvider.getGraph(map);
        return g == null ? -1 : g.findRegionId(map, new Point(x, y));
    }

    /*
     * True only when (ax,ay) and (bx,by) rest on two DIFFERENT walkable ledges of an ALREADY-baked
     * graph - it never triggers a build (peek only), so it is safe on hot paths like the bot combat
     * tick. Both points resolve against the same graph instance so the region ids are comparable.
     * Returns false when the map isn't baked yet, or when either point is on no ledge (a flying mob
     * over a floor, a point mid-air): callers treat that as "can't tell, don't filter" rather than
     * "different". Lets bot attacks reject mobs standing on a separate platform above/below instead
     * of gating only by a vertical pixel box.
     */
    public static boolean onDifferentLedge(MapleMap map, int ax, int ay, int bx, int by) {
        BotNavigationGraph g = BotNavigationGraphProvider.peekGraph(map);
        if (g == null) {
            return false;
        }
        int ra = g.findRegionId(map, new Point(ax, ay));
        int rb = g.findRegionId(map, new Point(bx, by));
        return ra >= 0 && rb >= 0 && ra != rb;
    }

    /*
     * The ledge (region id) under (x,y) on an ALREADY-baked graph, or -1 when the point is on no
     * ledge. -2 when the map has no baked graph yet - distinguishable from -1 so a caller can tell
     * "this point is on no ledge" apart from "we cannot answer at all".
     *
     * Peek-only, like onDifferentLedge: it never triggers a build. regionIdAt() is NOT usable on a
     * hot path - it calls getGraph(), which joins on a graph build (potentially hundreds of ms) if
     * the map isn't baked. Combat ticks must never pay that.
     *
     * Returns -2 (not -1) for an unbaked map so callers can reproduce onDifferentLedge's "can't
     * tell, don't filter" behaviour: that method returned false for every pair when unbaked, which
     * accepts every candidate. Collapsing -2 into -1 here would silently start filtering.
     */
    public static int peekRegionIdAt(MapleMap map, int x, int y) {
        BotNavigationGraph g = BotNavigationGraphProvider.peekGraph(map);
        if (g == null) {
            return UNBAKED_REGION;
        }
        return g.findRegionId(map, new Point(x, y));
    }

    /* Sentinel from peekRegionIdAt: the map has no baked nav graph, so no ledge is answerable. */
    public static final int UNBAKED_REGION = -2;

    /**
     * The shared movement clock, exposed as the package's public seam: plugin subsystems outside
     * GCMoveSystem (PqActions' seek deadlines and trace windows) must read the SAME clock the
     * driver reads, so a virtual-clock execution sim drives them identically. Mutators stay
     * package-private — external callers can only read.
     */
    public static long movementNowMs() {
        return MovementClock.nowMs();
    }

    /** Elapsed-time clock for action delays, with the same virtual clock in movement simulations. */
    public static long monotonicNowNanos() {
        return MovementClock.isVirtual() ? TimeUnit.MILLISECONDS.toNanos(movementNowMs()) : System.nanoTime();
    }

    /**
     * Whether the shared movement clock is being driven by an execution sim instead of the wall clock.
     *
     * <p>Exposed for callers outside this package that would otherwise spend REAL time waiting (the
     * quest layer's bounded walks and holds). Under a virtual clock nothing advances
     * {@link #movementNowMs()} unless the sim ticks, so such a wait either burns its whole real
     * duration or never terminates - both wrong. Mutators stay package-private.
     */
    public static boolean isVirtualClock() {
        return MovementClock.isVirtual();
    }

    /*
     * The walk-region id this specific FOOTHOLD belongs to, on an ALREADY-baked graph — or
     * UNBAKED_REGION when the map isn't baked, or -1 when the foothold is in no region (e.g. a wall).
     *
     * Needed because a region (the walk-connected union of footholds) is the right granularity for
     * "same surface", while foothold identity is too fine: a single slope is stitched from many short
     * foothold segments, so two points on one slope routinely sit on two different footholds. Lets a
     * follower compare surfaces without re-deriving the region from a point. Peek-only, like
     * peekRegionIdAt: it never triggers a build.
     */
    public static int peekRegionIdOfFoothold(MapleMap map, Foothold foothold) {
        if (foothold == null) {
            return -1;
        }
        BotNavigationGraph g = BotNavigationGraphProvider.peekGraph(map);
        if (g == null) {
            return UNBAKED_REGION;
        }
        return g.regionIdByFootholdId.getOrDefault(foothold.getId(), -1);
    }

    /* The set of region ids reachable from the ledge under (fromX,fromY) (empty if it's on none). */
    public static java.util.Set<Integer> reachableRegions(MapleMap map, int fromX, int fromY) {
        return reachableRegions(BotNavigationGraphProvider.getGraph(map), map, new Point(fromX, fromY),
                BotMovementCapabilities.TELEPORT_ONLY);
    }

    /** Check a batch of targets with one traversal of this bot's exact movement graph. */
    public static java.util.function.Predicate<Point> reachableFrom(Character bot) {
        MapleMap map = bot.getMap();
        BotNavigationGraph graph = BotNavigationGraphProvider.getGraph(map, BotMovementProfile.fromCharacter(bot));
        return reachableFrom(graph, map, bot.getPosition(), BotMovementCapabilities.of(bot));
    }

    static java.util.function.Predicate<Point> reachableFrom(BotNavigationGraph graph, MapleMap map,
                                                              Point start, BotMovementCapabilities capabilities) {
        var regions = reachableRegions(graph, map, start, capabilities);
        return point -> regions.contains(graph.findRegionId(map, point));
    }

    private static java.util.Set<Integer> reachableRegions(BotNavigationGraph g, MapleMap map, Point from,
                                                            BotMovementCapabilities capabilities) {
        if (g == null) {
            return java.util.Set.of();
        }
        int start = g.findRegionId(map, from);
        if (start < 0) {
            return java.util.Set.of();
        }
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        java.util.Deque<Integer> queue = new java.util.ArrayDeque<>();
        seen.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            int rid = queue.poll();
            for (BotNavigationGraph.Edge e : g.getOutgoing(rid)) {
                if (!seen.contains(e.toRegionId)
                        && BotNavigationManager.isEdgeUsable(g, map, e, capabilities)) {
                    seen.add(e.toRegionId);
                    queue.add(e.toRegionId);
                }
            }
        }
        return seen;
    }

    /* The exact ground point on a region at x (slope-aware), or null if the region is gone. Lets a
     * roaming bot leash its move target to a chosen ledge's ground line. */
    public static Point groundPointInRegion(MapleMap map, int regionId, int x) {
        BotNavigationGraph g = BotNavigationGraphProvider.getGraph(map);
        if (g == null) {
            return null;
        }
        BotNavigationGraph.Region r = g.getRegion(regionId);
        return r == null ? null : r.pointAt(x);
    }

    /* Peek-only twin of groundPointInRegion: samples a region's ground line at x WITHOUT triggering a
     * graph build (safe on a bot tick). Null when the map isn't baked or the region is unknown. */
    public static Point peekGroundPointInRegion(MapleMap map, int regionId, int x) {
        BotNavigationGraph g = BotNavigationGraphProvider.peekGraph(map);
        if (g == null) {
            return null;
        }
        BotNavigationGraph.Region r = g.getRegion(regionId);
        return r == null ? null : r.pointAt(x);
    }

    /* Peek-only: the walkable ledge (region) under (x,y), or null when the map isn't baked, the point
     * is on no ledge, or it sits on a rope. A region is the walk-connected union of all its
     * footholds, so its [minX,maxX] is the WHOLE floor band the bot can walk - letting a caller sample
     * the entire ledge instead of a fixed radius, without triggering a build. */
    public static Ledge peekLedgeAt(MapleMap map, int x, int y) {
        BotNavigationGraph g = BotNavigationGraphProvider.peekGraph(map);
        if (g == null) {
            return null;
        }
        int regionId = g.findRegionId(map, new Point(x, y));
        if (regionId < 0) {
            return null;
        }
        BotNavigationGraph.Region r = g.getRegion(regionId);
        if (r == null || r.isRopeRegion) {
            return null;
        }
        Point c = r.centerPoint();
        return new Ledge(r.id, r.minX, r.maxX, c.x, c.y);
    }

    /* Whether the baked nav graph can currently path from the bot's position to (x, y). A graph
     * still warming answers "yes" so callers run their ordinary behaviour; only a real baked
     * graph with no edge chain to the target reports false - the PQ chase uses this to detect
     * prize mobs parked on ledges no edge climbs to, and aim for the floor under them instead.
     * (The graph provider and MovementPlan are package-private; this is their public seam.) */
    public static boolean canPathTo(Character bot, int x, int y) {
        return canReach(bot, x, y, BotMovementCapabilities.of(bot));
    }

    /** Check the next leg of a route, such as carrying a pickup from its floor to a reactor. */
    public static boolean canPathBetween(Character bot, Point start, Point target) {
        return canReach(bot, start, target.x, target.y, BotMovementCapabilities.of(bot));
    }

    /**
     * As {@link #canPathTo}, asking only about ordinary traversal - walking, jumping, dropping and
     * ropes, with this body's class movement skill filtered out.
     *
     * <p>The distinction is real and load-bearing wherever the answer becomes a STANDING SPOT
     * rather than a route: a mage's blink can cross a 150px step no walk crosses, so
     * {@code canPathTo} calls an island only a blink reaches "reachable", and a caller that then
     * walks there either gets a blink (fine for chasing a mob, wrong for parking at a quest NPC -
     * the reported "the bots fly up to the NPC the moment they land") or a wedged walk. A quest
     * room's exit NPC is a conversation, not a platform to leap to, so that question is asked
     * without the skill.
     */
    public static boolean canReachOnFoot(Character bot, int x, int y) {
        return canReach(bot, x, y, BotMovementCapabilities.NONE);
    }

    private static boolean canReach(Character bot, int x, int y, BotMovementCapabilities capabilities) {
        return canReach(bot, bot == null ? null : bot.getPosition(), x, y, capabilities);
    }

    private static boolean canReach(Character bot, Point start, int x, int y, BotMovementCapabilities capabilities) {
        var map = bot == null ? null : bot.getMap();
        if (map == null || start == null) {
            return true;
        }
        BotNavigationGraph graph =
                BotNavigationGraphProvider.peekBestGraph(map, BotMovementProfile.fromCharacter(bot));
        if (graph == null) {
            return true;
        }
        // Same platform = a plain walk, no edge chain needed - and MovementPlan.inMap answers
        // null for exactly that case (nothing to plan), so it must be checked for itself or
        // every same-platform target would read as unreachable.
        Point target = new Point(x, y);
        int from = graph.findRegionId(map, start);
        int to = graph.findRegionId(map, target);
        if (from >= 0 && from == to) {
            return true;
        }
        // Bot-aware search: the graph is shared by every class (one bake per map), so a
        // blink-less body must not read a mage's blink chain as walkable. Callers act on this -
        // LudiStages.enterDoorRoom keeps a room claim on a "reachable" door - and a phantom route
        // makes a bot hold a room it can never enter. Seedless on purpose: this is a REACHABILITY
        // question, and the per-bot route jitter would make the answer depend on which of two
        // equally-priced routes that bot happens to prefer.
        return BotNavigationManager.findPath(graph, map, start, from, to, target, capabilities) != null;
    }

    /**
     * Ensure the exact movement graph exists before quest work runs. A queued warmup is
     * taken over by this caller; only an already-started load for the same key is awaited.
     * A build failure propagates instead of falling back to heuristic movement.
     * The shared combat sweep must only peek with {@link #hasGraph}.
     */
    public static boolean ensureGraph(Character bot) {
        if (bot == null || bot.getMap() == null) {
            return false;
        }
        return BotNavigationGraphProvider.getGraph(bot.getMap(),
                BotMovementProfile.fromCharacter(bot)) != null;
    }

    /**
     * Whether the driver already has a graph for this map - exact profile, or the closest cached
     * one it would serve instead. Never starts a build.
     *
     * <p>Map-only lookup on purpose. The driver's own fallback gate is
     * {@code peekBestGraph(map, profile)}, which is "exact, else closest"; its null-check is
     * therefore exactly "is any graph indexed for this map", and this form answers that without
     * recomputing {@link BotMovementProfile} (party roster + equipped-shoe WZ lookup) four times a
     * second per bot on the shared combat sweep.
     */
    public static boolean hasGraph(Character bot) {
        if (bot == null || bot.getMap() == null) {
            return false;
        }
        return BotNavigationGraphProvider.peekGraph(bot.getMap()) != null;
    }

    /** Nearest reachable ground inside an interaction box; one peek-only graph traversal. */
    public static Point nearestReachableGround(Character bot, java.awt.Rectangle bounds) {
        return nearestReachableGround(bot, bounds, point -> true);
    }

    /**
     * Nearest reachable ground inside a box that also passes the caller's own rule. The box is a
     * spatial prefilter for callers whose legal set is not a rectangle (a shot's wedge); the
     * predicate is what decides. Candidates are filtered while walking, so the nearest LEGAL
     * surface wins rather than an illegal one closer to the bot.
     */
    public static Point nearestReachableGround(Character bot, java.awt.Rectangle bounds,
                                               java.util.function.Predicate<Point> accept) {
        MapleMap map = bot.getMap();
        Point from = bot.getPosition();
        BotNavigationGraph graph = BotNavigationGraphProvider.peekBestGraph(map, BotMovementProfile.fromCharacter(bot));
        if (graph == null) return null;
        int start = graph.findRegionId(map, from);
        if (start < 0) return null;
        BotMovementCapabilities capabilities = BotMovementCapabilities.of(bot);
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
        seen.add(start);
        queue.add(start);
        Point best = null;
        double bestSq = Double.MAX_VALUE;
        while (!queue.isEmpty()) {
            int id = queue.removeFirst();
            BotNavigationGraph.Region region = graph.getRegion(id);
            for (BotNavigationGraph.Segment segment : region.segments) {
                int left = Math.max(segment.minX, bounds.x);
                int right = Math.min(segment.maxX, bounds.x + bounds.width - 1);
                if (segment.y1 != segment.y2) {
                    double dxPerY = (double) (segment.x2 - segment.x1) / (segment.y2 - segment.y1);
                    double topX = segment.x1 + (bounds.y - segment.y1) * dxPerY;
                    double bottomX = segment.x1 + (bounds.y + bounds.height - 1 - segment.y1) * dxPerY;
                    left = Math.max(left, (int) Math.ceil(Math.min(topX, bottomX)));
                    right = Math.min(right, (int) Math.floor(Math.max(topX, bottomX)));
                }
                if (left > right) continue;
                // Inset X where space permits: a precise walk can settle up to 8px early.
                // Do not shrink Y: a platform fixes the feet's row, even at the last legal pixel.
                int inset = Math.min(8, (right - left) / 2);
                Point candidate = legalPoint(segment, Math.clamp(from.x, left + inset, right - inset),
                        left, right, accept);
                if (candidate == null) continue;
                candidate = BotPhysicsEngine.findGroundPoint(map, candidate);
                if (candidate == null || !bounds.contains(candidate) || graph.findRegionId(map, candidate) != id
                        || !accept.test(candidate)) continue;
                double cost = from.distanceSq(candidate);
                if (cost < bestSq) {
                    best = candidate;
                    bestSq = cost;
                }
            }
            for (BotNavigationGraph.Edge edge : graph.getOutgoing(id)) {
                if (!seen.contains(edge.toRegionId) && BotNavigationManager.isEdgeUsable(graph, map, edge, capabilities)) {
                    seen.add(edge.toRegionId);
                    queue.addLast(edge.toRegionId);
                }
            }
        }
        return best;
    }

    /**
     * The point of {@code segment} nearest {@code preferredX} that {@code accept} allows, searching
     * outward one pixel at a time. The box is only a prefilter for callers whose legal set is not a
     * rectangle (a shot's wedge), so the nearest x that is inside the box can still be rejected
     * while a further one on the same foothold is legal. With an always-true predicate this answers
     * the preferred x immediately, so the box-only callers are unaffected.
     */
    private static Point legalPoint(BotNavigationGraph.Segment segment, int preferredX,
                                    int left, int right, java.util.function.Predicate<Point> accept) {
        int limit = Math.max(preferredX - left, right - preferredX);
        for (int radius = 0; radius <= limit; radius++) {
            int lower = preferredX - radius;
            if (lower >= left) {
                Point point = segment.pointAt(lower);
                if (accept.test(point)) return point;
            }
            int upper = preferredX + radius;
            if (radius > 0 && upper <= right) {
                Point point = segment.pointAt(upper);
                if (accept.test(point)) return point;
            }
        }
        return null;
    }

    /**
     * The point the movement driver is currently walking to, or null when it holds no goal.
     *
     * <p>Read-only, and answers WHERE rather than merely "somewhere" like
     * {@link #hasMoveTarget}: that is what lets a caller recognise an order it issued without
     * keeping a second copy of it - a copy would go stale the moment anything else replaced the
     * order.
     */
    public static Point moveTargetOf(Character bot) {
        BotMovementState st = stateOf(bot);
        if (st == null) {
            return null;
        }
        st.lock.lock();
        try {
            return st.moveTarget == null ? null : new Point(st.moveTarget);
        } finally {
            st.lock.unlock();
        }
    }

    /**
     * Whether any living mob of {@code mobId} would touch this bot within {@code marginPx} of its
     * current position - the same body-box test the contact-damage layer runs.
     *
     * <p>Exposed for the stage-5 guard policy: "is a PAD-999 golem close enough to hit me" is a
     * geometry question about the mob's own WZ hitbox, and the hide has to be armed from it. The
     * previous policy used a fixed {@code |dy| <= 110} band, which is narrower than the golem's
     * real body: 9300013 links to 4230110, whose stand frame is {@code lt=(-67,-139) rb=(84,0)},
     * so a bot is inside its touch box from 139px above the golem's feet. The 29px band between
     * 110 and 139 was walked through unhidden.
     *
     * <p>{@code marginPx} widens the mob box horizontally so the caller can arm the hide one step
     * BEFORE contact instead of on the tick that already took the hit.
     */
    public static boolean monsterWithinTouch(Character bot, int mobId, int marginPx) {
        if (bot == null || bot.getMap() == null || bot.getPosition() == null) {
            return false;
        }
        return BotContactDamage.monsterWithinTouch(bot, mobId, marginPx);
    }

    /* Snap an arbitrary (possibly airborne) point down to the foothold it rests over, or null if there's
     * no floor below it. Lets a bot aim a move at a jumping/airborne mob's actual platform instead of its
     * raw y, so the pathfinder doesn't take a long detour to reach a mob that's really right in front. */
    public static Point groundPointBelow(MapleMap map, int x, int y) {
        return BotPhysicsEngine.findGroundPoint(map, new Point(x, y));
    }

    /* The foothold whose terrain covers x at/under y, via the same per-column indexed lookup the
     * movement engine uses — a drop-in for FootholdTree.findBelow that is 14-24x cheaper and
     * allocation-free (the host tree rebuilds a relevant list and sorts it per query). Null when
     * there is no floor below the point. Exposed so the pet follower can ground its pets without
     * paying the host tree's O(footholds) query on every 200ms tick of every pet. */
    public static Foothold footholdBelow(MapleMap map, int x, int y) {
        return BotPhysicsEngine.findBelowIndexed(map, new Point(x, y));
    }

    /**
     * The owner's own ground walk pace (px/s): Physics.img walkSpeed scaled by the bot's movement
     * profile — exactly the speed the bot engine walks it at. A follower walks at the owner's pace
     * instead of a fixed number (a Haste thief's pet keeps up). A null bot yields the base pace.
     */
    public static double walkVelocityPxs(Character bot) {
        return BotMovementProfile.fromCharacter(bot).walkVelocityPxs();
    }

    /**
     * As {@link #walkVelocityPxs(Character)}, for a follower whose walk stat is reduced by
     * {@code statReduction} points (floored at the base stat). The pet follower passes its per-index
     * offset so a pet is a touch slower than its owner at that exact amount.
     */
    public static double walkVelocityPxs(Character bot, int statReduction) {
        return followerProfile(bot, statReduction).walkVelocityPxs();
    }

    /**
     * A nearby follower's jump — vertical launch speed (px/s, positive up) and rise (px) — taken
     * from the SAME movement profile the engine drives {@code owner} with, so a follower hops
     * exactly as high as its owner can. The pet follower uses this so a platform the owner can jump
     * onto is never one its pet cannot reach: the pet's hop rises by the owner's own jump profile
     * (apex = v^2/2g), not a fixed base-stat hop.
     */
    public static JumpProfile jumpProfile(Character owner) {
        return jumpProfile(owner, 0);
    }

    /** As {@link #jumpProfile(Character)}, with the follower's jump stat reduced by
     *  {@code statReduction} points (floored at the base stat) for the pet's per-index offset. */
    public static JumpProfile jumpProfile(Character owner, int statReduction) {
        float jumpPxs = followerProfile(owner, statReduction).jumpSpeedPxs();
        int rise = (int) (jumpPxs * jumpPxs / (2.0 * MapleMovement.GRAVITY_PXS2));
        return new JumpProfile(jumpPxs, rise);
    }

    /** The owner's movement profile with both walk and jump stats reduced by {@code statReduction}
     *  (floored at the base stat) — the follower equivalent of {@link BotMovementProfile#fromCharacter}. */
    private static BotMovementProfile followerProfile(Character owner, int statReduction) {
        return BotMovementProfile.fromCharacter(owner).reducedBy(statReduction);
    }

    /**
     * A follower's swim-jump burst (px/s, up): the shared water burst scaled by the follower's own
     * SPEED stat (floored at the base stat), mirroring how the bot engine scales its bear. Without
     * this a speed-buffed owner would burst higher than its pet; the pet matches to within its
     * per-index offset.
     */
    public static double swimBurstPxs(Character owner, int statReduction) {
        return MapleMovement.SWIM_JUMP_BURST_PXS * followerProfile(owner, statReduction).speedMultiplier();
    }

    /** A follower's hop: the launch speed (px/s, up) and the rise (px) it can clear. */
    public record JumpProfile(float jumpSpeedPxs, int risePx) {
    }

    /**
     * The foothold the bot engine itself stands a character on at {@code p} — the SAME bidirectional
     * probe the bot walks with ({@link BotPhysicsEngine#findGroundFoothold}: the surface at the
     * point OR up to {@code MAX_SLOPE_UP} above / a step below, picking the closer). A ground
     * follower uses this to decide "am I standing on terrain" so it steps UP and DOWN slopes and
     * ledges. The old down-only {@link #footholdBelow} reported "no ground" on any uphill surface.
     * Null when no floor is within reach.
     */
    public static Foothold groundFoothold(MapleMap map, Point p) {
        return BotPhysicsEngine.findGroundFoothold(map, p);
    }

    /**
     * One follower tick of ground walking — the SAME integrator the bot's own ground physics runs
     * ({@link BotPhysicsEngine#simulateGroundMotion}), looped at the bot's {@code TICK_MS} so a
     * follower that is not a bot climbs and descends slopes and steps with bit-identical terrain
     * behaviour: the bidirectional snap ({@code MAX_SLOPE_UP} up / {@code MAX_SNAP_DROP} down),
     * walk-region constraint, wall block and off-edge detection. The walker sets {@code dir} toward
     * its anchor; on {@link GroundWalk#lostGround()} it has run off an edge and must fall, and a
     * wall simply stops it (the returned speed drops to 0). This replaces the old down-only probe
     * step that left a pet stuck on flat ground and bobbing on every slope.
     *
     * @param from             current foot point
     * @param foothold         the surface the walker stands on — the caller's own footing probe
     *                         (so the ground is not looked up twice per tick); {@code null} if none
     * @param dir              held direction (-1/0/+1)
     * @param carryVelocityPxs horizontal speed (px/s) carried in from the previous step
     * @param tickMs           the follower's tick length; the integrator runs {@code tickMs/TICK_MS} steps
     * @param owner            the character the follower tails — supplies the movement profile (speed stat)
     */
    public static GroundWalk walkGroundTick(MapleMap map, Point from, Foothold foothold, int dir,
                                            double carryVelocityPxs, long tickMs, Character owner) {
        return walkGroundTick(map, from, foothold, dir, carryVelocityPxs, tickMs, owner, 0);
    }

    /**
     * As {@link #walkGroundTick(MapleMap, Point, Foothold, int, double, long, Character)}, with the
     * walker's movement profile reduced by {@code statReduction} points (floored at the base stat) —
     * the pet follower's per-index speed offset, so a pet walks just slower than its owner.
     */
    public static GroundWalk walkGroundTick(MapleMap map, Point from, Foothold foothold, int dir,
                                            double carryVelocityPxs, long tickMs, Character owner,
                                            int statReduction) {
        BotMovementProfile profile = followerProfile(owner, statReduction);
        if (foothold == null) {
            return new GroundWalk(from, null, carryVelocityPxs, true);
        }
        double stepS = MapleMovement.CLIENT_STEP_MS / 1000.0;
        // Thread the fractional x and the 8ms carry across the sub-steps (like the bot's own
        // applyGroundDisplacement), so sub-pixel progress is never truncated at a tick boundary.
        double physX = from.x;
        Point pos = from;
        Foothold fh = foothold;
        double hspeed = carryVelocityPxs * stepS;
        double carryMs = 0.0;
        boolean lost = false;
        int ticks = Math.max(1, (int) Math.round(tickMs / (double) BotPhysicsEngine.cfg.TICK_MS));
        for (int i = 0; i < ticks; i++) {
            BotPhysicsEngine.GroundStepResult r = BotPhysicsEngine.simulateGroundMotion(
                    map, pos, fh, dir,
                    new BotPhysicsEngine.GroundTravelState(physX, hspeed, carryMs), profile);
            hspeed = r.state().hspeed();
            carryMs = r.state().carryMs();
            physX = r.state().physX();
            pos = r.point();
            if (r.lostGround()) {
                lost = true;
                break;
            }
            if (r.stepX() == 0) {
                break; // no progress this step (wall or converged) — nothing more will move
            }
            if (r.foothold() != null) {
                fh = r.foothold();
            }
        }
        return new GroundWalk(pos, fh, hspeed / stepS, lost);
    }

    /** Outcome of {@link #walkGroundTick}: the new foot point, the foothold under it, the new speed
     *  (px/s), and whether the walker ran off an edge (must fall). */
    public record GroundWalk(Point point, Foothold foothold, double velocityPxs, boolean lostGround) {
    }

    /** The engine's own tick length (ms) — the frame its physics integrates on. Exposed so a
     *  follower that is not a bot can sub-step its motion to the same cadence (a swim model is
     *  not step-size invariant, so a coarse step drifts from the bot's). */
    public static double botTickMs() {
        return BotPhysicsEngine.cfg.TICK_MS;
    }

    /**
     * The furthest walkable floor directly ABOVE {@code (x,y)} within {@code maxRise} px —
     * the bot's own "can I stand up there" probe (there is no findAbove on the foothold
     * tree). Used by the pet follower to decide whether an owner one platform up is
     * reachable by a hop. Null when there is none.
     */
    public static Point groundAbove(MapleMap map, int x, int y, int maxRise) {
        return BotPhysicsEngine.findGroundPointAbove(map, new Point(x, y), maxRise);
    }

    /**
     * The first terrain hit along the segment {@code from -> to}, using the same
     * per-pixel sweep the bot's own airborne physics resolves with (walls, ceilings and
     * landings). Exposed so the pet follower can arc a pet with the identical collision
     * behaviour instead of a single-point {@link #footholdBelow} probe (which tunnels
     * through slopes and thin platforms). Returns null when the segment is clear.
     */
    public static AirHit sweepAir(MapleMap map, Point from, Point to) {
        BotPhysicsEngine.AirCollision hit = BotPhysicsEngine.resolveAirCollision(map, from, to);
        if (hit.type() == BotPhysicsEngine.AirCollisionType.NONE) {
            return null;
        }
        return new AirHit(hit.point(), hit.foothold(), hit.type() == BotPhysicsEngine.AirCollisionType.LAND);
    }

    /** Outcome of {@link #sweepAir}: where the segment stopped, the foothold (if a floor) and whether it landed. */
    public record AirHit(Point point, Foothold foothold, boolean landing) {
    }

    /* Map ids reachable from fromMapId within maxHops over WALKABLE portals plus curated scripted warps
     * (e.g. the Kerning subway entrance), so subway-style training maps are discoverable. Excludes the
     * start map and taxi/ferry hops (keeps discovery town-local). Triggers the one-time world-graph build
     * on first call. */
    public static List<Integer> mapsWithinHops(int fromMapId, int maxHops) {
        return new java.util.ArrayList<>(mapsWithinHopsByDepth(fromMapId, maxHops).keySet());
    }

    /* As mapsWithinHops, but returns each reachable map mapped to its hop distance from fromMapId (1 =
     * adjacent). Insertion order is BFS order. Lets callers weight maps by how far out they are. */
    public static java.util.Map<Integer, Integer> mapsWithinHopsByDepth(int fromMapId, int maxHops) {
        java.util.LinkedHashMap<Integer, Integer> out = new java.util.LinkedHashMap<>();
        if (maxHops <= 0) {
            return out;
        }
        java.util.Map<Integer, int[]> g = GCWorldGraph.get();
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        java.util.ArrayDeque<Integer> frontier = new java.util.ArrayDeque<>();
        seen.add(fromMapId);
        frontier.add(fromMapId);
        int depth = 0;
        while (!frontier.isEmpty() && depth < maxHops) {
            depth++;
            for (int level = frontier.size(); level > 0; level--) {
                int current = frontier.poll();
                for (int next : g.getOrDefault(current, new int[0])) {
                    if (seen.add(next)) {
                        out.put(next, depth);
                        frontier.add(next);
                    }
                }
                // curated scripted warps (subway entrance, etc.) — a local hop, unlike taxi/ferry
                for (int next : soloMapling.ArtificialPlayer.BotTravelSystem.BotScriptedWarp.destinations(current)) {
                    if (seen.add(next)) {
                        out.put(next, depth);
                        frontier.add(next);
                    }
                }
            }
        }
        return out;
    }

    // ── LOD measurement tooling (M0) ────────────────────────────────────────

    /* Human-readable snapshot of the current dynamic-movement load (lines to drop to the GM). */
    public static List<String> lodStats() {
        return LodMetrics.stats();
    }

    /* Enable dynamic movement (+ idle fidget) on up to n idle bots to generate load. */
    public static int lodLoad(int n) {
        return LodMetrics.load(n);
    }

    /* Release every bot enabled by .lodLoad(int). */
    public static int lodUnload() {
        return LodMetrics.unload();
    }

    // ── Diagnostics (Phase-2 gate) ──────────────────────────────────────────

    /*
     * Force-bake the nav graph for the bot's current map (using its movement profile) and return
     * a human-readable summary of region / edge / rope counts. This is the "no hardcoded paths"
     * proof point — it exercises the WZ geometry load + physics-simulation edge discovery.
     */
    public static String bakeReport(Character bot) {
        if (bot == null || bot.getMap() == null) {
            return "GCMove: no map.";
        }
        BotMovementProfile profile = BotMovementProfile.fromCharacter(bot);
        long startedAt = System.nanoTime();
        BotNavigationGraph g = BotNavigationGraphProvider.rebuildGraph(bot.getMap(), profile);
        long ms = (System.nanoTime() - startedAt) / 1_000_000L;
        if (g == null) {
            return "GCMove: bake FAILED for map " + bot.getMapId();
        }
        int regions = g.regions.size();
        int walk = 0, jump = 0, drop = 0, climb = 0, portal = 0, teleport = 0, total = 0;
        for (List<BotNavigationGraph.Edge> edges : g.outgoingByRegionId.values()) {
            for (BotNavigationGraph.Edge e : edges) {
                total++;
                switch (e.type) {
                    case WALK -> walk++;
                    case JUMP -> jump++;
                    case DROP -> drop++;
                    case CLIMB -> climb++;
                    case PORTAL -> portal++;
                    case TELEPORT -> teleport++;
                }
            }
        }
        int ropes = bot.getMap().getRopes().size();
        return String.format(
                "GCMove bake map %d in %dms: regions=%d ropes=%d edges=%d "
                        + "(walk=%d jump=%d drop=%d climb=%d portal=%d teleport=%d)",
                bot.getMapId(), ms, regions, ropes, total, walk, jump, drop, climb, portal, teleport);
    }

    // Diagnostic for the widened rope top-exit probe. Iterates the player's map ropes, runs the
    // shared BotPhysicsEngine.findTopExitLanding, and compares against the old strict probe
    // (exactly rope.x, topY-3..topY+climbStep+2). For each rope prints x/topY/bottomY, ladder-or-rope,
    // the new landing Y (or none), old vs new pass, and which failure mode the old probe would hit.
    // Feeds tolerance calibration (TOP_EXIT_UP_TOL/DOWN_TOL/X_TOL) against real WZ geometry.
    private static final int ROPECHECK_MAX_LINES = 40;

    public static List<String> ropeCheckReport(Character player) {
        List<String> out = new ArrayList<>();
        if (player == null || player.getMap() == null) {
            out.add("GCMove ropecheck: no map.");
            return out;
        }
        MapleMap map = player.getMap();
        List<Rope> ropes = map.getRopes();
        int oldStrictBand = BotPhysicsEngine.climbStepPerTick() + 2; // topY+this was the old accept ceiling
        out.add("=== !gcmove ropecheck map " + player.getMapId() + " (" + ropes.size() + " ropes) ===");
        out.add(String.format("tol: up=%d down=%d x=%d (old band: rope.x, topY-3..topY+%d)",
                BotPhysicsEngine.TOP_EXIT_UP_TOL, BotPhysicsEngine.TOP_EXIT_DOWN_TOL,
                BotPhysicsEngine.TOP_EXIT_X_TOL, oldStrictBand));

        int oldPassCount = 0, newPassCount = 0, recovered = 0, stillFail = 0;
        int shown = 0;
        for (Rope rope : ropes) {
            int topY = rope.topY();
            Point oldGround = BotPhysicsEngine.pointBelowIndexed(map, new Point(rope.x(), topY - 3));
            boolean oldPass = oldGround != null && oldGround.y <= topY + oldStrictBand;
            Point newLanding = BotPhysicsEngine.findTopExitLanding(map, rope);
            boolean newPass = newLanding != null;

            if (oldPass) oldPassCount++;
            if (newPass) newPassCount++;
            if (!oldPass && newPass) recovered++;
            if (!oldPass && !newPass) stillFail++;

            if (shown < ROPECHECK_MAX_LINES) {
                String verdict;
                if (oldPass) {
                    verdict = "OK";
                } else if (!newPass) {
                    verdict = "STILL-FAIL (no foothold in widened band)";
                } else if (newLanding.x != rope.x()) {
                    verdict = "recovered FM-3 (off-axis dx=" + (newLanding.x - rope.x()) + ")";
                } else if (newLanding.y < topY) {
                    verdict = "recovered FM-2 (above top by " + (topY - newLanding.y) + ")";
                } else {
                    verdict = "recovered FM-1 (below top by " + (newLanding.y - topY) + ")";
                }
                out.add(String.format("  x=%d topY=%d botY=%d %s | new landY=%s | old=%s -> %s",
                        rope.x(), topY, rope.bottomY(), rope.isLadder() ? "ladder" : "rope",
                        newPass ? String.valueOf(newLanding.y) : "none",
                        oldPass ? "pass" : "fail", verdict));
                shown++;
            }
        }
        if (shown < ropes.size()) {
            out.add("  ... " + (ropes.size() - shown) + " more (capped at " + ROPECHECK_MAX_LINES + ")");
        }
        out.add(String.format("summary: old-pass=%d new-pass=%d recovered=%d still-fail=%d",
                oldPassCount, newPassCount, recovered, stillFail));
        return out;
    }

    // ── Internal driver callback ────────────────────────────────────────────

    // Release the failed order before notifying its owner, which may immediately choose another.
    static void abandonMove(BotMovementState entry) {
        // An abandoned climber would otherwise aim at its own position and hang indefinitely.
        if (entry.climbing) BotMovementManager.dismountTowardGround(entry);
        entry.moveTarget = null;
        entry.moveTargetPrecise = false;
        entry.moveTargetTracking = false;
        entry.moveBestDist = Integer.MAX_VALUE;
        entry.moveProgressGoal = null;
        entry.navProgressBestDist = Integer.MAX_VALUE;
        BotMovementManager.clearNavigationState(entry);
        ARRIVAL_CALLBACKS.remove(entry.bot.getId());
        Runnable cb = FAILURE_CALLBACKS.remove(entry.bot.getId());
        if (cb != null) cb.run();
    }

    static void fireArrival(BotMovementState entry) {
        if (entry == null || entry.bot == null) {
            return;
        }
        FAILURE_CALLBACKS.remove(entry.bot.getId());
        Runnable cb = ARRIVAL_CALLBACKS.remove(entry.bot.getId());
        if (cb != null) {
            try {
                cb.run();
            } catch (Throwable ignored) {
                // callback errors must not kill the tick
            }
        }
    }
}
