package soloMapling.ArtificialPlayer.BotMovementSystem;

import org.gms.client.Character;
import org.gms.constants.game.CharacterStance;
import org.gms.net.packet.InPacket;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.Portal;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementPacket;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.SingleMoveCommand;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementRecording;
import soloMapling.ArtificialPlayer.BotMovementSystem.NavigationSystem.MapGraph;
import soloMapling.ArtificialPlayer.BotMovementSystem.NavigationSystem.NavigationElement;
import soloMapling.ArtificialPlayer.BotMovementSystem.NavigationSystem.PathFinder;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.GCMoveSystem.LodCounts;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import org.gms.util.PacketCreator;
import org.gms.exception.EmptyMovementException;

import org.gms.server.maps.MapleMap;

import java.awt.*;
import java.util.Collections;
import java.util.Map;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;

import static java.lang.Math.abs;
import static org.gms.net.server.channel.handlers.AbstractMovementPacketHandler.updatePositionBot;
import static soloMapling.ArtificialPlayer.BotLogic.isPointNear;
import static soloMapling.ArtificialPlayer.BotMovementSystem.InPacketReader.getMovementRecording;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementPacketConstructor.createArtificialStopPacket;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementPacketConstructor.createFallDownPacket;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementPacketConstructor.createIdleStandlingPacket;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementPacketConstructor.createSitPacket;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementPacketConstructor.createUnsitPacket;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementPacketConstructor.deconstructMovementInPacket;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementPacketConstructor.modifyMovementPacketWithOffset;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.IDLE_LEFT;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.IDLE_RIGHT;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.JUMP_LEFT;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.JUMP_RIGHT;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.MOVING_LEFT;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.MOVING_RIGHT;
//import static soloMapling.ArtificialPlayer.BotMovementSystem.NavigationSystem.PathFinderbeta.getXYCoordsFromPacket;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.SIT_LEFT;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.StanceValues.SIT_RIGHT;
import static soloMapling.ArtificialPlayer.BotHelpers.isBot;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.SingleMoveCommand.getConvertedStanceDirection;
import static soloMapling.ArtificialPlayer.BotMovementSystem.NavigationSystem.PathFinder.createPath;
import static soloMapling.ArtificialPlayer.BotMovementSystem.NavigationSystem.PathFinder.getNavElements;
import static soloMapling.ArtificialPlayer.BotCommandsPack.WarpCommands.botWarpMapOnPortal;
import static soloMapling.DebugUtilities.debugprint;

public class MovementCommands {

    private static boolean isBotMovementInterrupted(Character fakechar) {
        MovementLock lock = movementLocks.get(fakechar);
        return fakechar.isAwayFromWorld() || (lock != null && lock.interrupted);
    }


    private static boolean isStanding(Character fakechar) {
        byte stance = (byte) fakechar.getStance();
        return stance == IDLE_RIGHT || stance == IDLE_LEFT;
    }

    private static boolean isWalking(Character fakechar) {
        byte stance = (byte) fakechar.getStance();
        return stance == MOVING_RIGHT || stance == MOVING_LEFT;
    }

    /**
     * Whether a recorded replay that ended on this stance leaves the bot AIRBORNE. Only the jump poses
     * qualify: a walk end is stopped by {@link #injectArtificialStopPacket} and a stand end needs
     * nothing. Pure so it is pinned by a unit test without a {@code Character} (the same
     * cannot-construct-MapleMap constraint the movement tests document).
     */
    static boolean endsAirborne(byte stance) {
        return stance == JUMP_RIGHT || stance == JUMP_LEFT;
    }

    private static boolean isJumping(Character fakechar) {
        byte stance = (byte) fakechar.getStance();
        return stance == JUMP_RIGHT || stance == JUMP_LEFT;
    }

    private static boolean isMidair(Character fakechar) {
        return fakechar.getFh() == fakechar.getPosition().y;
    }

    public static boolean facingLeft(Character fakechar) {
        switch (fakechar.getStance()) {
            case MOVING_LEFT, JUMP_LEFT, IDLE_LEFT -> {
                return true;
            }
        }
        return false;
    }

    /**
     * Callback that runs periodically during movement playback.
     * Return {@code true} to signal the movement loop should stop (bot reacted and stopped).
     * Return {@code false} to keep walking.
     */
    @FunctionalInterface
    public interface MidMovementCheck {
        boolean check(Character bot);
    }

    private static final int AWARENESS_CHECK_INTERVAL = 5; // check every N packets

    public static boolean BotMoveStreamHelper(MovementRecording mvr, Character fakechar,
                                           boolean useOffset, Point stopPoint) {
        return BotMoveStreamHelper(mvr, fakechar, useOffset, stopPoint, null);
    }

    public static boolean BotMoveStreamHelper(MovementRecording mvr, Character fakechar,
                                           boolean useOffset, Point stopPoint,
                                           MidMovementCheck midCheck) {
        if (!tryAcquireMovementLock(fakechar)) return true;
        try {
            return replayUnlocked(mvr, fakechar, useOffset, stopPoint, midCheck);
        } finally {
            releaseMovementLock(fakechar);
        }
    }

