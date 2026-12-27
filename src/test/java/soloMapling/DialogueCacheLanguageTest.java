package soloMapling;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import soloMapling.ArtificialPlayer.BotDialogueHandler;
import soloMapling.ArtificialPlayer.DialoguePackPaths;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mockStatic;

/**
 * Dialogue caches must be namespaced by language.
 *
 * <p>The same file name resolves to a different file per language (BotDialoguePack/ vs
 * BotDialoguePack-zh-CN/), and a node present in one pack may be absent from another. Keying the
 * cache without the language tag meant the first lookup won forever: a node first read as Chinese
 * kept serving Chinese on an English client, and a node first looked up under the wrong language
 * cached its "missing" sentinel and stayed missing after the switch.
 */
class DialogueCacheLanguageTest {

    private static final String PATH = "SocialBotDialogue.yaml";
    private static final String TYPE = "SocialBot";

    @AfterEach
    void reset() {
        SoloMaplingLanguageConfig.setLanguageTag(SoloMaplingLanguageConfig.DEFAULT);
        BotDialogueHandler.invalidateDialogueCache();
    }

    // Both shipped packs now have SmackTalk. Simulate a pack missing that node for the cache tests.
    private static void assertMissingInEnglish() {
        SoloMaplingLanguageConfig.setLanguageTag("en-US");
        try (var paths = mockStatic(DialoguePackPaths.class)) {
            paths.when(() -> DialoguePackPaths.openDialogueReader(PATH))
                    .thenReturn(new StringReader("SocialBot: {}"));
            assertNull(BotDialogueHandler.getDialogueCon(PATH, TYPE, "SmackTalk"));
        }
    }

    @Test
    void nodeAbsentInEnglishIsFoundAfterSwitchingToChinese() {
        BotDialogueHandler.invalidateDialogueCache();
        assertMissingInEnglish();

        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        var con = BotDialogueHandler.getDialogueCon(PATH, TYPE, "SmackTalk");
        assertNotNull(con);
        assertFalse(con.getDialogue().isEmpty());
    }

    @Test
    void nodePresentInChineseIsAbsentAfterSwitchingToEnglish() {
        BotDialogueHandler.invalidateDialogueCache();
        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        var zh = BotDialogueHandler.getDialogueCon(PATH, TYPE, "SmackTalk");
        assertNotNull(zh);

        assertMissingInEnglish();
    }

    @Test
    void sharedNodeTextDiffersByLanguage() {
        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        var zh = BotDialogueHandler.getDialogueCon(PATH, TYPE, "Greeting");
        SoloMaplingLanguageConfig.setLanguageTag("en-US");
        var en = BotDialogueHandler.getDialogueCon(PATH, TYPE, "Greeting");

        assertNotNull(zh);
        assertNotNull(en);
        assertNotEquals(zh.getDialogue(), en.getDialogue(),
                "the same node must resolve to each language's own text");
    }
}
