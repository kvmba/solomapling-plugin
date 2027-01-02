package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.BuffStat;
import org.gms.client.Character;
import org.gms.client.Mount;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.constants.id.ItemId;
import org.gms.constants.skills.Brawler;
import org.gms.constants.skills.Buccaneer;
import org.gms.constants.skills.Cleric;
import org.gms.constants.skills.Corsair;
import org.gms.constants.skills.Crusader;
import org.gms.constants.skills.Hermit;
import org.gms.constants.skills.Marauder;
import org.gms.constants.skills.Rogue;
import org.gms.constants.skills.Spearman;
import org.gms.constants.skills.ThunderBreaker;
import org.gms.net.packet.Packet;
import org.gms.net.server.Server;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.PartyCharacter;
import org.gms.server.StatEffect;
import org.gms.server.maps.MapleMap;
import org.gms.util.PacketCreator;
import org.gms.util.Pair;
import soloMapling.ArtificialPlayer.BotClientBinding;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMountSystem.BotMount;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/*
 * Buff-visual packet ids here are vanilla Cosmic (org.gms.server.StatEffect), not GreenCatMS-sourced.
 * The "show a buff" broadcast for bots. Vanilla StatEffect.applyTo does far more than the
 * visual (HP/MP, consumption, morphs, effect registration) and bails out on many branches,
 * so for cosmetic bots we fire just the two broadcasts that make a buff look like it happened:
 * the cast animation (showBuffEffect) and the persistent aura (giveForeignBuff). No stats are
 * changed and no effect is registered.
 */
public final class BotBuffEffects {

    // effectId 1 + direction 3 = the standard self-cast buff effect (matches the
    // primary-cast broadcast in StatEffect).
    private static final int CAST_EFFECT_ID = 1;

    private BotBuffEffects() {}

    /*
     * Broadcast the buff visual for skillId on the bot to everyone on its
     * map. Returns the buff's WZ duration in ms (for recast cadence), or 0 if the
     * skill/effect can't be resolved. Combat state is tracked locally for bots.
     */
    public static int showBuff(Character bot, int skillId) {
        return showBuff(bot, skillId, false);
    }

    /*
     * As {@link #showBuff(Character, int)}, but when silent is true the map-wide cast animation
     * (showBuffEffect) is skipped and only the persistent aura (giveForeignBuff) is broadcast.
     * Used for the on-arrival re-show: a bot that meets a player should look as if it was ALREADY
     * buffed (the aura is simply there), not be caught mid-cast playing a buff animation for the
     * new arrival. The periodic re-buff keeps the default (animated) path - a grinder topping
     * itself up mid-session is normal and reads as organic.
     */
    public static int showBuff(Character bot, int skillId, boolean silent) {
        BuffCast cast = displayBuff(bot, skillId, silent);
        return cast == null ? 0 : cast.durationMs();
    }

    // Resolve the caster's learned row once. All bots in this cast share the same deadline;
    // player recipients keep the existing support effect.
    private record BuffCast(int skillId, StatEffect playerEffect, BuffStat speedStat, BotAuraState.SpeedBuff speed) {
        int durationMs() {
            if (speedStat == null) return playerEffect.getDuration();
            return speed == null ? 0 : speed.effect().getDuration();
        }

        void applyToBot(Character bot) {
            if (speedStat == null) {
                BotAuraState.onAuraShown(bot, skillId);
                broadcastAura(bot, skillId, playerEffect);
            } else if (speed != null) {
                BotAuraState.applyAttackSpeed(bot, speedStat, speed);
                broadcastAura(bot, skillId, speed.effect(), speed.remainingMs());
            }
        }
    }

