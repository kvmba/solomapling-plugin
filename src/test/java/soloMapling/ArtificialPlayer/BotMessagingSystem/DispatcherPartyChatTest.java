package soloMapling.ArtificialPlayer.BotMessagingSystem;

import org.gms.client.Character;
import org.gms.manager.ServerManager;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotInteractorsHandler;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.server.ExecutorServiceManager;

import java.awt.Point;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DispatcherPartyChatTest {
    @Test
    void onlyRecognizedPartyChatStartsAnInquiry() {
        // Initialize the shared dispatcher before stubbing the executors for this test instance.
        MessageQueue.getInstance();
        MessageQueue queue = mock(MessageQueue.class);
        ExecutorService executor = mock(ExecutorService.class);
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ApplicationContext context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        try (var host = mockStatic(ServerManager.class);
             var services = mockStatic(ExecutorServiceManager.class);
             var storage = mockStatic(CharacterStorage.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(context);
            services.when(ExecutorServiceManager::getExecutorService).thenReturn(executor);
            services.when(ExecutorServiceManager::getScheduledExecutorService).thenReturn(scheduler);

            Character player = mock(Character.class);
            Character member = mock(Character.class);
            MapleMap map = mock(MapleMap.class);
            Party party = mock(Party.class);
            PartyCharacter teammate = mock(PartyCharacter.class);
            BotSM bot = mock(BotSM.class);
            BotInteractorsHandler interactors = mock(BotInteractorsHandler.class);
            int botId = 999;

            when(player.getName()).thenReturn("Player");
            when(player.getMap()).thenReturn(map);
            when(player.getParty()).thenReturn(party);
            when(player.getPosition()).thenReturn(new Point(10, 10));
            when(member.getId()).thenReturn(botId);
            when(member.getName()).thenReturn("Bot");
            when(member.getPosition()).thenReturn(new Point(20, 10));
            when(map.getCharacters()).thenReturn(List.of(player, member));
            when(party.getMembers()).thenReturn(List.of(teammate));
            when(teammate.getPlayer()).thenReturn(member);
            when(bot.getRunning()).thenReturn(true);
            when(bot.getInteractors()).thenReturn(interactors);
            when(bot.offerKeyword(player, "跟我来")).thenReturn(true);
            storage.when(() -> CharacterStorage.getBotById(botId)).thenReturn(bot);

            ChatMessage buffRequest = new ChatMessage(player, "+++");
            ChatMessage chatter = new ChatMessage(player, "今天人好多");
            ChatMessage keyword = new ChatMessage(player, "跟我来");
            when(queue.getMessageNonBlocking("primary")).thenReturn(buffRequest, chatter, keyword, null);

            new Dispatcher(queue).run();

            verify(bot).offerKeyword(player, "+++");
            verify(bot).offerKeyword(player, "今天人好多");
            verify(interactors).setInquirer(player);
            verify(bot).nudgeSoon(0L);
            verifyNoInteractions(executor);
        }
    }
}
