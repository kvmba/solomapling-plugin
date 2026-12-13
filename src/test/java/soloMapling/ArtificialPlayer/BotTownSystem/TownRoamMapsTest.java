package soloMapling.ArtificialPlayer.BotTownSystem;

import org.junit.jupiter.api.Test;
import soloMapling.ArtificialPlayer.BotGrindSystem.MapMobIndex;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

/**
 * Pins the shaft-shaped town-map blacklist that keeps roaming/stationed bots out of maps that pass the
 * town test (WZ {@code town=1}, no mobs, one portal hop from a town) but are actually a single
 * full-height rope/ladder with the only floor at the bottom.
 *
 * <p>The two consumers that pick a cross-map DESTINATION by "mob-free neighbour" - TownWandererBot's map
 * family and SocialBot's cross-map stroll - consult {@link TownRoamMaps}. A bot that enters such a shaft
 * reads as a stuck statue (climbs, falls, repeats), and arrivals pile up under the exit.
 *
 * <p>The load-bearing guarantees: both shafts are banned, and the ordinary town rooms a roam legitimately
 * uses (the town itself, its sub-rooms) stay allowed - so a stray entry here would either drop a shaft
 * back into the roam pool or, worse, wall off a real town map. Grinders never consult this list at all
 * (TrainingMapFinder only targets maps that HAVE mobs), so it can't affect them.
 */
class TownRoamMapsTest {

    private static final int BUND = 701_000_000;
    private static final int PLAZA = 701_000_100;
    private static final int GARDEN = 701_000_200;

    @Test
    void shanghaiPlazaBalancesVisitsAndMovesWithBothLargerStreets() {
        try (var movement = mockStatic(GCMovement.class); var mobs = mockStatic(MapMobIndex.class)) {
            movement.when(() -> GCMovement.walkableNeighbors(BUND)).thenReturn(new int[]{PLAZA, 701_010_000, 701_010_320});
            movement.when(() -> GCMovement.walkableNeighbors(701_010_000)).thenReturn(new int[]{BUND});
            movement.when(() -> GCMovement.walkableNeighbors(701_010_320)).thenReturn(new int[0]);
            movement.when(() -> GCMovement.walkableNeighbors(PLAZA)).thenReturn(new int[]{BUND, GARDEN});
            movement.when(() -> GCMovement.walkableNeighbors(GARDEN)).thenReturn(new int[]{PLAZA});
            mobs.when(() -> MapMobIndex.isTown(BUND)).thenReturn(true);
            mobs.when(() -> MapMobIndex.isTown(PLAZA)).thenReturn(true);
            mobs.when(() -> MapMobIndex.isTown(GARDEN)).thenReturn(true);

            // The plaza has eight residents and two streets. Each direction should carry
            // four trips per round, of which about 35% become moves, even from the 48-bot Bund.
            var streets = new TownRoamMaps(Map.of(BUND, 48, PLAZA, 8, GARDEN, 13));
            assertPlazaFlow(streets, BUND, PLAZA, 48);
            assertPlazaFlow(streets, PLAZA, BUND, 8);
            assertPlazaFlow(streets, GARDEN, PLAZA, 13);
            assertPlazaFlow(streets, PLAZA, GARDEN, 8);
        }
    }

    private static void assertPlazaFlow(TownRoamMaps streets, int home, int dest, int residents) {
        var random = new Random(home);
        int rounds = 64;
        int trials = residents * rounds;
        int trips = 0;
        int moves = 0;
        for (int i = 0; i < trials; i++) {
            var stroll = streets.pickStroll(home, random);
            if (stroll == null || stroll.destination() != dest) continue;
            trips++;
            if (stroll.settleOn() == dest) moves++;
        }
        assertEquals(4.0, (double) trips / rounds, 0.8, home + " -> " + dest);
        assertEquals(0.35, (double) moves / trips, 0.1, home + " -> " + dest);
    }

