package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.inventory.WeaponType;
import org.gms.extension.event.MonsterAttackEvent;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapObjectType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotDefense;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotEnergyCharge;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotDeath;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotHealthFloor;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotPotionSim;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffApplier;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.Raid;
import soloMapling.companion.CompanionRoster;
import soloMapling.server.MethodScheduler;
import org.gms.util.PacketCreator;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

// Damage and recoil for headless characters. Adapted from GreenCatMS's BotCombatManager (NutNNut).
final class BotContactDamage {

    private static final Logger log = LoggerFactory.getLogger(BotContactDamage.class);
    private static final long DIAGNOSTIC_INTERVAL_MS = 5_000L;
    private static final Map<Integer, Long> NEXT_DIAGNOSTIC_AT = new ConcurrentHashMap<>();

    // Retaliate-when-hit register: the last mob that actually hurt each bot (oid + epoch-ms it goes
    // stale). Fed by applyMobHits (a landed or lethal hit), read by the grind layer's retaliation
    // beat, cleared on despawn. One map entry per bot, refreshed in place on repeat hits.
    private static final Map<Integer, Attacker> LAST_ATTACKER_BY_BOT = new ConcurrentHashMap<>();

    record Attacker(int mobOid, long expiresAtMs) {
    }

    private BotContactDamage() {
    }

    /* The grind layer's retaliation beat reads this: who last hurt the bot, and until when. */
    static Attacker lastAttacker(int botId) {
        Attacker a = LAST_ATTACKER_BY_BOT.get(botId);
        if (a == null) {
            return null;
        }
        return (MovementClock.nowMs() < a.expiresAtMs) ? a : null;
    }

    /* Release a despawned bot's attacker register (mirrors the other per-bot clearBot hooks). */
    public static void clearBot(int botId) {
        LAST_ATTACKER_BY_BOT.remove(botId);
        // The 5s diagnostic-log throttle is per-bot state too: a stamp past its window can never
        // suppress anything again, and keeping it would leave one entry per companion that ever
        // logged a contact diagnostic for the life of the process.
        NEXT_DIAGNOSTIC_AT.remove(botId);
    }

    /* Register `mobOid` as the bot's last attacker for the retaliation memory window. */
    static void registerRetaliation(int botId, int mobOid) {
        LAST_ATTACKER_BY_BOT.put(botId, new Attacker(mobOid,
                MovementClock.nowMs() + BotMovementManager.delayAfterCurrentTick(RETALIATION_MEMORY_MS)));
    }

    // Knockback / i-frame tunables (OpenStory Player::damage: hspeed +/-1.5, vforce -= 3.5).
    private static final float KNOCKBACK_HSPEED       = 1.5f;
    private static final float KNOCKBACK_VFORCE       = 3.5f;
    static final int MOB_TOUCH_SWEEP_HEIGHT = 50;   // touch box height above the feet
    private static final int FIELD_DAMAGE = -3;
    private static final int   MOB_HIT_COOLDOWN_MS    = 2500;
    // How long the last attacker stays a retaliation candidate after the hit that registered it.
    // A mob drifts ~100-160px/s, so 15s keeps it within about two screens of the touch point - long
    // enough for the grind tick (250ms) to pick it up through a walk-lock / swing cooldown, short
    // enough that the bot doesn't hunt a mob that has clearly moved on.
    private static final int   RETALIATION_MEMORY_MS  = 15_000;
    // getMapObjectsInRect is point-based (mob anchor must be inside the box), so grow the thin
    // foot-box by this much to catch wide mobs whose anchor sits just outside, then precision-check
    // each candidate with the real lower-half hitbox overlap.
    private static final int   MOB_QUERY_MARGIN       = 150;
    // Vertical reach of a "would this body touch me" query, in px above the mob's feet. Taller than
    // any guard body (9300013's is 139px), because the answer arms an immunity aura one tick
    // BEFORE contact - the same query is also what makes a body standing above the mob count.
    private static final int   MOB_QUERY_VERTICAL_MARGIN = 400;

    // Reused read-only type filter for the touch scan (getMapObjectsInRect only reads it), so the
    // per-tick contact check on an observed map does not allocate a fresh List each time.
    private static final List<MapObjectType> MONSTER_TYPES = List.of(MapObjectType.MONSTER);

    private static final double DMG_SPREAD  = 0.20;  // +/- random variance around the scaled value

    // A bot already scraping the floor that gets hit again has had its chance to drink: this is
    // the share of those hits that finish it off. The rest leave it pinned at the floor, so a
    // bot under a mob does not die the instant it touches bottom.
    private static final double FLOOR_HIT_DEATH_CHANCE = 0.50;

