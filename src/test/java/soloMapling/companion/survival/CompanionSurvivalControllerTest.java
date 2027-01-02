package soloMapling.companion.survival;

import org.gms.client.Character;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.manipulator.InventoryManipulator;
import org.gms.manager.ServerManager;
import org.gms.property.ServiceProperty;
import org.gms.server.ItemInformationProvider;
import org.gms.server.StatEffect;
import org.gms.server.maps.MapleMap;
import org.gms.util.DatabaseConnection;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class CompanionSurvivalControllerTest {

    @Test
    void urgentWakeRetriesAtTheItemDeadlineEvenInsideTheCheckInterval() {
        try (var host = mockStatic(ServerManager.class)) {
            var context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
            var properties = mock(ServiceProperty.class);
            when(properties.getLanguage()).thenReturn("zh-CN");
            when(context.getBean(ServiceProperty.class)).thenReturn(properties);
            var messages = mock(MessageSource.class);
            when(messages.getMessage(anyString(), any(Object[].class), any(java.util.Locale.class)))
                    .thenAnswer(call -> call.getArgument(0));
            when(context.getBean(anyString(), eq(MessageSource.class))).thenReturn(messages);
            host.when(ServerManager::getApplicationContext).thenReturn(context);
            try (var attacks = mockStatic(BotAttackDriver.class);
                 var storage = mockStatic(CharacterStorage.class);
                 var db = mockStatic(DatabaseConnection.class, RETURNS_DEEP_STUBS);
                 var items = mockStatic(ItemInformationProvider.class);
                 var inventory = mockStatic(InventoryManipulator.class)) {
                Character bot = mock(Character.class, RETURNS_DEEP_STUBS);
                when(bot.getId()).thenReturn(879001);
                when(bot.getMap()).thenReturn(mock(MapleMap.class));
                when(bot.isAlive()).thenReturn(true);
                when(bot.getCurrentMaxHp()).thenReturn(1000);
                when(bot.getHp()).thenReturn(300);
                BotSM owner = mock(BotSM.class);
                storage.when(() -> CharacterStorage.getBotById(879001)).thenReturn(owner);
                var provider = mock(ItemInformationProvider.class);
                items.when(ItemInformationProvider::getInstance).thenReturn(provider);
                var effect = mock(StatEffect.class);
                when(provider.getItemEffect(2000000)).thenReturn(effect);
                when(effect.getHp()).thenReturn((short) 50);
                when(effect.applyTo(bot)).thenReturn(true);
                Item potion = mock(Item.class);
                when(potion.getItemId()).thenReturn(2000000);
                when(potion.getQuantity()).thenReturn((short) 60);
                var use = bot.getInventory(InventoryType.USE);
                when(use.list()).thenReturn(List.of(potion));
                when(use.findById(2000000)).thenReturn(potion);
                when(use.getItem(potion.getPosition())).thenReturn(potion);
                for (var type : List.of(InventoryType.EQUIP, InventoryType.USE, InventoryType.ETC)) {
                    when(bot.getInventory(type).getNumFreeSlot()).thenReturn((short) 10);
                }

                var controller = new CompanionSurvivalController();
                assertFalse(controller.tick(bot, 0));
                assertFalse(controller.tick(bot, 400));
                verify(owner).requestTickWithin(600);
                assertFalse(controller.tick(bot, 999));
                verify(owner).requestTickWithin(1);
                verify(effect).applyTo(bot);
                assertFalse(controller.tick(bot, 1000));
                verify(effect, times(2)).applyTo(bot);
                verifyNoMoreInteractions(owner);
            }
        }
    }

    @Test
    void scansRecoveryConsumablesWithoutParsingUnrelatedUseItems() {
        assertTrue(CompanionSurvivalController.isPotionCandidate(2000000));
        assertTrue(CompanionSurvivalController.isPotionCandidate(2020013));

        assertFalse(CompanionSurvivalController.isPotionCandidate(2048000));
        assertFalse(CompanionSurvivalController.isPotionCandidate(2060000));
        assertFalse(CompanionSurvivalController.isPotionCandidate(2070000));
        assertFalse(CompanionSurvivalController.isPotionCandidate(2330000));
    }

    @Test
    void supplyDemandUsesHpStockAndInventoryPressureOnly() {
        assertTrue(CompanionSurvivalController.needsSupplyRun(11, false));
        assertTrue(CompanionSurvivalController.needsSupplyRun(60, true));
        assertFalse(CompanionSurvivalController.needsSupplyRun(60, false));
    }
}
