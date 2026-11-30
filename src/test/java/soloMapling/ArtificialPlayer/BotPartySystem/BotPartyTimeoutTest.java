package soloMapling.ArtificialPlayer.BotPartySystem;

import org.gms.client.Character;
import org.gms.client.inventory.Inventory;
import org.gms.client.inventory.InventoryType;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.net.server.world.PartyOperation;
import org.gms.net.server.world.World;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import soloMapling.ArtificialPlayer.BotCommandsPack.WarpCommands;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindTickRegistry;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotTypes.Carnival.CarnivalPQBot;
import soloMapling.ArtificialPlayer.BotTypes.FollowerBot;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPqData;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQBot;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQConstants;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQOrchestrator;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OPQSharedContext;
import soloMapling.ArtificialPlayer.BotTypes.SocialBot;
import soloMapling.ArtificialPlayer.BotTypes.TrainingBot;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.server.BotTickService;
import soloMapling.server.ExecutorServiceManager;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class BotPartyTimeoutTest {
    private static final int BOT_ID = 880201;
    private static final int LEADER_ID = 42;
    private static final int PARTY_ID = 100;
    private final BotPartyTimeout timeout = new BotPartyTimeout();

    @BeforeAll
    static void stubHost() throws Exception {
        BotPartyQueueTest.stubHostEnvironment();
    }

    @Test
    void checksOncePerMinuteAndWakesTrainingBotAfterTwoOfflineSamples() {
        Team team = new Team(member(LEADER_ID, false));
        team.party.addMember(member(43, true)); // an online teammate need not be on the bot's map
        TrainingBot bot = team.runningBot(TrainingBot.class);
        var executor = mock(ScheduledExecutorService.class);
        var future = mock(ScheduledFuture.class);
        doReturn(future).when(executor).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any());
        try (var executors = mockStatic(ExecutorServiceManager.class);
             var storage = mockStatic(CharacterStorage.class)) {
            executors.when(ExecutorServiceManager::getScheduledExecutorService).thenReturn(executor);
            storage.when(CharacterStorage::getAllBots).thenAnswer(call -> {
                assertFalse(Thread.holdsLock(timeout));
                return Map.of(BOT_ID, bot);
            });
            timeout.start();
            var job = ArgumentCaptor.forClass(Runnable.class);
            verify(executor).scheduleWithFixedDelay(job.capture(), eq(60L), eq(60L), eq(TimeUnit.SECONDS));
            Runnable scan = job.getValue();

            scan.run();
            scan.run();
            assertFalse(timeout.leaveIfExpired(bot));
            team.party.updateMember(member(43, false));
            scan.run();
            assertFalse(timeout.leaveIfExpired(bot));
            verify(bot, never()).requestTickWithin(anyLong());
            scan.run();
            verify(bot).requestTickWithin(0);
            assertTrue(timeout.leaveIfExpired(bot));
        } finally {
            timeout.stop();
        }
        verify(future).cancel(false);
        verify(team.world).updateParty(PARTY_ID, PartyOperation.LEAVE, team.botMember);
        assertNull(team.avatar.getParty());
    }

    @Test
    void rechecksPresenceAtDepartureAndRestartsAfterARelogBetweenSweeps() {
        Team team = new Team(member(LEADER_ID, false));
        FollowerBot bot = team.runningBot(FollowerBot.class);
        sweep(bot);
        sweep(bot);

        team.party.updateMember(member(LEADER_ID, true));
        assertFalse(timeout.leaveIfExpired(bot));
        team.party.updateMember(member(LEADER_ID, false));
        assertFalse(timeout.leaveIfExpired(bot));

        sweep(bot);
        assertFalse(timeout.leaveIfExpired(bot));
        verifyNoInteractions(team.world);
        sweep(bot);
        assertTrue(timeout.leaveIfExpired(bot));
    }

    @Test
    void doesNotExpireBotOnlyQuestTeams() {
        Team team = new Team(member(BOT_ID + 1, true));
        CarnivalPQBot bot = team.runningBot(CarnivalPQBot.class);
        sweep(bot);
        sweep(bot);
        verify(bot, never()).requestTickWithin(anyLong());
        assertFalse(timeout.leaveIfExpired(bot));
    }

    @Test
    void keepsWatchingTheSamePartyAcrossAFollowersReturnToTown() {
        Team team = new Team(member(LEADER_ID, true));
        FollowerBot follower = team.runningBot(FollowerBot.class);
        sweep(follower);
        when(follower.getRunning()).thenReturn(false);
        sweep(follower);
        SocialBot townBot = team.runningBot(SocialBot.class);
        sweep(townBot);

        team.party.updateMember(member(LEADER_ID, false));
        sweep(townBot);
        sweep(townBot);
        verify(townBot).requestTickWithin(0);
        assertTrue(timeout.leaveIfExpired(townBot));
    }

    @Test
    void retriesAnotherDepartureWithoutHoldingALockAcrossHostCalls() {
        Team team = new Team(member(LEADER_ID, false));
        TrainingBot first = team.runningBot(TrainingBot.class);
        Character peerAvatar = mock(Character.class);
        PartyCharacter peerMember = member(BOT_ID + 1, true);
        team.party.addMember(peerMember);
        team.configureAvatar(peerAvatar, peerMember);
        TrainingBot peer = team.runningBot(TrainingBot.class, peerAvatar);
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(team.party));
            assertFalse(Thread.holdsLock(timeout));
            assertFalse(timeout.leaveIfExpired(peer));
            return null;
        }).when(team.world).updateParty(PARTY_ID, PartyOperation.LEAVE, team.botMember);

        sweep(first, peer);
        sweep(first, peer);
        assertTrue(timeout.leaveIfExpired(first));
        verify(peer).requestTickWithin(1_000);
        verify(team.world, never()).updateParty(PARTY_ID, PartyOperation.LEAVE, peerMember);
        assertTrue(timeout.leaveIfExpired(peer));
        verify(team.world).updateParty(PARTY_ID, PartyOperation.LEAVE, peerMember);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void doesNotLeaveAgainWhenTheHostAlreadyExpelledTheBotOrDisbandedTheParty(boolean disbanded) {
        Team team = new Team(member(LEADER_ID, false));
        TrainingBot bot = team.runningBot(TrainingBot.class);
        MapleMap map = mock(MapleMap.class);
        when(team.avatar.getMap()).thenReturn(map);
        sweep(bot);
        sweep(bot);
        if (disbanded) {
            when(team.world.getParty(PARTY_ID)).thenReturn(null);
        } else {
            team.party.removeMember(team.botMember);
        }

        assertFalse(timeout.leaveIfExpired(bot));
        assertFalse(timeout.leaveIfExpired(bot));
        verifyNoInteractions(map);
        verify(team.world, times(disbanded ? 1 : 0)).getParty(PARTY_ID);
        verify(team.world, never()).updateParty(anyInt(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void questTimeoutLeavesThePartyAndReturnsToThePublicLobby(boolean orbis) {
        Team team = new Team(member(LEADER_ID, false));
        int lobbyId = orbis ? OPQConstants.OPQ_LOBBY : KerningPqData.RECRUIT_MAP;
        MapleMap lobby = mock(MapleMap.class);
        when(lobby.getId()).thenReturn(lobbyId);
        MapleMap stage = mock(MapleMap.class);
        when(stage.getId()).thenReturn(orbis ? OPQConstants.OPQ_STAGE_1 : 103000800);
        when(team.avatar.getMap()).thenReturn(stage);
        when(team.avatar.getMapId()).thenAnswer(call -> team.avatar.getMap().getId());
        when(team.avatar.getInventory(InventoryType.EQUIPPED)).thenReturn(mock(Inventory.class));
        EventInstanceManager instance = mock(EventInstanceManager.class);
        when(team.avatar.getEventInstance()).thenReturn(instance);
        doAnswer(call -> {
            when(team.avatar.getEventInstance()).thenReturn(null);
            return null;
        }).when(instance).unregisterPlayer(team.avatar);
        AtomicReference<Runnable> tick = new AtomicReference<>();
        OPQOrchestrator orchestrator = mock(OPQOrchestrator.class);
        when(orchestrator.getSharedContext()).thenReturn(new OPQSharedContext());

        try (var generation = mockStatic(BotGeneration.class);
             var coordinator = mockStatic(OPQOrchestrator.class, call -> orchestrator);
             var registry = mockStatic(GrindTickRegistry.class);
             var wheel = mockStatic(BotTickService.class);
             var movement = mockStatic(GCMovement.class);
             var warps = mockStatic(WarpCommands.class);
             var timeouts = mockStatic(BotPartyTimeout.class, CALLS_REAL_METHODS)) {
            registry.when(GrindTickRegistry::getInstance).thenReturn(mock(GrindTickRegistry.class));
            wheel.when(() -> BotTickService.register(eq(BOT_ID), any(Runnable.class), anyLong(), anyLong()))
                    .thenAnswer(call -> {
                        tick.set(call.getArgument(1));
                        return null;
                    });
            timeouts.when(BotPartyTimeout::getInstance).thenReturn(timeout);
            warps.when(() -> WarpCommands.mapForBot(team.avatar, lobbyId)).thenReturn(lobby);
            movement.when(() -> GCMovement.changeMap(team.avatar, lobby, null)).thenAnswer(call -> {
                assertNull(team.avatar.getParty());
                assertNull(team.avatar.getEventInstance());
                when(team.avatar.getMap()).thenReturn(lobby);
                return null;
            });
            BotSM bot = orbis ? new OPQBot(team.avatar) : new KerningPQBot(team.avatar);
            bot.setRunning(true);
            bot.startScheduledTask();
            sweep(bot);
            sweep(bot);
            wheel.verify(() -> BotTickService.requestEarlierTick(BOT_ID, tick.get(), 0));

            tick.get().run();

            verify(team.world).updateParty(PARTY_ID, PartyOperation.LEAVE, team.botMember);
            var order = inOrder(instance);
            order.verify(instance).leftParty(team.avatar);
            order.verify(instance).unregisterPlayer(team.avatar);
            assertSame(lobby, team.avatar.getMap());
            if (bot instanceof OPQBot opq) {
                assertEquals(OPQBot.OPQBotState.RECRUITMENT, opq.getOPQBotState());
            }
        }
    }

    private void sweep(BotSM... bots) {
        timeout.sweep(List.of(bots));
    }

    private static PartyCharacter member(int id, boolean online) {
        PartyCharacter member = mock(PartyCharacter.class);
        when(member.getId()).thenReturn(id);
        when(member.isOnline()).thenReturn(online);
        return member;
    }

    private static final class Team {
        final Character avatar = mock(Character.class);
        final World world = mock(World.class);
        final PartyCharacter botMember = member(BOT_ID, true);
        final Party party;

        Team(PartyCharacter leader) {
            party = new Party(PARTY_ID, leader);
            party.addMember(leader);
            party.addMember(botMember);
            when(world.getParty(PARTY_ID)).thenReturn(party);
            configureAvatar(avatar, botMember);
        }

        void configureAvatar(Character avatar, PartyCharacter member) {
            int id = member.getId();
            when(avatar.getId()).thenReturn(id);
            when(avatar.getWorldServer()).thenReturn(world);
            when(avatar.getMPC()).thenReturn(member);
            when(avatar.getParty()).thenReturn(party);
            doAnswer(call -> {
                when(avatar.getParty()).thenReturn(null);
                return null;
            }).when(avatar).setParty(null);
        }

        <T extends BotSM> T runningBot(Class<T> type) {
            return runningBot(type, avatar);
        }

        <T extends BotSM> T runningBot(Class<T> type, Character avatar) {
            T bot = mock(type);
            when(bot.getChr()).thenReturn(avatar);
            when(bot.getRunning()).thenReturn(true);
            return bot;
        }
    }
}
