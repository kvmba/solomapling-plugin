package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.BuffStat;
import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Mount;
import org.gms.server.maps.FieldLimit;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.FootholdTree;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Rope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.Point;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class V95DownJumpTest {
    private static final BotMovementProfile PROFILE = BotMovementProfile.base();
    private static int nextMapId = 993_900_000;

    @BeforeAll
    static void initHost() throws Exception {
        DeadPitInvariantTest.stubHostEnvironment();
    }

    @ParameterizedTest
    @CsvSource({"4,false,false", "5,true,true", "200,true,true", "201,true,true", "299,true,true",
            "300,true,true", "301,true,true", "599,true,true", "600,false,true", "899,false,true",
            "900,false,false"})
    void matchesTheExclusiveClientLimits(int gap, boolean onFoot, boolean riding) {
        Foothold source = floor(1, 0);
        Foothold lower = floor(2, gap);
        MapleMap map = map(source, lower);
        Point feet = new Point(0, 0);
        assertEquals(onFoot, BotPhysicsEngine.canStartDownJump(map, feet, source, false));
        assertEquals(riding, BotPhysicsEngine.canStartDownJump(map, feet, source, true));
        var landing = BotPhysicsEngine.simulateDownJumpLanding(map, feet, source, true);
        if (riding) {
            assertNotNull(landing);
            assertSame(lower, landing.foothold());
            assertEquals(new Point(0, gap), landing.point());
        } else {
            assertNull(landing);
        }
    }

    @Test
    void preferredCandidateMustPassBeforeLandingIsConsidered() {
        Foothold source = floor(1, 0);
        Foothold close = floor(2, 4);
        Foothold far = floor(3, 400);
        Point feet = new Point(0, 0);
        // Above Y+300 wins, then fails the 5px check. The second query is not retried.
        assertNull(BotPhysicsEngine.planDownJump(map(source, close, far), feet, source));
        // A valid candidate on the near side of Y+300 allows the input. Collision still
        // stops at the first solid floor, including one marked as a forbidden SOURCE.
        close.setForbidFallDown(true);
        var landing = BotPhysicsEngine.simulateDownJumpLanding(map(source, close, floor(4, 300)), feet,
                source, false);
        assertNotNull(landing);
        assertSame(close, landing.foothold());
    }

    @Test
    void usesCurrentXAndIntegerInterpolationOnAnIncline() {
        Foothold source = floor(1, 0);
        Foothold slope = new Foothold(new Point(-2, 599), new Point(2, 602), 2);
        Foothold wall = new Foothold(new Point(0, 20), new Point(0, 40), 3);
        Foothold underside = new Foothold(new Point(2, 40), new Point(-2, 40), 4);
        MapleMap map = map(source, slope, wall, underside);
        assertTrue(BotPhysicsEngine.canStartDownJump(map, new Point(-1, 0), source, false));
        assertFalse(BotPhysicsEngine.canStartDownJump(map, new Point(0, 0), source, false));
        assertTrue(BotPhysicsEngine.canStartDownJump(map, new Point(0, 0), source, true));
        assertFalse(BotPhysicsEngine.canStartDownJump(map, new Point(-3, 0), source, true));
    }

    @Test
    void aRoundedStandingPixelDoesNotChangeTheBakedSlopeCutoff() {
        Foothold slope = new Foothold(new Point(-120, 0), new Point(120, 3), 1);
        Foothold lower = floor(2, 601);
        MapleMap map = map(slope, lower);
        Point roundedFeet = new Point(0, 2);
        assertFalse(BotPhysicsEngine.canStartDownJump(map, roundedFeet, slope, false),
                "the client height is y=1, so the gap is 600 rather than 599");
        var graph = bake(map);
        var edge = downJumps(graph, slope).stream().filter(e -> e.containsLaunchX(roundedFeet.x))
                .findFirst().orElseThrow();
        assertTrue(edge.requiresExtendedDownJump);
        assertTrue(BotNavigationManager.downJumpMatchesEdge(graph, edge, slope,
                BotPhysicsEngine.simulateDownJumpLanding(map, roundedFeet, slope, true)));
    }

    @Test
    void noMapOrFootholdPermissionMeansNoDownJumpButRopeFallStillWorks() {
        Foothold source = floor(1, 0);
        Foothold lower = floor(2, 600);
        MapleMap map = map(source, lower);
        Point feet = new Point(0, 0);
        map.setFieldLimit((int) FieldLimit.CANNOTJUMPDOWN.getValue());
        assertNull(BotPhysicsEngine.planDownJump(map, feet, source));
        assertTrue(downJumps(bake(map), source).isEmpty());
        assertSame(lower, BotPhysicsEngine.simulateFallLanding(map, new Point(0, 1), 0).foothold());
        map.setFieldLimit(0);
        source.setForbidFallDown(true);
        assertNull(BotPhysicsEngine.planDownJump(map, feet, source));
        assertTrue(downJumps(bake(map), source).isEmpty());
    }

    @Test
    void graphSplitsWindowsAtAnIllegalColumnAndRechecksTheActualLanding() {
        Foothold source = floor(1, 0);
        Foothold lower = floor(2, 400);
        Foothold close = new Foothold(new Point(-4, 4), new Point(4, 4), 3);
        MapleMap map = map(source, lower, close);
        BotNavigationGraph graph = bake(map);
        List<BotNavigationGraph.Edge> edges = downJumps(graph, source);
        assertEquals(2, edges.size());
        assertTrue(edges.stream().anyMatch(e -> e.containsLaunchX(-5)));
        assertTrue(edges.stream().anyMatch(e -> e.containsLaunchX(5)));
        assertFalse(edges.stream().anyMatch(e -> e.containsLaunchX(0)));
        for (BotNavigationGraph.Edge edge : edges) {
            assertEquals(source.getId(), edge.downJumpSourceId);
            for (int x = edge.launchMinX; x <= edge.launchMaxX; x++) {
                var landing = BotPhysicsEngine.simulateDownJumpLanding(map, new Point(x, 0), source, false);
                assertTrue(BotNavigationManager.downJumpMatchesEdge(graph, edge, source, landing));
            }
        }
    }

    @Test
    void graphDoesNotOfferADropFromBehindAWallAtTheEndOfTheFoothold() {
        Foothold source = new Foothold(new Point(-120, 0), new Point(0, 0), 1);
        Foothold wall = new Foothold(new Point(0, 0), new Point(0, -90), 2);
        source.setNext(wall.getId());
        wall.setPrev(source.getId());
        Foothold lower = new Foothold(new Point(0, 250), new Point(110, 250), 3);
        MapleMap map = map(source, wall, lower);
        assertTrue(BotPhysicsEngine.isGroundRunwayBlockedByWall(map, new Point(-1, 0), new Point(0, 0)));
        assertNotNull(BotPhysicsEngine.planDownJump(map, new Point(0, 0), source));
        assertTrue(downJumps(bake(map), source).isEmpty(), "the only legal launch pixel cannot be reached on foot");
    }

    @Test
    void blockedDownwardBlinkContinuesWalkingToItsAnchor() {
        Foothold source = floor(1, 0);
        MapleMap map = map(source, new Foothold(new Point(-110, 145), new Point(-92, 145), 2));
        map.setFieldLimit((int) FieldLimit.CANNOTJUMPDOWN.getValue());
        map.addRope(new Rope(-110, 130, 165, true));
        BotNavigationGraph graph = bake(map);
        var edge = graph.getOutgoing(graph.regionIdByFootholdId.get(source.getId())).stream()
                .filter(BotNavigationGraph.Edge::isDownwardTeleport).findFirst().orElseThrow();
        var state = botAt(map, source);
        when(state.bot.getJob()).thenReturn(Job.CLERIC);
        Point start = new Point(edge.startPoint.x + 4, edge.startPoint.y);
        BotPhysicsEngine.teleportTo(state, state.bot, start);

        MovementClock.useVirtual(1_000_000L);
        try {
            var approach = BotNavigationManager.resolveTarget(state, edge.endPoint, true);
            assertFalse(approach.consumedTick);
            assertSame(edge, state.navEdge);
            assertTrue(state.navPreciseTarget);
            assertEquals(edge.startPoint, approach.targetPos);
            for (int tick = 0; tick < 20 && state.bot.getPosition().y == start.y; tick++) {
                var directive = BotNavigationManager.resolveTarget(state, edge.endPoint, true);
                if (directive.consumedTick) break;
                BotMovementManager.tickGrounded(state, directive.targetPos);
                MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
            }
            assertEquals(edge.toRegionId, graph.findRegionId(map, state.bot.getPosition()));
        } finally {
            MovementClock.reset();
        }
    }

    @Test
    void forbiddenMovementSkillsRejectDirectBlinksAndGraphEdges() {
        Foothold source = floor(1, 0);
        Foothold lower = floor(2, 120);
        MapleMap map = map(source, lower);
        map.setFieldLimit((int) (FieldLimit.CANNOTJUMPDOWN.getValue() | FieldLimit.MOVEMENTSKILLS.getValue()));
        var state = botAt(map, source);
        when(state.bot.getJob()).thenReturn(Job.CLERIC);
        assertFalse(GCMovementSkills.execTeleport(state, state.bot, 0, 120));
        assertEquals(new Point(), state.bot.getPosition());
        assertTrue(bake(map).outgoingByRegionId.values().stream().flatMap(List::stream)
                .noneMatch(e -> e.type == BotNavigationGraph.EdgeType.TELEPORT));
    }

    @Test
    void fivePixelGraphDropExecutesAndLandsOnTheSameFoothold() {
        Foothold source = floor(1, 0);
        Foothold lower = floor(2, 5);
        MapleMap map = map(source, lower);
        BotNavigationGraph graph = bake(map);
        BotNavigationGraph.Edge edge = downJumps(graph, source).getFirst();
        assertEquals(5, edge.endPoint.y);
        BotMovementState state = botAt(map, source);
        state.navGraph = graph;
        state.navEdge = edge;
        BotPhysicsEngine.queueDownJump(state, state.bot, edge);
        BotPhysicsEngine.beginDownJump(state, state.bot);
        assertTrue(state.inAir);
        for (int tick = 0; tick < 20 && state.inAir; tick++) BotPhysicsEngine.stepAirborne(state, state.bot);
        assertFalse(state.inAir);
        assertSame(lower, state.groundContact);
        assertEquals(new Point(0, 5), state.bot.getPosition());
        assertNull(state.downJumpSource);
    }

    @Test
    void extendedWindowIsOnlyUsableWhileTheSpecialMountIsBeingRidden() {
        Foothold source = floor(1, 0);
        MapleMap map = map(source, floor(2, 600));
        BotNavigationGraph graph = bake(map);
        BotNavigationGraph.Edge edge = downJumps(graph, source).getFirst();
        assertTrue(edge.requiresExtendedDownJump);
        var state = botAt(map, source);
        state.navGraph = graph;
        state.navEdge = edge;
        Mount mount = mock(Mount.class);
        when(mount.getItemId()).thenReturn(1932016);
        when(state.bot.getMapleMount()).thenReturn(mount);
        // Mockito defaults Integer to 0; the host returns null for a missing buff.
        when(state.bot.getBuffedValue(BuffStat.MONSTER_RIDING)).thenReturn(null);
        assertFalse(BotNavigationManager.isEdgeUsable(graph, map, edge, BotMovementCapabilities.of(state.bot)),
                "owning the special mount does not unlock the extended window");
        when(state.bot.getBuffedValue(BuffStat.MONSTER_RIDING)).thenReturn(1);
        assertTrue(BotNavigationManager.isEdgeUsable(graph, map, edge, BotMovementCapabilities.of(state.bot)));
        assertTrue(MovementPlan.inMap(map.getId(), List.of(edge)).requiresExtendedDownJump);
        BotPhysicsEngine.queueDownJump(state, state.bot, edge);
        when(state.bot.getBuffedValue(BuffStat.MONSTER_RIDING)).thenReturn(null);
        BotPhysicsEngine.beginDownJump(state, state.bot);
        assertFalse(state.inAir, "dismounting during the crouch cancels takeoff");
        assertFalse(state.downJumpPending, "the cancelled crouch cannot be consumed again");
        assertEquals(new Point(0, 0), state.bot.getPosition());
    }

    @Test
    void fallbackAcceptsADeepLegalDropOnlyIfTheBotCanLeaveTheLanding() {
        Foothold source = floor(1, 0);
        MapleMap map = map(source, floor(2, 599));
        var state = botAt(map, source);
        assertTrue(BotFallbackMovementManager.tryImmediateAction(state, new Point(0, 0), new Point(0, 599)));
        assertTrue(state.downJumpPending);
    }

    @Test
    void swimmingStillChecksTheMapFlagAndFootholdCandidate() {
        Foothold source = floor(1, 0);
        MapleMap map = map(source, floor(2, 200));
        map.setSwim(true);
        var state = botAt(map, source);
        assertTrue(BotFallbackMovementManager.swimDownJumpAllowed(state, new Point(), new Point(0, 200)));
        BotPhysicsEngine.queueDownJump(state, state.bot);
        map.setFieldLimit((int) FieldLimit.CANNOTJUMPDOWN.getValue());
        BotPhysicsEngine.beginDownJump(state, state.bot);
        assertFalse(state.inAir);
    }

    private static Foothold floor(int id, int y) {
        return new Foothold(new Point(-120, y), new Point(120, y), id);
    }

    private static MapleMap map(Foothold... footholds) {
        int id = nextMapId++;
        MapleMap map = new MapleMap(id, 0, 0, id, 0.0f);
        map.setMapLineBoundings(-200, 1100, -150, 150);
        FootholdTree tree = new FootholdTree(new Point(-150, -200), new Point(150, 1100));
        for (Foothold foothold : footholds) tree.insert(foothold);
        map.setFootholds(tree);
        // An escape route for the target floors; outside the fallback's direct grab range.
        map.addRope(new Rope(100, -10, 910, true));
        return map;
    }

    private static BotNavigationGraph bake(MapleMap map) {
        return BotNavigationGraphProvider.rebuildGraph(map, PROFILE);
    }

    private static List<BotNavigationGraph.Edge> downJumps(BotNavigationGraph graph, Foothold source) {
        return graph.getOutgoing(graph.regionIdByFootholdId.get(source.getId())).stream()
                .filter(e -> e.type == BotNavigationGraph.EdgeType.DROP && e.launchStepX == 0).toList();
    }

    private static BotMovementState botAt(MapleMap map, Foothold source) {
        Character bot = mock(Character.class, withSettings().stubOnly());
        Point start = new Point(0, source.getY1());
        AtomicReference<Point> position = new AtomicReference<>(start);
        when(bot.getMap()).thenReturn(map);
        when(bot.getPosition()).thenAnswer(call -> position.get());
        doAnswer(call -> {
            position.set(call.getArgument(0));
            return null;
        }).when(bot).setPosition(any(Point.class));
        BotMovementState state = new BotMovementState(bot, null);
        BotPhysicsEngine.resetMotion(state, start);
        state.groundContact = source;
        return state;
    }
}
