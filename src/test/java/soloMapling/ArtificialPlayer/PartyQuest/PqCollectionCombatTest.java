package soloMapling.ArtificialPlayer.PartyQuest;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.inventory.Inventory;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.manipulator.InventoryManipulator;
import org.gms.constants.id.MobId;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.net.server.world.World;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.scripting.npc.NPCScriptManager;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.life.NPC;
import org.gms.server.life.NPCStats;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackEffects;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ariant.AriantPqData;
import soloMapling.ArtificialPlayer.BotTypes.Magatia.MagatiaPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePQBot;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePqData;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPqData.STATUE_PIECE;

class PqCollectionCombatTest {
    private static final int BOT_ID = 880198;
    private static final int ROOKIE = 4001120;
    private static final int RISING = 4001121;
    private static final int VETERAN = 4001122;
    private static final Point NPC_POSITION = new Point(-600, 0);

    private final Character member = mock(Character.class);
    private final Character leader = mock(Character.class);
    private final MapleMap map = mock(MapleMap.class);
    private final EventInstanceManager instance = mock(EventInstanceManager.class);
    private final Point position = new Point();

    @BeforeAll
    static void stubHost() throws Exception {
        PqLobbySpawnTest.stubHost();
    }

    @BeforeEach
    void setUp() {
        when(member.getId()).thenReturn(BOT_ID);
        when(member.getHp()).thenReturn(100);
        when(member.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        when(member.getParty()).thenReturn(mock(Party.class));
        when(member.getEventInstance()).thenReturn(instance);
        when(member.getMap()).thenReturn(map);
        when(member.getMapId()).thenAnswer(call -> map.getId());
        when(member.getPosition()).thenReturn(position);
        when(instance.getLeader()).thenReturn(leader);
        when(instance.getPlayers()).thenReturn(List.of(leader, member));
        PartyCharacter partyLeader = mock(PartyCharacter.class);
        when(member.getParty().getLeader()).thenReturn(partyLeader);
        when(partyLeader.getPlayer()).thenReturn(leader);
        for (int npcId : new int[]{2094002, 9201045, 2112003, 2112004, 2112005, 2112006}) {
            org.gms.server.life.NPC npc = mock(org.gms.server.life.NPC.class);
            when(npc.getPosition()).thenReturn(NPC_POSITION);
            when(map.getNPCById(npcId)).thenReturn(npc);
        }
        when(leader.getMap()).thenReturn(map);
        when(leader.getMapId()).thenAnswer(call -> map.getId());
        when(leader.getPosition()).thenReturn(new Point(600, 0));
    }

    @AfterEach
    void clearCombat() {
        PqActions.clearSeekState(BOT_ID);
    }

    @Test
    void balrogTargetsTheLiveClawsThenTheRevealedBodyAndRejectsHitsOnInactiveParts() {
        when(map.getId()).thenReturn(105100300);
        doReturn(Job.BEGINNER).when(member).getJob();
        when(member.getLevel()).thenReturn(75);
        when(member.getWorldServer()).thenReturn(mock(World.class));
        Monster part = mock(Monster.class);
        when(part.getStats()).thenReturn(mock(MonsterStats.class));
        when(part.isAlive()).thenReturn(true);
        when(part.isBoss()).thenReturn(true);
        when(part.getPosition()).thenReturn(new Point(30, 0));
        when(map.getMapObjectsInRange(eq(position), anyDouble(), eq(List.of(MapObjectType.MONSTER))))
                .thenReturn(List.of(part));
        try (var movement = movementWithGraph(); var equipment = mockStatic(BotAttack.class)) {
            for (int id : new int[]{8830003, 8830004, 8830005, 8830006}) {
                when(part.getId()).thenReturn(id);
                assertFalse(BotAttackDriver.canReach(member, part));
                BotAttackEffects.applySummonHit(member, part, 100);
            }
            when(part.getId()).thenReturn(8830000);
            when(part.isFake()).thenReturn(true);
            assertFalse(BotAttackDriver.canReach(member, part));
            BotAttackEffects.applyExternalHit(member, part, 100);
            verify(part, never()).damage(any(), anyInt(), anyBoolean());

            when(part.isFake()).thenReturn(false);
            for (int id : new int[]{8830002, 8830001, 8830000}) {
                when(part.getId()).thenReturn(id);
                assertTrue(BotAttackDriver.canReach(member, part));
                BotAttackEffects.applyExternalHit(member, part, 100);
            }
            verify(part, times(3)).damage(member, 100, false);
        }
    }

    @Test
    void ariantSkipsCatchableScorpionsAndCannotKillOneThatStillNeedsWeakening() {
        when(map.getId()).thenReturn(980010101);
        doReturn(Job.BEGINNER).when(member).getJob();
        when(member.getLevel()).thenReturn(29);
        Monster catchable = scorpion(15, 1);
        Monster healthy = scorpion(60, 1_200);
        when(map.getMapObjectsInRange(eq(position), anyDouble(), eq(List.of(MapObjectType.MONSTER))))
                .thenReturn(List.of(catchable, healthy));
        try (var movement = movementWithGraph(); var equipment = mockStatic(BotAttack.class)) {
            assertFalse(BotAttackDriver.canReach(member, catchable));
            assertTrue(BotAttackDriver.canReach(member, healthy));
        }
        assertFalse(BotAttackEffects.applyExternalHit(member, healthy, 2_000));
        when(healthy.getHp()).thenReturn(1); // reaches catch range before another hit lands
        assertFalse(BotAttackEffects.applyExternalHit(member, healthy, 2_000));
        verify(healthy).damage(member, 2_000, true);
        verify(healthy, never()).damage(any(), anyInt(), eq(false));
    }

    private static Monster scorpion(int x, int hp) {
        Monster monster = mock(Monster.class);
        when(monster.getId()).thenReturn(AriantPqData.SCORPION);
        when(monster.getHp()).thenReturn(hp);
        when(monster.getMaxHp()).thenReturn(1_200);
        when(monster.getPosition()).thenReturn(new Point(x, 0));
        when(monster.isAlive()).thenReturn(true);
        return monster;
    }

    @Test
    void ellinWeakensAHealthyFlowerWithoutKillingOrHittingItOnceCatchable() {
        when(map.getId()).thenReturn(930000400);
        Monster flower = scorpion(15, 1_200);
        when(flower.getId()).thenReturn(MobId.POISON_FLOWER);
        assertTrue(PqActions.huntFilterAdmits(member, flower));
        assertFalse(BotAttackEffects.applyExternalHit(member, flower, 2_000));

        when(flower.getHp()).thenReturn(479);
        assertFalse(PqActions.huntFilterAdmits(member, flower));
        assertFalse(BotAttackEffects.applyExternalHit(member, flower, 2_000));
        verify(flower).damage(member, 2_000, true);
        verify(flower, never()).damage(any(), anyInt(), eq(false));
    }

    @ParameterizedTest
    @ValueSource(ints = {9700021, 9700022, 9700023})
    void pyramidIgnoresTheForbiddenMonsterWithoutBlockingOtherTargets(int mobId) {
        when(map.getId()).thenReturn(926020400);
        Monster yeti = mock(Monster.class);
        when(yeti.getId()).thenReturn(mobId);
        when(yeti.isAlive()).thenReturn(true);
        Monster ordinary = mock(Monster.class);
        when(ordinary.getId()).thenReturn(9700004);
        assertFalse(PqActions.huntFilterAdmits(member, yeti));
        assertTrue(PqActions.huntFilterAdmits(member, ordinary));
        assertFalse(BotAttackEffects.applyExternalHit(member, yeti, 2_000));
        verify(yeti, never()).damage(any(), anyInt(), anyBoolean());
    }

    @Test
    void piratePickersReportTheTeamShortfallAfterEachPickupIncludingPetLoot() {
        when(map.getId()).thenReturn(PiratePqData.STAGE_1);
        when(instance.getIntProperty("stage2")).thenReturn(2);
        Character peer = mock(Character.class);
        when(peer.getId()).thenReturn(BOT_ID + 1);
        when(peer.getMap()).thenReturn(map);
        when(peer.getMapId()).thenReturn(PiratePqData.STAGE_1);
        when(peer.getPosition()).thenReturn(position);
        when(peer.getEventInstance()).thenReturn(instance);
        when(instance.getPlayers()).thenReturn(List.of(leader, member, peer));
        when(leader.getItemQuantity(VETERAN, false)).thenReturn(8);
        when(leader.getItemQuantity(ROOKIE, false)).thenReturn(20);
        when(member.getItemQuantity(VETERAN, false)).thenReturn(0, 1);
        when(peer.getItemQuantity(VETERAN, false)).thenReturn(2);
        MapItem medal = medalDrop(VETERAN);
        MapItem posted = postedMedal(VETERAN);
        when(posted.getItem().getQuantity()).thenReturn((short) 3);
        MapItem loose = medalDrop(VETERAN);
        when(loose.getPosition()).thenReturn(new Point(500, 0));
        when(map.getMapObjectsInRange(eq(position), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(medal, posted, loose)));

        try (var movement = movementWithGraph(); var chat = mockStatic(SocialCommands.class)) {
            PqActions.lootSteppedOn(member, new int[]{VETERAN});
            chat.verify(() -> SocialCommands.BotFullChat(eq(member), eq(map), contains("6")));
            when(peer.getItemQuantity(VETERAN, false)).thenReturn(2, 3);
            PqActions.pickUpPetDrop(peer, map, loose, 0);
            chat.verify(() -> SocialCommands.BotFullChat(eq(peer), eq(map), contains("5")));
            chat.verifyNoMoreInteractions();
        }
    }

    @Test
    void pirateIgnoresPetLootFromAnotherRoundAndReclaimedHandoffs() {
        when(map.getId()).thenReturn(PiratePqData.STAGE_1);
        when(instance.getIntProperty("stage2")).thenReturn(1);
        when(member.getItemQuantity(ROOKIE, false)).thenReturn(0, 1);
        when(member.getItemQuantity(RISING, false)).thenReturn(0, 1);
        MapItem handoff = postedMedal(RISING);
        when(map.getMapObjectsInRange(eq(position), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(handoff)));

        try (var movement = movementWithGraph(); var chat = mockStatic(SocialCommands.class)) {
            movement.when(GCMovement::movementNowMs).thenReturn(31_000L);
            PqActions.pickUpPetDrop(member, map, medalDrop(ROOKIE), 0);
            PqActions.recoverUngatheredHandoffs(member, RISING);
            verify(member).pickupItem(handoff);
            chat.verifyNoInteractions();
        }
    }

    @Test
    void pirateAnnouncesCompletionOncePerRoundEvenIfAPetPicksUpExtraMedals() {
        when(map.getId()).thenReturn(PiratePqData.STAGE_1);
        var properties = new HashMap<String, String>();
        when(instance.getProperty(anyString())).thenAnswer(call -> properties.get(call.getArgument(0)));
        when(instance.setProperty(anyString(), anyString(), eq(true)))
                .thenAnswer(call -> properties.put(call.getArgument(0), call.getArgument(1)));

        try (var chat = mockStatic(SocialCommands.class)) {
            int round = 0;
            for (int itemId : new int[]{ROOKIE, RISING, VETERAN}) {
                when(instance.getIntProperty("stage2")).thenReturn(round++);
                when(leader.getItemQuantity(itemId, false)).thenReturn(19);
                for (int held = 0; held < 2; held++) {
                    when(member.getItemQuantity(itemId, false)).thenReturn(held, held + 1);
                    PqActions.pickUpPetDrop(member, map, medalDrop(itemId), 0);
                }
                chat.verify(() -> SocialCommands.BotFullChat(eq(member), eq(map), contains("20")), times(round));
            }
            chat.verifyNoMoreInteractions();
        }
    }

    @Test
    void pirateStaysQuietIfTheLeaderTurnsInWhileMedalsAreCounted() {
        when(map.getId()).thenReturn(PiratePqData.STAGE_1);
        when(instance.getIntProperty("stage2")).thenReturn(0, 1);
        when(member.getItemQuantity(ROOKIE, false)).thenReturn(0, 1);
        MapItem medal = medalDrop(ROOKIE);
        try (var chat = mockStatic(SocialCommands.class)) {
            PqActions.pickUpPetDrop(member, map, medal, 0);
            verify(member).pickupItem(medal, 0);
            chat.verifyNoInteractions();
        }
    }

    @Test
    void pirateStopsAtTheCurrentRoundsQuotaAndResumesForTheNextMedal() {
        PartyQuestBot bot = start(925100100, () -> new PiratePQBot(member));
        when(leader.getItemQuantity(ROOKIE, false)).thenReturn(21);
        when(leader.getItemQuantity(RISING, false)).thenReturn(19);
        AtomicInteger carried = new AtomicInteger();
        when(member.getItemQuantity(RISING, false)).thenAnswer(call -> carried.get());
        MapItem rookie = medalDrop(ROOKIE);
        MapItem rising = medalDrop(RISING);
        when(map.getMapObjectsInRange(eq(position), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(rookie, rising)));
        doAnswer(call -> {
            carried.incrementAndGet();
            when(rising.isPickedUp()).thenReturn(true);
            return null;
        }).when(member).pickupItem(rising);

        try (var movement = movementWithGraph(); var attack = mockStatic(BotAttackDriver.class);
             var chat = mockStatic(SocialCommands.class)) {
            bot.workStage();
            bot.grindTick();
            verify(member, never()).pickupItem(any());
            attack.verifyNoInteractions();

            when(instance.getIntProperty("stage2")).thenReturn(1);
            bot.grindTick();
            verify(member, never()).pickupItem(rookie);
            verify(member).pickupItem(rising);
            attack.verify(() -> BotAttackDriver.botAttack(member), never());

            // The bot holds the last missing medal. Its next work beat must deliver, not chase.
            bot.workStage();
            bot.grindTick();
            movement.verify(() -> GCMovement.move(eq(member), eq(-600), eq(0), any(), any()), atLeastOnce());
            attack.verify(() -> BotAttackDriver.botAttack(member), never());
            chat.verify(() -> SocialCommands.BotFullChat(eq(member), eq(map), contains("20")));
            chat.verifyNoMoreInteractions();
        }
    }

    @Test
    void pirateDoesNotAttackIfTheLeaderWinsTheRaceForTheLastMedal() {
        PartyQuestBot bot = start(925100100, () -> new PiratePQBot(member));
        MapItem medal = medalDrop(ROOKIE);
        AtomicInteger leaderMedals = new AtomicInteger(19);
        when(leader.getItemQuantity(ROOKIE, false)).thenAnswer(call -> leaderMedals.get());
        when(map.getMapObjectsInRange(eq(position), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(medal)));
        doAnswer(call -> {
            leaderMedals.incrementAndGet();
            when(medal.isPickedUp()).thenReturn(true);
            return null;
        }).when(member).pickupItem(medal);

        try (var movement = movementWithGraph(); var attack = mockStatic(BotAttackDriver.class);
             var chat = mockStatic(SocialCommands.class)) {
            bot.grindTick();
            verify(member).pickupItem(medal);
            attack.verifyNoInteractions();
            chat.verifyNoInteractions();
        }
    }

    @Test
    void pirateDoesNotLootThePreviousMedalIfTheRoundChangesDuringTheSweep() {
        PartyQuestBot bot = start(925100100, () -> new PiratePQBot(member));
        MapItem rookie = medalDrop(ROOKIE);
        MapItem rising = medalDrop(RISING);
        when(instance.getIntProperty("stage2")).thenReturn(0, 1);
        when(map.getMapObjectsInRange(eq(position), anyDouble(), anyList()))
                .thenAnswer(call -> new ArrayList<>(List.of(rookie, rising)));

        try (var movement = movementWithGraph(); var attack = mockStatic(BotAttackDriver.class)) {
            bot.grindTick();
            verify(member, never()).pickupItem(rookie);
            bot.grindTick();
            verify(member).pickupItem(rising);
        }
    }

    @Test
    void pirateStopsAfterTheLastSubmissionEvenThoughTheMedalsWereConsumed() {
        PartyQuestBot bot = start(925100100, () -> new PiratePQBot(member));
        try (var movement = movementWithGraph(); var attack = mockStatic(BotAttackDriver.class)) {
            when(instance.getIntProperty("stage2")).thenReturn(2);
            when(leader.getItemQuantity(VETERAN, false)).thenReturn(19);
            bot.grindTick();
            attack.verify(() -> BotAttackDriver.botAttack(member));
            verify(leader, atLeastOnce()).getItemQuantity(VETERAN, false);

            when(instance.getIntProperty("stage2")).thenReturn(3);
            when(leader.getItemQuantity(VETERAN, false)).thenReturn(0);
            bot.workStage();
            bot.grindTick();
            attack.verify(() -> BotAttackDriver.botAttack(member)); // still just the pre-submit attack
        }
    }

    @Test
    void amoriaStopsAtFiftyAndDoesNotResumeWhenAmosConsumesThePieces() {
        PartyQuestBot bot = start(670010500, () -> new AmoriaPQBot(member));
        try (var movement = movementWithGraph(); var attack = mockStatic(BotAttackDriver.class)) {
            when(leader.getItemQuantity(STATUE_PIECE, false)).thenReturn(49);
            bot.grindTick();
            attack.verify(() -> BotAttackDriver.botAttack(member));

            when(leader.getItemQuantity(STATUE_PIECE, false)).thenReturn(50);
            bot.workStage();
            bot.grindTick();
            when(leader.getItemQuantity(STATUE_PIECE, false)).thenReturn(0);
            when(instance.getProperty("4stageclear")).thenReturn("true");
            bot.workStage();
            bot.grindTick();
            attack.verify(() -> BotAttackDriver.botAttack(member)); // both beats stood down

            when(map.getId()).thenReturn(670010600);
            try (var actions = mockStatic(PqActions.class, CALLS_REAL_METHODS)) {
                bot.grindTick(); // defend in range without replacing the gate walk with a chase
                actions.verify(() -> PqActions.seekAndAttack(eq(member), eq(false), any(int[].class)), never());
            }
            attack.verify(() -> BotAttackDriver.botAttack(member), times(2));
        }
    }

    @Test
    void amoriaDeliversTheTeamsSplitQuotaAtTheNpcWithoutLettingCombatRetargetTheWalk() {
        PartyQuestBot bot = start(670010500, () -> new AmoriaPQBot(member));
        // A second member can supply the other 25. This one must not wait to get all 50 itself.
        when(member.getItemQuantity(STATUE_PIECE, false)).thenReturn(25);
        Character teammate = mock(Character.class);
        when(teammate.getItemQuantity(STATUE_PIECE, false)).thenReturn(25);
        when(instance.getPlayers()).thenReturn(List.of(leader, member, teammate));
        try (var movement = movementWithGraph();
             var inventory = mockStatic(InventoryManipulator.class);
             var drops = mockStatic(DropCommands.class);
             var actions = mockStatic(PqActions.class, call -> switch (call.getMethod().getName()) {
                 case "seekAndAttack", "attack" -> RETURNS_DEFAULTS.answer(call);
                 default -> call.callRealMethod();
             })) {
            bot.workStage();
            movement.verify(() -> GCMovement.move(eq(member), eq(-600), eq(0), any(), any()), atLeastOnce());
            bot.grindTick();
            actions.verify(() -> PqActions.attack(member), never());
            actions.verify(() -> PqActions.seekAndAttack(member, false, new int[]{STATUE_PIECE}), never());

            Point at = NPC_POSITION;
            when(member.getPosition()).thenReturn(at);
            bot.workStage();
            inventory.verify(() -> InventoryManipulator.removeById(
                    isNull(), any(InventoryType.class), eq(STATUE_PIECE), eq(25), eq(true), eq(false)));
            drops.verify(() -> DropCommands.botThrowToOwnerItemQtyAt(member, STATUE_PIECE, 25, leader, at));
        }
    }

    @Test
    void amoriaReturnsToTheNpcRatherThanTryingToReachTheLeadersHuntingPosition() {
        PartyQuestBot bot = start(670010500, () -> new AmoriaPQBot(member));
        when(member.getItemQuantity(STATUE_PIECE, false)).thenReturn(50);
        try (var movement = movementWithGraph()) {
            movement.when(() -> GCMovement.nearestReachableGround(eq(member), any(Rectangle.class), any()))
                    .thenReturn(new Point(300, 0));
            bot.workStage();
            movement.verify(() -> GCMovement.move(eq(member), eq(-600), eq(0), any(), any()), atLeastOnce());
            movement.verify(() -> GCMovement.nearestReachableGround(eq(member), any(Rectangle.class), any()), never());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "926110100, statusStg3, 2, 3", "926100100, statusStg3, 2, 3",
            "926110200, statusStg4, 0, 1", "926100200, statusStg4, 0, 1"
    })
    void magatiaStopsBothAttackPathsWhenACollectionRoomIsDone(int mapId, String flag, int open, int cleared) {
        PartyQuestBot bot = start(mapId, () -> new MagatiaPQBot(member));
        when(map.getMonsters()).thenReturn(List.of(mock(Monster.class)));
        try (var movement = movementWithGraph(); var attack = mockStatic(BotAttackDriver.class)) {
            when(instance.getIntProperty(flag)).thenReturn(open);
            bot.grindTick();
            bot.workStage();
            attack.verify(() -> BotAttackDriver.botAttack(member), times(2));
            attack.clearInvocations();

            when(instance.getIntProperty(flag)).thenReturn(cleared);
            bot.grindTick();
            bot.workStage();
            attack.verifyNoInteractions();

            when(map.getId()).thenReturn(mapId / 1000 * 1000 + 401);
            bot.grindTick(); // the escort room has its own work, regardless of the earlier flag
            attack.verify(() -> BotAttackDriver.botAttack(member));
        }
    }

    @Test
    void magatiaInvestigatorsSplitUpAndRecheckBooksSearchedByAPlayerDuringTheWalk() {
        PartyQuestBot first = start(926100000, () -> new MagatiaPQBot(member));
        when(member.getInventory(InventoryType.ETC)).thenReturn(mock(Inventory.class));
        NPC left = new NPC(2112007, new NPCStats("book"));
        left.setObjectId(2601);
        left.setPosition(new Point(-200, 0));
        NPC right = new NPC(2112007, new NPCStats("book"));
        right.setObjectId(2602);
        right.setPosition(new Point(300, 0));
        when(map.getMapObjects()).thenReturn(List.of(left, right));
        Character peer = teammate();
        when(peer.getInventory(InventoryType.ETC)).thenReturn(mock(Inventory.class));
        try (var generation = mockStatic(BotGeneration.class); var movement = movementWithGraph();
             var storage = mockStatic(CharacterStorage.class); var scripts = mockStatic(NPCScriptManager.class)) {
            PartyQuestBot second = new MagatiaPQBot(peer);
            second.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(first);
            storage.when(() -> CharacterStorage.getBotById(peer.getId())).thenReturn(second);
            movement.when(() -> GCMovement.hasGraph(peer)).thenReturn(true);
            movement.when(() -> GCMovement.nearestReachableGround(any(), any()))
                    .thenAnswer(call -> {
                        Rectangle bounds = call.getArgument(1);
                        return bounds.contains(left.getPosition()) ? left.getPosition() : right.getPosition();
                    });
            first.workStage();
            second.workStage();
            movement.verify(() -> GCMovement.move(eq(member), eq(-200), eq(0), any(), any()));
            movement.verify(() -> GCMovement.move(eq(peer), eq(300), eq(0), any(), any()));
            position.setLocation(left.getPosition());
            when(instance.getIntProperty("stg1_b1")).thenReturn(-1);
            first.workStage();
            scripts.verifyNoInteractions();
            movement.verify(() -> GCMovement.move(eq(member), eq(300), eq(0), any(), any()), never());
        } finally {
            PqActions.clearSeekState(peer.getId());
        }
    }

    @ParameterizedTest
    @CsvSource({"926110200, 4001130, 4001131, 2112005", "926100200, 4001131, 4001130, 2112006"})
    void magatiaHandsInItsOwnLetterEvenAfterTheLeaderOpensTheDoor(
            int mapId, int letter, int otherLetter, int npcId) {
        PartyQuestBot bot = start(mapId, () -> new MagatiaPQBot(member));
        when(instance.getIntProperty("statusStg4")).thenReturn(1);
        when(member.getItemQuantity(otherLetter, false)).thenReturn(1);
        when(map.getNPCById(npcId).getId()).thenReturn(npcId);
        var manager = mock(NPCScriptManager.class);
        try (var movement = movementWithGraph(); var attack = mockStatic(BotAttackDriver.class);
             var scripts = mockStatic(NPCScriptManager.class)) {
            scripts.when(NPCScriptManager::getInstance).thenReturn(manager);
            bot.workStage();
            movement.verify(() -> GCMovement.move(eq(member), eq(-600), eq(0), any(), any()), atLeastOnce());
            when(member.getItemQuantity(letter, false)).thenReturn(1);
            assertFalse(bot.isFollowingLeader());
            bot.workStage();
            bot.grindTick();
            verifyNoInteractions(manager);
            attack.verifyNoInteractions();
            position.setLocation(NPC_POSITION);
            bot.workStage();
            when(instance.getIntProperty("npcShocked")).thenReturn(1);
            assertTrue(bot.isFollowingLeader());
            bot.workStage();
            verify(manager).start(member.getClient(), npcId, 0, (Character) null);
            verifyNoMoreInteractions(manager);
        }
    }

    @Test
    void magatiaLeavesTheLastBookToABotWithSpaceAndRetriesAnAbandonedWalk() {
        PartyQuestBot investigator = start(926110000, () -> new MagatiaPQBot(member));
        when(instance.getIntProperty("statusStg1")).thenReturn(1);
        when(member.getInventory(InventoryType.ETC)).thenReturn(mock(Inventory.class));
        Character peer = teammate();
        Inventory full = mock(Inventory.class);
        when(full.isFull()).thenReturn(true);
        when(peer.getInventory(InventoryType.ETC)).thenReturn(full);
        NPC book = new NPC(2112013, new NPCStats("book"));
        book.setObjectId(2607);
        book.setPosition(new Point(200, 0));
        when(map.getMapObjects()).thenReturn(List.of(book));
        var manager = mock(NPCScriptManager.class);
        try (var generation = mockStatic(BotGeneration.class); var movement = movementWithGraph();
             var storage = mockStatic(CharacterStorage.class); var scripts = mockStatic(NPCScriptManager.class)) {
            PartyQuestBot other = new MagatiaPQBot(peer);
            other.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(peer.getId())).thenReturn(other);
            scripts.when(NPCScriptManager::getInstance).thenReturn(manager);
            movement.when(() -> GCMovement.hasGraph(peer)).thenReturn(true);
            movement.when(() -> GCMovement.isSettled(member)).thenReturn(true);
            movement.when(() -> GCMovement.nearestReachableGround(any(), any())).thenReturn(book.getPosition());
            movement.when(() -> GCMovement.move(eq(member), eq(200), eq(0), any(), any())).thenAnswer(call -> {
                call.<Runnable>getArgument(4).run();
                return null;
            });
            other.workStage();
            movement.verify(() -> GCMovement.nearestReachableGround(eq(peer), any()), never());
            assertTrue(other.isFollowingLeader());
            assertFalse(investigator.isFollowingLeader());
            investigator.workStage();
            investigator.workStage();
            assertFalse(investigator.isFollowingLeader());
            verifyNoInteractions(manager);
            position.setLocation(book.getPosition());
            investigator.workStage();
            verify(manager).start(member.getClient(), 2112013, 2607, (Character) null);
            when(member.getItemQuantity(4001130, false)).thenReturn(1);
            investigator.workStage();
            assertTrue(investigator.isFollowingLeader());
        } finally {
            PqActions.clearSeekState(peer.getId());
        }
    }

