package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.Equip;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.client.status.MonsterStatus;
import org.gms.client.status.MonsterStatusEffect;
import org.gms.config.GameConfig;
import org.gms.constants.inventory.ItemConstants;
import org.gms.constants.skills.Bishop;
import org.gms.constants.skills.Brawler;
import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.FPWizard;
import org.gms.constants.skills.Magician;
import org.gms.constants.skills.Marauder;
import org.gms.constants.skills.Paladin;
import org.gms.constants.skills.Ranger;
import org.gms.constants.skills.Sniper;
import org.gms.net.packet.Packet;
import org.gms.net.server.world.World;
import org.gms.server.ItemInformationProvider;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterDropEntry;
import org.gms.server.life.MonsterGlobalDropEntry;
import org.gms.server.life.MonsterInformationProvider;
import org.gms.server.maps.MapleMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import soloMapling.ArtificialPlayer.BotGrindSystem.SpotFinder;
import soloMapling.ArtificialPlayer.BotTypes.Ariant.AriantPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ellin.EllinPqData;
import soloMapling.ArtificialPlayer.BotTypes.Pyramid.PyramidPqData;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.companion.CompanionRoster;
import soloMapling.server.BotTiming;
import soloMapling.server.MethodScheduler;
import org.gms.util.PacketCreator;
import org.gms.util.Randomizer;

import java.awt.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/*
 * Lands a real bot hit (melee / ranged / magic): broadcast the attack packet with the
 * damage line(s) so players see it, then apply the summed damage at impact - skipping the
 * vanilla applyAttack path, which is keyed off stats a bot lacks. The bot is always passed
 * explicitly (never the shared client).
 *
 * On a kill we credit EXP + death via monster.damage + killMonster(withDrops=false), then
 * drop loot ourselves: the vanilla path only drops for damagers passing isLoggedinWorld(),
 * which a headless bot fails, so a bot kill would otherwise drop nothing. Loot keeps
 * vanilla ownership (owner = bot; party-shared if grouped, else owner ~15s then FFA) at
 * world drop rates, but only for the mob's non-quest rows: a bot has no quests, so quest
 * items are skipped entirely (see dropMobLootAt).
 */
public final class BotAttackEffects {

    private static final Logger log = LoggerFactory.getLogger(BotAttackEffects.class);

    /*
     * Death animation id handed to MapleMap.killMonster: 1 = the vanilla fade-out
     * (0 = disappear instantly, 2+ = special per-mob sequences).
     *
     * Do NOT pass the attack hitDelay here. killMonster 4th arg is the animation byte written
     * straight into the KILL_MONSTER packet (PacketCreator writes it with writeByte, so 300ms
     * truncates to 44 - an animation the client has no death sequence for, and the mob pops out
     * of existence instead of playing die1).
     */
    private static final int DEATH_ANIMATION_FADE_OUT = 1;

    // Approximate client flight speed. Configured shots are shallow, so horizontal distance is enough.
    private static final int PROJECTILE_SPEED_PX_PER_SECOND = 1_200;

    private BotAttackEffects() {}

    public enum StrikeResult { REJECTED, HIT, KILLED, PENDING }

    private enum ImpactTiming { IMMEDIATE, FIXED, PROJECTILE }

    /*
     * Credits to NutNNut for Packet IDs
     * Land a melee hit on one or more mobs: broadcast the swing carrying each mob's damage
     * line(s), then apply the summed damage per mob at contact. skillId 0 = a no-skill basic swing.
     *
     * @param bot          the attacking bot (passed explicitly - shared-client-safe)
     * @param hits         each target mob -> its rolled damage line(s); all same line count
     * @param skillId      the attack skill that renders, or 0 for a basic swing
     * @param bodyActionId the per-weapon swing animation id (from BotAttackData)
     * @param facingMask   the stance/facing byte (0x00 right / 0x80 left)
     * @param speed        the attack-speed byte (2..9)
     * @param hitDelay     ms from the swing to estimated contact; loot timing comes from die1
     */
    public static StrikeResult meleeStrike(Character bot, Map<Monster, List<Integer>> hits, int skillId,
                                      int skillLevel, int bodyActionId, int facingMask, int speed, short hitDelay) {
        return meleeStrike(bot, hits, skillId, skillLevel, bodyActionId, facingMask, speed, hitDelay, null);
    }