    private static boolean replayUnlocked(MovementRecording mvr, Character fakechar,
                                          boolean useOffset, Point stopPoint,
                                          MidMovementCheck midCheck) {
        List<MovementPacket> fullRecording = mvr.getMovementPacketList();
        fullInPacket:
        for (int i = 0; i < fullRecording.size(); i++) {
            if (isBotMovementInterrupted(fakechar)) {
                clearBotMovementInterrupt(fakechar);
                injectArtificialStopPacket(fakechar);
                return true;
            }

            // A mob debuff that pins the bot (STUN/SEDUCE) stops the replay too: a frozen bot must not
            // finish walking a recorded path. Same rule the driver ticks honour (GCMovementDriver /
            // GrindBrain); the replay engine just had no eyes on the debuff state. First-in-loop so a
            // debuff that lands mid-replay cuts the rest of the path.
            BotDebuffState replayStatus = BotDebuffState.of(fakechar);
            if (replayStatus != null && replayStatus.isFrozen()) {
                injectArtificialStopPacket(fakechar);
                return true;
            }

            MovementPacket mvp = fullRecording.get(i); // Current element

            InPacket packet = mvp.getPacket();
            InPacket packetCopy = packet.copy();

            if (useOffset) {
                packet = modifyMovementPacketWithOffset(packet, fakechar);
            }

            BotMove(packet, fakechar);

            if (stopPoint != null) {
                if (checkIfCharNearPosInPacket(packetCopy, stopPoint)) {
                    injectArtificialStopPacket(fakechar);
                    break fullInPacket;
                }
            }

            // Mid-movement awareness check — runs every N packets, not every packet
            if (midCheck != null && i > 0 && i % AWARENESS_CHECK_INTERVAL == 0) {
                if (midCheck.check(fakechar)) {
                    return true; // callback triggered a stop
                }
            }

            MovementPacket nextMvp = (i + 1 < fullRecording.size()) ? fullRecording.get(i + 1) : null; // Next element
            if (nextMvp != null) {
                if (!BotHelpers.waitBetweenTwoLong(mvp.getTimestamp(), nextMvp.getTimestamp())) {
                    // thread interrupted (e.g. Future.cancel(true)) - stop the replay cleanly
                    injectArtificialStopPacket(fakechar);
                    return true;
                }
            }
        }
        return false;
    }


    public static void BotMoveStreamOffset(MovementRecording mvr, Character fakechar) {
        BotMoveStreamHelper(mvr, fakechar, true, null);
    }

    public static void BotMoveStream(MovementRecording mvr, Character fakechar) {
        BotMoveStreamHelper(mvr, fakechar, false, null);
    }

    public static void BotMoveStreamUntilStopPoint(MovementRecording mvr, Character fakechar, Point stopPoint) {
        BotMoveStreamHelper(mvr, fakechar, false, stopPoint);
    }

    // delete-able, already have BotMoveStreamOffset w/ helper
//    public static void BotMoveStreamOffset(Map<Long, InPacket> reader, Character fakechar) {
//        for (Map.Entry<Long, InPacket> entry : reader.entrySet()) {
//            InPacket p = modifyMovementPacketWithOffset(entry.getValue(), fakechar);
//            BotMove(p, fakechar);
//
//            Map.Entry<Long, InPacket> nextEntry = getNextInPacketEntry(reader, entry.getKey());
//            if (nextEntry != null) {
//                BotHelpers.waitBetweenTwoLong(entry.getKey(), nextEntry.getKey());
//            }
//        }
//    }
//
//    public static void BotMoveStream(Map<Long, InPacket> reader, Character fakechar) {
//        for (Map.Entry<Long, InPacket> entry : reader.entrySet()) {
//            BotMove(entry.getValue(), fakechar);
//            Map.Entry<Long, InPacket> nextEntry = getNextInPacketEntry(reader, entry.getKey());
//            if (nextEntry != null) {
//                BotHelpers.waitBetweenTwoLong(entry.getKey(), nextEntry.getKey());
//            }
//        }
//    }


    private static Long getTimestampWhenCharNearPoint(List<MovementPacket> fullRecording, Character fakechar) {
        Point currentPosition = fakechar.getPosition();
        debugprint(currentPosition);
        Long timestamp = null;

        for (MovementPacket mvp : fullRecording) {
            InPacket packet = mvp.getPacket();
            if (checkIfCharNearPosInPacket(packet, currentPosition)) {
                timestamp = mvp.getTimestamp();
                debugprint("TIMESTAMP FOUND", timestamp);
                break;
            }
        }
        debugprint("TIMESTAMP:", timestamp);
        return timestamp;
    }

