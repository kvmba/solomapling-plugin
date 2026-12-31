package soloMapling.ArtificialPlayer.PartyQuest;

import org.gms.client.Character;
import org.gms.net.server.world.Party;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.life.Monster;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import org.gms.server.life.NPC;
import org.gms.constants.id.ItemId;
import org.gms.constants.inventory.ItemConstants;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.manipulator.InventoryManipulator;
import org.gms.scripting.npc.NPCScriptManager;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotMesoBomb;
import soloMapling.ArtificialPlayer.BotClientBinding;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotGrindSystem.CombatSpacing;
import soloMapling.ArtificialPlayer.BotGrindSystem.MovementStyle;
import soloMapling.ArtificialPlayer.BotGrindSystem.MovementStylePolicy;
import soloMapling.ArtificialPlayer.BotGrindSystem.SpotFinder;
import soloMapling.ArtificialPlayer.BotLogic;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.ArtificialPlayer.BotTypes.Ariant.AriantPqData;
import soloMapling.ArtificialPlayer.BotTypes.Balrog.BalrogPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ellin.EllinPqData;
import soloMapling.ArtificialPlayer.BotTypes.Holiday.HolidayPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiStages;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQBot;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQConstants;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePqData;
import soloMapling.ArtificialPlayer.BotTypes.Pyramid.PyramidPqData;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.MapVFX.CustomReactor;
import soloMapling.server.ExecutorServiceManager;

import static soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement.movementNowMs;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static soloMapling.ArtificialPlayer.BotHelpers.blockingSleep;
import static soloMapling.ArtificialPlayer.BotHelpers.isBot;

/**
 * The things a party-quest bot has to be able to do, in one place: read the instance's
 * stage flags, move within the instance, hit reactors, hand items over, hold a spot, kill
 * for drops, and talk to the NPC that advances the stage.
 *
 * <p>Each quest's bot is expected to be a state machine over these calls only. Anything a
 * quest needs that is not here is a sign the capability is missing rather than that the
 * quest should reach into the engine directly - the engine details that bite (instance
 * maps versus channel maps, the NPC click throttle, single-stack item triggers, the
 * distinction between an attack animation and an attack that lands) are handled once, here.
 *
 * <p>All methods are no-ops on a null bot or a bot with no map, and read like ordinary
 * calls at the call site; a quest's state machine should never have to guard them.
 */
public final class PqActions {

    private PqActions() {
    }

    /** Keep even unobserved quest members responsive without moving the whole party in lockstep. */
    public static long inRunDelayMs() {
        return ThreadLocalRandom.current().nextLong(2_000, 3_501);
    }

    // =========================================================================
    // N1 - instance state
    // =========================================================================

    /**
     * An integer stage flag from the running instance, or {@code fallback} when the bot is
     * not in an instance at all.
     *
     * <p>Quests key their progress on these ({@code statusStg0}, {@code 2stageclear},
     * {@code stg2Property} ...), and reading them is how a bot learns what a stage wants
     * without guessing - several puzzles publish their own answer this way.
     */
    public static int readEimInt(Character bot, String key, int fallback) {
        EventInstanceManager eim = instanceOf(bot);
        return eim == null ? fallback : eim.getIntProperty(key);
    }

    public static String readEimString(Character bot, String key) {
        EventInstanceManager eim = instanceOf(bot);
        return eim == null ? null : eim.getProperty(key);
    }

    public static boolean inInstance(Character bot) {
        return instanceOf(bot) != null;
    }

    private static EventInstanceManager instanceOf(Character bot) {
        return bot == null ? null : bot.getEventInstance();
    }

    /**
     * What a placement puzzle's own check would see right now: the per-area body counts that a
     * script builds as {@code objset}, and its {@code playersOnCombo} total.
     *
     * <p>The scripts' rule, quirks included on purpose: they walk the areas in map order, stop at
     * the first containing rectangle and increment that area's count; and they do not check that
     * a player is on this map at all. Reproducing the rule exactly is what makes "the pattern
     * that was just judged" answerable without reading the answer.
     *
     * <p>{@code pattern} packs one 4-bit nibble per area ({@code area i -> bits 4i..4i+3}), so it
     * describes both mask puzzles (every nibble 0 or 1) and count puzzles (Amoria's rope stages)
     * with one value. {@code bodies} is the script's total, which can differ from the number of
     * occupied areas when two people share one.
     */
    public record Pattern(long pattern, int bodies) {
    }

    /** How many bodies a packed pattern names in total. */
    public static int bodiesOf(long pattern) {
        int total = 0;
        for (; pattern != 0; pattern >>>= 4) {
            total += (int) (pattern & 0xF);
        }
        return total;
    }

    public static Pattern observedPattern(List<Point> positions, List<java.awt.Rectangle> areas) {
        long pattern = 0;
        int bodies = 0;
        for (Point position : positions) {
            int area = areaOf(position, areas);
            if (area >= 0) {
                int shift = area * 4;
                if (shift < Long.SIZE - 4) pattern += 1L << shift;
                bodies++;
            }
        }
        return new Pattern(pattern, bodies);
    }

    static int areaOf(Point position, List<java.awt.Rectangle> areas) {
        if (position == null) return -1;
        for (int i = 0; i < areas.size(); i++) {
            var area = areas.get(i);
            if (area != null && area.contains(position)) return i;
        }
        return -1;
    }

    // =========================================================================
    // N2 - movement inside the instance
    // =========================================================================

    /**
     * Warp to a map <em>within the bot's instance</em>.
     *
     * <p>The channel's map factory returns the shared, non-instanced copy of a map id, so
     * using it inside a party quest drops the bot into another instance's rooms. The
     * instance manager is the only thing that can hand back the right copy.
     */
    public static boolean warpWithinInstance(Character bot, int mapId, int portal) {
        EventInstanceManager eim = instanceOf(bot);
        if (eim == null) {
            return false;
        }
        MapleMap target = eim.getMapInstance(mapId);
        if (target == null) {
            return false;
        }
        GCMovement.changeMap(bot, target, target.getPortal(portal));
        return true;
    }

    /**
     * Walk to a point and block until the bot has arrived, so a position check right after
     * sees it (and so an item thrown at {@code target} lands where the bot is standing).
     *
     * <p>Runs on the dynamic engine ({@link GCMovement}), not the recorded-path engine:
     * the recordings were captured from a Haste-speed player and replayed at 1:1, so every
     * quest bot walked ~40% faster than a real one - and only the handful of quests that
     * happened to have recordings could move at all. The dynamic engine derives the route
     * from the map's own WZ terrain, so it works on any map and walks at the bot's real
     * speed stat.
     *
     * <p>Blocks the calling (virtual) thread until arrival or a deadline, the same
     * synchronous contract the old recorded walk had. A bot that cannot path there (no
     * baked graph yet, an unreachable point) is left where it is and the caller simply
     * retries on its next tick. Returns true only while still on this map and at the target;
     * reaching the wait deadline is NOT arrival.
     */
    public static boolean walkTo(Character bot, Point target) {
        return walkTo(bot, target, null, null);
    }

    private static boolean walkTo(Character bot, Point target, Portal portal, Runnable onAbandon) {
        if (bot == null || target == null || bot.getMap() == null) {
            return false;
        }
        MapleMap map = bot.getMap();
        boolean portalWalk = portal != null;
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        java.util.concurrent.CountDownLatch arrived;
        StageWalkShield shield;
        synchronized (control) {
            // A gate already underfoot won't issue a move to replace a pending idle step.
            control.endWait(bot);
            Point here = bot.getPosition();
            if (withinWalkReach(here, target, portalWalk)) {
                if (portalWalk) {
                    stopOwnChaseGoal(bot, control);
                    clearReactorBeat(bot.getId());
                    armStageWalkShield(bot, portal);
                }
                // Reaching this point must not cancel an unrelated, newer move.
                GCMovement.stopIfTarget(bot, target);
                return true;
            }
            arrived = new java.util.concurrent.CountDownLatch(1);
            clearReactorBeat(bot.getId()); // stage walking supersedes box work
            shield = armStageWalkShield(bot, portal);
            GCMovement.move(bot, target.x, target.y, () -> {
                // A door walk still owns the bot after landing, until the macro tick enters it.
                if (!portalWalk) stageWalkShieldUntilByBot.remove(bot.getId(), shield);
                arrived.countDown();
                nudgeStageTick(bot); // arrival is the event the FSM waits on - wake it (debounced)
            }, () -> {
                stageWalkShieldUntilByBot.remove(bot.getId(), shield);
                if (onAbandon != null) {
                    onAbandon.run();
                    nudgeStageTick(bot);
                }
            });
        }
        // Bounded block: the tick waits for the walk to land, but never longer than one slow
        // cadence. A bot-only room's ticks are 36-48s apart, and a full-length block there is
        // what froze pure-bot parties standing still between macro ticks (the LPQ "stand
        // still, then snap back" report). Past the cap the walk keeps running on its own;
        // the tick moves on and position checks retry on the next one (the pre-existing
        // no-pathing behaviour).
        long deadline = movementNowMs() + WALK_BLOCK_CAP_MS;
        boolean arrivedFlag = false;
        try {
            // Under a virtual clock nobody advances movementNowMs() unless the simulation itself
            // ticks, so this wait must not spend real time at all: a spin (or even one await) would
            // burn the caller's thread for the whole cap and make every sim that walks to a spot pay
            // 1.2s per call - measured, that is what slowed the suite down again. The sim's own tick
            // driver moves the bot in that mode, so the walk simply keeps running and the tick moves
            // on, exactly like a walk that outlives the cap in production.
            while (!GCMovement.isVirtualClock() && movementNowMs() < deadline) {
                if (arrived.await(50, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    arrivedFlag = true;
                    break;
                }
                if (!GCMovement.isMoving(bot)) {
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // A live stage walk owns steering beyond the short blocking window. The driver's
        // actual no-progress abandonment, not the caller's wait deadline, ends that ownership.
        Point pos = bot.getPosition();
        boolean atTarget = bot.getMap() == map && pos != null && withinWalkReach(pos, target, portalWalk);
        if ((!portalWalk || !atTarget) && walkShieldReleases(arrivedFlag, GCMovement.isMoving(bot))) {
            stageWalkShieldUntilByBot.remove(bot.getId(), shield);
        }
        return atTarget;
    }

    /** Report an abandoned route, not a walk still in flight when the blocking wait ends. */
    public static boolean walkTo(Character bot, Point target, Runnable onAbandon) {
        return walkTo(bot, target, null, onAbandon);
    }

    private static boolean withinWalkReach(Point pos, Point target, boolean portal) {
        return portal ? GCMovement.withinArrivalBox(pos, target)
                : Math.abs(pos.x - target.x) <= ARRIVAL_EPS_PX
                && Math.abs(pos.y - target.y) <= ARRIVAL_EPS_PX;
    }

    /**
     * The pickup walk: a bare driver move to a drop, plus the arrival nudge. Deliberately NOT
     * {@link #walkTo} - a pickup may fire from the combat beat's flow (seekAndAttack callers),
     * where the stage-walk shield would black out the fight and the bounded block would freeze
     * the tick behind a 260-400px walk. The nudge is the whole point: it re-runs the owning
     * stage sweep promptly on arrival (decisive in a bot-only room whose macro ticks are
     * 36-48s apart), and that re-run picks the drop up close or re-arms this walk for the
     * next out-of-reach one. Callers only reach here with the drop already past
     * {@link #PICKUP_REACH_SQ}, so no arrival re-check is needed.
     */
    private static void walkForPickup(Character bot, MapItem drop) {
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            if (!movementShielded(bot.getId()) && !reactorBeatArmed(bot)) {
                if (control.pickupMap != bot.getMap()) {
                    control.pickupMap = bot.getMap();
                    control.failedPickups.clear();
                }
                Point at = drop.getPosition();
                GCMovement.move(bot, at.x, at.y, () -> nudgeStageTick(bot),
                        () -> control.failedPickups.add(drop));
            }
        }
    }

    /** Claim before issuing a floor-loot walk. Owner-addressed reclaim uses walkForPickup directly. */
    private static boolean walkForFloorDrop(Character bot, MapleMap room, MapItem drop, double reachSq) {
        SeekState state = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (state) {
            if (bot.getMap() != room || movementShielded(bot.getId()) || reactorBeatArmed(bot)) return false;
            MapItem target = liveLootTarget(bot, bot.getPosition(), state);
            if (target != null) return target == drop;
            releaseLootWalk(state);
            LootClaim claim = claimFloorDrop(bot, room, drop);
            if (claim == null) return false;
            state.lootWalk = new LootWalk(room, drop, reachSq, claim);
            try {
                walkForPickup(bot, drop);
                return true;
            } finally {
                claim.dispatching = false;
            }
        }
    }

    /**
     * Whether {@link #walkTo} must release the stage-walk shield when it stops waiting: only when
     * nothing is left to shield — the walk landed ({@code arrived}) or the engine gave it up. A
     * walk still in flight past the wait window keeps its shield.
     */
    static boolean walkShieldReleases(boolean arrived, boolean engineStillMoving) {
        return arrived || !engineStillMoving;
    }

    /**
     * How long a {@link #walkTo} may block its tick. A normal in-room walk lands well inside
     * it (the arrival callback ends the wait early); the sweep shares this thread family, so
     * a wedged walk must cost one short cap rather than a wedged combat beat everywhere.
     */
    private static final long WALK_BLOCK_CAP_MS = 1_200;

    // Stage-walk shield: the macro tick's walks (portal following, puzzle holds) must not be
    // re-targeted by the 250ms combat beat, which would yank the walk at a mob and oscillate
    // the bot between its goal and the fight. Stage walks arm a shield that outlives the
    // blocking window. Door walks also hold the landing until the script runs or the shield
    // expires; the combat beat skips only chase steering, not swings.
    private static final long STAGE_WALK_SHIELD_MS = 8_000;
    private record StageWalkShield(Character bot, MapleMap map, long until, Portal portal, int offeringItemId, Point goal) {}
    private static final Map<Integer, StageWalkShield> stageWalkShieldUntilByBot = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether the combat beat must leave this bot's movement alone right now. */
    public static boolean movementShielded(int botId) {
        return liveStageWalk(botId) != null;
    }

    private static StageWalkShield liveStageWalk(int botId) {
        StageWalkShield shield = stageWalkShieldUntilByBot.get(botId);
        if (shield != null && (shield.bot().getMap() != shield.map()
                || (movementNowMs() >= shield.until() && !GCMovement.hasMoveTarget(shield.bot())))) {
            stageWalkShieldUntilByBot.remove(botId, shield);
            return null;
        }
        return shield;
    }

    private static StageWalkShield armStageWalkShield(Character bot) {
        return armStageWalkShield(bot, null);
    }

    private static StageWalkShield armStageWalkShield(Character bot, Portal portal) {
        return armStageWalkShield(bot, portal, 0, null);
    }

    private static StageWalkShield armStageWalkShield(Character bot, Portal portal, int offeringItemId, Point goal) {
        StageWalkShield shield = new StageWalkShield(
                bot, bot.getMap(), movementNowMs() + STAGE_WALK_SHIELD_MS, portal, offeringItemId, goal);
        stageWalkShieldUntilByBot.put(bot.getId(), shield);
        return shield;
    }

    /**
     * Walk so the bot ends up standing on the floor <em>under</em> an airborne point.
     *
     * <p>Some quest targets are not on the ground - Orbis's cloud reactors float above a
     * platform and the bot interacts with them from below. The recorded engine had a bespoke
     * "aerial path" for this; on the dynamic engine the equivalent is to resolve the ground
     * the terrain puts under that X and walk to it. The caller drives the vertical step
     * (jump/attack) separately, as it always did.
     */
    public static void walkUnder(Character bot, Point aerialTarget) {
        if (bot == null || aerialTarget == null || bot.getMap() == null) {
            return;
        }
        Point ground = GCMovement.groundPointBelow(bot.getMap(), aerialTarget.x, aerialTarget.y);
        walkTo(bot, ground != null ? ground : aerialTarget);
    }

    /** The approach outcome for a box the bot is walking to. */
    public enum Approach { IN_POSITION, TRAVELLING, STUCK }

    private static final class ApproachAttempt {
        final MapleMap map;
        final Point target;
        final java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();

        ApproachAttempt(MapleMap map, Point target) {
            this.map = map;
            this.target = new Point(target);
        }
    }
    /** Two actual no-progress abandonments mark this approach as failed. */
    private static final int STUCK_RETRIES = 2;

    /**
     * Approach the floor under an airborne target: points the movement engine at it and
     * returns at once. IN_POSITION when the bot is ALREADY on the target's platform (|dx|
     * and |dy| within the approach box); TRAVELLING while the walk is in flight; STUCK once
     * the same target has outlived two no-progress abandon cycles - the caller should drop
     * this target and try another (the engine's planned edge to it is dead, retrying only
     * replays the failure; a different box is reached by a different edge).
     *
     * <p>The caller must only strike the target on IN_POSITION. A reactor hit has no
     * server-side reach check, so firing it from across the room reads as hitting through
     * walls; the honest shot needs the bot standing beside it.
     */
    public static Approach approachUnder(Character bot, Point aerialTarget) {
        return approachUnder(bot, aerialTarget, 0);
    }

    private static Approach approachUnder(Character bot, Point aerialTarget, int offeringItemId) {
        if (bot == null || aerialTarget == null || bot.getMap() == null) {
            return Approach.STUCK;
        }
        Point ground = GCMovement.groundPointBelow(bot.getMap(), aerialTarget.x, aerialTarget.y);
        Point to = ground != null ? ground : aerialTarget;
        return approachTo(bot, to, to, null, offeringItemId);
    }

    private static Approach approachTo(Character bot, Point floor, Point steering, Rectangle interactionArea) {
        return approachTo(bot, floor, steering, interactionArea, 0);
    }

    private static Approach approachTo(Character bot, Point floor, Point steering, Rectangle interactionArea, int offeringItemId) {
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            Point pos = bot.getPosition();
            if ((interactionArea == null || interactionArea.contains(pos)) && atApproachFloor(bot, pos, floor)) {
                if (!movementShielded(bot.getId())) GCMovement.stop(bot);
                control.approach = null;
                return Approach.IN_POSITION;
            }
            ApproachAttempt attempt = control.approach;
            boolean changed = attempt == null || attempt.map != bot.getMap() || !attempt.target.equals(floor);
            if (changed) {
                attempt = new ApproachAttempt(bot.getMap(), floor);
                control.approach = attempt;
            }
            if (attempt.failures.get() >= STUCK_RETRIES) {
                // Keep the verdict until the stage selects a different target. The combat
                // beat may observe failure first; clearing it here would hide it from rotation.
                return Approach.STUCK;
            }
            if (!movementShielded(bot.getId()) && (changed || !GCMovement.hasMoveTarget(bot))) {
                // Only the driver's actual abandonment counts, never a poll, cancellation or rope pose.
                ApproachAttempt issued = attempt;
                StageWalkShield shield = reactorBeatArmed(bot) ? null : armStageWalkShield(bot, null, offeringItemId, steering);
                GCMovement.move(bot, steering.x, steering.y, () -> {
                    if (shield != null) stageWalkShieldUntilByBot.remove(bot.getId(), shield);
                    nudgeStageTick(bot);
                }, () -> {
                    if (shield != null) stageWalkShieldUntilByBot.remove(bot.getId(), shield);
                    issued.failures.incrementAndGet();
                });
            }
            return Approach.TRAVELLING;
        }
    }

    /** Striking box on the same platform: the approach box around its floor point. */
    private static final int APPROACH_X = 90;
    private static final int APPROACH_Y = 70;
    private static final int CLOUD_WALK_MARGIN_PX = 12; // GCMovement.withinArrivalBox

    private static boolean withinApproachBox(Point pos, Point target) {
        return Math.abs(pos.x - target.x) <= APPROACH_X && Math.abs(pos.y - target.y) <= APPROACH_Y;
    }

    private static boolean atApproachFloor(Character bot, Point pos, Point floor) {
        if (!withinApproachBox(pos, floor) || !GCMovement.isSettled(bot)) return false;
        int currentRegion = GCMovement.peekRegionIdAt(bot.getMap(), pos.x, pos.y);
        if (currentRegion != GCMovement.UNBAKED_REGION) {
            return currentRegion >= 0
                    && currentRegion == GCMovement.peekRegionIdAt(bot.getMap(), floor.x, floor.y);
        }
        // Before the graph warms, only the same foothold proves arrival. Pixel proximity
        // alone accepts the shelf 65px above LPQ box9 and cancels its descent.
        var standing = GCMovement.groundFoothold(bot.getMap(), pos);
        var target = GCMovement.groundFoothold(bot.getMap(), floor);
        return standing != null && target != null && standing.getId() == target.getId();
    }

    /**
     * Approach the floor under an aerial target when that floor is BELOW the bot, walking
     * whatever edge chain the map offers (walk-off / down-jump / rope descend).
     *
     * <p>{@link #approachUnder} answers IN_POSITION once the bot is within its box of the
     * target's floor point, which is exactly the box the bot already stands in when it began
     * ABOVE that floor - so a bot on a platform with its box below at the bottom of a tower
     * reads as "in position" and stands still, one room short of the fight (the LPQ stage-2
     * "bots broke the first box and stopped" report: the nearest remaining box hangs 335px
     * straight down, out of jump reach, over one-way ledges).
     *
     * <p>The fix reads the nav graph: when the target floor is lower than the bot, the goal
     * handed to the driver is the raw aerial point itself (a region the bot is not standing
     * in), so the planner must produce an edge chain down - and the executor walks it (v59+
     * graphs mint rope-descend / uncapped down-jump / walk-off edges; GRAPH_VERSION 64's
     * deep-drop escape hatch covers the tower's last shaft). A graph that cannot (or a point
     * with no floor under it) falls back to the plain approach. STUCK propagates, so the
     * rotate-on-stuck callers try a different box instead of replaying a dead edge.
     */
    public static Approach descendToFloorAerialTarget(Character bot, Point aerialTarget) {
        if (bot == null || aerialTarget == null || bot.getMap() == null) {
            return Approach.STUCK;
        }
        Point ground = GCMovement.groundPointBelow(bot.getMap(), aerialTarget.x, aerialTarget.y);
        return approachReactorFloor(bot, aerialTarget, ground != null ? ground : aerialTarget);
    }

    private static Approach approachReactorFloor(Character bot, Point target, Point floor) {
        return approachTo(bot, floor, descendNeedsFloor(bot.getPosition(), floor) ? target : floor, null);
    }

    /**
     * Whether the floor under an aerial target needs a DESCENT to reach: the floor exists and
     * sits clearly below the bot. Pure so the LPQ tower numbers are unit-testable without a
     * map ({@code groundUnderTarget} is what {@link GCMovement#groundPointBelow} resolved).
     */
    static boolean descendNeedsFloor(Point botPos, Point groundUnderTarget) {
        return groundUnderTarget != null && botPos != null
                && groundUnderTarget.y > botPos.y + APPROACH_Y;
    }

    /** Walking and script entry agree on where the bot can actually stand at the door. */
    public static boolean walkToPortal(Character bot, Portal portal) {
        return walkToPortal(bot, portal, null);
    }

    /** Report the driver's actual abandonment, not the expiry of the stage's blocking wait. */
    public static boolean walkToPortal(Character bot, Portal portal, Runnable onAbandon) {
        return portal.getPortalStatus()
                && walkTo(bot, GCMovement.portalApproachPoint(bot.getMap(), portal), portal, onAbandon);
    }

    public static void walkThroughPortal(Character bot, Portal portal) {
        if (walkToPortal(bot, portal)) {
            enterPortal(bot, portal);
        }
    }

    /** Finish a stage-owned door walk before room work can mistake its shield for a pickup. */
    public static boolean resumePortalWalk(Character bot) {
        int botId = bot.getId();
        StageWalkShield shield = liveStageWalk(botId);
        if (shield == null || shield.bot() != bot || shield.portal() == null) return false;
        Portal portal = shield.portal();
        if (!portal.getPortalStatus()) {
            stageWalkShieldUntilByBot.remove(botId, shield);
            return false;
        }
        Point approach = GCMovement.portalApproachPoint(shield.map(), portal);
        if (!approach.equals(GCMovement.moveTargetOf(bot)) || withinWalkReach(bot.getPosition(), approach, true)) {
            walkThroughPortal(bot, portal);
        }
        return true;
    }

    // =========================================================================
    // N3 - reactors
    // =========================================================================

    /** Approach and hit through the engine's state walk; false when no strike was made. */
    public static boolean hitReactor(Character bot, int reactorOid) {
        if (bot == null) return false;
        MapleMap map = bot.getMap();
        return approachReactor(bot, map, reactorOid, true, false) == Approach.IN_POSITION
                && swingAtReactor(bot, map, reactorOid);
    }

    /** Strike only when already beside the reactor; never issue a walk, stop, or stage shield. */
    public static boolean hitReactorIfInReach(Character bot, int reactorOid) {
        return hitReactorIfInReach(bot, reactorOid, null);
    }

    /** A wall-mounted reactor may have its standing floor beside, rather than under, its own X. */
    public static boolean hitReactorIfInReach(Character bot, int reactorOid, Point approachFloor) {
        if (bot == null) return false;
        MapleMap map = bot.getMap();
        if (map == null) return false;
        Reactor reactor = map.getReactorByOid(reactorOid);
        if (!isStrikeable(reactor)) return false;
        Point reactorPos = reactor.getPosition();
        Point here = bot.getPosition();
        if (approachFloor != null && !withinApproachBox(here, reactorPos)) return false;
        return atApproachFloor(bot, here, approachFloor == null ? reactorPos : approachFloor)
                && swingAtReactor(bot, map, reactorOid);
    }

    private static boolean swingAtReactor(Character bot, MapleMap map, int oid) {
        if (bot.getMap() != map) return false;
        Reactor reactor = map.getReactorByOid(oid);
        if (!isStrikeable(reactor)) return false;
        Point cloud = isOrbisCloud(map, reactor) ? reactor.getPosition() : null;
        if (cloud != null && !withinApproachBox(bot.getPosition(), cloud)) return false;
        // The animation and the hit are separate operations. A warp during the swing
        // must not resolve this OID against the new room.
        if (!BotAttack.basicSwing(bot) || bot.getMap() != map || !isStrikeable(map.getReactorByOid(oid))
                || (cloud != null && !withinApproachBox(bot.getPosition(), cloud))) return false;
        CustomReactor.hitReactorWithScript(map, oid, bot);
        return true;
    }

    private static boolean isOrbisCloud(MapleMap map, Reactor reactor) {
        return map.getId() == OPQConstants.OPQ_STAGE_1 && reactor.getId() == OPQConstants.STAGE_1_CLOUD_REACTOR_ID;
    }

    /**
     * Every strikeable reactor on the map with this data id, as oids. Quest stages scatter several
     * boxes of the same id across the room (LPQ stage 2's eleven pass boxes share 2202003), so
     * the first-oid lookup cannot reach them all.
     *
     * <p>The filter is the engine's own {@code isActive} - alive AND with a further state to
     * walk - not merely {@code isAlive}: on this host a fully broken box is never removed from
     * the map (its {@code reactorTime} is negative, so the break path skips destroyReactor) and
     * stays {@code alive=true} in its terminal state forever. A broken box must not read as a
     * candidate, or the bot walks back to the shell it just emptied and stands there swinging
     * at nothing.
     */
    public static java.util.List<Integer> findAllReactorOids(Character bot, int dataId) {
        if (bot == null || bot.getMap() == null) {
            return List.of();
        }
        return bot.getMap().getAllReactors().stream()
                .filter(r -> r.getId() == dataId && isStrikeable(r))
                .mapToInt(Reactor::getObjectId)
                .boxed().toList();
    }

    /**
     * Reactor oid by data id, or -1. Quests name reactors by data id ("stone4" and friends).
     *
     * <p>Filtered on the engine's own {@code isActive}, not {@code isAlive}: a fully broken
     * reactor stays in the map forever on this host (negative reactorTime skips the destroy
     * path) and keeps {@code isAlive} true in its terminal state. Without the filter the
     * first-oid lookup re-locks onto the last box the party emptied - Pirate's box loop
     * struck the shell once, saw it "still alive", and broke every tick.
     */
    public static int findReactorOid(Character bot, int dataId) {
        if (bot == null || bot.getMap() == null) {
            return -1;
        }
        return bot.getMap().getAllReactors().stream()
                .filter(r -> r.getId() == dataId && r.isActive())
                .mapToInt(r -> r.getObjectId())
                .findFirst().orElse(-1);
    }

    private static final long REACTOR_RETRY_MS = 20_000;

    private static final class ReactorWork {
        final MapleMap map;
        final Map<Integer, Long> retryAt = new java.util.HashMap<>();
        int target = -1;

        ReactorWork(MapleMap map) {
            this.map = map;
        }

        void defer(int oid) {
            retryAt.put(oid, movementNowMs() + REACTOR_RETRY_MS);
        }

        boolean deferred(int oid) {
            Long until = retryAt.get(oid);
            if (until == null) return false;
            if (movementNowMs() < until) return true;
            retryAt.remove(oid);
            return false;
        }
    }

    /** Let another bot try this reactor while this bot tries a different route or target. */
    public static void deferReactorApproach(Character bot, int oid) {
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            reactorWork(control, bot.getMap()).defer(oid);
            control.approach = null;
        }
    }

    public static boolean reactorApproachDeferred(Character bot, int oid) {
        SeekState control = seekStates.get(bot.getId());
        if (control == null) return false;
        synchronized (control) {
            ReactorWork work = control.reactorWork;
            return work != null && work.map == bot.getMap() && work.deferred(oid);
        }
    }

    private static ReactorWork reactorWork(SeekState control, MapleMap map) {
        if (control.reactorWork == null || control.reactorWork.map != map) {
            control.reactorWork = new ReactorWork(map);
        }
        return control.reactorWork;
    }

    /** Choose a breakable copy; the fast sweep owns every swing. */
    public static boolean workActiveReactors(Character bot, int... dataIds) {
        return workActiveReactors(bot, bot.getMap(), dataIds);
    }

    /** Keep reactor work tied to the room where the caller checked its stage rules. */
    public static boolean workActiveReactors(Character bot, MapleMap map, int... dataIds) {
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            if (bot.getMap() != map) return false;
            ReactorWork work = reactorWork(control, map);
            Reactor current = work.target < 0 ? null : map.getReactorByOid(work.target);
            if (isStrikeable(current)) {
                for (int dataId : dataIds) {
                    if (current.getId() == dataId && workReactor(bot, work, work.target)) return true;
                }
            }

            work.target = -1;
            boolean active = false;
            for (int dataId : dataIds) {
                for (Reactor reactor : map.getReactorsByIdRange(dataId, dataId)) {
                    if (!isStrikeable(reactor)) continue;
                    active = true;
                    if (workReactor(bot, work, reactor.getObjectId())) return true;
                }
            }
            return active; // only unreachable copies remain for now
        }
    }

