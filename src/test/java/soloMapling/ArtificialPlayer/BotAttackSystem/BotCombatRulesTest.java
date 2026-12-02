package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.WeaponType;
import org.gms.client.status.MonsterStatus;
import org.gms.constants.skills.Corsair;
import org.gms.constants.skills.Crusader;
import org.gms.constants.skills.FPArchMage;
import org.gms.constants.skills.Fighter;
import org.gms.constants.skills.Hermit;
import org.gms.constants.skills.Hero;
import org.gms.constants.skills.ILWizard;
import org.gms.constants.skills.Magician;
import org.gms.constants.skills.Marksman;
import org.gms.constants.skills.Outlaw;
import org.gms.constants.skills.Ranger;
import org.gms.constants.skills.Rogue;
import org.gms.constants.skills.Sniper;
import org.gms.constants.skills.Warrior;
import org.gms.net.packet.Packet;
import org.gms.net.server.world.World;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.server.BotTiming;
import soloMapling.server.MethodScheduler;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotCombatRulesTest {
    private static final int BOT_ID = 893003;
    private final Character bot = mock(Character.class);
    private final MapleMap map = mock(MapleMap.class);

    @BeforeAll
    static void bootHost() throws Exception {
        RangedShotArcTest.bootHost();
    }

    @AfterEach
    void release() {
        BotAttackDriver.clearBot(BOT_ID);
        BotAuraState.clearBot(BOT_ID);
        BotFinalAttack.clearBot(BOT_ID);
        BotComboOrb.clearBot(BOT_ID);
    }

    @Test
    void anUntrainedSpellDoesNotDisplaceMagicClawAndBowmasterKeepsStrafe() {
        StatEffect claw = effect(100, 2, 1);
        when(claw.getMatk()).thenReturn((short) 40);
        StatEffect coldBeam = effect(100, 1, 1);
        when(coldBeam.getMatk()).thenReturn((short) 13);
        try (var skills = mockStatic(SkillFactory.class)) {
            skill(skills, Magician.MAGIC_CLAW, 20, claw);
            skill(skills, ILWizard.COLD_BEAM, 30, coldBeam);
            var attacks = BotAttackConfig.resolveAvailable(Job.IL_WIZARD, WeaponType.WAND, 30, profile -> true);
            assertEquals(Magician.MAGIC_CLAW, attacks.single().skillId);
        }
        assertEquals(Ranger.STRAFE, BotAttackConfig.resolve(Job.BOWMASTER, WeaponType.BOW, 120).single().skillId);
    }

    @Test
    void brandishReachesAMobOnTheGroundAtTheBottomOfItsWzBox() {
        Monster mob = placeBot(Job.HERO, 120, 1);
        StatEffect brandish = effect(135, 2, 1);
        when(brandish.getAttackBox(new Point(0, 0), false)).thenReturn(new Rectangle(10, -110, 140, 110));
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class)) {
            skill(skills, Hero.BRANDISH, 30, brandish);
            assertTrue(BotAttackDriver.canReach(bot, mob));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void comparesPackDamageUsingThePrimarySkillsActualReach(boolean brandishHitsThePack) {
        placeBot(Job.HERO, 140, 4);
        StatEffect brandish = effect(260, 2, 3);
        int rightEdge = brandishHitsThePack ? 150 : 45;
        when(brandish.getAttackBox(new Point(0, 0), false)).thenReturn(new Rectangle(10, -110, rightEdge - 10, 110));
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Hero.BRANDISH, 30, brandish);
            skill(skills, Warrior.SLASH_BLAST, 20, effect(130, 1, 6));

            assertTrue(BotAttackDriver.botAttack(bot).hit());
            int expectedSkill = brandishHitsThePack ? Hero.BRANDISH : Warrior.SLASH_BLAST;
            int targets = brandishHitsThePack ? 3 : 4;
            int lines = brandishHitsThePack ? 2 : 1;
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot), argThat(hits -> hits.size() == targets
                            && hits.values().stream().allMatch(damage -> damage.size() == lines)),
                    eq(expectedSkill), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 300})
    void anAcceptedFinisherSpendsItsOrbsExactlyOnceEvenIfItMisses(int damage) {
        Monster mob = placeBot(Job.CRUSADER, 80, 1);
        StatEffect combo = effect(100, 1, 1);
        when(combo.getX()).thenReturn(5);
        try (var skills = mockStatic(SkillFactory.class);
             var movement = mockStatic(GCMovement.class);
             var timing = mockStatic(BotTiming.class);
             var scheduler = mockStatic(MethodScheduler.class);
             var animation = mockStatic(BotAttackData.class, call ->
                     call.getMethod().getName().equals("animationDurationMs") ? 400 : call.callRealMethod())) {
            skill(skills, Crusader.COMBO, 30, combo);
            BotComboOrb.fillForTest(bot);
            assertEquals(6, BotComboOrb.orbsFor(bot));
            movement.when(() -> GCMovement.broadcastActiveAttack(eq(bot), any(Packet.class), anyInt()))
                    .thenReturn(false, true);
            Map<Monster, List<Integer>> hits = Map.of(mob, List.of(damage));

            assertEquals(BotAttackEffects.StrikeResult.REJECTED,
                    BotAttackEffects.meleeStrike(bot, hits, Crusader.SWORD_PANIC, 30, 5, 0, 4, (short) 300));
            assertTrue(BotComboOrb.finisherReady(bot));
            assertEquals(BotAttackEffects.StrikeResult.PENDING,
                    BotAttackEffects.meleeStrike(bot, hits, Crusader.SWORD_PANIC, 30, 5, 0, 4, (short) 300));
            assertEquals(BotComboOrb.MIN_ORBS, BotComboOrb.orbsFor(bot));
            assertFalse(BotComboOrb.finisherReady(bot));

            var impact = ArgumentCaptor.forClass(Runnable.class);
            timing.verify(() -> BotTiming.after(eq(300L), impact.capture()));
            impact.getValue().run();
            assertEquals(BotComboOrb.MIN_ORBS, BotComboOrb.orbsFor(bot));
        }
    }

    @Test
    void finalAttackUsesTheHeldWzRowForTheProcAndDamage() {
        Monster mob = placeBot(Job.FIGHTER, 30, 1);
        StatEffect learned = effect(105, 1, 1);
        when(learned.makeChanceResult()).thenReturn(true);
        try (var skills = mockStatic(SkillFactory.class);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class)) {
            Skill skill = skill(skills, Fighter.FINAL_ATTACK_SWORD, 30, learned);
            BotFinalAttack.maybeTrigger(bot, Fighter.FINAL_ATTACK_SWORD, 5, 0, mob);
            verify(skill).getEffect(1);
            verify(learned).makeChanceResult();
            var range = BotDamageModel.physicalRange(2, 30, 105);
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot), argThat(hits -> {
                int line = hits.get(mob).getFirst();
                return line >= range.min() && line <= range.max();
            }), eq(Fighter.FINAL_ATTACK_SWORD), eq(1), eq(5), eq(0), anyInt(), anyShort()));
        }
    }

    @Test
    void corsairUsesBurstFireOnFootAndOnlyTheWzNumberOfShipHitsOnBoard() throws Exception {
        placeBot(Job.CORSAIR, 120, 1);
        StatEffect ship = effect(100, 1, 1);
        when(ship.getDuration()).thenReturn(60_000);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.GUN);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Outlaw.BURST_FIRE, 20, effect(210, 3, 1));
            skill(skills, Corsair.BATTLE_SHIP, 10, ship);
            skill(skills, Corsair.BATTLESHIP_CANNON, 30, effect(205, 3, 1));
            skill(skills, Corsair.BATTLESHIP_TORPEDO, 30, effect(390, 1, 4));

            assertTrue(BotAttackDriver.botAttack(bot).hit());
            verifyShot(strikes, Outlaw.BURST_FIRE, 20, 1, 3);

            BotAuraState.onAuraShown(bot, Corsair.BATTLE_SHIP);
            resetSwingTimer();
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            verifyShot(strikes, Corsair.BATTLESHIP_CANNON, 1, 1, 3);

            placeBot(Job.CORSAIR, 120, 5);
            assertTrue(BotAttackDriver.forceAoe(bot).hit());
            verifyShot(strikes, Corsair.BATTLESHIP_TORPEDO, 1, 4, 1);
        }
    }

    @Test
    void snipeDealsFixedDamageAndFallsBackToStrafeWhileCoolingDown() throws Exception {
        placeBot(Job.MARKSMAN, 120, 1);
        StatEffect snipe = effect(100, 1, 1);
        when(snipe.getCooldown()).thenReturn(250);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.CROSSBOW);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Marksman.SNIPE, 30, snipe);
            skill(skills, Sniper.STRAFE, 30, effect(100, 4, 1));

            int fixedDamage = BotAttackDriver.botAttack(bot).damage();
            assertTrue(fixedDamage >= 97_500 && fixedDamage <= 100_000);
            verifyShot(strikes, Marksman.SNIPE, 1, 1, 1);

            resetSwingTimer();
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            verifyShot(strikes, Sniper.STRAFE, 30, 1, 4);
        }
    }

    @Test
    void shadowPartnerOnlyMirrorsWhileActiveAndUsesItsLearnedSkillRatio() {
        placeBot(Job.HERMIT, 70, 1);
        StatEffect shadow = effect(100, 1, 1);
        when(shadow.getDuration()).thenReturn(60_000);
        when(shadow.getY()).thenReturn(21);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.CLAW);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Hermit.SHADOW_PARTNER, 30, shadow);
            skill(skills, Rogue.LUCKY_SEVEN, 20, effect(150, 2, 1));
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            verifyShot(strikes, Rogue.LUCKY_SEVEN, 20, 1, 2);

            BotAuraState.onAuraShown(bot, Hermit.SHADOW_PARTNER);
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            strikes.verify(() -> BotAttackEffects.rangedStrike(eq(bot), argThat(hits -> {
                List<Integer> lines = hits.values().iterator().next();
                return lines.size() == 4
                        && lines.get(2) == lines.get(0) * 21 / 100
                        && lines.get(3) == lines.get(1) * 21 / 100;
            }), eq(Rogue.LUCKY_SEVEN), eq(20), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), isNull()));
        }
    }

    @Test
    void aWeaponShieldRaisedDuringTheSwingOnlyReducesPhysicalHitsAtImpact() {
        Monster mob = placeBot(Job.WARRIOR, 40, 1);
        AtomicReference<Runnable> impact = new AtomicReference<>();
        AtomicReference<Map<Monster, List<Integer>>> landed = new AtomicReference<>();
        try (var movement = mockStatic(GCMovement.class);
             var timing = mockStatic(BotTiming.class);
             var animation = mockStatic(BotAttackData.class, call ->
                     call.getMethod().getName().equals("animationDurationMs") ? 400 : call.callRealMethod())) {
            movement.when(() -> GCMovement.broadcastActiveAttack(eq(bot), any(Packet.class), anyInt())).thenReturn(true);
            timing.when(() -> BotTiming.after(anyLong(), any())).thenAnswer(call -> {
                impact.set(call.getArgument(1));
                return null;
            });
            Map<Monster, List<Integer>> hits = Map.of(mob, List.of(200, BotAttackData.encodeCritLine(300), 0));
            assertEquals(BotAttackEffects.StrikeResult.PENDING,
                    BotAttackEffects.meleeStrike(bot, hits, 0, 0, 0, 0, 4, (short) 300, landed::set));
            when(mob.isBuffed(MonsterStatus.WEAPON_IMMUNITY)).thenReturn(true);
            impact.get().run();
            verify(mob).damage(bot, 2, false);
            assertEquals(Map.of(mob, List.of(1, 1, 0)), landed.get());

            BotAttackEffects.magicStrike(bot, hits, Magician.MAGIC_CLAW, 1, 0, 0, 4, (short) 300);
            verify(mob).damage(bot, 500, false);
            BotAttackEffects.applySummonHit(bot, mob, 300);
            verify(mob).damage(bot, 300, false);
        }
    }

    @Test
    void magicSummonPowerUsesItsWzMagicAttack() {
        StatEffect elquines = effect(100, 1, 1);
        when(elquines.getMatk()).thenReturn((short) 153);
        try (var skills = mockStatic(SkillFactory.class)) {
            skill(skills, FPArchMage.ELQUINES, 30, elquines);
            assertEquals(153, BotDamageModel.skillPercent(FPArchMage.ELQUINES, 120));
        }
    }

    private Monster placeBot(Job job, int level, int count) {
        when(bot.getJob()).thenReturn(job);
        when(bot.getLevel()).thenReturn(level);
        when(bot.getId()).thenReturn(BOT_ID);
        when(bot.getObjectId()).thenReturn(BOT_ID);
        when(bot.getMap()).thenReturn(map);
        when(bot.getPosition()).thenReturn(new Point(0, 0));
        when(bot.isAlive()).thenReturn(true);
        when(bot.getWorldServer()).thenReturn(mock(World.class));
        when(map.getMapObject(BOT_ID)).thenReturn(bot);

        List<MapObject> mobs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Monster mob = mock(Monster.class);
            int oid = i + 1;
            when(mob.getObjectId()).thenReturn(oid);
            when(mob.getPosition()).thenReturn(new Point(40 + 10 * i, 0));
            when(mob.isAlive()).thenReturn(true);
            when(mob.getStats()).thenReturn(mock(MonsterStats.class));
            when(map.getMapObject(oid)).thenReturn(mob);
            mobs.add(mob);
        }
        when(map.getMapObjectsInRange(any(Point.class), anyDouble(), anyList())).thenReturn(mobs);
        return (Monster) mobs.getFirst();
    }

    private MockedStatic<BotAttack> weapon(WeaponType weapon) {
        var weapons = mockStatic(BotAttack.class);
        weapons.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(weapon);
        return weapons;
    }

    private static StatEffect effect(int damage, int lines, int targets) {
        StatEffect effect = mock(StatEffect.class);
        when(effect.getDamage()).thenReturn(damage);
        when(effect.getAttackCount()).thenReturn(lines);
        when(effect.getMobCount()).thenReturn(targets);
        return effect;
    }

    private static Skill skill(MockedStatic<SkillFactory> skills, int id, int maxLevel, StatEffect effect) {
        Skill skill = mock(Skill.class);
        when(skill.getId()).thenReturn(id);
        when(skill.getMaxLevel()).thenReturn(maxLevel);
        when(skill.getEffect(anyInt())).thenReturn(effect);
        skills.when(() -> SkillFactory.getSkill(id)).thenReturn(skill);
        return skill;
    }

    private void verifyShot(MockedStatic<BotAttackEffects> strikes, int skill, int level, int targets, int lines) {
        strikes.verify(() -> BotAttackEffects.rangedStrike(eq(bot), argThat(hits -> hits.size() == targets
                && hits.values().stream().allMatch(damage -> damage.size() == lines)),
                eq(skill), eq(level), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), nullable(java.util.function.Consumer.class)));
    }

    private static void resetSwingTimer() throws ReflectiveOperationException {
        var field = BotAttackDriver.class.getDeclaredField("nextAttackByBot");
        field.setAccessible(true);
        ((Map<?, ?>) field.get(null)).remove(BOT_ID);
    }
}
