package soloMapling.ArtificialPlayer.PartyQuest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import soloMapling.Environment.BotMessages;
import soloMapling.Environment.SoloMaplingLanguageConfig;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the size and shape of the in-quest chatter pools: how much a run's beats can draw
 * from, in both languages, and that a drawn line is never a raw key.
 *
 * <p>The failure this guards is the quiet kind - a pool that shrinks in one language only,
 * or a beat whose key was renamed, both surface as a bot that simply says less, and nobody
 * files a bug for a bot that stopped being fun. Counting here makes the regression loud.
 */
class PqStageChatTest {

    /** Every quest name the spawn table can put in a lobby, keyed as the message pack names them. */
    private static List<String> spawnedQuestNames() {
        List<String> names = new ArrayList<>();
        for (PqRecruitPoints.Point point : PqRecruitPoints.ALL) {
            // MagatiaPQ_Z spawns the same bot as MagatiaPQ (one type, two towns); the pack
            // names the quest, not the spawn row.
            names.add(point.name().equals("MagatiaPQ_Z") ? "MagatiaPQ" : point.name());
        }
        names.add(PqRecruitPoints.ORBIS.name());
        return names;
    }

    /** Keys the pack actually defines under {@code pq.chat.<scope>.<beat>[...]}: key -> count. */
    private static Map<String, Integer> poolSizes() {
        java.util.Map<String, Integer> sizes = new java.util.HashMap<>();
        List<String> scopes = spawnedQuestNames();
        scopes.addAll(List.of("HenesysPQ.guard", "AmoriaPQ.ropes", "AmoriaPQ.pieces", "EllinPQ.maze", "EllinPQ.forest",
                "KerningPQ.puzzle", "KerningPQ.boss", "MagatiaPQ.beakers", "MagatiaPQ.lanes",
                "PiratePQ.keys", "PiratePQ.boss"));
        for (String quest : scopes) {
            for (PartyQuestBot.Beat beat : PartyQuestBot.Beat.values()) {
                int n = poolSize("pq.chat." + quest + "." + beat.name().toLowerCase());
                if (n > 0) {
                    sizes.put("pq.chat." + quest + "." + beat.name().toLowerCase(), n);
                }
            }
        }
        for (PartyQuestBot.Beat beat : PartyQuestBot.Beat.values()) {
            String base = "pq.chat.generic." + beat.name().toLowerCase();
            int n = poolSize(base);
            sizes.put(base, n);
        }
        for (PqWait.Reason reason : PqWait.Reason.values()) {
            if (reason.pool == null) continue;
            int count = poolSize(reason.pool);
            assertTrue(count > 0, reason.pool);
            sizes.put(reason.pool, count);
        }
        return sizes;
    }

    /** Lines in one numbered pool (pools run from {@code <base>.1}); 0 when absent. */
    private static int poolSize(String base) {
        int n = 0;
        while (!BotMessages.get(base + "." + (n + 1)).equals(base + "." + (n + 1))) {
            n++;
        }
        return n;
    }

    private static int sumFor(java.util.Map<String, Integer> sizes, String scope) {
        return sizes.entrySet().stream()
                .filter(e -> e.getKey().startsWith("pq.chat." + scope + "."))
                .mapToInt(Map.Entry::getValue)
                .sum();
    }

    @AfterEach
    void reset() {
        SoloMaplingLanguageConfig.setLanguageTag(SoloMaplingLanguageConfig.DEFAULT);
        BotMessages.invalidate();
    }

    @Test
    void genericPoolShipsAtLeastFourHundredLines() {
        Map<String, Integer> sizes = poolSizes();
        int total = sumFor(sizes, "generic");
        assertTrue(total >= 400, "generic pools must ship at least 400 lines, found " + total);
        // Every beat must be drawable: a run with a silent beat is a run with a dead beat.
        for (PartyQuestBot.Beat beat : PartyQuestBot.Beat.values()) {
            Integer count = sizes.get("pq.chat.generic." + beat.name().toLowerCase());
            assertNotNull(count, "generic pool missing for beat " + beat);
            assertTrue(count >= 10, "generic pool for " + beat + " is thin: " + count);
        }
    }

    @Test
    void everySpawnedQuestShipsAnExclusivePoolOfOneHundred() {
        Map<String, Integer> sizes = poolSizes();
        for (String quest : spawnedQuestNames()) {
            // Orbis is played by the OPQ orchestrator with its own phase chatter, not this
            // pool; its lobby shout is covered by PqRecruitMessagesTest.
            if (quest.equals("OrbisPQ")) {
                continue;
            }
            int total = sumFor(sizes, quest);
            assertEquals(100, total, quest + " exclusive pool must ship 100 lines");
        }
    }

    @Test
    void poolsAreLocalized() {
        Map<String, Integer> english = poolSizes();

        SoloMaplingLanguageConfig.setLanguageTag("zh-CN");
        BotMessages.invalidate();
        Map<String, Integer> chinese = poolSizes();

        assertEquals(english.keySet(), chinese.keySet(),
                "the two packs must define the same pq.chat pools");
        for (String key : english.keySet()) {
            assertEquals(english.get(key), chinese.get(key),
                    key + " has different pool sizes per language");
            if (key.startsWith("pq.wait.") || key.split("\\.").length > 4) {
                for (int i = 1; i <= english.get(key); i++) {
                    String line = BotMessages.get(key + "." + i);
                    assertTrue(line.matches(".*\\p{IsHan}.*"), key + " is missing Chinese text: " + line);
                }
            }
        }
        assertNotEquals(0, english.size());
    }

