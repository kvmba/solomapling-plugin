package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.inventory.WeaponType;
import org.gms.constants.id.ItemId;
import org.gms.constants.skills.Bandit;
import org.gms.constants.skills.Bishop;
import org.gms.constants.skills.Brawler;
import org.gms.constants.skills.Buccaneer;
import org.gms.constants.skills.ChiefBandit;
import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.Corsair;
import org.gms.constants.skills.DragonKnight;
import org.gms.constants.skills.FPArchMage;
import org.gms.constants.skills.FPMage;
import org.gms.constants.skills.FPWizard;
import org.gms.constants.skills.Hermit;
import org.gms.constants.skills.Hero;
import org.gms.constants.skills.ILArchMage;
import org.gms.constants.skills.ILMage;
import org.gms.constants.skills.Marauder;
import org.gms.constants.skills.Outlaw;
import org.gms.constants.skills.Paladin;
import org.gms.constants.skills.Pirate;
import org.gms.constants.skills.Priest;
import org.gms.constants.skills.Rogue;
import org.gms.constants.skills.Shadower;
import org.gms.provider.Data;
import org.gms.provider.DataProviderFactory;
import org.gms.provider.DataTool;
import org.gms.provider.wz.WZFiles;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/*
 * Body-action ids extracted verbatim from GreenCatMS (BotAttackDataProvider.BODY_ACTION_ID_OVERRIDES). Credit: NutNNut.
 * Body-action ids for bot attacks - the attack packet's "direction" byte (the pose other
 * clients render). Gotcha: an id is the client's fixed internal enum value, not the action's
 * ordinal in the WZ file; the two agree only up to idx 23, so anything above that must use the
 * canonical enum value (copied from the proven GreenCatMS reference). Most skills use the weapon
 * default; special poses live in SKILL_ACTION.
 */
public final class BotAttackData {

    private BotAttackData() {}

    /* Facing mask for the close-range-attack stance byte. */
    public static final int FACING_RIGHT_MASK = 0x00;
    public static final int FACING_LEFT_MASK  = 0x80;

    /* Default attack speed for a cosmetic swing. v83 range is 2-9 (lower = faster). */
    public static final int DEFAULT_ATTACK_SPEED = 4;

    /* A gun (the pirate's bullet) fires at speed 5 - the value a real v83 client puts in the
     * RANGED_ATTACK speed byte (live capture). Every other weapon keeps the profile default. */
    static final int GUN_ATTACK_SPEED = 5;

    /* The speed byte for a weapon: a gun overrides to GUN_ATTACK_SPEED, everything else uses the
     * caller's default (profile speed, or DEFAULT_ATTACK_SPEED for a cosmetic swing). */
    public static int speedFor(WeaponType weaponType, int fallback) {
        return weaponType == WeaponType.GUN ? GUN_ATTACK_SPEED : fallback;
    }

