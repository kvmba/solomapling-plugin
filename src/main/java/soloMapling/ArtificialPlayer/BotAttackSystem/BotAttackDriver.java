package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.WeaponType;
import org.gms.constants.skills.Brawler;
import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.Hermit;
import org.gms.constants.skills.Pirate;
import org.gms.constants.skills.Warrior;
import org.gms.net.server.world.Party;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/*
 * Targeting and route-dispatch model adapted from GreenCatMS bot combat. Credit: NutNNut.
 * Bot attack driver. Resolves the bot's attacks from its class + weapon (BotAttackConfig),
 * then each tick picks the AoE skill when 2+ mobs are in reach else the
 * single-target one, turns for the selected skill, rolls fixed per-line damage, and strikes via the
 * profile's route (melee / ranged / magic). Re-attacks are throttled per bot via
 * nextAttackByBot; clearBot() releases a despawned bot's timer. botAttack() is
 * cooldown-gated; forceAttack() ignores it for the !bot attack GM test.
 */
public final class BotAttackDriver {

    // botId -> absolute epoch-ms before which this bot may not swing again.
    private static final Map<Integer, Long> nextAttackByBot = new ConcurrentHashMap<>();

    // Full-map ultimates (Dragon Roar / Genesis / Blizzard / Meteor Shower) clear the entire map in
    // one cast, so a grinding bot shouldn't fire one every swing. On top of the normal per-swing
    // cooldown they carry this much longer, separate cooldown; while it's cooling, AUTO keeps mobbing
    // with the class's sustained AoE (Crusher / Shining Ray / Ice Strike / Explosion) instead of
    // dropping to single-target. ~25s lets a bot use its ultimate roughly twice a minute.
    // botId -> absolute epoch-ms before which this bot's full-map ultimate is unavailable.
    private static final long FULL_MAP_ULTIMATE_COOLDOWN_MS = 25_000;
    private static final Map<Integer, Long> nextUltimateByBot = new ConcurrentHashMap<>();

    // Candidate pre-filter radius (px); the per-profile reach box is the hard gate.
    private static final int SEEK_RANGE = 700;
    private static final double SEEK_RANGE_SQ = (double) SEEK_RANGE * SEEK_RANGE;

    // Reused type filter for the mob scans (read-only in getMapObjectsInRange), so the target
    // search does not allocate a fresh List on every attack tick.
    private static final List<MapObjectType> MONSTER_TYPES = List.of(MapObjectType.MONSTER);

    // A forward (non-surround) attack still reaches a hair behind the bot so a mob right on top
    // of it counts; mobs clearly behind are excluded (e.g. a crossbow won't fire backwards).
    private static final int BACK_MARGIN = 25;
    // Bosses are large and multi-bodied - Zakum's arms sit well above the bot's foothold - so
    // their part positions are tested against a vertically padded copy of the reach box. The pad
    // is the boss body's own height above its foothold (WZ bbox), capped here: Zakum's arms
    // stack up to ~409px above the shared spawn point, and the cap keeps a corrupt bbox from
    // making the whole column "reach". A small boss-flagged mob (Monster Carnival's arena mobs
    // carry boss=1 at 61-83px tall) gets a pad of its own size, not the legacy full 300 - a
    // blanket pad there voided the arc rule entirely (dy - 300 went negative, so dx=0 passed).
    private static final int BOSS_Y_PAD_CAP = 300;
    // Two horizontal extents count as "centred on the bot" (a surround attack) when they match
    // within this slack (px).
    private static final int SYMMETRY_SLACK = 24;

    // The shot's arc. The reach box is a flat rectangle with no slope sense at all, so its corners
    // describe absurd angles: a mob straight overhead (dx=0, dy=150) counted as "in reach" and the
    // bot fired into the platform/floor between them (the report). Allowed vertical gap per
    // horizontal gap follows a 20-degree arc: a projectile or single-target spell only reaches a body
    // on its own row or a row barely above/below it. Melee keeps its box and ledge rule; AoE spells
    // may legitimately come straight down (Meteor Shower, Heal) and remain exempt.
    //
    // Note this is deliberately MUCH stricter than the host's own player-side check, which is a
    // squared-distance radius (AbstractDealDamageHandler distanceToDetect) and lets a player hit a
    // body straight overhead. Bots are decorative; a flat shot into a ceiling reads as broken, and
    // a bot that cannot reach gets a firing ledge instead (BotAttackDriver.firingPositions).
    private static final double ARC_SLOPE = Math.tan(Math.toRadians(20)); // |dy| <= |dx| * ARC_SLOPE

    // Cleric Heal (2301002) restores HP and damages nearby undead in the same cast.
    private static final BotAttackProfile HEAL_PROFILE = BotAttackProfile.magicAoe(Cleric.HEAL, 1);

    /*
     * A slot whose attack skill requires the bot's attack-enabler aura (变身 gates Shockwave /
     * 碎石乱击, 超级变身 gates 毁灭炮(金手指) / 潜龙出渊, the 海盗船 gates the ship guns; single
     * source: BotAuraState.enablerFor) resolves to null while that exact aura is down - an
     * untransformed bot simply does not have the skill right now. Null means "this slot is
     * unavailable this attempt"; the AUTO fallbacks and the forced-choice existence checks above
     * turn that into the aura-free attack or an honest miss report.
     */
    private static BotAttackProfile gateProfile(Character bot, BotAttackProfile profile, WeaponType weapon) {
        if (profile == null || !BotAuraState.isAttackEnablerSkill(profile.skillFor(weapon))) {
            return profile;
        }
        int enabler = BotAuraState.enablerSkillFor(bot, profile.skillFor(weapon));
        return (enabler != 0 && BotAuraState.isMorphedAs(bot, enabler)) ? profile : null;
    }

    private BotAttackDriver() {}

