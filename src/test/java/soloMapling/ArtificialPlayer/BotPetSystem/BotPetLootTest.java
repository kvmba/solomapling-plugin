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
import org.gms.server.maps.Reactor;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotLogic;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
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
            "920010300,4001074", "920011000,4001064", "920011000,4001073"})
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

    @ParameterizedTest
    @ValueSource(ints = {920010800, 105100300})
    void bossRewardsStayOnTheFloorWhileThePetCollectsAnOrdinaryKill(int mapId) {
        Character bot = mock(Character.class);
        MapleMap room = mock(MapleMap.class);
        Pet pet = mock(Pet.class);
        Monster boss = mock(Monster.class);
        Point at = new Point();
        int petId = 987_647;
        when(bot.getMap()).thenReturn(room);
        when(bot.getMapId()).thenReturn(mapId);
        when(room.getId()).thenReturn(mapId);
        when(bot.isEquippedItemPouch((byte) 0)).thenReturn(true);
        when(bot.isEquippedMesoMagnet((byte) 0)).thenReturn(true);
        when(pet.getUniqueId()).thenReturn(petId);
        when(pet.getPos()).thenReturn(at);
        when(boss.getMap()).thenReturn(room);
        when(boss.isBoss()).thenReturn(true);
        MapItem reward = new MapItem(new Item(2000000, (short) 0, (short) 1), at, boss, bot, null, (byte) 1, false);
        // getItemId() on mesos returns the amount, even when it equals Papa Pixie's seed id.
        MapItem mesos = new MapItem(4001054, at, boss, bot, null, (byte) 2, false);
        MapItem ordinary = new MapItem(new Item(2000000, (short) 0, (short) 1), at,
                mock(Monster.class), bot, null, (byte) 1, false);
        when(room.getMapObjectsInRange(eq(at), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenReturn(List.of(reward, mesos, ordinary));
        try {
            BotPetFollower.collectLoot(bot, room, new Pet[]{pet}, BotPetConfig.defaults());
            assertReserved(bot, reward);
            assertReserved(bot, mesos);
            verify(bot).pickupItem(ordinary, 0);
        } finally {
            BotPetFollower.forgetPet(petId);
        }
    }

    @Test
    void aPetSweepFromBeforeAWarpCannotTakeRewardsIntoTown() {
        Character bot = mock(Character.class);
        MapleMap room = mock(MapleMap.class);
        when(room.getId()).thenReturn(922010900);
        Monster boss = mock(Monster.class);
        when(boss.getMap()).thenReturn(room);
        when(boss.isBoss()).thenReturn(true);
        Pet pet = mock(Pet.class);
        int petId = 987_648;
        Point at = new Point();
        when(pet.getUniqueId()).thenReturn(petId);
        when(pet.getPos()).thenReturn(at);
        when(bot.isEquippedMesoMagnet((byte) 0)).thenReturn(true);
        MapItem mesos = new MapItem(100, at, boss, bot, null, (byte) 2, false);
        when(room.getMapObjectsInRange(eq(at), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenReturn(List.of(mesos));
        when(bot.getMap()).thenReturn(mock(MapleMap.class));
        when(bot.getMapId()).thenReturn(100000000);
        try {
            BotPetFollower.collectLoot(bot, room, new Pet[]{pet}, BotPetConfig.defaults());
            verify(bot, never()).pickupItem(mesos, 0);
        } finally {
            BotPetFollower.forgetPet(petId);
        }
    }

    @ParameterizedTest
    @CsvSource({"105100301,1052001", "922011000,2202004", "920011100,2002014", "920010912,2002018", "920010931,2002017",
            "670010800,6702012", "670010750,6701000", "925100201,2512001", "925100301,2512001",
            "610030800,6102002", "674030300,6742014", "990001000,9202012", "990001101,9202012"})
    void bonusBoxesReserveBothItemsAndMesos(int mapId, int boxId) {
        Character bot = mock(Character.class);
        MapleMap room = mock(MapleMap.class);
        when(room.getId()).thenReturn(mapId);
        when(bot.getMapId()).thenReturn(mapId);
        when(bot.getMap()).thenReturn(room);
        Reactor box = mock(Reactor.class);
        when(box.getId()).thenReturn(boxId);
        when(box.getMap()).thenReturn(room);
        Point at = new Point();
        assertReserved(bot, new MapItem(new Item(2000000, (short) 0, (short) 1), at, box, bot, null, (byte) 2, false));
        assertReserved(bot, new MapItem(100, at, box, bot, null, (byte) 2, false));
    }

    @ParameterizedTest
    @ValueSource(ints = {280030000, 240060000, 240060100, 240060200, 270050100, 551030200, 801040100,
            801040101, 610030600, 610030700, 610030800})
    void expeditionOfferingsAndFinalLootStayWithPlayersEvenWithoutABossFlag(int mapId) {
        Character bot = mock(Character.class);
        MapleMap room = mock(MapleMap.class);
        when(bot.getMap()).thenReturn(room);
        when(bot.getMapId()).thenReturn(mapId);
        when(room.getId()).thenReturn(mapId);
        Point at = new Point();
        Monster mob = mock(Monster.class);
        when(mob.getMap()).thenReturn(room);
        assertReserved(bot, new MapItem(100, at, mob, bot, null, (byte) 2, false));
        assertReserved(bot, new MapItem(new Item(2000000, (short) 0, (short) 1), at, mob, bot, null, (byte) 1, false));
        assertReserved(bot, new MapItem(new Item(4001193, (short) 0, (short) 1), at, bot, bot, null, (byte) 2, false));
    }

    @Test
    void pirateCanCollectTheWeaponButPetsCannotTakeItOffThePedestal() {
        Character bot = mock(Character.class);
        MapleMap room = mock(MapleMap.class);
        when(bot.getMap()).thenReturn(room);
        when(bot.getMapId()).thenReturn(610030550, 610030500);
        Item weapon = new Item(4001260, (short) 0, (short) 1);
        assertFalse(BotLogic.reservedQuestDrop(bot, new MapItem(weapon, new Point(),
                mock(Reactor.class), bot, null, (byte) 2, false)));
        assertReserved(bot, new MapItem(weapon, new Point(), bot, bot, null, (byte) 2, false));
    }

    private static void assertReserved(Character bot, MapItem drop) {
        assertFalse(DropCommands.botCanLoot(bot, drop));
        DropCommands.botLootSingleDrop(bot, drop);
        PqActions.pickUpPetDrop(bot, bot.getMap(), drop, 0);
        verify(bot, never()).pickupItem(drop);
        verify(bot, never()).pickupItem(drop, 0);
    }

    @ParameterizedTest
    @ValueSource(ints = {105100300, 922010900, 920010800, 670010700, 925100500, 930000600, 926110401, 926100401,
            889100001, 889100011, 889100021, 970030100, 220080001, 925030100, 926020100, 980000101, 980031100,
            910010000, 240050105, 280010000, 980010101, 610030600, 674030300, 809050010, 921100300, 990000900})
    void evenFreeForAllBossDropsAreReservedOnlyInPartyQuests(int mapId) {
        Character bot = mock(Character.class);
        Character other = mock(Character.class);
        when(other.getId()).thenReturn(1);
        Monster boss = mock(Monster.class);
        when(boss.isBoss()).thenReturn(true);
        MapItem drop = new MapItem(100, new Point(), boss, other, null, (byte) 2, false);
        when(bot.getMapId()).thenReturn(mapId);
        assertFalse(DropCommands.botCanLoot(bot, drop));
        when(bot.getMapId()).thenReturn(100000000);
        assertTrue(DropCommands.botCanLoot(bot, drop));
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
    void pirateChestKeysStayOnTheFloorForTheReactor() {
        Character bot = mock(Character.class);
        MapleMap room = mock(MapleMap.class);
        when(bot.getMap()).thenReturn(room);
        when(bot.getMapId()).thenReturn(PiratePqData.TREASURE_ROOM_1);
        Item key = new Item(PiratePqData.CHEST_KEY, (short) 0, (short) 1);
        assertReserved(bot, new MapItem(key, new Point(), bot, bot, null, (byte) 2, false));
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
    @CsvSource({"103000800,4001007", "103000804,4001008", "889100001,4032094", "889100001,4032095",
            "889100011,4032094", "889100011,4032095", "889100021,4032094", "889100021,4032095"})
    void aPetLeavesTicketsAndSnowVigorForTheMemberButStillCollectsOtherDrops(int mapId, int itemId) {
        Character bot = mock(Character.class);
        MapleMap map = mock(MapleMap.class);
        Pet pet = mock(Pet.class);
        Monster monster = mock(Monster.class);
        MapItem questDrop = mock(MapItem.class);
        MapItem ordinaryDrop = mock(MapItem.class);
        Point pos = new Point();
        int petId = 987_641;

        when(map.getId()).thenReturn(mapId);
        when(bot.isEquippedItemPouch((byte) 0)).thenReturn(true);
        when(pet.getUniqueId()).thenReturn(petId);
        when(pet.getPos()).thenReturn(pos);
        when(questDrop.getItemId()).thenReturn(itemId);
        when(questDrop.getDropper()).thenReturn(monster);
        when(ordinaryDrop.getItemId()).thenReturn(2000000);
        when(ordinaryDrop.getDropper()).thenReturn(monster);
        when(map.getMapObjectsInRange(eq(pos), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenReturn(List.of(questDrop, ordinaryDrop));

        try (var drops = mockStatic(DropCommands.class)) {
            drops.when(() -> DropCommands.botCanLoot(eq(bot), any(MapItem.class))).thenReturn(true);
            BotPetFollower.collectLoot(bot, map, new Pet[]{pet}, BotPetConfig.defaults());
            verify(bot, never()).pickupItem(questDrop, 0);
            verify(bot).pickupItem(ordinaryDrop, 0);
        } finally {
            BotPetFollower.forgetPet(petId);
        }
    }
}
