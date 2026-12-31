package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.constants.game.CharacterStance;
import org.gms.server.maps.FieldLimit;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.FootholdTree;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Rope;

import java.awt.*;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Extracted near-verbatim from GreenCatMS (server.bots.BotPhysicsEngine), repackaged to GCMoveSystem
// with types renamed (BotEntry->BotMovementState, BotCombatManager->BotContactDamage). SoloMapling
// addition: beginPortalDrop(). Credit: NutNNut.
final class BotPhysicsEngine {
    private static final double CLIENT_GROUND_STEP_MS = MapleMovement.CLIENT_STEP_MS;
    private static final double CLIENT_GROUND_STEP_S = CLIENT_GROUND_STEP_MS / 1000.0;
    // Brake-to-stop sim bound for slippery landings: stop takes ~2.3/fs ticks from top
    // speed (11 at El Nath fs=0.2); 240 covers any fs >= ~0.01 with margin. Also bounds the
    // steer's glide-out sim (BotMovementManager.simulatedGlideOutStop).
    static final int POST_LANDING_BRAKE_TICK_CAP = 240;
    private static final int REGION_STITCH_GAP_PX = 2;
    // Max horizontal gap between adjacent foothold endpoints that the bot can walk across.
    // Shared with BotNavigationGraphProvider so walk-edge generation and physics agree.
    static final int WALK_GAP_PX = 12;
    static final int MIN_DOWN_JUMP_GAP_PX = 5;
    static final int DOWN_JUMP_LIMIT_PX = 600;
    static final int EXTENDED_DOWN_JUMP_LIMIT_PX = 900;
    private static final int DOWN_JUMP_PROBE_PX = 300;
    private static final int TOP_ROPE_GRAB_GRACE_MS = 350;

    static class Config {
        public int TICK_MS = 50;

        // Values below calibrated against real-client CP_USER_MOVE packet captures
        // (monitored-packets logs for speed=100/jump=100 walk, long-fall terminal
        // velocity, and rope climb/jump). Old values kept in comments for reference.
        // Ground-truth source: wz/Map.wz/Physics.img.xml (loaded by v83 client into
        // physcfg @ *[0xbebfa0]+8). Field name listed inline where applicable.
        public int WALK_VEL = (int) MapleMovement.WALK_VEL_PXS; // Physics.img walkSpeed
        public float GRAVITY_PXS2 = (float) MapleMovement.GRAVITY_PXS2; // Physics.img gravityAcc
        public float JUMP_SPEED_PXS = (float) MapleMovement.JUMP_SPEED_PXS; // Physics.img jumpSpeed
        public float JUMP_DOWN_PXS = 196.0f;        // measured -196 px/s down-jump kick (not in Physics.img)
        public float JUMP_ROPE_PXS = 375.0f;        // rope-jump finding (NOT applied): real client kick = (±162, -277)
        // Flash Jump (Hermit/NL) apex impulse (GreenCatMS RE'd client constants — WZ has only mpCon, no
        // distance key). One-time mid-air set at the apex: 550 is a hard horizontal cap (does not scale with
        // speed%); -350 vertical re-launches the dash. See kb_bot_movement_skills_teleport_flashjump.
        public float FLASH_JUMP_H_PXS = 550.0f;
        public float FLASH_JUMP_V_PXS = -350.0f;
        public float MAX_FALL_PXS = (float) MapleMovement.MAX_FALL_PXS; // Physics.img fallSpeed
        public double HFORCE_PXS = 16.667;          // was 20.0 (yields 125 px/s walk via hF*GROUNDSLIP/(FRICTION+SLOPEFACTOR))
        public double GROUNDSLIP = 3.0;
        public double FRICTION = 0.3;
        public double SLOPEFACTOR = 0.1;
        // Slippery ground (fs<1) is a KINETIC regime in the client: constant accel/decel,
        // linear velocity ramps, hard cap at walkSpeed. Fitted to El Nath packet captures
        // (logs/monitored-packets-elnath-slippery-walk-left-right-spd{100,110}.log, fit
        // residuals <= 3.1 px/s) and consistent with client constants walkForce 140000 /
        // mass 100 and walkDrag 80000 / mass / 2 (client halves friction when fs<1).
        public double SLIP_WALK_ACCEL_PXSS = MapleMovement.SLIP_WALK_ACCEL; // x fs -> px/s^2 while a direction is held
        public double SLIP_GLIDE_DECEL_PXSS = MapleMovement.SLIP_GLIDE_DECEL; // x fs -> px/s^2 while gliding (no input)
        // Airborne horizontal control — CONFIRMED in disassembly (Angel.idb,
        // CVecCtrl::CalcFloat @ 0x9b2c3c) and packet-fitted (logs/monitored-packets-
        // elnath-tricky-jumps-spd100v2.log fs=0.2; logs/monitored-packets -
        // 100speedjumpmovement.log fs=1.0):
        //   - input held: ApplyForce(force=input*2*fs*10000, mass=100,
        //     vmax=(walkSpeed125/walkForce140000)*fs*10000 = 8.93 x fs px/s) =>
        //     accel 200 x fs px/s^2 toward the input, applied ONLY while the
        //     velocity component in the input direction is below 8.93 x fs px/s;
        //     hard clamp to that band edge on overshoot; NO-OP (no accel, no
        //     clamp) when already moving faster in the input direction. A
        //     counter-strafe therefore decelerates at 200 x fs straight through
        //     zero and pins at 8.93 x fs in the new direction (fs=1 packets:
        //     -103 -> -79 px/s over 120 ms = exactly +200 px/s^2); same-direction
        //     input adds ~nothing once moving. There is NO walkSpeed cap in the
        //     air — the observed <= 125 px/s is the ground cap carried in by the
        //     launch snap.
        //   - no input: drag toward 0 of 1 x fs px/s^2, switching to
        //     100 x fs px/s^2 while falling AT terminal velocity (vy = fallSpeed
        //     670); zero-cross clamped.
        //   - jump launch with a direction held snaps vx to +-walkSpeed instantly
        //     regardless of ground speed (62 -> 125 px/s within 30 ms at fs=1;
        //     El Nath -34 -> -124 where ground accel could only reach -44);
        //     with no input the current ground hspeed carries into the air.
        public double AIR_CONTROL_ACCEL_PXSS = 200.0;  // x fs -> px/s^2 toward held input
        public double AIR_INPUT_BAND_DIVISOR = 14.0;   // band = walkSpeed/14 x fs = 8.93 x fs px/s (walkSpeed/walkForce*10000)
        public double AIR_DRAG_PXSS = 1.0;             // x fs -> px/s^2 toward 0, no input
        public double AIR_DRAG_TERMINAL_PXSS = 100.0;  // x fs -> px/s^2 toward 0, no input at terminal fall

        public float CLIMB_SPEED_PXS = 100.0f;
        public int ROPE_GRAB_X = 8;
        public int MAX_SNAP_DROP = 16;
        public int MAX_SLOPE_UP = 26;
        // Ours: humanlike pause between two straight down-jumps. A player stands back up out of the
        // crouch, re-orients and re-presses Down+Alt — about a second before the next down-jump. Without
        // this beat the engine can re-fire a DROP within a couple of ticks of landing, which on
        // stacked-shaft maps (玩具塔) reads as one continuous dive floor-to-floor. Only gates
        // down-jump LAUNCHES (graph DROP edges, warmup-fallback drops, the CROUCH ground action);
        // ordinary jumps, walk-offs, rope climbs and swim drops are unaffected.
        public int DOWN_JUMP_CADENCE_MS = 1000;

        // Swim physics. Bot ticks at 50ms (TICK_MS); constants are in px/s and
        // px/s² so they're tick-rate independent. Ground-truth sources:
        //   - wz/Map.wz/Physics.img.xml (named doubles: swimSpeed, swimForce,
        //     swimSpeedDec, floatDrag1, floatDrag2, floatCoefficient, etc.)
        //   - Angel.idb: CalcFloat@CVecCtrl @ 0x9b2c3c (swim integrator),
        //     JustJump@CVecCtrl @ 0x9b1d3d (swim jump impulse)
        public float SWIM_VEL_PXS = 140.0f;          // Physics.img swimSpeed
        // Constants below are output of an automated least-squares fitter
        // (`tools/swim_fit.py`) — not hand-tuned. Decodes all swim packet
        // logs (burst, burst-upheld, upheld, downheld) into 34 (vy0, dur,
        // vy_end) tuples and fits a linear-drag model dv/dt = g_eff - k·v
        // via scipy differential_evolution. Quadratic drag term tested but
        // converged to zero. Re-run after collecting more packet captures.
        //
        // Packet terminal sinks from monitored-packets-swim{,-upheld,-downheld}.log:
        //   no-key  = 140 px/s, UP-held = 42 px/s, DOWN-held = 210 px/s.
        // Keep these as explicit caps; the fitted acceleration/drag model only
        // controls how quickly the bot approaches the packet-observed terminal.
        public float SWIM_GRAVITY_PXS2 = 590.0f;
        public float SWIM_FRICTION_HZ = 4.21f;
        public float SWIM_ACCEL_PXS2 = 600.0f;       // horizontal accel (not yet calibrated)
        public float SWIM_MAX_SPEED_PXS = 800.0f;
        public int SWIM_ARRIVAL_RADIUS_PX = 8;

        public float SWIM_JUMP_BURST_PXS = 1000.0f;
        public float SWIM_UP_THRUST_PXS2 = 412.0f;
        public float SWIM_DOWN_THRUST_PXS2 = 295.0f;
        public float SWIM_FREE_MAX_SINK_PXS = 140.0f; // observed no-key terminal
        public float SWIM_DOWN_MAX_SPEED_PXS = 210.0f; // observed DOWN-held terminal
        public float SWIM_UP_MAX_SINK_PXS = 42.0f;     // observed UP-held terminal
        // Cooldown reflects observed swim-jump cadence. Jump@CVecCtrl @
        // 0x9b2202 calls JustJump with no engine cooldown, but in practice
        // the swim-burst animation gates the next effective jump to ~500ms.
        public int SWIM_JUMP_COOLDOWN_MS = 500;
        public int SWIM_LEVEL_BAND_PX = 30;          // |dy| <= this = "same level" → UP hold
        // Clearance the swim controller aims for above a blocking wall's top before resuming normal
        // horizontal steering over it. The swept wall test passes only strictly above the top, so
        // stopping right at the lip would re-clip; this margin keeps the bot unambiguously clear.
        // Sized near one swim-burst tick's rise (~SWIM_JUMP_BURST_PXS x tickS). See computeSwimIntents'
        // wall-ahead branch and BotPhysicsEngine.swimWallTopAhead (which folds this margin in).
        public int SWIM_WALL_CLEAR_PX = 40;
        public int SWIM_DOWN_BAND_PX = 120;          // dy in (level, this] = free sink; > this = DOWN hold
        public int SWIM_JUMP_TRIGGER_DY_PX = 100;    // dy <= -this px = trigger JUMP burst (with cooldown)
    }

    record GroundMotion(int stepX, boolean lostGround) {
    }

    record GroundTravelState(double physX, double hspeed, double carryMs) {
    }

    record GroundStepResult(Point point,
                            Foothold foothold,
                            GroundTravelState state,
                            int stepX,
                            int velocityX,
                            boolean lostGround) {
    }

    private record GroundRegionSample(int x, int y, Foothold foothold) {
        Point point() {
            return new Point(x, y);
        }
    }

    private record GroundStepPreview(int baseY, Point point, Foothold foothold, boolean lostGround, boolean blocked) {
    }

    // graph==null marks the in-flight BUILDER's lookup (see setBuildWalkRegionLookup): it carries a
    // partially-built region index and must never be cached or reused as a finished graph's lookup.
    private record WalkRegionLookup(int mapId,
                                    BotNavigationGraph graph,
                                    Map<Integer, BotNavigationGraph.Region> regionsById,
                                    Map<Integer, Integer> regionIdByFootholdId,
                                    Map<Integer, Foothold> footholdsById) {
    }

    record MovementSnapshot(int velX, int velY, int stance) {
    }

    static final class JumpLanding {
        private final Point point;
        private final Foothold foothold;
        private final double incomingDeltaX;
        private final double incomingDeltaY;
        private final int ticks;

        JumpLanding(Point point, Foothold foothold) {
            this(point, foothold, 0.0, 0.0, 0);
        }

        JumpLanding(Point point, Foothold foothold, double incomingDeltaX, double incomingDeltaY) {
            this(point, foothold, incomingDeltaX, incomingDeltaY, 0);
        }

        JumpLanding(Point point, Foothold foothold, double incomingDeltaX, double incomingDeltaY, int ticks) {
            this.point = point;
            this.foothold = foothold;
            this.incomingDeltaX = incomingDeltaX;
            this.incomingDeltaY = incomingDeltaY;
            this.ticks = ticks;
        }

        Point point() {
            return point;
        }

        Foothold foothold() {
            return foothold;
        }

        double incomingDeltaX() {
            return incomingDeltaX;
        }

        double incomingDeltaY() {
            return incomingDeltaY;
        }

        int timeMs() {
            return ticks * cfg.TICK_MS;
        }
    }

    record PostLandingJump(JumpLanding landing,
                           Point finalPoint,
                           Foothold finalFoothold,
                           boolean lostGround) {
    }

    record WalkOffLanding(Point launchPoint,
                          int launchStepX,
                          JumpLanding landing,
                          int travelTimeMs) {
    }

    enum AirCollisionType {
        NONE,
        WALL,
        CEILING,
        LAND
    }

    record AirCollision(AirCollisionType type, Point point, Foothold foothold, double progress) {
        private static final AirCollision NONE = new AirCollision(AirCollisionType.NONE, null, null, Double.POSITIVE_INFINITY);

        static AirCollision none() {
            return NONE;
        }
    }

    private record RopeGrabResult(Point point, int ticks) {}

    enum AirborneStepResult {
        WALL,
        CEILING,
        LANDED,
        GRABBED_ROPE,
        CONTINUE
    }

    static Config cfg = new Config();
    private static final ThreadLocal<WalkRegionLookup> ACTIVE_BUILD_WALK_REGION_LOOKUP = new ThreadLocal<>();

    private BotPhysicsEngine() {
    }

    private static BotMovementProfile profileOrBase(BotMovementProfile profile) {
        return profile != null ? profile : BotMovementProfile.base();
    }

    static float tickS() {
        return cfg.TICK_MS / 1000f;
    }

    static float maxFallPerTick() {
        return cfg.MAX_FALL_PXS * tickS();
    }

    // Fall integrators (simulateLanding / simulateRopeGrabCore) run until they land/grab OR the bot
    // falls past the map floor (.mapFloorY). This big tick cap is only a runaway backstop (a
    // wall/ceiling bounce that never makes vertical progress); normal termination is the map-bound
    // early-exit. Sized large so a tall in-bounds shaft (the ~2100px Ellinia tree) always reaches the
    // floor — the old flat 1500ms (~1000px at terminal velocity) cut long single-falls short, so no
    // landing was found and no DROP/JUMP/ROPE edge was generated, leaving the bot unable to descend.
    static final int FALL_SIM_TICK_CAP = 2000;

    /* Lowest Y a fall can keep going before it has certainly left the map (VR bottom + slack for the
     *  odd foothold placed just under the boundary). Integer.MAX_VALUE when the map has no VR
     *  bounds, so the tick cap alone backstops. */
    private static int mapFloorY(MapleMap map) {
        java.awt.Rectangle area = map == null ? null : map.getMapArea();
        return area != null && area.height > 0 ? area.y + area.height + 600 : Integer.MAX_VALUE;
    }

    /* Lowest Y a swimming bot may sink to: the map's VR bottom, i.e. the client's own map boundary.
     * Integer.MAX_VALUE when the map has no usable VR bounds, so nothing changes for those maps
     * (the driver's fall-off-map recovery still backstops them). See applySwimMotion. */
    private static int swimFloorY(MapleMap map) {
        return MapleMovement.swimFloorY(map);
    }

    static float jumpForcePerTick() {
        return cfg.JUMP_SPEED_PXS * tickS();
    }

    static float jumpForcePerTick(BotMovementProfile profile) {
        return profileOrBase(profile).jumpSpeedPxs() * tickS();
    }

    static float downJumpForcePerTick() {
        return cfg.JUMP_DOWN_PXS * tickS();
    }

    static float ropeJumpForcePerTick() {
        return cfg.JUMP_ROPE_PXS * tickS();
    }

    static float ropeJumpForcePerTick(BotMovementProfile profile) {
        return profileOrBase(profile).ropeJumpSpeedPxs() * tickS();
    }

    // Flash-jump apex impulse per tick (px/tick = px/s * tickS). Horizontal is the ±550 client cap; vertical
    // -350 re-launches the dash arc. Injected once at the apex in stepAirborne (adapted from GreenCatMS).
    static float flashJumpHPerTick() {
        return cfg.FLASH_JUMP_H_PXS * tickS();
    }

    static float flashJumpVPerTick() {
        return cfg.FLASH_JUMP_V_PXS * tickS();
    }

    // Ours (tier/fit layer): the velY at which the armed dash fires. Scale 1 fires exactly at the apex
    // (velY >= 0 — the original GreenCatMS behavior); a reduced scale fires part-way up the ascent, so
    // the dash starts lower and lands sooner — the short flash jump for small platforms.
    static float flashJumpTriggerVelY(BotMovementState entry) {
        return -(1f - entry.flashJumpScale) * jumpForcePerTick(entry.movementProfile);
    }

    static int climbStepPerTick() {
        return Math.max(1, Math.round(cfg.CLIMB_SPEED_PXS * tickS()));
    }

    static float gravityPerTick() {
        float t = tickS();
        return cfg.GRAVITY_PXS2 * t * t;
    }

    static int walkStep(MapleMap map) {
        return walkStep(map, BotMovementProfile.base());
    }

    static int walkStep(MapleMap map, BotMovementProfile profile) {
        double step = maxHSpeedPerClientStep(profile) * cfg.TICK_MS / CLIENT_GROUND_STEP_MS;
        return Math.max(1, (int) Math.round(step));
    }

    /*
     * Distance (px) needed for a bot starting from a standstill to reach (near) max walk speed
     * before walking off a ledge. O(1) derivation from config constants — used by graphgen to
     * place directional-drop launch points without simulating the runway tick by tick.
     *
     * Friction model: dv/dt = hF*slip - (friction+slope)*v. Terminal v_max = hF*slip/(friction+slope).
     * Time to ~95% terminal ≈ 3/(friction+slope). We use a fixed multiple of walkStep that comfortably
     * exceeds the 95% mark for the calibrated constants without iterating.
     *
     * Slippery ground is kinetic (see .applySlipperyGroundStep): the exact distance
     * to top speed is v_max&sup2;/(2*accel*fs) — ~28 px at El Nath fs=0.2 — added on top of the
     * fs=1 heuristic instead of the old 1/fs stretch (which over-reserved 180 px and starved
     * snow maps of launch anchors).
     */
    static int launchRunwayPx(MapleMap map, BotMovementProfile profile) {
        int step = walkStep(map, profile);
        double fs = mapGroundSlipScale(map, profile);
        if (fs >= 1.0) {
            return Math.max(40, step * 6);
        }
        double vmaxPxs = maxHSpeedPerClientStep(profile) / CLIENT_GROUND_STEP_S;
        double accelDistPx = vmaxPxs * vmaxPxs / (2 * cfg.SLIP_WALK_ACCEL_PXSS * fs);
        return (int) Math.max(40, Math.round(step * 6 + accelDistPx));
    }

    static int velocityFromDeltaX(double deltaX) {
        return (int) Math.round(deltaX * (1000.0 / cfg.TICK_MS));
    }

    static void syncGroundPosition(BotMovementState entry, int x) {
        if (entry.hspeed == 0.0 && (int) Math.round(entry.physX) != x) {
            entry.physX = x;
        }
    }

    /*
     * Syncs ground position, then returns the foothold the bot is standing on.
     * If no foothold is found the bot has walked off the edge — physics starts a fall and this
     * returns null. Movement must check for null and return early without applying ground actions.
     */
    static Foothold syncAndDetectGround(BotMovementState entry, Character bot) {
        Point feet = bot.getPosition();
        Foothold fh = standingFoothold(entry, feet);
        syncGroundPosition(entry, feet.x);
        if (fh == null) {
            beginFall(entry, bot, 0);
        }
        return fh;
    }

    /*
     * How far (px) a bot's feet may sit off a foothold's own interpolated line and still count as
     * standing on it. Purely the truncation-vs-rounding artefact described above: the host truncates
     * its slope interpolation, the graph rounds, so the disagreement is never more than one pixel.
     */
    static final int GROUND_LINE_SLACK_PX = 1;

    static Foothold standingFoothold(BotMovementState entry, Point position) {
        // Two unrelated FHs can share the very same foot pixel. Keep the integrator's
        // contact rather than changing platform at a seam just because of bucket order.
        Foothold known = entry.groundContact;
        if (known != null && position.x == (int) Math.round(entry.physX) && position.y == entry.physY) return known;
        return findGroundFoothold(entry.bot.getMap(), position);
    }