    private static BuffCast displayBuff(Character bot, int skillId, boolean silent) {
        if (bot == null || bot.getMap() == null) return null;
        // Gate on the skill existing in Skill.wz BEFORE broadcasting: the client looks the id up
        // to play the cast animation, and an id that isn't there is a client crash for everyone
        // watching. Ids reach here straight from !bot castbuff/givebuff, so they are not trusted.
        //
        // For guards, check eligibility before dismounting or playing the animation. The cast
        // can block on movement, so recheck before spending MP once movement accepts it.
        Skill skill = SkillFactory.getSkill(skillId);
        if (skill == null) return null;
        boolean guard = BotDefense.isGuard(skillId);
        if (guard && BotDefense.guardEffect(bot, skill) == null) return null;

        int holdMs = silent ? 0 : BotAttackData.stationaryCastMs(skillId);
        if (holdMs == 0) BotMount.cancelForAction(bot);
        if (!silent) {
            Packet cast = PacketCreator.showBuffEffect(bot.getId(), skillId, CAST_EFFECT_ID);
            if (holdMs == 0) {
                bot.getMap().broadcastMessage(bot, cast, false);
            } else if (!GCMovement.broadcastStationaryCast(bot, cast, holdMs)) {
                return null;
            }
        }

        // The persistent aura needs the buff's stat list (cheap memoized lookup,
        // no applyTo). Skip silently if the skill has no stat ups.
        StatEffect effect = guard ? BotDefense.castGuard(bot, skill)
                : skillId == Hermit.SHADOW_PARTNER ? BotDamageModel.effectFor(skill, bot.getLevel())
                : skill.getEffect(skill.getMaxLevel());
        if (effect == null) return null;

        BuffStat stat = speedStat(effect);
        StatEffect learned = stat == null ? null : BotDamageModel.effectFor(skill, bot.getLevel());
        var speed = learned == null ? null : new BotAuraState.SpeedBuff(skillId, learned,
                GCMovement.movementNowMs() + learned.getDuration());
        var cast = new BuffCast(skillId, effect, stat, speed);
        cast.applyToBot(bot);
        return cast;
    }

    private static BuffStat speedStat(StatEffect effect) {
        for (var stat : effect.getStatups()) {
            BuffStat key = stat.getLeft();
            if (key == BuffStat.BOOSTER || key == BuffStat.SPEED_INFUSION) return key;
        }
        return null;
    }

    static boolean prepareDarkSight(Character bot, MapleMap map, int castMs, long durationMs) {
        if (bot.getMap() != map || !bot.isAlive() || map.getMapObject(bot.getId()) != bot) return false;
        Skill skill = SkillFactory.getSkill(Rogue.DARK_SIGHT);
        StatEffect effect = skill == null ? null : skill.getEffect(skill.getMaxLevel());
        if (effect == null || !GCMovement.broadcastActiveAttack(bot,
                PacketCreator.showBuffEffect(bot.getId(), Rogue.DARK_SIGHT, CAST_EFFECT_ID), castMs)) {
            return false;
        }
        if (bot.getMap() == map && bot.isAlive() && map.getMapObject(bot.getId()) == bot) {
            BotAuraState.onCombatDarkSightShown(bot, durationMs);
            Packet aura = auraPacket(bot, Rogue.DARK_SIGHT, effect, effect.getDuration());
            if (aura != null) map.broadcastMessage(bot, aura, false);
        }
        return true;
    }

    /**
     * Re-show ONLY the persistent aura for {@code skillId} - no cast animation, and no re-registration.
     * Used when the movement tick re-arms a state-bound aura (疾驰 on the walk's rising edge). Returns
     * the aura's WZ duration in ms (0 if the skill/effect can't be resolved).
     */
    public static int showAura(Character bot, int skillId) {
        if (bot == null || bot.getMap() == null) return 0;
        Skill skill = SkillFactory.getSkill(skillId);
        if (skill == null) return 0;
        StatEffect effect = skill.getEffect(skill.getMaxLevel());
        if (effect == null) return 0;
        broadcastAura(bot, skillId, effect);
        return effect.getDuration();
    }

