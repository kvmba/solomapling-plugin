package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapObjectType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotEnergyCharge;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotDeath;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotHealthFloor;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffApplier;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.companion.CompanionRoster;
import soloMapling.server.MethodScheduler;
import org.gms.util.PacketCreator;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

// Makes a bot visibly take damage from mobs - contact/touch damage and fall damage - with organic
// knockback and a broadcast hurt packet. Artificial players lose real server-side HP from mob contact,
// with an MVP 1-HP floor that avoids running the host's client-oriented death flow for a headless
// character. Extracted and trimmed from
// GreenCatMS's BotCombatManager (HP loss,
// death/revive, danger-assessment, and the STANCE knockback roll all removed) and rebound from the
// donor's BotEntry onto this package's BotMovementState. Credit: NutNNut.
//
// Lives in GCMoveSystem (not a sibling package) because it reads/writes package-private
// BotMovementState fields and calls package-private BotPhysicsEngine / BotMovementManager methods -
// the same way the donor kept its combat manager beside the physics it drives.
//
// Scaling: three stacked levers keep this ~free for thousands of bots. (1) The LOD gate - a bot whose
// map has no real player does one cached boolean check and returns. (2) The 1.5s i-frame window after
// each hit. (3) A nearby-only mob query (the swept foot-box, grown by a margin) instead of scanning
// every mob on the map. On top of that, the last landed hit is registered per bot (one map entry,
// refreshed in place) for the grind layer's retaliate-when-hit beat (GrindBrain.tryRetaliate).
//
// Entry points: tickMobDamage (once per bot per tick, from GCMovementDriver) and applyFallDamage
// (from BotPhysicsEngine at the landing transition). Everything else is private.
final class BotContactDamage {

    private static final Logger log = LoggerFactory.getLogger(BotContactDamage.class);
    private static final long DIAGNOSTIC_INTERVAL_MS = 5_000L;
    private static final Map<Integer, Long> NEXT_DIAGNOSTIC_AT = new ConcurrentHashMap<>();

    // Retaliate-when-hit register: the last mob that actually hurt each bot (oid + epoch-ms it goes
    // stale). Fed by applyMobHit (a landed or lethal hit), read by the grind layer's retaliation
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
    private static final int   MOB_TOUCH_SWEEP_HEIGHT = 50;   // touch box height above the feet
    private static final int   MOB_HIT_COOLDOWN_MS    = 2500; // i-frames after any hit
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

    // Damage number is scaled off physical attack. All artificial-player types apply the same roll to
    // real HP through resolveMobHitDamage, so TrainingBot and persistent companion semantics agree.
    private static final double DMG_FACTOR  = 0.5;   // multiplier on mob.getPADamage()
    private static final double DMG_SPREAD  = 0.20;  // +/- random variance around the scaled value

    // A bot already scraping the floor that gets hit again has had its chance to drink: this is
    // the share of those hits that finish it off. The rest leave it pinned at the floor, so a
    // bot under a mob does not die the instant it touches bottom.
    private static final double FLOOR_HIT_DEATH_CHANCE = 0.50;

    // Per-job-family feel (keyed on Job.getJobNiche(): 1=warrior, 4=thief; mage/bowman/pirate/beginner
    // use the base values). Warriors brace against knockback - the damage number still shows, only the
    // recoil is suppressed, and a warrior that does get knocked barely budges. Thieves dodge far more -
    // a higher chance the whole hit is a MISS flash (0 dmg, no recoil). All flat per family for now.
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

