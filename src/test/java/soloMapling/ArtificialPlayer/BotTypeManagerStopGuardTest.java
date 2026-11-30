package soloMapling.ArtificialPlayer;

import org.gms.client.Character;
import org.gms.manager.ServerManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class BotTypeManagerStopGuardTest {
    private static final int CHARACTER_ID = 880_193;
    private Character character;

    @BeforeEach
    void mockCharacter() {
        ApplicationContext context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        try (var host = mockStatic(ServerManager.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(context);
            character = mock(Character.class);
        }
        when(character.getId()).thenReturn(CHARACTER_ID);
    }

    @Test
    void startAndStopIgnoreCharactersWithoutABot() {
        assertAll(
                () -> BotTypeManager.manuallyStartBot(character, 100L),
                () -> BotTypeManager.startAttackTestBot(character),
                () -> BotTypeManager.manuallyStopBot(character));
    }

    @Test
    void startingAndStoppingARegisteredBotUpdatesItsSchedule() {
        BotSM bot = mock(BotSM.class);
        CharacterStorage.addActiveBot(CHARACTER_ID, bot);
        try {
            BotTypeManager.manuallyStartBot(character, 100L);
            BotTypeManager.manuallyStopBot(character);
        } finally {
            CharacterStorage.removeActiveBot(CHARACTER_ID);
        }

        var calls = inOrder(bot);
        calls.verify(bot).setRunning(true);
        calls.verify(bot).startScheduledTask(100L);
        calls.verify(bot).setRunning(false);
        calls.verify(bot).stopScheduledTask();
    }
}
