package soloMapling.ArtificialPlayer.BotPetSystem;

import org.gms.client.Character;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.Pet;
import org.gms.manager.ServerManager;
import org.gms.property.ServiceProperty;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPqData;
import soloMapling.ArtificialPlayer.BotTypes.Magatia.MagatiaPqData;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePqData;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import java.awt.Point;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class BotPetLootTest {
    @BeforeAll
    static void stubHost() throws Exception {
        ApplicationContext context = mock(ApplicationContext.class);
        ConfigService config = mock(ConfigService.class);
        when(config.loadGameConfigs()).thenReturn(List.of());
        when(context.getBean(ConfigService.class)).thenReturn(config);
        ServiceProperty properties = mock(ServiceProperty.class);
        when(properties.getLanguage()).thenReturn("zh-CN");
        when(context.getBean(ServiceProperty.class)).thenReturn(properties);
        MessageSource messages = mock(MessageSource.class);
        when(messages.getMessage(anyString(), any(Object[].class), any(Locale.class)))
                .thenAnswer(call -> call.getArgument(0));
        when(context.getBean(anyString(), eq(MessageSource.class))).thenReturn(messages);
        var setter = ServerManager.class.getDeclaredMethod("setApplicationContext", ApplicationContext.class);
        setter.setAccessible(true);
        setter.invoke(new ServerManager(), context);
    }

    @ParameterizedTest
    @CsvSource({"910010000,4001101", "922010900,4001023", "922010900,4001022", "922010700,4001156",
            "920010300,4001074"})
    void playerTurnInsAndAltarPassesAreNotPickedUpByBotsOrByTheirPets(int mapId, int itemId) {
        Character bot = mock(Character.class);
        MapleMap map = mock(MapleMap.class);
        Monster source = mock(Monster.class);
        Pet pet = mock(Pet.class);
        int petId = 987_642;
        Point pos = new Point();
        when(bot.getMap()).thenReturn(map);
        when(map.getId()).thenReturn(mapId);
        when(bot.getMapId()).thenReturn(mapId);
        when(bot.getId()).thenReturn(987_643);
        when(bot.isEquippedItemPouch((byte) 0)).thenReturn(true);
        when(pet.getUniqueId()).thenReturn(petId);
        when(pet.getPos()).thenReturn(pos);

        MapItem questDrop = new MapItem(new Item(itemId, (short) 0, (short) 1),
                pos, source, bot, null, (byte) 1, false);
        MapItem ordinaryDrop = new MapItem(new Item(2000000, (short) 0, (short) 1),
                pos, mock(Monster.class), bot, null, (byte) 1, false);
        when(map.getMapObjectsInRange(eq(pos), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenReturn(List.of(questDrop, ordinaryDrop));

        try {
            assertFalse(DropCommands.botCanLoot(bot, questDrop));
            DropCommands.botLootSingleDrop(bot, questDrop);
            BotPetFollower.collectLoot(bot, map, new Pet[]{pet}, BotPetConfig.defaults());
            verify(bot, never()).pickupItem(questDrop);
            verify(bot, never()).pickupItem(questDrop, 0);
            verify(bot).pickupItem(ordinaryDrop, 0);
        } finally {
            BotPetFollower.forgetPet(petId);
        }
    }

    @Test
    void aPetPickupDelaysTheQuestBotsDropForAFullSecond() {
        Character bot = mock(Character.class);
        PartyQuestBot fsm = mock(PartyQuestBot.class);
        MapleMap room = mock(MapleMap.class);
        Pet pet = mock(Pet.class);
        Point position = new Point();
        int petId = 987_645;
        int itemId = 4001132;
        when(bot.getId()).thenReturn(987_646);
        when(bot.getMap()).thenReturn(room);
        when(bot.getMapId()).thenReturn(MagatiaPqData.BEAKER_ROOM_A);
        when(bot.isEquippedItemPouch((byte) 0)).thenReturn(true);
        when(fsm.getChr()).thenReturn(bot);
        when(room.getId()).thenReturn(MagatiaPqData.BEAKER_ROOM_A);
        when(pet.getUniqueId()).thenReturn(petId);
        when(pet.getPos()).thenReturn(position);
        MapItem potion = new MapItem(new Item(itemId, (short) 0, (short) 1),
                position, mock(Monster.class), bot, null, (byte) 2, false);
        when(room.getMapObjectsInRange(eq(position), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenReturn(List.of(potion));
        var stock = new AtomicInteger();
        when(bot.getItemQuantity(itemId, false)).thenAnswer(call -> stock.get());
        doAnswer(call -> {
            stock.incrementAndGet();
            potion.setPickedUp(true);
            return null;
        }).when(bot).pickupItem(potion, 0);

        var clock = new AtomicLong();
        try (var movement = mockStatic(GCMovement.class); var storage = mockStatic(CharacterStorage.class);
             var drops = mockStatic(DropCommands.class)) {
            movement.when(GCMovement::monotonicNowNanos).thenAnswer(call -> clock.get());
            storage.when(() -> CharacterStorage.getBotById(bot.getId())).thenReturn(fsm);
            drops.when(() -> DropCommands.botCanLoot(bot, potion)).thenCallRealMethod();
            drops.when(() -> DropCommands.botDropInventoryStack(bot, room, itemId, 1, position, false))
                    .thenAnswer(call -> stock.getAndDecrement() == 1);
            BotPetFollower.collectLoot(bot, room, new Pet[]{pet}, BotPetConfig.defaults());
            verify(bot).pickupItem(potion, 0);

            clock.set(TimeUnit.SECONDS.toNanos(1) - 1);
            assertFalse(PqActions.dropStack(bot, itemId, 1, position));
            assertEquals(1, stock.get());
            clock.incrementAndGet();
            assertTrue(PqActions.dropStack(bot, itemId, 1, position));
            assertEquals(0, stock.get());
        } finally {
            BotPetFollower.forgetPet(petId);
        }
    }

    @Test
    void pirateDoorKeyRemainsOnTheFloorAfterACharacterOffersIt() {
        Character bot = mock(Character.class);
        when(bot.getMapId()).thenReturn(PiratePqData.STAGE_4);
        Item key = new Item(PiratePqData.DOOR_KEY, (short) 0, (short) 1);
        Point at = new Point();
        assertFalse(DropCommands.botCanLoot(bot, new MapItem(key, at, bot, bot, null, (byte) 2, false)));
        assertTrue(DropCommands.botCanLoot(bot, new MapItem(key, at, mock(Monster.class), bot, null, (byte) 2, false)));
    }

    @ParameterizedTest
    @ValueSource(ints = {KerningPqData.STAGE_1, KerningPqData.STAGE_5})
    void aPetLeavesKerningTicketsForTheMemberButStillCollectsOtherDrops(int mapId) {
        Character bot = mock(Character.class);
        MapleMap map = mock(MapleMap.class);
        Pet pet = mock(Pet.class);
        Monster monster = mock(Monster.class);
        MapItem ticket = mock(MapItem.class);
        MapItem ordinaryDrop = mock(MapItem.class);
        Point pos = new Point();
        int petId = 987_641;

        when(map.getId()).thenReturn(mapId);
        when(bot.isEquippedItemPouch((byte) 0)).thenReturn(true);
        when(pet.getUniqueId()).thenReturn(petId);
        when(pet.getPos()).thenReturn(pos);
        when(ticket.getItemId()).thenReturn(mapId == KerningPqData.STAGE_1 ? KerningPqData.COUPON : KerningPqData.PASS);
        when(ticket.getDropper()).thenReturn(monster);
        when(ordinaryDrop.getItemId()).thenReturn(2000000);
        when(ordinaryDrop.getDropper()).thenReturn(monster);
        when(map.getMapObjectsInRange(eq(pos), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenReturn(List.of(ticket, ordinaryDrop));

        try (var drops = mockStatic(DropCommands.class)) {
            drops.when(() -> DropCommands.botCanLoot(eq(bot), any(MapItem.class))).thenReturn(true);
            BotPetFollower.collectLoot(bot, map, new Pet[]{pet}, BotPetConfig.defaults());
            verify(bot, never()).pickupItem(ticket, 0);
            verify(bot).pickupItem(ordinaryDrop, 0);
        } finally {
            BotPetFollower.forgetPet(petId);
        }
    }
}