    public static StrikeResult meleeStrike(Character bot, Map<Monster, List<Integer>> hits, int skillId,
                                           int skillLevel, int bodyActionId, int facingMask, int speed, short hitDelay,
                                           Consumer<Map<Monster, List<Integer>>> onLanded) {
        if (notReady(bot, hits, false)) {
            return StrikeResult.REJECTED;
        }
        Packet packet = PacketCreator.closeRangeAttack(bot, skillId, skillLevel, facingMask,
                numAttackedAndDamage(hits), toTargets(hits), speed, bodyActionId, 0);
        return broadcastAndApply(bot, packet, hits, skillId, hitDelay, bodyActionId, ImpactTiming.FIXED,
                MonsterStatus.WEAPON_IMMUNITY, onLanded);
    }

    /* Ranged version (bow/crossbow/gun/claw): like melee, plus the flying projectile. */
    public static StrikeResult rangedStrike(Character bot, Map<Monster, List<Integer>> hits, int skillId,
                                       int skillLevel, int projectile, int bodyActionId, int facingMask,
                                       int speed, short hitDelay) {
        return rangedStrike(bot, hits, skillId, skillLevel, projectile, bodyActionId, facingMask, speed, hitDelay, null);
    }

    public static StrikeResult rangedStrike(Character bot, Map<Monster, List<Integer>> hits, int skillId,
                                            int skillLevel, int projectile, int bodyActionId, int facingMask,
                                            int speed, short hitDelay, Consumer<Map<Monster, List<Integer>>> onLanded) {
        if (notReady(bot, hits, false)) {
            return StrikeResult.REJECTED;
        }
        Packet packet = PacketCreator.rangedAttack(bot, skillId, skillLevel, facingMask,
                numAttackedAndDamage(hits), projectile, toTargets(hits), speed, bodyActionId, 0);
        ImpactTiming timing = switch (skillId) {
            // Arrows appear at the target, not along a shot from the archer.
            case Ranger.ARROW_RAIN, Sniper.ARROW_ERUPTION -> ImpactTiming.FIXED;
            default -> ItemConstants.isArrow(projectile) || ItemConstants.isThrowingStar(projectile)
                    ? ImpactTiming.PROJECTILE : ImpactTiming.IMMEDIATE;
        };
        return broadcastAndApply(bot, packet, hits, skillId, hitDelay, bodyActionId, timing,
                MonsterStatus.WEAPON_IMMUNITY, onLanded);
    }

    /*
     * Magic version (wand/staff): a skill is mandatory (mages have no basic attack). The charge
     * int is -1 for normal skills but a real value for keydown CHARGE skills (Big Bang) - the
     * client over-reads the packet and crashes if a charge skill is sent without it.
     */
    public static StrikeResult magicStrike(Character bot, Map<Monster, List<Integer>> hits, int skillId,
                                      int skillLevel, int bodyActionId, int facingMask, int speed, short hitDelay) {
        if (notReady(bot, hits, skillId == Cleric.HEAL)) {
            return StrikeResult.REJECTED;
        }
        Packet packet = PacketCreator.magicAttack(bot, skillId, skillLevel, facingMask,
                hits.isEmpty() ? 0 : numAttackedAndDamage(hits), toTargets(hits),
                BotAttackData.magicChargeFor(skillId), speed, bodyActionId, 0);
        // Single-target v83 spells with a flying bolt (Skill.wz ball frames), not beams or hit-only casts.
        ImpactTiming timing = switch (skillId) {
            case Magician.ENERGY_BOLT, FPWizard.FIRE_ARROW, Cleric.HOLY_ARROW, Bishop.ANGEL_RAY ->
                    ImpactTiming.PROJECTILE;
            default -> ImpactTiming.IMMEDIATE;
        };
        return broadcastAndApply(bot, packet, hits, skillId, hitDelay, bodyActionId, timing,
                MonsterStatus.MAGIC_IMMUNITY, null);
    }

    private static boolean notReady(Character bot, Map<Monster, List<Integer>> hits, boolean allowEmpty) {
        return bot == null || bot.getMap() == null || hits == null || (!allowEmpty && hits.isEmpty())
                || GCMovement.isClimbing(bot);
    }

    /* numAttacked (mobs, high nibble) | numDamage (lines per mob, low nibble). */
    private static int numAttackedAndDamage(Map<Monster, List<Integer>> hits) {
        int numDamage = hits.values().iterator().next().size();
        return (hits.size() << 4) | numDamage;
    }