    /* hit means the swing was accepted; a pending swing has not applied its rolled damage yet. */
    public record AttackResult(boolean hit, String monsterName, int damage, boolean killed, String reason,
                               boolean pending) {
        static AttackResult hit(String name, int dmg, boolean killed) {
            return new AttackResult(true, name, dmg, killed, null, false);
        }
        static AttackResult pending(String name, int dmg) {
            return new AttackResult(true, name, dmg, false, null, true);
        }
        static AttackResult miss(String reason) {
            return new AttackResult(false, null, 0, false, reason, false);
        }
    }

    /* AUTO smart-picks; HEAL can cast without a monster; SINGLE/AOE/ULTIMATE force one slot. */
    public enum Choice { AUTO, HEAL, SINGLE, AOE, ULTIMATE }

    /*
     * Cooldown-gated combat action: try priority Heal first, then pick an attack for the mobs in reach.
     */
    public static AttackResult botAttack(Character bot) {
        return attack(bot, false, Choice.AUTO);
    }

    /** Try Heal for the bot or a nearby party member, even outside combat. */
    public static boolean tryPriorityHeal(Character bot) {
        return attack(bot, false, Choice.HEAL).hit();
    }

    /* Force the SINGLE-target attack now, ignoring cooldown (backs !bot attack <id>). */
    public static AttackResult forceSingle(Character bot) {
        return attack(bot, true, Choice.SINGLE);
    }

    /* Force the sustained AoE attack now, ignoring cooldown (backs !bot attackaoe <id>). */
    public static AttackResult forceAoe(Character bot) {
        return attack(bot, true, Choice.AOE);
    }

    /* Force the full-map ultimate now, ignoring both cooldowns (backs !bot attackult <id>). */
    public static AttackResult forceUltimate(Character bot) {
        return attack(bot, true, Choice.ULTIMATE);
    }

    /* Release a despawned bot's cooldown timers so the maps don't grow unbounded. */
    public static void clearBot(int botId) {
        nextAttackByBot.remove(botId);
        nextUltimateByBot.remove(botId);
        BotMesoBomb.clearBot(botId); // release the Pickpocket bag register + detonation cooldown
        BotShadowMeso.clearBot(botId); // release the Shadow Meso throw cooldown
        BotGroundMists.clearBot(botId); // release the Poison Mist recast timer
        BotShadowWeb.clearBot(botId); // release the Shadow Web recast timer
    }

    /*
     * The epoch-ms before which this bot's swing cooldown still holds (now if it is up). Exposed for
     * the grind engage beat's swing-first ordering: the beat needs to know whether an attack would
     * land before spending the beat on a pre-swing adjust. Read-only seam, not a behavior gate.
     */
    public static long nextAttackEpochMs(int botId) {
        return nextAttackByBot.getOrDefault(botId, 0L);
    }

    /*
     * The bot's effective forward attack reach in px (its single-target profile's reach, else its AoE's).
     * Roaming callers use this to approach only to within striking distance instead of always closing to
     * melee range - so a ranged/magic bot stops and attacks from afar. 0 if it has no configured attack.
     */
    public static int attackReachX(Character bot) {
        BotAttackProfile p = primaryProfile(bot);
        return p != null ? p.reachX : 0;
    }

    /* The bot's effective vertical attack reach in px; pairs with attackReachX for approach gating. */
    public static int attackReachY(Character bot) {
        BotAttackProfile p = primaryProfile(bot);
        return p != null ? p.reachY : 0;
    }

    public static boolean isProjectile(Character bot) {
        BotAttackProfile p = primaryProfile(bot);
        return p != null && p.route != BotAttackProfile.Route.CLOSE;
    }

    /*
     * The shot's arc: the vertical gap between the SHOOTER'S ROW and the mob's FOOTHOLD may not
     * exceed the horizontal one times ARC_SLOPE (20 degrees). The mob parameter is
     * accepted for signature symmetry with the box's boss pad but the arc deliberately reads NO
     * pad: the foothold point IS the body's closest edge when shooter and mob sit on different
     * platforms, so any pad here would let a short boss-flagged mob (Monster Carnival's 61-83px
     * arena mobs on 66-91px shelf gaps) erase most of the gap and admit a nearly vertical shot.
     * Zakum is NOT harmed: its arms and body share the altar foothold with the shooter standing
     * beside them (dy≈0), and the reach BOX (not the arc) carries their body-extent pad.
     * Public because the grind layer resolves "is this kit arc-limited" once per episode and
     * then asks this per mob (BotAttackConfig.resolve is too costly per candidate), and the
     * Hermit's Shadow Meso coin (same package) reads it too - one rule for every projectile.
     */
    public static boolean withinRangedArc(Point from, Point target, Monster mob) {
        int dy = Math.abs(target.y - from.y);
        return dy <= Math.abs(target.x - from.x) * ARC_SLOPE;
    }

    /*
     * How far a boss's body extends above the foothold its position names: the WZ bbox's upward
     * span, capped at BOSS_Y_PAD_CAP. Zakum's eight arms and body all spawn at ONE point (the
     * altar reactor's foothold), so the arms' 80..409px of stacked body is what a bot beside the
     * altar must be credited for; a small boss-flagged mob gets its own (much smaller) height.
     * Non-bosses pad 0. A boss whose WZ row ships neither bbox nor frame size pads 0 - the arc
     * then judges its position pixel alone, the same as any normal mob.
     */
    private static int bossYPad(Monster mob) {
        if (mob == null || !mob.isBoss()) {
            return 0;
        }
        MonsterStats stats = mob.getStats();
        int height = stats.hasBbox() ? -stats.getBboxMinY() : stats.getImgheight();
        return Math.max(0, Math.min(BOSS_Y_PAD_CAP, height));
    }

    /*
     * Whether this bot's primary attack is arc-limited (see withinRangedArc). Launched projectiles
     * and single-target magic share the limit; melee keeps its box/ledge rule and magic AoE
     * (Meteor Shower, Heal) stays exempt. Callers that gate "in range" per mob resolve this once
     * and pair it with withinRangedArc.
     */
    public static boolean isArcLimited(Character bot) {
        BotAttackProfile p = primaryProfile(bot);
        return p != null && isArcLimited(p);
    }