    public static boolean checkIfCharNearPosInPacket(InPacket packet, Point stopPoint) {
        List<SingleMoveCommand> deconstructedStream = deconstructMovementInPacket(packet);
        for (SingleMoveCommand movePack : deconstructedStream) {
            Point packetPoint = new Point(movePack.getXpos(), movePack.getYpos());
            boolean nearStopPoint = isPointNear(packetPoint, stopPoint, 80);
            if (nearStopPoint) {
                debugprint("CHAR AT STOP POINT", packetPoint);
                return true;
            }
        }
        return false;
    }

//    public static void injectIntoMovementStream(MovementRecording mvr, Character fakechar) {
//        injectIntoMovementStreamHelper(mvr, fakechar, null);
//    }
//
//    public static void injectIntoMovementStreamWithEndPoint(MovementRecording mvr, Character fakechar, Point endPt) {
//        injectIntoMovementStreamHelper(mvr, fakechar, endPt);
//    }

//    public static void injectIntoMovementStreamHelper(MovementRecording mvr, Character fakechar, Point endPt) {
//        List<MovementPacket> fullRecording = mvr.getMovementPacketList();
//        List<MovementPacket> copyRecording = fullRecording;
//        Long timestamp = getTimestampWhenCharNearPoint(copyRecording, fakechar); // it needs to copy reader otherwise those InPackets will be "read" from
//        boolean startProcessing = false;
//
//        FullMethod:
//        for (int i = 0; i < fullRecording.size(); i++) {
//            MovementPacket mvp = fullRecording.get(i); // Current element
//
////        for (Map.Entry<Long, InPacket> entry : reader.entrySet()) {
//            if (!startProcessing) {
//                if (mvp.getTimestamp() == (timestamp)) {
//                    debugprint("timestamp found in packet. start processing now");
//                    startProcessing = true;
//                } else {
//                    continue; // Skip until the startKey is found
//                }
//            }
//
//            InPacket packet = mvp.getPacket();
//            InPacket packetCopy = packet.copy();
//
//            // Stop at end points, this one does it before
//            if (endPt != null) {
//                for (Point pt : getXYCoordsFromPacket(packetCopy)) {
//                    if (isCharNear(pt, endPt)) { // fakechar.getPosition() // fakechar getPosition too slow
//                        injectArtificialStopPacket(fakechar);
//                        break FullMethod;
//                    }
//                }
//            }
//
//            BotMove(packet, fakechar);
//
//            MovementPacket nextMvp = (i + 1 < fullRecording.size()) ? fullRecording.get(i + 1) : null; // Next element
//            if (nextMvp != null) {
//                BotHelpers.waitBetweenTwoLong(mvp.getTimestamp(), nextMvp.getTimestamp());
//            }
//        }
//    }