    static Foothold findGroundFoothold(MapleMap map, Point position) {
        if (map == null || map.getFootholds() == null || position == null) {
            return null;
        }

        // The foothold the feet are literally standing ON must win over anything the probes find.
        // Both probes below are "lowest foothold at or under this y", which on a slope can skip the
        // bot's own foothold by one pixel (the tree truncates its interpolation, the graph rounds) and
        // answer a DIFFERENT foothold - one storey up or down - from a column where several overlap.
        // That is what makes a bot on one uninterrupted ledge read as "the platform changed" and
        // replan a jump/drop. Asking the exact-column question first is both cheaper and correct.
        Foothold underfoot = footholdUnderFeet(map, position);
        if (underfoot != null) {
            return underfoot;
        }

        Foothold exact = findBelowIndexed(map, position);
        Foothold offset = findBelowIndexed(map, new Point(position.x, position.y - cfg.MAX_SLOPE_UP));
        if (exact == null) return offset;
        if (offset == null) return exact;

        // On sloped footholds, integer truncation of the interpolated Y can make the foothold's
        // computed Y fall 1px above the player's stored position, causing findBelow to skip it
        // and return a distant platform instead. Mirror findGroundPoint: pick the closer result.
        Point exactGround = pointBelowIndexed(map, position);
        Point offsetGround = pointBelowIndexed(map, new Point(position.x, position.y - cfg.MAX_SLOPE_UP));
        if (exactGround == null) return offset;
        if (offsetGround == null) return exact;
        return Math.abs(offsetGround.y - position.y) < Math.abs(exactGround.y - position.y) ? offset : exact;
    }

    /*
     * The foothold whose own line passes through {@code position} at its column, or null.
     *
     * Anchored on the SAME interpolation the bots are drawn with (the graph's rounding), with a
     * {@link #GROUND_LINE_SLACK_PX} tolerance for the one-pixel disagreement with the tree's
     * truncating findBelow - the disagreement that makes the two probes below skip the bot's own
     * foothold and answer one a storey away.
     *
     * Only candidates whose span contains the column are considered, so a bot standing between two
     * platforms gets null and the ordinary probes answer. This can never invent ground, and walls
     * are excluded because they are vertical stubs, never ground.
     */
    private static Foothold footholdUnderFeet(MapleMap map, Point position) {
        Foothold best = null;
        int bestDelta = Integer.MAX_VALUE;
        for (IndexedGround ground : collisionIndex(map).groundBucketAt(position.x)) {
            if (!ground.coversX(position.x)) continue;
            int delta = Math.abs(ground.yAt(position.x) - position.y);
            if (delta <= GROUND_LINE_SLACK_PX && delta < bestDelta) {
                best = ground.foothold();
                bestDelta = delta;
            }
        }
        return best;
    }

    static Point findGroundPoint(MapleMap map, Point position) {
        if (map == null || position == null) {
            return null;
        }

        Point exactGround = pointBelowIndexed(map, position);
        Point offsetGround = pointBelowIndexed(map, new Point(position.x, position.y - cfg.MAX_SLOPE_UP));
        if (exactGround == null) {
            return offsetGround;
        }
        if (offsetGround == null) {
            return exactGround;
        }

        int exactDistance = Math.abs(exactGround.y - position.y);
        int offsetDistance = Math.abs(offsetGround.y - position.y);
        return offsetDistance < exactDistance ? offsetGround : exactGround;
    }

    /*
     * Whether the column at {@code from.x} holds standable ground strictly between {@code from.y}
     * and {@code toY} — the question a rope arrival has to answer: "is there a platform on this
     * rope's own column between me and the rope's bottom, i.e. a ledge I would have to keep
     * climbing to instead of hanging here?"
     *
     * A rope hanging over open floor all the way down has NO such landing, so a goal anywhere on
     * it is a genuine mid-rope hang. A rope crossing a platform does have one, and a goal above
     * that platform must keep climbing to it instead of stopping in the air.
     *
     * Both bounds are exclusive: the target pixel itself is not "between", and neither is a
     * platform sharing the rope's bottom y (that is the rope's own landing). Walls (x1==x2) never
     * appear at all — the collision index files them separately from standable ground, which is
     * exactly right: a wall column offers no surface to stand on.
     */
    static boolean hasLandingBetween(MapleMap map, Point from, int toY) {
        if (map == null || map.getFootholds() == null || from == null) {
            return false;
        }
        FootholdCollisionIndex index = collisionIndex(map);
        if (index == UNINDEXABLE) {
            return false; // no index: treat as "no landing", the caller keeps its old behaviour
        }
        int probeY = from.y + 1; // exclusive of the target's own pixel
        for (IndexedGround ground : index.groundBucketAt(from.x)) {
            // Span test on the min/max edges: 432 of the WZ's 233034 walkable footholds are
            // authored right-to-left (x1 > x2, e.g. 109010108's x 79..-169 ledge), so the raw
            // getX1()/getX2() comparison would miss the column and report "no landing" on the 18
            // rope/foothold pairs of that shape.
            if (Math.min(ground.x1(), ground.x2()) > from.x || Math.max(ground.x1(), ground.x2()) < from.x) {
                continue;
            }
            int fy = ground.yAt(from.x);
            if (fy >= probeY && fy < toY) {
                return true;
            }
        }
        return false;
    }

    // Match IndexedGround.coversX and the host's findBelow. A right-to-left outline
    // can close a platform, but the bot cannot stand on it or launch a jump from it.
    static boolean isWalkableFoothold(Foothold foothold) {
        return foothold != null && foothold.getX1() < foothold.getX2();
    }

    // Canonical walk-connectivity rule shared by graph region merging and runtime ground traversal.
    // If two foothold endpoints form a walkable local step, they must be in the same walk region.
    static boolean canWalkAcrossFootholds(MapleMap map, Foothold first, Foothold second) {
        if (!isWalkableFoothold(first) || !isWalkableFoothold(second)) {
            return false;
        }

        EndpointConnection connection = sharedEndpointConnection(first, second);
        if (connection == null) {
            connection = closestEndpointConnection(first, second);
            if (connection == null
                    || (Math.abs(connection.to().x - connection.from().x)
                    + Math.abs(connection.to().y - connection.from().y)) > 2) {
                return false;
            }
        }

        int dx = Math.abs(connection.to().x - connection.from().x);
        int dy = connection.to().y - connection.from().y;
        if (!isWalkableEndpointStep(dx, dy)) {
            return false;
        }

        return !isWalkConnectionBlockedByWall(map, first, second);
    }

    static boolean isWalkConnectionBlockedByWall(MapleMap map, Foothold first, Foothold second) {
        EndpointConnection connection = closestEndpointConnection(first, second);
        // Probe from inside both pieces: a shared endpoint has zero width, so testing only
        // the endpoint pair misses a wall on the seam (LPQ stage 3, FH267/FH269 at x=265).
        Point from = insideFootholdEndpoint(first, connection.from());
        Point to = insideFootholdEndpoint(second, connection.to());
        // Ground motion checks walls at the source height before snapping onto a slope.
        Point forward = new Point(to.x, from.y);
        Point reverse = new Point(from.x, to.y);
        int minX = Math.min(connection.from().x, connection.to().x);
        int maxX = Math.max(connection.from().x, connection.to().x);
        for (Foothold wall : collisionIndex(map).collidableWalls()) {
            // The inset may reach the OTHER end of a 1px ledge. That wall blocks leaving
            // the ledge, not entering it through this seam (LPQ stage 7's tiny end caps).
            if (wall.getX1() < minX || wall.getX1() > maxX) continue;
            if (wallCollision(wall, from, forward, true).type() == AirCollisionType.WALL
                    || wallCollision(wall, to, reverse, true).type() == AirCollisionType.WALL) return true;
        }
        return false;
    }

    private static Point insideFootholdEndpoint(Foothold foothold, Point endpoint) {
        int x = endpoint.x + Integer.signum(foothold.getX1() + foothold.getX2() - 2 * endpoint.x);
        return new Point(x, IndexedGround.of(foothold).yAt(x));
    }

    private record EndpointConnection(Point from, Point to) {
    }

    private static Point[] endpoints(Foothold fh) {
        return new Point[]{new Point(fh.getX1(), fh.getY1()), new Point(fh.getX2(), fh.getY2())};
    }

    private static EndpointConnection closestEndpointConnection(Foothold first, Foothold second) {
        EndpointConnection best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (Point from : endpoints(first)) {
            for (Point to : endpoints(second)) {
                int distance = Math.abs(to.x - from.x) + Math.abs(to.y - from.y);
                if (distance < bestDistance) {
                    best = new EndpointConnection(from, to);
                    bestDistance = distance;
                }
            }
        }
        return best;
    }

    private static EndpointConnection sharedEndpointConnection(Foothold first, Foothold second) {
        for (Point from : endpoints(first)) {
            for (Point to : endpoints(second)) {
                if (from.equals(to)) {
                    return new EndpointConnection(from, to);
                }
            }
        }
        return null;
    }

    static Point findWalkRegionGroundPoint(MapleMap map, Foothold foothold, int x, int referenceY) {
        WalkRegionLookup lookup = resolveWalkRegionLookup(map);
        GroundRegionSample sample = findWalkRegionGroundSample(lookup, walkRegion(lookup, foothold), x, referenceY);
        return sample == null ? null : sample.point();
    }

    static boolean canWalkGroundStep(MapleMap map, Point currentPos, int stepX) {
        if (map == null || currentPos == null) {
            return false;
        }
        return canWalkGroundStep(map, currentPos, findGroundFoothold(map, currentPos), stepX);
    }

    static boolean canWalkGroundStep(MapleMap map, Point currentPos, Foothold foothold, int stepX) {
        GroundStepPreview preview = previewGroundStep(map, currentPos, foothold, currentPos.x + stepX);
        return !preview.lostGround() && !preview.blocked();
    }

    static boolean isGroundStepBlockedByWall(MapleMap map, Point currentPos, int stepX) {
        if (map == null || currentPos == null || stepX == 0) {
            return false;
        }
        Foothold foothold = findGroundFoothold(map, currentPos);
        GroundStepPreview preview = previewGroundStep(map, currentPos, foothold, currentPos.x + stepX);
        return preview != null && preview.blocked();
    }

    static boolean isGroundRunwayBlockedByWall(MapleMap map, Point from, Point to) {
        return findGroundWallCollision(map, from, to).type() == AirCollisionType.WALL;
    }

    static boolean isFootholdEndpointBlocked(MapleMap map, Foothold foothold, int x, int inward) {
        int inside = x + inward;
        int y = downJumpFootholdY(foothold, inside);
        Point from = new Point(inside, y);
        Point to = new Point(x, y);
        FootholdCollisionIndex index = collisionIndex(map);
        for (int i = index.firstWallAtOrAfter(x); i < index.wallsByX.length; i++) {
            Foothold wall = index.wallsByX[i];
            if (wall.getX1() != x) break;
            if (wallCollision(wall, from, to, true).type() == AirCollisionType.WALL) return true;
        }
        return false;
    }

    /*
     * Wall top a swimmer must still rise above to pass horizontally from `from` toward `to`, or
     * Integer.MIN_VALUE when no collidable vertical wall blocks that path. Considers only walls
     * strictly between the two X's, in the travel direction, whose span the swimmer has not yet
     * cleared: SWIM_WALL_CLEAR_PX above the wall's top counts as still blocked, so the swimmer ends
     * up unambiguously above the wall (exactly at the top lip the swept collision would clip it back).
     * A wall already behind, fully below the swimmer, or cleared by the margin does not block.
     * Returns the HIGHEST blocking wall top (smallest Y) — clearing every blocking wall's top clears
     * them all. Mirrors the swim integrator's own wall test in applySwimMotion, whose horizontal
     * component is zeroed on WALL; without an explicit target the greedy swim controller never rises
     * past a same-level wall and just pins against it (Aqua Road / Crystal Canyon floor walls).
     */
    static int swimWallTopAhead(MapleMap map, Point from, Point to) {
        if (map == null) {
            return Integer.MIN_VALUE;
        }
        return swimWallTopAhead(collisionIndex(map).collidableWalls(), from, to);
    }

    static int swimWallTopAhead(java.util.List<Foothold> collidableWalls, Point from, Point to) {
        if (collidableWalls == null || from == null || to == null) {
            return Integer.MIN_VALUE;
        }
        int dir = Integer.signum(to.x - from.x);
        if (dir == 0) {
            return Integer.MIN_VALUE;
        }
        int requiredTop = Integer.MIN_VALUE;
        for (Foothold wall : collidableWalls) {
            int wx = wall.getX1();
            if (dir > 0 ? (wx <= from.x || wx >= to.x) : (wx >= from.x || wx <= to.x)) {
                continue;
            }
            int minY = Math.min(wall.getY1(), wall.getY2());
            int maxY = Math.max(wall.getY1(), wall.getY2());
            if (from.y < minY - cfg.SWIM_WALL_CLEAR_PX || from.y > maxY) {
                continue;
            }
            if (requiredTop == Integer.MIN_VALUE || minY < requiredTop) {
                requiredTop = minY;
            }
        }
        return requiredTop;
    }

    static boolean isGroundFarBelow(MapleMap map, Point position) {
        if (map == null || position == null) {
            return true;
        }
        Point ground = findGroundPoint(map, position);
        return ground == null || ground.y > position.y + cfg.MAX_SNAP_DROP;
    }

    private static BotNavigationGraph.Region walkRegion(WalkRegionLookup lookup, Foothold foothold) {
        if (lookup == null || foothold == null) return null;
        return lookup.regionsById().get(lookup.regionIdByFootholdId().getOrDefault(foothold.getId(), -1));
    }

    private static GroundRegionSample findWalkRegionGroundSample(WalkRegionLookup lookup,
                                                                BotNavigationGraph.Region region,
                                                                int x, int referenceY) {
        if (region == null || region.isRopeRegion) {
            return null;
        }

        BotNavigationGraph.Segment bestSegment = null;
        int bestX = 0, bestY = 0;
        int bestScore = Integer.MAX_VALUE;
        boolean foundContainingSegment = false;
        for (BotNavigationGraph.Segment segment : region.segments) {
            int candidateX = segment.clampX(x);
            int dx = Math.abs(candidateX - x);
            if (dx == 0 && !foundContainingSegment) {
                // A covering segment rules out all gap stitches, even if its height fails below.
                foundContainingSegment = true;
                bestSegment = null;
            } else if (dx > 0 && (foundContainingSegment || dx > REGION_STITCH_GAP_PX)) {
                continue;
            }

            int candidateY = segment.yAt(candidateX);
            int dy = candidateY - referenceY;
            if (dy > cfg.MAX_SNAP_DROP || dy < -cfg.MAX_SLOPE_UP) {
                continue;
            }

            int score = dx * 1000 + Math.abs(dy);
            if (bestSegment == null || score < bestScore || (score == bestScore && candidateY > bestY)) {
                bestSegment = segment;
                bestX = candidateX;
                bestY = candidateY;
                bestScore = score;
            }
        }

        if (bestSegment == null) {
            return null;
        }

        Foothold bestFoothold = lookup.footholdsById().get(bestSegment.footholdId);
        if (bestFoothold == null) {
            return null;
        }
        return new GroundRegionSample(bestX, bestY, bestFoothold);
    }

    static void setBuildWalkRegionLookup(MapleMap map,
                                         Map<Integer, BotNavigationGraph.Region> regionsById,
                                         Map<Integer, Integer> regionIdByFootholdId,
                                         Map<Integer, Foothold> footholdsById) {
        if (map == null || regionsById == null || regionIdByFootholdId == null || footholdsById == null) {
            ACTIVE_BUILD_WALK_REGION_LOOKUP.remove();
            return;
        }
        // The graph here is the one still being built, so it is passed as null: the in-flight
        // builder's lookup must never be cached or reused as a finished graph's lookup.
        ACTIVE_BUILD_WALK_REGION_LOOKUP.set(
                new WalkRegionLookup(map.getId(), null, regionsById, regionIdByFootholdId, footholdsById));
    }

    static void clearBuildWalkRegionLookup() {
        ACTIVE_BUILD_WALK_REGION_LOOKUP.remove();
    }

    // Memoized runtime lookups, keyed by mapId. Both the graph and the foothold map are
    // immutable once built, so one shared instance is safe for
    // concurrent readers. A cached entry is only reused while it still points at the SAME graph
    // instance for that map, and is invalidated whenever a graph is rebuilt/replaced
    // (see BotNavigationGraphProvider) - so a stale region index can never outlive its graph.
    // The in-flight builder's lookup (setBuildWalkRegionLookup) is separate and never cached.
    private static final Map<Integer, WalkRegionLookup> WALK_REGION_LOOKUPS = new ConcurrentHashMap<>();

    private static WalkRegionLookup resolveWalkRegionLookup(MapleMap map) {
        if (map == null) {
            return null;
        }

        // A graph currently being built on THIS thread wins (build paths mutate partially-built state).
        WalkRegionLookup activeLookup = ACTIVE_BUILD_WALK_REGION_LOOKUP.get();
        if (activeLookup != null && activeLookup.mapId() == map.getId()) {
            return activeLookup;
        }

        BotNavigationGraph graph = BotNavigationGraphProvider.peekGraph(map);
        if (graph == null) {
            return null;
        }

        Map<Integer, Foothold> footholds = collisionIndex(map).byId();
        WalkRegionLookup cached = WALK_REGION_LOOKUPS.get(map.getId());
        if (cached != null && cached.graph() == graph && cached.footholdsById() == footholds) {
            return cached;
        }

        WalkRegionLookup built = new WalkRegionLookup(
                graph.mapId, graph, graph.regionsById, graph.regionIdByFootholdId, footholds);
        WALK_REGION_LOOKUPS.put(map.getId(), built);
        return built;
    }

    /** Drop a cached lookup when a map's graph is replaced. */
    public static void invalidateWalkRegionLookup(int mapId) {
        WALK_REGION_LOOKUPS.remove(mapId);
    }

    static Foothold footholdById(MapleMap map, int id) {
        return collisionIndex(map).byId().get(id);
    }

    private static GroundStepPreview previewGroundStep(MapleMap map, Point currentPos, Foothold foothold, int nextX) {
        if (map == null || currentPos == null) {
            return null;
        }

        // Both ends of a step use the same region, including during a graph rebuild.
        WalkRegionLookup lookup = resolveWalkRegionLookup(map);
        BotNavigationGraph.Region region = walkRegion(lookup, foothold);
        GroundRegionSample standing = findWalkRegionGroundSample(lookup, region, currentPos.x, currentPos.y);
        int baseY = currentPos.y;
        if (standing != null) {
            baseY = standing.y();
        } else {
            Point ground = findGroundPoint(map, currentPos);
            if (ground != null) baseY = ground.y;
        }
        if (Math.abs(baseY - currentPos.y) > cfg.MAX_SLOPE_UP) baseY = currentPos.y;

        AirCollision wall = findGroundWallCollision(map, currentPos, new Point(nextX, baseY));
        if (wall.type() == AirCollisionType.WALL) {
            return new GroundStepPreview(baseY, currentPos, foothold, false, true);
        }

        Point snappedPoint;
        Foothold snappedFoothold;
        boolean lostGround;
        if (region != null) {
            GroundRegionSample snappedSample = findWalkRegionGroundSample(lookup, region, nextX, baseY);
            snappedPoint = snappedSample == null ? null : snappedSample.point();
            snappedFoothold = snappedSample == null ? null : snappedSample.foothold();
            lostGround = snappedPoint == null || snappedPoint.y > baseY + cfg.MAX_SNAP_DROP;
        } else {
            int probeY = Math.max(currentPos.y, baseY + 1);
            snappedPoint = findGroundPoint(map, new Point(nextX, probeY));
            lostGround = snappedPoint == null || snappedPoint.y > baseY + cfg.MAX_SNAP_DROP;
            snappedFoothold = snappedPoint == null ? null : findGroundFoothold(map, snappedPoint);
        }

        return new GroundStepPreview(baseY, snappedPoint, snappedFoothold, lostGround, false);
    }

    static void stopGroundMotion(BotMovementState entry) {
        entry.hspeed = 0.0;
    }

    static void resetMotion(BotMovementState entry, Point position) {
        clearMovementState(entry, position);
        syncCharacterState(entry);
    }

    static void teleportTo(BotMovementState entry, Character bot, Point position) {
        teleportTo(entry, bot, position, false);
    }

    static void teleportTo(BotMovementState entry, Character bot, Point position, boolean airborne) {
        bot.setPosition(position);
        clearMovementState(entry, position);
        if (airborne) {
            entry.inAir = true;
            entry.fallPeakPhysY = position.y;
        }
        syncCharacterState(entry);
    }

    /*
     * Organic map-entry drop: place the bot at its spawn point (the destination portal, which in
     * MapleStory sits a little above the floor) and start an airborne fall, so the bot drops to the
     * ground like a real player loading in — instead of snapping straight to the floor. The normal
     * airborne tick lands it and broadcasts the fall. Use only when ground exists below spawn.
     */
    static void beginPortalDrop(BotMovementState entry, Character bot, Point spawn) {
        teleportTo(entry, bot, spawn, true);
        entry.portalFalling = true;
    }

    static void markDead(BotMovementState entry, Character bot) {
        clearMovementState(entry, bot.getPosition());
        syncCharacterState(entry);
    }

