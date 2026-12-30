package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.net.opcodes.SendOpcode;
import org.gms.net.packet.Packet;
import org.gms.provider.DataProviderFactory;
import org.gms.provider.wz.WZFiles;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.FootholdTree;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.MapTrap;
import org.gms.server.maps.Rope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OrbisPqData;

import java.awt.Point;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class BotMapTrapTest {
    private static final int MUSIC = OrbisPqData.STAGE_MUSIC;
    private static List<MapTrap> layout;
    private static BotMapTrapProvider traps;

    @BeforeAll
    static void boot() throws Exception {
        assumeTrue(Files.isRegularFile(WZFiles.MAP.getBaseFile().resolve("Obj/trap.img.xml")));
        PqParkDoorExecutionSimTest.stubHostEnvironment();
        layout = BotNavigationMapLoader.loadMapGeometry(MUSIC).getTraps();
        traps = new BotMapTrapProvider(layout, 0);
    }

    @BeforeEach
    void startClock() {
        MovementClock.useVirtual(1_000_000);
    }

    @AfterEach
    void reset() {
        ObserverTracker.observe(Set.of(), Set.of(), MovementClock.nowMs() + 10_000);
        MovementClock.reset();
    }

    @ParameterizedTest
    @CsvSource({"-2521,-269,2330", "-2339,-270,2830", "-1167,-450,3330"})
    void spikesShareTheExtensionFramesButHaveDistinctRestPeriods(int x, int y, int period) {
        Point feet = new Point(x, y - 78);
        assertNull(traps.firstHit(null, feet, 0, 399));
        assertNotNull(traps.firstHit(null, feet, 0, 420));
        feet.y = y;
        assertNotNull(traps.firstHit(null, feet, 0, 1329));
        assertNull(traps.firstHit(null, feet, 0, 1330));
        assertNull(traps.firstHit(null, feet, 0, period - 1));
        assertNotNull(traps.firstHit(feet, feet, period - 50, period));
    }

    @Test
    void aTenMillisecondFrameOnlyHitsThePartOfTheJumpInsideItsWindow() {
        Point high = new Point(-2521, -352);
        assertNotNull(traps.firstHit(high, high, 385, 435));
        assertTrue(traps.blocksLine(high, high, 100, 12));
        assertFalse(traps.blocksLine(high, high, 410, 12));
        assertNull(traps.firstHit(high, high, 410, 460));
        assertNull(traps.firstHit(new Point(-2581, -352), high, 385, 435));
        assertNotNull(traps.firstHit(new Point(-2561, -352), new Point(-2481, -352), 380, 430));
    }

    @Test
    void theRetractingSpikeDoesNotOwnTheFirstInstantOfItsRestFrame() {
        Point outside = new Point(-2547, -270);
        Point rim = new Point(-2542, -270);
        assertNotNull(traps.firstHit(outside, rim, 1279, 1329));
        assertNull(traps.firstHit(outside, rim, 1280, 1330));
        assertNull(traps.firstHit(outside, new Point(-2537, -270), 1305, 1355));
        assertNotNull(traps.firstHit(outside, new Point(-2536, -270), 1305, 1355));
    }

    @Test
    void afterAnInterruptedTickOnlyTheCurrentJavelinPositionCanHit() {
        Point feet = new Point(-1777, -801);
        assertNull(traps.firstHit(feet, feet, 1000, 2200));
        assertNotNull(traps.firstHit(feet, feet, 1000, 1355));
        assertNull(traps.firstHit(feet, feet, 1000, 1703));
    }

    @ParameterizedTest
    @CsvSource({"0,500,0", "625,354,0", "1000,155,0", "1250,0,0", "2500,-500,1",
            "3000,-405,1", "3750,0,1", "5000,500,0", "10000,500,0"})
    void javelinsFollowTheClientPixelPositionsAndReverseEveryHalfCycle(long ms, int offset, int direction) {
        assertJavelinAt(-1711 + offset, -801, ms, direction);
        assertJavelinAt(-1713 - offset, -715, ms, 1 - direction);
    }

    private static void assertJavelinAt(int x, int y, long ms, int direction) {
        var hit = new BotMapTrapProvider.Hit(1, direction, -1);
        for (int side : new int[]{-1, 1}) {
            assertEquals(hit, traps.firstHit(null, new Point(x + side * 11, y), -1, ms));
            assertNull(traps.firstHit(null, new Point(x + side * 12, y), -1, ms));
        }
    }

    @ParameterizedTest
    @CsvSource({"-1711,-801,0", "-1713,-715,1"})
    void oppositeJavelinsCrossAStationaryBotBetweenSamples(int x, int y, int direction) {
        Point feet = new Point(x, y);
        assertNull(traps.firstHit(null, feet, 0, 1225));
        assertNull(traps.firstHit(null, feet, 0, 1275));
        assertEquals(new BotMapTrapProvider.Hit(1, direction, -1), traps.firstHit(feet, feet, 1225, 1275));
        assertEquals(new BotMapTrapProvider.Hit(1, 1 - direction, -1), traps.firstHit(feet, feet, 3725, 3775));
    }

    @ParameterizedTest
    @CsvSource({"2500,-2222", "5000,-1200"})
    void javelinReachesItsLastPixelBetweenTicksAcrossATurn(int turn, int rim) {
        Point feet = new Point(rim, -801);
        assertNull(traps.firstHit(null, feet, -1, turn - 40));
        assertNull(traps.firstHit(null, feet, -1, turn + 40));
        assertNotNull(traps.firstHit(feet, feet, turn - 40, turn + 40));
        assertTrue(traps.blocksLine(feet, feet, turn - 390, 15));
    }

    @ParameterizedTest
    @CsvSource({"2500,-2203,6,0", "5000,-1219,-6,1"})
    void recoilFollowsTheJavelinWhenContactOccursWithinTheTick(int turn, int x, int step, int incoming) {
        // The falling bot clips the top corner and leaves the box before the javelin turns.
        Point from = new Point(x, -814);
        Point to = new Point(x + step, -804);
        var hit = new BotMapTrapProvider.Hit(1, incoming, -1);
        assertEquals(hit, traps.firstHit(from, to, turn - 40, turn + 10));
        assertEquals(hit, traps.firstHit(from, to, turn - 50, turn));
        // Falling 25 px over 50 ms reaches the top edge exactly 28 ms in, at the turn.
        assertEquals(new BotMapTrapProvider.Hit(1, 1 - incoming, -1), traps.firstHit(
                new Point(x, -826), new Point(x, -801), turn - 28, turn + 22));
    }

    private static MapleMap musicInstance() {
        MapleMap map = mock(MapleMap.class);
        when(map.getId()).thenReturn(MUSIC);
        when(map.getTraps()).thenReturn(layout);
        when(map.getTrapStartTime()).thenReturn(MovementClock.nowMs());
        return map;
    }

    private static MapleMap ready(MapleMap source) {
        MapleMap map = spy(source);
        doReturn(MovementClock.nowMs()).when(map).getTrapStartTime();
        return map;
    }

    @Test
    void loadingAndRapidReentryUseTheHostClockEvenWhenTheBotArrivesLate() {
        MapleMap map = musicInstance();
        when(map.getTrapStartTime()).thenReturn(0L);
        GCMovement.markObservedNow(map);
        MovementClock.advance(930);
        assertNull(ObserverTracker.traps(map));
        when(map.getTrapStartTime()).thenReturn(MovementClock.nowMs());
        MovementClock.advance(1250);
        ObserverTracker.markObservedNow(map); // A bot joins the first player.
        var running = ObserverTracker.traps(map);
        GCMovement.markObservedNow(map);
        assertSame(running, ObserverTracker.traps(map));
        long now = MovementClock.nowMs();
        Point center = new Point(-1711, -801);
        assertNotNull(ObserverTracker.traps(map).firstHit(null, center, -1, now));

        // Both players left, then one came back while the old provider was still retained.
        when(map.getTrapStartTime()).thenReturn(0L);
        GCMovement.markObservedNow(map);
        assertNull(ObserverTracker.traps(map));
        when(map.getTrapStartTime()).thenReturn(now);
        assertNull(ObserverTracker.traps(map).firstHit(null, center, -1, now));
        assertNotNull(ObserverTracker.traps(map).firstHit(null, new Point(-1211, -801), -1, now));
    }

    @Test
    void observationAndFirstContactUseOnlyTheHostLayout() {
        MapleMap town = BotNavigationMapLoader.loadMapGeometry(100000000);
        MapleMap linked = ready(BotNavigationMapLoader.loadMapGeometry(910033216));
        assertEquals(BotNavigationMapLoader.loadMapGeometry(910033200).getTraps(), linked.getTraps());
        assertEquals(4, linked.getTraps().size());
        try (var data = mockStatic(DataProviderFactory.class)) {
            ObserverTracker.markObservedNow(town);
            assertNull(ObserverTracker.traps(town));
            ObserverTracker.markObservedNow(linked);
            assertNotNull(ObserverTracker.traps(linked));
            BotMovementState state = botAt(linked, new Point(1397, 528));
            BotContactDamage.tickMobDamage(state, state.bot, mock(RandomGenerator.class));
            verify(state.bot).safeAddHP(-1);
            data.verifyNoInteractions();
        }
    }

    @Test
    void observersShareOneClockOnlyWithinTheirOwnRun() {
        MapleMap first = musicInstance();
        ObserverTracker.markObservedNow(first);
        MovementClock.advance(1500);
        MapleMap second = musicInstance();
        ObserverTracker.markObservedNow(first);
        ObserverTracker.markObservedNow(second);
        Point feet = new Point(-2521, -269);
        long now = MovementClock.nowMs();
        assertNull(ObserverTracker.traps(first).firstHit(null, feet, 0, now));
        assertNotNull(ObserverTracker.traps(second).firstHit(null, feet, 0, now));
        ObserverTracker.observe(Set.of(first), Set.of(), now + 2500);
        assertNull(ObserverTracker.traps(second));
        MovementClock.advance(2500);
        when(second.getTrapStartTime()).thenReturn(MovementClock.nowMs());
        ObserverTracker.markObservedNow(second);
        assertNull(ObserverTracker.traps(second).firstHit(
                new Point(-2571, -270), new Point(-2471, -270), now, MovementClock.nowMs()));
    }

    private static BotMovementState botAt(Point feet) {
        return botAt(musicInstance(), feet);
    }

    private static BotMapTrapProvider isolated(int mapId, int x, int y) {
        var trap = BotNavigationMapLoader.loadMapGeometry(mapId).getTraps().stream()
                .filter(t -> t.x() == x && t.y() == y).findFirst().orElseThrow();
        return new BotMapTrapProvider(List.of(trap), 0);
    }

    @Test
    void verticalAndEllipticalMotionUseTheConfiguredPeriodAndBothAxes() {
        var vertical = isolated(105040313, 450, -1081);
        Point center = new Point(450, -1081);
        assertNull(vertical.firstHit(null, center, -1, 0));
        assertNotNull(vertical.firstHit(null, new Point(450, -881), -1, 0));
        assertNotNull(vertical.firstHit(null, center, -1, 500));
        assertNotNull(vertical.firstHit(null, new Point(450, -1281), -1, 1000));
        assertTrue(vertical.blocksLine(center, center, 250, 6));
        var saw = isolated(105040314, 944, -869);
        assertNotNull(saw.firstHit(null, new Point(1044, -869), -1, 0));
        assertNotNull(saw.firstHit(null, new Point(944, -789), -1, 1000));
        assertNotNull(saw.firstHit(null, new Point(844, -869), -1, 2000));
        assertNotNull(saw.firstHit(null, new Point(944, -949), -1, 3000));
        assertNull(saw.firstHit(null, new Point(944, -869), -1, 0));
    }

    @Test
    void flippedSpearMirrorsItsActiveFrameAndRecoil() {
        var spear = isolated(105040316, 931, -779);
        assertNull(spear.firstHit(null, new Point(861, -779), -1, 0));
        assertEquals(new BotMapTrapProvider.Hit(60, 1, -1),
                spear.firstHit(null, new Point(1001, -779), -1, 0));
    }

    @Test
    void scrollingLayerCombinesFlowWithItsLocalMotion() {
        var ghost = isolated(670010600, -10256, 336);
        Point start = new Point(-10256 - 100 + 180, 316);
        assertNotNull(ghost.firstHit(null, start, -1, 0));
        assertNull(ghost.firstHit(null, start, -1, 6000));
        assertNotNull(ghost.firstHit(null, new Point(start.x + 840, start.y), -1, 6000));
    }

    @Test
    void scriptedPillarsStartAtTheCenterOnActivationAndResetWithoutSweeping() {
        var map = ready(BotNavigationMapLoader.loadMapGeometry(610030300));
        ObserverTracker.markObservedNow(map);
        Point center = new Point(-359, 30), right = new Point(91, 30);
        var idle = ObserverTracker.traps(map);
        assertNull(idle.firstHit(null, right, -1, MovementClock.nowMs()));
        map.moveEnvironment("menhir2", 1);
        var moving = ObserverTracker.traps(map);
        long start = map.getTraps().stream().filter(t -> t.x() == center.x).findFirst().orElseThrow().changedAt();
        assertNotNull(moving.firstHit(null, center, -1, start));
        assertNull(moving.firstHit(null, center, -1, start + 2375));
        assertNotNull(moving.firstHit(null, right, -1, start + 2375));
        assertTrue(moving.blocksLine(right, right, start + 2100, 6));
        map.moveEnvironment("menhir0", 1);
        var both = ObserverTracker.traps(map);
        long vertical = map.getTraps().stream().filter(t -> t.x() == 226).findFirst().orElseThrow().changedAt();
        assertNotNull(both.firstHit(null, new Point(226, 1442), -1, vertical + 4500));
        assertNotNull(both.firstHit(null, right, -1, start + 2375));
        map.moveEnvironment("menhir2", 0);
        var reset = ObserverTracker.traps(map);
        long stop = map.getTraps().stream().filter(t -> t.x() == center.x).findFirst().orElseThrow().changedAt();
        assertNull(reset.firstHit(center, right, stop - 25, stop + 25));
        assertNotNull(reset.firstHit(null, center, -1, stop + 2375));
    }

    @Test
    void leverSpearStrikesOncePerActivation() {
        var map = ready(BotNavigationMapLoader.loadMapGeometry(920010910));
        ObserverTracker.markObservedNow(map);
        Point feet = new Point(-305, 354);
        assertFalse(ObserverTracker.traps(map).blocksLine(feet, feet, MovementClock.nowMs(), 20));
        for (int i = 0; i < 2; i++) {
            map.moveEnvironment("trap1", 1);
            var spears = ObserverTracker.traps(map);
            long start = map.getTraps().getFirst().changedAt();
            assertNull(spears.firstHit(null, feet, -1, start + 39));
            assertEquals(1000, spears.firstHit(null, feet, -1, start + 40).damage());
            assertFalse(spears.blocksLine(feet, feet, start + 500, 30));
            assertNull(spears.firstHit(null, feet, -1, start + 800));
        }
    }

    @Test
    void extinguishedTorchesDoNotHurtAndIgnitionIsNotRepeated() {
        var map = ready(BotNavigationMapLoader.loadMapGeometry(610030400));
        ObserverTracker.markObservedNow(map);
        Point feet = new Point(-365, -695);
        map.toggleEnvironment("a1");
        var fire = ObserverTracker.traps(map);
        long start = map.getTraps().getFirst().changedAt();
        assertNull(fire.firstHit(null, feet, -1, start));
        assertEquals(400, fire.firstHit(null, feet, -1, start + 1200).damage());
        assertTrue(fire.blocksLine(feet, feet, start + 2400, 1));
        map.toggleEnvironment("a1");
        assertNull(ObserverTracker.traps(map).firstHit(null, feet, -1, start + 2400));
    }

    @ParameterizedTest
    @CsvSource({"100000003,1836,-25,0,40", "105040313,941,-1485,500,1", "280020000,-369,-95,0,250",
            "910033216,1397,528,0,1", "920010700,29,-605,0,1", "610030300,813,36,0,4750",
            "980043100,237,163,1250,1", "980044100,238,163,1000,1"})
    void liveGeometryAllowsKnockbackOutsideTheMusicRoom(int mapId, int x, int y, int elapsed, int hpLoss) {
        var map = ready(BotNavigationMapLoader.loadMapGeometry(mapId));
        var state = botAt(map, new Point(x, y));
        MovementClock.advance(elapsed);
        BotContactDamage.tickMobDamage(state, state.bot);
        verify(state.bot).safeAddHP(-hpLoss);
        assertTrue(state.mobHitCooldownMs > 0);
        assertTrue(state.inAir);
        assertTrue(state.fixedAirArc);
    }

    private static BotMovementState botAt(MapleMap map, Point feet) {
        Character bot = mock(Character.class);
        int id = map.getId();
        when(bot.getMap()).thenReturn(map);
        when(bot.getMapId()).thenReturn(id);
        when(bot.getId()).thenReturn(890034);
        when(bot.getJob()).thenReturn(Job.BEGINNER);
        when(bot.getHp()).thenReturn(5000);
        when(bot.getCurrentMaxHp()).thenReturn(5000);
        when(bot.getPosition()).thenAnswer(i -> new Point(feet));
        BotMovementState state = new BotMovementState(bot, null);
        state.alertResetScheduled = true;
        ObserverTracker.markObservedNow(map);
        return state;
    }

    @Test
    void aBrakedStairJumpChecksTheSpikeAtItsActualLanding() {
        var profile = new BotMovementProfile(160, 123);
        var room = BotNavigationMapLoader.loadMapGeometry(OrbisPqData.TREASURE_MAP);
        var graph = BotNavigationGraphProvider.getGraph(room, profile);
        int target = graph.regionIdByFootholdId.get(245);
        var jump = graph.getOutgoing(graph.regionIdByFootholdId.get(250)).stream()
                .filter(edge -> edge.type == BotNavigationGraph.EdgeType.JUMP && edge.toRegionId == target)
                .findFirst().orElseThrow();
        assertTrue(jump.brakeInAir);
        var bounds = new MapTrap.Bounds(-4, -8, 4, 0);
        var spike = new MapTrap.Template(1, 0, List.of(new MapTrap.Frame(1000, bounds)), bounds);
        var trap = new MapTrap(jump.endPoint.x, jump.endPoint.y, spike);
        var state = botAt(ready(new MapleMap(-1, 0, 0, -1, 0f, List.of(trap))), jump.startPoint);
        state.movementProfile = profile;
        BotContactDamage.tickMobDamage(state, state.bot);
        assertTrue(BotTrapAvoidance.waitForLaunch(state, jump));
    }

    @Test
    void aBlockedWalkReactsLateAndNeverWaitsIndefinitely() {
        Point feet = new Point(0, 0);
        var bounds = new MapTrap.Bounds(-8, -10, 8, 0);
        var alwaysUp = new MapTrap.Template(1, 0, List.of(new MapTrap.Frame(1000, bounds)), bounds);
        MapleMap map = ready(new MapleMap(-1, 0, 0, -1, 0f, List.of(new MapTrap(60, 0, alwaysUp))));
        BotMovementState state = botAt(map, feet);
        Point target = new Point(120, 0);
        for (int t = 0; t <= 1550; t += 50) {
            BotContactDamage.tickMobDamage(state, state.bot);
            // Navigation checks the launch position before the driver decides to wait.
            state.navBlockedPosTicks++;
            boolean wait = BotTrapAvoidance.waitForPath(state, target, true);
            assertEquals(t >= 200 && t < 1500, wait, "time " + t);
            if (wait) assertEquals(0, state.navBlockedPosTicks);
            else feet.x += 6;
            MovementClock.advance(50);
        }
    }

    @Test
    void immunityAndRepositioningDiscardAPendingDodge() {
        Point feet = new Point(-2571, -270);
        BotMovementState state = botAt(feet);
        Point target = new Point(-2471, -270);
        BotContactDamage.tickMobDamage(state, state.bot);
        assertFalse(BotTrapAvoidance.waitForPath(state, target, true));
        assertNotNull(state.trapWarning);
        state.mobHitCooldownMs = 500;
        MovementClock.advance(200);
        BotContactDamage.tickMobDamage(state, state.bot);
        assertNull(state.trapWarning);
        assertEquals(-1, state.lastTrapCheckMs);
        state.mobHitCooldownMs = 0;
        BotContactDamage.tickMobDamage(state, state.bot);
        assertFalse(BotTrapAvoidance.waitForPath(state, target, true));
        assertNotNull(state.trapWarning);
        BotMovementManager.resetEntryStateAfterTeleport(state);
        assertNull(state.trapWarning);
        assertEquals(-1, state.lastTrapCheckMs);
    }

    @Test
    void aBotAlreadyInTheJavelinLaneDoesNotStopInItsPath() {
        Point feet = new Point(-1711, -801);
        BotMovementState state = botAt(feet);
        Point target = new Point(-1621, -801);
        MovementClock.advance(750);
        BotContactDamage.tickMobDamage(state, state.bot);
        assertFalse(BotTrapAvoidance.waitForPath(state, target, true));
        MovementClock.advance(200);
        BotContactDamage.tickMobDamage(state, state.bot);
        assertFalse(BotTrapAvoidance.waitForPath(state, target, true));
        assertNotNull(state.trapWarning);
        assertNotNull(traps.firstHit(null, feet, -1, 1250));
    }

    @ParameterizedTest
    @CsvSource({"-2546,1", "-2541,2"})
    void immunityExpiresAtTheCurrentFeetWithoutReplayingTheLastImmuneStep(int x, int hits) {
        Point feet = new Point(-2521, -270);
        BotMovementState state = botAt(feet);
        RandomGenerator random = mock(RandomGenerator.class);
        BotContactDamage.tickMobDamage(state, state.bot, random);
        for (int t = 50; t <= 2500; t += 50) {
            MovementClock.advance(50);
            ObserverTracker.markObservedNow(state.bot.getMap());
            feet.x = t == 2500 ? x : t == 2450 ? -2541 : -2546;
            BotContactDamage.tickMobDamage(state, state.bot, random);
        }
        verify(state.bot, times(hits)).safeAddHP(-1);
        verifyNoInteractions(random);
    }

    @Test
    void aTrapHitInterruptsAMidairRopeGrabWithoutRollingForRecoil() {
        BotMovementState state = botAt(new Point(-2521, -270));
        Rope target = new Rope(-2571, -420, -300, false);
        BotPhysicsEngine.beginRopeJump(state, state.bot, target, -6);
        float verticalSpeed = state.velY;
        RandomGenerator random = mock(RandomGenerator.class);

        BotContactDamage.tickMobDamage(state, state.bot, random);

        verify(state.bot).safeAddHP(-1);
        verifyNoInteractions(random);
        assertTrue(state.airVelX > 0);
        assertEquals(verticalSpeed, state.velY);
        assertFalse(state.climbUpIntent);
        assertNull(state.ropeJumpTarget);
    }

    @Test
    void rejectedKnockbackOverAGapStillAllowsThePlannedRopeGrab() {
        var spike = layout.stream().map(MapTrap::template).filter(t -> t.moveW() == 0).findFirst().orElseThrow();
        var map = ready(new MapleMap(-1, 0, 0, -1, 0f, List.of(new MapTrap(-40, -52, spike))));
        map.setMapLineBoundings(-300, 200, -250, 250);
        var floors = new FootholdTree(new Point(-250, -300), new Point(250, 200));
        floors.insert(new Foothold(new Point(-250, 0), new Point(-64, 0), 1));
        // The far bank keeps the rope inside the playable X bounds without providing a landing below.
        floors.insert(new Foothold(new Point(190, -200), new Point(250, -200), 2));
        map.setFootholds(floors);
        var rope = new Rope(0, -200, -32, false);
        map.addRope(rope);
        var bot = new CharacterDouble(920700, map, null, null) {
            int hp = 5000;
            @Override public int getCurrentMaxHp() { return 5000; }
            @Override public int getHp() { return hp; }
            @Override public int safeAddHP(int delta) { hp += delta; return delta; }
            @Override public void updatePartyMemberHP() {}
        };
        var state = new BotMovementState(bot, null);
        state.alertResetScheduled = true;
        ObserverTracker.markObservedNow(map);
        Point launch = new Point(-65, 0);
        int stepX = BotPhysicsEngine.walkStep(map);
        assertNotNull(BotPhysicsEngine.simulateGroundJumpRopeGrab(map, launch, stepX, rope));
        BotPhysicsEngine.teleportTo(state, bot, launch);
        BotPhysicsEngine.beginRopeJump(state, bot, rope, stepX);
        for (int i = 0; i < 7; i++) {
            BotPhysicsEngine.stepAirborne(state, bot);
            MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
        }
        BotContactDamage.tickMobDamage(state, bot);
        assertEquals(4999, bot.getHp());
        assertSame(rope, state.ropeJumpTarget);
        assertTrue(state.climbUpIntent);
        for (int i = 0; i < 10 && state.inAir; i++) {
            BotPhysicsEngine.stepAirborne(state, bot);
            MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
        }
        assertSame(rope, state.climbRope);
    }

    @Test
    void spikeAlwaysKnocksBackAndSharesTheDamageCooldown() {
        RandomGenerator random = mock(RandomGenerator.class);
        Point feet = new Point(-2571, -270);
        BotMovementState state = botAt(feet);
        Character bot = state.bot;
        BotContactDamage.tickMobDamage(state, bot, random);
        feet.x = -2471;
        MovementClock.advance(50);
        BotMovementManager.resetEntryStateAfterTeleport(state);
        BotContactDamage.tickMobDamage(state, bot, random);
        assertFalse(state.inAir);
        feet.x = -2571;
        MovementClock.advance(50);
        long lock = MovementClock.nowMs() + 500;
        state.attackMovementLockUntilMs = lock;
        BotContactDamage.tickMobDamage(state, bot, random);
        assertTrue(state.inAir);
        assertEquals(0, state.attackMovementLockUntilMs);
        assertTrue(state.mobHitCooldownMs > 0);
        feet.x = -2521;
        MovementClock.advance(50);
        BotContactDamage.tickMobDamage(state, bot, random);
        verifyNoInteractions(random);
        verify(bot).safeAddHP(-1);
        verify(bot).updatePartyMemberHP();
        verify(bot.getMap()).broadcastMessage(eq(bot), argThat((Packet packet) -> {
            ByteBuffer p = ByteBuffer.wrap(packet.getBytes()).order(ByteOrder.LITTLE_ENDIAN);
            return p.getShort() == SendOpcode.DAMAGE_PLAYER.getValue() && p.getInt() == bot.getId()
                    && p.get() == -3 && p.getInt() == 0 && p.getInt() == 1 && p.getInt() == 0 && p.get() == 0;
        }), eq(false));
        assertNull(BotContactDamage.lastAttacker(bot.getId()));
    }
}