    // Dodge and knockback are independent of the job's incoming damage multiplier.
    private static final int    NICHE_WARRIOR     = 1;
    private static final int    NICHE_THIEF       = 4;
    private static final double BASE_MISS_CHANCE  = 0.10; // 0..1 chance a hit is a MISS flash (0 dmg)
    private static final double THIEF_MISS_CHANCE = 0.40;
    private static final double WARRIOR_KB_RESIST = 0.75; // chance a landed hit applies no knockback
    private static final float  WARRIOR_KB_DAMPEN = 0.45f;// recoil impulse scale when a warrior IS knocked

    // Alert/hurt pose (mirrors client set_alerted(5000): absolute reset to now+5s).
    private static final long ALERT_DURATION_MS = 5000L;

    // Fall-damage curve: dmg = SAT*(1-exp(-k*u)) + tail*u, with u = max(0, dist - threshold). Fitted
    // to real-client samples (916->8, 1094->27, 1421->29, 3861->35), all within +/-1 dmg.
    private static final float FALL_DIST_THRESHOLD_PX = 890.0f; // below: 0 dmg, no packet
    private static final float FALL_DMG_SAT           = 28.0f;  // asymptote of the knee component
    private static final float FALL_KNEE_SHARPNESS    = 0.013f; // 1/px - larger = sharper knee
    private static final float FALL_DMG_PER_PX_TAIL   = 0.0024f;// linear tail slope (dmg/px)

    record PendingAttack(MonsterAttackEvent event, long startedAtMs) {}
    record MobHit(Monster mob, int damageFrom, int power, int originX, double distanceSq) {}

    // The same movement tick arbitrates attacks reaching their impact frame and body contact.
    static void tickMobDamage(BotMovementState entry, Character bot) {
        tickMobDamage(entry, bot, ThreadLocalRandom.current());
    }

    static void tickMobDamage(BotMovementState entry, Character bot, RandomGenerator random) {
        if (!GCMovement.isMapObserved(bot.getMap())) {
            entry.mobHitCooldownMs = 0; // reset i-frames so the first hit on re-entry is instant
            // No tile of the walk that happened while nobody watched may survive into the next
            // observed tick: unobserved bots are advanced ANALYTICALLY (tryCoarseAdvance writes the
            // body straight to an interpolated point, and an idle/heartbeat tick can be 1-4s of
            // travel), so the "previous foot pixel" kept here is not a neighbouring pixel at all.
            // Left in place it makes the first sweep after a player walks in one room-wide AABB -
            // measured on LPQ 922010506: bot on the box ledge at (-83,-630), guard at (-80,-441),
            // the sweep read as a body passing through the golem and took ~500 HP off a hidden thief.
            entry.suspendContactChecks();
            diagnose(bot, null, "MAP_UNOBSERVED", null);
            return;
        }
        // A bot already at 0 HP may have been killed by another server subsystem. Do not
        // repeatedly emit touch hits or mutate it here; lifecycle/respawn ownership stays outside
        // this movement layer.
        if (bot.getHp() <= 0) {
            return;
        }
        Point botPos = bot.getPosition();
        long trapCheckMs = -1;
        try {
            // 隐身术 / 橡木桶伪装: while a hide aura is up the bot is invisible to monsters (the
            // official rule for both skills), so the whole interaction short-circuits - no touch
            // hit, no mob debuff, no fall damage, and no charged-brawler touch retaliation (a bot
            // cannot attack from inside a hide). The hurt i-frames keep ageing so the window never
            // resumes stale after the hide drops, and the finally below keeps the swept box
            // current so a long hidden stretch cannot leave a stale sweep behind.
            boolean immune = BotAuraState.isMonsterImmune(bot);
            if (!entry.pendingMobAttacks.isEmpty()) {
                collectAttacks(entry, bot, botPos, !immune && entry.mobHitCooldownMs <= 0);
            }
            if (immune) {
                entry.mobHitCooldownMs = BotMovementManager.tickDown(entry.mobHitCooldownMs);
                return;
            }
            // A bot in its hurt i-frames does not take another hit, and does not re-roll a debuff. The
            // one thing it may still do is a charged touch retaliation (Energy Charge): the real client
            // keeps sending TOUCH_MONSTER_ATTACK on the skill's own interval while the player is
            // briefly invulnerable. Every other bot keeps the old early return.
            if (entry.mobHitCooldownMs > 0) {
                entry.mobHitCooldownMs = BotMovementManager.tickDown(entry.mobHitCooldownMs);
                retaliateWhileInvulnerable(entry, bot);
                return;
            }
            Point previous = previousFeet(entry, bot);
            Rectangle feet = getBotTouchBounds(previous, botPos);
            Rectangle query = new Rectangle(feet);
            query.grow(MOB_QUERY_MARGIN, MOB_QUERY_MARGIN);
            Monster nearby = null;
            for (MapObject obj : bot.getMap().getMapObjectsInRect(query, MONSTER_TYPES)) {
                Monster mob = (Monster) obj;
                if (!isHostileLivingMonster(bot.getMapId(), mob)) {
                    continue;
                }
                nearby = mob;
                Point pos = mob.getPosition();
                if (touchesLowerHalf(feet, BotMobHitboxProvider.getMobBounds(mob.getId(), pos, mob.isFacingLeft()))) {
                    consider(entry, mob, -1, mob.getPADamage(), pos.x, pos.distanceSq(botPos));
                }
            }
            if (entry.nearestHits.isEmpty()) {
                BotMapTrapProvider traps = ObserverTracker.traps(bot.getMap());
                if (traps != null) {
                    trapCheckMs = MovementClock.nowMs();
                    var hit = traps.firstHit(previous, botPos, entry.lastTrapCheckMs, trapCheckMs);
                    if (hit != null) {
                        applyTrapHit(entry, bot, hit);
                        return;
                    }
                }
                diagnose(bot, nearby, nearby == null ? "NO_NEARBY_MOB" : "NO_OVERLAP", feet);
                return;
            }
            MobHit first = entry.nearestHits.getFirst();
            diagnose(bot, first.mob(), first.damageFrom() == -1 ? "CONTACT" : "ATTACK", feet);
            applyMobHits(entry, bot, random);
        } finally {
            entry.nearestHits.clear();
            rememberMobTouchCheck(entry, bot, botPos);
            entry.lastTrapCheckMs = trapCheckMs;
            if (trapCheckMs < 0 || entry.inAir || entry.mobHitCooldownMs > 0) entry.trapWarning = null;
        }
    }