    static void idleOnGround(BotMovementState entry, Character bot) {
        Point position = bot.getPosition();
        entry.endFlight();
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        // Clearing swimming here too keeps the "stand still" helper honest on dry land: resolveStance
        // ranks swimming above inAir/crouching, so a stale true would keep rendering the SWIM pose
        // even as this method otherwise settles the bot into a grounded idle (the map-entry float,
        // the deferred hand-over, and GCMovement.disable's settle all land here).
        entry.swimming = false;
        entry.climbUpIntent = false;
        clearRopeEntryIntent(entry);
        entry.downJumpSource = null;
        entry.velY = 0f;
        entry.airVelX = 0;
        entry.airSteerVelX = 0.0;
        entry.fixedAirArc = false;
        entry.moveDir = 0;
        entry.groundBrakeDir = 0;
        entry.physX = position.x;
        entry.physY = position.y;
        stopGroundMotion(entry);
        setMovementVelocity(entry, 0, 0);
        syncCharacterState(entry);
    }

    static void proneOnGround(BotMovementState entry, Character bot) {
        idleOnGround(entry, bot);
        entry.crouching = true;
        entry.downJumpPending = false;
        entry.pendingDownJumpEdge = null;
        syncCharacterState(entry);
    }

    static void queueDownJump(BotMovementState entry, Character bot) {
        queueDownJump(entry, bot, null);
    }

    static void queueDownJump(BotMovementState entry, Character bot, BotNavigationGraph.Edge edge) {
        idleOnGround(entry, bot);
        entry.downJumpPending = true;
        entry.pendingDownJumpEdge = edge;
        entry.crouching = true;
        syncCharacterState(entry);
    }

    /*
     * Ours: humanlike cadence gate between two straight down-jumps. Armed at every takeoff
     * (beginDownJump, both land and swim paths) so it always fires exactly once per down-jump.
     * The engine otherwise re-fires a DROP within a couple of ticks of landing — the tick cadence
     * has no human pause — which on stacked-shaft maps (玩具塔) dives floor-to-floor visibly faster
     * than a player pressing Down+Alt can. Gated at the three down-jump entry points only.
     */
    static boolean downJumpOnCadenceCooldown(BotMovementState entry) {
        return entry.downJumpCadenceUntilMs > MovementClock.nowMs();
    }

    static void queueTopRopeEntry(BotMovementState entry, Character bot, Rope rope, int y) {
        idleOnGround(entry, bot);
        entry.ropeEntryPending = true;
        entry.ropeEntryRope = rope;
        entry.ropeEntryY = y;
        syncCharacterState(entry);
    }

    static void beginGroundJump(BotMovementState entry, Character bot, int airVelX) {
        // A 疾驰 burst rides through a jump exactly like the real timed buff: the launch velocity
        // derives from the un-burst profile (resolveAirVelocityX / carriedAirVelX clamp), so the
        // arc stays inside its validated band, and the dash resumes on landing.
        // In swim maps, physics owns horizontal motion — drop any committed
        // airVelX/fixedAirArc the caller passed so swim integrator can steer.
        // Movement layer expresses *intent only* in water.
        if (bot.getMap() != null && bot.getMap().isSwim()) {
            airVelX = 0;
            // Ground jump in water uses the regular jump impulse, but once the
            // character leaves the foothold the value is in swim px/s units.
            // Do not route this through launchAirborne's packet velocity
            // conversion: that path expects px/tick and emits a huge one-tick
            // velocity when given swim px/s.
            Point position = bot.getPosition();
            entry.climbing = false;
            entry.climbRope = null;
            entry.inAir = true;
            entry.swimming = true;
            entry.crouching = false;
            entry.physX = position.x;
            entry.physY = position.y;
            entry.velY = -profileOrBase(entry.movementProfile).jumpSpeedPxs();
            stopGroundMotion(entry);
            entry.climbUpIntent = false;
            entry.airVelX = 0;
            entry.airSteerVelX = 0.0;
            entry.fixedAirArc = false;
            entry.downJumpPending = false;
            entry.swimJumpRequested = false;
            // The first impulse off a foothold is the small ground jump. A
            // mid-water swim burst may follow later, but not on the next swim
            // tick just because the steering target is still above the bot.
            entry.swimNextJumpAtMs = MovementClock.nowMs() + cfg.SWIM_JUMP_COOLDOWN_MS;
            setMovementVelocity(entry, 0, Math.round(entry.velY));
            syncCharacterState(entry);
            return;
        }
        launchAirborne(entry, bot, bot.getPosition(), -jumpForcePerTick(entry.movementProfile), airVelX, false);
    }

    static void beginRopeJump(BotMovementState entry, Character bot, Rope target, int stepX) {
        float force = entry.climbing ? ropeJumpForcePerTick(entry.movementProfile) : jumpForcePerTick(entry.movementProfile);
        launchAirborne(entry, bot, bot.getPosition(), -force, stepX, true);
        // Fly the arc checked for the selected rope, even if the move target changes mid-flight.
        entry.ropeJumpTarget = target;
        entry.fixedAirArc = true;
    }

    static void beginJumpOffRope(BotMovementState entry, Character bot, int airVelX) {
        launchAirborne(entry, bot, bot.getPosition(), -ropeJumpForcePerTick(entry.movementProfile), airVelX, false);
    }

    static void beginDownJump(BotMovementState entry, Character bot) {
        // Ours: arm the humanlike cadence beat for the next down-jump BEFORE the guards — a guard
        // bail-out clears downJumpPending (the bot stays on this platform) and a failed launch is
        // exactly when a player would also pause before trying again.
        entry.downJumpCadenceUntilMs = MovementClock.nowMs() + cfg.DOWN_JUMP_CADENCE_MS;
        MapleMap map = bot.getMap();
        Point feet = bot.getPosition();
        boolean swim = map != null && map.isSwim();
        Foothold contact = standingFoothold(entry, feet);
        BotMovementCapabilities capabilities = BotMovementCapabilities.of(bot);
        BotNavigationGraph.Edge edge = entry.pendingDownJumpEdge;
        entry.pendingDownJumpEdge = null;
        JumpLanding landing = swim ? null : simulateDownJumpLanding(map, feet, contact, capabilities.extendedDownJump());
        // Crouching and takeoff happen on separate ticks. Recheck the live position and rider.
        if (swim ? !canStartDownJump(map, feet, contact, capabilities.extendedDownJump())
                : landing == null || !BotNavigationManager.downJumpMatchesEdge(entry.navGraph, edge, contact, landing)
                        || !DeadPitGuard.isLivableSurface(map, landing.foothold(), entry.movementProfile, capabilities)) {
            entry.downJumpPending = false;
            entry.crouching = false;
            syncCharacterState(entry);
            return;
        }
        // In swim maps a down-jump is a committed drop into water, not a land-map hop: swim physics
        // owns motion, so set up swim mode directly instead of routing through launchAirborne — whose
        // px/tick velocity the swim integrator (which reads px/s) would swallow whole, leaving the bot
        // on its takeoff platform. Swim gravity moves it through the takeoff foothold.
        int launchY = downJumpFootholdY(contact, feet.x);
        if (swim) {
            entry.climbing = false;
            entry.climbRope = null;
            entry.inAir = true;
            entry.swimming = true;
            entry.crouching = false;
            entry.physX = feet.x;
            entry.physY = launchY;
            entry.velY = 0f;
            stopGroundMotion(entry);
            entry.climbUpIntent = false;
            entry.airVelX = 0;
            entry.airSteerVelX = 0.0;
            entry.fixedAirArc = false;
            entry.downJumpPending = false;
            entry.downJumpSource = contact;
            entry.groundContact = null;
            entry.swimJumpRequested = false;
            // A mid-water swim burst may follow later, but not on the next swim tick just because
            // the steering target is still below the bot.
            entry.swimNextJumpAtMs = MovementClock.nowMs() + cfg.SWIM_JUMP_COOLDOWN_MS;
            setMovementVelocity(entry, 0, 0);
            syncCharacterState(entry);
            return;
        }
        launchAirborne(entry, bot, new Point(feet.x, launchY), -downJumpForcePerTick(), 0, false);
        entry.fixedAirArc = true;
        entry.downJumpSource = contact;
    }

    static void beginTopRopeEntry(BotMovementState entry, Character bot) {
        Rope rope = entry.ropeEntryRope;
        int ropeY = entry.ropeEntryY;
        clearRopeEntryIntent(entry);
        if (rope == null || bot == null) {
            syncCharacterState(entry);
            return;
        }
        Point position = bot.getPosition();
        if (position == null || Math.abs(position.x - rope.x()) > cfg.ROPE_GRAB_X || tooFarAboveRope(position, rope)) {
            syncCharacterState(entry);
            return;
        }
        attachToRope(entry, bot, rope, ropeY);
    }

    /* Called by navigation when a DROP edge is executed — bot intentionally walks off a ledge. */
    static void executeDrop(BotMovementState entry, Character bot, int airVelX) {
        beginFall(entry, bot, airVelX);
    }

    private static void beginFall(BotMovementState entry, Character bot, int airVelX) {
        beginFall(entry, bot, bot.getPosition(), airVelX);
    }

    private static void beginFall(BotMovementState entry, Character bot, Point position, int airVelX) {
        bot.setPosition(new Point(position));
        launchAirborne(entry, bot, position, 0f, airVelX, false);
    }

    static void beginKnockback(BotMovementState entry, Character bot, Point position, float initialVelY, int airVelX) {
        int preservedFacingDir = entry.facingDir;
        bot.setPosition(position);
        launchAirborne(entry, bot, position, initialVelY, airVelX, true);
        entry.facingDir = preservedFacingDir;
        syncCharacterState(entry);
    }

    static void applyAirKnockback(BotMovementState entry, Character bot, int airVelX) {
        int preservedFacingDir = entry.facingDir;
        Point position = bot.getPosition();
        entry.inAir = true;
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        entry.physX = position.x;
        entry.physY = position.y;
        stopGroundMotion(entry);
        entry.climbUpIntent = true;
        entry.airVelX = airVelX;
        entry.airSteerVelX = 0.0;
        entry.airBrakeProfile = null;
        entry.fixedAirArc = false;
        entry.downJumpPending = false;
        entry.pendingDownJumpEdge = null;
        entry.ropeJumpTarget = null;
        setMovementVelocity(entry, velocityFromDeltaX(airVelX), velocityFromAirStep(entry.velY));
        entry.facingDir = preservedFacingDir;
        syncCharacterState(entry);
    }

    private static void landOnGround(BotMovementState entry, Character bot, Point position) {
        landOnGround(entry, bot, position, null, 0.0, 0.0);
    }

    private static void landOnGround(BotMovementState entry,
                             Character bot,
                             Point position,
                             Foothold foothold,
                             double incomingDeltaX,
                             double incomingDeltaY) {
        // Fall distance = descent from peak-air-point down to landing point.
        // `fallPeakPhysY` was maintained in advanceAirbornePosition for this airborne period.
        double fallDistance = Double.isFinite(entry.fallPeakPhysY)
                ? Math.max(0.0, position.y - entry.fallPeakPhysY)
                : 0.0;
        bot.setPosition(position);
        entry.endFlight();
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        entry.climbUpIntent = false;
        entry.velY = 0f;
        entry.airVelX = 0;
        entry.airSteerVelX = 0.0;
        entry.fixedAirArc = false;
        // Drop any flash-jump intent that didn't reach its apex this airborne period, so a stale flag
        // can't fire a spurious dash on a later fall.
        entry.pendingFlashJump = false;
        entry.flashJumpFired = false;
        entry.physX = position.x;
        entry.physY = position.y;
        clearRopeEntryIntent(entry);
        entry.downJumpPending = false;
        entry.pendingDownJumpEdge = null;
        entry.downJumpSource = null;
        entry.groundPhysicsCarryMs = 0.0;
        entry.groundContact = foothold;
        entry.ropeJumpTarget = null;
        entry.topClampSinceMs = 0L;
        // The flight ended on real ground: the edge it was launched for is no longer in flight.
        entry.navFlightEdge = null;
        entry.hspeed = landingGroundHSpeed(bot.getMap(), foothold, incomingDeltaX, incomingDeltaY, entry.movementProfile);
        // NOTE: we deliberately do NOT counter-strafe-brake here. At the landing tick entry.moveDir
        // still holds stale AIRBORNE steering, not the ground continuation direction, so the old
        // "opposite held key zeroes hspeed" brake fired on noise: it killed the landing momentum and,
        // because setMovementVelocity only re-derives facing when velX != 0, left facingDir stuck at
        // the air-steer direction — the bot visibly faced backwards on landing even when continuing.
        // Keep the halved landing momentum (set above) so the bot rides it and faces its travel
        // direction; the next ground tick's applyGroundMotion brakes on the REAL planned direction
        // (and slipperyStopDir still prevents sliding off an icy ledge).
        entry.groundBrakeDir = 0;
        setMovementVelocity(entry, velocityFromDeltaX(tickDeltaFromGroundHSpeed(bot.getMap(), entry.hspeed, entry.movementProfile)), 0);
        syncCharacterState(entry);

        // Contact-damage extension: render fall damage for the just-completed drop. Self-gates on LOD
        // and on the fall-distance threshold; must run before fallPeakPhysY resets below.
        BotContactDamage.applyFallDamage(entry, bot, (float) fallDistance);
        entry.fallPeakPhysY = Double.POSITIVE_INFINITY;
    }

    static void attachToRope(BotMovementState entry, Character bot, Rope rope, int y) {
        entry.groundContact = null;
        entry.downJumpSource = null;
        entry.downJumpPending = false;
        entry.pendingDownJumpEdge = null;
        int ropeY = Math.clamp(y, firstClimbableY(rope), rope.bottomY());
        entry.climbVerticalDir = 0;
        // A flight ends the moment the bot grabs a rope: whatever edge it launched for is no
        // longer in flight (the climb owns the bot from here).
        entry.navFlightEdge = null;
        entry.ropeJumpTarget = null;
        // Re-grabbing a rope is a fresh climb: the top-clamp clock must restart, or a clock
        // left over from an earlier clamp on THIS session (clamp 2s -> release -> re-grab the
        // next rope down) is already past TOP_CLAMP_RELEASE_MS and the release fires on the
        // FIRST touch of the new rope's top - re-creating the climb/fall loop the window exists
        // to prevent on long ropes.
        entry.topClampSinceMs = 0L;
        setClimbPosition(entry, bot, rope, ropeY);
    }

   /*
     * Intent-driven climb integrator. Reads BotMovementState.climbVerticalDir for vertical
     * direction (-1=up, 0=idle, +1=down). Movement layer sets intent before calling.
     */
    static void advanceClimb(BotMovementState entry, Character bot) {
        Rope rope = entry.climbRope;
        if (rope == null) {
            beginFall(entry, bot, 0);
            return;
        }

        int climbDir = Integer.compare(entry.climbVerticalDir, 0);
        if (climbDir == 0) {
            holdClimb(entry, bot);
            return;
        }

        int nextY = bot.getPosition().y + climbDir * climbStepPerTick();
        if (resolveClimbBoundary(entry, bot, rope, nextY)) {
            return;
        }

        setClimbPosition(entry, bot, rope, nextY);
    }

    static void holdClimb(BotMovementState entry, Character bot) {
        Rope rope = entry.climbRope;
        if (rope == null) {
            beginFall(entry, bot, 0);
            return;
        }
        if (resolveClimbBoundary(entry, bot, rope, bot.getPosition().y)) {
            return;
        }

        setMovementVelocity(entry, 0, 0);
        syncCharacterState(entry);
    }

  /*
     * Intent-driven ground integrator. Reads BotMovementState.moveDir for horizontal
     * steer direction (-1/0/+1). Physics owns velocity integration via force/friction model.
     * Movement layer sets intent before calling; physics never returns velocity to movement.
     */
    static GroundMotion applyGroundMotion(BotMovementState entry, Character bot, Foothold foothold) {
        MapleMap map = bot.getMap();
        Point currentPos = bot.getPosition();
        int desiredDir = entry.moveDir;
        if (desiredDir == 0) {
            // Standing intent while still sliding on slippery ground: glide like a player,
            // counter-strafe brake only when the slide would carry the bot off the platform.
            desiredDir = slipperyStopDir(map, entry.movementProfile, currentPos, foothold,
                    new GroundTravelState(entry.physX, entry.hspeed, entry.groundPhysicsCarryMs));
        }
        // Counter-strafe: the held key opposes the slide. A real player visibly faces the
        // held direction while sliding the other way; record it so facing/stance follow the
        // INPUT instead of the velocity-derived slide direction.
        boolean braking = desiredDir != 0 && entry.hspeed * desiredDir < 0.0;
        GroundStepResult step = simulateLiveGroundMotion(entry, currentPos, foothold, desiredDir);

        // Snap-up to a *different* foothold means the bot walked off the edge and a separate
        // platform happens to be within MAX_SLOPE_UP above. That is not an uphill slope of the
        // current foothold - the bot should fall, not jump up to the unconnected platform.
        if (step.lostGround()) {
            // Validate the exact arc we will fly, not a one-pixel-per-tick probe in its direction.
            JumpLanding landing = simulateFallLanding(map, step.point(), step.stepX());
            if (BotNavigationManager.rerouteFailedGroundEdge(entry, foothold, landing)
                    || landing == null || !DeadPitGuard.isLivableSurface(map, landing.foothold(), entry.movementProfile,
                    BotMovementCapabilities.of(bot))) {
                idleOnGround(entry, bot);
                return new GroundMotion(0, false);
            }
            beginFall(entry, bot, step.point(), step.stepX());
            entry.fixedAirArc = true;
            return new GroundMotion(step.stepX(), true);
        }

        Point position = step.point();
        bot.setPosition(position);
        entry.endFlight();
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        entry.climbUpIntent = false;
        entry.velY = 0f;
        entry.airVelX = 0;
        entry.airSteerVelX = 0.0;
        entry.fixedAirArc = false;
        // Slippery ground keeps the fractional x (position stays the rounded broadcast
        // pixel). One 50ms input pulse from rest moves well under a pixel; truncating
        // physX to the int position every tick discarded that progress and made tight
        // launch windows unreachable from rest (pathlog-Leroy-2026-06-12T140609: parked
        // 2-3px short of a 2px jump window forever on fs=0.2). Normal ground keeps the
        // int snap - bit-exact with prior behavior.
        entry.physX = mapGroundSlipScale(map, entry.movementProfile) < 1.0
                ? step.state().physX()
                : position.x;
        entry.physY = position.y;
        entry.hspeed = step.state().hspeed();
        entry.groundPhysicsCarryMs = step.state().carryMs();
        entry.groundContact = step.foothold();
        entry.downJumpPending = false;
        // Ground facing follows the effective held key ONLY, and only on ticks with actual
        // displacement: a player cannot turn in place without moving (no stationary
        // moonwalk/flip-flop from a dithering controller), and with no key held the LAST
        // pressed direction persists - a slide never turns the character into the slide.
        // setMovementVelocity derives facing from velocity sign - override it here.
        int preMoveFacing = entry.facingDir;
        boolean movedThisTick = position.x != currentPos.x;
        setMovementVelocity(entry, step.velocityX(), 0);
        entry.groundBrakeDir = braking && movedThisTick ? desiredDir : 0;
        if (movedThisTick && desiredDir != 0) {
            entry.facingDir = desiredDir; // the held (or stop-policy emulated) key
        } else {
            entry.facingDir = preMoveFacing;
        }
        syncCharacterState(entry);
        return new GroundMotion(step.stepX(), false);
    }

    static GroundStepResult simulateLiveGroundMotion(BotMovementState entry, Point position, Foothold foothold, int dir) {
        // Slow and Dash affect the live stride without changing the navigation graph profile.
        BotMovementProfile profile = entry.movementProfile;
        if (entry.debuffMoveScale < 1.0) profile = profile.speedScaled(entry.debuffMoveScale);
        if (entry.dashSpeedBonus > 0) profile = profile.withDashSpeedBonus(entry.dashSpeedBonus);
        return simulateGroundMotion(entry.bot.getMap(), position, foothold, dir,
                new GroundTravelState(entry.physX, entry.hspeed, entry.groundPhysicsCarryMs), profile);
    }

    static GroundTravelState initialGroundTravelState(Point position) {
        return new GroundTravelState(position.x, 0.0, 0.0);
    }

    static GroundStepResult simulateGroundMotion(MapleMap map,
                                                 Point currentPos,
                                                 Foothold foothold,
                                                 int desiredDir,
                                                 GroundTravelState state,
                                                 BotMovementProfile profile) {
        if (map == null || currentPos == null || foothold == null || state == null) {
            return new GroundStepResult(currentPos, foothold, state, 0, 0, true);
        }

        GroundTravelState displaced = applyGroundDisplacement(map, foothold, desiredDir, state, profile);
        int newX = (int) Math.round(displaced.physX());
        int stepX = newX - currentPos.x;
        GroundStepPreview preview = previewGroundStep(map, currentPos, foothold, newX);
        if (preview == null) {
            return new GroundStepResult(currentPos, foothold, state, 0, 0, true);
        }

        if (preview.blocked()) {
            return new GroundStepResult(currentPos, foothold, initialGroundTravelState(currentPos), 0, 0, false);
        }

        if (preview.lostGround()) {
            return new GroundStepResult(new Point(newX, preview.baseY()), foothold, displaced,
                    stepX, velocityFromDeltaX(displaced.physX() - currentPos.x), true);
        }

        return new GroundStepResult(preview.point(), preview.foothold() != null ? preview.foothold() : foothold, displaced,
                stepX, velocityFromDeltaX(displaced.physX() - currentPos.x), false);
    }

