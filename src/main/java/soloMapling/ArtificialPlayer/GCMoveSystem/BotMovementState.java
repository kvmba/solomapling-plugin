package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Rope;

import java.awt.Point;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;

// Adapted from GreenCatMS - GCMoveSystem movement slice plus the contact-damage fields. Credit: NutNNut.
/*
 * Per-bot movement state for the GCMoveSystem dynamic (calculation-based) movement engine.
 *
 * This is the **movement slice** of GreenCat's BotEntry (a ~250-field mutable bag):
 * only the ~70 physics / nav / broadcast fields the physics+nav core actually reads or writes,
 * with all combat / autopilot / quest / trade / chat / shop state dropped (pure-movement scope).
 * The managers (BotPhysicsEngine, BotMovementManager, BotNavigationManager,
 * BotFallbackMovementManager) are static and mutate these fields in-place across calls —
 * the fields are the contract.
 *
 * Threading: the state lock serializes driver ticks, commands and map/portal operations.
 * Host map locks can block, so an intrinsic monitor would pin JDK 21 virtual threads.
 * A few flags remain volatile for snapshots read outside the lock.
 */
class BotMovementState {
    private static final int MOVE_LOOP_LIMIT = 5;

    final ReentrantLock lock = new ReentrantLock();
    final Character bot;                  // the bot avatar (a real org.gms.client.Character)
    volatile Character owner;             // follow anchor (the followed character), nullable
    volatile boolean following = false;
    volatile int followTargetId = 0;      // 0 = owner
    // Personal lateral stand-off from the follow anchor (px, signed), rolled once per bot and kept:
    // a squad tails its leader from spread-out spots instead of piling onto the leader's exact pixel.
    // 0 = not rolled yet.
    volatile int followOffsetPx = 0;
    ScheduledFuture<?> task;              // this bot's 50ms tick handle (set by GCMovementDriver)
    BotMovementProfile movementProfile = BotMovementProfile.base();
    long lastProfileRefreshMs = 0L;       // throttles the driver's periodic profile recompute (party Haste)

    // ── Physics integrator state (float "shadow" position the engine advances) ──
    float velY = 0f;
    double hspeed = 0.0;
    double physX = 0.0;
    double physY = 0.0;
    double groundPhysicsCarryMs = 0.0;
    Foothold groundContact; // Last foothold the integrator actually stood on.
    double fallPeakPhysY = Double.POSITIVE_INFINITY;
    boolean inAir = false;
    int jumpCooldownMs = 0;
    int movementVelX = 0;
    int movementVelY = 0;
    int facingDir = 1;
    boolean crouching = false;
    boolean swimming = false;

    // ── Swim intent (set by movement layer, consumed by physics) ──
    int swimMoveDir = 0;                  // -1 left, 0 none, +1 right
    int swimVerticalHold = 0;             // -1 = UP held, 0 = none, +1 = DOWN held
    boolean swimJumpRequested = false;    // one-shot upward burst
    long swimNextJumpAtMs = 0L;

    // ── Move intent ──
    int moveDir = 0;                      // -1 left, 0 none, +1 right
    int groundBrakeDir = 0;               // counter-strafe brake direction on slippery ground

    // ── Rope climbing ──
    boolean climbing = false;
    Rope climbRope = null;
    boolean climbPositionHeld = false;   // explicit stop/arrival in the middle of a rope
    Rope ropeJumpTarget;
    int climbVerticalDir = 0;             // -1 up, 0 idle, +1 down
    boolean wasMovingX = false;

    // ── Airborne ──
    int airVelX = 0;                      // committed horizontal step at launch
    double airSteerVelX = 0.0;            // accumulated air-steering correction
    boolean fixedAirArc = false;          // committed arc — disables free steering/drag
    // Cancelling a route or refreshing the profile must not change an airborne jump's braking.
    BotMovementProfile airBrakeProfile;
    // The nav edge THIS flight was launched for (null for free jumps / hops / knockbacks). Recorded
    // at the launch site by whichever branch fired, cleared on landing / rope attach / teleport — so
    // reuseCommittedEdge can hold the committed edge for the whole flight without re-deriving the
    // fired shape from edge geometry (the geometry classifier keyed on the wrong y direction once,
    // and any classifier can silently drift from the fire branch). One fact, one writer. Also covers
    // the physics-owned rope boundary exits (top step-off / climb-down delegation): there the climb
    // carries the edge to the boundary, and the fall out of it belongs to the same edge.
    BotNavigationGraph.Edge navFlightEdge = null;
    // Flash Jump (Hermit/NL). execFlashJump launches a normal jump then arms pendingFlashJump; the
    // airborne integrator injects the (±550,-350) dash impulse at the apex (velY>=0) and raises
    // flashJumpFired so tickAirborne broadcasts the type-6 "fj" dash frame that one tick. Adapted from
    // GreenCatMS (NutNNut).
    boolean pendingFlashJump = false;
    boolean flashJumpFired = false;
    // Dash size for the armed flash jump, (0..1]: 1 = full maxed dash (fires exactly at the apex),
    // smaller = reduced impulse fired part-way up the ascent — the short flash jump that fits a small
    // platform. Set by execFlashJump alongside pendingFlashJump. Ours (SoloMapling tier/fit layer).
    float flashJumpScale = 1f;
    boolean climbUpIntent = false;
    int ropeGrabCooldownMs = 0;
    // Ours (玩具塔 bail-out): wall-clock time the bot has been clamped at a rope top with no
    // landing (resolveClimbBoundary's no-foothold branch), 0 = not clamped. Released to a fall
    // past TOP_CLAMP_RELEASE_MS so a bare rope head cannot hold the bot forever. Cleared on
    // every landing (landOnGround) and teleport (clearMovementState).
    long topClampSinceMs = 0L;