    private static void collectAttacks(BotMovementState entry, Character bot, Point feet, boolean vulnerable) {
        long now = MovementClock.nowMs();
        MapleMap map = bot.getMap();
        for (var it = entry.pendingMobAttacks.iterator(); it.hasNext(); ) {
            PendingAttack pending = it.next();
            MonsterAttackEvent event = pending.event();
            Monster mob = event.monster();
            if (event.map() != map || !isHostileLivingMonster(map.getId(), mob)) {
                it.remove();
                continue;
            }
            var attack = BotMobHitboxProvider.attack(mob.getId(), event.attackIndex());
            if (attack != null && now - pending.startedAtMs() < attack.delayMs()) continue;
            // Consume the impact even if the bot dodged it or was invulnerable on this frame.
            it.remove();
            if (!vulnerable || attack == null
                    || !attack.hits(feet.x - event.x(), feet.y - event.y(), MOB_TOUCH_SWEEP_HEIGHT, event.facingLeft())
                    || map.getMonsterByOid(mob.getObjectId()) != mob) {
                continue;
            }
            consider(entry, mob, event.attackIndex(), attack.attackPower(mob), event.x(),
                    mob.getPosition().distanceSq(feet));
        }
    }

    // Attacks are collected before contact. An attacking body can only hit once on the same tick.
    private static void consider(BotMovementState entry, Monster mob, int from, int power, int originX, double distanceSq) {
        var hits = entry.nearestHits;
        if (!hits.isEmpty()) {
            double nearest = hits.getFirst().distanceSq();
            if (distanceSq > nearest) return;
            if (distanceSq < nearest) {
                hits.clear();
            } else {
                for (MobHit hit : hits) {
                    if (hit.damageFrom() == -1) break; // the map scan visits each body only once
                    if (hit.mob() == mob) return;
                }
            }
        }
        hits.add(new MobHit(mob, from, power, originX, distanceSq));
    }