    /**
     * Broadcast the bot's persistent aura for {@code skillId} with the layout the v83 client
     * actually parses for that buff - and ONLY for the buffs the host itself answers with a
     * foreign frame.
     *
     * <p><b>Why one layout is not enough - and why not every buff travels at all.</b> The host's
     * own {@code StatEffect.applyBuffEffect} sends a {@code GIVE_FOREIGN_BUFF} ONLY for its
     * whitelisted families. Three of them carry extended frames the client decodes with extra
     * fields (the crashed "数据过短" symptom when the short generic frame was used instead):</p>
     * <ul>
     *   <li>{@code isDash()} — pirate 疾驰 (5001005 / 15001003 / 1014 / 1001015) →
     *       {@code giveForeignPirateBuff} (per-stat int + skill id + skip + duration),</li>
     *   <li>{@code isInfusion()} — 极速领域 (5121009 / 15111005, and 5221010 which the host
     *       lists under the misleading constant name {@code Corsair.HEROS_WILL}) →
     *       {@code giveForeignPirateBuff},</li>
     *   <li>{@code isWkCharge()} — the {@code WK_CHARGE} 元素剑 family (烈焰/寒冰/雷电/圣灵之剑)
     *       → {@code giveForeignWKChargeEffect}.</li>
     * </ul>
     *
     * <p>The remaining whitelist families (变身, 隐身术, 风灵漫步, 灵魂箭, 影子替身, 斗气集中,
     * 海盗船) travel the generic / mount frames with the host's own value pinning. Every OTHER
     * buff - the plain numeric statups (魔法盾, 圣甲术, 冥想, 强化全家, 枫叶勇士, 稳如泰山,
     * 神箭手, 无限, ...) - produces NO foreign frame on the host at all: the client never sees
     * those bits through a legitimate flow, so the plugin must not broadcast them either
     * (the observed "数据非法"). Observers of such a cast keep only the cast animation.</p>
     */
    private static void broadcastAura(Character bot, int skillId, StatEffect effect) {
        broadcastAura(bot, skillId, effect, effect.getDuration());
    }

    /**
     * As {@link #broadcastAura(Character, int, StatEffect)} but with the length the caller is
     * actually applying (a GM-granted buff may be longer than the WZ duration). Only the pirate
     * frame carries a duration; it is in seconds, as the host's own {@code applyTo} writes it.
     */
    private static void broadcastAura(Character bot, int skillId, StatEffect effect, int durationMs) {
        Packet packet = auraPacket(bot, skillId, effect, durationMs);
        if (packet != null) { // empty statups build no packet (pre-refactor behaviour)
            bot.getMap().broadcastMessage(bot, packet, false);
        }
    }