    @Test
    void magatiaReservesDifferentDocumentDoorsAndReplacesAnUnavailableMage() {
        PartyQuestBot first = start(926110200, () -> new MagatiaPQBot(member));
        Character peer = teammate();
        when(member.getJob()).thenReturn(Job.CLERIC);
        when(peer.getJob()).thenReturn(Job.CLERIC);
        Portal left = mock(Portal.class);
        Portal right = mock(Portal.class);
        when(map.getPortal("in00")).thenReturn(left);
        when(map.getPortal("in01")).thenReturn(right);
        Reactor open = mock(Reactor.class);
        when(open.getState()).thenReturn((byte) 1);
        when(map.getReactorByName(anyString())).thenReturn(open);
        try (var generation = mockStatic(BotGeneration.class); var storage = mockStatic(CharacterStorage.class);
             var actions = mockStatic(PqActions.class)) {
            PartyQuestBot second = new MagatiaPQBot(peer);
            second.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(first);
            storage.when(() -> CharacterStorage.getBotById(peer.getId())).thenReturn(second);
            actions.when(() -> PqActions.needsHuntForLeader(any(), anyInt(), eq(1))).thenReturn(true);
            first.workStage();
            second.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, right));
            actions.verify(() -> PqActions.walkThroughPortal(peer, left));
            when(peer.getJob()).thenReturn(Job.FIGHTER);
            first.setRunning(false);
            second.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(peer, right), never());
            when(peer.getJob()).thenReturn(Job.CLERIC);
            second.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(peer, right));
        }
    }

    @Test
    void magatiaMageCanEnterAsSoonAsANonMageOpensTheRightDoor() {
        PartyQuestBot mage = start(926110200, () -> new MagatiaPQBot(member));
        Character peer = teammate();
        when(member.getJob()).thenReturn(Job.CLERIC);
        when(peer.getJob()).thenReturn(Job.FIGHTER);
        Portal right = mock(Portal.class);
        when(map.getPortal("in01")).thenReturn(right);
        Reactor gate = mock(Reactor.class);
        when(map.getReactorByName("jnr3_out2")).thenReturn(gate);
        try (var generation = mockStatic(BotGeneration.class); var storage = mockStatic(CharacterStorage.class);
             var actions = mockStatic(PqActions.class)) {
            PartyQuestBot helper = new MagatiaPQBot(peer);
            helper.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(peer.getId())).thenReturn(helper);
            actions.when(() -> PqActions.needsHuntForLeader(any(), eq(4001135), eq(1))).thenReturn(true);
            actions.when(() -> PqActions.feedReactor(peer, 0, 4001133)).thenReturn(true);
            helper.workStage();
            actions.verify(() -> PqActions.feedReactor(peer, 0, 4001133));
            when(gate.getState()).thenReturn((byte) 1);
            mage.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, right));
        }
    }

    @Test
    void magatiaSpreadsBotsOverFreeLanesAndFallsBackToTheOnlyReachableDoor() {
        PartyQuestBot bot = start(926110300, () -> new MagatiaPQBot(member));
        Character peer = teammate();
        when(map.getAllPlayers()).thenReturn(List.of(member, leader, peer));
        Portal first = mock(Portal.class);
        Portal second = mock(Portal.class);
        when(first.getPortalStatus()).thenReturn(true);
        when(second.getPortalStatus()).thenReturn(true);
        when(map.getPortal("pt01")).thenReturn(first);
        when(map.getPortal("pt03")).thenReturn(second);
        try (var generation = mockStatic(BotGeneration.class); var storage = mockStatic(CharacterStorage.class);
             var movement = movementWithGraph(); var actions = mockStatic(PqActions.class)) {
            var other = spy(new MagatiaPQBot(peer));
            other.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(peer.getId())).thenReturn(other);
            actions.when(() -> PqActions.readEimInt(member, "statusStg5", 0)).thenReturn(5);
            movement.when(() -> GCMovement.portalApproachPoint(map, first)).thenReturn(new Point(100, 0));
            movement.when(() -> GCMovement.portalApproachPoint(map, second)).thenReturn(new Point(300, 0));
            movement.when(() -> GCMovement.canPathTo(member, 100, 0)).thenReturn(true);
            movement.when(() -> GCMovement.canPathTo(member, 300, 0)).thenReturn(true, false, true);
            bot.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, second));
            bot.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, first));
            doReturn(PartyQuestBot.BotState.TRADING).when(other).getState();
            bot.workStage();
            actions.verify(() -> PqActions.walkThroughPortal(member, first), times(2));
        }
    }

    @ParameterizedTest
    @CsvSource({"926110401,9300138,2112010", "926100401,9300137,2112000"})
    void magatiaSplitsTheGuardAndBossFightAndRegroupsAfterEscortFailure(int mapId, int captiveId, int npcId) {
        PartyQuestBot fighter = start(mapId, () -> new MagatiaPQBot(member));
        Character peer = teammate();
        when(peer.getPosition()).thenReturn(new Point(-400, -116));
        var captain = member.getParty().getLeader();
        when(member.getParty().getMembers()).thenReturn(List.of(captain));
        when(leader.getId()).thenReturn(12);
        Monster captive = mock(Monster.class);
        when(captive.isAlive()).thenReturn(true);
        when(captive.getPosition()).thenReturn(new Point(-400, -116));
        when(map.getMonsterById(captiveId)).thenReturn(captive);
        Monster boss = mock(Monster.class);
        Monster attacker = mock(Monster.class);
        when(attacker.getId()).thenReturn(9300150);
        NPC npc = mock(NPC.class);
        when(npc.getId()).thenReturn(npcId);
        when(npc.getPosition()).thenReturn(position);
        when(map.getNPCById(npcId)).thenReturn(npc);
        var manager = mock(NPCScriptManager.class);
        try (var generation = mockStatic(BotGeneration.class); var movement = movementWithGraph();
             var attack = mockStatic(BotAttackDriver.class); var storage = mockStatic(CharacterStorage.class);
             var scripts = mockStatic(NPCScriptManager.class)) {
            scripts.when(NPCScriptManager::getInstance).thenReturn(manager);
            PartyQuestBot guard = new MagatiaPQBot(peer);
            guard.setRunning(true);
            storage.when(() -> CharacterStorage.getBotById(peer.getId())).thenReturn(guard);
            storage.when(() -> CharacterStorage.getBotById(member.getId())).thenReturn(fighter);
            guard.workStage();
            verifyNoInteractions(manager);
            fighter.workStage();
            when(instance.getIntProperty("statusStg7")).thenReturn(2);
            fighter.workStage();
            verify(manager).start(member.getClient(), npcId, 0, (Character) null);
            assertTrue(PqActions.huntFilterAdmits(peer, attacker));
            assertFalse(PqActions.huntFilterAdmits(peer, boss), "The guard must stay on the upper platform");
            assertFalse(PqActions.huntFilterAdmits(member, attacker), "The boss team must leave the guard's targets alone");
            assertTrue(PqActions.huntFilterAdmits(member, boss));
            when(map.getMonsterById(9300150)).thenReturn(attacker);
            guard.workStage();
            attack.verify(() -> BotAttackDriver.botAttack(peer));
            when(instance.getIntProperty("escortFail")).thenReturn(1);
            guard.workStage();
            assertTrue(PqActions.huntFilterAdmits(peer, boss));
        } finally {
            PqActions.clearSeekState(peer.getId());
        }
    }

    private Character teammate() {
        Character peer = mock(Character.class);
        when(peer.getId()).thenReturn(BOT_ID - 1);
        when(peer.getHp()).thenReturn(100);
        when(peer.getMap()).thenReturn(map);
        when(peer.getMapId()).thenAnswer(call -> map.getId());
        when(peer.getPosition()).thenReturn(new Point());
        when(peer.getEventInstance()).thenReturn(instance);
        when(peer.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        when(instance.getPlayers()).thenReturn(List.of(leader, member, peer));
        return peer;
    }

    private PartyQuestBot start(int mapId, Supplier<PartyQuestBot> factory) {
        when(map.getId()).thenReturn(mapId);
        try (var generation = mockStatic(BotGeneration.class)) {
            PartyQuestBot bot = factory.get();
            bot.setRunning(true);
            return bot;
        }
    }

    private MockedStatic<GCMovement> movementWithGraph() {
        var movement = mockStatic(GCMovement.class);
        movement.when(() -> GCMovement.hasGraph(member)).thenReturn(true);
        movement.when(GCMovement::isVirtualClock).thenReturn(true);
        return movement;
    }

    private MapItem postedMedal(int itemId) {
        when(leader.getId()).thenReturn(BOT_ID - 1);
        MapItem posted = medalDrop(itemId);
        when(posted.getDropper()).thenReturn(member);
        when(posted.isPermanentOwner()).thenReturn(true);
        doReturn(leader.getId()).when(posted).getOwnerId();
        return posted;
    }

    private MapItem medalDrop(int itemId) {
        MapItem drop = mock(MapItem.class);
        Item item = mock(Item.class);
        when(item.getQuantity()).thenReturn((short) 1);
        when(drop.getItem()).thenReturn(item);
        when(drop.getItemId()).thenReturn(itemId);
        when(drop.getPosition()).thenReturn(position);
        when(drop.getOwnerId()).thenReturn(BOT_ID);
        return drop;
    }
}