    /*
     * The hurt i-frame tick: the bot takes no damage and re-rolls no debuff, but a charged brawler
     * (Energy Charge) can still land its touch retaliation - the real client keeps sending
     * TOUCH_MONSTER_ATTACK on the skill's own interval regardless of the player's brief invulnerability.
     * The beat is claimed before the scan, so it runs at most once per retaliation interval (never per
     * 50 ms tick) and every other bot pays nothing for this.
     */
    private static void retaliateWhileInvulnerable(BotMovementState entry, Character bot) {
        // Claim first: the beat is stamped on the attempt, so the scan below runs at most once per
        // retaliation interval even when nothing is actually in touch.
        if (!BotEnergyCharge.claimRetaliationBeat(bot)) {
            return;
        }
        Rectangle query = getBotTouchBounds(previousFeet(entry, bot), bot.getPosition());
        query.grow(MOB_QUERY_MARGIN, MOB_QUERY_MARGIN);
        for (MapObject obj : bot.getMap().getMapObjectsInRect(query, MONSTER_TYPES)) {
            Monster mob = (Monster) obj;
            if (!isHostileLivingMonster(bot.getMapId(), mob) || !isMobTouchingBot(entry, bot, mob)) {
                continue;
            }
            BotEnergyCharge.strike(bot, mob);
            return; // one retaliation per beat, on the first mob in touch
        }
    }

    private static void diagnose(
            Character bot,
            Monster mob,
            String reason,
            Rectangle botBounds) {
        if (bot == null || !CompanionRoster.isCompanion(bot.getId()) || !log.isInfoEnabled()) {
            return;
        }
        long now = MovementClock.nowMs();
        Long next = NEXT_DIAGNOSTIC_AT.get(bot.getId());
        if (next != null && next > now) {
            return;
        }
        NEXT_DIAGNOSTIC_AT.put(bot.getId(), now + DIAGNOSTIC_INTERVAL_MS);
        log.info(
                "Companion contact diagnostic cid={} reason={} map={} hp={}/{} botPos={} botBounds={} mobOid={} mobId={} mobPos={} mobBounds={}",
                bot.getId(), reason, bot.getMapId(), bot.getHp(), bot.getMaxHp(),
                bot.getPosition(), botBounds,
                mob == null ? -1 : mob.getObjectId(),
                mob == null ? -1 : mob.getId(),
                mob == null ? null : mob.getPosition(),
                mob == null ? null : BotMobHitboxProvider.getMobBounds(mob));
    }

    private static MobHitDamage applyDamage(Character bot, int damage) {
        int hp = bot.getHp();
        int maxHp = bot.getCurrentMaxHp();
        MobHitDamage resolved = resolveMobHitDamage(hp, damage, maxHp);
        if (resolved.lethal()) {
            BotDeath owner = BotDeath.of(bot);
            if (owner != null) owner.kill();
        } else if (resolved.hpDamage() > 0) {
            bot.safeAddHP(-resolved.hpDamage());
            bot.updatePartyMemberHP();
            if (BotPotionSim.isUrgent(hp - resolved.hpDamage(), maxHp)) {
                BotSM owner = CharacterStorage.getBotById(bot.getId());
                if (owner != null) owner.requestTickWithin(0);
            }
        }
        return resolved;
    }

    private static void applyTrapHit(BotMovementState entry, Character bot, BotMapTrapProvider.Hit hit) {
        int damage = hit.damage();
        if (hit.forceHp() >= 0) {
            int hp = bot.getHp();
            damage = hp > hit.forceHp() ? hp - hit.forceHp() : hp;
        }
        MobHitDamage resolved = applyDamage(bot, damage);
        broadcastDamage(bot, FIELD_DAMAGE, 0, resolved.broadcastDamage(), hit.direction());
        entry.mobHitCooldownMs = BotMovementManager.delayAfterCurrentTick(MOB_HIT_COOLDOWN_MS);
        if (resolved.lethal()) return;
        int velocity = Math.round(scaledOpenStoryStep(KNOCKBACK_HSPEED));
        var rope = entry.climbRope;
        if (applyKnockbackMotion(entry, hit.direction() == 0 ? -velocity : velocity)) {
            // A rejected recoil must preserve the rope grab that makes the original jump safe.
            if (rope != null) entry.lastTrapFallRope = rope;
            entry.climbUpIntent = false;
            markAlerted(entry);
        }
    }