    /**
     * Build the aura packet for {@code skillId} without sending it, or {@code null} when the
     * host itself would broadcast no foreign frame for the skill. The layouts are exactly the
     * ones {@link #broadcastAura} broadcasts - extracted so an aura can be replayed at ONE
     * observer instead of the whole map without a second copy of the per-family frame dispatch.
     */
    private static Packet auraPacket(Character bot, int skillId, StatEffect effect, int durationMs) {
        // The host's own applyBuffEffect answers GIVE_FOREIGN_BUFF ONLY for its whitelisted
        // families - the switch below mirrors that dispatch, family for family:
        //
        // 海盗船 (BATTLE_SHIP, 5221006): the host treats it as a MONSTER_RIDING buff whose
        // riding item is forced to ItemId.BATTLESHIP (1932000) and broadcasts showMonsterRiding -
        // the ship model every observer renders. WZ gives the skill no morph node, so there is
        // nothing in getStatups to send. The Mount object is a passive value holder (item/skill
        // ids for the packet), never registered as the bot's real mount - the 骑宠 mount system
        // stays the only owner of that state, and it is forbidden while the ship is up.
        //
        // 变身 morphs (TRANSFORMATION / SUPER_TRANSFORMATION, morph 1000 / 1001): the host sends
        // a single-statup giveForeignBuff whose value is the WZ morph id, +100 for a female
        // character (getMorph's own gender rule, covering the pirate transforms that start at
        // 1000). The plugin synthesizes that statup: for these skills the only "statup" is the
        // morph itself, which is exactly what makes observers render the transformed body.
        if (skillId == Corsair.BATTLE_SHIP) {
            Mount ship = new Mount(bot, ItemId.BATTLESHIP, skillId);
            return PacketCreator.showMonsterRiding(bot.getId(), ship);
        }
        if (BotAuraState.isTransformMorph(skillId)) {
            int morphId = skillId == Marauder.TRANSFORMATION ? 1000
                    : skillId == Buccaneer.SUPER_TRANSFORMATION ? 1001
                    : 1000; // ThunderBreaker.TRANSFORMATION shares the strider transform (1000)
            int wireMorph = bot.getGender() == 0 ? morphId : morphId + 100;
            return PacketCreator.giveForeignBuff(bot.getId(), Collections.singletonList(
                    new Pair<>(BuffStat.MORPH, wireMorph)));
        }
        if (BotAuraState.isDisguise(skillId)) {
            // 橡木伪装 (OAK_BARREL, 5101007): the host's isMorph() is the plain morphId > 0 test,
            // so a real player's cast answers GIVE_FOREIGN_BUFF with the WZ morph (1002) through
            // this same generic frame - and getMorph's +100 gender rule is keyed on 1000/1001/1003
            // only, so 1002 goes out unchanged for both genders. Whitelisted in isForeignAura; the
            // b963f16 whitelist mirror missed this family and the barrel stopped rendering.
            return PacketCreator.giveForeignBuff(bot.getId(), Collections.singletonList(
                    new Pair<>(BuffStat.MORPH, 1002)));
        }
        List<Pair<BuffStat, Integer>> statups = effect.getStatups();
        if (statups.isEmpty()) {
            return null;
        }
        if (isDash(skillId) || isInfusion(skillId)) {
            int seconds = Math.max(1, durationMs / 1000); // pirate frames carry seconds
            return PacketCreator.giveForeignPirateBuff(bot.getId(), skillId, seconds, statups);
        }
        if (isWkCharge(statups)) {
            return PacketCreator.giveForeignWKChargeEffect(bot.getId(), skillId, statups);
        }
        if (isDarkSight(skillId) || isWw(skillId)) {
            // 隐身术 / 风灵漫步 use the generic frame too, but the host's own isDs()/isWw()
            // branches normalise the statup to value 0 (StatEffect.applyBuffEffect) - mirror that
            // so a bot's hide looks exactly like a real player's (the semi-transparent shade).
            BuffStat flag = isDarkSight(skillId) ? BuffStat.DARKSIGHT : BuffStat.WIND_WALK;
            return PacketCreator.giveForeignBuff(bot.getId(),
                    Collections.singletonList(new Pair<>(flag, 0)));
        }
        if (isSoulArrow(skillId)) {
            // 灵魂箭 ditto: the host's isSoulArrow() branch pins SOULARROW to 0 - the aura is an
            // on/off flag to observers, never the WZ x. Forwarding the WZ value (1) sends data
            // the client has never seen from a real cast.
            return PacketCreator.giveForeignBuff(bot.getId(),
                    Collections.singletonList(new Pair<>(BuffStat.SOULARROW, 0)));
        }
        if (isShadowPartner(skillId)) {
            // 影子替身 ditto: the host's isShadowPartner() branch pins SHADOWPARTNER to 0.
            return PacketCreator.giveForeignBuff(bot.getId(),
                    Collections.singletonList(new Pair<>(BuffStat.SHADOWPARTNER, 0)));
        }
        // EVERYTHING ELSE (魔法盾/魔法装甲/冥想/强化/圣甲术/枫叶勇士/稳如泰山/神箭手/无限/...):
        // the host's switch leaves mbuff null - a real cast broadcasts NO foreign frame for these,
        // and the spawn packet's foreign-buff mask has no slot for their stats either. The v83
        // client therefore never receives these buff bits through a legitimate flow, and parsing
        // one for a bot is undefined behaviour (the observed "数据非法"). The persistent-aura
        // broadcast ends here; observers keep only the cast animation, which is exactly what a
        // real player's cast shows them.
        return null;
    }

    /** The host's own isSoulArrow set: 灵魂箭 (Hunter / Crossbowman / Wind Archer). */
    private static boolean isSoulArrow(int skillId) {
        return BotAuraState.isSoulArrow(skillId);
    }

    /** The host's own isShadowPartner set: 影子替身 (Hermit / Night Walker). */
    private static boolean isShadowPartner(int skillId) {
        return BotAuraState.isShadowPartner(skillId);
    }

    /** The host's own isWw set: 风灵漫步 (Wind Archer). */
    private static boolean isWw(int skillId) {
        return BotAuraState.isWw(skillId);
    }

