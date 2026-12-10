package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.Job;
import org.gms.manager.ServerManager;
import org.gms.net.server.PlayerStorage;
import org.gms.net.server.channel.Channel;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.net.server.world.PartyOperation;
import org.gms.net.server.world.World;
import org.gms.property.ServiceProperty;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.companion.CompanionRoster;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotDespawnTest {
    @ParameterizedTest
    @CsvSource({"false, true", "true, true", "true, false"})
    void releasesIndependentMovementAndPartyReferences(boolean companion, boolean hasChannel) throws Exception {
        ApplicationContext context = mock(ApplicationContext.class);
        ServiceProperty properties = new ServiceProperty();
        properties.setLanguage("zh-CN");
        when(context.getBean(ServiceProperty.class)).thenReturn(properties);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        for (String bean : List.of("messageSource", "logSource", "exceptionSource")) {
            when(context.getBean(bean, MessageSource.class)).thenReturn(messages);
        }
        try (var host = mockStatic(ServerManager.class);
             var observer = mockStatic(ObserverTracker.class);
             var driver = mockStatic(GCMovementDriver.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(context);
            Character bot = mock(Character.class);
            AtomicBoolean away = new AtomicBoolean();
            when(bot.isAwayFromWorld()).thenAnswer(ignored -> away.get());
            doAnswer(ignored -> {
                away.set(true);
                if (!hasChannel) throw new NullPointerException("channel was unloaded");
                return null;
            }).when(bot).setDisconnectedFromChannelWorld();
            World world = mock(World.class);
            Client client = mock(Client.class);
            Channel channel = mock(Channel.class);
            MapleMap map = mock(MapleMap.class);
            PlayerStorage players = new PlayerStorage();
            when(world.getPlayerStorage()).thenReturn(players);
            when(world.getChannels()).thenReturn(List.of(channel));
            when(client.getChannel()).thenReturn(1);
            when(client.getChannelServer()).thenReturn(hasChannel ? channel : null);
            int botId = 99002;
            when(bot.getId()).thenReturn(botId);
            when(bot.getName()).thenReturn("retiring");
            when(bot.getClient()).thenReturn(client);
            when(bot.getWorldServer()).thenReturn(world);
            when(bot.getMap()).thenReturn(map);
            when(bot.getJob()).thenReturn(Job.BEGINNER);

            PartyCharacter member = new PartyCharacter(bot);
            Party party = new Party(103, member);
            party.addMember(member);
            party.setEligibleMembers(List.of(member));
            when(world.getParty(party.getId())).thenReturn(party);
            when(bot.getParty()).thenReturn(party);
            when(bot.getMPC()).thenReturn(member);
            players.addPlayer(bot);
            if (companion) CompanionRoster.register(botId);
            try {
                assertTrue(GCMovement.enableOnArrival(bot));
                BotMovementState state = GCMovement.stateOf(bot);
                state.inAir = true;
                state.portalDropAtMs = Long.MAX_VALUE;

                BotGeneration.removeBotFromServer(bot);

                verify(map).removePlayer(bot);
                verify(channel).removePlayer(bot);
                driver.verify(() -> GCMovementDriver.stop(state));
                assertNull(players.getCharacterById(botId));
                assertNull(GCMovement.stateOf(bot));
                assertFalse(GCMovement.enableOnArrival(bot));
                assertFalse(MovementCommands.tryAcquireMovementLock(bot));
                var movementLocks = MovementCommands.class.getDeclaredField("movementLocks");
                movementLocks.setAccessible(true);
                assertFalse(((Map<?, ?>) movementLocks.get(null)).containsKey(bot));
                assertFalse(member.isOnline());
                assertNull(party.getEligibleMembers().iterator().next().getPlayer());
                PartyOperation operation = companion ? PartyOperation.LOG_ONOFF : PartyOperation.DISBAND;
                verify(world).updateParty(party.getId(), operation, member);
            } finally {
                if (companion) CompanionRoster.unregister(botId);
                GCMovement.disable(bot);
                MovementCommands.clearMovementState(bot);
            }
        }
    }
}