    private static final int SWING_O1 = 5, SWING_O2 = 6, SWING_O3 = 7;   // 1H swing
    private static final int SWING_T1 = 9, SWING_T2 = 10, SWING_T3 = 11; // 2H swing
    private static final int SWING_P1 = 13, STAB_T1 = 19;                // polearm
    private static final int STAB_O1 = 16, STAB_O2 = 17;                 // 1H stab
    private static final int SHOOT_1 = 22, SHOOT_2 = 23;                 // bow draw / crossbow fire
    private static final int SHOT = 93;                                  // gun fire ("shot", the gunner's own pose)
    private static final int CLAW_1 = 24, CLAW_2 = 25, CLAW_3 = 26;      // claw throw
    private static final int WAND_1 = 28, WAND_2 = 29;                   // wand/staff cast
    // The attack direction byte carries the raw client action code (docs/client/actions.md),
    // not the position of that action in Character.wz/00002000.img or a movement stance.
    private static final int SAVAGE = 55;                               // "savage" dagger combo (Savage Blow)
    private static final int ALERT_2 = 41;                              // "alert2" (Heal)
    private static final int ALERT_3 = 42;                              // "alert3" roar (Dragon Roar)
    private static final int MAGIC_1 = 49, MAGIC_2 = 50, MAGIC_3 = 51;  // "magicN" 3rd-job spell casts
    private static final int BURSTER_2 = 54;                            // "burster2" spear thrust combo (Crusher lv16+)
    private static final int AVENGER = 56;                             // "avenger" claw arc throw
    private static final int PRONE2 = 58;                              // "prone2" Money Explosion pose (pinned between avenger=56 and assassination=59 on the client's action enum)
    // ----- 4th-job skill poses (canonical enum, from the reference map) -----
    private static final int ALERT_5 = 44;                             // "alert5" (Boomerang Step)
    private static final int ASSASSINATION = 59;                       // "assassination" (Assassinate)
    private static final int BRANDISH_1 = 63;                          // "brandish1" (Brandish)
    private static final int SANCTUARY = 65;                           // "sanctuary" (Heaven's Hammer)
    private static final int METEOR = 66;                              // "meteor" (Meteor Shower)
    private static final int PARALYZE = 67;                            // "paralyze" (Paralyze)
    private static final int BLIZZARD = 68;                            // "blizzard" (Blizzard)
    private static final int GENESIS = 69;                             // "genesis" (Genesis)
    private static final int BLAST = 71;                               // "blast" (Paladin Blast)
    private static final int CHAIN_LIGHTNING = 75;                     // "chainlightning" (Chain Lightning)

    // ----- Pirate poses (canonical v83 enum, from the client's action table) -----
    private static final int STRAIGHT = 79;                            // "straight" (Flash Fist / basic brawl punch)
    private static final int SOMERSAULT = 78;                          // "somersault" (Somersault Kick)
    private static final int DOUBLEFIRE = 86;                          // "doublefire" (Double Shot, 1st-job gun)
    private static final int TRIPLEFIRE = 87;                          // "triplefire" (Burst Fire / Triple Fire)
    private static final int BACKSPIN = 81;                            // "backspin" (Backspin Blow)
    private static final int DOUBLEUPPER = 84;                         // "doubleupper" (Double Uppercut)
    private static final int SCREW = 83;                               // "screw" (Corkscrew Blow)
    private static final int EBURSTER = 80;                            // "eburster" (Energy Blast)
    private static final int EDRAIN = 90;                              // "edrain" (Energy Drain)
    private static final int SHOCKWAVE_P = 157;                        // "shockwave" (Shockwave)
    private static final int FIST = 97;                                // "fist" (Barrage)
    private static final int DEMOLITION_P = 158;                       // "demolition" (Demolition)
    private static final int DRAGONSTRIKE = 85;                        // "dragonstrike" (Dragon Strike)
    private static final int EORB = 82;                                // "eorb" (Energy Orb)
    private static final int SNATCH = 159;                             // "snatch" (Snatch)
    private static final int FLAMEBURNER = 95;                         // "fireburner" (Flame Thrower)
    private static final int COOLINGEFFECT = 96;                       // "coolingeffect" (Ice Splitter)
    private static final int HOMING = 100;                             // "homing" (Homing Beacon)
    private static final int RAPIDFIRE = 99;                           // "rapidfire" (Rapid Fire)
    private static final int CANNON = 109;                             // "cannon" (Battleship Cannon)
    private static final int TORPEDO = 110;                            // "torpedo" (Battleship Torpedo)

