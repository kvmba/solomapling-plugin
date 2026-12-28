package soloMapling.Environment;

import org.gms.manager.ServerManager;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.Test;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotTownSystem.TownPresenceConfig;
import soloMapling.ArtificialPlayer.BotTownSystem.TownPresenceSampler;
import soloMapling.ArtificialPlayer.BotTypeManager;
import soloMapling.ArtificialPlayer.BotTypes.FameBuyerBot;
import soloMapling.ArtificialPlayer.BotTypes.FameMerchantBot;
import soloMapling.server.SoloMaplingUtilities;

import java.awt.Point;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FameMerchantPopulationTest {
    @Test
    void pairsBuyersWithActualSellersAndOnlyReplacesMissingMerchantsOnReload() {
        int town = 100_000_000;
        MapleMap map = mock(MapleMap.class, RETURNS_DEEP_STUBS);
        when(map.getId()).thenReturn(town);
        when(map.isTown()).thenReturn(true);
        when(map.getPortal(0).getPosition()).thenReturn(new Point());
        var bots = new HashMap<Integer, BotSM>();
        try (var host = mockStatic(ServerManager.class, RETURNS_DEEP_STUBS);
             var maps = mockStatic(SoloMaplingUtilities.class);
             var storage = mockStatic(CharacterStorage.class);
             var generation = mockStatic(BotGeneration.class);
             var types = mockStatic(BotTypeManager.class);
             var config = mockStatic(TownPresenceConfig.class);
             var sampler = mockStatic(TownPresenceSampler.class)) {
            maps.when(() -> SoloMaplingUtilities.getMapleMapById(town)).thenReturn(map);
            storage.when(CharacterStorage::getAllBots).thenReturn(bots);
            generation.when(() -> BotGeneration.createBot(any(), eq(map), anyInt(), eq(15), eq(70)))
                    .thenAnswer(call -> bots.size() + 1);
            types.when(() -> BotTypeManager.setAndStartBots(anyList(), any())).thenAnswer(call -> {
                int id = call.<List<Integer>>getArgument(0).getFirst();
                var bot = switch (call.<BotTypeManager.BotType>getArgument(1)) {
                    case FAME_MERCHANT_BOT -> mock(FameMerchantBot.class);
                    case FAME_BUYER_BOT -> mock(FameBuyerBot.class);
                    default -> throw new AssertionError("Unexpected merchant type");
                };
                when(bot.getHomeMapId()).thenReturn(town);
                bots.put(id, bot);
                return null;
            });
            EnvironmentManager.spawnFameMerchants(List.of());
            int sellers = (int) bots.values().stream().filter(FameMerchantBot.class::isInstance).count();
            assertTrue(sellers >= 2 && sellers <= 8 && sellers % 2 == 0);
            assertEquals(sellers * 2, bots.size());
            EnvironmentManager.spawnFameMerchants(List.of());
            assertEquals(sellers * 2, bots.size());
            assertInstanceOf(FameBuyerBot.class, bots.remove(bots.size()));
            EnvironmentManager.spawnFameMerchants(List.of());
            assertInstanceOf(FameBuyerBot.class, bots.get(sellers * 2));
            assertEquals(sellers * 2, bots.size());
        }
    }
}