    /* Packet target map: each mob's object id -> its damage line(s). */
    private static Map<Integer, List<Integer>> toTargets(Map<Monster, List<Integer>> hits) {
        Map<Integer, List<Integer>> targets = new HashMap<>();
        for (Map.Entry<Monster, List<Integer>> hit : hits.entrySet()) {
            targets.put(hit.getKey().getObjectId(), hit.getValue());
        }
        return targets;
    }

    private static StrikeResult broadcastAndApply(Character bot, Packet packet, Map<Monster, List<Integer>> hits,
                                                 int skillId, short hitDelay, int bodyActionId, ImpactTiming timing,
                                                 MonsterStatus immunity,
                                                 Consumer<Map<Monster, List<Integer>>> onLanded) {
        MapleMap map = bot.getMap();
        if (!GCMovement.broadcastActiveAttack(bot, packet, BotAttackData.animationDurationMs(bodyActionId))) {
            return StrikeResult.REJECTED;
        }
        BotComboOrb.onFinisherCast(bot, skillId);
        if (skillId == Cleric.HEAL) {
            BotBuffEffects.applyHeal(bot, map);
            if (hits.isEmpty()) return StrikeResult.HIT;
        }
        if (timing == ImpactTiming.IMMEDIATE) {
            // Unchanged routes still apply HP now and request the host's delayed hit pose.
            return applyHits(bot, map, hits, skillId, hitDelay, immunity, onLanded);
        }
        if (timing == ImpactTiming.FIXED) {
            BotTiming.after(hitDelay, () -> landDelayed(bot, map, hits, skillId, immunity, onLanded));
        } else {
            int originX = bot.getPosition().x;
            boolean singleTarget = hits.size() == 1;
            hits.forEach((mob, lines) -> {
                int distance = Math.abs(mob.getPosition().x - originX);
                int flightMs = Math.ceilDiv(distance * 1_000, PROJECTILE_SPEED_PX_PER_SECOND);
                Map<Monster, List<Integer>> target = singleTarget ? hits : Map.of(mob, lines);
                BotTiming.after(hitDelay + flightMs, () -> landDelayed(bot, map, target, skillId, immunity, onLanded));
            });
        }
        return StrikeResult.PENDING;
    }

    private static void landDelayed(Character bot, MapleMap map, Map<Monster, List<Integer>> hits, int skillId,
                                    MonsterStatus immunity,
                                    Consumer<Map<Monster, List<Integer>>> onLanded) {
        // A defeated bot stays on the field, and a despawn can leave getMap() pointing at it.
        if (!bot.isAlive() || bot.getMap() != map || map.getMapObject(bot.getObjectId()) != bot) {
            return;
        }
        Map<Monster, List<Integer>> liveHits = hits;
        for (Monster mob : hits.keySet()) {
            if (!isLiveTarget(map, mob)) {
                if (hits.size() == 1) return;
                if (liveHits == hits) liveHits = new LinkedHashMap<>(hits);
                liveHits.remove(mob);
            }
        }
        if (!liveHits.isEmpty()) {
            applyHits(bot, map, liveHits, skillId, (short) 0, immunity, onLanded);
        }
    }

    private static boolean isLiveTarget(MapleMap map, Monster mob) {
        return mob.isAlive() && map.getMapObject(mob.getObjectId()) == mob;
    }