    @Test
    void collectionPoolsHaveDistinctLocalizedLinesForEveryVariant() {
        var pools = Map.of("start", 40, "remaining", 40, "done", 40,
                "pirate.remaining", 40, "pirate.close", 20, "pirate.done", 20);
        for (String language : List.of("en", "zh-CN")) {
            SoloMaplingLanguageConfig.setLanguageTag(language);
            BotMessages.invalidate();
            for (var pool : pools.entrySet()) {
                String base = "pq.collection." + pool.getKey();
                assertTrue(poolSize(base) >= pool.getValue(), base);
                var seen = new HashSet<String>();
                for (int i = 1; i <= pool.getValue(); i++) {
                    String line = BotMessages.get(base + "." + i, 123, 456);
                    assertEquals(language.equals("zh-CN"), line.matches(".*\\p{IsHan}.*"), line);
                    assertEquals(!base.endsWith(".done"), line.contains("123"), line);
                    if (base.endsWith(".pirate.done")) assertTrue(line.contains("456"), line);
                    assertFalse(line.contains("{"), line);
                    assertTrue(seen.add(line), line);
                }
            }
        }
    }

    @Test
    void moonBunnyGuardPoolsAreLocalizedWithoutPlantingInstructions() {
        for (String language : List.of("en", "zh-CN")) {
            SoloMaplingLanguageConfig.setLanguageTag(language);
            BotMessages.invalidate();
            for (String beat : List.of("start", "working", "clear")) {
                String base = "pq.chat.HenesysPQ.guard." + beat;
                int size = poolSize(base);
                assertTrue(size > 0, base);
                for (int i = 1; i <= size; i++) {
                    String line = BotMessages.get(base + "." + i);
                    assertEquals(language.equals("zh-CN"), line.matches(".*\\p{IsHan}.*"), line);
                    assertFalse(line.matches("(?i).*(seed|plant|种子|种花).*"), line);
                }
            }
        }
    }

    @Test
    void lineNeverLeaksARawKey() {
        for (PartyQuestBot.Beat beat : PartyQuestBot.Beat.values()) {
            String named = PqStageChat.line("HenesysPQ", beat);
            assertNotNull(named, beat + " must draw a line for a pool-bearing quest");
            assertFalse(named.contains("pq.chat."), named);

            String generic = PqStageChat.line(null, beat);
            assertNotNull(generic, beat + " must draw from the generic pool for a nameless bot");
            assertFalse(generic.contains("pq.chat."), generic);
        }
    }

    @Test
    void theGenericPoolNeverAssumesSomethingToFight() {
        // THE contract of the shared pool: PqStageChat merges it into every quest's draw, so a
        // generic line can land in ANY quest's room - including the ones that hold nothing to
        // attack (the Abandoned Tower's box, trap, climb and crate stages; Kerning's placement
        // rooms; Zakum's mine; Ellin's maze and frog room). A line that promises a monster, a
        // spawn point, a boss or a potion going dry narrates a fight that is not happening,
        // which is the reported "the chatter does not match the stage".
        //
        // Quest-specific talk belongs in that quest's own pool, which is only drawn for that
        // quest. This test is what stops the generic pool from drifting back into combat talk.
        List<String> offenders = new ArrayList<>();
        for (PartyQuestBot.Beat beat : PartyQuestBot.Beat.values()) {
            String base = "pq.chat.generic." + beat.name().toLowerCase();
            int n = poolSize(base);
            for (int i = 1; i <= n; i++) {
                String line = BotMessages.get(base + "." + i);
                if (COMBAT_ASSUMPTION.matcher(line).find()) {
                    offenders.add(base + "." + i + " -> " + line);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "generic lines are drawn for every quest, including rooms with nothing to "
                        + "fight, so they must not assume one: " + offenders);
    }

    /**
     * Words that only make sense in a room with something to attack. Deliberately about
     * {@code generic} only - a quest's own pool is welcome to name its own mobs and bosses.
     *
     * <p>HONESTLY A REGRESSION SENTINEL, NOT A PROOF. The list catches the vocabulary the
     * generic pool actually drifted into, so a later edit that reintroduces it fails loudly.
     * It cannot decide the real contract: "still true in a room with nothing to fight" is a
     * judgement about meaning, and no word list makes it - an implicit reference ("watch the
     * big one") slips past a regex while ordinary words ("stay sharp") trip a careless one.
     * The list is a floor to stand on, not a fence around the whole field.
     */
    private static final java.util.regex.Pattern COMBAT_ASSUMPTION =
            java.util.regex.Pattern.compile(
                    "\\b(respawn\\w*|spawns?|spawn point|aggro|focus fire|focus the|casters?|"
                            + "bait|marked one|boss|hit harder|hit fast|hit together|hits? twice|"
                            + "nice hit|lands a hit|mid-fight|big hits|big skills|"
                            + "the big one|stragglers?)\\b",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    @Test
    void anUnknownQuestFallsBackToTheGenericPool() {
        String line = PqStageChat.line("NoSuchQuestPQ", PartyQuestBot.Beat.START);
        assertNotNull(line);
        assertFalse(line.isBlank());
        assertFalse(line.contains("pq.chat."));
    }
}