    @Test
    void airportGetsResidentsButTheMainStreetStaysBusier() {
        int city = 540_000_000;
        int airport = 540_010_000;
        try (var movement = mockStatic(GCMovement.class); var mobs = mockStatic(MapMobIndex.class)) {
            movement.when(() -> GCMovement.walkableNeighbors(city)).thenReturn(new int[]{airport});
            movement.when(() -> GCMovement.walkableNeighbors(airport)).thenReturn(new int[]{city});
            mobs.when(() -> MapMobIndex.isTown(city)).thenReturn(true);
            mobs.when(() -> MapMobIndex.isTown(airport)).thenReturn(true);
            var streets = new TownRoamMaps(Map.of(city, 54));
            var random = new Random(city);
            int home = city;
            int atAirport = 0;
            for (int i = 0; i < 10_000; i++) {
                var stroll = streets.pickStroll(home, random);
                if (stroll != null) home = stroll.settleOn();
                if (home == airport) atAirport++;
            }
            assertEquals(18, 54.0 * atAirport / 10_000, 1.5);
        }
    }

    @Test
    void scriptedReturnKeepsLeafreDockInTheTownButOneWayDoorsStayOut() {
        int hall = 240_000_100;
        int dock = 240_000_110;
        try (var movement = mockStatic(GCMovement.class); var mobs = mockStatic(MapMobIndex.class)) {
            movement.when(() -> GCMovement.walkableNeighbors(hall)).thenReturn(new int[]{123, dock});
            movement.when(() -> GCMovement.walkableNeighbors(123)).thenReturn(new int[0]);
            movement.when(() -> GCMovement.walkableNeighbors(dock)).thenReturn(new int[0]);
            mobs.when(() -> MapMobIndex.isTown(hall)).thenReturn(true);
            mobs.when(() -> MapMobIndex.isTown(dock)).thenReturn(true);
            mobs.when(() -> MapMobIndex.isTown(123)).thenReturn(true);
            var streets = new TownRoamMaps(Map.of(hall, 10));
            assertEquals(new TownRoamMaps.Stroll(dock, dock), streets.pickStroll(hall, () -> 0L));
            assertEquals(new TownRoamMaps.Stroll(hall, hall), streets.pickStroll(dock, () -> 0L));
            assertNull(streets.pickStroll(123, () -> 0L));
        }
    }

    @Test
    void dragonFlightIsNotAStreetEvenWithScriptsInBothDirections() {
        int entrance = 270_000_100;
        int flight = 200_090_510;
        try (var movement = mockStatic(GCMovement.class); var mobs = mockStatic(MapMobIndex.class)) {
            movement.when(() -> GCMovement.walkableNeighbors(entrance)).thenReturn(new int[0]);
            movement.when(() -> GCMovement.walkableNeighbors(flight)).thenReturn(new int[0]);
            mobs.when(() -> MapMobIndex.isTown(entrance)).thenReturn(true);
            mobs.when(() -> MapMobIndex.isTown(flight)).thenReturn(true);
            assertNull(new TownRoamMaps(Map.of(entrance, 4)).pickStroll(entrance, () -> 0L));
        }
    }

    @Test
    void bansTheTwoShaftMaps() {
        assertTrue(TownRoamMaps.isBanned(222000001), "童话村[井口] (the well shaft)");
        assertTrue(TownRoamMaps.isBanned(221000001), "地球防御本部[通道] (the connector shaft)");
    }

    @Test
    void leavesOrdinaryTownMapsAllowed() {
        assertFalse(TownRoamMaps.isBanned(222000000), "童话村 itself - a roam destination");
        assertFalse(TownRoamMaps.isBanned(221000000), "地球防御本部 town");
        assertFalse(TownRoamMaps.isBanned(221000100), "地球防御本部 本部");
        assertFalse(TownRoamMaps.isBanned(100000000), "Henesys");
        assertFalse(TownRoamMaps.isBanned(0), "unset id");
    }
}