    private static final int[] DEFAULT_1H_VARIANTS = {STAB_O1, STAB_O2, SWING_O1, SWING_O2, SWING_O3};
    private static final int[] HEAVY_2H_VARIANTS   = {STAB_O1, STAB_O2, SWING_T1, SWING_T2, SWING_T3};
    private static final int[] POLEARM_VARIANTS    = {SWING_P1, STAB_T1};
    private static final int[] WAND_VARIANTS       = {WAND_1, WAND_2};
    private static final int[] CLAW_VARIANTS       = {CLAW_1, CLAW_2, CLAW_3};
    // Bow and crossbow are NOT interchangeable: shoot1 is the bow draw, shoot2 the crossbow.
    // A shared {shoot1, shoot2} pool made each weapon fire the wrong pose ~half the time.
    private static final int[] BOW_VARIANTS        = {SHOOT_1};
    private static final int[] CROSSBOW_VARIANTS   = {SHOOT_2};
    // A gun shoots with "shot" (93) - the gunner's own fire pose, which is what the real
    // client sends in the RANGED_ATTACK direction byte (verified from a live v83 capture:
    // a no-skill gun swing carries 0x5D = 93; Double Shot carries 0x56 = 86, its Skill.wz
    // action). "shot" is a body action, not a node on the weapon img, but the direction byte
    // is resolved through the client's internal action enum - NOT the weapon img's keyframe
    // list - so 93 is correct. A gunslinger's single-target Invisible Shot has no action node
    // in Skill.wz, so it and a no-skill gun swing both land here; everything else is an
    // explicit SKILL_ACTION entry. (shootF = 27 does NOT exist as a gun fire action and
    // renders neither the shot pose nor a bullet.)
    private static final int[] GUN_VARIANTS        = {SHOT};