    public static void injectArtificialStopPacket(Character fakechar) {
        if (isWalking(fakechar)) {
            try {
                InPacket stopPacket = createArtificialStopPacket(fakechar);
                BotMove(stopPacket, fakechar);
                Thread.sleep(100);
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
        }
    }


    public static void BotIdleStandingUpdate(Character fakechar) {
        // The dynamic driver already publishes idle/alert poses. This legacy refresh runs on
        // the macro thread and BotMove writes its captured coordinates back through the host;
        // letting it race a dynamic step rewinds position and queues a stale 200ms stand frame.
        if (GCMovement.isEnabled(fakechar)) {
            return;
        }
        if (!isStanding(fakechar)) {
            return;
        }
        // Fable Phase 1 (F4): don't build/broadcast the idle refresh when no real player
        // can see the map. On promotion the map-entry nudge pulls the next macro tick
        // (and this refresh) forward, so nothing looks stale when someone walks in.
        if (LodCounts.trackerRunning() && !LodCounts.isMapActive(fakechar.getMap())) {
            return;
        }
        soloMapling.server.BotPerfStats.IDLE_BROADCASTS.increment();
        BotIdleStandingUpdateForced(fakechar);
    }

    public static void BotIdleStandingUpdateForced(Character fakechar) {
        InPacket stopPacket = createIdleStandlingPacket(fakechar);
        BotMove(stopPacket, fakechar);
    }

    public static void botFallDownPacket(Character fakechar) {
        InPacket fallDownPacket = createFallDownPacket(fakechar);
        BotMove(fallDownPacket, fakechar);
        BotIdleStandingUpdateForced(fakechar);
    }

    public static Foothold getFootHoldObject(Character fakechar) {
        Point pos = fakechar.getPosition();
        return fakechar.getMap().getFootholds().findBelow(pos);
    }

    /**
     * The fh (foothold) value to put on the wire for this bot: the rope's two's-complement NEGATIVE
     * index while climbing (see {@link GCMovement#ropeFh}), otherwise the real foothold id under the
     * entity (0 when none) — the recorded-path engine used to send a plain ground id even on a rope,
     * which the client uses to snap the character onto that foothold, i.e. "nailed to the ground"
     * instead of bound to the rope.
     */
    public static int findFootHoldId(Character fakechar) {
        int ropeFh = GCMovement.ropeFh(fakechar);
        if (ropeFh != 0) {
            return ropeFh;
        }
        Foothold fh = getFootHoldObject(fakechar);
        if (fh != null) {
            return fh.getId();
        }
        return 0;
    }

    public static boolean executeMovement(Character fakechar, MovementRecording path) {
        return executeMovement(fakechar, path, null);
    }

    public static boolean executeMovement(Character fakechar, MovementRecording path, MidMovementCheck midCheck) {
        if (!tryAcquireMovementLock(fakechar)) return true;
        try {
            boolean interrupted = BotMoveStreamHelper(path, fakechar, false, null, midCheck);
            if (!interrupted) {
                // A trimmed replay may end in mid-air. Settle under the SAME lease: a new
                // dynamic session must not begin between the final frame and this correction.
                settleRecordedReplay(fakechar);
                injectArtificialStopPacket(fakechar);
            }
            return interrupted;
        } finally {
            releaseMovementLock(fakechar);
        }
    }

    /**
     * Puts a bot that finished a recorded replay on real ground, in a standing pose.
     *
     * <p>Only does anything for an AIRBORNE end pose: a replay that ends walking or standing is already
     * handled by {@link #injectArtificialStopPacket} (the walking case) or needs nothing (the standing
     * case). The bot's own fh drives the decision, so this stays a no-op on every ordinary walk.
     *
     * <p>The landing point is resolved with the same indexed lookup the dynamic engine uses, falling back
     * to the bot's current position when there is nothing below (never invent a position). The final frame
     * is the shared standing idler, which carries the real foothold id so the client re-anchors the sprite
     * to the floor it is standing on rather than to the record's last (airborne) coordinates.
     */
    private static void settleRecordedReplay(Character fakechar) {
        if (fakechar == null || fakechar.getMap() == null) {
            return;
        }
        if (!endsAirborne((byte) fakechar.getStance())) {
            return; // walking/standing ends are the existing paths' job
        }
        settleOnGround(fakechar);
    }

    /**
     * Unconditional ground snap + standing re-anchor, regardless of the bot's current pose.
     *
     * <p>{@link #settleRecordedReplay} only fires for airborne end poses because ordinary replays get
     * their own stop/stand handling; a station bot that just played its spawn choreography (offset-shifted
     * recording) has no such guarantee — started from a stair/slope coordinate its final frame can hover
     * with a WALK/STAND stance and no client gravity will ever resolve it. Snap to the ground below and
     * broadcast the standing idler so observers see a bot planted on the foothold, not floating.
     */
    public static void settleOnGround(Character fakechar) {
        if (fakechar == null || fakechar.getMap() == null) {
            return;
        }
        MapleMap map = fakechar.getMap();
        Point position = fakechar.getPosition();
        // The public spatial query (the engine's own indexed lookup) - the movement engine itself is
        // package-private, and this is exactly the one probe it needs.
        Point ground = GCMovement.groundPointBelow(map, position.x, position.y - 1);
        if (ground == null) {
            // Nothing below at all (a mid-shaft end): there is no floor to land on, and the standing
            // idler looks the foothold up to stamp the frame - which NPEs on a groundless column. Leave
            // the replay's own last frame as the honest result rather than crashing the bot's thread.
            return;
        }
        if (!ground.equals(position)) {
            fakechar.setPosition(ground);
        }
        // The POSITION correction always lands (the host reads it to spawn the bot for a joining player),
        // but the packet is LOD-gated like every other recorded-engine broadcast: nobody can see the map,
        // so there is nothing to re-anchor, and the first observed tick re-announces the position anyway.
        // This mirrors BotIdleStandingUpdate's gate.
        if (!LodCounts.trackerRunning() || LodCounts.isMapActive(fakechar.getMap())) {
            BotIdleStandingUpdateForced(fakechar);
        }
    }

    public static void pathFinderBeta(Character fakechar, Point endPt) {
        if (!tryAcquireMovementLock(fakechar)) return;
        try {
            pathFinderBetaUnlocked(fakechar, endPt);
        } finally {
            releaseMovementLock(fakechar);
        }
    }

    // ── Recorded-navigation ground alignment ───────────────────────────────
    // The recorded pathfinder can only route between points that appear in a map's
    // MovementDataPackets. A bot can still start outside every recorded area: a
    // clientless portal placement keeps the portal's (airborne) coordinates because
    // nothing applies client gravity, and a host/GM map change does the same.
    // createPath then gets a null start area — the SHORTEST branch throws
    // "Graph must contain the source vertex!" on every tick and the RANDOM branch
    // returns an empty chain — so the FSM retries forever and the bot never moves.
    // Land it on the nearest recorded ground point before planning.
    private static final int GROUND_ALIGN_Y_TOLERANCE = 1000;

    private static void alignToRecordedGround(Character fakechar, int mapId) {
        try {
            Point pos = fakechar.getPosition();
            if (pos == null) {
                return;
            }
            if (!new MapGraph(mapId).getMainAreaOfPoint(pos).isEmpty()) {
                return; // already on the recorded mesh
            }
            Point ground = PathFinder.snapToGround(mapId, pos); // tight: same floor first
            if (ground == null) {
                ground = PathFinder.snapToGround(mapId, pos, GROUND_ALIGN_Y_TOLERANCE);
            }
            if (ground == null || ground.equals(pos)) {
                return;
            }
            fakechar.setPosition(new Point(ground));
            // Broadcast the correction at the idle stance so the bot settles on the
            // floor instead of standing on nothing at the old coordinates.
            BotIdleStandingUpdateForced(fakechar);
        } catch (Exception ignored) {
            // best effort: alignment must never break the movement call
        }
    }

    private static void pathFinderBetaUnlocked(Character fakechar, Point endPt) {
        int mapId = fakechar.getMapId();
        alignToRecordedGround(fakechar, mapId);
        Point start = fakechar.getPosition();
        PathFinder pf = new PathFinder(fakechar, endPt);
        List<String> path = createPath(mapId, start, endPt, PathFinder.PathType.RANDOM);
        List<NavigationElement> elements = getNavElements(mapId, path);
        pf.executePath(mapId, elements);
    }

    /**
     * Aware pathfinder: walks the bot to endPt while checking for real players
     * between each navigation segment. Uses default detection range and weights.
     */
    public static void pathFinderAware(Character fakechar, Point endPt) {
        pathFinderAware(fakechar, endPt, 300, 200, 20, 60, 20);
    }

    /**
     * Aware pathfinder with configurable detection range and reaction weights.
     *
     * @param detectWidth   detection rectangle width
     * @param detectHeight  detection rectangle height
     * @param ignoreWeight  weight for ignoring a detected player
     * @param stopWeight    weight for stopping and reacting
     * @param walkWeight    weight for reacting while continuing to walk
     */
    public static void pathFinderAware(Character fakechar, Point endPt,
                                        int detectWidth, int detectHeight,
                                        int ignoreWeight, int stopWeight, int walkWeight) {
        if (!tryAcquireMovementLock(fakechar)) return;
        try {
            int mapId = fakechar.getMapId();
            alignToRecordedGround(fakechar, mapId);
            Point start = fakechar.getPosition();
            PathFinder pf = new PathFinder(fakechar, endPt);
            List<String> path = createPath(mapId, start, endPt, PathFinder.PathType.RANDOM);
            List<NavigationElement> elements = getNavElements(mapId, path);
            pf.executePathAware(mapId, elements, detectWidth, detectHeight,
                    ignoreWeight, stopWeight, walkWeight);
        } finally {
            releaseMovementLock(fakechar);
        }
    }

    // OPQ / aerial-target navigation. Snaps an airborne point (e.g. a cloud reactor)
    // onto the closest recorded ground point, walks the bot there, and returns the
    // AerialPathResult so the caller can drive the vertical interaction after arrival.
    // Returns null if no ground point was within the Y tolerance.
    public static PathFinder.AerialPathResult pathFinderBetaAerial(Character fakechar, Point aerialPt) {
        if (!tryAcquireMovementLock(fakechar)) return null;
        try {
            int mapId = fakechar.getMapId();
            alignToRecordedGround(fakechar, mapId);
            Point start = fakechar.getPosition();

            PathFinder.AerialPathResult result = PathFinder.coordPathBuilderAerial(fakechar, aerialPt);
            if (result == null) {
                return null;
            }

            Point snapped = result.getSnappedPoint();
            PathFinder pf = new PathFinder(fakechar, snapped);
            List<String> path = createPath(mapId, start, snapped, PathFinder.PathType.RANDOM);
            List<NavigationElement> elements = getNavElements(mapId, path);
            pf.executePath(mapId, elements);
            return result;
        } finally {
            releaseMovementLock(fakechar);
        }
    }

    public static void moveToPortal(Character fakechar, int portalId) {
        Portal portal = fakechar.getMap().getPortal(portalId);
        if (portal == null) return;
        Point portalPos = portal.getPosition();
        if (!tryAcquireMovementLock(fakechar)) return;
        try {
            pathFinderBetaUnlocked(fakechar, portalPos);
            smallMoveUnlocked(fakechar, portalPos);
        } finally {
            releaseMovementLock(fakechar);
        }
    }

    public static void moveToPortalAndEnter(Character fakechar, int portalId) {
        moveToPortal(fakechar, portalId);
        botWarpMapOnPortal(fakechar);
    }

    // Runtime test helper. Invoke from a live bot to verify aerial pathfinding:
    // pass a known reactor coordinate, watch console for the snapped point + yDelta,
    // and confirm the bot ends up directly under the target.
    public static void testAerialPathFinder(Character fakechar, Point aerialPt) {
        System.out.println("[testAerialPathFinder] mapId=" + fakechar.getMapId());
        System.out.println("  bot start pos: " + fakechar.getPosition());
        System.out.println("  aerial target: " + aerialPt);

        PathFinder.AerialPathResult result = pathFinderBetaAerial(fakechar, aerialPt);
        if (result == null) {
            System.out.println("[testAerialPathFinder] FAILED: no ground point within Y tolerance");
            return;
        }

        System.out.println("[testAerialPathFinder] arrived");
        System.out.println("  snapped to:    " + result.getSnappedPoint());
        System.out.println("  yDelta:        " + result.getYDelta() + " (negative = reactor sits above bot)");
        System.out.println("  bot final pos: " + fakechar.getPosition());
    }

    public static void botSitChair(Character fakechar, Integer chairId) {
        // A chair is a ground pose. Refuse to pin one on a GC-driven bot that is not actually standing
        // on a foothold: mid-swim (the underwater-town resting pose - the bot treads water, no foothold
        // under it) or mid-fall. The movement driver freezes every tick for a seated bot, so it would
        // never run the swim/air physics that lands the bot - it would hang in the SIT pose at whatever
        // water column it happened to be in (the reported "bot sitting in mid-air"). A chair is
        // cosmetic, so skipping it here is lossless; a bot under the old recorded engine (not GC-enabled)
        // is unaffected and sits as before.
        if (GCMovement.isEnabled(fakechar) && !GCMovement.isGrounded(fakechar)) {
            return;
        }
        // A chair is a ground pose too - never sit while astride.
        soloMapling.ArtificialPlayer.BotMountSystem.BotMount.cancelForAction(fakechar);
        fakechar.setChair(chairId);
        int stance = fakechar.getStance();
        InPacket sitPacket = createSitPacket(fakechar);
        BotMove(sitPacket, fakechar);
        fakechar.setStance(getConvertedStanceDirection((byte) stance, SIT_RIGHT, SIT_LEFT));
        fakechar.getMap().broadcastMessage(fakechar, PacketCreator.showChair(fakechar.getId(), chairId), false);
    }

    public static void botCancelChair(Character fakechar) {
        fakechar.setChair(-1);
        int stance = fakechar.getStance();
        fakechar.getMap().broadcastMessage(fakechar, PacketCreator.showChair(fakechar.getId(), 0), false);
        InPacket unsitPacket = createUnsitPacket(fakechar);
        BotMove(unsitPacket, fakechar);
        fakechar.setStance(getConvertedStanceDirection((byte) stance, IDLE_RIGHT, IDLE_LEFT));
        fakechar.getMap().broadcastMessage(fakechar, PacketCreator.showChair(fakechar.getId(), 0), false);
    }

    enum FacingDirection {
        LEFT, RIGHT
    }

    enum MovementDirection {
        LEFT, RIGHT
    }

    // Mapping from direction combinations to movement recording keys
    private static final String[][] MOVEMENT_RECORDINGS_45 = {
            {"leftleft45", "leftright70"},
            {"rightleft45", "rightright70"}
    };

    private static final String[][] MOVEMENT_RECORDINGS_20 = {
            {"leftleft20", "leftright20"},
            {"rightleft20", "rightright20"}
    };

    /**
     * Plays the in-place "turnaroundtoleft" recording so the bot ends up facing left
     * without significantly changing its X coordinate. No-op if already facing left.
     */
    public static void microTurnAroundToLeft(Character fakechar) {
        if (fakechar == null || facingLeft(fakechar)) {
            return;
        }
        try {
            MovementRecording mvr = getMovementRecording(0, "turnaroundtoleft");
            BotMoveStreamOffset(mvr, fakechar);
        } catch (Exception e) {
            // Missing recording shouldn't break the caller.
        }
    }

    /**
     * Plays the in-place "turnaroundtoright" recording so the bot ends up facing right
     * without significantly changing its X coordinate. No-op if already facing right.
     */
    public static void microTurnAroundToRight(Character fakechar) {
        if (fakechar == null || !facingLeft(fakechar)) {
            return;
        }
        try {
            MovementRecording mvr = getMovementRecording(0, "turnaroundtoright");
            BotMoveStreamOffset(mvr, fakechar);
        } catch (Exception e) {
        }
    }

    /** Flips the bot's current facing via a micro turn-around (no X drift). */
    public static void microTurnAround(Character fakechar) {
        if (fakechar == null) {
            return;
        }
        if (facingLeft(fakechar)) {
            microTurnAroundToRight(fakechar);
        } else {
            microTurnAroundToLeft(fakechar);
        }
    }

    /**
     * Makes the bot face toward a target point. If the point is to the left
     * and the bot is facing right (or vice versa), performs a micro turn-around.
     * No-op if the bot is already facing the correct direction.
     */
    public static void botFaceTowardsPoint(Character fakechar, Point target) {
        if (fakechar == null || target == null) return;

        boolean targetIsLeft = target.getX() < fakechar.getPosition().getX();

        if (targetIsLeft && !facingLeft(fakechar)) {
            microTurnAroundToLeft(fakechar);
        } else if (!targetIsLeft && facingLeft(fakechar)) {
            microTurnAroundToRight(fakechar);
        }
    }

    public static void BotMoveSmallDistanceX(Character fakechar, Point endpos) {
        if (fakechar == null || endpos == null) {
            return;
        }
        int currPosX = (int) fakechar.getPosition().getX();
        double distance = Math.abs(currPosX - endpos.getX());
        if (distance <= 0) {
            return;
        }
        if (!tryAcquireMovementLock(fakechar)) return;
        try {
            smallMoveUnlocked(fakechar, endpos);
        } finally {
            releaseMovementLock(fakechar);
        }
    }

    private static void smallMoveUnlocked(Character fakechar, Point endpos) {
        int currPosX = (int) fakechar.getPosition().getX();
        double distance = Math.abs(currPosX - endpos.getX());
        if (distance <= 0) return;

        FacingDirection facingDirection = (fakechar.isFacingLeft()) ? FacingDirection.LEFT : FacingDirection.RIGHT;
        MovementDirection moveDirection = (endpos.getX() >= currPosX) ? MovementDirection.RIGHT : MovementDirection.LEFT;

        String recordingKey;
        if (distance < 40) {
            recordingKey = MOVEMENT_RECORDINGS_20[facingDirection.ordinal()][moveDirection.ordinal()];
        } else {
            recordingKey = MOVEMENT_RECORDINGS_45[facingDirection.ordinal()][moveDirection.ordinal()];
        }

        try {
            String recordingPath = "/smallMovement/" + recordingKey;
            MovementRecording mvr = getMovementRecording(0, recordingPath);
            BotMoveStreamHelper(mvr, fakechar, true, null);
        } catch (Exception e) {
            // Missing recording
        }
    }

    // generic todo?
    public static Map.Entry<Long, InPacket> getNextInPacketEntry(Map<Long, InPacket> map, long currentKey) {
        for (Map.Entry<Long, InPacket> entry : map.entrySet()) {
            if (entry.getKey() > currentKey) {
                return entry;
            }
        }
        return null;
    }

    public static void BotMove(InPacket p, Character chr) {
        if (!tryAcquireMovementLock(chr)) return;
        try {
            p.skip(9);
            int movementDataStart = p.getPosition();
            updatePositionBot(p, chr, 0);
            long movementDataLength = p.getPosition() - movementDataStart; //how many bytes were read by updatePosition
            p.seek(movementDataStart);

            chr.getMap().moveBot(chr, chr.getPosition());

            if (chr.isHidden()) {
                chr.getMap().broadcastGMMessage(chr, PacketCreator.movePlayer(chr.getId(), p, movementDataLength), false);
            } else {
                chr.getMap().broadcastMessage(chr, PacketCreator.movePlayer(chr.getId(), p, movementDataLength), false);
            }
        } catch (EmptyMovementException e) {
        } finally {
            releaseMovementLock(chr);
        }
    }

    /**
     * Interrupts a bot's current movement. The bot will stop walking at roughly
     * wherever it is in the current movement packet sequence and play a proper
     * idle/stop animation. Call this from any thread — the movement loop picks
     * it up on its next packet iteration (within ~50-300ms).
     */
    public static void interruptBotMovement(Character fakechar) {
        MovementLock lock = fakechar == null ? null : movementLock(fakechar);
        if (lock != null) lock.interrupted = true;
    }

    private static void clearBotMovementInterrupt(Character fakechar) {
        MovementLock lock = movementLocks.get(fakechar);
        if (lock != null) lock.interrupted = false;
    }

    // ── Movement Lock ──────────────────────────────────────────────────
    private static final class MovementLock {
        final ReentrantLock stateLock = new ReentrantLock();
        volatile boolean interrupted;
        Object owner;
        int holds;
        long attackUntilMs;
    }

    // GM recordings can also target a real player, whose logout does not use bot despawn.
    private static final Map<Character, MovementLock> movementLocks =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static MovementLock movementLock(Character bot) {
        if (bot.isAwayFromWorld()) return null;
        return movementLocks.computeIfAbsent(bot, avatar -> avatar.isAwayFromWorld() ? null : new MovementLock());
    }

    /** Called after the avatar is marked offline. Drain any already-started recorded map transfer. */
    public static void clearMovementState(Character bot) {
        MovementLock lock = movementLocks.get(bot);
        if (lock != null) {
            lock.stateLock.lock();
            try {
                // A concurrent teardown must still find this lock until the transfer has finished.
                movementLocks.remove(bot, lock);
            } finally {
                lock.stateLock.unlock();
            }
        }
    }

    /** State guard for bots without a dynamic session; null once the avatar is offline. */
    public static ReentrantLock movementStateLock(Character bot) {
        MovementLock lock = movementLock(bot);
        return lock == null ? null : lock.stateLock;
    }

    public static boolean tryAcquireMovementLock(Character fakechar) {
        return tryAcquireMovementLock(fakechar, Thread.currentThread());
    }

    // Recorded calls nest on one thread; a dynamic session owns the lease across driver threads.
    public static boolean tryAcquireMovementLock(Character bot, Object owner) {
        MovementLock lock = movementLock(bot);
        if (lock == null) return false;
        synchronized (lock) {
            if (bot.isAwayFromWorld()) return false;
            if (lock.owner == null && GCMovement.movementNowMs() < lock.attackUntilMs) return false;
            if (lock.owner != null && lock.owner != owner) return false;
            lock.attackUntilMs = 0L;
            lock.owner = owner;
            lock.holds++;
            return true;
        }
    }

    // A recorded replay owns the lease for its whole path. Do not interleave active attacks with it.
    public static boolean tryStartAttack(Character bot, long untilMs) {
        MovementLock lock = movementLock(bot);
        if (lock == null) return false;
        synchronized (lock) {
            if (bot.isAwayFromWorld() || lock.owner != null || CharacterStance.isClimbing(bot.getStance())) return false;
            lock.attackUntilMs = Math.max(lock.attackUntilMs, untilMs);
            return true;
        }
    }

    public static boolean isAttacking(Character bot) {
        MovementLock lock = movementLocks.get(bot);
        if (lock == null) return false;
        synchronized (lock) {
            return GCMovement.movementNowMs() < lock.attackUntilMs;
        }
    }

    public static void releaseMovementLock(Character fakechar) {
        releaseMovementLock(fakechar, Thread.currentThread());
    }

    public static void releaseMovementLock(Character bot, Object owner) {
        releaseMovementLock(bot, owner, 0L);
    }

    public static void releaseMovementLock(Character bot, Object owner, long attackUntilMs) {
        MovementLock lock = movementLocks.get(bot);
        if (lock == null) {
            // A recorded replay may release its lease after the avatar has been removed.
            if (bot.isAwayFromWorld()) return;
            throw new IllegalMonitorStateException("The bot has no movement lock");
        }
        synchronized (lock) {
            if (lock.owner != owner) throw new IllegalMonitorStateException("Not the bot's movement owner");
            lock.attackUntilMs = Math.max(lock.attackUntilMs, attackUntilMs);
            if (--lock.holds == 0) lock.owner = null;
        }
    }

    public static boolean isBotMoving(Character fakechar) {
        MovementLock lock = movementLocks.get(fakechar);
        if (lock == null) return false;
        synchronized (lock) {
            return lock.owner != null;
        }
    }

    // ── Nudge Utilities ────────────────────────────────────────────────
    private static final int OVERLAP_THRESHOLD_X = 40;
    private static final int OVERLAP_THRESHOLD_Y = 30;
    private static final int NUDGE_DISTANCE = 20;

    public static void nudgeSmall(Character bot) {
        if (bot.getChair() > 0) {
            botCancelChair(bot);
        }
        int direction = ThreadLocalRandom.current().nextBoolean() ? NUDGE_DISTANCE : -NUDGE_DISTANCE;
        Point target = new Point(bot.getPosition().x + direction, bot.getPosition().y);
        BotMoveSmallDistanceX(bot, target);
    }

    public static boolean nudgeAwayFromOverlap(Character bot) {
        if (bot.getChair() > 0) return false;

        Point pos = bot.getPosition();
        MapleMap map = bot.getMap();
        if (map == null) return false;

        for (Character other : map.getAllPlayers()) {
            if (other.getId() == bot.getId()) continue;
            if (!isBot(other)) continue;
            Point otherPos = other.getPosition();
            if (Math.abs(pos.x - otherPos.x) < OVERLAP_THRESHOLD_X
                    && Math.abs(pos.y - otherPos.y) < OVERLAP_THRESHOLD_Y) {
                int direction = (pos.x >= otherPos.x) ? NUDGE_DISTANCE : -NUDGE_DISTANCE;
                Point target = new Point(pos.x + direction, pos.y);
                BotMoveSmallDistanceX(bot, target);
                return true;
            }
        }
        return false;
    }

    /**
     * Test command: starts a bot walking along a recording, then interrupts it
     * after {@code interruptDelayMs} milliseconds. Use this to verify the
     * interrupt-stop behaviour visually in-game.
     *
     * @param fakechar         the bot character
     * @param mvr              the movement recording to play
     * @param interruptDelayMs how many ms to wait before sending the interrupt
     */
    public static void testInterruptMovement(Character fakechar, MovementRecording mvr, long interruptDelayMs) {
        if (fakechar == null || mvr == null) {
            return;
        }
        clearBotMovementInterrupt(fakechar);

        // Schedule the interrupt on a separate thread
        new Thread(() -> {
            try {
                Thread.sleep(interruptDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            interruptBotMovement(fakechar);
        }, "BotMovementInterrupt-" + fakechar.getId()).start();

        // Play the recording on the current thread (blocks until done or interrupted)
        BotMoveStream(mvr, fakechar);

        // Clean up the flag so future movements aren't pre-interrupted
        clearBotMovementInterrupt(fakechar);
    }

    /**
     * Test command: starts a bot navigating via pathfinder to endPt, then
     * interrupts it after {@code interruptDelayMs} milliseconds.
     */
    public static void testInterruptPathfinder(Character fakechar, Point endPt, long interruptDelayMs) {
        if (fakechar == null || endPt == null) {
            return;
        }
        clearBotMovementInterrupt(fakechar);

        new Thread(() -> {
            try {
                Thread.sleep(interruptDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            interruptBotMovement(fakechar);
        }, "BotPathInterrupt-" + fakechar.getId()).start();

        pathFinderBeta(fakechar, endPt);

        clearBotMovementInterrupt(fakechar);
    }


}