    // ── Down-jump / rope entry ──
    boolean downJumpPending = false;
    BotNavigationGraph.Edge pendingDownJumpEdge;
    Foothold downJumpSource;
    // Ours: earliest wall-clock time the next straight down-jump may launch (humanlike cadence beat).
    // Armed by BotPhysicsEngine.beginDownJump at takeoff, consumed by the three down-jump entry points
    // (tryExecuteDrop / shouldUseDownJump / CROUCH) and never reset elsewhere, so it always fires once.
    long downJumpCadenceUntilMs = 0L;
    boolean ropeEntryPending = false;
    Rope ropeEntryRope = null;
    int ropeEntryY = 0;

    // ── Mode flags read by nav/movement (inert under pure-movement scope) ──
    volatile boolean grinding = false;
    // Explicit rest hold: the bot is deliberately hanging idle on a rope for a grind break. Forces the
    // climb-idle hold on (even though grinding is still set) and makes the driver freeze the hang so no
    // nav/reaction/fidget layer dislodges it. Set/cleared via GCMovement.setRestHold.
    volatile boolean resting = false;
    long attackMovementLockUntilMs = 0L;  // input lock for a committed attack, independent of swing cooldown
    volatile boolean shopVisitPending = false;
    int followTravelTargetMapId = -1;

    // ── Portal gating ──
    long portalUseCooldownUntilMs = 0L;
    int portalEnterReadyTicks = -1;       // -1 = disarmed (airborne / not in range)

    // ── Skill-move gating ──
    /** Earliest ms the next 快速移动 blink may fire (the skill's cast delay). */
    long teleportUseCooldownUntilMs = 0L;

    // ── Broadcast-stance timing (ALERT substitution while alertedUntilMs in the future) ──
    long alertedUntilMs = 0L;
    boolean alertResetScheduled = false;  // guards BotContactDamage's one-shot alert-reset task

    // ── Debuff state (mob diseases) ──
    // Speed scale folded into the ground step while SLOW is active (1.0 = no debuff). Set from
    // BotDebuff.moveFactor() at the top of the driver tick; read by applyGroundMotion so a slowed
    // bot walks/accelerates slower without touching the graph-key profile (see BotMovementProfile.speedScaled).
    double debuffMoveScale = 1.0;

    // ── Pirate 疾驰 burst state (BotDashBurst) ──
    // The live burst's WZ speed bonus the ground step folds into the step profile (0 = no burst).
    // Published by the driver each tick from BotDashBurst (next to the SLOW scale above); read by
    // applyGroundMotion. The navigation-graph key stays on the un-burst profile, exactly like a
    // slowed bot — only the live step sees the bonus.
    int dashSpeedBonus = 0;

    // Host movement packets can arrive concurrently. Only the movement tick mutates nearestHits.
    final ConcurrentLinkedQueue<BotContactDamage.PendingAttack> pendingMobAttacks = new ConcurrentLinkedQueue<>();
    final ArrayList<BotContactDamage.MobHit> nearestHits = new ArrayList<>(0);
    int mobHitCooldownMs = 0;             // shared by landed attacks, contact, traps and falls
    Point lastMobTouchCheckPos = null;    // previous-tick foot pos for the swept anti-tunnel AABB
    long lastTrapCheckMs = -1;            // only consecutive vulnerable samples may sweep a trap
    BotTrapAvoidance.Warning trapWarning;
    Rope lastTrapFallRope;
    int lastMobTouchMapId = -1;           // invalidates the sweep across a map change

    MapleMap lastMap = null;              // last map instance processed by the driver

