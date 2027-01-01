package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.constants.skills.Buccaneer;
import org.gms.constants.skills.Corsair;
import org.gms.constants.skills.Crusader;
import org.gms.constants.skills.Marauder;
import org.gms.constants.skills.Paladin;
import org.gms.constants.skills.WhiteKnight;
import org.gms.server.StatEffect;
import org.gms.server.maps.MapleMap;
import soloMapling.server.MethodScheduler;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/*
 * Bot buff maintenance. For each of the bot's class buffs whose recast timer has elapsed,
 * broadcasts the buff visual via BotBuffEffects - no stats, MP, or registered effect, just
 * the packets that make the buff look like it happened. Refreshes respect WZ duration and cooldown.
 * Call clearBot when a bot despawns.
 */
// Bot-buff maintenance loop; cosmetic reimplementation inspired by GreenCatMS. Credit: NutNNut for the idea.
public final class BotBuffDriver {

    private static final Map<Integer, Map<Integer, Recast>> nextCastByBot = new ConcurrentHashMap<>();

    private static final class Recast {
        final long nextAt; // pending casts have their own identity until they run

        Recast(long nextAt) {
            this.nextAt = nextAt;
        }
    }

    // Recast cadence for a buff whose WZ duration is missing / non-positive.
    private static final long FALLBACK_RECAST_MS = 60_000L;

    // Gap between consecutive buffs so a multi-buff bot casts them one at a time
    // (in order) rather than all at once.
    private static final long STAGGER_MS = 750L;

    private BotBuffDriver() {}

    /*
     * Maintain the bot's class buffs from its regular behavior tick.
     */
    public static void botBuff(Character bot) {
        botBuff(bot, false);
    }

    /** On arrival, due buffs may be applied without replaying their cast animation. */
    public static void botBuff(Character bot, boolean silent) {
        castDueBuffs(bot, false, silent, System::currentTimeMillis);
    }

    /*
     * Force every configured class buff to show immediately, ignoring timers.
     * Backs the !bot buff <id> GM test command. Returns the number of
     * buffs broadcast (0 means this bot's job has no configured buffs).
     */
    public static int forceBuff(Character bot) {
        return forceBuff(bot, false);
    }

    /*
     * As {@link #forceBuff(Character)} but silent: only the persistent aura is shown, never the
     * cast animation. Used for a bot's on-arrival re-show, so a player walking in sees bots that
     * already look buffed instead of every bot on the map casting at them at once.
     */
    public static int forceBuff(Character bot, boolean silent) {
        return castDueBuffs(bot, true, silent, System::currentTimeMillis);
    }

    /* Release a despawned bot's recast timers so the map doesn't grow unbounded. */
    public static void clearBot(int botId) {
        nextCastByBot.remove(botId);
    }

    /*
     * Show one specific buff skill on the bot now, bypassing the per-job config.
     * Backs !bot castbuff <id> <skillId> - fire e.g. 4101004
     * (Assassin Haste) on any bot to confirm the visual pipe independent of the
     * job lookup. Returns true if the visual was broadcast.
     */
    public static boolean castSkill(Character bot, int skillId) {
        return BotBuffEffects.showBuff(bot, skillId) != 0;
    }

    static int castDueBuffs(Character bot, boolean force, boolean silent, LongSupplier clock) {
        MapleMap map = bot == null ? null : bot.getMap();
        if (map == null) return 0;

        Job job = bot.getJob();
        int level = bot.getLevel();
        List<Integer> buffIds = BotBuffConfig.buffsFor(job, level);
        if (buffIds.isEmpty()) return 0;

        int botId = bot.getId();
        long now = clock.getAsLong();
        Map<Integer, Recast> timers = nextCastByBot.computeIfAbsent(botId, k -> new ConcurrentHashMap<>());
        boolean hasSuperTransform = buffIds.contains(Buccaneer.SUPER_TRANSFORMATION);
        boolean hasHolyCharge = buffIds.contains(Paladin.SWORD_HOLY_CHARGE);

        int cast = 0;
        for (int skillId : buffIds) {
            // The combo frame carries the live orb count; Dash and hides also have their own triggers.
            if (skillId == Crusader.COMBO || BotAuraState.isDash(skillId) || BotAuraState.isHide(skillId)) {
                continue;
            }
            Recast previous = timers.get(skillId);
            if (!force && ((previous != null && now < previous.nextAt)
                    || skillId == WhiteKnight.SWORD_FIRE_CHARGE && hasHolyCharge
                    || skillId == Marauder.TRANSFORMATION && hasSuperTransform && prefersSuperTransform(bot, timers, now))) {
                continue;
            }
            long delay = cast * STAGGER_MS;
            Recast pending = new Recast(Long.MAX_VALUE);
            if (force) {
                timers.put(skillId, pending);
            } else if (previous == null ? timers.putIfAbsent(skillId, pending) != null
                    : !timers.replace(skillId, previous, pending)) {
                continue;
            }
            MethodScheduler.runAfterDelay(() -> {
                if (nextCastByBot.get(botId) != timers || timers.get(skillId) != pending) return;
                try {
                    long castAt = clock.getAsLong();
                    if (bot.getMap() != map || map.getMapObject(botId) != bot || !bot.isAlive() || bot.getJob() != job
                            || bot.getLevel() < BotSkillLevelGate.minLevelForSkill(skillId)
                            || !force && skillId == WhiteKnight.SWORD_FIRE_CHARGE
                                    && bot.getLevel() >= BotSkillLevelGate.minLevelForSkill(Paladin.SWORD_HOLY_CHARGE)
                                    && job.isA(Job.PALADIN)
                            || !force && skillId == Marauder.TRANSFORMATION && hasSuperTransform
                                    && prefersSuperTransform(bot, timers, castAt)) return;
                    // A staggered cast may now be mid-jump. Leave it due for the next grounded tick.
                    int durationMs = BotBuffEffects.castBuff(bot, skillId, silent);
                    if (durationMs == 0) return;
                    timers.replace(skillId, pending, new Recast(castAt + recastDelay(bot, skillId, durationMs)));
                } finally {
                    timers.remove(skillId, pending);
                }
            }, delay);
            cast++;
        }
        return cast;
    }

    private static boolean prefersSuperTransform(Character bot, Map<Integer, Recast> timers, long now) {
        Recast superCast = timers.get(Buccaneer.SUPER_TRANSFORMATION);
        return superCast == null || superCast.nextAt == Long.MAX_VALUE || now >= superCast.nextAt
                || BotAuraState.isMorphedAs(bot, Buccaneer.SUPER_TRANSFORMATION);
    }

    private static long recastDelay(Character bot, int skillId, int durationMs) {
        if (skillId == Corsair.BATTLE_SHIP) durationMs = BotBuffEffects.durationOf(skillId, bot);
        // One-shot animations often have a 1s WZ placeholder, not a buff to keep reapplying.
        long refreshMs = durationMs > 1_000 ? durationMs * 9L / 10 : FALLBACK_RECAST_MS;
        // The host starts the ship cooldown only when its HP is depleted. The bot's timed refresh
        // is not a destruction and uses the same level-scaled duration as its visual and attack gate.
        if (skillId == Corsair.BATTLE_SHIP) return refreshMs;
        StatEffect effect = BotDamageModel.effectFor(skillId, bot.getLevel());
        return effect == null ? refreshMs : Math.max(refreshMs, effect.getCooldown() * 1_000L);
    }
}
