package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.Job;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.WeaponType;
import org.gms.client.inventory.manipulator.InventoryManipulator;
import org.gms.config.GameConfig;
import org.gms.dao.entity.GameConfigDO;
import org.gms.manager.ServerManager;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.property.ServiceProperty;
import org.gms.provider.DataTool;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.scripting.npc.NPCScriptManager;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.life.NPC;
import org.gms.server.life.NPCStats;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.FootholdTree;
import org.gms.server.maps.GenericPortal;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import org.gms.server.maps.ReactorFactory;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffDriver;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotGrindSystem.BotSpotPicker;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindTickRegistry;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotMovementSystem.PlayerReaction;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPqData;
import soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Balrog.BalrogPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.BossRaidBot;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.CrimsonwoodPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Holiday.HolidayPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPqData;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningStages;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPqData;
import soloMapling.ArtificialPlayer.BotTypes.Magatia.MagatiaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQBot;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQConstants;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQOrchestrator;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQSharedContext;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OrbisPqData;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePqData;
import soloMapling.ArtificialPlayer.BotTypes.Zakum.ZakumPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Zakum.ZakumPqData;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;
import soloMapling.ArtificialPlayer.PartyQuest.PqRecruitPoints;
import soloMapling.ArtificialPlayer.PartyQuest.PqStageChat;
import soloMapling.Environment.PlatformPlacement;
import soloMapling.MapVFX.CustomReactor;
import soloMapling.server.BotTickService;
import soloMapling.server.ExecutorServiceManager;

import java.awt.Point;
import java.awt.Rectangle;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * End-to-end proof of the "bot waits by the door but never comes through" fix, on the REAL WZ
 * geometry and the PRODUCTION driver tick.
 *
 * <p>The macro tick runs the follow beat first and the stage work second. A cleared LPQ stage's
 * stage work is the park beat, and a bot already standing on its own park spot used to have that
 * park beat issue an unconditional {@code GCMovement.stop} - discarding the door order the follow
 * beat had issued moments earlier in the SAME tick. The party then repeated the pair forever:
 * order the door walk, cancel it, order it again.
 *
 * <p>This sim drives exactly that pair over the real 922010100 geometry and then lets the real
 * driver run, so it measures the thing the report is about - does the bot reach the chain door -
 * rather than the shape of the source.
 */
class PqParkDoorExecutionSimTest {

    private static final int MAP_ID = 922010100;
    private static final int BOT_ID = 9461;

    private static Method TICK;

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

        TICK = GCMovementDriver.class.getDeclaredMethod("tick", BotMovementState.class);
        TICK.setAccessible(true);