    private static StrikeResult applyHits(Character bot, MapleMap map, Map<Monster, List<Integer>> hits, int skillId,
                                          short hitDelay, MonsterStatus immunity,
                                          Consumer<Map<Monster, List<Integer>>> onLanded) {
        boolean anyKilled = false;
        Map<Monster, List<Integer>> landedHits = hits;
        Point backspinOrigin = skillId == Brawler.BACK_SPIN_BLOW ? bot.getPosition() : null;
        Point backspinDestination = null;
        double farthestDistanceSq = 0;
        for (Map.Entry<Monster, List<Integer>> hit : hits.entrySet()) {
            Monster mob = hit.getKey();
            int total = 0;
            int hitDamage = 0;
            boolean immune = mob.isBuffed(immunity);
            List<Integer> lines = hit.getValue();
            List<Integer> appliedLines = lines;
            for (int i = 0; i < lines.size(); i++) {
                int damage = BotAttackData.decodeDamageLine(lines.get(i)); // crit lines arrive negative-encoded
                if (immune && damage > 1) {
                    if (appliedLines == lines) appliedLines = new ArrayList<>(lines);
                    damage = 1;
                    appliedLines.set(i, damage);
                }
                total += damage;
                hitDamage = Math.max(hitDamage, damage);
            }
            // Capture the contact point before damage can kill or displace this target.
            Point contact = backspinOrigin != null && hitDamage > 0 && mob.isAlive() ? mob.getPosition() : null;
            StrikeResult result = applyDamageAndLoot(bot, map, mob, total, hitDamage, hitDelay, skillId);
            // A shield or a quest gate may change after the packet has gone out. Procs read
            // what landed; keep the original hit map when nothing changed.
            boolean landed = hitDamage > 0 && result != StrikeResult.REJECTED;
            if (!landed || appliedLines != lines) {
                if (landedHits == hits) landedHits = new LinkedHashMap<>(hits);
                if (landed) landedHits.put(mob, appliedLines);
                else landedHits.remove(mob);
            }
            if (result == StrikeResult.KILLED) {
                anyKilled = true;
            }
            if (contact != null && result != StrikeResult.REJECTED) {
                double distanceSq = backspinOrigin.distanceSq(contact);
                if (distanceSq > farthestDistanceSq) {
                    farthestDistanceSq = distanceSq;
                    backspinDestination = contact;
                }
            }
        }
        if (backspinDestination != null) GCMovement.displaceOnHit(bot, map, backspinDestination);
        // A landed swing charges a brawler's energy bar (the host adds 102 per mob hit in its own
        // handler). No-op for every other job, so the ordinary bot pays one job check per strike.
        BotEnergyCharge.onAttackLanded(bot, landedHits.size());
        // A landed regular swing can add an orb; a finisher already spent the ring when cast.
        if (!landedHits.isEmpty()) {
            BotComboOrb.onAttackLanded(bot, skillId);
            BotMesoBomb.onAttackLanded(bot, skillId, landedHits);
            if (onLanded != null) onLanded.accept(landedHits);
        }
        return anyKilled ? StrikeResult.KILLED : StrikeResult.HIT;
    }

    /*
     * The retaliation half of Energy Charge: a charged brawler's touch strikes the mob in contact
     * with it. That touch is its own attack in the v83 protocol - the client sends it as
     * TOUCH_MONSTER_ATTACK (0x2F, "能量攻击") and the server answers with ENERGY_ATTACK (0xBD), a
     * packet that carries the strike pose and its damage lines like the other three attacks. So this
     * is a full strike rather than a bare HP change: the swing is broadcast on the energy opcode
     * (viewers play the real pose and see the numbers) and the damage then lands through the same
     * kill/EXP/loot path every other bot hit uses.
     *
     * The packet names the charge skill, as a real client's touch does - the host's own refresh guard
     * only ever sees Energy Charge on this path because the client attributes the strike to it.
     *
     * The pose is the brawler's own strike keyframe (Energy Blast's "eburster", the pirate line's
     * punch) with the bot's facing, matching how BotAttackDriver renders every other bot swing.
     * Returns true when the hit killed the mob.
     */
    public static boolean bodyStrike(Character bot, Monster mob, int damage) {
        if (bot == null || bot.getMap() == null || mob == null || !mob.isAlive() || damage <= 0
                || SpotFinder.isProtectedAreaBoss(mob)) {
            return false;
        }
        // Level 0 (the skill somehow gone) still yields a well-formed packet: no skill is written.
        damage = limitDamage(mob, damage, BotAttackProfile.Route.CLOSE);
        int skillLevel = bot.getSkillLevel(Marauder.ENERGY_CHARGE);
        int skill = skillLevel > 0 ? Marauder.ENERGY_CHARGE : 0;
        // Energy Blast has its own keyframe ("eburster", the pirate line's punch), so the weapon
        // argument is not consulted for it.
        int bodyActionId = BotAttackData.actionFor(Marauder.ENERGY_BLAST, null);
        int facingMask = bot.isFacingLeft() ? BotAttackData.FACING_LEFT_MASK : BotAttackData.FACING_RIGHT_MASK;
        Map<Integer, List<Integer>> targets = new HashMap<>();
        targets.put(mob.getObjectId(), List.of(damage));
        // Passive contact retaliation is allowed while walking/climbing and never locks movement.
        bot.getMap().broadcastMessage(bot, PacketCreator.energyAttack(bot,
                skill, skillLevel, facingMask,
                /* numAttackedAndDamage */ (1 << 4) | 1,
                targets, BotAttackData.DEFAULT_ATTACK_SPEED, bodyActionId, /* display */ 0), false);
        return applyDamageAndLoot(bot, bot.getMap(), mob, damage, damage, (short) 0, skill) == StrikeResult.KILLED;
    }

