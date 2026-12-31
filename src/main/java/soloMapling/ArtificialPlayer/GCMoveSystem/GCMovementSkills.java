package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.constants.game.CharacterStance;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.FieldLimit;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.CrimsonwoodPQBot;

import java.awt.Point;

// Adapted from GreenCatMS bot movement-skill packets (NutNNut). Credit: NutNNut.
/*
 * Movement-skill locomotion for grinding bots: mage Teleport (blink) and Hermit/Night-Lord Flash Jump
 * (air dash). Picks a foothold landing, moves the bot there, and broadcasts the v83 MOVE_PLAYER fragments
 * that make observers SEE the blink/dash. This is the "GCMovementAdvanced" layer the audit named: the RE'd
 * constants and the client-verified fragment byte layouts come from GreenCatMS's reverse-engineering (see
 * Documents/Fable "Fable Handoff - 2026-07-06 GreenCatMS Fluid Combat & Movement-Skill Extraction.md").
 *
 * Our bots are ephemeral decoration, so there are NO MP/meso gates and no skill-tree checks — MovementStyle-
 * Policy decides who blinks/dashes by job, and this just does it. Teleport is modelled at max range (150)
 * always. The admired "mage AoEs then teleports to the next pack" look is emergent: the grind brain fires,
 * then routes its next approach leg through here.
 *
 * UNTESTED: the exact fragment byte layout is what renders the blink/dash on observing clients, and a
 * mismatched fragment/animation byte can CRASH observers. Live-test one mage + one hermit on an observed
 * map before scaling.
 *
 * Teleport is an instant blink (correct — a real teleport has no arc): it warps the bot and broadcasts the
 * cmd4/3/0 fragments here. Flash jump is NOT instant — it launches a real directional jump and arms
 * pendingFlashJump; the airborne integrator (BotPhysicsEngine.stepAirborne) injects the (±550,-350) dash
 * impulse at the apex and BotMovementManager.tickAirborne broadcasts the type-6 "fj" frame, so the physics
 * engine carries a genuine arc to a natural landing (faithful GreenCatMS behavior). Ours on top: the dash
 * is TIERED — flashJumpScale = level cap (FlashJumpTiers: young Hermit 0.75, NL/Hermit-100+ full) x
 * platform fit (largest arc whose travel fits the remaining ledge run), so small platforms get a visibly
 * short dash instead of an off-the-edge overshoot.
 */
final class GCMovementSkills {
    private GCMovementSkills() {
    }

    // RE'd client constants (GreenCatMS packet captures).
    static final int TELEPORT_RANGE_PX = 150;    // max blink distance; bots always modelled at max
    static final int TELEPORT_Y_SNAP_PX = 75;    // horizontal-blink vertical snap band
    static final int FLASH_JUMP_Y_SNAP_PX = 90;  // a dash tolerates a bit more height change than a blink

    // Ours (tier/fit layer): dash tiers. FJ_TRAVEL_PX = expected total ground covered per scale (launch
    // drift + dash), derived from the physics constants — calibrate with !gcmove fj before trusting the
    // numbers hard. Per jump we pick the LARGEST tier that (a) is within the bot's level cap
    // (FlashJumpTiers) and (b) fits the remaining platform run, so a Night Lord uses the full dash on a
    // long ledge and automatically downshifts on a small platform instead of dashing off the edge.
    static final float[] FJ_SCALES = {1.0f, 0.75f, 0.55f};
    static final int[] FJ_TRAVEL_PX = {340, 240, 160};
    private static final int FJ_LAND_MARGIN_PX = 40; // keep the landing this far inside the ledge end
    private static final int MOVE_DURATION_MS = 50; // per-fragment duration (matches the driver's broadcast tick)

    // v83 MovePath fragment command bytes.
    private static final byte CMD_ABSOLUTE = 0;
    private static final byte CMD_TELEPORT_DISAPPEAR = 3; // at destination
    private static final byte CMD_TELEPORT_APPEAR = 4;    // at origin

    // ── Teleport (mage blink) ─────────────────────────────────────────────────