        MovementClock.useVirtual(1_000_000L);
    }

    @AfterAll
    static void resetClock() {
        MovementClock.reset();
    }

    @AfterEach
    void clearMove() throws ReflectiveOperationException {
        clearMove(BOT_ID);
    }

    private static void clearMove(int botId) throws ReflectiveOperationException {
        var field = GCMovement.class.getDeclaredField("STATES");
        field.setAccessible(true);
        ((java.util.Map<?, ?>) field.get(null)).remove(botId);
        PqActions.clearReactorBeat(botId);
        PqActions.releaseWaitClaims(botId);
        PqActions.clearSeekState(botId);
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

    private static org.gms.provider.Data mapData(int id) {
        return org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.MAP)
                .getData("Map/Map" + id / 100_000_000 + "/" + id + ".img");
    }

    private static boolean wzAvailable(int id) {
        try {
            return mapData(id) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void orbisEarlierPrizesHeldByPlayer(EventInstanceManager instance, Character member) {
        Character player = mock(Character.class);
        when(player.getItemQuantity(OrbisPqData.STATUE_PIECE_2, false)).thenReturn(1);
        when(player.getItemQuantity(4001046, false)).thenReturn(1);
        when(player.getItemQuantity(4001047, false)).thenReturn(1);
        when(instance.getPlayers()).thenReturn(List.of(member, player));
    }

    private record Sim(BotMovementState st, AtomicReference<Point> pos, MapleMap map) {
        Point p() {
            return pos.get();
        }
    }

    private static Sim sim(int mapId, Point start) {
        return sim(realRoom(mapId), start);
    }

    private static Sim sim(MapleMap map, Point start) {
        // Bake the graph up front (production warms it async; the bake itself is covered
        // elsewhere). The driver tick only peeks this cache.
        BotNavigationGraphProvider.getGraph(map, BotMovementProfile.base());
        AtomicReference<Point> pos = new AtomicReference<>(new Point(start));
        Character bot = new CharacterDouble(BOT_ID, map,
                () -> new Point(pos.get()), p -> pos.set(new Point(p)));
        if (map.getPortals().stream().anyMatch(portal -> portal.getTargetMapId() == map.getId())) {
            // The driver chooses and enters in-map portals; only the host's warp is simulated.
            bot = spy(bot);
            EventInstanceManager instance = mock(EventInstanceManager.class);
            when(instance.getMapInstance(map.getId())).thenReturn(map);
            doReturn(instance).when(bot).getEventInstance();
            doAnswer(call -> {
                Portal portal = call.getArgument(1);
                pos.set(new Point(portal.getPosition()));
                return null;
            }).when(bot).changeMap(eq(map), any(Portal.class));
        }
        return registerSim(bot, map, start, pos);
    }

    private static Sim registerSim(Character bot, MapleMap map, Point start, AtomicReference<Point> pos) {
        BotMovementState st = new BotMovementState(bot, null);
        st.movementProfile = BotMovementProfile.base();
        st.lastProfileRefreshMs = Long.MAX_VALUE / 4;
        st.lastMap = map;
        BotPhysicsEngine.teleportTo(st, bot, new Point(start));
        BotMovementManager.resetEntryStateAfterTeleport(st);
        // The production helpers address the engine's own state map; publish this entry there so
        // PqActions.walkTo/GCMovement.stopIfTarget see the same session the driver ticks.
        registerState(bot, st);
        return new Sim(st, pos, map);
    }

    /** Publish the entry into {@code GCMovement.STATES} so the production walk helpers drive it. */
    private static void registerState(Character bot, BotMovementState st) {
        try {
            java.lang.reflect.Field f = GCMovement.class.getDeclaredField("STATES");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<Integer, BotMovementState> states =
                    (java.util.Map<Integer, BotMovementState>) f.get(null);
            states.put(bot.getId(), st);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Add the room's NPCs to the navigation loader's real WZ geometry. */
    private static MapleMap realRoom(int mapId) {
        MapleMap map = BotNavigationMapLoader.loadMapGeometry(mapId);
        org.gms.provider.Data life = mapData(mapId).getChildByPath("life");
        if (life != null) {
            for (org.gms.provider.Data entry : life) {
                if (!"n".equals(org.gms.provider.DataTool.getString("type", entry, ""))) {
                    continue;
                }
                int id = org.gms.provider.DataTool.getIntConvert("id", entry, 0);
                if (id == 0) {
                    continue;
                }
                org.gms.server.life.NPC npc = new org.gms.server.life.NPC(
                        id, new org.gms.server.life.NPCStats("npc" + id));
                npc.setPosition(new Point(
                        org.gms.provider.DataTool.getInt(entry.getChildByPath("x")),
                        org.gms.provider.DataTool.getInt(entry.getChildByPath("y"))));
                map.addMapObject(npc);
            }
        }
        return map;
    }

    private static Point invokeStageNpcSpot(Character bot) {
        try {
            Method m = PqActions.class.getDeclaredMethod("stageNpcSpot", Character.class, int.class);
            m.setAccessible(true);
            return (Point) m.invoke(null, bot, LudiPqData.stageNpcId(1));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code PqActions.parkSpot(Character, Point)} - the per-bot spot the park beat aims at. */
    private static Point parkSpot(Character bot, Point npc) {
        try {
            Method m = PqActions.class.getDeclaredMethod("parkSpot", Character.class, Point.class);
            m.setAccessible(true);
            return (Point) m.invoke(null, bot, npc);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("parkSpot unreachable", e);
        }
    }

    private static void tickN(Sim sim, int ticks) {
        tickN(sim, ticks, true);
    }

    @ParameterizedTest
    @CsvSource({
            "100,100,-1717,242,-1530,-103", "105,115,-1503,242,-1475,-103",
            "120,123,-1570,49,-1550,-103", "105,110,-1527,-103,-1570,49",
            "105,115,-1717,242,-1650,-3", "120,123,-1717,242,-1300,-3"
    })
    void pirateLobbyReachesTheRequestedFloor(int speed, int jump, int x, int y, int tx, int ty) {
        assumeTrue(wzAvailable(PiratePqData.RECRUIT_MAP), "GMS083 WZ needed");
        Sim sim = sim(PiratePqData.RECRUIT_MAP, new Point(x, y));
        var state = sim.st();
        state.movementProfile = new BotMovementProfile(speed, jump);
        var graph = BotNavigationGraphProvider.getGraph(sim.map(), state.movementProfile);
        assertNotEquals(graph.regionIdByFootholdId.get(17), graph.regionIdByFootholdId.get(22));
        assertEquals(graph.regionIdByFootholdId.get(14), graph.regionIdByFootholdId.get(16));
        AtomicBoolean arrived = new AtomicBoolean();
        GCMovement.move(state.bot, tx, ty, () -> arrived.set(true));
        boolean climbed = false;
        for (int i = 0; i < 300 && state.moveTarget != null; i++) {
            tickN(sim, 1);
            climbed |= state.climbing;
            if (climbed && !state.inAir && !state.climbing) {
                assertNotEquals(242, sim.p().y, "fell back to the rope's starting floor");
            }
        }
        assertTrue(arrived.get(), () -> GCMovement.movementStateReport(state.bot));
        assertTrue(sim.p().distanceSq(tx, ty) <= 12 * 12, sim.p()::toString);
    }

    @ParameterizedTest
    @ValueSource(ints = {PiratePqData.ENTRY_MAP, PiratePqData.STAGE_1, PiratePqData.STAGE_2,
            PiratePqData.STAGE_3, PiratePqData.STAGE_4})
    void pirateWaitsBesideTheClearedGateThenFollowsThroughItsScript(int roomId) {
        assumeTrue(wzAvailable(roomId) && hostPortalScript("davy_next0"), "GMS083 WZ and scripts needed");
        MapleMap here = realRoom(roomId);
        MapleMap next = realRoom(roomId + 100);
        Sim sim = scriptSim(here, next, new ArrayList<>());
        Character member = sim.st().bot;
        Character leader = partyLeaderIn(member, here);
        var instance = here.getEventInstance();
        when(instance.getObjectProperty("solomapling.pirate.chestKeyHolder")).thenReturn(member);
        when(instance.getIntProperty("stage2")).thenReturn(3);
        when(instance.getProperty("stage2")).thenReturn("3");
        if (roomId == PiratePqData.STAGE_4) {
            when(instance.getProperty("spawnedBoss")).thenReturn("true");
            for (var entry : mapData(roomId).getChildByPath("reactor")) {
                int id = DataTool.getIntConvert("id", entry, 0);
                Reactor door = new Reactor(ReactorFactory.getReactor(id), id);
                door.setName(DataTool.getString("name", entry, ""));
                door.setState((byte) 1);
                here.addMapObject(door);
            }
        }
        try (var generation = mockStatic(BotGeneration.class)) {
            var bot = new PiratePQBot(member);
            bot.setRunning(true);
            assertPirateWaitsAtDoor(sim, bot, here.getPortal("next00"));
            assertPirateFollows(sim, bot, leader, next);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {PiratePqData.TREASURE_ROOM_1, PiratePqData.TREASURE_ROOM_2})
    void pirateLeavesTheHiddenRoomPortalToOpenTheChestThenWaitsForTheLeader(int roomId) {
        assumeTrue(wzAvailable(roomId), "GMS083 WZ needed");
        MapleMap room = spy(realRoom(roomId));
        room.generateMapDropRangeCache();
        Portal door = room.getPortal("out00");
        MapleMap ship = realRoom(door.getTargetMapId());
        Sim sim = scriptSim(room, ship, new ArrayList<>());
        ScriptCharacter member = (ScriptCharacter) sim.st().bot;
        Character leader = partyLeaderIn(member, room);
        member.carriedQuestItems = Set.of(PiratePqData.CHEST_KEY);
        when(room.getEventInstance().getObjectProperty("solomapling.pirate.chestKeyHolder")).thenReturn(member);
        var data = mapData(roomId).getChildByPath("reactor/0");
        int id = DataTool.getIntConvert("id", data, 0);
        Reactor chest = new Reactor(ReactorFactory.getReactor(id), id);
        chest.setPosition(new Point(DataTool.getInt("x", data), DataTool.getInt("y", data)));
        room.addMapObject(chest);
        doAnswer(call -> {
            assertEquals(PiratePqData.CHEST_KEY, call.<Item>getArgument(2).getItemId());
            assertEquals(chest.getPosition().y, member.getPosition().y);
            Point origin = call.getArgument(3);
            assertTrue(chest.getArea().contains(room.calcDropPos(new Point(origin), origin)));
            member.carriedQuestItems = Set.of();
            chest.setState((byte) 2);
            return mock(MapItem.class);
        }).when(room).spawnOwnerOnlyItemDrop(eq(member), any(Character.class), any(Item.class), any(Point.class));
        BotPhysicsEngine.teleportTo(sim.st(), member, new Point(1700, 238));
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());
        try (var generation = mockStatic(BotGeneration.class); var helpers = mockStatic(BotHelpers.class);
             var inventory = mockStatic(InventoryManipulator.class)) {
            helpers.when(() -> BotHelpers.isBot(member)).thenReturn(true);
            var bot = new PiratePQBot(member);
            bot.setRunning(true);
            assertPirateWaitsAtDoor(sim, bot, door);
            chest.setState((byte) 1);
            assertPirateWaitsAtDoor(sim, bot, door);
            assertEquals(2, chest.getState());
            assertPirateFollows(sim, bot, leader, ship);
        }
    }

    private static void assertPirateWaitsAtDoor(Sim sim, PiratePQBot bot, Portal door) {
        Character member = sim.st().bot;
        Point exit = GCMovement.portalApproachPoint(sim.map(), door);
        for (int beat = 0; beat < 80; beat++) {
            bot.updateState();
            bot.grindTick();
            tickN(sim, 10);
            if (!GCMovement.hasMoveTarget(member) && sim.p().distanceSq(exit) <= 60 * 60) break;
        }
        bot.updateState();
        assertEquals(sim.map(), member.getMap());
        assertTrue(sim.p().distanceSq(exit) <= 60 * 60, () -> GCMovement.movementStateReport(member));
        assertFalse(GCMovement.withinArrivalBox(sim.p(), exit));
    }

    private static void assertPirateFollows(Sim sim, PiratePQBot bot, Character leader, MapleMap next) {
        Character member = sim.st().bot;
        when(leader.getMap()).thenReturn(next);
        for (int beat = 0; beat < 10 && member.getMap() == sim.map(); beat++) {
            bot.updateState();
            tickN(sim, 10);
        }
        assertEquals(next, member.getMap(), () -> GCMovement.movementStateReport(member));
    }

    @Test
    void pirateRewardRampSeparatesBeyondTheFirstTread() {
        assumeTrue(wzAvailable(PiratePqData.REWARD_MAP), "GMS083 WZ needed");
        var map = BotNavigationMapLoader.loadMapGeometry(PiratePqData.REWARD_MAP);
        var regions = BotNavigationGraphProvider.getGraph(map).regionIdByFootholdId;
        // The branches fork to the left of FH37, first 6px apart and then 35px apart.
        assertNotEquals(regions.get(8), regions.get(36));
        assertEquals(regions.get(36), regions.get(37));
    }

    // Replay bad landings independently of the fix to the map's fork. Each leg changes
    // navigation regions; only the return to the starting floor completes a circuit.
    private static void repeatCircuit(Sim sim, int count) {
        var state = sim.st();
        var rope = sim.map().getRopes().iterator().next();
        for (int i = 0; i < count; i++) {
            BotPhysicsEngine.attachToRope(state, state.bot, rope, 180);
            tickN(sim, 2);
            BotPhysicsEngine.teleportTo(state, state.bot, new Point(-1563, 49));
            tickN(sim, 2);
            BotPhysicsEngine.teleportTo(state, state.bot, new Point(-1530, 242));
            tickN(sim, 1);
        }
    }

    @Test
    void fiveCircuitsFailTheOrderOnceAndRealProgressRestartsTheCount() {
        assumeTrue(wzAvailable(PiratePqData.RECRUIT_MAP), "GMS083 WZ needed");
        Sim sim = sim(PiratePqData.RECRUIT_MAP, new Point(-1530, 242));
        Character bot = sim.st().bot;
        Runnable arrival = mock(Runnable.class);
        Runnable failure = mock(Runnable.class);
        GCMovement.move(bot, -1900, 242, arrival, failure);
        tickN(sim, 1);
        repeatCircuit(sim, 4);
        BotPhysicsEngine.teleportTo(sim.st(), bot, new Point(-1650, 242));
        tickN(sim, 1);
        repeatCircuit(sim, 4);
        assertTrue(GCMovement.hasMoveTarget(bot));
        GCMovement.move(bot, -1900, 242, arrival, failure);
        repeatCircuit(sim, 1);
        tickN(sim, 3);
        assertFalse(GCMovement.isMoving(bot));
        verify(failure).run();
        verify(arrival, never()).run();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lobbyStrollRepicksAfterFiveCircuitsUnlessAnOrderTookOver(boolean replaced) {
        assumeTrue(wzAvailable(PiratePqData.RECRUIT_MAP), "GMS083 WZ needed");
        Sim sim = sim(PiratePqData.RECRUIT_MAP, new Point(-1530, 242));
        Character bot = sim.st().bot;
        Point first = new Point(-1900, 242);
        Point next = new Point(-1300, 242);
        try (var spots = mockStatic(BotSpotPicker.class)) {
            spots.when(() -> BotSpotPicker.pickGroundSpotNear(eq(sim.map()), anyInt(), anyInt(), anyInt(),
                    anyInt(), any())).thenReturn(first, next);
            PlatformPlacement.botStrollOnMap(bot);
            if (replaced) GCMovement.moveIfTargetChanged(bot, first.x, first.y, 1);
            tickN(sim, 1);
            repeatCircuit(sim, 4);
            assertEquals(first, GCMovement.moveTargetOf(bot));
            repeatCircuit(sim, 1);
            if (replaced) {
                assertNull(GCMovement.moveTargetOf(bot), "the old stroll must not replace a fixed order");
                return;
            }
            assertEquals(next, GCMovement.moveTargetOf(bot));
            tickN(sim, 60);
            assertTrue(sim.p().distanceSq(next) <= 8 * 8);
        }
    }

    @Test
    void failedHopsBackOntoOneLedgeDoNotCarryOverToANewOrder() {
        Sim sim = waitOnLedge();
        Character bot = sim.st().bot;
        for (int goalX : new int[]{40, -180}) {
            GCMovement.move(bot, goalX, 0);
            tickN(sim, 1);
            int hops = goalX == 40 ? 4 : 5;
            for (int i = 1; i <= hops; i++) {
                BotPhysicsEngine.teleportTo(sim.st(), bot, new Point(-80, -40), true);
                tickN(sim, 2);
                BotPhysicsEngine.teleportTo(sim.st(), bot, new Point(-80, 0));
                tickN(sim, 1);
                assertEquals(i < 5, GCMovement.hasMoveTarget(bot));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"-113,-238,0", "-447,-199,1"}) // Neighbouring roof (FH55), then the balcony itself (FH129).
    void yuGardenUsesTheBalconyPortalOnlyForTheBalcony(int x, int y, int visits) {
        int mapId = 701_000_200;
        assumeTrue(wzAvailable(mapId), "GMS083 WZ needed");
        Sim sim = sim(mapId, new Point(-289, -18)); // f001
        Character bot = sim.st().bot;
        GCMovement.wanderTo(bot, x, y);
        tickN(sim, 240);

        assertTrue(sim.p().distanceSq(x, y) <= 12 * 12, () -> "stopped at " + sim.p());
        verify(bot, times(visits)).changeMap(sim.map(), sim.map().getPortal("f002"));
        verify(bot, never()).changeMap(sim.map(), sim.map().getPortal("f001"));
    }

    @Test
    void yuGardenDetourDoesNotRetryTheFailedJumpAfterUsingThePortal() {
        int mapId = 701_000_200;
        assumeTrue(wzAvailable(mapId), "GMS083 WZ needed");
        Sim sim = sim(mapId, new Point(52, -53)); // c001
        Character bot = sim.st().bot;
        Point goal = new Point(238, -127);
        GCMovement.wanderTo(bot, goal.x, goal.y);
        BotNavigationManager.resolveTarget(sim.st(), goal, true);

        // Reject the direct jump. The detour via the roof must survive replanning at c002.
        assertEquals(BotNavigationGraph.EdgeType.JUMP, sim.st().navEdge.type);
        var footing = BotPhysicsEngine.standingFoothold(sim.st(), sim.p());
        assertTrue(BotNavigationManager.rerouteFailedGroundEdge(sim.st(), footing, null));
        tickN(sim, 180);

        assertTrue(sim.p().distanceSq(goal) <= 12 * 12, () -> "stopped at " + sim.p());
        verify(bot).changeMap(sim.map(), sim.map().getPortal("c002"));
        verify(bot, never()).changeMap(sim.map(), sim.map().getPortal("c001"));
    }

    @ParameterizedTest
    @CsvSource({"920010000,np00,71,false", "103000900,in00,27,true"})
    void portalEdgesRequireTheActualEntranceToBeInRange(int mapId, String portalName, int foothold,
                                                       boolean expected) {
        assumeTrue(wzAvailable(mapId), "GMS083 WZ needed");
        MapleMap map = BotNavigationMapLoader.loadMapGeometry(mapId);
        Portal portal = map.getPortal(portalName);
        assertNotNull(portal);

        var graph = BotNavigationGraphProvider.rebuildGraph(map);
        int region = graph.regionIdByFootholdId.get(foothold);
        var edges = graph.getOutgoing(region).stream()
                .filter(edge -> edge.type == BotNavigationGraph.EdgeType.PORTAL && edge.portalId == portal.getId())
                .map(edge -> edge.startPoint + " -> " + edge.endPoint)
                .toList();
        assertEquals(expected, !edges.isEmpty(), () -> portalName + " edges from FH " + foothold + ": " + edges);
    }

    private static Sim waitOnLedge() {
        int mapId = 993_900_091;
        MapleMap room = new MapleMap(mapId, 0, 0, mapId, 0f);
        room.setMapLineBoundings(-100, 300, -300, 300);
        FootholdTree tree = new FootholdTree(new Point(-300, -100), new Point(300, 300));
        tree.insert(new Foothold(new Point(-200, 0), new Point(60, 0), 1));
        tree.insert(new Foothold(new Point(70, 0), new Point(240, 0), 2));
        room.setFootholds(tree);
        var npc = new org.gms.server.life.NPC(2040036, new org.gms.server.life.NPCStats("judge"));
        npc.setPosition(new Point());
        room.addMapObject(npc);
        return sim(room, new Point(-80, 0));
    }

    private static BotSM waitingBot(Character member) {
        var owner = mock(BotSM.class, RETURNS_DEEP_STUBS);
        when(owner.getChr()).thenReturn(member);
        when(owner.getRunning()).thenReturn(true);
        return owner;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aDoorUnderfootCancelsTheIdleStepButNotAReplacementWalk(boolean replaced) {
        Sim sim = waitOnLedge();
        Character member = sim.st().bot;
        BotSM owner = waitingBot(member);
        PqStageChat chat = mock(PqStageChat.class);
        for (int i = 0; i < 2; i++) {
            MovementClock.advance(6_000);
            ObserverTracker.markObservedNow(sim.map());
            PqActions.waitForReactor(member);
            assertTrue(PqActions.idleWhileWaiting(owner, sim.map(), chat));
        }
        Point step = GCMovement.moveTargetOf(member);
        assertNotNull(step);
        if (replaced) GCMovement.moveIfTargetChanged(member, step.x, step.y, 1);
        Portal gate = mock(Portal.class);
        when(gate.getPortalStatus()).thenReturn(true);
        when(gate.getPosition()).thenReturn(sim.p());
        assertTrue(PqActions.walkToPortal(member, gate));
        assertEquals(replaced, GCMovement.hasMoveTarget(member));
    }

    @Test
    void aLongNpcWaitStaysOnItsLedgeAndYieldsToAnExactPuzzleAssignment() {
        Sim sim = waitOnLedge();
        MapleMap room = sim.map();
        var npc = room.getNPCById(2040036);
        Character member = sim.st().bot;
        BotSM owner = waitingBot(member);
        PqStageChat chat = mock(PqStageChat.class);
        PqActions.waitNearStageNpc(member, npc.getId());
        tickN(sim, 60);
        Point anchor = sim.p();
        PqActions.waitNearStageNpc(member, npc.getId());
        assertTrue(PqActions.idleWhileWaiting(owner, room, chat));
        assertFalse(GCMovement.hasMoveTarget(member));
        for (int i = 0; i < 12; i++) {
            MovementClock.advance(12_000);
            ObserverTracker.markObservedNow(room);
            PqActions.waitNearStageNpc(member, npc.getId());
            assertFalse(GCMovement.hasMoveTarget(member), "the post must not pull a waiter back after every step");
            int facing = sim.st().facingDir;
            assertTrue(PqActions.idleWhileWaiting(owner, room, chat));
            Point goal = GCMovement.moveTargetOf(member);
            if (i == 0) assertNotNull(goal, "the waiter has room for a first step");
            if (goal == null) {
                assertEquals(-facing, sim.st().facingDir);
            } else {
                assertTrue(goal.x >= 16 && goal.x <= 48 && Math.abs(goal.x - anchor.x) <= 32, goal::toString);
                PqActions.waitNearStageNpc(member, npc.getId());
                assertTrue(PqActions.idleWhileWaiting(owner, room, chat));
                assertEquals(goal, GCMovement.moveTargetOf(member), "a second tick must let the step finish");
                assertFalse(PqActions.movementShielded(BOT_ID));
                tickN(sim, 20);
                assertEquals(0, sim.p().y);
                assertTrue(Math.abs(sim.p().x - anchor.x) <= 40);
            }
        }

        Point spot = sim.p();
        Rectangle area = new Rectangle(spot.x, spot.y, 1, 1);
        PqActions.holdPuzzleSpot(member, spot, area);
        assertTrue(PqActions.idleWhileWaiting(owner, room, chat));
        MovementClock.advance(6_000);
        ObserverTracker.markObservedNow(room);
        PqActions.holdPuzzleSpot(member, spot, area);
        int facing = sim.st().facingDir;
        assertTrue(PqActions.idleWhileWaiting(owner, room, chat));
        assertEquals(-facing, sim.st().facingDir);
        assertFalse(GCMovement.hasMoveTarget(member));
    }

    @Test
    void walksIntoPortalRangeOnASlopeEvenOnePixelFromTheAnchor() {
        int mapId = 993_900_090; // Keep the synthetic geometry separate from other cached fixtures.
        MapleMap map = new MapleMap(mapId, 0, 0, mapId, 0f);
        map.setMapLineBoundings(-100, 850, -160, 460);
        FootholdTree tree = new FootholdTree(new Point(-160, -100), new Point(460, 850));
        tree.insert(new Foothold(new Point(-60, 512), new Point(60, 752), 1));
        tree.insert(new Foothold(new Point(260, 0), new Point(420, 0), 2));
        map.setFootholds(tree);

        GenericPortal entrance = new GenericPortal(Portal.TELEPORT_PORTAL);
        entrance.setId(1);
        entrance.setName("in");
        entrance.setPosition(new Point(0, 0));
        entrance.setTargetMapId(mapId);
        entrance.setTarget("out");
        map.addPortal(entrance);
        Point goal = new Point(300, 0);
        GenericPortal exit = new GenericPortal(Portal.TELEPORT_PORTAL);
        exit.setId(2);
        exit.setName("out");
        exit.setPosition(goal);
        map.addPortal(exit);

        // The approach at (0, 632) is valid. The next pixel downhill at (1, 634) is outside the
        // real portal's range but inside both the normal launch box and the precision stop band.
        Sim sim = sim(map, new Point(1, 634));
        GCMovement.move(sim.st().bot, goal.x, goal.y);
        sim.st().portalEnterReadyTicks = 0;
        var approach = BotNavigationManager.resolveTarget(sim.st(), goal, true);
        assertFalse(approach.consumedTick);
        assertEquals(new Point(0, 632), approach.targetPos);
        assertTrue(sim.st().navPreciseTarget, "still outside the portal's range: keep walking to the anchor");
        for (int i = 0; i < 40 && !sim.p().equals(goal); i++) {
            sim.st().portalEnterReadyTicks = 0;
            tickN(sim, 1);
        }
        assertEquals(goal, sim.p(), () -> GCMovement.movementStateReport(sim.st().bot));
    }

    @ParameterizedTest
    @CsvSource({
            "CLERIC,11", "CLERIC,12", "CLERIC,13", "CLERIC,21", "CLERIC,22", "CLERIC,23",
            "CLERIC,31", "CLERIC,32", "CLERIC,33",
            "ASSASSIN,11", "ASSASSIN,12", "ASSASSIN,13", "ASSASSIN,21", "ASSASSIN,22", "ASSASSIN,23",
            "ASSASSIN,31", "ASSASSIN,32", "ASSASSIN,33",
            "FIGHTER,33", "MAGICIAN,33", "THIEF,33"
    })
    void orbisLoungeUsesTheHostPuzzleAndWalksBackDown(Job job, String combination) throws ReflectiveOperationException {
        runLounge(combination, job);
    }

    @Test
    void orbisLoungeSplitsAllRoomsAfterAWorkerStopsAndResumes() throws ReflectiveOperationException {
        runLounge("33", Job.FIGHTER, Job.HUNTER, Job.SPEARMAN, Job.CROSSBOWMAN);
    }

    @Test
    void orbisLoungeSendsASpareBotToHelpWithoutLeavingARoomEmpty() throws ReflectiveOperationException {
        runLounge("23", Job.FIGHTER, Job.HUNTER, Job.SPEARMAN, Job.CROSSBOWMAN, Job.CLERIC);
    }

    private static void runLounge(String combination, Job... jobs) throws ReflectiveOperationException {
        int hallId = OrbisPqData.STAGE_LOUNGE;
        assumeTrue(wzAvailable(hallId) && (Files.isRegularFile(Path.of("scripts/portal/party3_r4pt.js"))
                || Files.isRegularFile(Path.of("scripts-zh-CN/portal/party3_r4pt.js"))),
                "GMS083 WZ and portal scripts needed");
        MapleMap hall = realRoom(hallId);
        var instance = mock(EventInstanceManager.class);
        var rooms = new HashMap<Integer, MapleMap>();
        rooms.put(hallId, hall);
        for (int id : OrbisPqData.LOUNGE_ROOMS) rooms.put(id, realRoom(id));
        rooms.forEach((id, map) -> {
            map.setEventInstance(instance);
            when(instance.getMapInstance(id)).thenReturn(map);
        });
        when(instance.getIntProperty(any())).thenAnswer(call -> switch (call.<String>getArgument(0)) {
            case "statusStg0", "statusStg1", "statusStg2", "statusStg3", "statusStg4" -> 1;
            default -> -1;
        });
        when(instance.getProperty("stage4_comb")).thenReturn(combination);

        List<Integer> visited = new ArrayList<>();
        List<String> tried = new ArrayList<>();
        var coordinator = mock(OPQOrchestrator.class);
        when(coordinator.getSharedContext()).thenReturn(new OPQSharedContext());
        Sim[] sims = new Sim[jobs.length];
        OPQBot[] bots = new OPQBot[jobs.length];
        try (var generation = mockStatic(BotGeneration.class);
             var runs = mockStatic(OPQOrchestrator.class, call -> coordinator)) {
            for (int i = 0; i < jobs.length; i++) {
                sims[i] = loungeMember(BOT_ID + i, jobs[i], hall, instance, visited, tried);
                bots[i] = new OPQBot(sims[i].st().bot);
                bots[i].setRunning(true);
                bots[i].setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            }
            when(instance.getLeader()).thenReturn(bots[0].getChr());
            orbisEarlierPrizesHeldByPlayer(instance, bots[0].getChr());
            if (jobs.length > 1) {
                Point door = GCMovement.portalApproachPoint(hall, hall.getPortal("in00"));
                bots[0].updateState();
                assertEquals(door, GCMovement.moveTargetOf(bots[0].getChr()));
                bots[0].setRunning(false);
                bots[1].updateState();
                assertEquals(door, GCMovement.moveTargetOf(bots[1].getChr()));
                bots[0].setRunning(true);
            }
            for (int beat = 0; beat < 180 && !visited.containsAll(OrbisPqData.LOUNGE_ROOMS); beat++) {
                for (OPQBot bot : bots) bot.updateState();
                tickAll(sims, 10);
            }
            assertTrue(visited.containsAll(OrbisPqData.LOUNGE_ROOMS), visited::toString);
            Point post = hall.getNPCById(OrbisPqData.EAK).getPosition();
            for (int beat = 0; beat < 180; beat++) {
                for (OPQBot bot : bots) bot.updateState();
                tickAll(sims, 10);
                boolean parked = true;
                for (int i = 0; i < jobs.length; i++) {
                    Character member = bots[i].getChr();
                    parked &= member.getMap() == hall && sims[i].p().distance(post) < 55 && GCMovement.isSettled(member);
                }
                if (parked && visited.containsAll(OrbisPqData.LOUNGE_ROOMS)) break;
            }
            for (Sim sim : sims) {
                assertEquals(hall, sim.st().bot.getMap());
                assertTrue(sim.p().distance(post) < 55, () -> GCMovement.movementStateReport(sim.st().bot));
            }
            assertTrue(visited.size() >= jobs.length, visited::toString);
            assertTrue(visited.containsAll(OrbisPqData.LOUNGE_ROOMS), visited::toString);
            var correct = List.of("r4rp1" + combination.charAt(0), "r4rp2" + combination.charAt(1));
            assertTrue(tried.containsAll(correct), tried::toString);
            var failures = tried.stream().filter(guess -> !correct.contains(guess)).toList();
            assertEquals(failures.stream().distinct().toList(), failures);
            if (combination.equals("33")) assertEquals(4, failures.size());
        } finally {
            for (int i = 1; i < jobs.length; i++) clearMove(BOT_ID + i);
        }
    }

    private static Sim loungeMember(int id, Job job, MapleMap hall, EventInstanceManager instance,
                                    List<Integer> visited, List<String> tried) {
        Point start = GCMovement.portalApproachPoint(hall, hall.getPortal("st00"));
        var pos = new AtomicReference<>(start);
        Character member = new ScriptCharacter(hall, pos, instance, job, 60) {
            @Override public int getId() { return id; }

            @Override
            public void changeMap(MapleMap destination, Portal portal) {
                super.changeMap(destination, portal);
                if (destination != hall) visited.add(destination.getId());
            }

            @Override
            public void changeMap(int mapId, Object target) {
                Point at = getPosition();
                tried.add(hall.getPortals().stream()
                        .filter(p -> "party3_r4pt".equals(p.getScriptName()))
                        .min(Comparator.comparingDouble(p -> p.getPosition().distanceSq(at)))
                        .orElseThrow().getName());
                setPosition(new Point(hall.getPortal((Integer) target).getPosition()));
            }
        };
        Sim sim = registerSim(member, hall, start, pos);
        sim.st().movementProfile = BotMovementProfile.fromCharacter(member);
        return sim;
    }

    @Test
    void orbisTakesTheCloudExitAfterEakWhileTheLeaderStays() {
        int id = OrbisPqData.STAGE_CLOUDS;
        assumeTrue(wzAvailable(id) && wzAvailable(OrbisPqData.TOWER_MAP), "GMS083 WZ needed");
        MapleMap clouds = realRoom(id);
        MapleMap tower = realRoom(OrbisPqData.TOWER_MAP);
        Sim sim = scriptSim(clouds, tower, new ArrayList<>());
        Character member = sim.st().bot;
        Character leader = mock(Character.class);
        when(leader.getMap()).thenReturn(clouds);
        when(leader.getMapId()).thenReturn(id);
        PartyCharacter captain = mock(PartyCharacter.class);
        when(captain.getPlayer()).thenReturn(leader);
        when(member.getParty().getLeader()).thenReturn(captain);
        var instance = clouds.getEventInstance();
        when(instance.getLeader()).thenReturn(leader);
        when(instance.getIntProperty("statusStg0")).thenReturn(-1);
        Point upperPlatform = clouds.getPortal(2).getPosition();
        sim.pos().set(new Point(upperPlatform));
        BotPhysicsEngine.teleportTo(sim.st(), member, upperPlatform);
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());

        var coordinator = mock(OPQOrchestrator.class);
        when(coordinator.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var runs = mockStatic(OPQOrchestrator.class, call -> coordinator)) {
            var bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.STAGE_1_WAIT);
            bot.updateState();
            assertEquals(clouds, member.getMap());
            assertFalse(GCMovement.hasMoveTarget(member));

            when(instance.getIntProperty("statusStg0")).thenReturn(1);
            for (int beat = 0; beat < 50 && member.getMap() == clouds; beat++) {
                bot.updateState();
                tickN(sim, 10);
            }
        }
        assertEquals(tower, member.getMap(), () -> GCMovement.movementStateReport(member));
    }

    @ParameterizedTest
    @CsvSource({
            "1,,false,true", "2,,false,true", "3,,false,true", "4,,false,true", "5,,false,true",
            "6,,false,true", "7,,false,true", "8,,false,true", "9,,false,true", "10,,false,true",
            "11,,false,true", "12,,false,true", "13,,false,true", "14,,true,true", "15,,false,true",
            "16,,false,true", "17,,false,true", "18,,false,true", "19,,false,true", "20,,true,true",
            // The driver can report arrival on cloud17's slope while the bot is just outside reach.
            "17,292,false,true", "17,296,false,false"
    })
    void orbisCloudSwingsStayInReach(int number, Integer startX, boolean needsJump, boolean observed) {
        int id = OrbisPqData.STAGE_CLOUDS;
        assumeTrue(wzAvailable(id), "GMS083 WZ needed");
        MapleMap room = BotNavigationMapLoader.loadMapGeometry(id);
        String name = "cloud" + number;
        var cloudData = mapData(id).getChildByPath("reactor").getChildren().stream()
                .filter(entry -> name.equals(DataTool.getString("name", entry, "")))
                .findFirst().orElseThrow();
        Point cloudPosition = new Point(DataTool.getInt("x", cloudData), DataTool.getInt("y", cloudData));
        var cloud = new Reactor(ReactorFactory.getReactor(OPQConstants.STAGE_1_CLOUD_REACTOR_ID),
                OPQConstants.STAGE_1_CLOUD_REACTOR_ID);
        cloud.setPosition(cloudPosition);
        room.addMapObject(cloud);
        int oid = cloud.getObjectId();

        int x = startX == null ? cloudPosition.x : startX;
        Point start = GCMovement.groundPointBelow(room, x, cloudPosition.y);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        ScriptCharacter member = (ScriptCharacter) sim.st().bot;
        member.level = PqRecruitPoints.ORBIS.minLevel();
        sim.st().movementProfile = BotMovementProfile.fromCharacter(member);
        BotNavigationGraphProvider.getGraph(room, sim.st().movementProfile);
        BotPhysicsEngine.teleportTo(sim.st(), member, start);
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());
        assertTrue(PqActions.approachReactor(member, room, oid, false, true) != PqActions.Approach.STUCK, name);

        try (var hits = mockStatic(CustomReactor.class)) {
            hits.when(() -> CustomReactor.hitReactorWithScript(room, oid, member)).thenAnswer(call -> {
                Point here = member.getPosition();
                assertTrue(Math.abs(here.x - cloudPosition.x) <= 90 && Math.abs(here.y - cloudPosition.y) <= 70,
                        () -> name + " hit from " + here + " to " + cloudPosition);
                if (needsJump) assertFalse(GCMovement.isSettled(member), "the cloud needs a jump");
                cloud.setState((byte) (cloud.getState() + 1));
                return null;
            });

            int ticksPerBeat = (int) (GrindTickRegistry.TICK_MS / BotPhysicsEngine.cfg.TICK_MS);
            for (int beat = 0; beat < 160 && PqActions.isStrikeable(cloud); beat++) {
                PqActions.workReactorOnBeat(member);
                tickN(sim, ticksPerBeat, observed);
            }
        }
        assertEquals(4, cloud.getState(), () -> name + ": " + GCMovement.movementStateReport(member));
    }

    @ParameterizedTest
    @ValueSource(ints = {889100002, 889100012, 889100022})
    void holidayWalksOutOfThePublicExitAfterTheLeaderLeaves(int exitId) {
        assumeTrue(wzAvailable(exitId) && hostPortalScript("08_xmas_out"), "GMS083 WZ and scripts needed");
        MapleMap exit = realRoom(exitId);
        MapleMap lobby = realRoom(exitId - 2);
        var visits = new ArrayList<PortalVisit>();
        Sim sim = scriptSim(exit, lobby, visits);
        exit.setEventInstance(null);
        lobby.setEventInstance(null);
        Character member = sim.st().bot;
        try (var generation = mockStatic(BotGeneration.class)) {
            var bot = new HolidayPQBot(member);
            bot.setRunning(true);
            for (int beat = 0; beat < 80 && member.getMap() == exit; beat++) {
                bot.updateState();
                tickN(sim, 10, false);
            }
        }
        assertEquals(lobby, member.getMap(), () -> GCMovement.movementStateReport(member));
        assertEquals("st01", visits.getFirst().from());
    }

    @ParameterizedTest
    @ValueSource(ints = {889100001, 889100011, 889100021})
    void holidayDeliversVigorFromTheLowerFloorToTheSnowman(int mapId) {
        assumeTrue(wzAvailable(mapId), "GMS083 Map.wz and Reactor.wz needed");
        MapleMap room = spy(realRoom(mapId));
        room.generateMapDropRangeCache();
        var data = mapData(mapId).getChildByPath("reactor").getChildren().stream()
                .filter(entry -> "snowmanCollector".equals(DataTool.getString("name", entry, "")))
                .findFirst().orElseThrow();
        int id = DataTool.getIntConvert("id", data, 0);
        Reactor collector = new Reactor(ReactorFactory.getReactor(id), id);
        collector.setName(DataTool.getString("name", data, ""));
        collector.setPosition(new Point(DataTool.getInt("x", data), DataTool.getInt("y", data)));
        room.addMapObject(collector);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        ScriptCharacter member = (ScriptCharacter) sim.st().bot;
        member.carriedQuestItems = Set.of(4032094);
        when(room.getEventInstance().getIntProperty("snowmanLevel")).thenReturn(1);
        BotPhysicsEngine.teleportTo(sim.st(), member, new Point(300, 154));
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());
        doAnswer(call -> {
            Item item = call.getArgument(2);
            Point origin = call.getArgument(3);
            assertEquals(4032094, item.getItemId());
            assertEquals(1, item.getQuantity());
            assertTrue(collector.getArea().contains(member.getPosition()));
            assertTrue(collector.getArea().contains(room.calcDropPos(new Point(origin), origin)));
            member.carriedQuestItems = Set.of();
            return null;
        }).when(room).spawnItemDrop(eq(member), eq(member), any(Item.class), any(Point.class), eq(true), eq(false));
        try (var generation = mockStatic(BotGeneration.class); var inventory = mockStatic(InventoryManipulator.class)) {
            var bot = new HolidayPQBot(member);
            bot.setRunning(true);
            for (int beat = 0; beat < 80 && !member.carriedQuestItems.isEmpty(); beat++) {
                bot.updateState();
                tickN(sim, 10);
            }
        }
        assertTrue(member.carriedQuestItems.isEmpty(), () -> GCMovement.movementStateReport(member));
    }

    @Test
    void orbisWaitsAtTheStorageDoorUntilTheLeaderEnters() {
        assumeTrue(wzAvailable(OrbisPqData.TOWER_MAP) && wzAvailable(OrbisPqData.STAGE_PRIZE)
                && hostPortalScript("party3_room8"), "GMS083 WZ and scripts needed");
        MapleMap tower = realRoom(OrbisPqData.TOWER_MAP);
        MapleMap hidden = realRoom(OrbisPqData.STAGE_PRIZE);
        Sim sim = scriptSim(tower, hidden, new ArrayList<>());
        Character member = sim.st().bot;
        BotNavigationGraphProvider.getGraph(tower, sim.st().movementProfile);
        var instance = tower.getEventInstance();
        when(instance.getIntProperty(any())).thenReturn(1);
        when(instance.getIntProperty("statusStg7")).thenReturn(-1);
        when(instance.getIntProperty("statusStg8")).thenReturn(-1);
        when(instance.getProperty(org.mockito.ArgumentMatchers.startsWith("solomapling.opq.collected."))).thenReturn("true");
        Character leader = mock(Character.class);
        when(leader.getMap()).thenReturn(tower);
        when(instance.getLeader()).thenReturn(leader);
        PartyCharacter captain = mock(PartyCharacter.class);
        when(captain.getId()).thenReturn(123);
        when(captain.getPlayer()).thenReturn(leader);
        when(member.getParty().getLeader()).thenReturn(captain);
        when(member.getParty().getLeaderId()).thenReturn(123);
        when(member.getParty().getMembers()).thenReturn(List.of(captain));

        var coordinator = mock(OPQOrchestrator.class);
        when(coordinator.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var runs = mockStatic(OPQOrchestrator.class, call -> coordinator)) {
            var bot = new OPQBot(member);
            bot.setRunning(true);
            Point door = GCMovement.portalApproachPoint(tower, tower.getPortal("in06"));
            bot.updateState();
            assertNotEquals(door, GCMovement.moveTargetOf(member), "Storage is locked before Papa Pixie");

            when(instance.getIntProperty("statusStg7")).thenReturn(1);
            when(instance.getIntProperty("statusStg8")).thenReturn(1);
            when(instance.isEventCleared()).thenReturn(true);
            for (int beat = 0; beat < 80 && !GCMovement.withinArrivalBox(sim.p(), door); beat++) {
                bot.updateState();
                tickN(sim, 10);
            }
            bot.updateState();
            assertEquals(tower, member.getMap());
            assertTrue(GCMovement.withinArrivalBox(sim.p(), door), () -> GCMovement.movementStateReport(member));

            when(leader.getMap()).thenReturn(hidden);
            bot.updateState();
            assertEquals(hidden, member.getMap());
        }
    }

    private static MapleMap musicRoomAtPhase(int phaseMs) {
        int id = OrbisPqData.STAGE_MUSIC;
        assumeTrue(wzAvailable(id), "GMS083 Map.wz needed");
        MapleMap room = spy(realRoom(id));
        // The first player finished loading the room this long before the bot arrived.
        doReturn(MovementClock.nowMs() - phaseMs).when(room).getTrapStartTime();
        ObserverTracker.markObservedNow(room);
        return room;
    }

    private static Sim musicRoomSim(int x, int y, boolean climbing, int phaseMs) {
        MapleMap room = musicRoomAtPhase(phaseMs);
        BotNavigationGraphProvider.getGraph(room, BotMovementProfile.base());
        var pos = new AtomicReference<>(new Point(x, y));
        var bot = new CharacterDouble(BOT_ID, room, pos::get, pos::set) {
            int hp = 5000;
            @Override public int getCurrentMaxHp() { return 5000; }
            @Override public int getHp() { return hp; }
            @Override public int safeAddHP(int delta) { hp += delta; return delta; }
            @Override public void updatePartyMemberHP() {}
        };
        Sim sim = registerSim(bot, room, pos.get(), pos);
        var state = sim.st();
        state.alertResetScheduled = true;
        if (climbing) {
            var rope = room.getRopes().stream().filter(r -> r.x() == x).findFirst().orElseThrow();
            BotPhysicsEngine.attachToRope(state, bot, rope, y);
        }
        return sim;
    }

    @Test
    void orbisClimberReactsThenWaitsBelowAPassingJavelinAndResumes() {
        Sim sim = musicRoomSim(-1777, -626, true, 630);
        var state = sim.st();
        AtomicBoolean arrived = new AtomicBoolean();
        GCMovement.move(state.bot, -1717, -907, () -> arrived.set(true));
        tickN(sim, 5);
        int waitingY = sim.p().y;
        assertTrue(waitingY < -626 && waitingY > -654);
        tickN(sim, 2);
        assertTrue(state.climbing);
        assertEquals(waitingY, sim.p().y);
        assertEquals(Integer.MIN_VALUE, state.climbStallY);
        for (int i = 0; i < 140 && !arrived.get(); i++) tickN(sim, 1);
        assertTrue(arrived.get(), () -> GCMovement.movementStateReport(state.bot));
        assertEquals(5000, state.bot.getHp());
    }

    @Test
    void orbisTrapWarningBelongsToTheCurrentMove() {
        Sim sim = musicRoomSim(-1777, -626, true, 630);
        var state = sim.st();
        GCMovement.move(state.bot, -1717, -907);
        tickN(sim, 2);
        var warning = state.trapWarning;
        assertNotNull(warning);
        GCMovement.move(state.bot, -1717, -907);
        assertEquals(warning, state.trapWarning);
        GCMovement.move(state.bot, -1730, -907);
        assertNull(state.trapWarning);
        tickN(sim, 2);
        assertNotNull(state.trapWarning);
        GCMovement.stop(state.bot);
        assertNull(state.trapWarning);
    }

    @Test
    void orbisReclimbingAtTheSamePhaseAvoidsASecondFall() {
        Sim sim = musicRoomSim(-1777, -711, true, 2645);
        var state = sim.st();
        var rope = state.climbRope;
        AtomicBoolean arrived = new AtomicBoolean();
        GCMovement.move(state.bot, -1717, -907, () -> arrived.set(true));
        tickN(sim, 21);
        assertTrue(state.inAir);
        assertEquals(4999, state.bot.getHp());

        // Reproduce the same approach exactly one full cycle later, after immunity expires.
        tickN(sim, 79);
        assertEquals(0, state.mobHitCooldownMs);
        BotPhysicsEngine.attachToRope(state, state.bot, rope, -711);
        for (int i = 0; i < 120 && !arrived.get(); i++) tickN(sim, 1);
        assertTrue(arrived.get(), () -> GCMovement.movementStateReport(state.bot));
        assertEquals(4999, state.bot.getHp());
    }

    @Test
    void orbisJumpWaitsForTheLandingSpikeToRetract() {
        Sim sim = musicRoomSim(-529, -390, false, 0);
        var state = sim.st();
        AtomicBoolean arrived = new AtomicBoolean();
        GCMovement.move(state.bot, -448, -450, () -> arrived.set(true));
        tickN(sim, 9);
        assertFalse(state.inAir);
        assertEquals(-390, sim.p().y);
        for (int i = 0; i < 70 && !arrived.get(); i++) tickN(sim, 1);
        assertTrue(arrived.get(), () -> GCMovement.movementStateReport(state.bot));
        assertEquals(5000, state.bot.getHp());
    }

    @Test
    void orbisLeavesTheLowerSpikePlatformBeforeBothRowsExtend() {
        Sim sim = musicRoomSim(-1256, -583, false, 2350);
        GCMovement.move(sim.st().bot, -1256, -650, () -> {});
        tickN(sim, 4);
        assertTrue(sim.st().inAir);
        assertTrue(sim.p().y < -583);
        assertEquals(5000, sim.st().bot.getHp());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1276, -1237})
    void orbisSkipsTheRandomRunUpWhenSpikesWouldKnockItOffTheUpperLedge(int launchX) {
        Sim sim = musicRoomSim(-1256, -583, false, 2450);
        var state = sim.st();
        GCMovement.move(state.bot, -1256, -650, () -> {});
        var graph = BotNavigationGraphProvider.getGraph(sim.map(), state.movementProfile);
        int target = graph.findRegionId(sim.map(), new Point(-1256, -650));
        var edge = graph.getOutgoing(graph.findRegionId(sim.map(), sim.p())).stream()
                .filter(e -> e.toRegionId == target && e.type == BotNavigationGraph.EdgeType.JUMP && e.launchStepX == 0)
                .findFirst().orElseThrow();
        // Force each extreme of the random takeoff range. An immediate jump from
        // the centre leaves enough room to land even after the spike's recoil.
        state.navEdge = edge;
        state.navTargetRegionId = target;
        state.navJumpLaunchEdge = edge;
        state.navJumpLaunchX = launchX;
        tickN(sim, 4);
        assertEquals(-1256, sim.p().x);
        assertTrue(sim.p().y < -583);
        tickN(sim, 13);
        assertFalse(state.inAir);
        assertEquals(-650, sim.p().y);
    }

    @Test
    void orbisClericWaitsBeforeTeleportingOntoASpikePlatform() {
        MapleMap room = musicRoomAtPhase(250);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        var state = sim.st();
        var member = (ScriptCharacter) state.bot;
        member.job = Job.CLERIC;
        member.level = PqRecruitPoints.ORBIS.minLevel();
        state.movementProfile = BotMovementProfile.fromCharacter(member);
        BotNavigationGraphProvider.getGraph(room, state.movementProfile);
        BotPhysicsEngine.teleportTo(state, member, new Point(-2172, -512));
        AtomicBoolean arrived = new AtomicBoolean();
        GCMovement.move(member, -2172, -631, () -> arrived.set(true));
        tickN(sim, 10);
        assertEquals(-512, sim.p().y);
        for (int i = 0; i < 30 && !arrived.get(); i++) tickN(sim, 1);
        assertTrue(arrived.get(), () -> GCMovement.movementStateReport(member));
        assertEquals(0, state.mobHitCooldownMs);
    }

    @Test
    void orbisRopeRestDoesNotReplayAPassingJavelinOnRelease() {
        Sim sim = musicRoomSim(-1777, -801, true, 1000);
        Character bot = sim.st().bot;
        tickN(sim, 1);
        GCMovement.setRestHold(bot, true);
        GCMovement.stop(bot);
        tickN(sim, 23);
        assertTrue(sim.st().climbing);
        GCMovement.setRestHold(bot, false);
        GCMovement.dismountRope(bot, 0);
        tickN(sim, 1);
        assertEquals(5000, bot.getHp());
    }

    @ParameterizedTest
    @CsvSource({"-1777,-801,true,1355,-1717", "-1777,-791,true,3645,-1717", "-2521,-270,false,500,-2615"})
    void orbisReachesTheRecordBoxAfterATrapHitOnARopeOrPlatform(
            int x, int y, boolean climbing, int phaseMs, int boxX) {
        Sim sim = musicRoomSim(x, y, climbing, phaseMs);
        var state = sim.st();
        Character bot = state.bot;
        AtomicBoolean arrived = new AtomicBoolean();
        GCMovement.move(bot, boxX, -907, () -> arrived.set(true));
        BotContactDamage.tickMobDamage(state, bot);
        assertEquals(4999, bot.getHp());
        assertFalse(state.climbing);
        assertTrue(state.inAir);
        for (int i = 0; i < 800 && !arrived.get(); i++) tickN(sim, 1);
        assertTrue(arrived.get(), () -> GCMovement.movementStateReport(bot));
        assertEquals(-907, sim.p().y);
    }

    @ParameterizedTest
    @CsvSource({"FIGHTER,2002004", "CLERIC,2002007"})
    void orbisClaimsARecordBoxItCanClimbToFromTheEntrance(Job job, int expectedBox) throws Exception {
        int id = OrbisPqData.STAGE_MUSIC;
        assumeTrue(wzAvailable(id), "GMS083 Map.wz and Reactor.wz needed");
        MapleMap room = realRoom(id);
        for (var data : mapData(id).getChildByPath("reactor")) {
            int boxId = DataTool.getIntConvert("id", data, 0);
            if (boxId < OrbisPqData.MUSIC_BOX_FIRST || boxId > OrbisPqData.MUSIC_BOX_LAST) continue;
            var box = new Reactor(ReactorFactory.getReactor(boxId), boxId);
            box.setPosition(new Point(DataTool.getInt("x", data), DataTool.getInt("y", data)));
            room.addMapObject(box);
        }
        Sim sim = scriptSim(room, room, new ArrayList<>());
        ScriptCharacter member = (ScriptCharacter) sim.st().bot;
        member.job = job;
        member.level = PqRecruitPoints.ORBIS.minLevel();
        sim.st().movementProfile = BotMovementProfile.fromCharacter(member);
        BotPhysicsEngine.beginPortalDrop(sim.st(), member, room.getPortal(8).getPosition());

        var constructor = OPQOrchestrator.class.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        var run = (OPQOrchestrator) constructor.newInstance((Object) null);
        OPQBot bot = mock(OPQBot.class);
        when(bot.getChr()).thenReturn(member);
        int oid = run.assignBoxReactor(bot);
        assertEquals(expectedBox, room.getReactorByOid(oid).getId());

        int ticksPerBeat = (int) (GrindTickRegistry.TICK_MS / BotPhysicsEngine.cfg.TICK_MS);
        for (int beat = 0; beat < 160; beat++) {
            if (PqActions.approachReactor(member, room, oid, false, true) == PqActions.Approach.IN_POSITION) return;
            tickN(sim, ticksPerBeat);
        }
        fail(GCMovement.movementStateReport(member));
    }

    @Test
    void cancellingTheOrderMidJumpStillLandsOnTheTreasureRoomStair() {
        assumeTrue(wzAvailable(920011100), "GMS083 Map.wz needed");
        var room = realRoom(920011100);
        var profile = new BotMovementProfile(160, 123);
        var graph = BotNavigationGraphProvider.getGraph(room, profile);
        int target = graph.regionIdByFootholdId.get(245);
        var edge = graph.getOutgoing(graph.regionIdByFootholdId.get(250)).stream()
                .filter(e -> e.brakeInAir && e.toRegionId == target).findFirst().orElseThrow();
        Sim sim = sim(room, edge.startPoint);
        var state = sim.st();
        state.movementProfile = profile;
        state.navEdge = edge;
        BotMovementManager.initiatePlannedJump(state, edge);
        tickN(sim, 1);
        assertTrue(state.inAir);
        GCMovement.stop(state.bot);
        tickN(sim, 16);
        assertEquals(target, BotNavigationManager.resolveCurrentRegionId(graph, state, room, sim.p()),
                () -> GCMovement.movementStateReport(state.bot));
    }

    @ParameterizedTest
    @CsvSource({"920011100,2002014,2002014,16,FIGHTER,135,100", "920011100,2002014,2002014,16,ASSASSIN,120,100",
            "920011100,2002014,2002014,16,FIGHTER,155,105", "920011100,2002014,2002014,16,ASSASSIN,140,100",
            "920011100,2002014,2002014,16,HUNTER,195,105", "920011100,2002014,2002014,16,CLERIC,155,105",
            "920011100,2002014,2002014,16,BRAWLER,175,105",
            "922011000,2202004,2202004,36,FIGHTER,135,100", "920010912,2002017,2002018,2,FIGHTER,135,100",
            "670010800,6702003,6702012,79,FIGHTER,135,100"})
    void bonusRoomMembersBreakReachableBoxesFromTheTop(int id, int first, int last, int count, Job job, int speed, int jump) {
        assumeTrue(wzAvailable(id), "GMS083 Map.wz and Reactor.wz needed");
        MapleMap room = realRoom(id);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        ScriptCharacter member = (ScriptCharacter) sim.st().bot;
        member.job = job;
        member.level = 70;
        member.jumpStat = jump;
        member.speedStat = speed;
        sim.st().movementProfile = BotMovementProfile.fromCharacter(member);
        BotNavigationGraphProvider.getGraph(room, sim.st().movementProfile);
        BotPhysicsEngine.beginPortalDrop(sim.st(), member, sim.p());

        for (var data : mapData(id).getChildByPath("reactor")) {
            int boxId = DataTool.getIntConvert("id", data, 0);
            if (boxId < first || boxId > last) continue;
            var box = new Reactor(ReactorFactory.getReactor(boxId), boxId);
            if (boxId == 2002018) box.setState((byte) 1); // revealed jail prize
            box.setPosition(new Point(DataTool.getInt("x", data), DataTool.getInt("y", data)));
            room.addMapObject(box);
        }
        List<Integer> opened = new ArrayList<>();
        try (var hits = mockStatic(CustomReactor.class)) {
            hits.when(() -> CustomReactor.hitReactorWithScript(eq(room), anyInt(), eq(member))).thenAnswer(call -> {
                Reactor box = room.getReactorByOid(call.getArgument(1));
                Point target = box.getPosition();
                assertTrue(Math.abs(sim.p().x - target.x) <= 90 && Math.abs(sim.p().y - target.y) <= 70,
                        () -> "Strike from " + sim.p() + " to " + target);
                box.setState(box.getStats().getNextState(box.getState(), (byte) 0));
                if (!box.isActive()) opened.add(GCMovement.groundPointBelow(room, target.x, target.y).y);
                return null;
            });
            int ticksPerBeat = (int) (GrindTickRegistry.TICK_MS / BotPhysicsEngine.cfg.TICK_MS);
            for (int beat = 0; beat < 1200 + count * 16; beat++) {
                if (!PqActions.reactorBeatArmed(member)) {
                    if (!PqActions.workBonusBoxes(member, room, first, last)) break;
                    if (!PqActions.reactorBeatArmed(member) && GCMovement.isSettled(member)) break;
                }
                PqActions.workReactorOnBeat(member);
                tickN(sim, ticksPerBeat);
            }
        }
        assertEquals(count, opened.size(), () -> GCMovement.movementStateReport(member));
        assertEquals(opened.stream().sorted().toList(), opened);
        // The fighter cannot get onto 16 of Amoria's 95 box platforms from this spawn.
        for (Reactor box : room.getReactorsByIdRange(first, last)) {
            if (!box.isActive()) continue;
            Point at = box.getPosition();
            Point floor = GCMovement.groundPointBelow(room, at.x, at.y);
            assertFalse(GCMovement.canPathTo(member, floor.x, floor.y), () -> "Missed reachable box at " + at);
        }
    }

    @ParameterizedTest
    @CsvSource({"920010400,2002011,-112,-134", "920010500,2002012,-162,-808",
            "920010700,2002013,-217,-1634", "920010800,2002003,-198,516"})
    void orbisReachesAndBreaksTheActualPrizeReactor(int mapId, int reactorId, int startX, int startY) {
        assumeTrue(wzAvailable(mapId), "GMS083 Map.wz and Reactor.wz needed");
        MapleMap room = realRoom(mapId);
        var data = mapData(mapId).getChildByPath("reactor").getChildren().stream()
                .filter(entry -> DataTool.getIntConvert("id", entry, 0) == reactorId)
                .findFirst().orElseThrow();
        Point target = new Point(DataTool.getInt("x", data), DataTool.getInt("y", data));
        Reactor prize = new Reactor(ReactorFactory.getReactor(reactorId), reactorId);
        prize.setState((byte) 1); // revealed box or planted spring
        prize.setPosition(target);
        room.addMapObject(prize);

        Sim sim = sim(room, GCMovement.groundPointBelow(room, startX, startY));
        Character member = sim.st().bot;
        int oid = prize.getObjectId();
        assertEquals(PqActions.Approach.TRAVELLING, PqActions.approachReactor(member, room, oid, true, true));
        try (var hits = mockStatic(CustomReactor.class)) {
            hits.when(() -> CustomReactor.hitReactorWithScript(room, oid, member)).thenAnswer(call -> {
                Point here = member.getPosition();
                assertTrue(Math.abs(here.x - target.x) <= 90 && Math.abs(here.y - target.y) <= 70,
                        () -> "Strike from " + here + " to " + target);
                prize.setState(prize.getStats().getNextState(prize.getState(), (byte) 0));
                return null;
            });
            int ticksPerBeat = (int) (GrindTickRegistry.TICK_MS / BotPhysicsEngine.cfg.TICK_MS);
            for (int beat = 0; beat < 200 && PqActions.reactorBeatArmed(member); beat++) {
                PqActions.workReactorOnBeat(member);
                tickN(sim, ticksPerBeat);
            }
        }
        assertEquals(5, prize.getState(), () -> GCMovement.movementStateReport(member));
        if (mapId == OrbisPqData.STAGE_PAPA) {
            Point exit = GCMovement.portalApproachPoint(room, room.getPortal("in00"));
            assertTrue(GCMovement.canPathBetween(member, sim.p(), exit), "The carrier must be able to reach the garden exit");
        }
    }

    @ParameterizedTest
    @CsvSource({"CLERIC,75,100,sp,", "FIGHTER,51,100,in02,4001046", "FIGHTER,70,100,in05,4001046",
            "FIGHTER,51,105,in02,4001046", "FIGHTER,70,110,in01,4001046"})
    void orbisFitsCarriedStatuePiecesOnTheRealTowerFloor(Job job, int level, int speed, String arrival, Integer onlyItem) {
        int id = OrbisPqData.TOWER_MAP;
        assumeTrue(wzAvailable(id), "Map.wz and Reactor.wz needed");
        MapleMap geometry = realRoom(id);
        geometry.generateMapDropRangeCache();
        MapleMap tower = spy(geometry);
        Sim sim = scriptSim(tower, tower, new ArrayList<>());
        ScriptCharacter member = (ScriptCharacter) sim.st().bot;
        member.job = job;
        member.level = level;
        member.speedStat = speed;
        sim.st().movementProfile = BotMovementProfile.fromCharacter(member);
        BotNavigationGraphProvider.getGraph(geometry, sim.st().movementProfile);
        Point start = GCMovement.portalApproachPoint(tower, tower.getPortal(arrival));
        BotPhysicsEngine.teleportTo(sim.st(), member, start);
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());
        var remaining = new HashMap<Integer, Reactor>();
        for (var entry : mapData(id).getChildByPath("reactor")) {
            int reactorId = DataTool.getIntConvert("id", entry, 0);
            if (reactorId != OrbisPqData.STATUE_BASE_REACTOR
                    && (reactorId < OrbisPqData.SCAR_FIRST || reactorId > OrbisPqData.SCAR_LAST)) continue;
            Reactor reactor = new Reactor(ReactorFactory.getReactor(reactorId), reactorId);
            reactor.setPosition(new Point(DataTool.getInt("x", entry), DataTool.getInt("y", entry)));
            int itemId = reactor.getReactItem(reactor.getEventState()).getLeft();
            if (onlyItem == null || itemId == onlyItem) {
                remaining.put(itemId, reactor);
            } else if (reactorId != OrbisPqData.STATUE_BASE_REACTOR) {
                reactor.setState((byte) 1);
            }
            tower.addMapObject(reactor);
        }
        assertEquals(onlyItem == null ? 7 : 1, remaining.size());
        var instance = tower.getEventInstance();
        if (remaining.containsKey(OrbisPqData.STATUE_PIECE_8)) {
            MapItem seed = new MapItem(new Item(OrbisPqData.PAPA_SEED, (short) 0, (short) 1), new Point(),
                    member, member, member.getClient(), (byte) 2, false);
            seed.setPickedUp(true);
            when(instance.getObjectProperty("solomapling.opq.papaSpringSeed")).thenReturn(seed);
        }
        when(instance.getIntProperty(any())).thenAnswer(call -> switch (call.<String>getArgument(0)) {
            case "statusStg7" -> remaining.size() == 1 && remaining.containsKey(OrbisPqData.STATUE_PIECE_8) ? 1 : -1;
            case "statusStg8" -> -1;
            default -> 1;
        });
        member.carriedQuestItems = remaining.keySet();
        doAnswer(call -> {
            Item item = call.getArgument(2);
            Point origin = call.getArgument(3);
            Reactor reactor = remaining.remove(item.getItemId());
            assertNotNull(reactor);
            assertTrue(reactor.getArea().contains(member.getPosition()));
            assertTrue(reactor.getArea().contains(tower.calcDropPos(new Point(origin), origin)));
            assertEquals(1, item.getQuantity());
            reactor.setState((byte) 1);
            return null;
        }).when(tower).spawnItemDrop(eq(member), eq(member), any(Item.class), any(Point.class), eq(true), eq(false));

        var coordinator = mock(OPQOrchestrator.class);
        when(coordinator.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var runs = mockStatic(OPQOrchestrator.class, call -> coordinator);
             var inventory = mockStatic(InventoryManipulator.class)) {
            var bot = new OPQBot(member);
            bot.setRunning(true);
            for (int beat = 0; beat < 180 && !remaining.isEmpty(); beat++) {
                bot.updateState();
                tickN(sim, 10);
            }
        }
        assertTrue(remaining.isEmpty(), () -> remaining.keySet() + " " + GCMovement.movementStateReport(member));
    }

    @ParameterizedTest
    @CsvSource({"110,115", "115,120"})
    void orbisTakesTheUpperShelfDownJumpWhenTheLiveWalkOffMisses(int speed, int jump) {
        int id = OrbisPqData.TOWER_MAP;
        assumeTrue(wzAvailable(id), "GMS083 WZ needed");
        Sim sim = sim(id, new Point(-62, -1234));
        var state = sim.st();
        state.movementProfile = new BotMovementProfile(speed, jump);
        var graph = BotNavigationGraphProvider.getGraph(sim.map(), state.movementProfile);
        Point scar = new Point(-164, -1040);
        int destination = graph.findRegionId(sim.map(), scar);
        GCMovement.move(state.bot, scar.x, scar.y);

        boolean downJumpedToScar = false;
        for (int tick = 0; tick < 400 && state.moveTarget != null; tick++) {
            tickN(sim, 1);
            var edge = state.navEdge;
            if (state.downJumpPending && edge != null && edge.toRegionId == destination) {
                downJumpedToScar = true;
                assertEquals(-1267, sim.p().y, "the descent starts on the upper-left shelf");
            }
        }
        assertTrue(downJumpedToScar, () -> GCMovement.movementStateReport(state.bot));
        assertTrue(GCMovement.withinArrivalBox(sim.p(), scar), () -> GCMovement.movementStateReport(state.bot));
    }

    @ParameterizedTest
    @CsvSource({"100,100,4444444444444444,01010", "100,100,1234321414232413,10001", "140,123,4321432143214321,01001"})
    void orbisUpwardPassageLearnsTheStairsAndReturnsAfterSettingTheLevers(int speed, int jump, String stairs, String levers) {
        int id = OrbisPqData.STAGE_UP;
        assumeTrue(wzAvailable(id) && hostPortalScript("party3_r6pt"), "GMS083 WZ and scripts needed");
        MapleMap room = realRoom(id);
        var visits = new ArrayList<PortalVisit>();
        var refused = new AtomicBoolean();
        String firstCorrect = "rp01" + stairs.charAt(0);
        Sim sim = scriptSim(room, room, visits,
                visit -> !visit.from().equals(firstCorrect) || !refused.compareAndSet(false, true));
        ScriptCharacter member = (ScriptCharacter) sim.st().bot;
        member.speedStat = speed;
        member.jumpStat = jump;
        sim.st().movementProfile = BotMovementProfile.fromCharacter(member);
        var instance = member.getEventInstance();
        when(instance.getIntProperty(any())).thenAnswer(call -> switch (call.<String>getArgument(0)) {
            case "statusStg0", "statusStg1", "statusStg2", "statusStg3", "statusStg4", "statusStg5" -> 1;
            case "statusStg6" -> 0;
            default -> -1;
        });
        orbisEarlierPrizesHeldByPlayer(instance, member);
        when(instance.getProperty("stage6_comb")).thenReturn("0" + stairs);
        when(instance.getProperty("stage6_c")).thenReturn(levers);
        Point start = GCMovement.portalApproachPoint(room, room.getPortal("st00"));
        BotPhysicsEngine.teleportTo(sim.st(), member, start);
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());
        BotNavigationGraphProvider.getGraph(room, sim.st().movementProfile);

        for (var entry : mapData(id).getChildByPath("reactor")) {
            int reactorId = org.gms.provider.DataTool.getIntConvert("id", entry, 0);
            if (reactorId != OrbisPqData.LEVER_REACTOR) continue;
            var lever = new org.gms.server.maps.Reactor(
                    org.gms.server.maps.ReactorFactory.getReactor(reactorId), reactorId);
            lever.setName(org.gms.provider.DataTool.getString("name", entry));
            lever.setPosition(new Point(org.gms.provider.DataTool.getInt("x", entry),
                    org.gms.provider.DataTool.getInt("y", entry)));
            room.addMapObject(lever);
        }
        // A teammate may have already flipped the wrong lever. It must be turned back off.
        room.getReactorByName("3").setState((byte) 1);
        List<String> strikes = new ArrayList<>();
        var coordinator = mock(OPQOrchestrator.class);
        when(coordinator.getSharedContext()).thenReturn(new OPQSharedContext());
        Point eak = room.getNPCById(OrbisPqData.EAK).getPosition();
        try (var generation = mockStatic(BotGeneration.class);
             var runs = mockStatic(OPQOrchestrator.class, call -> coordinator);
             var attack = mockStatic(BotAttack.class);
             var reactor = mockStatic(CustomReactor.class)) {
            attack.when(() -> BotAttack.basicSwing(member)).thenReturn(true);
            reactor.when(() -> CustomReactor.hitReactorWithScript(eq(room), anyInt(), eq(member)))
                    .thenAnswer(call -> {
                        var lever = room.getReactorByOid(call.getArgument(1));
                        strikes.add(lever.getName());
                        lever.setState((byte) (1 - lever.getState()));
                        return null;
                    });
            var bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            for (int beat = 0; beat < 1_200; beat++) {
                bot.updateState();
                tickN(sim, 15);
                if (strikes.size() == 3 && sim.p().distance(eak) < 55 && GCMovement.isSettled(member)) break;
            }
        }
        List<String> correct = java.util.stream.IntStream.range(0, stairs.length())
                .mapToObj(i -> String.format(java.util.Locale.ROOT, "rp%02d%c", i + 1, stairs.charAt(i))).toList();
        List<String> tried = visits.stream().map(PortalVisit::from).toList();
        assertTrue(refused.get(), "A refused correct portal must still be tried again");
        assertTrue(tried.containsAll(correct), () -> tried + " " + GCMovement.movementStateReport(member));
        List<String> wrong = tried.stream().filter(guess -> !correct.contains(guess)).toList();
        assertEquals(wrong.stream().distinct().toList(), wrong, "Do not repeat a rejected portal");
        assertEquals(3, strikes.size(), () -> strikes + " " + GCMovement.movementStateReport(member));
        for (int i = 0; i < levers.length(); i++) {
            assertEquals(levers.charAt(i) - '0', room.getReactorByName(Integer.toString(i + 1)).getState());
        }
        assertTrue(sim.p().distance(eak) < 55, () -> GCMovement.movementStateReport(member));
    }

    private static Character partyLeaderIn(Character bot, MapleMap room) {
        Character leader = mock(Character.class);
        when(leader.getMap()).thenReturn(room);
        when(leader.getId()).thenReturn(123);
        PartyCharacter captain = mock(PartyCharacter.class);
        when(captain.getId()).thenReturn(123);
        when(captain.getPlayer()).thenReturn(leader);
        when(bot.getParty().getLeader()).thenReturn(captain);
        when(bot.getParty().getLeaderId()).thenReturn(123);
        when(bot.getParty().getMembers()).thenReturn(List.of(captain));
        when(bot.getEventInstance().getPlayers()).thenReturn(List.of(bot, leader));
        when(bot.getEventInstance().getLeader()).thenReturn(leader);
        return leader;
    }

    @ParameterizedTest
    @CsvSource({"926100000,2112007,4001131,rnj1_pt00", "926110000,2112013,4001130,jnr1_pt00"})
    void magatiaCanInspectEveryBookEvenWhenTheSwitchComesFirst(int mapId, int npcId, int letter, String script) {
        assumeTrue(wzAvailable(mapId) && hostPortalScript(script), "GMS083 WZ and portal scripts needed");
        MapleMap room = realRoom(mapId);
        MapleMap hall = realRoom(mapId + 1);
        Sim sim = scriptSim(room, hall, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        partyLeaderIn(bot, hall);
        var searched = new HashSet<String>();
        when(bot.getEventInstance().getIntProperty(any())).thenAnswer(call -> {
            String key = call.getArgument(0);
            if (key.equals("statusStg1")) return 1;
            return searched.contains(key) ? -1 : 0;
        });
        var manager = mock(NPCScriptManager.class);
        when(manager.start(eq(bot.getClient()), eq(npcId), anyInt(), isNull(Character.class)))
                .thenReturn(true) // The host also returns true on cooldown, without running the script.
                .thenAnswer(call -> {
                    int oid = call.getArgument(2);
                    assertTrue(sim.p().distance(room.getMapObject(oid).getPosition()) < 100);
                    assertTrue(searched.add("stg1_b" + oid % 26), "A consumed book was clicked again");
                    if (searched.size() == 26) bot.carriedQuestItems = Set.of(letter);
                    return true;
                });
        try (var generation = mockStatic(BotGeneration.class); var scripts = mockStatic(NPCScriptManager.class)) {
            scripts.when(NPCScriptManager::getInstance).thenReturn(manager);
            var member = new MagatiaPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 400 && bot.getMap() == room; beat++) {
                member.updateState();
                tickN(sim, 10);
            }
        }
        assertEquals(26, searched.size(), () -> searched + " " + GCMovement.movementStateReport(bot));
        assertEquals(hall, bot.getMap(), () -> GCMovement.movementStateReport(bot));
    }

    @ParameterizedTest
    @CsvSource({"926110201,FIGHTER", "926100201,CLERIC", "926110202,FIGHTER",
            "926110202,CLERIC", "926100202,CLERIC", "926100202,HERMIT"})
    void magatiaDocumentRoomsRequireARoundTripToEveryShuffledBoxPosition(int mapId, Job job) {
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        MapleMap room = realRoom(mapId);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.job = job;
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        assertTrue(GCMovement.ensureGraph(bot));
        tickN(sim, 30);
        Point exit = GCMovement.portalApproachPoint(room, room.getPortal("out00"));
        boolean reachable = mapId % 10_000 == 201 || job == Job.CLERIC;
        for (var data : mapData(mapId).getChildByPath("reactor")) {
            if (DataTool.getIntConvert("id", data, 0) > 2612004) continue;
            Point p = new Point(DataTool.getInt("x", data), DataTool.getInt("y", data));
            assertEquals(reachable, GCMovement.canPathTo(bot, p.x, p.y), () -> job + " to " + p);
            if (reachable) assertTrue(GCMovement.canPathBetween(bot, p, exit), () -> job + " from " + p);
        }
    }

    @ParameterizedTest
    @CsvSource({"926110201,FIGHTER,2612002,82,-326,jnr_201_0,jnr31_out,4001134",
            "926100202,CLERIC,2612001,490,-404,rnj_202,rnj32_out,4001135"})
    void magatiaBreaksTheFarDocumentBoxAndCarriesItsContentsThroughTheExit(
            int mapId, Job job, int boxId, int x, int y, String script, String exitName, int document) {
        assumeTrue(wzAvailable(mapId) && hostPortalScript(script), "GMS083 WZ and portal scripts needed");
        MapleMap room = realRoom(mapId);
        MapleMap lab = realRoom(mapId / 100 * 100);
        Sim sim = scriptSim(room, lab, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.job = job;
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        partyLeaderIn(bot, lab);
        Reactor box = new Reactor(ReactorFactory.getReactor(boxId), boxId);
        box.setName("box");
        box.setPosition(new Point(x, y));
        room.addMapObject(box);
        int gateId = mapId % 100 == 1 ? 2618003 : 2618004;
        Reactor gate = new Reactor(ReactorFactory.getReactor(gateId), gateId);
        gate.setName(exitName);
        gate.setState((byte) 1);
        room.addMapObject(gate);
        MapItem drop = new MapItem(new Item(document, (short) 0, (short) 1), box.getPosition(), box,
                bot, bot.getClient(), (byte) 2, false);
        try (var generation = mockStatic(BotGeneration.class); var attacks = mockStatic(BotAttackDriver.class);
             var swings = mockStatic(BotAttack.class); var hits = mockStatic(CustomReactor.class);
             var loot = mockStatic(DropCommands.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            swings.when(() -> BotAttack.basicSwing(bot)).thenReturn(true);
            hits.when(() -> CustomReactor.hitReactorWithScript(room, box.getObjectId(), bot)).thenAnswer(call -> {
                assertTrue(sim.p().distance(box.getPosition()) < 100);
                box.setState(box.getStats().getNextState(box.getState(), (byte) 0));
                if (!box.isActive()) room.addMapObject(drop);
                return null;
            });
            loot.when(() -> DropCommands.botLootSingleDrop(eq(bot), eq(drop))).thenAnswer(call -> {
                assertTrue(sim.p().distance(drop.getPosition()) < 100);
                drop.setPickedUp(true);
                room.removeMapObject(drop);
                bot.carriedQuestItems = Set.of(document);
                return null;
            });
            var member = new MagatiaPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 360 && bot.getMap() == room; beat++) {
                if (beat % 4 == 0) member.updateState();
                member.grindTick();
                tickN(sim, (int) (GrindTickRegistry.TICK_MS / BotPhysicsEngine.cfg.TICK_MS));
            }
        }
        assertEquals(1, bot.getItemQuantity(document, false), () -> GCMovement.movementStateReport(bot));
        assertEquals(lab, bot.getMap(), () -> GCMovement.movementStateReport(bot));
    }

    @ParameterizedTest
    @CsvSource({"926110203,2112010,4001130,jnr3_out", "926100203,2112000,4001131,rnj3_out"})
    void magatiaDeliversTheLetterAndReachesYuleteInTimeButWaitsForThePartyToStandClear(
            int mapId, int id, int letter, String script) {
        assumeTrue(wzAvailable(mapId) && hostPortalScript(script)
                && (Files.isRegularFile(Path.of("scripts/npc", id + ".js"))
                || Files.isRegularFile(Path.of("scripts-zh-CN/npc", id + ".js"))));
        MapleMap lab = realRoom(mapId - 3);
        Reactor gate = new Reactor(ReactorFactory.getReactor(2618007), 2618007);
        gate.setName(script + "3");
        gate.setState((byte) 1);
        lab.addMapObject(gate);
        MapleMap room = realRoom(mapId);
        NPC npc = new NPC(id, new NPCStats("Yulete"));
        npc.setPosition(new Point(252, 243));
        room.addMapObject(npc);
        Sim sim = scriptSim(lab, room, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.carriedQuestItems = Set.of(letter);
        Character leader = partyLeaderIn(bot, room);
        when(leader.getType()).thenReturn(MapObjectType.PLAYER);
        when(leader.getPosition()).thenReturn(new Point(-57, 243));
        room.addMapObject(leader);
        Client client = bot.getClient();
        when(client.canClickNPC()).thenReturn(true);
        var instance = bot.getEventInstance();
        var flags = new HashMap<String, Integer>();
        when(instance.getIntProperty(any())).thenAnswer(call -> flags.getOrDefault(call.getArgument(0), 0));
        doAnswer(call -> flags.put(call.getArgument(0), call.getArgument(1))).when(instance).setIntProperty(any(), anyInt());
        flags.put("statusStg4", 1);
        long deadline = MovementClock.nowMs() + 10_000;
        var nextTick = new AtomicLong();
        try (var generation = mockStatic(BotGeneration.class); var inventory = mockStatic(InventoryManipulator.class);
             var storage = mockStatic(CharacterStorage.class); var wheel = mockStatic(BotTickService.class);
             var executor = mockStatic(ExecutorServiceManager.class); var greeting = mockStatic(PlayerReaction.class)) {
            var member = new MagatiaPQBot(bot);
            member.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(member);
            greeting.when(() -> PlayerReaction.rollReaction(anyInt(), anyInt(), anyInt()))
                    .thenReturn(PlayerReaction.ReactionType.STOP_REACT);
            executor.when(() -> ExecutorServiceManager.runAsync(any())).thenAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return null;
            });
            wheel.when(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), anyLong())).thenAnswer(call -> {
                nextTick.accumulateAndGet(MovementClock.nowMs() + call.<Long>getArgument(2), Math::min);
                return null;
            });
            while (MovementClock.nowMs() < deadline && !flags.containsKey("yuleteTalked")) {
                long now = MovementClock.nowMs();
                if (now >= nextTick.get()) {
                    nextTick.set(now + 6_000); // slowest normal cadence, shortened only by actual wakeups
                    member.updateState();
                    if (bot.getMap() == room && sim.p().distance(npc.getPosition()) < 390
                            && leader.getPosition().x == -57) {
                        verify(client).setClickedNPC(); // Only the letter: the leader is still 309 px from Yulete.
                        when(leader.getPosition()).thenReturn(new Point(-58, 243));
                    }
                }
                tickN(sim, 1);
            }
            inventory.verify(() -> InventoryManipulator.removeById(client, InventoryType.ETC, letter, 1, true, false));
            verify(instance).setIntProperty("npcShocked", 1);
            assertTrue(sim.p().distance(npc.getPosition()) >= 310);
            assertEquals(1, flags.get("yuleteTalked"), () -> GCMovement.movementStateReport(bot));
            flags.put("yuleteTalked", -1);
            member.updateState();
            verify(client, times(2)).setClickedNPC();
        }
    }

    @ParameterizedTest
    @CsvSource({"926110401,9300138,-126,2112010,9300151", "926100401,9300137,-116,2112000,9300139"})
    void magatiaSoloBotSummonsProtectsTheCaptiveAndRejoinsTheFight(
            int mapId, int captiveId, int y, int npcId, int bossId) {
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        MapleMap room = realRoom(mapId);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        Character bot = sim.st().bot;
        partyLeaderIn(bot, room);
        NPC npc = new NPC(npcId, new NPCStats("Yulete"));
        npc.setPosition(new Point(200, 100));
        room.addMapObject(npc);
        var stats = new MonsterStats();
        stats.setHp(30_000);
        stats.setFriendly(true);
        Monster captive = new Monster(captiveId, stats);
        captive.setPosition(new Point(-414, y));
        room.addMapObject(captive);
        stats.setFriendly(false);
        Monster attacker = new Monster(9300150, stats);
        attacker.setPosition(new Point(-278, y));
        room.addMapObject(attacker);
        Monster boss = new Monster(bossId, stats);
        boss.setPosition(new Point(250, 150));
        var manager = mock(NPCScriptManager.class);
        when(manager.start(bot.getClient(), npcId, npc.getObjectId(), (Character) null)).thenAnswer(call -> {
            assertTrue(sim.p().distance(npc.getPosition()) < 100);
            room.addMapObject(boss);
            when(bot.getEventInstance().getIntProperty("statusStg7")).thenReturn(1);
            return true;
        });
        try (var generation = mockStatic(BotGeneration.class); var attacks = mockStatic(BotAttackDriver.class);
             var scripts = mockStatic(NPCScriptManager.class)) {
            scripts.when(NPCScriptManager::getInstance).thenReturn(manager);
            var member = new MagatiaPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 80 && sim.p().distance(attacker.getPosition()) > 80; beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertTrue(sim.p().distance(attacker.getPosition()) <= 80, () -> GCMovement.movementStateReport(bot));
            room.removeMapObject(attacker);
            for (int beat = 0; beat < 50 && sim.p().distance(boss.getPosition()) > 80; beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertTrue(sim.p().distance(boss.getPosition()) <= 80, () -> GCMovement.movementStateReport(bot));
            verify(manager).start(bot.getClient(), npcId, npc.getObjectId(), (Character) null);
        }
    }

    @ParameterizedTest
    @CsvSource({"926100301,rnj5_rp,3333333333", "926110304,jnr5_rp,3021310232"})
    void magatiaUsesItsOwnLaneAndNeverRepeatsARejectedDoor(int mapId, String script, String answer) {
        assumeTrue(wzAvailable(mapId) && hostPortalScript(script), "GMS083 WZ and scripts needed");
        MapleMap lane = realRoom(mapId);
        MapleMap next = realRoom(mapId - mapId % 100 + 100);
        var visits = new ArrayList<PortalVisit>();
        var refused = new AtomicBoolean();
        var firstCorrect = new PortalVisit("pt03", "pt13");
        Sim sim = scriptSim(lane, next, visits, visit -> !visit.equals(firstCorrect)
                || !visits.contains(firstCorrect) || !refused.compareAndSet(false, true));
        Character bot = sim.st().bot;
        when(bot.getEventInstance().getProperty("stage6_comb" + mapId % 10)).thenReturn(answer);
        try (var generation = mockStatic(BotGeneration.class)) {
            var member = new MagatiaPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 1500 && bot.getMap() == lane; beat++) {
                member.updateState();
                tickN(sim, 10);
            }
        }
        assertEquals(next, bot.getMap(), () -> visits + " " + GCMovement.movementStateReport(bot));
        var rejected = visits.stream().filter(v -> v.to().equals("fail")).map(PortalVisit::from).toList();
        assertEquals(rejected.stream().distinct().toList(), rejected);
        assertEquals(answer.chars().map(c -> c - '0').sum(), rejected.size());
        assertTrue(refused.get(), "A valid, already learned door must be retried after a refused warp");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void amoriaEntersItsOwnGenderDoorAndReturnsAfterThatSideIsClear(int gender) {
        int id = AmoriaPqData.ENTRY_MAP;
        assumeTrue(wzAvailable(id) && hostPortalScript("gendergo"), "GMS083 WZ and scripts needed");
        MapleMap room = realRoom(id);
        List<PortalVisit> visits = new ArrayList<>();
        Sim sim = scriptSim(room, room, visits);
        Character bot = sim.st().bot;
        bot.setGender(gender);
        Monster mob = mock(Monster.class);
        when(mob.getType()).thenReturn(MapObjectType.MONSTER);
        when(mob.isAlive()).thenReturn(true);
        when(mob.getPosition()).thenReturn(gender == 1 ? new Point(-1440, 1870) : new Point(360, 1450));
        room.addMapObject(mob);
        String prefix = gender == 1 ? "female" : "male";
        try (var generation = mockStatic(BotGeneration.class)) {
            var member = new AmoriaPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 70 && visits.isEmpty(); beat++) {
                member.updateState();
                tickN(sim, 10);
            }
            assertEquals(List.of(new PortalVisit(prefix + "00", prefix + "01")), visits);
            when(mob.isAlive()).thenReturn(false);
            for (int beat = 0; beat < 50 && sim.p().y > 900; beat++) {
                member.updateState();
                tickN(sim, 10);
            }
            assertTrue(sim.p().y < 900, () -> GCMovement.movementStateReport(bot));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void amoriaWalksTheLinkedGateFromTheRealEntrance(int gate) {
        int id = AmoriaPqData.ENTRY_MAP;
        String script = "apq0" + gate;
        assumeTrue(wzAvailable(id) && hostPortalScript(script), "GMS083 WZ and scripts needed");
        MapleMap entrance = realRoom(id);
        MapleMap next = realRoom(670010300 + gate);
        String gateName = "go0" + gate;
        entrance.getPortal(gateName).setScriptName(script);
        var visits = new ArrayList<PortalVisit>();
        Sim sim = scriptSim(entrance, next, visits);
        Character bot = sim.st().bot;
        Character leader = mock(Character.class);
        when(leader.getMap()).thenReturn(next);
        var captain = mock(org.gms.net.server.world.PartyCharacter.class);
        when(captain.getPlayer()).thenReturn(leader);
        when(bot.getParty().getLeader()).thenReturn(captain);
        when(bot.getEventInstance().getProperty("1stageclear")).thenReturn("true");

        try (var generation = mockStatic(BotGeneration.class)) {
            var member = new AmoriaPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 150 && bot.getMap() == entrance; beat++) {
                member.updateState();
                tickN(sim, 10);
            }
        }
        assertEquals(next, bot.getMap(), () -> visits + " " + GCMovement.movementStateReport(bot));
        assertEquals(gateName, visits.getFirst().from());
    }

    @Test
    void zakumEntersTheKeyRoomOnArrivalWithoutWaitingForTheLootShieldToExpire() {
        assumeTrue(wzAvailable(ZakumPqData.ENTRY_MAP), "GMS083 WZ needed");
        MapleMap entrance = realRoom(ZakumPqData.ENTRY_MAP);
        MapleMap branch = realRoom(280010070);
        MapleMap chest = realRoom(280011005);
        Sim sim = scriptSim(entrance, branch, new ArrayList<>());
        Character bot = sim.st().bot;
        when(bot.getEventInstance().getMapInstance(chest.getId())).thenReturn(chest);
        BotPhysicsEngine.teleportTo(sim.st(), bot, new Point(940, -402));
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());
        Point approach = GCMovement.portalApproachPoint(entrance, entrance.getPortal("in07"));

        try (var generation = mockStatic(BotGeneration.class)) {
            var member = new ZakumPQBot(bot);
            member.setRunning(true);
            member.updateState();
            for (int beat = 0; beat < 100 && GCMovement.hasMoveTarget(bot); beat++) {
                tickN(sim, 1);
            }
            assertTrue(GCMovement.withinArrivalBox(sim.p(), approach));
            assertTrue(PqActions.movementShielded(bot.getId()));

            member.updateState();
        }
        assertEquals(branch, bot.getMap(), () -> GCMovement.movementStateReport(bot));
    }

    @Test
    void zakumWalksTheOreBackToAuraThroughBothRealMineDoors() {
        assumeTrue(wzAvailable(280011005), "GMS083 WZ needed");
        MapleMap chest = realRoom(280011005);
        MapleMap junction = realRoom(280011000);
        MapleMap entrance = realRoom(ZakumPqData.ENTRY_MAP);
        Sim sim = scriptSim(chest, junction, new ArrayList<>());
        var bot = (ScriptCharacter) sim.st().bot;
        var instance = bot.getEventInstance();
        entrance.setEventInstance(instance);
        when(instance.getMapInstance(entrance.getId())).thenReturn(entrance);
        bot.carriedQuestItems = Set.of(ZakumPqData.FIRE_ORE);
        BotPhysicsEngine.teleportTo(sim.st(), bot, new Point(380, 440));
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());

        try (var generation = mockStatic(BotGeneration.class)) {
            var member = new ZakumPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 300 && bot.getMap() != entrance; beat++) {
                member.updateState();
                tickN(sim, 10);
            }
        }
        assertEquals(entrance, bot.getMap(), () -> GCMovement.movementStateReport(bot));
    }

    @Test
    void amoriaOpensAndWalksThroughAllSevenGatesBeforeRallying() {
        int id = 670010600;
        assumeTrue(wzAvailable(id) && hostPortalScript("apqDoor"), "GMS083 WZ and scripts needed");
        MapleMap room = realRoom(id);
        List<PortalVisit> visits = new ArrayList<>();
        Sim sim = scriptSim(room, room, visits);
        Character bot = sim.st().bot;
        var area = mapData(id).getChildByPath("area/2");
        int left = org.gms.provider.DataTool.getInt("x1", area);
        int top = org.gms.provider.DataTool.getInt("y1", area);
        var finish = new Rectangle(left, top, org.gms.provider.DataTool.getInt("x2", area) - left,
                org.gms.provider.DataTool.getInt("y2", area) - top);
        for (var entry : mapData(id).getChildByPath("reactor")) {
            var gate = new org.gms.server.maps.Reactor(
                    org.gms.server.maps.ReactorFactory.getReactor(6702001), 6702001);
            gate.setName(org.gms.provider.DataTool.getString("name", entry));
            gate.setPosition(new Point(org.gms.provider.DataTool.getInt("x", entry),
                    org.gms.provider.DataTool.getInt("y", entry)));
            room.addMapObject(gate);
        }
        var nextBeatMs = new AtomicLong();
        long deadline = MovementClock.nowMs() + 240_000;
        try (var generation = mockStatic(BotGeneration.class);
             var attack = mockStatic(BotAttack.class);
             var reactor = mockStatic(CustomReactor.class);
             var wheel = mockStatic(BotTickService.class)) {
            wheel.when(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), anyLong()))
                    .thenAnswer(call -> {
                nextBeatMs.accumulateAndGet(call.<Long>getArgument(2), Math::min);
                return null;
            });
            attack.when(() -> BotAttack.basicSwing(bot)).thenReturn(true);
            reactor.when(() -> CustomReactor.hitReactorWithScript(eq(room), anyInt(), eq(bot)))
                    .thenAnswer(call -> {
                var gate = room.getReactorByOid(call.getArgument(1));
                assertTrue(bot.getPosition().distance(gate.getPosition()) < 75);
                assertTrue(bot.getPosition().x < gate.getPosition().x);
                gate.setState((byte) (gate.getState() + 1));
                return null;
            });
            var member = new AmoriaPQBot(bot);
            member.setRunning(true);
            while (MovementClock.nowMs() < deadline && !finish.contains(sim.p())) {
                nextBeatMs.set(3_500);
                member.updateState();
                tickN(sim, (int) Math.max(1, nextBeatMs.get() / BotPhysicsEngine.cfg.TICK_MS));
            }
        }
        assertTrue(finish.contains(sim.p()), () -> visits + " " + GCMovement.movementStateReport(bot));
        assertTrue(MovementClock.nowMs() < deadline, "The original gate run only allows four minutes");
        assertEquals(java.util.stream.IntStream.range(0, 7)
                .mapToObj(i -> new PortalVisit("gt0" + i + "WP", "gt0" + i + "PIB")).toList(), visits);
    }

    private record PortalVisit(String from, String to) {}

    private static boolean hostPortalScript(String name) {
        return Files.isRegularFile(Path.of("scripts/portal", name + ".js"))
                || Files.isRegularFile(Path.of("scripts-zh-CN/portal", name + ".js"));
    }

    /** Play the real script; stub only applying its warp so the virtual movement driver owns position. */
    private static Sim scriptSim(MapleMap initial, MapleMap next, List<PortalVisit> visits) {
        return scriptSim(initial, next, visits, visit -> true);
    }

    private static Sim scriptSim(MapleMap initial, MapleMap next, List<PortalVisit> visits,
                                 Predicate<PortalVisit> allowWarp) {
        var instance = mock(EventInstanceManager.class);
        initial.setEventInstance(instance);
        next.setEventInstance(instance);
        when(instance.getMapInstance(initial.getId())).thenReturn(initial);
        when(instance.getMapInstance(next.getId())).thenReturn(next);
        Point start = initial.getPortal(0).getPosition();
        var pos = new AtomicReference<>(new Point(start));
        Character bot = new ScriptCharacter(initial, pos, instance, Job.FIGHTER, 75) {
            @Override
            public void changeMap(int mapId, Object target) {
                MapleMap destination = instance.getMapInstance(mapId);
                Portal arrival = target instanceof Integer n ? destination.getPortal(n)
                        : destination.getPortal((String) target);
                Portal source = getMap().getPortals().stream().filter(p -> p.getScriptName() != null)
                        .min(Comparator.comparingDouble(p -> p.getPosition().distanceSq(pos.get()))).orElseThrow();
                var visit = new PortalVisit(source.getName(), arrival.getName());
                if (!allowWarp.test(visit)) return;
                visits.add(visit);
                changeMap(destination, arrival);
            }
        };
        when(instance.getLeader()).thenReturn(bot);
        when(instance.getPlayers()).thenReturn(List.of(bot));
        Sim sim = registerSim(bot, initial, start, pos);
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        return sim;
    }

    /** Keep the script warp seam without a Mockito spy on the character read on every tick. */
    private abstract static class ScriptCharacter extends CharacterDouble {
        private final EventInstanceManager instance;
        private final Client client = mock(Client.class);
        private final Party party = mock(Party.class);
        private MapleMap currentMap;
        private Job job;
        private int level;
        private int speedStat = 100;
        private int jumpStat = 100;
        private Set<Integer> carriedQuestItems = Set.of();

        ScriptCharacter(MapleMap map, AtomicReference<Point> position, EventInstanceManager instance,
                        Job job, int level) {
            super(BOT_ID, map, position::get, position::set);
            this.currentMap = map;
            this.instance = instance;
            this.job = job;
            this.level = level;
            when(client.getPlayer()).thenReturn(this);
        }

        @Override public MapleMap getMap() { return currentMap; }
        @Override public int getMapId() { return currentMap.getId(); }
        @Override public EventInstanceManager getEventInstance() { return instance; }
        @Override public Client getClient() { return client; }
        @Override public Party getParty() { return party; }
        @Override public Job getJob() { return job; }
        @Override public int getLevel() { return level; }
        @Override public int getTotalMoveSpeedStat() { return speedStat; }
        @Override public int getTotalJumpStat() { return jumpStat; }
        @Override public boolean isLoggedInWorld() { return true; }

        @Override
        public int getItemQuantity(int itemId, boolean checkEquipped) {
            return !checkEquipped && carriedQuestItems.contains(itemId) ? 1
                    : super.getItemQuantity(itemId, checkEquipped);
        }

        @Override
        public void changeMap(MapleMap destination, Portal portal) {
            currentMap = destination;
            setPosition(new Point(portal.getPosition()));
        }

        @Override
        public abstract void changeMap(int mapId, Object target);
    }

    private static void tickAll(Sim[] sims, int ticks) {
        for (int tick = 0; tick < ticks; tick++) {
            for (Sim sim : sims) {
                if (tick % 30 == 0) ObserverTracker.markObservedNow(sim.st().bot.getMap());
                try {
                    TICK.invoke(null, sim.st());
                } catch (ReflectiveOperationException e) {
                    throw new RuntimeException(e.getCause() != null ? e.getCause() : e);
                }
            }
            MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
        }
    }

    private static void tickN(Sim sim, int ticks, boolean observed) {
        for (int i = 0; i < ticks; i++) {
            if (observed && i % 30 == 0) {
                ObserverTracker.markObservedNow(sim.st().bot.getMap());
            }
            try {
                TICK.invoke(null, sim.st());
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e.getCause() != null ? e.getCause() : e);
            }
            MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
        }
    }

    /**
     * The regression, measured end to end: one macro tick's pair (follow order, then the park
     * beat) must leave the bot walking to the chain door, and the real driver must carry it there.
     */
    @Test
    void oneMacroTickOfFollowThenParkStillReachesTheDoor() {
        assumeTrue(wzAvailable(MAP_ID), "Map.wz needed");
        Sim sim = sim(MAP_ID, new Point(0, 130));
        Point door = sim.map().getPortal("next00").getPosition();
        Character bot = sim.st().bot;

        // A park spot derived from the room's real geometry, the same one the cleared-stage beat
        // walks to. It MUST be the production parkSpot: the bug only fires when the bot stands
        // exactly on its own spot, because that is what sends the park beat down walkTo's
        // "already there" path (otherwise yieldsToLiveWalk stands the park down first).
        // parkSpot is fed the POST (stageNpcSpot), not the raw NPC pixel: that is what production
        // passes, and it is what puts the bot exactly on the spot the park beat will re-arm.
        Point post = invokeStageNpcSpot(bot);
        Point park = parkSpot(bot, post);
        sim.pos().set(new Point(park));
        BotPhysicsEngine.teleportTo(sim.st(), bot, new Point(park));
        BotMovementManager.resetEntryStateAfterTeleport(sim.st());
        assertTrue(Math.abs(park.x - door.x) > 8,
                "fixture: the park spot must be off the door, or the conflict cannot occur");

        // --- the macro tick, in its production order -------------------------------------------
        // 1) follow beat: the door order
        GCMovement.move(bot, door.x, door.y);
        assertNotNull(GCMovement.moveTargetOf(bot), "the follow beat must arm the door walk");
        // 2) stage work: the cleared-stage park beat, same tick, bot already on its park spot
        PqActions.waitNearStageNpc(bot, LudiPqData.stageNpcId(1));
        // ---------------------------------------------------------------------------------------

        assertEquals(door.x, GCMovement.moveTargetOf(bot).x,
                "the park beat discarded the door order issued in the same macro tick - the bot "
                        + "would re-issue it next tick and cancel it again, forever");

        // Now let the real driver run: the order must actually carry the bot to the door.
        tickN(sim, 400);
        double dist = sim.p().distance(door);
        assertTrue(dist <= 40,
                "the bot never reached the chain door: ended at " + sim.p() + ", door " + door
                        + " (dist " + String.format("%.1f", dist) + ")");
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4})
    void kerningExtraMemberWalksFromTheEntranceToCloto(int stage) {
        int mapId = KerningPqData.STAGE_1 + stage - 1;
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        MapleMap map = realRoom(mapId);
        Sim sim = sim(map, map.getPortal("sp").getPosition());
        Character bot = sim.st().bot;
        KerningStages.takeMyPlace(bot, stage, 3); // three puzzle spots; this is the fourth bot
        assertArrivesNearNpc(sim, KerningPqData.NPC_CLOTO);
    }

    @ParameterizedTest
    @CsvSource({"103000801,3", "103000802,4", "103000803,5", "922010800,4", "920010500,2"})
    void reachesTheCountedAreaAndWakesTheBotOnArrival(int mapId, int index) {
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        MapleMap map = realRoom(mapId);
        Sim sim = sim(map, map.getPortal("sp").getPosition());
        int stage = mapId - KerningPqData.STAGE_1 + 1;
        Point spot = switch (mapId) {
            case LudiPqData.STAGE_8 -> LudiPqData.CRATE_SPOTS.get(index);
            case OrbisPqData.STAGE_SEALED -> OrbisPqData.SEALED_AREAS[index];
            default -> KerningPqData.spotsFor(stage).get(index);
        };
        Rectangle area = switch (mapId) {
            case LudiPqData.STAGE_8 -> LudiPqData.crateAreas(map.getAreas()).get(index);
            case OrbisPqData.STAGE_SEALED -> OrbisPqData.SEALED_AREA_RECTS.get(index);
            default -> KerningPqData.areasFor(stage).get(index);
        };
        BotSM fsm = mock(BotSM.class);
        CharacterStorage.addActiveBot(BOT_ID, fsm);
        try {
            PqActions.holdPuzzleSpot(sim.st().bot, spot, area);
            verify(fsm, never()).requestTickWithin(0);
            tickN(sim, 500);
            assertTrue(area.contains(sim.p()), () -> "Outside " + area + " at " + sim.p());
            verify(fsm).requestTickWithin(0);
        } finally {
            CharacterStorage.removeActiveBot(BOT_ID);
        }
    }

    @Test
    void arrivalOutsideTheCountedAreaDoesNotImmediatelyRearmTheTick() {
        int mapId = KerningPqData.STAGE_4;
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        Point floor = KerningPqData.spotsFor(4).getLast();
        Sim sim = sim(mapId, floor);
        Point spot = new Point(floor.x, floor.y - 4);
        Rectangle area = new Rectangle(spot.x - 1, spot.y - 1, 3, 3);
        BotSM fsm = mock(BotSM.class);
        CharacterStorage.addActiveBot(BOT_ID, fsm);
        try {
            PqActions.holdPuzzleSpot(sim.st().bot, spot, area);
            GCMovementDriver.clearReachedMoveTarget(sim.st());
            assertNull(GCMovement.moveTargetOf(sim.st().bot), "the driver accepts the nearby floor");
            assertFalse(area.contains(sim.p()), "the judge does not count that floor position");
            verify(fsm, never()).requestTickWithin(0);
        } finally {
            CharacterStorage.removeActiveBot(BOT_ID);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4})
    void kerningClearedPuzzleReplacesTheSpotWalkButNotTheNextDoor(int stage) {
        int mapId = KerningPqData.STAGE_1 + stage - 1;
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        var puzzleSpots = KerningPqData.spotsFor(stage);
        Point start = puzzleSpots.getFirst();
        Sim sim = sim(mapId, start);
        Character bot = sim.st().bot;
        if (stage == 2) {
            var rope = sim.map().getRopes().stream().filter(r -> r.x() == start.x).findFirst().orElseThrow();
            BotPhysicsEngine.attachToRope(sim.st(), bot, rope, start.y);
        }
        PqActions.holdPuzzleSpot(bot, puzzleSpots.getLast(), KerningPqData.areasFor(stage).getLast());
        assertEquals(puzzleSpots.getLast(), GCMovement.moveTargetOf(bot));

        PqActions.waitNearPuzzleNpc(bot, KerningPqData.NPC_CLOTO);
        assertArrivesNearNpc(sim, KerningPqData.NPC_CLOTO);

        var door = sim.map().getPortal("next00");
        PqActions.walkToPortal(bot, door);
        Point approach = GCMovement.portalApproachPoint(sim.map(), door);
        assertEquals(approach, GCMovement.moveTargetOf(bot));
        PqActions.waitNearPuzzleNpc(bot, KerningPqData.NPC_CLOTO);
        assertEquals(approach, GCMovement.moveTargetOf(bot), "the leader's door order takes precedence");
    }

    @ParameterizedTest
    @CsvSource({
            "670010300,9201044,540,-1996",
            "670010301,9201044,-629,-1772",
            "670010302,9201044,-45,-1861",
            "670010400,9201044,742,122",
            "670010400,9201044,2030,201",
            "670010400,9201044,1952,48",
            "922010800,2040043,-128,412",
            "922010800,2040043,-216,-220",
            "920010500,2013001,84,-80",
            "920010500,2013001,78,-813"
    })
    void otherPlacementPuzzlesAlsoHaveARealRouteToTheGatheringPost(
            int mapId, int npcId, int x, int y) {
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        Sim sim = sim(mapId, new Point(x, y));
        if (mapId == 670010400) {
            Point post = AmoriaPqData.STAGE_3_WAIT_POST;
            PqActions.waitAtPuzzlePost(sim.st().bot, post);
            assertArrivesNear(sim, post, () -> PqActions.waitAtPuzzlePost(sim.st().bot, post));
        } else {
            PqActions.waitNearPuzzleNpc(sim.st().bot, npcId);
            assertArrivesNearNpc(sim, npcId);
        }
    }

    @Test
    void balrogWalksToTheClawAndWaitsForTheLeaderBeforeEnteringTheRewardRoom() {
        assumeTrue(wzAvailable(105100300) && wzAvailable(105100301), "Map.wz needed");
        MapleMap room = realRoom(105100300);
        MapleMap reward = realRoom(105100301);
        Sim sim = scriptSim(room, reward, new ArrayList<>());
        Character bot = sim.st().bot;
        Character leader = partyLeaderIn(bot, room);
        var stats = new MonsterStats();
        stats.setBoss(true);
        stats.setHp(3_060_000);
        Monster claw = new Monster(8830002, stats);
        claw.setPosition(room.getGroundBelow(new Point(412, 258)));
        room.addMapObject(claw);
        try (var generation = mockStatic(BotGeneration.class); var buffs = mockStatic(BotBuffDriver.class);
             var attacks = mockStatic(BotAttackDriver.class)) {
            var member = new BalrogPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 80 && sim.p().distance(claw.getPosition()) > 80; beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertTrue(sim.p().distance(claw.getPosition()) <= 80, () -> GCMovement.movementStateReport(bot));
            room.removeMapObject(claw);
            when(bot.getEventInstance().isEventCleared()).thenReturn(true);
            member.updateState();
            assertArrivesNear(sim, room.getNPCById(1061018).getPosition(), member::updateState);
            assertEquals(room, bot.getMap());

            when(leader.getMap()).thenReturn(reward);
            member.updateState();
            assertEquals(reward, bot.getMap());
            tickN(sim, 10);
            member.updateState();
            assertArrivesNear(sim, reward.getPortal("out99").getPosition(), member::updateState, 16);
            assertEquals(reward, bot.getMap());
        }
    }

    @ParameterizedTest
    @CsvSource({"240060000,1", "240060100,2"})
    void horntailWaitsForTheCaptainThenUsesTheHeadPortal(int id, int count) {
        assumeTrue(wzAvailable(id) && hostPortalScript("hontale_BR"), "GMS083 WZ and portal scripts needed");
        MapleMap room = realRoom(id);
        MapleMap next = realRoom(id + 100);
        MapleMap lobby = realRoom(240050400);
        Sim sim = scriptSim(room, next, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        Character leader = partyLeaderIn(bot, room);
        when(bot.getEventInstance().getIntProperty("defeatedHead")).thenReturn(count);
        try (var generation = mockStatic(BotGeneration.class)) {
            bot.currentMap = lobby;
            var member = new BossRaidBot(bot);
            bot.currentMap = room;
            member.setRunning(true);
            Point door = GCMovement.portalApproachPoint(room, room.getPortal("next00"));
            member.updateState();
            assertArrivesNear(sim, door, member::updateState);
            assertEquals(room, bot.getMap());
            when(leader.getMap()).thenReturn(next);
            for (int beat = 0; beat < 30 && bot.getMap() == room; beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertEquals(next, bot.getMap(), () -> GCMovement.movementStateReport(bot));
        }
    }

    @Test
    void crimsonwoodUnlocksTheHiddenPathThenWaitsForTheLeaderToEnter() {
        assumeTrue(wzAvailable(610030100) && hostPortalScript("glpqPortalDummy"), "GMS083 WZ and portal scripts needed");
        MapleMap room = realRoom(610030100);
        MapleMap next = realRoom(610030200);
        var visits = new ArrayList<PortalVisit>();
        Sim sim = scriptSim(room, next, visits);
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        Character leader = partyLeaderIn(bot, room);
        Reactor trigger = new Reactor(ReactorFactory.getReactor(6109010), 6109010);
        trigger.setName("mob0");
        trigger.setMap(room);
        room.addMapObject(trigger);
        var instance = bot.getEventInstance();
        when(instance.getIntProperty("glpq1")).thenAnswer(call -> (int) trigger.getState());
        try (var generation = mockStatic(BotGeneration.class)) {
            var member = new CrimsonwoodPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 150 && visits.isEmpty(); beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertEquals(1, trigger.getState(), () -> GCMovement.movementStateReport(bot));
            verify(instance).setIntProperty("glpq1", 1);
            member.updateState();
            assertArrivesNear(sim, GCMovement.portalApproachPoint(room, room.getPortal("next00")), member::updateState);
            assertEquals(List.of(new PortalVisit("next01", "sp")), visits);
            when(leader.getMap()).thenReturn(next);
            for (int beat = 0; beat < 30 && bot.getMap() == room; beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertEquals(next, bot.getMap());
        }
    }

    @ParameterizedTest
    @CsvSource({"610030200,HERO,6109000", "610030200,RANGER,6109001", "610030200,PRIEST,6109002",
            "610030200,NIGHTLORD,6109003", "610030200,MARAUDER,6109004", "610030300,CRUSADER,6109000",
            "610030300,SNIPER,6109001", "610030300,IL_MAGE,6109002", "610030300,SHADOWER,6109003",
            "610030300,OUTLAW,6109004", "610030400,PALADIN,6109016", "610030400,DARKKNIGHT,6109016",
            "610030400,MARKSMAN,6109017", "610030400,BISHOP,6109018", "610030400,HERMIT,6109019",
            "610030400,CORSAIR,6109020"})
    void crimsonwoodWalksToAnEnabledSigilAndCastsAnAllowedSkill(int id, Job job, int sigil) {
        assumeTrue(wzAvailable(id), "GMS083 WZ needed");
        MapleMap room = realRoom(id);
        List<PortalVisit> visits = new ArrayList<>();
        Sim sim = scriptSim(room, realRoom(id + 100), visits);
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.job = job;
        bot.level = 130;
        partyLeaderIn(bot, room);
        if (id >= 610030300 && !job.isA(Job.THIEF)) {
            // Reaching the tower already requires the thief who lit the previous room's fifth sigil.
            var thief = bot.getParty().getLeader();
            when(thief.isOnline()).thenReturn(true);
            when(thief.getJob()).thenReturn(Job.HERMIT);
            when(thief.getLevel()).thenReturn(100);
        }
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        var seal = spy(new Reactor(ReactorFactory.getReactor(sigil), sigil));
        for (var entry : mapData(id).getChildByPath("reactor")) {
            if (DataTool.getIntConvert("id", entry, 0) != sigil) continue;
            seal.setPosition(new Point(DataTool.getInt("x", entry), DataTool.getInt("y", entry)));
            break;
        }
        if (id == 610030400) {
            Reactor inactive = new Reactor(seal.getStats(), sigil);
            inactive.setPosition(bot.getPosition());
            room.addMapObject(inactive);
            seal.setState((byte) 1);
        }
        room.addMapObject(seal);
        var allowed = seal.getStats().getActiveSkills(seal.getState(), (byte) 0);
        var cast = new AtomicReference<Integer>();
        doAnswer(call -> {
            cast.set(call.getArgument(3));
            seal.setState((byte) (seal.getState() + 1));
            return null;
        }).when(seal).hitReactor(eq(false), anyInt(), eq((short) 0), anyInt(), eq(bot.getClient()));
        try (var generation = mockStatic(BotGeneration.class); var swings = mockStatic(BotAttack.class)) {
            swings.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(WeaponType.POLE_ARM_SWING);
            swings.when(() -> BotAttack.skillSwing(eq(bot), anyInt())).thenReturn(true);
            swings.when(() -> BotAttack.magicSwing(eq(bot), anyInt())).thenReturn(true);
            swings.when(() -> BotAttack.rangedSwing(eq(bot), anyInt())).thenReturn(true);
            var member = new CrimsonwoodPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 400 && cast.get() == null; beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertNotNull(cast.get(), () -> "seal=" + seal.getPosition() + " " + GCMovement.movementStateReport(bot));
            assertTrue(Math.abs(sim.p().x - seal.getPosition().x) <= 90);
            if (id == 610030300 && hostPortalScript("glpqPortal2")) {
                when(bot.getEventInstance().getIntProperty("glpq3_p")).thenAnswer(call -> visits.size());
                for (int beat = 0; beat < 400 && visits.isEmpty(); beat++) {
                    member.updateState();
                    tickN(sim, 8);
                }
                assertEquals(List.of(new PortalVisit("next00", "sp")), visits, () -> GCMovement.movementStateReport(bot));
                assertEquals(room, bot.getMap());
            }
        }
        assertTrue(allowed.contains(cast.get()));
        assertTrue(job.isA(Job.getById(cast.get() / 10000)));
        if (job == Job.DARKKNIGHT) assertEquals(1311004, cast.get());
    }

    @ParameterizedTest
    @CsvSource({"HERO,610030510,6109005,in01,true", "RANGER,610030540,6109006,in02,false",
            "PRIEST,610030521,6109007,in03,true", "FP_MAGE,610030521,6109007,in03,false",
            "NIGHTLORD,610030530,6109008,in04,true", "HERMIT,610030530,6109008,in04,false",
            "MARAUDER,610030550,6109009,in05,false"})
    void crimsonwoodTakesItsTrialDoorAndPlacesTheWeaponInsideTheSocket(Job job, int trial, int pedestal,
                                                                       String door, boolean observed) {
        assumeTrue(wzAvailable(trial) && hostPortalScript("glpqPortal00"), "GMS083 WZ and portal scripts needed");
        MapleMap geometry = realRoom(610030500);
        geometry.generateMapDropRangeCache();
        MapleMap armory = spy(geometry);
        MapleMap next = realRoom(trial);
        var visits = new ArrayList<PortalVisit>();
        Sim sim = scriptSim(armory, next, visits);
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.job = job;
        bot.level = 130;
        var captainRoom = realRoom(trial == 610030530 ? 610030510 : 610030530);
        captainRoom.setEventInstance(bot.getEventInstance());
        Character leader = partyLeaderIn(bot, captainRoom);
        when(leader.getMapId()).thenReturn(captainRoom.getId());
        when(leader.getJob()).thenReturn(trial == 610030530 ? Job.HERO : Job.NIGHTLORD);
        when(leader.isAlive()).thenReturn(true);
        var captain = bot.getParty().getLeader();
        when(captain.isOnline()).thenReturn(true);
        when(captain.getJob()).thenReturn(trial == 610030530 ? Job.HERO : Job.NIGHTLORD);
        when(captain.getLevel()).thenReturn(130);
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        Reactor statue = new Reactor(ReactorFactory.getReactor(pedestal), pedestal);
        for (var entry : mapData(armory.getId()).getChildByPath("reactor")) {
            if (DataTool.getIntConvert("id", entry, 0) == pedestal) {
                statue.setPosition(new Point(DataTool.getInt("x", entry), DataTool.getInt("y", entry)));
            }
        }
        armory.addMapObject(statue);
        int weapon = statue.getReactItem(statue.getEventState()).getLeft();
        doAnswer(call -> {
            Item item = call.getArgument(2);
            Point origin = call.getArgument(3);
            assertEquals(weapon, item.getItemId());
            assertTrue(statue.getArea().contains(bot.getPosition()));
            assertTrue(statue.getArea().contains(armory.calcDropPos(new Point(origin), origin)));
            statue.setState((byte) 1);
            return null;
        }).when(armory).spawnItemDrop(eq(bot), eq(bot), any(Item.class), any(Point.class), eq(true), eq(false));
        try (var generation = mockStatic(BotGeneration.class); var inventory = mockStatic(InventoryManipulator.class)) {
            var member = new CrimsonwoodPQBot(bot);
            member.setRunning(true);
            for (int beat = 0; beat < 250 && bot.getMap() == armory; beat++) {
                member.updateState();
                tickN(sim, 8, observed || bot.getMap() == armory);
            }
            assertEquals(next, bot.getMap(), () -> GCMovement.movementStateReport(bot));
            assertEquals(List.of(new PortalVisit(door, "sp")), visits);
            finishCrimsonwoodTrial(sim, member, weapon, 9201107 + pedestal - 6109005, observed);
            assertEquals(armory, bot.getMap(), () -> "trial " + trial + ": " + GCMovement.movementStateReport(bot));
            assertEquals(1, bot.getItemQuantity(weapon, false));
            for (int beat = 0; beat < 300 && statue.getState() == 0; beat++) {
                member.updateState();
                tickN(sim, 8);
            }
            assertEquals(1, statue.getState(), () -> "socket=" + statue.getArea() + " " + GCMovement.movementStateReport(bot));
        }
    }

    private static void finishCrimsonwoodTrial(Sim sim, CrimsonwoodPQBot member, int weapon, int npcId, boolean observed) {
        var bot = (ScriptCharacter) sim.st().bot;
        MapleMap trial = bot.getMap();
        var switches = new ArrayList<Reactor>();
        var reactors = mapData(trial.getId()).getChildByPath("reactor");
        if (reactors != null) {
            for (var entry : reactors) {
                int id = DataTool.getIntConvert("id", entry, 0);
                if (id != 6108004 && id != 6102001) continue;
                var reactor = new Reactor(ReactorFactory.getReactor(id), id);
                reactor.setPosition(new Point(DataTool.getInt("x", entry), DataTool.getInt("y", entry)));
                trial.addMapObject(reactor);
                switches.add(reactor);
            }
        }
        try (var npcs = mockStatic(NPCScriptManager.class); var swings = mockStatic(BotAttack.class);
             var hits = mockStatic(CustomReactor.class); var loot = mockStatic(DropCommands.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            NPCScriptManager manager = mock(NPCScriptManager.class);
            npcs.when(NPCScriptManager::getInstance).thenReturn(manager);
            when(manager.start(eq(bot.getClient()), eq(npcId), anyInt(), (Character) isNull())).thenAnswer(call -> {
                assertTrue(switches.stream().noneMatch(Reactor::isActive));
                bot.carriedQuestItems = Set.of(weapon);
                return true;
            });
            swings.when(() -> BotAttack.basicSwing(bot)).thenReturn(true);
            hits.when(() -> CustomReactor.hitReactorWithScript(eq(trial), anyInt(), eq(bot))).thenAnswer(call -> {
                Reactor box = trial.getReactorByOid(call.getArgument(1));
                box.setState(box.getStats().getNextState(box.getState(), (byte) 0));
                if (box.getId() == 6102001 && !box.isActive()) {
                    var drop = new MapItem(new Item(weapon, (short) 0, (short) 1), box.getPosition(), box,
                            bot, bot.getClient(), (byte) 2, false);
                    drop.setDropTime(0);
                    trial.addMapObject(drop);
                }
                return null;
            });
            loot.when(() -> DropCommands.botLootSingleDrop(eq(bot), any(MapItem.class))).thenAnswer(call -> {
                MapItem drop = call.getArgument(1);
                assertEquals(weapon, drop.getItemId());
                trial.removeMapObject(drop);
                drop.setPickedUp(true);
                bot.carriedQuestItems = Set.of(weapon);
                return null;
            });
            for (int beat = 0; beat < 600 && bot.getMap() == trial; beat++) {
                if (beat % 4 == 0) member.updateState();
                member.grindTick();
                tickN(sim, (int) (GrindTickRegistry.TICK_MS / BotPhysicsEngine.cfg.TICK_MS), observed);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"SHADOWER,130,false", "HERMIT,99,false", "HERMIT,100,true"})
    void crimsonwoodUpperEyeGapRequiresAFullFlashJump(Job job, int level, boolean canCross) {
        assumeTrue(wzAvailable(610030530), "GMS083 WZ needed");
        MapleMap room = realRoom(610030530);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.job = job;
        bot.level = level;
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        assertTrue(GCMovement.ensureGraph(bot));
        assertEquals(canCross, GCMovement.canPathBetween(bot, new Point(855, -924), new Point(360, -924)));
    }

    @ParameterizedTest
    @CsvSource({"610030400,HERMIT", "610030510,HERO", "610030521,PRIEST", "610030540,RANGER", "610030550,MARAUDER"})
    void crimsonwoodCanReturnFromShuffledReactorsAndTrialMonsters(int id, Job job) {
        assumeTrue(wzAvailable(id), "GMS083 WZ needed");
        MapleMap room = realRoom(id);
        Sim sim = scriptSim(room, room, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.job = job;
        bot.level = 100;
        partyLeaderIn(bot, room);
        var thief = bot.getParty().getLeader();
        when(thief.isOnline()).thenReturn(true);
        when(thief.getJob()).thenReturn(Job.HERMIT);
        when(thief.getLevel()).thenReturn(100);
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        assertTrue(GCMovement.ensureGraph(bot));
        tickN(sim, 30);
        boolean wind = id == 610030400;
        boolean shuffled = wind || id == 610030550;
        Point exit = GCMovement.portalApproachPoint(room, room.getPortal(wind ? "next00" : "out00"));
        for (var entry : mapData(id).getChildByPath(shuffled ? "reactor" : "life")) {
            if (wind && !DataTool.getString("name", entry, "").startsWith("4")) continue;
            if (!shuffled && !"m".equals(DataTool.getString("type", entry, ""))) continue;
            Point floor = GCMovement.groundPointBelow(room, DataTool.getInt("x", entry), DataTool.getInt("y", entry));
            assertNotNull(floor);
            assertTrue(GCMovement.canPathTo(bot, floor.x, floor.y), () -> job + " to " + floor);
            assertTrue(GCMovement.canPathBetween(bot, floor, exit), () -> job + " from " + floor);
        }
    }

    @Test
    void crimsonwoodBonusFollowsTheLeaderAndBreaksAChestWithinTheRoomTimer() {
        assumeTrue(wzAvailable(610030800) && hostPortalScript("glpqPortal7"), "GMS083 WZ and portal scripts needed");
        MapleMap passage = realRoom(610030700);
        MapleMap bonus = realRoom(610030800);
        Sim sim = scriptSim(passage, bonus, new ArrayList<>());
        ScriptCharacter bot = (ScriptCharacter) sim.st().bot;
        bot.level = 120;
        bot.job = Job.NIGHTLORD;
        sim.st().movementProfile = BotMovementProfile.fromCharacter(bot);
        partyLeaderIn(bot, bonus);
        when(bot.getEventInstance().isEventCleared()).thenReturn(true);
        var boxes = new ArrayList<Reactor>();
        for (var entry : mapData(bonus.getId()).getChildByPath("reactor")) {
            int id = DataTool.getIntConvert("id", entry, 0);
            var box = new Reactor(ReactorFactory.getReactor(id), id);
            box.setPosition(new Point(DataTool.getInt("x", entry), DataTool.getInt("y", entry)));
            bonus.addMapObject(box);
            boxes.add(box);
        }
        try (var generation = mockStatic(BotGeneration.class); var swings = mockStatic(BotAttack.class);
             var hits = mockStatic(CustomReactor.class); var loot = mockStatic(DropCommands.class)) {
            var member = new CrimsonwoodPQBot(bot);
            member.setRunning(true);
            swings.when(() -> BotAttack.basicSwing(bot)).thenReturn(true);
            hits.when(() -> CustomReactor.hitReactorWithScript(eq(bonus), anyInt(), eq(bot))).thenAnswer(call -> {
                Reactor box = bonus.getReactorByOid(call.getArgument(1));
                box.setState(box.getStats().getNextState(box.getState(), (byte) 0));
                return null;
            });
            for (int beat = 0; beat < 60_000 / GrindTickRegistry.TICK_MS && boxes.stream().allMatch(Reactor::isActive); beat++) {
                if (beat % 4 == 0) member.updateState();
                member.grindTick();
                tickN(sim, (int) (GrindTickRegistry.TICK_MS / BotPhysicsEngine.cfg.TICK_MS));
            }
            assertEquals(bonus, bot.getMap(), () -> GCMovement.movementStateReport(bot));
            assertTrue(boxes.stream().anyMatch(box -> !box.isActive()), () -> GCMovement.movementStateReport(bot));
            loot.verifyNoInteractions();
        }
    }

    @Test
    void kerningCanClimbFromKingSlimeBackToTheRewardNpc() {
        int mapId = KerningPqData.STAGE_5;
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        Sim sim = sim(mapId, new Point(162, -451));
        Character bot = sim.st().bot;
        Runnable park = () -> PqActions.waitNearStageNpc(bot, KerningPqData.NPC_CLOTO);
        park.run();
        assertArrivesNear(sim, sim.map().getNPCById(KerningPqData.NPC_CLOTO).getPosition(), park, 14);
    }

    private static void assertArrivesNearNpc(Sim sim, int npcId) {
        Point npc = sim.map().getNPCById(npcId).getPosition();
        assertArrivesNear(sim, npc, () -> PqActions.waitNearPuzzleNpc(sim.st().bot, npcId));
    }

    private static void assertArrivesNear(Sim sim, Point post, Runnable park) {
        assertArrivesNear(sim, post, park, 10);
    }

    private static void assertArrivesNear(Sim sim, Point post, Runnable park, int travelBeats) {
        Character bot = sim.st().bot;
        Point target = GCMovement.moveTargetOf(bot);
        assertNotNull(target);
        assertTrue(Math.abs(target.x - post.x) <= 80 && Math.abs(target.y - post.y) <= 30,
                () -> "target " + target + " is not by " + post);
        for (int beat = 0; beat < travelBeats; beat++) {
            tickN(sim, 2_500 / BotPhysicsEngine.cfg.TICK_MS);
            if (sim.p().distance(target) <= 16 && GCMovement.isSettled(bot)) return;
            park.run();
        }
        fail(() -> "target " + target + "; " + GCMovement.movementStateReport(bot));
    }

    @Test
    void kerningStageOneShelfDoesNotTurnAwayFromTheSelectedLaunch() {
        assumeTrue(wzAvailable(KerningPqData.STAGE_1), "Map.wz needed");
        MapleMap map = realRoom(KerningPqData.STAGE_1);
        Sim sim = sim(map, new Point(-293, 102)); // FH49, just before the rounded line rises 1px
        BotMovementState st = sim.st();
        var graph = BotNavigationGraphProvider.getGraph(map);
        int shelf = graph.regionIdByFootholdId.get(49);
        int floor = graph.regionIdByFootholdId.get(38);
        var jumpRight = graph.getOutgoing(shelf).stream()
                .filter(e -> e.type == BotNavigationGraph.EdgeType.JUMP && e.toRegionId == floor
                        && e.launchStepX > 0 && e.containsLaunchX(-280))
                .findFirst().orElseThrow();
        Point goal = GCMovement.portalApproachPoint(map, map.getPortal("next00"));
        GCMovement.move(st.bot, goal.x, goal.y);
        st.navGraph = graph;
        st.navEdge = jumpRight;
        st.navTargetRegionId = floor;
        st.navPathTargetPos = goal;
        st.navJumpLaunchEdge = jumpRight;
        st.navJumpLaunchX = -280; // Pin the launch after the normal in-window variation.
        st.navJumpLaunchDelaySteps = 0;

        for (int i = 0; i < 20 && !st.inAir; i++) {
            tickN(sim, 1);
            assertTrue(st.moveDir >= 0, () -> "turned away from the launch at " + sim.p());
        }
        assertTrue(st.inAir && "exec".equals(st.lastNavDecision), "must execute the chosen jump, not a rescue");
        tickN(sim, 250);
        assertTrue(GCMovement.withinArrivalBox(sim.p(), goal), () -> "did not reach the door: " + sim.p());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void kerningFirstDoorRunsItsScriptFromTheActualLandingSurface(boolean observed) {
        int mapId = 103000800;
        assumeTrue(wzAvailable(mapId), "Map.wz needed");
        Point start = new Point(592, 106);
        MapleMap map = realRoom(mapId);
        BotNavigationGraphProvider.getGraph(map, BotMovementProfile.base());
        var pos = new AtomicReference<>(start);
        Character bot = spy(new CharacterDouble(BOT_ID, map,
                () -> new Point(pos.get()), p -> pos.set(new Point(p))));
        Client client = mock(Client.class);
        doReturn(client).when(bot).getClient();
        Sim sim = registerSim(bot, map, start, pos);
        org.gms.server.maps.Portal door = spy(sim.map().getPortal("next00"));
        doNothing().when(door).enterPortal(client);
        sim.map().addPortal(door);
        Point art = door.getPosition();
        assertEquals(new Point(716, 106), art);
        assertEquals(new Point(716, 115), GCMovement.portalApproachPoint(sim.map(), door));

        assertFalse(PqActions.walkToNpc(bot, KerningPqData.NPC_CLOTO), "standing on Cloto is not the stand-off");
        tickN(sim, 40, observed);
        assertTrue(Math.abs(sim.p().x - start.x) >= 24);
        assertTrue(PqActions.walkToNpc(bot, KerningPqData.NPC_CLOTO));

        PqActions.walkThroughPortal(bot, door);
        verify(door, never()).enterPortal(client);
        tickN(sim, 80, observed);
        assertTrue(GCMovement.withinArrivalBox(sim.p(), GCMovement.portalApproachPoint(sim.map(), door)),
                () -> "bot ended at " + sim.p() + ", move target=" + sim.st().moveTarget
                        + ", coarse=" + sim.st().coarseActive);
        assertTrue(PqActions.movementShielded(BOT_ID), "door owns steering until the script runs");
        PqActions.walkThroughPortal(bot, door);
        verify(door).enterPortal(client);
        assertFalse(PqActions.movementShielded(BOT_ID), "a refused portal returns steering to the stage");
    }
}
