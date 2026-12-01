package soloMapling.ArtificialPlayer.BotPartySystem;

import org.gms.client.Character;
import org.gms.config.GameConfig;
import org.gms.dao.entity.GameConfigDO;
import org.gms.manager.ServerManager;
import org.gms.net.server.coordinator.world.InviteCoordinator;
import org.gms.net.server.coordinator.world.InviteCoordinator.InviteType;
import org.gms.net.server.world.Party;
import org.gms.property.ServiceProperty;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BotPartyQueueTest {

    /**
     * The host's static initializers (Character's, Job's) reach into Spring for config and i18n,
     * so a Character cannot even be mocked until that context exists. Same stub
     * BotMovementCapabilitiesTest uses for the same reason.
     */
    @BeforeAll
    static void stubHostEnvironment() throws Exception {
        ApplicationContext ctx = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        ConfigService configService = mock(ConfigService.class);
        when(configService.loadGameConfigs()).thenReturn(List.<GameConfigDO>of());
        when(ctx.getBean(ConfigService.class)).thenReturn(configService);
        ServiceProperty props = mock(ServiceProperty.class);
        when(props.getLanguage()).thenReturn("zh-CN");
        when(ctx.getBean(ServiceProperty.class)).thenReturn(props);
        MessageSource messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(anyString(), any(Object[].class), any(java.util.Locale.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(ctx.getBean(eq("messageSource"), eq(MessageSource.class))).thenReturn(messageSource);
        when(ctx.getBean(eq("logSource"), eq(MessageSource.class))).thenReturn(messageSource);
        when(ctx.getBean(eq("exceptionSource"), eq(MessageSource.class))).thenReturn(messageSource);
        var setter = ServerManager.class.getDeclaredMethod("setApplicationContext", ApplicationContext.class);
        setter.setAccessible(true);
        setter.invoke(new ServerManager(), ctx);
    }

    @Test
    void lastInviteWins() {
        BotPartyQueue queue = BotPartyQueue.getInstance();
        Character bot = bot("Alpha");
        Character first = bot("First");
        Character second = bot("Second");

        queue.addPartyInvite(bot, first, 100);
        queue.addPartyInvite(bot, second, 200);

        BotPartyQueue.PartyInviteEntry entry = queue.getPartyInvite(bot);
        assertNotNull(entry);
        assertSame(second, entry.getInviter());
        assertEquals(200, entry.getPartyId());
        queue.removePartyInvite(bot);
    }

    @Test
    void aDecisionAboutTheOldInviteDoesNotAnswerTheReplacement() {
        BotPartyQueue queue = BotPartyQueue.getInstance();
        Character bot = bot("Replacement");
        Character inviter = bot("Captain");
        queue.addPartyInvite(bot, inviter, 100);
        var checked = queue.getPartyInvite(bot);
        queue.addPartyInvite(bot, inviter, 200);
        var replacement = queue.getPartyInvite(bot);

        try {
            assertFalse(BotPartyCommands.botAcceptPartyInvite(bot, checked));
            assertFalse(BotPartyCommands.botRejectPartyInvite(bot, checked));
            assertSame(replacement, queue.getPartyInvite(bot));
        } finally {
            queue.removePartyInvite(bot);
        }
    }

    @Test
    void entryOlderThanTheHostsInviteWindowIsDropped() {
        // The host's InviteCoordinator drops an unanswered invite after ~3 minutes. The queue used
        // to keep its entry forever, so a bot answering a stale partyId got NOT_FOUND - the player
        // saw "accepted" and no party - and the entry went on authorising the same dead invite on
        // every later turn.
        BotPartyQueue queue = BotPartyQueue.getInstance();
        Character bot = bot("Stale");
        Character inviter = bot("Inviter");
        queue.addPartyInvite(bot, inviter, 300);
        assertNotNull(queue.getPartyInvite(bot), "a fresh entry answers");

        queue.addPartyInvite(bot, new BotPartyQueue.PartyInviteEntry(
                inviter, 300, System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(3) - 1));

        assertNull(queue.getPartyInvite(bot),
                "an entry older than the host's invite window must not answer");
        assertNull(queue.getPartyInvite(bot),
                "and the expired entry must be removed, not merely hidden");
    }

    @Test
    void entryInsideTheHostsInviteWindowStillAnswers() {
        BotPartyQueue queue = BotPartyQueue.getInstance();
        Character bot = bot("Edge");
        Character inviter = bot("Inviter");
        queue.addPartyInvite(bot, inviter, 500);

        // Aged to well inside the window rather than to its very edge. A one-millisecond margin
        // is not a boundary test - it makes the assertion depend on how long the two calls take,
        // so it failed whenever the scheduler paused between them.
        queue.addPartyInvite(bot, new BotPartyQueue.PartyInviteEntry(
                inviter, 500, System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(3) + 30_000));

        BotPartyQueue.PartyInviteEntry entry = queue.getPartyInvite(bot);
        assertNotNull(entry, "an entry inside the window must still answer");
        assertEquals(500, entry.getPartyId());
        queue.removePartyInvite(bot);
    }

    @Test
    void joiningRunsOutsideQueueAndPreservesReplacementInvite() {
        BotPartyQueue queue = BotPartyQueue.getInstance();
        Character bot = bot("Joining");
        Character inviter = bot("Inviter");
        Character nextInviter = bot("NextInviter");
        int botId = bot.getId();
        int partyId = 600;
        int nextPartyId = 700;

        try (var parties = mockStatic(Party.class)) {
            assertTrue(InviteCoordinator.createInvite(InviteType.PARTY, inviter, partyId, botId));
            queue.addPartyInvite(bot, inviter, partyId);
            parties.when(() -> Party.joinParty(bot, nextPartyId, false)).thenReturn(true);
            parties.when(() -> Party.joinParty(bot, partyId, false)).thenAnswer(call -> {
                assertFalse(Thread.holdsLock(queue), "joining must not hold the shared queue lock");
                assertNull(queue.getPartyInvite(bot), "the invite must be consumed before joining");
                assertTrue(InviteCoordinator.createInvite(InviteType.PARTY, nextInviter, nextPartyId, botId));
                queue.addPartyInvite(bot, nextInviter, nextPartyId);
                assertFalse(BotPartyCommands.botAcceptPartyInvite(bot, nextInviter.getId()),
                        "the same character cannot accept another invite while joining");
                return true;
            });

            assertFalse(BotPartyCommands.botAcceptPartyInvite(bot, nextInviter.getId()),
                    "the inviter check must not consume an unauthorized invite");
            assertTrue(BotPartyCommands.botAcceptPartyInvite(bot, inviter.getId()));
            assertTrue(BotPartyCommands.botAcceptPartyInvite(bot, nextInviter.getId()));
            assertNull(queue.getPartyInvite(bot));
        } finally {
            InviteCoordinator.removeInvite(InviteType.PARTY, botId);
            queue.forgetBot(botId);
        }
    }

    @Test
    void rejectingConsumesUnderQueueLockAndNotifiesOutsideIt() {
        BotPartyQueue queue = BotPartyQueue.getInstance();
        Character bot = bot("Rejecting");
        Character inviter = bot("Inviter");
        Character nextInviter = bot("NextInviter");
        int botId = bot.getId();
        int partyId = 800;
        int nextPartyId = 900;

        when(inviter.isLoggedInWorld()).thenAnswer(call -> {
            assertTrue(Thread.holdsLock(queue), "rejecting must not race with enqueueing a replacement");
            return true;
        });
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(queue), "sending the decline must not hold the queue lock");
            assertNull(queue.getPartyInvite(bot));
            assertTrue(InviteCoordinator.createInvite(InviteType.PARTY, nextInviter, nextPartyId, botId));
            queue.addPartyInvite(bot, nextInviter, nextPartyId);
            return null;
        }).when(inviter).sendPacket(any());

        try {
            assertTrue(InviteCoordinator.createInvite(InviteType.PARTY, inviter, partyId, botId));
            queue.addPartyInvite(bot, inviter, partyId);

            assertTrue(BotPartyCommands.botRejectPartyInvite(bot));
            verify(inviter).sendPacket(any());
            assertSame(nextInviter, queue.getPartyInvite(bot).getInviter());
        } finally {
            InviteCoordinator.removeInvite(InviteType.PARTY, botId);
            queue.forgetBot(botId);
        }
    }

    private static Character bot(String name) {
        Character character = mock(Character.class);
        when(character.getName()).thenReturn(name);
        when(character.getId()).thenReturn(Math.abs(name.hashCode()));
        return character;
    }

    /**
     * The queue is a process-wide singleton and now keys on the character ID. Leave no entry behind:
     * other tests sharing this fork must not inherit one another's invites. Removing by the exact IDs
     * the tests above used (rather than re-mocking the names) keeps this independent of Mockito's
     * per-mock stubbing state.
     */
    @org.junit.jupiter.api.AfterEach
    void clearQueue() {
        BotPartyQueue queue = BotPartyQueue.getInstance();
        queue.forgetBot(idOf("Alpha"));
        queue.forgetBot(idOf("Stale"));
        queue.forgetBot(idOf("Edge"));
    }

    private static int idOf(String name) {
        return Math.abs(name.hashCode());
    }
}