    /**
     * Where a blink toward (targetX, targetY) from {@code origin} would land, or null.
     *
     * <p>The SINGLE source of the blink's landing rule: the executor lands where this answers, and
     * the navigation graph bakes its TELEPORT edges from it, so a planned blink and a fired blink
     * can never disagree. That split is not theoretical - when the graph probed "nearest platform
     * above" on its own while this method chose an axis from |dx| vs |dy|, a plan reaching a row
     * fired a blink that landed 34px lower and the bot stalled under a goal it could no longer
     * reach.
     *
     * <p>Axis rule: the larger delta picks the axis (a player blinks the way the key points), so a
     * mostly-vertical target resolves vertically and a mostly-horizontal one horizontally. A
     * straight-up blink takes the first platform above; a straight-down one the deepest LIVABLE
     * platform in range (never into a basin the bot cannot leave).
     *
     * <p>{@code capabilities} only matters for the downward case (the livability filter). Callers
     * that bake must pass the same value the executor will use for that body, or an edge can be
     * baked with one landing and fired with another.
     */
    static Point landingToward(MapleMap map, Point origin, int targetX, int targetY,
                               BotMovementProfile profile, BotMovementCapabilities capabilities) {
        if (map == null || origin == null) {
            return null;
        }
        int dx = targetX - origin.x;
        int dy = targetY - origin.y;
        if (Math.abs(dx) >= Math.abs(dy)) {
            return horizontalTeleportLanding(map, origin, dx >= 0 ? 1 : -1);
        }
        if (dy > 0) {
            return downLanding(map, origin, profile, capabilities);
        }
        return upTeleportLanding(map, origin);
    }

    // Blink toward (targetX, targetY): pick a same-region landing up to TELEPORT_RANGE_PX toward the target,
    // warp the bot there, and broadcast the blink. Returns false (caller walks) if nothing valid is in range.
    static boolean execTeleport(BotMovementState st, Character bot, int targetX, int targetY) {
        return execTeleport(st, bot, targetX, targetY, null, -1);
    }

    static boolean execTeleport(BotMovementState st, Character bot, int targetX, int targetY,
                                 BotNavigationGraph graph, int destinationRegion) {
        MapleMap map = bot.getMap();
        if (!mapAllowsTeleport(map)) {
            return false;
        }
        Point origin = bot.getPosition();
        if (origin == null) {
            return false;
        }
        // Mirrors execFlashJump: refuse while airborne or on a rope/ladder. A bot part-way up a
        // ladder that blinks at a mob above it (the vertical farY case) warps straight off the
        // ladder to the mob - the "teleported to the monster while climbing" glitch. Callers fall
        // back to walking, which finishes the climb first.
        if (st.inAir || st.climbing) {
            return false;
        }
        BotMovementCapabilities capabilities = BotMovementCapabilities.of(bot);
        // A graph-guided descent is a vertical cast even from a few pixels off the anchor.
        Point dest = graph != null ? downLanding(map, origin, st.movementProfile, capabilities)
                : landingToward(map, origin, targetX, targetY, st.movementProfile, capabilities);
        if (dest == null || (dest.x == origin.x && dest.y == origin.y)) {
            return false;
        }
        if (graph != null && graph.findRegionId(map, dest) != destinationRegion) {
            return false;
        }
        // A walk or braking pose can still face the old way after face() changes facingDir.
        boolean wasLeft = CharacterStance.isFacingLeft(BotPhysicsEngine.resolveStance(st));
        boolean blinkLeft = dest.x == origin.x ? wasLeft : dest.x < origin.x;
        st.facingDir = blinkLeft ? -1 : 1;
        long attackUntilMs = st.attackMovementLockUntilMs;
        BotPhysicsEngine.teleportTo(st, bot, dest);
        BotMovementManager.resetEntryStateAfterTeleport(st);
        st.attackMovementLockUntilMs = attackUntilMs; // a skill blink does not cancel the attack animation
        if (ObserverTracker.isActiveMap(map)) {
            int stance = dest.y > origin.y + 8 ? proneStance(st.facingDir) : standStance(st.facingDir);
            BotMovementManager.broadcastRawMovement(bot, teleportPath(map, origin, dest, stance, blinkLeft != wasLeft));
        }
        return true;
    }

