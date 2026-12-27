package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Job;
import org.gms.client.inventory.WeaponType;
import org.gms.constants.skills.Archer;
import org.gms.constants.skills.Bandit;
import org.gms.constants.skills.Bishop;
import org.gms.constants.skills.Brawler;
import org.gms.constants.skills.Buccaneer;
import org.gms.constants.skills.ChiefBandit;
import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.Corsair;
import org.gms.constants.skills.Crossbowman;
import org.gms.constants.skills.Crusader;
import org.gms.constants.skills.DragonKnight;
import org.gms.constants.skills.FPArchMage;
import org.gms.constants.skills.FPMage;
import org.gms.constants.skills.FPWizard;
import org.gms.constants.skills.Gunslinger;
import org.gms.constants.skills.Hermit;
import org.gms.constants.skills.Hero;
import org.gms.constants.skills.Hunter;
import org.gms.constants.skills.ILArchMage;
import org.gms.constants.skills.ILMage;
import org.gms.constants.skills.ILWizard;
import org.gms.constants.skills.Magician;
import org.gms.constants.skills.Marauder;
import org.gms.constants.skills.Marksman;
import org.gms.constants.skills.NightLord;
import org.gms.constants.skills.Outlaw;
import org.gms.constants.skills.Paladin;
import org.gms.constants.skills.Pirate;
import org.gms.constants.skills.Priest;
import org.gms.constants.skills.Ranger;
import org.gms.constants.skills.Rogue;
import org.gms.constants.skills.Shadower;
import org.gms.constants.skills.Sniper;
import org.gms.constants.skills.Warrior;
import org.gms.constants.skills.WhiteKnight;
import org.gms.server.StatEffect;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Predicate;

import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.magic;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.magicAoe;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.melee;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.meleeAoe;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.meleeAoeVar;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.meleeMultiVar;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.meleeVar;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.ranged;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.rangedAoe;

/*
 * Per-job attack registry is original; the bot-combat concept is inspired by GreenCatMS. Credit: NutNNut for the idea.
 * Per-job bot attack registry. Each job lists up to three attacks it introduces - a single-target
 * one, a sustained AoE it mobs with, and (for a few 3rd/4th-job classes) a throttled full-map
 * ultimate; a bot inherits the most advanced of each across its job lineage. The split matters at
 * runtime: while the ultimate (Dragon Roar / Genesis / Blizzard / Meteor Shower) is on its long
 * cooldown, the bot keeps mobbing with the sustained AoE instead of dropping to single-target
 * (BotAttackDriver's AUTO). Weapon only refines the result (projectile, warrior sword/axe &
 * spear/pole-arm forms); the weapon-driven choices are the 1st-job rogue (claw vs dagger) and
 * the 1st-job pirate (knuckle vs gun).
 * Beginners (job 0) have no entry and fall through to a plain skill-0 weapon swing
 * (resolve's final fallback), rendering the weapon's own default.
 */
public final class BotAttackConfig {

    /*
     * A job's introduced attacks; any field may be null (meaning "inherit from the lineage").
     * single = single-target, aoe = sustained mobbing swing, ultimate = throttled full-map nuke.
     */
    public record JobAttacks(BotAttackProfile single, BotAttackProfile aoe, BotAttackProfile ultimate) {}

    private static final Map<Job, JobAttacks> BY_JOB = new EnumMap<>(Job.class);

    private static final JobAttacks BASIC_MELEE = new JobAttacks(BotAttackProfile.basicSwing(), null, null);
    private static final JobAttacks BASIC_RANGED = new JobAttacks(ranged(0, 1), null, null);

    // 1st-job rogue basics - chosen by weapon, since the Thief job alone is ambiguous.
    private static final BotAttackProfile ROGUE_CLAW = ranged(Rogue.LUCKY_SEVEN, 2);
    private static final BotAttackProfile ROGUE_DAGGER = melee(Rogue.DOUBLE_STAB, 2);

    // 1st-job pirate basics - same weapon-driven fork: a knuckle brawls, a gun shoots. The
    // advanced lines (510+/520+) are registered outright and never reach this seed.
    private static final BotAttackProfile PIRATE_KNUCKLE = melee(Pirate.FLASH_FIST, 1);
    private static final BotAttackProfile PIRATE_KNUCKLE_AOE = meleeAoe(Pirate.SOMERSAULT_KICK, 1);
    private static final BotAttackProfile PIRATE_GUN = ranged(Pirate.DOUBLE_SHOT, 2);

