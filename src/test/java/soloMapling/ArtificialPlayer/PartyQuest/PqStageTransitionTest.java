package soloMapling.ArtificialPlayer.PartyQuest;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.Disease;
import org.gms.client.Job;
import org.gms.client.inventory.Inventory;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.manipulator.InventoryManipulator;
import org.gms.constants.id.ItemId;
import org.gms.constants.id.MobId;
import org.gms.net.packet.Packet;
import org.gms.net.server.channel.Channel;
import org.gms.net.server.services.task.channel.OverallService;
import org.gms.net.server.services.type.ChannelServices;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.expeditions.Expedition;
import org.gms.server.expeditions.ExpeditionType;
import org.gms.server.life.MobSkill;
import org.gms.server.life.Monster;
import org.gms.server.maps.FieldLimit;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import org.gms.server.maps.ReactorStats;
import org.gms.server.partyquest.AriantColiseum;
import org.gms.server.partyquest.MonsterCarnival;
import org.gms.util.Pair;
import org.gms.util.PacketCreator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMapEntryResponder;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotTypeManager;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffDriver;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotCommandsPack.WarpCommands;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindTickRegistry;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotPartySystem.BotPartyCommands;
import soloMapling.ArtificialPlayer.BotPartySystem.BotPartyQueue;
import soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ariant.AriantPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Balrog.BalrogPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.BossRaidBot;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.CrimsonwoodPQBot;
import soloMapling.ArtificialPlayer.BotTypes.BossRush.BossRushPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Carnival.CarnivalPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Dojo.DojoPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ellin.EllinPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ellin.EllinPqData;
import soloMapling.ArtificialPlayer.BotTypes.Henesys.HenesysPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Henesys.HenesysPqData;
import soloMapling.ArtificialPlayer.BotTypes.Holiday.HolidayPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Horntail.HorntailPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiStages;
import soloMapling.ArtificialPlayer.BotTypes.Magatia.MagatiaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Magatia.MagatiaPqData;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQBot;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQConstants;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQOrchestrator;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQSharedContext;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OrbisPqData;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OrbisStages;
import soloMapling.ArtificialPlayer.BotTypes.Papulatus.PapulatusPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePqData;
import soloMapling.ArtificialPlayer.BotTypes.Pyramid.PyramidPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Zakum.ZakumPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Zakum.ZakumPqData;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.Environment.BotMessages;
import soloMapling.Environment.PlatformPlacement;
import soloMapling.MapVFX.CustomReactor;
import soloMapling.server.BotTickService;
import soloMapling.server.BotTiming;
import soloMapling.server.ExecutorServiceManager;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class PqStageTransitionTest {
    private static final int KERNING_1 = 103000800;
    private static final int BOT_ID = 880192;
    private final Character member = mock(Character.class);
    private final Character leader = mock(Character.class);
    private final Party party = mock(Party.class);
    private final EventInstanceManager instance = mock(EventInstanceManager.class);
    private int stageTicks;

    @BeforeAll
    static void stubHost() throws Exception {
        PqLobbySpawnTest.stubHost();
    }

    @BeforeEach
    void joinParty() {
        when(member.getId()).thenReturn(BOT_ID);
        when(member.getHp()).thenReturn(100);
        when(member.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        when(member.getParty()).thenReturn(party);
        when(leader.getId()).thenReturn(123);
        when(leader.getParty()).thenReturn(party);
        when(party.getLeaderId()).thenReturn(123);
        PartyCharacter captain = mock(PartyCharacter.class);
        when(captain.getId()).thenReturn(123);
        when(captain.getPlayer()).thenReturn(leader);
        when(party.getLeader()).thenReturn(captain);
        when(party.getMembers()).thenReturn(List.of(captain));
    }

    @ParameterizedTest
    @CsvSource({"amoria,670010200,6702000,4031596", "pirate,925100400,2519000,4001117",
            "zakum,280011005,2112014,4001016"})
    void itemReactorConsumesAnOfferingRatherThanTakingASwing(String type, int mapId, int reactorId, int offering) {
        int oid = 42;
        MapleMap map = room(mapId);
        place(member, map);
        when(member.getPosition()).thenReturn(new Point(103, 810));
        Reactor reactor = mock(Reactor.class);
        when(reactor.getObjectId()).thenReturn(oid);
        when(map.getReactorsByIdRange(2519000, 2519003)).thenReturn(List.of(reactor));
        try (var generation = mockStatic(BotGeneration.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.readEimInt(member, "statusStg1", -1)).thenReturn(1);
            actions.when(() -> PqActions.needsHuntForLeader(eq(member), anyInt(), anyInt())).thenReturn(true);
            actions.when(() -> PqActions.findReactorOid(member, reactorId)).thenReturn(oid);
            actions.when(() -> PqActions.feedReactor(member, oid, offering)).thenReturn(true);
            bot(type).workStage();
            actions.verify(() -> PqActions.feedReactor(member, oid, offering));
            actions.verify(() -> PqActions.hitReactor(eq(member), anyInt()), never());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {PiratePqData.ENTRY_MAP, PiratePqData.STAGE_1, PiratePqData.STAGE_2,
            PiratePqData.STAGE_3, PiratePqData.STAGE_4, PiratePqData.TREASURE_ROOM_1, PiratePqData.TREASURE_ROOM_2})
    void pirateWaitsAtTheRoomsExitOnlyAfterClearingIt(int mapId) {
        MapleMap here = room(mapId);
        place(member, here);
        place(leader, here);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getObjectProperty("solomapling.pirate.chestKeyHolder")).thenReturn(member);
        boolean treasure = mapId == PiratePqData.TREASURE_ROOM_1 || mapId == PiratePqData.TREASURE_ROOM_2;
        Portal exit = door(here, treasure ? "out00" : "next00", 999999999);
        Point approach = new Point(1324, 238);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            movement.when(() -> GCMovement.portalApproachPoint(here, exit)).thenReturn(approach);
            PartyQuestBot bot = new PiratePQBot(member);
            if (mapId == PiratePqData.STAGE_1) {
                actions.when(() -> PqActions.readEimInt(member, "stage2", -1)).thenReturn(2);
                bot.tickPartyQuest(); // The last round still needs the leader's submission.
                actions.verify(() -> PqActions.collectForLeader(member, new int[]{4001122}, 20, 2094002));
                actions.when(() -> PqActions.readEimInt(member, "stage2", -1)).thenReturn(3);
            } else {
                if (mapId == PiratePqData.STAGE_4) {
                    var doors = List.of(mock(Reactor.class), mock(Reactor.class), mock(Reactor.class), mock(Reactor.class));
                    when(here.getReactorsByIdRange(2519000, 2519003)).thenReturn(doors);
                    for (int i = 0; i < 3; i++) when(doors.get(i).getState()).thenReturn((byte) 1);
                    bot.tickPartyQuest(); // Empty between spawns, with one door still open.
                    when(doors.getLast().getState()).thenReturn((byte) 1);
                }
                when(here.getMonsters()).thenReturn(List.of(mock(Monster.class)));
                bot.tickPartyQuest();
                when(here.getMonsters()).thenReturn(List.of());
            }
            actions.verify(() -> PqActions.waitAtPuzzlePost(any(), any()), never());

            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitAtPuzzlePost(member, approach));
            actions.verify(() -> PqActions.enterPortal(eq(member), any()), never());
            assertFalse(bot.fightsOnSweep(bot.steppedOnLootIds()));

            if (treasure || PiratePqData.boxesIn(mapId).length > 0) {
                when(here.getMonsters()).thenReturn(List.of(mock(Monster.class)));
                bot.tickPartyQuest();
                actions.verify(() -> PqActions.releasePuzzleHold(member));
                assertTrue(bot.fightsOnSweep(bot.steppedOnLootIds()));
            }
        }
    }

    @Test
    void pirateGrindModeRequiresTheBoxGateEvenWhenThereIsNothingToHit() {
        MapleMap here = room(PiratePqData.STAGE_2);
        place(member, here);
        when(instance.getIntProperty("grindMode")).thenReturn(1);
        when(instance.getObjectProperty("solomapling.pirate.chestKeyHolder")).thenReturn(member);
        Portal exit = door(here, "next00", 999999999);
        Point approach = new Point(2133, 238);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            movement.when(() -> GCMovement.portalApproachPoint(here, exit)).thenReturn(approach);
            PartyQuestBot bot = new PiratePQBot(member);
            bot.workStage(); // The room still has its instance while the character is detached.
            actions.verify(() -> PqActions.waitAtPuzzlePost(any(), any()), never());
            when(member.getEventInstance()).thenReturn(instance);
            bot.workStage();
            actions.verify(() -> PqActions.waitAtPuzzlePost(any(), any()), never());
            actions.verify(() -> PqActions.workActiveReactors(member, here, PiratePqData.boxesIn(PiratePqData.STAGE_2)));

            when(instance.activatedAllReactorsOnMap(here, 2511000, 2517999)).thenReturn(true);
            bot.workStage();
            actions.verify(() -> PqActions.waitAtPuzzlePost(member, approach));
        }
    }

    private Character pirateTeammate() {
        Character peer = mock(Character.class);
        when(peer.getId()).thenReturn(BOT_ID + 1);
        when(peer.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        when(peer.getParty()).thenReturn(party);
        MapleMap entry = room(925100000);
        for (Character bot : List.of(member, peer)) {
            place(bot, entry);
            when(bot.getEventInstance()).thenReturn(instance);
            when(bot.getClient()).thenReturn(mock(Client.class));
        }
        when(instance.getPlayers()).thenReturn(List.of(member, peer, leader));
        var holder = new AtomicReference<>();
        when(instance.getObjectProperty(anyString())).thenAnswer(call -> holder.get());
        doAnswer(call -> {
            holder.set(call.getArgument(1));
            return null;
        }).when(instance).setObjectProperty(anyString(), any());
        return peer;
    }

    @Test
    void pirateIssuesOneSparePerRunAndTakesBackAnUnusedKey() {
        Character peer = pirateTeammate();
        int key = 4031437;
        Client first = member.getClient(), second = peer.getClient();
        try (var generation = mockStatic(BotGeneration.class);
             var inventory = mockStatic(InventoryManipulator.class)) {
            PartyQuestBot full = new PiratePQBot(member), carrier = new PiratePQBot(peer);
            inventory.when(() -> InventoryManipulator.addById(first, key, (short) 1)).thenReturn(false, true);
            inventory.when(() -> InventoryManipulator.addById(second, key, (short) 1)).thenReturn(true);
            full.workStage();
            carrier.workStage();
            when(peer.getItemQuantity(key, false)).thenReturn(1, 0);
            full.workStage();
            carrier.workStage();
            carrier.releaseRoomState();
            inventory.verify(() -> InventoryManipulator.removeById(second, InventoryType.ETC, key, 1, true, false));
            carrier.workStage(); // rejoining this run cannot issue another key
            inventory.verify(() -> InventoryManipulator.addById(first, key, (short) 1));
            inventory.verify(() -> InventoryManipulator.addById(second, key, (short) 1));

            var next = mock(EventInstanceManager.class);
            when(member.getMap().getEventInstance()).thenReturn(next);
            when(member.getEventInstance()).thenReturn(next);
            full.workStage();
            inventory.verify(() -> InventoryManipulator.addById(first, key, (short) 1), times(2));
        }
    }

    @Test
    void pirateLateArrivalCannotBringASecondBotKey() {
        Character peer = pirateTeammate();
        int key = 4031437;
        when(instance.getPlayers()).thenReturn(List.of(member, leader));
        when(member.getItemQuantity(key, false)).thenReturn(1);
        when(leader.getItemQuantity(key, false)).thenReturn(1);
        Client late = peer.getClient();
        try (var generation = mockStatic(BotGeneration.class);
             var inventory = mockStatic(InventoryManipulator.class)) {
            PartyQuestBot carrier = new PiratePQBot(member);
            carrier.workStage();
            when(instance.getPlayers()).thenReturn(List.of(member, peer, leader));
            when(peer.getItemQuantity(key, false)).thenReturn(1);
            PartyQuestBot arriving = new PiratePQBot(peer);
            arriving.workStage();
            inventory.verify(() -> InventoryManipulator.removeById(late, InventoryType.ETC, key, 1, true, false));
            inventory.verifyNoMoreInteractions();
        }
    }

    @ParameterizedTest
    @CsvSource({"leader,bot", "party,bot", "bot,empty", ",bot", "leader,party"})
    void pirateUsesOneSpareAcrossBothRoomsAndLetsThePlayerGoFirst(String firstLine, String secondLine) {
        int key = PiratePqData.CHEST_KEY;
        Character peer = pirateTeammate();
        Character teammate = mock(Character.class);
        when(instance.getPlayers()).thenReturn(List.of(member, peer, teammate, leader));
        if ("party".equals(firstLine) || secondLine.equals("party")) when(teammate.getItemQuantity(key, false)).thenReturn(1);
        if ("leader".equals(firstLine)) when(leader.getItemQuantity(key, false)).thenReturn(1);
        Client client = member.getClient();
        MapleMap first = room(925100201), second = room(925100301);
        var lines = new java.util.HashMap<String, String>();
        when(instance.setProperty(anyString(), anyString(), eq(true)))
                .thenAnswer(call -> lines.put(call.getArgument(0), call.getArgument(1)));
        when(member.getInventory(InventoryType.ETC)).thenReturn(mock(Inventory.class));
        var quantity = new AtomicInteger(1);
        when(member.getItemQuantity(key, false)).thenAnswer(call -> quantity.get());
        Point at = new Point(832, 98);
        when(member.getPosition()).thenReturn(at);
        ReactorStats stats = new ReactorStats();
        stats.setTL(new Point(-69, -50));
        stats.setBR(new Point(7, 8));
        stats.addState((byte) 1, 100, new Pair<>(key, 1), (byte) 2, -1, (byte) 0);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var chat = mockStatic(SocialCommands.class);
             var inventory = mockStatic(InventoryManipulator.class)) {
            movement.when(() -> GCMovement.isSettled(member)).thenReturn(true);
            inventory.when(() -> InventoryManipulator.removeById(client, InventoryType.ETC, key, 1, true, false))
                    .thenAnswer(call -> { quantity.decrementAndGet(); return null; });
            PartyQuestBot empty = new PiratePQBot(peer);
            empty.workStage(); // the bot without a key ticks before the one already carrying it
            PartyQuestBot bot = new PiratePQBot(member);
            bot.workStage();
            for (MapleMap room : firstLine == null ? List.of(second) : List.of(first, second)) {
                place(member, room);
                place(peer, room);
                place(leader, room);
                Reactor chest = spy(new Reactor(stats, 2512001));
                chest.setPosition(at);
                when(room.getReactorById(2512001)).thenReturn(chest);
                when(room.getReactorByOid(chest.getObjectId())).thenReturn(chest);
                when(room.spawnOwnerOnlyItemDrop(eq(member), any(), any(), eq(at))).thenReturn(mock(MapItem.class));
                String line = room == first ? firstLine : secondLine;
                boolean playerOpens = line.equals("leader") || line.equals("party");
                empty.workStage();
                bot.workStage(); // still hidden
                verifyNoDrop(room);
                chat.verify(() -> SocialCommands.BotFullChat(playerOpens ? peer : member, room,
                        BotMessages.get("pq.pirate.chest." + line)));
                chest.setState((byte) 1);
                if (playerOpens) {
                    bot.workStage();
                    Character player = line.equals("leader") ? leader : teammate;
                    when(player.getItemQuantity(key, false)).thenReturn(0);
                    var offering = new MapItem(new Item(key, (short) 0, (short) 1), at, player, player, null, (byte) 2, true);
                    when(room.getDroppedItemCount()).thenReturn(1);
                    when(room.getMapObjectsInRect(chest.getArea(), List.of(MapObjectType.ITEM)))
                            .thenReturn(List.of(offering), List.of());
                    bot.workStage(); // the server has not consumed the player's key yet
                    assertFalse(bot.fightsOnSweep(bot.steppedOnLootIds()), "stay at out00 until the key triggers the chest");
                    // The host finishes opening the chest while the bot waits for the hit lock.
                    doAnswer(call -> {
                        call.callRealMethod();
                        chest.setState((byte) 2);
                        return null;
                    }).when(chest).hitLockReactor();
                }
                bot.workStage();
                bot.workStage();
                if (line.equals("bot")) {
                    verify(room).spawnOwnerOnlyItemDrop(eq(member), any(Character.class),
                            argThat(item -> item.getItemId() == key && item.getQuantity() == 1), eq(at));
                } else {
                    verifyNoDrop(room);
                }
            }
            chat.verifyNoMoreInteractions();
            bot.releaseRoomState();
            assertEquals(0, quantity.get());
            inventory.verify(() -> InventoryManipulator.addById(any(), eq(key), anyShort()), never());
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    private static void verifyNoDrop(MapleMap room) {
        verify(room, never()).spawnItemDrop(any(), any(), any(), any(), anyBoolean(), anyBoolean());
        verify(room, never()).spawnOwnerOnlyItemDrop(any(), any(), any(), any());
    }

    @Test
    void pirateChestConsumesTheSpareDespitePlayerAndPetPickupAttempts() {
        int key = PiratePqData.CHEST_KEY;
        Point at = new Point(832, 98);
        MapleMap room = spy(new MapleMap(PiratePqData.TREASURE_ROOM_1, 0, 1, 0, 0));
        Channel channel = mock(Channel.class);
        OverallService scheduler = mock(OverallService.class);
        doReturn(channel).when(room).getChannelServer();
        when(channel.getServiceAccess(ChannelServices.OVERALL)).thenReturn(scheduler);
        doReturn(at).when(room).calcDropPos(any(), any());
        Reactor chest = mock(Reactor.class);
        when(chest.getReactorType()).thenReturn(100);
        when(chest.getReactItem(anyByte())).thenReturn(new Pair<>(key, 1));
        when(chest.getArea()).thenReturn(new Rectangle(at.x, at.y, 1, 1));
        when(chest.getShouldCollect()).thenReturn(true);
        doReturn(List.of(chest)).when(room).getReactors();
        place(member, room);
        Client client = mock(Client.class);
        when(member.getClient()).thenReturn(client);
        when(member.getInventory(InventoryType.ETC)).thenReturn(mock(Inventory.class));
        when(member.getItemQuantity(key, false)).thenReturn(1);
        try (var inventory = mockStatic(InventoryManipulator.class)) {
            room.setFieldLimit((int) FieldLimit.DROP_LIMIT.getValue());
            assertFalse(DropCommands.botDropInventoryStack(member, room, key, 1, at, false));
            inventory.verify(() -> InventoryManipulator.addById(client, key, (short) 1));
            room.setFieldLimit(0);
            assertTrue(DropCommands.botDropInventoryStack(member, room, key, 1, at, false));
        }
        assertEquals(1, room.getDroppedItemCount());
        MapItem drop = PqActions.findReactorOffering(room, chest.getArea(), key, 1);
        assertEquals(Integer.MAX_VALUE, drop.getOwnerId());
        drop.setDropTime(0); // past both the pickup delay and normal ownership timeout
        when(leader.isPartyMember(BOT_ID)).thenReturn(true);
        doCallRealMethod().when(leader).pickupItem(eq(drop), anyInt());
        leader.pickupItem(drop, -1);
        leader.pickupItem(drop, 0);
        verify(leader, times(2)).enableActions();
        assertFalse(drop.isPickedUp());

        var trigger = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).registerOverallAction(eq(room.getId()), trigger.capture(), eq(5000L));
        trigger.getValue().run();
        verify(chest).hitReactor(client);
        assertTrue(drop.isPickedUp());
    }

    @Test
    void zakumOrePickupReplacesAnInFlightCrateWalk() {
        MapleMap map = room(280011005);
        place(member, map);
        when(member.getPosition()).thenReturn(new Point());
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getLeader()).thenReturn(leader);
        int crateId = ZakumPqData.CRATES[0], oid = 42;
        Reactor crate = orbisReactor(map, crateId, oid, 300);
        when(crate.isActive()).thenReturn(true);
        when(map.getReactorsByIdRange(crateId, crateId)).thenReturn(List.of(crate));
        Point orePosition = new Point(-300, 0);
        MapItem ore = new MapItem(new Item(ZakumPqData.FIRE_ORE, (short) 0, (short) 1),
                orePosition, mock(Reactor.class), member, null, (byte) 2, false);
        when(map.getMapObjectsInRange(any(), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(ore)));
        PqActions.armReactorBeat(member, oid);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class)) {
            Point cratePosition = crate.getPosition();
            movement.when(() -> GCMovement.isMoving(member)).thenReturn(true);
            movement.when(() -> GCMovement.moveTargetOf(member)).thenReturn(cratePosition);
            movement.when(() -> GCMovement.canPathTo(member, orePosition.x, orePosition.y)).thenReturn(true);
            bot("zakum").workStage();
            movement.verify(() -> GCMovement.move(eq(member), eq(orePosition.x), eq(orePosition.y), any(), any()));
            assertFalse(PqActions.reactorBeatArmed(member));
        } finally {
            PqActions.clearReactorBeat(BOT_ID);
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @Test
    void aQuietHuntYieldsToOtherWalksAndToMonstersEvenWhenTheyAreOutOfReach() {
        MapleMap room = room(KERNING_1);
        place(member, room);
        when(member.getPosition()).thenReturn(new Point());
        PartyQuestBot bot = shell();
        bot.setRunning(true);
        var chat = spy(new PqStageChat());
        try (var movement = mockStatic(GCMovement.class); var attacks = mockStatic(BotAttackDriver.class);
             var speech = mockStatic(SocialCommands.class)) {
            movement.when(() -> GCMovement.isMapObserved(room)).thenReturn(true);
            PqActions.seekAndAttack(member, true);
            assertTrue(PqActions.idleWhileWaiting(bot, room, chat));
            movement.verify(() -> GCMovement.turnAround(member), never());

            movement.when(GCMovement::movementNowMs).thenReturn(6_000L);
            PqActions.seekAndAttack(member, true);
            assertTrue(PqActions.idleWhileWaiting(bot, room, chat));
            movement.verify(() -> GCMovement.turnAround(member)); // no ledge to walk on
            verify(chat).maybeWaitLine(bot, room, "pq.wait.monster");

            movement.when(GCMovement::movementNowMs).thenReturn(25_999L);
            assertFalse(chat.roll(1), "the waiting line also quiets ordinary quest chatter");
            movement.when(GCMovement::movementNowMs).thenReturn(36_000L);
            assertTrue(chat.roll(1));

            movement.when(() -> GCMovement.isMoving(member)).thenReturn(true);
            PqActions.seekAndAttack(member, true);
            assertFalse(PqActions.idleWhileWaiting(bot, room, chat));
            movement.when(() -> GCMovement.isMoving(member)).thenReturn(false);
            Monster mob = mock(Monster.class);
            when(mob.isAlive()).thenReturn(true);
            when(mob.getPosition()).thenReturn(new Point(0, -500));
            when(room.getAllMonsters()).thenReturn(List.of(mob));
            PqActions.seekAndAttack(member, true);
            assertFalse(PqActions.idleWhileWaiting(bot, room, chat));
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @Test
    void orbisWaitsForTheMusicBoxButResumesWorkAsSoonAsABoxIsAvailable() throws Exception {
        MapleMap music = room(OrbisPqData.STAGE_MUSIC);
        place(member, music);
        place(leader, music);
        when(member.getPosition()).thenReturn(new Point());
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("statusStg3")).thenReturn(-1);
        OPQOrchestrator run = orbisRun();
        var context = mock(OPQSharedContext.class, org.mockito.AdditionalAnswers.delegatesTo(run.getSharedContext()));
        doReturn(context).when(run).getSharedContext();
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call ->
                     "bind".equals(call.getMethod().getName()) ? run : call.callRealMethod());
             var movement = mockStatic(GCMovement.class);
             var ticks = mockStatic(BotTickService.class);
             var speech = mockStatic(SocialCommands.class)) {
            movement.when(() -> GCMovement.isMapObserved(music)).thenReturn(true);
            Reactor blocked = orbisReactor(music, 2002007, 100, 150);
            when(music.getAllReactors()).thenReturn(List.of(blocked));
            movement.<Predicate<Point>>when(() -> GCMovement.reachableFrom(member)).thenReturn(point -> point.x == 300);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.STAGE_2_NAVIGATE);
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_2_WAIT, bot.getOPQBotState());
            assertNull(context.getMyBoxAssignment(BOT_ID));
            ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), longThat(ms -> ms >= 1_000 && ms <= 2_000)));
            // Every bot can finish its assignment before the music box accepts a record.
            when(context.isStage2Complete()).thenReturn(true);
            movement.when(GCMovement::movementNowMs).thenReturn(6_000L);
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_2_WAIT, bot.getOPQBotState());
            movement.verify(() -> GCMovement.turnAround(member));

            Reactor box = orbisReactor(music, 2002004, 101, 300);
            when(music.getAllReactors()).thenReturn(List.of(blocked, box));
            movement.when(GCMovement::movementNowMs).thenReturn(7_700L);
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_2_HIT_BOX, bot.getOPQBotState());
            movement.verify(() -> GCMovement.move(eq(member), eq(300), eq(0), any(), any()));
            movement.verify(() -> GCMovement.turnAround(member), times(1));
        } finally {
            PqActions.clearReactorBeat(BOT_ID);
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @Test
    void anIdleRoomWithoutAGestureRechecksForWorkButLeavesAnActiveWalkAlone() {
        MapleMap room = room(KERNING_1);
        place(member, room);
        PartyQuestBot bot = shell();
        bot.setRunning(true);
        try (var movement = mockStatic(GCMovement.class); var ticks = mockStatic(BotTickService.class)) {
            bot.tickPartyQuest();
            ticks.verifyNoInteractions(); // unobserved rooms keep their normal cadence
            movement.when(() -> GCMovement.isMapObserved(room)).thenReturn(true);
            bot.tickPartyQuest();
            ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), longThat(ms -> ms >= 1_000 && ms <= 2_000)));

            ticks.clearInvocations();
            movement.when(() -> GCMovement.isMoving(member)).thenReturn(true);
            movement.when(() -> GCMovement.hasMoveTarget(member)).thenReturn(true);
            bot.tickPartyQuest();
            ticks.verifyNoInteractions();
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @Test
    void walkingToTheDoorOwnsTheTickButAScriptRefusalReturnsItToStageWork() {
        MapleMap here = room(KERNING_1);
        place(member, here);
        place(leader, room(KERNING_1 + 1));
        Portal door = door(here, "next00", KERNING_1 + 1);
        PartyQuestBot bot = shell();
        try (var actions = mockStatic(PqActions.class); var movement = mockStatic(GCMovement.class)) {
            movement.when(() -> GCMovement.hasMoveTarget(member)).thenReturn(true);
            bot.tickPartyQuest();
            assertEquals(0, stageTicks, "a wait or delivery in the old room must not overwrite the door walk");

            actions.when(() -> PqActions.walkToPortal(member, door)).thenReturn(true);
            bot.tickPartyQuest(); // entry did not change the map
            actions.verify(() -> PqActions.enterPortal(member, door));
            assertEquals(1, stageTicks, "a refused gate must not disable the work that opens it");
        }
    }

    @Test
    void catchesUpAcrossTwoGatedDoorsWithoutRunningWorkInEitherOldRoom() {
        MapleMap first = room(KERNING_1);
        MapleMap second = room(KERNING_1 + 1);
        MapleMap third = room(KERNING_1 + 2);
        place(member, first);
        place(leader, third);
        Portal firstDoor = door(first, "next00", second.getId());
        Portal secondDoor = door(second, "next00", third.getId());
        PartyQuestBot bot = shell();
        try (var actions = mockStatic(PqActions.class); var movement = mockStatic(GCMovement.class)) {
            actions.when(() -> PqActions.walkToPortal(eq(member), any(Portal.class))).thenReturn(true);
            actions.when(() -> PqActions.enterPortal(member, firstDoor)).thenAnswer(call -> {
                place(member, second);
                return null;
            });
            actions.when(() -> PqActions.enterPortal(member, secondDoor)).thenAnswer(call -> {
                place(member, third);
                return null;
            });
            bot.tickPartyQuest();
            assertSame(third, member.getMap());
            assertEquals(0, stageTicks);
        }
    }

    @ParameterizedTest
    @CsvSource({"6,true", "7,false"})
    void magatiaSubmitsTheLastDoseButDoesNotFeedAnAlreadyCompletedBeaker(byte state, boolean needsDose) {
        MapleMap beakers = room(MagatiaPqData.BEAKER_ROOM_A);
        place(member, beakers);
        when(member.getEventInstance()).thenReturn(instance);
        Reactor beaker = mock(Reactor.class);
        when(beaker.getId()).thenReturn(2618000);
        when(beaker.getObjectId()).thenReturn(101);
        when(beaker.isAlive()).thenReturn(true);
        when(beaker.getState()).thenReturn(state);
        when(beakers.getAllReactors()).thenReturn(List.of(beaker));
        try (var generation = mockStatic(BotGeneration.class); var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.feedReactor(member, 101, 4001132)).thenReturn(true);
            PartyQuestBot bot = new MagatiaPQBot(member);
            bot.workStage();
            actions.verify(() -> PqActions.feedReactor(member, 101, 4001132), times(needsDose ? 1 : 0));
        }
    }

    @ParameterizedTest
    @CsvSource({"HolidayPQ_1,889100000,21,30", "HolidayPQ_2,889100010,31,40", "HolidayPQ_3,889100020,41,50"})
    void holidayRecruitUsesItsOwnDifficulty(String event, int lobby, int minLevel, int maxLevel) {
        assertEquals(new PqRecruitPoints.Point(event, lobby, minLevel, maxLevel, 3, 6), PqRecruitPoints.byName(event));
        assertEquals(BotTypeManager.BotType.HOLIDAY_PQ_BOT, PqBotSpawner.botTypeFor(event));
        place(member, room(lobby));
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = new HolidayPQBot(member);
            assertEquals(event, bot.questName);
            assertEquals(lobby, bot.lobbyMapId());
            assertTrue(bot.isInsideQuest(lobby + 1));
            assertFalse(bot.isInsideQuest(lobby + 2));
        }
    }

    @Test
    void holidayBotOnlyCollectsRealVigorWhileTheSnowmanIsGrowing() {
        MapleMap defenseRoom = room(889100011);
        place(member, defenseRoom);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("statusStg1")).thenReturn(-1);
        int vigor = 4032094;
        Reactor collector = mock(Reactor.class);
        Point dropOrigin = new Point(-178, 32);
        when(collector.getPosition()).thenReturn(dropOrigin);
        when(defenseRoom.getReactorByName("snowmanCollector")).thenReturn(collector);
        try (var generation = mockStatic(BotGeneration.class);
             var actions = mockStatic(PqActions.class)) {
            PartyQuestBot bot = new HolidayPQBot(member);
            assertFalse(bot.fightsOnSweep());
            bot.workStage();
            actions.verify(() -> PqActions.waitNearStageNpc(member, 9105004));

            when(instance.getIntProperty("statusStg1")).thenReturn(0);
            when(instance.getIntProperty("snowmanLevel")).thenReturn(1);
            assertTrue(bot.fightsOnSweep());
            assertArrayEquals(new int[]{vigor}, bot.steppedOnLootIds());
            bot.workStage();
            actions.verify(() -> PqActions.approachRoomLoot(member, new int[]{vigor}));

            actions.when(() -> PqActions.countItem(member, vigor)).thenReturn(1);
            assertEquals(0, bot.steppedOnLootIds().length);
            bot.combatSweep(member);
            actions.verify(() -> PqActions.attack(member));
            actions.verify(() -> PqActions.seekAndAttack(eq(member), anyBoolean(), any()), never());
            bot.workStage();

            when(instance.getIntProperty("snowmanLevel")).thenReturn(5);
            assertFalse(bot.fightsOnSweep());
            bot.workStage();
            actions.verify(() -> PqActions.waitNearStageNpc(member, 9105004), times(2));

            when(instance.getIntProperty("statusStg1")).thenReturn(1);
            assertTrue(bot.fightsOnSweep());
            assertEquals(0, bot.steppedOnLootIds().length);
            bot.workStage();
            actions.verify(() -> PqActions.feedReactorStep(member, collector, vigor, dropOrigin));

            when(instance.isEventCleared()).thenReturn(true);
            assertFalse(bot.fightsOnSweep());
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "true,true"})
    void holidayFollowsTheLeaderThroughThePublicExitBeforeReturningToTheLobby(
            boolean teammateStillInside, boolean leaderAlreadyHome) {
        MapleMap fight = room(889100011);
        MapleMap exit = room(889100012);
        MapleMap lobby = room(889100010);
        when(exit.getEventInstance()).thenReturn(null);
        when(lobby.getEventInstance()).thenReturn(null);
        Portal spawn = mock(Portal.class);
        when(exit.getPortal(0)).thenReturn(spawn);
        Portal out = door(exit, "st01", 999999999);
        when(out.getPosition()).thenReturn(new Point(281, 151));
        place(member, fight);
        place(leader, fight);
        Character teammate = mock(Character.class);
        if (teammateStillInside) {
            when(teammate.getId()).thenReturn(124);
            place(teammate, fight);
            var roster = List.of(party.getLeader(), partyEntry(teammate));
            when(party.getMembers()).thenReturn(roster);
        }
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.isEventCleared()).thenReturn(true);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            warps.when(() -> WarpCommands.mapForBot(member, 889100012)).thenReturn(exit);
            PartyQuestBot bot = new HolidayPQBot(member);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitNearStageNpc(member, 9105004));

            place(leader, leaderAlreadyHome ? lobby : exit);
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(member, exit, spawn));
            place(member, exit);
            when(member.getEventInstance()).thenReturn(null);
            if (teammateStillInside) place(teammate, exit);
            if (!leaderAlreadyHome) {
                bot.tickPartyQuest();
                actions.verify(() -> PqActions.waitAtPuzzlePost(member, out.getPosition()));
                actions.verify(() -> PqActions.walkThroughPortal(member, out), never());
                place(leader, lobby);
            }

            bot.tickPartyQuest();
            actions.verify(() -> PqActions.walkThroughPortal(member, out));
            warps.verify(() -> WarpCommands.mapForBot(member, 889100010), never());
        }
    }

    @Test
    void holidayRetriesAnAbandonedWalkToTheSnowman() {
        MapleMap defenseRoom = room(889100011);
        place(member, defenseRoom);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("statusStg1")).thenReturn(0);
        when(instance.getIntProperty("snowmanLevel")).thenReturn(1);
        int vigor = 4032094;
        int oid = 101;
        Reactor collector = mock(Reactor.class);
        Point origin = new Point(-178, 32);
        when(collector.getPosition()).thenReturn(origin);
        when(collector.getObjectId()).thenReturn(oid);
        when(defenseRoom.getReactorByName("snowmanCollector")).thenReturn(collector);
        try (var generation = mockStatic(BotGeneration.class);
             var actions = mockStatic(PqActions.class)) {
            PartyQuestBot bot = new HolidayPQBot(member);
            actions.when(() -> PqActions.countItem(member, vigor)).thenReturn(1);
            actions.when(() -> PqActions.reactorApproachDeferred(member, oid)).thenReturn(false, true, false);
            actions.when(() -> PqActions.feedReactorStep(member, collector, vigor, origin))
                    .thenReturn(PqActions.FeedResult.STUCK, PqActions.FeedResult.WORKING);

            bot.workStage();
            actions.verify(() -> PqActions.deferReactorApproach(member, oid));
            bot.workStage();
            actions.verify(() -> PqActions.feedReactorStep(member, collector, vigor, origin));
            bot.workStage();
            actions.verify(() -> PqActions.feedReactorStep(member, collector, vigor, origin), times(2));
        }
    }

    @Test
    void orbisLoungePicksUpTheLastFragmentBeforeReportingThatTheRoomIsDone() {
        MapleMap boxes = room(920010604);
        place(member, boxes);
        Point besideFragment = new Point(40, 0);
        int piece = OrbisPqData.STATUE_PIECE_5;
        when(member.getPosition()).thenReturn(new Point());
        MapItem fragment = mock(MapItem.class);
        when(fragment.getItem()).thenReturn(new Item(piece, (short) 0, (short) 1));
        when(fragment.getItemId()).thenReturn(piece);
        when(fragment.getPosition()).thenReturn(besideFragment);
        when(fragment.getOwnerId()).thenReturn(BOT_ID);
        when(boxes.getMapObjectsInRange(any(), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(fragment)));
        doAnswer(call -> {
            when(fragment.isPickedUp()).thenReturn(true);
            when(member.getItemQuantity(piece, false)).thenReturn(1);
            return null;
        }).when(member).pickupItem(fragment);

        try (var movement = mockStatic(GCMovement.class)) {
            assertFalse(OrbisStages.gatherLounge(member));
            verify(member).pickupItem(fragment);
            assertTrue(OrbisStages.gatherLounge(member));
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @Test
    void orbisKeepsTheLoungeExitWalkAndDeliversTheCollectedQuotaInTheHall() {
        MapleMap boxes = room(920010604);
        MapleMap lounge = room(OrbisPqData.STAGE_LOUNGE);
        Portal exit = door(boxes, "out00", OrbisPqData.STAGE_LOUNGE);
        place(member, boxes);
        place(leader, lounge);
        when(member.getEventInstance()).thenReturn(instance);
        when(member.getPosition()).thenReturn(new Point());
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        int piece = OrbisPqData.STATUE_PIECE_5;
        var now = new AtomicLong();
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            for (String key : List.of("statusStg1", "statusStg2", "statusStg3", "statusStg4")) {
                actions.when(() -> PqActions.readEimInt(member, key, -1)).thenReturn(1);
            }
            actions.when(() -> PqActions.needsHuntForLeader(member, piece, OrbisPqData.LOUNGE_COUNT))
                    .thenReturn(true);
            movement.when(GCMovement::movementNowMs).thenAnswer(call -> now.get());
            actions.when(() -> PqActions.collectPartyQuestLoot(member, new int[]{piece}))
                    .thenReturn(PqActions.LootBeat.NONE, PqActions.LootBeat.COLLECTING, PqActions.LootBeat.NONE);
            actions.when(() -> PqActions.walkThroughPortal(member, exit)).thenAnswer(call -> null)
                    .thenAnswer(call -> { place(member, lounge); return null; });

            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            bot.updateState();
            now.set(500);
            bot.updateState(); // the last reactor's fragment appeared after the room first looked empty
            now.set(1_000);
            bot.updateState();
            actions.verify(() -> PqActions.walkThroughPortal(member, exit), never());
            now.set(2_000);
            bot.updateState();
            assertSame(boxes, member.getMap());
            bot.updateState();
            assertSame(lounge, member.getMap());
            actions.verify(() -> PqActions.collectPartyQuestLoot(member, new int[]{piece}), times(4));
            actions.when(() -> PqActions.needsHuntForLeader(member, piece, OrbisPqData.LOUNGE_COUNT))
                    .thenReturn(false);
            bot.updateState();
            actions.verify(() -> PqActions.deliverAndWait(member, piece, OrbisPqData.EAK));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void orbisSharesWrongGuessesButKeepsFailedWalksLocal(boolean wrongGuess) {
        MapleMap hall = room(OrbisPqData.STAGE_LOUNGE);
        Point start = new Point(-42, -1265);
        Point fail = new Point(-163, -1267);
        Point firstStep = new Point(-191, -1458);
        Point nextStep = new Point(-90, -1459);
        Point success = new Point(108, -1829);
        Point middle = new Point(-47, -1829);
        Point top = new Point(-43, -2331);
        Portal room302 = door(hall, "in01", 920010602);
        Portal room303 = door(hall, "in02", 920010603);
        Portal first = door(hall, "r4rp11", 999999999);
        Portal next = door(hall, "r4rp12", 999999999);
        when(first.getId()).thenReturn(11);
        when(next.getId()).thenReturn(12);
        when(door(hall, "fail", 999999999).getPosition()).thenReturn(fail);
        when(door(hall, "success", 999999999).getPosition()).thenReturn(success);
        when(door(hall, "r4rp20", 999999999).getPosition()).thenReturn(new Point(89, -1637));
        Character peer = mock(Character.class);
        when(peer.getId()).thenReturn(BOT_ID + 1);
        when(peer.getHp()).thenReturn(100);
        when(peer.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        for (Character chr : List.of(member, peer)) {
            place(chr, hall);
            when(chr.getParty()).thenReturn(party);
            when(chr.getEventInstance()).thenReturn(instance);
            when(chr.getPosition()).thenReturn(start);
        }
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            for (String key : List.of("statusStg1", "statusStg2", "statusStg3", "statusStg4")) {
                actions.when(() -> PqActions.readEimInt(any(), eq(key), eq(-1))).thenReturn(1);
            }
            actions.when(() -> PqActions.needsHuntForLeader(any(), eq(OrbisPqData.STATUE_PIECE_5),
                    eq(OrbisPqData.LOUNGE_COUNT))).thenReturn(true);
            movement.when(() -> GCMovement.isSettled(any())).thenReturn(true);
            movement.when(() -> GCMovement.portalApproachPoint(hall, room302)).thenReturn(middle);
            movement.when(() -> GCMovement.portalApproachPoint(hall, room303)).thenReturn(top);
            movement.when(() -> GCMovement.portalApproachPoint(hall, first)).thenReturn(firstStep);
            movement.when(() -> GCMovement.portalApproachPoint(hall, next)).thenReturn(nextStep);
            movement.when(() -> GCMovement.reachableFrom(any()))
                    .thenReturn((Predicate<Point>) p -> firstStep.equals(p) || nextStep.equals(p));
            movement.when(() -> GCMovement.canPathBetween(member, success, middle)).thenReturn(true);
            movement.when(() -> GCMovement.withinArrivalBox(any(), any())).thenCallRealMethod();
            actions.when(() -> PqActions.walkToPortal(eq(member), eq(first), any())).thenAnswer(call -> {
                if (!wrongGuess) call.<Runnable>getArgument(2).run();
                return wrongGuess;
            });
            actions.when(() -> PqActions.enterPortal(member, first)).thenAnswer(call -> {
                when(member.getPosition()).thenReturn(fail);
                return null;
            });
            OPQBot scout = new OPQBot(member);
            scout.setRunning(true);
            scout.setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            scout.updateState();
            scout.updateState();
            actions.verify(() -> PqActions.walkToPortal(eq(member), eq(first), any()));
            actions.verify(() -> PqActions.walkToPortal(eq(member), eq(next), any()));

            OPQBot teammate = new OPQBot(peer);
            teammate.setRunning(true);
            teammate.setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            // Reaching the first row alone is not enough to help in either upper room.
            teammate.updateState();
            actions.verify(() -> PqActions.walkToPortal(eq(peer), any(), any()), never());
            movement.when(() -> GCMovement.canPathBetween(peer, success, middle)).thenReturn(true);
            // The walk may finish after another bot has taken over the stopped scout's room.
            actions.when(() -> PqActions.walkToPortal(eq(member), eq(next), any())).thenAnswer(call -> {
                scout.setRunning(false);
                teammate.updateState();
                return true;
            });
            scout.updateState();
            actions.verify(() -> PqActions.enterPortal(member, next), never());
            actions.verify(() -> PqActions.walkToPortal(eq(peer), eq(wrongGuess ? next : first), any()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void orbisTries303After302FailsAndHelpsIn304IfBothFail(boolean canReach303) {
        MapleMap hall = room(OrbisPqData.STAGE_LOUNGE);
        Point success = new Point(108, -1829);
        Point middle = new Point(-47, -1829);
        Point top = new Point(-43, -2331);
        Point bottom = new Point(-44, -381);
        Portal room302 = door(hall, "in01", 920010602);
        Portal room303 = door(hall, "in02", 920010603);
        Portal room304 = door(hall, "in03", 920010604);
        when(room302.getId()).thenReturn(4);
        when(room303.getId()).thenReturn(5);
        when(room304.getId()).thenReturn(6);
        when(door(hall, "success", 999999999).getPosition()).thenReturn(success);
        when(door(hall, "r4rp20", 999999999).getPosition()).thenReturn(new Point(89, -1637));
        Character peer = mock(Character.class);
        when(peer.getId()).thenReturn(BOT_ID + 1);
        when(peer.getHp()).thenReturn(100);
        when(peer.getParty()).thenReturn(party);
        when(peer.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        when(peer.getPosition()).thenReturn(new Point(97, -728));
        when(member.getPosition()).thenReturn(success);
        for (Character chr : List.of(member, peer)) {
            place(chr, hall);
            when(chr.getEventInstance()).thenReturn(instance);
        }
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            for (String key : List.of("statusStg1", "statusStg2", "statusStg3", "statusStg4")) {
                actions.when(() -> PqActions.readEimInt(any(), eq(key), eq(-1))).thenReturn(1);
            }
            actions.when(() -> PqActions.needsHuntForLeader(any(), eq(OrbisPqData.STATUE_PIECE_5),
                    eq(OrbisPqData.LOUNGE_COUNT))).thenReturn(true);
            movement.when(() -> GCMovement.isSettled(any())).thenReturn(true);
            movement.when(() -> GCMovement.portalApproachPoint(hall, room302)).thenReturn(middle);
            movement.when(() -> GCMovement.portalApproachPoint(hall, room303)).thenReturn(top);
            movement.when(() -> GCMovement.portalApproachPoint(hall, room304)).thenReturn(bottom);
            movement.<Predicate<Point>>when(() -> GCMovement.reachableFrom(peer)).thenReturn(bottom::equals);
            movement.<Predicate<Point>>when(() -> GCMovement.reachableFrom(member))
                    .thenReturn(p -> !top.equals(p) || canReach303);
            actions.when(() -> PqActions.walkToPortal(eq(member), eq(room302), any())).thenAnswer(call -> {
                call.<Runnable>getArgument(2).run();
                return false;
            });
            var helper = new OPQBot(peer);
            helper.setRunning(true);
            helper.setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            helper.updateState();
            actions.verify(() -> PqActions.walkToPortal(eq(peer), eq(room304), any()));
            var bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            bot.updateState();
            actions.verify(() -> PqActions.walkToPortal(eq(member), eq(room302), any()));
            bot.updateState();
            bot.updateState();
            actions.verify(() -> PqActions.walkToPortal(eq(member), eq(canReach303 ? room303 : room304), any()),
                    atLeastOnce());
            actions.verify(() -> PqActions.deliverAndWait(eq(member), anyInt(), anyInt()), never());
        }
    }

    @Test
    void orbisDoesNotClimbBackToAnUnreachableSecondRowAfterFallingBack() {
        MapleMap hall = room(OrbisPqData.STAGE_LOUNGE);
        Point secondRow = new Point(89, -1637);
        Point firstStep = new Point(-191, -1458);
        Point success = new Point(108, -1829);
        Point middle = new Point(-47, -1829);
        Portal room302 = door(hall, "in01", 920010602);
        Portal first = door(hall, "r4rp11", 999999999);
        when(door(hall, "success", 999999999).getPosition()).thenReturn(success);
        when(door(hall, "r4rp20", 999999999).getPosition()).thenReturn(secondRow);
        place(member, hall);
        when(member.getEventInstance()).thenReturn(instance);
        when(member.getPosition()).thenReturn(secondRow);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            for (String key : List.of("statusStg1", "statusStg2", "statusStg3", "statusStg4")) {
                actions.when(() -> PqActions.readEimInt(member, key, -1)).thenReturn(1);
            }
            int piece = OrbisPqData.STATUE_PIECE_5;
            actions.when(() -> PqActions.needsHuntForLeader(member, piece, OrbisPqData.LOUNGE_COUNT))
                    .thenReturn(true);
            movement.when(() -> GCMovement.isSettled(member)).thenReturn(true);
            movement.when(() -> GCMovement.portalApproachPoint(hall, room302)).thenReturn(middle);
            movement.when(() -> GCMovement.portalApproachPoint(hall, first)).thenReturn(firstStep);
            movement.when(() -> GCMovement.reachableFrom(member)).thenReturn((Predicate<Point>) firstStep::equals);
            movement.when(() -> GCMovement.canPathBetween(member, success, middle)).thenReturn(true);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.MIDDLE_STAGE);
            bot.updateState();
            when(member.getPosition()).thenReturn(new Point(97, -728));
            bot.updateState();
            actions.verify(() -> PqActions.deliverAndWait(member, piece, OrbisPqData.EAK), times(2));
            actions.verify(() -> PqActions.walkToPortal(eq(member), eq(first), any()), never());
        }
    }

    @Test
    void orbisLoungeBoxRoomSplitsItsReactorBoxesBetweenBots() {
        MapleMap boxes = room(OrbisPqData.LOUNGE_BOX_ROOM);
        Character peer = mock(Character.class);
        when(peer.getId()).thenReturn(BOT_ID + 1);
        when(peer.getHp()).thenReturn(100);
        when(peer.getParty()).thenReturn(party);
        when(peer.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        place(member, boxes);
        place(peer, boxes);
        when(member.getPosition()).thenReturn(new Point());
        when(peer.getPosition()).thenReturn(new Point());
        var members = List.of(partyEntry(member), partyEntry(peer));
        when(party.getMembers()).thenReturn(members);
        Reactor left = orbisReactor(boxes, OrbisPqData.LOUNGE_REACTOR, 41, 10);
        Reactor right = orbisReactor(boxes, OrbisPqData.LOUNGE_REACTOR, 42, 800);
        when(left.getPosition()).thenReturn(new Point(10, -100));
        when(right.getPosition()).thenReturn(new Point(800, -100));
        when(boxes.getReactorsByIdRange(OrbisPqData.LOUNGE_REACTOR, OrbisPqData.LOUNGE_REACTOR))
                .thenReturn(List.of(left, right));
        try (var bots = mockStatic(CharacterStorage.class); var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class)) {
            var first = new OPQBot(member);
            var second = new OPQBot(peer);
            first.setRunning(true);
            second.setRunning(true);
            bots.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(first);
            bots.when(() -> CharacterStorage.getBotById(BOT_ID + 1)).thenReturn(second);
            movement.<Predicate<Point>>when(() -> GCMovement.reachableFrom(any())).thenReturn(point -> true);
            movement.when(() -> GCMovement.groundPointBelow(eq(boxes), anyInt(), anyInt()))
                    .thenAnswer(call -> new Point(call.getArgument(1), -100));
            assertFalse(OrbisStages.gatherLounge(member));
            assertFalse(OrbisStages.gatherLounge(peer));
            movement.verify(() -> GCMovement.move(eq(member), eq(10), eq(-100), any(), any()));
            movement.verify(() -> GCMovement.move(eq(peer), eq(800), eq(-100), any(), any()));
        } finally {
            for (int id : new int[]{BOT_ID, BOT_ID + 1}) {
                PqActions.clearReactorBeat(id);
                PqActions.clearSeekState(id);
            }
        }
    }

    @Test
    void orbisWalkwayPicksUpAndKeepsSwingingOnTheCombatBeat() {
        MapleMap walkway = room(OrbisPqData.STAGE_WALKWAY);
        place(member, walkway);
        place(leader, walkway);
        when(member.getEventInstance()).thenReturn(instance);
        when(member.getPosition()).thenReturn(new Point());
        when(instance.getLeader()).thenReturn(leader);
        when(instance.getPlayers()).thenReturn(List.of(member, leader));
        int piece = OrbisPqData.STATUE_PIECE_1;
        when(leader.getItemQuantity(piece, false)).thenReturn(OrbisPqData.WALKWAY_COUNT - 1);
        MapItem fragment = mock(MapItem.class);
        when(fragment.getItem()).thenReturn(new Item(piece, (short) 0, (short) 1));
        when(fragment.getItemId()).thenReturn(piece);
        when(fragment.getPosition()).thenReturn(new Point(40, 0));
        when(fragment.getOwnerId()).thenReturn(BOT_ID);
        when(walkway.getMapObjectsInRange(any(), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(fragment)));
        doAnswer(call -> {
            when(fragment.isPickedUp()).thenReturn(true);
            when(member.getItemQuantity(piece, false)).thenReturn(1);
            return null;
        }).when(member).pickupItem(fragment);

        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var attacks = mockStatic(BotAttackDriver.class)) {
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.grindTick(); // No stage tick needed to start taking the post-kill drops.
            verify(member).pickupItem(fragment);
            attacks.verify(() -> BotAttackDriver.botAttack(member));

            bot.grindTick(); // The party has all 30 now, even before Eak's clear flag changes.
            attacks.verify(() -> BotAttackDriver.botAttack(member), times(1));
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @Test
    void orbisWalkwayDeliversItsFragmentsThenFightsInStorageBeforeTheLeader() {
        MapleMap walkway = room(OrbisPqData.STAGE_WALKWAY);
        MapleMap tower = room(OrbisPqData.TOWER_MAP);
        MapleMap storage = room(OrbisPqData.STAGE_STORAGE);
        place(member, walkway);
        place(leader, walkway);
        Portal exit = door(walkway, "st00", 999999999);
        Portal entrance = door(tower, "in01", 999999999);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.partyLeader(member)).thenReturn(leader);
            actions.when(() -> PqActions.walkThroughPortal(member, exit)).thenAnswer(call -> {
                place(member, tower);
                return null;
            });
            actions.when(() -> PqActions.walkThroughPortal(member, entrance)).thenAnswer(call -> {
                place(member, storage);
                return null;
            });
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            actions.verify(() -> PqActions.deliverAndWait(member, OrbisPqData.STATUE_PIECE_1, OrbisPqData.EAK));
            assertSame(walkway, member.getMap());

            actions.when(() -> PqActions.readEimInt(member, "statusStg1", -1)).thenReturn(1);
            bot.updateState();
            assertSame(tower, member.getMap());
            bot.updateState();
            assertSame(storage, member.getMap());
            assertSame(walkway, leader.getMap());

            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            bot.updateState(); // An empty beat between storage waves is not a turn-in.
            actions.verify(() -> PqActions.waitNearStageNpc(member, OrbisPqData.EAK), never());
            bot.grindTick();
            actions.verify(() -> PqActions.seekAndAttack(member));
        }
    }

    private static void verifyMapChat(MapleMap room, String line) {
        var chat = ArgumentCaptor.forClass(Packet.class);
        verify(room).broadcastMessage(chat.capture());
        assertArrayEquals(PacketCreator.getChatText(BOT_ID, line, false, 0).getBytes(), chat.getValue().getBytes());
    }

    @Test
    void typedStageChatPublishesOnlyTheCompleteLineToMapChat() {
        MapleMap room = room(OrbisPqData.STAGE_CLOUDS);
        place(member, room);
        try (var helpers = mockStatic(BotHelpers.class)) {
            SocialCommands.BotChatbubbleTyping(member, "收齐了", 150);
        }

        var sent = ArgumentCaptor.forClass(Packet.class);
        verify(room, times(3)).broadcastMessage(sent.capture());
        var packets = sent.getAllValues();
        assertArrayEquals(PacketCreator.getChatText(BOT_ID, "收", false, 1).getBytes(), packets.get(0).getBytes());
        assertArrayEquals(PacketCreator.getChatText(BOT_ID, "收齐", false, 1).getBytes(), packets.get(1).getBytes());
        assertArrayEquals(PacketCreator.getChatText(BOT_ID, "收齐了", false, 0).getBytes(), packets.get(2).getBytes());
    }

    @Test
    void orbisPollsForASettlingCloudOnTheCombatCadenceAndReportsOnlyOnPickup() {
        MapleMap clouds = room(OrbisPqData.STAGE_CLOUDS);
        place(member, clouds);
        place(leader, clouds);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class);
             var ticker = mockStatic(BotTickService.class)) {
            actions.when(() -> PqActions.collectReactorLoot(member, new int[]{OrbisPqData.CLOUD_PIECE}))
                    .thenReturn(PqActions.LootBeat.COLLECTING, PqActions.LootBeat.PICKED_UP, PqActions.LootBeat.NONE);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.STAGE_1_LOOT);
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_1_LOOT, bot.getOPQBotState());
            ticker.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), eq(250L)));
            verify(clouds, never()).broadcastMessage(any(Packet.class));

            when(member.getItemQuantity(OrbisPqData.CLOUD_PIECE, false)).thenReturn(3);
            bot.updateState();
            verifyMapChat(clouds, BotMessages.get("opq.cloud_pieces", 3));

            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_1_NAVIGATE, bot.getOPQBotState());
            ticker.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), eq(0L)));
            verify(clouds).broadcastMessage(any(Packet.class));
        }
    }

    @ParameterizedTest
    @CsvSource({"2008003,4001044,-145,-830,-865,-789", "2008005,4001045,-134,-937,-985,-897",
            "2006001,4001055,-48,-916,-964,-897"})
    void orbisRecoversMisplacedPiecesFromTheLeaderOrThePlanter(
            int reactorId, int itemId, int x, int reactorY, int triggerY, int landingY) {
        MapleMap tower = room(OrbisPqData.TOWER_MAP);
        place(member, tower);
        place(leader, tower);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getLeader()).thenReturn(leader);
        when(instance.getIntProperty(anyString())).thenReturn(1);
        when(instance.getMapInstance(OrbisPqData.TOWER_MAP)).thenReturn(tower);
        Reactor fittedScar = mock(Reactor.class);
        when(fittedScar.getState()).thenReturn((byte) 1);
        for (int fittedId : List.of(2008000, 2008001, 2008002, 2008005)) {
            when(tower.getReactorById(fittedId)).thenReturn(fittedScar);
        }
        boolean finalPiece = reactorId == OrbisPqData.STATUE_BASE_REACTOR;
        Character dropper = finalPiece ? member : leader;
        Character other = finalPiece ? leader : member;
        if (finalPiece) {
            MapItem seed = new MapItem(new Item(OrbisPqData.PAPA_SEED, (short) 0, (short) 1), new Point(),
                    member, member, member.getClient(), (byte) 2, false);
            seed.setPickedUp(true);
            when(instance.getObjectProperty("solomapling.opq.papaSpringSeed")).thenReturn(seed);
        }
        when(instance.getIntProperty("statusStg7")).thenReturn(finalPiece ? 1 : -1);
        when(instance.getIntProperty("statusStg8")).thenReturn(-1);
        Reactor reactor = orbisReactor(tower, reactorId, 101, x);
        when(tower.getReactorById(reactorId)).thenReturn(reactor);
        Point center = new Point(x, reactorY);
        Point landing = new Point(x, landingY);
        Point wrongSpot = new Point(x + 200, triggerY - 30);
        Point start = new Point(x + 350, triggerY - 30);
        Rectangle trigger = new Rectangle(x - 40, triggerY, 80, 90);
        when(reactor.getPosition()).thenReturn(center);
        when(reactor.getReactorType()).thenReturn(100);
        when(reactor.getReactItem((byte) 0)).thenReturn(new Pair<>(itemId, 1));
        when(reactor.getArea()).thenReturn(trigger);
        when(tower.getAllReactors()).thenReturn(List.of(reactor));
        when(tower.getReactorsByIdRange(finalPiece ? reactorId : OrbisPqData.SCAR_FIRST,
                finalPiece ? reactorId : OrbisPqData.SCAR_LAST)).thenReturn(List.of(reactor));
        when(member.getPosition()).thenReturn(start);

        Item piece = new Item(itemId, (short) 0, (short) 1);
        MapItem offering = new MapItem(piece.copy(), landing, dropper, dropper, null, (byte) 2, !finalPiece);
        MapItem otherDrop = new MapItem(piece.copy(), start, other, other, null, (byte) 2, true);
        MapItem misplaced = new MapItem(piece.copy(), wrongSpot, dropper, dropper, null, (byte) 2, !finalPiece);
        var drops = new ArrayList<>(List.of(offering, otherDrop));
        var itemTypes = List.of(MapObjectType.ITEM);
        when(tower.getItems()).thenAnswer(call -> new ArrayList<>(drops));
        when(tower.getMapObjectsInRange(any(), anyDouble(), eq(itemTypes)))
                .thenAnswer(call -> new ArrayList<>(drops));
        when(tower.getMapObjectsInRect(trigger, itemTypes))
                .thenAnswer(call -> drops.stream().filter(drop -> trigger.contains(drop.getPosition())).toList());
        var quantity = new AtomicInteger();
        when(member.getInventory(InventoryType.ETC)).thenReturn(mock(Inventory.class));
        when(member.getItemQuantity(itemId, false)).thenAnswer(call -> quantity.get());
        doAnswer(call -> {
            misplaced.setPickedUp(true);
            drops.remove(misplaced);
            quantity.incrementAndGet();
            return null;
        }).when(member).pickupItem(misplaced);

        Point origin = new Point(x, triggerY + 85);
        when(tower.calcDropPos(origin, origin)).thenReturn(landing);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        var clock = new AtomicLong();
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var inventory = mockStatic(InventoryManipulator.class);
             var chat = mockStatic(SocialCommands.class)) {
            movement.when(GCMovement::movementNowMs).thenAnswer(call -> clock.get());
            movement.when(GCMovement::monotonicNowNanos).thenAnswer(call -> TimeUnit.MILLISECONDS.toNanos(clock.get()));
            movement.when(() -> GCMovement.canPathTo(eq(member), anyInt(), anyInt())).thenReturn(true);
            movement.when(() -> GCMovement.canPathBetween(member, wrongSpot, landing)).thenReturn(false);
            movement.when(() -> GCMovement.isSettled(member)).thenReturn(true);
            movement.when(() -> GCMovement.peekRegionIdAt(eq(tower), anyInt(), anyInt())).thenReturn(1);
            inventory.when(() -> InventoryManipulator.removeById(null, InventoryType.ETC, itemId, 1, true, false))
                    .thenAnswer(call -> { quantity.decrementAndGet(); return null; });
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            movement.verify(() -> GCMovement.move(eq(member), anyInt(), anyInt(), any(), any()), never());
            verify(member, never()).pickupItem(any());

            drops.remove(offering);
            drops.add(misplaced);
            when(member.getItemQuantity(4001048, false)).thenReturn(1);
            if (!finalPiece) {
                movement.when(() -> GCMovement.canPathBetween(member, wrongSpot, landing)).thenReturn(true);
                bot.updateState();
                movement.verify(() -> GCMovement.move(eq(member), anyInt(), anyInt(), any(), any()), never());
                verify(member, never()).pickupItem(misplaced);
                when(member.getItemQuantity(4001048, false)).thenReturn(0);
                movement.when(() -> GCMovement.canPathBetween(member, wrongSpot, landing)).thenReturn(false);
            }
            bot.updateState();
            movement.verify(() -> GCMovement.move(eq(member), anyInt(), anyInt(), any(), any()), never());
            movement.when(() -> GCMovement.canPathBetween(member, wrongSpot, landing)).thenReturn(true);
            bot.updateState();
            movement.verify(() -> GCMovement.move(eq(member), eq(wrongSpot.x), eq(wrongSpot.y), any(), any()));

            when(member.getPosition()).thenReturn(new Point(wrongSpot.x, wrongSpot.y + 30));
            movement.when(() -> GCMovement.moveTargetOf(member)).thenReturn(wrongSpot);
            bot.updateState();
            verify(member, never()).pickupItem(misplaced);
            movement.verify(() -> GCMovement.move(eq(member), eq(wrongSpot.x), eq(wrongSpot.y), any(), any()));

            when(member.getPosition()).thenReturn(wrongSpot);
            bot.updateState();
            verify(member).pickupItem(misplaced);
            chat.verify(() -> SocialCommands.BotSpeak(member, BotMessages.get("opq.statue_piece_recovered")));

            when(member.getPosition()).thenReturn(new Point(x + 70, landingY));
            when(tower.calcDropPos(origin, origin)).thenReturn(wrongSpot, landing);
            bot.updateState();
            assertEquals(1, quantity.get(), "keep the piece if the host would land it outside the trigger");
            bot.updateState();
            movement.verify(() -> GCMovement.move(eq(member), eq(landing.x), eq(landing.y), any(), any()));
            when(member.getPosition()).thenReturn(landing);
            clock.set(1_000);
            bot.updateState();
            assertEquals(0, quantity.get());
            verify(tower).spawnItemDrop(eq(member), eq(member),
                    argThat(item -> item.getItemId() == itemId && item.getQuantity() == 1),
                    eq(origin), eq(true), eq(false));
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @Test
    void consecutiveQuestActionsEachRequestAShortDeadline() {
        MapleMap room = room(OrbisPqData.STAGE_MUSIC);
        place(member, room);
        Reactor box = orbisReactor(room, 2002004, 101, 300);
        PartyQuestBot bot = shell();
        bot.setRunning(true);
        try (var storage = mockStatic(CharacterStorage.class); var ticks = mockStatic(BotTickService.class)) {
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(bot);
            PqActions.boxFinishedPullTick(member);
            PqActions.armReactorBeat(member, 101);
            when(box.isActive()).thenReturn(false); // a teammate broke the next box first
            assertFalse(PqActions.reactorBeatArmed(member));
            assertFalse(PqActions.reactorBeatArmed(member));
            ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), eq(500L)), times(2));
        } finally {
            PqActions.clearReactorBeat(BOT_ID);
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2000000, 4001132})
    void onlyTheBeakerIngredientWakesTheStageAfterAPetPickup(int itemId) {
        MapleMap room = room(MagatiaPqData.BEAKER_ROOM_A);
        place(member, room);
        MapItem drop = mock(MapItem.class);
        when(drop.getItemId()).thenReturn(itemId);
        when(member.getItemQuantity(itemId, false)).thenReturn(0, 1);
        try (var generation = mockStatic(BotGeneration.class);
             var storage = mockStatic(CharacterStorage.class);
             var ticks = mockStatic(BotTickService.class)) {
            PartyQuestBot bot = bot("magatia");
            bot.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(bot);
            PqActions.pickUpPetDrop(member, room, drop, 0);
            verify(member).pickupItem(drop, 0);
            if (itemId == 4001132) {
                ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), eq(1_000L)));
            } else {
                ticks.verifyNoInteractions();
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"ellin,930000500,4001163", "magatia,926110100,4001132",
            "horntail,240050101,4001088", "horntail,240050105,4001092", "zakum,280011005," + ZakumPqData.FIRE_ORE})
    void collectionQuestsSweepTheirStageItemsWithoutWaitingForTheStageTick(String type, int mapId, int itemId) {
        place(member, room(mapId));
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            actions.when(() -> PqActions.needsHuntForLeader(member, itemId, 1)).thenReturn(true);

            PartyQuestBot bot = bot(type);
            bot.setRunning(true);
            bot.grindTick();
            actions.verify(() -> PqActions.lootSteppedOn(member, new int[]{itemId}));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "920010000,2002001,STAGE_1_HIT_REACTOR,STAGE_1_LOOT",
            "920010400,2002004,STAGE_2_HIT_BOX,STAGE_2_LOOT"
    })
    void orbisSwingsOnTheFirstBeatAfterArrivalAndStopsAtTheTerminalFrame(
            int mapId, int reactorId, OPQBot.OPQBotState hitting, OPQBot.OPQBotState looting) throws Exception {
        MapleMap map = room(mapId);
        place(member, map);
        place(leader, map);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("statusStg3")).thenReturn(-1);

        // Two strikes remain. The host keeps the final WZ frame alive and of type 999.
        ReactorStats stats = new ReactorStats();
        stats.addState((byte) 2, 0, null, (byte) 3, -1, (byte) 0);
        stats.addState((byte) 3, 0, null, (byte) 4, -1, (byte) 0);
        stats.addState((byte) 4, 999, null, (byte) -1, 0, (byte) 0);
        Reactor reactor = new Reactor(stats, reactorId);
        int oid = 101;
        Point target = new Point(100, 125);
        Point floor = new Point(100, 180);
        reactor.setObjectId(oid);
        reactor.setState((byte) 2);
        reactor.setPosition(target);
        when(map.getAllReactors()).thenReturn(List.of(reactor));
        when(map.getReactorByOid(oid)).thenReturn(reactor);
        when(member.getPosition()).thenReturn(new Point(100, 0));

        OPQOrchestrator run = orbisRun();
        AtomicLong now = new AtomicLong(1_000);
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call ->
                     "bind".equals(call.getMethod().getName()) ? run : call.callRealMethod());
             var movement = mockStatic(GCMovement.class);
             var chat = mockStatic(SocialCommands.class);
             var swings = mockStatic(BotAttack.class);
             var ticker = mockStatic(BotTickService.class);
             var hits = mockStatic(CustomReactor.class)) {
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            movement.when(() -> GCMovement.isSettled(member)).thenReturn(true);
            movement.when(() -> GCMovement.groundPointBelow(map, target.x, target.y)).thenReturn(floor);
            movement.when(() -> GCMovement.nearestReachableGround(eq(member), any())).thenReturn(floor);
            movement.<Predicate<Point>>when(() -> GCMovement.reachableFrom(member)).thenReturn(point -> true);
            movement.when(() -> GCMovement.peekRegionIdAt(eq(map), anyInt(), anyInt())).thenReturn(1);
            movement.when(GCMovement::movementNowMs).thenAnswer(call -> now.get());
            swings.when(() -> BotAttack.basicSwing(member)).thenReturn(true);
            hits.when(() -> CustomReactor.hitReactorWithScript(map, oid, member)).thenAnswer(call -> {
                reactor.setState((byte) (reactor.getState() + 1));
                return null;
            });

            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            assertEquals(hitting, bot.getOPQBotState());
            bot.grindTick();
            hits.verifyNoInteractions();
            // Macro and sweep both aim for the floor, including when a walk needs reissuing.
            movement.verify(() -> GCMovement.move(eq(member), eq(floor.x), eq(floor.y), any(), any()), times(2));

            when(member.getPosition()).thenReturn(new Point(floor.x + 30, floor.y));
            bot.grindTick(); // no second macro tick after arrival
            assertEquals(3, reactor.getState());
            now.addAndGet(250);
            bot.grindTick();
            assertEquals(3, reactor.getState(), "arrival must not bypass swing cadence");
            now.addAndGet(750);
            bot.grindTick();
            ticker.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), eq(0L)));
            assertEquals(4, reactor.getState());
            assertTrue(reactor.isActive());
            assertFalse(PqActions.reactorBeatArmed(member));
            assertTrue(PqActions.findAllReactorOids(member, reactorId).isEmpty());
            now.addAndGet(1_000);
            bot.grindTick();
            hits.verify(() -> CustomReactor.hitReactorWithScript(map, oid, member), times(2));

            bot.updateState();
            assertEquals(looting, bot.getOPQBotState());
        } finally {
            PqActions.clearSeekState(BOT_ID);
            PqActions.clearReactorBeat(BOT_ID);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {OrbisPqData.STAGE_CLOUDS, OrbisPqData.STAGE_MUSIC})
    void orbisDoesNotArmTheSameReactorOidInAnotherInstanceDuringGraphWarmup(int mapId) throws Exception {
        MapleMap map = room(mapId);
        MapleMap replacement = room(mapId);
        EventInstanceManager nextRun = mock(EventInstanceManager.class);
        when(replacement.getEventInstance()).thenReturn(nextRun);
        place(member, map);
        place(leader, map);
        when(member.getPosition()).thenReturn(new Point());
        boolean music = mapId == OrbisPqData.STAGE_MUSIC;
        if (music) when(instance.getIntProperty("statusStg3")).thenReturn(-1);
        int oid = 101, reactorId = music ? OrbisPqData.MUSIC_BOX_FIRST : 2002001;
        Reactor reactor = orbisReactor(map, reactorId, oid, 150);
        when(map.getAllReactors()).thenReturn(List.of(reactor));
        orbisReactor(replacement, reactorId, oid, 250);

        OPQOrchestrator run = orbisRun();
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call ->
                     "bind".equals(call.getMethod().getName()) ? run : call.callRealMethod());
             var movement = mockStatic(GCMovement.class)) {
            if (music) {
                movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
                movement.when(() -> GCMovement.reachableFrom(member)).thenAnswer(call -> {
                    place(member, replacement);
                    return (Predicate<Point>) point -> true;
                });
            } else {
                movement.when(() -> GCMovement.ensureGraph(member)).thenAnswer(call -> {
                    place(member, replacement);
                    return true;
                });
            }
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();

            assertSame(replacement, member.getMap());
            assertFalse(PqActions.reactorBeatArmed(member));
            assertFalse(run.getSharedContext().isMyTaskComplete(BOT_ID));
            assertNull(run.getSharedContext().getMyBoxAssignment(BOT_ID));
            movement.verify(() -> GCMovement.move(eq(member), anyInt(), anyInt(), any(), any()), never());
        } finally {
            PqActions.clearSeekState(BOT_ID);
            PqActions.clearReactorBeat(BOT_ID);
        }
    }

    @ParameterizedTest
    @CsvSource({"true,HUNTER,51,50,0,1528,508", "false,FIGHTER,45,50,0,2896,918",
            "true,HUNTER,51,1000,60,1528,783"})
    void pqBotsSetJobAndLevelBasedHpBeforeEnablingMovement(
            boolean orbis, Job job, int level, int templateHp, int hyperBodyPct, int baseHp, int healedHp) {
        place(member, room(orbis ? OrbisPqData.STAGE_WALKWAY : LudiPqData.ENTRY_MAP));
        when(member.isAlive()).thenReturn(true);
        when(member.getJob()).thenReturn(job);
        when(member.getLevel()).thenReturn(level);
        when(member.getHp()).thenReturn(50);
        var pool = new AtomicInteger(templateHp);
        when(member.getMaxHp()).thenAnswer(call -> pool.get());
        when(member.getCurrentMaxHp()).thenAnswer(call -> pool.get() * (100 + hyperBodyPct) / 100);
        doAnswer(call -> { pool.set(call.getArgument(0)); return null; }).when(member).updateMaxHp(anyInt());

        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        GrindTickRegistry registry = mock(GrindTickRegistry.class);
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var ticker = mockStatic(BotTickService.class);
             var combat = mockStatic(GrindTickRegistry.class);
             var movement = mockStatic(GCMovement.class)) {
            combat.when(GrindTickRegistry::getInstance).thenReturn(registry);
            movement.when(() -> GCMovement.enable(member)).thenAnswer(call -> {
                assertEquals(baseHp, pool.get());
                verify(member).updateHp(healedHp);
                return null;
            });
            BotSM bot = orbis ? new OPQBot(member) : new LudiPQBot(member);
            bot.startScheduledTask(0);
            movement.verify(() -> GCMovement.enable(member));
        }
    }

    @Test
    void orbisRecoversDamageDuringLaterRoomWork() {
        MapleMap walkway = room(OrbisPqData.STAGE_WALKWAY);
        place(member, walkway);
        place(leader, walkway);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty(anyString())).thenReturn(-1);
        when(member.isAlive()).thenReturn(true);
        when(member.getJob()).thenReturn(Job.HUNTER);
        when(member.getLevel()).thenReturn(51);
        when(member.getMaxHp()).thenReturn(1_528);
        when(member.getCurrentMaxHp()).thenReturn(1_528);
        when(member.getHp()).thenReturn(100);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class)) {
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            verify(member).updateHp(558);
        }
    }

    @ParameterizedTest
    @CsvSource({"920010000,STAGE_1_NAVIGATE,STAGE_1_WAIT", "920010400,STAGE_2_NAVIGATE,STAGE_2_WAIT"})
    void orbisSharesAStalledReactorWithAnotherBotInsteadOfImmediatelyTakingItBack(
            int mapId, OPQBot.OPQBotState navigate, OPQBot.OPQBotState waiting) throws Exception {
        MapleMap map = room(mapId);
        place(member, map);
        place(leader, map);
        when(member.getPosition()).thenReturn(new Point());
        when(leader.getPosition()).thenReturn(new Point());
        when(member.getEventInstance()).thenReturn(instance);
        boolean cloud = mapId == 920010000;
        if (!cloud) when(instance.getIntProperty("statusStg3")).thenReturn(-1);
        Reactor selected = orbisReactor(map, cloud ? 2002001 : 2002004, 101, 50);
        Reactor alternate = orbisReactor(map, cloud ? 2002001 : 2002005, 102, 300);
        when(map.getAllReactors()).thenReturn(List.of(selected, alternate));
        if (!cloud) when(selected.getState()).thenReturn((byte) 1);

        OPQOrchestrator run = orbisRun();
        OPQSharedContext assignments = run.getSharedContext();
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call ->
                     "bind".equals(call.getMethod().getName()) ? run : call.callRealMethod());
             var actions = mockStatic(PqActions.class, call -> {
                 if ("approachReactor".equals(call.getMethod().getName())) {
                     return ((int) call.getArgument(2)) == 101 ? PqActions.Approach.STUCK : PqActions.Approach.TRAVELLING;
                 }
                 return call.callRealMethod();
             }); var chat = mockStatic(SocialCommands.class); var movement = mockStatic(GCMovement.class)) {
            movement.<Predicate<Point>>when(() -> GCMovement.reachableFrom(any())).thenReturn(point -> true);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(navigate);
            bot.updateState();
            actions.verify(() -> PqActions.deferReactorApproach(member, 101));
            assertNull(cloud ? assignments.getMyCloudAssignment(BOT_ID) : assignments.getMyBoxAssignment(BOT_ID));

            bot.setStateForDebug(waiting);
            bot.updateState();
            assertEquals(102, cloud ? assignments.getMyCloudAssignment(BOT_ID) : assignments.getMyBoxAssignment(BOT_ID));

            OPQBot other = mock(OPQBot.class);
            when(other.getChr()).thenReturn(leader);
            assertEquals(101, cloud ? run.assignCloudReactor(other) : run.assignBoxReactor(other));
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @ParameterizedTest
    @EnumSource(value = OPQBot.OPQBotState.class,
            names = {"STAGE_2_NAVIGATE", "STAGE_2_HIT_BOX", "STAGE_2_LOOT",
                    "STAGE_2_RETURN", "STAGE_2_DROP_ITEMS", "STAGE_2_WAIT"})
    void orbisStopsHuntingForRecordsOnceTheMusicIsPlaying(OPQBot.OPQBotState start) {
        MapleMap music = room(920010400);
        place(member, music);
        place(leader, music);
        when(member.getPosition()).thenReturn(new Point());
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("statusStg3")).thenReturn(0);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var chat = mockStatic(SocialCommands.class); var movement = mockStatic(GCMovement.class)) {
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(start);
            bot.updateState();

            assertEquals(OPQBot.OPQBotState.STAGE_2_WAIT, bot.getOPQBotState());
            verify(run, never()).assignBoxReactor(any());
            chat.verifyNoInteractions();
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @ParameterizedTest
    @EnumSource(value = OPQBot.OPQBotState.class, names = {"STAGE_2_NAVIGATE", "STAGE_2_WAIT"})
    void orbisCollectsAndDropsTheRecordAnotherPlayerAlreadyExposed(OPQBot.OPQBotState start) {
        MapleMap musicRoom = room(OrbisPqData.STAGE_MUSIC);
        place(member, musicRoom);
        place(leader, musicRoom);
        Point at = OPQConstants.STAGE_2_DROP_POS;
        when(member.getPosition()).thenReturn(at);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("statusStg3")).thenReturn(-1);
        Reactor music = mock(Reactor.class);
        int record = OrbisPqData.RECORD_LP_FIRST;
        when(musicRoom.getReactorByName("music")).thenReturn(music);
        when(music.isAlive()).thenReturn(true);
        when(music.getReactorType()).thenReturn(100);
        when(music.getReactItem((byte) 0)).thenReturn(new Pair<>(record, 1));
        var floorRecord = new MapItem(new Item(record, (short) 0, (short) 1),
                at, mock(Reactor.class), leader, null, (byte) 2, false);
        when(musicRoom.getMapObjectsInRange(any(), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenAnswer(call -> new ArrayList<>(List.of(floorRecord)));
        Client client = mock(Client.class);
        when(member.getClient()).thenReturn(client);
        when(client.getPlayer()).thenReturn(member);
        Inventory inventory = new Inventory(member, InventoryType.ETC, (byte) 24);
        when(member.getInventory(InventoryType.ETC)).thenReturn(inventory);
        when(member.getItemQuantity(record, false)).thenAnswer(call -> inventory.countById(record));
        doAnswer(call -> {
            inventory.addItem(floorRecord.getItem());
            floorRecord.setPickedUp(true);
            return null;
        }).when(member).pickupItem(floorRecord);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        var clock = new AtomicLong();
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class)) {
            movement.when(GCMovement::monotonicNowNanos).thenAnswer(call -> TimeUnit.MILLISECONDS.toNanos(clock.get()));
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(start);

            bot.updateState();
            verify(member).pickupItem(floorRecord);
            assertEquals(OPQBot.OPQBotState.STAGE_2_LOOT, bot.getOPQBotState());
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_2_RETURN, bot.getOPQBotState());
            verifyMapChat(musicRoom, BotMessages.get("opq.got_record"));
            verify(run, never()).assignBoxReactor(any());

            bot.updateState();
            clock.set(999);
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_2_DROP_ITEMS, bot.getOPQBotState());
            assertEquals(1, inventory.countById(record));
            verify(musicRoom, never()).spawnItemDrop(any(), any(), any(), any(), anyBoolean(), anyBoolean());

            clock.incrementAndGet();
            bot.updateState();
            assertEquals(0, inventory.countById(record));
            verify(musicRoom).spawnItemDrop(eq(member), eq(member),
                    argThat(item -> item.getItemId() == record && item.getQuantity() == 1),
                    eq(at), eq(true), eq(false));
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    private static OPQOrchestrator orbisRun() throws ReflectiveOperationException {
        // Keep the production assignment logic without starting the orchestrator's timer.
        var constructor = OPQOrchestrator.class.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        OPQOrchestrator run = spy((OPQOrchestrator) constructor.newInstance((Object) null));
        doNothing().when(run).mirrorPhase(any(), any());
        return run;
    }

    private static Reactor orbisReactor(MapleMap map, int dataId, int oid, int x) {
        Reactor reactor = mock(Reactor.class);
        when(reactor.getId()).thenReturn(dataId);
        when(reactor.getObjectId()).thenReturn(oid);
        when(reactor.isAlive()).thenReturn(true);
        when(reactor.isActive()).thenReturn(true);
        when(reactor.getPosition()).thenReturn(new Point(x, 0));
        when(map.getReactorByOid(oid)).thenReturn(reactor);
        return reactor;
    }

    private enum CloudOffering {
        NORMAL, LATE_CLOUD, BOT_LEAVES, BOT_DESPAWNS, INSTANCE_REPLACED, INSTANCE_DISPOSED, PLAYER_TAKES_PILE, SURPLUS
    }

    @ParameterizedTest
    @EnumSource(CloudOffering.class)
    void orbisCombinesTheCloudOfferingOnTheFloor(CloudOffering scenario) {
        int cloud = OrbisPqData.CLOUD_PIECE;
        short teammateQty = switch (scenario) {
            case LATE_CLOUD -> 12;
            case SURPLUS -> 15;
            default -> 13;
        };
        Point at = OrbisPqData.ALTAR_DROP;
        MapleMap room = room(OrbisPqData.STAGE_CLOUDS);
        Reactor altar = mock(Reactor.class);
        when(room.getReactorById(OrbisPqData.ALTAR_REACTOR)).thenReturn(altar);
        when(altar.getReactorType()).thenReturn(100);
        when(altar.getArea()).thenReturn(new Rectangle(at.x - 10, at.y - 10, 20, 20));
        when(room.calcDropPos(at, at)).thenReturn(at);
        List<MapItem> floor = new ArrayList<>();
        var oid = new AtomicInteger();
        when(room.getMapObjectsInRect(eq(altar.getArea()), eq(List.of(MapObjectType.ITEM))))
                .thenAnswer(call -> new ArrayList<>(floor));
        when(room.getMapObjectsInRange(any(Point.class), anyDouble(), eq(List.of(MapObjectType.ITEM))))
                .thenAnswer(call -> new ArrayList<>(floor));
        when(room.getMapObject(anyInt())).thenAnswer(call -> {
            int id = call.getArgument(0);
            return floor.stream().filter(pile -> pile.getObjectId() == id).findFirst().orElse(null);
        });
        doAnswer(call -> {
            MapItem pile = call.getArgument(1);
            pile.setPickedUp(true);
            assertTrue(floor.remove(pile));
            return null;
        }).when(room).pickItemDrop(any(), any(MapItem.class));
        doAnswer(call -> {
            Character owner = call.getArgument(1);
            MapItem pile = new MapItem(call.getArgument(2), at, call.getArgument(0), owner, owner.getClient(), (byte) 2, true);
            pile.setObjectId(oid.incrementAndGet());
            floor.add(pile);
            return null;
        }).when(room).spawnItemDrop(any(MapObject.class), any(Character.class), any(Item.class), eq(at), eq(true), eq(true));

        Character teammate = mock(Character.class);
        when(teammate.getId()).thenReturn(BOT_ID + 1);
        when(teammate.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        when(run.assignCloudReactor(any(OPQBot.class))).thenReturn(null);
        PqActions.clearSeekState(BOT_ID);
        var clock = new AtomicLong();
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var timing = mockStatic(BotTiming.class);
             var chat = mockStatic(SocialCommands.class)) {
            movement.when(GCMovement::monotonicNowNanos).thenAnswer(call -> TimeUnit.MILLISECONDS.toNanos(clock.get()));
            List<OPQBot> bots = new ArrayList<>();
            for (Character holder : List.of(member, teammate)) {
                place(holder, room);
                when(holder.getParty()).thenReturn(party);
                when(holder.getEventInstance()).thenReturn(instance);
                when(holder.getPosition()).thenReturn(at);
                Client client = mock(Client.class);
                when(holder.getClient()).thenReturn(client);
                when(client.getPlayer()).thenReturn(holder);
                Inventory inventory = new Inventory(holder, InventoryType.ETC, (byte) 24);
                inventory.addItem(new Item(cloud, (short) 0, holder == member ? (short) 7 : teammateQty));
                when(holder.getInventory(InventoryType.ETC)).thenReturn(inventory);
                when(holder.getItemQuantity(cloud, false)).thenAnswer(call -> inventory.countById(cloud));
                doAnswer(call -> {
                    MapItem pile = call.getArgument(0);
                    inventory.addItem(pile.getItem());
                    pile.setPickedUp(true);
                    floor.remove(pile);
                    return null;
                }).when(holder).pickupItem(any(MapItem.class));
                OPQBot bot = new OPQBot(holder);
                bot.setRunning(true);
                bot.setStateForDebug(OPQBot.OPQBotState.STAGE_1_DROP_ITEMS);
                bots.add(bot);
            }

            bots.get(0).updateState();
            bots.get(0).updateState(); // The first pile alone is not enough to gather.
            assertEquals(List.of((short) 7), floor.stream().map(pile -> pile.getItem().getQuantity()).toList());
            bots.get(1).updateState();
            assertEquals(List.of((short) 7, teammateQty), floor.stream().map(pile -> pile.getItem().getQuantity()).toList());
            assertEquals(List.of(member, teammate), floor.stream().map(MapItem::getDropper).toList());
            assertEquals(0, member.getItemQuantity(cloud, false));
            assertEquals(0, teammate.getItemQuantity(cloud, false));

            if (scenario == CloudOffering.LATE_CLOUD) {
                MapItem late = new MapItem(new Item(cloud, (short) 0, (short) 1),
                        at, mock(Reactor.class), member, member.getClient(), (byte) 2, false);
                floor.add(late);
                OPQBot first = bots.getFirst();
                first.updateState();
                verify(member).pickupItem(late);
                assertEquals(OPQBot.OPQBotState.STAGE_1_LOOT, first.getOPQBotState());
                first.updateState();
                assertEquals(OPQBot.OPQBotState.STAGE_1_NAVIGATE, first.getOPQBotState());
                first.updateState();
                assertEquals(OPQBot.OPQBotState.STAGE_1_DROP_ITEMS, first.getOPQBotState());
                first.updateState();
                assertEquals(1, member.getItemQuantity(cloud, false));
                clock.set(1_000);
                first.updateState();
                assertEquals(List.of((short) 7, teammateQty, (short) 1),
                        floor.stream().map(pile -> pile.getItem().getQuantity()).toList());
            }
            var originalPiles = List.copyOf(floor);
            if (scenario == CloudOffering.PLAYER_TAKES_PILE) {
                floor.removeFirst().setPickedUp(true);
            }
            bots.getFirst().updateState();
            if (scenario == CloudOffering.BOT_LEAVES) {
                place(member, room(OrbisPqData.EXIT_LOBBY));
            }
            boolean collectorLeft = scenario == CloudOffering.BOT_LEAVES || scenario == CloudOffering.BOT_DESPAWNS;
            if (collectorLeft) {
                when(member.getParty()).thenReturn(null);
                when(member.getEventInstance()).thenReturn(null);
                when(instance.getPlayers()).thenReturn(List.of(teammate));
            }
            bots.getLast().updateState();

            verify(room, never()).spawnItemDrop(eq(altar), any(), any(), any(), anyBoolean(), anyBoolean());
            verify(member, times(scenario == CloudOffering.LATE_CLOUD ? 1 : 0)).pickupItem(any(MapItem.class));
            verify(teammate, never()).pickupItem(any(MapItem.class));
            assertEquals(0, member.getItemQuantity(cloud, false));
            assertEquals(0, teammate.getItemQuantity(cloud, false));
            if (scenario == CloudOffering.PLAYER_TAKES_PILE) {
                assertEquals(List.of(originalPiles.getLast()), floor);
                assertEquals(teammateQty, floor.getFirst().getItem().getQuantity());
                timing.verifyNoInteractions();
                return;
            }

            assertEquals(scenario == CloudOffering.SURPLUS ? List.of((short) 2) : List.of(),
                    floor.stream().map(pile -> pile.getItem().getQuantity()).toList());
            var pickup = ArgumentCaptor.forClass(Packet.class);
            for (MapItem pile : originalPiles) {
                if (floor.contains(pile)) continue;
                verify(room).pickItemDrop(pickup.capture(), same(pile));
                assertArrayEquals(PacketCreator.removeItemFromMap(pile.getObjectId(), 2, BOT_ID).getBytes(),
                        pickup.getValue().getBytes());
            }

            var redrop = ArgumentCaptor.forClass(Runnable.class);
            timing.verify(() -> BotTiming.after(eq(2_000L), redrop.capture()));
            if (scenario == CloudOffering.BOT_DESPAWNS) {
                place(teammate, room(OrbisPqData.TOWER_MAP));
            } else if (scenario == CloudOffering.INSTANCE_REPLACED) {
                var replacement = mock(EventInstanceManager.class);
                when(room.getEventInstance()).thenReturn(replacement);
            } else if (scenario == CloudOffering.INSTANCE_DISPOSED) {
                when(instance.isEventDisposed()).thenReturn(true);
            }
            redrop.getValue().run();
            if (scenario == CloudOffering.INSTANCE_REPLACED || scenario == CloudOffering.INSTANCE_DISPOSED) {
                assertTrue(floor.isEmpty());
                return;
            }
            assertEquals(scenario == CloudOffering.SURPLUS ? List.of((short) 2, (short) 20) : List.of((short) 20),
                    floor.stream().map(pile -> pile.getItem().getQuantity()).toList());
            verify(room).spawnItemDrop(eq(altar), eq(collectorLeft ? teammate : member),
                    argThat(item -> item.getItemId() == cloud && item.getQuantity() == OrbisPqData.CLOUD_COUNT),
                    eq(at), eq(true), eq(true));
        } finally {
            PqActions.clearSeekState(BOT_ID);
            PqActions.clearSeekState(BOT_ID + 1);
        }
    }

    @ParameterizedTest
    @CsvSource({"STAGE_2_NAVIGATE,1", "STAGE_2_WAIT,2"})
    void orbisMusicWaitsForEakAndAcceptsAPiecePickedUpByTheLeader(OPQBot.OPQBotState state, int clearFlag) {
        MapleMap music = room(OrbisPqData.STAGE_MUSIC);
        MapleMap tower = room(OrbisPqData.TOWER_MAP);
        place(member, music);
        place(leader, music);
        when(member.getPosition()).thenReturn(new Point(0, 0));
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getPlayers()).thenReturn(List.of(member, leader));
        Portal exit = door(music, "st00", 999999999);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.readEimInt(member, "statusStg3", -1)).thenReturn(0);
            actions.when(() -> PqActions.partyLeader(member)).thenReturn(leader);
            actions.when(() -> PqActions.walkThroughPortal(member, exit)).thenAnswer(call -> {
                place(member, tower);
                return null;
            });

            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(state);
            bot.updateState();
            assertSame(music, member.getMap());
            actions.verify(() -> PqActions.waitNearStageNpc(member, OrbisPqData.EAK));

            when(instance.getIntProperty("statusStg3")).thenReturn(clearFlag);
            actions.when(() -> PqActions.readEimInt(member, "statusStg3", -1)).thenReturn(clearFlag);
            bot.updateState();
            assertSame(music, member.getMap());

            actions.when(() -> PqActions.countItem(leader, 4001046)).thenReturn(1);
            bot.updateState();
            assertSame(tower, member.getMap());
        }
    }

    @Test
    void orbisDoesNotLeaveWhenEakClearsTheRoomDuringStageSelection() {
        MapleMap sealed = room(OrbisPqData.STAGE_SEALED);
        Portal exit = door(sealed, "st00", OrbisPqData.TOWER_MAP);
        place(member, sealed);
        when(instance.getIntProperty("statusStg1")).thenReturn(1);
        when(instance.getIntProperty("statusStg2")).thenReturn(1);
        when(instance.getIntProperty("statusStg3")).thenReturn(2);
        when(instance.getIntProperty("statusStg4")).thenReturn(0, 1);
        when(instance.getPlayers()).thenReturn(List.of(member, leader));
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.readEimInt(eq(member), anyString(), eq(-1)))
                    .thenAnswer(call -> instance.getIntProperty(call.getArgument(1)));
            actions.when(() -> PqActions.countItem(leader, 4001046)).thenReturn(1);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            actions.verify(() -> PqActions.walkThroughPortal(member, exit), never());
        }
    }

    @Test
    void orbisMusicFollowsAnExitingLeaderEvenWithAnUnclaimedPrize() {
        MapleMap music = room(OrbisPqData.STAGE_MUSIC);
        place(member, music);
        place(leader, room(OrbisPqData.EXIT_LOBBY));
        when(instance.getIntProperty("statusStg3")).thenReturn(2);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var timing = mockStatic(BotHelpers.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.partyLeader(member)).thenReturn(leader);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            verify(run).followLeaderWarp(eq(member), any(Point.class));
            assertEquals(OPQBot.OPQBotState.EXIT_LOBBY, bot.getOPQBotState());
        }
    }

    @Test
    void orbisClearsTheTowerBeforeEnteringTheFirstRoom() {
        MapleMap tower = room(OrbisPqData.TOWER_MAP);
        Portal walkway = door(tower, "in00", OrbisPqData.STAGE_WALKWAY);
        place(member, tower);
        when(tower.getSpawnedMonstersOnMap()).thenReturn(1);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            bot.grindTick();
            actions.verify(() -> PqActions.walkThroughPortal(member, walkway), never());
            actions.verify(() -> PqActions.seekAndAttack(member));

            when(tower.getSpawnedMonstersOnMap()).thenReturn(0);
            bot.updateState();
            actions.verify(() -> PqActions.stopHunting(member));
            actions.verify(() -> PqActions.walkThroughPortal(member, walkway));
        }
    }

    @ParameterizedTest
    @CsvSource({"920010400,3,2002011,false", "920010500,4,2002012,false",
            "920010700,6,2002013,false", "920010700,6,2002013,true"})
    void orbisHeadsForTheRevealedBoxOnTheFirstTickAfterClear(int mapId, int stage, int boxId, boolean stairRuledOut) {
        MapleMap room = room(mapId);
        place(member, room);
        place(leader, room);
        when(member.getClient()).thenReturn(mock(Client.class));
        when(member.getEventInstance()).thenReturn(instance);
        when(member.getPosition()).thenReturn(new Point());
        when(instance.getPlayers()).thenReturn(List.of(member, leader));
        Reactor box = orbisReactor(room, boxId, 42, 300);
        when(room.getReactorById(boxId)).thenReturn(box);

        try (var generation = mockStatic(BotGeneration.class);
             var executors = mockStatic(ExecutorServiceManager.class);
             var movement = mockStatic(GCMovement.class)) {
            executors.when(ExecutorServiceManager::getScheduledExecutorService)
                    .thenReturn(mock(ScheduledExecutorService.class));
            movement.when(() -> GCMovement.hasGraph(any(Character.class))).thenReturn(true);
            movement.when(GCMovement::isVirtualClock).thenReturn(true);
            movement.when(() -> GCMovement.isMoving(member)).thenReturn(true);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            try {
                if (stage == 3) {
                    PqActions.walkTo(member, new Point(-200, 0)); // still walking to Eak
                } else if (stage == 4) {
                    PqActions.holdPuzzleSpot(member, new Point(), new Rectangle(-5, -5, 10, 10));
                } else {
                    // A teammate finishes the levers while this bot is still walking to the first stair.
                    for (int i = 1; i <= 5; i++) when(instance.getIntProperty("statusStg" + i)).thenReturn(1);
                    for (int id = 4001045; id <= 4001047; id++) when(leader.getItemQuantity(id, false)).thenReturn(1);
                    when(instance.getProperty("stage6_c")).thenReturn("11000");
                    Reactor lever = orbisReactor(room, OrbisPqData.LEVER_REACTOR, 43, -100);
                    when(room.getReactorByName("1")).thenReturn(lever);
                    Portal stair = door(room, "rp011", mapId);
                    Point at = new Point(-200, 0);
                    when(stair.getPosition()).thenReturn(at);
                    when(room.getPortal(24)).thenReturn(stair);
                    movement.when(() -> GCMovement.isSettled(any(Character.class))).thenReturn(true);
                    movement.when(() -> GCMovement.portalApproachPoint(room, stair)).thenReturn(at);
                    movement.when(() -> GCMovement.canPathTo(any(Character.class), eq(at.x), eq(at.y))).thenReturn(true);
                    bot.updateState();
                }
                assertTrue(PqActions.movementShielded(BOT_ID));
                if (stairRuledOut) arriveAfterTeammateFalls(bot, room, movement);
                when(instance.getIntProperty("statusStg" + stage)).thenReturn(1);
                bot.updateState();
                assertTrue(PqActions.reactorBeatArmed(member));
                movement.verify(() -> GCMovement.move(eq(member), eq(300), eq(0), any(), any()));
            } finally {
                bot.stopScheduledTask();
            }
        }
    }

    private void arriveAfterTeammateFalls(OPQBot bot, MapleMap room, MockedStatic<GCMovement> movement) {
        Portal stair = room.getPortal(24);
        Point at = stair.getPosition();
        Point below = new Point(0, 300);
        Portal fallback = mock(Portal.class);
        when(fallback.getPosition()).thenReturn(below);
        when(room.getPortal(5)).thenReturn(fallback);
        when(member.getPosition()).thenReturn(at);
        when(leader.getPosition()).thenReturn(at);
        when(leader.getClient()).thenReturn(mock(Client.class));
        when(leader.getEventInstance()).thenReturn(instance);
        when(leader.getHp()).thenReturn(100);
        when(leader.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        movement.when(() -> GCMovement.withinArrivalBox(any(), any())).thenCallRealMethod();
        movement.when(() -> GCMovement.enterPortal(leader, stair)).thenAnswer(call -> {
            when(leader.getPosition()).thenReturn(below);
            return null;
        });
        OPQBot teammate = new OPQBot(leader);
        teammate.setRunning(true);
        try {
            // The other bot tries the stair between our arrival and the shared puzzle check.
            movement.when(() -> GCMovement.stopIfTarget(member, at)).thenAnswer(call -> {
                teammate.updateState();
                return true;
            });
            bot.updateState();
            movement.verify(() -> GCMovement.enterPortal(leader, stair));
            movement.verify(() -> GCMovement.enterPortal(member, stair), never());
        } finally {
            teammate.stopScheduledTask();
        }
    }

    @ParameterizedTest
    @CsvSource({"920010300,2,1,-1,4001045", "920010400,3,2,2002011,4001046",
            "920010500,4,1,2002012,4001047", "920010700,6,1,2002013,4001049"})
    void orbisAssignsOneEmptyBotToCollectThePrizeAndWaitsForItsPickup(
            int mapId, int stage, int clearFlag, int boxId, int piece) {
        MapleMap rewardRoom = room(mapId);
        MapleMap tower = room(OrbisPqData.TOWER_MAP);
        Portal exit = door(rewardRoom, "st00", OrbisPqData.TOWER_MAP);
        Reactor box = boxId < 0 ? null : orbisReactor(rewardRoom, boxId, 42, 0);
        if (box != null) when(rewardRoom.getReactorById(boxId)).thenReturn(box);
        when(instance.getIntProperty("statusStg" + stage)).thenReturn(clearFlag);
        Character teammate = mock(Character.class);
        when(teammate.getId()).thenReturn(BOT_ID + 1);
        when(teammate.getHp()).thenReturn(100);
        when(teammate.getParty()).thenReturn(party);
        when(teammate.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        when(instance.getPlayers()).thenReturn(List.of(member, teammate));
        when(tower.getSpawnedMonstersOnMap()).thenReturn(1);
        for (Character participant : List.of(member, teammate)) {
            place(participant, tower);
            when(participant.getEventInstance()).thenReturn(instance);
            when(participant.getPosition()).thenReturn(new Point());
            when(participant.getClient()).thenReturn(mock(Client.class));
        }
        // When the first arrival already has a piece, the second bot collects the prize.
        boolean firstCanCollect = stage == 3;
        Character collector = firstCanCollect ? member : teammate;
        Character waiter = firstCanCollect ? teammate : member;
        when(member.getItemQuantity(4001044, false)).thenReturn(firstCanCollect ? 0 : 1);
        try (var generation = mockStatic(BotGeneration.class);
             var executors = mockStatic(ExecutorServiceManager.class);
             var movement = mockStatic(GCMovement.class);
             var ticks = mockStatic(BotTickService.class);
             var actions = mockStatic(PqActions.class)) {
            executors.when(ExecutorServiceManager::getScheduledExecutorService)
                    .thenReturn(mock(ScheduledExecutorService.class));
            movement.when(() -> GCMovement.hasGraph(any(Character.class))).thenReturn(true);
            actions.when(() -> PqActions.countItem(any(Character.class), anyInt())).thenCallRealMethod();
            actions.when(() -> PqActions.readEimInt(any(Character.class), anyString(), anyInt()))
                    .thenAnswer(call -> instance.getIntProperty(call.getArgument(1)));
            if (box != null) actions.when(() -> PqActions.isStrikeable(box)).thenReturn(true);
            actions.when(() -> PqActions.collectReactorLoot(collector, new int[]{piece}))
                    .thenReturn(PqActions.LootBeat.NONE);
            actions.when(() -> PqActions.walkThroughPortal(any(Character.class), eq(exit))).thenAnswer(call -> {
                place(call.getArgument(0), tower);
                return null;
            });
            OPQBot first = new OPQBot(member);
            OPQBot second = new OPQBot(teammate);
            first.setRunning(true);
            second.setRunning(true);
            try {
                // Both are registered before the first bot sees CLEAR and assigns the collector.
                first.updateState();
                second.updateState();
                place(member, rewardRoom);
                place(teammate, rewardRoom);
                first.updateState();
                if (!firstCanCollect) {
                    ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID + 1), any(), eq(0L)));
                }
                second.updateState();
                actions.verify(() -> PqActions.approachReactor(eq(waiter), any(), anyInt(), anyBoolean(), anyBoolean()), never());
                actions.verify(() -> PqActions.collectReactorLoot(collector, new int[]{piece}));
                actions.verify(() -> PqActions.collectReactorLoot(eq(waiter), any(int[].class)), never());

                if (box != null) {
                    actions.verify(() -> PqActions.approachReactor(collector, rewardRoom, 42, true, true));
                    actions.when(() -> PqActions.reactorBeatArmed(collector)).thenReturn(true);
                    first.grindTick();
                    second.grindTick();
                    actions.verify(() -> PqActions.workReactorOnBeat(collector));
                    actions.when(() -> PqActions.reactorBeatArmed(collector)).thenReturn(false);
                    actions.when(() -> PqActions.isStrikeable(box)).thenReturn(false);
                } else {
                    actions.verify(() -> PqActions.approachReactor(eq(collector), any(), anyInt(), anyBoolean(), anyBoolean()), never());
                }
                first.updateState();
                second.updateState();
                actions.verify(() -> PqActions.walkThroughPortal(any(Character.class), eq(exit)), never());

                actions.when(() -> PqActions.collectReactorLoot(collector, new int[]{piece})).thenAnswer(call -> {
                    when(collector.getItemQuantity(piece, false)).thenReturn(1);
                    return PqActions.LootBeat.PICKED_UP;
                });
                (firstCanCollect ? first : second).updateState();
                assertSame(rewardRoom, collector.getMap());
                first.updateState();
                second.updateState();
                assertSame(tower, member.getMap());
                assertSame(tower, teammate.getMap());
            } finally {
                first.stopScheduledTask();
                second.stopScheduledTask();
            }
        }
    }

    @Test
    void enteringTheNextRunRightAfterTheLobbyStillWakesTheBot() {
        PartyQuestBot bot = shell();
        bot.setRunning(true);
        try (var storage = mockStatic(CharacterStorage.class);
             var executor = mockStatic(ExecutorServiceManager.class);
             var movement = mockStatic(GCMovement.class);
             var ticks = mockStatic(BotTickService.class)) {
            storage.when(CharacterStorage::getAllBots).thenReturn(java.util.Map.of(BOT_ID, bot));
            executor.when(() -> ExecutorServiceManager.runAsync(any(Runnable.class))).thenAnswer(call -> {
                call.getArgument(0, Runnable.class).run();
                return null;
            });
            place(member, room(bot.lobbyMapId()));
            BotMapEntryResponder.onBotArrivedObserved(member);
            place(member, room(KERNING_1));
            BotMapEntryResponder.onBotArrivedObserved(member);
            ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(), longThat(ms -> ms <= 700)), times(2));
        }
    }

    @Test
    void leaderEntryWakesOnlyStragglersOfTheSameRun() {
        MapleMap from = room(KERNING_1);
        MapleMap destination = room(KERNING_1 + 1);
        place(member, from);
        place(leader, destination);
        PartyCharacter teammate = mock(PartyCharacter.class);
        when(teammate.getId()).thenReturn(BOT_ID);
        when(party.getMembers()).thenReturn(List.of(teammate));
        PartyQuestBot bot = shell();
        bot.setRunning(true);
        try (var storage = mockStatic(CharacterStorage.class); var ticks = mockStatic(BotTickService.class)) {
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(bot);
            PartyQuestBot.wakeForLeaderEntry(leader, destination);
            ticks.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), any(Runnable.class),
                    longThat(ms -> ms >= 150 && ms <= 700)));

            when(from.getEventInstance()).thenReturn(mock(EventInstanceManager.class));
            ticks.clearInvocations();
            PartyQuestBot.wakeForLeaderEntry(leader, destination);
            ticks.verifyNoInteractions();
        }
    }

    @Test
    void inRunCadenceUsesTheMapsInstanceButPublicMapsStaySlow() {
        MapleMap stage = room(KERNING_1);
        place(member, stage);
        PartyQuestBot bot = shell();
        long fighting = bot.lowPriorityDelayMs(); // the character's own event instance is null
        assertTrue(fighting >= 2_000 && fighting <= 3_500);
        when(stage.getEventInstance()).thenReturn(null);
        long publicMap = bot.lowPriorityDelayMs();
        assertTrue(publicMap >= 36_000 && publicMap < 48_000);
    }

    @ParameterizedTest
    @CsvSource({
            "pirate,925100000,925100100,next00",
            "pirate,925100201,925100400,out00",
            "ellin,930000100,930000200,east00",
            "magatia,926110000,926110100,pt00",
            "magatia,926100203,926100300,out00",
            "dojang,925030101,925030301,out001",
            "horntail,240050105,240050100,in00",
            "bossrush,970030500,970030001,clear"
    })
    void knowsTheQuestSpecificDoorEvenWhenWzHasNoDestination(String type, int from, int to, String name) {
        MapleMap here = room(from);
        place(member, here);
        place(leader, room(to));
        Portal exit = door(here, name, 999999999);
        try (var generation = mockStatic(BotGeneration.class); var actions = mockStatic(PqActions.class);
             var movement = mockStatic(GCMovement.class)) {
            if ("horntail".equals(type)) {
                actions.when(() -> PqActions.readEimString(member, "5stageclear")).thenReturn("1");
            }
            actions.when(() -> PqActions.walkToPortal(member, exit)).thenReturn(true);
            actions.when(() -> PqActions.enterPortal(member, exit)).thenAnswer(call -> {
                place(member, leader.getMap());
                return null;
            });
            bot(type).tickPartyQuest();
            assertSame(leader.getMap(), member.getMap());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void amoriaFollowsTheGateAmosActuallyLinked(int gate) {
        MapleMap entrance = room(670010200);
        MapleMap next = room(670010300 + gate);
        place(member, entrance);
        place(leader, next);
        when(member.getPosition()).thenReturn(new Point(-4, -220));
        Portal exit = door(entrance, "go0" + gate, entrance.getId());
        when(exit.getScriptName()).thenReturn("apq0" + gate);
        try (var generation = mockStatic(BotGeneration.class); var actions = mockStatic(PqActions.class);
             var movement = mockStatic(GCMovement.class)) {
            actions.when(() -> PqActions.readEimString(member, "1stageclear")).thenReturn("true");
            actions.when(() -> PqActions.walkToPortal(member, exit)).thenReturn(true);
            actions.when(() -> PqActions.enterPortal(member, exit)).thenAnswer(call -> {
                place(member, next);
                return null;
            });
            bot("amoria").tickPartyQuest();
            assertSame(next, member.getMap());
        }
    }

    @ParameterizedTest
    @CsvSource({"926110200,jnr3_out,4001134,2612002", "926100200,rnj3_out,4001135,2612001"})
    void magatiaFetchesAnOpenSideRoomsDocumentAndReturnsWithoutTheLeader(
            int mapId, String prefix, int document, int boxId) {
        int side = document == 4001134 ? 0 : 1;
        MapleMap main = room(mapId);
        MapleMap sideRoom = room(mapId + side + 1);
        Portal in = door(main, "in0" + side, 999999999);
        Portal out = door(sideRoom, "out00", 999999999);
        Reactor gate = mock(Reactor.class);
        when(gate.getState()).thenReturn((byte) 1);
        when(main.getReactorByName(prefix + (side + 1))).thenReturn(gate);
        when(member.getJob()).thenReturn(side == 0 ? Job.FIGHTER : Job.CLERIC);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getPlayers()).thenReturn(List.of(leader, member));
        place(member, main);
        place(leader, main);
        try (var generation = mockStatic(BotGeneration.class); var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.needsHuntForLeader(member, document, 1)).thenReturn(true);
            actions.when(() -> PqActions.walkThroughPortal(member, in)).thenAnswer(call -> {
                place(member, sideRoom);
                return null;
            });
            actions.when(() -> PqActions.collectReactorLoot(member, new int[]{document}))
                    .thenReturn(PqActions.LootBeat.NONE);
            actions.when(() -> PqActions.workActiveReactors(member, boxId)).thenReturn(true);
            PartyQuestBot bot = bot("magatia");

            bot.workStage();
            assertSame(sideRoom, member.getMap());
            bot.workStage();
            actions.verify(() -> PqActions.workActiveReactors(member, boxId));
            actions.verify(() -> PqActions.walkThroughPortal(member, out), never());

            actions.when(() -> PqActions.needsHuntForLeader(member, document, 1)).thenReturn(false);
            bot.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, out));
        }
    }

    @Test
    void zakumSearchesAKeyRoomAndCarriesMinedOreBackThroughTheInnerJunction() {
        MapleMap entrance = room(ZakumPqData.ENTRY_MAP);
        MapleMap keyRoom = room(280010110);
        MapleMap innerMine = room(280011000);
        MapleMap chestRoom = room(280011005);
        Portal branch = door(entrance, "in11", keyRoom.getId());
        Portal out = door(chestRoom, "out00", innerMine.getId());
        Portal st00 = door(innerMine, "st00", entrance.getId());
        place(member, entrance);
        when(member.getId()).thenReturn(21);
        when(instance.getMapInstance(chestRoom.getId())).thenReturn(chestRoom);
        try (var generation = mockStatic(BotGeneration.class); var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.needsHuntForLeader(member, ZakumPqData.FIRE_ORE, 1)).thenReturn(true);
            actions.when(() -> PqActions.needsHuntForLeader(member, ZakumPqData.MINE_KEY, 7, chestRoom))
                    .thenReturn(true);
            actions.when(() -> PqActions.collectPartyQuestLoot(eq(member), any(int[].class)))
                    .thenReturn(PqActions.LootBeat.NONE);
            actions.when(() -> PqActions.workActiveReactors(member, 2112004, 2112011)).thenReturn(true);
            PartyQuestBot bot = bot("zakum");

            bot.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, branch));
            place(member, keyRoom);
            bot.workStage();
            actions.verify(() -> PqActions.workActiveReactors(member, 2112004, 2112011));

            actions.when(() -> PqActions.needsHuntForLeader(member, ZakumPqData.FIRE_ORE, 1)).thenReturn(false);
            place(member, chestRoom);
            bot.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, out));
            place(member, innerMine);
            bot.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, st00));
            place(member, entrance);
            bot.workStage();
            actions.verify(() -> PqActions.deliverAndWait(member, ZakumPqData.FIRE_ORE, 2032002));
        }
    }

    @ParameterizedTest
    @CsvSource({"amoria,670010100", "dojang,925020001"})
    void anIneligibleLobbyBotDeclinesTheInvite(String type, int lobbyId) {
        MapleMap lobby = room(lobbyId);
        when(lobby.getEventInstance()).thenReturn(null);
        when(member.getParty()).thenReturn(null);
        when(member.getLevel()).thenReturn(30);
        when(leader.getLevel()).thenReturn(90);
        var captain = partyEntry(leader);
        when(captain.getLevel()).thenReturn(90);
        when(party.getMembers()).thenReturn(List.of(captain));
        place(member, lobby);
        var queue = mock(BotPartyQueue.class);
        var invite = new BotPartyQueue.PartyInviteEntry(leader, 7);
        when(queue.getPartyInvite(member)).thenReturn(invite);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var queues = mockStatic(BotPartyQueue.class); var commands = mockStatic(BotPartyCommands.class)) {
            queues.when(BotPartyQueue::getInstance).thenReturn(queue);
            PartyQuestBot bot = bot(type);
            bot.tickPartyQuest();
            commands.verify(() -> BotPartyCommands.botRejectPartyInvite(member, invite));
            commands.verify(() -> BotPartyCommands.botAcceptPartyInvite(member, invite), never());

            when(member.isMarried()).thenReturn(true);
            when(leader.isMarried()).thenReturn(true);
            when(captain.getLevel()).thenReturn(60);
            bot.tickPartyQuest();
            commands.verify(() -> BotPartyCommands.botAcceptPartyInvite(member, invite));
        }
    }

    @Test
    void carnivalLeavesArenaArrivalAndTeamSpawnToTheHostEvenOnceRegistered() {
        MapleMap lobby = room(980000100);
        MapleMap arena = room(980000101);
        place(member, lobby);
        place(leader, arena);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class)) {
            PartyQuestBot bot = new CarnivalPQBot(member);
            assertFalse(bot.followLeaderByWarp());

            var match = mock(MonsterCarnival.class);
            when(member.getMonsterCarnival()).thenReturn(match);
            when(match.getEventMap()).thenReturn(arena);
            assertFalse(bot.followLeaderByWarp());
            assertSame(lobby, member.getMap());
            warps.verifyNoInteractions();
            movement.verifyNoInteractions();
        }
    }

    @Test
    void carnivalDoesNotWarpToItsOwnPublicRoomWhenTheLeaderHasTheSameMapId() {
        MapleMap lobby = room(980000100);
        place(member, lobby);
        place(leader, room(lobby.getId()));
        try (var generation = mockStatic(BotGeneration.class); var warps = mockStatic(WarpCommands.class)) {
            PartyQuestBot bot = new CarnivalPQBot(member);
            assertFalse(bot.followLeaderByWarp());
            warps.verifyNoInteractions();
        }
    }

    @ParameterizedTest
    @CsvSource({"ZakumBattle,ZAKUM,211042400", "HorntailBattle,HORNTAIL,240050400",
            "PinkBeanBattle,PINKBEAN,270050000", "ScargaBattle,SCARGA,551030100",
            "ShowaBattle,SHOWA,801040004", "CWKPQ,CWKPQ,610030020"})
    void expeditionRecruitsRespectTheRosterMapAndLevelAndWithdrawOnStop(String quest, ExpeditionType type, int id) {
        var point = PqRecruitPoints.byName(quest);
        assertEquals(id, point.recruitMap());
        assertEquals(type.getMinLevel(), point.minLevel());
        assertEquals(type.getMaxLevel(), point.maxLevel());
        assertEquals(type == ExpeditionType.CWKPQ ? BotTypeManager.BotType.CWK_PQ_BOT
                : BotTypeManager.BotType.BOSS_RAID_BOT, PqBotSpawner.botTypeFor(quest));
        MapleMap lobby = room(id);
        when(lobby.getEventInstance()).thenReturn(null);
        Channel channel = mock(Channel.class);
        when(lobby.getChannelServer()).thenReturn(channel);
        Expedition raid = mock(Expedition.class);
        when(channel.getExpeditions()).thenReturn(List.of(raid));
        when(raid.getType()).thenReturn(type);
        when(raid.isRegistering()).thenReturn(true);
        when(raid.getLeader()).thenReturn(leader);
        when(raid.getRecruitingMap()).thenReturn(lobby);
        place(leader, lobby);
        place(member, lobby);
        when(member.getJob()).thenReturn(Job.HERO);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var speech = mockStatic(SocialCommands.class)) {
            PartyQuestBot bot = type == ExpeditionType.CWKPQ ? new CrimsonwoodPQBot(member) : new BossRaidBot(member);
            when(member.getLevel()).thenReturn(point.minLevel() - 1);
            bot.tickLobby(member);
            when(member.getLevel()).thenReturn(point.minLevel());
            when(leader.getParty()).thenReturn(mock(Party.class));
            bot.tickLobby(member);
            when(leader.getParty()).thenReturn(party);
            MapleMap otherLobby = room(id);
            when(raid.getRecruitingMap()).thenReturn(otherLobby);
            bot.tickLobby(member);
            verify(raid, never()).addMember(member);
            when(raid.getRecruitingMap()).thenReturn(lobby);
            when(raid.contains(member)).thenReturn(false, true);
            bot.tickLobby(member);
            bot.tickLobby(member);
            verify(raid).addMember(member);
            verify(raid, never()).addMemberInt(member);
            bot.stopScheduledTask();
            verify(raid).removeMember(member);
        }
    }

    @Test
    void expeditionRetriesAFullRosterButHonoursARefusalUntilTheCaptainReopensRegistration() {
        MapleMap lobby = room(211042400);
        when(lobby.getEventInstance()).thenReturn(null);
        Channel channel = mock(Channel.class);
        when(lobby.getChannelServer()).thenReturn(channel);
        place(leader, lobby);
        place(member, lobby);
        when(member.getLevel()).thenReturn(100);
        when(member.getName()).thenReturn("Robin");
        var first = mock(Expedition.class);
        var next = mock(Expedition.class);
        for (var raid : List.of(first, next)) {
            when(raid.getType()).thenReturn(ExpeditionType.ZAKUM);
            when(raid.getLeader()).thenReturn(leader);
            when(raid.getRecruitingMap()).thenReturn(lobby);
            when(raid.isRegistering()).thenReturn(true);
        }
        when(channel.getExpeditions()).thenReturn(List.of(first));
        when(first.getMaxSize()).thenReturn(2);
        when(first.getMembers()).thenReturn(java.util.Map.of(1, "Captain", 2, "Other"), java.util.Map.of(1, "Captain"));
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var speech = mockStatic(SocialCommands.class)) {
            PartyQuestBot bot = new BossRaidBot(member);
            bot.tickLobby(member);
            verify(leader, never()).dropMessage(eq(5), anyString());
            bot.tickLobby(member);
            bot.tickLobby(member);
            verify(first, times(2)).addMember(member);
            verify(first, never()).addMemberInt(member);
            verify(leader).dropMessage(5, BotMessages.get("pq.raid.signupFailed", "Robin"));
            when(channel.getExpeditions()).thenReturn(List.of(next));
            when(next.contains(member)).thenReturn(false, true);
            bot.tickLobby(member);
            bot.stopScheduledTask();
            verify(first, never()).removeMember(member);
            verify(next).addMember(member);
            verify(next).removeMember(member);
        }
    }

    @ParameterizedTest
    @CsvSource({"280030000,8800000,8800003", "240060200,8810018,8810002", "240060200,8810010,8810009",
            "270050100,8820000,8820001", "270050100,8820023,8820006", "551030200,9420541,9420544",
            "551030200,9420546,9420549"})
    void expeditionTargetsOnlyAttackableForms(int id, int inactive, int target) {
        place(member, room(id));
        var placeholder = mock(Monster.class);
        var live = mock(Monster.class);
        when(placeholder.getId()).thenReturn(inactive);
        when(placeholder.isFake()).thenReturn(id == 280030000);
        when(live.getId()).thenReturn(target);
        assertFalse(PqActions.huntFilterAdmits(member, placeholder));
        assertTrue(PqActions.huntFilterAdmits(member, live));
        if (id == 280030000) {
            when(placeholder.isFake()).thenReturn(false);
            assertTrue(PqActions.huntFilterAdmits(member, placeholder));
        }
    }

    @Test
    void expeditionAllowsStaggeredEntryAndLeavesOnlyAfterTheLastPlayer() {
        MapleMap lobby = room(211042400);
        MapleMap stage = room(280030000);
        Character teammate = mock(Character.class);
        when(teammate.getId()).thenReturn(456);
        var roster = List.of(partyEntry(leader), partyEntry(teammate));
        when(party.getMembers()).thenReturn(roster);
        place(member, lobby);
        place(leader, lobby);
        place(teammate, lobby);
        when(member.getEventInstance()).thenReturn(instance);
        var boss = mock(Monster.class);
        when(boss.isAlive()).thenReturn(true);
        when(stage.getAllMonsters()).thenReturn(List.of(boss));
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class); var buffs = mockStatic(BotBuffDriver.class);
             var warps = mockStatic(WarpCommands.class)) {
            warps.when(() -> WarpCommands.mapForBot(member, 211042400)).thenReturn(lobby);
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.huntFilterAdmits(member, boss)).thenReturn(true);
            PartyQuestBot bot = new BossRaidBot(member);
            place(member, stage);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.seekAndAttack(member), never());
            place(leader, stage);
            place(teammate, stage);
            bot.tickPartyQuest();
            place(leader, lobby);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.seekAndAttack(member), times(2));
            actions.verify(() -> PqActions.leaveEventInstance(member), never());
            place(teammate, lobby);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.leaveEventInstance(member));
            movement.verify(() -> GCMovement.changeMap(eq(member), eq(lobby), any()));
        }
    }

    @Test
    void horntailCrystalNeedsAPlayerStrikeAndTheCaveCueOnlyFiresOnce() {
        MapleMap lobby = room(240050400);
        MapleMap cave = room(240060200);
        place(member, lobby);
        place(leader, cave);
        when(member.getEventInstance()).thenReturn(instance);
        var crystal = mock(Reactor.class);
        when(crystal.getObjectId()).thenReturn(42);
        when(cave.getReactorById(2401000)).thenReturn(crystal);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.isStrikeable(crystal)).thenReturn(true);
            movement.when(() -> GCMovement.isMapObserved(cave)).thenReturn(true);
            PartyQuestBot bot = new BossRaidBot(member);
            bot.setRunning(true);
            place(member, cave);
            bot.workStage();
            actions.verify(() -> PqActions.approachReactor(member, 42, false, true), never());
            when(crystal.getState()).thenReturn((byte) 1);
            bot.workStage();
            actions.verify(() -> PqActions.approachReactor(member, 42, false, true));
            actions.verify(() -> PqActions.say(member, BotMessages.get("pq.raid.HorntailBattle.crystal")));
            when(instance.isEventCleared()).thenReturn(true);
            bot.workStage();
            actions.verify(() -> PqActions.waitNearStageNpc(member, 2083002));
            assertFalse(bot.fightsOnSweep());
        }
    }

    @ParameterizedTest
    @CsvSource({"211042400,280030000,2030010", "270050000,270050100,2141002", "551030100,551030200,9201134"})
    void emptyBossRoomBetweenFormsIsNotAClear(int lobby, int battle, int npc) {
        place(member, room(lobby));
        MapleMap stage = room(battle);
        place(leader, stage);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("defeatedBoss")).thenReturn(1);
        when(instance.getIntProperty("stage")).thenReturn(4);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class); var buffs = mockStatic(BotBuffDriver.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            PartyQuestBot bot = new BossRaidBot(member);
            place(member, stage);
            assertFalse(bot.workStage());
            actions.verify(() -> PqActions.waitNearStageNpc(member, npc), never());
            var boss = mock(Monster.class);
            when(stage.getAllMonsters()).thenReturn(List.of(boss));
            when(boss.isAlive()).thenReturn(true);
            actions.when(() -> PqActions.huntFilterAdmits(member, boss)).thenReturn(true);
            bot.workStage();
            when(instance.isEventCleared()).thenReturn(true);
            bot.workStage();
            actions.verify(() -> PqActions.seekAndAttack(member));
            actions.verify(() -> PqActions.waitNearStageNpc(member, npc));
            actions.verify(() -> PqActions.talkTo(eq(member), eq(npc), any(int[].class)), never());
            assertFalse(bot.fightsOnSweep());
        }
    }

    @Test
    void showaWaitsForTheLeaderAndSkipsThePersonalRewardBeforeHelpingWithTheMachine() {
        MapleMap lobby = room(801040004);
        MapleMap battle = room(801040100);
        MapleMap bonus = room(801040101);
        Portal spawn = door(bonus, "sp", 999999999);
        when(bonus.getPortal(0)).thenReturn(spawn);
        place(member, lobby);
        place(leader, battle);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.isEventCleared()).thenReturn(true);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class); var buffs = mockStatic(BotBuffDriver.class);
             var warps = mockStatic(WarpCommands.class)) {
            warps.when(() -> WarpCommands.mapForBot(member, 801040004)).thenReturn(lobby);
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.walkToNpc(member, 9120202)).thenReturn(true);
            PartyQuestBot bot = new BossRaidBot(member);
            place(member, battle);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitNearStageNpc(member, 9120202));
            place(leader, bonus);
            var otherRun = mock(EventInstanceManager.class);
            when(bonus.getEventInstance()).thenReturn(otherRun);
            assertFalse(bot.hasPlayerInRun());
            movement.verify(() -> GCMovement.changeMap(any(), any(), any()), never());
            when(bonus.getEventInstance()).thenReturn(instance);
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(member, bonus, spawn));
            actions.verify(() -> PqActions.talkTo(eq(member), eq(9120202), any(int[].class)), never());
            place(member, bonus);
            Monster machine = mock(Monster.class);
            when(machine.isAlive()).thenReturn(true);
            when(bonus.getAllMonsters()).thenReturn(List.of(machine));
            actions.when(() -> PqActions.huntFilterAdmits(member, machine)).thenReturn(true);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.seekAndAttack(member));
            when(bonus.getAllMonsters()).thenReturn(List.of());
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitNearStageNpc(member, 9120203));
            place(leader, lobby);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.leaveEventInstance(member));
            movement.verify(() -> GCMovement.changeMap(eq(member), eq(lobby), any()));
        }
    }

    @Test
    void crimsonwoodSigilsRequireAMatchingAttackAndASuccessfulSwing() {
        MapleMap room = room(610030200);
        place(member, room);
        place(leader, room);
        when(member.getEventInstance()).thenReturn(instance);
        when(member.getJob()).thenReturn(Job.CRUSADER);
        when(member.getPosition()).thenReturn(new Point(310, 100));
        var seal = mock(Reactor.class);
        var stats = mock(ReactorStats.class);
        when(room.getReactorsByIdRange(6109000, 6109000)).thenReturn(List.of(seal));
        when(seal.getStats()).thenReturn(stats);
        when(seal.isActive()).thenReturn(true);
        when(seal.getObjectId()).thenReturn(27);
        when(seal.getReactorType()).thenReturn(5);
        when(stats.getActiveSkills((byte) 0, (byte) 0)).thenReturn(List.of(1211002));
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class); var attacks = mockStatic(BotAttack.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.approachReactor(member, room, 27, false, false))
                    .thenReturn(PqActions.Approach.IN_POSITION);
            PartyQuestBot bot = new CrimsonwoodPQBot(member);
            bot.workStage();
            attacks.verify(() -> BotAttack.skillSwing(eq(member), anyInt()), never());
            when(stats.getActiveSkills((byte) 0, (byte) 0)).thenReturn(List.of(1211002, 1111008));
            attacks.when(() -> BotAttack.skillSwing(member, 1111008)).thenReturn(false, true);
            bot.workStage();
            verify(seal, never()).hitReactor(anyBoolean(), anyInt(), anyShort(), anyInt(), any());
            bot.workStage();
            verify(seal).hitReactor(false, 310, (short) 0, 1111008, member.getClient());
        }
    }

    @Test
    void crimsonwoodTowerNeedsBothCountersAndTheCaptainInTheSameInstance() {
        MapleMap tower = room(610030300);
        MapleMap wind = room(610030400);
        Portal exit = door(tower, "next01", 999999999);
        Portal top = door(tower, "next00", 999999999);
        when(member.getJob()).thenReturn(Job.HERO);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getIntProperty("glpq3")).thenReturn(5);
        when(instance.getIntProperty("glpq3_p")).thenReturn(4);
        place(member, tower);
        place(leader, tower);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.walkToPortal(eq(member), any())).thenReturn(true);
            PartyQuestBot bot = new CrimsonwoodPQBot(member);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.enterPortal(member, top));
            when(instance.getIntProperty("glpq3_p")).thenReturn(5);
            bot.tickPartyQuest();
            place(leader, wind);
            when(instance.getIntProperty("glpq3")).thenReturn(4);
            bot.tickPartyQuest();
            when(instance.getIntProperty("glpq3")).thenReturn(5);
            when(wind.getEventInstance()).thenReturn(mock(EventInstanceManager.class));
            assertFalse(bot.hasPlayerInRun());
            actions.verify(() -> PqActions.enterPortal(member, exit), never());
            when(wind.getEventInstance()).thenReturn(instance);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.enterPortal(member, exit));
        }
    }

    @Test
    void crimsonwoodLeavesTheWavesToTheLeaderAndOnlyOpensBoxesAfterTheyEnter() {
        MapleMap hall = room(610030600);
        MapleMap passage = room(610030700);
        MapleMap bonus = room(610030800);
        Portal gate = door(hall, "next00", 999999999);
        Portal next = door(passage, "next00", 999999999);
        when(member.getJob()).thenReturn(Job.HERMIT);
        when(member.getEventInstance()).thenReturn(instance);
        place(member, hall);
        place(leader, hall);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class); var buffs = mockStatic(BotBuffDriver.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.walkToPortal(eq(member), any())).thenReturn(true);
            PartyQuestBot bot = new CrimsonwoodPQBot(member);
            for (int wave = 0; wave < 3; wave++) {
                when(instance.getIntProperty("glpq6")).thenReturn(wave);
                if (wave > 0) {
                    when(hall.getSpawnedMonstersOnMap()).thenReturn(4);
                    bot.tickPartyQuest();
                    when(hall.getSpawnedMonstersOnMap()).thenReturn(0);
                }
                bot.tickPartyQuest();
            }
            actions.verify(() -> PqActions.seekAndAttack(member), times(2));
            actions.verify(() -> PqActions.waitNearStageNpc(member, 9201115), times(3));
            actions.verify(() -> PqActions.talkTo(eq(member), eq(9201115), any(int[].class)), never());
            when(instance.getIntProperty("glpq6")).thenReturn(3);
            when(instance.isEventCleared()).thenReturn(true);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.enterPortal(member, gate), never());
            place(leader, passage);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.enterPortal(member, gate));
            place(member, passage);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.enterPortal(member, next), never());
            place(leader, bonus);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.enterPortal(member, next));
            actions.verify(() -> PqActions.workBonusBoxes(eq(member), any(), anyInt(), anyInt()), never());
            place(member, bonus);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.workBonusBoxes(member, bonus, 6102002, 6102005));
        }
    }

    @Test
    void balrogRegistersOnlyInvitedTeammatesAndWithdrawsOnPartyLoss() {
        var point = PqRecruitPoints.byName("BalrogBattle");
        assertEquals(105100100, point.recruitMap());
        assertEquals(5, point.botsToOffer(1));
        assertEquals(BotTypeManager.BotType.BALROG_PQ_BOT, PqBotSpawner.botTypeFor(point.name()));
        MapleMap lobby = mock(MapleMap.class);
        when(lobby.getId()).thenReturn(point.recruitMap());
        Channel channel = mock(Channel.class);
        when(lobby.getChannelServer()).thenReturn(channel);
        Expedition raid = mock(Expedition.class);
        when(channel.getExpeditions()).thenReturn(List.of(raid));
        when(raid.getLeader()).thenReturn(leader);
        when(raid.getRecruitingMap()).thenReturn(lobby);
        when(raid.isRegistering()).thenReturn(true);
        when(raid.getType()).thenReturn(ExpeditionType.BALROG_NORMAL);
        place(leader, lobby);
        place(member, lobby);
        when(member.getLevel()).thenReturn(75);
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = bot("balrog");
            when(member.getParty()).thenReturn(null);
            bot.tickLobby(member);
            when(member.getParty()).thenReturn(mock(Party.class));
            bot.tickLobby(member);
            when(member.getParty()).thenReturn(party);
            when(raid.getType()).thenReturn(ExpeditionType.BALROG_EASY);
            bot.tickLobby(member);
            when(raid.getType()).thenReturn(ExpeditionType.BALROG_NORMAL);
            when(raid.isRegistering()).thenReturn(false);
            bot.tickLobby(member);
            verify(raid, never()).addMember(member);

            when(raid.isRegistering()).thenReturn(true);
            when(raid.contains(member)).thenReturn(false, true);
            bot.tickLobby(member);
            bot.tickLobby(member);
            verify(raid).addMember(member);
            verify(raid, never()).removeMember(member);
            when(member.getParty()).thenReturn(null);
            bot.tickLobby(member);
            verify(raid).removeMember(member);
        }
    }

    @Test
    void balrogWaitsForAnEntryWarpButLeavesAnAbandonedFight() {
        MapleMap battle = room(105100300);
        MapleMap lobby = room(105100100);
        place(member, battle);
        place(leader, lobby);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getLeader()).thenReturn(leader);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class); var actions = mockStatic(PqActions.class);
             var buffs = mockStatic(BotBuffDriver.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            warps.when(() -> WarpCommands.mapForBot(member, 105100100)).thenReturn(lobby);
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            PartyQuestBot bot = bot("balrog");
            bot.setRunning(true);
            bot.tickPartyQuest();
            bot.grindTick();
            actions.verify(() -> PqActions.seekAndAttack(eq(member), eq(false), any(int[].class)), never());
            movement.verify(() -> GCMovement.changeMap(any(), any(), any()), never());
            place(leader, battle);
            bot.tickPartyQuest();
            bot.grindTick();
            place(leader, lobby);
            bot.grindTick(); // The combat sweep can run before the next stage tick.
            when(instance.getLeader()).thenReturn(member); // A leadership transfer cannot replace the human.
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.seekAndAttack(member));
            actions.verify(() -> PqActions.seekAndAttack(eq(member), eq(false), any(int[].class)));
            movement.verify(() -> GCMovement.changeMap(eq(member), same(lobby), any()));
        }
    }

    @Test
    void stoppingABalrogBotReleasesItsExpeditionSlot() {
        place(member, room(105100300));
        when(member.getEventInstance()).thenReturn(instance);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var speech = mockStatic(SocialCommands.class)) {
            bot("balrog").stopScheduledTask();
            verify(instance).unregisterPlayer(member);
            verify(instance).disposeIfEmpty();
        }
    }

    @Test
    void balrogBuffsAndFightsThenFollowsTheLeaderWithoutTakingThePortalReward() {
        MapleMap battle = room(105100300);
        MapleMap reward = room(105100301);
        MapleMap lobby = room(105100100);
        when(lobby.getEventInstance()).thenReturn(null);
        when(member.getEventInstance()).thenReturn(instance);
        place(member, battle);
        place(leader, battle);
        Portal out = door(reward, "out99", 999999999);
        Point exit = new Point(808, 129);
        when(out.getPosition()).thenReturn(exit);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class); var actions = mockStatic(PqActions.class);
             var buffs = mockStatic(BotBuffDriver.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            warps.when(() -> WarpCommands.mapForBot(member, 105100100)).thenReturn(lobby);
            PartyQuestBot bot = bot("balrog");
            bot.tickPartyQuest();
            assertTrue(bot.fightsOnSweep());
            assertEquals("BalrogBattle", bot.questChatPool(PartyQuestBot.Beat.WORKING));
            assertEquals(0, bot.steppedOnLootIds().length);
            when(instance.isEventCleared()).thenReturn(true);
            bot.tickPartyQuest();
            assertFalse(bot.fightsOnSweep());
            assertNull(bot.questChatPool(PartyQuestBot.Beat.WORKING));
            actions.verify(() -> PqActions.waitNearStageNpc(member, 1061018));
            place(leader, reward);
            actions.when(() -> PqActions.walkToNpc(member, 1061018)).thenReturn(false, true);
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(any(), any(), any()), never());
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(eq(member), same(reward), any()));

            place(member, reward);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitAtPuzzlePost(member, exit));
            actions.verify(() -> PqActions.enterPortal(any(), any()), never());
            place(leader, lobby);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.leaveEventInstance(member));
            movement.verify(() -> GCMovement.changeMap(eq(member), same(lobby), any()));
            buffs.verify(() -> BotBuffDriver.botBuff(member));
            actions.verify(() -> PqActions.seekAndAttack(member));
        }
    }

    @Test
    void papulatusKeepsHelpingTheOtherPlayerWhenTheLeaderLeavesFirst() {
        MapleMap bossRoom = room(220080001);
        MapleMap lobby = room(220080000);
        Character teammate = mock(Character.class);
        when(teammate.getId()).thenReturn(124);
        place(member, bossRoom);
        place(leader, bossRoom);
        place(teammate, bossRoom);
        var team = List.of(partyEntry(leader), partyEntry(teammate));
        when(party.getMembers()).thenReturn(team);
        try (var generation = mockStatic(BotGeneration.class); var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class)) {
            PartyQuestBot bot = bot("papulatus");
            bot.workStage();
            place(leader, lobby);
            bot.workStage();
            warps.verifyNoInteractions();

            place(teammate, lobby);
            bot.workStage();
            warps.verify(() -> WarpCommands.mapForBot(member, 220080000));
        }
    }

    @Test
    void ludiTowerKeepsClimbingWhenTheLeaderIsAlreadyPastIt() {
        MapleMap tower = room(922010600);
        place(member, tower);
        place(leader, room(922010700));
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.getProperty("6stageclear")).thenReturn("true");
        when(member.getPosition()).thenReturn(new Point(0, -100));
        Portal rung = door(tower, "h000", tower.getId());
        Portal exit = door(tower, "next00", 922010700);
        when(rung.getTarget()).thenReturn("next00");
        when(exit.getPosition()).thenReturn(new Point(0, -300));
        when(tower.getPortals()).thenReturn(List.of(rung, exit));
        try (var generation = mockStatic(BotGeneration.class); var actions = mockStatic(PqActions.class);
             var movement = mockStatic(GCMovement.class)) {
            actions.when(() -> PqActions.readEimString(member, "6stageclear")).thenReturn("true");
            new LudiPQBot(member).tickPartyQuest();
            actions.verify(() -> PqActions.walkThroughPortal(member, rung));
            actions.verify(() -> PqActions.walkToPortal(member, exit), never());
        }
    }

    @Test
    void ludiTrapRoomUsesItsOwnDoorAndTheSharedWalkToPortalRule() {
        MapleMap trap = room(LudiPqData.TRAP_ROOM);
        place(member, trap);
        when(member.getPosition()).thenReturn(new Point(0, 0));
        Portal exit = door(trap, "out00", LudiPqData.STAGE_2);
        Point position = new Point(100, 0);
        when(exit.getPosition()).thenReturn(position);
        try (var actions = mockStatic(PqActions.class); var movement = mockStatic(GCMovement.class)) {
            actions.when(() -> PqActions.readEimString(member, "2stageclear")).thenReturn("true");
            movement.when(() -> GCMovement.portalApproachPoint(trap, exit)).thenReturn(position);
            LudiStages.workTrapRoom(member);
            actions.verify(() -> PqActions.walkThroughPortal(member, exit));
            actions.verify(() -> PqActions.enterPortal(member, exit), never());
        }
    }

    @Test
    void ludiSubroomChoosesTheReachableExitEvenAfterStageClear() {
        MapleMap subroom = room(LudiPqData.STAGE5_ROOM_FIRST);
        place(member, subroom);
        place(leader, room(LudiPqData.STAGE_5));
        when(member.getPosition()).thenReturn(new Point(100, -120));
        Portal upper = door(subroom, "out00", LudiPqData.STAGE_5);
        Portal lower = door(subroom, "out01", LudiPqData.STAGE_5);
        Point upperPosition = new Point(100, -900);
        Point lowerPosition = new Point(200, -100);
        when(upper.getPosition()).thenReturn(upperPosition);
        when(lower.getPosition()).thenReturn(lowerPosition);
        when(subroom.getPortals()).thenReturn(List.of(upper, lower));

        try (var generation = mockStatic(BotGeneration.class); var actions = mockStatic(PqActions.class);
             var movement = mockStatic(GCMovement.class)) {
            actions.when(() -> PqActions.readEimString(member, "5stageclear")).thenReturn("true");
            movement.when(() -> GCMovement.hasMoveTarget(member)).thenReturn(true);
            movement.when(() -> GCMovement.portalApproachPoint(subroom, upper)).thenReturn(upperPosition);
            movement.when(() -> GCMovement.portalApproachPoint(subroom, lower)).thenReturn(lowerPosition);
            movement.when(() -> GCMovement.canPathTo(member, lowerPosition.x, lowerPosition.y)).thenReturn(true);
            new LudiPQBot(member).tickPartyQuest();

            actions.verify(() -> PqActions.walkThroughPortal(member, lower));
            actions.verify(() -> PqActions.walkToPortal(member, upper), never());
        } finally {
            LudiStages.releaseRoomState(BOT_ID);
        }
    }

    @ParameterizedTest
    @EnumSource(value = OPQBot.OPQBotState.class, names = {"STAGE_1_RETURN", "STAGE_1_WAIT"})
    void orbisCloudStageGoesThroughTheTowerDoorAsSoonAsEakClearsIt(OPQBot.OPQBotState state) {
        MapleMap clouds = room(OrbisPqData.STAGE_CLOUDS);
        MapleMap tower = room(OrbisPqData.TOWER_MAP);
        place(member, clouds);
        place(leader, clouds);
        when(member.getEventInstance()).thenReturn(instance);
        Portal exit = door(clouds, "in00", OrbisPqData.TOWER_MAP);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.readEimInt(member, "statusStg0", -1)).thenReturn(-1);
            actions.when(() -> PqActions.partyLeader(member)).thenReturn(leader);
            actions.when(() -> PqActions.walkThroughPortal(member, exit)).thenAnswer(call -> {
                place(member, tower);
                return null;
            });
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(state);
            bot.updateState();
            assertSame(clouds, member.getMap());

            actions.when(() -> PqActions.readEimInt(member, "statusStg0", -1)).thenReturn(1);
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.STAGE_1_TRANSITION, bot.getOPQBotState());
            assertSame(tower, member.getMap());
        }
    }

    @ParameterizedTest
    @CsvSource({"920010300,2", "920010500,4", "920010600,5", "920010700,6"})
    void orbisLeavesClearedMiddleRoomsBeforeTheLeader(int mapId, int stage) {
        MapleMap cleared = room(mapId);
        place(member, cleared);
        place(leader, cleared);
        Portal exit = door(cleared, "st00", 999999999);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            for (int i = 1; i <= stage; i++) {
                String key = "statusStg" + i;
                actions.when(() -> PqActions.readEimInt(member, key, -1)).thenReturn(1);
            }
            actions.when(() -> PqActions.partyLeader(member)).thenReturn(leader);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);

            bot.updateState();
            actions.verify(() -> PqActions.walkThroughPortal(member, exit));
        }
    }

    @Test
    void orbisCancelsTheTrapWalkWhenPapaPixieSpawns() {
        MapleMap room = room(OrbisPqData.STAGE_PAPA);
        place(member, room);
        place(leader, room);
        when(member.getClient()).thenReturn(mock(Client.class));
        when(member.getEventInstance()).thenReturn(instance);
        when(member.getPosition()).thenReturn(new Point(0, 0));
        when(member.getItemQuantity(OrbisPqData.PAPA_TRAP_ITEM, false)).thenReturn(1);
        when(instance.getIntProperty("statusStg7")).thenReturn(-1);

        Reactor trap = orbisReactor(room, OrbisPqData.PAPA_TRAP, 71, 250);
        Reactor spare = orbisReactor(room, OrbisPqData.PAPA_TRAP, 72, 350);
        Reactor spring = orbisReactor(room, OrbisPqData.PAPA_SPRING_REACTOR, 73, -750);
        when(room.getAllReactors()).thenReturn(List.of(trap, spare, spring));
        when(room.getReactorById(OrbisPqData.PAPA_SPRING_REACTOR)).thenReturn(spring);
        when(room.getReactorsByIdRange(OrbisPqData.PAPA_TRAP, OrbisPqData.PAPA_TRAP)).thenReturn(List.of(trap, spare));
        when(trap.getReactorType()).thenReturn(100);
        when(trap.getReactItem((byte) 0)).thenReturn(new Pair<>(OrbisPqData.PAPA_TRAP_ITEM, 1));
        when(trap.getArea()).thenReturn(new Rectangle(220, -30, 60, 60));
        when(spare.getReactorType()).thenReturn(100);
        when(spring.getReactorType()).thenReturn(100);

        try (var generation = mockStatic(BotGeneration.class);
             var executors = mockStatic(ExecutorServiceManager.class);
             var movement = mockStatic(GCMovement.class);
             var attacks = mockStatic(BotAttackDriver.class)) {
            executors.when(ExecutorServiceManager::getScheduledExecutorService)
                    .thenReturn(mock(ScheduledExecutorService.class));
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            try {
                bot.updateState();
                movement.verify(() -> GCMovement.move(eq(member), eq(250), eq(0), any(), any()));
                MapleMap previousRoom = room(OrbisPqData.STAGE_PAPA);
                PqActions.stopObsoleteReactorFeed(member, previousRoom, new int[0]);
                assertTrue(PqActions.movementShielded(BOT_ID));

                Monster papa = mock(Monster.class);
                when(room.getMonsterById(OrbisPqData.PAPA_MOB_LOW)).thenReturn(papa);
                when(papa.isAlive()).thenReturn(true);
                when(trap.getState()).thenReturn((byte) 1);
                when(trap.getReactorType()).thenReturn(999);

                bot.grindTick();
                bot.updateState();
                movement.verify(() -> GCMovement.stopIfTarget(member, new Point(250, 0)));
                assertFalse(PqActions.movementShielded(BOT_ID));
                attacks.verify(() -> BotAttackDriver.botAttack(member));
                verify(spring, times(1)).getReactItem((byte) 0);

                when(papa.isAlive()).thenReturn(false);
                bot.updateState();
                verify(spring, times(2)).getReactItem((byte) 0);
                verify(spare, never()).getReactItem((byte) 0);
            } finally {
                bot.stopScheduledTask();
            }
        }
    }

    private enum PapaPlanting { BOT, PLAYER, PLAYER_REPLANTS, UNKNOWN }

    @ParameterizedTest
    @EnumSource(PapaPlanting.class)
    void orbisKeepsTheBossPrizeWithItsPlanterThroughTheStatue(PapaPlanting planting) {
        MapleMap papa = room(OrbisPqData.STAGE_PAPA);
        MapleMap tower = room(OrbisPqData.TOWER_MAP);
        Character teammate = mock(Character.class);
        when(teammate.getId()).thenReturn(BOT_ID + 1);
        when(teammate.getParty()).thenReturn(party);
        when(teammate.getHp()).thenReturn(100);
        when(teammate.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        for (Character participant : List.of(member, teammate, leader)) {
            place(participant, papa);
            when(participant.getEventInstance()).thenReturn(instance);
            when(participant.getClient()).thenReturn(mock(Client.class));
        }
        Portal exit = door(papa, "in00", 999999999);
        int springId = OrbisPqData.PAPA_SPRING_REACTOR;
        Reactor spring = orbisReactor(papa, springId, 71, 0);
        when(papa.getReactorById(springId)).thenReturn(spring);
        when(spring.getReactorType()).thenReturn(100);
        Rectangle trigger = new Rectangle(-50, -50, 100, 100);
        when(spring.getArea()).thenReturn(trigger);
        int seedId = OrbisPqData.PAPA_SEED;
        Character dropper = planting == PapaPlanting.PLAYER ? leader : teammate;
        MapItem seed = new MapItem(new Item(seedId, (short) 0, (short) 1), new Point(),
                dropper, dropper, dropper.getClient(), (byte) 2, dropper == leader);
        List<MapObject> floor = new ArrayList<>();
        when(papa.getMapObjectsInRect(trigger, List.of(MapObjectType.ITEM))).thenAnswer(call -> List.copyOf(floor));
        var observedSeed = new AtomicReference<>();
        doAnswer(call -> {
            observedSeed.set(call.getArgument(1));
            return null;
        }).when(instance).setObjectProperty(anyString(), nullable(Object.class));
        when(instance.getObjectProperty(anyString())).thenAnswer(call -> observedSeed.get());
        when(instance.getIntProperty(anyString())).thenReturn(1);
        when(instance.getIntProperty("statusStg7")).thenReturn(-1);
        when(instance.getIntProperty("statusStg8")).thenReturn(-1);
        when(instance.getProperty(startsWith("solomapling.opq.collected."))).thenReturn("true");
        when(instance.getPlayers()).thenReturn(List.of(member, teammate, leader));
        int finalPiece = OrbisPqData.STATUE_PIECE_8;
        int[] prizeLoot = {finalPiece};
        int baseId = OrbisPqData.STATUE_BASE_REACTOR;
        Reactor base = orbisReactor(tower, baseId, 72, 0);
        when(tower.getReactorsByIdRange(baseId, baseId)).thenReturn(List.of(base));
        when(base.getReactorType()).thenReturn(100);
        when(base.getArea()).thenReturn(trigger);
        when(base.getReactItem((byte) 0)).thenReturn(new Pair<>(finalPiece, 1));
        try (var generation = mockStatic(BotGeneration.class);
             var executors = mockStatic(ExecutorServiceManager.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            executors.when(ExecutorServiceManager::getScheduledExecutorService)
                    .thenReturn(mock(ScheduledExecutorService.class));
            movement.when(() -> GCMovement.hasGraph(any(Character.class))).thenReturn(true);
            actions.when(() -> PqActions.feedReactorStep(member, spring, seedId, null))
                    .thenReturn(PqActions.FeedResult.WORKING); // approaching or waiting, no seed yet
            if (dropper == teammate && planting != PapaPlanting.UNKNOWN) {
                actions.when(() -> PqActions.feedReactorStep(teammate, spring, seedId, null)).thenAnswer(call -> {
                    floor.add(seed);
                    return PqActions.FeedResult.WORKING;
                });
            }
            actions.when(() -> PqActions.findReactorOffering(papa, trigger, seedId, 1)).thenCallRealMethod();
            actions.when(() -> PqActions.countItem(any(Character.class), anyInt())).thenCallRealMethod();
            actions.when(() -> PqActions.readEimInt(any(Character.class), anyString(), anyInt()))
                    .thenAnswer(call -> instance.getIntProperty(call.getArgument(1)));
            actions.when(() -> PqActions.collectReactorLoot(teammate, prizeLoot)).thenReturn(PqActions.LootBeat.NONE);
            OPQBot bot = new OPQBot(member);
            OPQBot plantingBot = new OPQBot(teammate);
            bot.setRunning(true);
            plantingBot.setRunning(true);
            try {
                bot.updateState();
                actions.verify(() -> PqActions.feedReactorStep(member, spring, seedId, null));
                actions.verify(() -> PqActions.workActiveReactors(member, papa, springId), never());

                if (planting != PapaPlanting.UNKNOWN) {
                    if (dropper == leader) floor.add(seed);
                    plantingBot.updateState();
                    seed.setPickedUp(true);
                    floor.clear();
                }
                if (planting == PapaPlanting.PLAYER_REPLANTS) {
                    // The player picked up the bot's offering and replanted it between stage ticks.
                    seed.getItem().setPosition((short) 1);
                }

                when(spring.getState()).thenReturn((byte) 1);
                when(spring.getReactorType()).thenReturn(0);
                bot.updateState();
                plantingBot.updateState();
                actions.verify(() -> PqActions.workActiveReactors(member, papa, springId), never());
                boolean botPlanted = planting == PapaPlanting.BOT;
                int ownerActions = botPlanted ? 1 : 0;
                actions.verify(() -> PqActions.workActiveReactors(teammate, papa, springId), times(ownerActions));
                actions.when(() -> PqActions.reactorBeatArmed(any(Character.class))).thenReturn(true);
                bot.grindTick();
                plantingBot.grindTick();
                actions.verify(() -> PqActions.workReactorOnBeat(member), never());
                actions.verify(() -> PqActions.workReactorOnBeat(teammate), times(ownerActions));

                when(teammate.getEventInstance()).thenReturn(null); // unregistered before being warped out
                plantingBot.grindTick();
                bot.updateState();
                actions.verify(() -> PqActions.workReactorOnBeat(teammate), times(ownerActions));
                actions.verify(() -> PqActions.workActiveReactors(member, papa, springId), never());

                when(instance.getIntProperty("statusStg7")).thenReturn(1);
                actions.when(() -> PqActions.reactorBeatArmed(any(Character.class))).thenReturn(false);
                bot.updateState();
                plantingBot.updateState();
                actions.verify(() -> PqActions.collectReactorLoot(any(Character.class), eq(prizeLoot)), never());
                when(teammate.getEventInstance()).thenReturn(instance);

                if (botPlanted) {
                    assertTrue(plantingBot.status().apply(Disease.STUN, mock(MobSkill.class)));
                    plantingBot.updateState();
                    bot.updateState();
                    actions.verify(() -> PqActions.collectReactorLoot(any(Character.class), eq(prizeLoot)), never());
                    plantingBot.status().clearAll();
                }

                Character prizeOwner = botPlanted ? teammate : leader;
                MapItem prize = new MapItem(new Item(finalPiece, (short) 0, (short) 1), new Point(),
                        spring, prizeOwner, prizeOwner.getClient(), (byte) 2, false);
                assertFalse(DropCommands.botCanLoot(member, prize));
                assertEquals(botPlanted, DropCommands.botCanLoot(teammate, prize));
                bot.updateState();
                plantingBot.updateState();
                actions.verify(() -> PqActions.collectReactorLoot(member, prizeLoot), never());
                actions.verify(() -> PqActions.collectReactorLoot(teammate, prizeLoot), times(ownerActions));
                actions.verify(() -> PqActions.walkToPortal(any(Character.class), eq(exit)), never());

                if (botPlanted) {
                    actions.when(() -> PqActions.collectReactorLoot(teammate, prizeLoot)).thenAnswer(call -> {
                        when(teammate.getItemQuantity(finalPiece, false)).thenReturn(1);
                        return PqActions.LootBeat.PICKED_UP;
                    });
                    plantingBot.updateState();
                    actions.when(() -> PqActions.walkToPortal(teammate, exit)).thenReturn(true);
                    doAnswer(call -> {
                        place(member, tower);
                        place(teammate, tower);
                        return null;
                    }).when(instance).warpEventTeam(OrbisPqData.STAGE_PAPA, OrbisPqData.TOWER_MAP);
                    plantingBot.updateState();
                    actions.verify(() -> PqActions.walkToPortal(teammate, exit));
                } else {
                    place(member, tower); // the player took the garden portal
                    place(teammate, tower);
                }
                verify(instance, times(ownerActions)).warpEventTeam(OrbisPqData.STAGE_PAPA, OrbisPqData.TOWER_MAP);
                assertSame(tower, teammate.getMap());

                // Even a different bot already holding the item cannot submit it.
                when(member.getItemQuantity(finalPiece, false)).thenReturn(1);
                bot.updateState();
                plantingBot.updateState();
                actions.verify(() -> PqActions.feedReactorStep(eq(member), eq(base), eq(finalPiece), any(Point.class)), never());
                actions.verify(() -> PqActions.feedReactorStep(eq(teammate), eq(base), eq(finalPiece), any(Point.class)),
                        times(ownerActions));
            } finally {
                bot.stopScheduledTask();
                plantingBot.stopScheduledTask();
            }
        }
    }

    @Test
    void henesysChatSwitchesFromPlantingToGuardingInTheSameRoom() {
        place(member, room(HenesysPqData.ENTRY_MAP));
        when(member.getEventInstance()).thenReturn(instance);
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = new HenesysPQBot(member);
            when(instance.getIntProperty("stage")).thenReturn(HenesysPqData.FLOWERS_TO_BLOOM - 1);
            assertEquals("HenesysPQ", bot.questChatPool(PartyQuestBot.Beat.WORKING));

            when(instance.getIntProperty("stage")).thenReturn(HenesysPqData.FLOWERS_TO_BLOOM);
            assertEquals("HenesysPQ.guard", bot.questChatPool(PartyQuestBot.Beat.START));
            assertEquals("HenesysPQ.guard", bot.questChatPool(PartyQuestBot.Beat.WORKING));
            assertEquals("HenesysPQ.guard", bot.questChatPool(PartyQuestBot.Beat.CLEAR));

            when(instance.getProperty("1stageclear")).thenReturn("true");
            assertNull(bot.questChatPool(PartyQuestBot.Beat.WORKING));
            assertEquals("HenesysPQ", bot.questChatPool(PartyQuestBot.Beat.CLEAR));

            place(member, room(HenesysPqData.BONUS_MAP));
            assertNull(bot.questChatPool(PartyQuestBot.Beat.WORKING));
        }
    }

    @ParameterizedTest
    @CsvSource(value = {
            "kerning,103000800,KerningPQ", "kerning,103000802,KerningPQ.puzzle", "kerning,103000804,KerningPQ.boss",
            "ludi,922010600,generic", "ludi,922010800,generic",
            "amoria,670010400,AmoriaPQ.ropes", "ellin,930000300,EllinPQ.maze",
            "magatia,926110100,MagatiaPQ.beakers", "magatia,926100303,MagatiaPQ.lanes",
            "pirate,925100100,PiratePQ", "pirate,925100400,PiratePQ.keys", "pirate,925100600,generic",
            "horntail,240050300,generic", "bossrush,970030001,generic", "papulatus,220080001,generic"
    }, nullValues = "generic")
    void ambientWorkChatUsesTheCurrentRoomInsteadOfAnEarlierObjective(String type, int mapId, String pool) {
        place(member, room(mapId));
        when(member.getEventInstance()).thenReturn(instance);
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = bot(type);
            assertEquals(pool, bot.questChatPool(PartyQuestBot.Beat.WORKING));
        }
    }

    @Test
    void aClearedAmoriaPuzzleStopsUsingItsPositioningInstructions() {
        place(member, room(670010400));
        when(member.getEventInstance()).thenReturn(instance);
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = new AmoriaPQBot(member);
            assertEquals("AmoriaPQ.ropes", bot.questChatPool(PartyQuestBot.Beat.WORKING));
            when(instance.getProperty("3stageclear")).thenReturn("true");
            assertNull(bot.questChatPool(PartyQuestBot.Beat.WORKING));
        }
    }

    @Test
    void ludiCollectsOnlyPassesAndDoesNotOptInDuringPuzzlesOrRewards() {
        place(member, room(LudiPqData.ENTRY_MAP));
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = new LudiPQBot(member);
            assertArrayEquals(new int[]{LudiPqData.PASS}, bot.steppedOnLootIds());
            for (int id : new int[]{LudiPqData.STAGE_6, LudiPqData.STAGE_8, LudiPqData.STAGE_9,
                    LudiPqData.BONUS_MAP, LudiPqData.BONUS_TAIL_MAP}) {
                place(member, room(id));
                assertEquals(0, bot.steppedOnLootIds().length, "room " + id);
            }
        }
    }

    @Test
    void ludiFightingChatterDoesNotFollowTheBotIntoTheGuardRoom() {
        MapleMap entrance = room(LudiPqData.ENTRY_MAP);
        MapleMap stealth = room(LudiPqData.STAGE_5);
        var mob = mock(org.gms.server.life.Monster.class);
        when(mob.isAlive()).thenReturn(true);
        when(entrance.getAllMonsters()).thenReturn(List.of(mob));
        when(stealth.getAllMonsters()).thenReturn(List.of(mob));
        place(member, entrance);
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = new LudiPQBot(member);
            assertEquals("LudiPQ", bot.questChatPool(PartyQuestBot.Beat.WORKING));
            place(member, stealth);
            assertNull(bot.questChatPool(PartyQuestBot.Beat.WORKING));
        }
    }

    @Test
    void kerningWaitsForClotoUntilAPlayerReachesTheBonus() {
        MapleMap boss = room(KerningPqData.STAGE_5);
        MapleMap bonus = room(KerningPqData.BONUS_MAP);
        place(member, boss);
        place(leader, boss);
        when(instance.isEventCleared()).thenReturn(true);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.readEimString(member, "5stageclear")).thenReturn("true");
            actions.when(() -> PqActions.talkTo(member, KerningPqData.NPC_CLOTO, 0)).thenAnswer(call -> {
                place(member, bonus);
                return true;
            });
            PartyQuestBot bot = new KerningPQBot(member);

            bot.tickPartyQuest();
            assertSame(boss, member.getMap());
            actions.verify(() -> PqActions.waitNearStageNpc(member, KerningPqData.NPC_CLOTO));
            movement.verify(() -> GCMovement.changeMap(any(), any(), any()), never());

            place(leader, bonus);
            bot.tickPartyQuest();
            assertSame(bonus, member.getMap());
        }
    }

    @Test
    void kerningBonusBotsStopAndReturnWhenTheLastHumanLeavesTheRoom() {
        MapleMap bonus = room(KerningPqData.BONUS_MAP);
        MapleMap exit = room(KerningPqData.EXIT_MAP);
        MapleMap town = room(KerningPqData.RECRUIT_MAP);
        when(exit.getEventInstance()).thenReturn(null);
        when(town.getEventInstance()).thenReturn(null);
        place(leader, exit);

        Character teammate = mock(Character.class);
        when(teammate.getId()).thenReturn(124);
        place(teammate, bonus);
        Character anotherBot = mock(Character.class);
        when(anotherBot.getId()).thenReturn(BOT_ID + 1);
        when(anotherBot.getParty()).thenReturn(party);
        when(anotherBot.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        when(anotherBot.getHp()).thenReturn(100);
        var captain = party.getLeader();
        var members = List.of(captain, partyEntry(teammate), partyEntry(member), partyEntry(anotherBot));
        when(party.getMembers()).thenReturn(members);
        when(instance.isEventCleared()).thenReturn(true);
        when(instance.getPlayerCount()).thenReturn(2, 1);

        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(any(), any())).thenCallRealMethod();
            actions.when(() -> PqActions.leaveEventInstance(any())).thenCallRealMethod();
            movement.when(() -> GCMovement.hasGraph(any())).thenReturn(true);
            warps.when(() -> WarpCommands.mapForBot(any(), eq(KerningPqData.RECRUIT_MAP))).thenReturn(town);
            movement.when(() -> GCMovement.changeMap(any(), same(town), isNull())).thenAnswer(call -> {
                place(call.getArgument(0), town);
                return null;
            });
            var bots = List.of(new KerningPQBot(member), new KerningPQBot(anotherBot));
            for (PartyQuestBot bot : bots) {
                Character character = bot.getChr();
                place(character, bonus);
                when(character.getEventInstance()).thenReturn(instance);
                bot.setRunning(true);
                bot.tickPartyQuest();
                bot.grindTick();
                assertSame(bonus, character.getMap());
                actions.verify(() -> PqActions.seekAndAttack(eq(character), eq(false), any(int[].class)));
            }

            // A teammate elsewhere in this run must not keep the bonus room active.
            place(teammate, room(KerningPqData.STAGE_5));
            actions.clearInvocations();
            bots.forEach(PartyQuestBot::grindTick);
            actions.verify(() -> PqActions.seekAndAttack(any(), anyBoolean(), any(int[].class)), never());
            actions.verify(() -> PqActions.stopHunting(member));
            actions.verify(() -> PqActions.stopHunting(anotherBot));

            bots.forEach(PartyQuestBot::tickPartyQuest);
            assertSame(town, member.getMap());
            assertSame(town, anotherBot.getMap());
            actions.verify(() -> PqActions.seekAndAttack(any()), never());
            actions.verify(() -> PqActions.talkTo(any(), eq(KerningPqData.NPC_NELLA), eq(0)), never());
            verify(instance).unregisterPlayer(member);
            verify(instance).unregisterPlayer(anotherBot);
            verify(instance, times(2)).disposeIfEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "kerning,103000804,9020001,103000000",
            "kerning,103000890,9020002,103000000",
            "ludi,922011100,2040035,221024500",
            "henesys,910010100,1012112,100000200",
            "henesys,910010400,1012112,100000200",
            "pirate,925100600,2094001,251010404",
            "magatia,926110600,2112018,261000021",
            "magatia,926100600,2112018,261000011",
            "horntail,240050400,2083002,240050000",
            "papulatus,220080001,2041025,220080000",
            "balrog,105100300,1061018,105100100",
            "pyramid,926010001,2103013,926010000",
            "bossrush,970030001,9000037,970030000"
    })
    void eachBotGathersAtItsOwnJudgeUntilTheLastTeammateLeaves(
            String type, int rewardMap, int npc, int lobbyMap) {
        MapleMap reward = room(rewardMap);
        MapleMap lobby = room(lobbyMap);
        when(lobby.getEventInstance()).thenReturn(null);
        when(member.getEventInstance()).thenReturn(instance);
        when(instance.isEventCleared()).thenReturn(true);
        Character teammate = mock(Character.class);
        when(teammate.getId()).thenReturn(124);
        PartyCharacter second = mock(PartyCharacter.class);
        when(second.getId()).thenReturn(124);
        when(second.getPlayer()).thenReturn(teammate);
        PartyCharacter captain = party.getLeader();
        when(party.getMembers()).thenReturn(List.of(captain, second));
        place(leader, lobby);
        place(teammate, reward);
        place(member, lobby); // Magatia remembers the side from which this bot was recruited

        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            if (rewardMap == KerningPqData.STAGE_5) {
                actions.when(() -> PqActions.readEimString(member, "5stageclear")).thenReturn("true");
            }
            warps.when(() -> WarpCommands.mapForBot(member, lobbyMap)).thenReturn(lobby);
            PartyQuestBot bot = bot(type);
            place(member, reward);

            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitNearStageNpc(member, npc));
            movement.verify(() -> GCMovement.changeMap(any(), any(), any()), never());

            MapleMap otherInstance = room(rewardMap);
            when(otherInstance.getEventInstance()).thenReturn(mock(EventInstanceManager.class));
            place(teammate, otherInstance);
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(eq(member), same(lobby), any()));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "amoria,670010700",
            "bossrush,970032700",
            "zakum,280010000",
            "ludi,922011100"
    })
    void aClearedRunWithNoPlayersReturnsBotsBeforeRoomWork(String type, int mapId) {
        MapleMap here = room(mapId);
        MapleMap otherRun = room(mapId);
        when(otherRun.getEventInstance()).thenReturn(mock(EventInstanceManager.class));
        when(instance.isEventCleared()).thenReturn(true);
        place(member, here);
        place(leader, otherRun);
        MapleMap lobby = mock(MapleMap.class);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            PartyQuestBot bot = bot(type);
            int lobbyId = bot.lobbyMapId();
            warps.when(() -> WarpCommands.mapForBot(member, lobbyId)).thenReturn(lobby);
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            bot.setRunning(true);

            bot.grindTick();
            actions.verify(() -> PqActions.stopHunting(member));
            actions.verify(() -> PqActions.seekAndAttack(eq(member), anyBoolean(), any(int[].class)), never());
            bot.tickPartyQuest();

            movement.verify(() -> GCMovement.ensureGraph(member), never());
            actions.verify(() -> PqActions.leaveEventInstance(member));
            movement.verify(() -> GCMovement.changeMap(member, lobby, null));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "henesys,910010200,910010100",
            "ludi,922011000,922011100",
            "amoria,670010750,670010700",
            "amoria,670010800,670010700"
    })
    void bonusWorkNeedsAHumanTeammateInTheSameRoom(String type, int mapId, int nextMapId) {
        MapleMap bonus = room(mapId);
        place(member, bonus);
        MapleMap nextRoom = room(nextMapId);
        place(leader, nextRoom); // The host has not finished warping the team yet.
        when(instance.isEventCleared()).thenReturn(true);
        MapleMap lobby = mock(MapleMap.class);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            PartyQuestBot bot = bot(type);
            int lobbyId = bot.lobbyMapId();
            warps.when(() -> WarpCommands.mapForBot(member, lobbyId)).thenReturn(lobby);

            assertFalse(bot.fightsOnSweep());
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(member, lobby, null), never());

            place(leader, bonus);
            assertTrue(bot.fightsOnSweep());
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(member, lobby, null), never());

            place(leader, nextRoom);
            assertFalse(bot.fightsOnSweep());
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(member, lobby, null));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "ellin,930000800,east00",
            "magatia,926110700,out00",
            "magatia,926100700,out00",
            "dojang,925020002,out00",
            "dojang,925020003,out00"
    })
    void botsInAPublicResultRoomDoNotDependOnTheExitPortal(String type, int mapId, String portalName) {
        MapleMap exit = room(mapId);
        when(exit.getEventInstance()).thenReturn(null); // Even a public exit cannot hold the bot.
        place(member, room(mapId == 926100700 ? 261000011 : 261000021));
        place(leader, exit);
        Portal portal = door(exit, portalName, 999999999);
        Point post = new Point(50, 0);
        when(portal.getPosition()).thenReturn(post);
        MapleMap lobby = mock(MapleMap.class);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            PartyQuestBot bot = bot(type);
            place(member, exit);
            int lobbyId = bot.lobbyMapId();
            warps.when(() -> WarpCommands.mapForBot(member, lobbyId)).thenReturn(lobby);

            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitAtPuzzlePost(member, post));
            movement.verify(() -> GCMovement.changeMap(member, lobby, null), never());

            place(leader, lobby);
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(member, lobby, null));
            actions.verify(() -> PqActions.walkThroughPortal(member, portal), never());
            actions.verify(() -> PqActions.talkTo(any(), anyInt(), any(int[].class)), never());
        }
    }

    @Test
    void bonusBoxesSplitTheHighestShelfAndHandOffAFailedClimb() {
        MapleMap room = room(670010800);
        Character peer = mock(Character.class);
        when(peer.getId()).thenReturn(BOT_ID + 1);
        when(peer.getHp()).thenReturn(100);
        when(peer.getParty()).thenReturn(party);
        when(peer.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        place(member, room);
        place(peer, room);
        when(member.getPosition()).thenReturn(new Point());
        when(peer.getPosition()).thenReturn(new Point());
        var members = List.of(partyEntry(member), partyEntry(peer));
        when(party.getMembers()).thenReturn(members);
        Reactor low = orbisReactor(room, 6702003, 41, 10);
        Reactor far = orbisReactor(room, 6702007, 42, 800);
        Reactor near = orbisReactor(room, 6702012, 43, 200);
        when(far.getPosition()).thenReturn(new Point(800, -401));
        when(near.getPosition()).thenReturn(new Point(200, -400));
        when(room.getReactorsByIdRange(6702003, 6702012)).thenReturn(List.of(low, far, near));
        try (var bots = mockStatic(CharacterStorage.class); var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class)) {
            var first = new AmoriaPQBot(member);
            var second = new AmoriaPQBot(peer);
            first.setRunning(true);
            second.setRunning(true);
            bots.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(first);
            bots.when(() -> CharacterStorage.getBotById(BOT_ID + 1)).thenReturn(second);
            movement.<Predicate<Point>>when(() -> GCMovement.reachableFrom(any())).thenReturn(point -> true);
            movement.when(() -> GCMovement.groundPointBelow(room, 800, -401)).thenReturn(new Point(800, -400));
            movement.when(() -> GCMovement.move(eq(member), eq(200), eq(-400), any(), any())).thenAnswer(call -> {
                call.<Runnable>getArgument(4).run();
                return null;
            });
            PqActions.workBonusBoxes(member, room, 6702003, 6702012);
            PqActions.workBonusBoxes(peer, room, 6702003, 6702012);
            movement.verify(() -> GCMovement.move(eq(member), eq(200), eq(-400), any(), any()));
            movement.verify(() -> GCMovement.move(eq(peer), eq(800), eq(-400), any(), any()));

            PqActions.workReactorOnBeat(member); // second failed approach
            PqActions.workReactorOnBeat(member);
            assertFalse(PqActions.reactorBeatArmed(member));
            PqActions.workBonusBoxes(member, room, 6702003, 6702012);
            movement.verify(() -> GCMovement.move(eq(member), eq(10), eq(0), any(), any()));

            PqActions.workBonusBoxes(peer, room, 6702003, 6702012);
            movement.verify(() -> GCMovement.move(eq(peer), eq(200), eq(-400), any(), any()), never());
            when(far.isActive()).thenReturn(false);
            PqActions.workBonusBoxes(peer, room, 6702003, 6702012);
            movement.verify(() -> GCMovement.move(eq(peer), eq(200), eq(-400), any(), any()));

            when(near.isActive()).thenReturn(false);
            assertTrue(PqActions.workBonusBoxes(peer, room, 6702003, 6702012));
            assertFalse(PqActions.reactorBeatArmed(peer), "the only remaining box already has a worker");
            place(member, room(670010800)); // same map ID, different instance
            PqActions.workBonusBoxes(peer, room, 6702003, 6702012);
            movement.verify(() -> GCMovement.move(eq(peer), eq(10), eq(0), any(), any()));

            place(member, room);
            assertFalse(PqActions.reactorBeatArmed(member), "returning to the room must not restore the old claim");
            second.setRunning(false); // still in the room, but no longer taking swings
            PqActions.workBonusBoxes(member, room, 6702003, 6702012);
            assertTrue(PqActions.reactorBeatArmed(member));
            assertFalse(PqActions.reactorBeatArmed(peer));
            second.setRunning(true);
            PqActions.workBonusBoxes(peer, room, 6702003, 6702012);
            assertFalse(PqActions.reactorBeatArmed(peer), "resuming must not reclaim the handed-off box");
        } finally {
            for (int id : new int[]{BOT_ID, BOT_ID + 1}) {
                PqActions.clearReactorBeat(id);
                PqActions.clearSeekState(id);
            }
        }
    }

    @Test
    void orbisBreaksTheTreasureBoxWithoutWarpingOutOfTheSameRoom() {
        MapleMap treasure = room(OrbisPqData.TREASURE_MAP);
        int boxId = OrbisPqData.TREASURE_BOX;
        place(member, treasure);
        place(leader, treasure);
        when(member.getPosition()).thenReturn(new Point(0, 0));
        when(instance.isEventCleared()).thenReturn(true);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            actions.when(() -> PqActions.workBonusBoxes(member, treasure, boxId, boxId)).thenReturn(true);
            actions.when(() -> PqActions.reactorBeatArmed(member)).thenReturn(true);
            movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);

            bot.updateState();
            bot.grindTick();
            actions.verify(() -> PqActions.workBonusBoxes(member, treasure, boxId, boxId));
            actions.verify(() -> PqActions.workReactorOnBeat(member));
            movement.verify(() -> GCMovement.changeMap(any(), any(), any()), never());

            MapleMap prize = room(OrbisPqData.REWARD_MAP);
            // The leader has left; a different human from the same run is still settling.
            place(leader, room(OrbisPqData.LOBBY_MAP));
            Character teammate = mock(Character.class);
            when(teammate.getId()).thenReturn(124);
            place(teammate, prize);
            PartyCharacter remaining = mock(PartyCharacter.class);
            when(remaining.getId()).thenReturn(124);
            when(remaining.getPlayer()).thenReturn(teammate);
            PartyCharacter captain = party.getLeader();
            when(party.getMembers()).thenReturn(List.of(captain, remaining));
            bot.updateState();
            movement.verify(() -> GCMovement.changeMap(member, prize, null));

            place(member, prize);
            bot.updateState();
            actions.verify(() -> PqActions.waitNearStageNpc(member, OrbisPqData.MINERVA));
        }
    }

    @Test
    void orbisLeavesTheJailCratesWhenTheLeaderReturnsToTheLeverRoom() {
        MapleMap crates = room(OrbisPqData.STAGE_JAIL + 12);
        MapleMap lever = room(OrbisPqData.STAGE_JAIL + 10);
        Portal exit = door(crates, "out00", lever.getId());
        place(member, crates);
        place(leader, crates);
        when(instance.isEventCleared()).thenReturn(true);
        OPQOrchestrator run = mock(OPQOrchestrator.class);
        when(run.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> run);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.updateState();
            actions.verify(() -> PqActions.workBonusBoxes(member, crates, 2002017, 2002018));

            place(leader, lever);
            actions.clearInvocations();
            bot.updateState();
            actions.verify(() -> PqActions.armReactorBeat(member, -1));
            actions.verify(() -> PqActions.walkThroughPortal(member, exit));
            actions.verify(() -> PqActions.workBonusBoxes(member, crates, 2002017, 2002018), never());
        }
    }

    @Test
    void ariantStaysForItsOwnMatchesResultWithoutAParty() {
        MapleMap result = room(980010010);
        MapleMap lobby = room(980010000);
        place(member, result);
        place(leader, result);
        when(member.getParty()).thenReturn(null);
        when(result.getAllPlayers()).thenReturn(List.of(member, leader));
        AriantColiseum match = mock(AriantColiseum.class);
        when(member.getAriantColiseum()).thenReturn(match);
        when(leader.getAriantColiseum()).thenReturn(match);
        try (var generation = mockStatic(BotGeneration.class);
             var warps = mockStatic(WarpCommands.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            warps.when(() -> WarpCommands.mapForBot(member, 980010000)).thenReturn(lobby);
            PartyQuestBot bot = new AriantPQBot(member);
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitNearStageNpc(member, 2101016));
            movement.verify(() -> GCMovement.changeMap(any(), any(), any()), never());

            when(leader.getAriantColiseum()).thenReturn(mock(AriantColiseum.class));
            bot.tickPartyQuest();
            movement.verify(() -> GCMovement.changeMap(eq(member), same(lobby), any()));
        }
    }

    @Test
    void magatiaWalksTheAssignedLaneInsteadOfWaitingForTheLeaderToClearIt() {
        MapleMap assembly = room(926110300);
        MapleMap lane = room(926110302);
        place(member, assembly);
        place(leader, room(926110401));
        var entrance = door(assembly, "pt01", 999999999);
        Portal rung = door(lane, "pt00", 999999999);
        for (int row = 0; row < 10; row++) {
            Portal left = row == 0 ? rung : door(lane, "pt" + row + "0", 999999999);
            when(left.getPosition()).thenReturn(new Point(-298, -52 - row * 300));
        }
        when(door(lane, "success", 999999999).getPosition()).thenReturn(new Point(-312, -3042));
        when(member.getPosition()).thenReturn(new Point(0, 120));
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.readEimInt(member, "statusStg5", 0)).thenReturn(1);
            movement.when(() -> GCMovement.isSettled(member)).thenReturn(true);
            movement.when(() -> GCMovement.portalApproachPoint(any(), any())).thenReturn(new Point());
            movement.when(() -> GCMovement.canPathTo(member, 0, 0)).thenReturn(true);
            actions.when(() -> PqActions.walkThroughPortal(member, entrance)).thenAnswer(call -> {
                place(member, lane);
                return null;
            });
            PartyQuestBot bot = new MagatiaPQBot(member);
            bot.tickPartyQuest();
            assertSame(lane, member.getMap());
            bot.tickPartyQuest();
            actions.verify(() -> PqActions.walkToPortal(eq(member), eq(rung), any()));
            actions.verify(() -> PqActions.readEimString(member, "stage6_comb2"), never());
        }
    }

    @Test
    void ellinOffersRawPoisonFromThePondsDropLanding() {
        MapleMap forest = room(EllinPqData.FOREST_MAP);
        place(member, forest);
        place(leader, forest);
        Point pondPosition = new Point(1057, 188);
        Point floor = new Point(1057, 150);
        when(member.getPosition()).thenReturn(floor);
        int poison = EllinPqData.RAW_POISON;
        when(member.getItemQuantity(poison, false)).thenReturn(1);
        Reactor spine = mock(Reactor.class);
        when(spine.getId()).thenReturn(EllinPqData.SPINE_REACTOR);
        when(spine.isActive()).thenReturn(true);
        when(forest.getReactorByName(EllinPqData.SPINE_NAME)).thenReturn(spine);
        Reactor pond = mock(Reactor.class);
        when(pond.getId()).thenReturn(EllinPqData.POND_REACTOR);
        when(pond.getObjectId()).thenReturn(11);
        when(pond.getPosition()).thenReturn(pondPosition);
        when(pond.getArea()).thenReturn(new Rectangle(955, 137, 202, 81));
        when(pond.getReactorType()).thenReturn(100);
        when(pond.getReactItem((byte) 0)).thenReturn(new Pair<>(poison, 1));
        when(pond.isActive()).thenReturn(true);
        when(pond.isAlive()).thenReturn(true);
        when(forest.getAllReactors()).thenReturn(List.of(spine, pond));
        when(forest.getReactorById(EllinPqData.POND_REACTOR)).thenReturn(pond);
        when(forest.getReactorByOid(11)).thenReturn(pond);
        when(forest.calcDropPos(pondPosition, pondPosition)).thenReturn(floor);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var drops = mockStatic(DropCommands.class)) {
            movement.when(() -> GCMovement.isSettled(member)).thenReturn(true);
            movement.when(() -> GCMovement.peekRegionIdAt(forest, pondPosition.x, pondPosition.y)).thenReturn(-1);
            movement.when(() -> GCMovement.peekRegionIdAt(forest, floor.x, floor.y)).thenReturn(3);
            drops.when(() -> DropCommands.botDropInventoryStack(member, forest, poison, 1, pondPosition, false))
                    .thenReturn(true);

            new EllinPQBot(member).tickPartyQuest();
            drops.verify(() -> DropCommands.botDropInventoryStack(member, forest, poison, 1, pondPosition, false));
        } finally {
            PqActions.clearSeekState(BOT_ID);
        }
    }

    @ParameterizedTest
    @CsvSource({"930000000,east00", "930000100,east00", "930000200,east00", "930000600,out00"})
    void ellinWaitsAtTheStageExitThenFollowsTheLeader(int mapId, String portalName) {
        MapleMap here = room(mapId);
        place(member, here);
        place(leader, here);
        when(instance.isEventCleared()).thenReturn("out00".equals(portalName));
        if (mapId == EllinPqData.FOREST_MAP) {
            Reactor spine = mock(Reactor.class);
            when(spine.getState()).thenReturn((byte) 4);
            when(here.getReactorByName(EllinPqData.SPINE_NAME)).thenReturn(spine);
        }
        Portal exit = door(here, portalName, 999999999);
        Point approach = new Point(250, 150);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            movement.when(() -> GCMovement.portalApproachPoint(here, exit)).thenReturn(approach);
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenReturn(here);
            PartyQuestBot bot = new EllinPQBot(member);
            bot.tickPartyQuest();

            assertFalse(bot.fightsOnSweep());
            actions.verify(() -> PqActions.waitAtPuzzlePost(member, approach));
            actions.verify(() -> PqActions.enterPortal(eq(member), any()), never());
            actions.verify(() -> PqActions.waitNearStageNpc(eq(member), anyInt()), never());

            if ("east00".equals(portalName)) {
                MapleMap next = room(mapId + 100);
                place(leader, next);
                actions.when(() -> PqActions.walkToPortal(member, exit)).thenReturn(true);
                actions.when(() -> PqActions.enterPortal(member, exit)).thenAnswer(call -> {
                    place(member, next);
                    return null;
                });
                bot.tickPartyQuest();
                assertSame(next, member.getMap());
            }
        }
    }

    @Test
    void ellinRetriesTheMazeDialogueUntilThePartyActuallyMoves() {
        MapleMap maze = room(930000300);
        MapleMap frogs = room(930000400);
        place(member, maze);
        place(leader, maze);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.inInstance(member)).thenReturn(true);
            actions.when(() -> PqActions.talkTo(member, 2133001, 0)).thenReturn(true).thenAnswer(call -> {
                place(member, frogs);
                return true;
            });
            PartyQuestBot bot = new EllinPQBot(member);
            bot.tickPartyQuest();
            assertSame(maze, member.getMap());
            bot.tickPartyQuest();
            assertSame(frogs, member.getMap());
            actions.verify(() -> PqActions.talkTo(member, 2133001, 0), times(2));
        }
    }

    @Test
    void ellinWalksTheCurrentMazeCellBeforeTalkingToTheNpc() {
        MapleMap maze = room(930000300);
        Portal start = door(maze, "01st", 930000300);
        Portal end = door(maze, "16st", 930000300);
        Portal path = door(maze, "001E", 999999999);
        when(start.getPosition()).thenReturn(new Point(0, -6));
        when(end.getPosition()).thenReturn(new Point(1471, 1754));
        when(path.getScriptName()).thenReturn("party6_stage501");
        when(maze.getPortals()).thenReturn(List.of(start, end, path));
        when(member.getPosition()).thenReturn(new Point(-159, 150));
        place(member, maze);
        place(leader, maze);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            movement.when(() -> GCMovement.portalApproachPoint(maze, path)).thenReturn(new Point(182, -7));
            movement.when(() -> GCMovement.canReachOnFoot(member, 182, -7)).thenReturn(true);
            new EllinPQBot(member).tickPartyQuest();
            actions.verify(() -> PqActions.walkThroughPortal(member, path));
            actions.verify(() -> PqActions.talkTo(member, 2133001, 0), never());
        }
    }

    @Test
    void ellinWaitsForSuppliesConsumesOnePerCaptureAndDeliversAtQuota() {
        MapleMap frogs = room(EllinPqData.FROG_ROOM);
        place(member, frogs);
        place(leader, frogs);
        when(member.getEventInstance()).thenReturn(instance);
        Client client = mock(Client.class);
        when(member.getClient()).thenReturn(client);
        when(member.getInventory(InventoryType.USE)).thenReturn(mock(Inventory.class));
        when(member.getPosition()).thenReturn(new Point());

        Point target = new Point(25, 0);
        Monster frog = mock(Monster.class);
        when(frog.getObjectId()).thenReturn(42);
        when(frog.getId()).thenReturn(MobId.POISON_FLOWER);
        when(frog.isAlive()).thenReturn(true);
        when(frog.getMaxHp()).thenReturn(1000);
        when(frog.getHp()).thenReturn(200);
        when(frog.getPosition()).thenReturn(target);
        when(frogs.getAllMonsters()).thenReturn(List.of(frog));
        when(frogs.getMonsterByOid(42)).thenReturn(frog);

        int purifier = ItemId.EPQ_PURIFICATION_MARBLE;
        int marble = ItemId.EPQ_MONSTER_MARBLE;
        int npc = 2133001;
        AtomicInteger supplies = new AtomicInteger();
        AtomicInteger teamMarbles = new AtomicInteger(18);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class);
             var inventory = mockStatic(InventoryManipulator.class)) {
            actions.when(() -> PqActions.countItem(member, purifier)).thenAnswer(call -> supplies.get());
            actions.when(() -> PqActions.needsHuntForLeader(member, marble, 20))
                    .thenAnswer(call -> teamMarbles.get() < 20);
            actions.when(() -> PqActions.collectPartyQuestLoot(eq(member), any(int[].class)))
                    .thenReturn(PqActions.LootBeat.NONE);
            actions.when(() -> PqActions.walkTo(member, target)).thenReturn(true);
            inventory.when(() -> InventoryManipulator.addById(client, marble, (short) 1))
                    .thenReturn(false).thenAnswer(call -> {
                        teamMarbles.incrementAndGet();
                        return true;
                    });
            inventory.when(() -> InventoryManipulator.removeById(client, InventoryType.USE, purifier, 1, true, true))
                    .thenAnswer(call -> {
                        supplies.decrementAndGet();
                        return null;
                    });

            PartyQuestBot bot = new EllinPQBot(member);
            bot.tickPartyQuest();
            assertFalse(bot.fightsOnSweep());
            assertTrue(bot.wantsQuestLoot(purifier));
            inventory.verifyNoInteractions();

            supplies.set(1);
            assertTrue(bot.fightsOnSweep());
            assertFalse(bot.wantsQuestLoot(purifier));
            bot.tickPartyQuest(); // no space for the captured monster marble
            assertEquals(1, supplies.get());
            verify(frogs, never()).killMonster(frog, null, false);
            bot.tickPartyQuest();
            assertEquals(0, supplies.get());
            assertEquals(19, teamMarbles.get());
            verify(frogs).killMonster(frog, null, false);

            bot.tickPartyQuest();
            actions.verify(() -> PqActions.waitNearStageNpc(member, npc), times(2));
            actions.verify(() -> PqActions.talkTo(member, npc), never());
            actions.verify(() -> PqActions.talkTo(member, npc, 0), never());

            teamMarbles.set(20);
            supplies.set(1);
            bot.tickPartyQuest();
            assertFalse(bot.fightsOnSweep());
            actions.verify(() -> PqActions.stopPartyLoot(member));
            actions.verify(() -> PqActions.deliverAndWait(member, marble, npc));
            actions.verify(() -> PqActions.collectPartyQuestLoot(eq(member), any(int[].class)), times(2));
            assertEquals(1, supplies.get());
        }
    }

    @Test
    void ludiGuardRoomNeverUsesTheCombatSweepEvenBeforeAGuardIsInRange() {
        place(member, room(LudiPqData.STAGE5_ROOM_LAST));
        when(member.getPosition()).thenReturn(new Point(0, 0));
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = new LudiPQBot(member);
            assertFalse(bot.fightsOnSweep());
        }
    }

    @Test
    void amoriaBreaksTheOrdinaryBonusBoxesWithoutLookingForBossLoot() {
        MapleMap bonus = room(670010800);
        place(member, bonus);
        place(leader, bonus);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var actions = mockStatic(PqActions.class)) {
            actions.when(() -> PqActions.findHumanPartyRoom(eq(member), any())).thenCallRealMethod();
            new AmoriaPQBot(member).tickPartyQuest();
            actions.verify(() -> PqActions.workBonusBoxes(member, bonus, 6702003, 6702012));
            actions.verify(() -> PqActions.collectForLeader(eq(member), any(int[].class), anyInt(), anyInt()), never());
        }
    }

    @Test
    void leavingAsksTheHostToDisposeAnEmptyInstanceAfterUnregistering() {
        when(member.getEventInstance()).thenReturn(instance);
        doAnswer(call -> {
            when(member.getEventInstance()).thenReturn(null);
            return null;
        }).when(instance).unregisterPlayer(member);

        PqActions.leaveEventInstance(member);
        PqActions.leaveEventInstance(member);

        var order = inOrder(instance);
        order.verify(instance).unregisterPlayer(member);
        order.verify(instance).disposeIfEmpty();
        verify(instance, times(1)).disposeIfEmpty();
    }

    @Test
    void aBotInAnInstancedCopyOfItsLobbyMovesToThePublicMap() {
        MapleMap copied = room(KerningPqData.RECRUIT_MAP);
        MapleMap lobby = mock(MapleMap.class);
        when(lobby.getId()).thenReturn(KerningPqData.RECRUIT_MAP);
        place(member, copied);
        when(member.getEventInstance()).thenReturn(instance);
        doAnswer(call -> {
            when(member.getEventInstance()).thenReturn(null);
            return null;
        }).when(instance).unregisterPlayer(member);
        try (var generation = mockStatic(BotGeneration.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class)) {
            warps.when(() -> WarpCommands.mapForBot(member, KerningPqData.RECRUIT_MAP)).thenReturn(lobby);
            movement.when(() -> GCMovement.changeMap(member, lobby, null)).thenAnswer(call -> {
                assertNull(member.getEventInstance(), "detach before the actual warp resolves its destination");
                place(member, lobby);
                return null;
            });

            new KerningPQBot(member).tickPartyQuest();

            assertSame(lobby, member.getMap());
            verify(instance).disposeIfEmpty();
        }
    }

    @Test
    void orbisRecruitmentShoutsDoNotTriggerOrDelayLobbyStrolls() {
        MapleMap lobby = mock(MapleMap.class);
        when(lobby.getId()).thenReturn(OrbisPqData.LOBBY_MAP);
        place(member, lobby);
        when(member.getParty()).thenReturn(null);
        var orchestrator = mock(OPQOrchestrator.class);
        when(orchestrator.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> orchestrator);
             var movement = mockStatic(GCMovement.class);
             var placement = mockStatic(PlatformPlacement.class);
             var speech = mockStatic(SocialCommands.class)) {
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            for (long now : new long[]{60_000, 72_000, 84_000}) {
                movement.when(GCMovement::movementNowMs).thenReturn(now);
                bot.updateState();
            }
            placement.verify(() -> PlatformPlacement.botStrollOnMap(member), never());
            speech.verify(() -> SocialCommands.BotSpeak(eq(member), anyString()), times(3));

            movement.when(GCMovement::movementNowMs).thenReturn(95_000L);
            bot.updateState();
            placement.verify(() -> PlatformPlacement.botStrollOnMap(member));
            speech.verifyNoMoreInteractions();

            movement.when(GCMovement::movementNowMs).thenReturn(96_000L);
            bot.updateState();
            speech.verify(() -> SocialCommands.BotSpeak(eq(member), anyString()), times(4));

            // A party takes priority over a due stroll. Disbanding starts a fresh wait.
            when(member.getParty()).thenReturn(party);
            movement.when(GCMovement::movementNowMs).thenReturn(131_000L);
            bot.updateState();
            assertEquals(OPQBot.OPQBotState.IN_PARTY_IDLE, bot.getOPQBotState());
            when(member.getParty()).thenReturn(null);
            bot.updateState();
            bot.updateState();
            speech.verify(() -> SocialCommands.BotSpeak(eq(member), anyString()), times(5));
            placement.verifyNoMoreInteractions();
        }
    }

    @Test
    void orbisDoesNotUnregisterTheNextRunWhileWaitingForItsEntryWarp() {
        MapleMap lobby = mock(MapleMap.class);
        when(lobby.getId()).thenReturn(OrbisPqData.LOBBY_MAP);
        place(member, lobby);
        when(member.getEventInstance()).thenReturn(instance);
        place(leader, room(OrbisPqData.STAGE_CLOUDS));
        when(leader.getEventInstance()).thenReturn(instance);
        var orchestrator = mock(OPQOrchestrator.class);
        when(orchestrator.getSharedContext()).thenReturn(new OPQSharedContext());
        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> orchestrator)) {
            OPQBot bot = new OPQBot(member);
            bot.setRunning(true);
            bot.setStateForDebug(OPQBot.OPQBotState.EXIT_DETECT);

            bot.updateState();

            assertEquals(OPQBot.OPQBotState.IN_PARTY_IDLE, bot.getOPQBotState());
            bot.updateState();
            verify(orchestrator, never()).followLeaderWarp(eq(member), any());
            verify(instance, never()).unregisterPlayer(member);
        }
    }

    @Test
    void aBotLeavingDoesNotEraseTheRoomsPuzzleLedger() {
        MapleMap puzzle = room(KERNING_1 + 1);
        MapleMap otherCopy = room(puzzle.getId());
        place(member, puzzle);
        var ledger = PositionCombination.ledgerFor(puzzle);
        ledger.tried.add(1L);

        shell().releaseRoomState();

        assertSame(ledger, PositionCombination.ledgerFor(puzzle));
        assertTrue(ledger.tried.contains(1L));
        assertNotSame(ledger, PositionCombination.ledgerFor(otherCopy));
        assertTrue(PositionCombination.ledgerFor(otherCopy).tried.isEmpty());
    }

    private PartyQuestBot bot(String type) {
        return switch (type) {
            case "kerning" -> new KerningPQBot(member);
            case "amoria" -> new AmoriaPQBot(member);
            case "henesys" -> new HenesysPQBot(member);
            case "ludi" -> new LudiPQBot(member);
            case "pirate" -> new PiratePQBot(member);
            case "ellin" -> new EllinPQBot(member);
            case "magatia" -> new MagatiaPQBot(member);
            case "dojang" -> new DojoPQBot(member);
            case "horntail" -> new HorntailPQBot(member);
            case "bossrush" -> new BossRushPQBot(member);
            case "papulatus" -> new PapulatusPQBot(member);
            case "balrog" -> new BalrogPQBot(member);
            case "pyramid" -> new PyramidPQBot(member);
            case "zakum" -> new ZakumPQBot(member);
            default -> throw new AssertionError(type);
        };
    }

    private PartyQuestBot shell() {
        return new PartyQuestBot(member) {
            @Override
            protected boolean isInsideQuest(int id) {
                return id >= KERNING_1 && id <= KERNING_1 + 4;
            }

            @Override
            protected int lobbyMapId() {
                return 103000000;
            }

            @Override
            protected boolean workStage() {
                stageTicks++;
                return false;
            }
        };
    }

    private MapleMap room(int id) {
        MapleMap map = mock(MapleMap.class);
        when(map.getId()).thenReturn(id);
        when(map.getEventInstance()).thenReturn(instance);
        return map;
    }

    private static void place(Character character, MapleMap map) {
        int id = map.getId();
        when(character.getMap()).thenReturn(map);
        when(character.getMapId()).thenReturn(id);
    }

    private static PartyCharacter partyEntry(Character player) {
        int id = player.getId();
        PartyCharacter entry = mock(PartyCharacter.class);
        when(entry.getId()).thenReturn(id);
        when(entry.getPlayer()).thenReturn(player);
        return entry;
    }

    private static Portal door(MapleMap map, String name, int target) {
        Portal door = mock(Portal.class);
        when(door.getName()).thenReturn(name);
        when(door.getTargetMapId()).thenReturn(target);
        when(door.getPortalStatus()).thenReturn(true);
        when(map.getPortal(name)).thenReturn(door);
        when(map.getPortals()).thenReturn(List.of(door));
        return door;
    }
}