    // ── Spacing / stagger + tick gating ──
    int followOffsetX = 0;
    int skipDelayMs = ThreadLocalRandom.current().nextInt(0, 501);
    int spawnWarmupMs = 2_000 + ThreadLocalRandom.current().nextInt(0, 5_001);
    int aiTickAccumulatorMs = 0;
    // Bot-time ms this tick covered: the gap between this tick's scheduled deadline and the next
    // one (the bot's own cadence — 50ms observed, 1s coarse, 4s idle — inflated past the skipped
    // slots after an overrun). Feeds consumeAiTick's accumulator, whose contract is measured in
    // BOT time ("every ~100ms of the bot's clock"), not in how long the tick's WORK took. Set by
    // the self-rescheduling driver before each tick runs; initialised to the observed cadence so
    // the first tick and direct-tick execution sims behave like a normal fast tick.
    long lastTickSpanMs = 50L;
    // LOD scheduling: the driver self-reschedules each bot's tick at a cadence that matches its tier
    // (fast when observed, slow when unobserved), so an unobserved bot stops consuming 20 Hz wakeups.
    // The generation invalidates stale tasks across stop/start; the driver also synchronizes on this
    // state while ticking so two generations can never execute this bot concurrently.
    volatile boolean tickStopped = false;
    long tickGeneration = 0L;
    // LOD coarse (M2): the slim analytic-movement record used while the bot is unobserved — it moves
    // along this baked-edge plan by wall-clock time (no physics). coarseActive marks that the last
    // tick advanced analytically, so the driver reconstructs the physics shadow on promotion to FULL.
    MovementPlan coarsePlan = null;
    long coarsePlanStartMs = 0L;
    long coarseRetryAtMs = 0L;
    Point coarsePlanTarget = null;
    int coarsePlanMapId = -1;
    int coarseRegionId = -1;
    boolean coarseActive = false;
    // Organic map-entry drop: epoch-ms at which the bot, after appearing at the spawn portal,
    // releases its natural fall to the floor. 0 = no pending drop. (Mirrors the recorded engine's
    // teleport-above -> load delay -> drop-down.) Set on map change, consumed by the driver.
    long portalDropAtMs = 0L;
    // Only the fall released by the portal hold. Ordinary jumps allow attacks.
    boolean portalFalling;
    // Set by GCMovement.disable() when the bot is still airborne: hand control over LATE, once the
    // physics has finished the fall and the bot is standing. A real player keeps falling to the
    // floor frame by frame; cutting the session mid-air is what left bots suspended in the jump
    // pose, and forcing the landing is a teleport. The driver keeps ticking (see
    // GCMovementDriver.tick) so the drop plays out, then settles and drops the state itself.
    boolean disableAfterLanding = false;
    // Idle fidget: while > now, the driver renders a crouch/duck pose instead of plain standing.
    long duckUntilMs = 0L;

    // ── Player reaction (ported pathAware): pause/chat at a nearby real player while roaming an observed
    // map. reactingUntilMs holds the bot in place during a stop-reaction (the driver idles it);
    // nextPlayerScanMs throttles the scan. The once-per-player anti-spam cooldown lives in
    // BotPlayerReaction (shared across all bots, tied to the player), not here.
    long reactingUntilMs = 0L;
    long nextPlayerScanMs = 0L;

    // ── "Move here" / "farm here" targets (set by the GCMovement façade) ──
    Point moveTarget = null;
    MapleMap moveTargetMap = null;
    boolean moveTargetPrecise = false;
    boolean moveTargetOnRope = false;
    String moveTargetSource = null;
    // No-progress give-up: closest manhattan distance reached toward moveTarget so far, and when that
    // best last improved. If the bot can't get closer for a while it abandons the move (unreachable /
    // blocked / bug) instead of trying forever. Reset whenever a new moveTarget is issued.
    int moveBestDist = Integer.MAX_VALUE;
    long moveProgressAtMs = 0L;
    private final BitSet visitedRegions = new BitSet();
    private int lastMoveRegion = -1;
    private int moveLoops;
    // Second progress measure, used only while a nav edge is committed: the closest distance
    // reached toward that edge's own waypoint. A route may legitimately walk AWAY from moveTarget
    // first (the Tower's Maze rope climb up to a jump-off anchor, a detour to a portal), and
    // closing on the waypoint is real progress. moveProgressGoal remembers which waypoint the
    // measure belongs to; a swap re-baselines navProgressBestDist without renewing the clock.
    Point moveProgressGoal = null;
    int navProgressBestDist = Integer.MAX_VALUE;