    /** The caller of a special attack has already sent its own packet. */
    public static boolean applyExternalHit(Character bot, Monster target, int damage) {
        return applyExternalHit(bot, target, damage, BotAttackProfile.Route.CLOSE);
    }

    /** Match the host's summon handler, which sends summon strikes directly to the damage path. */
    public static boolean applySummonHit(Character bot, Monster target, int damage) {
        return applyExternalHit(bot, target, damage, null);
    }

    public static boolean applyExternalHit(Character bot, Monster target, int damage, BotAttackProfile.Route route) {
        if (bot == null || bot.getMap() == null || target == null || !target.isAlive() || damage <= 0) {
            return false;
        }
        int applied = route == null ? damage : limitDamage(target, damage, route);
        return applyDamageAndLoot(bot, bot.getMap(), target, applied, applied, (short) 0, 0) == StrikeResult.KILLED;
    }

    static int limitDamage(Monster target, int damage, BotAttackProfile.Route route) {
        return damage > 0 && target.isBuffed(route.immunity) ? 1 : damage;
    }

    private static void applySurvivingHitEffects(Character bot, Monster target, int hitDamage,
                                                 short hitDelay, int skillId) {
        if (hitDamage <= 0) {
            return;
        }
        target.showHitReaction(bot, hitDamage, hitDelay);
        if (skillId <= 0 || !target.isAlive()) {
            return;
        }
        Skill skill = SkillFactory.getSkill(skillId);
        StatEffect effect = BotDamageModel.effectFor(skill, bot.getLevel());
        if (effect != null && !effect.getMonsterStati().isEmpty() && effect.makeChanceResult()) {
            target.applyStatus(bot, new MonsterStatusEffect(effect.getMonsterStati(), skill, null, false),
                    effect.isPoison(), effect.getDuration());
        }
    }

