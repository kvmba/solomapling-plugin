package soloMapling.ArtificialPlayer.PartyQuest;

import org.gms.client.Character;
import org.gms.client.inventory.Inventory;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.constants.id.ItemId;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Reactor;
import org.gms.util.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ellin.EllinPqData;
import soloMapling.ArtificialPlayer.BotTypes.Holiday.HolidayPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePQBot;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PqLootClaimTest {
    private static final int FIRST_ID = 880305;
    private static final int SECOND_ID = 880306;
    private final MapleMap room = mock(MapleMap.class);
    private final Party party = mock(Party.class);
    private final EventInstanceManager instance = mock(EventInstanceManager.class);

    @BeforeAll
    static void stubHost() throws Exception {
        PqLobbySpawnTest.stubHost();
    }

    @AfterEach
    void clearClaims() {
        PqActions.clearSeekState(FIRST_ID);
        PqActions.clearSeekState(SECOND_ID);
    }

    @ParameterizedTest
    @CsvSource({"103000804,4001008", "922010700,4001022", "920010800,4001054", "670010700,4031594"})
    void partyAccessAllowsOnlyTheBossTurnIn(int mapId, int required) {
        when(room.getId()).thenReturn(mapId);
        Character bot = botOn(FIRST_ID, 0);
        Character other = botOn(SECOND_ID, 0);
        Monster boss = mock(Monster.class);
        when(boss.getMap()).thenReturn(room);
        when(boss.isBoss()).thenReturn(true);
        MapItem reward = new MapItem(new Item(2000000, (short) 0, (short) 1), bot.getPosition(),
                boss, other, null, (byte) 1, false);
        MapItem turnIn = new MapItem(new Item(required, (short) 0, (short) 1), bot.getPosition(),
                boss, other, null, (byte) 1, false);
        long settled = System.currentTimeMillis() - 1_000;
        reward.setDropTime(settled);
        turnIn.setDropTime(settled);
        floor(reward, turnIn);
        assertEquals(PqActions.LootBeat.NONE, PqActions.collectPartyMonsterLoot(bot, new int[]{2000000}, null));
        PqActions.lootSteppedOn(bot, new int[]{required});
        verify(bot, never()).pickupItem(reward);
        verify(bot).pickupItem(turnIn);
    }

    @Test
    void aStageBoxIsCollectableAndAPlayersDropInTheBonusRoomStaysCollectable() {
        when(room.getId()).thenReturn(920010604);
        Character bot = botOn(FIRST_ID, 0);
        Reactor box = mock(Reactor.class);
        when(box.getMap()).thenReturn(room);
        when(box.getId()).thenReturn(2002002);
        MapItem piece = drop(4001052, bot.getPosition(), box, bot);
        floor(piece);
        PqActions.lootSteppedOn(bot, new int[]{4001052});
        verify(bot).pickupItem(piece);

        when(bot.getMapId()).thenReturn(920011100);
        assertTrue(DropCommands.botCanLoot(bot, drop(2000000, bot.getPosition(), bot, bot)));
    }

    @Test
    void amoriaCouplesBoxesReleaseMonstersInsteadOfDroppingItemsDirectly() {
        when(room.getId()).thenReturn(670010750);
        Character bot = botOn(FIRST_ID, 0);
        Monster source = mock(Monster.class);
        when(source.getId()).thenReturn(9400523);
        MapItem piece = drop(4031597, bot.getPosition(), source, bot);
        assertFalse(DropCommands.botCanLoot(bot, piece));
        when(bot.getMapId()).thenReturn(670010500);
        assertTrue(DropCommands.botCanLoot(bot, piece));
    }

    @ParameterizedTest
    @CsvSource({"ludi,922010100,4001022", "amoria,670010500,4031597", "pirate,925100400,4001117"})
    void macroWalkAndCombatPickupShareTheClosestClaim(String type, int mapId, int itemId) {
        when(room.getId()).thenReturn(mapId);
        Character farther = botOn(FIRST_ID, 0);
        Character closer = botOn(SECOND_ID, 300);
        PartyCharacter first = member(farther);
        PartyCharacter second = member(closer);
        when(party.getMembers()).thenReturn(List.of(first, second));
        Point destination = new Point(600, 0);
        MapItem drop = new MapItem(new Item(itemId, (short) 0, (short) 1), destination,
                mock(Monster.class), farther, null, (byte) 1, false);
        floor(drop);
        var failure = new AtomicReference<Runnable>();
        try (var bots = mockStatic(CharacterStorage.class); var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class)) {
            drop.setDropTime(System.currentTimeMillis() - 1_000);
            PartyQuestBot fartherBot = questBot(type, farther);
            PartyQuestBot closerBot = questBot(type, closer);
            bots.when(() -> CharacterStorage.getBotById(FIRST_ID)).thenReturn(fartherBot);
            bots.when(() -> CharacterStorage.getBotById(SECOND_ID)).thenReturn(closerBot);
            movement.when(() -> GCMovement.canPathTo(any(), eq(destination.x), eq(destination.y))).thenReturn(true);
            movement.when(() -> GCMovement.move(eq(closer), eq(destination.x), eq(destination.y), any(), any()))
                    .thenAnswer(call -> {
                        failure.set(call.getArgument(4));
                        return null;
                    });

            int[] items = {itemId};
            PqActions.loot(farther, farther.getPosition(), 260, items); // even the room-wide probe loses
            assertFalse(PqActions.approachRoomLoot(farther, items));
            assertTrue(PqActions.approachRoomLoot(closer, items));
            movement.verify(() -> GCMovement.move(eq(farther), anyInt(), anyInt(), any(), any()), never());
            movement.verify(() -> GCMovement.move(eq(closer), eq(destination.x), eq(destination.y), any(), any()));

            movement.when(() -> GCMovement.moveTargetOf(closer)).thenReturn(destination);
            when(farther.getPosition()).thenReturn(destination);
            PqActions.lootSteppedOn(farther, items);
            verify(farther, never()).pickupItem(drop); // do not steal a teammate's live claim

            failure.get().run();
            PqActions.lootSteppedOn(farther, items);
            verify(farther).pickupItem(drop);
        }
    }

    @Test
    void leavesAPlayersSingleOfferingOnTheReactorButCollectsAGenuineDrop() {
        int itemId = 4001058;
        Character bot = botOn(FIRST_ID, 0);
        Character player = mock(Character.class);
        Reactor music = mock(Reactor.class);
        when(music.isAlive()).thenReturn(true);
        when(music.getReactorType()).thenReturn(100);
        when(music.getReactItem((byte) 0)).thenReturn(new Pair<>(itemId, 1));
        when(music.getArea()).thenReturn(new Rectangle(-10, -10, 20, 20));
        when(room.getAllReactors()).thenReturn(List.of(music));

        MapItem offering = drop(itemId, new Point(), player, player);
        MapItem record = drop(itemId, new Point(30, 0), mock(Reactor.class), bot);
        floor(offering, record);
        doAnswer(call -> {
            record.setPickedUp(true);
            return null;
        }).when(bot).pickupItem(record);
        try (var movement = mockStatic(GCMovement.class)) {
            PqActions.lootSteppedOn(bot, new int[]{itemId});
            verify(bot, never()).pickupItem(offering);
            verify(bot).pickupItem(record);

            floor(offering);
            assertEquals(PqActions.LootBeat.NONE, PqActions.collectReactorLoot(bot, new int[]{itemId}));
            verify(bot, never()).pickupItem(offering);
        }
    }

    @Test
    void ellinCollectsRawPoisonOutsideThePondButLeavesAnOfferingInsideIt() {
        when(room.getId()).thenReturn(EllinPqData.FOREST_MAP);
        Character bot = botOn(FIRST_ID, 0);
        Reactor pond = mock(Reactor.class);
        when(pond.isAlive()).thenReturn(true);
        when(pond.getArea()).thenReturn(new Rectangle(-10, -10, 20, 20));
        when(room.getReactorById(EllinPqData.POND_REACTOR)).thenReturn(pond);
        Monster bug = mock(Monster.class);
        int poison = EllinPqData.RAW_POISON;
        MapItem inPond = drop(poison, new Point(), bug, bot);
        MapItem outside = drop(poison, new Point(30, 0), bug, bot);
        floor(inPond, outside);

        try (var movement = mockStatic(GCMovement.class)) {
            PqActions.lootSteppedOn(bot, new int[]{poison});
            verify(bot, never()).pickupItem(inPond);
            verify(bot).pickupItem(outside);
        }
    }

    @Test
    void holidayDeliversLooseVigorEvenWhileTheSnowmanIsAbsorbingAnotherDrop() {
        when(room.getId()).thenReturn(889100001);
        when(instance.getIntProperty("snowmanLevel")).thenReturn(1);
        Character bot = botOn(FIRST_ID, 50);
        Point origin = new Point(-178, 32);
        Point landing = new Point(-178, 34);
        when(room.calcDropPos(origin, origin)).thenReturn(landing);
        int vigor = 4032094;
        Reactor collector = mock(Reactor.class);
        when(collector.getPosition()).thenReturn(origin);
        when(collector.isAlive()).thenReturn(true);
        when(collector.getReactorType()).thenReturn(100);
        when(collector.getReactItem((byte) 0)).thenReturn(new Pair<>(vigor, 1));
        when(collector.getArea()).thenReturn(new Rectangle(-398, 8, 440, 33));
        when(room.getReactorByName("snowmanCollector")).thenReturn(collector);
        when(room.getReactorByOid(collector.getObjectId())).thenReturn(collector);
        Monster monster = mock(Monster.class);
        MapItem offering = drop(vigor, new Point(40, 34), monster, bot);
        MapItem looseDrop = drop(vigor, new Point(80, 34), monster, bot);
        MapItem fake = drop(4032095, new Point(50, 0), monster, bot);
        floor(offering, looseDrop, fake);
        when(room.getMapObjectsInRect(any(), anyList())).thenReturn(List.of(offering));
        doAnswer(call -> {
            looseDrop.setPickedUp(true);
            when(bot.getItemQuantity(vigor, false)).thenReturn(1);
            return null;
        }).when(bot).pickupItem(looseDrop);

        try (var movement = mockStatic(GCMovement.class); var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot holiday = new HolidayPQBot(bot);
            PqActions.lootSteppedOn(bot, holiday.steppedOnLootIds());
            verify(bot, never()).pickupItem(offering);
            verify(bot, never()).pickupItem(fake);
            verify(bot).pickupItem(looseDrop);
            holiday.workStage();
            movement.verify(() -> GCMovement.move(eq(bot), eq(landing.x), eq(landing.y), any(), any()));

            when(bot.getPosition()).thenReturn(landing);
            movement.when(() -> GCMovement.isSettled(bot)).thenReturn(true);
            movement.when(GCMovement::monotonicNowNanos).thenReturn(1_000_000_000L);
            try (var drops = mockStatic(DropCommands.class)) {
                holiday.workStage();
                drops.verify(() -> DropCommands.botDropInventoryStack(bot, room, vigor, 1, origin, false));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7})
    void ellinWalksToAndPicksUpOnlyTheHumanLeadersPurifierDrop(int quantity) {
        when(room.getId()).thenReturn(EllinPqData.FROG_ROOM);
        Character bot = botOn(FIRST_ID, 0);
        Character captain = mock(Character.class);
        when(captain.getId()).thenReturn(123);
        PartyCharacter leader = member(captain);
        when(leader.getPlayer()).thenReturn(captain);
        when(party.getLeader()).thenReturn(leader);
        Character other = mock(Character.class);
        when(other.getId()).thenReturn(124);
        int purifier = ItemId.EPQ_PURIFICATION_MARBLE;
        Point at = new Point(180, 0);
        MapItem supply = new MapItem(new Item(purifier, (short) 0, (short) quantity), at,
                captain, captain, null, (byte) 2, true);
        MapItem otherDrop = new MapItem(new Item(purifier, (short) 0, (short) 1), new Point(5, 0),
                other, other, null, (byte) 2, true);
        floor(supply, otherDrop);
        AtomicInteger held = new AtomicInteger();
        when(bot.getItemQuantity(purifier, false)).thenAnswer(call -> held.get());
        doAnswer(call -> {
            supply.setPickedUp(true);
            held.addAndGet(quantity);
            return null;
        }).when(bot).pickupItem(supply);

        try (var movement = mockStatic(GCMovement.class)) {
            movement.when(() -> GCMovement.canPathTo(bot, at.x, at.y)).thenReturn(true);
            int[] loot = {purifier};
            assertEquals(PqActions.LootBeat.COLLECTING, PqActions.collectPartyQuestLoot(bot, loot));
            movement.verify(() -> GCMovement.move(eq(bot), eq(at.x), eq(at.y), any(), any()));
            verify(bot, never()).pickupItem(any());

            when(bot.getPosition()).thenReturn(at);
            assertEquals(PqActions.LootBeat.PICKED_UP, PqActions.collectPartyQuestLoot(bot, loot));
            verify(bot).pickupItem(supply);
            verify(bot, never()).pickupItem(otherDrop);
            assertEquals(quantity, held.get());
        }
    }

    private Character botOn(int id, int x) {
        int mapId = room.getId();
        Character bot = mock(Character.class);
        Inventory equips = mock(Inventory.class);
        when(bot.getId()).thenReturn(id);
        when(bot.getHp()).thenReturn(100);
        when(bot.getMap()).thenReturn(room);
        when(bot.getMapId()).thenReturn(mapId);
        when(bot.getParty()).thenReturn(party);
        when(bot.getPartyId()).thenReturn(42);
        when(bot.getEventInstance()).thenReturn(instance);
        when(bot.getPosition()).thenReturn(new Point(x, 0));
        when(bot.getInventory(InventoryType.EQUIPPED)).thenReturn(equips);
        return bot;
    }

    private static PartyQuestBot questBot(String type, Character character) {
        PartyQuestBot bot = switch (type) {
            case "ludi" -> new LudiPQBot(character);
            case "amoria" -> new AmoriaPQBot(character);
            case "pirate" -> new PiratePQBot(character);
            default -> throw new AssertionError(type);
        };
        bot.setRunning(true);
        return bot;
    }

    private static PartyCharacter member(Character bot) {
        int id = bot.getId();
        PartyCharacter member = mock(PartyCharacter.class);
        when(member.getId()).thenReturn(id);
        return member;
    }

    private static MapItem drop(int itemId, Point at, MapObject source, Character owner) {
        return new MapItem(new Item(itemId, (short) 0, (short) 1), at, source, owner, null, (byte) 2, false);
    }

    private void floor(MapItem... drops) {
        when(room.getMapObjectsInRange(any(Point.class), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenAnswer(call -> {
                    Point center = call.getArgument(0);
                    double rangeSq = call.getArgument(1);
                    List<MapObject> found = new ArrayList<>();
                    for (MapItem drop : drops) {
                        if (!drop.isPickedUp() && center.distanceSq(drop.getPosition()) <= rangeSq) found.add(drop);
                    }
                    return found;
                });
    }
}
