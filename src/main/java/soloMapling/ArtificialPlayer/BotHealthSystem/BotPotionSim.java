package soloMapling.ArtificialPlayer.BotHealthSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.util.PacketCreator;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotDefense;
import soloMapling.ArtificialPlayer.BotClientBinding;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.companion.CompanionRoster;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Simulates a template-cloned bot drinking a potion: while its HP is below full, it
 * recovers a chunk of its max HP at a random interval.
 *
 * <p>Why it exists: {@code BotContactDamage} drains real HP from every artificial
 * player, but only persistent companions have a survival loop
 * ({@code CompanionSurvivalController} - potions, shop runs). Template-cloned bots
 * (TrainingBot, FollowerBot, …) are ephemeral decoration with no inventory and no
 * restocking, so they need a simulated recovery between hits.
 *
 * <p>Deliberately not a real potion: these bots carry no USE items, are wiped on
 * restart, and must not touch the economy. This reproduces the player-visible
 * effect (HP ticks back up in steps, on the item-effect packet) without any item.
 *
 * <p>Companions are excluded - they already run the real survival controller, and
 * healing them twice would fight over the same HP.
 */
public final class BotPotionSim {

    /** Fraction of max HP restored per sip (tops back up to full over a few sips). */
    private static final double HEAL_RATIO = 0.30;
    // Sip cadence scales with how hurt the bot is. A badly hurt bot drinks at the
    // urgent pace; a bot that has only lost a sliver slows right down, so the recovery
    // reads as "drinks when it needs to" rather than a metronome ticking to full HP.
    /** At or below this HP fraction the bot drinks at the urgent pace. */
    private static final double URGENT_HP_RATIO = 0.30;
    private static final long URGENT_MIN_GAP_MS = 3_000L;
    private static final long URGENT_MAX_GAP_MS = 8_000L;
    /** Approaching full HP the bot slows to this pace. */
    private static final long CALM_MIN_GAP_MS = 12_000L;
    private static final long CALM_MAX_GAP_MS = 25_000L;
    /** Item-effect packet payload for the "drank a potion" animation. Must be an HP
     *  potion so the effect matches the rising HP bar: 2000000 is the Red Potion
     *  (Item.wz spec: hp +50). The MP potions (2000003 Blue Potion / 2000006 Mana
     *  Elixir) restore MP and would look wrong over a healing HP bar. */
    private static final int POTION_EFFECT_ITEM = 2000000; // Red Potion

    private long lastSipAtMs;
    private long nextSipAtMs = 0L;
    private int lastLevel = -1;
    private Job lastJob;

    /** Only a newly equipped clone spawns at full HP. A role change creates a new potion timer. */
    public static void initializeTemplate(Character bot) {
        int target = baseMaxHp(bot.getJob(), bot.getLevel());
        BotClientBinding.runWithBoundPlayer(bot, () -> setMaxHp(bot, target, true));
    }

    /** A spawn override can precede the first potion tick, or select a role that never drinks. */
    public static void reassignCareer(Character bot, Runnable change) {
        Job oldJob = bot.getJob();
        int oldLevel = bot.getLevel();
        int hp = bot.getHp();
        int fullHp = hp == bot.getCurrentMaxHp() ? hp : 0;
        change.run();
        if (BotHelpers.isBot(bot) && !CompanionRoster.isCompanion(bot.getId())) {
            Job job = bot.getJob();
            int level = bot.getLevel();
            // A lower tier can share the skill id but no longer qualify for the old guard's strength.
            if (job != oldJob || level != oldLevel) BotDefense.clearBot(bot.getId());
            alignMaxHp(bot, baseMaxHp(job, level), oldJob, oldLevel, fullHp);
        }
    }

    private static void setMaxHp(Character bot, int target, boolean fill) {
        bot.updateMaxHp(target);
        if (fill) bot.updateHp(bot.getCurrentMaxHp());
    }

