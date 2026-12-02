package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.FPArchMage;
import org.gms.constants.skills.FPMage;
import org.gms.constants.skills.ILArchMage;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards for signature-skill behavior:
 *
 * <ol>
 *   <li><b>斗气集中 never re-shown by the buff sweep.</b> The host pins the COMBO statup at 1
 *       (StatEffect's COMBO case), while the live ring is BotComboOrb's broadcast. A sweep re-show
 *       would slam an observer's ring back to 1 every recast.</li>
 *   <li><b>圣域 carries its WZ cooltime.</b> The skill's own 20s max-level cooltime must throttle
 *       the aoe slot, not the plain swing cadence.</li>
 *   <li><b>Mist / Web derive their level from character level.</b> Ambient bots never register
 *       skills, so a {@code getSkillLevel} gate would lock the whole job out of its signature
 *       cast (the derivation mirrors BotShadowMeso's SP-budget rule).</li>
 * </ol>
 */
class BotSignatureSkillFixTest {

    private static final Path SRC = Paths.get("src/main/java/soloMapling/ArtificialPlayer/BotAttackSystem");

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    @Test
    void spellsWithDedicatedPosesUseTheirOwnClientActions() {
        assertEquals(41, BotAttackData.actionFor(Cleric.HEAL, null));
        assertEquals(67, BotAttackData.actionFor(FPArchMage.PARALYZE, null));
        assertEquals(75, BotAttackData.actionFor(ILArchMage.CHAIN_LIGHTNING, null));
    }

    @Test
    void theBuffSweepNeverReshowsTheComboRing() throws IOException {
        String src = read(SRC.resolve("BotBuffDriver.java"));
        assertTrue(src.contains("import org.gms.constants.skills.Crusader;"),
                "the sweep must name Crusader.COMBO to skip it");
        assertTrue(src.contains("skillId == Crusader.COMBO"),
                "castDueBuffs must skip the combo aura - its wire value is BotComboOrb's, "
                        + "the sweep would broadcast the WZ statup (1) over the live ring");
    }

    @Test
    void heavensHammerSitsInTheThrottledUltimateSlot() throws IOException {
        String config = read(SRC.resolve("BotAttackConfig.java"));
        // The paladin line must keep 圣域 in its own slot so the sustained AoE remains available
        // during its WZ cooldown.
        Matcher line = Pattern.compile("put\\(Job\\.PALADIN,(.*?)\\);", Pattern.DOTALL).matcher(config);
        assertTrue(line.find(), "the paladin attack line must stay registered");
        String slots = line.group(1);
        long count = java.util.Arrays.stream(slots.split(",\\s*(?=[A-Za-z])"))
                .filter(s -> s.contains("HEAVENS_HAMMER")).count();
        assertEquals(1, count, "圣域 must appear exactly once - in the ultimate slot");
        assertTrue(slots.contains("null"),
                "the paladin inherits a sustained attack separately");

        Path wz = Paths.get("../GMS083/gms-server/wz/Skill.wz");
        if (Files.isDirectory(wz)) {
            String img = read(wz.resolve("122.img.xml"));
            Matcher body = Pattern.compile("<imgdir name=\"1221011\">(?s).*?</imgdir>\\s*</imgdir>")
                    .matcher(img);
            assertTrue(body.find(), "1221011 not found");
            Matcher ct = Pattern.compile("name=\"cooltime\" value=\"(\\d+)\"").matcher(body.group());
            int max = -1;
            while (ct.find()) {
                max = Math.max(max, Integer.parseInt(ct.group(1)));
            }
            assertTrue(max >= 10, "the WZ cooltime grounding this decision disappeared: " + max);
        }
    }

    @Test
    void mistAndWebLevelDerivesFromCharacterLevel() throws IOException {
        for (String file : new String[]{"BotGroundMists.java", "BotShadowWeb.java"}) {
            String src = read(SRC.resolve(file));
            assertFalse(src.contains("bot.getSkillLevel"),
                    file + " must not gate on getSkillLevel - ambient bots never register skills, "
                            + "so the gate locks the whole job out of its signature cast");
        }
        assertEquals(1, BotDamageModel.skillLevelFor(70, FPMage.POISON_MIST));
        assertEquals(4, BotDamageModel.skillLevelFor(71, FPMage.POISON_MIST));
    }
}