    private static boolean isArcLimited(BotAttackProfile profile) {
        return profile.route == BotAttackProfile.Route.RANGED
                || (profile.route == BotAttackProfile.Route.MAGIC && profile.numAttacked == 1);
    }

    /** Whether the current AUTO selection includes this mob, ignoring the per-swing cooldown. */
    public static boolean canReach(Character bot, Monster mob) {
        if (bot == null || mob == null || bot.getMap() == null || GCMovement.isClimbing(bot)) return false;
        BotDebuffState status = BotDebuffState.of(bot);
        if (status != null && status.blocksAttack()) return false;
        WeaponType weapon = BotAttack.resolveEquippedWeaponType(bot);
        BotAttackConfig.JobAttacks attacks = BotAttackConfig.resolve(bot.getJob(), weapon, bot.getLevel());
        AttackSelection selection = selectAttack(bot, weapon,
                gateProfile(bot, attacks.single(), weapon), gateProfile(bot, attacks.aoe(), weapon),
                gateProfile(bot, attacks.ultimate(), weapon), Choice.AUTO, System.currentTimeMillis());
        return selection != null && selection.targets().contains(mob);
    }

    /**
     * Valid shooter coordinates for the sustained projectile, or null when this bot has none.
     *
     * <p>THROWN PROJECTILES ONLY. The quests that put a body on a shelf with no inbound edge -
     * LPQ stage 7's three Ratz (2040042.js: "You need ranged personnel here") and stage 9's
     * altar - ask for 弓/弩/镖/子弹. A cast is rendered through the magic packet and is
     * not that role: giving it this same remote firing ledge made mages snipe across the whole
     * room, so the search now answers only for Route.RANGED.
     *
     * <p>This is a spatial PREFILTER, not the exact rule. The legal shooter coordinates form a
     * wedge (see withinRangedArc), and no rectangle expresses one: the box also contains points
     * whose shot would be too steep.
     * The caller therefore applies the wedge per candidate point (PqActions.findFiringPosition).
     *
     * <p>The box covers the bot's own side of the target only, so walking to the ledge never
     * crosses it. Its edges invert the reach box's inclusive top/left and exclusive bottom/right;
     * a boss's body widens only this box, never the arc.
     */
    public static Rectangle firingPositions(Character bot, Monster mob) {
        WeaponType weapon = BotAttack.resolveEquippedWeaponType(bot);
        BotAttackProfile profile = gateProfile(bot, primaryProfile(bot), weapon);
        if (profile == null || profile.route != BotAttackProfile.Route.RANGED) return null;
        Point target = mob.getPosition();
        int reachY = profile.reachY + bossYPad(mob);
        Point pos = bot.getPosition();
        boolean leftSide = pos == null || pos.x <= target.x;
        int left = leftSide ? target.x - profile.reachX + 1 : target.x + 1;
        int width = profile.reachX - (leftSide ? 1 : 0);
        return new Rectangle(left, target.y - reachY + 1, width, 2 * reachY);
    }

    private static BotAttackProfile primaryProfile(Character bot) {
        if (bot == null) {
            return null;
        }
        WeaponType weapon = BotAttack.resolveEquippedWeaponType(bot);
        BotAttackConfig.JobAttacks atks = BotAttackConfig.resolve(bot.getJob(), weapon, bot.getLevel());
        if (atks.single() != null) {
            return atks.single();
        }
        return atks.aoe() != null ? atks.aoe() : atks.ultimate();
    }

    /* True if this bot's class has any configured AoE swing (sustained or ultimate) - roaming callers use
     * it to decide whether to step into the middle of a mob pack before firing (the AoE-reposition flourish). */
    public static boolean hasAoeAttack(Character bot) {
        if (bot == null) {
            return false;
        }
        WeaponType weapon = BotAttack.resolveEquippedWeaponType(bot);
        BotAttackConfig.JobAttacks atks = BotAttackConfig.resolve(bot.getJob(), weapon, bot.getLevel());
        return atks.aoe() != null || atks.ultimate() != null;
    }