    /**
     * Replay this bot's still-shown auras to {@code observer} - the on-arrival patch-up for a
     * player who entered (or re-entered) the map after the auras went up. This is the plugin's
     * stand-in for the host's own per-observer spawn semantics: {@code writeForeignBuffs} reads
     * the character's buff registry to embed MORPH / DARKSIGHT / COMBO / SOULARROW / the dash
     * bits / MONSTER_RIDING in EVERY {@code spawnPlayerMapObject}, so a real player's looks are
     * rebuilt from scratch for each new viewer. A bot registers no buff, so the replay sources
     * the same list from {@link BotAuraState#visibleAurasFor}.
     *
     * <p>Deliberately ONE replay per entering player, unicast - NOT a map-wide re-broadcast, which
     * would re-send every aura to observers already rendering it (a visible double-cast flash)
     * and, for the pirate frames, reset the durations those observers are counting down. This is
     * the exact gap the "未变身 bot 却在放 Shockwave / 舰炮" report pointed at: the fresh observer
     * sees an untransformed bot whose aura clock is still live.</p>
     *
     * <p>Every candidate is liveness-checked at send time against the host's client state: an
     * unresolvable skill / effect, empty statups, or (for the state-bound auras) an entry the
     * aura's own state disagrees with is skipped, never replayed as a phantom. Note this can only
     * patch the LOOK - it must not re-arm {@link BotAuraState} expiry clocks ({@code onAuraShown}
     * is NOT called here; the state-bound ticks stay the single lifetime authority).</p>
     *
     * @param auras the candidate ids from {@link BotAuraState#visibleAurasFor}; sent in order.
     */
    public static void replayAurasTo(Character observer, Character bot, List<Integer> auras) {
        if (observer == null || bot == null || auras == null || auras.isEmpty()
                || observer.getMap() == null || bot.getMap() == null
                || observer.getMapId() != bot.getMapId()) {
            return;
        }
        for (int skillId : auras) {
            // The combo ring carries the LIVE orb count on the wire (the count is what draws the
            // ring), so it never goes through the generic packet builder - BotComboOrb owns the
            // liveness check AND the value.
            if (skillId == Crusader.COMBO) {
                BotComboOrb.replayTo(observer, bot);
                continue;
            }
            if (isInfusion(skillId)) {
                var infusion = BotAuraState.activeInfusion(bot.getId());
                if (infusion != null && infusion.skillId() == skillId) {
                    observer.sendPacket(auraPacket(bot, skillId, infusion.effect(), infusion.remainingMs()));
                }
                continue;
            }
            // Liveness at send time: the state-bound structures may have dropped an entry between
            // the snapshot above and this send (an expiry on the movement tick, a hide torn off by
            // a swing). A dropped entry must not render.
            if (!BotAuraState.isAuraLive(bot, skillId)) {
                continue;
            }
            Skill skill = SkillFactory.getSkill(skillId);
            if (skill == null) {
                continue;
            }
            StatEffect effect = skill.getEffect(skill.getMaxLevel());
            if (effect == null) {
                continue;
            }
            Packet packet = auraPacket(bot, skillId, effect, effect.getDuration());
            if (packet != null) {
                observer.sendPacket(packet);
            }
        }
    }

    /** The host's own {@code isDash}: the 疾驰 speed/jump burst (single source: {@link BotAuraState}). */
    private static boolean isDash(int skillId) {
        return BotAuraState.isDash(skillId);
    }

    /** The host's own {@code isDs}: the 隐身术 hide (single source: {@link BotAuraState}). */
    private static boolean isDarkSight(int skillId) {
        return BotAuraState.isDarkSight(skillId);
    }

    /**
     * The host's own {@code isInfusion}: 极速领域 (5121009 / 15111005 / 5221010). The host
     * constant for 5221010 is named {@code Corsair.HEROS_WILL} but the skill itself is 极速领域 -
     * the id, not the name, is what the client decodes.
     */
    private static boolean isInfusion(int skillId) {
        return skillId == Buccaneer.SPEED_INFUSION || skillId == ThunderBreaker.SPEED_INFUSION
                || skillId == Corsair.HEROS_WILL;
    }

    /** The host's own {@code isWkCharge}: any buff whose stat list carries {@code WK_CHARGE}. */
    private static boolean isWkCharge(List<Pair<BuffStat, Integer>> statups) {
        for (Pair<BuffStat, Integer> statup : statups) {
            if (statup.getLeft() == BuffStat.WK_CHARGE) {
                return true;
            }
        }
        return false;
    }

    /* The buff's WZ duration (ms) at max level, or 0 if unresolvable. Cheap memoized lookup. */
    public static int durationOf(int skillId) {
        Skill skill = SkillFactory.getSkill(skillId);
        if (skill == null) return 0;
        StatEffect effect = skill.getEffect(skill.getMaxLevel());
        return effect != null ? effect.getDuration() : 0;
    }