    static WalkOffLanding simulateWalkOffLanding(MapleMap map,
                                                 Point from,
                                                 int desiredDir,
                                                 BotMovementProfile profile) {
        return simulateWalkOffLanding(map, from, desiredDir, initialGroundTravelState(from), profile);
    }

    static WalkOffLanding simulateWalkOffLanding(MapleMap map,
                                                 Point from,
                                                 int desiredDir,
                                                 GroundTravelState initialState,
                                                 BotMovementProfile profile) {
        if (map == null || from == null || desiredDir == 0 || initialState == null) {
            return null;
        }

        Foothold foothold = findGroundFoothold(map, from);
        if (foothold == null) {
            return null;
        }

        Point cursor = from;
        Foothold currentFoothold = foothold;
        GroundTravelState state = initialState;
        WalkRegionLookup lookup = resolveWalkRegionLookup(map);
        Map<Integer, Integer> regions = lookup == null ? Map.of() : lookup.regionIdByFootholdId();
        Integer fromRegion = regions.get(foothold.getId());
        boolean slippery = mapGroundSlipScale(map, profile) < 1.0;
        int elapsedMs = 0;
        for (int i = 0; i < 256; i++) {
            GroundStepResult step = simulateGroundMotion(map, cursor, currentFoothold, desiredDir, state, profile);
            if (step.lostGround()) {
                if (step.stepX() == 0) {
                    return null;
                }
                JumpLanding landing = simulateFallLanding(map, step.point(), step.stepX());
                if (landing == null) {
                    return null;
                }
                return new WalkOffLanding(new Point(step.point()), step.stepX(), landing,
                        elapsedMs + estimateFallLandingTimeMs(map, step.point(), step.stepX()));
            }

            cursor = step.point();
            currentFoothold = step.foothold();
            if (currentFoothold == null || fromRegion != null && !fromRegion.equals(regions.get(currentFoothold.getId()))) {
                return null; // navigation retires the edge as soon as grounded movement leaves its region
            }
            state = slippery ? step.state() : new GroundTravelState(cursor.x, step.state().hspeed(), step.state().carryMs());
            elapsedMs += cfg.TICK_MS;
        }
        return null;
    }

    static PostLandingJump simulatePostLandingGroundTicks(MapleMap map,
                                                          JumpLanding landing,
                                                          int desiredDir,
                                                          BotMovementProfile profile,
                                                          int ticks) {
        if (landing == null) {
            return null;
        }
        if (map == null || landing.point() == null || landing.foothold() == null || ticks <= 0) {
            return new PostLandingJump(landing,
                    landing.point() == null ? null : new Point(landing.point()),
                    landing.foothold(), false);
        }

        double landingHSpeed = landingGroundHSpeed(map, landing.foothold(),
                landing.incomingDeltaX(), landing.incomingDeltaY(), profile);
        GroundTravelState state = new GroundTravelState(landing.point().x, landingHSpeed, 0.0);
        Point cursor = new Point(landing.point());
        Foothold currentFoothold = landing.foothold();
        if (mapGroundSlipScale(map, profile) < 1.0) {
            // Slippery landing: stop-policy parity with the live tick (slipperyStopDir) —
            // glide when the glide-out stays on ground, counter-strafe brake when it would
            // slide off. Validity is "can the bot land here and come to a stop"; the policy
            // is deterministic, so the graph gains no extra state.
            for (int i = 0; i < POST_LANDING_BRAKE_TICK_CAP; i++) {
                int dir = slipperyStopDir(map, profile, cursor, currentFoothold, state);
                if (dir == 0) {
                    // Stopped/sub-residual, or the glide-out was projected to stay on
                    // ground — either way this landing is stable.
                    return new PostLandingJump(landing, cursor, currentFoothold, false);
                }
                GroundStepResult step = simulateGroundMotion(map, cursor, currentFoothold, dir, state, profile);
                if (step.lostGround()) {
                    return new PostLandingJump(landing, step.point(), step.foothold(), true);
                }
                cursor = step.point();
                currentFoothold = step.foothold();
                state = step.state();
            }
            return new PostLandingJump(landing, cursor, currentFoothold, true); // never stopped
        }
        for (int i = 0; i < ticks; i++) {
            GroundStepResult step = simulateGroundMotion(map, cursor, currentFoothold, desiredDir, state, profile);
            if (step.lostGround()) {
                return new PostLandingJump(landing, step.point(), step.foothold(), true);
            }
            cursor = step.point();
            currentFoothold = step.foothold();
            state = step.state();
        }
        return new PostLandingJump(landing, cursor, currentFoothold, false);
    }

    private static Point roundedAirPosition(BotMovementState entry) {
        return new Point((int) Math.round(entry.physX), (int) Math.round(entry.physY));
    }

    /*
     * Intent-driven swim integrator. Mirrors wasm Physics::move_swimming, but
     * the only inputs are discrete intents on BotMovementState:
     *   swimMoveDir       — -1/0/+1 horizontal steer
     *   swimVerticalHold  — -1 (UP slow sink) / 0 (free sink) / +1 (DOWN fast sink)
     *   swimJumpRequested — one-shot upward burst (consumed here)
     *
     * Movement layer never writes velY/hspeed directly — the engine owns physics.
     * On contact with a foothold floor the bot transitions out of swim mode
     * (entry.inAir = false) so the next tick routes through tickGrounded and the
     * bot walks normally on the platform. This matches the real client behavior
     * where SWIMMING physics applies only while airborne underwater.
     */
    static void applySwimMotion(BotMovementState entry) {
        Character bot = entry.bot;
        MapleMap map = bot.getMap();
        Point pos = bot.getPosition();
        double t = tickS();
        double vx = entry.hspeed;
        double vy = entry.velY;

        // First tick after entering swim mode: rebase the integrator on the bot's
        // authoritative position and discard any committed-airborne state from
        // the launch (airVelX, fixedAirArc) — swim physics owns motion now.
        if (!entry.swimming) {
            entry.portalFalling = false;
            entry.physX = pos.x;
            entry.physY = pos.y;
            entry.airVelX = 0;
            entry.airSteerVelX = 0.0;
            entry.fixedAirArc = false;
            entry.downJumpPending = false;
            entry.pendingDownJumpEdge = null;
            // launchAirborne uses px/tick. Without conversion, water gravity reverses
            // a knockback before the bot has even left its foothold.
            vy /= t;
        } else if (Math.abs(entry.physX - pos.x) > 2 || Math.abs(entry.physY - pos.y) > 2) {
            // External teleport (mob-touch knockback, !warp, position correction)
            // moved the authoritative position out from under the integrator.
            // Without rebase, the next sweep starts from a stale physX/physY and
            // can advance through a foothold without registering the floor —
            // bot tunnels straight through the platform. Resync to the truth.
            entry.physX = pos.x;
            entry.physY = pos.y;
            entry.downJumpSource = null;
        }

        // --- Vertical control ---
        if (entry.swimJumpRequested) {
            // Swim-jump impulse scales with character SPEED stat, not jump stat.
            // Per JustJump@CVecCtrl @ 0x9b1d3d swim branch:
            //   swim_jump = stat[+0x6c] × physcfg[+0x48] × speedScale × 5.0
            // stat[+0x6c] is the speed-related field (cf. walk path stat[+0x84]
            // for jump). At base 100 stat both are 1.0; jumpMultiplier would be
            // wrong here for any speed-buffed/jump-buffed character.
            float burst = cfg.SWIM_JUMP_BURST_PXS;
            if (entry.movementProfile != null) {
                burst *= (float) entry.movementProfile.speedMultiplier();
            }
            vy = -burst;
            entry.swimJumpRequested = false;
        }

        // Velocity law (accel / drag / gravity / UP-DOWN thrust / caps) is the SHARED
        // core — the same water model the pets swim with.
        MapleMovement.SwimStep swim = MapleMovement.swimStep(vx, vy, entry.swimMoveDir, entry.swimVerticalHold, t);
        vx = swim.vx();
        vy = swim.vy();

        double nextX = entry.physX + vx * t;
        double nextY = entry.physY + vy * t;

        // Water floor, the v83 client's own map boundary: a swimming character is clamped at the
        // VR bottom instead of sinking through it, which is why real players never leave the map
        // even where the water column has no foothold beneath it (the seabed is layered — a
        // mid-map column's deepest platform often sits hundreds of px above the VR bottom). Our
        // swim integrator has no such clamp, so a bot that ends up under a platform (e.g. the
        // swim-map down-jump that drops "into open water") sinks at its terminal rate until
        // GCMovementDriver's fall-off-map recovery catches it — far below the visible map, still
        // broadcasting the SWIM stance the whole way down.
        //
        // Mirrors the client: clamp the descent at the VR bottom and hold there (vy zeroed), so the
        // bot treads water at the boundary like a player does. Only the downward component is
        // clamped — jump bursts still arc up freely. mapFloorY's 600px slack is deliberately NOT
        // reused here: it is sized for the fall *simulations*, which must keep going past the
        // boundary to find the map's real floor.
        double waterFloorY = swimFloorY(map);
        if (nextY > waterFloorY) {
            nextY = waterFloorY;
            if (vy > 0.0) {
                vy = 0.0;
            }
        }

        // Use the same sweep-based collision resolution as airborne physics:
        // resolveAirCollision handles wall segments and scans every pixel along
        // the horizontal span for floor crossings, preventing tunnelling through
        // slopes and thin platforms.
        boolean landed = false;
        Foothold landingFoothold = null;
        double landingDeltaX = 0.0;
        double landingDeltaY = 0.0;
        Point prevPt = new Point((int) Math.round(entry.physX), (int) Math.round(entry.physY));
        {
            Point nextPt = new Point((int) Math.round(nextX), (int) Math.round(nextY));
            AirCollision collision = resolveAirCollision(map, prevPt, nextPt, entry.downJumpSource);
            if (collision.type() == AirCollisionType.LAND) {
                nextX = collision.point().x;
                nextY = collision.point().y;
                vy = 0.0;
                landed = true;
                landingFoothold = collision.foothold();
                landingDeltaX = nextX - prevPt.x;
                landingDeltaY = nextY - prevPt.y;
            } else if (collision.type() == AirCollisionType.WALL) {
                nextX = collision.point().x;
                // The floor sweep on this side ends at wall impact, not at the full tick's depth.
                if (nextPt.y > collision.point().y) nextY = collision.point().y;
                vx = 0.0;
            }
        }

        // Facing follows horizontal intent (or current vx if coasting).
        if (entry.swimMoveDir > 0) entry.facingDir = 1;
        else if (entry.swimMoveDir < 0) entry.facingDir = -1;

        if (landed) {
            // Hand off to grounded physics. Must go through landOnGround so
            // landingGroundHSpeed converts swim-scale vx (px/s, up to
            // SWIM_MAX_SPEED_PXS=250) into ground hspeed units. Skipping the
            // conversion caused a 500+ px jerk forward on the first grounded
            // tick because raw vx was treated as ground hspeed and then
            // multiplied by stepsPerTick (50/8 = 6.25).
            entry.swimming = false;
            landOnGround(entry, bot,
                    new Point((int) Math.round(nextX), (int) Math.round(nextY)),
                    landingFoothold, landingDeltaX, landingDeltaY);
            return;
        }

        entry.hspeed = vx;
        entry.velY = (float) vy;
        entry.physX = nextX;
        entry.physY = nextY;
        entry.crouching = false;
        entry.movementVelX = (int) Math.round(vx);
        entry.movementVelY = (int) Math.round(vy);
        entry.swimming = true;
        entry.inAir = true;

        bot.setPosition(new Point((int) Math.round(nextX), (int) Math.round(nextY)));
    }

    private static double clampMagnitude(double value, double maxAbs) {
        if (value > maxAbs) {
            return maxAbs;
        }
        if (value < -maxAbs) {
            return -maxAbs;
        }
        return value;
    }

    /*
     * Apply air steering from discrete input direction. Disasm-true model (CVecCtrl::CalcFloat
     * @ 0x9b2c3c, see Config.AIR_CONTROL_ACCEL_PXSS): accel 200 x fs px/s^2 toward the
     * input, applied ONLY while the velocity component in the input direction is below the
     * input band (walkSpeed/14 x fs = 8.93 x fs px/s); hard clamp to the band edge on
     * overshoot; no-op (no accel, no clamp) when already moving faster in the input direction.
     * A counter-strafe decelerates straight through zero and pins at the band edge in the new
     * direction — mid-air input can never rebuild walk speed.
     */
    private static void applyAirSteering(BotMovementState entry, MapleMap map, BotMovementProfile profile) {
        int steerDir = entry.moveDir;
        if (steerDir == 0) return;
        double total = entry.airVelX + entry.airSteerVelX;
        entry.airSteerVelX = steeredAirStep(map, profile, total, steerDir) - entry.airVelX;
        // Client jump stance follows the held steering direction, not the preserved horizontal
        // launch momentum. Updating facing here makes airborne debug output line up with what the
        // client is visually trying to do, even before the net X velocity changes sign.
        entry.facingDir = steerDir > 0 ? 1 : -1;
    }

    static double steeredAirStep(MapleMap map, BotMovementProfile profile, double stepX, int dir) {
        double fs = mapGroundSlipScale(map, profile);
        double band = walkSpeedPerTick(profile) * fs / cfg.AIR_INPUT_BAND_DIVISOR;
        double along = stepX * dir;
        if (along >= band) return stepX;
        double t = tickS();
        return dir * Math.min(band, along + cfg.AIR_CONTROL_ACCEL_PXSS * fs * t * t);
    }

    /*
     * No-input airborne drag (CalcFloat @ 0x9b2c3c): vx decays toward 0 at 1 x fs px/s^2,
     * switching to 100 x fs px/s^2 while falling AT terminal velocity; clamped at zero-cross.
     * NOT applied to committed nav arcs (fixedAirArc): those model the launch direction key
     * held for the whole flight — held input suppresses drag and is a no-op above the input
     * band, keeping vx constant exactly like the graph's constant-stepX arc simulation.
     */
    private static void applyAirDrag(BotMovementState entry, MapleMap map) {
        double total = entry.airVelX + entry.airSteerVelX;
        if (total == 0.0) return;
        double t = tickS();
        double fs = mapGroundSlipScale(map, entry.movementProfile);
        boolean terminalFall = entry.velY >= maxFallPerTick();
        double drag = (terminalFall ? cfg.AIR_DRAG_TERMINAL_PXSS : cfg.AIR_DRAG_PXSS) * fs * t * t;
        double next = total > 0.0 ? Math.max(0.0, total - drag) : Math.min(0.0, total + drag);
        entry.airSteerVelX = next - entry.airVelX;
    }

    private static Point advanceAirbornePosition(BotMovementState entry, Character bot) {
        entry.physX += entry.airVelX + entry.airSteerVelX;
        float gravity = gravityPerTick();
        entry.physY += entry.velY + 0.5f * gravity;
        entry.velY = Math.min(entry.velY + gravity, maxFallPerTick());
        if (entry.physY < entry.fallPeakPhysY) {
            entry.fallPeakPhysY = entry.physY;
        }

        return roundedAirPosition(entry);
    }

    private static void applyAirbornePosition(BotMovementState entry, Character bot, Point position) {
        bot.setPosition(position);
        entry.inAir = true;
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        // Preserve facing set by air steering (moveDir intent) - setMovementVelocity would
        // overwrite it based on momentum velocity, which is wrong for airborne steering.
        int facingDir = entry.facingDir;
        setMovementVelocity(entry, velocityFromDeltaX(entry.airVelX + entry.airSteerVelX), velocityFromAirStep(entry.velY));
        entry.facingDir = facingDir;
        syncCharacterState(entry);
    }

    /*
     * Committed jumps use the input validated at takeoff. Free flight follows
     * moveDir and applies drag when no direction is held.
     *
     * One physics step: apply air steering/drag from intent, advance position, resolve collision, apply result.
     * All collision outcome methods are private — movement must not call them directly.
     */
    static AirborneStepResult stepAirborne(BotMovementState entry, Character bot) {
        if (entry.airBrakeProfile != null) {
            entry.moveDir = -Integer.signum(entry.airVelX);
            applyAirSteering(entry, bot.getMap(), entry.airBrakeProfile);
        } else if (!entry.fixedAirArc) {
            if (entry.moveDir != 0) applyAirSteering(entry, bot.getMap(), entry.movementProfile);
            else applyAirDrag(entry, bot.getMap());
        }

        // Flash Jump (adapted from GreenCatMS, NutNNut): one-time mid-air impulse. Scale 1 fires at the
        // apex (velY crosses to >= 0) with the full (±550, -350 px/s) dash; a reduced flashJumpScale
        // (ours — level tier x platform fit) fires part-way up the ascent with a proportionally smaller
        // impulse, producing a visibly shorter dash that stays on a small platform. Pins the arc so
        // steering/drag leave it alone (applyAirSteering is a no-op above the input band; fixedAirArc
        // skips drag). Direction comes from the launch airVelX (or facing if it was a straight-up jump).
        // flashJumpFired tells tickAirborne to broadcast the type-6 "fj" frame.
        if (entry.pendingFlashJump && entry.velY >= flashJumpTriggerVelY(entry)) {
            int dir = entry.airVelX != 0 ? Integer.signum(entry.airVelX) : (entry.facingDir >= 0 ? 1 : -1);
            entry.airVelX = Math.round(dir * flashJumpHPerTick() * entry.flashJumpScale);
            entry.airSteerVelX = 0.0;
            entry.velY = flashJumpVPerTick() * entry.flashJumpScale;
            entry.fixedAirArc = true;
            entry.pendingFlashJump = false;
            entry.flashJumpFired = true;
        }

        Point previousPos = roundedAirPosition(entry);
        Point nextPos = advanceAirbornePosition(entry, bot);
        MapleMap map = bot.getMap();
        var index = collisionIndex(map);
        boolean hasTerrain = map != null && map.getFootholds() != null;
        Point bounds = hasTerrain ? mapXBounds(map, index) : null;
        Point start = clampStepX(previousPos, bounds);
        Point end = clampStepX(nextPos, bounds);
        AirCollision collision = hasTerrain
                ? resolveAirCollision(map, index, start, end, end != nextPos, entry.downJumpSource) : AirCollision.none();
        boolean lands = collision.type() == AirCollisionType.LAND;
        if (entry.climbUpIntent && MovementClock.nowMs() >= entry.attackMovementLockUntilMs
                && grabRopeDuringFlight(entry, bot, map, index, bounds, start, end, ropeGrabLimit(collision, lands, start, end))) {
            return AirborneStepResult.GRABBED_ROPE;
        }
        if (collision.type() == AirCollisionType.WALL) {
            collideWithAirWall(entry, bot, collision.point());
            return AirborneStepResult.WALL;
        }
        if (collision.type() == AirCollisionType.CEILING) {
            collideWithAirCeiling(entry, bot, collision.point());
            return AirborneStepResult.CEILING;
        }
        if (lands) {
            landOnGround(entry, bot, collision.point(), collision.foothold(),
                    nextPos.x - previousPos.x, nextPos.y - previousPos.y);
            return AirborneStepResult.LANDED;
        }
        applyAirbornePosition(entry, bot, nextPos);
        return AirborneStepResult.CONTINUE;
    }

    private static boolean grabRopeDuringFlight(BotMovementState entry, Character bot, MapleMap map,
                                                FootholdCollisionIndex index, Point bounds, Point start, Point end,
                                                double limit) {
        Rope target = entry.ropeJumpTarget;
        if (target != null) {
            double hit = ropeGrabProgress(index, bounds, start, end, target, limit);
            if (hit >= limit) return false;
            attachToRope(entry, bot, target, ropeGrabY(start, end, hit));
            return true;
        }
        Rope contacted = null;
        for (Rope rope : map.getRopes()) {
            double hit = ropeGrabProgress(index, bounds, start, end, rope, limit);
            if (hit < limit) {
                limit = hit;
                contacted = rope;
            }
        }
        if (contacted == null) return false;
        attachToRope(entry, bot, contacted, ropeGrabY(start, end, limit));
        return true;
    }

    private static void collideWithAirWall(BotMovementState entry, Character bot, Point collisionPoint) {
        entry.airVelX = 0;
        entry.airSteerVelX = 0.0;
        entry.physX = collisionPoint.x;
        entry.physY = collisionPoint.y;
        bot.setPosition(collisionPoint);
        entry.inAir = true;
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        setMovementVelocity(entry, 0, velocityFromAirStep(entry.velY));
        syncCharacterState(entry);
    }

    private static void collideWithAirCeiling(BotMovementState entry, Character bot, Point collisionPoint) {
        entry.velY = 0f;
        entry.physX = collisionPoint.x;
        entry.physY = collisionPoint.y;
        bot.setPosition(collisionPoint);
        entry.inAir = true;
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        setMovementVelocity(entry, velocityFromDeltaX(entry.airVelX), 0);
        syncCharacterState(entry);
    }

    static MovementSnapshot movementSnapshot(BotMovementState entry) {
        int stance = resolveStance(entry);
        if (entry.bot != null && entry.bot.getStance() != stance) {
            entry.bot.setStance(stance);
        }
        // Broadcast-only alert substitution. The server-side Character.stance above keeps the
        // logical stance (STAND/WALK/etc.); only the wire byte gets ALERT when the alert timer
        // is active. Mirrors maplestory-wasm CharLook.cpp substituting Stance::ALERT for STAND1/2
        // while TimedBool alerted is set_for(5000).
        return new MovementSnapshot(entry.movementVelX, entry.movementVelY, broadcastStance(entry, stance));
    }

