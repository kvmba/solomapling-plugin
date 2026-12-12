package soloMapling;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import soloMapling.ArtificialPlayer.BotDialogueHandler;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Casual broadcasts have their own pool; trade shouts describe the merchant's actual offer. */
class MegaphoneCategoryTest {

    private static final String MEGA_PATH = "MegaphoneDialogue.yaml";
    private static final String MEGA_TYPE = "MegaphoneBroadcast";
    private static final String MERCHANT_PATH = "MerchantBotDialogue.yaml";
    private static final String MERCHANT_TYPE = "MerchantBot";

    @AfterEach
    void resetLanguage() {
        SoloMaplingLanguageConfig.setLanguageTag(SoloMaplingLanguageConfig.DEFAULT);
    }

    @Test
    void bothPacksHaveDistinctSocialBroadcasts() {
        for (String tag : List.of("zh-CN", "en-US")) {
            SoloMaplingLanguageConfig.setLanguageTag(tag);
            var con = BotDialogueHandler.getDialogueCon(MEGA_PATH, MEGA_TYPE, "SocialMessages");
            assertNotNull(con, tag);
            List<String> lines = con.getDialogue();
            assertTrue(lines.size() >= 40, tag);
            assertEquals(lines.size(), Set.copyOf(lines).size(), tag);
            for (String line : lines) {
                assertFalse(line.isBlank() || line.contains("@"), line);
            }
        }
    }

    @Test
    void sellTemplatesKeepPlaceholders() {
        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        assertTemplatesKeepPlaceholders("SellAdvertise");
        assertTemplatesKeepPlaceholders("BuyAdvertise");
    }

    private void assertTemplatesKeepPlaceholders(String node) {
        var con = BotDialogueHandler.getDialogueCon(MERCHANT_PATH, MERCHANT_TYPE, node);
        assertNotNull(con, node + " should exist");
        List<String> lines = con.getDialogue();
        assertFalse(lines.isEmpty(), node + " should have lines");
        long withItem = lines.stream().filter(s -> s.contains("%ITEM%")).count();
        // Some pre-existing lines are bare shouts; the templates we added must carry both tokens.
        assertTrue(withItem > 50, node + " should mostly be templates, got " + withItem);
    }

    // A hardcoded price (or item) would be spoken identically by every merchant regardless of
    // what is in their shop, so advertise lines must stay templates. Bargaining lines such as
    // "卖 %ITEM% 你出价" legitimately carry only %ITEM% - the buyer names the price.
    @Test
    void sellTemplatesDoNotHardcodePrices() {
        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        for (String node : new String[]{"SellAdvertise", "BuyAdvertise"}) {
            var con = BotDialogueHandler.getDialogueCon(MERCHANT_PATH, MERCHANT_TYPE, node);
            assertNotNull(con);
            for (String line : con.getDialogue()) {
                if (line.contains("%ITEM%")) {
                    continue; // template or bargaining line - fine
                }
                assertFalse(line.matches(".*\\d+\\s*[m千k].*"),
                        node + " hardcodes a price instead of using %PRICE%: " + line);
            }
        }
    }
}