    // A CHASE goal: the pixel moves every beat because the thing being chased walks, and reaching a
    // pixel the mob has ALREADY LEFT is not arrival. Trading the order away on contact left the bot
    // goal-less between beats (it stood still until the next one) - the "small stuttering steps". The
    // order therefore stays live while the bot is IN PLACE; only the movement is stood down.
    boolean moveTargetTracking = false;

    Point farmAnchor = null;
    int farmAnchorMapId = -1;

    // ── Navigation state (written by NM, read by MM) ──
    String lastEdgeBlockReason = null;
    Point navTargetPos = null;
    // Final destination of the committed route, distinct from its next execution waypoint.
    Point navPathTargetPos = null;
    BotNavigationGraph navGraph = null;
    BotNavigationGraph.Edge navEdge = null;
    // Route-local exclusions from live launch failures, retained across edge replans.
    Set<BotNavigationGraph.Edge> navRejectedEdges;
    Point navRejectedGoal;
    BotNavigationGraph.Edge navJumpLaunchEdge = null;
    BotNavigationManager.DirectJumpApproach navDirectJumpApproach;
    int navJumpLaunchX = Integer.MIN_VALUE;
    int navJumpLaunchDelaySteps = Integer.MIN_VALUE;
    int navTargetRegionId = -1;
    boolean navPreciseTarget = false;
    int navBlockedPosTicks = 0;
    int navBlockedPosGiveUpTicks = 0;
    int navBlockedPosX = Integer.MIN_VALUE;
    int navBlockedPosY = Integer.MIN_VALUE;
    boolean graphWarmupFallback = false;
    int observedOwnerStepX = 0;
    int observedOwnerStepY = 0;
    String lastNavDecision = "-";

    // ── Stuck detection & unstuck ──
    int stuckMs = 0;
    int unstuckCooldownMs = 0;
    int stuckCheckX = Integer.MIN_VALUE;
    int stuckCheckY = Integer.MIN_VALUE;
    // True when this navigation tick found the committed edge's POSITION GATE satisfied and withheld the
    // launch only for a transient reason (exact-profile graph still baking, the launch window still being
    // walked into, or residual ground slide). The bot is exactly where it needs to be - waiting on the
    // engine, not wedged - so the stuck watchdog must not fire its random rescue hop (the "town bot
    // bounces in place at the ledge and never jumps to the platform beside it" report).
    // Decided per navigation tick by BotNavigationManager.tryExecuteJump; read by
    // BotMovementManager.isStuckCheckExempt.
    boolean launchReadyAwaiting = false;
    int airStuckTicks = 0;
    int airStuckX = Integer.MIN_VALUE;
    int airStuckY = Integer.MIN_VALUE;

    // Ours (climber escape): the driver-level climb-stall window state. A climber whose position
    // stops changing (~8px band) for CLIMB_STALL_ESCAPE_MS while not resting is parked mid-rope,
    // not climbing — GCMovementDriver.tickClimbStallEscape dismounts it toward ground.
    long climbStallSinceMs = 0L;
    int climbStallY = Integer.MIN_VALUE;
    int climbStallX = Integer.MIN_VALUE;

    // ── Movement-broadcast packet cache (dedup of no-op move packets) ──
    boolean movementBroadcastValid = false;
    int lastBroadcastX = 0;
    int lastBroadcastY = 0;
    int lastBroadcastVelX = 0;
    int lastBroadcastVelY = 0;
    int lastBroadcastStance = 0;
    int lastBroadcastFh = 0;

    BotMovementState(Character bot, Character owner) {
        this.bot = bot;
        this.owner = owner;
    }

    void suspendContactChecks() {
        pendingMobAttacks.clear();
        resetContactPosition();
    }

    void resetContactPosition() {
        lastMobTouchCheckPos = null;
        lastTrapCheckMs = -1;
        trapWarning = null;
        lastTrapFallRope = null;
    }

    boolean isPortalArriving() {
        return lastMap != bot.getMap() || portalDropAtMs > 0L || portalFalling;
    }

    void endFlight() {
        inAir = false;
        airBrakeProfile = null;
        portalFalling = false;
    }

    void resetMoveLoops() {
        visitedRegions.clear();
        lastMoveRegion = -1;
        moveLoops = 0;
    }

    // Only physical transitions count. A flight can land back on its takeoff ledge.
    // Restart the visited set at each return so A → B → C → A counts once per lap.
    boolean reachedMoveLoopLimit(int regionId) {
        if (regionId < 0) {
            if (inAir) lastMoveRegion = -1;
            return false;
        }
        if (regionId == lastMoveRegion) return false;
        lastMoveRegion = regionId;
        if (visitedRegions.get(regionId)) {
            visitedRegions.clear();
            moveLoops++;
        }
        visitedRegions.set(regionId);
        return moveLoops >= MOVE_LOOP_LIMIT;
    }
}