    // Per bot per tick: if a hostile mob is touching the bot, apply a hit. LOD-gated (skips entirely
    // when no real player shares the bot's map) and i-frame-gated. Called from GCMovementDriver.tick.
    static void tickMobDamage(BotMovementState entry, Character bot) {
        if (!GCMovement.isMapObserved(bot.getMap())) {
            entry.mobHitCooldownMs = 0; // reset i-frames so the first hit on re-entry is instant
            // No tile of the walk that happened while nobody watched may survive into the next
            // observed tick: unobserved bots are advanced ANALYTICALLY (tryCoarseAdvance writes the
            // body straight to an interpolated point, and an idle/heartbeat tick can be 1-4s of
            // travel), so the "previous foot pixel" kept here is not a neighbouring pixel at all.
            // Left in place it makes the first sweep after a player walks in one room-wide AABB -
            // measured on LPQ 922010506: bot on the box ledge at (-83,-630), guard at (-80,-441),
            // the sweep read as a body passing through the golem and took ~500 HP off a hidden thief.
            entry.lastMobTouchCheckPos = null;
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
        try {
            // 隐身术 / 橡木桶伪装: while a hide aura is up the bot is invisible to monsters (the
            // official rule for both skills), so the whole interaction short-circuits - no touch
            // hit, no mob debuff, no fall damage, and no charged-brawler touch retaliation (a bot
            // cannot attack from inside a hide). The hurt i-frames keep ageing so the window never
            // resumes stale after the hide drops, and the finally below keeps the swept box
            // current so a long hidden stretch cannot leave a stale sweep behind.
            if (BotAuraState.isMonsterImmune(bot)) {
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
            Rectangle query = new Rectangle(getBotTouchBounds(entry, bot));
            query.grow(MOB_QUERY_MARGIN, MOB_QUERY_MARGIN);
            Monster nearby = null;
            for (MapObject obj : bot.getMap().getMapObjectsInRect(query, MONSTER_TYPES)) {
                Monster mob = (Monster) obj;
                if (!isHostileLivingMonster(mob)) {
                    continue;
                }
                nearby = mob;
                if (isMobTouchingBot(entry, bot, mob)) {
                    diagnose(bot, mob, "CONTACT", getBotTouchBounds(entry, bot));
                    // A mob without an active controller can still land a debuff on contact.
                    BotDebuffApplier.consider(bot, mob);
                    // A charged brawler (Energy Charge) retaliates on contact: the mob takes a real
                    // hit. The zone is the same one that just touched the bot, so no second scan.
                    if (BotEnergyCharge.claimRetaliationBeat(bot)) {
                        BotEnergyCharge.strike(bot, mob);
                    }
                    applyMobHit(entry, bot, mob);
                    return;
                }
            }
            diagnose(bot, nearby, nearby == null ? "NO_NEARBY_MOB" : "NO_OVERLAP",
                    getBotTouchBounds(entry, bot));
        } finally {
            rememberMobTouchCheck(entry, bot, botPos);
        }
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
        Rectangle query = new Rectangle(getBotTouchBounds(entry, bot));
        query.grow(MOB_QUERY_MARGIN, MOB_QUERY_MARGIN);
        for (MapObject obj : bot.getMap().getMapObjectsInRect(query, MONSTER_TYPES)) {
            Monster mob = (Monster) obj;
            if (!isHostileLivingMonster(mob) || !isMobTouchingBot(entry, bot, mob)) {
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

    // Apply one contact hit from the mob (or a miss flash).
    private static void applyMobHit(BotMovementState entry, Character bot, Monster mob) {
        double missChance = isThief(bot) ? THIEF_MISS_CHANCE : BASE_MISS_CHANCE;
        int dmg = ThreadLocalRandom.current().nextDouble() < missChance ? 0 : rollMobDamage(mob);
        // WEAKEN (from a mob debuff) makes the bot soak more: scale the rolled hit before the floor /
        // lethality policy runs, so the extra damage can still finish a bot already at the health floor.
        dmg = scaleTakenDamage(bot, dmg);
        MobHitKnockback kb = resolveMobHitKnockback(bot.getPosition(), mob.getPosition());
        MobHitDamage resolved =
                resolveMobHitDamage(bot.getHp(), dmg, bot.getCurrentMaxHp());
        if (resolved.lethal()) {
            // Beyond saving. Whoever owns this bot's lifecycle takes it from here; if no bot
            // behaviour is driving it, fall through and leave it pinned at the floor rather
            // than at zero with nobody to stand it back up.
            BotDeath owner = BotDeath.of(bot);
            if (owner != null) {
                owner.kill();
            }
            // Still show the number that did it. Deliberately not the shared applyDamage:
            // that also poses the bot as combat-alerted and launches it into the air, and a
            // corpse should do neither.
            bot.getMap().broadcastMessage(bot,
                    PacketCreator.damagePlayer(-1, mob.getId(), bot.getId(), resolved.broadcastDamage(),
                            0, kb.direction(), false, 0, false, 0, 0, 0), false);
            entry.mobHitCooldownMs = BotMovementManager.delayAfterCurrentTick(MOB_HIT_COOLDOWN_MS);
            registerRetaliation(bot.getId(), mob.getObjectId());
            return;
        }
        if (resolved.hpDamage() > 0) {
            // safeAddHP is the host Character path: it atomically keeps HP above zero, updates the
            // stat, and runs HP-change hooks. The precomputed cap also makes this behavior explicit
            // and testable rather than delegating the MVP floor entirely to host internals.
            bot.safeAddHP(-resolved.hpDamage());
            // The headless BotClient intentionally drops the bot's own STAT_CHANGED packet. Publish
            // party HP directly after the mutation so a real party member can observe the new value;
            // Character.hpChangeAction's deferred map callback is not a reliable UI path here.
            bot.updatePartyMemberHP();
        }
        applyDamage(entry, bot, resolved.broadcastDamage(), -1, mob.getId(),
                kb.direction(), kb.airVelX());
        // Landed hit -> the grind layer may retaliate against this mob (a miss flash doesn't count:
        // the bot never registered the touch).
        registerRetaliation(bot.getId(), mob.getObjectId());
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

    /**
     * Whether a hit is beyond what the bot could have drunk through.
     *
     * <p>Two ways, because the first one alone almost never fires: a bot's pool is
     * {@code 50 + 22*(level-1)} (BotPotionSim), so a level-70 bot has ~1568 HP while contact
     * damage is {@code mob.getPADamage() * 0.5} — a few hundred at most. A single hit that big
     * is exotic, so "one-shot" by itself would make the whole death state dead code.</p>
     *
     * <p>The second way is the ordinary one: the bot was already scraping the floor and this
     * mob hit it again. Half the time that is the end — it had its chance to drink and did not
     * get away.</p>
     */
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

    // Lightweight touch-damage roll: no defense math yet; artificial-player HP policy is applied separately.
    private static int rollMobDamage(Monster mob) {
        double base = Math.max(1, mob.getPADamage()) * DMG_FACTOR;
        double spread = 1.0 + ThreadLocalRandom.current().nextDouble(-DMG_SPREAD, DMG_SPREAD);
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
        applyDamage(entry, bot, dmg, -3, 0, 0, airVelX);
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

    // Core: broadcast the DAMAGE_PLAYER hurt packet, start the i-frame cooldown, set the alert pose,
    // and apply knockback. Shared by mob-touch (damageFrom=-1) and fall (damageFrom=-3). No HP loss
    // and no death - bots stay alive; this renders the hit only. A dmg <= 0 call is a MISS flash
    // (broadcast, no recoil).
    private static void applyDamage(BotMovementState entry, Character bot, int dmg,
                                    int damageFrom, int monsterId,
                                    int broadcastDirection, int knockbackAirVelX) {
        Point botPos = bot.getPosition();

        bot.getMap().broadcastMessage(bot,
                PacketCreator.damagePlayer(damageFrom, monsterId, bot.getId(), Math.max(0, dmg), 0,
                        broadcastDirection, false, 0, false, 0, 0, 0), false);

        entry.mobHitCooldownMs = BotMovementManager.delayAfterCurrentTick(MOB_HIT_COOLDOWN_MS);
        markAlerted(entry);

        if (dmg <= 0 || !shouldApplyMobKnockback(entry, bot)) {
            return; // miss flash, climbing, or a warrior who braced - no recoil
        }
        applyKnockbackMotion(entry, knockbackAirVelX);
    }

    static void applyKnockbackMotion(BotMovementState entry, int knockbackAirVelX) {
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
                if (hVel == 0 || !safeKnockbackLanding(entry, map, from, vVel, 0, capabilities)) return;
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
        // Warriors significantly resist knockback (the damage number still broadcasts from applyDamage;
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

    private static MobHitKnockback resolveMobHitKnockback(Point botPos, Point attackOrigin) {
        boolean attackFromRight = attackOrigin.x > botPos.x;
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
        return touchesLowerHalf(getBotTouchBounds(entry, bot), BotMobHitboxProvider.getMobBounds(mob));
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
            if (!isHostileLivingMonster(mob)) continue;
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
            if (!isHostileLivingMonster(mob) || mob.getId() != mobId) {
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

    private static Rectangle getBotTouchBounds(BotMovementState entry, Character bot) {
        Point currentPos = bot.getPosition();
        Point previousPos = currentPos;
        if (entry != null
                && entry.lastMobTouchCheckPos != null
                && entry.lastMobTouchMapId == bot.getMapId()) {
            previousPos = entry.lastMobTouchCheckPos;
        }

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
        if (entry == null || bot == null || position == null) {
            return;
        }

        entry.lastMobTouchCheckPos = new Point(position);
        entry.lastMobTouchMapId = bot.getMapId();
    }

    // A living, hostile monster - alive and not a friendly (escort/PQ) mob.
    private static boolean isHostileLivingMonster(Monster monster) {
        return monster != null
                && monster.isAlive()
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