    private static int broadcastStance(BotMovementState entry, int baseStance) {
        if (MovementClock.nowMs() >= entry.alertedUntilMs) {
            return baseStance;
        }
        if (baseStance == CharacterStance.STAND_RIGHT_STANCE) {
            return CharacterStance.ALERT_RIGHT_STANCE;
        }
        if (baseStance == CharacterStance.STAND_LEFT_STANCE) {
            return CharacterStance.ALERT_LEFT_STANCE;
        }
        return baseStance;
    }

    /*
     * The single "the body is off the ground" predicate for the POSE and for the wire foothold.
     *
     * During a portal hold, idleOnGround clears inAir while syncing the stance. The pending
     * drop keeps the bot airborne for that frame too.
     *
     * Keeping ONE predicate is what stops a JUMP stance byte from being paired with a real foothold
     * id in the same frame (the client snaps a sprite onto a foothold id it is given).
     */
    static boolean isAirbornePose(BotMovementState entry) {
        return entry.inAir || entry.portalDropAtMs > 0L;
    }

    static int resolveStance(BotMovementState entry) {
        Character bot = entry.bot;
        if (bot != null && bot.getHp() <= 0) {
            return resolveDeadStance(entry);
        }
        if (entry.climbing) {
            return entry.climbRope != null && entry.climbRope.isLadder()
                    ? CharacterStance.LADDER_STANCE
                    : CharacterStance.ROPE_STANCE;
        }
        if (entry.swimming) {
            return entry.facingDir >= 0 ? CharacterStance.SWIM_RIGHT_STANCE : CharacterStance.SWIM_LEFT_STANCE;
        }
        if (entry.crouching) {
            return entry.facingDir >= 0 ? CharacterStance.PRONE_RIGHT_STANCE : CharacterStance.PRONE_LEFT_STANCE;
        }
        // A bot suspended at its map-entry float point must already hold JUMP in Character.stance.
        // The pre-fix rule keyed on inAir alone, and the pose was only repaired inside
        // movementSnapshot() - i.e. inside a BROADCAST, which the driver skips entirely while the map
        // is unobserved. The character therefore stayed STAND (or the pose it warped in with) for the
        // whole 1.5-2.1s hold, and a player entering reads getStance() verbatim from
        // Character.sendSpawnData: the reported bot hovering in a standing pose - measured on a real
        // map, unaffected by the broadcast dedup cache (which only hides the frame from observers who
        // were already there).
        if (isAirbornePose(entry)) {
            return entry.facingDir >= 0 ? CharacterStance.JUMP_RIGHT_STANCE : CharacterStance.JUMP_LEFT_STANCE;
        }
        if (entry.moveDir > 0) {
            return CharacterStance.WALK_RIGHT_STANCE;
        }
        if (entry.moveDir < 0) {
            return CharacterStance.WALK_LEFT_STANCE;
        }
        if (entry.groundBrakeDir != 0) {
            // Counter-strafe brake without walk intent (slipperyStopDir): render the held
            // opposite key as a walk stance so observers see the counter-strafe.
            return entry.groundBrakeDir > 0 ? CharacterStance.WALK_RIGHT_STANCE : CharacterStance.WALK_LEFT_STANCE;
        }
        return resolveIdleGroundStance(entry);
    }

    static int resolveIdleGroundStance(BotMovementState entry) {
        return entry.facingDir >= 0 ? CharacterStance.STAND_RIGHT_STANCE : CharacterStance.STAND_LEFT_STANCE;
    }

    static int resolveDeadStance(BotMovementState entry) {
        return entry.facingDir >= 0 ? CharacterStance.DEAD_RIGHT_STANCE : CharacterStance.DEAD_LEFT_STANCE;
    }

    static boolean isStandingStance(int stance) {
        return CharacterStance.isStanding(stance);
    }

    static void syncCharacterState(BotMovementState entry) {
        Character bot = entry.bot;
        if (bot == null) {
            return;
        }
        bot.setStance(resolveStance(entry));
    }

    static float calculateMaxJumpHeight() {
        return calculateMaxJumpHeight(BotMovementProfile.base());
    }

    static float calculateMaxJumpHeight(BotMovementProfile profile) {
        float jumpForce = jumpForcePerTick(profile);
        return jumpForce * jumpForce / (2 * gravityPerTick());
    }

    static int maxJumpHorizontalTravel(MapleMap map) {
        return maxJumpHorizontalTravel(map, BotMovementProfile.base());
    }

    static int maxJumpHorizontalTravel(MapleMap map, BotMovementProfile profile) {
        return maxHorizontalTravel(map, profile, jumpForcePerTick(profile));
    }

    static int maxRopeJumpHorizontalTravel(MapleMap map) {
        return maxRopeJumpHorizontalTravel(map, BotMovementProfile.base());
    }

    static int maxRopeJumpHorizontalTravel(MapleMap map, BotMovementProfile profile) {
        return maxHorizontalTravel(map, profile, ropeJumpForcePerTick(profile));
    }

    static int maxRopeGrabSimulationHorizontalTravel(MapleMap map, BotMovementProfile profile) {
        int maxTicks = Math.max(1, 1500 / cfg.TICK_MS);
        return walkStep(map, profile) * maxTicks;
    }

    static Point simulateRopeJumpGrab(MapleMap map, Point from, int stepX, Rope targetRope) {
        return simulateRopeJumpGrab(map, from, stepX, targetRope, BotMovementProfile.base());
    }

    static Point simulateRopeJumpGrab(MapleMap map, Point from, int stepX, Rope targetRope, BotMovementProfile profile) {
        return simulateRopeGrab(map, from, -ropeJumpForcePerTick(profile), stepX, targetRope, 0L);
    }

    static Point simulateGroundJumpRopeGrab(MapleMap map, Point from, int stepX, Rope targetRope) {
        return simulateGroundJumpRopeGrab(map, from, stepX, targetRope, BotMovementProfile.base());
    }

    static Point simulateGroundJumpRopeGrab(MapleMap map, Point from, int stepX, Rope targetRope, BotMovementProfile profile) {
        return simulateRopeGrab(map, from, -jumpForcePerTick(profile), stepX, targetRope, 0L);
    }

    // WZ heads sit 1–5 px below their platform, up to 16 px on slopes within the grab column
    // (120000000, x=1545). A longer fall cannot be executed as a one-tick top attachment.
    static boolean tooFarAboveRope(Point feet, Rope rope) {
        return rope.topY() - feet.y > cfg.MAX_SNAP_DROP;
    }

    static Point simulateTopRopeEntryGrab(MapleMap map, Point from, Rope targetRope) {
        if (tooFarAboveRope(from, targetRope)) return null;
        return simulateRopeGrab(map, from, -downJumpForcePerTick(), 0, targetRope, TOP_ROPE_GRAB_GRACE_MS);
    }

    static boolean canReachRopeFromGround(MapleMap map, Point from, Rope rope) {
        return canReachRopeFromGround(map, from, rope, BotMovementProfile.base());
    }

    static boolean canReachRopeFromGround(MapleMap map, Point from, Rope rope, BotMovementProfile profile) {
        int dx = Math.abs(rope.x() - from.x);
        if (dx <= cfg.ROPE_GRAB_X && from.y >= firstClimbableY(rope) && from.y <= rope.bottomY()) {
            return true;
        }
        if (rope.topY() >= from.y) {
            return false;
        }

        int jumpReach = (int) Math.ceil(calculateMaxJumpHeight(profile));
        // The bot can grab the rope anywhere down to its climbable bottom; if that hangs below the
        // launch ledge it keeps drifting sideways through the descent, so the horizontal reach must
        // count that extra airtime (otherwise mid-rope grabs from an adjacent ledge are missed).
        int dropToRopeBottom = Math.max(0, rope.bottomY() - from.y);
        return rope.bottomY() >= from.y - jumpReach
                && dx <= maxHorizontalTravelWithDrop(map, profile, jumpForcePerTick(profile), dropToRopeBottom);
    }

    static boolean mapAllowsDownJump(MapleMap map) {
        return map != null && !FieldLimit.CANNOTJUMPDOWN.check(map.getFieldLimit());
    }

    static boolean canStartDownJump(MapleMap map, Point feet, Foothold contact, boolean extended) {
        int limit = downJumpLimit(map, feet, contact);
        return limit == DOWN_JUMP_LIMIT_PX || extended && limit == EXTENDED_DOWN_JUMP_LIMIT_PX;
    }

    /** v95 CUserLocal::FallDown: the two-sided query around Y+300 gates input, not the landing. */
    private static int downJumpLimit(MapleMap map, Point feet, Foothold contact) {
        if (!mapAllowsDownJump(map) || contact == null || contact.isForbidFallDown()
                || contact.getX1() >= contact.getX2() || feet.x < contact.getX1() || feet.x > contact.getX2()) {
            return 0;
        }
        // Ground walking rounds slopes to the nearest pixel. Evaluate the client rule from
        // the integer FH height so the live bot and the baked window agree at the cutoffs.
        int sourceY = downJumpFootholdY(contact, feet.x);
        if (Math.abs((long) sourceY - feet.y) > GROUND_LINE_SLACK_PX) return 0;

        FootholdCollisionIndex index = collisionIndex(map);
        if (index.byId().get(contact.getId()) != contact) return 0;

        long pivot = (long) sourceY + DOWN_JUMP_PROBE_PX;
        long closestBelowPivot = (long) sourceY + EXTENDED_DOWN_JUMP_LIMIT_PX;
        int closestAbovePivot = Integer.MIN_VALUE;
        Foothold above = null;
        for (IndexedGround ground : index.groundBucketAt(feet.x)) {
            if (!ground.coversX(feet.x)) continue;
            Foothold foothold = ground.foothold();
            int y = downJumpFootholdY(foothold, feet.x);
            if (y <= pivot && y > closestAbovePivot) {
                above = foothold;
                closestAbovePivot = y;
            }
            if (y >= pivot && y < closestBelowPivot) closestBelowPivot = y;
        }
        if (above != null && above.getId() != contact.getId()) {
            return (long) closestAbovePivot - sourceY < MIN_DOWN_JUMP_GAP_PX ? 0 : DOWN_JUMP_LIMIT_PX;
        }
        long drop = closestBelowPivot - sourceY;
        if (drop < DOWN_JUMP_LIMIT_PX) return DOWN_JUMP_LIMIT_PX;
        return drop < EXTENDED_DOWN_JUMP_LIMIT_PX ? EXTENDED_DOWN_JUMP_LIMIT_PX : 0;
    }

    static int downJumpFootholdY(Foothold foothold, int x) {
        return foothold.getY1() + (int) (((long) x - foothold.getX1())
                * ((long) foothold.getY2() - foothold.getY1()) / ((long) foothold.getX2() - foothold.getX1()));
    }

    static Point deepestGroundBelow(MapleMap map, Point origin, int maxY) {
        int deepest = origin.y;
        for (IndexedGround ground : collisionIndex(map).groundBucketAt(origin.x)) {
            if (ground.coversX(origin.x)) {
                int y = ground.yAt(origin.x);
                if (y > deepest && y <= maxY) deepest = y;
            }
        }
        return deepest == origin.y ? null : new Point(origin.x, deepest);
    }

    /* A solid floor remains a collision in the separate top-of-rope reach simulation. */
    private static boolean forbidFallDownLanding(AirCollision collision) {
        return collision.foothold() != null && collision.foothold().isForbidFallDown();
    }

    static JumpLanding simulateJumpLanding(MapleMap map, Point from, int stepX) {
        return simulateJumpLanding(map, from, stepX, BotMovementProfile.base());
    }

    static JumpLanding simulateJumpLanding(MapleMap map, Point from, int stepX, BotMovementProfile profile) {
        return simulateJumpLanding(map, from, stepX, profile, false);
    }

    static JumpLanding simulateJumpLanding(MapleMap map, Point from, int stepX, BotMovementProfile profile,
                                           boolean brakeInAir) {
        return simulateLanding(map, from, -jumpForcePerTick(profile), stepX, null, brakeInAir ? profile : null);
    }

    static PostLandingJump simulateJumpLandingWithPostLandingTicks(MapleMap map,
                                                                   Point from,
                                                                   int stepX,
                                                                   BotMovementProfile profile,
                                                                   int postLandingTicks) {
        JumpLanding landing = simulateJumpLanding(map, from, stepX, profile);
        if (landing == null) {
            return null;
        }
        return simulatePostLandingGroundTicks(map, landing, Integer.compare(stepX, 0), profile, postLandingTicks);
    }

    static JumpLanding simulateDownJumpLanding(MapleMap map, Point from) {
        return simulateDownJumpLanding(map, from, findGroundFoothold(map, from), false);
    }

    static JumpLanding simulateDownJumpLanding(MapleMap map, Point from, Foothold contact, boolean extended) {
        if (!canStartDownJump(map, from, contact, extended)) {
            return null;
        }
        return simulateDownJumpFlight(map, from, contact);
    }

    record DownJumpLanding(JumpLanding landing, boolean requiresExtendedRange) {}

    static DownJumpLanding planDownJump(MapleMap map, Point from, Foothold contact) {
        int limit = downJumpLimit(map, from, contact);
        if (limit == 0) return null;
        JumpLanding landing = simulateDownJumpFlight(map, from, contact);
        return landing == null ? null : new DownJumpLanding(landing, limit == EXTENDED_DOWN_JUMP_LIMIT_PX);
    }

    private static JumpLanding simulateDownJumpFlight(MapleMap map, Point from, Foothold contact) {
        // CVecCtrl::CollisionDetectFloat skips the takeoff FH. Every other floor can catch us.
        int launchY = downJumpFootholdY(contact, from.x);
        Point launch = launchY == from.y ? from : new Point(from.x, launchY);
        JumpLanding landing = simulateLanding(map, launch, -downJumpForcePerTick(), 0, contact);
        return landing != null && landing.point().x == launch.x && landing.point().y > launchY ? landing : null;
    }

    static JumpLanding simulateFallLanding(MapleMap map, Point from, int stepX) {
        return simulateLanding(map, from, 0f, stepX, null);
    }

    /*
     * The Hermit/Night Lord Flash Jump arc: a normal directional launch, then the one-time
     * mid-air dash impulse injected at the live trigger point (stepAirborne's own rule - scale 1
     * fires at the apex, a reduced scale part-way up the ascent), with the arc pinned exactly
     * like the executor pins it (fixedAirArc: no drag, steering no-op). Reuses the same collision
     * resolution as every other flight sim, so a "yes" here is an arc the executor really flies.
     * dir is the launch direction; scale is the FlashJumpTiers cap (0 = the class has no dash).
     */
    static JumpLanding simulateFlashJumpLanding(MapleMap map, Point from, int dir,
                                                BotMovementProfile profile, float scale) {
        if (map == null || from == null || dir == 0 || scale <= 0f) {
            return null;
        }
        float impulseScale = Math.min(scale, 1f);
        float jumpForce = jumpForcePerTick(profile);
        float triggerVelY = -(1f - impulseScale) * jumpForce;
        int walkStep = Math.max(1, BotPhysicsEngine.walkStep(map, profile));

        boolean dashFired = false;
        int stepX = dir * walkStep;
        float velocityY = -jumpForce;
        double physX = from.x;
        double physY = from.y;
        int previousIntY = from.y;
        final float gravity = gravityPerTick();
        final float maxFall = maxFallPerTick();
        final int floorY = mapFloorY(map);

        for (int tick = 0; tick < FALL_SIM_TICK_CAP; tick++) {
            if (!dashFired && velocityY >= triggerVelY) {
                stepX = Math.round(dir * flashJumpHPerTick() * impulseScale);
                velocityY = flashJumpVPerTick() * impulseScale;
                dashFired = true;
            }
            physX += stepX;
            physY += velocityY + 0.5f * gravity;
            velocityY = Math.min(velocityY + gravity, maxFall);

            int x = (int) Math.round(physX);
            int intY = (int) Math.round(physY);
            Point previousPoint = new Point((int) Math.round(physX - stepX), previousIntY);
            Point nextPoint = new Point(x, intY);
            AirCollision collision = resolveAirCollision(map, previousPoint, nextPoint);
            if (collision.type() == AirCollisionType.WALL) {
                stepX = 0;
                physX = collision.point().x;
                physY = collision.point().y;
                previousIntY = collision.point().y;
                continue;
            }
            if (collision.type() == AirCollisionType.CEILING) {
                physX = collision.point().x;
                physY = collision.point().y;
                velocityY = 0f;
                previousIntY = collision.point().y;
                continue;
            }
            if (collision.type() == AirCollisionType.LAND) {
                return new JumpLanding(collision.point(), collision.foothold(),
                        nextPoint.x - previousPoint.x, nextPoint.y - previousPoint.y, tick + 1);
            }
            if (intY > floorY) {
                return null; // fell past the map floor — no foothold exists below
            }
            previousIntY = intY;
        }
        return null;
    }

    static JumpLanding simulateRopeJumpLanding(MapleMap map, Point from, int stepX) {
        return simulateRopeJumpLanding(map, from, stepX, BotMovementProfile.base());
    }

    static JumpLanding simulateRopeJumpLanding(MapleMap map, Point from, int stepX, BotMovementProfile profile) {
        return simulateLanding(map, from, -ropeJumpForcePerTick(profile), stepX, null);
    }

    static int estimateJumpLandingTimeMs(MapleMap map, Point from, int stepX) {
        return estimateJumpLandingTimeMs(map, from, stepX, BotMovementProfile.base());
    }

    static int estimateJumpLandingTimeMs(MapleMap map, Point from, int stepX, BotMovementProfile profile) {
        return estimateLandingTimeMs(map, from, -jumpForcePerTick(profile), stepX);
    }

    static int estimateFallLandingTimeMs(MapleMap map, Point from, int stepX) {
        return estimateLandingTimeMs(map, from, 0f, stepX);
    }

    static int estimateRopeJumpLandingTimeMs(MapleMap map, Point from, int stepX) {
        return estimateRopeJumpLandingTimeMs(map, from, stepX, BotMovementProfile.base());
    }

    static int estimateRopeJumpLandingTimeMs(MapleMap map, Point from, int stepX, BotMovementProfile profile) {
        return estimateLandingTimeMs(map, from, -ropeJumpForcePerTick(profile), stepX);
    }

    static int estimateGroundJumpRopeGrabTimeMs(MapleMap map, Point from, int stepX, Rope targetRope) {
        return estimateGroundJumpRopeGrabTimeMs(map, from, stepX, targetRope, BotMovementProfile.base());
    }

    static int estimateGroundJumpRopeGrabTimeMs(MapleMap map, Point from, int stepX, Rope targetRope, BotMovementProfile profile) {
        return estimateRopeGrabTimeMs(map, from, -jumpForcePerTick(profile), stepX, targetRope, 0L);
    }

    static int estimateTopRopeEntryGrabTimeMs(MapleMap map, Point from, Rope targetRope) {
        if (tooFarAboveRope(from, targetRope)) return Integer.MAX_VALUE;
        return estimateRopeGrabTimeMs(map, from, -downJumpForcePerTick(), 0, targetRope, TOP_ROPE_GRAB_GRACE_MS);
    }

    static int estimateRopeJumpGrabTimeMs(MapleMap map, Point from, int stepX, Rope targetRope) {
        return estimateRopeJumpGrabTimeMs(map, from, stepX, targetRope, BotMovementProfile.base());
    }

    static int estimateRopeJumpGrabTimeMs(MapleMap map, Point from, int stepX, Rope targetRope, BotMovementProfile profile) {
        return estimateRopeGrabTimeMs(map, from, -ropeJumpForcePerTick(profile), stepX, targetRope, 0L);
    }

    static AirCollision resolveAirCollision(MapleMap map, Point previousPos, Point nextPos) {
        return resolveAirCollision(map, previousPos, nextPos, null);
    }

    private static AirCollision resolveAirCollision(MapleMap map, Point previousPos, Point nextPos,
                                                    Foothold downJumpSource) {
        if (map == null || map.getFootholds() == null || previousPos == null || nextPos == null) {
            return AirCollision.none();
        }
        FootholdCollisionIndex index = collisionIndex(map);
        Point bounds = mapXBounds(map, index);
        Point end = clampStepX(nextPos, bounds);
        return resolveAirCollision(map, index, clampStepX(previousPos, bounds), end, end != nextPos, downJumpSource);
    }

    private static AirCollision resolveAirCollision(MapleMap map, FootholdCollisionIndex index,
                                                     Point start, Point end, boolean sideClamped) {
        return resolveAirCollision(map, index, start, end, sideClamped, null);
    }