    /**
     * As {@link #durationOf(int)}, with the attack-enabler sanity clamp applied for THIS bot -
     * the overload every cadence (gate clock, recast timer, player grants) must read, so the
     * aura's lifetime and the clocks that drive it can never disagree.
     *
     * <p>Why the clamp exists: the host's {@code StatEffect.loadFromData} multiplies every
     * SKILL's WZ {@code time} by 1000 (only items are stored in ms), and the 海盗船's WZ value is
     * 2 100 000 - the ship was written as a mount-class "rest of the session" ride, so the naive
     * duration is ~24 DAYS. A real Corsair keeps the ship until they choose to dismount or die,
     * but a bot must cycle it like any other attack-enabler aura (the attack gate and the visual
     * share the clock), so the aura is capped and scaled by the bot's level.</p>
     */
    public static int durationOf(int skillId, Character bot) {
        if (skillId == Hermit.SHADOW_PARTNER && bot != null) {
            StatEffect effect = BotDamageModel.effectFor(skillId, bot.getLevel());
            return effect != null ? effect.getDuration() : 0;
        }
        int durationMs = durationOf(skillId);
        if (durationMs > 0 && skillId == Corsair.BATTLE_SHIP) {
            return shipDurationSecondsFor(bot != null ? bot.getLevel() : 0) * 1000;
        }
        return durationMs;
    }

    /** The 海盗船's capped wire duration, in seconds: 30s at the 120 job advance, 180s at 200. */
    static final int SHIP_DURATION_MIN_S = 30;
    static final int SHIP_DURATION_MAX_S = 180;
    /** The level the 海盗船 becomes a Corsair's (the 4th-job advance) - the scale's floor. */
    static final int SHIP_DURATION_MIN_LEVEL = 120;
    /** v83's level cap - the scale's ceiling. */
    static final int SHIP_DURATION_MAX_LEVEL = 200;

    /**
     * Pure seam of the 海盗船's level scaling, so the curve is testable without a character:
     * linear from {@link #SHIP_DURATION_MIN_S} at {@link #SHIP_DURATION_MIN_LEVEL} up to
     * {@link #SHIP_DURATION_MAX_S} at {@link #SHIP_DURATION_MAX_LEVEL}, clamped on both ends (a
     * sub-120 level rides the floor - a Corsair bot is never that low, but a GM-spawned test
     * character may be).
     */
    static int shipDurationSecondsFor(int level) {
        int span = SHIP_DURATION_MAX_LEVEL - SHIP_DURATION_MIN_LEVEL;
        int scaled = SHIP_DURATION_MIN_S
                + (int) ((long) (level - SHIP_DURATION_MIN_LEVEL)
                    * (SHIP_DURATION_MAX_S - SHIP_DURATION_MIN_S) / span);
        return Math.max(SHIP_DURATION_MIN_S, Math.min(SHIP_DURATION_MAX_S, scaled));
    }

    // Range a party buff reaches around the casting bot (split x/y, since MapleStory
    // maps are wide and short). Members further than this aren't buffed.
    private static final int PARTY_BUFF_RANGE_X = 700;
    private static final int PARTY_BUFF_RANGE_Y = 350;

    /* A sensible "extended" buff length for bots: 10 minutes. */
    public static final int EXTENDED_DURATION_MS = 600_000;

    /*
     * Full buff cast for a bot. Always shows the cast animation on the bot; and if
     * the skill is a PARTY buff (has an area-of-effect box), also grants it to the
     * bot's nearby party members. Players get the host effect; bots share the
     * aura and its attack speed. Self-only buffs stay on the bot. Returns the
     * buff's WZ duration (ms) for recast cadence.
     */
    public static int castBuff(Character bot, int skillId) {
        return castBuff(bot, skillId, false);
    }

    /* As {@link #castBuff(Character, int)} but with the silent on-arrival re-show semantics of
     * {@link #showBuff(Character, int, boolean)}: no cast animation, only the aura (+ party spread). */
    public static int castBuff(Character bot, int skillId, boolean silent) {
        BuffCast cast = displayBuff(bot, skillId, silent);
        if (cast == null) return 0;
        if (cast.playerEffect().isPartyBuff()) {
            applyToTargets(bot, cast, nearbyPartyMembers(bot));
        }
        return cast.durationMs();
    }