    private static void applyMobHits(BotMovementState entry, Character bot, RandomGenerator random) {
        double missChance = isThief(bot) ? THIEF_MISS_CHANCE : BASE_MISS_CHANCE;
        double factor = damageFactor(bot);
        MobHitKnockback recoil = null;
        int botX = bot.getPosition().x;
        for (MobHit hit : entry.nearestHits) {
            Monster mob = hit.mob();
            if (hit.damageFrom() == -1) {
                BotDebuffApplier.consider(bot, mob);
                if (BotEnergyCharge.claimRetaliationBeat(bot)) BotEnergyCharge.strike(bot, mob);
            }
            int damage = 0;
            if (random.nextDouble() >= missChance) {
                int rolled = rollMobDamage(hit.power(), mob.isBoss() ? factor * 2 : factor, random);
                damage = BotDefense.mitigate(bot, mob, hit.damageFrom() == -1, scaleTakenDamage(bot, rolled));
            }
            MobHitDamage resolved = applyDamage(bot, damage);
            MobHitKnockback kb = resolveMobHitKnockback(botX, hit.originX());
            broadcastDamage(bot, hit.damageFrom(), mob.getId(), resolved.broadcastDamage(), kb.direction());
            if (resolved.broadcastDamage() == 0) continue;
            registerRetaliation(bot.getId(), mob.getObjectId());
            if (resolved.lethal()) {
                entry.mobHitCooldownMs = BotMovementManager.delayAfterCurrentTick(MOB_HIT_COOLDOWN_MS);
                return;
            }
            if (recoil == null) recoil = kb;
        }
        // A dodge protects against the next tick too. Equidistant attackers still roll independently.
        reactToHit(entry, bot, recoil == null ? 0 : recoil.airVelX());
    }

    /**
     * Separates artificial-player HP semantics from the shared visual hit path.
     *
     * <p>The wire damage remains the rolled hit so observers still see the normal hurt effect.
     * HP loss stops at {@link BotHealthFloor} — a sliver of the pool, so a badly hurt bot reads
     * as nearly dead instead of showing an empty bar like a corpse. A hit the bot could not have
     * drunk through is {@link #lethal}: the HP delta is not applied at all, because the caller
     * hands the bot to {@code BotDeath} instead, which is what sets it to zero.</p>
     */
    static MobHitDamage resolveMobHitDamage(int currentHp, int rolledDamage, int maxHp) {
        int broadcastDamage = Math.max(0, rolledDamage);
        if (broadcastDamage == 0) {
            return new MobHitDamage(broadcastDamage, 0, false);
        }
        if (lethal(currentHp, broadcastDamage, maxHp)) {
            return new MobHitDamage(broadcastDamage, broadcastDamage, true);
        }
        int floor = BotHealthFloor.floorFor(maxHp);
        int hpDamage = Math.min(broadcastDamage, Math.max(0, currentHp - floor));
        return new MobHitDamage(broadcastDamage, hpDamage, false);
    }

    /** A full-pool hit kills outright; smaller hits can finish a bot already at the floor. */
    static boolean lethal(int currentHp, int rolledDamage, int maxHp) {
        if (rolledDamage <= 0) {
            return false;
        }
        if (rolledDamage >= maxHp) {
            return true; // hit harder than the entire pool — nobody drinks through that
        }
        return BotHealthFloor.atFloor(currentHp, maxHp)
                && ThreadLocalRandom.current().nextDouble() < FLOOR_HIT_DEATH_CHANCE;
    }

    // Only first-job thieves and pirates can still switch branches by changing weapons.
    private static double damageFactor(Character bot) {
        Job job = bot.getJob();
        if (job == null) return 1.0;
        return switch (job.getJobNiche()) {
            case NICHE_WARRIOR -> 0.5;
            case 3 -> 0.85; // bows and crossbows
            case NICHE_THIEF -> {
                boolean ranged = job == Job.THIEF ? BotAttack.resolveEquippedWeaponType(bot) == WeaponType.CLAW
                        : !job.isA(Job.BANDIT);
                yield ranged ? 0.85 : 0.65;
            }
            case 5 -> {
                boolean ranged = job == Job.PIRATE ? BotAttack.resolveEquippedWeaponType(bot) == WeaponType.GUN
                        : job.isA(Job.GUNSLINGER);
                yield ranged ? 0.85 : 0.65;
            }
            default -> 1.0;
        };
    }

    private static int rollMobDamage(int power, double factor, RandomGenerator random) {
        double base = Math.max(1, power) * factor;
        double spread = 1.0 + random.nextDouble(-DMG_SPREAD, DMG_SPREAD);
        return (int) Math.max(1, Math.round(base * spread));
    }

    // Scale a landed hit by the bot's WEAKEN factor (1.0 when not weakened). Kept separate so the
    // scaling is testable and the "no debuff" path is a straight passthrough.
    private static int scaleTakenDamage(Character bot, int dmg) {
        if (dmg <= 0) {
            return 0;
        }
        BotDebuffState status = BotDebuffState.of(bot);
        double factor = status != null ? status.takenFactor() : 1.0;
        return (int) Math.max(1, Math.round(dmg * factor));
    }