    private static AirCollision resolveAirCollision(MapleMap map, FootholdCollisionIndex index,
                                                     Point start, Point end, boolean sideClamped,
                                                     Foothold downJumpSource) {
        // Ours (CPQ prep map 980000100): judge the clamped step, not the raw one.
        //
        // Both ends are clamped because the airborne integrator can hold an out-of-range pixel for a
        // frame (a wall stop, a knockback, a coarse jump issued while the body was still outside).
        // Scanning from a raw out-of-range start answered "WALL at the step's END pixel, progress
        // 0.0", and that answer beats the landing the step crosses (findGroundCollision reports it
        // at progress 1.0, so the corner tie rule below cannot rescue it). Airborne integration then
        // keeps the fall speed and the bot slides down the boundary column past the floor row and
        // out of the map. Measured on this map (floor ends at x=495, VR ends at 491): a single pixel
        // of overshoot decided it - next.x=495 landed on the floor, next.x=496 was swallowed as a wall.
        //
        // The clamp must NOT replace the boundary response: a step that merely drifts outward still
        // has to be held ON the bound, or a body outside the extent would keep sliding away forever.
        // So: clamp both ends, run the searches, and fall back to the old boundary WALL only when the
        // clamped step truly hit nothing.
        AirCollision wall = findWallCollision(index, start, end, false);
        AirCollision ceiling = findCeilingCollision(index, start, end, downJumpSource);
        AirCollision landing = findGroundCollision(map, index, start, end, downJumpSource);
        AirCollision best = AirCollision.none();
        if (wall.type() != AirCollisionType.NONE) {
            best = wall;
        }
        if (ceiling.type() != AirCollisionType.NONE && ceiling.progress() < best.progress()) {
            best = ceiling;
        }
        // Ours (LPQ stage-3 pit, 922010300): a LANDING wins a TIE against a WALL as long as the
        // floor spans the wall's clamp pixel - the side the bot came from. The pit's wall column
        // (x=-265) and the stage row's end piece share the corner (-265,-160), so a fall crossing
        // the row's plane at that column reports BOTH collisions at the same progress (exact:
        // i/steps and (wallX-startX)/(endX-startX) are the same integer ratio). Keeping the wall
        // parked the bot against the wall face at (or past) the row's height; below that height
        // the column has no ground for 402px, and the next straight-down probe (it starts one px
        // under the feet) cannot re-detect the row's own surface - the bot fell through the row
        // into the pit (the observed "掉进死坑又被拉回来"). The landing keeps the bot on the
        // floor it was already flying over, which is what a real client's ground scan does at a
        // corner. A tie whose floor lies only past the wall face is a fall drifting in from the
        // other side; landing it would move the bot through the wall, so the wall keeps that
        // step. Strictly-earlier landings still win, strictly-later ones still lose.
        if (landing.type() != AirCollisionType.NONE) {
            boolean strictlyEarlier = landing.progress() < best.progress();
            // The tie goes to the landing when its foothold SPANS the wall's clamp pixel: the
            // floor the bot was already flying over includes the wall's own x. (NOT "wallX -
            // direction": the span test is symmetric in travel direction, which is what keeps a
            // fall drifting in from the far side - its floor lies only past the wall face - on
            // the wall.) A fall whose floor spans the clamped pixel was over that floor; landing
            // it does not cross the wall.
            boolean tiedWallOnBotsSide = landing.progress() == best.progress()
                    && best.type() == AirCollisionType.WALL
                    && landing.foothold().getX1() <= best.point().x
                    && landing.foothold().getX2() >= best.point().x;
            if (strictlyEarlier || tiedWallOnBotsSide) {
                best = landing;
            }
        }
        // A wall clamp retains vertical travel on the bot's side. Sweep that path too: the
        // original sweep can pick a floor past the wall's face at a shared endpoint, missing
        // the floor under the clamp pixel and consuming the fall through it as a WALL.
        // A zero-progress hit has no pre-impact travel to sweep.
        if (best.type() == AirCollisionType.WALL && best.progress() > 0.0) {
            AirCollision wallSideLanding = findGroundCollision(map, index, start, best.point(), downJumpSource);
            if (wallSideLanding.type() == AirCollisionType.LAND) {
                best = new AirCollision(AirCollisionType.LAND, wallSideLanding.point(),
                        wallSideLanding.foothold(), wallSideLanding.progress() * best.progress());
            }
        }
        if (best.type() == AirCollisionType.NONE && sideClamped) {
            // Nothing on the clamped column: keep the old behaviour - hold the body ON the bound
            // instead of letting it drift away through empty air.
            best = new AirCollision(AirCollisionType.WALL, end, null, 0.0);
        }
        return best;
    }

    /*
     * One end of an airborne step with its X clamped into the map's X range. Y is never touched:
     * the step's height is what the landing search needs.
     */
    private static Point clampStepX(Point p, Point bounds) {
        if (bounds == null) return p;
        int x = Math.max(bounds.x, Math.min(bounds.y, p.x));
        return x == p.x ? p : new Point(x, p.y);
    }

    private static void launchAirborne(BotMovementState entry,
                                       Character bot,
                                       Point position,
                                       float initialVelY,
                                       int airVelX,
                                       boolean climbUpIntent) {
        entry.climbPositionHeld = false;
        entry.climbing = false;
        entry.climbRope = null;
        entry.inAir = true;
        entry.crouching = false;
        entry.physX = position.x;
        entry.physY = position.y;
        entry.groundContact = null;
        entry.velY = initialVelY;
        stopGroundMotion(entry);
        entry.climbUpIntent = climbUpIntent;
        entry.ropeJumpTarget = null;
        clearRopeEntryIntent(entry);
        entry.airVelX = airVelX;
        entry.airSteerVelX = 0.0;
        entry.airBrakeProfile = null;
        entry.fixedAirArc = false;
        entry.downJumpPending = false;
        entry.pendingDownJumpEdge = null;
        entry.downJumpSource = null;
        // A plain jump must never carry a stale flash-jump flag; execFlashJump re-arms
        // pendingFlashJump right after this launch returns (mirrors GreenCatMS).
        entry.pendingFlashJump = false;
        entry.flashJumpFired = false;
        // Clear ground movement intent when going airborne - unified moveDir serves both
        // ground and air, so ground walk direction must not bleed into air steering.
        // Movement manager will set moveDir for air steering if shouldApplyAirSteering allows.
        entry.moveDir = 0;
        entry.groundBrakeDir = 0;
        setMovementVelocity(entry, velocityFromDeltaX(airVelX), velocityFromAirStep(initialVelY));
        syncCharacterState(entry);
    }

    private static boolean resolveClimbBoundary(BotMovementState entry, Character bot, Rope rope, int candidateY) {
        if (candidateY <= rope.topY()) {
            Point landing = findTopLandingPoint(bot, rope, candidateY);
            if (landing != null) {
                entry.topClampSinceMs = 0L;
                landOnGround(entry, bot, landing);
            } else {
                // Top of a rope always connects to a foothold in valid map data.
                // If none is found, clamp to topY and hold rather than falling — the bot will
                // recover on re-path. Falling here would cause the oscillation bug where the bot
                // climbs to the top, falls, re-grabs the rope, and loops indefinitely.
                //
                // Ours (玩具塔 bail-out): some real maps break the "always" above — Eos Tower
                // (221020100 x=-3 等 28 条) tops out over bare air. The clamp is only safe while
                // the nav layer still has a use for the perch (a rope jump-off exit waiting for
                // the snap); a bot whose climb has no exit hangs here forever — the "大量 bot
                // 在绳索攀爬卡住" report. Hold for a bounded window, then fall and let the
                // normal recovery nets (ClimbRecovery, tickUnstuck, re-path) take over: they
                // are all grounded-state recoveries, which the clamp was starving.
                //
                // An explicit rest hold (the grind break's rope hang) is a DELIBERATE hold, not a
                // wedge: releasing the fall mid-break ends the rest and drops the bot to the
                // mobs it parked away from. Suspend the clock while resting; the release resumes
                // when the break clears the hold (setRestHold false), and the window restarts
                // because the clock was reset on entry to the rest.
                if (entry.resting) {
                    entry.topClampSinceMs = 0L;
                    setClimbPosition(entry, bot, rope, firstClimbableY(rope));
                    return true;
                }
                long now = MovementClock.nowMs();
                if (entry.topClampSinceMs == 0L) {
                    entry.topClampSinceMs = now;
                } else if (now - entry.topClampSinceMs >= TOP_CLAMP_RELEASE_MS) {
                    entry.topClampSinceMs = 0L;
                    beginFall(entry, bot, 0);
                    return true;
                }
                setClimbPosition(entry, bot, rope, firstClimbableY(rope));
            }
            return true;
        }
        if (candidateY > rope.bottomY()) {
            beginFall(entry, bot, 0);
            return true;
        }
        return false;
    }

    // Ours: how long a rope-top clamp with no landing may hold the bot before the fall
    // is released (see resolveClimbBoundary). Long enough for a committed jump-off exit's
    // snap + launch (well past the 2s airborne stall give-up), far short of "stuck statue".
    private static final long TOP_CLAMP_RELEASE_MS = 2_500;

    // Ours (SoloMapling): widened top-exit probe — see Fable Handoff 2026-07-07.
    // The original strict probe (exactly rope.x, topY-3..topY+7) rejected trivially-steppable
    // ladder/rope heads on uneven or slanted geometry: the bot climbed to the top, found no
    // acceptable foothold, and hung — ClimbRecovery then kicked it off sideways and it re-climbed.
    // This mimics the generous v83 client: accept a foothold slightly above the rope top or a few
    // px off-axis. Shared by runtime physics (findTopLandingPoint) and graphgen (addTopStepOffEdge)
    // so both agree on whether a clean top step-off exists. Tune live against !gcmove ropecheck.
    static final int TOP_EXIT_UP_TOL = 24;    // px a foothold may sit ABOVE the rope top and still be a step-off
    static final int TOP_EXIT_DOWN_TOL = 20;  // px a foothold may sit BELOW the rope top and still be a step-off
    static final int TOP_EXIT_X_TOL = 8;      // px off rope.x we accept a foothold (kept <= cfg.ROPE_GRAB_X)

    static Point findTopExitLanding(MapleMap map, Rope rope) {
        if (map == null || rope == null) {
            return null;
        }
        int topY = rope.topY();
        // Start the downward probe ABOVE the rope top so a foothold sitting a little higher than the
        // rope head is still seen; a topY-anchored downward search would start below it and miss it.
        int probeY = topY - TOP_EXIT_UP_TOL - 1;
        int lowBound = topY - TOP_EXIT_UP_TOL;
        int highBound = topY + TOP_EXIT_DOWN_TOL;

        Point best = null;
        int bestDelta = Integer.MAX_VALUE;
        // rope.x() first so an exactly-on-axis foothold wins ties over the off-axis fallbacks.
        for (int x : new int[]{rope.x(), rope.x() - TOP_EXIT_X_TOL, rope.x() + TOP_EXIT_X_TOL}) {
            Point ground = pointBelowIndexed(map, new Point(x, probeY));
            if (ground == null || ground.y < lowBound || ground.y > highBound) {
                continue;
            }
            int delta = Math.abs(ground.y - topY);
            if (delta < bestDelta) {
                best = ground;
                bestDelta = delta;
            }
        }
        return best;
    }

    private static Point findTopLandingPoint(Character bot, Rope rope, int candidateY) {
        MapleMap map = bot.getMap();
        if (map == null) {
            return null;
        }
        // candidateY only tells us the climb crossed the top this tick; the widened probe is
        // anchored on rope.topY() (see findTopExitLanding).
        return findTopExitLanding(map, rope);
    }

    static int firstClimbableY(Rope rope) {
        return Math.min(rope.bottomY(), rope.topY() + 1);
    }

    private static void setClimbPosition(BotMovementState entry, Character bot, Rope rope, int y) {
        Point position = new Point(rope.x(), y);
        bot.setPosition(position);
        entry.climbing = true;
        entry.climbRope = rope;
        entry.endFlight();
        entry.crouching = false;
        entry.climbUpIntent = false;
        entry.velY = 0f;
        entry.airVelX = 0;
        entry.airSteerVelX = 0.0;
        entry.fixedAirArc = false;
        entry.physX = position.x;
        entry.physY = position.y;
        clearRopeEntryIntent(entry);
        entry.downJumpPending = false;
        stopGroundMotion(entry);
        setMovementVelocity(entry, 0, 0);
        syncCharacterState(entry);
    }

    private static void clearRopeEntryIntent(BotMovementState entry) {
        entry.ropeEntryPending = false;
        entry.ropeEntryRope = null;
        entry.ropeEntryY = 0;
    }

    private static void clearMovementState(BotMovementState entry, Point position) {
        entry.climbPositionHeld = false;
        entry.endFlight();
        entry.climbing = false;
        entry.climbRope = null;
        entry.crouching = false;
        // swimming must be cleared with the other transient pose flags: it is a per-map fact (the bot
        // is in water), and it outranks inAir/crouching in resolveStance. Left set across a map
        // change it renders the SWIM pose on dry land with no way to recover - teleportTo /
        // beginPortalDrop / markDead all route through here.
        entry.swimming = false;
        entry.velY = 0f;
        entry.hspeed = 0.0;
        entry.physX = position.x;
        entry.physY = position.y;
        entry.groundPhysicsCarryMs = 0.0;
        entry.groundContact = null;
        entry.airVelX = 0;
        entry.airSteerVelX = 0.0;
        entry.fixedAirArc = false;
        entry.pendingFlashJump = false;
        entry.flashJumpFired = false;
        entry.wasMovingX = false;
        entry.moveDir = 0;
        entry.groundBrakeDir = 0;
        entry.climbUpIntent = false;
        entry.ropeJumpTarget = null;
        entry.ropeGrabCooldownMs = 0;
        entry.topClampSinceMs = 0L;
        entry.navFlightEdge = null; // teleports / map changes / death end any committed flight
        entry.downJumpPending = false;
        entry.pendingDownJumpEdge = null;
        entry.downJumpSource = null;
        clearRopeEntryIntent(entry);
        setMovementVelocity(entry, 0, 0);
    }

    private static void setMovementVelocity(BotMovementState entry, int velX, int velY) {
        entry.movementVelX = velX;
        entry.movementVelY = velY;
        if (velX != 0) {
            entry.facingDir = velX > 0 ? 1 : -1;
        }
    }

    private static int velocityFromAirStep(float airVelPerTick) {
        return Math.round(airVelPerTick * (1000f / cfg.TICK_MS));
    }

    private static GroundTravelState applyGroundDisplacement(MapleMap map,
                                                             Foothold foothold,
                                                             int desiredDir,
                                                             GroundTravelState state,
                                                             BotMovementProfile profile) {
        GroundStepCounter counter = groundPhysicsSteps(state.carryMs(), map);
        if (counter.steps() == 0) {
            return state;
        }

        double physX = state.physX();
        double hspeed = state.hspeed();
        double slipScale = mapGroundSlipScale(map, profile);
        for (int i = 0; i < counter.steps(); i++) {
            hspeed = applyGroundPhysicsStep(hspeed, foothold, desiredDir, profile, slipScale);
            physX += hspeed;
        }
        return new GroundTravelState(physX, hspeed, counter.carryMs());
    }

    private record GroundStepCounter(int steps, double carryMs) {
    }

    private static GroundStepCounter groundPhysicsSteps(double carryMs, MapleMap map) {
        double nextCarryMs = carryMs + cfg.TICK_MS;
        int steps = (int) (nextCarryMs / CLIENT_GROUND_STEP_MS);
        nextCarryMs -= steps * CLIENT_GROUND_STEP_MS;
        return new GroundStepCounter(steps, nextCarryMs);
    }

    private static double applyGroundPhysicsStep(double hspeed, Foothold foothold, int desiredDir,
                                                 BotMovementProfile profile, double slipScale) {
        // Shared core (MapleMovement) — the same ground step the pets use.
        return MapleMovement.groundStep(hspeed, foothold, desiredDir,
                maxHForcePerClientStep(profile), maxHSpeedPerClientStep(profile), slipScale);
    }

    // True if a step between two endpoint positions is physically walkable (same criteria as
    // graph walk-edge generation, so physics and graph agree on which transitions are valid).
    static boolean isWalkableEndpointStep(int dx, int dy) {
        return dx <= WALK_GAP_PX
                && dy <= cfg.MAX_SNAP_DROP
                && dy >= -cfg.MAX_SLOPE_UP;
    }

    /*
     * WZ info/fs is the field's SLIPPERINESS factor (El Nath snow = 0.2), not a speed
     * multiplier: the client scales walk force AND friction by it, so top speed is unchanged
     * while acceleration and braking take 1/fs as long — slow starts, long slides. (It was
     * previously misread as a ground-speed scale, which made El Nath bots crawl at 20% speed.)
     */
    private static double mapGroundSlipScale(MapleMap map) {
        return MapleMovement.slipScale(map);
    }

    /* Like .mapGroundSlipScale(MapleMap), but snowshoes (worn-shoe WZ fs >= 1, see
     *  BotMovementProfile) cancel the field's slipperiness — normal physics on snow. */
    private static double mapGroundSlipScale(MapleMap map, BotMovementProfile profile) {
        return profileOrBase(profile).snowShoes() ? 1.0 : mapGroundSlipScale(map);
    }

    /*
     * Counter-strafe braking: on slippery ground a held opposite input sheds speed at
     * SLIP_WALK_ACCEL_PXSS x fs — 3.5x the passive glide — exactly like a player
     * counter-strafing to stop on a small platform. Returns the brake direction while the
     * bot slides faster than one brake tick can cancel, else 0 (the residual glide-out is
     * under ~1 px). Always 0 on non-slippery ground or with snowshoes.
     */
    static int counterStrafeBrakeDir(MapleMap map, BotMovementProfile profile, double hspeed) {
        double fs = mapGroundSlipScale(map, profile);
        if (fs >= 1.0) {
            return 0;
        }
        double brakePerTick = cfg.SLIP_WALK_ACCEL_PXSS * fs * CLIENT_GROUND_STEP_S * CLIENT_GROUND_STEP_S
                * Math.max(1.0, cfg.TICK_MS / CLIENT_GROUND_STEP_MS);
        return Math.abs(hspeed) > brakePerTick ? (hspeed > 0 ? -1 : 1) : 0;
    }

    /*
     * Stop policy while a bot intends to stand on slippery ground: GLIDE (the packet-true
     * 80*fs px/s^2 — what real players look like when they let go) unless the projected
     * input-free glide-out would slide off the ground, in which case counter-strafe brake —
     * a player saving themselves near an edge. Projection reuses the live ground sim so
     * ledge/wall semantics stay identical; re-evaluated every tick, so a brake releases the
     * moment the remaining slide is safe.
     */
    static int slipperyStopDir(MapleMap map, BotMovementProfile profile, Point position,
                               Foothold foothold, GroundTravelState state) {
        int brakeDir = counterStrafeBrakeDir(map, profile, state.hspeed());
        if (brakeDir == 0) {
            return 0;
        }
        GroundTravelState s = state;
        Point cursor = position;
        Foothold fh = foothold;
        for (int i = 0; i < POST_LANDING_BRAKE_TICK_CAP && Math.abs(s.hspeed()) > 0.0; i++) {
            GroundStepResult step = simulateGroundMotion(map, cursor, fh, 0, s, profile);
            if (step.lostGround()) {
                return brakeDir;
            }
            cursor = step.point();
            fh = step.foothold();
            s = step.state();
        }
        return 0;
    }

    /*
     * Bang-bang approach controller for walking toward a target x on slippery ground.
     * On normal ground (fs >= 1 or snowshoes) this is a plain sign(dx) passthrough.
     * On slippery ground it accelerates toward the target only while the projected travel
     * of one more accelerating tick PLUS the stop-out from the resulting speed (counter-
     * strafe brake down to the release threshold, then the residual glide) still fits
     * inside the remaining distance; otherwise it counter-strafes against the slide, and
     * once the slide is below one brake tick it holds (0) and creeps back in on later
     * ticks. Re-evaluated every tick, so the bot arrives at the target able to stop
     * instead of sliding past it and off the platform
     * (pathlog-Preston-2026-06-12T083326: full-slide approach to the r17->r14 launch
     * window at x=59 overran the platform's left edge and fell).
     */
    static int slipperyApproachDir(MapleMap map, BotMovementProfile profile, double hspeed, int dxToTarget) {
        return slipperyApproachDir(map, profile, hspeed, dxToTarget, 0);
    }

    /*
     * overshootSlackPx: extra distance past the target that still counts as arrival
     * instead of overshoot — callers steering into a launch WINDOW pass the room between the
     * target pixel and the window's far edge. Without it the smallest legal 50ms pulse from
     * rest (~1.6px at fs=0.2) can exceed the remaining 1-2px to the target pixel and the
     * controller refuses to accelerate at all, parking the bot just outside a tight window
     * forever (pathlog-Leroy-2026-06-12T140609).
     */
    static int slipperyApproachDir(MapleMap map, BotMovementProfile profile, double hspeed, int dxToTarget,
                                   int overshootSlackPx) {
        int towardDir = Integer.signum(dxToTarget);
        double fs = mapGroundSlipScale(map, profile);
        if (towardDir == 0 || fs >= 1.0) {
            return towardDir;
        }

        double dvBrake = cfg.SLIP_WALK_ACCEL_PXSS * fs * CLIENT_GROUND_STEP_S * CLIENT_GROUND_STEP_S;
        double dvGlide = cfg.SLIP_GLIDE_DECEL_PXSS * fs * CLIENT_GROUND_STEP_S * CLIENT_GROUND_STEP_S;
        double cap = maxHSpeedPerClientStep(profile);
        // ceil: a real tick integrates TICK_MS/8 client steps plus carry, so overestimating
        // the accel tick keeps the projection conservative (brakes a step early, never late).
        int stepsPerTick = Math.max(1, (int) Math.ceil(cfg.TICK_MS / CLIENT_GROUND_STEP_MS));
        double brakeReleaseSpeed = dvBrake * stepsPerTick; // counterStrafeBrakeDir's release threshold

        // Project in the same per-client-step quanta as applySlipperyGroundStep: one tick of
        // accelerating toward the target, then brake to releasable, then glide out the rest.
        double v = hspeed * towardDir; // speed component toward the target, px per client step
        double traveled = 0.0;
        for (int i = 0; i < stepsPerTick; i++) {
            v = Math.min(v + dvBrake, cap);
            traveled += v;
        }
        while (v > brakeReleaseSpeed) {
            v -= dvBrake;
            traveled += v;
        }
        while (v > 0.0) {
            v -= dvGlide;
            traveled += Math.max(v, 0.0);
        }

        if (traveled < Math.abs(dxToTarget) + Math.max(0, overshootSlackPx)) {
            return towardDir; // the post-accel stop-out still fits: keep accelerating
        }
        // Too hot to keep pushing: counter-strafe while the slide carries meaningful speed,
        // else hold and let slipperyStopDir manage the residual glide.
        return counterStrafeBrakeDir(map, profile, hspeed);
    }