    /** Restore the caster and eligible party members after the Heal cast is broadcast. */
    static void applyHeal(Character bot, MapleMap map) {
        if (bot.getMap() != map || !bot.isAlive() || map.getMapObject(bot.getId()) != bot) return;

        StatEffect heal = BotDamageModel.effectFor(Cleric.HEAL, bot.getLevel());
        if (heal == null) return;

        Party party = bot.getParty();
        List<Character> targets = healTargets(bot, map, heal, party);
        int maxHp = bot.getCurrentMaxHp();
        int restoredHp = (int) (maxHp * (float) heal.getHp() / (100f * (targets.size() + 1)));
        if (restoredHp > 0 && bot.getHp() < maxHp) {
            healBot(bot, map, null, restoredHp);
        }
        for (Character target : targets) {
            if (BotHelpers.isBot(target)) {
                if (healBot(target, map, party, restoredHp) && GCMovement.isMapObserved(map)) {
                    map.broadcastMessage(target, PacketCreator.showBuffEffect(target.getId(), Cleric.HEAL, 2), false);
                }
                continue;
            }
            if (!isPresentForHeal(target, map) || !party.equals(target.getParty()) || !target.isAlive()) {
                continue;
            }
            if (restoredHp > 0) target.addHP(restoredHp);
            if (isPresentForHeal(target, map)) {
                showReceivedBuff(target, Cleric.HEAL, map);
            }
        }
    }

    private static boolean healBot(Character bot, MapleMap map, Party party, int restoredHp) {
        // Recheck under the same client binding as BotDeath.kill so Heal cannot revive a bot.
        return BotClientBinding.withBoundPlayer(bot, () -> {
            if (bot.getMap() != map || map.getMapObject(bot.getId()) != bot || !bot.isAlive()
                    || (party != null && !party.equals(bot.getParty()))) return false;
            if (restoredHp > 0) bot.addHP(restoredHp);
            return true;
        });
    }

    static List<Character> healTargets(Character bot, MapleMap map, StatEffect heal, Party party) {
        if (party == null) return List.of();
        Rectangle range = heal.getAttackBox(bot.getPosition(), bot.isFacingLeft());
        if (range == null) return List.of();

        List<Character> targets = new ArrayList<>();
        for (PartyCharacter member : party.getMembers()) {
            // Spawned bots are present on the map without completing a player login.
            if (!(map.getMapObject(member.getId()) instanceof Character target) || target == bot
                    || target.getMap() != map || (!target.isLoggedInWorld() && !BotHelpers.isBot(target))
                    || !party.equals(target.getParty()) || !target.isAlive() || !range.contains(target.getPosition())) {
                continue;
            }
            targets.add(target);
        }
        return targets;
    }

    private static boolean isPresentForHeal(Character target, MapleMap map) {
        return target.getMap() == map && target.isLoggedInWorld() && map.getMapObject(target.getId()) == target;
    }

    /*
     * A bot grants a buff to an explicit target list: shows the cast animation on
     * the bot, then applies the buff to each recipient without a cast pose.
     * Used by the !bot givebuff command.
     */
    public static void givePartyBuff(Character bot, int skillId, Collection<Character> targets) {
        BuffCast cast = displayBuff(bot, skillId, false);
        if (cast == null || targets == null || targets.isEmpty()) return;

        applyToTargets(bot, cast, targets);
    }

    // Party members receive the effect, not the caster's body action or movement hold.
    private static void receiveBotBuff(Character target, BuffCast cast) {
        MapleMap map = target.getMap();
        if (map == null || cast.speedStat() != null && !target.isAlive()) return;
        map.broadcastMessage(target, PacketCreator.showBuffEffect(target.getId(), cast.skillId(), 2), false);
        cast.applyToBot(target);
    }

    private static void applyToTargets(Character bot, BuffCast cast, Collection<Character> targets) {
        for (Character target : targets) {
            if (target == null || target == bot) continue;
            if (BotHelpers.isBot(target)) {
                receiveBotBuff(target, cast);
            } else {
                cast.playerEffect().applyToTarget(bot, target);
                showReceivedBuff(target, cast.skillId(), target.getMap());
            }
        }
    }

    /**
     * Pure stat buffs need the host's effect bookkeeping, but not its HP/MP update path.
     * Even a zero HP change in applyToTarget enqueues work on the map's stat update list.
     */
    public static boolean givePartySupportBuff(Character bot, int skillId, Collection<Character> targets,
                                               Predicate<Character> canReceive) {
        Skill skill = SkillFactory.getSkill(skillId);
        if (skill == null) return false;
        StatEffect effect = skill.getEffect(skill.getMaxLevel());
        if (effect == null || effect.getStatups().isEmpty()) return false;

        if (displayBuff(bot, skillId, false) == null) return false;
        int durationMs = effect.getBuffLocalDuration();
        for (Character target : targets) {
            if (!canReceive.test(target)) continue;
            MapleMap map = target.getMap();
            // Like StatEffect.applyBuffEffect, keep Hyper Body's existing HP/MP ratio.
            if (skillId != Spearman.HYPER_BODY) target.cancelEffect(effect, true, -1);
            registerBuffWithDuration(target, effect, durationMs);
            if (map != null && target.getMap() == map) {
                Packet aura = auraPacket(target, skillId, effect, durationMs);
                if (aura != null) map.broadcastMessage(target, aura, false);
                showReceivedBuff(target, skillId, map);
            }
        }
        return true;
    }