    // Skills whose character keyframe differs from the weapon default, taken from each
    // skill's Skill.wz "action" node. A skill not listed uses its weapon's swing/cast/shoot
    // action. Extend this as more skills with special animations are confirmed against WZ.
    private static final Map<Integer, Integer> SKILL_ACTION = Map.ofEntries(
            Map.entry(Rogue.DOUBLE_STAB,             STAB_O1),   // 4001334 -> "stabO1" (dagger stab, not a random swing)
            Map.entry(FPWizard.FIRE_ARROW,           SHOOT_1),   // 2101004 -> "shoot1" (arrow draw, not a wand cast)
            Map.entry(Cleric.HEAL,                   ALERT_2),   // 2301002 -> "alert2"
            Map.entry(Cleric.HOLY_ARROW,             SHOOT_1),   // 2301005 -> "shoot1"
            Map.entry(Bandit.SAVAGE_BLOW,            SAVAGE),    // 4201005 -> "savage" (dagger combo, not a normal stab)
            // ----- 3rd-job skills audited 2026-06-22 (action node read from Skill.wz) -----
            Map.entry(Hermit.AVENGER,                AVENGER),   // 4111005 -> "avenger" (claw arc throw)
            Map.entry(ChiefBandit.MESO_EXPLOSION,    PRONE2),    // 4211006 -> "prone2" (Money Explosion fuse pose)
            Map.entry(FPMage.EXPLOSION,              MAGIC_3),   // 2111002 -> "magic3" (F/P AoE cast)
            Map.entry(ILMage.ICE_STRIKE,             MAGIC_2),   // 2211002 -> "magic2" (I/L AoE cast)
            Map.entry(ILMage.THUNDER_SPEAR,          MAGIC_1),   // 2211003 -> "magic1" (I/L single cast)
            Map.entry(Priest.SHINING_RAY,            MAGIC_2),   // 2311004 -> "magic2" (Priest AoE cast)
            Map.entry(DragonKnight.DRAGON_ROAR,      ALERT_3),   // 1311006 -> "alert3" (roar pose)
            Map.entry(FPMage.POISON_MIST,            ALERT_3),   // 2111003 -> "alert3" (the mist's roar-like cast, from its Skill.wz action node)
            Map.entry(Hermit.SHADOW_WEB,             SWING_O1),  // 4111003 -> "swingO1" (the web's claw swing, from its Skill.wz action node)
            Map.entry(DragonKnight.SPEAR_CRUSHER,    BURSTER_2), // 1311001 -> "burster2" (spear thrust combo, lv16+)
            Map.entry(DragonKnight.POLE_ARM_CRUSHER, BURSTER_2), // 1311002 -> "burster2"
            // ----- 4th-job skills audited 2026-06-22c -----
            Map.entry(Hero.BRANDISH,                 BRANDISH_1),    // 1121008 -> "brandish1"
            Map.entry(Paladin.BLAST,                 BLAST),         // 1221009 -> "blast"
            Map.entry(Paladin.HEAVENS_HAMMER,        SANCTUARY),     // 1221011 -> "sanctuary"
            Map.entry(FPArchMage.PARALYZE,           PARALYZE),      // 2121006 -> "paralyze"
            Map.entry(FPArchMage.METEOR_SHOWER,      METEOR),        // 2121007 -> "meteor"
            Map.entry(ILArchMage.CHAIN_LIGHTNING,    CHAIN_LIGHTNING), // 2221006 -> "chainlightning"
            Map.entry(ILArchMage.BLIZZARD,           BLIZZARD),      // 2221007 -> "blizzard"
            Map.entry(Bishop.ANGEL_RAY,              SHOOT_1),       // 2321007 -> "shoot1" (holy bolt draw, like Holy Arrow)
            Map.entry(Bishop.GENESIS,                GENESIS),       // 2321008 -> "genesis"
            Map.entry(Shadower.ASSASSINATE,          ASSASSINATION), // 4221001 -> "assassination"
            Map.entry(Shadower.BOOMERANG_STEP,       ALERT_5),       // 4221007 -> "alert5"
            // Big Bang (2121001/2221001) has no action node -> wand default (+ charge int, see magicChargeFor)
            // ----- Pirate skills (action node read from Skill.wz; canonical v83 pose codes) -----
            // Brawler / buccaneer line (knuckle, melee)
            Map.entry(Pirate.FLASH_FIST,             STRAIGHT),        // 5001001 -> "straight"
            Map.entry(Pirate.SOMERSAULT_KICK,        SOMERSAULT),      // 5001002 -> "somersault"
            Map.entry(Brawler.BACK_SPIN_BLOW,        BACKSPIN),        // 5101002 -> "backspin"
            Map.entry(Brawler.DOUBLE_UPPERCUT,       DOUBLEUPPER),     // 5101003 -> "doubleupper"
            Map.entry(Brawler.CORKSCREW_BLOW,        SCREW),           // 5101004 -> "screw"
            Map.entry(Marauder.ENERGY_BLAST,         EBURSTER),        // 5111002 -> "eburster"
            Map.entry(Marauder.ENERGY_DRAIN,         EDRAIN),          // 5111004 -> "edrain"
            Map.entry(Marauder.SHOCKWAVE,            SHOCKWAVE_P),     // 5111006 -> "shockwave"
            Map.entry(Buccaneer.BARRAGE,             FIST),            // 5121007 -> "fist"
            Map.entry(Buccaneer.DEMOLITION,          DEMOLITION_P),    // 5121004 -> "demolition"
            Map.entry(Buccaneer.DRAGON_STRIKE,       DRAGONSTRIKE),    // 5121001 -> "dragonstrike"
            Map.entry(Buccaneer.ENERGY_ORB,          EORB),            // 5121002 -> "eorb"
            Map.entry(Buccaneer.SNATCH,              SNATCH),          // 5121005 -> "snatch"
            // Gunslinger / corsair line (gun, ranged)
            Map.entry(Pirate.DOUBLE_SHOT,            DOUBLEFIRE),      // 5001003 -> "doublefire"
            Map.entry(Outlaw.BURST_FIRE,             TRIPLEFIRE),      // 5210000 -> "triplefire" (3-round burst)
            Map.entry(Outlaw.FLAME_THROWER,          FLAMEBURNER),     // 5211004 -> "fireburner"
            Map.entry(Outlaw.ICE_SPLITTER,           COOLINGEFFECT),   // 5211005 -> "coolingeffect"
            Map.entry(Outlaw.HOMING_BEACON,          HOMING),          // 5211006 -> "homing"
            Map.entry(Corsair.RAPID_FIRE,            RAPIDFIRE),       // 5221004 -> "rapidfire"
            Map.entry(Corsair.BATTLESHIP_CANNON,     CANNON),          // 5221007 -> "cannon"
            Map.entry(Corsair.BATTLESHIP_TORPEDO,    TORPEDO)          // 5221008 -> "torpedo"
    );