    /* True when this map's ground is slippery for bots WITHOUT snowshoes (fs < 1). */
    static boolean slipperyGround(MapleMap map) {
        return mapGroundSlipScale(map) < 1.0;
    }

    /*
     * Distance (px) a ground entity travelling at {@code hspeed} (px per 8ms client step) still
     * covers after its input is RELEASED — the input-free glide-out. Callers use it to decide
     * whether holding the key one more tick would carry them past their target: a step clamped to
     * the REMAINING DISTANCE (calcStepX) still integrates real momentum, so on any tick whose
     * travel plus glide-out exceeds that distance the entity sails past the target, sees it
     * overshoot to the other side, and walks back — the left-right sway at the end of every walk
     * (see BotMovementManager.updateStepX and BotPetFollower.followLand).
     */
    static int groundStopOutPx(double hspeed, BotMovementProfile profile, MapleMap map) {
        return (int) Math.ceil(
                MapleMovement.stopOutPxs(hspeed / CLIENT_GROUND_STEP_S, mapGroundSlipScale(map, profile)));
    }

    /*
     * Where the bot's momentum would actually put it if it KEPT holding direction {@code dir} for
     * the rest of this tick, then released: this tick's travel plus the glide-out from the speed
     * that travel ends at. The glide-out alone understates this whenever the held tick still
     * accelerates — the case that makes a bot overshoot a tight launch window.
     *
     * Runs the same groundStep the integrator does with a null foothold: the steer may be deciding
     * before the ground is resolved, and a null foothold means slope 0. Slope only scales the
     * inertia term (and is clamped to +-0.5), so this is a slight under-estimate uphill and
     * over-estimate downhill — both absorbed by the caller's band.
     */
    static int groundHeldLandingPx(double hspeed, int dir, BotMovementProfile profile, MapleMap map) {
        double fs = mapGroundSlipScale(map, profile);
        double v = hspeed;
        double travel = 0.0;
        int steps = Math.max(1, cfg.TICK_MS / (int) CLIENT_GROUND_STEP_MS);
        for (int i = 0; i < steps; i++) {
            v = MapleMovement.groundStep(v, null, dir, maxHForcePerClientStep(profile),
                    maxHSpeedPerClientStep(profile), fs);
            travel += v;
        }
        return (int) Math.ceil(travel + MapleMovement.stopOutPxs(v / CLIENT_GROUND_STEP_S, fs));
    }

    private static double maxHForcePerClientStep(BotMovementProfile profile) {
        return profileOrBase(profile).hForcePxs() * CLIENT_GROUND_STEP_S;
    }

    private static double maxHSpeedPerClientStep(BotMovementProfile profile) {
        return maxHForcePerClientStep(profile) * cfg.GROUNDSLIP / (cfg.FRICTION + cfg.SLOPEFACTOR);
    }

    /* Profile walk speed in px/tick. There is NO walkSpeed cap in the air (CalcFloat
     *  @ 0x9b2c3c) — the observed |vx| <= walkSpeed is the ground cap carried in by the
     *  launch snap. Used to derive the airborne input band (walkSpeed/14 x fs). */
    private static double walkSpeedPerTick(BotMovementProfile profile) {
        return maxHSpeedPerClientStep(profile) * Math.max(1.0, cfg.TICK_MS / CLIENT_GROUND_STEP_MS);
    }

    /*
     * Ground momentum carried into the air when jumping with NO direction held, in air px/tick
     * units (packet-verified: standing/no-input jumps carry the current hspeed — 0 -> 0, 3 -> 3,
     * 9 -> 10, 29 -> 29 px/s — while a held direction snaps to +-walkSpeed instead).
     */
    static int carriedAirVelX(MapleMap map, BotMovementState entry) {
        return (int) Math.round(tickDeltaFromGroundHSpeed(map, entry.hspeed, entry.movementProfile));
    }

    private static int maxHorizontalTravel(MapleMap map, BotMovementProfile profile, float launchSpeedPerTick) {
        int airtimeTicks = Math.max(1, (int) Math.ceil((2 * launchSpeedPerTick) / gravityPerTick()));
        return walkStep(map, profile) * airtimeTicks;
    }

    // Horizontal reach of a jump that is allowed to keep falling `dropPx` BELOW its launch height
    // before the move ends — e.g. grabbing a rope whose climbable span hangs below the ledge.
    // maxHorizontalTravel only counts the arc back to launch height; a rope that extends lower lets
    // the bot drift sideways through the entire descent, reaching meaningfully farther (this is the
    // common "stand by a ladder, jump and catch it" maneuver). Reduces to maxHorizontalTravel at
    // dropPx == 0.
    private static int maxHorizontalTravelWithDrop(MapleMap map, BotMovementProfile profile,
                                                   float launchSpeedPerTick, int dropPx) {
        float g = gravityPerTick();
        float tUp = launchSpeedPerTick / g;
        float apex = launchSpeedPerTick * launchSpeedPerTick / (2f * g);
        float tDown = (float) Math.sqrt(2f * (apex + Math.max(0, dropPx)) / g);
        int airtimeTicks = Math.max(1, (int) Math.ceil(tUp + tDown));
        return walkStep(map, profile) * airtimeTicks;
    }

    private static AirCollision findGroundCollision(MapleMap map, FootholdCollisionIndex index,
                                                    Point previousPos, Point nextPos, Foothold downJumpSource) {
        if (nextPos.y < previousPos.y) {
            return AirCollision.none();
        }

        int startX = previousPos.x;
        int endX = nextPos.x;
        int dir = Integer.compare(endX, startX);
        if (dir == 0) {
            return landingAtX(map, index, previousPos, nextPos, endX, 1.0, downJumpSource);
        }
        if (index != UNINDEXABLE && !index.mayCrossGround(previousPos, nextPos)) {
            return AirCollision.none();
        }

        int steps = Math.abs(endX - startX);
        for (int i = 0; i <= steps; i++) {
            int x = startX + dir * i;
            double progress = i / (double) steps;
            AirCollision landing = landingAtX(map, index, previousPos, nextPos, x, progress, downJumpSource);
            if (landing.type == AirCollisionType.LAND) {
                return landing;
            }
        }
        return AirCollision.none();
    }

    private static AirCollision findCeilingCollision(FootholdCollisionIndex index, Point previousPos, Point nextPos,
                                                     Foothold downJumpSource) {
        if (nextPos.y >= previousPos.y) {
            return AirCollision.none();
        }

        AirCollision best = AirCollision.none();
        for (Foothold foothold : index.collidableFromBelow()) {
            if (foothold == downJumpSource) continue;
            AirCollision collision = ceilingCollision(foothold, previousPos, nextPos);
            if (collision.type() == AirCollisionType.CEILING && collision.progress() < best.progress()) {
                best = collision;
            }
        }
        return best;
    }

    private static AirCollision findGroundWallCollision(MapleMap map, Point previousPos, Point nextPos) {
        if (map == null || map.getFootholds() == null) return AirCollision.none();
        FootholdCollisionIndex index = collisionIndex(map);
        Point clamped = clampStepX(nextPos, mapXBounds(map, index));
        if (clamped != nextPos) return new AirCollision(AirCollisionType.WALL, clamped, null, 0.0);
        return findWallCollision(index, previousPos, nextPos, true);
    }

    private static AirCollision findWallCollision(FootholdCollisionIndex index, Point previousPos, Point nextPos,
                                                  boolean allowWalkableGroundEndpoint) {
        if (previousPos.x == nextPos.x) return AirCollision.none();
        AirCollision best = AirCollision.none();
        // Include the starting column: a body on a wall face can still move into its solid side.
        // wallCollision decides whether a zero-progress departure actually enters the wall.
        int minX = Math.min(previousPos.x, nextPos.x);
        int maxX = Math.max(previousPos.x, nextPos.x);
        for (int i = index.firstWallAtOrAfter(minX); i < index.wallsByX.length; i++) {
            Foothold foothold = index.wallsByX[i];
            if (foothold.getX1() > maxX) break;
            AirCollision collision = wallCollision(foothold, previousPos, nextPos, allowWalkableGroundEndpoint);
            if (collision.type() == AirCollisionType.WALL && collision.progress() < best.progress()) {
                best = collision;
            }
        }
        return best;
    }

    /*
     * The bot's flight bound: the STANDABLE foothold extent intersected with the map's VR x rect.
     *
     * <p>Both sources are needed:
     * <ul>
     *   <li><b>Standable</b> (walls excluded, x1!=x2): the only x where a body can be standing. A map
     *       routinely leaves a full-height margin between its last platform and the VR wall (Eos
     *       Tower 920010100: VR right 359, standable 220, wall column at 320 - a 39px column with no
     *       foothold at any height). Clamping to the tree bounds instead would strand a bot ON the
     *       wall column, which nothing can catch.</li>
     *   <li><b>VR x rect</b>: the client's own map boundary. A foothold drawn outside it is data the
     *       player can never reach, so a bound built from the raw foothold extent promises movement
     *       to a pixel no player could occupy. 1554 of the 3097 shipped maps carry such footholds;
     *       the CPQ prep maps are among them (980000100's floor reaches x=495, its VR ends at 491).</li>
     * </ul>
     *
     * <p>An EMPTY intersection falls back to the standable extent. Every shipped map intersects
     * non-emptily (0 of 3097), but synthetic fixtures and hand-built maps do not: a test geometry
     * that puts its footholds outside its own VR rect would otherwise collapse the bound to a
     * degenerate line and silently disable the escape logic that reads it.
     */
    private static Point mapXBounds(MapleMap map, FootholdCollisionIndex index) {
        Rectangle area = map.getMapArea();
        if (area == null || area.width <= 0 || area.height <= 0) return null;
        if (index.standableMinX() >= index.standableMaxX()) return new Point(area.x, area.x + area.width);
        int left = Math.max(index.standableMinX(), area.x);
        int right = Math.min(index.standableMaxX(), area.x + area.width);
        return left <= right
                ? new Point(left, right)
                : new Point(index.standableMinX(), index.standableMaxX());
    }

    /** The standable X range clipped to the map bounds, or null if there is no standable terrain. */
    static Point standableXBounds(MapleMap map) {
        FootholdCollisionIndex index = collisionIndex(map);
        if (index.standableMinX() >= index.standableMaxX()) return null;
        Point bounds = mapXBounds(map, index);
        return bounds != null ? bounds : new Point(index.standableMinX(), index.standableMaxX());
    }

    /*
     * Pre-filtered collision footholds per foothold tree. The airborne collision checks run
     * every physics tick of every simulation; before this index they recomputed the full
     * wall/from-below classification over ALL footholds per tick whenever the nav graph
     * wasn't cached yet — which is exactly the case DURING graph building, making graphgen
     * ~50x slower than the math itself (Ellinia: 107s). Keyed by tree identity (weak), so
     * per-id synthetic test maps and instanced map copies can never poison each other.
     */
    private static final int GROUND_BUCKET_SHIFT = 6; // 64px columns
    private static final IndexedGround[] NO_GROUND = new IndexedGround[0];

    // One bit per 16px band, wrapping every 1024px. Aliases only cause extra exact probes.
    // Include the entire slope so even a steep swim surface crossing the start row is covered.
    private static long groundRows(int minY, int maxY) {
        int first = minY >> 4;
        int span = (maxY >> 4) - first;
        return span >= 63 ? -1L : Long.rotateLeft(-1L >>> (63 - span), first);
    }

    /** Bottom of the authored standable terrain, which need not fit inside the camera's VR. */
    static int lowestStandableY(MapleMap map) {
        return collisionIndex(map).standableMaxY();
    }

    private record IndexedGround(Foothold foothold, int x1, int x2, int y1, double signedCosAlpha, double cosBeta) {
        static IndexedGround of(Foothold foothold) {
            int x1 = foothold.getX1();
            int x2 = foothold.getX2();
            int y1 = foothold.getY1();
            int dy = foothold.getY2() - y1;
            if (dy == 0) return new IndexedGround(foothold, x1, x2, y1, 0.0, 1.0);

            double height = Math.abs(dy);
            double width = Math.abs(x2 - x1);
            double cosAlpha = Math.cos(Math.atan(width / height));
            double cosBeta = Math.cos(Math.atan(height / width));
            return new IndexedGround(foothold, x1, x2, y1, Math.copySign(cosAlpha, dy), cosBeta);
        }

        boolean coversX(int x) {
            return x1 <= x && x <= x2;
        }

        int yAt(int x) {
            // Keep the host's divide-then-multiply and truncation. Linearizing the slope can move
            // a landing by one pixel; only the two constant trigonometric factors are cached.
            return signedCosAlpha == 0.0 ? y1 : y1 + (int) (signedCosAlpha * (Math.abs(x - x1) / cosBeta));
        }

        boolean crossesStartRow(MapleMap map, Point start, int x, int y, boolean downJump) {
            if (y == start.y) return true;
            // A seabed steeper than 1:1 can skip the starting row between columns.
            // On land a single column can instead be a cliff hundreds of pixels high.
            if (Math.abs(signedCosAlpha) <= cosBeta || !map.isSwim()) return false;
            int priorX = x + Integer.signum(start.x - x);
            return coversX(priorX) && (downJump ? downJumpFootholdY(foothold, priorX) : yAt(priorX)) > start.y;
        }
    }

    private record FootholdCollisionIndex(Map<Integer, Foothold> byId,
                                          java.util.List<Foothold> collidableWalls,
                                          Foothold[] wallsByX,
                                          java.util.List<Foothold> collidableFromBelow,
                                          int bucketMinX,
                                          IndexedGround[][] groundBuckets,
                                          long[] rowsByBucket,
                                          int standableMinX,
                                          int standableMaxX,
                                          int standableMaxY) {
        IndexedGround[] groundBucketAt(int x) {
            int b = (x - bucketMinX) >> GROUND_BUCKET_SHIFT;
            return b < 0 || b >= groundBuckets.length ? NO_GROUND : groundBuckets[b];
        }

        boolean mayCrossGround(Point from, Point to) {
            int first = (Math.min(from.x, to.x) - bucketMinX) >> GROUND_BUCKET_SHIFT;
            int last = (Math.max(from.x, to.x) - bucketMinX) >> GROUND_BUCKET_SHIFT;
            long rows = groundRows(from.y, to.y);
            for (int i = Math.max(0, first); i <= last && i < rowsByBucket.length; i++) {
                if ((rowsByBucket[i] & rows) != 0) return true;
            }
            return false;
        }

        int firstWallAtOrAfter(int x) {
            int lo = 0, hi = wallsByX.length;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (wallsByX[mid].getX1() < x) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }
    }

    private static final Map<FootholdTree, FootholdCollisionIndex> COLLISION_INDEX =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    // A worker makes many probes on one map. Remember its last tree locally: parallel bakes on
    // different maps would otherwise evict each other on every probe and hit the shared monitor.
    private record CachedCollisionIndex(WeakReference<FootholdTree> tree, FootholdCollisionIndex index) {}

    private static final ThreadLocal<CachedCollisionIndex> LAST_COLLISION_INDEX = new ThreadLocal<>();

    // Sentinel for trees that can't be indexed (Mockito tree/map stubs in tests return null
    // foothold lists) — callers fall back to the original tree/map query so stubbed seams keep
    // working exactly as before.
    private static final FootholdCollisionIndex UNINDEXABLE = new FootholdCollisionIndex(
            Map.of(), java.util.List.of(), new Foothold[0], java.util.List.of(), 0,
            new IndexedGround[0][], new long[0], 0, 0, Integer.MIN_VALUE);

    private static FootholdCollisionIndex collisionIndex(MapleMap map) {
        FootholdTree tree = map != null ? map.getFootholds() : null;
        if (tree == null) {
            return UNINDEXABLE;
        }
        CachedCollisionIndex memo = LAST_COLLISION_INDEX.get();
        if (memo != null && memo.tree().refersTo(tree)) {
            return memo.index();
        }
        // The UNINDEXABLE verdict is cached too: getAllFootholds() rebuilds the whole list on
        // every call (recursive collect), so it must never run outside this computeIfAbsent.
        FootholdCollisionIndex index = COLLISION_INDEX.computeIfAbsent(tree, t -> {
            java.util.List<Foothold> all = t.getAllFootholds();
            if (all == null) {
                return UNINDEXABLE;
            }
            java.util.Map<Integer, Foothold> byId = new java.util.HashMap<>(all.size());
            for (Foothold fh : all) {
                byId.put(fh.getId(), fh);
            }
            java.util.Set<Integer> fromBelowIds = BotNavigationGraphProvider.classifyCollidableFromBelowFootholds(byId);
            java.util.List<Foothold> walls = new java.util.ArrayList<>();
            java.util.List<IndexedGround> ground = new java.util.ArrayList<>();
            java.util.List<Foothold> fromBelow = new java.util.ArrayList<>();
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            // Standable (non-wall) extent — the real client's flight/walk bound. Wall columns
            // (x1==x2) hang off platforms without offering a foothold, so they are excluded.
            int groundMinX = Integer.MAX_VALUE;
            int groundMaxX = Integer.MIN_VALUE;
            int groundMaxY = Integer.MIN_VALUE;
            for (Foothold fh : all) {
                if (fh.isWall()) {
                    if (Foothold.isCollidableWall(fh, byId)) {
                        walls.add(fh);
                    }
                    continue;
                }
                ground.add(IndexedGround.of(fh));
                minX = Math.min(minX, Math.min(fh.getX1(), fh.getX2()));
                maxX = Math.max(maxX, Math.max(fh.getX1(), fh.getX2()));
                // Non-wall ⇒ x1 != x2, so this IS the standable extent (walls excluded).
                groundMinX = Math.min(groundMinX, Math.min(fh.getX1(), fh.getX2()));
                groundMaxX = Math.max(groundMaxX, Math.max(fh.getX1(), fh.getX2()));
                if (fh.getX1() < fh.getX2()) groundMaxY = Math.max(groundMaxY, Math.max(fh.getY1(), fh.getY2()));
                if (fromBelowIds.contains(fh.getId())) {
                    fromBelow.add(fh);
                }
            }

            IndexedGround[][] buckets;
            long[] rowsByBucket;
            if (ground.isEmpty()) {
                buckets = new IndexedGround[0][];
                rowsByBucket = new long[0];
                minX = 0;
                groundMinX = 0;
                groundMaxX = 0;
            } else {
                int bucketCount = ((maxX - minX) >> GROUND_BUCKET_SHIFT) + 1;
                rowsByBucket = new long[bucketCount];
                java.util.List<java.util.List<IndexedGround>> building = new java.util.ArrayList<>(bucketCount);
                for (int i = 0; i < bucketCount; i++) {
                    building.add(null);
                }
                for (IndexedGround span : ground) {
                    int lo = (Math.min(span.x1(), span.x2()) - minX) >> GROUND_BUCKET_SHIFT;
                    int hi = (Math.max(span.x1(), span.x2()) - minX) >> GROUND_BUCKET_SHIFT;
                    int y1 = span.y1(), y2 = span.foothold().getY2();
                    long rows = groundRows(Math.min(y1, y2), Math.max(y1, y2));
                    for (int b = lo; b <= hi; b++) {
                        rowsByBucket[b] |= rows;
                        java.util.List<IndexedGround> bucket = building.get(b);
                        if (bucket == null) {
                            bucket = new java.util.ArrayList<>(4);
                            building.set(b, bucket);
                        }
                        bucket.add(span);
                    }
                }
                buckets = new IndexedGround[bucketCount][];
                for (int i = 0; i < bucketCount; i++) {
                    java.util.List<IndexedGround> bucket = building.get(i);
                    if (bucket == null) {
                        buckets[i] = NO_GROUND;
                        continue;
                    }
                    IndexedGround[] sorted = bucket.toArray(NO_GROUND);
                    // Stable insertion sort with the tree's own comparator. Foothold.compareTo is a
                    // NON-TRANSITIVE partial order — TimSort (List.sort/Collections.sort on 32+
                    // elements) throws "comparison method violates its general contract" on it.
                    // The tree's findBelow only ever sorted tiny per-query lists, which land in
                    // TimSort's exception-free binary-insertion path; mirror that here per bucket.
                    insertionSort(sorted);
                    buckets[i] = sorted;
                }
            }
            // Stable for co-located walls: equal-progress hits keep the tree's first wall.
            Foothold[] wallsByX = walls.toArray(Foothold[]::new);
            Arrays.sort(wallsByX, Comparator.comparingInt(Foothold::getX1));
            return new FootholdCollisionIndex(byId, java.util.List.copyOf(walls), wallsByX,
                    java.util.List.copyOf(fromBelow),
                    minX, buckets, rowsByBucket, groundMinX, groundMaxX, groundMaxY);
        });
        LAST_COLLISION_INDEX.set(new CachedCollisionIndex(new WeakReference<>(tree), index));
        return index;
    }