    private static final BotAttackProfile MAGIC_BOLT = magic(Magician.ENERGY_BOLT, 1);
    private static final BotAttackProfile CRUSHER = meleeMultiVar(DragonKnight.SPEAR_CRUSHER, DragonKnight.POLE_ARM_CRUSHER, 3, 3);
    static final BotAttackProfile ASSASSINATE = melee(Shadower.ASSASSINATE, 3);
    static final BotAttackProfile DEMOLITION = melee(Buccaneer.DEMOLITION, 8);

    static {
        // ===== Warrior (melee) - 3rd/4th sword|axe and spear|pole-arm forms via *Var =====
        put(Job.WARRIOR,      melee(Warrior.POWER_STRIKE, 1),                              meleeAoe(Warrior.SLASH_BLAST, 1));
        put(Job.CRUSADER,     meleeVar(Crusader.SWORD_PANIC, Crusader.AXE_PANIC, 1),       meleeAoeVar(Crusader.SWORD_COMA, Crusader.AXE_COMA, 1));
        put(Job.WHITEKNIGHT,  null,                                                       meleeAoe(WhiteKnight.CHARGE_BLOW, 1));
        put(Job.DRAGONKNIGHT, CRUSHER, CRUSHER, meleeAoe(DragonKnight.DRAGON_ROAR, 1));
        put(Job.HERO,         melee(Hero.BRANDISH, 2),                                     null); // inherits Coma
        put(Job.PALADIN,      melee(Paladin.BLAST, 1),                                     null, meleeAoe(Paladin.HEAVENS_HAMMER, 1));
        // Dark Knight: no new attack - inherits Crusher (single + mob) + Dragon Roar ultimate from Dragon Knight.

        // ===== Magician (magic) =====
        put(Job.MAGICIAN,     magic(Magician.MAGIC_CLAW, 2),  null);
        put(Job.FP_WIZARD,    magic(FPWizard.FIRE_ARROW, 1),  null);
        put(Job.IL_WIZARD,    magic(ILWizard.COLD_BEAM, 1),   magicAoe(ILWizard.THUNDERBOLT, 1));
        put(Job.CLERIC,       magic(Cleric.HOLY_ARROW, 1),    null);
        put(Job.FP_MAGE,      null,                           magicAoe(FPMage.EXPLOSION, 1)); // inherits Fire Arrow single
        put(Job.IL_MAGE,      magic(ILMage.THUNDER_SPEAR, 1),  magicAoe(ILMage.ICE_STRIKE, 1)); // single = Thunder Spear (lightning), AoE = Ice Strike
        put(Job.PRIEST,       null,                           magicAoe(Priest.SHINING_RAY, 1)); // inherits Holy Arrow single
        // 4th-job mages: the ultimate (Meteor Shower / Blizzard) is a throttled full-map nuke in its own
        // slot, and while it cools the bot keeps mobbing with the Fire/Ice Demon (below). Bishop
        // likewise inherits Priest's Shining Ray to mob with while Genesis is on cooldown.
        put(Job.FP_ARCHMAGE,  magic(FPArchMage.PARALYZE, 1),  magicAoe(FPArchMage.FIRE_DEMON, 1), magicAoe(FPArchMage.METEOR_SHOWER, 1));
        put(Job.IL_ARCHMAGE,  magic(ILArchMage.CHAIN_LIGHTNING, 1), magicAoe(ILArchMage.ICE_DEMON, 1), magicAoe(ILArchMage.BLIZZARD, 1));
        put(Job.BISHOP,       magic(Bishop.ANGEL_RAY, 1),     null, magicAoe(Bishop.GENESIS, 1));           // inherits Shining Ray

        // ===== Bowman (ranged) - weapon picks the projectile (bow->arrow, crossbow->bolt) =====
        put(Job.BOWMAN,       ranged(Archer.DOUBLE_SHOT, 2),  null);
        put(Job.HUNTER,       null,                           rangedAoe(Hunter.ARROW_BOMB, 1));     // inherits Double Shot
        put(Job.CROSSBOWMAN,  null,                           rangedAoe(Crossbowman.IRON_ARROW, 1));
        put(Job.RANGER,       ranged(Ranger.STRAFE, 4),       rangedAoe(Ranger.ARROW_RAIN, 1));
        put(Job.SNIPER,       ranged(Sniper.STRAFE, 4),       rangedAoe(Sniper.ARROW_ERUPTION, 1));
        // Bowmasters keep Strafe until the bot can sustain Hurricane's key-down attack.
        put(Job.MARKSMAN,     ranged(Marksman.SNIPE, 1),      rangedAoe(Marksman.PIERCING_ARROW, 1));

        // ===== Thief - claw (stars/ranged) vs dagger (melee); 1st-job rogue seeded in resolve =====
        put(Job.HERMIT,       null,                           rangedAoe(Hermit.AVENGER, 1));        // claw: inherits Lucky Seven
        put(Job.NIGHTLORD,    ranged(NightLord.TRIPLE_THROW, 3), null);                             // inherits Avenger
        put(Job.BANDIT,       melee(Bandit.SAVAGE_BLOW, 6),   null);
        put(Job.CHIEFBANDIT,  null,                           meleeAoe(ChiefBandit.BAND_OF_THIEVES, 1)); // single inherits Bandit's Savage Blow (Assaulter dropped); BoT attackCount=1 (was wrongly 6)
        put(Job.SHADOWER,     ASSASSINATE, meleeAoe(Shadower.BOOMERANG_STEP, 2));

        // ===== Pirate - brawler (knuckle, melee) vs gunslinger (gun, ranged) =====
        put(Job.BRAWLER,      melee(Brawler.DOUBLE_UPPERCUT, 2), meleeAoe(Brawler.BACK_SPIN_BLOW, 1, 3));
        put(Job.MARAUDER,     melee(Marauder.ENERGY_BLAST, 1),   meleeAoe(Marauder.SHOCKWAVE, 1));
        put(Job.BUCCANEER,    melee(Buccaneer.BARRAGE, 6),       meleeAoe(Buccaneer.DRAGON_STRIKE, 1));
        put(Job.GUNSLINGER,   PIRATE_GUN,                       rangedAoe(Gunslinger.INVISIBLE_SHOT, 1));
        put(Job.OUTLAW,       ranged(Outlaw.BURST_FIRE, 3),     rangedAoe(Outlaw.ICE_SPLITTER, 1));
        put(Job.CORSAIR,      ranged(Corsair.BATTLESHIP_CANNON, 4), rangedAoe(Corsair.BATTLESHIP_TORPEDO, 1));
    }