    /*
     * Show the "received a party buff" particle on target. applyToTarget
     * uses the non-primary apply path, which skips the cast effect, so we fire the exact
     * two packets the engine sends for each affected party member (StatEffect.java:1172-1173):
     * showOwnBuffEffect to the target's own client (they see it on themselves) and a
     * showBuffEffect broadcast to the rest of the map (others see it on them). effectId
     * 2 = the party-receive variant. Works regardless of party membership - it's just packets.
     */
    private static void showReceivedBuff(Character target, int skillId, MapleMap map) {
        target.sendPacket(PacketCreator.showOwnBuffEffect(skillId, 2));
        map.broadcastMessage(target, PacketCreator.showBuffEffect(target.getId(), skillId, 2), false);
    }

    /*
     * Like .givePartyBuff but forces a custom duration (e.g. 10 min) on the
     * real buff given to player targets. Bots keep the caster's WZ duration.
     */
    public static boolean giveExtendedBuff(Character bot, int skillId, Collection<Character> targets, int durationMs) {
        BuffCast cast = displayBuff(bot, skillId, false);
        if (cast == null || targets == null || targets.isEmpty()) return false;

        for (Character target : targets) {
            if (target == null || target == bot) continue;
            if (BotHelpers.isBot(target)) {
                receiveBotBuff(target, cast);
            } else {
                applyBuffWithDuration(target, cast.playerEffect(), skillId, durationMs);
            }
        }
        return true;
    }

    /*
     * Apply effect to target with a custom duration - the lean core
     * of StatEffect.applyTo's buff path with our own length: the giveBuff
     * packet (client countdown), registerEffect with an explicit expiry
     * (server stat + expiry; confirmed via Character.registerEffect ->
     * addItemEffectHolder(expirationtime) + updateLocalStats), the foreign-buff aura,
     * and the receive particle. No MP cost, no cast pose on the target.
     */
    private static void applyBuffWithDuration(Character target, StatEffect effect, int skillId, int durationMs) {
        registerBuffWithDuration(target, effect, durationMs);
        // Same layout dispatch as a bot's own aura: a GM may hand over any skill id
        // (incl. a dash / infusion / charge), and its observers must get the extended frame.
        broadcastAura(target, skillId, effect, durationMs);
        showReceivedBuff(target, skillId, target.getMap());
    }

    private static void registerBuffWithDuration(Character target, StatEffect effect, int durationMs) {
        long start = Server.getInstance().getCurrentTime();
        int sourceId = effect.getBuffSourceId();
        List<Pair<BuffStat, Integer>> statups = effect.getStatups();
        Packet packet = isDash(sourceId) || isInfusion(sourceId)
                ? PacketCreator.givePirateBuff(statups, sourceId, Math.max(1, durationMs / 1000))
                : PacketCreator.giveBuff(sourceId, durationMs, statups);
        target.sendPacket(packet);
        target.registerEffect(effect, start, start + durationMs, false);
    }

    /* The bot's party members on the same map within party-buff range (excludes the bot). */
    private static List<Character> nearbyPartyMembers(Character bot) {
        Party party = bot.getParty();
        if (party == null || bot.getMap() == null) return Collections.emptyList();

        Point botPos = bot.getPosition();
        List<Character> result = new ArrayList<>();
        for (Character chr : bot.getMap().getCharacters()) {
            if (chr == bot) continue;
            Party other = chr.getParty();
            if (other == null || other.getId() != party.getId()) continue;

            Point p = chr.getPosition();
            if (botPos != null && p != null) {
                if (Math.abs(p.x - botPos.x) > PARTY_BUFF_RANGE_X) continue;
                if (Math.abs(p.y - botPos.y) > PARTY_BUFF_RANGE_Y) continue;
            }
            result.add(chr);
        }
        return result;
    }
}