    /* The body action for a skill on a weapon: the skill's own keyframe if it overrides, else the weapon default. */
    public static int actionFor(int skillId, WeaponType weaponType) {
        Integer override = SKILL_ACTION.get(skillId);
        return override != null ? override : randomActionFor(weaponType);
    }

    private static final int ACTION_PADDING_MS = 200;

    /** Hold for the transmitted body action's raw WZ frame duration plus 200 ms. */
    public static int animationDurationMs(int bodyActionId) {
        return AnimationDurations.MS[bodyActionId] + ACTION_PADDING_MS;
    }

    // Keep the unbuffed schedule. Scale the whole boosted swing (including its movement hold)
    // with the WZ timing factor: at tier 2 an action takes 12/16 of its original time.
    static int attackTimeMs(int ms, int baseSpeed, int speed) {
        return speed < baseSpeed ? Math.ceilDiv(ms * (10 + speed), 16) : ms;
    }

    static int animationDurationMs(int bodyActionId, int speed) {
        return attackTimeMs(animationDurationMs(bodyActionId), DEFAULT_ATTACK_SPEED, speed);
    }

    /** Buff packets carry the skill id, not a body action byte. Effect frames are only particles. */
    static int stationaryCastMs(int skillId) {
        return AnimationDurations.CASTS_BY_JOB.computeIfAbsent(skillId / 10000, AnimationDurations::loadCasts)
                .getOrDefault(skillId, 0);
    }

    private static final class AnimationDurations {
        private record BodyAction(int ms, boolean stationary) {}

        private static final Map<String, BodyAction> BODY = loadBody();
        private static final int[] MS = load();
        private static final Map<Integer, Map<Integer, Integer>> CASTS_BY_JOB = new ConcurrentHashMap<>();

        private static Map<String, BodyAction> loadBody() {
            Data body = DataProviderFactory.getDataProvider(WZFiles.CHARACTER).getData("00002000.img");
            if (body == null) throw new IllegalStateException("Missing Character.wz/00002000.img");
            Map<String, BodyAction> actions = new HashMap<>();
            for (Data action : body) {
                int ms = 0;
                boolean stationary = !movementPose(action.getName());
                for (Data frame : action) {
                    ms += Math.abs(DataTool.getInt("delay", frame, 100));
                    // Aliases matter: alert2 uses alert frames, combatStep uses walk2.
                    if (movementPose(DataTool.getString("action", frame, ""))) stationary = false;
                }
                actions.put(action.getName(), new BodyAction(ms, stationary));
            }
            return actions;
        }

        private static boolean movementPose(String name) {
            return switch (name) {
                case "walk1", "walk2", "jump", "fly", "ladder", "rope" -> true;
                default -> false;
            };
        }

        // Skill.getAction() omits boosters and does not expose the pose. Parse each job file once.
        private static Map<Integer, Integer> loadCasts(int job) {
            String file = (job < 10 ? "00" : job < 100 ? "0" : "") + job + ".img";
            Data root = DataProviderFactory.getDataProvider(WZFiles.SKILL).getData(file);
            if (root == null) return Map.of();
            Map<Integer, Integer> holds = new HashMap<>();
            for (Data skill : root.getChildByPath("skill")) {
                String name = DataTool.getString("action/0", skill, null);
                if (name == null) name = DataTool.getString("prepare/action", skill, null);
                BodyAction action = BODY.get(name);
                if (action != null && action.stationary()) {
                    holds.put(Integer.parseInt(skill.getName()), action.ms() + ACTION_PADDING_MS);
                }
            }
            return holds;
        }

