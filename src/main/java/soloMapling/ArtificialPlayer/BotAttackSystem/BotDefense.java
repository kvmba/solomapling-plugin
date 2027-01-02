package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.constants.skills.Aran;
import org.gms.constants.skills.BlazeWizard;
import org.gms.constants.skills.ChiefBandit;
import org.gms.constants.skills.DarkKnight;
import org.gms.constants.skills.Fighter;
import org.gms.constants.skills.Hero;
import org.gms.constants.skills.Magician;
import org.gms.constants.skills.Page;
import org.gms.constants.skills.Paladin;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.companion.CompanionRoster;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Bot hits bypass the host's TakeDamageHandler. Each job has at most one self guard. */
public final class BotDefense {
    private record Guard(int skillId, int x, long expiresAt) {}
    private static final Map<Integer, Guard> GUARDS = new ConcurrentHashMap<>();

    private BotDefense() {}

    private static int guardSkill(Job job) {
        return switch (job) {
            case null -> 0;
            case FIGHTER, CRUSADER, HERO -> Fighter.POWER_GUARD;
            case PAGE, WHITEKNIGHT, PALADIN -> Page.POWER_GUARD;
            case CHIEFBANDIT, SHADOWER -> ChiefBandit.MESO_GUARD;
            case BLAZEWIZARD1, BLAZEWIZARD2, BLAZEWIZARD3, BLAZEWIZARD4 -> BlazeWizard.MAGIC_GUARD;
            default -> job.isA(Job.MAGICIAN) ? Magician.MAGIC_GUARD : 0;
        };
    }

    private static StatEffect learnedEffect(Character bot, Skill skill) {
        if (skill == null || bot.getLevel() < BotSkillLevelGate.minLevelForSkill(skill.getId())) return null;
        if (!CompanionRoster.isCompanion(bot.getId())) return BotDamageModel.effectFor(skill, bot.getLevel());
        int level = bot.getSkillLevel(skill);
        return level > 0 ? skill.getEffect(level) : null;
    }

    // Some roles (including companions) have no periodic self-buff driver.
    public static void maintainGuard(Character bot) {
        int skillId = guardSkill(bot.getJob());
        if (skillId == 0 || activeGuard(bot, skillId) != null) return;
        MapleMap map = bot.getMap();
        if (GCMovement.isMapObserved(map) && map.getSpawnedMonstersOnMap() > 0) {
            castGuard(bot, SkillFactory.getSkill(skillId));
        }
    }

    static boolean isGuard(int skillId) {
        return switch (skillId) {
            case Magician.MAGIC_GUARD, BlazeWizard.MAGIC_GUARD, ChiefBandit.MESO_GUARD,
                    Fighter.POWER_GUARD, Page.POWER_GUARD -> true;
            default -> false;
        };
    }

    static StatEffect guardEffect(Character bot, Skill skill) {
        if (skill == null || skill.getId() != guardSkill(bot.getJob()) || !bot.isAlive()) return null;
        BotDebuffState status = BotDebuffState.of(bot);
        if (status != null && status.blocksSkills()) return null;
        StatEffect effect = learnedEffect(bot, skill);
        if (effect != null && CompanionRoster.isCompanion(bot.getId())
                && (bot.getMp() < effect.getMpCon() || (skill.getId() == ChiefBandit.MESO_GUARD && bot.getMeso() == 0))) {
            return null;
        }
        return effect;
    }

    static StatEffect castGuard(Character bot, Skill skill) {
        StatEffect effect = guardEffect(bot, skill);
        if (effect == null) return null;
        if (CompanionRoster.isCompanion(bot.getId())) bot.addMP(-effect.getMpCon());
        GUARDS.put(bot.getId(), new Guard(skill.getId(), effect.getX(), GCMovement.movementNowMs() + effect.getDuration()));
        return effect;
    }

    private static Guard activeGuard(Character bot, int skillId) {
        Guard guard = GUARDS.get(bot.getId());
        return guard != null && guard.skillId == skillId && GCMovement.movementNowMs() < guard.expiresAt ? guard : null;
    }

    public static void clearBot(int id) {
        GUARDS.remove(id);
    }

    public static int mitigate(Character bot, Monster mob, boolean contact, int damage) {
        Job job = bot.getJob();
        if (job == null) return damage;
        int skillId = guardSkill(job);
        Guard guard = skillId == 0 ? null : activeGuard(bot, skillId);
        if (guard != null) {
            switch (skillId) {
                case Magician.MAGIC_GUARD, BlazeWizard.MAGIC_GUARD -> {
                    int absorbed = damage * guard.x / 100;
                    if (CompanionRoster.isCompanion(bot.getId())) {
                        absorbed = Math.min(absorbed, bot.getMp());
                        if (absorbed > 0) bot.addMP(-absorbed);
                    }
                    damage -= absorbed;
                }
                case ChiefBandit.MESO_GUARD -> {
                    int reduced = Math.max(1, damage / 2);
                    if (CompanionRoster.isCompanion(bot.getId())) {
                        int cost = reduced * guard.x / 100;
                        int available = bot.getMeso();
                        if (available <= cost) clearBot(bot.getId());
                        if (available == 0) return damage;
                        if (cost > 0) bot.gainMeso(-Math.min(cost, available), false);
                    }
                    damage = reduced;
                }
                case Fighter.POWER_GUARD, Page.POWER_GUARD -> {
                    if (contact) {
                        int reflected = Math.min(mob.getMaxHp() / 10, damage * guard.x / (mob.isBoss() ? 200 : 100));
                        if (reflected > 0) {
                            damage -= reflected;
                            BotAttackEffects.reflectDamage(bot, mob, reflected);
                        }
                    }
                }
            }
        }
        int passive = switch (job) {
            case HERO -> Hero.ACHILLES;
            case PALADIN -> Paladin.ACHILLES;
            case DARKKNIGHT -> DarkKnight.ACHILLES;
            case ARAN4 -> Aran.HIGH_DEFENSE;
            default -> 0;
        };
        if (passive == 0) return damage;
        StatEffect effect = learnedEffect(bot, SkillFactory.getSkill(passive));
        return effect == null ? damage : Math.max(1, damage * effect.getX() / 1000);
    }
}