    private BotAttackConfig() {}

    /* A crit shows ~this multiple of the rolled damage (bigger number -> stronger client knockback). */
    public static final double CRIT_MULTIPLIER = 1.5;

    // ---- per-class critical-hit identity ----
    // Crit comes from the class's own WZ passive - 精准暗器 (Critical Throw, 4100001) / 精准弓
    // (Critical Shot, 3000001) - whose prop grows with the skill's level: Critical Throw is 21% at
    // skill level 1 and 50% at 30, Critical Shot 12% at 1 and 40% at 20. Reading the passive through
    // the bot's derived skill level means a lobby-level thief crits on a partly-leveled skill instead
    // of a maxed one, and warriors/mages/pirates (no crit passive in v83) never crit at all.
    private static final int CRITICAL_THROW = 4100001;
    private static final int CRITICAL_SHOT = 3000001;

    /**
     * Whether one line of this job's swing crits, rolled from the class's WZ crit passive at the
     * level the bot holds it. Jobs without such a passive never crit - v83 gives them no prop.
     */
    public static boolean rollsCrit(Job job, int botLevel) {
        if (job == null) {
            return false;
        }
        int passive = 0;
        if (job.isA(Job.ASSASSIN) || job.isA(Job.HERMIT) || job.isA(Job.NIGHTLORD)) {
            passive = CRITICAL_THROW;
        } else if (job.isA(Job.BOWMAN)) {
            passive = CRITICAL_SHOT;
        }
        return passive != 0 && BotDamageModel.rollsChance(passive, botLevel);
    }

    // A job with no ultimate leaves that slot null; the two-profile overload keeps the many
    // single/aoe entries above unchanged.
    private static void put(Job job, BotAttackProfile single, BotAttackProfile aoe) {
        put(job, single, aoe, null);
    }

    private static void put(Job job, BotAttackProfile single, BotAttackProfile aoe, BotAttackProfile ultimate) {
        BY_JOB.put(job, new JobAttacks(single, aoe, ultimate));
    }