        private static int[] load() {
            int[] durations = new int[160];
            for (int id = 0; id < durations.length; id++) {
                String name = switch (id) {
                    case SWING_O1, CLAW_1, WAND_1 -> "swingO1";
                    case SWING_O2, CLAW_2 -> "swingO2";
                    case SWING_O3, CLAW_3, WAND_2 -> "swingO3";
                    case SWING_T1 -> "swingT1";
                    case SWING_T2 -> "swingT2";
                    case SWING_T3 -> "swingT3";
                    case SWING_P1 -> "swingP1";
                    case STAB_T1 -> "stabT1";
                    case STAB_O1 -> "stabO1";
                    case STAB_O2 -> "stabO2";
                    case SHOOT_1 -> "shoot1";
                    case SHOOT_2 -> "shoot2";
                    case SHOT -> "shot";
                    case SAVAGE -> "savage";
                    case ALERT_2 -> "alert2";
                    case ALERT_3 -> "alert3";
                    case MAGIC_1 -> "magic1";
                    case MAGIC_2 -> "magic2";
                    case MAGIC_3 -> "magic3";
                    case BURSTER_2 -> "burster2";
                    case AVENGER -> "avenger";
                    case PRONE2 -> "prone2";
                    case ALERT_5 -> "alert5";
                    case ASSASSINATION -> "assassination";
                    case BRANDISH_1 -> "brandish1";
                    case SANCTUARY -> "sanctuary";
                    case METEOR -> "meteor";
                    case PARALYZE -> "paralyze";
                    case CHAIN_LIGHTNING -> "chainlightning";
                    case BLIZZARD -> "blizzard";
                    case GENESIS -> "genesis";
                    case BLAST -> "blast";
                    case STRAIGHT -> "straight";
                    case SOMERSAULT -> "somersault";
                    case DOUBLEFIRE -> "doublefire";
                    case TRIPLEFIRE -> "triplefire";
                    case BACKSPIN -> "backspin";
                    case DOUBLEUPPER -> "doubleupper";
                    case SCREW -> "screw";
                    case EBURSTER -> "eburster";
                    case EDRAIN -> "edrain";
                    case SHOCKWAVE_P -> "shockwave";
                    case FIST -> "fist";
                    case DEMOLITION_P -> "demolition";
                    case DRAGONSTRIKE -> "dragonstrike";
                    case EORB -> "eorb";
                    case SNATCH -> "snatch";
                    case FLAMEBURNER -> "fireburner";
                    case COOLINGEFFECT -> "coolingeffect";
                    case HOMING -> "homing";
                    case RAPIDFIRE -> "rapidfire";
                    case CANNON -> "cannon";
                    case TORPEDO -> "torpedo";
                    default -> null;
                };
                if (name == null) continue;
                BodyAction action = BODY.get(name);
                if (action == null) throw new IllegalStateException("Missing body action " + name);
                durations[id] = action.ms();
            }
            return durations;
        }
    }

    // Big Bang (F/P, I/L, Bishop) is a keydown CHARGE skill: its MAGIC_ATTACK packet carries a
    // trailing charge int that the viewer's client reads back (see MagicDamageHandler / the
    // parser's BIG_BANG branch). Sending charge = -1 omits those 4 bytes, the client over-reads,
    // and CRASHES - this was the 4th-job crash. Full keydown is ~1080 ms; send that for a full ball.
    private static final int BIG_BANG_CHARGE = 1080;
    private static final Set<Integer> CHARGE_MAGIC_SKILLS =
            Set.of(FPArchMage.BIG_BANG, ILArchMage.BIG_BANG, Bishop.BIG_BANG);

    /* The charge int a magic attack must carry (only Big Bang needs one), or -1 for every other skill. */
    public static int magicChargeFor(int skillId) {
        return CHARGE_MAGIC_SKILLS.contains(skillId) ? BIG_BANG_CHARGE : -1;
    }

    // Critical-hit display encoding. v83 has no crit flag in the attack packet: a damage line is
    // marked crit by NEGATING it, and the viewer's client renders a negative line as a yellow crit
    // (and shoves the mob back harder, since knockback keys off the displayed hit). The engine does
    // exactly this in AbstractDealDamageHandler.parseDamage and decodes it back before applying HP -
    // we mirror both sides so bot crits look identical and HP still subtracts the real amount.
    public static int encodeCritLine(int rawDamage) {
        return rawDamage | Integer.MIN_VALUE;
    }