    // ── Flash Jump (thief air dash) ───────────────────────────────────────────

    // scaleCap = the bot's level-tier dash cap (FlashJumpTiers via the caller); the platform fit below
    // may downshift under it, never over it.
    static boolean execFlashJump(BotMovementState st, Character bot, int targetX, float scaleCap) {
        MapleMap map = bot.getMap();
        if (map == null) {
            return false;
        }
        Point origin = bot.getPosition();
        if (origin == null || st.inAir || st.climbing || MovementClock.nowMs() < st.attackMovementLockUntilMs) {
            return false; // no position, or already airborne/on a rope — don't stack a dash
        }
        int dir = targetX >= origin.x ? 1 : -1;
        // Pick the largest dash that fits the platform (and the level cap). We do NOT warp to a landing
        // point — the airborne integrator lands the bot naturally; the fit just guarantees the chosen arc
        // has ledge to land on (we intentionally skip GreenCatMS's nav-graph landing sim). Fall-off-map
        // recovery backstops any residual overshoot.
        float scale = fitScale(map, origin, dir, scaleCap);
        if (scale <= 0f) {
            return false; // no arc fits the remaining run — caller walks (or uses the plain engage hop)
        }
        // Launch a real directional jump toward the target, then arm the dash. stepAirborne injects the
        // scaled impulse at the trigger point (apex for scale 1, part-way up for smaller); tickAirborne
        // broadcasts the type-6 "fj" frame; the physics engine carries the arc to a natural landing.
        // Faithful GreenCatMS flash jump — NOT an instant snap.
        BotMovementManager.initiateJump(st, bot, targetX - origin.x);
        st.flashJumpScale = scale;
        st.pendingFlashJump = true;
        return true;
    }

    // Dev/calibration only (the !gcmove fj hook): fire a dash at an exact scale, bypassing the level cap
    // and the platform fit, so real travel distances can be measured against FJ_TRAVEL_PX.
    static boolean execFlashJumpForced(BotMovementState st, Character bot, int dir, float scale) {
        Point origin = bot.getPosition();
        if (bot.getMap() == null || origin == null || st.inAir || st.climbing
                || MovementClock.nowMs() < st.attackMovementLockUntilMs) {
            return false;
        }
        BotMovementManager.initiateJump(st, bot, dir >= 0 ? 1 : -1);
        st.flashJumpScale = Math.max(0.2f, Math.min(scale, 1f));
        st.pendingFlashJump = true;
        return true;
    }

    // The largest tier scale <= cap whose expected travel fits the platform. Primary gate: the remaining
    // same-ledge run toward dir (the dash lands back on the launch ledge, so run bounds the safe travel).
    // When the nav graph can't place the bot (region unknown), fall back to probing for same-level ground
    // around each tier's landing distance. 0 = nothing fits.
    private static float fitScale(MapleMap map, Point origin, int dir, float cap) {
        int run = sameLedgeRun(map, origin, dir);
        for (int i = 0; i < FJ_SCALES.length; i++) {
            if (FJ_SCALES[i] > cap + 0.001f) {
                continue; // above this bot's level tier
            }
            int travel = FJ_TRAVEL_PX[i];
            if (run >= 0) {
                if (run - FJ_LAND_MARGIN_PX >= travel) {
                    return FJ_SCALES[i];
                }
            } else if (landingProbe(map, origin, dir, travel) != null) {
                return FJ_SCALES[i];
            }
        }
        return 0f;
    }

    // Walkable distance from origin to the end of the bot's own ledge in `dir`, or -1 when the graph
    // has no region for the spot (unbaked / mid-air origin). Grinding bots always run on a baked map
    // (SpotFinder.profile bakes it), so -1 is the rare fallback path, not the norm.
    private static int sameLedgeRun(MapleMap map, Point origin, int dir) {
        int region = GCMovement.regionIdAt(map, origin.x, origin.y);
        if (region < 0) {
            return -1;
        }
        for (GCMovement.Ledge l : GCMovement.walkableLedges(map)) {
            if (l.regionId() == region) {
                return dir > 0 ? l.maxX() - origin.x : origin.x - l.minX();
            }
        }
        return -1;
    }