    public static boolean isStrikeable(Reactor reactor) {
        if (reactor == null || !reactor.isActive()) return false;
        int type = reactor.getReactorType();
        // WZ frames without an event use type 999. The host leaves a spent box
        // active in its last frame, but a starting frame can still advance.
        return type != 100 && (type != 999 || reactor.getStats().getNextState(reactor.getState(), (byte) 0) >= 0);
    }

    private static boolean workReactor(Character bot, ReactorWork work, int oid) {
        if (work.deferred(oid)) return false;
        Approach approach = approachReactor(bot, work.map, oid, true, true);
        if (approach == Approach.STUCK) {
            work.defer(oid);
            return false;
        }
        work.target = oid;
        return true;
    }

    /**
     * Claim the highest reachable bonus box, nearest first on a shelf. The claim lasts
     * through the climb and every swing. Return true while any box is still in play,
     * so a spare bot can take over if a teammate leaves or gets stuck.
     */
    public static boolean workBonusBoxes(Character bot, MapleMap room, int firstId, int lastId) {
        int id = bot.getId();
        SeekState control = seekStates.computeIfAbsent(id, ignored -> new SeekState());
        synchronized (control) {
            if (bot.getMap() != room) return false;
            if (movementShielded(id) || reactorBeatArmed(bot)) return true;
            // Amoria has one-way drops and isolated platforms. Check this bot's
            // routes once, before taking the room lock, not one path per box.
            var reachable = GCMovement.reachableFrom(bot);
            ReactorWork work = reactorWork(control, room);
            List<Reactor> boxes = room.getReactorsByIdRange(firstId, lastId);
            int x = bot.getPosition().x;
            BeatBox box;
            // The armed beat is the claim. Publish it before another member of this
            // instance selects a box, but issue movement outside the room lock.
            synchronized (room) {
                Party party = bot.getParty();
                if (bot.getMap() != room || party == null) return false;
                var taken = new HashSet<Integer>();
                for (var member : party.getMembers()) {
                    int peer = member.getId();
                    BeatBox other = beatBoxByBot.get(peer);
                    if (other == null || other.map() != room || other.bonusFloor() == null) continue;
                    if (availableCollector(CharacterStorage.getBotById(peer), room)) {
                        taken.add(other.oid());
                    } else {
                        // Cancel the old order too: a returning bot must not resume a handed-off box.
                        beatBoxByBot.remove(peer, other);
                    }
                }
                boolean active = false;
                int best = -1;
                Point highest = null;
                for (Reactor reactor : boxes) {
                    if (!isStrikeable(reactor)) continue;
                    active = true;
                    int oid = reactor.getObjectId();
                    if (taken.contains(oid) || work.deferred(oid)) continue;
                    Point at = reactor.getPosition();
                    // Amoria's boxes on the same shelf differ by a few pixels in the map data.
                    Point floor = GCMovement.groundPointBelow(room, at.x, at.y);
                    if (floor == null) floor = at;
                    if (highest != null && (floor.y > highest.y
                            || floor.y == highest.y && Math.abs(floor.x - x) >= Math.abs(highest.x - x))) continue;
                    if (!reachable.test(floor)) continue;
                    best = oid;
                    highest = floor;
                }
                if (highest == null) return active;
                box = new BeatBox(best, room, true, null, highest);
                beatBoxByBot.put(id, box);
            }
            Reactor reactor = room.getReactorByOid(box.oid());
            if (bot.getMap() != room || !isStrikeable(reactor)
                    || approachPlannedReactor(bot, box, reactor.getPosition()) == Approach.STUCK) {
                finishReactorBeat(bot, box);
            }
            return true;
        }
    }

    // ===== Beat-driven reactor work: approach + strike on the 250ms combat sweep =====
    //
    // The stage helpers above only RUN on the macro tick (2-6s observed, 36-48s not), so a
    // bot that arrived beside a box mid-sweep stood there until the next macro beat before
    // its first strike, and re-docked 2-6s after every box. These entries let the combat
    // sweep carry the in-flight box work between macro beats: the stage registers the box it
    // is walking to and strikes it the moment the approach reports IN_POSITION, at the
    // driver's swing cadence, so arrival converts into hits within one 250ms beat.

    private record CloudApproach(Point floor, Rectangle launchArea) {}

    /** botId -> the box the combat sweep is approaching (oid + map instance). */
    private record BeatBox(int oid, MapleMap map, boolean descend, CloudApproach cloud, Point bonusFloor) {
    }

    private static BeatBox planReactorApproach(Character bot, MapleMap map, int oid, boolean descend, Reactor reactor) {
        if (reactor == null || !isOrbisCloud(map, reactor)) return new BeatBox(oid, map, descend, null, null);
        Point target = reactor.getPosition();
        // Some clouds overhang a ledge. The floor at exactly their X can be several stories down.
        Rectangle launchArea = new Rectangle(target.x - APPROACH_X, target.y - APPROACH_Y,
                2 * APPROACH_X + 1, 2 * APPROACH_Y + 1);
        // A walk may finish near its goal. Keep the goal far enough inside the area to accept that arrival.
        Rectangle floorSearch = new Rectangle(launchArea);
        floorSearch.grow(-CLOUD_WALK_MARGIN_PX, -CLOUD_WALK_MARGIN_PX);
        Point floor = GCMovement.nearestReachableGround(bot, floorSearch);
        if (floor == null) {
            // Widen only the launch area. The swing still has to reach the cloud during the hop.
            int rise = GCMovement.jumpProfile(bot).risePx();
            launchArea.height += rise;
            floorSearch.height += rise;
            floor = GCMovement.nearestReachableGround(bot, floorSearch);
        }
        return floor == null ? null : new BeatBox(oid, map, descend, new CloudApproach(floor, launchArea), null);
    }

    private static Approach approachPlannedReactor(Character bot, BeatBox box, Point target) {
        if (box.bonusFloor() != null) {
            Approach result = approachReactorFloor(bot, target, box.bonusFloor());
            if (result == Approach.STUCK) deferReactorApproach(bot, box.oid());
            return result;
        }
        CloudApproach cloud = box.cloud();
        if (cloud == null) {
            return box.descend() ? descendToFloorAerialTarget(bot, target) : approachUnder(bot, target);
        }
        if (!GCMovement.isSettled(bot) && !GCMovement.hasMoveTarget(bot) && !GCMovement.isClimbing(bot)) {
            // Let the jump finish without a new walk pulling the bot back to the launch floor.
            return withinApproachBox(bot.getPosition(), target) ? Approach.IN_POSITION : Approach.TRAVELLING;
        }
        return approachTo(bot, cloud.floor(), cloud.floor(), cloud.launchArea());
    }