    private static AttackResult attack(Character bot, boolean force, Choice choice) {
        MapleMap map = bot == null ? null : bot.getMap();
        if (map == null) {
            return AttackResult.miss("bot or map is null");
        }
        if (choice == Choice.HEAL && !canUseHeal(bot)) {
            return AttackResult.miss("no need for Heal");
        }
        if (GCMovement.isClimbing(bot)) {
            return AttackResult.miss("climbing");
        }
        // A mob debuff can disarm the bot: STUN/SEDUCE pin it entirely and SEAL blocks skills, so no
        // swing fires. Forced attacks (the !bot attack GM test) bypass this so a dev can still probe a
        // debuffed bot; organic swings (botAttack) honour it.
        BotDebuffState status = BotDebuffState.of(bot);
        if (!force && status != null && status.blocksAttack()) {
            return AttackResult.miss("debuffed: cannot attack");
        }
        int botId = bot.getId();
        long now = System.currentTimeMillis();
        Long previousAttackAt = nextAttackByBot.get(botId);
        if (!force && previousAttackAt != null && now < previousAttackAt) {
            return AttackResult.miss("on cooldown");
        }
        if (!force && GCMovement.isAttacking(bot)) {
            return AttackResult.miss("attack animation");
        }

        if ((choice == Choice.HEAL || (choice == Choice.AUTO && canUseHeal(bot))) && needsPriorityHeal(bot, map)) {
            choice = Choice.HEAL;
        } else if (choice == Choice.HEAL) {
            return AttackResult.miss("no need for Heal");
        }

        WeaponType weapon = BotAttack.resolveEquippedWeaponType(bot);
        BotAttackConfig.JobAttacks atks = BotAttackConfig.resolve(bot.getJob(), weapon, bot.getLevel());
        // Every slot is gated up front, BEFORE the forced-slot existence checks: a skill that
        // requires the 变身 morph / 海盗船 resolves to null while that exact aura is down (a real
        // client refuses it untransformed, and a plain 变身 does not license a 超级变身 skill), so
        // AUTO, `!bot attack` and `!bot attackaoe` all read one consistent picture of "which
        // attacks does this bot have RIGHT NOW". The forced-choice checks below turn a null slot
        // into an honest miss report instead of an illegal cast.
        BotAttackProfile single = gateProfile(bot, atks.single(), weapon);
        BotAttackProfile aoe = gateProfile(bot, atks.aoe(), weapon);
        BotAttackProfile ultimate = gateProfile(bot, atks.ultimate(), weapon); // throttled full-map nuke, or null

        // Forced slots must exist; AUTO needs at least one configured attack.
        if (choice == Choice.SINGLE && single == null) {
            return AttackResult.miss(bot.getJob() + " has no single-target attack"
                    + (atks.single() != null ? " (requires its 变身/海盗船 aura)" : ""));
        }
        if (choice == Choice.AOE && aoe == null) {
            return AttackResult.miss(bot.getJob() + " has no AoE attack"
                    + (atks.aoe() != null ? " (requires its 变身/海盗船 aura)" : ""));
        }
        if (choice == Choice.ULTIMATE && ultimate == null) {
            return AttackResult.miss(bot.getJob() + " has no ultimate attack"
                    + (atks.ultimate() != null ? " (requires its 变身/海盗船 aura)" : ""));
        }
        if (choice != Choice.HEAL && single == null && aoe == null && ultimate == null) {
            return AttackResult.miss("no attack for job " + bot.getJob() + " / weapon " + weapon);
        }

        AttackSelection selection = selectAttack(bot, weapon, single, aoe, ultimate, choice, now);
        if (selection == null) {
            return AttackResult.miss("no targetable mobs within " + SEEK_RANGE + "px (none, or all on a separate ledge)");
        }
        BotAttackProfile profile = selection.profile();
        boolean facingLeft = selection.facingLeft();
        if (choice != Choice.HEAL) {
            face(bot, facingLeft);
        }
        List<Monster> targets = selection.targets();
        if (targets.isEmpty() && choice != Choice.HEAL) {
            return AttackResult.miss(profile == HEAL_PROFILE ? "no undead in heal range"
                    : reachDiagnostic(bot, profile, weapon, facingLeft));
        }

        // The 独行客 bank-and-spend beat: enough own Pickpocket bags inside Money Explosion's WZ
        // box (with a mob in the blast) turns this swing into the bomb. AUTO only - forced GM
        // choices keep probing the regular slots. On a null result nothing was spent, so the
        // regular swing below runs as if this call never happened.
        if (choice == Choice.AUTO) {
            BotMesoBomb.Blast blast = BotMesoBomb.tryDetonate(bot, facingLeft);
            if (blast != null) {
                return AttackResult.hit(targets.get(0).getName(), blast.totalDamage(), blast.killed());
            }
            // The Hermit's coin throw: money in the wallet and a mob inside the skill's WZ box
            // turns this swing into Shadow Meso (host-ranged mirrored, projectile 0). AUTO only -
            // forced GM choices keep probing the regular slots.
            BotMesoBomb.Blast coins = BotShadowMeso.tryThrow(bot, weapon, facingLeft);
            if (coins != null) {
                return AttackResult.hit(targets.get(0).getName(), coins.totalDamage(), coins.killed());
            }
            // The learned mists: a bot that spent SP on the cloud/web casts it on this beat -
            // the host's own Mist pipeline (poison scheduler) / the web's monster status. AUTO
            // only; forced GM choices keep probing the regular slots.
            BotMesoBomb.Blast mist = BotGroundMists.tryCast(bot, facingLeft);
            if (mist != null) {
                return AttackResult.hit(targets.get(0).getName(), mist.totalDamage(), mist.killed());
            }
            BotMesoBomb.Blast web = BotShadowWeb.tryCast(bot, facingLeft);
            if (web != null) {
                return AttackResult.hit(targets.get(0).getName(), web.totalDamage(), web.killed());
            }
        }

        int facingMask = facingLeft ? BotAttackData.FACING_LEFT_MASK : BotAttackData.FACING_RIGHT_MASK;
        int skillId = profile.skillFor(weapon); // sword/axe & spear/pole-arm forms resolve here
        int bodyActionId = BotAttackData.actionFor(skillId, weapon); // skill's own keyframe if it overrides, else weapon's

        // Roll the profile's lines independently per mob; sum a total for the GM report.
        // Shadow Partner mirrors each throw, so the client draws double the stars - match the packet.
        // The line COUNT is the skill's own WZ attack count at the level this bot holds it, so a
        // level-40 Bandit draws a partly-leveled Savage Blow and not the authored ceiling.
        // Per line we roll against the class's WZ crit passive: a crit bumps the damage and is
        // encoded NEGATIVE in the packet (BotAttackData.encodeCritLine) so the viewer renders a yellow
        // crit and the mob recoils harder. We sum the real magnitude for the report; BotAttackEffects
        // decodes the lines back before applying HP.
        int linesPerMob = shadowDoubled(bot, profile.linesFor(bot.getLevel(), weapon));
        // WEAKEN halves-ish the bot's output; DARKNESS makes the whole swing whiff (every line 0, so
        // the viewer renders a MISS). Both are null-safe no-ops when the bot has no debuffs.
        double outFactor = status != null ? status.outFactor() : 1.0;
        boolean whiff = status != null && status.whiffs();
        Map<Monster, List<Integer>> hits = new LinkedHashMap<>();
        int reported = 0;
        for (Monster mob : targets) {
            List<Integer> lines = new ArrayList<>(linesPerMob);
            for (int i = 0; i < linesPerMob; i++) {
                if (whiff) {
                    lines.add(0); // MISS row - no damage applied downstream
                    continue;
                }
                int dmg = profile.rollDamage(bot.getLevel(), bot.getJob(), weapon);
                if (outFactor < 1.0) {
                    dmg = (int) Math.max(1, Math.round(dmg * outFactor));
                }
                if (BotAttackConfig.rollsCrit(bot.getJob(), bot.getLevel())) {
                    dmg = (int) Math.round(dmg * BotAttackConfig.CRIT_MULTIPLIER);
                    lines.add(BotAttackData.encodeCritLine(dmg)); // negative -> client shows a crit
                } else {
                    lines.add(dmg);
                }
                reported += dmg;
            }
            hits.put(mob, lines);
        }

        // A follow-up may only roll against targets whose main hit has already arrived.
        int jobId = bot.getJob().getId();
        int jobFamily = jobId / 100;
        int followUpSkill = !whiff && weapon != null && (jobFamily == 1 || jobFamily == 3)
                ? BotFinalAttack.skillIdFor(jobId, weapon) : 0;
        Consumer<Map<Monster, List<Integer>>> onLanded = followUpSkill == 0 ? null
                : landed -> tryFinalAttack(bot, profile, weapon, followUpSkill, bodyActionId, facingMask, landed.keySet());
        // The recovery and combat ticks can both choose a cast. Claim the shared cooldown before broadcasting.
        long cooldownUntil = System.currentTimeMillis() + profile.cooldownMs;
        if (!force) {
            boolean claimed = previousAttackAt == null
                    ? nextAttackByBot.putIfAbsent(botId, cooldownUntil) == null
                    : nextAttackByBot.replace(botId, previousAttackAt, cooldownUntil);
            if (!claimed) return AttackResult.miss("on cooldown");
        }
        BotAttackEffects.StrikeResult result = switch (profile.route) {
            case CLOSE  -> BotAttackEffects.meleeStrike(bot, hits, skillId, profile.skillLevel,
                    bodyActionId, facingMask, profile.speed, profile.hitDelayMs, onLanded);
            case RANGED -> BotAttackEffects.rangedStrike(bot, hits, skillId, profile.skillLevel,
                    BotAttackData.projectileFor(weapon, bot), bodyActionId, facingMask,
                    BotAttackData.speedFor(weapon, profile.speed), profile.hitDelayMs, onLanded);
            case MAGIC  -> BotAttackEffects.magicStrike(bot, hits, skillId, profile.skillLevel,
                    bodyActionId, facingMask, profile.speed, profile.hitDelayMs);
        };
        if (result == BotAttackEffects.StrikeResult.REJECTED) {
            if (!force) nextAttackByBot.remove(botId, cooldownUntil);
            return AttackResult.miss("attack rejected by movement state");
        }

        // The Fire/Ice Demon rider: the host's damage handler rolls the attack effect's own
        // monster statuses per hit mob after a landed swing (AbstractDealDamageHandler's
        // getMonsterStati branch - chance roll, then applyStatus with the effect's duration).
        // Poison + Freeze ride the POISON/ICE_DEMON effect exactly as they do for a player;
        // bosses are refused by applyStatus's own gate.
        if (!whiff) {
            BotDemonRider.apply(bot, skillId, hits);
        }

        if (force) nextAttackByBot.put(botId, cooldownUntil);
        if (selection.ultimate()) { // firing the throttled full-map nuke starts its long cooldown
            nextUltimateByBot.put(botId, now + FULL_MAP_ULTIMATE_COOLDOWN_MS);
        }
        String label = targets.isEmpty() ? "Heal" : targets.size() > 1
                ? targets.size() + " mobs (nearest '" + targets.get(0).getName() + "')"
                : targets.get(0).getName();
        return result == BotAttackEffects.StrikeResult.PENDING ? AttackResult.pending(label, reported)
                : AttackResult.hit(label, reported, result == BotAttackEffects.StrikeResult.KILLED);
    }