    private static boolean unlocked(BotAttackProfile profile, WeaponType weapon, int level) {
        if (profile == null) return false;
        int skillId = profile.skillFor(weapon);
        int floor = BotSkillLevelGate.minLevelForSkill(skillId);
        // The first point goes into Energy Bolt, which is Magic Claw's prerequisite.
        return level >= (skillId == Magician.MAGIC_CLAW ? floor + 1 : floor);
    }

    static JobAttacks basicAttack(WeaponType weapon) {
        return BotAttackData.projectileFor(weapon) != 0 ? BASIC_RANGED : BASIC_MELEE;
    }

    public static JobAttacks resolve(Job job, WeaponType weapon, int level) {
        return resolve(job, weapon, level, profile -> true, false);
    }

    static JobAttacks resolveAvailable(Job job, WeaponType weapon, int level, Predicate<BotAttackProfile> available) {
        return resolve(job, weapon, level, available, true);
    }

    private static JobAttacks resolve(Job job, WeaponType weapon, int level, Predicate<BotAttackProfile> available,
                                      boolean compareStrength) {
        if (job == null) {
            return new JobAttacks(null, null, null);
        }

        BotAttackProfile single = null, aoe = null, ultimate = null;
        if (level >= BotSkillLevelGate.minLevelForJob(job.getJobNiche() * 100)) {
            if (job.isA(Job.THIEF)) {
                single = weapon == WeaponType.CLAW ? ROGUE_CLAW : ROGUE_DAGGER;
            } else if (job.isA(Job.PIRATE)) {
                single = weapon == WeaponType.GUN ? PIRATE_GUN : PIRATE_KNUCKLE;
                aoe = weapon == WeaponType.KNUCKLE ? PIRATE_KNUCKLE_AOE : null;
            } else if (job.isA(Job.MAGICIAN)) {
                single = MAGIC_BOLT;
            }
        }
        int bestSingleId = -1, bestAoeId = -1, bestUltId = -1;
        for (Map.Entry<Job, JobAttacks> entry : BY_JOB.entrySet()) {
            Job j = entry.getKey();
            if (!job.isA(j)) {
                continue;
            }
            JobAttacks a = entry.getValue();
            if (j.getId() > bestSingleId && unlocked(a.single(), weapon, level) && available.test(a.single())
                    && (!compareStrength || keepsSingleDamage(a.single(), single, weapon, level))) {
                single = a.single();
                bestSingleId = j.getId();
            }
            if (j.getId() > bestAoeId && unlocked(a.aoe(), weapon, level) && available.test(a.aoe())
                    && (!compareStrength || a.aoe().mobsFor(BotDamageModel.effectFor(a.aoe().skillFor(weapon), level)) > 1)) {
                aoe = a.aoe();
                bestAoeId = j.getId();
            }
            if (j.getId() > bestUltId && unlocked(a.ultimate(), weapon, level) && available.test(a.ultimate())) {
                ultimate = a.ultimate();
                bestUltId = j.getId();
            }
        }

        // Beginners (job 0) and any unregistered job fall back to a plain skill-0 weapon swing.
        // This is what lets a sub-level-10 beginner bot fight with the sword the decorator gives
        // it - the basic attack it would make before any job skills.
        if (single == null && aoe == null && ultimate == null) {
            return BASIC_MELEE;
        }
        return new JobAttacks(single, aoe, ultimate);
    }

    private static boolean keepsSingleDamage(BotAttackProfile candidate, BotAttackProfile previous,
                                             WeaponType weapon, int level) {
        if (previous == null || previous == candidate || candidate.route != previous.route) return true;
        int skill = candidate.skillFor(weapon);
        if (skill == Marksman.SNIPE || skill == Shadower.ASSASSINATE || BotComboOrb.isFinisher(skill)
                || BotAuraState.isAttackEnablerSkill(skill)) return true;
        int previousSkill = previous.skillFor(weapon);
        StatEffect effect = BotDamageModel.effectFor(skill, level);
        StatEffect previousEffect = BotDamageModel.effectFor(previousSkill, level);
        if (effect == null || previousEffect == null) return true;

        return candidate.swingPower(skill, effect) * previous.cooldownMs
                >= previous.swingPower(previousSkill, previousEffect) * candidate.cooldownMs;
    }
}