    // Apply fall damage on landing. fallDistancePx is the peak-to-landing descent that
    // BotPhysicsEngine tracks via entry.fallPeakPhysY. LOD- and threshold-gated. Called from
    // BotPhysicsEngine's landing transition.
    static void applyFallDamage(BotMovementState entry, Character bot, float fallDistancePx) {
        if (!GCMovement.isMapObserved(bot.getMap())) {
            return;
        }
        if (BotAuraState.isMonsterImmune(bot)) {
            return; // a hidden bot (隐身术 / 橡木桶伪装) is untouchable - fall damage included
        }
        if (entry.mobHitCooldownMs > 0) {
            return; // damage invincibility window
        }
        int dmg = fallDamageFromDistance(fallDistancePx);
        if (dmg <= 0) {
            return;
        }
        int dirSign = entry.facingDir >= 0 ? 1 : -1;
        int airVelX = Math.round(-dirSign * scaledOpenStoryStep(KNOCKBACK_HSPEED));
        broadcastDamage(bot, FIELD_DAMAGE, 0, dmg, 0);
        reactToHit(entry, bot, airVelX);
    }

    static int fallDamageFromDistance(float distancePx) {
        if (distancePx <= FALL_DIST_THRESHOLD_PX) {
            return 0;
        }
        double u = distancePx - FALL_DIST_THRESHOLD_PX;
        double dmg = FALL_DMG_SAT * (1.0 - Math.exp(-FALL_KNEE_SHARPNESS * u))
                + FALL_DMG_PER_PX_TAIL * u;
        return (int) Math.max(1, Math.round(dmg));
    }

    private static void broadcastDamage(Character bot, int damageFrom, int monsterId, int dmg, int direction) {
        bot.getMap().broadcastMessage(bot,
                PacketCreator.damagePlayer(damageFrom, monsterId, bot.getId(), dmg, 0,
                        direction, false, 0, false, 0, 0, 0), false);
    }

    static void reactToHit(BotMovementState entry, Character bot, int knockbackAirVelX) {
        entry.mobHitCooldownMs = BotMovementManager.delayAfterCurrentTick(MOB_HIT_COOLDOWN_MS);
        markAlerted(entry);
        if (knockbackAirVelX != 0 && shouldApplyMobKnockback(entry, bot)) applyKnockbackMotion(entry, knockbackAirVelX);
    }

    static boolean applyKnockbackMotion(BotMovementState entry, int knockbackAirVelX) {
        Character bot = entry.bot;
        MapleMap map = bot.getMap();
        Point from = bot.getPosition();
        float dampen = isWarrior(bot) ? WARRIOR_KB_DAMPEN : 1.0f;
        int hVel = Math.round(knockbackAirVelX * dampen);
        float vVel = entry.inAir ? entry.velY : -scaledOpenStoryStep(KNOCKBACK_VFORCE) * dampen;
        boolean validate = !map.isSwim() && map.getFootholds() != null;
        if (validate) {
            var capabilities = BotMovementCapabilities.of(bot);
            if (!safeKnockbackLanding(entry, map, from, vVel, hVel, capabilities)) {
                if (hVel == 0 || !safeKnockbackLanding(entry, map, from, vVel, 0, capabilities)) return false;
                hVel = 0;
            }
        }
        clearActionState(entry);
        if (entry.inAir) BotPhysicsEngine.applyAirKnockback(entry, bot, hVel);
        else BotPhysicsEngine.beginKnockback(entry, bot, from, vVel, hVel);
        if (validate) {
            // Preserve the checked recoil instead of allowing a pending dash or an old goal to
            // steer the bot somewhere that wasn't part of the landing check.
            entry.fixedAirArc = true;
            entry.pendingFlashJump = false;
        }
        BotMovementManager.broadcastMovement(entry);
        return true;
    }

    private static boolean safeKnockbackLanding(BotMovementState entry, MapleMap map, Point from, float vVel,
                                                int hVel, BotMovementCapabilities capabilities) {
        var landing = BotPhysicsEngine.simulateLanding(map, from, vVel, hVel, entry.downJumpSource);
        return landing != null && DeadPitGuard.isLivableSurface(map, landing.foothold(), entry.movementProfile, capabilities);
    }

    // Knockback applies on any real (non-zero) hit unless the bot is climbing. The donor also rolled
    // against the STANCE buff, but bot self-buffs are shown-not-registered in SoloMapling so STANCE
    // is unreadable here - dropped.
    private static boolean shouldApplyMobKnockback(BotMovementState entry, Character bot) {
        if (entry.climbing) {
            return false;
        }
        // Warriors significantly resist knockback (the damage number still broadcasts;
        // only the recoil is suppressed). Thieves are handled earlier as a higher miss chance, and a
        // miss never reaches here; mage / bowman / pirate / beginner are standard.
        if (isWarrior(bot) && ThreadLocalRandom.current().nextDouble() < WARRIOR_KB_RESIST) {
            return false;
        }
        return true;
    }

