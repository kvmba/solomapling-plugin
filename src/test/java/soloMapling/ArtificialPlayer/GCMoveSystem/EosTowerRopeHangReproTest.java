package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.config.GameConfig;
import org.gms.dao.entity.GameConfigDO;
import org.gms.manager.ServerManager;
import org.gms.property.ServiceProperty;
import org.gms.server.maps.MapleMap;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.ApplicationContext;

import java.awt.Point;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 玩具塔 (Eos Tower 221020100..221024400) rope-hang repro: drive the PRODUCTION driver
 * tick over the REAL floor geometry with the training-bot movement pattern. The reported
 * bug: large numbers of bots hang mid-rope / at rope tops on floors 1-100 and never resume.
 *
 * Eos Tower floors are pure ladder-shafts: every rope is a LADDER (l=1) whose top lands on
 * a narrow two-tread landing, and floor rows sit ~150-300px apart vertically.
 */
public class EosTowerRopeHangReproTest {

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
        org.junit.jupiter.api.Assumptions.assumeTrue(mapWzAvailable(),
                "Map.wz not resolvable from this working directory (sim needs the real WZ)");
        // Virtual clock: these sims drive the production tick in a tight loop, so a
        // wall clock would freeze every time-based gate and force a real sleep per tick.
        MovementClock.useVirtual(1_000_000L);
    }

    @AfterAll
    static void restoreClock() {
        MovementClock.reset();
    }

    static boolean mapWzAvailable() {
        try {
            org.gms.provider.DataProvider mapSource =
                    org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.MAP);
            return mapSource.getData("Map/Map2/221020400.img") != null;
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
        org.gms.client.Character bot = mock(org.gms.client.Character.class, RETURNS_DEEP_STUBS);
        when(bot.getMap()).thenReturn(map);
        when(bot.getMapId()).thenReturn(mapId);
        when(bot.getId()).thenReturn(777);
        when(bot.getHp()).thenReturn(5000);
        when(bot.getChair()).thenReturn(0);
        when(bot.getPosition()).thenAnswer(inv -> pos.get());
        // Pin every accessor the driver reads on EVERY tick. With RETURNS_DEEP_STUBS an unstubbed
        // call builds a fresh mock chain each time (5-20us); the driver touches these dozens of times
        // per tick, which measured ~1.5ms/tick of pure Mockito overhead. Pinning is also faithful:
        // a deep-stub getJob()/getStance() answers garbage, not a real adventurer.
        when(bot.getStance()).thenReturn(0); // STAND: not climbing, not swimming
        when(bot.getBuffedValue(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        when(bot.getTotalMoveSpeedStat()).thenReturn(100);
        when(bot.getTotalJumpStat()).thenReturn(100);
        // NOTE: a real Inventory stub, NOT null. BotAttack.resolveEquippedWeaponType calls
        // chr.getInventory(InventoryType.EQUIPPED).getItem(...) with no null check, so a
        // null here NPEs the combat beat. An empty stub keeps the no-weapon path (the same
        // thing RETURNS_DEEP_STUBS used to hand back) without the per-call mock-chain cost.
        when(bot.getInventory(org.mockito.ArgumentMatchers.any())).thenReturn(
                mock(org.gms.client.inventory.Inventory.class, RETURNS_DEEP_STUBS));
        when(bot.getParty()).thenReturn(null);
        doAnswer(inv -> {
            pos.set(new Point(inv.getArgument(0)));
            return null;
        }).when(bot).setPosition(any());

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

    private static void tickN(Sim sim, int ticks, int mapId) {
        for (int i = 0; i < ticks; i++) {
            if (i % 30 == 0) {
                ObserverTracker.markObservedNow(sim.st().bot.getMap());
            }
            try {
                TICK.invoke(null, sim.st());
                MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e.getCause() != null ? e.getCause() : e);
            }
            BotMovementState st = sim.st();
            if (i % 5 == 0) {
                sim.trace().append(String.format("t=%4d pos=%s nav=%-18s edge=%s block=%s air=%b climb=%b warmup=%b mt=%s%n",
                        i, sim.p(), st.lastNavDecision,
                        st.navEdge == null ? "-" : st.navEdge.type + "@" + st.navEdge.fromRegionId + "->" + st.navEdge.toRegionId
                                + (st.navEdge.launchStepX != 0 ? " lsx=" + st.navEdge.launchStepX : ""),
                        st.lastEdgeBlockReason,
                        st.inAir, st.climbing,
                        st.graphWarmupFallback, st.moveTarget));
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

    /**
     * Floor 5 (221020400): spawn near the bottom (st01 at y=1886), climb the bottom ladder
     * (x=3, span y 1904..2160) UP and then DOWN again — the pattern of a bot whose grind
     * target is the floor below. Hanging on the ladder and never resuming is the bug.
     */
    @Test
    void simFloor5LadderUpDown() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        MapleMap map = BotNavigationMapLoader.loadMapGeometry(221020400);
        System.out.println("== 221020400 ropes: " + map.getRopes().size());
        map.getRopes().forEach(r -> System.out.println(
                "   rope x=" + r.x() + " span=[" + Math.min(r.y1(), r.y2()) + "," + Math.max(r.y1(), r.y2()) + "] ladder=" + r.isLadder()));

        Sim sim = sim(221020400, 4, 1886, profile);
        // Leg 1: up to the landing at y~1886 above the bottom ladder (st01 level)
        move(sim.st(), 3, 1886);
        tickN(sim, 60, 221020400);
        Point afterUp = sim.p();
        System.out.println("floor5 up END " + afterUp);
        report("floor5 up", sim);

        // Leg 2: climb DOWN to the bottom floor row (y=2160)
        move(sim.st(), 3, 2150);
        tickN(sim, 60, 221020400);
        Point afterDown = sim.p();
        System.out.println("floor5 down END " + afterDown);
        report("floor5 down", sim);
        org.junit.jupiter.api.Assertions.assertTrue(afterDown.y >= 2100,
                "bot should reach the bottom row, ended at " + afterDown);
    }

    /**
     * Floor 5: cross-floor trek — from the st01 level to the TOP of the map (top00 portal
     * at (220,148)). A big map: the bot must chain ~6 ladders. The stuck-on-rope report.
     */
    @Test
    void simFloor5ClimbToTop() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        Sim sim = sim(221020400, 4, 1886, profile);
        for (int beat = 0; beat < 24; beat++) {
            move(sim.st(), 220, 148);
            tickN(sim, 30, 221020400);
        }
        Point end = sim.p();
        System.out.println("floor5 -> top END " + end);
        report("floor5 -> top", sim);
        org.junit.jupiter.api.Assertions.assertTrue(end.y <= 400,
                "bot should climb to the top row, ended at " + end);
    }

    /**
     * Floor 100 (221024400): the deep descent — from the spawn (y=1435) DOWN to the
     * in00 portal at (168, 2). The map's ladder rows descend ~2000px.
     */
    @Test
    void simFloor100Descend() {
        BotMovementProfile profile = new BotMovementProfile(105, 110);
        Sim sim = sim(221024400, -162, 1435, profile);
        for (int beat = 0; beat < 20; beat++) {
            move(sim.st(), 168, 2);
            tickN(sim, 30, 221024400);
        }
        Point end = sim.p();
        System.out.println("floor100 descend END " + end);
        report("floor100 descend", sim);
        org.junit.jupiter.api.Assertions.assertTrue(end.y <= 300,
                "bot should descend to the in00 row (y=2), ended at " + end);
    }

    @ParameterizedTest(name = "{0} to {1}, observed={7}, onRope={8}")
    @CsvSource({
            "221024400, 221024300, 179, 643, st00, -6, 1950, true, false",
            "221024400, 221024300, 179, 643, st00, -6, 1950, false, false",
            "221024400, 221024300, -6, 1800, st00, -6, 1950, true, true",
            "221024300, 221024200, 13, 757, st00, -11, 2237, false, false",
            "221024300, 221024400, -9, 2037, st01, 3, 436, true, false",
            "222000001, 222000000, 0, 0, in00, -51, -463, true, false"
    })
    void crossesShaftThroughItsReachablePortal(int sourceId, int destinationId, int startX, int startY,
                                               String entry, int exitX, int exitY, boolean observed, boolean onRope)
            throws Exception {
        Point entrance = crossShaft(sourceId, destinationId, startX, startY, entry, exitY, observed, onRope);
        assertEquals(exitX, entrance.x, "must enter on the rope");
        assertTrue(Math.abs(entrance.y - exitY) <= 12, () -> "missed the rope trigger: " + entrance);
    }

    @Test
    void reachesTheTopPlatformBeforeTakingTheWalkInPortal() throws Exception {
        Point exit = new Point(-47, -2056);
        Point entrance = crossShaft(221020500, 221020600, -182, 38, "under00", exit.y, false, false);
        assertEquals(exit.y, entrance.y, "must land on the exit platform");
        // GCTravel can enter within 35 px of the door before the last step to its centre.
        assertTrue(Math.abs(entrance.x - exit.x) <= 35, () -> "entered away from the door: " + entrance);
    }

    @SuppressWarnings("unchecked")
    private static Point crossShaft(int sourceId, int destinationId, int startX, int startY,
                                    String entry, int exitY, boolean observed, boolean onRope) throws Exception {
        Sim sim = sim(sourceId, startX, startY, BotMovementProfile.base());
        BotMovementState state = sim.st();
        var bot = state.bot;
        MapleMap map = bot.getMap();
        if (onRope) {
            var rope = map.getRopes().stream()
                    .filter(r -> r.x() == startX && r.topY() < startY && startY < r.bottomY())
                    .findFirst().orElseThrow();
            BotPhysicsEngine.attachToRope(state, bot, rope, startY);
        }
        MapleMap destination = BotNavigationMapLoader.loadMapGeometry(destinationId);
        when(bot.getEventInstance().getMapInstance(destinationId)).thenReturn(destination);
        var enteredFrom = new AtomicReference<Point>();
        doAnswer(inv -> {
            enteredFrom.set(sim.p());
            return null;
        }).when(bot).changeMap(destination, destination.getPortal(entry));

        Class<?> tripType = Class.forName(GCTravel.class.getName() + "$Trip");
        var constructor = tripType.getDeclaredConstructor(org.gms.client.Character.class, int.class, Consumer.class);
        constructor.setAccessible(true);
        Object trip = constructor.newInstance(bot, destinationId, null);
        var poll = GCTravel.class.getDeclaredMethod("tick", tripType);
        poll.setAccessible(true);
        var statesField = GCMovement.class.getDeclaredField("STATES");
        statesField.setAccessible(true);
        var states = (Map<Integer, BotMovementState>) statesField.get(null);

        states.put(bot.getId(), state);
        try {
            int stepMs = BotPhysicsEngine.cfg.TICK_MS;
            long nextDriverMs = 0;
            for (int elapsed = 0; elapsed < 45_000 && enteredFrom.get() == null; elapsed += stepMs) {
                if (observed && elapsed % 1_000 == 0) ObserverTracker.markObservedNow(map);
                if (elapsed % 300 == 0) poll.invoke(null, trip);
                if (enteredFrom.get() != null) break;
                if (elapsed >= nextDriverMs) {
                    TICK.invoke(null, state);
                    state.lastTickSpanMs = GCMovementDriver.nextCadenceMs(state);
                    nextDriverMs = elapsed + state.lastTickSpanMs;
                }
                if (startY < exitY) {
                    assertTrue(sim.p().y <= exitY + 24, () -> "fell past the ladder trigger: " + sim.p());
                }
                MovementClock.advance(stepMs);
            }
            verify(bot, never()).changeMap(destinationId);
            Point entrance = enteredFrom.get();
            assertNotNull(entrance, () -> "did not reach the real exit; stopped at " + sim.p());
            return entrance;
        } finally {
            states.remove(bot.getId(), state);
        }
    }
}