    /* Apply HP damage; on death, credit EXP + the death broadcast (no vanilla drops) and spawn our own loot. */
    private static StrikeResult applyDamageAndLoot(Character bot, MapleMap map, Monster target, int damage, int hitDamage,
                                                   short hitDelay, int skillId) {
        boolean backspin = skillId == Brawler.BACK_SPIN_BLOW;
        int mapId = map.getId();
        if (SpotFinder.isProtectedAreaBoss(target)
                || (PyramidPqData.isForbidden(target.getId()) && PyramidPqData.isPyramidMap(mapId))) {
            return StrikeResult.REJECTED;
        }
        boolean purification = mapId == EllinPqData.FROG_ROOM;
        boolean captureRoom = purification || AriantPqData.isArena(mapId);
        boolean hammer = skillId == Paladin.HEAVENS_HAMMER && !target.isBoss();
        if (captureRoom || hammer) {
            // Another hit can lower HP during flight. Recheck under the damage lock and leave at
            // least 1 HP, even when the rolled damage is lethal.
            target.lockMonster();
            try {
                boolean canWeaken = !captureRoom
                        || (purification ? EllinPqData.canWeaken(target) : AriantPqData.canWeaken(target));
                if (!canWeaken || (backspin && !isLiveTarget(map, target))) {
                    return StrikeResult.REJECTED;
                }
                if (hammer && damage > 0 && !target.isBuffed(MonsterStatus.WEAPON_IMMUNITY)) {
                    damage = Math.max(0, target.getHp() - 1);
                }
                target.damage(bot, damage, true);
            } finally {
                target.unlockMonster();
            }
            applySurvivingHitEffects(bot, target, hitDamage, hitDelay, skillId);
            return StrikeResult.HIT;
        }
        Map<Integer, Integer> expBefore = companionPartyExp(bot);

        // Snapshot BEFORE killMonster: its finally block runs dispatchMonsterKilled ->
        // processMonsterKilled, which clears the mob's stati. Reading SHOWDOWN after that
        // always returns null and the bonus would be silently lost. This mirrors how
        // MapleMap.dropFromMonster freezes chRate into MobLootEntry at kill time.
        final float killChRate = lootChanceRate(bot, target);
        // Same reasoning for the loot flags: freeze what the kill saw rather than letting
        // the delayed roll re-read a mob that is already gone from the map.
        final boolean killNoDrops = target.dropsDisabled();
        final byte killDropType = (byte) (target.getStats().isExplosiveReward() ? 3
                : target.getStats().isFfaLoot() ? 2
                : bot.getParty() != null ? 1 : 0);

        // Backspin needs to distinguish a surviving hit from a target removed while the swing resolves.
        if (backspin) target.lockMonster();
        boolean killed;
        try {
            if (backspin && !isLiveTarget(map, target)) return StrikeResult.REJECTED;
            killed = target.damage(bot, damage, false); // register damage; false = allow death
        } finally {
            if (backspin) target.unlockMonster();
        }
        if (!killed) {
            applySurvivingHitEffects(bot, target, hitDamage, hitDelay, skillId);
        }
        if (killed) {
            // withDrops=false: keep the EXP distribution + death broadcast, skip the
            // vanilla drop step (which yields nothing for a bot-only kill). We spawn the
            // loot ourselves below with proper ownership.
            map.killMonster(target, bot, false, DEATH_ANIMATION_FADE_OUT);
            if (!expBefore.isEmpty()) {
                log.info("Companion kill EXP diagnostic cid={} mobId={} damage={} partyId={} before={} after={}",
                        bot.getId(), target.getId(), damage,
                        bot.getParty() == null ? -1 : bot.getParty().getId(),
                        expBefore, companionPartyExp(bot));
            }
            // Captured at kill time: by the time a delayed task fires the mob is already
            // removed from the map, so the roll must not re-read live state off it.
            final Point deathPos = new Point(target.getPosition());
            final Runnable lootTask = () -> {
                // Use the captured Character directly rather than re-looking it up by id: a
                // lookup is another chance to miss (the bot may already be despawned), and
                // this reference stays valid regardless — Channel.removePlayer only drops the
                // map entry, it does not invalidate the object.
                if (bot.getMap() != map) {
                    return; // bot warped away or left - no loot at the corpse
                }
                dropMobLootAt(bot, target, killChRate, killDropType, killNoDrops, deathPos);
            };

            // Vanilla only staggers loot when use_spawn_loot_on_animation is on, landing it
            // 0.42 * die1 into the death animation. Honour the same flag so a server that
            // turns it off gets instant bot loot, exactly like a player's.
            //
            // Vanilla clamps to 1000..3000ms; we keep the 3000ms ceiling but lower the floor
            // to 200L. Bots are headless, so nothing is lost by the pile appearing earlier,
            // and a flat 1s wait on every kill reads as lag when a bot grinds fast. Since
            // 0.42 * die1 only reaches 200ms at die1 ~= 476ms, typical mobs (die1 500-1000ms)
            // land on the floor: 210-420ms instead of a flat 1000ms, while bosses keep the
            // vanilla pacing.
            if (GameConfig.getServerBoolean("use_spawn_loot_on_animation")) {
                int die1 = target.getAnimationTime("die1");   // reads WZ stats only - safe after death
                long lootDelayMs = Math.min(Math.max((long) (0.42 * die1), 200L), 3000L);
                MethodScheduler.runAfterDelay(lootTask, lootDelayMs);
            } else {
                lootTask.run();
            }
            // No vacuum here: the dropped loot is collected organically by the bot itself - TrainingBot
            // walks over the pile and picks drops up one at a time (own + free-for-all), and any drop it
            // abandons expires via the normal map item lifetime. See TrainingBot loot handling + DropCommands.
        }
        return killed ? StrikeResult.KILLED : StrikeResult.HIT;
    }

    private static Map<Integer, Integer> companionPartyExp(Character bot) {
        if (bot == null || !CompanionRoster.isCompanion(bot.getId())) {
            return Map.of();
        }
        Map<Integer, Integer> experience = new LinkedHashMap<>();
        experience.put(bot.getId(), bot.getExp());
        for (Character member : bot.getPartyMembersOnSameMap()) {
            if (member != null) {
                experience.put(member.getId(), member.getExp());
            }
        }
        return experience;
    }