    private static boolean isWarrior(Character bot) {
        return bot != null && bot.getJob() != null && bot.getJob().getJobNiche() == NICHE_WARRIOR;
    }

    private static boolean isThief(Character bot) {
        return bot != null && bot.getJob() != null && bot.getJob().getJobNiche() == NICHE_THIEF;
    }

    private static MobHitKnockback resolveMobHitKnockback(int botX, int attackX) {
        boolean attackFromRight = attackX > botX;
        int direction = attackFromRight ? 0 : 1;
        int airVelX = Math.round((attackFromRight ? -1f : 1f) * scaledOpenStoryStep(KNOCKBACK_HSPEED));
        return new MobHitKnockback(direction, airVelX);
    }

    private static float scaledOpenStoryStep(float openStoryStepValue) {
        return openStoryStepValue * (BotPhysicsEngine.cfg.TICK_MS / 8.0f);
    }

    // Cancel the current walk/nav action so a knockback recoil isn't immediately overridden.
    private static void clearActionState(BotMovementState entry) {
        entry.attackMovementLockUntilMs = 0L;
        BotMovementManager.clearNavigationState(entry);
        entry.movementBroadcastValid = false;
    }

    private record MobHitKnockback(int direction, int airVelX) {
    }

    record MobHitDamage(int broadcastDamage, int hpDamage, boolean lethal) {
    }

    // Swept-AABB touch detection (anti-tunnel; lower-half mob box only).
    private static boolean isMobTouchingBot(BotMovementState entry, Character bot, Monster mob) {
        Rectangle feet = getBotTouchBounds(previousFeet(entry, bot), bot.getPosition());
        return touchesLowerHalf(feet, BotMobHitboxProvider.getMobBounds(mob));
    }

    private static boolean touchesLowerHalf(Rectangle botBounds, Rectangle mobBounds) {
        if (mobBounds == null) {
            return false;
        }
        // Only the lower half of the mob deals touch damage (v83 y grows downward, so the bottom is
        // the max-y side). Lets the bot's feet slip under a tall mob's upper body without a hit.
        int lowerHeight = Math.max(1, mobBounds.height / 2);
        return botBounds.intersects(mobBounds.x, mobBounds.y + mobBounds.height - lowerHeight,
                mobBounds.width, lowerHeight);
    }

    /** Distance to walk past the last touching body ahead, using the current feet only. */
    static int distancePastTouchingMobs(MapleMap map, Point pos, int regionId, int dir) {
        Rectangle feet = inclusiveRectangle(pos.x, pos.y - MOB_TOUCH_SWEEP_HEIGHT, pos.x, pos.y);
        Rectangle query = new Rectangle(feet);
        query.grow(MOB_QUERY_MARGIN, MOB_QUERY_MARGIN);
        int distance = 0;
        for (MapObject obj : map.getMapObjectsInRect(query, MONSTER_TYPES)) {
            Monster mob = (Monster) obj;
            if (!isHostileLivingMonster(map.getId(), mob)) continue;
            Point mp = mob.getPosition();
            if (dir * (mp.x - pos.x) < 0) continue; // already on the inward side of this mob
            Rectangle body = BotMobHitboxProvider.getMobBounds(mob.getId(), mp, mob.isFacingLeft());
            if (!touchesLowerHalf(feet, body) || GCMovement.peekRegionIdAt(map, mp.x, mp.y) != regionId) continue;
            int past = dir > 0 ? body.x + body.width - pos.x : pos.x - body.x + 1;
            distance = Math.max(distance, past);
        }
        return distance;
    }