    /*
     * The map's collidable vertical walls, from the shared per-tree collision index. Exposed so
     * graphgen can probe them without walking map.getFootholds().getAllFootholds() — the host
     * recollects a fresh LinkedList on every call, and the launch-boundary probes call this
     * thousands of times per bake.
     *
     * Deliberately NOT a ThreadLocal: a bake runs on the warmup pool's platform threads AND on
     * whatever thread called getGraph (bot ticks are one-virtual-thread-per-tick), so per-thread
     * state would rebuild per tick and strand stale per-map copies (see GCWorldGraph's warning).
     * The index is keyed by the FootholdTree instance, so a reloaded map gets a fresh one.
     */
    static java.util.List<Foothold> collidableWalls(MapleMap map) {
        return collisionIndex(map).collidableWalls();
    }

    private static void insertionSort(IndexedGround[] footholds) {
        for (int i = 1; i < footholds.length; i++) {
            IndexedGround key = footholds[i];
            int j = i - 1;
            while (j >= 0 && footholds[j].foothold().compareTo(key.foothold()) > 0) {
                footholds[j + 1] = footholds[j];
                j--;
            }
            footholds[j + 1] = key;
        }
    }

    /*
     * Bot-side drop-in for FootholdTree.findBelow: identical selection math (including
     * the original's trig-flavored slope interpolation and int truncation) over a per-column
     * bucket instead of a tree walk with per-query allocation and sorting. Graphgen and the
     * airborne integrator issue tens of millions of these probes on big maps.
     */
    static Foothold findBelowIndexed(MapleMap map, Point p) {
        if (map == null || map.getFootholds() == null) {
            return null;
        }
        FootholdCollisionIndex index = collisionIndex(map);
        if (index == UNINDEXABLE) {
            return map.getFootholds().findBelow(p); // stubbed tree — original query path
        }
        for (IndexedGround ground : index.groundBucketAt(p.x)) {
            if (ground.coversX(p.x) && ground.yAt(p.x) >= p.y) return ground.foothold();
        }
        return null;
    }

    /* Bot-side drop-in for MapleMap.getPointBelow (calcPointBelow), same math. */
    static Point pointBelowIndexed(MapleMap map, Point initial) {
        // No foothold tree at all: there is no ground to find. Return null rather than falling
        // through to map.getPointBelow(), which dereferences the same null tree
        // (MapleMap.calcPointBelow -> footholds.findBelow) and throws. Matches findBelowIndexed.
        if (map == null || map.getFootholds() == null) {
            return null;
        }
        FootholdCollisionIndex index = collisionIndex(map);
        if (index == UNINDEXABLE) {
            return map.getPointBelow(initial); // stubbed tree — original query path
        }
        for (IndexedGround ground : index.groundBucketAt(initial.x)) {
            if (!ground.coversX(initial.x)) continue;
            int y = ground.yAt(initial.x);
            if (y >= initial.y) return new Point(initial.x, y);
        }
        return null;
    }

    // Furthest walkable foothold directly ABOVE p within maxRise px — the up-teleport mirror of
    // findBelowIndexed / downLanding (there is no findAbove on the foothold tree). Ground buckets are
    // sorted ascending by y, so the first covering foothold whose y falls in [p.y - maxRise, p.y) is the
    // highest platform within range. Returns null (caller walks) if none, or when the tree is unindexable.
    static Point findGroundPointAbove(MapleMap map, Point p, int maxRise) {
        if (map == null || map.getFootholds() == null) {
            return null;
        }
        FootholdCollisionIndex index = collisionIndex(map);
        if (index == UNINDEXABLE) {
            return null;
        }
        int minY = p.y - maxRise;
        for (IndexedGround ground : index.groundBucketAt(p.x)) {
            if (!ground.coversX(p.x)) continue;
            int fy = ground.yAt(p.x);
            if (fy < p.y && fy >= minY) {
                return new Point(p.x, fy);
            }
        }
        return null;
    }

    private static AirCollision landingAtX(MapleMap map, FootholdCollisionIndex index,
                                           Point previousPos, Point nextPos, int x, double progress,
                                           Foothold downJumpSource) {
        int startY = previousPos.y;
        int yAtX = (int) Math.round(startY + (nextPos.y - startY) * progress);
        boolean allowTangent = x != previousPos.x;
        if (index == UNINDEXABLE) {
            AirCollision landing = landingAtUnindexedProbeY(map, startY, x, yAtX, progress, false);
            return landing.type() == AirCollisionType.LAND || !allowTangent ? landing
                    : landingAtUnindexedProbeY(map, startY, x, yAtX, progress, true);
        }

        if (downJumpSource != null) {
            // Slopes can cross, so bucket order is not necessarily height order at this X.
            Foothold first = null;
            int firstY = Integer.MAX_VALUE;
            for (IndexedGround ground : index.groundBucketAt(x)) {
                Foothold foothold = ground.foothold();
                if (!ground.coversX(x) || foothold == downJumpSource) continue;
                int y = downJumpFootholdY(foothold, x);
                if (y <= yAtX && y < firstY && (y > startY
                        || allowTangent && ground.crossesStartRow(map, previousPos, x, y, true))) {
                    first = foothold;
                    firstY = y;
                }
            }
            return first == null ? AirCollision.none()
                    : new AirCollision(AirCollisionType.LAND, new Point(x, firstY), first, progress);
        }

        // In bucket order, prefer the first floor below the starting height if the step reaches it.
        // The first floor at or below that height may instead catch a forward tangent, but never
        // a vertical drop from its own takeoff point. Both probes can share this one scan.
        Foothold tangent = null;
        int tangentY = startY;
        for (IndexedGround ground : index.groundBucketAt(x)) {
            if (!ground.coversX(x)) continue;
            int y = ground.yAt(x);
            if (y > startY) {
                if (y <= yAtX) return new AirCollision(AirCollisionType.LAND, new Point(x, y), ground.foothold(), progress);
                break;
            }
            if (allowTangent && ground.crossesStartRow(map, previousPos, x, y, false)) {
                tangent = ground.foothold();
                tangentY = y;
                allowTangent = false;
            }
        }
        return tangent == null ? AirCollision.none()
                : new AirCollision(AirCollisionType.LAND, new Point(x, tangentY), tangent, progress);
    }

    private static AirCollision landingAtUnindexedProbeY(MapleMap map, int startY, int x, int yAtX,
                                                          double progress, boolean requireTangentFloor) {
        Point probe = new Point(x, requireTangentFloor ? startY : startY + 1);
        Point floor = map.getPointBelow(probe);
        if (floor == null) {
            return AirCollision.none();
        }

        int minY = Math.min(startY, yAtX);
        int maxY = Math.max(startY, yAtX);
        if (floor.y < minY || floor.y > maxY) {
            return AirCollision.none();
        }
        if (requireTangentFloor && floor.y != startY) {
            return AirCollision.none();
        }

        Foothold foothold = map.getFootholds().findBelow(probe);
        if (foothold == null) {
            return AirCollision.none();
        }

        return new AirCollision(AirCollisionType.LAND, new Point(x, floor.y), foothold, progress);
    }

    private static AirCollision wallCollision(Foothold wall,
                                              Point previousPos,
                                              Point nextPos,
                                              boolean allowWalkableGroundEndpoint) {
        int wallX = wall.getX1();
        int startX = previousPos.x;
        int endX = nextPos.x;
        if (startX == endX) {
            return AirCollision.none();
        }

        double progress = (wallX - startX) / (double) (endX - startX);
        if (progress < 0.0 || progress > 1.0) {
            return AirCollision.none();
        }

        double yAtWall = previousPos.y + (nextPos.y - previousPos.y) * progress;
        int minY = Math.min(wall.getY1(), wall.getY2());
        int maxY = Math.max(wall.getY1(), wall.getY2());
        if (yAtWall < minY || yAtWall > maxY) {
            return AirCollision.none();
        }
        if (allowWalkableGroundEndpoint && isWalkableGroundWallEndpoint(yAtWall, minY, maxY)) {
            return AirCollision.none();
        }

        int dir = Integer.compare(endX, startX);
        // WZ walls have solid ground on their directed right-hand side. Starting on the face
        // only blocks entry into that side; leaving it or clearing a vertical end remains legal.
        if (progress == 0.0 && (dir != Integer.compare(wall.getY1(), wall.getY2())
                || (yAtWall == minY && nextPos.y < minY)
                || (yAtWall == maxY && nextPos.y > maxY))) {
            return AirCollision.none();
        }
        int safeX = wallX - dir;
        return new AirCollision(AirCollisionType.WALL,
                new Point(safeX, (int) Math.round(yAtWall)),
                wall,
                progress);
    }

    private static AirCollision ceilingCollision(Foothold foothold, Point previousPos, Point nextPos) {
        if (foothold.getY1() != foothold.getY2()) {
            return AirCollision.none();
        }

        int ceilingY = foothold.getY1();
        if (ceilingY > previousPos.y || ceilingY < nextPos.y) {
            return AirCollision.none();
        }

        double progress = (ceilingY - previousPos.y) / (double) (nextPos.y - previousPos.y);
        if (progress <= 0.0 || progress > 1.0) {
            return AirCollision.none();
        }

        double xAtCeiling = previousPos.x + (nextPos.x - previousPos.x) * progress;
        int minX = Math.min(foothold.getX1(), foothold.getX2());
        int maxX = Math.max(foothold.getX1(), foothold.getX2());
        if (xAtCeiling < minX || xAtCeiling > maxX) {
            return AirCollision.none();
        }

        return new AirCollision(
                AirCollisionType.CEILING,
                new Point((int) Math.round(xAtCeiling), ceilingY + 1),
                foothold,
                progress);
    }

    private static boolean isWalkableGroundWallEndpoint(double yAtWall, int minY, int maxY) {
        if (Math.abs(yAtWall - minY) < 0.001) {
            return true;
        }
        return Math.abs(yAtWall - maxY) < 0.001 && maxY - minY <= cfg.MAX_SLOPE_UP;
    }

    private static double landingGroundHSpeed(MapleMap map,
                                              Foothold foothold,
                                              double incomingDeltaX,
                                              double incomingDeltaY,
                                              BotMovementProfile profile) {
        double landingDeltaX = incomingDeltaX;
        if (foothold != null && !foothold.isWall() && foothold.slope() != 0.0) {
            double tangentX = foothold.getX2() - foothold.getX1();
            double tangentY = foothold.getY2() - foothold.getY1();
            double tangentLength = Math.hypot(tangentX, tangentY);
            if (tangentLength > 0.0) {
                double unitX = tangentX / tangentLength;
                double unitY = tangentY / tangentLength;
                double dot = incomingDeltaX * unitX + incomingDeltaY * unitY;
                landingDeltaX = unitX * dot;
            }
        }

        // Client landing rule (packet-verified at fs=1 AND fs=0.2 — logs/monitored-packets
        // -elnath-tricky-jumps-spd100v2.log, "monitored-packets - 100speedjumpmovement.log"):
        // touchdown HALVES the horizontal velocity (125 -> 62, -104 -> -52, 26 -> 13, 9 -> 4);
        // the walk/glide regime then takes over from that seed. (Counter-strafe landings zero
        // it outright — handled by the caller, which knows the input state.)
        landingDeltaX *= 0.5;

        double maxDeltaPerTick = Math.max(1.0, walkStep(map, profile));
        landingDeltaX = Math.clamp(landingDeltaX, -maxDeltaPerTick, maxDeltaPerTick);
        return groundHSpeedFromTickDelta(map, landingDeltaX, profile);
    }

    private static double groundHSpeedFromTickDelta(MapleMap map, double deltaXPerTick, BotMovementProfile profile) {
        double stepsPerTick = Math.max(1.0, cfg.TICK_MS / CLIENT_GROUND_STEP_MS);
        return Math.clamp(deltaXPerTick / stepsPerTick, -maxHSpeedPerClientStep(profile), maxHSpeedPerClientStep(profile));
    }

    private static double tickDeltaFromGroundHSpeed(MapleMap map, double groundHSpeed, BotMovementProfile profile) {
        double stepsPerTick = Math.max(1.0, cfg.TICK_MS / CLIENT_GROUND_STEP_MS);
        double clampedHSpeed = Math.clamp(groundHSpeed, -maxHSpeedPerClientStep(profile), maxHSpeedPerClientStep(profile));
        return clampedHSpeed * stepsPerTick;
    }

    private static RopeGrabResult simulateRopeGrabCore(MapleMap map,
                                                       Point from,
                                                       float initialVelY,
                                                       int stepX,
                                                       Rope targetRope,
                                                       long landingGraceMs) {
        if (targetRope == null) {
            return null;
        }

        float velocityY = initialVelY;
        double physX = from.x;
        double physY = from.y;
        long remainingLandingGraceMs = Math.max(0L, landingGraceMs);
        final float gravity = gravityPerTick();
        final float maxFall = maxFallPerTick();
        final int floorY = mapFloorY(map);
        var index = collisionIndex(map);
        boolean hasTerrain = map != null && map.getFootholds() != null;
        Point bounds = hasTerrain ? mapXBounds(map, index) : null;

        Point current = new Point();
        Point next = new Point();
        for (int tick = 0; tick < FALL_SIM_TICK_CAP; tick++) {
            current.setLocation((int) Math.round(physX), (int) Math.round(physY));

            if (remainingLandingGraceMs > 0L) {
                remainingLandingGraceMs = Math.max(0L, remainingLandingGraceMs - cfg.TICK_MS);
            }

            physX += stepX;
            physY += velocityY + 0.5f * gravity;
            velocityY = Math.min(velocityY + gravity, maxFall);

            next.setLocation((int) Math.round(physX), (int) Math.round(physY));
            Point start = clampStepX(current, bounds);
            Point end = clampStepX(next, bounds);
            AirCollision collision = hasTerrain ? resolveAirCollision(map, index, start, end, end != next) : AirCollision.none();
            boolean lands = collision.type() == AirCollisionType.LAND
                    && (remainingLandingGraceMs == 0L || forbidFallDownLanding(collision));
            double limit = ropeGrabLimit(collision, lands, start, end);
            double hit = ropeGrabProgress(index, bounds, start, end, targetRope, limit);
            if (hit < limit) {
                return new RopeGrabResult(new Point(targetRope.x(), ropeGrabY(start, end, hit)), tick + (hit > 0 ? 1 : 0));
            }
            if (collision.type() == AirCollisionType.WALL) {
                physX = collision.point().x;
                physY = collision.point().y;
                stepX = 0;
                continue;
            }
            if (collision.type() == AirCollisionType.CEILING) {
                physX = collision.point().x;
                physY = collision.point().y;
                velocityY = 0f;
                continue;
            }
            if (lands || next.y > floorY) return null;
        }

        return null;
    }

    private static Point simulateRopeGrab(MapleMap map,
                                          Point from,
                                          float initialVelY,
                                          int stepX,
                                          Rope targetRope,
                                          long landingGraceMs) {
        RopeGrabResult result = simulateRopeGrabCore(map, from, initialVelY, stepX, targetRope, landingGraceMs);
        return result != null ? result.point() : null;
    }

    private static int estimateRopeGrabTimeMs(MapleMap map,
                                              Point from,
                                              float initialVelY,
                                              int stepX,
                                              Rope targetRope,
                                              long landingGraceMs) {
        RopeGrabResult result = simulateRopeGrabCore(map, from, initialVelY, stepX, targetRope, landingGraceMs);
        return result != null ? result.ticks() * cfg.TICK_MS : Integer.MAX_VALUE;
    }

    private static double ropeGrabLimit(AirCollision collision, boolean lands, Point start, Point end) {
        return switch (collision.type()) {
            case WALL -> collision.foothold() == null ? 1.0 : collision.progress(); // map bound at the clamped endpoint
            case CEILING -> collision.progress();
            case LAND -> {
                if (!lands) yield Double.POSITIVE_INFINITY;
                // A vertical ground probe reports the whole step; the floor can be crossed earlier.
                yield start.x == end.x && end.y > start.y
                        ? (collision.point().y - start.y) / (double) (end.y - start.y) : collision.progress();
            }
            case NONE -> Double.POSITIVE_INFINITY;
        };
    }

    /** First entry into the grip rectangle along one flight step, shared by baking and movement. */
    private static double ropeGrabProgress(FootholdCollisionIndex index, Point bounds, Point from, Point to,
                                          Rope rope, double before) {
        int x = rope.x();
        int left = x - cfg.ROPE_GRAB_X;
        int right = x + cfg.ROPE_GRAB_X;
        int top = firstClimbableY(rope);
        int bottom = rope.bottomY();
        if ((bounds != null && (x < bounds.x || x > bounds.y))
                || Math.max(from.x, to.x) < left || Math.min(from.x, to.x) > right
                || Math.max(from.y, to.y) < top || Math.min(from.y, to.y) > bottom) {
            return Double.POSITIVE_INFINITY;
        }

        // Clip the step's [0, 1] progress interval against each axis of the grip rectangle.
        double enter = 0.0;
        double exit = 1.0;
        int dx = to.x - from.x;
        int dy = to.y - from.y;
        if (dx != 0) {
            enter = Math.max(enter, ((dx > 0 ? left : right) - from.x) / (double) dx);
            exit = Math.min(exit, ((dx > 0 ? right : left) - from.x) / (double) dx);
        }
        if (dy != 0) {
            enter = Math.max(enter, ((dy > 0 ? top : bottom) - from.y) / (double) dy);
            exit = Math.min(exit, ((dy > 0 ? bottom : top) - from.y) / (double) dy);
        }
        if (enter > exit || enter >= before) return Double.POSITIVE_INFINITY;

        int gripX = (int) Math.round(from.x + dx * enter);
        // Being within arm's reach cannot pull a bot sideways through a solid wall.
        if (gripX != x && !index.collidableWalls().isEmpty()) {
            int y = ropeGrabY(from, to, enter);
            if (findWallCollision(index, new Point(gripX, y), new Point(x, y), false).type() == AirCollisionType.WALL) {
                return Double.POSITIVE_INFINITY;
            }
        }
        return enter;
    }

    private static int ropeGrabY(Point from, Point to, double progress) {
        return (int) Math.round(from.y + (to.y - from.y) * progress);
    }

    static JumpLanding simulateLanding(MapleMap map, Point from, float initialVelY,
                                       int stepX, Foothold downJumpSource) {
        return simulateLanding(map, from, initialVelY, stepX, downJumpSource, null);
    }

    private static JumpLanding simulateLanding(MapleMap map, Point from, float initialVelY,
                                               double stepX, Foothold downJumpSource, BotMovementProfile brakeProfile) {
        float velocityY = initialVelY;
        int brakeDir = brakeProfile == null ? 0 : -(int) Math.signum(stepX);
        double physX = from.x;
        double physY = from.y;
        int previousIntY = from.y;
        final float gravity = gravityPerTick();
        final float maxFall = maxFallPerTick();
        final int floorY = mapFloorY(map);
        var index = collisionIndex(map);
        boolean hasTerrain = map != null && map.getFootholds() != null;
        Point bounds = hasTerrain ? mapXBounds(map, index) : null;

        Point previousPoint = new Point();
        Point nextPoint = new Point();
        for (int tick = 0; tick < FALL_SIM_TICK_CAP; tick++) {
            if (brakeDir != 0) stepX = steeredAirStep(map, brakeProfile, stepX, brakeDir);
            previousPoint.setLocation((int) Math.round(physX), previousIntY);
            physX += stepX;
            physY += velocityY + 0.5f * gravity;
            velocityY = Math.min(velocityY + gravity, maxFall);

            int x = (int) Math.round(physX);
            int intY = (int) Math.round(physY);
            nextPoint.setLocation(x, intY);
            Point end = clampStepX(nextPoint, bounds);
            AirCollision collision = hasTerrain
                    ? resolveAirCollision(map, index, clampStepX(previousPoint, bounds), end, end != nextPoint, downJumpSource)
                    : AirCollision.none();
            if (collision.type() == AirCollisionType.WALL) {
                physX = collision.point().x;
                physY = collision.point().y;
                stepX = 0;
                brakeDir = 0;
                previousIntY = collision.point().y;
                continue;
            }
            if (collision.type() == AirCollisionType.CEILING) {
                physX = collision.point().x;
                physY = collision.point().y;
                velocityY = 0f;
                previousIntY = collision.point().y;
                continue;
            }
            if (collision.type() == AirCollisionType.LAND) {
                return new JumpLanding(collision.point(), collision.foothold(),
                        nextPoint.x - previousPoint.x, nextPoint.y - previousPoint.y, tick + 1);
            }

            if (intY > floorY) {
                return null; // fell past the map floor — no foothold exists below
            }
            previousIntY = intY;
        }

        return null;
    }

    private static int estimateLandingTimeMs(MapleMap map,
                                             Point from,
                                             float initialVelY,
                                             int stepX) {
        JumpLanding landing = simulateLanding(map, from, initialVelY, stepX, null);
        return landing != null ? landing.timeMs() : Integer.MAX_VALUE;
    }
}