    private static void tryFinalAttack(Character bot, BotAttackProfile profile, WeaponType weapon, int skillId,
                                       int bodyActionId, int facingMask, Iterable<Monster> landed) {
        MapleMap map = bot.getMap();
        if (map == null || !bot.isAlive()) return;

        // This attack has not been broadcast yet. The target may have left reach during the main hit.
        Point position = bot.getPosition();
        Rectangle box = reachBox(position, profile, weapon, facingMask == BotAttackData.FACING_LEFT_MASK);
        for (Monster mob : landed) {
            if (inReach(bot, position, box, profile, mob) && map.getMapObject(mob.getObjectId()) == mob
                    && PqActions.huntFilterAdmits(bot, mob)) {
                BotFinalAttack.maybeTrigger(bot, skillId, bodyActionId, facingMask, mob);
                return;
            }
        }
    }

    private record AttackSelection(BotAttackProfile profile, List<Monster> targets,
                                   boolean facingLeft, boolean ultimate) {}

    // Shared by the actual swing and the chase's hold/progress check. Cooldowns prevent a
    // swing, not a firing position; aura gates, facing, AUTO profile and target cap are identical.
    private static AttackSelection selectAttack(Character bot, WeaponType weapon,
                                                 BotAttackProfile single, BotAttackProfile aoe,
                                                 BotAttackProfile ultimate, Choice choice, long now) {
        BotAttackProfile primary = switch (choice) {
            case SINGLE -> single;
            case AOE -> aoe;
            case ULTIMATE -> ultimate;
            case HEAL -> HEAL_PROFILE;
            case AUTO -> single != null ? single : (aoe != null ? aoe : ultimate);
        };
        if (primary == null) return null;
        Point botPos = bot.getPosition();
        if (botPos == null) return null;
        MapleMap map = bot.getMap();
        // Recovery still runs offscreen, where the grind loop accounts for combat arithmetically.
        if (choice == Choice.HEAL && !GCMovement.isMapObserved(map)) {
            return new AttackSelection(primary, List.of(), bot.isFacingLeft(), false);
        }
        List<MapObject> candidates = map.getMapObjectsInRange(botPos, SEEK_RANGE_SQ, MONSTER_TYPES);
        if (choice == Choice.HEAL) {
            boolean facingLeft = bot.isFacingLeft();
            List<Monster> undead = undeadOnly(mobsInReach(bot, botPos, candidates, primary, weapon, facingLeft));
            return new AttackSelection(primary, cap(undead, primary.numAttacked), facingLeft, false);
        }
        Monster nearest = nearestMob(bot, botPos, candidates, primary, weapon);
        if (nearest == null) return null;
        boolean targetOnLeft = nearest.getPosition().x < botPos.x;
        boolean facingLeft = targetOnLeft;
        BotAttackProfile profile = primary;
        List<Monster> targets = null;
        if (choice == Choice.AUTO) {
            if (isClericVsUndead(bot, nearest)) {
                profile = HEAL_PROFILE;
            } else {
                boolean ultReady = ultimate != null && now >= nextUltimateByBot.getOrDefault(bot.getId(), 0L);
                BotAttackProfile pack = ultReady ? ultimate : aoe;
                if (pack != null) {
                    int packSkill = pack.skillFor(weapon);
                    boolean packFacingLeft = targetOnLeft != attacksBehind(packSkill);
                    List<Monster> packTargets = mobsInReach(bot, botPos, candidates, pack, weapon, packFacingLeft);
                    // The closest single target can be on the other side of a reachable pirate pack.
                    if (packTargets.size() < 2 && isPirateMeleeAoe(packSkill)) {
                        packFacingLeft = !packFacingLeft;
                        packTargets = mobsInReach(bot, botPos, candidates, pack, weapon, packFacingLeft);
                    }
                    if (packTargets.size() >= 2) {
                        profile = pack;
                        facingLeft = packFacingLeft;
                        targets = packTargets;
                    }
                }
            }
            if (!BotComboOrb.finisherReady(bot) && BotComboOrb.isFinisher(profile.skillFor(weapon))) {
                profile = profile.numAttacked > 1 ? BotAttackProfile.meleeAoe(Warrior.SLASH_BLAST, 1)
                        : BotAttackProfile.melee(Warrior.POWER_STRIKE, 1);
                targets = null; // the replacement skill can have a different WZ box
            }
        }
        if (targets == null) {
            facingLeft = targetOnLeft != attacksBehind(profile.skillFor(weapon));
            targets = mobsInReach(bot, botPos, candidates, profile, weapon, facingLeft);
        }
        if (profile == HEAL_PROFILE) targets = undeadOnly(targets);
        return new AttackSelection(profile, cap(targets, profile.numAttacked), facingLeft, profile == ultimate);
    }