    /**
     * Whether any living mob of {@code mobId} on this bot's map has its real body box within
     * {@code marginPx} of the bot's touch box. Read-only: no damage, no i-frame bookkeeping.
     *
     * <p>Same geometry the damage path uses ({@link #getBotTouchBounds} +
     * {@link BotMobHitboxProvider}), so a caller that arms an immunity aura from this answer is
     * arming it exactly on the contacts that would otherwise land.
     */
    static boolean monsterWithinTouch(Character bot, int mobId, int marginPx) {
        if (bot == null || bot.getMap() == null) {
            return false;
        }
        Point pos = bot.getPosition();
        if (pos == null) {
            return false;
        }
        Rectangle botBounds = new Rectangle(pos.x, pos.y - MOB_TOUCH_SWEEP_HEIGHT, 1,
                MOB_TOUCH_SWEEP_HEIGHT + 1);
        // getMapObjectsInRect tests the mob's ORIGIN (its feet pixel), not an overlap of boxes:
        // a body 125px above the golem's feet is outside a rect grown by the default margin
        // around those feet, yet well inside the golem's own 139px-tall body. The vertical grow
        // therefore has to cover a body's full height above its feet, or the only mobs that ever
        // reach the precision check are the ones already touching.
        Rectangle query = new Rectangle(botBounds);
        query.grow(MOB_QUERY_MARGIN + marginPx, MOB_QUERY_VERTICAL_MARGIN);
        for (MapObject obj : bot.getMap().getMapObjectsInRect(query, MONSTER_TYPES)) {
            Monster mob = (Monster) obj;
            if (!isHostileLivingMonster(bot.getMapId(), mob) || mob.getId() != mobId) {
                continue;
            }
            Rectangle mobBounds = BotMobHitboxProvider.getMobBounds(mob);
            if (mobBounds == null) {
                continue;
            }
            // A WIDER probe box, not a wider touch box: the answer drives "hide before contact",
            // while the damage path keeps its own exact overlap.
            Rectangle probe = new Rectangle(mobBounds);
            probe.grow(marginPx, 0);
            if (probe.intersects(botBounds)) {
                return true;
            }
        }
        return false;
    }

    private static Point previousFeet(BotMovementState entry, Character bot) {
        return entry.lastMobTouchMapId == bot.getMapId() ? entry.lastMobTouchCheckPos : null;
    }

    private static Rectangle getBotTouchBounds(Point previousPos, Point currentPos) {
        if (previousPos == null) previousPos = currentPos;

        // Mirror the client touch check: sweep the foot position between ticks and use a fixed
        // height above the feet instead of the full character sprite.
        int left = Math.min(previousPos.x, currentPos.x);
        int right = Math.max(previousPos.x, currentPos.x);
        int top = Math.min(previousPos.y, currentPos.y) - MOB_TOUCH_SWEEP_HEIGHT;
        int bottom = Math.max(previousPos.y, currentPos.y);
        return inclusiveRectangle(left, top, right, bottom);
    }

    private static Rectangle inclusiveRectangle(int left, int top, int right, int bottom) {
        return new Rectangle(left, top, Math.max(1, right - left + 1), Math.max(1, bottom - top + 1));
    }

    private static void rememberMobTouchCheck(BotMovementState entry, Character bot, Point position) {
        if (entry.lastMobTouchCheckPos == null) entry.lastMobTouchCheckPos = new Point(position);
        else entry.lastMobTouchCheckPos.setLocation(position);
        entry.lastMobTouchMapId = bot.getMapId();
    }

    // A living, hostile monster - alive and not a friendly (escort/PQ) mob.
    private static boolean isHostileLivingMonster(int mapId, Monster monster) {
        return monster != null
                && monster.isAlive()
                && !Raid.isInactive(mapId, monster)
                && (monster.getStats() == null || !monster.getStats().isFriendly());
    }

    // Package-visible so the attack layer can flag the pose after a swing (via GCMovement.markAlerted),
    // not just mob-touch/fall damage. Absolute reset to now+5s; the reset task keeps the wire stance honest.
    static void markAlerted(BotMovementState entry) {
        entry.alertedUntilMs = MovementClock.nowMs() + ALERT_DURATION_MS;
        scheduleAlertReset(entry);
    }

    // Ensure the bot broadcasts a fresh STAND packet when the alert timer expires, even if it stopped
    // moving meanwhile (otherwise the last-sent ALERT wire stance sticks). Self-reschedules if
    // markAlerted extended the deadline while waiting.
    private static void scheduleAlertReset(BotMovementState entry) {
        if (entry.alertResetScheduled) {
            return;
        }
        entry.alertResetScheduled = true;
        long delay = Math.max(50L, entry.alertedUntilMs - MovementClock.nowMs() + 100L);
        MethodScheduler.runAfterDelay(() -> {
            long now = MovementClock.nowMs();
            if (now < entry.alertedUntilMs) {
                entry.alertResetScheduled = false;
                scheduleAlertReset(entry);
                return;
            }
            entry.alertResetScheduled = false;
            try {
                if (entry.bot != null) {
                    entry.bot.broadcastStance();
                }
            } catch (Throwable ignored) {
            }
        }, delay);
    }
}
