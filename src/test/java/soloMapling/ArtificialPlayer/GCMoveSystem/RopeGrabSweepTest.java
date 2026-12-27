package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.server.maps.Foothold;
import org.gms.server.maps.FootholdTree;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Rope;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.awt.Point;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RopeGrabSweepTest {
    @BeforeAll
    static void stubHost() throws Exception {
        PqParkDoorExecutionSimTest.stubHostEnvironment();
    }

    @AfterAll
    static void resetClock() {
        MovementClock.reset();
    }

    @ParameterizedTest
    @CsvSource({"211000000,270,-38,-175", "221024400,188,29,1334"})
    void noVerticalShortcutToAHangingRopeOrLadder(int mapId, int floorId, int x, int topY) {
        var map = BotNavigationMapLoader.loadMapGeometry(mapId);
        var graph = BotNavigationGraphProvider.getGraph(map);
        int floor = graph.regionIdByFootholdId.get(floorId);
        int rope = graph.findRopeRegionId(new Point(x, topY));
        assertTrue(rope >= 0);
        assertFalse(graph.getOutgoing(floor).stream().anyMatch(edge ->
                edge.toRegionId == rope && edge.launchStepX == 0));
    }

    @Test
    void topEntryChecksTheLiveHeightAtTheEdgeOfTheGrip() {
        var map = map(1, false);
        var rope = new Rope(-100, 16, 120, true);
        map.addRope(rope);
        Point feet = new Point(-92, 0);
        var state = standingAt(map, feet);
        assertNotNull(BotPhysicsEngine.simulateTopRopeEntryGrab(map, feet, rope));
        BotPhysicsEngine.queueTopRopeEntry(state, state.bot, rope, BotPhysicsEngine.firstClimbableY(rope));
        state.bot.setPosition(new Point(-92, -1));
        BotPhysicsEngine.beginTopRopeEntry(state, state.bot);
        assertFalse(state.climbing);
        assertFalse(state.ropeEntryPending);
        assertEquals(new Point(-92, -1), state.bot.getPosition());
        assertNull(BotPhysicsEngine.simulateTopRopeEntryGrab(map, state.bot.getPosition(), rope));
    }

    @Test
    void verticalEntryCannotFallBackToAJumpWhenTheBotIsTooHigh() {
        var map = map(1, false);
        map.addRope(new Rope(-100, 16, 180, false));
        var graph = BotNavigationGraphProvider.rebuildGraph(map);
        var edge = graph.getOutgoing(graph.regionIdByFootholdId.get(1)).stream()
                .filter(e -> e.type == BotNavigationGraph.EdgeType.CLIMB && e.launchStepX == 0)
                .findFirst().orElseThrow();
        var state = standingAt(map, new Point(edge.startPoint.x, -1));
        state.navEdge = edge;
        state.navTargetRegionId = edge.toRegionId;
        assertFalse(BotNavigationManager.tryExecuteCommittedEdgeAfterGroundMovement(state, edge.endPoint));
        BotPhysicsEngine.teleportTo(state, state.bot, edge.startPoint);
        assertTrue(BotNavigationManager.tryExecuteCommittedEdgeAfterGroundMovement(state, edge.endPoint));
        assertTrue(state.climbing);
    }

    @Test
    void fallbackCanStillDropThroughThePlatformPastAnUnreachableRopeHead() {
        var map = map(1, false);
        map.addRope(new Rope(-100, 17, 180, false));
        var state = standingAt(map, new Point(-100, 0));
        assertTrue(BotFallbackMovementManager.tryImmediateAction(state, state.bot.getPosition(), new Point(-100, 146)));
        assertTrue(state.downJumpPending);
    }

    @Test
    void fallbackCanWalkDownASlopeIntoTopGrabRange() {
        var map = BotNavigationMapLoader.loadMapGeometry(120000000);
        Point feet = new Point(1559, -654);
        var state = standingAt(map, feet);
        assertEquals(new Point(1545, feet.y),
                BotFallbackMovementManager.resolveSteeringTarget(state, feet, new Point(1500, -535)));
    }

    @ParameterizedTest
    @CsvSource({"1,true", "-1,false"})
    void bakeAndDriverCatchBetweenSamplesInBothDirections(int direction, boolean ladder) {
        MapleMap map = map(direction, false);
        Rope rope = new Rope(0, -200, -32, ladder);
        map.addRope(rope);
        Point launch = new Point(-65 * direction, 0);
        var profile = BotMovementProfile.base();
        int stepX = BotPhysicsEngine.walkStep(map, profile) * direction;

        // The descending step starts outside the grip horizontally and ends below the rope.
        Point predicted = BotPhysicsEngine.simulateGroundJumpRopeGrab(map, launch, stepX, rope, profile);
        assertNotNull(predicted);
        assertTrue(predicted.y < rope.bottomY());
        var state = jump(map, launch, rope, stepX);
        replayFlight(state);
        assertTrue(state.climbing);
        assertEquals(predicted, state.bot.getPosition());
    }

    @Test
    void sweepCannotGrabPastAnEarlierLanding() {
        MapleMap map = map(1, true);
        Rope rope = new Rope(0, -200, -32, false);
        map.addRope(rope);
        Point launch = new Point(-65, 0);
        var profile = BotMovementProfile.base();
        int stepX = BotPhysicsEngine.walkStep(map, profile);

        assertNull(BotPhysicsEngine.simulateGroundJumpRopeGrab(map, launch, stepX, rope, profile));
        var state = jump(map, launch, rope, stepX);
        replayFlight(state);
        assertFalse(state.climbing);
        assertEquals(-43, state.bot.getPosition().y);
    }

    @Test
    void snappingToTheGripCannotCrossASolidWall() {
        MapleMap map = map(1, false);
        var wall = new Foothold(new Point(-4, 60), new Point(-4, -140), 4);
        wall.setPrev(5);
        map.getFootholds().insert(wall);
        map.getFootholds().insert(new Foothold(new Point(-4, 60), new Point(60, 60), 5));
        Rope rope = new Rope(0, -200, -32, true);
        map.addRope(rope);

        Point launch = new Point(-65, 0);
        var profile = BotMovementProfile.base();
        int stepX = BotPhysicsEngine.walkStep(map, profile);
        assertNull(BotPhysicsEngine.simulateGroundJumpRopeGrab(map, launch, stepX, rope, profile));
        var state = jump(map, launch, rope, stepX);
        replayFlight(state);
        assertFalse(state.climbing);
        assertTrue(state.bot.getPosition().x < wall.getX1());
    }

    @Test
    void grabbingStillRequiresIntentAndAnUnlockedMovementState() {
        MapleMap map = map(1, false);
        Rope rope = new Rope(0, -200, -32, true);
        map.addRope(rope);
        Point launch = new Point(-65, 0);
        int stepX = BotPhysicsEngine.walkStep(map, BotMovementProfile.base());
        var withoutIntent = jump(map, launch, rope, stepX);
        withoutIntent.climbUpIntent = false;
        replayFlight(withoutIntent);
        assertFalse(withoutIntent.climbing);

        var locked = jump(map, launch, rope, stepX);
        locked.attackMovementLockUntilMs = MovementClock.nowMs() + 2_000;
        replayFlight(locked);
        assertFalse(locked.climbing);
    }

    private static MapleMap map(int direction, boolean intercept) {
        var map = new MapleMap(-1, 0, 0, -1, 0f);
        map.setMapLineBoundings(-300, 200, -250, 250);
        var footholds = new FootholdTree(new Point(-250, -300), new Point(250, 200));
        footholds.insert(direction > 0
                ? new Foothold(new Point(-250, 0), new Point(-64, 0), 1)
                : new Foothold(new Point(64, 0), new Point(250, 0), 1));
        footholds.insert(new Foothold(new Point(-250, 146), new Point(250, 146), 2));
        if (intercept) footholds.insert(new Foothold(new Point(-12, -43), new Point(80, -43), 3));
        map.setFootholds(footholds);
        return map;
    }

    @Test
    void aPlannedJumpGrabsTheSelectedRopeWhenAnotherRopeIsCloser() {
        MapleMap map = map(1, false);
        var other = new Rope(-40, -200, 0, false);
        var target = new Rope(0, -200, -32, true);
        map.addRope(other);
        map.addRope(target);
        Point launch = new Point(-65, 0);
        int stepX = BotPhysicsEngine.walkStep(map, BotMovementProfile.base());
        var state = jump(map, launch, target, stepX);
        replayFlight(state);
        assertEquals(target, state.climbRope);
    }

    private static BotMovementState standingAt(MapleMap map, Point launch) {
        var bot = new CharacterDouble(920700, map, null, null);
        var state = new BotMovementState(bot, null);
        BotPhysicsEngine.teleportTo(state, bot, launch);
        return state;
    }

    private static BotMovementState jump(MapleMap map, Point launch, Rope target, int stepX) {
        var state = standingAt(map, launch);
        BotMovementManager.jumpToRope(state, state.bot, target, stepX);
        return state;
    }

    private static void replayFlight(BotMovementState state) {
        for (int tick = 0; tick < 30 && state.inAir; tick++) {
            BotMovementManager.tickAirborne(state, null);
            MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
        }
        assertFalse(state.inAir);
    }
}