    private static boolean isPirateMeleeAoe(int skillId) {
        return attacksBehind(skillId) || skillId == Pirate.SOMERSAULT_KICK;
    }

    private static boolean attacksBehind(int skillId) {
        return skillId == Brawler.BACK_SPIN_BLOW;
    }

    /*
     * Double the damage lines while Shadow Partner is up, so the packet's line count matches the
     * mirrored shadow the client draws (Lucky Seven 2->4, Avenger 1->2, Triple Throw 3->6). Gated
     * on the buff being configured for the job (bot self-buffs are only shown, never registered,
     * so getBuffedValue is always null here). Only the claw line carries Shadow Partner.
     */
    private static int shadowDoubled(Character bot, int baseLines) {
        // 影子伙伴 is a 3rd-job skill (level 70+): a bot carrying the Hermit job below that has not
        // unlocked it, so it must not get the doubled line count (which also inflates the damage).
        return BotBuffConfig.buffsFor(bot.getJob(), bot.getLevel()).contains(Hermit.SHADOW_PARTNER)
                ? baseLines * 2 : baseLines;
    }

    private static boolean canUseHeal(Character bot) {
        Job job = bot.getJob();
        return job != null && job.isA(Job.CLERIC) && bot.getHp() > 0
                && bot.getLevel() >= BotSkillLevelGate.minLevelForSkill(Cleric.HEAL);
    }

    private static boolean needsPriorityHeal(Character bot, MapleMap map) {
        boolean casterNeedsHeal = hasLowHp(bot);
        Party party = bot.getParty();
        if (!casterNeedsHeal && party == null) return false;

        StatEffect heal = BotDamageModel.effectFor(Cleric.HEAL, bot.getLevel());
        if (heal == null || heal.getHp() <= 0 || map.getMapObject(bot.getId()) != bot) return false;
        if (casterNeedsHeal) return true;

        for (Character target : BotBuffEffects.healTargets(bot, map, heal, party)) {
            if (hasLowHp(target)) return true;
        }
        return false;
    }

    private static boolean hasLowHp(Character character) {
        int hp = character.getHp();
        return hp > 0 && 4L * hp < 3L * character.getCurrentMaxHp();
    }

    // A cleric-line bot (Cleric/Priest/Bishop) whose nearest target is undead: cast Heal-as-damage instead
    // of the normal bolt. Undead is a per-mob WZ flag reached via getStats() (there is no Monster.isUndead).
    private static boolean isClericVsUndead(Character bot, Monster nearest) {
        return nearest != null && bot.getJob() != null && bot.getJob().isA(Job.CLERIC)
                && nearest.getStats() != null && nearest.getStats().isUndead();
    }

    // Keep only the undead mobs — Heal damages undead but would otherwise "heal" a living mob in the box.
    private static List<Monster> undeadOnly(List<Monster> mobs) {
        List<Monster> out = new ArrayList<>(mobs.size());
        for (Monster m : mobs) {
            if (m.getStats() != null && m.getStats().isUndead()) {
                out.add(m);
            }
        }
        return out;
    }

