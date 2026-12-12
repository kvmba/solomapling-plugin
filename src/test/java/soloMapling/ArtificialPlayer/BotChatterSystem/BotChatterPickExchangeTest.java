package soloMapling.ArtificialPlayer.BotChatterSystem;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCTransit;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

/** Vehicle and town exchanges stay in their respective scenes even when one pool is missing. */
class BotChatterPickExchangeTest {

    private static final int VEHICLE_MAP = 200090000;  // boat deck (GCTransit.VEHICLE_MAPS)
    private static final int TOWN_MAP = 100000000;     // Henesys (an ordinary town)

    @AfterEach
    void reset() {
        SoloMaplingLanguageConfig.setLanguageTag(SoloMaplingLanguageConfig.DEFAULT);
    }

    @Test
    void vehicleMapDrawsFromTheVehicleSection() {
        assertTrue(GCTransit.isVehicleMap(VEHICLE_MAP), "test fixture: must be a vehicle map");
        List<String> picked = BotChatter.pickExchange(VEHICLE_MAP);
        assertTrue(TownChatterLines.vehicleExchanges().contains(picked),
                "a vehicle map must draw from the vehicle section, got: " + picked);
    }

    @Test
    void townMapDrawsFromTheTownSection() {
        assertFalse(GCTransit.isVehicleMap(TOWN_MAP), "test fixture: must not be a vehicle map");
        List<String> picked = BotChatter.pickExchange(TOWN_MAP);
        assertTrue(TownChatterLines.exchanges().contains(picked),
                "a town map must draw from the town section, got: " + picked);
    }

    @Test
    void emptyVehiclePoolUsesALocalizedFallbackWithoutDrawingFromTown() {
        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        try (var lines = mockStatic(TownChatterLines.class)) {
            lines.when(TownChatterLines::randomVehicleExchange).thenAnswer(call -> null);
            List<String> picked = BotChatter.pickExchange(VEHICLE_MAP);
            assertTrue(picked.size() >= 2, "fallback should be a complete exchange");
            assertTrue(picked.getFirst().matches(".*\\p{IsHan}.*"), "fallback should match the active language");
            lines.verify(TownChatterLines::randomVehicleExchange);
            lines.verifyNoMoreInteractions();
        }
    }
}
