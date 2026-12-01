package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.WeaponType;
import org.gms.client.status.MonsterStatus;
import org.gms.server.StatEffect;

/*
 * Original fixed-damage attack profile; the attack-plan concept is inspired by GreenCatMS. Credit: NutNNut for the idea.
 * One bot attack: its route, the skill that renders, how many mobs/lines it hits, its reach box,
 * and timing. Pure data - build them with the per-route factories (melee/meleeAoe/magic/ranged/...)
 * so reach/cooldown defaults stay in one place. Per-line damage is NOT a property of the profile;
 * it comes from the bot's job tier + level via BotDamageModel (see rollDamage). altSkillId covers
 * warrior skills with a second weapon form (sword vs axe, spear vs pole-arm).
 */
public final class BotAttackProfile {

    public enum Route {
        CLOSE(MonsterStatus.WEAPON_IMMUNITY),
        RANGED(MonsterStatus.WEAPON_IMMUNITY),
        MAGIC(MonsterStatus.MAGIC_IMMUNITY);

        final MonsterStatus immunity;

        Route(MonsterStatus immunity) {
            this.immunity = immunity;
        }
    }

    public final Route route;
    public final int numAttacked;   // fallback target count if the skill has no data
    public final int numDamage;     // fallback number of lines if the skill has no data
    public final int reachX;
    public final int reachY;
    public final int cooldownMs;
    public final short hitDelayMs;
    public final int speed;
    public final int skillId;       // 0 = no-skill basic swing
    public final int altSkillId;    // weapon-alternate skill (axe/pole-arm); 0 = none

    private BotAttackProfile(Route route, int numAttacked, int numDamage, int reachX, int reachY,
                             int cooldownMs, short hitDelayMs, int speed,
                             int skillId, int altSkillId) {
        this.route = route;
        this.numAttacked = numAttacked;
        this.numDamage = numDamage;
        this.reachX = reachX;
        this.reachY = reachY;
        this.cooldownMs = cooldownMs;
        this.hitDelayMs = hitDelayMs;
        this.speed = speed;
        this.skillId = skillId;
        this.altSkillId = altSkillId;
    }

    private static final int AOE_MOBS = 6;
    static final int MAX_PACKET_HITS = 15; // each count occupies four bits
    private static final int MELEE_SPEED = 4;

    // ----- per-route factories (route defaults live here, not in the registry) -----
    public static BotAttackProfile melee(int skill, int lines) {
        return new BotAttackProfile(Route.CLOSE, 1, lines, 90, 60, 720, (short) 300, MELEE_SPEED, skill, 0);
    }

    public static BotAttackProfile meleeVar(int skill, int altSkill, int lines) {
        return new BotAttackProfile(Route.CLOSE, 1, lines, 90, 60, 720, (short) 300, MELEE_SPEED, skill, altSkill);
    }

    public static BotAttackProfile meleeAoe(int skill, int lines) {
        return meleeAoe(skill, lines, AOE_MOBS);
    }

    static BotAttackProfile meleeAoe(int skill, int lines, int mobs) {
        return new BotAttackProfile(Route.CLOSE, mobs, lines, 130, 80, 780, (short) 320, MELEE_SPEED, skill, 0);
    }

    public static BotAttackProfile meleeAoeVar(int skill, int altSkill, int lines) {
        return new BotAttackProfile(Route.CLOSE, AOE_MOBS, lines, 130, 80, 780, (short) 320, MELEE_SPEED, skill, altSkill);
    }

    // Spear/Pole-Arm Crusher is the main attack, with the ordinary melee cadence.
    public static BotAttackProfile meleeMultiVar(int skill, int altSkill, int mobs, int lines) {
        return new BotAttackProfile(Route.CLOSE, mobs, lines, 130, 80, 720, (short) 300, MELEE_SPEED, skill, altSkill);
    }

    // A no-skill basic swing (skillId 0) - the plain melee attack a Beginner makes with a sword
    // before any job skills exist. Single target, one line, melee reach. The render path uses the
    // weapon's own swing keyframe (BotAttackData.actionFor) and the profile's reach box, since there
    // is no skill animation or WZ range to read.
    public static BotAttackProfile basicSwing() {
        return new BotAttackProfile(Route.CLOSE, 1, 1, 90, 60, 720, (short) 300, MELEE_SPEED, 0, 0);
    }

    public static BotAttackProfile ranged(int skill, int lines) {
        return new BotAttackProfile(Route.RANGED, 1, lines, 450, 150, 780, (short) 340, MELEE_SPEED, skill, 0);
    }

    public static BotAttackProfile rangedAoe(int skill, int lines) {
        return new BotAttackProfile(Route.RANGED, AOE_MOBS, lines, 450, 200, 820, (short) 360, MELEE_SPEED, skill, 0);
    }

    public static BotAttackProfile magic(int skill, int lines) {
        return new BotAttackProfile(Route.MAGIC, 1, lines, 450, 150, 840, (short) 360, MELEE_SPEED, skill, 0);
    }

    public static BotAttackProfile magicAoe(int skill, int lines) {
        return new BotAttackProfile(Route.MAGIC, AOE_MOBS, lines, 450, 210, 900, (short) 380, MELEE_SPEED, skill, 0);
    }

    /* This profile's skill for the given weapon - the alternate form when one is set and the weapon calls for it. */
    public int skillFor(WeaponType weapon) {
        return (altSkillId != 0 && BotAttackData.usesAltWarriorVariant(weapon)) ? altSkillId : skillId;
    }

    public int rollDamage(Character bot, WeaponType weapon) {
        int id = skillFor(weapon);
        return BotDamageModel.attackRange(bot, weapon, route, id, BotDamageModel.effectFor(id, bot.getLevel())).roll();
    }

    public int linesFor(int level, WeaponType weapon) {
        return linesFor(BotDamageModel.effectFor(skillFor(weapon), level));
    }

    public int skillLevelFor(int level, WeaponType weapon) {
        int id = skillFor(weapon);
        return id == 0 ? 0 : Math.max(1, BotDamageModel.skillLevelFor(SkillFactory.getSkill(id), level));
    }

    int linesFor(StatEffect effect) {
        if (effect == null) return numDamage;
        int lines = Math.max(effect.getAttackCount(), effect.getBulletCount());
        return lines > 0 ? Math.min(lines, MAX_PACKET_HITS) : numDamage;
    }

    int mobsFor(StatEffect effect) {
        return effect != null && effect.getMobCount() > 0
                ? Math.min(effect.getMobCount(), MAX_PACKET_HITS) : numAttacked;
    }

    int swingPower(int skillId, StatEffect effect) {
        return BotDamageModel.skillPower(skillId, effect, route == Route.MAGIC) * linesFor(effect);
    }
}
