package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Job;
import org.gms.config.GameConfig;
import org.gms.dao.entity.GameConfigDO;
import org.gms.manager.ServerManager;
import org.gms.property.ServiceProperty;
import org.gms.server.maps.MapleMap;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;

import java.awt.Point;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.Mockito.*;

/**
 * Execution-level repro for Tower's Maze (塔的迷路, LPQ stage-5 door room 922010501):
 * the reported "climbs the middle rope halfway, stalls, down-jumps, retries, gives up"
 * loop. Drives the PRODUCTION driver tick over the real WZ geometry exactly like
 * {@link LpqStage1ExecutionSimTest}.
 *
 * <p>The room's WZ shape (verified by dumping 922010501): the party enters at the top row
 * (y=-3510, out00), and the four pass boxes sit on the -3378 island and the -2350/-2132/-1914
 * rows. WZ forbids Down+Jump in this room. The assigned mage reaches the boxes by blinking
 * between shelves and climbing the ropes, then leaves from out01 (y=-262).
 */
public class TowerMazeExecutionSimTest {

    @BeforeAll
    static void stubHostEnvironment() throws Exception {
        ApplicationContext ctx = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        ConfigService configService = mock(ConfigService.class);
        when(configService.loadGameConfigs()).thenReturn(List.<GameConfigDO>of());
        when(ctx.getBean(ConfigService.class)).thenReturn(configService);
        ServiceProperty props = mock(ServiceProperty.class);
        when(props.getLanguage()).thenReturn("zh-CN");
        when(ctx.getBean(ServiceProperty.class)).thenReturn(props);
        org.springframework.context.MessageSource messageSource =
                mock(org.springframework.context.MessageSource.class);
        when(messageSource.getMessage(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(Object[].class),
                org.mockito.ArgumentMatchers.any(java.util.Locale.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(ctx.getBean(org.mockito.ArgumentMatchers.eq("messageSource"),
                org.mockito.ArgumentMatchers.eq(org.springframework.context.MessageSource.class)))
                .thenReturn(messageSource);
        when(ctx.getBean(org.mockito.ArgumentMatchers.eq("logSource"),
                org.mockito.ArgumentMatchers.eq(org.springframework.context.MessageSource.class)))
                .thenReturn(messageSource);
        when(ctx.getBean(org.mockito.ArgumentMatchers.eq("exceptionSource"),
                org.mockito.ArgumentMatchers.eq(org.springframework.context.MessageSource.class)))
                .thenReturn(messageSource);
        var setter = ServerManager.class.getDeclaredMethod("setApplicationContext", ApplicationContext.class);
        setter.setAccessible(true);
        setter.invoke(new ServerManager(), ctx);
        GameConfig.add(config("server", "update_interval", "100"));
        org.gms.net.server.Server.getInstance();
        // Drive every GCMoveSystem wall-clock gate off a virtual clock (advanced one TICK_MS per
        // tick by tickN) instead of sleeping, so the sims run at full speed yet still see the 1s
        // down-jump cadence and 2s airborne stall elapse. Reset in @AfterAll.
        MovementClock.useVirtual(1_000_000L);
        org.junit.jupiter.api.Assumptions.assumeTrue(mapWzAvailable(),
                "Map.wz not resolvable from this working directory (sim needs the real WZ)");
    }

    @AfterAll
    static void restoreClock() {
        MovementClock.reset();
    }

    static boolean mapWzAvailable() {
        try {
            org.gms.provider.DataProvider mapSource =
                    org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.MAP);
            return mapSource.getData("Map/Map9/922010501.img") != null;
        } catch (Throwable unavailable) {
            return false;
        }
    }

    private static GameConfigDO config(String type, String key, String value) {
        GameConfigDO d = new GameConfigDO();
        d.setConfigType(type);
        d.setConfigSubType("0");
        d.setConfigCode(key);
        d.setConfigValue(value);
        d.setConfigClazz("java.lang.Long");
        return d;
    }

    private record Sim(BotMovementState st, AtomicReference<Point> pos, StringBuilder trace) {
        Point p() {
            return pos.get();
        }
    }

    private static Sim sim(int mapId, int spawnX, int spawnY, BotMovementProfile profile) {
        MapleMap map = BotNavigationMapLoader.loadMapGeometry(mapId);
        BotNavigationGraphProvider.getGraph(map, profile);

        AtomicReference<Point> pos = new AtomicReference<>(new Point(spawnX, spawnY));
        CharacterDouble bot = new CharacterDouble(777, map, pos::get,
                point -> pos.set(new Point(point))) {
            @Override public Job getJob() {
                return mapId == 922010501 ? Job.CLERIC : super.getJob();
            }
        };

        BotMovementState st = new BotMovementState(bot, null);
        st.movementProfile = profile;
        st.lastProfileRefreshMs = Long.MAX_VALUE / 4;
        st.lastMap = map;
        BotPhysicsEngine.teleportTo(st, bot, new Point(spawnX, spawnY));
        BotMovementManager.resetEntryStateAfterTeleport(st);
        return new Sim(st, pos, new StringBuilder());
    }

    private static final java.lang.reflect.Method TICK;

    static {
        try {
            TICK = GCMovementDriver.class.getDeclaredMethod("tick", BotMovementState.class);
            TICK.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Drives {@code ticks} production ticks against a virtual clock, advancing it by one TICK_MS per
     * tick so the wall-clock gates (the 1s down-jump cadence, the airborne 2s stall, portal/observer
     * timers) elapse exactly as production sees them — with zero real waiting. (The previous version
     * {@code Thread.sleep(50)}d per tick; this test alone then cost ~4.5 minutes.)
     */
    private static void tickN(Sim sim, int ticks, boolean keepActive, int mapId) {
        for (int i = 0; i < ticks; i++) {
            if (keepActive && i % 30 == 0) {
                ObserverTracker.markObservedNow(sim.st().bot.getMap());
            }
            try {
                TICK.invoke(null, sim.st());
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e.getCause() != null ? e.getCause() : e);
            }
            MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
            BotMovementState st = sim.st();
            if (i % 10 == 0) {
                sim.trace().append(String.format("t=%4d pos=%s nav=%-18s edge=%s block=%s air=%b climb=%b mt=%s%n",
                        i, sim.p(), st.lastNavDecision,
                        st.navEdge == null ? "-" : st.navEdge.type + "@" + st.navEdge.fromRegionId + "->" + st.navEdge.toRegionId,
                        st.lastEdgeBlockReason, st.inAir, st.climbing, st.moveTarget));
            }
        }
    }

    /** Mirrors GCMovement.move()'s state writes without the enable() detour. */
    private static void move(BotMovementState st, int x, int y) {
        st.following = false;
        st.farmAnchor = null;
        st.farmAnchorMapId = -1;
        st.moveTarget = new Point(x, y);
        st.moveTargetPrecise = true;
        st.moveTargetSource = "gcmove";
        st.moveBestDist = Integer.MAX_VALUE;
        st.moveProgressAtMs = MovementClock.nowMs();
    }

    private void report(String label, Sim sim) {
        StringBuilder sb = new StringBuilder("=== " + label + " (end " + sim.p() + ")\n");
        java.util.Arrays.stream(sim.trace().toString().split("\n"))
                .limit(200)
                .forEach(l -> sb.append(l).append('\n'));
        System.out.println(sb);
    }

    /** PQ-realistic macro cadence: the quest layer re-issues the move every ~1.5s beat (30 ticks),
     * resetting moveProgressAtMs. The virtual clock advances per tick, so the wall-clock gates behave
     * exactly as in production. */
    private static void beats(Sim sim, int beats, int x, int y, int mapId) {
        for (int beat = 0; beat < beats; beat++) {
            move(sim.st(), x, y);
            tickN(sim, 30, true, mapId);
        }
    }

    /**
     * THE REPORTED FAILURE, pre-fix geometry: from the -2132 box row a body that can only WALK,
     * JUMP, DROP and CLIMB has NO path up to the -3378 island (the middle rope's bottom hangs
     * above the -2461 row, unreachable from below). The engine must answer no-path — the PQ layer
     * then exits via the bottom out01 instead of stalling.
     *
     * <p>The walk-only body is the right subject since GRAPH_VERSION 73: one bake per map is
     * CLASS-NEUTRAL, so the blink edges a 2nd-job+ mage can really perform are present in every
     * map's graph and filtered per body at query time ({@code canBlink}). A mage therefore DOES
     * have a legal way back up — three 快速移动 blinks lift it row by row onto the -2461 row, and
     * the middle rope (x=15, y=-2500..-3376) reaches the island from there. Asserting "nobody can
     * return" against the unfiltered graph pinned the old per-class bake, and started failing on
     * the first mage-shaped query once the graphs merged.
     */
    @Test
    void graphKnowsTheDeepRowsCannotClimbBack() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        MapleMap map = BotNavigationMapLoader.loadMapGeometry(922010501);
        BotNavigationGraph g = BotNavigationGraphProvider.getGraph(map, profile);
        int deepRow = g.findRegionId(map, new Point(-101, -2132));
        int island = g.findRegionId(map, new Point(-106, -3378));
        System.out.println("501 regions deepRow=" + deepRow + " island=" + island);
        org.junit.jupiter.api.Assertions.assertNotEquals(island, deepRow,
                "island and deep row must be distinct regions");
        // No walking chain: findPath from the deep row must fail to reach the island's region.
        List<BotNavigationGraph.Edge> walkOnly = BotNavigationManager.findPath(g, map,
                new Point(-101, -2132), deepRow, island, new Point(-106, -3378), false);
        org.junit.jupiter.api.Assertions.assertTrue(walkOnly == null || walkOnly.isEmpty(),
                "no walk/jump/drop/climb chain may lead from the deep rows back up to the island");
        // A blinker may use its own move set — but only TELEPORT edges may be the ones that differ.
        List<BotNavigationGraph.Edge> blinking = BotNavigationManager.findPath(g, map,
                new Point(-101, -2132), deepRow, island, new Point(-106, -3378), true);
        org.junit.jupiter.api.Assertions.assertNotNull(blinking,
                "a 2nd-job mage must be able to blink up out of the deep rows");
        org.junit.jupiter.api.Assertions.assertTrue(
                blinking.stream().anyMatch(e -> e.type == BotNavigationGraph.EdgeType.TELEPORT),
                "the mage's way up is the blink it can actually cast");
    }

    @Test
    void theIslandDescentUsesTheMageSkillOnTheNoDownJumpMap() {
        MapleMap map = BotNavigationMapLoader.loadMapGeometry(922010501);
        BotNavigationGraph graph = BotNavigationGraphProvider.getGraph(map, new BotMovementProfile(105, 110));
        org.junit.jupiter.api.Assertions.assertFalse(BotPhysicsEngine.mapAllowsDownJump(map));
        org.junit.jupiter.api.Assertions.assertTrue(graph.outgoingByRegionId.values().stream().flatMap(List::stream)
                .noneMatch(edge -> edge.type == BotNavigationGraph.EdgeType.DROP && edge.launchStepX == 0));

        Point start = new Point(-194, -3510);
        Point island = new Point(-106, -3378);
        int from = graph.findRegionId(map, start);
        int to = graph.findRegionId(map, island);
        org.junit.jupiter.api.Assertions.assertNull(BotNavigationManager.findPath(graph, map, start, from, to, island, false));
        var mageRoute = BotNavigationManager.findPath(graph, map, start, from, to, island, true);
        org.junit.jupiter.api.Assertions.assertNotNull(mageRoute);
        org.junit.jupiter.api.Assertions.assertTrue(mageRoute.stream().anyMatch(edge ->
                edge.type == BotNavigationGraph.EdgeType.TELEPORT && edge.endPoint.y > edge.startPoint.y));
    }

    /**
     * From the deep rows, the bot CAN path down to the bottom exit row (out01 at y=-262).
     * Every row-to-row downward blink on the mage's descent chain executes.
     */
    @Test
    void sim501PerRowDescents() {
        int[][] rows = {
                {-78, -2350, -50, -2241},
                {-50, -2241, -50, -2132},
                {-50, -2132, -50, -2023},
                {-50, -2023, -50, -1914},
                {-50, -1914, -50, -1805},
                {-50, -1805, -50, -259},
        };
        for (int[] row : rows) {
            BotMovementProfile profile = new BotMovementProfile(105, 110);
            Sim sim = sim(922010501, row[0], row[1], profile);
            // A full-rope descent (r11 -> r12, ~1500px at ~5px/tick) needs ~400 ticks.
            for (int beat = 0; beat < 16; beat++) {
                move(sim.st(), row[2], row[3]);
                tickN(sim, 30, true, 922010501);
            }
            Point end = sim.p();
            boolean ok = Math.abs(end.y - row[3]) <= 30;
            System.out.println("501 row " + row[1] + " -> " + row[3] + " END " + end + (ok ? " OK" : " FAIL"));
            if (!ok) {
                report("501 row " + row[1] + "->" + row[3], sim);
            }
            org.junit.jupiter.api.Assertions.assertTrue(ok,
                    "row " + row[1] + " -> " + row[3] + " descent failed, ended at " + end);
        }
    }

    /**
     * The island box leg: enter at the top row, drop to the island, work the box spot — the
     * first leg of the room's intended top-down flow.
     */
    @Test
    void sim501TopRowToIslandBox() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        Sim sim = sim(922010501, -194, -3513, profile);
        beats(sim, 8, -106, -3378, 922010501);
        Point end = sim.p();
        boolean ok = Math.abs(end.x - -106) <= 30 && Math.abs(end.y - -3378) <= 30;
        System.out.println("501 island box leg END " + end + (ok ? " OK" : " FAIL"));
        report("501 top->island", sim);
        org.junit.jupiter.api.Assertions.assertTrue(ok,
                "bot should reach the island box spot (-106,-3378), ended at " + end);
    }

    /**
     * The island leg down to the first deep box row: rope x=15 down to -2500, step off to the
     * -2461 row, blink to -2350.
     */
    @Test
    void sim501IslandToFirstDeepBoxRow() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        Sim sim = sim(922010501, -106, -3378, profile);
        beats(sim, 14, -78, -2350, 922010501);
        Point end = sim.p();
        boolean ok = Math.abs(end.y - -2350) <= 30;
        System.out.println("501 island->r6 box row END " + end + (ok ? " OK" : " FAIL"));
        report("501 island->r6", sim);
        org.junit.jupiter.api.Assertions.assertTrue(ok,
                "bot should descend from the island to the -2350 box row, ended at " + end);
    }

