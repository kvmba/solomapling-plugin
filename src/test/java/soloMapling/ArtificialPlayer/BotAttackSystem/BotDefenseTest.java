package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.constants.skills.ChiefBandit;
import org.gms.constants.skills.Fighter;
import org.gms.constants.skills.Hero;
import org.gms.constants.skills.Magician;
import org.gms.net.server.world.World;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotPotionSim;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.companion.CompanionRoster;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotDefenseTest {
    private static final int ID = 892011;
    private final Character bot = mock(Character.class);
    private final Monster mob = mock(Monster.class);
    private MockedStatic<SkillFactory> skills;

    @BeforeAll
    static void boot() throws Exception {
        RangedShotArcTest.bootHost();
    }

    @BeforeEach
    void setup() {
        skills = mockStatic(SkillFactory.class);
        when(bot.getId()).thenReturn(ID);
        when(bot.getLevel()).thenReturn(150);
        when(bot.isAlive()).thenReturn(true);
    }

    @AfterEach
    void cleanup() {
        skills.close();
        BotAuraState.clearBot(ID);
        CompanionRoster.unregister(ID);
    }

    private Skill skill(int id, int level, int x) {
        Skill skill = mock(Skill.class);
        StatEffect effect = mock(StatEffect.class);
        skills.when(() -> SkillFactory.getSkill(id)).thenReturn(skill);
        when(skill.getId()).thenReturn(id);
        when(skill.getMaxLevel()).thenReturn(30);
        when(skill.getEffect(level)).thenReturn(effect);
        when(effect.getX()).thenReturn(x);
        when(effect.getMpCon()).thenReturn((short) 12);
        when(effect.getDuration()).thenReturn(60000);
        return skill;
    }

    @Test
    void templateGuardUsesItsSkillRowAndExpiresWithoutSpendingMp() {
        when(bot.getJob()).thenReturn(Job.MAGICIAN);
        when(bot.getLevel()).thenReturn(9);
        when(bot.getMap()).thenReturn(mock(MapleMap.class));
        skill(Magician.MAGIC_GUARD, 4, 20);
        try (var movement = mockStatic(GCMovement.class)) {
            movement.when(GCMovement::movementNowMs).thenReturn(100L);
            assertEquals(100, BotDefense.mitigate(bot, mob, true, 100));
            assertEquals(60000, BotBuffEffects.showBuff(bot, Magician.MAGIC_GUARD, true));
            assertEquals(80, BotDefense.mitigate(bot, mob, false, 100));
            movement.when(GCMovement::movementNowMs).thenReturn(60100L);
            assertEquals(100, BotDefense.mitigate(bot, mob, false, 100));
            verify(bot, never()).addMP(anyInt());
        }
    }

    @Test
    void levelOverrideDropsThePreviousSkillRowEvenOnTheSameGuardBranch() {
        when(bot.getJob()).thenReturn(Job.BISHOP);
        Skill guard = skill(Magician.MAGIC_GUARD, 20, 80);
        when(guard.getMaxLevel()).thenReturn(20);
        assertNotNull(BotDefense.castGuard(bot, guard));
        assertEquals(20, BotDefense.mitigate(bot, mob, false, 100));
        BotPotionSim.reassignCareer(bot, () -> {
            when(bot.getLevel()).thenReturn(9);
            when(bot.getJob()).thenReturn(Job.MAGICIAN);
        });
        assertEquals(100, BotDefense.mitigate(bot, mob, false, 100));
    }

    @Test
    void rejectedGuardDoesNotPlayACastAndFailedMovementDoesNotSpendMp() {
        CompanionRoster.register(ID);
        when(bot.getJob()).thenReturn(Job.BISHOP);
        when(bot.getMap()).thenReturn(mock(MapleMap.class));
        Skill guard = skill(Magician.MAGIC_GUARD, 10, 45);
        try (var movement = mockStatic(GCMovement.class);
             var animations = mockStatic(BotAttackData.class)) {
            animations.when(() -> BotAttackData.stationaryCastMs(Magician.MAGIC_GUARD)).thenReturn(600);
            assertEquals(0, BotBuffEffects.showBuff(bot, Magician.MAGIC_GUARD));
            when(bot.getSkillLevel(guard)).thenReturn((byte) 10);
            assertEquals(0, BotBuffEffects.showBuff(bot, Magician.MAGIC_GUARD));
            movement.verify(() -> GCMovement.broadcastStationaryCast(eq(bot), any(), anyInt()), never());

            when(bot.getMp()).thenReturn(12);
            movement.when(() -> GCMovement.broadcastStationaryCast(eq(bot), any(), eq(600))).thenReturn(false, true);
            assertEquals(0, BotBuffEffects.showBuff(bot, Magician.MAGIC_GUARD));
            verify(bot, never()).addMP(anyInt());
            assertEquals(100, BotDefense.mitigate(bot, mob, true, 100));
            assertEquals(60000, BotBuffEffects.showBuff(bot, Magician.MAGIC_GUARD));
            verify(bot).addMP(-12);
        }
    }

    @Test
    void companionRequiresLearnedMagicGuardAndPaysForOneCastAndOnlyAvailableMp() {
        CompanionRoster.register(ID);
        when(bot.getJob()).thenReturn(Job.BISHOP);
        MapleMap map = mock(MapleMap.class);
        when(bot.getMap()).thenReturn(map);
        when(map.getSpawnedMonstersOnMap()).thenReturn(1);
        Skill guard = skill(Magician.MAGIC_GUARD, 10, 45);
        when(bot.getMp()).thenReturn(11, 32, 20);
        assertNull(BotDefense.castGuard(bot, guard));
        when(bot.getSkillLevel(guard)).thenReturn((byte) 10);
        assertNull(BotDefense.castGuard(bot, guard));
        try (var movement = mockStatic(GCMovement.class)) {
            movement.when(() -> GCMovement.isMapObserved(map)).thenReturn(true);
            BotDefense.maintainGuard(bot);
            BotDefense.maintainGuard(bot);
            assertEquals(80, BotDefense.mitigate(bot, mob, true, 100));
            verify(bot).addMP(-12);
            verify(bot).addMP(-20);
        }
    }

    @Test
    void powerGuardReflectsOnlyContactWithBossAndHpCapsBeforeAchilles() {
        when(bot.getJob()).thenReturn(Job.HERO);
        Skill guard = skill(Fighter.POWER_GUARD, 30, 40);
        skill(Hero.ACHILLES, 30, 850);
        when(mob.getMaxHp()).thenReturn(10000);
        assertNotNull(BotDefense.castGuard(bot, guard));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertEquals(85, BotDefense.mitigate(bot, mob, false, 100));
            effects.verifyNoInteractions();
            assertEquals(51, BotDefense.mitigate(bot, mob, true, 100));
            effects.verify(() -> BotAttackEffects.reflectDamage(bot, mob, 40));
            when(mob.isBoss()).thenReturn(true);
            assertEquals(68, BotDefense.mitigate(bot, mob, true, 100));
            effects.verify(() -> BotAttackEffects.reflectDamage(bot, mob, 20));
            when(mob.getMaxHp()).thenReturn(100);
            assertEquals(76, BotDefense.mitigate(bot, mob, true, 100));
            effects.verify(() -> BotAttackEffects.reflectDamage(bot, mob, 10));
        }
    }

    @Test
    void powerGuardDamagesTheLiveAttackerAndRespectsProtectedBosses() {
        when(bot.getJob()).thenReturn(Job.FIGHTER);
        when(bot.getWorldServer()).thenReturn(mock(World.class));
        MapleMap map = mock(MapleMap.class);
        when(bot.getMap()).thenReturn(map);
        when(mob.isAlive()).thenReturn(true);
        when(mob.getStats()).thenReturn(mock(MonsterStats.class));
        when(mob.getMaxHp()).thenReturn(1000);
        when(mob.getObjectId()).thenReturn(42);
        when(map.getMapObject(42)).thenReturn(mob);
        assertNotNull(BotDefense.castGuard(bot, skill(Fighter.POWER_GUARD, 30, 40)));
        assertEquals(60, BotDefense.mitigate(bot, mob, true, 100));
        when(mob.getId()).thenReturn(5090000);
        BotDefense.mitigate(bot, mob, true, 100);
        verify(mob, times(1)).damage(bot, 40, false);
        verify(map, times(1)).broadcastMessage(eq(bot), any(), eq(false));
    }

    @Test
    void mesoGuardSpendsOnlyCompanionMesosAndEndsOnInsufficientBalance() {
        when(bot.getJob()).thenReturn(Job.SHADOWER);
        Skill guard = skill(ChiefBandit.MESO_GUARD, 20, 78);
        when(guard.getMaxLevel()).thenReturn(20);
        assertNotNull(BotDefense.castGuard(bot, guard));
        assertEquals(50, BotDefense.mitigate(bot, mob, false, 100));
        verify(bot, never()).gainMeso(anyInt(), anyBoolean());

        BotDefense.clearBot(ID);
        CompanionRoster.register(ID);
        when(bot.getSkillLevel(guard)).thenReturn((byte) 20);
        when(bot.getMp()).thenReturn(100);
        when(bot.getMeso()).thenReturn(0, 100, 100, 15);
        assertNull(BotDefense.castGuard(bot, guard));
        assertNotNull(BotDefense.castGuard(bot, guard));
        assertEquals(50, BotDefense.mitigate(bot, mob, true, 100));
        verify(bot).gainMeso(-39, false);
        assertEquals(50, BotDefense.mitigate(bot, mob, true, 100));
        verify(bot).gainMeso(-15, false);
        assertEquals(100, BotDefense.mitigate(bot, mob, true, 100));
    }
}