    /* Alive mobs inside the attack's reach box, nearest first. */
    private static List<Monster> mobsInReach(Character bot, Point botPos, List<MapObject> candidates,
                                             BotAttackProfile profile, WeaponType weapon, boolean facingLeft) {
        List<Monster> found = new ArrayList<>();
        Rectangle box = reachBox(botPos, profile, weapon, facingLeft);
        for (MapObject mo : candidates) {
            Monster m = (Monster) mo;
            if (PqActions.huntFilterAdmits(bot, m) && inReach(bot, botPos, box, profile, m)) {
                found.add(m);
            }
        }
        found.sort((a, b) -> Double.compare(botPos.distanceSq(a.getPosition()), botPos.distanceSq(b.getPosition())));
        return found;
    }

    /*
     * The single-mob half of mobsInReach: the full reach rule for ONE candidate, so "is that mob
     * inside my swing" costs a box test instead of a scan + sort + list. Both callers go through
     * this one implementation - a gate that treats "in reach" as progress must never disagree with
     * the swing that lands.
     */
    private static boolean inReach(Character bot, Point botPos, Rectangle box, BotAttackProfile profile, Monster m) {
        if (botPos == null || m == null || !m.isAlive()) {
            return false;
        }
        Point mp = m.getPosition();
        if (mp == null) {
            return false;
        }
        // Bosses are big and multi-bodied: test their part positions against a vertically
        // padded box so e.g. Zakum's elevated arms still register as in-reach. The pad is the
        // boss's own height above its foothold (bossYPad), not a blanket constant - a blanket
        // pad swallowed whole shelf gaps on arenas whose small mobs carry the boss flag.
        int pad = bossYPad(m);
        Rectangle test = pad > 0
                ? new Rectangle(box.x, box.y - pad, box.width, box.height + 2 * pad)
                : box;
        // The reach box is a flat rectangle with no terrain sense, so a tall box would let the bot
        // hit a mob standing on a separate platform overhead/below. Drop melee mobs on a different
        // ledge than the bot (bosses exempt, and ranged/magic are exempt by route - see
        // onAttackableSurface). Cheap (peek-only) and only run for box-passing mobs.
        return test.contains(mp) && onAttackableSurface(bot.getMap(), botPos, m, profile.route)
                && (!isArcLimited(profile) || withinRangedArc(botPos, mp, m));
    }

    /*
     * The attack's effective hit rectangle in map coordinates.
     *
     * Melee uses the skill's real WZ range box when it defines one (correct per-skill size, and the
     * surround-vs-forward shape baked into the game data), otherwise the profile's reach defaults.
     *
     * Ranged and magic attacks are projectiles: the skill's WZ rectangle is only the animation/effect
     * box, not the throw/cast distance - for Lucky Seven and Magic Claw it's authored melee-tight, so a
     * bot using it would only land hits point-blank. For those routes we use the profile's ranged reach
     * so hit detection matches the real attack distance.
     *
     * Forward attacks are clipped to the bot's facing side; surround attacks (a box centred on the
     * character - mage AoE, Dragon Roar, Heaven's Hammer) keep both sides.
     */
    private static Rectangle reachBox(Character bot, BotAttackProfile profile, WeaponType weapon, boolean facingLeft) {
        return reachBox(bot.getPosition(), profile, weapon, facingLeft);
    }

    private static Rectangle reachBox(Point p, BotAttackProfile profile, WeaponType weapon, boolean facingLeft) {
        int skillId = profile.skillFor(weapon);
        boolean rearAttack = attacksBehind(skillId);
        Rectangle wz = wzBox(skillId, profile.skillLevel, p, facingLeft);
        if (wz != null && isPirateMeleeAoe(skillId)) {
            // Keep Backspin's rear box and include the WZ edges: both skills end at foothold y=0,
            // which Rectangle.contains would otherwise exclude for mobs standing level with the bot.
            return new Rectangle(wz.x, wz.y, wz.width + 1, wz.height + 1);
        }

        Rectangle box = (wz != null)
                ? wz
                : new Rectangle(p.x - profile.reachX, p.y - profile.reachY, profile.reachX * 2, profile.reachY * 2);

        // A surround attack's box extends comparably to both sides of the bot. Ranged is never surround
        // (a thrown star is one-directional); centred magic AoE can be.
        boolean surround = wz != null
                && profile.route != BotAttackProfile.Route.RANGED
                && isCentred(box, p.x);

        // Projectiles (ranged/magic): swap the animation-sized WZ box for the profile's true reach so the
        // attack lands at its real distance. Keep the surround shape for centred magic AoE, forward lane otherwise.
        if (profile.route == BotAttackProfile.Route.RANGED || profile.route == BotAttackProfile.Route.MAGIC) {
            box = new Rectangle(p.x - profile.reachX, p.y - profile.reachY,
                    profile.reachX * 2, profile.reachY * 2);
        }

        if (!surround) {
            box = clipForward(box, p.x, facingLeft != rearAttack);
        }
        return box;
    }

    /* The skill's WZ attack rectangle anchored at the bot and flipped for facing, or null. */
    private static Rectangle wzBox(int skillId, int skillLevel, Point from, boolean facingLeft) {
        if (skillId == 0) {
            return null;
        }
        Skill skill = SkillFactory.getSkill(skillId);
        if (skill == null) {
            return null;
        }
        StatEffect eff = skill.getEffect(Math.max(1, skillLevel));
        return (eff != null) ? eff.getAttackBox(from, facingLeft) : null;
    }

    /* True when the box extends comparably to both sides of the bot (a surround attack). */
    private static boolean isCentred(Rectangle box, int botX) {
        int left = botX - box.x;
        int right = (box.x + box.width) - botX;
        return left > 0 && right > 0 && Math.abs(left - right) <= SYMMETRY_SLACK;
    }

    /* Clip a box to the bot's facing side, keeping a small back margin for adjacency. */
    private static Rectangle clipForward(Rectangle box, int botX, boolean facingLeft) {
        if (facingLeft) {
            int right = Math.min(box.x + box.width, botX + BACK_MARGIN);
            return new Rectangle(box.x, box.y, Math.max(0, right - box.x), box.height);
        }
        int left = Math.max(box.x, botX - BACK_MARGIN);
        return new Rectangle(left, box.y, Math.max(0, (box.x + box.width) - left), box.height);
    }