    private static final Map<Integer, BeatBox> beatBoxByBot = new java.util.concurrent.ConcurrentHashMap<>();
    /** botId -> the swing beat's next allowed epoch (the driver cadence mirrors here). */
    private static final Map<Integer, Long> nextReactorSwingAtByBot = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Register {@code oid} as the reactor the combat sweep should carry while the stage walk
     * is in flight. The sweep strikes it on arrival; {@code -1} releases the target without
     * resetting the swing cooldown. Keyed to the map instance because reactor oids can collide
     * across rooms.
     */
    public static void armReactorBeat(Character bot, int oid) {
        if (bot == null) {
            return;
        }
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            MapleMap map = bot.getMap();
            if (oid >= 0 && map != null) {
                BeatBox box = planReactorApproach(bot, map, oid, true, map.getReactorByOid(oid));
                if (box != null) {
                    beatBoxByBot.put(bot.getId(), box);
                    return;
                }
            }
            beatBoxByBot.remove(bot.getId());
        }
    }

    public static void clearReactorBeat(int botId) {
        beatBoxByBot.remove(botId);
        nextReactorSwingAtByBot.remove(botId);
    }

    /** Whether a box is registered for the combat sweep to carry (the beat's steering gate). */
    public static boolean reactorBeatArmed(Character bot) {
        if (bot == null) return false;
        BeatBox box = beatBoxByBot.get(bot.getId());
        if (box == null) return false;
        Reactor reactor = bot.getMap() == box.map() ? box.map().getReactorByOid(box.oid()) : null;
        if (isStrikeable(reactor)) return true;
        if (beatBoxByBot.remove(bot.getId(), box)) {
            nextReactorSwingAtByBot.remove(bot.getId());
            if (bot.getMap() == box.map()) requestStageTick(bot, STAGE_TICK_NUDGE_MS);
        }
        return false;
    }

    /** Reserve the box and its steering in the same critical section as combat seeking. */
    public static Approach approachReactor(Character bot, int oid, boolean descend, boolean onBeat) {
        return approachReactor(bot, bot.getMap(), oid, descend, onBeat);
    }

    /** Approach a reactor reserved in this specific map instance, not an OID in the new room after a warp. */
    public static Approach approachReactor(Character bot, MapleMap map, int oid, boolean descend, boolean onBeat) {
        if (map == null) return Approach.STUCK;
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            if (map != bot.getMap()) return Approach.STUCK;
            Reactor reactor = map.getReactorByOid(oid);
            if (!isStrikeable(reactor)) return Approach.STUCK;
            if (movementShielded(bot.getId())) return Approach.TRAVELLING;
            BeatBox box = planReactorApproach(bot, map, oid, descend, reactor);
            if (onBeat && box != null) beatBoxByBot.put(bot.getId(), box);
            Approach result = box == null ? Approach.STUCK : approachPlannedReactor(bot, box, reactor.getPosition());
            if (result == Approach.STUCK) {
                clearReactorBeat(bot.getId());
                control.approach = null; // macro consumed the failure; rotate/retry on its next visit
            }
            return result;
        }
    }

    /**
     * The swing beat for reactor work: ~{@link #REACTOR_SWING_MIN_MS} between hits, per bot.
     * The 250ms burst read as machine-gun swings; a player's repeat rate is the weapon's
     * attack cadence, which the attack driver already models at 720-900ms.
     */
    private static boolean reactorSwingReady(Character bot, long now) {
        return now >= nextReactorSwingAtByBot.getOrDefault(bot.getId(), 0L);
    }

    /**
     * Strike {@code oid} now if the swing beat allows: the basic swing plus the engine's own
     * hit, the same pair {@link #hitReactor} plays. A fully broken box (its state walk has no
     * further step, {@code isActive} false) drops out of the registration and pulls the next
     * macro tick forward - picking the next box is stage logic that only runs there, and
     * without the pull the party stares at the bot standing beside the rubble it just made
     * for one full macro cadence. The earliest pending deadline wins when several events
     * arrive before the same tick.
     */
    private static void strikeReactorOnBeat(Character bot, BeatBox box, long now) {
        if (swingAtReactor(bot, box.map(), box.oid())) {
            nextReactorSwingAtByBot.put(bot.getId(), now + REACTOR_SWING_MIN_MS
                    + ThreadLocalRandom.current().nextLong(REACTOR_SWING_JITTER_MS));
        }
        if (bot.getMap() != box.map() || !isStrikeable(box.map().getReactorByOid(box.oid()))) {
            finishReactorBeat(bot, box);
        }
    }

    /**
     * Carry the armed reactor work one combat beat: approach the box, strike it the beat the
     * approach says IN_POSITION. Non-blocking by design - the caller is the shared 250ms
     * sweep, one Thread.sleep here would hold every registered bot's beat. The registration
     * dies with the map instance it was armed on (oid collisions across rooms).
     *
     * @return true when the approach is still TRAVELLING (the caller may keep swinging at
     *         whatever is in reach - attack never steers), false when the box work ended the
     *         beat (struck, broken, stuck, or disarmed by a room change).
     */
    public static boolean workReactorOnBeat(Character bot) {
        if (bot == null || bot.getMap() == null) {
            return false;
        }
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            if (movementShielded(bot.getId()) || !reactorBeatArmed(bot)) return false;
            return workReactorOnBeatUnlocked(bot);
        }
    }

    private static boolean workReactorOnBeatUnlocked(Character bot) {
        BeatBox box = beatBoxByBot.get(bot.getId());
        if (box == null || box.map() != bot.getMap()) {
            if (box != null) beatBoxByBot.remove(bot.getId(), box);
            return false; // stale room (or nothing armed): the stage re-arms on its next tick
        }
        int oid = box.oid();
        var reactor = box.map().getReactorByOid(oid);
        if (!isStrikeable(reactor)) {
            finishReactorBeat(bot, box);
            return false;
        }
        Point target = reactor.getPosition();
        Approach outcome = approachPlannedReactor(bot, box, target);
        if (outcome == Approach.STUCK) {
            finishReactorBeat(bot, box);
            return false;
        }
        if (outcome == Approach.IN_POSITION) {
            long now = movementNowMs();
            if (bot.getMap() == box.map() && reactorSwingReady(bot, now) && !GCMovement.isAttacking(bot)) {
                Point here = bot.getPosition();
                if (box.cloud() != null && !withinApproachBox(here, target)) {
                    GCMovement.jumpInPlace(bot);
                    GCMovement.wake(bot);
                } else {
                    int dx = target.x - here.x;
                    if (dx != 0) GCMovement.face(bot, dx < 0);
                    strikeReactorOnBeat(bot, box, now);
                }
            }
            return false;
        }
        return outcome == Approach.TRAVELLING;
    }

    private static void finishReactorBeat(Character bot, BeatBox box) {
        if (beatBoxByBot.remove(bot.getId(), box)) requestStageTick(bot, STAGE_TICK_NUDGE_MS);
    }

    /** Floor between two reactor swings: a player's repeat rate, not a machine-gun burst. */
    private static final long REACTOR_SWING_MIN_MS = 600;
    /** Jitter on that floor so a cohort does not swing in lockstep. */
    private static final long REACTOR_SWING_JITTER_MS = 250;

    /** Short delay for the pulled-forward macro tick: a breath between boxes, not a snap. */
    private static final long STAGE_TICK_NUDGE_MS = 500;

    /**
     * Pull this bot's next macro tick forward so stage work (walk a portal/exit's follow-up,
     * rotate to the next box, loot, hand off) resumes promptly after the event it waits on:
     * a walk's arrival or a beat-driven box break. Use an action deadline rather than a social
     * nudge: two distinct arrivals can happen inside the social debounce window, and missing
     * the second leaves a bot idle until its next regular tick.
     *
     * <p>Keep this bridge off the movement driver's stack: the stop path takes the macro monitor
     * before the movement monitor, so an arrival must not acquire them in the reverse order.
     */
    private static void nudgeStageTick(Character bot) {
        ExecutorServiceManager.runAsync(() -> requestStageTick(bot, STAGE_TICK_NUDGE_MS));
    }

    public static void wakeRoomBots(MapleMap room, List<Character> members, long delayMs) {
        for (Character member : members) {
            if (member.getMap() != room) continue;
            BotSM bot = CharacterStorage.getBotById(member.getId());
            if ((bot instanceof PartyQuestBot || bot instanceof OPQBot) && bot.getChr() == member
                    && PqStageChat.isAvailable(bot)) {
                bot.requestTickWithin(delayMs);
            }
        }
    }

    /** Combat and pickups can coalesce deadlines on the wheel without dispatching a task per item. */
    private static void requestStageTick(Character bot, long delayMs) {
        BotSM owner = CharacterStorage.getBotById(bot.getId());
        if (owner == null || owner.getChr() != bot || !owner.getRunning()) return;
        BotSM.BotState state = owner.getState();
        if (state != BotSM.BotState.TRADING && state != BotSM.BotState.FINISHED) owner.requestTickWithin(delayMs);
    }

    /**
     * The stage's visit just finished a box: pull the next macro tick forward so the next
     * box (or the loot/hand-off) starts within a breath instead of a full cadence. Called
     * from BOTH the in-visit combo path (macro tick) and the beat-carried strike path
     * (combat sweep) - whichever broke the box, the next box is stage logic and lives on
     * the macro tick.
     */
    public static void boxFinishedPullTick(Character bot) {
        requestStageTick(bot, STAGE_TICK_NUDGE_MS);
    }

    // =========================================================================
    // N4 - items
    // =========================================================================

    /**
     * Drop exactly {@code qty} from the bot's inventory after the reactor approach has landed.
     *
     * <p>Item-triggered reactors match {@code item.getQuantity()} against the number in
     * their WZ condition, so the stack size is part of the trigger and cannot be split up.
     * The host looks for a floor starting 85px above the drop origin, so the landing has
     * to be checked against the trigger box.
     */
    public static boolean dropStack(Character bot, int itemId, int qty, Point at) {
        return dropStack(bot, bot.getMap(), itemId, qty, at, false) == DropBeat.DROPPED;
    }

    public enum DropBeat { UNAVAILABLE, WAITING, DROPPED }

    public static DropBeat dropStack(Character bot, MapleMap room, int itemId, int qty, Point at, boolean playerDrop) {
        var pickups = questPickups(bot);
        synchronized (pickups) {
            if (room == null || bot.getMap() != room) return DropBeat.UNAVAILABLE;
            if (waitToDrop(bot, pickups, itemId)) return DropBeat.WAITING;
            return DropCommands.botDropInventoryStack(bot, room, itemId, qty, at, playerDrop)
                    ? DropBeat.DROPPED : DropBeat.UNAVAILABLE;
        }
    }

    private static final long PICKUP_TO_DROP_GAP_NANOS = TimeUnit.SECONDS.toNanos(1);
    // Each character's map serializes item moves, even across a movement or controller restart.
    private static final Map<Character, Map<Integer, Long>> QUEST_PICKUPS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static Map<Integer, Long> questPickups(Character bot) {
        return QUEST_PICKUPS.computeIfAbsent(bot, ignored -> new HashMap<>());
    }

    /** Leave the stack in inventory and retry on the normal stage tick. */
    private static boolean waitToDrop(Character bot, Map<Integer, Long> pickups, int itemId) {
        Long readyAt = pickups.get(itemId);
        if (readyAt == null) return false;
        long remaining = readyAt - GCMovement.monotonicNowNanos();
        if (remaining <= 0) {
            pickups.remove(itemId);
            return false;
        }
        BotSM fsm = CharacterStorage.getBotById(bot.getId());
        if (fsm != null && fsm.getChr() == bot) {
            fsm.requestTickWithin(Math.ceilDiv(remaining, TimeUnit.MILLISECONDS.toNanos(1)));
        }
        return true;
    }

    public enum FeedResult { NO_ACTION, WORKING, STUCK }

    /** True while approaching, feeding or awaiting an armed item reactor's delayed trigger. */
    public static boolean feedReactor(Character bot, int reactorOid, int itemId) {
        return feedReactorStep(bot, reactorOid, itemId) == FeedResult.WORKING;
    }

    /** Retract an item offering's walk when its stage no longer needs that item. */
    public static void stopObsoleteReactorFeed(Character bot, MapleMap room, int[] allowedItems) {
        int botId = bot.getId();
        SeekState state = seekStates.get(botId);
        if (state == null) return;
        synchronized (state) {
            StageWalkShield shield = liveStageWalk(botId);
            if (shield == null || shield.map() != room || shield.offeringItemId() == 0) return;
            for (int itemId : allowedItems) {
                if (shield.offeringItemId() == itemId) return;
            }
            if (stageWalkShieldUntilByBot.remove(botId, shield)) {
                GCMovement.stopIfTarget(bot, shield.goal());
                state.approach = null;
            }
        }
    }

    /** Distinguish an abandoned approach from a reactor that still needs its item. */
    public static FeedResult feedReactorStep(Character bot, int reactorOid, int itemId) {
        MapleMap map = bot.getMap();
        return feedReactorStep(bot, map, map.getReactorByOid(reactorOid), itemId, null);
    }

    /** An explicit drop origin must land inside the trigger before inventory is consumed. */
    public static FeedResult feedReactorStep(Character bot, Reactor reactor, int itemId, Point dropOrigin) {
        MapleMap map = bot.getMap();
        if (map == null || map.getReactorByOid(reactor.getObjectId()) != reactor) return FeedResult.NO_ACTION;
        return feedReactorStep(bot, map, reactor, itemId, dropOrigin);
    }

    private static FeedResult feedReactorStep(Character bot, MapleMap map, Reactor reactor, int itemId, Point dropOrigin) {
        if (reactor == null) return FeedResult.NO_ACTION;
        // Bots share this monitor for the check-and-drop; the host's trigger owns its own locks.
        synchronized (reactor) {
            if (bot.getMap() != map || !reactor.isAlive() || reactor.getReactorType() != 100) return FeedResult.NO_ACTION;
            var required = reactor.getReactItem(reactor.getEventState());
            if (required == null || required.getLeft() != itemId) return FeedResult.NO_ACTION;
            Rectangle area = reactor.getArea();
            // The snowman accepts each single vigor independently, including simultaneous monster drops.
            if (itemId != HolidayPQBot.SNOW_VIGOR
                    && findReactorOffering(map, area, itemId, required.getRight()) != null) {
                waitForReactor(bot);
                return FeedResult.WORKING;
            }
            if (countItem(bot, itemId) < required.getRight()) return FeedResult.NO_ACTION;
            Point at = dropOrigin == null ? reactor.getPosition() : dropOrigin;
            Approach approach;
            if (dropOrigin == null) {
                approach = approachUnder(bot, at, itemId);
            } else {
                Point landing = map.calcDropPos(new Point(at), at);
                if (!area.contains(landing)) return FeedResult.STUCK;
                approach = approachTo(bot, landing, landing, area, itemId);
            }
            return switch (approach) {
                case TRAVELLING -> FeedResult.WORKING;
                case STUCK -> FeedResult.STUCK;
                case IN_POSITION -> {
                    DropBeat drop = dropStack(bot, map, itemId, required.getRight(), at, false);
                    if (drop == DropBeat.DROPPED) waitForReactor(bot);
                    yield drop == DropBeat.UNAVAILABLE ? FeedResult.NO_ACTION : FeedResult.WORKING;
                }
            };
        }
    }

    /** Find a floor stack that matches the reactor's item trigger. */
    public static MapItem findReactorOffering(MapleMap map, Rectangle area, int itemId, int quantity) {
        for (MapObject object : map.getMapObjectsInRect(area, List.of(MapObjectType.ITEM))) {
            MapItem drop = (MapItem) object;
            drop.lockItem();
            try {
                var item = drop.getItem();
                if (!drop.isPickedUp() && item != null && item.getItemId() == itemId
                        && item.getQuantity() == quantity) return drop;
            } finally {
                drop.unlockItem();
            }
        }
        return null;
    }

    /** How many of an item the bot is carrying. */
    public static int countItem(Character bot, int itemId) {
        return bot == null ? 0 : bot.getItemQuantity(itemId, false);
    }

    /** Count the team's stock, including addressed piles already posted for the leader. */
    public static boolean needsHuntForLeader(Character bot, int itemId, int quota) {
        return bot != null && needsHuntForLeader(bot, itemId, quota, bot.getMap());
    }

    /** Count addressed hand-offs at a shared post even when the collector is in another room. */
    public static boolean needsHuntForLeader(Character bot, int itemId, int quota, MapleMap handoffRoom) {
        return remainingForLeader(bot, itemId, quota, handoffRoom) > 0;
    }

    /** Uncollected items, or -1 when there is no leader to turn them in. */
    public static int remainingForLeader(Character bot, int itemId, int quota, MapleMap handoffRoom) {
        EventInstanceManager instance = instanceOf(bot);
        Character leader = instance == null ? null : instance.getLeader();
        if (leader == null) return -1;
        int collected = 0;
        for (Character member : instance.getPlayers()) {
            collected += countItem(member, itemId);
            if (collected >= quota) return 0;
        }
        Point origin = bot.getMap() == handoffRoom ? bot.getPosition() : handoffRoom.getPortal(0).getPosition();
        double reach = roomReachPx(handoffRoom);
        for (MapObject object : handoffRoom.getMapObjectsInRange(origin, reach * reach,
                List.of(org.gms.server.maps.MapObjectType.ITEM))) {
            MapItem drop = (MapItem) object;
            drop.lockItem();
            try {
                if (!drop.isPickedUp() && drop.isPermanentOwner()
                        && drop.getOwnerId() == leader.getId() && drop.getItemId() == itemId) {
                    collected += drop.getItem().getQuantity();
                    if (collected >= quota) return 0;
                }
            } finally {
                drop.unlockItem();
            }
        }
        return quota - collected;
    }

    /** Work a single-item turn-in. Only the combat beat picks up loot; this beat walks or delivers. */
    public static void collectForLeader(Character bot, int[] lootIds, int quota, int stageNpcId) {
        int itemId = lootIds[0];
        if (needsHuntForLeader(bot, itemId, quota)) {
            approachRoomLoot(bot, lootIds);
        } else {
            deliverAndWait(bot, itemId, stageNpcId);
        }
    }

    /**
     * Hand the bot's copies of an item to another character by dropping them at their feet.
     *
     * <p>Quests check {@code cm.haveItem}, which reads the inventory of whoever is talking
     * to the NPC. When the bot is the one holding the quest items, the player cannot turn
     * them in, so the bot has to give them up - and there is no trade helper here, so the
     * drop is the transfer.
     *
     * <p>The transfer is real: the stack is removed from the bot's inventory before the
     * drop spawns, so a bot can never hand on more than it actually carried. The drop is
     * also permanently owned by the receiver, so the other bots' floor sweeps (which
     * otherwise read every pass on the ground as loot, the leader's pile included) cannot
     * turn the hand-off into a pass ping-pong across the room.
     */
    public static void giveItemTo(Character bot, Character receiver, int itemId, int qty) {
        giveItemAt(bot, receiver, itemId, qty, receiver.getPosition());
    }

    /**
     * As {@link #giveItemTo}, but the pile lands at an explicit spot - the addressed-drop
     * delivery posts the stock at THE STAGE NPC (the bot's own feet, where it parks) instead
     * of teleporting it to wherever the leader is standing mid-map.
     */
    public static void giveItemAt(Character bot, Character receiver, int itemId, int qty, Point at) {
        handItemsAt(bot, receiver, itemId, qty, at);
    }

    private static int handItemsAt(Character bot, Character receiver, int itemId, int qty, Point at) {
        if (bot == null || receiver == null || qty <= 0) {
            return 0;
        }
        var pickups = questPickups(bot);
        synchronized (pickups) {
            MapleMap room = bot.getMap();
            if (room == null || room != receiver.getMap()) return 0;
            int handed = Math.min(qty, countItem(bot, itemId));
            if (handed <= 0 || waitToDrop(bot, pickups, itemId)) return 0;
            BotClientBinding.runWithBoundPlayer(bot, () ->
                    InventoryManipulator.removeById(bot.getClient(),
                            ItemConstants.getInventoryType(itemId), itemId, handed, true, false));
            DropCommands.botThrowToOwnerItemQtyAt(bot, itemId, handed, receiver, at);
            return handed;
        }
    }

    /**
     * Drop an already-removed-from-inventory stack addressed to {@code receiver}. The caller
     * has done the real inventory removal (a batched hand-off of a known quantity); this is
     * only the addressed spawn. A receiver on another map refuses.
     */
    public static void giveItemToQuiet(Character bot, Character receiver, int itemId, int qty) {
        if (bot == null || receiver == null || qty <= 0
                || bot.getMapId() != receiver.getMapId()) {
            return;
        }
        DropCommands.botThrowToOwnerItemQty(bot, itemId, qty, receiver);
    }

    /**
     * Hand this bot's whole stock of an item to the party leader, dropping it at his feet.
     *
     * <p>Every stage turn-in in these quests reads the inventory of whoever talks to the
     * NPC, and only the leader may talk - so a bot that keeps its share starves the turn-in
     * and the party stalls on the stage. Handing the items over is the only contribution
     * that counts; the leader picks the drops up and turns them in. Dropping is safe: quest
     * items in an instance stay visible to the party, and nothing here runs unless there is
     * something to hand over.
     *
     * <p>Passes the actual quantity the bot holds so the drop exactly matches the stock,
     * and reports what it handed over so the caller can say so once instead of every tick.
     *
     * @return how many of the item were handed to the leader (0 when there was nothing)
     */
    public static int handItemsToLeader(Character bot, int itemId) {
        return handItemsTo(bot, partyLeader(bot), itemId);
    }

    private static int handItemsTo(Character bot, Character leader, int itemId) {
        if (leader == null || leader == bot) {
            return 0;
        }
        int qty = countItem(bot, itemId);
        if (qty <= 0) {
            return 0;
        }
        // Hand over up close. A pile dropped across the room sits owned by the leader where
        // nobody but him can pick it, and the host despawns drops nobody picked up - an
        // unreachable pile is a timed wipe of the bot's whole stock. Walk to him first; the
        // move is fire-and-forget, so the hand-off just waits for a tick where he is close.
        if (leader.getMap() != bot.getMap()) {
            return 0; // nothing to do here; the party's own movement brings them together
        }
        if (!leaderNear(bot, leader)) {
            int botId = bot.getId();
            SeekState control = seekStates.computeIfAbsent(botId, ignored -> new SeekState());
            synchronized (control) {
                if (!movementShielded(botId) && !reactorBeatArmed(bot)) {
                    Point target = leader.getPosition();
                    GCMovement.move(bot, target.x, target.y);
                }
            }
            return 0;
        }
        return handItemsAt(bot, leader, itemId, qty, leader.getPosition());
    }

    /** Inside this range a drop at the leader's feet is his to sweep instantly. */
    private static final int HANDOFF_RANGE_PX = 400;
    private static final double HANDOFF_RANGE_SQ = (double) HANDOFF_RANGE_PX * HANDOFF_RANGE_PX;

    /**
     * Whether the leader stands within hand-off range right now - the caller's cue to deliver
     * for free instead of steering a walk toward him (a fight-stage bot keeps its combat post;
     * the delivery happens when the room quiets or the paths cross).
     */
    public static boolean leaderNear(Character bot, Character leader) {
        if (bot == null || leader == null || leader == bot) return false;
        MapleMap room = bot.getMap();
        return room != null && leader.getMap() == room
                && bot.getPosition() != null && leader.getPosition() != null
                && bot.getPosition().distanceSq(leader.getPosition()) <= HANDOFF_RANGE_SQ;
    }

    /**
     * Deliver this bot's whole stock of an item to the leader, but ONLY once the stage's work
     * is done (the callers gate that). The delivery point is THE STAGE NPC POST, and nowhere
     * else: the bot walks there and only drops once standing on the post, addressed to the
     * leader, who sweeps it when he comes to the NPC for the turn-in. Mid-stage proximity
     * delivery (drop whenever the leader walks near, wherever he is) is gone on purpose - it
     * sprayed piles across rooms mid-fight and ping-ponged them with the reclaim loop.
     *
     * <p>The post is the nearest NPC in the room: use this overload only where the room holds a
     * single one. {@link #handItemsToLeaderAfterStage(Character, int, int)} names the stage's
     * turn-in NPC for rooms that also hold the map-exit NPC.
     *
     * @return how many of the item were dropped for the leader (0 when there was nothing)
     */
    public static int handItemsToLeaderAfterStage(Character bot, int itemId) {
        return handItemsToLeaderAfterStage(bot, itemId, 0);
    }

    /**
     * As {@link #handItemsToLeaderAfterStage(Character, int)}, with the stage's turn-in NPC
     * named by id ({@code stageNpcId > 0}). The quest layer knows which stage it is standing in,
     * so it can name the NPC; rooms that hold both the turn-in NPC and the map-exit NPC (every
     * Ludi PQ stage room) would otherwise post the stock wherever a proximity choice landed.
     */
    public static int handItemsToLeaderAfterStage(Character bot, int itemId, int stageNpcId) {
        if (bot == null || countItem(bot, itemId) <= 0) {
            return 0;
        }
        // Hold the delivery post: the NPC ring spot the cleared-stage wait uses, so the
        // leader knows where the party's stock is. No-op when the room has no NPC (trap
        // room) - the caller handles that room separately.
        Point post = stageNpcSpot(bot, stageNpcId);
        if (post == null) {
            return 0; // nowhere to post the delivery - the stock stays pocketed
        }
        // Reach the post FIRST: the rule is piles AT the stage NPC. A bot still walking
        // there has not delivered this tick (the arrival nudge re-runs it promptly).
        if (bot.getPosition().distanceSq(post) > PICKUP_REACH_SQ) {
            Point stand = parkSpot(bot, post);
            // The delivery re-arms every tick while the stock is held, so it must stand down
            // for a live move like every other recurring origin (yieldsToLiveWalk) - a pickup/
            // reclaim walk armed earlier this tick would otherwise be overwritten and its
            // drop left orphaned. The next tick (or the walk's arrival nudge) re-arms this.
            if (yieldsToLiveWalk(bot, stand)) {
                return 0;
            }
            walkTo(bot, stand);
            return 0;
        }
        Character leader = partyLeader(bot);
        if (leader == null || leader == bot || leader.getMap() != bot.getMap()) {
            return 0;
        }
        int qty = countItem(bot, itemId);
        if (qty <= 0) {
            return 0;
        }
        // At the post: drop the whole stock addressed to the leader. The piles sit here
        // untouched until HE comes for the turn-in - the delivery point is this post and
        // nowhere else.
        return handItemsAt(bot, leader, itemId, qty, post);
    }

    /** The common post-work beat: retire the chase, deliver at the named NPC, then wait nearby. */
    public static int deliverAndWait(Character bot, int itemId, int stageNpcId) {
        stopHunting(bot);
        recoverUngatheredHandoffs(bot, itemId);
        int delivered = handItemsToLeaderAfterStage(bot, itemId, stageNpcId);
        waitNearStageNpc(bot, stageNpcId);
        return delivered;
    }

    /**
     * Sweep back the hand-off piles this bot dropped that the leader has not picked up yet.
     *
     * <p>The host despawns drops after {@code item_expire_time} (3 min by default) whether or
     * not they are owned, so a leader busy fighting can cost the bot its whole stock. A pile
     * of ours older than this window is walked back to and picked up - it re-enters the bot's
     * inventory and the next hand-off attempt drops it again at the delivery post.
     *
     * @return how many items were recovered
     */
    public static int recoverUngatheredHandoffs(Character bot, int itemId) {
        if (bot == null) {
            return 0;
        }
        MapleMap room = bot.getMap();
        if (room == null) {
            return 0;
        }
        long now = movementNowMs();
        List<MapObject> mine = BotLogic.checkForItemsOnFloor(bot, bot.getPosition(),
                HANDOFF_RECLAIM_RANGE_PX, new int[]{itemId});
        int recovered = 0;
        for (MapObject obj : mine) {
            if (!(obj instanceof MapItem drop) || drop.isPickedUp()) {
                continue;
            }
            // Only piles THIS bot dropped FOR the leader. The dropper identity is what separates
            // this bot's own insurance from a teammate's pile for the same leader: every hand-off
            // is dropped by its own bot (giveItemAt -> botThrowToOwnerItemQtyAt), so a pile with
            // any other dropper (or none) belongs to someone else - reclaiming it here would only
            // shuffle the stock between bots, the ping-pong the addressed-pile guards exist to stop.
            if (drop.getDropper() != bot
                    || !DropCommands.isPermanentOwnerLocked(drop)
                    || drop.getOwnerId() == bot.getId()) {
                continue;
            }
            Character leader = partyLeader(bot);
            if (leader == null || drop.getOwnerId() != leader.getId()) {
                continue;
            }
            if (now - drop.getDropTime() < HANDOFF_RECLAIM_AFTER_MS) {
                continue; // still fresh; give the leader time
            }
            // Walk there and pick up only once close. The engine's pickupItem has no distance
            // check (a real client walks to the item first), so the old grab-from-anywhere
            // teleported the pile across the room into the bot - the reported vacuum pickup.
            Point at = drop.getPosition();
            if (at == null) {
                continue;
            }
            if (bot.getPosition().distanceSq(at) > PICKUP_REACH_SQ) {
                // The reclaim re-runs every deliverAndPark tick and must not overwrite a live
                // move (yieldsToLiveWalk) - a pickup walk/reclaim walk/chase already in flight
                // owns the driver, and the pile has the rest of its 3-minute despawn window to
                // be walked to on a later tick.
                if (!yieldsToLiveWalk(bot, at)) {
                    walkForPickup(bot, drop);
                }
                continue; // out of reach; the pile is picked up on a later tick, up close
            }
            pickUpQuestDrop(bot, room, drop, -1);
            recovered++;
            if (recovered >= HANDOFF_RECLAIM_MAX) {
                break;
            }
        }
        return recovered;
    }

    /** A hand-off pile older than this is walked back and re-pocketed (see recoverUngatheredHandoffs). */
    private static final long HANDOFF_RECLAIM_AFTER_MS = 30_000L;
    /** At most this many piles per tick, to pace the walk. */
    private static final int HANDOFF_RECLAIM_MAX = 3;
    /**
     * How far away a reclaimable hand-off pile may sit, in px. The bot walks to it, so this is a
     * room-scale radius, not an at-the-feet box; the sweep must be able to see a pile the leader
     * walked past.
     */
    private static final int HANDOFF_RECLAIM_RANGE_PX = 9_000;

    /** The bot's party leader, or null when the bot has no party (or the leader is offline). */
    public static Character partyLeader(Character bot) {
        var party = bot == null ? null : bot.getParty();
        var leader = party == null ? null : party.getLeader();
        return leader == null ? null : leader.getPlayer();
    }

    /** Detach before the lobby warp so it cannot resolve back into the instance. */
    public static void leaveEventInstance(Character bot) {
        EventInstanceManager instance = bot.getEventInstance();
        if (instance == null) return;
        instance.unregisterPlayer(bot);
        // With no changedMap callback after detaching, the last bot owns disposal.
        instance.disposeIfEmpty();
    }

    /** Prefer the real leader's room, or another teammate's if the leader already left. */
    public static MapleMap findHumanPartyRoom(Character bot, Predicate<MapleMap> inRun) {
        var party = bot.getParty();
        if (party == null) return null;
        int botId = bot.getId();
        int leaderId = party.getLeaderId();
        MapleMap fallback = null;
        for (var member : party.getMembers()) {
            int id = member.getId();
            if (id == botId) continue;
            Character player = member.getPlayer();
            if (player != null && !isBot(player)) {
                MapleMap room = player.getMap();
                if (room != null && inRun.test(room)) {
                    if (id == leaderId) return room;
                    if (fallback == null) fallback = room;
                }
            }
        }
        return fallback;
    }

    // =========================================================================
    // N5 - holding an area
    // =========================================================================

    /** Hold inside the actual scoring area, which can be narrower than the normal walk tolerance. */
    public static void holdPuzzleSpot(Character bot, Point spot, Rectangle area) {
        moveToPuzzlePosition(bot, spot, area);
    }

    /** Inline-pickup cap for a loot sweep (see {@link #loot}): what one tick may pay for. */
    private static final int LOOT_INLINE_MAX = 5;
    private static final long FLOOR_DROP_SETTLE_MS = 400L;

    // =========================================================================
    // N6 - hunting
    // =========================================================================

    /**
     * Attack whatever is in reach.
     *
     * <p>Note this is {@link BotAttackDriver#botAttack}, not the swing used for reactors: a
     * swing plays the attack animation and deals nothing, so a bot that only swings can never
     * kill a monster or produce its drops.
     */
    public static void attack(Character bot) {
        if (bot == null) {
            return;
        }
        BotAttackDriver.botAttack(bot);
    }

    // Seek-and-attack pacing: the fight runs on the shared combat ticker's 250ms beat (the
    // PartyQuestBot registers itself as a GrindTickRegistry.Participant while inside a quest
    // room), the same cadence the grind brain fights on. Each beat swings once (the driver's
    // own cooldown gates what lands) and keeps the sticky chase state below alive across
    // beats, so closing on a mob and hammering it need no blocking sleeps - the "act, freeze,
    // act" the macro cadence produced came from waiting out cooldowns inline, and at 4Hz that
    // wait is simply the next beat.
    //
    // Fallback steering radius, in px: when NOTHING in the room is pathable, the chase still
    // walks toward the nearest live mob so the bot keeps closing instead of standing still - but
    // only a mob this close counts as a sensible thing to walk at blindly. A reachable mob has no
    // such limit (see isHuntTarget): the room's work is the whole room.
    private static final int BLIND_STEER_RANGE_X = 900;
    // LPQ stage 1 (922010100) seats its first Ratz 580px above the entry floor over a series of
    // one-way ledges - a box tuned to the grind maps' floor stacks stops the chase before it starts
    // and the room reads as quiet forever (the mobs are mobTime=-1 and never close the gap). The
    // whole tower is ~3000px tall, so a bot standing anywhere in it sees the whole hunt.
    static final int SEEK_STACK_RANGE_Y = 3_200;    // tall PQ towers are one vertical room
    private static final long RETARGET_TIMEOUT_MS = 4_000;  // give up an unreachable target after this
    private static final int PROGRESS_EPS_PX = 20;          // movement worth counting as chase progress
    /**
     * Row tolerance for treating a mob's floor as the same row the chase last aimed at, so a probe
     * that momentarily falls through a shelf gap is not read as a platform change. The emitted goal
     * always uses the mob's OWN row - this band only decides whether the anchor bookkeeping counts
     * the beat as continuous.
     */
    private static final int FLOOR_SNAP_BAND_PX = 60;
    // PLATFORM STABILITY (LPQ stage-1 "追着上方巡逻怪小步卡顿、永远上不去"): a live mob's position
    // changes EVERY beat (aggro walk / knockback / an airborne arc), and re-aiming the seek move at
    // its floor point each beat can land that point in a DIFFERENT nav region than the last - which
    // makes the driver discard the committed climb edge mid-rope, replan from the bottom, and pace
    // under the mob forever. The region-stable gate below absorbs that: a candidate goal whose region
    // differs is held for CHASE_PLATFORM_DRIFT_BEATS beats before being adopted. It holds the WHOLE
    // goal, which is why the emitted y is always the mob's own row (see seekAndAttack).
    private static final int CHASE_PLATFORM_DRIFT_BEATS = 4;  // ~1s of beats before re-deriving
    /**
     * How far a tracked chase goal may slide before it counts as a NEW order (which restarts the
     * driver's no-progress clock), in px. A patrol moves the goal a few px per beat and must keep the
     * clock running; a mob that teleported, a knockback onto another floor or a switch to a different
     * mob is real news. Well under a tower storey (~56px) so a genuine floor change still reads new.
     */
    private static final int CHASE_LEASH_PX = 40;
    // REGION-STABLE GOAL (the unified gate for the whole region-flip family): whatever the anchor
    // branch above computes, the goal actually ISSUED must not change nav region beat to beat — a
    // region flip is what makes the driver discard the committed climb/jump edge mid-flight (the
    // bot replans from the bottom and paces under the mob). The candidate goal's region is compared
    // against the last issued goal's region; a flip is held on the PREVIOUS goal until
    // CHASE_PLATFORM_DRIFT_BEATS consecutive flipping beats prove the mob really changed platforms
    // (then the new region is accepted and the progress clock restarts). Unbaked graphs (-2) and
    // region-less points (-1) cannot answer, so they pass through ungated (peek-only: no bake stall).
    // Goal-pathability memo: a full A* per 250ms beat per bot is waste while the goal's nav region
    // is unchanged (the region gate above pins it for the whole episode). The verdict is cached
    // against the goal's peek region and re-verified only when that region changes (or falls
    // outside the memo's domain). The memo's region ids come from the peek graph while canPathTo
    // plans on the bot's best graph — a mismatch can only ever SKIP a re-check, never fake one:
    // a stale "pathable" self-heals through the driver's own no-path handling and the seek deadline.
    private static final Map<Integer, SeekState> seekStates = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int[] NO_LOOT_IDS = new int[0];

    /** Macro work and the combat sweep can seek concurrently. One monitor protects the whole episode,
     * not individual map operations: a kill/retarget must never clear another beat's progress halfway. */
    private static final class SeekState {
        MapleMap map;
        ApproachAttempt approach;
        ReactorWork reactorWork;
        boolean quietHunt;
        PqWait.Reason stageWait;
        int waitNpcX;
        PqWait idle;
        int targetOid = -1;
        Point anchorFloor;
        int drift;
        Point goal;
        int goalRegion = -1;
        int flips;
        int bestDist = Integer.MAX_VALUE;
        long deadline;
        int pathRegion = -1;
        int pathSurfaceY;
        Boolean pathable;
        // The goal the last chase beat handed the driver (the previous pixel when the candidate stayed
        // inside the dead-band). Only this exact goal may be retracted by the seek.
        Point lastChaseGoal;
        Point retreatGoal;
        Point escapeGoal;
        final CombatSpacing spacing = new CombatSpacing();
        volatile MapleMap pickupMap;
        volatile LootWalk lootWalk;
        // Movement failure callbacks run under the driver lock: never take SeekState's lock there.
        final java.util.Set<MapItem> failedPickups = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** When set, the chase never falls back to an unreachable mob (see seekAndAttack). */
        boolean reachableOnly;
        final Map<Integer, PathabilityVerdict> pathability = new java.util.HashMap<>();

        void endWait(Character bot) {
            if (idle == null) return;
            idle.stopStep(bot);
            idle = null;
        }

        void clearProgress() {
            bestDist = Integer.MAX_VALUE;
            deadline = 0L;
        }

        boolean retreatInProgress(Character bot, Point pos) {
            return retreatGoal != null && retreatGoal.equals(GCMovement.moveTargetOf(bot))
                    && (Math.abs(pos.x - retreatGoal.x) > 8 || Math.abs(pos.y - retreatGoal.y) > 8);
        }

        void clearGoal() {
            retreatGoal = null;
            escapeGoal = null;
            spacing.reset();
            anchorFloor = null;
            drift = 0;
            goal = null;
            goalRegion = -1;
            flips = 0;
            pathRegion = -1;
            pathable = null;
            // lastChaseGoal is deliberately NOT cleared here: it records what was actually handed to
            // the driver, and clearGoal() runs on the very path that has to retract that order (a
            // dropped sticky target). Clearing it here made the retraction a no-op, so a killed mob's
            // chase order survived and blocked every stage action behind yieldsToLiveWalk.
            clearProgress();
        }
    }

    /**
     * Seek a mob and fight it, the way the roaming grind brain does: swing at whatever the
     * attack driver already reaches, and when nothing is in reach, find the nearest live mob
     * (across ledges - platforms above, below, ropes between) and walk/jump/climb toward it.
     * The next beat re-checks: closer now, swing; still far, keep moving.
     *
     * <p>This is the half the plain {@link #attack} never had: {@code botAttack} only swings
     * at mobs inside its reach box, and its nearest-mob scan is same-ledge only, so a quest
     * bot facing Ratz on a platform overhead stood still forever. Every stage that reads
     * "kill what is in the room" should call this instead - the swings land, the drops fall,
     * and the bot is never a bystander in its own room.
     *
     * <p>Non-blocking by design: the caller is the shared 250ms combat sweep, and one Thread.sleep
     * here would hold every registered bot's beat. One swing per call (the driver's cooldown
     * gates it), then a chase step - the cadence that reads as fighting comes free at 4Hz.
     *
     * <p>Movement goes through the dynamic engine ({@code GCMovement.move}), which paths
     * across the map's own terrain: walks, jumps, drops and rope climbs are its edges, so
     * "climb the rope to the mob's platform" needs nothing from the caller. Unreachable
     * targets are dropped after a no-progress timeout and re-seeked next beat.
     */
    public static void seekAndAttack(Character bot) {
        seekAndAttack(bot, false);
    }

    /**
     * {@link #seekAndAttack(Character)}, optionally restricted to targets the bot can actually
     * REACH.
     *
     * <p>Default behaviour falls back to the nearest live hostile even when nothing is pathable
     * (a mob on a ledge across the room). That is right for a chase - the driver abandons the
     * move after its no-progress window and the next beat re-seeks - but wrong for rooms whose
     * work is "strike what is in range and leave the unreachable to the human": there the
     * fallback keeps re-issuing a walk into a dead end, and the bot never gets to the delivery
     * post.
     *
     * <p>Like the quest hooks this is PERSISTENT per bot, not per call: the combat sweep runs
     * every 250ms from {@link soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot#grindTick()}
     * through the no-arg overload, and a per-call flag would be reset by that beat before the
     * stage's own intent could ever take effect. {@link #clearSeekState} drops it with the rest
     * of the bot's chase state.
     */
    public static void seekAndAttack(Character bot, boolean reachableOnly) {
        seekAndAttack(bot, reachableOnly, NO_LOOT_IDS);
    }

    /** Fight and collect only the quest's named floor items before committing to another chase. */
    public static void seekAndAttack(Character bot, boolean reachableOnly, int[] itemIds) {
        if (bot == null || bot.getMap() == null) {
            return;
        }
        int botId = bot.getId();
        SeekState state = seekStates.computeIfAbsent(botId, ignored -> new SeekState());
        synchronized (state) {
            if (seekStates.get(botId) != state) {
                return; // teardown removed this episode while this beat waited
            }
            state.quietHunt = false;
            if (state.map != bot.getMap()) {
                state.map = bot.getMap();
                state.targetOid = -1;
                state.clearGoal();
                state.pathability.clear();
                // A fresh episode adopts the stage's pending policy. Without this the room's
                // first chase beat ran unrestricted even though the stage had already asked for
                // reachable-only targets.
                state.reachableOnly = pendingReachableOnly(botId);
            }
            if (reachableOnly && !state.reachableOnly) {
                state.pathability.clear();
                state.reachableOnly = true; // sticky: see below
            }
            // Keep the room's hunt policy, but choose a chase from the landing position.
            if (GCMovement.isPortalArriving(bot)) return;
            if (movementShielded(botId) || reactorBeatArmed(bot)) {
                attack(bot); // stage/box work owns steering, even for direct macro callers
                return;
            }
            if (itemIds.length > 0 && pickupBeforeChase(bot, combatLootRadius(bot), itemIds, STEPPED_ON_REACH_SQ)) {
                attack(bot); // collect on the 250ms beat without suppressing shots along the way
                return;
            }
            seekAndAttack(bot, state);
        }
    }

    /** Include the shot's vertical span and drop landing spread (600px for the standard ranged kit). */
    private static double combatLootRadius(Character bot) {
        int reachX = BotAttackDriver.attackReachX(bot);
        int reachY = BotAttackDriver.attackReachY(bot);
        return Math.max(260, reachX + reachY);
    }

    /**
     * The point the movement driver is currently walking to, or null when it holds no goal.
     *
     * <p>Read-only seam used by a quest's combat beat to recognise an order it issued (the
     * looting sweep's walk to a specific drop) without keeping a second copy of that state - a
     * copy that would go stale the moment any other producer replaced the order.
     */
    public static Point moveTargetOf(Character bot) {
        return GCMovement.moveTargetOf(bot);
    }

    /**
     * Matching floor drops within the stepped-on reach of {@code at} - the read-only half of
     * {@link #lootSteppedOn}, exposed so a caller can ask "is something at my goal" without
     * picking it up.
     */
    public static List<MapObject> itemsOnFloorAt(Character bot, Point at, int[] itemIds) {
        if (bot == null || at == null || itemIds == null || itemIds.length == 0) {
            return List.of();
        }
        return BotLogic.checkForItemsOnFloor(bot, at, STEPPED_ON_REACH_PX, itemIds);
    }

    /** Read the driver's live goal, not a flag that could survive a replaced/disappeared drop. */
    public static boolean walkingToLoot(Character bot, int[] itemIds) {
        if (itemIds.length == 0) return false;
        Point goal = GCMovement.moveTargetOf(bot);
        if (goal == null) return false;
        Point pos = bot.getPosition();
        if (Math.abs(pos.x - goal.x) <= 8 && Math.abs(pos.y - goal.y) <= 8) return false;
        for (MapObject object : itemsOnFloorAt(bot, goal, itemIds)) {
            if (object instanceof MapItem drop && canCollectFloorDrop(bot, drop, PartyDrops.MONSTERS_AND_REACTORS)
                    && !claimedByOther(bot, bot.getMap(), drop, PARTY_LOOT_CLAIMS.get(drop))) return true;
        }
        return false;
    }

    /**
     * Whether a pickup walk within {@code radiusPx} should take the wheel THIS beat: a matching
     * drop is on the floor and out of reach. An existing walk to that drop keeps ownership.
     *
     * <p>This exists because looting and chasing were written as two calls in that order
     * ({@code seekAndAttack} then {@code loot}), and {@code loot}'s out-of-reach branch yields
     * to any live move. The chase it just issued is a live move, so the walk-to-the-drop branch
     * never ran: measured on LPQ stage 1, a pass lying 200px away on the bot's own floor was
     * still unpicked 24 macro beats later while the bot climbed away to a mob 800px above. The
     * floor sweep ({@link #lootSteppedOn}) only covers 60px, so everything between 60px and the
     * caller's radius was simply never collected until the room went quiet.
     *
     * <p>The drop goes first; the chase resumes after collection. Only walking reach is extended
     * for a ranged kill: actual pickup still uses the caller's proximity and entitlement rules.
     *
     * @return true when this call took the driver for a pickup walk; the caller must not issue
     *         another move this beat
     */
    public static boolean pickupBeforeChase(Character bot, double radiusPx, int[] itemIds) {
        return pickupBeforeChase(bot, radiusPx, itemIds, PICKUP_REACH_SQ);
    }

    /** Continue or start a walk to reachable room loot; the combat sweep does the actual pickup. */
    public static boolean approachRoomLoot(Character bot, int[] itemIds) {
        return pickupBeforeChase(bot, roomReachPx(bot.getMap()), itemIds, STEPPED_ON_REACH_SQ);
    }

    public enum LootBeat { NONE, COLLECTING, PICKED_UP }

    private enum PartyDrops { MONSTERS, MONSTERS_AND_REACTORS, REACTORS }

    // The macro and combat loops share actual drop identities, not reused map or object ids.
    private static final Map<MapItem, LootClaim> PARTY_LOOT_CLAIMS = Collections.synchronizedMap(new WeakHashMap<>());

    private static final class LootClaim {
        final int botId;
        volatile boolean dispatching = true;

        LootClaim(int botId) {
            this.botId = botId;
        }
    }

    private record LootWalk(MapleMap room, MapItem drop, double reachSq, LootClaim claim) {}

    /** Collect the specified monster items, including party-protected drops. */
    public static LootBeat collectPartyMonsterLoot(Character bot, int[] itemIds, Predicate<BotSM> eligiblePeer) {
        return collectRoomLoot(bot, itemIds, PartyDrops.MONSTERS, eligiblePeer, null);
    }

    /** Also accept party drops produced by a reactor, but not a player's offerings or hand-offs. */
    public static LootBeat collectPartyQuestLoot(Character bot, int[] itemIds) {
        return collectRoomLoot(bot, itemIds, PartyDrops.MONSTERS_AND_REACTORS, null, null);
    }

    /** A live mechanism's offering is not a reactor drop, even if it is a single item. */
    public static LootBeat collectReactorLoot(Character bot, int[] itemIds) {
        return collectRoomLoot(bot, itemIds, PartyDrops.REACTORS, null, null);
    }

    /** Recover a misplaced offering from the specified dropper if the trigger floor is reachable. */
    public static LootBeat collectMisplacedOfferings(Character bot, Map<Integer, Point> triggerFloors, Character dropper) {
        int[] itemIds = triggerFloors.keySet().stream().mapToInt(Integer::intValue).toArray();
        int dropperId = dropper.getId();
        return collectRoomLoot(bot, itemIds, PartyDrops.MONSTERS_AND_REACTORS, null,
                (drop, from) -> drop.getItem() != null && (dropper == bot || drop.isPlayerDrop())
                        && drop.getDropper() instanceof Character source && source.getId() == dropperId
                        && GCMovement.canPathBetween(bot, from, triggerFloors.get(drop.getItemId())));
    }

    private static LootBeat collectRoomLoot(Character bot, int[] itemIds, PartyDrops partyDrops,
                                            Predicate<BotSM> eligiblePeer, BiPredicate<MapItem, Point> canDeliver) {
        int botId = bot.getId();
        SeekState state = seekStates.computeIfAbsent(botId, ignored -> new SeekState());
        synchronized (state) {
            if (seekStates.get(botId) != state) return LootBeat.COLLECTING;
            if (movementShielded(botId) || reactorBeatArmed(bot)) {
                stopPartyLoot(bot, state);
                return LootBeat.COLLECTING;
            }
            MapleMap map = bot.getMap();
            Point position = bot.getPosition();
            List<MapObject> found = BotLogic.checkForItemsOnFloor(bot, position, roomReachPx(map), itemIds);
            if (bot.getMap() != map) return LootBeat.COLLECTING;
            MapItem claim = liveLootTarget(bot, position, state);
            if (claim != null && found.contains(claim) && canCollectFloorDrop(bot, claim, partyDrops)
                    && (canDeliver == null || canDeliver.test(claim, claim.getPosition()))) {
                found = List.of(claim);
            } else {
                stopPartyLoot(bot, state);
                claim = null;
            }
            if (found.isEmpty()) return LootBeat.NONE;
            Predicate<MapItem> admits = lootAdmission(bot, map, position, STEPPED_ON_REACH_SQ, partyDrops, eligiblePeer);
            if (canDeliver != null) admits = admits.and(drop -> canDeliver.test(drop, drop.getPosition()));
            Point goal = claim != null ? GCMovement.moveTargetOf(bot) : null;
            if (goal != null && goal.equals(state.lastChaseGoal)) goal = null;
            long settledBefore = System.currentTimeMillis() - FLOOR_DROP_SETTLE_MS;
            MapItem nearest = null;
            double bestSq = STEPPED_ON_REACH_SQ;
            boolean hasNearbyDrop = false;
            boolean keepWalk = false;
            // Don't run pathfinding while a pickup is already in reach or the driver is on its way.
            for (MapObject object : found) {
                if (!(object instanceof MapItem drop)) continue;
                Point at = drop.getPosition();
                if (at == null) continue;
                double distanceSq = position.distanceSq(at);
                boolean nearer = distanceSq <= bestSq;
                if (!(nearer || (!keepWalk && at.equals(goal))) || !admits.test(drop)) continue;
                // A pickup in reach may still be on a different, one-way platform.
                if (nearer && (canDeliver == null || (GCMovement.isSettled(bot) && canDeliver.test(drop, position)))) {
                    hasNearbyDrop = true;
                    if (drop.getDropTime() <= settledBefore) {
                        nearest = drop;
                        bestSq = distanceSq;
                    }
                } else if (at.equals(goal)) {
                    keepWalk = true;
                }
            }
            if (bot.getMap() != map) return LootBeat.COLLECTING;
            if (hasNearbyDrop) {
                stopHunting(bot);
                if (nearest == null) return LootBeat.COLLECTING; // let new drops land before trying
                long now = movementNowMs();
                Long next = nextSteppedOnPickupAtByBot.get(botId);
                if ((next != null && now < next)
                        || bot.getPosition().distanceSq(nearest.getPosition()) > STEPPED_ON_REACH_SQ) {
                    return LootBeat.COLLECTING;
                }
                int pickedUp = collectSteppedOn(bot, map, nearest, now, partyDrops);
                return pickedUp > 0 ? LootBeat.PICKED_UP : LootBeat.COLLECTING;
            }
            if (keepWalk) return LootBeat.COLLECTING;
            double walkReachSq = canDeliver == null ? STEPPED_ON_REACH_SQ : 0;
            MapItem target = nearestPathableLoot(bot, position, found, walkReachSq, admits);
            if (bot.getMap() != map) return LootBeat.COLLECTING;
            if (target == null) return LootBeat.NONE;
            stopHunting(bot);
            return walkForFloorDrop(bot, map, target, walkReachSq) ? LootBeat.COLLECTING : LootBeat.NONE;
        }
    }

    private static LootClaim claimFloorDrop(Character bot, MapleMap room, MapItem drop) {
        LootClaim previous = PARTY_LOOT_CLAIMS.get(drop);
        if (drop.isPickedUp() || claimedByOther(bot, room, drop, previous)) return null;
        var claim = new LootClaim(bot.getId());
        synchronized (PARTY_LOOT_CLAIMS) {
            if (PARTY_LOOT_CLAIMS.get(drop) != previous) return null;
            PARTY_LOOT_CLAIMS.put(drop, claim);
        }
        return claim;
    }

    /** Release only the pickup walk, never a replacement stage walk. */
    public static void stopPartyLoot(Character bot) {
        SeekState state = seekStates.get(bot.getId());
        if (state == null) return;
        synchronized (state) {
            stopPartyLoot(bot, state);
        }
    }

    private static void stopPartyLoot(Character bot, SeekState state) {
        LootWalk walk = releaseLootWalk(state);
        if (walk != null && walk.room() == bot.getMap() && !movementShielded(bot.getId()) && !reactorBeatArmed(bot)) {
            GCMovement.stopIfTarget(bot, walk.drop().getPosition());
        }
    }

    private static LootWalk releaseLootWalk(SeekState state) {
        LootWalk walk = state.lootWalk;
        if (walk != null) {
            state.lootWalk = null;
            PARTY_LOOT_CLAIMS.remove(walk.drop(), walk.claim());
        }
        return walk;
    }

    private static MapItem liveLootTarget(Character bot, Point position, SeekState state) {
        LootWalk walk = state == null ? null : state.lootWalk;
        if (walk == null || walk.room() != bot.getMap()) return null;
        MapItem drop = walk.drop();
        if (failedPickup(bot, drop, state) || PARTY_LOOT_CLAIMS.get(drop) != walk.claim()
                || !canAccessFloorDrop(bot, drop, PartyDrops.MONSTERS_AND_REACTORS) || isLiveOffering(walk.room(), drop)) {
            return null;
        }
        Point at = drop.getPosition();
        return walk.claim().dispatching || position.distanceSq(at) <= walk.reachSq()
                || at.equals(GCMovement.moveTargetOf(bot)) ? drop : null;
    }

    private static boolean claimedByOther(Character bot, MapleMap room, MapItem drop, LootClaim claim) {
        if (claim == null || claim.botId == bot.getId()) return false;
        if (claim.dispatching) return true;
        BotSM owner = CharacterStorage.getBotById(claim.botId);
        if (!availableCollector(owner, room)) return false;
        Character chr = owner.getChr();
        return !movementShielded(claim.botId) && !reactorBeatArmed(chr)
                && liveLootTarget(chr, chr.getPosition(), seekStates.get(claim.botId)) == drop;
    }

    private static boolean availableCollector(BotSM peer, MapleMap room) {
        return peer != null && peer.getChr().getMap() == room && peer.getChr().getParty() != null
                && PqStageChat.isAvailable(peer) && !peer.status().isFrozen();
    }

    private record PartyCollector(BotSM peer, Point position, SeekState state, MapItem target) {}

    private static List<PartyCollector> partyCollectors(Character bot, MapleMap room, Predicate<BotSM> eligible) {
        Party party = bot.getParty();
        if (party == null) return List.of();
        var peers = new ArrayList<PartyCollector>();
        for (var member : party.getMembers()) {
            int id = member.getId();
            if (id == bot.getId()) continue;
            BotSM peer = CharacterStorage.getBotById(id);
            if (!availableCollector(peer, room) || peer.getChr().getParty() != party
                    || (eligible != null && !eligible.test(peer))
                    || movementShielded(id) || reactorBeatArmed(peer.getChr())) continue;
            Character candidate = peer.getChr();
            Point position = candidate.getPosition();
            SeekState state = seekStates.get(id);
            peers.add(new PartyCollector(peer, position, state, liveLootTarget(candidate, position, state)));
        }
        return peers;
    }

    private static Predicate<MapItem> lootAdmission(Character bot, MapleMap room, Point position, double reachSq,
                                                     PartyDrops partyDrops, Predicate<BotSM> eligible) {
        List<PartyCollector> peers = partyCollectors(bot, room, eligible);
        MapItem target = liveLootTarget(bot, position, seekStates.get(bot.getId()));
        return drop -> canCollectFloorDrop(bot, drop, partyDrops) && !claimedByOther(bot, room, drop,
                PARTY_LOOT_CLAIMS.get(drop)) && (target == drop
                || !peerHasLootPriority(bot, position, drop, peers, reachSq, partyDrops, eligible));
    }

    /** Only an available bot that actually works this item may win by distance. */
    private static boolean peerHasLootPriority(Character bot, Point position, MapItem drop, List<PartyCollector> peers,
                                                double reachSq, PartyDrops drops, Predicate<BotSM> eligible) {
        if (peers.isEmpty()) return false;
        Point at = drop.getPosition();
        double distanceSq = position.distanceSq(at);
        for (PartyCollector peer : peers) {
            if (peer.target() != null) continue;
            Character candidate = peer.peer().getChr();
            double peerSq = peer.position().distanceSq(at);
            if (peerSq > distanceSq || (peerSq == distanceSq && candidate.getId() > bot.getId())) continue;
            if (failedPickup(candidate, drop, peer.state()) || !canAccessFloorDrop(candidate, drop, drops)
                    || (eligible == null && !wantsQuestDrop(peer.peer(), drop))) continue;
            if (peerSq <= reachSq || canWalkToDrop(candidate, at)) return true;
        }
        return false;
    }

    private static boolean wantsQuestDrop(BotSM peer, MapItem drop) {
        return peer instanceof PartyQuestBot pq && pq.wantsQuestLoot(drop.getItemId())
                || peer instanceof OPQBot orbis && orbis.wantsQuestLoot(drop.getItemId());
    }

    private static boolean failedPickup(Character bot, MapItem drop, SeekState state) {
        return state != null && state.pickupMap == bot.getMap() && state.failedPickups.contains(drop);
    }

    private static boolean canWalkToDrop(Character bot, Point at) {
        return !LudiStages.refusesFloor(bot, at) && GCMovement.canPathTo(bot, at.x, at.y);
    }

    private static boolean pickupBeforeChase(Character bot, double radiusPx, int[] itemIds, double pickupReachSq) {
        if (bot == null || bot.getMap() == null || itemIds == null || itemIds.length == 0
                || bot.getPosition() == null) {
            return false;
        }
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            if (movementShielded(bot.getId()) || reactorBeatArmed(bot)) {
                return false; // a staged walk / box beat already owns this beat
            }
            if (walkingToLoot(bot, itemIds)) return true;
            MapleMap room = bot.getMap();
            Point botPos = bot.getPosition();
            List<MapObject> found = BotLogic.checkForItemsOnFloor(bot, botPos, radiusPx, itemIds);
            if (found.isEmpty() || bot.getMap() != room) return false;
            MapItem nearest = nearestPathableLoot(bot, botPos, found, pickupReachSq,
                    lootAdmission(bot, room, botPos, pickupReachSq, PartyDrops.MONSTERS_AND_REACTORS, null));
            if (nearest == null) {
                return false;
            }
            // Retract only the chase order this episode issued, then hand the driver the drop.
            stopOwnChaseGoal(bot, control);
            control.clearGoal();
            return walkForFloorDrop(bot, room, nearest, pickupReachSq);
        }
    }

    private static MapItem nearestPathableLoot(Character bot, Point position, List<MapObject> found,
                                                double pickupReachSq, Predicate<MapItem> admits) {
        MapItem nearest = null;
        double bestSq = Double.MAX_VALUE;
        for (MapObject object : found) {
            if (!(object instanceof MapItem drop)) continue;
            Point at = drop.getPosition();
            if (at == null) continue;
            double distanceSq = position.distanceSq(at);
            if (distanceSq > pickupReachSq && distanceSq < bestSq && admits.test(drop) && canWalkToDrop(bot, at)) {
                nearest = drop;
                bestSq = distanceSq;
            }
        }
        return nearest;
    }

    private static boolean canCollectFloorDrop(Character bot, MapItem drop, PartyDrops partyDrops) {
        if (!canAccessFloorDrop(bot, drop, partyDrops) || isLiveOffering(bot.getMap(), drop)) return false;
        SeekState control = seekStates.get(bot.getId());
        if (control == null) return true;
        synchronized (control) {
            if (control.pickupMap != bot.getMap()) {
                control.pickupMap = bot.getMap();
                control.failedPickups.clear();
            }
            return !control.failedPickups.contains(drop);
        }
    }

    private static boolean canAccessFloorDrop(Character bot, MapItem drop, PartyDrops partyDrops) {
        if (partyDrops == PartyDrops.REACTORS && !(drop.getDropper() instanceof Reactor)) return false;
        Item item = drop.getItem();
        if (item != null && item.getItemId() == ItemId.EPQ_PURIFICATION_MARBLE
                && bot.getMapId() == EllinPqData.FROG_ROOM) {
            // Ellin's leader may hand out several purifiers in one ordinary player drop.
            return item.getQuantity() > 0 && drop.isPlayerDrop()
                    && drop.getDropper() instanceof Character source && source == partyLeader(bot) && !isBot(source)
                    && !DropCommands.isPermanentOwnerLocked(drop) && DropCommands.botCanLoot(bot, drop);
        }
        if (!isFloorLoot(drop) || !(DropCommands.botCanLoot(bot, drop)
                || (!BotLogic.reservedQuestDrop(bot, drop) && isPartySourceDrop(bot, drop, partyDrops)))) return false;
        // A Chief Bandit's Pickpocket bags are bomb fuel, not loot: botCanLoot passes them (they
        // are the bot's own drops) and they register the instant they land, so without this gate
        // the sweep eats them long before BAG_MIN_AGE_MS makes them detonable. The grind layer's
        // sweep carries the same exclusion (GrindLoot.isDetonationBag); here one gate covers every
        // PQ loot path - loot, lootSteppedOn, pickupBeforeChase, the orphan probe.
        return !BotMesoBomb.isDetonationBag(bot.getId(), drop);
    }

    private static boolean isLiveOffering(MapleMap room, MapItem drop) {
        if (!(drop.getDropper() instanceof Character)) return false;
        Item item = drop.getItem();
        if (item == null) return false;
        Point at = drop.getPosition();
        for (Reactor reactor : room.getAllReactors()) {
            if (!reactor.isAlive() || reactor.getReactorType() != 100 || !reactor.getArea().contains(at)) continue;
            var required = reactor.getReactItem(reactor.getEventState());
            if (required != null && required.getLeft() == item.getItemId() && required.getRight() == item.getQuantity()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPartySourceDrop(Character bot, MapItem drop, PartyDrops partyDrops) {
        MapObject source = drop.getDropper();
        if (drop.isPickedUp() || !(partyDrops != PartyDrops.REACTORS && source instanceof Monster
                || partyDrops != PartyDrops.MONSTERS && source instanceof Reactor)) return false;
        int partyId = bot.getPartyId();
        if (partyId == -1) return false;
        drop.lockItem();
        try {
            return partyId == drop.getPartyOwnerIdLocked();
        } finally {
            drop.unlockItem();
        }
    }

    private static int collectFloorDrop(Character bot, MapleMap room, MapItem drop, double reachSq, PartyDrops partyDrops) {
        // The host refuses drops younger than 400ms; that is settling, not a failed pickup.
        if (System.currentTimeMillis() - drop.getDropTime() < FLOOR_DROP_SETTLE_MS) return 0;
        SeekState control = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (control) {
            if (bot.getMap() != room || !canCollectFloorDrop(bot, drop, partyDrops)
                    || bot.getPosition().distanceSq(drop.getPosition()) > reachSq) return 0;
            LootClaim claim = claimFloorDrop(bot, room, drop);
            if (claim == null) return 0;
            try {
                int pickedUp = pickUpQuestDrop(bot, room, drop, -1);
                if (!drop.isPickedUp()) control.failedPickups.add(drop);
                return pickedUp;
            } finally {
                PARTY_LOOT_CLAIMS.remove(drop, claim);
                LootWalk walk = control.lootWalk;
                if (walk != null && walk.drop() == drop) stopPartyLoot(bot, control);
            }
        }
    }

    /** The pet sweep has already checked its pickup range and entitlement. */
    public static void pickUpPetDrop(Character bot, MapleMap room, MapItem drop, int petIndex) {
        if (BotLogic.reservedQuestDrop(bot, drop)) return;
        pickUpQuestDrop(bot, room, drop, petIndex);
    }

    private static int pickUpQuestDrop(Character bot, MapleMap room, MapItem drop, int petIndex) {
        // Pets also collect ordinary loot. Check the quest quota before the pickup changes it.
        boolean questLoot = petIndex < 0 || bot.getParty() != null && wantsQuestDrop(CharacterStorage.getBotById(bot.getId()), drop);
        var pickups = questPickups(bot);
        int itemId;
        int pickedUp;
        synchronized (pickups) {
            if (bot.getMap() != room) return 0;
            if (drop.getMeso() > 0) {
                DropCommands.botLootSingleDrop(bot, drop);
                return 0;
            }
            itemId = drop.getItemId();
            int before = countItem(bot, itemId);
            if (petIndex < 0) {
                DropCommands.botLootSingleDrop(bot, drop);
            } else {
                BotClientBinding.runWithBoundPlayer(bot, () -> bot.pickupItem(drop, petIndex));
            }
            pickedUp = countItem(bot, itemId) - before;
            if (pickedUp <= 0) return 0;
            long now = GCMovement.monotonicNowNanos();
            pickups.values().removeIf(readyAt -> readyAt - now <= 0);
            pickups.put(itemId, now + PICKUP_TO_DROP_GAP_NANOS);
            if (questLoot) requestStageTick(bot, TimeUnit.NANOSECONDS.toMillis(PICKUP_TO_DROP_GAP_NANOS));
        }
        // Reclaiming our own hand-off only moves medals that already counted.
        if (room.getId() == PiratePqData.STAGE_1 && drop.getDropper() != bot) {
            PiratePQBot.announceMedalPickup(bot, room, itemId);
        }
        return pickedUp;
    }

    /**
     * Stop restricting the chase to reachable targets for this bot (the sticky flag set by
     * {@link #seekAndAttack(Character, boolean)}).
     *
     * <p>Sticky on purpose. The stage sets it once per macro tick, while the 250ms combat sweep
     * calls the no-arg overload in between; a per-call flag would be cleared by that beat long
     * before the stage could rely on it. The stage that needs the restriction therefore turns it
     * on and every other stage turns it off, both through the same stage-level call.
     */
    public static void clearReachableOnly(Character bot) {
        setReachableOnly(bot, false);
    }

    /**
     * Set or clear the reachable-only policy for this bot's chase, WITHOUT steering.
     *
     * <p>Kept separate from {@link #seekAndAttack(Character, boolean)} on purpose: that overload
     * both sets the flag and runs a chase beat. A caller that only wants to (re)assert the policy
     * - the quest's per-tick policy refresh - must not also issue a move, because it may run
     * outside the driver's own gates (dead, frozen, off-map).
     */
    public static void setReachableOnly(Character bot, boolean reachableOnly) {
        if (bot == null) {
            return;
        }
        // Recorded as a PENDING intent, not applied to whatever SeekState happens to exist: the
        // policy refresh runs before the chase beat, and on the first beat of a room there is no
        // SeekState yet - writing only into an existing one silently lost the policy, and the bot
        // then chased the unreachable altar ledge (measured goal (588,0)).
        REACHABLE_ONLY_INTENT.put(bot.getId(), reachableOnly);
        SeekState state = seekStates.get(bot.getId());
        if (state == null) {
            return; // consumed when the chase creates its episode
        }
        synchronized (state) {
            if (state.reachableOnly == reachableOnly) {
                return; // already in the requested mode: no state churn on every beat
            }
            if (reachableOnly) {
                state.pathability.clear();
            }
            state.reachableOnly = reachableOnly;
        }
    }

    /**
     * botId -> the chase reachability policy this bot's stage demands. Sticky, and independent of
     * whether a chase episode exists yet: the policy is refreshed at the top of every combat beat
     * while the episode is created by the chase itself, so the two must not be the same object.
     */
    private static final Map<Integer, Boolean> REACHABLE_ONLY_INTENT = new java.util.concurrent.ConcurrentHashMap<>();

    /** Consume the pending policy when a chase episode is created; true when it restricts. */
    private static boolean pendingReachableOnly(int botId) {
        return Boolean.TRUE.equals(REACHABLE_ONLY_INTENT.get(botId));
    }

    private static void seekAndAttack(Character bot, SeekState state) {
        Point pos = bot.getPosition();
        if (pos == null) {
            return;
        }

        BotDebuffState status = BotDebuffState.of(bot);
        if (status != null && status.isFrozen()) return;
        state.escapeGoal = CombatSpacing.escapeCorner(bot, state.escapeGoal);
        if (state.escapeGoal != null) {
            state.clearProgress();
            state.retreatGoal = null;
            state.lastChaseGoal = state.escapeGoal;
            return;
        }
        if (status != null && status.sealPreventsAttack(bot.getJob())) {
            if (state.retreatInProgress(bot, pos)) {
                return;
            }
            state.clearGoal();
            Point back = CombatSpacing.sealedRetreatGoal(bot, pos);
            if (back == null) {
                stopOwnChaseGoal(bot, state);
            } else {
                GCMovement.move(bot, back.x, back.y);
                state.lastChaseGoal = back;
                state.retreatGoal = back;
            }
            return;
        }

        // 1. Swing at whatever is already in the attack driver's reach. One swing per beat:
        //    the driver's own cooldown (720-900ms for the melee/magic profiles) gates what
        //    lands, and the sweep's next beat is the wait the old burst used to sleep out.
        BotAttackDriver.botAttack(bot);

        // 2. Whether the swing landed or not, keep closing on the
        //    chase target. The chase target must be PATHABLE: on a tower whose climb chain
        //    the graph cannot plan end-to-end, the nearest mob sits across a missing link and
        //    the un-pathable chase degrades into walking the bot's own floor under it forever
        //    (the stage-1 report). Prefer the nearest pathable hostile anywhere in the room;
        //    only a room where NOTHING is pathable keeps a plain nearest - and only one close
        //    enough to be worth a blind walk (steering is still better than standing, and the
        //    graph may bake later).
        Monster target = seekPathableTarget(bot, pos, state);
        if (target == null) {
            // The room is quiet. Retract the goal THIS chase handed the driver: a live chase order is
            // invisible to every later stage action (the ready-party parks, the post-work delivery and
            // the follow beat all yield to a live move), so leaving it behind parks the bot on its
            // last kill spot - the reported "kills the mob, then just stands there".
            stopOwnChaseGoal(bot, state);
            state.clearGoal();
            if (seekTraceEnabled(bot.getId())) {
                seekTrace(bot, state, null, null, null, null, "no-target");
            }
            return; // the room is quiet (or nothing reachable); hold position this beat
        }

        // Attack reach and approach distance are separate: a projectile may fire while closing,
        // but ordinary fights stop inside the same comfort band as the grind layer.
        Point mp = target.getPosition();
        boolean inReach = BotAttackDriver.canReach(bot, target);
        if (inReach && !GCMovement.isSettled(bot)) {
            return; // preserve the existing landing order during a jump/knockback
        }
        PathabilityVerdict approach = state.pathability.get(target.getObjectId());
        boolean ledgeShot = inReach && (state.reachableOnly || !approach.pathable())
                && GCMovement.onDifferentLedge(bot.getMap(), pos.x, pos.y, mp.x, mp.y);
        if (inReach && (!BotAttackDriver.isProjectile(bot) || ledgeShot
                || (Math.abs(mp.x - pos.x) <= CombatSpacing.approachX(bot)
                && (target.isBoss() || Math.abs(mp.y - pos.y) <= CombatSpacing.approachY(bot))))) {
            // Hold the same 80%-of-reach band as grinding, not the edge of the attack box.
            // Cross-ledge shots keep their firing platform even when that band is unreachable.
            state.clearProgress();
            // Finish a committed kite step; stopping it on the next cooldown beat cuts a 90px
            // retreat into a few pixels and leaves a chasing mob inside the comfort band.
            if (state.retreatInProgress(bot, pos)) {
                return;
            }
            Point back = standoffGoal(bot, pos, mp, state);
            if (back == null) {
                stopOwnChaseGoal(bot, state);
                return; // at a firing position: hold it, never walk on top of the target
            }
            // A projectile kit with the mob already inside its comfort band steps back out of it,
            // firing on the move - the same rule the grind layer's ranged style kites by.
            state.lastChaseGoal = GCMovement.moveTracking(bot, back.x, back.y, CHASE_LEASH_PX);
            state.retreatGoal = state.lastChaseGoal;
            if (seekTraceEnabled(bot.getId())) {
                seekTrace(bot, state, target, mp, null, back, "standoff");
            }
            return;
        }
        state.retreatGoal = null;

        // LIVE PIXEL, STABLE REGION: the nav layer must not have its goal's REGION flip beat to beat
        // (a live mob's floor point on an airborne arc probes a DIFFERENT foothold, so the committed
        // climb edge is discarded mid-rope and the bot paces under the mob forever). That stability is
        // the region-stable gate's job, further down: it holds a candidate goal whose region differs
        // for CHASE_PLATFORM_DRIFT_BEATS beats. Because that gate protects the whole goal, the code
        // here is free to aim at the mob's accurate, live floor point every beat - x and row alike.
        //
        // Pinning x (an older behaviour) was the stage-1 "追着上方怪小步卡顿、上不去" bug: a mob above
        // the bot never reads same-level, so tx stayed at the FIRST-SEEN x forever - the bot walked to
        // a stale pixel, the no-progress watchdog abandoned the move, and the seek's retarget memo
        // (that same stale x) then refused to re-arm it: the bot hung on the rope until the 4s seek
        // deadline wiped state. Following the live x fixes that.
        Point mobFloor = GCMovement.groundPointBelow(bot.getMap(), mp.x, mp.y);
        Point anchorFloor = state.anchorFloor;
        int tx;
        int ty;
        if (anchorFloor == null || mobFloor == null) {
            anchorFloor = new Point(mp.x, (mobFloor != null) ? mobFloor.y : mp.y);
            state.anchorFloor = anchorFloor;
            state.drift = 0;
            tx = anchorFloor.x;
            ty = anchorFloor.y;
        } else if (Math.abs(mobFloor.y - anchorFloor.y) <= FLOOR_SNAP_BAND_PX) {
            // Follow the mob's live x AND its live row. The pinned anchor used to supply the y here
            // whenever the mob's floor probe stayed inside FLOOR_SNAP_BAND_PX, and on this tower the
            // shelf steps are 56px apart while the band is 60 - so a mob that walked up one shelf was
            // ALWAYS inside the band and the goal stayed on the BOT'S row (verified: mob at -513 with
            // goal y=-450). The bot then paced left-right underneath a mob it never aimed at, and once
            // it did climb, the stale row below dragged it back down. The region-stable gate below is
            // what keeps a committed climb/jump edge alive; a frozen y is not needed for that.
            anchorFloor = new Point(mp.x, mobFloor.y);
            state.anchorFloor = anchorFloor;
            state.drift = 0;
            tx = mp.x;
            ty = mobFloor.y;
        } else {
            int drift = ++state.drift;
            if (drift >= CHASE_PLATFORM_DRIFT_BEATS) {
                anchorFloor = new Point(mp.x, mobFloor.y);
                state.anchorFloor = anchorFloor;
                state.drift = 0;
                state.clearProgress();
                tx = mp.x;
                ty = mobFloor.y;
            } else {
                tx = anchorFloor.x; // hold the pinned platform through the off-platform blip
                ty = anchorFloor.y;
            }
        }

        // Some quest rooms seat their prize mob on a ledge the nav graph cannot climb TO (a
        // pedestal with no upward edges - LPQ's Alishar). Chasing the mob's own platform would
        // re-issue an unwalkable goal every tick, so aim for the floor UNDER the mob instead:
        // the bot ends up standing beneath it, which is a real fight position (the boss reach
        // box is vertically padded) and a far better crowd position than the doorway.
        // Memoized per goal-region: the region gate below pins the goal for whole seconds at a
        // time, so re-running a full A* on every beat while pinned is pure waste (and the trace
        // call would double it). The cache is re-verified whenever the goal's region changes.
        boolean pathable = pathableMemo(bot, tx, ty, state);
        if (!pathable) {
            Point underMob = GCMovement.groundPointBelow(bot.getMap(), mp.x, mp.y + 1);
            if (underMob != null && Math.abs(underMob.y - ty) > 20
                    && pathableMemo(bot, mp.x, underMob.y, state)) {
                tx = mp.x;
                ty = underMob.y;
            }
        }
        if (state.reachableOnly && approach != null && approach.firingPosition() != null) {
            tx = approach.firingPosition().x;
            ty = approach.firingPosition().y;
        }

        // REGION-STABLE GOAL GATE (the unified fix for the whole region-flip family): the anchor
        // branches above still emit a goal whose nav region can differ from the one the bot is
        // actually being driven to — the sameLevel branch follows the live pixel into a gap, a
        // drift re-pin lands on a neighbouring row, and any of them discards the committed climb
        // edge MID-ROPE. Whatever the branch decided, the goal that reaches GCMovement.move must
        // hold ONE region for the whole approach: a candidate goal in a new region is held back
        // until CHASE_FLIP_BEATS consecutive flipping beats prove the mob really changed
        // platforms — then the new region is adopted and the progress clock restarts. This is the
        // single place the invariant is enforced; the anchor bookkeeping above stays heuristic.
        Point issued = stableChaseGoal(bot, new Point(tx, ty), state);
        tx = issued.x;
        ty = issued.y;

        // Progress bookkeeping: a chase that moves the bot nowhere for a while is dropped so
        // the next beat seeks something else instead of walking into a wall forever. "Nowhere"
        // means NOT CLOSING on the mob — raw displacement (the old test) renews the deadline for
        // a left-right sway whose stride exceeds the epsilon, which is exactly the treadmill the
        // field traces showed. The manhattan distance to the mob is the honest measure: any
        // real approach beats the best-seen by the epsilon; swaying never does.
        int mobDist = Math.abs(pos.x - mp.x) + Math.abs(pos.y - mp.y);
        // A WALKING mob never lets the manhattan best improve: it walks away as fast as the bot closes,
        // so the distance oscillates inside a band and "closed by 20px more than ever before" never
        // happens. Judged that way the chase timed out every 4s, dropped the target and re-armed it a
        // beat later - the bot lost its order on a timer. An IN-REACH beat is not progress either:
        // those hold their position above and never reach this deadline. So the deadline only ever
        // measures a genuine approach, and "no closer for 4s" is exactly the unreachable-mob case it
        // exists to detect. The reach test itself would be an X-only radius otherwise, which admits a
        // mob 80px straight up through a 60px reach box or one on a ledge above.
        if (mobDist < state.bestDist - PROGRESS_EPS_PX) {
            state.bestDist = Math.min(state.bestDist, mobDist);
            state.deadline = movementNowMs() + RETARGET_TIMEOUT_MS;
        } else if (movementNowMs() > state.deadline) {
            if (seekTraceEnabled(bot.getId())) {
                seekTrace(bot, state, target, mp, mobFloor, issued, "timeout");
            }
            // Drop the MOB and retract the order it produced. Leaving the goal behind is not a
            // harmless leftover: a tracked order keeps the driver walking (it is not retired on
            // contact), and isStuckCheckExempt stands the stall watchdog down while one is live - so
            // an unreachable mob would silence the bot for as long as it exists. The next beat seeks
            // afresh (targetOid cleared), so giving up on one target costs nothing.
            stopOwnChaseGoal(bot, state);
            state.targetOid = -1;
            state.clearGoal();
            return;
        }

        // Compare with the driver's ACTUAL goal, not a memo of our last command. A pickup/park can
        // replace it between beats; "has any target" must not suppress the upward chase. This is a
        // TRACKING order (see GCMovement.moveTracking): the goal is a live body, so sliding it keeps
        // the no-progress clock running and contact stands the movement down instead of retiring it.
        state.lastChaseGoal = GCMovement.moveTracking(bot, tx, ty, CHASE_LEASH_PX);
        if (seekTraceEnabled(bot.getId())) {
            seekTrace(bot, state, target, mp, mobFloor, issued, "chase");
        }
    }

    /** Grinding's ranged-style kite step, limited to the bot's own floor so it cannot lose a ledge shot. */
    private static Point standoffGoal(Character bot, Point pos, Point mp, SeekState state) {
        if (MovementStylePolicy.forBot(bot) != MovementStyle.RANGED) {
            return null;
        }
        long now = movementNowMs();
        int step = state.spacing.retreatStep(Math.abs(mp.x - pos.x), now);
        if (step == 0) return null;
        if (GCMovement.onDifferentLedge(bot.getMap(), pos.x, pos.y, mp.x, mp.y)) {
            return null; // a shot across a gap IS this position: never trade it for distance
        }
        int dir = (pos.x >= mp.x) ? 1 : -1; // step further from the mob
        // Measured from the BOT, never from the mob's own x: a target taken on the mob's far
        // side is a walk straight through it, and a chasing mob meets the bot in the middle.
        Point ground = GCMovement.groundPointBelow(bot.getMap(), pos.x + dir * step, pos.y);
        // Only a row the bot can already stand on: a point over the ledge edge would walk it off
        // the platform instead of backing away, so an edge honestly reads as "no room to retreat".
        if (ground == null || Math.abs(ground.y - pos.y) > STANDOFF_ROW_PX
                || GCMovement.onDifferentLedge(bot.getMap(), pos.x, pos.y, ground.x, ground.y)) return null;
        state.spacing.retreated(now);
        return ground;
    }

    /**
     * How far the retreat target may sit off the bot's own row and still count as the same floor
     * (a slope, a step, a stacked anchor - not the drop past a ledge edge).
     */
    private static final int STANDOFF_ROW_PX = 40;

    /**
     * Retract the chase goal this episode handed the driver, and only that one.
     *
     * <p>A quiet room ends the order, and the driver has to be told: every stage action (ready-party
     * parks, the post-work delivery, the follow beat) yields to a live move, so a chase goal left
     * pointing at a dead mob's last pixel silently blocks them until the driver's own no-progress
     * timeout - the reported "kills the mob, then just stands there". {@link GCMovement#stopIfTarget}
     * checks the live goal first, so a pickup, park or follow that superseded the chase is safe.
     */
    private static void stopOwnChaseGoal(Character bot, SeekState state) {
        Point goal = state.lastChaseGoal;
        state.lastChaseGoal = null;
        state.retreatGoal = null;
        if (goal != null) {
            GCMovement.stopIfTarget(bot, goal);
        }
    }

    /** End only this hunt's steering; a newer pickup, NPC walk or portal order must survive. */
    public static void stopHunting(Character bot) {
        SeekState state = seekStates.get(bot.getId());
        if (state == null) return;
        synchronized (state) {
            state.quietHunt = false;
            stopOwnChaseGoal(bot, state);
            state.targetOid = -1;
            state.clearGoal();
        }
    }

    // ── Field trace (the LPQ stage-1 treadmill diagnostics): a GM toggles a per-bot trace with
    // !gcmove trace <botId>; each seek beat then logs one line — the target, its floor probe,
    // the emitted goal, the sticky target and the driver's own nav state. The line is the
    // production half of the harness-vs-field divergence hunt (the harness reproduces none of
    // the reported shapes on this map with correct WZ spans).
    private static final Map<Integer, Long> SEEK_TRACE_UNTIL = new java.util.concurrent.ConcurrentHashMap<>();

    public static void toggleSeekTrace(int botId, long durationMs) {
        if (durationMs <= 0) {
            SEEK_TRACE_UNTIL.remove(botId);
        } else {
            SEEK_TRACE_UNTIL.put(botId, movementNowMs() + durationMs);
        }
    }

    private static boolean seekTraceEnabled(int botId) {
        return movementNowMs() < SEEK_TRACE_UNTIL.getOrDefault(botId, 0L);
    }

    private static void seekTrace(Character bot, SeekState state, Monster target, Point mp,
                                  Point mobFloor, Point goal, String reason) {
        org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PqActions.class);
        log.info("[seek-trace] bot={} thread={} reason={} pos={} target={} oid={} mobPos={} mobFloor={} goal={} sticky={} drift={} pathable={} bestDist={} remainingMs={} driver={}",
                bot.getId(), Thread.currentThread().getName(), reason, bot.getPosition(),
                target == null ? -1 : target.getId(), target == null ? -1 : target.getObjectId(),
                mp, mobFloor, goal, state.targetOid, state.drift, state.pathable,
                state.bestDist, Math.max(0L, state.deadline - movementNowMs()), GCMovement.movementStateReport(bot));
    }

    /**
     * The goal the driver is actually steered with: the candidate from the anchor bookkeeping, or
     * the PREVIOUS issued goal while the candidate's nav region still differs from it. A goal whose
     * region changes beat to beat is what makes the driver discard the committed climb/jump edge
     * mid-flight (reuseCommittedEdge sees previousTargetRegionId != targetRegionId and drops it) —
     * the bot replans from the bottom and paces under the mob. Holding the candidate until
     * CHASE_FLIP_BEATS consecutive flipping beats prove the mob moved platforms keeps every issued
     * goal region-stable for the whole approach, whichever anchor branch produced it.
     *
     * <p>Peek-only region reads (no bake join). Unbaked graph or region-less point: no answer, the
     * candidate passes through and the state is dropped — never strand a chase on an unanswerable
     * gate. This NEVER returns null: during a flip hold it returns the HELD goal, so the caller
     * re-issues it (idempotent for the driver) and keeps the driver's goal in flight — re-issuing
     * the held goal each beat is what re-arms the move if the driver's own no-progress watchdog
     * abandoned it mid-climb (the stage-1 "hangs until the 4s deadline" report).
     */
    private static Point stableChaseGoal(Character bot, Point candidate, SeekState state) {
        int candidateRegion = GCMovement.peekRegionIdAt(bot.getMap(), candidate.x, candidate.y);
        if (candidateRegion < 0) {
            // -1 (no ledge) or -2 (unbaked): cannot gate on region. Issue directly, and reset so a
            // later answerable beat re-arms the gate from whatever the driver last saw.
            state.goal = null;
            state.goalRegion = -1;
            state.flips = 0;
            return candidate;
        }
        int lastRegion = state.goalRegion;
        if (lastRegion < 0) {
            // First gated beat: issue and pin.
            state.goal = candidate;
            state.goalRegion = candidateRegion;
            state.flips = 0;
            return candidate;
        }
        if (candidateRegion == lastRegion) {
            // Same region: the live pixel may move within the platform (patrol tracking) — adopt
            // it and clear the flip tally.
            state.goal = candidate;
            state.flips = 0;
            return candidate;
        }
        // Region flip: hold the previous goal until the flip proves persistent.
        int flips = ++state.flips;
        if (flips < CHASE_PLATFORM_DRIFT_BEATS) {
            return state.goal;
        }
        // Persistent flip: the mob really changed platforms — adopt the candidate, restart.
        state.goal = candidate;
        state.goalRegion = candidateRegion;
        state.flips = 0;
        state.clearProgress();
        return candidate;
    }

    /**
     * {@link GCMovement#canPathTo}, memoized per (goal nav region, goal surface Y): the region
     * gate above keeps the goal in one region for whole seconds, so the beat-by-beat A* re-check
     * is only meaningful when that changes. Region alone is NOT a sufficient key: one region can
     * be two platforms split by a gap (map 1020000 r11's walkway pair), and a verdict from one
     * platform must not serve a goal on the other. The goal's probed surface Y is the platform
     * discriminator — only a goal whose region AND floor both match the memo can skip the A*.
     */
    private static boolean pathableMemo(Character bot, int x, int y, SeekState state) {
        int region = GCMovement.peekRegionIdAt(bot.getMap(), x, y);
        Point surface = GCMovement.groundPointBelow(bot.getMap(), x, y);
        int surfaceY = (surface != null) ? surface.y : y;
        if (region >= 0 && region == state.pathRegion
                && surfaceY == state.pathSurfaceY && state.pathable != null) {
            return state.pathable;
        }
        boolean pathable = GCMovement.canPathTo(bot, x, y);
        if (region >= 0) {
            state.pathRegion = region;
            state.pathSurfaceY = surfaceY;
            state.pathable = pathable;
        }
        return pathable;
    }

    /**
     * Keep a pathable sticky target; otherwise prefer another pathable mob. Re-selecting the
     * same unreachable fallback keeps its episode's deadline rather than resetting progress.
     *
     * <p>Selection: the nearest live hostile the nav graph can actually reach - across the WHOLE
     * room, not just a radius around the bot (the LPQ stage-4 door rooms' only mob sits 914-964px
     * from the entry portal, and a horizontal cap made the room read as quiet). Only when nothing
     * in the room is pathable does the plain nearest fallback apply, and only inside
     * {@link #BLIND_STEER_RANGE_X} - walking blindly at a mob across a map the graph cannot route
     * would just pin the bot to a wall.
     */
    private static Monster seekPathableTarget(Character bot, Point pos, SeekState state) {
        int sticky = state.targetOid;
        if (sticky >= 0) {
            MapObject mo = bot.getMap().getMapObject(sticky);
            if (mo instanceof Monster m && isHuntTarget(bot, m, pos)
                    && isPathable(bot, m, state)) {
                return m;
            }
            state.targetOid = -1; // gone, outside the stack, or unreachable
        }
        Monster nearest = null;
        double nearestSq = Double.MAX_VALUE;
        Monster nearestPathable = null;
        double nearestPathableSq = Double.MAX_VALUE;
        boolean quiet = true;
        for (Monster m : bot.getMap().getAllMonsters()) {
            if (!isHuntTarget(bot, m, pos)) {
                continue;
            }
            quiet = false; // an unreachable target is not a lull between waves
            Point mp = m.getPosition();
            // A monster standing somewhere this kit may not walk (stage 5's golem floor) is not a
            // target at all: it is neither the reachable choice nor the blind-steer fallback.
            // Filtering it here, before either candidate list, is what keeps the chase from ever
            // producing the order - cancelling an issued order would only last until the next beat.
            if (soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiStages.refusesFloor(bot, mp)) {
                continue;
            }
            double dsq = pos.distanceSq(mp);
            if (dsq < nearestSq && isBlindSteerRange(pos, mp)) {
                nearestSq = dsq;
                nearest = m;
            }
            if (dsq < nearestPathableSq && isPathable(bot, m, state)) {
                nearestPathableSq = dsq;
                nearestPathable = m;
            }
        }
        state.quietHunt = quiet;
        if (!quiet) state.endWait(bot);
        else if (sticky >= 0) requestStageTick(bot, STAGE_TICK_NUDGE_MS);
        Monster chosen = nearestPathable != null ? nearestPathable
                : (state.reachableOnly ? null : nearest);
        state.targetOid = chosen != null ? chosen.getObjectId() : -1;
        // Re-selecting the SAME unreachable fallback is still the same chase episode. Keep
        // its progress clock, but switch immediately if another mob has become pathable.
        if (state.targetOid != sticky) state.clearGoal();
        return chosen;
    }

    /**
     * Whether the bot's graph can plan a route to this mob's floor (or a firing position for
     * a reachable-only stage). Peek-only: never build a graph on the combat beat.
     *
     * <p>The answer is cached per (bot, mob) for a beat-window: the sweep calls this on every
     * mob in the room every 250ms, and each call walks the nav graph's region data - a
     * per-beat re-plan for a chase that is already under way is wasted work (the sticky check
     * re-plans too), so a mob keeps its last verdict briefly. Short on purpose: a mob that
     * wanders onto an unreachable ledge must be released soon after, not at the timeout.
     */
    private static final long PATHABILITY_TTL_MS = 1_000;
    /**
     * A verdict and the instant it was taken, in ONE entry: the read can never see a stamp
     * without its verdict. The two-map shape (stamp here, verdict there) raced every writer -
     * the read path unboxed a Boolean that a concurrent re-stamp or the stop-time clear could
     * have absent while the stamp was still present (NPE on the shared combat sweep).
     */
    private record PathabilityVerdict(long takenAtMs, boolean pathable, Point firingPosition) {
    }
    private static boolean isPathable(Character bot, Monster m, SeekState state) {
        Point mp = m.getPosition();
        if (mp == null) {
            return false;
        }
        int key = m.getObjectId();
        long now = movementNowMs();
        PathabilityVerdict memo = state.pathability.get(key);
        if (memo != null && now - memo.takenAtMs() < PATHABILITY_TTL_MS) {
            return memo.pathable();
        }
        Point ground = GCMovement.groundPointBelow(bot.getMap(), mp.x, mp.y);
        int ty = (ground != null) ? ground.y : mp.y;
        boolean pathable = GCMovement.canPathTo(bot, mp.x, ty);
        Point firing = !pathable && state.reachableOnly ? findFiringPosition(bot, m) : null;
        pathable |= firing != null;
        state.pathability.put(key, new PathabilityVerdict(now, pathable, firing));
        return pathable;
    }

    /**
     * Search actual standable surfaces inside the attack box, not the mob's inaccessible floor.
     * The box is only a prefilter: the shottable set is a wedge, so the point GCMovement settles
     * on is checked against withinRangedArc before it is offered as a ledge.
     */
    private static Point findFiringPosition(Character bot, Monster mob) {
        java.awt.Rectangle bounds = BotAttackDriver.firingPositions(bot, mob);
        if (bounds == null) return null;
        Point target = mob.getPosition();
        return GCMovement.nearestReachableGround(bot, bounds,
                shot -> BotAttackDriver.withinRangedArc(shot, target, mob));
    }

    /**
     * Release every per-bot table this class keeps for a stopped/despawned quest bot (seek /
     * chase / probe / stage-walk shield / trace state) so none of them grows for the life of
     * the process. The shield and the !gcmove trace were the two entries left out of this
     * release: only a later {@code movementShielded}/{@code seekTraceEnabled} read removed an
     * expired entry, and a stopped bot is never read again - one entry per shielded/traced
     * bot, kept forever (the same leak family as the wait-spot sets d79b87e closed).
     */
    public static void clearSeekState(int botId) {
        SeekState state = seekStates.get(botId);
        if (state != null) {
            synchronized (state) {
                seekStates.remove(botId, state);
                releaseLootWalk(state);
            }
        }
        orphanProbeAtByBot.remove(botId);
        REACHABLE_ONLY_INTENT.remove(botId);
        HUNT_FILTER.remove(botId);
        stageWalkShieldUntilByBot.remove(botId);
        SEEK_TRACE_UNTIL.remove(botId);
        nextSteppedOnPickupAtByBot.remove(botId);
    }

    /**
     * Whether this mob is a legitimate chase target from {@code pos}: hostile and inside the
     * room's vertical stack. There is deliberately no horizontal radius: a quest room is ONE
     * room, and a fixed |dx| cap silently turned every wider room into a "quiet" one - LPQ's
     * stage-4 door rooms (922010401..405, 1866px wide) seat their only mob 914-964px from the
     * entry portal, so the bot stood at the door until a real player walked in and the mob (which
     * only a real client can move) drifted into the old radius. Horizontal reach is the nav
     * graph's answer ({@link #isPathable}), never a constant.
     */
    private static boolean isHuntTarget(Character bot, Monster m, Point pos) {
        if (m == null || !m.isAlive()) {
            return false;
        }
        Point mp = m.getPosition();
        return mp != null && Math.abs(mp.y - pos.y) <= SEEK_STACK_RANGE_Y && huntFilterAdmits(bot, m);
    }

    /**
     * Optional per-bot restrictions on top of normal hostile targeting.
     *
     * <p>A content type whose room holds monsters on <em>your own</em> side needs this: Monster
     * Carnival's arena contains both parties' summons in one map object list, and the engine
     * awards CP for any kill without checking whose monster it was. A bot that simply hunts the
     * nearest mob therefore farms its own side's summons instead of fighting the other side's.
     * The predicate is per-bot and sticky, like the reachability policy, because the combat sweep
     * runs on its own 250ms beat between stage ticks.
     */
    private static final Map<Integer, java.util.function.Predicate<Monster>> HUNT_FILTER =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Restrict (or clear, with {@code null}) which monsters this bot may hunt.
     *
     * <p>Called from the owning stage when entering a room, so it must stay cheap; the arena's
     * own side predicate reads a captured team number and the monster's, both plain field reads.
     */
    public static void setHuntFilter(Character bot, java.util.function.Predicate<Monster> filter) {
        if (bot == null) {
            return;
        }
        int botId = bot.getId();
        if (filter == null) {
            HUNT_FILTER.remove(botId);
        } else {
            HUNT_FILTER.put(botId, filter);
        }
    }

    /**
     * Whether this monster is hostile and passes the bot's optional hunt filter. Chases,
     * swings and area attacks must all exclude friendly escorts such as Moon Bunny.
     */
    public static boolean huntFilterAdmits(Character bot, Monster m) {
        var stats = m.getStats();
        if ((stats != null && stats.isFriendly()) || SpotFinder.isProtectedAreaBoss(m)) return false;
        int mapId = bot.getMapId();
        if (AriantPqData.isArena(mapId) && !AriantPqData.canWeaken(m)) return false;
        if (BalrogPqData.isInactive(mapId, m)) return false;
        if (mapId == EllinPqData.FROG_ROOM && !EllinPqData.canWeaken(m)) return false;
        if (PyramidPqData.isForbidden(m.getId()) && PyramidPqData.isPyramidMap(mapId)) return false;
        // Fast path for every content type that never installs a filter: `isEmpty` on a concurrent
        // map is a cheap size read, while the `get` below would hash a bot id on each of the
        // sweep's 250ms beats for every monster in the room.
        if (HUNT_FILTER.isEmpty()) {
            return true;
        }
        java.util.function.Predicate<Monster> filter = HUNT_FILTER.get(bot.getId());
        return filter == null || filter.test(m);
    }

    /**
     * Whether a mob is close enough to blindly walk at when the graph cannot plan a route to
     * anything in the room (see {@link #BLIND_STEER_RANGE_X}). Reachable mobs ignore this.
     */
    private static boolean isBlindSteerRange(Point pos, Point mobPos) {
        return Math.abs(mobPos.x - pos.x) <= BLIND_STEER_RANGE_X;
    }

    /** Pick up matching drops near a point. Returns how many items were gathered. */
    public static int loot(Character bot, Point at, double radiusPx, int[] itemIds) {
        if (bot == null || at == null || bot.getMap() == null) {
            return 0;
        }
        // The radius is px; BotLogic.checkForItemsOnFloor squares it once at the engine boundary
        // (the old call here passed px through unsquared, so "2_000" scanned a ~45px circle
        // around the bot's feet - the "bots do not pick up the passes" report).
        MapleMap room = bot.getMap();
        List<MapObject> found = BotLogic.checkForItemsOnFloor(bot, at, radiusPx, itemIds);
        if (bot.getMap() != room) return 0;
        if (found.isEmpty()) {
            // The caller's radius is a kill's neighbourhood, so a drop that landed outside it
            // (a ranged kill's shot, a knockback slide) is invisible here - the deleted 2000px
            // cleanup sweep used to cover that blind ring, and its completeness was never
            // re-homed (f4043a1/317bfbc). The room-wide orphan probe restores the VISIBILITY
            // half at a paced cadence: it may start a walk to the drop; the pickup itself
            // still happens up close on a later scan (the engine's pickupItem has no distance
            // check, so a grab from here would teleport the item).
            sweepOrphanDropOutside(bot, room, radiusPx, itemIds);
            return 0;
        }
        // Never take a multi-piece stack: the item-triggered reactors read their stack five
        // seconds after it lands and match it by identity, so picking one up cancels it.
        // Never take an addressed pile either: a drop flagged permanent-owner is somebody's
        // hand-off (the leader's), not floor loot - the same rule botCanLoot enforces for the
        // sweep paths; without it a qty-1 hand-off is read as a pass and the party's stock
        // ping-pongs between the bots. At most LOOT_INLINE_MAX pickups run inline (each
        // carries a 100ms stagger): an overflow pile waits for the next macro tick, far below
        // the drops' own despawn - a wide sweep can no longer freeze a busy stage tick.
        // Pickup must be proximity-honest: the engine's pickupItem has no distance check (a
        // real client walks to the item first), so an item outside the bot's pickup reach
        // teleports to it if grabbed from here - the reported vacuum pickup. Anything in
        // reach is picked this tick; anything farther, the bot starts WALKING to the nearest
        // one and the sweep finishes up close on a later tick. This is what keeps a ranged
        // kill's drop reachable without a whole-room grab.
        Point botPos = bot.getPosition();
        var drops = PartyDrops.MONSTERS_AND_REACTORS;
        Predicate<MapItem> admits = lootAdmission(bot, room, botPos, PICKUP_REACH_SQ, drops, null);
        List<MapItem> reachable = new ArrayList<>();
        MapItem nearestOutOfReach = null;
        double walkSq = Double.MAX_VALUE;
        for (MapObject o : found) {
            if (!(o instanceof MapItem drop) || !admits.test(drop)) continue;
            Point ip = drop.getPosition();
            double dsq = botPos.distanceSq(ip);
            if (dsq <= PICKUP_REACH_SQ) {
                reachable.add(drop);
                if (reachable.size() == LOOT_INLINE_MAX) break;
            } else if (dsq < walkSq && !LudiStages.refusesFloor(bot, ip)) {
                walkSq = dsq;
                nearestOutOfReach = drop;
            }
        }
        if (reachable.isEmpty()) {
            // No live move to override: seekAndAttack/approachUnder own the walk while one
            // is in flight (a loot walk issued over it would yank the bot off its chase).
            // The re-issue replans from the CURRENT pixel once the driver is idle.
            if (nearestOutOfReach != null && !GCMovement.isMoving(bot)) {
                walkForFloorDrop(bot, room, nearestOutOfReach, PICKUP_REACH_SQ);
            }
            return 0;
        }
        int pickedUp = 0;
        for (MapItem drop : reachable) {
            pickedUp += collectFloorDrop(bot, room, drop, PICKUP_REACH_SQ, drops);
            blockingSleep(100);
        }
        return pickedUp;
    }

    /**
     * The band {@code walkTo} treats as "already standing on the target": the driver's own
     * PRECISE arrival box (GCMovementDriver.reachedMoveTarget's moveTargetPrecise branch).
     * A parked bot re-asking for its spot must not re-arm the walk - the re-arm is what used
     * to overwrite a live loot/reclaim walk issued earlier the same tick, so the pickup walk
     * never got a driver tick and the out-of-reach drop it was for stayed orphaned.
     */
    static final int ARRIVAL_EPS_PX = 8;

    /**
     * How close the bot must stand to a drop before picking it up - one reach for every
     * proximity-honest pickup in this class (loot, the delivery post, the reclaim walk):
     * the engine's pickupItem has no distance check, so "close" is this class's rule.
     */
    /**
     * Whether the bot already stands within hand-off reach of a point.
     *
     * <p>The one definition of that reach: the delivery post, the reclaim walk and the bonus
     * stage's NPC beat all share it, so a bot never has to walk to a point it is already standing
     * on. Exposed rather than copied - a second constant would drift from this one.
     */
    public static boolean withinPickupReach(Character bot, Point at) {
        return bot != null && at != null && bot.getPosition() != null
                && bot.getPosition().distanceSq(at) <= PICKUP_REACH_SQ;
    }

    /** The hand-off / pickup reach, in px squared. */
    private static final double PICKUP_REACH_SQ = 150.0 * 150.0;

    /**
     * The pickup box a real client uses for an item it walks over ({@code LOOT_PICKUP_PX} in the
     * grind layer, the same 60px the engine's own client pickup animation covers). Deliberately
     * tighter than {@link #PICKUP_REACH_SQ}: this reach is for drops the bot is ALREADY standing
     * on, so it must never read as a ranging grab.
     */
    private static final double STEPPED_ON_REACH_SQ = 60.0 * 60.0;
    /** The same reach in px, for the engine-facing scan (which takes px and squares it itself). */
    private static final double STEPPED_ON_REACH_PX = 60.0;

    /**
     * The beat between two stepped-on pickups while fighting. A player's client sweeps a drop it
     * walks over on the next animation frame; a bot that emptied a whole pile in one combat beat
     * would read as a vacuum. Same order as the grind layer's {@code LOOT_GAP_MIN/MAX_MS}.
     */
    private static final long STEPPED_ON_PICKUP_GAP_MIN_MS = 80L;
    private static final long STEPPED_ON_PICKUP_GAP_MAX_MS = 220L;

    /** botId -> the earliest moment this bot may scoop another stepped-on drop. */
    private static final Map<Integer, Long> nextSteppedOnPickupAtByBot = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Scoop the matching drops the bot is standing ON, without steering, without sleeping and
     * without looking past its own feet.
     *
     * <p>This is the combat beat's half of the loot contract. Quest stages collect items that the
     * room's own work produces (LPQ's passes, Orbis's pieces), and a bot that only loots on the
     * macro tick leaves everything it walked over to a 2-6s wait - or, in a bot-only room, to the
     * 36-48s wheel. The reported LPQ stage-3 "bot does not pick the pass up in time" is exactly
     * that: the crate's Blocktopus dies at the bot's feet and the pass sits there while the bot
     * chases the next crate, until the macro tick happens to bring it back inside 150px.
     *
     * <p>Deliberately NARROW, because a wider sweep is a real defect (the deleted 2000px cleanup
     * sweeps, and the item-triggered reactors that read their drop's stack identity five seconds
     * after it lands - see {@link #feedReactor}):
     * <ul>
     *   <li>only {@code itemIds} the CALLER names - a stage never scoops another mechanic's pile
     *       (HPQ's seeds on a flower, OPQ's seed on the spring);</li>
     *   <li>only drops inside {@link #STEPPED_ON_REACH_SQ} - walking to a drop stays the macro
     *       tick's job, because a combat beat that re-aims the driver fights the chase;</li>
     *   <li>the same entitlement the rest of the class uses: {@link DropCommands#botCanLoot} plus
     *       {@link #isFloorLoot} (no addressed hand-off, no multi-piece stack);</li>
     *   <li>paced by {@link #STEPPED_ON_PICKUP_GAP_MIN_MS}, so a pile is swept over a few beats
     *       the way a client renders it.</li>
     * </ul>
     *
     * @return how many items were actually picked up this beat
     */
    public static int lootSteppedOn(Character bot, int[] itemIds) {
        if (bot == null || bot.getMap() == null || itemIds == null || itemIds.length == 0) {
            return 0;
        }
        long now = movementNowMs();
        Long next = nextSteppedOnPickupAtByBot.get(bot.getId());
        if (next != null && now < next) {
            return 0;
        }
        Point botPos = bot.getPosition();
        if (botPos == null) {
            return 0;
        }
        MapleMap room = bot.getMap();
        List<MapObject> found = BotLogic.checkForItemsOnFloor(bot, botPos,
                STEPPED_ON_REACH_PX, itemIds);
        if (found.isEmpty() || bot.getMap() != room) {
            return 0;
        }
        var drops = PartyDrops.MONSTERS_AND_REACTORS;
        Predicate<MapItem> admits = lootAdmission(bot, room, botPos, STEPPED_ON_REACH_SQ, drops, null);
        MapItem nearest = null;
        double bestSq = STEPPED_ON_REACH_SQ;
        for (MapObject o : found) {
            if (!(o instanceof MapItem drop) || !admits.test(drop)) {
                continue;
            }
            Point ip = drop.getPosition();
            if (ip == null) {
                continue;
            }
            double dsq = botPos.distanceSq(ip);
            if (dsq <= bestSq) {
                bestSq = dsq;
                nearest = drop;
            }
        }
        if (nearest == null) {
            return 0;
        }
        return collectSteppedOn(bot, room, nearest, now, drops);
    }

    private static int collectSteppedOn(Character bot, MapleMap room, MapItem drop, long now,
                                       PartyDrops partyDrops) {
        int pickedUp = collectFloorDrop(bot, room, drop, STEPPED_ON_REACH_SQ, partyDrops);
        nextSteppedOnPickupAtByBot.put(bot.getId(), now + STEPPED_ON_PICKUP_GAP_MIN_MS
                + ThreadLocalRandom.current().nextLong(STEPPED_ON_PICKUP_GAP_MAX_MS
                - STEPPED_ON_PICKUP_GAP_MIN_MS + 1));
        return pickedUp;
    }

    /**
     * How often one bot may run the room-wide orphan-drop probe of {@link #loot}: the probe
     * scans the map's whole item table (one range query, bounded by the items on the floor),
     * so it cannot ride every quiet tick. 6s is far inside the 3-minute item_expire despawn
     * the probe exists to beat - a drop seen on its first probe still has ~174s of walk
     * budget.
     */
    private static final long ORPHAN_PROBE_MIN_MS = 6_000L;
    /** botId -> the last time the orphan probe actually ran (throttle; skipped probes are free). */
    private static final Map<Integer, Long> orphanProbeAtByBot = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * One paced, room-wide VISIBILITY sweep for {@link #loot}: when the caller's own radius
     * saw nothing, look across the whole room for a matching drop this bot is entitled to,
     * and start WALKING to the nearest one. The pickup itself never happens here - the drop
     * is by definition outside this tick's reach, so grabbing it would teleport it; walking
     * there re-enters {@link #loot} (the arrival nudge re-runs the stage sweep promptly),
     * and the close-range scan picks it up.
     *
     * <p>This is the re-homed completeness half of the 2000px cleanup sweep f4043a1 deleted
     * (the last pass of a 25-pass stage can land at a ranged kill's fall point, outside every
     * bot's 260px loot radius, and 3 minutes later it despawns). Two rules keep it from
     * re-opening the defects the sweep's removal fixed: it NEVER picks up (no vacuum grab -
     * the walk is proximity-honest like every pickup in this class) and it NEVER takes an
     * addressed pile or a drop protected for another party. The walk is only armed when the
     * driver is idle - seekAndAttack and
     * approachUnder own a live move, and a loot walk issued over it would yank the bot off
     * its chase (the 317bfbc guard).
     */
    private static void sweepOrphanDropOutside(Character bot, MapleMap room, double radiusPx, int[] itemIds) {
        if (GCMovement.isMoving(bot)) {
            return; // a live chase/approach walk owns the bot; never re-target it mid-flight
        }
        long now = movementNowMs();
        Long last = orphanProbeAtByBot.get(bot.getId());
        if (last != null && now - last < ORPHAN_PROBE_MIN_MS) {
            return; // throttled: the caller's own radius scan already ran this tick
        }
        orphanProbeAtByBot.put(bot.getId(), now);
        // The probe's reach is the map's OWN standable extent, not a fixed constant: quest rooms run
        // well past the old 3_000px (Ludi's towers are ~730px wide but 4575+ tall, and Orbis's
        // stage-1 cloud map is 2446px across), so a fixed radius silently blind-spots the far end of
        // a tall room - exactly the completeness this probe exists to restore.
        Point botPos = bot.getPosition();
        List<MapObject> anywhere = BotLogic.checkForItemsOnFloor(bot, botPos, roomReachPx(room), itemIds);
        if (anywhere.isEmpty() || bot.getMap() != room) return;
        Predicate<MapItem> admits = lootAdmission(bot, room, botPos, PICKUP_REACH_SQ,
                PartyDrops.MONSTERS_AND_REACTORS, null);
        double callerReachSq = radiusPx * radiusPx;
        MapItem nearest = null;
        double bestSq = Double.MAX_VALUE;
        for (MapObject o : anywhere) {
            if (!(o instanceof MapItem drop) || !admits.test(drop)) {
                continue;
            }
            Point ip = drop.getPosition();
            double dsq = botPos.distanceSq(ip);
            if (dsq <= callerReachSq) {
                continue; // inside the caller's own radius would have matched already
            }
            if (dsq < bestSq && !LudiStages.refusesFloor(bot, ip)) {
                bestSq = dsq;
                nearest = drop;
            }
        }
        if (nearest != null) {
            walkForFloorDrop(bot, room, nearest, PICKUP_REACH_SQ);
        }
    }

    /**
     * The orphan probe's reach in px: the map's walkable extent plus a margin, memoized per
     * foothold tree.
     *
     * <p>Derived, not fixed: a hard-coded radius is only ever right for the widest room it was
     * measured against, and a too-small one silently re-opens the blind ring between the caller's
     * kill radius and the room's far corner - the completeness the probe exists to restore. The map's
     * own extent is the answer by construction; wall columns (x1==x2) are excluded, because a wall
     * edge can stick out past every standable surface and would stretch the bounds for nothing.
     *
     * <p>Keyed by the foothold TREE's identity (the same weak-keyed pattern DeadPitGuard and the
     * collision index use): instanced copies of one map share their answer, a reloaded map starts
     * clean, and a dropped tree does not pin its entry here.
     */
    private static double roomReachPx(org.gms.server.maps.MapleMap map) {
        if (map == null) {
            return ORPHAN_PROBE_MIN_REACH_PX;
        }
        org.gms.server.maps.FootholdTree tree = map.getFootholds();
        if (tree == null) {
            return ORPHAN_PROBE_MIN_REACH_PX;
        }
        return ORPHAN_PROBE_REACH_BY_TREE.computeIfAbsent(tree, t -> {
            java.util.List<org.gms.server.maps.Foothold> all = t.getAllFootholds();
            if (all == null || all.isEmpty()) {
                return ORPHAN_PROBE_MIN_REACH_PX;
            }
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            for (org.gms.server.maps.Foothold fh : all) {
                if (fh.isWall()) {
                    continue;
                }
                minX = Math.min(minX, Math.min(fh.getX1(), fh.getX2()));
                maxX = Math.max(maxX, Math.max(fh.getX1(), fh.getX2()));
                minY = Math.min(minY, Math.min(fh.getY1(), fh.getY2()));
                maxY = Math.max(maxY, Math.max(fh.getY1(), fh.getY2()));
            }
            if (minX == Integer.MAX_VALUE) {
                return ORPHAN_PROBE_MIN_REACH_PX; // wall-only geometry: no standable surface
            }
            // The DIAGONAL, not the longer side: the engine's scan compares a 2D distanceSq from
            // the bot, and a tall tower's orphan can sit at the room's far vertical end.
            double w = maxX - (double) minX;
            double h = maxY - (double) minY;
            return Math.max(ORPHAN_PROBE_MIN_REACH_PX,
                    Math.sqrt(w * w + h * h) + ORPHAN_PROBE_SLACK_PX);
        });
    }

    /** foothold tree -> its room-sized probe reach (see {@link #roomReachPx}). */
    private static final Map<org.gms.server.maps.FootholdTree, Double> ORPHAN_PROBE_REACH_BY_TREE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** Never probe less than the historical room scale, even on a tiny synthetic room. */
    private static final double ORPHAN_PROBE_MIN_REACH_PX = 3_000;
    /** Slack past the map's own extent so a drop at the very corner is still seen. */
    private static final double ORPHAN_PROBE_SLACK_PX = 25;

    /**
     * Whether a floor drop is ordinary loot a bot may pocket: a single piece (reactor stacks
     * are matched by identity) and not an addressed hand-off pile (permanent owner).
     *
     * <p>A meso drop carries no {@code Item} at all ({@code getItem()} is null), so it is a
     * single piece by construction - the null check is what keeps a meso drop from NPEing here,
     * not defensive padding.
     */
    static boolean isFloorLoot(MapItem drop) {
        Item item = drop.getItem();
        return (item == null || item.getQuantity() <= 1) && !DropCommands.isPermanentOwnerLocked(drop);
    }

    // =========================================================================
    // N7 - NPC conversation
    // =========================================================================

    /**
     * Talk to an NPC and walk the conversation to the selection at the end.
     *
     * <p>Stages advance by talking: the NPC script holds the {@code statusStgN} checks and
     * calls {@code clearStage}. Reaching a given branch means starting the script and then
     * answering each prompt in turn; {@code selections} holds those answers, and the method
     * stops early if the dialog ends before they run out (a script that branches differently
     * must not be pushed further).
     *
     * <p>Two engine details this hides: the script manager resolves the speaker through
     * {@code client.getPlayer()}, so the bot needs its own client rather than the shared
     * per-channel one (see BotGeneration.adoptPrivateClient), and a client may only click
     * once every 500ms, so the prompts are paced.
     */
    public static boolean talkTo(Character bot, int npcId, int... selections) {
        if (bot == null || bot.getMap() == null) {
            return false;
        }
        NPC npc = bot.getMap().getNPCById(npcId);
        if (npc == null || !walkToNpc(bot, npcId)) {
            return false;
        }
        return startNpcScript(bot, npc, selections);
    }

    /** The stage has already reached its interaction spot and selected the exact NPC object. */
    public static boolean startNpcScript(Character bot, NPC npc, int... selections) {
        NPCScriptManager manager = NPCScriptManager.getInstance();
        if (!manager.start(bot.getClient(), npc.getId(), npc.getObjectId(), (Character) null)) {
            return false;
        }
        for (int selection : selections) {
            blockingSleep(600); // the client refuses a second click within 500ms
            manager.action(bot.getClient(), (byte) 1, (byte) 0, selection);
        }
        return true;
    }

    /** NPC scripts have no proximity check of their own: approach without stepping onto the NPC. */
    public static boolean walkToNpc(Character bot, int npcId) {
        MapleMap map = bot.getMap();
        Point npc = stageNpcSpot(bot, npcId);
        if (npc == null) return false;
        Point stand = parkSpot(bot, npc);
        if (walkTo(bot, stand)) return true;
        Point pos = bot.getPosition();
        return bot.getMap() == map && pos != null && GCMovement.withinArrivalBox(pos, stand);
    }

    /** Whether the conversation with this NPC is still open (a prompt is waiting). */
    public static boolean talkingTo(Character bot, int npcId) {
        if (bot == null) {
            return false;
        }
        var cm = bot.getClient().getCM();
        return cm != null && cm.getNpc() == npcId;
    }

    // =========================================================================
    // misc
    // =========================================================================

    /**
     * A stage's work is done: go stand by the room's stage NPC (the one the leader has to
     * talk to), so the party reads as ready instead of scattered around the room. Falls back
     * to the exit portal's mouth when the room has no NPC.
     */
    /** NPC-sight radius SQUARED for the wait spot - getMapObjectsInRange compares distanceSq. */
    private static final long WAIT_NPC_RANGE_SQ = 25_000_000L; // 5000px squared: any quest room

    /** How far (px) below the NPC a floor may sit and still count as the NPC's wait ring. */
    private static final int RING_FLOOR_TOLERANCE_PX = 30;

    private static final int[] NPC_STANDOFFS_PX = {-24, 24, -34, 34, -44, 44, -56, 56, -68, 68, -80, 80};
    private static final int NPC_STANDOFF_VERTICAL_PX = 60;

    /** map instance -> the wait spots already claimed (the NPC pixel is the first). */
    private static final Map<Integer, java.util.Set<Point>> WAIT_SPOT_CLAIMS = new java.util.concurrent.ConcurrentHashMap<>();

    /** botId -> the wait spot this bot currently holds in one of the rings. */
    private static final Map<Integer, Point> WAIT_CLAIM_BY_BOT = new java.util.concurrent.ConcurrentHashMap<>();

    /** botId -> the map-instance key its claim sits under, so the release touches only that set. */
    private static final Map<Integer, Integer> WAIT_CLAIM_KEY_BY_BOT = new java.util.concurrent.ConcurrentHashMap<>();

    /** Signal a pending script or offering, never an approach or an armed strike. */
    public static void waitForReactor(Character bot) {
        SeekState state = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        synchronized (state) {
            state.stageWait = PqWait.Reason.REACTOR;
        }
    }

    /**
     * Consume this stage tick's wait after all real work has had first refusal. The combat sweep
     * only reports a quiet hunt; an explicit assignment always takes precedence over that signal.
     */
    public static boolean idleWhileWaiting(BotSM owner, MapleMap room, PqStageChat chat) {
        Character bot = owner.getChr();
        SeekState state = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        PqWait.Reason reason;
        synchronized (state) {
            reason = state.stageWait;
            state.stageWait = null;
            if (reason == null && state.quietHunt && state.map == room) reason = PqWait.Reason.MONSTER;
            state.quietHunt = false;
            PqWait idle = state.idle;
            if (bot.getMap() != room || !GCMovement.isMapObserved(room)
                    || !PqStageChat.isAvailable(owner) || owner.getState() == BotSM.BotState.TRADING || owner.status().isFrozen()
                    || (state.map == room && state.targetOid >= 0) || GCMovement.isAttacking(bot)
                    || (reason != PqWait.Reason.POSITION && movementShielded(bot.getId()))
                    || reactorBeatArmed(bot)
                    || (state.lootWalk != null && liveLootTarget(bot, bot.getPosition(), state) != null)) {
                state.endWait(bot);
                return false;
            }
            // A portal landing or an idle step can look like movement without owning a task.
            boolean stepping = idle != null && idle.room == room && idle.stepping(bot);
            if (!stepping && GCMovement.hasMoveTarget(bot)) {
                state.endWait(bot);
                return false;
            }
            owner.requestTickWithin(ThreadLocalRandom.current().nextLong(1_000, 1_701));
            if (stepping && idle.reason == reason) return true; // keep the anchor during our own step
            if (reason == null || GCMovement.isMoving(bot)) {
                state.endWait(bot);
                return false;
            }
            Point here = bot.getPosition();
            long now = movementNowMs();
            if (idle == null || idle.room != room || idle.reason != reason || !idle.nearby(here)) {
                state.idle = new PqWait(room, reason, here, now);
                return true;
            }
            if (!idle.act(bot, here, state.waitNpcX, now)) return true;
        }
        if (reason.pool != null) chat.maybeWaitLine(owner, room, reason.pool);
        return true;
    }

    public static void waitNearStageNpc(Character bot) {
        waitNearStageNpc(bot, 0);
    }

    /**
     * As {@link #waitNearStageNpc(Character)}, with the stage's turn-in NPC named by id
     * ({@code stageNpcId > 0}). Rooms that hold both the turn-in NPC and the map-exit NPC
     * (every Ludi PQ stage room) must name theirs: a proximity choice could park the whole
     * ready party - and the delivery post - at the exit instead of the turn-in spot.
     */
    public static void waitNearStageNpc(Character bot, int stageNpcId) {
        if (bot == null || bot.getMap() == null) {
            return;
        }
        Point npc = stageNpcSpot(bot, stageNpcId);
        if (npc == null) {
            return;
        }
        // Wait a few steps off the NPC rather than on its pixel: every waiter walking to one
        // point is what made a finished stage read as a single body on the turn-in NPC.
        parkAndWait(bot, parkSpot(bot, npc), npc.x);
    }

    private static void parkAndWait(Character bot, Point spot, int npcX) {
        SeekState state = seekStates.computeIfAbsent(bot.getId(), ignored -> new SeekState());
        boolean parked;
        synchronized (state) {
            PqWait idle = state.idle;
            // Let a short step settle instead of issuing a shielded walk back to the post.
            parked = idle != null && idle.reason == PqWait.Reason.NPC && idle.room == bot.getMap()
                    && withinWalkReach(idle.anchor, spot, false) && idle.nearby(bot.getPosition());
        }
        if (!parked && (yieldsToLiveWalk(bot, spot) || !walkTo(bot, spot))) return;
        synchronized (state) {
            state.stageWait = PqWait.Reason.NPC;
            state.waitNpcX = npcX;
        }
    }

    /** Gather on the judge's ledge when the puzzle has no work for this bot. */
    public static void waitNearPuzzleNpc(Character bot, int stageNpcId) {
        Point npc = stageNpcSpot(bot, stageNpcId);
        if (npc != null) waitAtPuzzlePost(bot, npc);
    }

    /** Waiting is the puzzle assignment: replace its old spot or chase, but not a portal walk. */
    public static void waitAtPuzzlePost(Character bot, Point post) {
        // Keep waiters on the post's tread. In the LPQ crate room the slope beside the Blue
        // Balloon can send bots from the entrance toward the tower's outer wall instead.
        Point spot = parkSpot(bot, post, 0);
        moveToPuzzlePosition(bot, spot, null);
    }

    private static boolean atPuzzlePosition(Point position, Point spot, Rectangle area) {
        return area != null ? area.contains(position) : withinWalkReach(position, spot, false);
    }

    private static void moveToPuzzlePosition(Character bot, Point spot, Rectangle area) {
        int botId = bot.getId();
        SeekState control = seekStates.computeIfAbsent(botId, ignored -> new SeekState());
        synchronized (control) {
            StageWalkShield shield = liveStageWalk(botId);
            if (shield != null && shield.portal() != null) return;
            armStageWalkShield(bot);
            if (!atPuzzlePosition(bot.getPosition(), spot, area) || GCMovement.hasMoveTarget(bot)) {
                BotSM fsm = CharacterStorage.getBotById(botId);
                // The driver's arrival tolerance can stop short of a scoring area. Leave those
                // moves to the normal retry cadence rather than immediately ordering them again.
                GCMovement.moveIfTargetChanged(bot, spot.x, spot.y, 1, fsm == null ? null : () -> {
                    if (atPuzzlePosition(bot.getPosition(), spot, area)) fsm.requestTickWithin(0);
                });
            } else {
                control.stageWait = PqWait.Reason.POSITION;
            }
        }
    }

    /** Release the puzzle's standing order, preserving any portal walk that replaced it. */
    public static void releasePuzzleHold(Character bot) {
        releasePuzzleHold(bot, null);
    }

    public static void releasePuzzleHold(Character bot, Portal portal) {
        int id = bot.getId();
        var shield = stageWalkShieldUntilByBot.get(id);
        if (shield != null && shield.bot() == bot && shield.map() == bot.getMap() && shield.portal() == portal) {
            stageWalkShieldUntilByBot.remove(id, shield);
        }
    }

    /**
     * Spread teammates over valid slots near the NPC, even if its ledge only extends one way.
     */
    private static Point parkSpot(Character bot, Point npc) {
        return parkSpot(bot, npc, NPC_STANDOFF_VERTICAL_PX);
    }

    private static Point parkSpot(Character bot, Point npc, int verticalTolerance) {
        MapleMap map = bot.getMap();
        int slot = Math.floorMod(bot.getId(), 6);
        Point first = null;
        for (int offset : NPC_STANDOFFS_PX) {
            Point ground = GCMovement.groundPointBelow(map, npc.x + offset, npc.y);
            if (ground == null || Math.abs(ground.y - npc.y) > verticalTolerance) {
                continue;
            }
            if (slot-- == 0) return ground;
            if (first == null) first = ground;
        }
        return first != null ? first : npc;
    }

    /**
     * The stage NPC's spot (the next00 portal's mouth as fallback), or null.
     *
     * <p>{@code stageNpcId > 0} names the NPC BY ID, and a named NPC that is not standing in the
     * room means there is NO post (null). That matters because every Ludi PQ stage room carries
     * its turn-in NPC (2040036..2040044) AND the map-exit NPC (2040047, Sgt. Anderson) on the
     * same ledge, 175-405px apart: a proximity choice is a coin flip between the two, so the
     * party's stock could be posted at the EXIT while the leader turns the stage in at the stage
     * NPC - and the ready ring formed around the exit instead of the turn-in spot. The quest
     * layer, which knows the stage, names the NPC ({@link #stageNpcSpot});
     * {@code stageNpcId <= 0} keeps the nearest-NPC choice for a room that holds only one.
     */
    private static Point stageNpcSpot(Character bot, int stageNpcId) {
        Point spot = null;
        if (stageNpcId > 0) {
            NPC stageNpc = bot.getMap().getNPCById(stageNpcId);
            if (stageNpc != null && stageNpc.getPosition() != null) {
                spot = stageNpc.getPosition();
            }
        } else {
            long bestSq = Long.MAX_VALUE;
            for (MapObject obj : bot.getMap().getMapObjectsInRange(bot.getPosition(), WAIT_NPC_RANGE_SQ,
                    List.of(org.gms.server.maps.MapObjectType.NPC))) {
                if (obj instanceof NPC npc && npc.getPosition() != null) {
                    // The CLOSEST NPC, not the first in the map's unordered object table.
                    double dsq = bot.getPosition().distanceSq(npc.getPosition());
                    if (dsq < bestSq) {
                        bestSq = (long) dsq;
                        spot = npc.getPosition();
                    }
                }
            }
        }
        if (spot == null && stageNpcId <= 0) {
            for (Portal portal : bot.getMap().getPortals()) {
                if ("next00".equals(portal.getName())) {
                    spot = portal.getPosition();
                    break;
                }
            }
        }
        if (spot != null) {
            Point ground = GCMovement.groundPointBelow(bot.getMap(), spot.x, spot.y);
            if (ground != null) {
                spot = ground;
            }
        }
        return spot;
    }

    /**
     * Wait NEAR the stage NPC without standing on it, the way a party idles while the leader
     * turns the passes in.
     *
     * <p>{@link #waitNearStageNpc} walks every waiter to the same NPC pixel, so a party of
     * quest bots plus the leader renders as one body on the NPC (the LPQ stage-1 "bots overlap
     * the NPC" report). The fix is a shared claim table: the first body to arrive takes the NPC
     * spot itself, and every later one is pushed out to an unoccupied point on the NPC's own
     * ledge - a ring of teammates around the NPC rather than a stack. The claims release with
     * the instance, so a new run starts with a clean ring.
     */
    public static void spreadNearStageNpc(Character bot) {
        spreadNearStageNpc(bot, 0);
    }

    /**
     * As {@link #spreadNearStageNpc(Character)}, with the stage's turn-in NPC named by id
     * ({@code stageNpcId > 0}) - the ring forms around the NPC the stage work delivers to,
     * not around whichever NPC happens to be nearer.
     */
    public static void spreadNearStageNpc(Character bot, int stageNpcId) {
        if (bot == null || bot.getMap() == null) {
            return;
        }
        Point npc = stageNpcSpot(bot, stageNpcId);
        if (npc == null) {
            return; // no stage NPC and no next00 to gather by - nothing to spread around
        }
        parkAndWait(bot, claimNear(bot, npc), npc.x);
    }

    /**
     * Whether a RECURRING re-arm ({@code waitNearStageNpc}/{@code spreadNearStageNpc} parks,
     * the delivery walk, the hand-off reclaim walk) must yield this tick because the driver
     * already holds a move goal the bot has not reached: TRUE exactly when a live move is in
     * flight and the bot is not standing on the re-arm's own spot.
     *
     * <p>These origins re-arm their walk every macro tick, and {@link #walkTo} only refuses a
     * re-arm while the bot still STANDS on its spot - so a re-arm issued after the bot stepped
     * off would OVERWRITE a pickup/reclaim/chase walk mid-flight and drag the bot back. (That
     * is how the residual orphan-pass ping-pong kept returning: each round gated one origin -
     * loot's pickup walk by 317bfbc, the parks by 8d492d5 - while the delivery and reclaim
     * walks kept re-arming unconditionally.) One rule, one seam, every recurring origin routed
     * through it: the parks, {@link #handItemsToLeaderAfterStage} and
     * {@link #recoverUngatheredHandoffs}.
     *
     * <p>{@link GCMovement#hasMoveTarget} (not {@link GCMovement#isMoving}) is the honest
     * test: a re-arm must still fire after the driver gave a move up (abandoned/unreachable),
     * and {@code isMoving} stays true through inAir/climbing between moves - a falling or
     * climbing bot between moves is exactly when a re-arm is the RIGHT thing to re-issue.
     */
    private static boolean yieldsToLiveWalk(Character bot, Point rearmSpot) {
        return standsDownForLiveWalk(GCMovement.hasMoveTarget(bot), bot.getPosition(), rearmSpot);
    }

    /**
     * Pure form of the recurring-re-arm yield gate (see {@link #yieldsToLiveWalk}), so the
     * decision table is pinned by test without a live driver (the same pure-seam pattern as
     * {@link #walkShieldReleases}, which has already regressed twice). A position-less bot
     * cannot be judged near its spot, so the gate fails OPEN - the re-arm proceeds.
     */
    static boolean standsDownForLiveWalk(boolean driverHoldsGoal, Point botPos, Point rearmSpot) {
        return driverHoldsGoal && botPos != null
                && (Math.abs(botPos.x - rearmSpot.x) > ARRIVAL_EPS_PX
                        || Math.abs(botPos.y - rearmSpot.y) > ARRIVAL_EPS_PX);
    }

    /**
     * The wait spot this bot may use for an NPC-centred ring: the NPC pixel itself for the
     * first claim, otherwise an unoccupied point near the NPC, clear of every earlier claim.
     * The claim is kept until {@link #releaseWaitClaims} drops it, so re-arming the walk on
     * later ticks returns to the same spot instead of re-rolling the ring.
     */
    private static Point claimNear(Character bot, Point npc) {
        // Keyed by the MAP INSTANCE's identity, not its id: two concurrent runs of the same
        // quest hold separate room copies with the same map id, and their parties must not
        // claim each other's spots.
        Integer key = System.identityHashCode(bot.getMap());
        java.util.Set<Point> taken = claimsFor(key);
        Point mine = heldWaitSpotOrRelease(bot.getId(), taken);
        if (mine != null) {
            return mine; // keep walking to (or hold) the spot we already claimed
        }
        Point spot;
        synchronized (taken) {
            if (taken.isEmpty()) {
                spot = new Point(npc);
            } else {
                Point open = nearbyOpenSpot(bot.getMap(), npc, taken);
                spot = open != null ? open : npc; // crowded: hold the NPC rather than fight
            }
            recordWaitClaim(bot.getId(), key, spot);
        }
        return spot;
    }

    /** Whether any rope/ladder's climbing column covers x (a wait spot there renders a standing bot on the rope sprite). */
    private static boolean ropeColumnAt(MapleMap map, int x) {
        for (org.gms.server.maps.Rope rope : map.getRopes()) {
            if (Math.abs(rope.x() - x) <= 18) {
                return true;
            }
        }
        return false;
    }

    /**
     * A point a body can stand on near {@code anchor}, not one of the {@code taken} spots and
     * not under a rope/ladder column, or null when the ledge is full. Scans EVERY ledge on the
     * anchor's floor (getAllFootholds has no ordering contract) so the CLOSEST ledge always
     * wins; the extra scan is bounded by the floor's own foothold count.
     */
    private static Point nearbyOpenSpot(MapleMap map, Point anchor, java.util.Set<Point> taken) {
        Point best = null;
        long bestSq = Long.MAX_VALUE;
        for (Foothold fh : map.getFootholds().getAllFootholds()) {
            if (fh.isForbidFallDown()) {
                continue; // one-way platforms are not wait spots
            }
            int y = fh.getY1();
            if (Math.abs(fh.getY2() - y) > 5 || Math.abs(y - anchor.y) > RING_FLOOR_TOLERANCE_PX) {
                continue; // sloped, or not on the anchor's floor
            }
            for (int x = fh.getX1() + 12; x <= fh.getX2() - 12; x += 24) {
                Point spot = new Point(x, y);
                if (taken.contains(spot) || ropeColumnAt(map, x)) {
                    continue;
                }
                double dsq = spot.distanceSq(anchor);
                if (dsq < bestSq) {
                    bestSq = (long) dsq;
                    best = spot;
                }
            }
        }
        return best;
    }

    /**
     * Record a bot's wait-spot claim under a map-instance key (see {@link #claimNear}). The
     * single place the three maps are written, so the shapes cannot drift; package seam so the
     * lifecycle is unit-testable without a live Character/MapleMap (the bookkeeping is what
     * leaked before). Callers hold the instance set's monitor; the maps are concurrent.
     */
    static void recordWaitClaim(int botId, int key, Point spot) {
        claimsFor(key).add(spot);
        WAIT_CLAIM_BY_BOT.put(botId, spot);
        WAIT_CLAIM_KEY_BY_BOT.put(botId, key);
    }

    /** The claimed-set for a map-instance key, creating it when absent (see {@link #claimNear}). */
    static java.util.Set<Point> claimsFor(int key) {
        return WAIT_SPOT_CLAIMS.computeIfAbsent(key,
                k -> java.util.Collections.synchronizedSet(new java.util.HashSet<>()));
    }

    /** Whether this bot currently holds a wait-spot claim (test/diagnostic seam). */
    static boolean holdsWaitClaim(int botId) {
        return WAIT_CLAIM_BY_BOT.containsKey(botId);
    }

    /** The claimed-set for a map-instance key, or null when nothing holds one (test seam). */
    static java.util.Set<Point> waitClaimsFor(int key) {
        return WAIT_SPOT_CLAIMS.get(key);
    }

    /**
     * The spot this bot already holds when that spot is still in the room it is standing in,
     * else null after RELEASING the stale hold. A bot that moved rooms while holding must not
     * keep the old room's point booked: dropping only the two bot->spot maps (the old shape)
     * left it in the old room's set forever, because a claim is only ever removed from the set
     * named by the bot's own key at release time. Releasing here - the same seam the
     * stop/lobby paths use - hands the point back to ITS set and drops that entry when it
     * empties.
     */
    static Point heldWaitSpotOrRelease(int botId, java.util.Set<Point> roomSpots) {
        Point mine = WAIT_CLAIM_BY_BOT.get(botId);
        if (mine == null) {
            return null;
        }
        if (roomSpots.contains(mine)) {
            return mine; // keep walking to (or hold) the spot we already claimed
        }
        releaseWaitClaims(botId);
        return null;
    }

    /** Drop the wait and its room reference, even for a waiter without a reserved spot. */
    public static void releaseWaitClaims(int botId) {
        SeekState state = seekStates.get(botId);
        if (state != null) {
            synchronized (state) {
                state.idle = null;
                state.stageWait = null;
                state.quietHunt = false;
            }
        }
        Point mine = WAIT_CLAIM_BY_BOT.remove(botId);
        if (mine == null) {
            return;
        }
        // Remove the point from its own set only, then drop the entry once it empties. Iterating
        // every set to find the point (the original shape) left one empty set behind per room
        // INSTANCE ever visited - the key is an identity hash that is never reused, so the table
        // grew for the life of the process while each entry held nothing.
        Integer key = WAIT_CLAIM_KEY_BY_BOT.remove(botId);
        if (key == null) {
            return;
        }
        java.util.Set<Point> spots = WAIT_SPOT_CLAIMS.get(key);
        if (spots == null) {
            return;
        }
        synchronized (spots) {
            spots.remove(mine);
            if (spots.isEmpty()) {
                WAIT_SPOT_CLAIMS.remove(key, spots);
            }
        }
    }

    /** Say something as the bot. */
    public static void say(Character bot, String message) {
        if (bot != null) {
            SocialCommands.BotSpeak(bot, message);
        }
    }

    /** Follow the leader through a portal, when the party is moving between rooms. */
    public static void takePortal(Character bot, int portalId) {
        if (bot == null || bot.getMap() == null) {
            return;
        }
        MapleMap target = bot.getWarpMap(bot.getMap().getPortal(portalId).getTargetMapId());
        GCMovement.changeMap(bot, target, target.getPortal(portalId));
    }

    /**
     * Enter the closest portal to the bot, running the portal's script the way a real client
     * does. Callers position the bot on the portal first (e.g. with {@link #walkTo}).
     *
     * <p>Several quests route rooms through script portals - Orbis's tower rooms are entered by
     * the {@code in0N} portals, whose scripts warp to the room - so a bot that only walks onto
     * one never leaves the tower. No-op without a client (script portals resolve their character
     * through it).
     */
    public static void enterPortalHere(Character bot) {
        if (bot == null || bot.getMap() == null || bot.getClient() == null) {
            return;
        }
        Portal portal = bot.getMap().findClosestPortal(bot.getPosition());
        enterPortal(bot, portal);
    }

    /**
     * Enter one specific portal, running its script.
     *
     * <p>Preferred over {@link #enterPortalHere} wherever the caller already knows which door it
     * wants: "closest to where the bot is standing" is a guess, and in a quest room the closest
     * portal is often the spawn point, whose target is the engine's "no map" sentinel. Going
     * through the portal object (rather than a direct {@code changeMap}) is what keeps the
     * quest's own gate in play - Kerning's {@code kpq0} refuses to let anyone through before the
     * stage is clear.
     */
    public static void enterPortal(Character bot, Portal portal) {
        int id = bot.getId();
        StageWalkShield shield = stageWalkShieldUntilByBot.get(id);
        try {
            GCMovement.enterPortal(bot, portal);
        } finally {
            if (shield != null && shield.portal() != null) stageWalkShieldUntilByBot.remove(id, shield);
        }
    }
}
