package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.WeaponType;
import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.Hunter;
import org.gms.constants.skills.Marksman;
import org.gms.server.StatEffect;
import soloMapling.companion.CompanionRoster;

import java.util.concurrent.ThreadLocalRandom;

public final class BotDamageModel {

    private BotDamageModel() {}

    // Ambient bots have equipment requirements as stats, rather than a player's AP build.
    // Keep the old physical calibration at its sample levels; interpolate between them so
    // advancing unlocks skills instead of doubling the damage of an unchanged attack.
    private static final int[][] PHYSICAL_BANDS = {
            {  1,   20,   40 },
            {  9,   21,   42 },
            { 20,   82,  188 },
            { 40,  198,  514 },
            { 85,  666, 1703 },
            {140, 1713, 3976 },
            {200, 1976, 4588 }
    };

    private static final int SP_PER_LEVEL = 3;
    public static final int PLAIN_SWING_PERCENT = 100;

    record DamageRange(int min, int max) {
        int roll() {
            return ThreadLocalRandom.current().nextInt(min, max + 1);
        }
    }

    static DamageRange physicalRange(int jobTier, int level, int percent) {
        int effectiveLevel = Math.clamp(level, 1, BotSkillLevelGate.maxLevelForTier(jobTier));
        int upper = 1;
        while (upper < PHYSICAL_BANDS.length - 1 && effectiveLevel > PHYSICAL_BANDS[upper][0]) {
            upper++;
        }
        int[] low = PHYSICAL_BANDS[upper - 1];
        int[] high = PHYSICAL_BANDS[upper];
        double progress = (double) (effectiveLevel - low[0]) / (high[0] - low[0]);
        double multiplier = (percent > 0 ? percent : PLAIN_SWING_PERCENT) / 100.0;
        return supportedRange((low[1] + (high[1] - low[1]) * progress) * multiplier,
                (low[2] + (high[2] - low[2]) * progress) * multiplier);
    }

    public static int rollLine(int jobTier, int level, int skillPercent) {
        return physicalRange(jobTier, level, skillPercent).roll();
    }

    static DamageRange attackRange(Character bot, WeaponType weapon, BotAttackProfile.Route route,
                                   int skillId, StatEffect effect) {
        // Snipe's fixed hit is implemented in the host's attack handler, not the WZ damage field.
        if (skillId == Marksman.SNIPE) {
            return supportedRange(195_000, 199_999);
        }
        boolean magic = route == BotAttackProfile.Route.MAGIC;
        int power = skillPower(skillId, effect, magic);
        boolean companion = CompanionRoster.isCompanion(bot.getId());
        if (magic && effect != null) {
            return magicRange(bot, skillId, power, companion);
        }
        if (companion && weapon != null && bot.getTotalWatk() > 0) {
            double max = bot.calculateMaxBaseDamage(bot.getTotalWatk(), weapon) * (power / 100.0);
            return supportedRange(max * 0.55, max);
        }
        return physicalRange(bot.getJob().getJobTier(), bot.getLevel(), power);
    }

    private static DamageRange magicRange(Character bot, int skillId, int power, boolean companion) {
        int level = bot.getLevel();
        int intelligence = companion ? bot.getTotalInt() : level * 4 + level / 2;
        int equipmentMagic = bot.getTotalMagic() - bot.getTotalInt();
        int magic = companion ? bot.getTotalMagic()
                : intelligence + (equipmentMagic > 0 ? equipmentMagic : 20 + Math.min(level, 120) * 2 / 3);
        if (skillId == Cleric.HEAL) {
            int luck = companion ? bot.getTotalLuk() : level + 3;
            double max = (intelligence * 4.8 + luck * 4.0) * magic / 1_000 * (power / 100.0);
            return supportedRange(max * 0.6, max);
        }
        // v83's magic formula: WZ mad is raw spell power, not % of physical attack.
        double common = (double) magic * magic / 30_000 + intelligence / 200.0;
        double magicTerm = magic / 30.0;
        return supportedRange((common + magicTerm * 0.6) * power, (common + magicTerm) * power);
    }

    private static DamageRange supportedRange(double min, double max) {
        return new DamageRange(scaleDamage((int) Math.round(min)), scaleDamage((int) Math.round(max)));
    }

    static int scaleDamage(int damage) {
        return Math.max(1, damage / 2);
    }

    /** Summons use their own strike and may have no damage field. */
    public static int skillPercent(int skillId, int botLevel) {
        StatEffect effect = effectFor(skillId, botLevel);
        if (effect != null && effect.getDamage() == PLAIN_SWING_PERCENT && effect.getMatk() > 0) {
            return effect.getMatk();
        }
        return skillPower(skillId, effect, false);
    }

    static int skillPower(int skillId, StatEffect effect, boolean magic) {
        if (effect == null) {
            return PLAIN_SWING_PERCENT;
        }
        int power = switch (skillId) {
            case Cleric.HEAL -> effect.getHp();
            case Hunter.ARROW_BOMB -> effect.getX(); // WZ stores the blast's % in x
            default -> magic ? effect.getMatk() : effect.getDamage();
        };
        return power > 0 ? power : PLAIN_SWING_PERCENT;
    }

    /**
     * The level a bot of {@code botLevel} is assumed to hold {@code skillId} at: 1 the day its
     * advancement opens, then {@link #SP_PER_LEVEL} per level, capped at the skill's own max.
     *
     * <p>Ambient bots never register skills server-side, so a {@code Character.getSkillLevel} lookup
     * would answer 0 for every one of them and lock the whole job out of its own kit.
     */
    public static int skillLevelFor(int botLevel, int skillId) {
        int floor = Math.max(1, BotSkillLevelGate.minLevelForSkill(skillId));
        return Math.max(1, 1 + Math.max(0, botLevel - floor) * SP_PER_LEVEL);
    }

    /**
     * Whether a WZ chance passive fires right now, at the level this bot holds it. The host's own
     * {@code StatEffect.makeChanceResult} reads the skill's prop, so nothing is re-derived here.
     */
    public static boolean rollsChance(int skillId, int botLevel) {
        StatEffect effect = effectFor(skillId, botLevel);
        return effect != null && effect.makeChanceResult();
    }

    /** The skill's WZ effect at this bot's derived skill level, or null when unreadable. */
    static StatEffect effectFor(int skillId, int botLevel) {
        return skillId > 0 ? effectFor(SkillFactory.getSkill(skillId), botLevel) : null;
    }

    static StatEffect effectFor(Skill skill, int botLevel) {
        int level = skillLevelFor(skill, botLevel);
        return level > 0 ? skill.getEffect(level) : null;
    }

    static int skillLevelFor(Skill skill, int botLevel) {
        return skill == null ? 0 : Math.min(skill.getMaxLevel(), skillLevelFor(botLevel, skill.getId()));
    }
}