    /** Call once per macro tick. Throttled internally; cheap when healthy. */
    public void tick(Character bot) {
        if (!appliesTo(bot)) {
            return;
        }
        ensureMaxHp(bot);
        int maxHp = bot.getCurrentMaxHp();
        if (maxHp <= 0 || BotAttackDriver.tryPriorityHeal(bot) || bot.getHp() >= maxHp) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!claimSip(bot.getHp(), maxHp, now)) {
            if (isUrgent(bot.getHp(), maxHp)) {
                var owner = CharacterStorage.getBotById(bot.getId());
                if (owner != null) owner.requestTickWithin(lastSipAtMs + URGENT_MIN_GAP_MS - now);
            }
            return;
        }
        boolean drank = BotClientBinding.withBoundPlayer(bot, () -> {
            int hp = bot.getHp();
            if (hp <= 0 || hp >= maxHp) return false;
            bot.updateHp(Math.min(maxHp, hp + (int) (maxHp * HEAL_RATIO)));
            return true;
        });
        // No updatePartyMemberHP() here: updateHp goes through setHp -> dispatchHpChanged ->
        // hpChangeAction, which already registers updatePartyMemberHP() on the map's
        // stat-update queue. Calling it again sends a second, out-of-order party HP packet.
        //
        // The host only renders the item effect on a real item use, so send it here to make
        // the recovery read as a potion rather than an invisible HP tick. Gated on the map
        // being observed: MapleMap.broadcastMessage skips artificial characters itself, but
        // early-returning avoids building the packet at all when nobody can see it.
        if (drank && GCMovement.isMapObserved(bot.getMap())) {
            bot.getMap().broadcastMessage(bot,
                    PacketCreator.itemEffect(bot.getId(), POTION_EFFECT_ITEM), false);
        }
    }

    public static boolean isUrgent(int hp, int maxHp) {
        return hp <= maxHp * URGENT_HP_RATIO;
    }

    boolean claimSip(int hp, int maxHp, long now) {
        // A heavy hit can interrupt a 12-25s top-off delay, but never the minimum sip interval.
        if (now < nextSipAtMs && (!isUrgent(hp, maxHp) || now - lastSipAtMs < URGENT_MIN_GAP_MS)) {
            return false;
        }
        lastSipAtMs = now;
        nextSipAtMs = now + sipGapMs(hp, maxHp);
        return true;
    }

    /**
     * The random gap before the next sip, interpolated between the urgent and calm
     * paces by how hurt the bot is: at or below {@link #URGENT_HP_RATIO} it drinks at
     * the urgent pace, and the closer it gets to full the slower it goes. Keeps the
     * cadence honest at the bottom end (a near-dead bot should not slow down) and
     * unhurried at the top (topping off the last sliver shouldn't look mechanical).
     */
    private static long sipGapMs(int hp, int maxHp) {
        double filled = maxHp > 0 ? (double) Math.max(0, hp) / maxHp : 1.0;
        double span = 1.0 - URGENT_HP_RATIO;
        // 0 at/below the urgent threshold, 1 at full HP.
        double t = span > 0 ? Math.max(0.0, Math.min(1.0, (filled - URGENT_HP_RATIO) / span)) : 1.0;
        long minGap = Math.round(URGENT_MIN_GAP_MS + (CALM_MIN_GAP_MS - URGENT_MIN_GAP_MS) * t);
        long maxGap = Math.round(URGENT_MAX_GAP_MS + (CALM_MAX_GAP_MS - URGENT_MAX_GAP_MS) * t);
        if (maxGap <= minGap) {
            return minGap;
        }
        return minGap + ThreadLocalRandom.current().nextLong(maxGap - minGap);
    }

    // Template clones skip Character.levelUp/changeJob. Compare base HP before gear and Hyper Body.
    private void ensureMaxHp(Character bot) {
        int level = bot.getLevel();
        Job job = bot.getJob();
        if (level == lastLevel && job == lastJob) return;
        alignMaxHp(bot, baseMaxHp(job, level), lastJob, lastLevel, 0);
        lastLevel = level;
        lastJob = job;
    }

    private static void alignMaxHp(Character bot, int target, Job oldJob, int oldLevel, int fullHp) {
        int base = bot.getMaxHp();
        if (base == target && fullHp == 0) return;
        // Only lower a pool that we derived from the previous career. Keep independent gains.
        if (target < base && (oldJob == null || base != baseMaxHp(oldJob, oldLevel))) return;
        // Gear removal can clamp a full bar. Damage or death during the change must stick.
        BotClientBinding.runWithBoundPlayer(bot, () -> {
            int hp = bot.getHp();
            boolean stillFull = fullHp > 0 && hp > 0 && (hp == fullHp || hp == bot.getCurrentMaxHp());
            setMaxHp(bot, target, stillFull);
        });
    }

    /** Mean host rolls, including the first advancement and 325 HP per subsequent non-mage job. */
    static int baseMaxHp(Job job, int level) {
        int family = job.getJobNiche();
        if (family == 2) {
            int firstJob = job.isA(Job.BLAZEWIZARD1) ? 10 : 8;
            if (level >= firstJob) return 50 + 14 * (firstJob - 1) + 12 * (level - firstJob);
        }
        if (level < 10 || family == 0) return 50 + 14 * (level - 1);
        int levels = level - 10;
        int tier = job.getJobTier();
        int gain = switch (family) {
            case 1 -> {
                if (job.isA(Job.ARAN1)) yield 225 + 46 * levels;
                int passive = job.isA(Job.DAWNWARRIOR1) ? passiveHp(levels, 1, 4) : passiveHp(level - 12, 2, 4);
                yield 225 + 26 * levels + passive;
            }
            case 3, 4 -> 125 + 22 * levels;
            case 5 -> 125 + 25 * levels + (job.isA(Job.BRAWLER) || job.isA(Job.THUNDERBREAKER2)
                    ? passiveHp(level - 30, 1, 3) : 0);
            default -> 22 * levels;
        };
        return Math.min(30_000, 176 + gain + 325 * (tier - 1));
    }

    // Spend 1 SP at advancement and 3 per level. Warrior needs 5 prerequisite SP (2 left at 12);
    // Brawler starts at 30. Only future level-ups receive the WZ bonus, capped at skill level 10.
    private static int passiveHp(int levels, int points, int hpPerPoint) {
        int total = 0;
        for (; levels > 0 && points < 10; levels--, points += 3) total += points;
        return (total + Math.max(0, levels) * 10) * hpPerPoint;
    }

    /** True for artificial players that have no survival loop of their own. */
    private static boolean appliesTo(Character bot) {
        return bot != null && bot.getMap() != null && bot.isAlive()
                && BotHelpers.isBot(bot)
                && !CompanionRoster.isCompanion(bot.getId());
    }
}
