package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GCTravelPortalTest {
    private static final int TUNNEL = 105090100;
    private static final int ENTRANCE = 105090200;
    private static final int UPPER_EXIT = 105090300;
    private static final int LOWER_EXIT = 105090400;
    private static final int TWISTED_PATHS = 610010100;
    private static final int DEAD_MANS_GORGE = 610010004;
    private static final int CROSSROADS = 610010201;
    private static final int FORGOTTEN_PATH = 610010005;
    private static final int PIANO_ROOM = 682000604;
    private static final int HALLWAY = 682000600;
    private static final int NORTH_FOREST = 101020000;
    private static final int TREE_DUNGEON = 101020008;
    private static EventInstanceManager world;

    @BeforeAll
    static void loadMaps() throws Exception {
        TowerMazeExecutionSimTest.stubHostEnvironment();
        world = mock(EventInstanceManager.class);
        for (int id : new int[]{TUNNEL, ENTRANCE, UPPER_EXIT, LOWER_EXIT, TWISTED_PATHS, CROSSROADS, DEAD_MANS_GORGE,
                FORGOTTEN_PATH, PIANO_ROOM, HALLWAY, NORTH_FOREST, TREE_DUNGEON}) {
            MapleMap map = BotNavigationMapLoader.loadMapGeometry(id);
            when(world.getMapInstance(id)).thenReturn(map);
            if (id != UPPER_EXIT && id != LOWER_EXIT && id != HALLWAY && id != TREE_DUNGEON) {
                BotNavigationGraphProvider.getGraph(map);
            }
        }
    }

    @AfterAll
    static void restoreClock() {
        MovementClock.reset();
    }

    @Test
    void tunnelDoorMustLandOnTheFloorOfTheOnwardExit() throws Exception {
        assertEquals(List.of("west00", "west00"), walk(TUNNEL, "west00", UPPER_EXIT, true));
        assertEquals(List.of("west01", "west00"), walk(TUNNEL, "east01", LOWER_EXIT, true));
    }

    @Test
    void lowerFloorCanReachTheUpperExitByWalkingBackThroughTheTunnel() throws Exception {
        assertEquals(List.of("east01", "west00", "west00"), walk(ENTRANCE, "east01", UPPER_EXIT, true));
    }

    @Test
    void unobservedTravelUsesTheReachableDoorInBothDirections() throws Exception {
        assertEquals(List.of("east01"), walk(ENTRANCE, "east01", TUNNEL, false));
        assertEquals(List.of("east01", "west00", "west00"), walk(ENTRANCE, "west01", UPPER_EXIT, false));
        assertEquals(List.of("east00", "west01", "west00"), walk(ENTRANCE, "east00", LOWER_EXIT, false));
    }

    @Test
    void twistedPathsMustEnterTheUpperCrossroads() throws Exception {
        assertEquals(List.of("B2_1", "U6_4"), walk(TWISTED_PATHS, "A1_2", FORGOTTEN_PATH, true));
        assertEquals(List.of("B2_3", "A1_9"), walk(FORGOTTEN_PATH, "U6_5", TWISTED_PATHS, false));
    }

    @Test
    void aPortalHighAboveTheSameFloorIsNotAWalkableExit() throws Exception {
        assertEquals(List.of("pr00"), walk(PIANO_ROOM, "sp", HALLWAY, true));
    }

    @Test
    void hiddenTreeDoorsAlsoNeedAReachableEntrance() throws Exception {
        assertEquals(List.of("out01"), walk(NORTH_FOREST, "in08_1", TREE_DUNGEON, true));
    }

    private static List<String> walk(int origin, String start, int destination, boolean observed) throws Exception {
        var map = new AtomicReference<>(world.getMapInstance(origin));
        var feet = new AtomicReference<>(map.get().getPortal(start).getPosition());
        var arrivals = new ArrayList<String>();
        var bot = new CharacterDouble(4817, map.get(), feet::get, feet::set) {
            @Override public EventInstanceManager getEventInstance() { return world; }
            @Override public MapleMap getMap() { return map.get(); }
            @Override public int getMapId() { return map.get().getId(); }
            @Override public void changeMap(int id) {
                arrivals.add("warp to " + id);
                map.set(world.getMapInstance(id));
            }
            @Override public void changeMap(MapleMap to, Portal portal) {
                arrivals.add(portal.getName());
                map.set(to);
                feet.set(portal.getPosition());
            }
        };
        var type = Class.forName(GCTravel.class.getName() + "$Trip");
        var ctor = type.getDeclaredConstructor(Character.class, int.class, Consumer.class);
        ctor.setAccessible(true);
        var trip = ctor.newInstance(bot, destination, null);
        var poll = GCTravel.class.getDeclaredMethod("tick", type);
        poll.setAccessible(true);
        var tick = GCMovementDriver.class.getDeclaredMethod("tick", BotMovementState.class);
        tick.setAccessible(true);
        try {
            DriverlessMovementState.inject(bot);
            var state = GCMovement.stateOf(bot);
            state.lastProfileRefreshMs = Long.MAX_VALUE / 4;
            long nextTick = 0;
            boolean usedCoarseMovement = false;
            for (int ms = 0; ms < 60_000; ms += BotPhysicsEngine.cfg.TICK_MS) {
                if (ms % 300 == 0) {
                    if (observed) ObserverTracker.markObservedNow(map.get());
                    poll.invoke(null, trip);
                    if (bot.getMapId() == destination) {
                        assertEquals(!observed, usedCoarseMovement);
                        return arrivals;
                    }
                }
                if (ms >= nextTick) {
                    tick.invoke(null, state);
                    usedCoarseMovement |= state.coarseActive;
                    nextTick = ms + (state.coarseActive
                            ? GCMovementDriver.nextCadenceMs(state) : BotPhysicsEngine.cfg.TICK_MS);
                }
                MovementClock.advance(BotPhysicsEngine.cfg.TICK_MS);
            }
            return fail("Stopped on " + bot.getMapId() + " at " + feet.get() + " via " + arrivals);
        } finally {
            DriverlessMovementState.remove(bot.getId());
        }
    }
}