    /**
     * THE FIX'S PAYLOAD: a bot on the deep rows paths DOWN to the bottom exit row (out01,
     * 193,-262) in one committed chain, instead of bouncing against an unreachable goal.
     */
    @Test
    void sim501DeepRowToBottomExitRow() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        Sim sim = sim(922010501, -101, -2132, profile);
        beats(sim, 20, 193, -262, 922010501);
        Point end = sim.p();
        boolean ok = Math.abs(end.x - 193) <= 40 && Math.abs(end.y - -262) <= 40;
        System.out.println("501 deep->out01 row END " + end + (ok ? " OK" : " FAIL"));
        report("501 deep->out01", sim);
        org.junit.jupiter.api.Assertions.assertTrue(ok,
                "bot should reach the out01 row (-262), ended at " + end);
    }

    /** 503 (对比组): the two-rope room is two-way — full spawn->middle->top climb works. */
    @Test
    void sim503FullClimbStillWorks() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        Sim sim = sim(922010503, 0, -221, profile);
        beats(sim, 40, -147, -3535, 922010503);
        Point end = sim.p();
        boolean ok = Math.abs(end.y - -3535) <= 30;
        System.out.println("503 spawn->top END " + end + (ok ? " OK" : " FAIL"));
        org.junit.jupiter.api.Assertions.assertTrue(ok,
                "bot should reach 503's top row (y=-3535), ended at " + end);
    }
}
