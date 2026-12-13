package soloMapling.ArtificialPlayer.BotBuffRequestSystem;

import org.gms.client.BuffStat;
import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.constants.skills.Assassin;
import org.gms.constants.skills.Bandit;
import org.gms.constants.skills.Buccaneer;
import org.gms.manager.ServerManager;
import org.gms.net.packet.Packet;
import org.gms.net.server.Server;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.property.ServiceProperty;
import org.gms.server.StatEffect;
import org.gms.server.maps.MapleMap;
import org.gms.service.ConfigService;
import org.gms.util.PacketCreator;
import org.gms.util.Pair;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffEffects;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.ArtificialPlayer.GCMoveSystem.LodCounts;
import soloMapling.server.ExecutorServiceManager;
import soloMapling.server.MethodScheduler;

import java.awt.Point;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BotBuffRequestHandlerTest {

    @BeforeAll
    static void stubHostEnvironment() throws ReflectiveOperationException {
        // Character and Job resolve host services and messages during class initialization.
        var context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        var config = mock(ConfigService.class);
        when(config.loadGameConfigs()).thenReturn(List.of());
        when(context.getBean(ConfigService.class)).thenReturn(config);
        var properties = mock(ServiceProperty.class);
        when(properties.getLanguage()).thenReturn("zh-CN");
        when(context.getBean(ServiceProperty.class)).thenReturn(properties);
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        for (String name : List.of("messageSource", "logSource", "exceptionSource")) {
            when(context.getBean(name, MessageSource.class)).thenReturn(messages);
        }
        var setter = ServerManager.class.getDeclaredMethod("setApplicationContext", ApplicationContext.class);
        setter.setAccessible(true);
        setter.invoke(new ServerManager(), context);
    }

    @Test
    void genericTriggersAreRecognized() {
        String[] lines = {
                "buff", "BUFF", "buffs", "加buff", "加个buff", "给我加buff", "来个buff",
                "上个buff", "上buff", "+", "＋", "++", "+++", "＋＋＋", "+ +++", "buff pls",
                "请加buff", "加一个buff", "+++++", "+buff", "++buff", "+BUFF", "＋+buff", "＋加buff"
        };
        for (String line : lines) {
            assertTrue(BotBuffRequestHandler.isBuffRequest(line.trim().toLowerCase()),
                    "should be a request: " + line);
        }
    }

    @Test
    void specificBuffNamesAreNoLongerTriggers() {
        String[] lines = {"hs", "hs pls", "holy symbol", "mw", "maple warrior", "hb", "bless", "haste", "se"};
        for (String line : lines) {
            assertFalse(BotBuffRequestHandler.isBuffRequest(line.toLowerCase()),
                    "should NOT be a request anymore: " + line);
        }
    }

    @Test
    void unrelatedChatIsNotARequest() {
        String[] lines = {"where is the boss", "让我打个怪", "how are you", "123", "buffalo", "加血", ""};
        for (String line : lines) {
            assertFalse(BotBuffRequestHandler.isBuffRequest(line.toLowerCase()),
                    "should NOT be a request: " + line);
        }
    }

    @Test
    void autoBuffBatchesNearbyTeammatesAndHonorsCooldown() {
        MapleMap map = mock(MapleMap.class);
        Party party = mock(Party.class);
        Character bot = place(map, party, 62501, new Point(0, 0));
        Job job = Job.ASSASSIN;
        when(bot.getJob()).thenReturn(job);
        when(bot.getLevel()).thenReturn(30);
        Character first = place(map, party, 1001, new Point(300, -200));
        Character second = place(map, party, 1002, new Point(10, 0));
        Character buffed = place(map, party, 1003, new Point(10, 0));
        when(buffed.hasBuffFromSourceid(Bandit.HASTE)).thenReturn(true);
        Character distant = place(map, party, 1004, new Point(301, 0));
        Character warped = place(map, party, 1005, new Point(10, 0));
        MapleMap otherMap = mock(MapleMap.class);
        when(warped.getMap()).thenReturn(otherMap);
        List<PartyCharacter> members = List.of(
                member(bot), member(first), member(second), member(buffed), member(distant), member(warped));
        when(party.getMembers()).thenReturn(members);

        int skillId = Assassin.HASTE;
        long now = 1_000;
        var isBot = BotHelpers.botClassifierSnapshot();
        var active = new AtomicBoolean(true);
        try (var effects = mockStatic(BotBuffEffects.class)) {
            BotBuffRequestHandler.tryAutoBuff(bot, party, now, isBot, () -> true);
            effects.verify(() -> BotBuffEffects.durationOf(skillId));
            effects.verifyNoMoreInteractions();

            effects.when(() -> BotBuffEffects.durationOf(skillId)).thenReturn(200_000);
            effects.when(() -> BotBuffEffects.givePartySupportBuff(eq(bot), eq(skillId), any(), any()))
                    .thenReturn(false, true); // airborne on the first sweep, grounded on the second
            BotBuffRequestHandler.tryAutoBuff(bot, party, now, isBot, () -> true);
            BotBuffRequestHandler.tryAutoBuff(bot, party, now + 5_000, isBot, active::get);
            BotBuffRequestHandler.tryAutoBuff(bot, party, now + 10_000, isBot, () -> true);
            ArgumentCaptor<Predicate<Character>> canReceive = ArgumentCaptor.captor();
            effects.verify(() -> BotBuffEffects.givePartySupportBuff(
                    eq(bot), eq(skillId), eq(List.of(first, second)), canReceive.capture()), times(2));
            assertTrue(canReceive.getValue().test(first));
            when(first.isChangingMaps()).thenReturn(true);
            assertFalse(canReceive.getValue().test(first));
            when(first.isChangingMaps()).thenReturn(false);
            active.set(false);
            assertFalse(canReceive.getValue().test(first));

            when(first.hasBuffFromSourceid(skillId)).thenReturn(true);
            when(second.hasBuffFromSourceid(skillId)).thenReturn(true);
            effects.clearInvocations();
            BotBuffRequestHandler.tryAutoBuff(bot, party, now + 60_000, isBot, () -> true);
            effects.verifyNoInteractions();

            when(second.hasBuffFromSourceid(skillId)).thenReturn(false);
            BotBuffRequestHandler.tryAutoBuff(bot, party, now + 65_000, isBot, () -> true);
            effects.verify(() -> BotBuffEffects.givePartySupportBuff(eq(bot), eq(skillId), eq(List.of(second)), any()));
        } finally {
            BotBuffRequestHandler.clearBot(bot.getId());
        }
    }

    @Test
    void manualBuffRequestAcceptsATemplateBotWithoutTheHostLoginFlag() {
        MapleMap map = mock(MapleMap.class);
        Party party = mock(Party.class);
        Character bot = place(map, party, 62502, new Point(0, 0));
        Job job = Job.ASSASSIN;
        when(bot.getJob()).thenReturn(job);
        when(bot.getLevel()).thenReturn(30);
        when(bot.isLoggedInWorld()).thenReturn(false);
        Character player = place(map, party, 1010, new Point(10, 0));
        var members = List.of(member(bot), member(player));
        when(party.getMembers()).thenReturn(members);

        var delayed = new AtomicReference<Runnable>();
        try (var scheduler = mockStatic(MethodScheduler.class);
             var effects = mockStatic(BotBuffEffects.class);
             var movement = mockStatic(MovementCommands.class);
             var social = mockStatic(SocialCommands.class)) {
            scheduler.when(() -> MethodScheduler.runAfterDelay(any(Runnable.class), anyLong())).thenAnswer(call -> {
                delayed.set(call.getArgument(0));
                return null;
            });
            effects.when(() -> BotBuffEffects.durationOf(Assassin.HASTE, bot)).thenReturn(200_000);
            effects.when(() -> BotBuffEffects.giveExtendedBuff(bot, Assassin.HASTE, List.of(player), 200_000))
                    .thenReturn(false, true);
            BotBuffRequestHandler.tryHandle(player, "+++");
            delayed.get().run();
            delayed.get().run();
            delayed.get().run();
            effects.verify(() -> BotBuffEffects.giveExtendedBuff(bot, Assassin.HASTE, List.of(player), 200_000), times(2));
        } finally {
            BotBuffRequestHandler.clearBot(bot.getId());
        }
    }

    @Test
    void autoBuffOffersBuccaneerSupportAfterFourthJobUnlocks() {
        MapleMap map = mock(MapleMap.class);
        Party party = mock(Party.class);
        Character bot = place(map, party, 62503, new Point(0, 0));
        Character player = place(map, party, 1001, new Point(10, 0));
        List<PartyCharacter> members = List.of(member(bot), member(player));
        when(party.getMembers()).thenReturn(members);
        when(bot.getJob()).thenReturn(Job.BUCCANEER);
        when(bot.getLevel()).thenReturn(119);
        var isBot = BotHelpers.botClassifierSnapshot();
        try (var effects = mockStatic(BotBuffEffects.class)) {
            BotBuffRequestHandler.tryAutoBuff(bot, party, 1_000, isBot, () -> true);
            effects.verifyNoInteractions();

            when(bot.getLevel()).thenReturn(120);
            effects.when(() -> BotBuffEffects.durationOf(Buccaneer.MAPLE_WARRIOR)).thenReturn(900_000);
            effects.when(() -> BotBuffEffects.durationOf(Buccaneer.SPEED_INFUSION)).thenReturn(300_000);
            BotBuffRequestHandler.tryAutoBuff(bot, party, 1_000, isBot, () -> true);
            effects.verify(() -> BotBuffEffects.givePartySupportBuff(eq(bot), eq(Buccaneer.MAPLE_WARRIOR),
                    eq(List.of(player)), any()));
            effects.verify(() -> BotBuffEffects.givePartySupportBuff(eq(bot), eq(Buccaneer.SPEED_INFUSION),
                    eq(List.of(player)), any()));
        } finally {
            BotBuffRequestHandler.clearBot(bot.getId());
        }
    }

    @Test
    void autoSupportBuffUsesHostOverwriteAndDurationWithoutUpdatingHpMp() {
        MapleMap map = mock(MapleMap.class);
        Character bot = mock(Character.class);
        when(bot.getMap()).thenReturn(map);
        Character player = mock(Character.class);
        when(player.getMap()).thenReturn(map);
        Character left = mock(Character.class);
        Skill skill = mock(Skill.class);
        StatEffect effect = mock(StatEffect.class);
        when(skill.getMaxLevel()).thenReturn(20);
        when(skill.getEffect(20)).thenReturn(effect);
        when(effect.getStatups()).thenReturn(List.of(new Pair<>(BuffStat.SPEED, 40)));
        when(effect.getBuffSourceId()).thenReturn(Assassin.HASTE);
        when(effect.getBuffLocalDuration()).thenReturn(200_000);
        Server server = mock(Server.class);
        when(server.getCurrentTime()).thenReturn(1_000L);

        try (var skills = mockStatic(SkillFactory.class);
             var servers = mockStatic(Server.class)) {
            skills.when(() -> SkillFactory.getSkill(Assassin.HASTE)).thenReturn(skill);
            servers.when(Server::getInstance).thenReturn(server);
            BotBuffEffects.givePartySupportBuff(bot, Assassin.HASTE, List.of(player, left), target -> target == player);
        }

        var order = inOrder(player);
        order.verify(player).cancelEffect(effect, true, -1L);
        order.verify(player).registerEffect(effect, 1_000L, 201_000L, false);
        verify(effect, never()).applyToTarget(bot, player);
        verifyNoInteractions(left);
    }

    @Test
    void speedInfusionUsesThePiratePacketForBothTheRecipientAndObservers() {
        MapleMap map = mock(MapleMap.class);
        Character bot = mock(Character.class);
        Character recipient = mock(Character.class);
        when(bot.getMap()).thenReturn(map);
        when(recipient.getMap()).thenReturn(map);
        when(recipient.getId()).thenReturn(1010);
        int skillId = Buccaneer.SPEED_INFUSION;
        List<Pair<BuffStat, Integer>> stats = List.of(new Pair<>(BuffStat.SPEED_INFUSION, -2));
        StatEffect effect = mock(StatEffect.class);
        when(effect.getStatups()).thenReturn(stats);
        when(effect.getBuffSourceId()).thenReturn(skillId);
        when(effect.getBuffLocalDuration()).thenReturn(300_000);
        Skill skill = mock(Skill.class);
        when(skill.getMaxLevel()).thenReturn(20);
        when(skill.getEffect(20)).thenReturn(effect);
        try (var skills = mockStatic(SkillFactory.class);
             var servers = mockStatic(Server.class)) {
            skills.when(() -> SkillFactory.getSkill(skillId)).thenReturn(skill);
            Server server = mock(Server.class);
            servers.when(Server::getInstance).thenReturn(server);
            BotBuffEffects.givePartySupportBuff(bot, skillId, List.of(recipient), target -> true);
        }

        byte[] own = PacketCreator.givePirateBuff(stats, skillId, 300).getBytes();
        byte[] foreign = PacketCreator.giveForeignPirateBuff(recipient.getId(), skillId, 300, stats).getBytes();
        verify(recipient).sendPacket(argThat((Packet packet) -> Arrays.equals(own, packet.getBytes())));
        verify(map).broadcastMessage(eq(recipient),
                argThat((Packet packet) -> Arrays.equals(foreign, packet.getBytes())), eq(false));
    }

    @Test
    void sweepUsesASingleWorkerAndReusesTheObserverSnapshot() {
        var timer = mock(ScheduledExecutorService.class);
        var timerFuture = mock(ScheduledFuture.class);
        doReturn(timerFuture).when(timer).scheduleWithFixedDelay(any(Runnable.class), eq(5L), eq(5L), eq(TimeUnit.SECONDS));
        var workers = mock(ExecutorService.class);
        var workerFuture = mock(Future.class);
        doReturn(workerFuture).when(workers).submit(any(Runnable.class));
        Server server = mock(Server.class);
        when(server.getWorlds()).thenReturn(List.of());
        Character observed = mock(Character.class);
        when(observed.getId()).thenReturn(1001);
        when(observed.isLoggedInWorld()).thenReturn(true);
        try (var executors = mockStatic(ExecutorServiceManager.class);
             var servers = mockStatic(Server.class);
             var lod = mockStatic(LodCounts.class)) {
            executors.when(ExecutorServiceManager::getScheduledExecutorService).thenReturn(timer);
            executors.when(ExecutorServiceManager::getVirtualThreadExecutorService).thenReturn(workers);
            servers.when(Server::getInstance).thenReturn(server);
            lod.when(LodCounts::observedPlayers).thenReturn(null);
            BotBuffRequestHandler.startAutoBuffs();
            BotBuffRequestHandler.startAutoBuffs();
            var tasks = ArgumentCaptor.forClass(Runnable.class);
            verify(timer).scheduleWithFixedDelay(tasks.capture(), eq(5L), eq(5L), eq(TimeUnit.SECONDS));
            Runnable first = tasks.getValue();
            first.run();
            first.run();
            verifyNoInteractions(server);
            var work = ArgumentCaptor.forClass(Runnable.class);
            verify(workers).submit(work.capture());
            Runnable oldWork = work.getValue();
            oldWork.run();
            verify(server).getWorlds();

            BotBuffRequestHandler.stopAutoBuffs();
            BotBuffRequestHandler.startAutoBuffs();
            verify(timer, times(2)).scheduleWithFixedDelay(tasks.capture(), eq(5L), eq(5L), eq(TimeUnit.SECONDS));
            tasks.getValue().run();
            verify(workers).submit(any(Runnable.class));

            when(workerFuture.isDone()).thenReturn(true);
            first.run();
            verify(workers).submit(any(Runnable.class));
            oldWork.run();
            lod.when(LodCounts::observedPlayers).thenReturn(List.of(observed));
            tasks.getValue().run();
            verify(workers, times(2)).submit(work.capture());
            work.getValue().run();
            verify(observed).getParty();
            verify(server).getWorlds();
        } finally {
            BotBuffRequestHandler.stopAutoBuffs();
        }
        verify(timerFuture, times(2)).cancel(false);
    }

    private static Character place(MapleMap map, Party party, int id, Point pos) {
        Character chr = mock(Character.class);
        when(chr.getId()).thenReturn(id);
        when(chr.getParty()).thenReturn(party);
        when(chr.getMap()).thenReturn(map);
        when(chr.getPosition()).thenReturn(pos);
        when(chr.isAlive()).thenReturn(true);
        when(chr.isLoggedInWorld()).thenReturn(true);
        when(map.getMapObject(id)).thenReturn(chr);
        return chr;
    }

    private static PartyCharacter member(Character chr) {
        int id = chr.getId();
        PartyCharacter member = mock(PartyCharacter.class);
        when(member.getId()).thenReturn(id);
        return member;
    }
}