    // Same-level ground within a small window inward of the expected landing distance (fallback fit
    // check when the ledge run is unknown).
    private static Point landingProbe(MapleMap map, Point origin, int dir, int travel) {
        for (int reach = travel; reach >= travel - 60; reach -= 20) {
            Point g = GCMovement.groundPointBelow(map, origin.x + dir * reach, origin.y - 4);
            if (g != null && Math.abs(g.y - origin.y) <= FLASH_JUMP_Y_SNAP_PX) {
                return g;
            }
        }
        return null;
    }

    // ── Landing math (foothold-only; ported concept from BotPhysicsEngine.teleportLanding) ──
    // Package-visible: the dead-pit guard reuses the SAME landing math as an escape probe, so the
    // verdict and the executor can never disagree about where a blink ends up.

    // Nearest same-level (±TELEPORT_Y_SNAP_PX) foothold up to TELEPORT_RANGE_PX toward `dir`,
    // stepping the reach inward if the full-range spot is off the ledge (keeps the blink on the
    // bot's own platform instead of into a gap).
    static Point horizontalTeleportLanding(MapleMap map, Point origin, int dir) {
        int top = origin.y - (map.getId() == CrimsonwoodPQBot.MAGE_TRIAL ? TELEPORT_Y_SNAP_PX : 4);
        for (int reach = TELEPORT_RANGE_PX; reach >= 40; reach -= 25) {
            int tx = origin.x + dir * reach;
            Point g = GCMovement.groundPointBelow(map, tx, top);
            if (g != null && Math.abs(g.y - origin.y) <= TELEPORT_Y_SNAP_PX) {
                return g;
            }
        }
        return null;
    }

    // Furthest platform within range directly above (mirror of downLanding). No foothold-tree "findAbove"
    // exists, so this goes through the bucket-index scan added to BotPhysicsEngine. Null -> caller walks.
    static Point upTeleportLanding(MapleMap map, Point origin) {
        return BotPhysicsEngine.findGroundPointAbove(map, origin, TELEPORT_RANGE_PX);
    }

    static boolean mapAllowsTeleport(MapleMap map) {
        return map != null && !FieldLimit.MOVEMENTSKILLS.check(map.getFieldLimit());
    }

    // A Down+Jump map restriction does not disable the mage's separate movement skill.
    static boolean needsDownwardTeleportEdges(MapleMap map) {
        return mapAllowsTeleport(map) && !map.isSwim() && !BotPhysicsEngine.mapAllowsDownJump(map);
    }

    // A strict downward search: a ground-snap probe can return the source FH itself.
    static Point downTeleportLanding(MapleMap map, Point origin) {
        return BotPhysicsEngine.deepestGroundBelow(map, origin, origin.y + TELEPORT_RANGE_PX);
    }

    // The executor's blink-down landing: the deepest platform in range may be a basin floor the bot
    // can never leave (no real exit), so walk the ladder back UP to the deepest LIVABLE platform
    // still within blink range under THIS bot's own movement profile / class abilities — or give up
    // the blink entirely: never into a one-way trap, and never past the range contract.
    private static Point downLanding(MapleMap map, Point origin, BotMovementProfile profile,
                                     BotMovementCapabilities capabilities) {
        Point best = downTeleportLanding(map, origin);
        while (best != null && !DeadPitGuard.isLivableLanding(map, best, profile, capabilities)) {
            best = BotPhysicsEngine.deepestGroundBelow(map, origin, best.y - 1);
        }
        return best;
    }

    // ── Broadcast (client-verified fragment layouts; see the Fable handoff doc Appendix A) ──

    // Recovery cuts use just the blink: cmd4 at origin, cmd3 at destination, cmd0 to settle.
    static byte[] teleportPath(MapleMap map, Point origin, Point dest, int stance) {
        return teleportPath(map, origin, dest, stance, false);
    }