    /*
     * Roll the mob's loot the way MapleMap.dropFromMonster does, so a bot kill looks
     * exactly like a player kill: normal -> global -> quest drops, same droptype, same
     * chance math, same horizontal fan-out, and the same "loot lands partway through the
     * die1 animation" timing.
     *
     * We cannot call dropFromMonster directly: it goes through spawnDrop/spawnMesoDrop,
     * which hand the owner's Client to MapItem and to activateItemReactors. Template-cloned
     * bots share one headless BotClient whose getPlayer() is null (see BotClientBinding),
     * so that path is unsafe. Everything below uses the public spawnItemDrop / spawnMesoDrop
     * overloads that take the Character instead.
     *
     * chRate is frozen at kill time, the way dropFromMonster stores it on its MobLootEntry:
     * the SHOWDOWN read must happen before killMonster clears the mob's stati, and the
     * world rate is read here so a delayed roll cannot pick up a rate change in between.
     * It uses the world config rates (drop_rate/boss_drop_rate) rather than the bot's own
     * field: a bot never runs setWorldRates(), so its dropRate stays at the 1.0 default and
     * getBossDropRate() would divide it straight back out by the world rate.
     */
    private static float lootChanceRate(Character bot, Monster mob) {
        final World world = bot.getWorldServer();
        // No Math.max(1, ...) floor here: vanilla does not clamp chRate either, and a floor
        // would put a bot ABOVE real players on low-rate worlds (drop_rate < 1).
        float chRate = mob.isBoss() ? world.getBossDropRate() : world.getDropRate();
        MonsterStatusEffect showdown = mob.getStati(MonsterStatus.SHOWDOWN);
        if (showdown != null) {
            chRate *= (showdown.getStati().get(MonsterStatus.SHOWDOWN).doubleValue() / 100.0 + 1.0);
        }
        if (bot.isFamilyBuff()) {
            chRate *= bot.getFamilyDrop();
        }
        return chRate;
    }

    /*
     * Loot roll for a mob that died at deathPos. Everything mob-specific is captured at
     * kill time: killMonster clears the mob's stati and removes it from the map, so the
     * delayed roll must not re-read live state off the Monster.
     */
    private static void dropMobLootAt(Character bot, Monster mob, float chRate, byte dropType,
                                      boolean dropsDisabled, Point deathPos) {
        final MapleMap map = bot.getMap();
        if (map == null || dropsDisabled) {
            return;
        }

        final MonsterInformationProvider mi = MonsterInformationProvider.getInstance();
        final List<MonsterDropEntry> lootEntry = mi.retrieveEffectiveDrop(mob.getId());
        final List<MonsterGlobalDropEntry> globalEntry = new ArrayList<>(mi.getRelevantGlobalDrops(map.getId()));
        if ((lootEntry == null || lootEntry.isEmpty()) && globalEntry.isEmpty()) {
            return; // thanks resinate
        }

        final World world = bot.getWorldServer();
        final float mesoRate = world.getMesoRate();   // unclamped, like vanilla chr.getMesoRate()

        final int mobX = deathPos.x;
        final int mobY = deathPos.y;

        // Bots drop normal loot only — never quest items.
        //
        // Vanilla splits the mob's table three ways: non-quest -> normal, quest item the
        // killer needs -> visible, quest item it does not need -> still dropped but hidden
        // from it. All three are dropped; only the *rendering* differs. We drop none of
        // them, for two reasons:
        //
        // 1. A bot has no quests, so needQuestItem() is always false and every quest row
        //    lands in the "otherQuest" bucket — items it can never use, that pile up in its
        //    inventory or rot on the floor. Vanilla only tolerates this because a real
        //    player progresses through the quest; a bot never does.
        // 2. The drops are owner-protected to the bot (killDropType 0/1), so a quest item
        //    spawned by a bot kill would sit untouchable for the 15s owner window and, worse,
        //    render for everyone: vanilla's spawnDrop carries the questid into MapItem and
        //    gates the drop packet on chr.needQuestItem(questid, itemId), but spawnDrop is
        //    private, there is no public spawnItemDrop overload taking a questid, and MapItem
        //    has no setter for it — so our quest items would carry questid 0, which
        //    needQuestItem treats as "needed by everyone", making them visible map-wide.
        //    Skipping the group sidesteps that host-API limitation instead of working around
        //    it. A player who wants the quest item kills the mob; a bot kill is not a
        //    quest-progression event.
        final List<MonsterDropEntry> normal = new ArrayList<>();
        final ItemInformationProvider ii = ItemInformationProvider.getInstance();
        if (lootEntry != null) {
            for (MonsterDropEntry mde : lootEntry) {
                if (!ii.isQuestItem(mde.itemId)) {
                    normal.add(mde);
                }
            }
        }

        // Global drops only fire when the mob's own table has a real (non-meso) item,
        // matching MobLootEntry.run()'s hasItemDrop gate.
        boolean hasItemDrop = false;
        for (MonsterDropEntry e : normal) {
            if (e.itemId != 0) {
                hasItemDrop = true;
                break;
            }
        }

        // One fan-out counter shared across every group, so loot spreads out instead of stacking.
        final int[] index = {1};
        dropEntryGroup(bot, mob, normal, chRate, mesoRate, dropType, mobX, mobY, index);
        if (hasItemDrop) {
            dropGlobalGroup(bot, mob, globalEntry, dropType, mobX, mobY, index);
        }
    }

