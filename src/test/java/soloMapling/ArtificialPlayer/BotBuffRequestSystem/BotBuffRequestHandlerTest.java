package soloMapling.ArtificialPlayer.BotBuffRequestSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.constants.skills.Assassin;
import org.gms.constants.skills.Bandit;
import org.gms.manager.ServerManager;
import org.gms.net.server.Server;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.property.ServiceProperty;
import org.gms.server.maps.MapleMap;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffEffects;
import soloMapling.server.ExecutorServiceManager;

import java.awt.Point;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
        try (var effects = mockStatic(BotBuffEffects.class)) {
            BotBuffRequestHandler.tryAutoBuff(bot, now);
            effects.verify(() -> BotBuffEffects.durationOf(skillId));
            effects.verifyNoMoreInteractions();

            effects.when(() -> BotBuffEffects.durationOf(skillId)).thenReturn(200_000);
            BotBuffRequestHandler.tryAutoBuff(bot, now);
            BotBuffRequestHandler.tryAutoBuff(bot, now + 5_000);
            effects.verify(() -> BotBuffEffects.givePartyBuff(bot, skillId, List.of(first, second)));

            when(first.hasBuffFromSourceid(skillId)).thenReturn(true);
            when(second.hasBuffFromSourceid(skillId)).thenReturn(true);
            effects.clearInvocations();
            BotBuffRequestHandler.tryAutoBuff(bot, now + 60_000);
            effects.verifyNoInteractions();

            when(second.hasBuffFromSourceid(skillId)).thenReturn(false);
            BotBuffRequestHandler.tryAutoBuff(bot, now + 65_000);
            effects.verify(() -> BotBuffEffects.givePartyBuff(bot, skillId, List.of(second)));
        } finally {
            BotBuffRequestHandler.clearBot(bot.getId());
        }
    }

    @Test
    void aStoppedSweepCannotRunAfterTheSchedulerRestarts() {
        var executor = mock(ScheduledExecutorService.class);
        var future = mock(ScheduledFuture.class);
        doReturn(future).when(executor).scheduleWithFixedDelay(any(Runnable.class), eq(5L), eq(5L), eq(TimeUnit.SECONDS));
        Server server = mock(Server.class);
        when(server.getWorlds()).thenReturn(List.of());
        try (var executors = mockStatic(ExecutorServiceManager.class);
             var servers = mockStatic(Server.class)) {
            executors.when(ExecutorServiceManager::getScheduledExecutorService).thenReturn(executor);
            servers.when(Server::getInstance).thenReturn(server);
            BotBuffRequestHandler.startAutoBuffs();
            BotBuffRequestHandler.startAutoBuffs();
            var first = ArgumentCaptor.forClass(Runnable.class);
            verify(executor).scheduleWithFixedDelay(first.capture(), eq(5L), eq(5L), eq(TimeUnit.SECONDS));
            first.getValue().run();
            verify(server).getWorlds();

            BotBuffRequestHandler.stopAutoBuffs();
            BotBuffRequestHandler.startAutoBuffs();
            first.getValue().run();
            verify(server).getWorlds();
        } finally {
            BotBuffRequestHandler.stopAutoBuffs();
        }
        verify(future, times(2)).cancel(false);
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
