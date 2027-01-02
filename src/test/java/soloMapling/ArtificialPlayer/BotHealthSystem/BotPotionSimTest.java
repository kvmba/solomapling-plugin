package soloMapling.ArtificialPlayer.BotHealthSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.manager.ServerManager;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.companion.CompanionRoster;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BotPotionSimTest {
    @ParameterizedTest
    @CsvSource({
            "BEGINNER,1,50", "BEGINNER,9,162", "MAGICIAN,8,148", "WARRIOR,10,401",
            "WARRIOR,12,453", "WARRIOR,13,487", "WARRIOR,16,657",
            "DAWNWARRIOR1,11,431", "ARAN1,10,401", "ARAN3,70,3811", "ARAN4,120,6436",
            "BLAZEWIZARD1,10,176", "BLAZEWIZARD2,30,416", "THUNDERBREAKER2,31,1154",
            "FIGHTER,30,1906", "CRUSADER,70,4871", "HERO,120,8496", "DARKKNIGHT,200,13776",
            "CLERIC,30,412", "IL_MAGE,70,892", "BISHOP,120,1492", "FP_ARCHMAGE,200,2452",
            "HUNTER,30,1066", "SNIPER,70,2271", "HERMIT,70,2271", "SHADOWER,200,5456",
            "BRAWLER,30,1126", "BRAWLER,31,1154", "MARAUDER,70,3597", "BUCCANEER,200,11072",
            "OUTLAW,70,2451", "CORSAIR,200,6026"
    })
    void matchesMeanLevelAndAdvancementGains(Job job, int level, int expected) {
        assertEquals(expected, BotPotionSim.baseMaxHp(job, level));
    }

    @Test
    void fillsEquippedPoolOnlyAtInitializationAndSkipsPersistentCharacters() {
        int id = 999;
        try (var host = mockStatic(ServerManager.class);
             var attacks = mockStatic(BotAttackDriver.class);
             var movement = mockStatic(GCMovement.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(mock(ApplicationContext.class, RETURNS_DEEP_STUBS));
            Character bot = mock(Character.class);
            when(bot.getId()).thenReturn(id);
            when(bot.getMap()).thenReturn(mock(MapleMap.class));
            when(bot.isAlive()).thenReturn(true);
            when(bot.getLevel()).thenReturn(70);
            when(bot.getJob()).thenReturn(Job.HERMIT);
            when(bot.getMaxHp()).thenReturn(2271);
            when(bot.getHp()).thenReturn(2391);
            when(bot.getCurrentMaxHp()).thenReturn(2391);
            CompanionRoster.register(id);
            try {
                new BotPotionSim().tick(bot);
                verify(bot, never()).updateMaxHp(anyInt());
                verify(bot, never()).updateHp(anyInt());
            } finally {
                CompanionRoster.unregister(id);
            }
            BotPotionSim.initializeTemplate(bot);
            new BotPotionSim().tick(bot);
            // New role, injured and due for a level-up: only a normal 30% sip is allowed.
            when(bot.getHp()).thenReturn(500);
            when(bot.getLevel()).thenReturn(71);
            when(bot.getCurrentMaxHp()).thenReturn(2413);
            new BotPotionSim().tick(bot);
            var order = inOrder(bot);
            order.verify(bot).updateMaxHp(2271);
            order.verify(bot).updateHp(2391);
            order.verify(bot).updateMaxHp(2293);
            order.verify(bot).updateHp(1223);
            verify(bot, times(2)).updateHp(anyInt());
        }
    }

    @Test
    void criticalHpInterruptsTheCalmDelayWithoutAllowingBackToBackSips() {
        BotPotionSim potions = new BotPotionSim();
        assertTrue(potions.claimSip(990, 1000, 0));
        assertFalse(potions.claimSip(50, 1000, 2999));
        assertFalse(potions.claimSip(301, 1000, 3000));
        assertTrue(potions.claimSip(300, 1000, 3000));
        assertFalse(potions.claimSip(50, 1000, 3001));
    }

    @ParameterizedTest
    @CsvSource({
            "CRUSADER,70,FIGHTER,35,2236",
            "WARRIOR,10,FIGHTER,35,2236",
            "FIGHTER,50,FIGHTER,35,2236",
            "CRUSADER,70,FP_WIZARD,50,652"
    })
    void rerolledSpawnsStartAtTheirFinalEquippedHpBeforeAnyTick(
            Job oldJob, int oldLevel, Job job, int level, int expected) {
        try (var host = mockStatic(ServerManager.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(mock(ApplicationContext.class, RETURNS_DEEP_STUBS));
            Character bot = mock(Character.class);
            int oldBase = BotPotionSim.baseMaxHp(oldJob, oldLevel);
            when(bot.getId()).thenReturn(999);
            when(bot.getJob()).thenReturn(oldJob);
            when(bot.getLevel()).thenReturn(oldLevel);
            when(bot.getMaxHp()).thenReturn(oldBase);
            // Removing the first set of gear temporarily clamps HP to the old base.
            when(bot.getHp()).thenReturn(oldBase + 50, oldBase);
            when(bot.getCurrentMaxHp()).thenReturn(oldBase + 50, oldBase, expected + 120);
            BotPotionSim.reassignCareer(bot, () -> {
                when(bot.getJob()).thenReturn(job);
                when(bot.getLevel()).thenReturn(level);
            });
            var order = inOrder(bot);
            order.verify(bot).updateMaxHp(expected);
            order.verify(bot).updateHp(expected + 120);
        }
    }

    @Test
    void careerOverridePreservesInjuriesIndependentGainsAndCompanionProgression() {
        try (var host = mockStatic(ServerManager.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(mock(ApplicationContext.class, RETURNS_DEEP_STUBS));
            Character bot = mock(Character.class);
            when(bot.getId()).thenReturn(999);
            when(bot.getLevel()).thenReturn(70);
            when(bot.getJob()).thenReturn(Job.CRUSADER);
            when(bot.getMaxHp()).thenReturn(4871);
            when(bot.getCurrentMaxHp()).thenReturn(4871);
            when(bot.getHp()).thenReturn(300);
            BotPotionSim.reassignCareer(bot, () -> when(bot.getJob()).thenReturn(Job.IL_MAGE));
            verify(bot).updateMaxHp(892);

            when(bot.getMaxHp()).thenReturn(892);
            when(bot.getCurrentMaxHp()).thenReturn(892);
            when(bot.getHp()).thenReturn(892);
            BotPotionSim.reassignCareer(bot, () -> {
                when(bot.getJob()).thenReturn(Job.CRUSADER);
                when(bot.getHp()).thenReturn(0);
            });
            verify(bot).updateMaxHp(4871);

            when(bot.getMaxHp()).thenReturn(6000);
            when(bot.getCurrentMaxHp()).thenReturn(6000);
            when(bot.getHp()).thenReturn(6000);
            BotPotionSim.reassignCareer(bot, () -> when(bot.getJob()).thenReturn(Job.IL_MAGE));
            CompanionRoster.register(999);
            try {
                BotPotionSim.reassignCareer(bot, () -> {
                    when(bot.getJob()).thenReturn(Job.HERO);
                    when(bot.getLevel()).thenReturn(120);
                });
            } finally {
                CompanionRoster.unregister(999);
            }
            verify(bot, times(2)).updateMaxHp(anyInt());
            verify(bot, never()).updateHp(anyInt());
        }
    }
}