    /* Rolls one MonsterDropEntry list (the mob's non-quest rows) at chRate. */
    private static void dropEntryGroup(Character bot, Monster mob, List<MonsterDropEntry> entries,
                                       float chRate, float mesoRate, byte dropType,
                                       int mobX, int mobY, int[] index) {
        if (entries.isEmpty()) {
            return;
        }
        MapleMap map = bot.getMap();
        ItemInformationProvider ii = ItemInformationProvider.getInstance();

        Collections.shuffle(entries);
        for (MonsterDropEntry de : entries) {
            int dropChance = (int) Math.min((float) de.chance * chRate * bot.getCardRate(de.itemId), Integer.MAX_VALUE);
            if (Randomizer.nextInt(999999) >= dropChance) {
                continue;
            }
            if (de.itemId == 0) { // meso
                int mesos = rollAmount(de.Minimum, de.Maximum);
                if (mesos <= 0) {
                    continue;
                }
                mesos = Math.max(1, (int) (mesos * mesoRate));   // vanilla floatToInt truncates
                map.spawnMesoDrop(mesos, spreadPos(mobX, mobY, dropType, index), mob, bot, false, dropType);
            } else {
                map.spawnItemDrop(mob, bot, toItem(ii, de.itemId, de.Minimum, de.Maximum),
                        spreadPos(mobX, mobY, dropType, index), dropType, false);
            }
        }
    }

    /* Global (continent-wide) drops: chance only, no chRate weighting, no quest split. */
    private static void dropGlobalGroup(Character bot, Monster mob, List<MonsterGlobalDropEntry> entries,
                                        byte dropType, int mobX, int mobY, int[] index) {
        if (entries.isEmpty()) {
            return;
        }
        MapleMap map = bot.getMap();
        ItemInformationProvider ii = ItemInformationProvider.getInstance();

        List<MonsterGlobalDropEntry> shuffled = new ArrayList<>(entries); // cached/shared list: shuffle a copy
        Collections.shuffle(shuffled);
        for (MonsterGlobalDropEntry de : shuffled) {
            if (Randomizer.nextInt(999999) >= de.chance) {
                continue;
            }
            if (de.itemId != 0) {
                map.spawnItemDrop(mob, bot, toItem(ii, de.itemId, de.Minimum, de.Maximum),
                        spreadPos(mobX, mobY, dropType, index), dropType, false);
            }
        }
    }

    /*
     * The index-based horizontal fan-out (0, +25, -25, +50, -50 ... px). Explosive-reward
     * mobs (droptype 3) spread at 40px instead of 25px, matching both vanilla branches in
     * dropItemsFromMonsterOnMap / dropGlobalItemsFromMonsterOnMap.
     */
    private static Point spreadPos(int mobX, int mobY, byte dropType, int[] index) {
        int step = (dropType == 3) ? 40 : 25;
        int d = index[0]++;
        return new Point(mobX + ((d % 2 == 0) ? (step * ((d + 1) / 2)) : -(step * (d / 2))), mobY);
    }

    private static Item toItem(ItemInformationProvider ii, int itemId, int min, int max) {
        if (ItemConstants.getInventoryType(itemId) == InventoryType.EQUIP) {
            return ii.randomizeStats((Equip) ii.getEquipById(itemId));
        }
        return new Item(itemId, (short) 0, quantityRoll(min, max));
    }

    /*
     * Vanilla's amount roll: random in [Minimum, Maximum) only when Maximum != 1 AND
     * Maximum > Minimum; otherwise the fixed value Maximum.
     *
     * Do NOT collapse this to a plain "min + nextInt(max - min)": for the very common
     * Minimum=0 / Maximum=1 row (a single coin, a single potion) that returns 0, and the
     * caller then skips the drop entirely - the loot silently disappears. Vanilla takes
     * the Maximum branch there and drops 1.
     */
    private static int rollAmount(int min, int max) {
        return (max != 1 && max > min) ? Randomizer.nextInt(max - min) + min : max;
    }

    /* Same roll, narrowed to the short quantity Item wants. */
    private static short quantityRoll(int min, int max) {
        return (short) Math.max(1, rollAmount(min, max));
    }
}