    /* Real magnitude of a packet damage line: crit lines arrive negative-encoded, normal lines pass through. */
    public static int decodeDamageLine(int line) {
        return line & Integer.MAX_VALUE;
    }

    /** A basic close-range swing, not the shooting default of a ranged weapon. */
    public static int meleeActionFor(WeaponType weaponType) {
        return switch (weaponType) {
            // handgun (77) reuses shot's firing frames, not a melee swing.
            case BOW, CROSSBOW, GUN -> SWING_T1;
            case null, default -> randomActionFor(weaponType);
        };
    }

    /* Random body-action id appropriate for the given weapon class. */
    public static int randomActionFor(WeaponType weaponType) {
        int[] variants = variantsFor(weaponType);
        return variants[ThreadLocalRandom.current().nextInt(variants.length)];
    }

    // Standard v83 ammo ids (no named ItemId constant for arrows).
    private static final int ARROW_FOR_BOW = 2060000;
    private static final int ARROW_FOR_CROSSBOW = 2061000;

    /* The flying projectile a RANGED route renders for this weapon, or 0 if it needs none. */
    public static int projectileFor(WeaponType weaponType) {
        if (weaponType == null) {
            return 0;
        }
        return switch (weaponType) {
            case BOW      -> ARROW_FOR_BOW;
            case CROSSBOW -> ARROW_FOR_CROSSBOW;
            case CLAW     -> ItemId.SUBI_THROWING_STARS;
            case GUN      -> ItemId.BULLET;
            default       -> 0;
        };
    }

    /* Like projectileFor(weapon) but, for a claw bot, returns the level-appropriate star the bot chose
     * at creation (ThrowingStarSelector), and for a gun bot the level-appropriate bullet tier
     * (GunBulletSelector). Both fall back to the plain weapon default when there is no better id.
     * Bow/dagger are unaffected. */
    public static int projectileFor(WeaponType weaponType, Character bot) {
        if (weaponType == WeaponType.CLAW) {
            int chosen = ThrowingStarSelector.chosenStar(bot);
            if (chosen > 0) {
                return chosen;
            }
        }
        if (weaponType == WeaponType.GUN && bot != null) {
            return GunBulletSelector.forLevel(bot.getLevel());
        }
        return projectileFor(weaponType);
    }

    /*
     * True when a warrior's skill should use its alternate weapon form: axe/blunt (the
     * GENERAL* classes) and pole-arms take the alt id; swords and spears take the default.
     */
    public static boolean usesAltWarriorVariant(WeaponType weaponType) {
        if (weaponType == null) {
            return false;
        }
        return switch (weaponType) {
            case GENERAL1H_SWING, GENERAL1H_STAB, GENERAL2H_SWING, GENERAL2H_STAB,
                 POLE_ARM_SWING, POLE_ARM_STAB -> true;
            default -> false;
        };
    }

    private static int[] variantsFor(WeaponType weaponType) {
        if (weaponType == null) {
            return DEFAULT_1H_VARIANTS;
        }
        return switch (weaponType) {
            case SWORD2H, GENERAL2H_SWING, GENERAL2H_STAB               -> HEAVY_2H_VARIANTS;
            case SPEAR_SWING, SPEAR_STAB, POLE_ARM_SWING, POLE_ARM_STAB -> POLEARM_VARIANTS;
            case WAND, STAFF                                            -> WAND_VARIANTS;
            case CLAW                                                   -> CLAW_VARIANTS;
            case BOW                                                    -> BOW_VARIANTS;      // shoot1 (bow draw)
            case CROSSBOW                                               -> CROSSBOW_VARIANTS; // shoot2 (crossbow)
            case GUN                                                    -> GUN_VARIANTS;      // shot (gun fire)
            default                                                     -> DEFAULT_1H_VARIANTS; // 1H/dagger/knuckle/unarmed
        };
    }
}