    // Both blink fragments have zero duration. On a reversal, show the turn for one frame at takeoff.
    private static byte[] teleportPath(MapleMap map, Point origin, Point dest, int stance, boolean turn) {
        byte[] data = new byte[1 + (turn ? 14 : 0) + 10 + 10 + 14];
        int i = 0;
        data[i++] = (byte) (turn ? 4 : 3);
        int originFh = footholdIdAt(map, origin);
        if (turn) {
            i = putAbsoluteFrag(data, i, origin.x, origin.y, 0, 0, originFh, stance, MOVE_DURATION_MS);
        }
        i = putTeleportFrag(data, i, CMD_TELEPORT_APPEAR, origin.x, origin.y, originFh, stance);
        i = putTeleportFrag(data, i, CMD_TELEPORT_DISAPPEAR, dest.x, dest.y, 0, stance); // mid-air: fh 0
        putAbsoluteFrag(data, i, dest.x, dest.y, 0, 0, footholdIdAt(map, dest), stance, MOVE_DURATION_MS);
        return data;
    }

    /*
     * Render a position CUT the driver did with teleportTo (grind anchor return, wedge repair,
     * companion position repair) — moves the bot did for recovery reasons, which historically went
     * out as a single absolute cmd-0 fragment and so arrived at observers as a silent sprite jump.
     *
     * Reuses the mage blink's disappear/appear fragments so the client plays a puff at the origin
     * and a reappear at the destination instead. Falls back to the driver's plain broadcast for a
     * sub-frame cut (see TeleportCutPolicy). Callers must have already moved the bot to `dest`.
     */
    static void teleportCut(BotMovementState st, Character bot, Point origin, Point dest) {
        if (bot == null || bot.getMap() == null) {
            return;
        }
        int hdir = (origin != null && dest != null && dest.x < origin.x) ? -1 : 1;
        int stance = (origin != null && dest != null && dest.y > origin.y + 8)
                ? proneStance(hdir)
                : standStance(hdir);
        BotMovementManager.broadcastRawMovement(bot, teleportPath(bot.getMap(), origin, dest, stance));
        // Re-seed the driver's dedup snapshot from the rendered pose, or its next plain broadcast
        // compares against pre-cut coords and re-emits the same position as a second jump.
        if (st != null) {
            BotMovementManager.invalidateBroadcastSnapshot(st);
        }
    }

    // cmd 0 absolute: x,y,velX,velY,fh,stance,duration (same layout as sendMovementPacket's single fragment).
    private static int putAbsoluteFrag(byte[] d, int i, int x, int y, int velX, int velY, int fh, int stance, int durMs) {
        d[i++] = CMD_ABSOLUTE;
        i = putShort(d, i, x);
        i = putShort(d, i, y);
        i = putShort(d, i, velX);
        i = putShort(d, i, velY);
        i = putShort(d, i, fh);
        d[i++] = (byte) stance;
        return putShort(d, i, durMs);
    }

    // cmd 3/4: authored for the v83 CLIENT decode — x,y,fh,stance,elapse(=0 blink) — NOT the server parse
    // layout (x,y,xwobble,ywobble,stance). Wrong layout makes observers read elapse=stance<<8 and the frame
    // lingers ~1s. See the Fable handoff doc / GreenCatMS kb_bot_movement_skills_teleport_flashjump.
    private static int putTeleportFrag(byte[] d, int i, byte cmd, int x, int y, int fh, int stance) {
        d[i++] = cmd;
        i = putShort(d, i, x);
        i = putShort(d, i, y);
        i = putShort(d, i, fh);
        d[i++] = (byte) stance;
        return putShort(d, i, 0); // elapse = 0
    }

    private static int putShort(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >> 8) & 0xFF);
        return i + 2;
    }

    private static int footholdIdAt(MapleMap map, Point p) {
        Foothold fh = BotPhysicsEngine.findGroundFoothold(map, p);
        return fh != null ? fh.getId() : 0;
    }

    private static int standStance(int dir) {
        return dir < 0 ? CharacterStance.STAND_LEFT_STANCE : CharacterStance.STAND_RIGHT_STANCE;
    }

    private static int proneStance(int dir) {
        return dir < 0 ? CharacterStance.PRONE_LEFT_STANCE : CharacterStance.PRONE_RIGHT_STANCE;
    }
}