    /*
     * Face in the direction chosen for this swing. GCMovement-driven bots must use GCMovement.face: that
     * sets the authoritative facingDir and broadcasts the turn, so the bot stays pointed at the mob
     * instead of snapping back to its travel facing the instant the swing ends. The legacy stance-flip
     * only set Character.stance, which GCMovement re-derives from facingDir and overwrites every tick -
     * so a mob behind the bot got a one-frame swing then an immediate revert. Bots not under dynamic
     * control (e.g. the GM TestAttackBot) fall back to that legacy flip.
     */
    private static void face(Character bot, boolean facingLeft) {
        if (GCMovement.isEnabled(bot)) {
            GCMovement.face(bot, facingLeft);
        } else if (facingLeft) {
            MovementCommands.microTurnAroundToLeft(bot);
        } else {
            MovementCommands.microTurnAroundToRight(bot);
        }
    }

    /* The closest live mob within the seek radius (any direction), or null. */
    private static Monster nearestMob(Character bot, Point botPos, List<MapObject> candidates,
                                      BotAttackProfile profile, WeaponType weapon) {
        Monster nearest = null;
        Monster nearestInReach = null;
        double bestSq = Double.MAX_VALUE;
        double bestReachSq = Double.MAX_VALUE;
        boolean rearAttack = attacksBehind(profile.skillFor(weapon));
        Rectangle leftBox = reachBox(botPos, profile, weapon, true);
        Rectangle rightBox = reachBox(botPos, profile, weapon, false);
        for (MapObject mo : candidates) {
            Monster m = (Monster) mo;
            Point mobPos = m.getPosition();
            if (!m.isAlive() || mobPos == null) {
                continue;
            }
            // Content whose room mixes both sides' summons (Monster Carnival) restricts which
            // monsters this bot may hit; the swing must obey the same filter as the chase, or the
            // bot would earn points off its own teammates' monsters.
            if (!PqActions.huntFilterAdmits(bot, m)) {
                continue;
            }
            double dsq = botPos.distanceSq(mobPos);
            boolean facingLeft = (mobPos.x < botPos.x) != rearAttack;
            if (dsq < bestReachSq && inReach(bot, botPos, facingLeft ? leftBox : rightBox, profile, m)) {
                bestReachSq = dsq;
                nearestInReach = m;
            }
            // The diagnostic fallback still obeys the route's surface rule. Once an actual
            // shot is found no fallback can win, so do not repeat its ledge probes.
            if (nearestInReach == null && dsq < bestSq && onAttackableSurface(bot.getMap(), botPos, m, profile.route)) {
                bestSq = dsq;
                nearest = m;
            }
        }
        return nearestInReach != null ? nearestInReach : nearest;
    }

    /*
     * A mob on a surface the bot can actually strike: not standing on a separate walkable ledge
     * above or below the bot. Bosses are exempt - large, multi-bodied, with parts on their own
     * footholds (and already handled by the padded reach box). Degrades to "true" (no filtering)
     * when the map's nav graph isn't baked, so it never silently blanks a bot's targets.
     *
     * <p>PROJECTILES ARE NOT LEDGE-BOUND. A bow, a claw throw or a spell crosses a gap that no
     * foothold chain bridges - that is exactly how Ludi PQ's stage 7 is meant to be played (the
     * room's three Ratz stand on shelves that only a fall from above enters, and 2040042.js says
     * so: "You need ranged personnel here"). Applying the melee ledge test to a ranged/magic
     * attack made the bot refuse every one of those targets, which is the opposite of the frame.
     * So the ranged routes keep only the reach-box test (a projectile still has a finite range)
     * and skip the ledge test; melee keeps both.
     */
    private static boolean onAttackableSurface(MapleMap map, Point botPos, Monster m,
                                               BotAttackProfile.Route route) {
        if (m.isBoss()) {
            return true;
        }
        if (route == BotAttackProfile.Route.RANGED || route == BotAttackProfile.Route.MAGIC) {
            return true; // a projectile crosses the gap the ledge test would reject
        }
        Point mp = m.getPosition();
        return mp == null || !GCMovement.onDifferentLedge(map, botPos.x, botPos.y, mp.x, mp.y);
    }

    /* First max of a nearest-first list (the whole list if it's already small enough). */
    private static List<Monster> cap(List<Monster> mobs, int max) {
        return mobs.size() <= max ? mobs : new ArrayList<>(mobs.subList(0, max));
    }

    /*
     * Human-readable hint for the GM command when nothing was in reach: where the nearest mob
     * sits relative to the bot and the reach box it fell outside. Only walked on the miss path.
     */
    private static String reachDiagnostic(Character bot, BotAttackProfile profile, WeaponType weapon, boolean facingLeft) {
        Point botPos = bot.getPosition();
        Monster nearest = botPos == null ? null : nearestMob(bot, botPos,
                bot.getMap().getMapObjectsInRange(botPos, SEEK_RANGE_SQ, MONSTER_TYPES), profile, weapon);
        if (nearest == null) {
            return "no targetable mobs within " + SEEK_RANGE + "px (none, or all on a separate ledge)";
        }
        Rectangle box = reachBox(bot, profile, weapon, facingLeft);
        Point np = nearest.getPosition();
        String where = isArcLimited(profile)
                && !withinRangedArc(botPos, np, nearest)
                ? " outside the shot's arc (too steep: |dy| > |dx| * " + ARC_SLOPE + ")"
                : " outside reach x[" + box.x + ".." + (box.x + box.width) + "] y[" + box.y + ".." + (box.y + box.height) + "]";
        return "nearest '" + nearest.getName() + "' at dx=" + (np.x - botPos.x) + " dy=" + (np.y - botPos.y)
                + where + " facing " + (facingLeft ? "left" : "right");
    }
}
