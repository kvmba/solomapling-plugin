package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Disease;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.WeaponType;
import org.gms.client.status.MonsterStatus;
import org.gms.client.status.MonsterStatusEffect;
import org.gms.constants.game.CharacterStance;
import org.gms.constants.skills.Bandit;
import org.gms.constants.skills.Brawler;
import org.gms.constants.skills.ChiefBandit;
import org.gms.constants.skills.Fighter;
import org.gms.constants.skills.Hunter;
import org.gms.constants.skills.Rogue;
import org.gms.config.GameConfig;
import org.gms.dao.entity.GameConfigDO;
import org.gms.manager.ServerManager;
import org.gms.net.packet.Packet;
import org.gms.property.ServiceProperty;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.life.LifeFactory;
import org.gms.server.life.MobSkill;
import org.gms.server.life.MonsterInformationProvider;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.FootholdTree;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import org.gms.server.maps.Rope;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackData;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackEffects;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackProfile.Route;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffEffects;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotEnergyCharge;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotFinalAttack;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotGroundMists;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotMesoBomb;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotShadowMeso;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotShadowWeb;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.ArtificialPlayer.BotGrindSystem.CombatSpacing;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindBrain;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindStyle;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotDeath;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiStages;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePqData;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;
import soloMapling.MapVFX.CustomReactor;
import soloMapling.server.BotTiming;

import java.awt.Point;
import java.awt.Rectangle;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackEffects.StrikeResult.*;

/** Behavioural regressions from the review of 2f37975 / 17d4145. */
class LpqReviewRegressionTest {
    private static final int BOT_ID = 891001;
    private Character bot;
    private BotMovementState state;
    @TempDir static Path navigationCache;
    private static Path originalNavigationCache;

    @BeforeAll
    static void bootHost() throws Exception {
        originalNavigationCache = BotNavigationGraphProvider.cacheDir();
        BotNavigationGraphProvider.setCacheDir(navigationCache);
        ApplicationContext context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        ConfigService config = mock(ConfigService.class);
        when(config.loadGameConfigs()).thenReturn(List.of());
        when(context.getBean(ConfigService.class)).thenReturn(config);
        ServiceProperty properties = mock(ServiceProperty.class);
        when(properties.getLanguage()).thenReturn("zh-CN");
        when(context.getBean(ServiceProperty.class)).thenReturn(properties);
        var messages = mock(org.springframework.context.MessageSource.class);
        when(messages.getMessage(anyString(), any(Object[].class), any(java.util.Locale.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        for (String name : List.of("messageSource", "logSource", "exceptionSource")) {
            when(context.getBean(name, org.springframework.context.MessageSource.class)).thenReturn(messages);
        }
        Method setter = ServerManager.class.getDeclaredMethod("setApplicationContext", ApplicationContext.class);
        setter.setAccessible(true);
        setter.invoke(new ServerManager(), context);
        GameConfigDO interval = new GameConfigDO();
        interval.setConfigType("server"); interval.setConfigSubType("0");
        interval.setConfigCode("update_interval"); interval.setConfigValue("100");
        interval.setConfigClazz("java.lang.Long");
        GameConfig.add(interval);
        org.gms.net.server.Server.getInstance();
    }

    @AfterAll
    static void restoreNavigationCache() {
        BotNavigationGraphProvider.setCacheDir(originalNavigationCache);
    }

    @BeforeEach
    void useClock() {
        MovementClock.useVirtual(1_000_000L);
    }

    @AfterEach
    void releaseState() throws Exception {
        states().remove(BOT_ID);
        PqActions.clearSeekState(BOT_ID);
        PqActions.clearReactorBeat(BOT_ID);
        LudiStages.releaseRoomState(BOT_ID);
        BotAttackDriver.clearBot(BOT_ID);
        BotAuraState.clearBot(BOT_ID);
        BotEnergyCharge.clearBot(BOT_ID);
        MovementClock.reset();
    }

    @Test
    void aSecondFallIntoTheSamePitIsRescuedAfterCooldown() throws Exception {
        MapleMap map = map(922019971);
        floor(map, 1, -100, 0, 100);
        floor(map, 2, -100, -500, 100);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.moveTarget = new Point(0, -500);
        assertTrue(BotMovementManager.selfHealDeadPit(state));
        assertEquals(new Point(0, -500), bot.getPosition());

        BotPhysicsEngine.teleportTo(state, bot, new Point(0, 0));
        BotMovementManager.resetEntryStateAfterTeleport(state);
        state.moveTarget = new Point(0, -500);
        assertFalse(BotMovementManager.selfHealDeadPit(state), "rescue cooldown still applies");
        state.unstuckCooldownMs = 0;
        assertTrue(BotMovementManager.selfHealDeadPit(state), "a cached dead verdict still requires rescue");
        assertEquals(new Point(0, -500), bot.getPosition());
    }

    @ParameterizedTest
    @CsvSource({
            "CLOSE, 0, 0, 300",
            "RANGED, 0, 2060000, 325",       // Basic bow shot
            "RANGED, 3001005, 2060000, 325", // Double Shot
            "RANGED, 4001344, 2070000, 325", // Lucky Seven
            "RANGED, 3111004, 2060000, 300", // Arrow Rain: no horizontal flight
            "MAGIC, 2001004, 0, 325",       // Energy Bolt
            "MAGIC, 2101004, 0, 325",       // Fire Arrow
            "MAGIC, 2301005, 0, 325",       // Holy Arrow
            "MAGIC, 2321007, 0, 325",       // Angel Ray
            "MAGIC, 2001005, 0, 0",         // Magic Claw
            "MAGIC, 2201005, 0, 0"          // Thunderbolt
    })
    void everyActiveAttackRouteRelaysTheLargestDecodedLineAtImpact(Route route, int skill, int projectile,
                                                                  long impactDelay) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        Monster mob = monster(9300005, 99170, new Point(30, 0));
        inject(map, bot);
        inject(map, mob);
        when(mob.getStati(any())).thenReturn(null);
        int criticalLine = BotAttackData.encodeCritLine(150);
        int criticalDamage = BotAttackData.decodeDamageLine(criticalLine);
        Map<Monster, List<Integer>> hits = Map.of(mob, List.of(0, criticalLine, 50));
        try (var timer = mockStatic(BotTiming.class)) {
            var result = switch (route) {
                case CLOSE -> BotAttackEffects.meleeStrike(bot, hits, skill, 0, 5, 0, 4, (short) 300);
                case RANGED -> BotAttackEffects.rangedStrike(bot, hits, skill, skill == 0 ? 0 : 1,
                        projectile, 22, 0, 4, (short) 300);
                case MAGIC -> BotAttackEffects.magicStrike(bot, hits, skill, 1, 28, 0, 4, (short) 300);
            };
            if (impactDelay == 0) {
                assertEquals(HIT, result);
                timer.verifyNoInteractions();
            } else {
                assertEquals(PENDING, result);
                verify(mob, never()).damage(any(), anyInt(), anyBoolean());
                verify(mob, never()).showHitReaction(any(), anyInt(), anyInt());
                var impact = ArgumentCaptor.forClass(Runnable.class);
                timer.verify(() -> BotTiming.after(eq(impactDelay), impact.capture()));
                impact.getValue().run();
            }
        }
        verify(mob).damage(bot, criticalDamage + 50, false);
        verify(mob).showHitReaction(bot, criticalDamage, impactDelay == 0 ? 300 : 0);
    }

    private enum FarthestTarget { HIT, DESPAWNED_BEFORE_IMPACT, DESPAWNED_DURING_IMPACT }

    @ParameterizedTest
    @CsvSource({"-1, HIT", "1, DESPAWNED_BEFORE_IMPACT", "1, DESPAWNED_DURING_IMPACT"})
    void backspinDisplacesToTheFarthestMobThatWasHit(int side, FarthestTarget farthest) throws Exception {
        MapleMap map = attackMap();
        Point origin = new Point(300, 0);
        createBot(map, origin, Job.BRAWLER);
        state.alertResetScheduled = true;
        ObserverTracker.markObservedNow(map);
        GCMovement.move(bot, 700, 0);

        Monster near = monster(9300005, 99170, new Point(origin.x + side * 30, 0));
        Monster middle = monster(9300005, 99171, new Point(origin.x + side * 60, 0));
        Monster far = monster(9300005, 99172, new Point(origin.x + side * 90, 0));
        Monster outsideCap = monster(9300005, 99173, new Point(origin.x + side * 120, 0));
        inject(map, bot);
        for (Monster mob : List.of(outsideCap, middle, far, near)) {
            inject(map, mob);
            when(mob.getStati(MonsterStatus.SHOWDOWN)).thenReturn(null);
        }

        Monster landing = farthest == FarthestTarget.HIT ? far : middle;
        Point destination = landing.getPosition();
        when(landing.dropsDisabled()).thenReturn(true);
        when(landing.damage(eq(bot), anyInt(), eq(false))).thenReturn(true);
        doAnswer(inv -> {
            map.removeMapObject(landing);
            return null;
        }).when(map).killMonster(landing, bot, false, 1);
        if (farthest == FarthestTarget.DESPAWNED_DURING_IMPACT) {
            when(far.dropsDisabled()).thenAnswer(inv -> {
                map.removeMapObject(far);
                return true;
            });
        }

        try (var timer = mockStatic(BotTiming.class); var attacks = mockStatic(BotAttack.class)) {
            attacks.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(WeaponType.KNUCKLE);
            var attack = farthest == FarthestTarget.HIT ? BotAttackDriver.botAttack(bot) : BotAttackDriver.forceAoe(bot);
            assertTrue(attack.pending(), attack.reason());
            assertEquals(origin, bot.getPosition());
            long attackUntil = state.attackMovementLockUntilMs;
            if (farthest == FarthestTarget.DESPAWNED_BEFORE_IMPACT) map.removeMapObject(far);

            var impact = ArgumentCaptor.forClass(Runnable.class);
            timer.verify(() -> BotTiming.after(eq(320L), impact.capture()));
            MovementClock.advance(320);
            try (var config = mockStatic(GameConfig.class)) {
                impact.getValue().run();
            }

            verify(map).killMonster(landing, bot, false, 1);
            verify(outsideCap, never()).damage(any(), anyInt(), anyBoolean());
            if (farthest != FarthestTarget.HIT) verify(far, never()).damage(any(), anyInt(), anyBoolean());
            assertEquals(destination, bot.getPosition());
            assertEquals(destination.x, state.lastBroadcastX);
            assertEquals(-side, state.facingDir);
            assertEquals(attackUntil, state.attackMovementLockUntilMs);
            assertEquals(new Point(700, 0), state.moveTarget);
            tick();
            assertEquals(destination, bot.getPosition(), "chase must wait for the rest of the attack animation");
        }
    }

    @Test
    void aLateBackspinDisplacementRestartsTheCoarseWalkFromTheLanding() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BRAWLER);
        inject(map, bot);
        GCMovement.move(bot, 700, 0);
        runTick();
        assertTrue(state.coarseActive);
        MovementClock.advance(500);
        runTick();

        Point destination = new Point(bot.getPosition().x + 120, 0);
        GCMovement.displaceOnHit(bot, map, destination);
        assertEquals(destination, bot.getPosition());
        runTick();
        assertEquals(destination, bot.getPosition(), "the next walk must start from the landing");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, Brawler.BACK_SPIN_BLOW})
    void aMissDoesNotCauseHitReactionOrDisplacement(int skillId) throws Exception {
        MapleMap map = attackMap();
        Point origin = new Point(0, 0);
        createBot(map, origin, Job.BEGINNER);
        state.alertResetScheduled = true;
        Monster mob = monster(9300005, 99171, new Point(30, 0));
        inject(map, bot);
        inject(map, mob);
        when(mob.getStati(any())).thenReturn(null);
        try (var timer = mockStatic(BotTiming.class)) {
            assertEquals(PENDING, BotAttackEffects.meleeStrike(bot, Map.of(mob, List.of(0, 0)),
                    skillId, skillId == 0 ? 0 : 20, 5, 0, 4, (short) 300));
            var impact = ArgumentCaptor.forClass(Runnable.class);
            timer.verify(() -> BotTiming.after(eq(300L), impact.capture()));
            impact.getValue().run();
        }
        verify(mob).damage(bot, 0, false);
        verify(mob, never()).showHitReaction(any(), anyInt(), anyInt());
        assertEquals(origin, bot.getPosition());
    }

    @Test
    void nearerProjectilesLandFirstAndTheFarMobCannotDieEarly() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        Monster near = monster(9300005, 99174, new Point(120, 0));
        Monster far = monster(9300005, 99175, new Point(360, 0));
        inject(map, bot);
        inject(map, near);
        inject(map, far);
        when(near.getStati(any())).thenReturn(null);
        when(far.getStati(any())).thenReturn(null);
        when(far.dropsDisabled()).thenReturn(true);
        when(far.damage(bot, 150, false)).thenReturn(true);
        doNothing().when(map).killMonster(far, bot, false, 1);
        try (var timer = mockStatic(BotTiming.class); var config = mockStatic(GameConfig.class)) {
            assertEquals(PENDING, BotAttackEffects.rangedStrike(bot, Map.of(near, List.of(100), far, List.of(150)),
                    3201005, 1, 2061000, 23, 0, 4, (short) 340));
            var impact = ArgumentCaptor.forClass(Runnable.class);
            timer.verify(() -> BotTiming.after(eq(440L), impact.capture()));
            verify(near, never()).damage(any(), anyInt(), anyBoolean());
            impact.getValue().run();
            verify(near).damage(bot, 100, false);
            verify(near).showHitReaction(bot, 100, 0);
            verify(far, never()).damage(any(), anyInt(), anyBoolean());
            verify(map, never()).killMonster(eq(far), any(), anyBoolean(), anyInt());

            timer.verify(() -> BotTiming.after(eq(640L), impact.capture()));
            impact.getValue().run();
            verify(far).damage(bot, 150, false);
            verify(map).killMonster(far, bot, false, 1);
            verify(far, never()).showHitReaction(any(), anyInt(), anyInt());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void arrowBombRollsStunForEachDamagingImpact(boolean secondRoll) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.HUNTER);
        state.alertResetScheduled = true;
        Monster near = monster(9300005, 99181, new Point(120, 0));
        Monster far = monster(9300005, 99182, new Point(240, 0));
        Monster missed = monster(9300005, 99183, new Point(360, 0));
        inject(map, bot);
        for (Monster mob : List.of(near, far, missed)) {
            inject(map, mob);
            when(mob.getStati(any())).thenReturn(null);
        }
        Skill skill = mock(Skill.class);
        StatEffect effect = mock(StatEffect.class);
        when(skill.getId()).thenReturn(Hunter.ARROW_BOMB);
        when(skill.getMaxLevel()).thenReturn(30);
        when(skill.getEffect(30)).thenReturn(effect); // level-40 Hunter reaches the WZ cap
        when(effect.getMonsterStati()).thenReturn(Map.of(MonsterStatus.STUN, 1));
        when(effect.getDuration()).thenReturn(6_000);
        when(effect.makeChanceResult()).thenReturn(true, secondRoll);

        try (var timer = mockStatic(BotTiming.class); var skills = mockStatic(SkillFactory.class)) {
            skills.when(() -> SkillFactory.getSkill(Hunter.ARROW_BOMB)).thenReturn(skill);
            assertEquals(PENDING, BotAttackEffects.rangedStrike(bot,
                    Map.of(near, List.of(100), far, List.of(BotAttackData.encodeCritLine(100)), missed, List.of(0)),
                    Hunter.ARROW_BOMB, 20, 2060000, 22, 0, 4, (short) 340));
            verify(effect, never()).makeChanceResult();

            var impact = ArgumentCaptor.forClass(Runnable.class);
            timer.verify(() -> BotTiming.after(eq(440L), impact.capture()));
            impact.getValue().run();
            var stun = ArgumentCaptor.forClass(MonsterStatusEffect.class);
            verify(near).applyStatus(eq(bot), stun.capture(), eq(false), eq(6_000L));
            assertSame(skill, stun.getValue().getSkill());
            assertEquals(Map.of(MonsterStatus.STUN, 1), stun.getValue().getStati());
            verify(far, never()).applyStatus(any(), any(), anyBoolean(), anyLong());

            timer.verify(() -> BotTiming.after(eq(540L), impact.capture()));
            impact.getValue().run();
            timer.verify(() -> BotTiming.after(eq(640L), impact.capture()));
            impact.getValue().run();
            verify(far, times(secondRoll ? 1 : 0)).applyStatus(eq(bot), any(), eq(false), eq(6_000L));
            verify(missed, never()).applyStatus(any(), any(), anyBoolean(), anyLong());
            verify(effect, times(2)).makeChanceResult();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"dead", "replaced", "defeated", "despawned", "warped"})
    void pendingHitsRequireALivingAttackerAndTheOriginalTarget(String change) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        Monster mob = monster(9300005, 99176, new Point(30, 0));
        inject(map, bot);
        inject(map, mob);
        try (var timer = mockStatic(BotTiming.class)) {
            assertEquals(PENDING, BotAttackEffects.meleeStrike(bot, Map.of(mob, List.of(100)),
                    0, 0, 5, 0, 4, (short) 300));
            switch (change) {
                case "dead" -> when(mob.isAlive()).thenReturn(false);
                case "replaced" -> inject(map, monster(9300005, mob.getObjectId(), mob.getPosition()));
                case "defeated" -> when(bot.isAlive()).thenReturn(false);
                case "despawned" -> map.removeMapObject(bot.getObjectId());
                case "warped" -> {
                    MapleMap anotherInstance = map(map.getId());
                    when(bot.getMap()).thenReturn(anotherInstance);
                }
            }
            var impact = ArgumentCaptor.forClass(Runnable.class);
            timer.verify(() -> BotTiming.after(eq(300L), impact.capture()));
            impact.getValue().run();
        }
        verify(mob, never()).damage(any(), anyInt(), anyBoolean());
    }

    @ParameterizedTest
    @CsvSource({"30, true", "-80, false", "240, false"})
    void followUpWaitsForTheMainSwingAndRechecksReach(int impactX, boolean inReach) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.FIGHTER);
        state.alertResetScheduled = true;
        Monster mob = monster(9300005, 99177, new Point(30, 0));
        inject(map, bot);
        inject(map, mob);
        when(mob.getStati(any())).thenReturn(null);
        try (var timer = mockStatic(BotTiming.class);
             var finalAttack = mockStatic(BotFinalAttack.class, invocation -> invocation.getMethod().getName()
                     .equals("maybeTrigger") ? null : invocation.callRealMethod());
             var attack = mockStatic(BotAttack.class)) {
            attack.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(WeaponType.SWORD1H);
            var result = BotAttackDriver.forceSingle(bot);
            assertTrue(result.hit());
            assertTrue(result.pending());
            assertFalse(result.killed());
            finalAttack.verify(() -> BotFinalAttack.maybeTrigger(any(), anyInt(), anyInt(), anyInt(), any()), never());
            var impact = ArgumentCaptor.forClass(Runnable.class);
            timer.verify(() -> BotTiming.after(eq(300L), impact.capture()));
            when(mob.getPosition()).thenReturn(new Point(impactX, 0));
            impact.getValue().run();
            verify(mob).damage(eq(bot), anyInt(), eq(false));
            finalAttack.verify(() -> BotFinalAttack.maybeTrigger(eq(bot), eq(Fighter.FINAL_ATTACK_SWORD),
                    anyInt(), anyInt(), eq(mob)), times(inReach ? 1 : 0));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void passiveAndExternalHitsUseTheSameReactionPath(boolean passive) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Monster mob = monster(9300005, 99172, new Point(30, 0));
        when(mob.getStati(any())).thenReturn(null);
        assertFalse(passive ? BotAttackEffects.bodyStrike(bot, mob, 150)
                : BotAttackEffects.applyExternalHit(bot, mob, 150));
        verify(mob).damage(bot, 150, false);
        verify(mob).showHitReaction(bot, 150, 0);
    }

    @Test
    void aKillingBlowUsesTheDeathAnimationNotAPendingHit() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Monster mob = monster(9300005, 99173, new Point(30, 0));
        when(mob.getStati(any())).thenReturn(null);
        when(mob.dropsDisabled()).thenReturn(true);
        when(mob.damage(bot, 150, false)).thenReturn(true);
        doNothing().when(map).killMonster(mob, bot, false, 1);
        try (var config = mockStatic(GameConfig.class)) {
            assertTrue(BotAttackEffects.applyExternalHit(bot, mob, 150));
        }
        verify(map).killMonster(mob, bot, false, 1);
        verify(mob, never()).showHitReaction(any(), anyInt(), anyInt());
    }

    @Test
    void mobHitFramesComeFromTheRealWzIncludingVisualLinksAndStationaryBosses() {
        try (var drops = mockStatic(MonsterInformationProvider.class)) {
            drops.when(MonsterInformationProvider::getInstance)
                    .thenReturn(mock(MonsterInformationProvider.class));
            Monster snail = LifeFactory.getMonster(100100);
            assertNotNull(snail);
            assertEquals(1, snail.getStats().getPushedDamage());
            assertEquals(1, snail.getStats().getHitAnimationCount());
            assertTrue(snail.getStats().getHitAnimationTime(0) > 0);

            Monster linked = LifeFactory.getMonster(9300005);
            Monster visual = LifeFactory.getMonster(3110102);
            assertNotNull(linked);
            assertNotNull(visual);
            assertTrue(linked.getStats().getHitAnimationCount() > 0);
            assertEquals(visual.getStats().getHitAnimationTime(0),
                    linked.getStats().getHitAnimationTime(0));
            Monster zakum = LifeFactory.getMonster(8800000);
            assertNotNull(zakum);
            assertEquals(0, zakum.getStats().getHitAnimationCount(),
                    "a stationary boss must not acquire an ordinary hit movement");
        }
    }

    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"BEGINNER", "HUNTER", "CLERIC"})
    void anAttackPausesTheLiveChaseAndResumesAfterTheAnimation(Job job) throws Exception {
        MapleMap map = map(922019994);
        floor(map, 1, -100, 0, 800);
        createBot(map, new Point(0, 0), job);
        state.alertResetScheduled = true; // virtual time: no real delayed alert-reset task
        AtomicInteger arrivals = new AtomicInteger();
        GCMovement.move(bot, 600, 0, arrivals::incrementAndGet);
        state.moveDir = 1;
        BotPhysicsEngine.applyGroundMotion(state, bot, BotPhysicsEngine.findGroundFoothold(map, bot.getPosition()));
        assertNotEquals(0, state.movementVelX, "start with a real walk already in flight");
        Point attackPosition = new Point(bot.getPosition());
        inject(map, monster(9300005, 99150, new Point(attackPosition.x + 50, 0)));

        assertTrue(BotAttackDriver.forceSingle(bot).hit());
        assertEquals(0.0, state.hspeed);
        assertEquals(0, state.moveDir);
        assertEquals(0, state.movementVelX);
        assertEquals(new Point(600, 0), state.moveTarget, "the attack pauses rather than cancels the order");
        GCMovement.jumpInPlace(bot);
        GCMovement.jumpToward(bot, 1);
        assertFalse(state.inAir, "a new jump must not start halfway through a grounded attack");
        while (MovementClock.nowMs() < state.attackMovementLockUntilMs) {
            tick();
            assertEquals(attackPosition, bot.getPosition(), "must not slide through the swing");
            assertEquals(0, state.stuckMs, "the animation hold is not a navigation stall");
        }
        tick();
        assertTrue(bot.getPosition().x > attackPosition.x, "walking resumes when the lock expires");
        for (int frame = 0; frame < 200 && arrivals.get() == 0; frame++) tick();
        assertEquals(1, arrivals.get(), "the paused move retains its arrival callback");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void climbingRejectsActiveCombatAndCosmeticAttacks(boolean ladder) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, -50), Job.BEGINNER);
        BotPhysicsEngine.attachToRope(state, bot, new Rope(0, -200, 0, ladder), -50);
        Monster mob = monster(9300005, 99151, new Point(30, -50));
        inject(map, mob);
        Map<Monster, List<Integer>> hits = Map.of(mob, List.of(100));
        clearInvocations(map);

        assertFalse(BotAttackDriver.botAttack(bot).hit());
        assertFalse(BotAttackDriver.forceSingle(bot).hit());
        assertFalse(BotAttackDriver.forceAoe(bot).hit());
        assertFalse(BotAttackDriver.forceUltimate(bot).hit());
        BotAttack.basicSwing(bot);
        BotAttack.skillSwing(bot, 1001004);
        BotAttack.rangedSwing(bot, 3001004);
        BotAttack.magicSwing(bot, 2001004);
        assertEquals(REJECTED, BotAttackEffects.meleeStrike(bot, hits, 0, 0, 5, 0, 4, (short) 300));
        assertEquals(REJECTED, BotAttackEffects.rangedStrike(bot, hits, 3001004, 1, 0, 22, 0, 4, (short) 300));
        assertEquals(REJECTED, BotAttackEffects.magicStrike(bot, hits, 2001004, 1, 28, 0, 4, (short) 300));
        when(bot.getLevel()).thenReturn(120);
        when(bot.getJob()).thenReturn(Job.FIGHTER);
        BotFinalAttack.maybeTrigger(bot, Fighter.FINAL_ATTACK_SWORD, 5, 0, mob);
        when(bot.getJob()).thenReturn(Job.CHIEFBANDIT);
        assertNull(BotMesoBomb.tryDetonate(bot, false, mob));
        when(bot.getJob()).thenReturn(Job.HERMIT);
        assertNull(BotShadowMeso.tryThrow(bot, WeaponType.CLAW, false, mob));
        assertNull(BotShadowWeb.tryCast(bot, false, mob));
        when(bot.getJob()).thenReturn(Job.FP_MAGE);
        assertNull(BotGroundMists.tryCast(bot, false, mob));
        assertFalse(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));

        verify(map, never()).broadcastMessage(eq(bot), any(Packet.class), eq(false));
        verify(mob, never()).damage(any(Character.class), anyInt(), anyBoolean());
        assertEquals(0L, state.attackMovementLockUntilMs);
        assertTrue(state.climbing, "rejecting an attack must not dismount the climber");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void passiveEnergyRetaliationDoesNotInterruptWalkingOrClimbing(int pose) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.MARAUDER);
        when(bot.getLevel()).thenReturn(120);
        when(bot.getEnergyBar()).thenReturn(15_000);
        GCMovement.move(bot, 600, 0);
        if (pose == 0) {
            state.moveDir = 1;
            BotPhysicsEngine.applyGroundMotion(state, bot, BotPhysicsEngine.findGroundFoothold(map, bot.getPosition()));
        } else {
            BotPhysicsEngine.attachToRope(state, bot, new Rope(0, -200, 0, pose == 2), -50);
        }
        Point position = new Point(bot.getPosition());
        int moveDir = state.moveDir;
        int velocity = state.movementVelX;
        double hspeed = state.hspeed;
        Monster mob = monster(9300005, 99153, new Point(30, position.y));
        when(mob.getStati(any())).thenReturn(null);
        clearInvocations(map);

        assertTrue(BotEnergyCharge.claimRetaliationBeat(bot), "a passive retaliation is legal in every pose");
        BotEnergyCharge.strike(bot, mob);

        verify(map).broadcastMessage(eq(bot), any(Packet.class), eq(false));
        verify(mob).damage(eq(bot), intThat(damage -> damage > 0), eq(false));
        assertEquals(position, bot.getPosition());
        assertEquals(pose != 0, state.climbing);
        assertEquals(moveDir, state.moveDir);
        assertEquals(velocity, state.movementVelX);
        assertEquals(hspeed, state.hspeed);
        assertEquals(0L, state.attackMovementLockUntilMs, "a passive retaliation must not arm the active-attack lock");
        assertEquals(new Point(600, 0), state.moveTarget);
    }

    @Test
    void aRopeGrabBetweenAttackPreparationAndBroadcastRejectsTheStrike() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Monster mob = monster(9300005, 99152, new Point(30, 0));
        Packet packet = mock(Packet.class);
        clearInvocations(map);
        try (var packets = mockStatic(org.gms.util.PacketCreator.class)) {
            packets.when(() -> org.gms.util.PacketCreator.closeRangeAttack(eq(bot), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyMap(), anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                BotPhysicsEngine.attachToRope(state, bot, new Rope(0, -200, 0, false), -50);
                return packet;
            });
            assertEquals(REJECTED, BotAttackEffects.meleeStrike(bot, Map.of(mob, List.of(100)),
                    0, 0, 5, 0, 4, (short) 300));
        }
        verify(map, never()).broadcastMessage(eq(bot), any(Packet.class), eq(false));
        verify(mob, never()).damage(any(Character.class), anyInt(), anyBoolean());
        assertTrue(state.climbing);
    }

    @Test
    void aGroundedAttackPublishesItsStopBeforeTheAttackUnderThePhysicsLock() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        state.moveDir = 1;
        state.movementVelX = 140;
        state.hspeed = 7.0;
        ObserverTracker.markObservedNow(map);
        Packet attack = mock(Packet.class);
        clearInvocations(map);
        doAnswer(inv -> {
            assertTrue(state.lock.isHeldByCurrentThread(), "pose check, stop and attack share the physics lock");
            assertEquals(0, state.movementVelX);
            return null;
        }).when(map).broadcastMessage(eq(bot), any(Packet.class), eq(false));

        assertTrue(GCMovement.broadcastActiveAttack(bot, attack, 800));

        var order = inOrder(map);
        order.verify(map).broadcastMessage(eq(bot), argThat(packet -> packet != attack), eq(false));
        order.verify(map).broadcastMessage(bot, attack, false);
    }

    @ParameterizedTest
    @CsvSource({
            "-1,  0,  150,    0,  1",
            " 1,  0, -150,    0, -1",
            "-1,  0, -150,    0, -1",
            "-1,  0,    0, -100, -1",
            " 1, -1,  150,    0,  1",
            "-1,  1,  150,    0,  1",
            " 1, -1,    0, -100, -1"
    })
    void mageFacesTheBlinkAtTakeoffAndAfterLanding(int facing, int walk, int x, int y, int expected) throws Exception {
        MapleMap map = spy(map(922019947));
        floor(map, 1, -200, 0, 200);
        floor(map, 2, -200, -100, 200);
        createBot(map, new Point(), Job.CLERIC);
        ObserverTracker.markObservedNow(map);
        state.moveDir = walk;
        GCMovement.face(bot, facing < 0);
        clearInvocations(map, bot);

        assertTrue(GCMovement.teleport(bot, x, y));
        assertEquals(new Point(x, y), bot.getPosition());
        assertEquals(expected, state.facingDir);
        int stance = expected < 0 ? CharacterStance.STAND_LEFT_STANCE : CharacterStance.STAND_RIGHT_STANCE;
        verify(bot).setStance(stance);
        assertEquals(stance, BotPhysicsEngine.movementSnapshot(state).stance());

        var packet = ArgumentCaptor.forClass(Packet.class);
        verify(map).broadcastMessage(eq(bot), packet.capture(), eq(false));
        var path = ByteBuffer.wrap(packet.getValue().getBytes()).order(ByteOrder.LITTLE_ENDIAN);
        path.position(10); // MOVE_PLAYER opcode, character id, start position
        boolean turns = (walk != 0 ? walk : facing) != expected;
        assertEquals(turns ? 4 : 3, path.get());
        if (turns) {
            assertEquals(0, path.get()); // absolute frame
            assertEquals(0, path.getInt()); // x, y at origin
            assertEquals(0, path.getInt()); // velocity
            assertEquals(1, path.getShort()); // origin foothold
            assertEquals(stance, path.get());
            assertEquals(BotPhysicsEngine.cfg.TICK_MS, path.getShort());
        }
        assertEquals(stance, path.get(path.position() + 7));  // vanish
        assertEquals(stance, path.get(path.position() + 17)); // reappear
        assertEquals(stance, path.get(path.position() + 31)); // settle
    }

    @Test
    void chakraStopsBeforeItsCastAndResumesTheSameWalkAfterTheBodyAnimation() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.CHIEFBANDIT);
        GCMovement.move(bot, 600, 0);
        tick();
        assertTrue(state.movementVelX > 0);
        Point stopped = new Point(bot.getPosition());
        clearInvocations(map);

        assertEquals(1_000, castBuff(ChiefBandit.CHAKRA, false));
        assertEquals(0, state.movementVelX);
        var packets = ArgumentCaptor.forClass(Packet.class);
        verify(map, times(2)).broadcastMessage(eq(bot), packets.capture(), eq(false));
        assertArrayEquals(org.gms.util.PacketCreator.showBuffEffect(BOT_ID, ChiefBandit.CHAKRA, 1).getBytes(),
                packets.getValue().getBytes(), "the stop must precede the cast");
        assertFalse(GCMovement.teleport(bot, 150, 0));
        GCMovement.jumpToward(bot, 1);
        assertFalse(state.inAir);

        // Chakra's alert pose lasts 1500 ms, longer than both its effect and its 1s buff timer.
        MovementClock.advance(1_650);
        tick();
        assertEquals(stopped, bot.getPosition());
        tick();
        assertTrue(bot.getPosition().x > stopped.x);
    }

    @ParameterizedTest
    @CsvSource({"4201003, 800", "4201002, 800", "4211005, 1100", "4221000, 1700", "21001001, 0", "4221008, 0"})
    void buffMovementFollowsTheBodyPoseIncludingWalkAliases(int skillId, int holdMs) throws Exception {
        createBot(attackMap(), new Point(0, 0), Job.SHADOWER);
        when(bot.getLevel()).thenReturn(120); // qualify for Meso Guard before checking its cast pose
        castBuff(skillId, true);
        assertFalse(GCMovement.isAttacking(bot), "silent aura refresh");
        castBuff(skillId, false);
        assertEquals(holdMs, Math.max(0, state.attackMovementLockUntilMs - MovementClock.nowMs()));
    }

    @Test
    void knockbackDuringABuffCannotSinkThroughTheSeabed() throws Exception {
        MapleMap map = realMap(230010000);
        Point floor = new Point(219, 580); // Monster 4230200 on the bottom row (FH39).
        createBot(map, floor, Job.BANDIT);
        assertTrue(castBuff(Bandit.HASTE, false) > 0);
        tick();
        assertTrue(GCMovement.isAttacking(bot));
        assertEquals(floor, bot.getPosition());

        BotContactDamage.applyKnockbackMotion(state, -9);
        tick();
        assertTrue(bot.getPosition().y < floor.y, () -> "first recoil frame: " + bot.getPosition());
        assertEquals(0, castBuff(Bandit.HASTE, false));
        for (int i = 0; i < 40 && state.inAir; i++) {
            tick();
            assertTrue(bot.getPosition().y <= floor.y);
        }
        assertTrue(GCMovement.isGrounded(bot));
        assertEquals(floor.y, bot.getPosition().y);
    }

    @Test
    void aDelayedStationaryCastCannotInterruptAJump() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.CHIEFBANDIT);
        BotPhysicsEngine.beginGroundJump(state, bot, 1);
        clearInvocations(map);
        assertEquals(0, castBuff(ChiefBandit.CHAKRA, false));
        verify(map, never()).broadcastMessage(eq(bot), any(Packet.class), eq(false));
        assertFalse(GCMovement.isAttacking(bot));
        tick();
        assertTrue(bot.getPosition().y < 0);
    }

    @Test
    void anAirborneGuardCrossingKeepsDarkSightWithoutAStandingCast() throws Exception {
        MapleMap map = map(922010506);
        floor(map, 1, -200, 0, 200);
        createBot(map, new Point(0, 0), Job.THIEF);
        inject(map, monster(9300013, 99131, new Point(0, 0)));
        BotPhysicsEngine.beginGroundJump(state, bot, 1);
        Skill hide = buffSkill(Rogue.DARK_SIGHT);
        try (var skills = mockStatic(SkillFactory.class)) {
            skills.when(() -> SkillFactory.getSkill(Rogue.DARK_SIGHT)).thenReturn(hide);
            BotAuraState.updateGuardHide(bot);
        }
        assertTrue(BotAuraState.isMonsterImmune(bot));
        assertFalse(GCMovement.isAttacking(bot));
        assertTrue(state.inAir);
    }

    @Test
    void swordBoosterShortensTheSwingAndItsMovementHoldUntilExpiry() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.FIGHTER);
        state.alertResetScheduled = true;
        inject(map, monster(100100, 99155, new Point(40, 0)));
        var data = org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.SKILL)
                .getData("110.img").getChildByPath("skill/" + Fighter.SWORD_BOOSTER + "/level/1");
        Skill booster = new Skill(Fighter.SWORD_BOOSTER);
        booster.addLevelEffect(StatEffect.loadSkillEffectFromData(data, Fighter.SWORD_BOOSTER, true));
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = mockStatic(BotAttack.class);
             var timing = mockStatic(BotTiming.class)) {
            skills.when(() -> SkillFactory.getSkill(Fighter.SWORD_BOOSTER)).thenReturn(booster);
            weapons.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(WeaponType.SWORD1H);
            var first = BotAttackDriver.botAttack(bot);
            assertTrue(first.hit(), first::reason);
            assertEquals(1_000, state.attackMovementLockUntilMs - MovementClock.nowMs());
            MovementClock.advance(1_000);

            int duration = BotBuffEffects.castBuff(bot, Fighter.SWORD_BOOSTER, true);
            assertEquals(10_000, duration);
            var boosted = BotAttackDriver.botAttack(bot);
            assertTrue(boosted.hit(), boosted::reason);
            assertEquals(750, state.attackMovementLockUntilMs - MovementClock.nowMs());
            assertEquals(540, BotAttackDriver.nextAttackEpochMs(BOT_ID) - MovementClock.nowMs());
            timing.verify(() -> BotTiming.after(eq(225L), any()));
            MovementClock.advance(749);
            assertFalse(BotAttackDriver.botAttack(bot).hit());
            MovementClock.advance(1);
            assertTrue(BotAttackDriver.botAttack(bot).hit());

            MovementClock.advance(duration - 750);
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            assertEquals(1_000, state.attackMovementLockUntilMs - MovementClock.nowMs());
        }
    }

    @Test
    void receivingHasteDoesNotInterruptTheRecipientsWalk() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BANDIT);
        GCMovement.move(bot, 600, 0);
        tick();
        int x = bot.getPosition().x;
        Character caster = mock(Character.class);
        when(caster.getMap()).thenReturn(map);
        when(caster.getId()).thenReturn(999);
        Skill haste = buffSkill(Bandit.HASTE);
        try (var skills = mockStatic(SkillFactory.class)) {
            skills.when(() -> SkillFactory.getSkill(Bandit.HASTE)).thenReturn(haste);
            BotBuffEffects.givePartyBuff(caster, Bandit.HASTE, List.of(bot));
        }
        assertTrue(GCMovement.isAttacking(caster));
        assertFalse(GCMovement.isAttacking(bot));
        tick();
        assertTrue(bot.getPosition().x > x);
    }

    private static Skill buffSkill(int skillId) {
        var skill = new Skill(skillId);
        var effect = mock(StatEffect.class);
        when(effect.getDuration()).thenReturn(1_000);
        skill.addLevelEffect(effect);
        return skill;
    }

    private int castBuff(int skillId, boolean silent) {
        Skill skill = buffSkill(skillId);
        try (var skills = mockStatic(SkillFactory.class)) {
            skills.when(() -> SkillFactory.getSkill(skillId)).thenReturn(skill);
            return BotBuffEffects.castBuff(bot, skillId, silent);
        }
    }

    @Test
    void pirateMedalHunterWaitsForLandingBeforeEngaging() throws Exception {
        MapleMap map = realMap(PiratePqData.STAGE_1);
        createBot(map, map.getPortal(0).getPosition(), Job.HUNTER);
        // The raised spawn lines up with the upper row. Landing brings the lower row into range.
        Monster upper = monster(PiratePqData.STAGE_1_MOB_LOW, 99155, new Point(-144, 74));
        Monster lower = monster(PiratePqData.STAGE_1_MOB_LOW, 99156, new Point(-208, 238));
        inject(map, upper);
        inject(map, lower);
        state.alertResetScheduled = true;
        ObserverTracker.markObservedNow(map);
        GCMovementDriver.onMapChange(state, bot);
        try (var timing = mockStatic(BotTiming.class)) {
            PqActions.seekAndAttack(bot);
            assertNull(state.moveTarget, "the suspended position must not start a chase");
            assertEquals(0L, BotAttackDriver.nextAttackEpochMs(BOT_ID));
            assertFalse(BotAttackDriver.canReach(bot, upper));
            MovementClock.advance(state.portalDropAtMs - MovementClock.nowMs());
            tick();
            assertFalse(BotAttackDriver.botAttack(bot).hit());
            timing.verifyNoInteractions();

            for (int i = 0; state.inAir && i < 20; i++) tick();
            assertEquals(new Point(-484, 238), bot.getPosition());
            assertTrue(BotAttackDriver.canReach(bot, lower));
            assertTrue(BotAttackDriver.botAttack(bot).hit());
        }
    }

    @Test
    void aJumpAttackKeepsItsFlightButCannotGrabARopeDuringTheSwing() throws Exception {
        MapleMap geometry = map(922019997);
        floor(geometry, 1, -100, 0, 800);
        Rope rope = new Rope(0, -200, 100, false);
        geometry.addRope(rope);
        TestGraphBake.ensure(geometry, BotMovementProfile.base());
        MapleMap map = spy(geometry);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        BotPhysicsEngine.beginGroundJump(state, bot, 0);
        state.climbUpIntent = true;
        float takeoffVelocity = state.velY;

        assertTrue(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
        assertTrue(state.inAir);
        assertEquals(takeoffVelocity, state.velY, "attacking must not freeze the jump");
        BotMovementManager.tickAirborne(state, new Point(0, -100));
        assertTrue(state.inAir);
        assertFalse(state.climbing);
        assertTrue(bot.getPosition().y < 0, "gravity and the jump arc continue during an attack");
        MovementClock.advance(800);
        BotMovementManager.tickAirborne(state, new Point(0, -100));
        assertTrue(state.climbing, "rope grabbing resumes after the attack animation");
    }

    @Test
    void recordedMovementClimbingStancesAlsoRejectAttacks() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        states().remove(BOT_ID);
        clearInvocations(map);
        for (int stance : new int[]{CharacterStance.ROPE_STANCE, CharacterStance.LADDER_STANCE}) {
            when(bot.getStance()).thenReturn(stance);
            assertTrue(GCMovement.isClimbing(bot));
            assertFalse(BotAttackDriver.forceSingle(bot).hit());
            assertFalse(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
            BotAttack.skillSwing(bot, 1001004);
        }
        verify(map, never()).broadcastMessage(eq(bot), any(Packet.class), eq(false));
    }

    @Test
    void aKnockbackDuringTheAttackHoldStillRunsItsPhysics() throws Exception {
        MapleMap map = map(922019999);
        floor(map, 1, -100, 0, 800);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        assertTrue(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
        BotPhysicsEngine.beginKnockback(state, bot, bot.getPosition(), -10f, 4);
        tick();
        assertTrue(state.inAir);
        assertTrue(bot.getPosition().x > 0, "an attack lock must not pin a real recoil in place");
        assertTrue(bot.getPosition().y < 0);
    }

    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"BEGINNER", "HUNTER", "CLERIC"})
    void aRejectedDriverStrikeHasNoHitCooldownOrLandedHitEffects(Job job) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), job);
        Monster mob = monster(9300005, 99154, new Point(50, 0));
        inject(map, mob);
        Packet packet = mock(Packet.class);
        try (var packets = mockStatic(org.gms.util.PacketCreator.class);
             var followup = mockStatic(BotFinalAttack.class);
             var mount = mockStatic(soloMapling.ArtificialPlayer.BotMountSystem.BotMount.class);
             var auras = mockStatic(BotAuraState.class)) {
            org.mockito.stubbing.Answer<Packet> grab = inv -> {
                BotPhysicsEngine.attachToRope(state, bot, new Rope(0, -200, 0, false), -50);
                return packet;
            };
            packets.when(() -> org.gms.util.PacketCreator.closeRangeAttack(eq(bot), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyMap(), anyInt(), anyInt(), anyInt())).thenAnswer(grab);
            packets.when(() -> org.gms.util.PacketCreator.rangedAttack(eq(bot), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyInt(), anyMap(), anyInt(), anyInt(), anyInt())).thenAnswer(grab);
            packets.when(() -> org.gms.util.PacketCreator.magicAttack(eq(bot), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyMap(), anyInt(), anyInt(), anyInt(), anyInt())).thenAnswer(grab);
            var result = BotAttackDriver.forceSingle(bot);
            assertFalse(result.hit());
            assertEquals(0, result.damage());
            assertEquals(0L, BotAttackDriver.nextAttackEpochMs(BOT_ID));
            followup.verifyNoInteractions();
            mount.verify(() -> soloMapling.ArtificialPlayer.BotMountSystem.BotMount.cancelForAction(bot), never());
            auras.verify(() -> BotAuraState.cancelHidesForAction(bot), never());
            verify(mob, never()).damage(any(Character.class), anyInt(), anyBoolean());
        }
    }

    @Test
    void aRejectedSwingCannotHitTheReactor() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Reactor box = reactor(2202003, 99155, new Point(20, 0));
        inject(map, box);
        try (var packets = mockStatic(org.gms.util.PacketCreator.class);
             var reactors = mockStatic(CustomReactor.class)) {
            packets.when(() -> org.gms.util.PacketCreator.closeRangeAttack(eq(bot), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyMap(), anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                BotPhysicsEngine.attachToRope(state, bot, new Rope(0, -200, 0, false), -50);
                return mock(Packet.class);
            });
            assertFalse(PqActions.hitReactorIfInReach(bot, box.getObjectId()));
            reactors.verifyNoInteractions();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "BOW, 9, 22, 1000, false",
            "CROSSBOW, 9, 23, 1000, false",
            "GUN, 9, 93, 1000, false",
            "BOW, 9, 22, 1000, true",
            "CROSSBOW, 9, 23, 1000, true",
            "GUN, 9, 93, 1000, true"
    })
    void reactorHitsUseMeleeActionsWithRangedWeapons(WeaponType weaponType, int meleeAction,
                                                   int rangedAction, int durationMs, boolean inReachOnly) throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        Reactor box = reactor(2202003, 99155, new Point(20, 0));
        inject(map, box);
        AtomicInteger bodyAction = new AtomicInteger(-1);
        Packet attack = mock(Packet.class);
        try (var attacks = mockStatic(BotAttack.class, CALLS_REAL_METHODS);
             var packets = mockStatic(org.gms.util.PacketCreator.class);
             var reactors = mockStatic(CustomReactor.class)) {
            attacks.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(weaponType);
            packets.when(() -> org.gms.util.PacketCreator.closeRangeAttack(eq(bot), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyMap(), anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
                bodyAction.set(inv.getArgument(7));
                return attack;
            });
            assertTrue(inReachOnly ? PqActions.hitReactorIfInReach(bot, box.getObjectId())
                    : PqActions.hitReactor(bot, box.getObjectId()));
            assertEquals(meleeAction, bodyAction.get(), "reactor hits must use the weapon's melee action");
            assertEquals(MovementClock.nowMs() + durationMs, state.attackMovementLockUntilMs,
                    "the movement hold must include the melee action's WZ frames and padding");
            verify(map).broadcastMessage(bot, attack, false);
            reactors.verify(() -> CustomReactor.hitReactorWithScript(map, box.getObjectId(), bot));
        }
        assertEquals(rangedAction, BotAttackData.randomActionFor(weaponType),
                "normal ranged attacks must keep their shooting action");
    }

    @ParameterizedTest
    @CsvSource({"BOW, 1452009", "CROSSBOW, 1462004", "GUN, 1492006"})
    void reactorMeleeActionsHaveDrawableBodyAndWeaponFrames(WeaponType weaponType, int weaponId) throws Exception {
        String actionPrefix = BotAttackData.meleeActionFor(weaponType) + "\t";
        String actionName;
        try (var lines = Files.lines(Path.of("docs/client/data/actions.tsv"))) {
            String row = lines.filter(line -> line.startsWith(actionPrefix)).findFirst().orElseThrow();
            actionName = row.substring(row.lastIndexOf('\t') + 1);
        }
        var provider = org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.CHARACTER);
        var bodyAction = provider.getData("00002000.img").getChildByPath(actionName);
        assertTrue(bodyAction.getChildren().size() > 1, "a melee swing needs multiple body frames");
        for (var frame : bodyAction) {
            assertNotNull(frame.getChildByPath("body"),
                    actionName + "/" + frame.getName() + " must draw a melee body frame, not alias a shot pose");
        }
        var weaponAction = provider.getData("Weapon/0" + weaponId + ".img").getChildByPath(actionName);
        assertNotNull(weaponAction, "the equipped weapon must support " + actionName);
        for (var frame : bodyAction) {
            assertNotNull(weaponAction.getChildByPath(frame.getName() + "/weapon"),
                    actionName + "/" + frame.getName() + " must draw the equipped weapon");
        }
    }

    @Test
    void aMageBlinkKeepsTheRemainingAttackLock() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.CLERIC);
        state.alertResetScheduled = true;
        GCMovement.move(bot, 600, 0);
        assertTrue(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
        long deadline = state.attackMovementLockUntilMs;
        assertTrue(GCMovement.teleport(bot, 150, 0));
        assertEquals(deadline, state.attackMovementLockUntilMs);
        Point landing = new Point(bot.getPosition());
        tick();
        assertEquals(landing, bot.getPosition());
    }

    @Test
    void flashJumpCannotStartInsideAnActiveGroundAttack() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.HERMIT);
        state.alertResetScheduled = true;
        assertTrue(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
        assertFalse(GCMovement.flashJump(bot, 600, 1f));
        assertFalse(GCMovement.debugFlashJump(bot, 1, 1f));
        assertFalse(state.inAir);
        MovementClock.advance(800);
        assertTrue(GCMovement.flashJump(bot, 600, 1f));
    }

    @Test
    void recordedMovementAndActiveAttacksShareTheSameLease() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        states().remove(BOT_ID);
        assertTrue(MovementCommands.tryAcquireMovementLock(bot));
        try {
            assertFalse(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
        } finally {
            MovementCommands.releaseMovementLock(bot);
        }
        assertTrue(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
        assertFalse(MovementCommands.tryAcquireMovementLock(bot));
        MovementClock.advance(800);
        assertTrue(MovementCommands.tryAcquireMovementLock(bot));
        MovementCommands.releaseMovementLock(bot);
    }

    @Test
    void temporaryChaseReleasesTheDriverUnlessAnotherWalkTookOver() throws Exception {
        createBot(attackMap(), new Point(0, 0), Job.BEGINNER);
        assertTrue(MovementCommands.tryAcquireMovementLock(bot, state));
        GCMovement.move(bot, 300, 0);
        GCMovement.disableIfIdle(bot);
        assertEquals(new Point(300, 0), GCMovement.moveTargetOf(bot));
        GCMovement.stop(bot);
        GCMovement.disableIfIdle(bot);
        assertFalse(GCMovement.isEnabled(bot));
        assertTrue(MovementCommands.tryAcquireMovementLock(bot));
        MovementCommands.releaseMovementLock(bot);
    }

    @Test
    void disablingDynamicMovementPreservesTheRemainingAttackLease() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        assertTrue(MovementCommands.tryAcquireMovementLock(bot, state));
        assertTrue(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), 800));
        GCMovement.disable(bot);
        assertFalse(GCMovement.isEnabled(bot));
        assertTrue(GCMovement.isAttacking(bot));
        assertFalse(MovementCommands.tryAcquireMovementLock(bot));
        MovementClock.advance(800);
        assertTrue(MovementCommands.tryAcquireMovementLock(bot));
        MovementCommands.releaseMovementLock(bot);
    }

    @Test
    void aLongActionHoldsMovementAndAutomaticAttacksPastTheOldHalfSecond() throws Exception {
        MapleMap map = attackMap();
        createBot(map, new Point(0, 0), Job.BEGINNER);
        state.alertResetScheduled = true;
        int duration = BotAttackData.animationDurationMs(BotAttackData.actionFor(
                org.gms.constants.skills.FPArchMage.METEOR_SHOWER, null));
        assertTrue(duration > 2000, "the test must exercise a long WZ body action");
        GCMovement.move(bot, 600, 0);
        assertTrue(GCMovement.broadcastActiveAttack(bot, mock(Packet.class), duration));
        MovementClock.advance(800);
        tick();
        assertEquals(new Point(0, 0), bot.getPosition());
        assertEquals("attack animation", BotAttackDriver.botAttack(bot).reason());
        MovementClock.advance(duration);
        tick();
        assertTrue(bot.getPosition().x > 0);
    }

    @Test
    void movementHoldUsesBodyFramesPlusTwoHundredMilliseconds() {
        var body = org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.CHARACTER)
                .getData("00002000.img");
        for (var action : Map.of(5, "swingO1", 55, "savage", 69, "genesis", 66, "meteor").entrySet()) {
            int duration = 0;
            for (var frame : body.getChildByPath(action.getValue())) {
                duration += Math.abs(org.gms.provider.DataTool.getInt("delay", frame, 100));
            }
            assertEquals(duration + 200, BotAttackData.animationDurationMs(action.getKey()));
            assertTrue(duration > 0);
        }
        assertTrue(BotAttackData.animationDurationMs(66) > BotAttackData.animationDurationMs(5));
    }

    @Test
    void aPitVerdictIsRecheckedWhenMovementCapabilitiesChange() throws Exception {
        MapleMap map = map(922019972);
        floor(map, 1, -100, 0, 100);
        floor(map, 2, -100, -120, 100);
        floor(map, 3, -100, -600, 100);
        createBot(map, new Point(0, 0), Job.CLERIC);
        state.moveTarget = new Point(0, -120);
        assertFalse(BotMovementManager.selfHealDeadPit(state), "Teleport is a real exit");
        when(bot.getJob()).thenReturn(Job.BEGINNER);
        assertTrue(BotMovementManager.selfHealDeadPit(state), "the same floor traps a non-blink bot");
    }

    @Test
    void aFallbackTargetKeepsItsDeadlineUntilItIsAbandoned() throws Exception {
        MapleMap map = map(922019973);
        floor(map, 1, -100, 0, 100);
        floor(map, 2, -100, -500, 100);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        inject(map, monster(9300005, 99101, new Point(0, -500)));
        PqActions.seekAndAttack(bot);
        assertNotNull(state.moveTarget);
        for (int beat = 0; beat < 17; beat++) {
            MovementClock.advance(250);
            PqActions.seekAndAttack(bot);
        }
        assertNull(state.moveTarget, "the unreachable fallback must time out after four seconds");
        assertFalse(state.moveTargetTracking);
    }

    @Test
    void aForeignLedgeCannotStealAMeleeSwingsFacing() throws Exception {
        MapleMap map = map(922019974);
        floor(map, 1, -100, 0, 100);
        floor(map, 2, -100, -40, -1);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Monster blocked = monster(9300005, 99102, new Point(-40, -40));
        Monster reachable = monster(9300005, 99103, new Point(70, 0));
        inject(map, blocked); inject(map, reachable);
        assertTrue(BotAttackDriver.canReach(bot, reachable));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.forceSingle(bot).hit(), "face and hit the same-floor target");
            effects.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> hits.containsKey(reachable) && !hits.containsKey(blocked)),
                    anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
        }
    }

    @Test
    void autoFacesTheAttackableMobInsteadOfTheCloserOutOfRangeMob() throws Exception {
        MapleMap map = map(922019981);
        floor(map, 1, -100, 0, 500);
        floor(map, 2, -100, -160, -1);
        createBot(map, new Point(0, 0), Job.HUNTER);
        Monster blocked = monster(9300169, 99113, new Point(-30, -160));
        Monster target = monster(9300170, 99114, new Point(400, 0));
        inject(map, blocked); inject(map, target);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.canReach(bot, target));
            assertFalse(BotAttackDriver.canReach(bot, blocked));
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            effects.verify(() -> BotAttackEffects.rangedStrike(eq(bot),
                    argThat(hits -> hits.containsKey(target) && !hits.containsKey(blocked)),
                    anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
            for (int beat = 0; beat < 80; beat++) {
                PqActions.seekAndAttack(bot, true);
                tick();
            }
            assertNull(state.moveTarget, "hold once inside the same approach band as grinding");
            assertTrue(Math.abs(bot.getPosition().x - 400) <= CombatSpacing.approachX(bot));
        }
    }

    @Test
    void autoReachIncludesThePackProfileAndItsTargetCap() throws Exception {
        MapleMap map = map(922019988);
        floor(map, 1, -100, 0, 800);
        createBot(map, new Point(0, 0), Job.WARRIOR);
        // Geometry is not the rule under test: this case proves AUTO picks the TALLER pack box
        // (melee 130x80 vs single 90x60) and that the pack cap admits the second body. The
        // projectile routes have a slope constraint too, so range, not just the pack box, would decide.
        Monster first = monster(9300005, 99121, new Point(60, -70));
        Monster second = monster(9300005, 99122, new Point(110, -70));
        inject(map, first); inject(map, second);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.canReach(bot, first), "AUTO chooses the taller pack box");
            assertTrue(BotAttackDriver.canReach(bot, second));
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            effects.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> hits.containsKey(first) && hits.containsKey(second)),
                    anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
        }
    }

    @Test
    void autoReachDoesNotClaimAMobOutsideTheActualTargetCap() throws Exception {
        MapleMap map = map(922019989);
        floor(map, 1, -100, 0, 800);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Monster first = monster(9300005, 99123, new Point(30, 0));
        Monster second = monster(9300005, 99124, new Point(70, 0));
        inject(map, first); inject(map, second);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.canReach(bot, first));
            assertFalse(BotAttackDriver.canReach(bot, second));
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            effects.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> hits.containsKey(first) && !hits.containsKey(second)),
                    anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
        }
    }

    @Test
    void anAttackBlockingDebuffDoesNotCountAsAWorkingFiringPosition() throws Exception {
        MapleMap map = map(922019992);
        floor(map, 1, -100, 0, 800);
        createBot(map, new Point(0, 0), Job.HUNTER);
        Monster target = monster(9300170, 99130, new Point(200, 0));
        inject(map, target);
        var status = new BotDebuffState(null);
        assertTrue(status.apply(Disease.STUN, mock(MobSkill.class)));
        try (var statuses = mockStatic(BotDebuffState.class)) {
            statuses.when(() -> BotDebuffState.of(bot)).thenReturn(status);
            assertFalse(BotAttackDriver.canReach(bot, target));
            assertFalse(BotAttackDriver.botAttack(bot).hit());
        }
    }

    private Runnable startChase(MapleMap map, Monster mob, GrindBrain brain) throws Exception {
        inject(map, mob);
        ObserverTracker.markObservedNow(map);
        if (brain == null) return () -> PqActions.seekAndAttack(bot);
        brain.forceStyle(GrindStyle.ROAM);
        brain.start(bot);
        BotContactDamage.registerRetaliation(bot.getId(), mob.getObjectId());
        return () -> brain.tick(bot);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sealedDragonKnightClosesToBasicReachInGrindAndPartyQuests(boolean grinding) throws Exception {
        MapleMap map = map(922019969);
        floor(map, 1, -500, 0, 600);
        createBot(map, new Point(0, 0), Job.DRAGONKNIGHT);
        when(bot.getLevel()).thenReturn(120);
        Monster mob = monster(9300170, 99133, new Point(300, 0));
        GrindBrain brain = grinding ? new GrindBrain(null) : null;
        Runnable fight = startChase(map, mob, brain);
        var status = new BotDebuffState(null);
        try (var statuses = mockStatic(BotDebuffState.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> PENDING)) {
            statuses.when(() -> BotDebuffState.of(bot)).thenReturn(status);
            fight.run();
            assertEquals(new Point(300, 0), state.moveTarget);
            when(mob.getPosition()).thenReturn(new Point(100, 0));
            assertTrue(CombatSpacing.approachX(bot) >= 100);
            assertTrue(status.apply(Disease.SEAL, mock(MobSkill.class)));
            fight.run();
            assertEquals(new Point(100, 0), state.moveTarget, "inside Crusher reach but outside a basic swing");
            when(mob.getPosition()).thenReturn(new Point(50, -70));
            fight.run();
            assertEquals(new Point(50, 0), state.moveTarget, "the target is still above basic swing height");
            when(mob.getPosition()).thenReturn(new Point(60, 0));
            fight.run();
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot), anyMap(), eq(0), eq(0),
                    anyInt(), anyInt(), anyInt(), anyShort(), isNull()));
        } finally {
            if (grinding) brain.release(bot);
            GCMovement.clearBotContactState(bot.getId());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "true, -500, false", "false, -500, false", "true, 0, false", "false, 0, false", "true, -500, true"
    })
    void sealReplacesAMageChaseWithASafeRetreat(boolean grinding, int leftEdge, boolean swapStyle)
            throws Exception {
        MapleMap map = map(922019970 + leftEdge);
        floor(map, 1, leftEdge, 0, 600);
        createBot(map, new Point(0, 0), Job.MAGICIAN);
        Monster mob = monster(9300170, 99133, new Point(500, 0));
        GrindBrain brain = grinding ? new GrindBrain(null) : null;
        Runnable fight = startChase(map, mob, brain);
        var status = new BotDebuffState(null);
        try (var statuses = mockStatic(BotDebuffState.class)) {
            statuses.when(() -> BotDebuffState.of(bot)).thenReturn(status);
            fight.run();
            assertEquals(new Point(500, 0), state.moveTarget);

            when(mob.getPosition()).thenReturn(new Point(60, 0));
            Monster other = monster(9300170, 99134, new Point(-80, 0));
            if (leftEdge < 0) {
                inject(map, other);
            }
            assertTrue(status.apply(Disease.SEAL, mock(MobSkill.class)));
            if (swapStyle) {
                brain.forceStyle(GrindStyle.PATROL);
            }
            fight.run();
            if (leftEdge == 0) {
                assertNull(state.moveTarget, "a cornered bot must abandon the chase");
            } else {
                Point retreat = state.moveTarget;
                assertNotNull(retreat);
                assertTrue(retreat.x < -80, "another monster does not block the retreat route");
                assertEquals(0, retreat.y, "the retreat stays on the same floor");

                bot.setPosition(new Point(-45, 0));
                fight.run();
                assertEquals(retreat, state.moveTarget, "a closer monster must not reverse the retreat");
                when(other.isAlive()).thenReturn(false);
                if (grinding) {
                    brain.release(bot);
                    assertNull(state.moveTarget, "leaving grind drops its retreat order");
                    brain.start(bot);
                }
            }

            status.clearAll();
            when(mob.getPosition()).thenReturn(new Point(500, 0));
            fight.run();
            assertEquals(new Point(500, 0), state.moveTarget, "normal combat resumes after a cure");
        } finally {
            if (grinding) brain.release(bot);
            GCMovement.clearBotContactState(bot.getId());
        }
    }

    /**
     * At 20 degrees the 150px reach box is tighter than the arc near full horizontal reach.
     * Its top edge is inclusive and its bottom edge exclusive; both legal extremes need a ledge.
     */
    @ParameterizedTest
    @ValueSource(ints = {-150, -149, 149})
    void legalVerticalBoundaryShotsAreNotFilteredOut(int targetY) throws Exception {
        MapleMap map = map(922019982 + targetY + 150);
        floor(map, 1, 0, 0, 300);
        floor(map, 2, 500, targetY, 600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        Monster target = monster(9300170, 99115, new Point(550, targetY));
        inject(map, target);
        assertFalse(GCMovement.canPathTo(bot, 550, targetY));
        assertTrue(BotAttackDriver.firingPositions(bot, target).contains(new Point(200, 0)));
        PqActions.seekAndAttack(bot, true);
        assertNotNull(state.moveTarget);
        Point firing = new Point(state.moveTarget);
        assertEquals(0, firing.y);
        assertTrue(GCMovement.canPathTo(bot, firing.x, firing.y));
        BotPhysicsEngine.teleportTo(state, bot, firing);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.canReach(bot, target));
            assertTrue(BotAttackDriver.botAttack(bot).hit());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "-450, 0, false", "-449, 0, true", "450, 0, true", "451, 0, false",
            "-440, 150, true", "-440, -149, true", "-440, -150, false", "-440, 151, false"
    })
    void firingBoxAndActualSwingAgreeAtReachEdges(int shooterX, int shooterY, boolean legal) throws Exception {
        MapleMap map = map(922019987);
        floor(map, 1, -600, 0, 600);
        createBot(map, new Point(shooterX, shooterY), Job.HUNTER);
        Monster target = monster(9300170, 99120, new Point(0, 0));
        inject(map, target);
        assertEquals(legal, BotAttackDriver.firingPositions(bot, target).contains(bot.getPosition()));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertEquals(legal, BotAttackDriver.canReach(bot, target));
            assertEquals(legal, BotAttackDriver.botAttack(bot).hit());
        }
    }

    @Test
    void aTargetThatBecomesUnreachableYieldsToAnotherPathableMob() throws Exception {
        MapleMap map = map(922019986);
        floor(map, 1, -100, 0, 800);
        floor(map, 2, 450, -500, 550);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Monster first = monster(9300005, 99116, new Point(500, 0));
        inject(map, first);
        PqActions.seekAndAttack(bot);
        assertEquals(new Point(500, 0), state.moveTarget);
        when(first.getPosition()).thenReturn(new Point(500, -500));
        inject(map, monster(9300005, 99117, new Point(600, 0)));
        MovementClock.advance(1250);
        PqActions.seekAndAttack(bot);
        assertEquals(new Point(600, 0), state.moveTarget);
    }

    /**
     * A bot that is already in reach keeps the order it is flying to, mid-arc.
     *
     * <p>The retired shape of this check was "some goal must exist after the beat", which only the
     * buggy fall-through satisfied: an airborne in-reach bot re-issued the MOB'S OWN PIXEL as its
     * goal, so every knockback came back as "walk into the mob". The invariant is narrower and it
     * is the one that matters: the landing order survives, and the chase never replaces it with the
     * mob's pixel.
     */
    @Test
    void enteringAttackRangeMidFlightKeepsItsLandingOrder() throws Exception {
        MapleMap map = map(922019991);
        floor(map, 1, -100, 0, 800);
        // In range under the 20-degree arc (dx=100 allows 36px of lift) so the beat is about the
        // landing order, not about whether the shot is legal.
        createBot(map, new Point(100, -20), Job.HUNTER);
        Monster target = monster(9300170, 99129, new Point(200, 0));
        inject(map, target);
        GCMovement.move(bot, 100, 0); // the landing order the arc is flying to
        Point landing = new Point(state.moveTarget);
        state.inAir = true;
        try (var effects = mockStatic(BotAttackEffects.class)) {
            PqActions.seekAndAttack(bot, true);
            assertEquals(landing, state.moveTarget, "an airborne shot keeps its landing order");
            assertNotEquals(target.getPosition(), state.moveTarget,
                    "and must never re-aim at the mob's own pixel");
            assertTrue(state.inAir);
        }
    }

    /** A shot at 400px is legal, but the ordinary fighting position is 80% of 450px, not max range. */
    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"HUNTER", "CLERIC", "GUNSLINGER"})
    void aProjectileKitClosesToTheSameBandAsGrindingWithoutWalkingOntoTheMob(Job job) throws Exception {
        MapleMap map = map(922019993);
        floor(map, 1, -600, 0, 900);
        createBot(map, new Point(0, 0), job);
        inject(map, monster(9300170, 99140, new Point(400, 0)));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            for (int beat = 0; beat < 200; beat++) {
                PqActions.seekAndAttack(bot);
                tick();
            }
            int dx = Math.abs(400 - bot.getPosition().x);
            assertEquals(360, CombatSpacing.approachX(bot));
            assertTrue(dx <= CombatSpacing.approachX(bot) && dx >= 300,
                    "close to the shared approach band, then hold; dx=" + dx);
            assertNull(state.moveTarget);
        }
    }

    /** Repeated kite steps must finish and use grinding's 150px trigger / 120px re-entry band. */
    @Test
    void aClosingMobCannotLeaveARangedKitInTouchRange() throws Exception {
        MapleMap map = map(922019994);
        floor(map, 1, -3000, 0, 3000);
        createBot(map, new Point(0, 0), Job.HUNTER);
        AtomicReference<Point> mobPos = new AtomicReference<>(new Point(400, 0));
        Monster mob = monster(9300170, 99141, new Point(400, 0));
        when(mob.getPosition()).thenAnswer(inv -> mobPos.get());
        inject(map, mob);
        int tightest = Integer.MAX_VALUE;
        try (var effects = mockStatic(BotAttackEffects.class)) {
            for (int beat = 0; beat < 400; beat++) {
                Point before = bot.getPosition();
                Point chase = mobPos.get();
                // The mob walks at the bot, like a boss chasing its nearest player.
                int step = Math.min(6, Math.abs(chase.x - before.x));
                if (step > 0) {
                    mobPos.set(new Point(chase.x > before.x ? chase.x - step : chase.x + step, chase.y));
                }
                PqActions.seekAndAttack(bot);
                tick();
                if (beat > 20) {
                    tightest = Math.min(tightest, Math.abs(bot.getPosition().x - mobPos.get().x));
                }
            }
        }
        assertTrue(tightest >= 100,
                "a chasing mob must not trap the bot in touch range; tightest=" + tightest
                        + " bot=" + bot.getPosition() + " mob=" + mobPos.get());
    }

    @ParameterizedTest
    @CsvSource({
            "true,  FIGHTER, -1, true", "true,  HUNTER,  1, false",
            "false, CLERIC,  -1, true", "false, FIGHTER, 1, false"
    })
    void aCorneredBotClearsTheMonsterBeforeResumingCombat(boolean grinding, Job job, int side, boolean boss)
            throws Exception {
        MapleMap map = map(922019996);
        map.setMapLineBoundings(-500, 500, -500, 500);
        floor(map, 1, 0, 0, 600);
        int edge = side < 0 ? 0 : 500; // leftmost foothold and right VR boundary
        createBot(map, new Point(edge, 0), job);
        int mobX = boss ? edge : edge - side * 20;
        Monster mob = monster(boss ? 9300012 : 9300170, 99143, new Point(mobX, 0));
        when(mob.isBoss()).thenReturn(boss);
        inject(map, mob);
        ObserverTracker.markObservedNow(map);
        GrindBrain brain = new GrindBrain(null);
        if (grinding) {
            brain.forceStyle(GrindStyle.ROAM);
            brain.start(bot);
            if (boss) BotContactDamage.registerRetaliation(BOT_ID, mob.getObjectId());
        }
        Runnable fight = grinding ? () -> brain.tick(bot) : () -> PqActions.seekAndAttack(bot);
        try (var effects = mockStatic(BotAttackEffects.class); var boxes = mockStatic(BotMobHitboxProvider.class)) {
            int radius = boss ? 90 : 30;
            boxes.when(() -> BotMobHitboxProvider.getMobBounds(anyInt(), any(), anyBoolean()))
                    .thenReturn(new Rectangle(mobX - radius, -60, radius * 2, 60));
            state.mobHitCooldownMs = 2500;
            fight.run();
            Point goal = state.moveTarget;
            assertNotNull(goal);
            assertTrue(side * (mobX - goal.x) > radius, "escape past the body: " + goal);
            assertEquals(0, goal.y);
            for (int frame = 1; frame <= 50 && state.moveTarget != null; frame++) {
                tick();
                if (frame % 5 == 0 && state.moveTarget != null) {
                    fight.run();
                    assertEquals(goal, state.moveTarget, "finish crossing even after the mob changes sides");
                }
            }
            assertNull(state.moveTarget, "the escape order must retire at its destination");
            assertTrue(side * (mobX - bot.getPosition().x) > radius);
            assertEquals(0, BotAttackDriver.nextAttackEpochMs(BOT_ID), "a swing would lock the escape walk");
            for (int frame = 0; frame < 30 && BotAttackDriver.nextAttackEpochMs(BOT_ID) == 0; frame++) {
                if (frame % 5 == 0) fight.run();
                tick();
            }
            assertTrue(BotAttackDriver.nextAttackEpochMs(BOT_ID) > 0, "close to attack range and swing again");
        } finally {
            GCMovement.clearBotContactState(BOT_ID);
        }
    }

    @Test
    void cornerEscapeUsesTheBossHitboxForItsCurrentFacing() throws Exception {
        MapleMap map = map(922019996);
        floor(map, 1, 0, 0, 600);
        createBot(map, new Point(0, 0), Job.FIGHTER);
        Monster boss = monster(8500001, 99143, new Point(80, 0));
        when(boss.isBoss()).thenReturn(true);
        inject(map, boss);
        assumeTrue(BotMobHitboxProvider.getMobBounds(boss) != null, "GMS083 Mob.wz required");
        assertNull(CombatSpacing.escapeCorner(bot, null), "the narrow side leaves a safe gap");
        when(boss.isFacingLeft()).thenReturn(true);
        Point goal = CombatSpacing.escapeCorner(bot, null);
        assertNotNull(goal);
        assertTrue(goal.x > BotMobHitboxProvider.getMobBounds(boss).getMaxX());
    }

    @Test
    void aCornerEscapeCannotCrossAGapOrReactToAnotherFloor() throws Exception {
        MapleMap map = map(922019996);
        floor(map, 1, 0, 0, 50);
        floor(map, 2, 100, 0, 500);
        floor(map, 3, 0, -60, 500);
        createBot(map, new Point(0, 0), Job.FIGHTER);
        inject(map, monster(9300170, 99143, new Point(20, 0)));
        try (var boxes = mockStatic(BotMobHitboxProvider.class)) {
            boxes.when(() -> BotMobHitboxProvider.getMobBounds(anyInt(), any(), anyBoolean()))
                    .thenReturn(new Rectangle(-10, -160, 60, 160));
            assertNull(CombatSpacing.escapeCorner(bot, null), "no landing past the body on this ledge");
            BotPhysicsEngine.teleportTo(state, bot, new Point(0, -60));
            assertNull(CombatSpacing.escapeCorner(bot, null), "the mob is on the floor below");
            assertNull(state.moveTarget);
        }
    }

    @Test
    void aRangedKitWithoutRoomToKiteStillHoldsUntilThreatenedByContact() throws Exception {
        MapleMap map = map(922019996);
        floor(map, 1, -100, 0, 300);
        createBot(map, new Point(250, 0), Job.HUNTER);
        inject(map, monster(9300170, 99143, new Point(200, 0)));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            PqActions.seekAndAttack(bot);
            assertTrue(state.moveTarget == null
                            || state.moveTarget.x >= 250,
                    "a cornered kit never walks toward the mob; goal=" + state.moveTarget);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"HUNTER", "CLERIC"})
    void onlyTheOrdinaryRangedMovementStyleKitesBack(Job job) throws Exception {
        MapleMap map = map(922019993);
        floor(map, 1, -600, 0, 900);
        createBot(map, new Point(0, 0), job);
        Monster target = monster(9300170, 99210, new Point(100, 0));
        inject(map, target);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            PqActions.seekAndAttack(bot);
            if (job == Job.HUNTER) {
                assertEquals(new Point(-90, 0), state.moveTarget,
                        "the first kite is a 90px step, not a forced 225px gap");
                MovementClock.advance(250);
                PqActions.seekAndAttack(bot);
                assertEquals(new Point(-90, 0), state.moveTarget, "finish the step across cooldown beats");
            } else {
                assertNull(state.moveTarget, "mages retain the same non-kiting movement style as grinding");
            }
        }
    }

    @Test
    void aLegalCrossLedgeShotKeepsItsPlatformOutsideTheOrdinaryApproachBand() throws Exception {
        MapleMap map = map(922019993);
        floor(map, 1, -100, 0, 100);
        floor(map, 2, 350, -40, 450);
        createBot(map, new Point(0, 0), Job.HUNTER);
        Monster target = monster(9300170, 99211, new Point(400, -40));
        inject(map, target);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.canReach(bot, target));
            PqActions.seekAndAttack(bot, true);
            assertNull(state.moveTarget, "do not replace an honest ledge shot with an impossible approach");
        }
    }

    @Test
    void anOrdinaryReachableLedgeDoesNotRestoreMaxRangeStanding() throws Exception {
        MapleMap map = map(922019993);
        floor(map, 1, -100, 0, 160);
        floor(map, 2, 190, 0, 500);
        createBot(map, new Point(0, 0), Job.HUNTER);
        Monster target = monster(9300170, 99212, new Point(400, 0));
        inject(map, target);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.canReach(bot, target), "the shot is within 450px");
            assertTrue(GCMovement.canPathTo(bot, 400, 0), "the ordinary shelf is reachable");
            PqActions.seekAndAttack(bot);
            assertNotNull(state.moveTarget, "normal reachable shelves still use the shared approach band");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 200, 350, 440, 520})
    void stage1CombatBeatWalksToAndCollectsARangedPassBeforeChasingAgain(int distance) throws Exception {
        // Still stage 1, but not its real map id: synthetic geometry must not poison later WZ sims.
        MapleMap map = map(LudiPqData.ENTRY_MAP + 99);
        floor(map, 1, -600, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        Point passAt = new Point(distance, 0);
        MapItem pass = pass(99200, passAt);
        inject(map, pass);
        inject(map, monster(9300005, 99201, new Point(1200, 0)));

        try (var effects = mockStatic(BotAttackEffects.class); var loot = mockStatic(DropCommands.class, CALLS_REAL_METHODS)) {
            loot.when(() -> DropCommands.botLootSingleDrop(bot, pass)).thenAnswer(inv -> {
                assertTrue(bot.getPosition().distanceSq(passAt) <= 60.0 * 60.0,
                        "a distant pass must be walked to, never vacuumed");
                pass.setPickedUp(true);
                map.removeMapObject(pass);
                return null;
            });
            pq.grindTick(); // no macro tick: the 4Hz beat alone must discover the drop
            assertEquals(passAt, state.moveTarget);
            long progressAt = state.moveProgressAtMs;
            MovementClock.advance(250);
            pq.grindTick();
            assertEquals(progressAt, state.moveProgressAtMs, "repeated beats must not restart the live walk");
            loot.verify(() -> DropCommands.botLootSingleDrop(bot, pass), never());

            for (int tick = 0; tick < 200 && !pass.isPickedUp(); tick++) {
                pq.grindTick();
                tick();
            }
            assertTrue(pass.isPickedUp(), "the combat beat must finish pickup without a macro tick");
            loot.verify(() -> DropCommands.botLootSingleDrop(bot, pass));
            pq.grindTick();
            assertEquals(new Point(1200, 0), state.moveTarget, "resume hunting once the pass is collected");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stage1RangedKillStartsPickupOnTheNextCombatBeat(boolean lastMob) throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 99);
        floor(map, 1, -600, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        Monster first = monster(9300005, 99202, new Point(350, 0));
        inject(map, first);
        if (!lastMob) inject(map, monster(9300005, 99203, new Point(1200, 0)));
        MapItem drop = pass(99204, new Point(350, 0));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            effects.when(() -> BotAttackEffects.rangedStrike(eq(bot), anyMap(), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any())).thenAnswer(inv -> {
                when(first.isAlive()).thenReturn(false);
                inject(map, drop);
                return KILLED;
            });
            pq.grindTick();
            MovementClock.advance(250);
            pq.grindTick();
            assertEquals(drop.getPosition(), state.moveTarget,
                    "the next 250ms beat must reclaim the driver from the next-mob chase");
        }
    }

    @Test
    void combatPickupSkipsProtectedStacksAndUnreachablePasses() throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 99);
        floor(map, 1, -100, 0, 200);
        floor(map, 2, 350, -150, 450);
        createBot(map, new Point(0, 0), Job.HUNTER);
        MapItem stack = pass(99205, new Point(100, 0));
        stack.getItem().setQuantity((short) 2);
        inject(map, stack);
        MapItem addressed = pass(99206, new Point(110, 0));
        addressed.lockItem();
        try {
            addressed.setPermanentOwnerLocked(true);
        } finally {
            addressed.unlockItem();
        }
        inject(map, addressed);
        inject(map, pass(99207, new Point(400, -150)));
        assertFalse(GCMovement.canPathTo(bot, 400, -150));
        combatBot().grindTick();
        assertNull(state.moveTarget, "mechanic stacks, addressed piles and unreachable drops cannot own steering");
    }

    @Test
    void aCombatPickupDoesNotReplaceAStageWalkOrReactorBeat() throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 99);
        floor(map, 1, -600, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        inject(map, pass(99208, new Point(350, 0)));
        Point door = new Point(-300, 0);
        PqActions.walkTo(bot, door);
        pq.grindTick();
        assertEquals(door, state.moveTarget, "the portal/puzzle walk keeps steering");
        PqActions.clearSeekState(BOT_ID);
        Reactor box = reactor(2201000, 99209, new Point(1000, 0));
        inject(map, box);
        PqActions.armReactorBeat(bot, box.getObjectId());
        pq.grindTick();
        assertNotEquals(new Point(350, 0), state.moveTarget, "a reactor beat outranks opportunistic pickup");
        PqActions.clearReactorBeat(BOT_ID);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 4, 7})
    void macroAndCombatBeatsKeepTheSamePickupGoal(int stage) throws Exception {
        int mapId = stage == 4 ? LudiPqData.STAGE4_ROOM_FIRST
                : LudiPqData.ENTRY_MAP + (stage - 1) * 100 + 99;
        MapleMap map = map(mapId);
        floor(map, 1, -1000, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        MapItem drop = pass(99300, new Point(-520, 0));
        inject(map, drop);
        inject(map, monster(9300005, 99301, new Point(1000, 0)));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            pq.grindTick();
            assertEquals(drop.getPosition(), state.moveTarget);
            // A nearer pass appearing must not pull an already committed pickup back and forth.
            inject(map, pass(99302, new Point(200, 0)));
            long progressAt = state.moveProgressAtMs;
            for (int beat = 0; beat < 8; beat++) {
                MovementClock.advance(250);
                switch (stage) {
                    case 3 -> LudiStages.breakCratesAndHunt(bot);
                    case 4 -> LudiStages.workDoorRooms(bot, mapId, mapId);
                    default -> LudiStages.gatherPasses(bot, stage);
                }
                pq.grindTick();
                assertEquals(drop.getPosition(), state.moveTarget, "no macro/combat target ping-pong");
                assertEquals(progressAt, state.moveProgressAtMs, "do not restart the movement watchdog");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aDisappearedPassCannotLeaveTheBotPermanentlyWaiting(boolean liveMob) throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 98);
        floor(map, 1, -1000, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        MapItem drop = pass(99303, new Point(-350, 0));
        inject(map, drop);
        if (liveMob) inject(map, monster(9300005, 99304, new Point(1000, 0)));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            pq.grindTick();
            drop.setPickedUp(true);
            map.removeMapObject(drop);
            for (int beat = 0; beat < 60 && (state.moveTarget != null || beat == 0); beat++) {
                pq.grindTick();
                if (liveMob) {
                    assertEquals(new Point(1000, 0), state.moveTarget, "the next chase can replace the vanished drop");
                    return;
                }
                for (int tick = 0; tick < 5; tick++) tick();
            }
            assertNull(state.moveTarget, "continuing to the old pickup point must finish normally");
        }
    }

    @Test
    void aRejectedPickupIsNotChasedAgainByEitherLoop() throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 98);
        floor(map, 1, -1000, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        MapItem drop = pass(99305, new Point(0, 0));
        inject(map, drop);
        inject(map, monster(9300005, 99306, new Point(1000, 0)));
        try (var effects = mockStatic(BotAttackEffects.class);
             var loot = mockStatic(DropCommands.class, CALLS_REAL_METHODS)) {
            loot.when(() -> DropCommands.botLootSingleDrop(bot, drop)).thenAnswer(inv -> null);
            for (int beat = 0; beat < 80; beat++) {
                pq.grindTick();
                if (beat % 8 == 0) LudiStages.gatherPasses(bot, 1);
                assertNotEquals(drop.getPosition(), state.moveTarget, "a refused pickup must not pull the bot back");
                for (int tick = 0; tick < 5; tick++) tick();
            }
            assertTrue(bot.getPosition().x > 300, "continue fighting instead of oscillating over the failed drop");
            loot.verify(() -> DropCommands.botLootSingleDrop(bot, drop));
        }
    }

    @Test
    void anAbandonedPickupWalkDoesNotRestartForever() throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 98);
        floor(map, 1, -1000, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        MapItem drop = pass(99307, new Point(-350, 0));
        inject(map, drop);
        inject(map, monster(9300005, 99308, new Point(1000, 0)));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            pq.grindTick();
            assertEquals(drop.getPosition(), state.moveTarget);
            GCMovement.abandonMove(state); // the driver's actual no-progress/failure notification
            state.moveTarget = null;
            for (int beat = 0; beat < 8; beat++) {
                pq.grindTick();
                LudiStages.gatherPasses(bot, 1);
                assertEquals(new Point(1000, 0), state.moveTarget);
            }
        }
    }

    @Test
    void aFreshDropIsNotMistakenForARejectedPickup() throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 98);
        floor(map, 1, -1000, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        MapItem drop = pass(99309, new Point(0, 0));
        drop.setDropTime(System.currentTimeMillis() + 1000);
        inject(map, drop);
        try (var loot = mockStatic(DropCommands.class, CALLS_REAL_METHODS)) {
            loot.when(() -> DropCommands.botLootSingleDrop(bot, drop)).thenAnswer(inv -> {
                drop.setPickedUp(true);
                map.removeMapObject(drop);
                return null;
            });
            PqActions.lootSteppedOn(bot, new int[]{LudiPqData.PASS});
            loot.verify(() -> DropCommands.botLootSingleDrop(bot, drop), never());
            drop.setDropTime(System.currentTimeMillis() - 1000);
            MovementClock.advance(250);
            PqActions.lootSteppedOn(bot, new int[]{LudiPqData.PASS});
            assertTrue(drop.isPickedUp(), "the 400ms host settle gate must remain retryable");
        }
    }

    @Test
    void failedPickupStateIsScopedToTheMapInstanceAndBotLifetime() throws Exception {
        MapleMap first = map(LudiPqData.ENTRY_MAP + 98);
        floor(first, 1, -1000, 0, 1600);
        createBot(first, new Point(0, 0), Job.HUNTER);
        MapItem drop = pass(99310, new Point(0, 0));
        inject(first, drop);
        try (var loot = mockStatic(DropCommands.class, CALLS_REAL_METHODS)) {
            loot.when(() -> DropCommands.botLootSingleDrop(bot, drop)).thenAnswer(inv -> null);
            PqActions.lootSteppedOn(bot, new int[]{LudiPqData.PASS});
            MovementClock.advance(250);
            PqActions.lootSteppedOn(bot, new int[]{LudiPqData.PASS});
            loot.verify(() -> DropCommands.botLootSingleDrop(bot, drop));

            MapleMap next = map(first.getId()); // a different instance, even with the same map id
            floor(next, 1, -1000, 0, 1600);
            when(bot.getMap()).thenReturn(next);
            inject(next, drop);
            MovementClock.advance(250);
            PqActions.lootSteppedOn(bot, new int[]{LudiPqData.PASS});
            loot.verify(() -> DropCommands.botLootSingleDrop(bot, drop), times(2));

            PqActions.clearSeekState(BOT_ID);
            PqActions.lootSteppedOn(bot, new int[]{LudiPqData.PASS});
            loot.verify(() -> DropCommands.botLootSingleDrop(bot, drop), times(3));
        }
    }

    @Test
    void concurrentMacroAndCombatLoopsCannotReplaceTheCommittedPickup() throws Exception {
        MapleMap map = map(LudiPqData.ENTRY_MAP + 98);
        floor(map, 1, -1000, 0, 1600);
        createBot(map, new Point(0, 0), Job.HUNTER);
        LudiPQBot pq = combatBot();
        MapItem drop = pass(99311, new Point(-520, 0));
        inject(map, drop);
        inject(map, monster(9300005, 99312, new Point(1000, 0)));
        pq.grindTick();
        long progressAt = state.moveProgressAtMs;
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var combat = workers.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                for (int beat = 0; beat < 100; beat++) pq.grindTick();
                return null;
            });
            var macro = workers.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                for (int beat = 0; beat < 100; beat++) LudiStages.gatherPasses(bot, 1);
                return null;
            });
            start.countDown();
            combat.get(10, TimeUnit.SECONDS);
            macro.get(10, TimeUnit.SECONDS);
        }
        assertEquals(drop.getPosition(), state.moveTarget);
        assertEquals(progressAt, state.moveProgressAtMs);
    }

    private LudiPQBot combatBot() {
        when(bot.getParty()).thenReturn(mock(org.gms.net.server.world.Party.class));
        LudiPQBot pq = mock(LudiPQBot.class, CALLS_REAL_METHODS);
        doReturn(bot).when(pq).getChr();
        doReturn(true).when(pq).getRunning();
        doReturn(mock(BotDeath.class)).when(pq).death();
        doReturn(mock(BotDebuffState.class)).when(pq).status();
        return pq;
    }

    private MapItem pass(int oid, Point at) {
        MapItem drop = new MapItem(new Item(LudiPqData.PASS, (short) 1, (short) 1), at,
                null, bot, null, (byte) 2, false);
        drop.setObjectId(oid);
        drop.setDropTime(System.currentTimeMillis() - 5000L);
        return drop;
    }

    /** A melee kit still closes - the standoff is a projectile rule, not a retreat for everyone. */
    @Test
    void aMeleeKitStillClosesToItsOwnReach() throws Exception {
        MapleMap map = map(922019995);
        floor(map, 1, -600, 0, 900);
        createBot(map, new Point(0, 0), Job.BEGINNER);
        Monster mob = monster(9300005, 99142, new Point(400, 0));
        inject(map, mob);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            for (int beat = 0; beat < 600; beat++) {
                PqActions.seekAndAttack(bot);
                tick();
            }
        }
        int dx = Math.abs(bot.getPosition().x - 400);
        assertTrue(dx <= BotAttackDriver.attackReachX(bot),
                "a melee kit must close to its own reach; dx=" + dx);
    }

    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"HUNTER", "CLERIC"})
    void projectilesStillFaceAndHitAForeignLedge(Job job) throws Exception {
        MapleMap map = map(job == Job.HUNTER ? 922019977 : 922019978);
        floor(map, 1, -100, 0, 100);
        floor(map, 2, 200, -40, 300);
        createBot(map, new Point(0, 0), job);
        Monster target = monster(9300005, 99111, new Point(250, -40));
        inject(map, target);
        assertTrue(BotAttackDriver.canReach(bot, target));
        try (var effects = mockStatic(BotAttackEffects.class)) {
            assertTrue(BotAttackDriver.forceSingle(bot).hit(), "route-aware facing preserves cross-ledge shots");
        }
    }

    // =========================================================================
    // Stage 9 - the boss
    // =========================================================================

    /**
     * A ranged kit must not fight Alishar from inside his touch box.
     *
     * <p>Two defects stacked here. The chase only stopped on {@code !canReach}, and the reach box
     * is symmetric around the bot - so "in reach" held at distance ZERO and the bot kept walking
     * onto the boss. And when the boss walked at the bot, nothing stepped back: a bowman stood
     * still and fired while Alishar closed in. Measured before the fix: the bot ended at dx=1
     * (touching) and, when the boss moved, at dx=0.
     */
    @Test
    void stage9ARangedKitNeverFightsAlisharFromInsideHisTouchBox() throws Exception {
        MapleMap map = realMap(922010900);
        assumeTrue(map != null, "GMS083 Map.wz required");
        createBot(map, new Point(-171, 178), Job.HUNTER);
        AtomicReference<Point> bossPos = new AtomicReference<>(new Point(941, 184));
        Monster boss = monster(9300012, 998120, new Point(941, 184));
        when(boss.getPosition()).thenAnswer(inv -> bossPos.get());
        when(boss.isBoss()).thenReturn(true);
        inject(map, boss);
        int tightest = Integer.MAX_VALUE;
        try (var effects = mockStatic(BotAttackEffects.class)) {
            for (int beat = 0; beat < 500; beat++) {
                Point before = bot.getPosition();
                Point chase = bossPos.get();
                // Alishar walks at the bot the way a live boss chases its nearest player.
                int step = Math.min(2, Math.abs(chase.x - before.x));
                if (beat > 60 && step > 0) {
                    bossPos.set(new Point(chase.x > before.x ? chase.x - step : chase.x + step, chase.y));
                }
                LudiStages.applyChasePolicy(bot);
                PqActions.seekAndAttack(bot);
                tick();
                if (beat > 60) {
                    tightest = Math.min(tightest, Math.abs(bot.getPosition().x - bossPos.get().x));
                }
            }
        }
        assertTrue(tightest >= 110,
                "Alishar must never be allowed inside the bowman's standoff; tightest=" + tightest
                        + " bot=" + bot.getPosition() + " boss=" + bossPos.get());
    }

    /** The altar is left to the item trigger and never blocks the fight. */
    @Test
    void anUnreachableCrystalNeverArmsAWalkAndCannotBlockTheBoss() throws Exception {
        MapleMap map = map(922019975);
        floor(map, 1, -400, 184, 1200);
        floor(map, 2, 550, 0, 650);
        createBot(map, new Point(-171, 184), Job.BEGINNER);
        Reactor crystal = reactor(2201003, 99104, new Point(599, 0));
        inject(map, crystal);
        assertFalse(GCMovement.canPathTo(bot, 599, 0));
        LudiStages.fightBoss(bot);
        assertNull(state.moveTarget, "do not walk to a player-operated altar");
        assertFalse(PqActions.movementShielded(BOT_ID));

        when(crystal.getReactorType()).thenReturn(-1);
        Monster boss = monster(9300012, 99105, new Point(700, 184));
        when(boss.isBoss()).thenReturn(true);
        inject(map, boss);
        LudiStages.fightBoss(bot);
        assertEquals(new Point(700, 184), state.moveTarget, "immediately chase the summoned Boss");
    }

    @Test
    void anItemTriggeredCrystalIsNotStruckEvenInReach() throws Exception {
        MapleMap map = map(922019976);
        floor(map, 1, 500, 0, 700);
        createBot(map, new Point(590, 0), Job.BEGINNER);
        inject(map, reactor(2201003, 99106, new Point(599, 0)));
        try (var swings = mockStatic(BotAttack.class); var reactors = mockStatic(CustomReactor.class)) {
            swings.when(() -> BotAttack.basicSwing(bot)).thenReturn(true);
            assertFalse(PqActions.hitReactor(bot, 99106));
            assertFalse(PqActions.hitReactorIfInReach(bot, 99106));
            LudiStages.fightBoss(bot);
            reactors.verifyNoInteractions();
            swings.verify(() -> BotAttack.basicSwing(bot), never());
        }
        assertNull(state.moveTarget);
        assertFalse(PqActions.movementShielded(BOT_ID));
    }

    @Test
    void aDistantCrystalDoesNotOverwriteAnotherProducersWalk() throws Exception {
        MapleMap map = map(922019979);
        floor(map, 1, -400, 184, 1200);
        floor(map, 2, 550, 0, 650);
        createBot(map, new Point(-171, 184), Job.BEGINNER);
        inject(map, reactor(2201003, 99112, new Point(599, 0)));
        Point pickup = new Point(0, 184);
        GCMovement.move(bot, pickup.x, pickup.y);
        LudiStages.fightBoss(bot);
        assertEquals(pickup, state.moveTarget, "a failed summon attempt owns no movement order");
    }

    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"HUNTER"})
    void stage7RangedBotWalksToAFiringPositionAndKeepsItOnCombatBeats(Job job) throws Exception {
        MapleMap map = realMap(922010700);
        createBot(map, new Point(-43, -783), job);
        state.movementProfile = BotMovementProfile.fromCharacter(bot);
        BotNavigationGraphProvider.getGraph(map, state.movementProfile);
        try (var effects = mockStatic(BotAttackEffects.class)) {
            int[][] targets = {{9300170, 224, -1044}, {9300169, 219, -1276}, {9300171, 228, -1543}};
            Monster[] mobs = new Monster[targets.length];
            for (int i = 0; i < targets.length; i++) {
                mobs[i] = monster(targets[i][0], 99107 + i, new Point(targets[i][1], targets[i][2]));
                inject(map, mobs[i]);
            }
            for (int i = 0; i < targets.length; i++) {
                int[] row = targets[i];
                Monster target = mobs[i];
                assertFalse(GCMovement.canPathTo(bot, row[1], row[2]));
                LudiStages.gatherPasses(bot, 7);
                if (!BotAttackDriver.canReach(bot, target)) {
                    assertNotNull(state.moveTarget, "an inaccessible mob floor is not an inaccessible shot");
                    Point firing = new Point(state.moveTarget);
                    assertTrue(GCMovement.canPathTo(bot, firing.x, firing.y));
                    assertNotEquals(target.getPosition(), firing);
                }
                for (int tick = 0; tick < 1200 && !BotAttackDriver.canReach(bot, target); tick++) {
                    if (tick % 5 == 0) PqActions.seekAndAttack(bot);
                    tick();
                }
                assertTrue(BotAttackDriver.canReach(bot, target),
                        "reach the firing ledge for mob " + row[0] + "; ended at " + bot.getPosition());
                assertTrue(BotAttackDriver.forceSingle(bot).hit(), "the selected shot must actually hit");
                PqActions.seekAndAttack(bot);
                assertNull(state.moveTarget, "hold the shot instead of walking onto the mob's ledge");
                when(target.isAlive()).thenReturn(false);
            }
        }
    }

    @Test
    void stage7MeleeBotDoesNotWalkAtAnImpossibleShot() throws Exception {
        MapleMap map = realMap(922010700);
        createBot(map, new Point(-43, -783), Job.BEGINNER);
        inject(map, monster(9300170, 99110, new Point(224, -1044)));
        LudiStages.gatherPasses(bot, 7);
        assertNull(state.moveTarget);
        for (int beat = 0; beat < 20; beat++) {
            MovementClock.advance(250);
            PqActions.seekAndAttack(bot);
            assertNull(state.moveTarget, "the sticky restriction also governs the combat beat");
        }
    }

    /**
     * A cast is not the "ranged personnel" the frame asks for. Stage 7's shelves stay out of a
     * mage's reach: it is never offered a firing ledge, so it never snipes the three Ratz from
     * across the room. (Its own in-range AoE is untouched - only the remote role is refused.)
     */
    @Test
    void aMageIsNeverGivenAStage7FiringPosition() throws Exception {
        MapleMap map = realMap(922010700);
        createBot(map, new Point(-43, -783), Job.CLERIC);
        state.movementProfile = BotMovementProfile.fromCharacter(bot);
        BotNavigationGraphProvider.getGraph(map, state.movementProfile);
        Monster ratz = monster(9300170, 99150, new Point(224, -1044));
        inject(map, ratz);
        assertNull(BotAttackDriver.firingPositions(bot, ratz),
                "a mage gets no remote firing ledge");
        LudiStages.gatherPasses(bot, 7);
        assertNull(state.moveTarget,
                "with no firing ledge there is no shot to walk to, so the mage stays put");
    }

    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"HUNTER"})
    void actualAutoBeatsKillAllThreeStage7Targets(Job job) throws Exception {
        MapleMap map = realMap(922010700);
        createBot(map, new Point(-43, -783), job);
        state.movementProfile = BotMovementProfile.fromCharacter(bot);
        BotNavigationGraphProvider.getGraph(map, state.movementProfile);
        Monster[] mobs = {monster(9300170, 99125, new Point(224, -1044)),
                monster(9300169, 99126, new Point(219, -1276)), monster(9300171, 99127, new Point(228, -1543))};
        for (Monster mob : mobs) inject(map, mob);
        AtomicInteger kills = new AtomicInteger();
        org.mockito.stubbing.Answer<BotAttackEffects.StrikeResult> landHits = inv -> {
            Map<Monster, ?> hits = inv.getArgument(1);
            for (Monster mob : hits.keySet()) {
                if (mob.isAlive()) kills.incrementAndGet();
                doReturn(false).when(mob).isAlive();
            }
            return KILLED;
        };
        try (var effects = mockStatic(BotAttackEffects.class)) {
            effects.when(() -> BotAttackEffects.rangedStrike(eq(bot), anyMap(), anyInt(), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyInt(), anyShort(), any())).thenAnswer(landHits);
            effects.when(() -> BotAttackEffects.magicStrike(eq(bot), anyMap(), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyInt(), anyShort())).thenAnswer(landHits);
            for (int t = 0; t < 1200 && kills.get() < mobs.length; t++) {
                if (t % 5 == 0) {
                    BotAttackDriver.clearBot(BOT_ID); // advance attack cadence without real sleeps
                    if (t == 0) LudiStages.gatherPasses(bot, 7);
                    else PqActions.seekAndAttack(bot);
                }
                tick();
            }
        }
        assertEquals(3, kills.get(), "only actual AUTO target lists retire the mobs, never forceSingle");
    }

    @Test
    void firingSearchResolvesCombatAndMovementOnceInsteadOfPerCandidate() throws Exception {
        MapleMap map = map(922019990);
        floor(map, 1, -100, 0, 100);
        for (int i = 0; i < 12; i++) floor(map, 2 + i, 200 + i * 10, -50, 205 + i * 10);
        createBot(map, new Point(0, 0), Job.HUNTER);
        Monster target = monster(9300170, 99128, new Point(500, -100));
        try (var equipment = mockStatic(BotAttack.class, CALLS_REAL_METHODS);
             var profiles = mockStatic(BotMovementProfile.class, CALLS_REAL_METHODS)) {
            Method search = PqActions.class.getDeclaredMethod("findFiringPosition", Character.class, Monster.class);
            search.setAccessible(true);
            assertNotNull(search.invoke(null, bot, target));
            equipment.verify(() -> BotAttack.resolveEquippedWeaponType(bot), times(1));
            profiles.verify(() -> BotMovementProfile.fromCharacter(bot), times(1));
        }
    }

    @Test
    void reachableGroundUsesTheRealSlopeAndVerticalBox() throws Exception {
        MapleMap map = map(922019993);
        map.getFootholds().insert(new Foothold(new Point(0, 0), new Point(300, -150), 1));
        createBot(map, new Point(0, 0), Job.HUNTER);
        var bounds = new java.awt.Rectangle(100, -145, 150, 35);
        Point shot = GCMovement.nearestReachableGround(bot, bounds);
        assertNotNull(shot);
        assertTrue(bounds.contains(shot));
        assertEquals(-shot.x / 2, shot.y, 1);
        assertTrue(GCMovement.canPathTo(bot, shot.x, shot.y));
    }

    @ParameterizedTest
    @EnumSource(value = Job.class, names = {"THIEF", "BRAWLER"})
    void theCrossingPolicyOwnsAndRetiresOnlyItsOwnHide(Job job) throws Exception {
        MapleMap map = map(922010506);
        floor(map, 1, -200, 0, 200);
        floor(map, 2, -200, -630, 200);
        createBot(map, new Point(0, 0), job);
        inject(map, monster(9300013, 99131, new Point(0, 0)));
        try (var buffs = mockStatic(BotBuffEffects.class)) {
            buffs.when(() -> BotBuffEffects.showBuff(eq(bot), anyInt())).thenAnswer(inv -> {
                BotAuraState.onAuraShown(bot, inv.getArgument(1));
                return 120000;
            });
            tick();
            assertTrue(BotAuraState.isMonsterImmune(bot));
            BotPhysicsEngine.teleportTo(state, bot, new Point(0, -630));
            tick();
            assertFalse(BotAuraState.isMonsterImmune(bot));
            BotAuraState.onAuraShown(bot, job == Job.THIEF ? 4001003 : 5101007);
            tick();
            assertTrue(BotAuraState.isMonsterImmune(bot), "a separate hide was not granted by the crossing policy");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {2000, 6000})
    void guardHideTracksPhysicsRatherThanTheMacroBeat(int macroMs) throws Exception {
        MapleMap map = realMap(922010506);
        createBot(map, new Point(179, -223), Job.THIEF);
        state.movementProfile = BotMovementProfile.fromCharacter(bot);
        BotNavigationGraphProvider.getGraph(map, state.movementProfile);
        inject(map, reactor(2202003, 99108, new Point(-83, -630)));
        Monster guard = monster(9300013, 99109, new Point(62, -443));
        inject(map, guard);
        AtomicInteger contacts = new AtomicInteger();
        Method touching = BotContactDamage.class.getDeclaredMethod("isMobTouchingBot",
                BotMovementState.class, Character.class, Monster.class);
        touching.setAccessible(true);
        var skillData = org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.SKILL)
                .getData("400.img").getChildByPath("skill/4001003");
        Method loadSkill = org.gms.client.SkillFactory.class.getDeclaredMethod("loadFromData",
                int.class, org.gms.provider.Data.class);
        loadSkill.setAccessible(true);
        var darkSight = (org.gms.client.Skill) loadSkill.invoke(null, 4001003, skillData);
        try (var damage = mockStatic(BotContactDamage.class, CALLS_REAL_METHODS);
             var skills = mockStatic(org.gms.client.SkillFactory.class, CALLS_REAL_METHODS)) {
            skills.when(() -> org.gms.client.SkillFactory.getSkill(4001003)).thenReturn(darkSight);
            damage.when(() -> BotContactDamage.tickMobDamage(state, bot)).thenAnswer(inv -> {
                if ((boolean) touching.invoke(null, state, bot, guard)) {
                    contacts.incrementAndGet();
                    assertTrue(BotAuraState.isMonsterImmune(bot),
                            "hide must be up BEFORE the touch check at " + bot.getPosition());
                }
                state.lastMobTouchCheckPos = new Point(bot.getPosition());
                state.lastMobTouchMapId = bot.getMapId();
                return null;
            });
            for (int tick = 0; tick < 120; tick++) {
                if (tick * 50 % macroMs == 0) LudiStages.sneakDoorRooms(bot);
                tick();
            }
        }
        assertTrue(contacts.get() > 0, "the simulation must actually cross the guard's body");
        BotPhysicsEngine.teleportTo(state, bot, new Point(-83, -630));
        tick();
        assertFalse(BotAuraState.isMonsterImmune(bot), "the safe box ledge is not a permanent hide");
    }

    /**
     * LPQ stage 4's door rooms are 1866px wide, and the room a bot warps into is NOT always its
     * right-hand spawn ledge: {@code 922010400}'s {@code in01/in02/in05} target the room's
     * {@code st00} (x≈295, right side) while {@code in03/in04} target {@code out00} (x≈-1366, the
     * LEFT exit). The room's only mob stands on the left shelf, so the two spawn-ledge landings
     * sat 914/917px away while the left-exit landings sat 697/726px away. The chase used to filter
     * candidates by {@code |dx| <= 900}, which read exactly those two rooms as "quiet" while
     * {@code LudiStages.workDoorRooms}' whole-map {@code killableMobPresent} still reported work
     * left - the bot neither fought nor left, and only a real player entering the room ever moved
     * it (the host hands mob control to real clients only, so the mob sat still until someone
     * walked in and dragged it into range).
     */
    @ParameterizedTest(name = "room {0}: st00 landing({1},{2}) -> mob({3},{4})")
    @CsvSource({
            "922010401, 295, -79, -619, 225",  // dx 914 - 14px past the old cap
            "922010405, 307, -79, -610, 225"   // dx 917
    })
    void aStage4DoorRoomMobBeyondTheOldHorizontalCapIsStillHunted(int mapId, int entryX, int entryY,
                                                                  int mobX, int mobY) throws Exception {
        MapleMap map = realMap(mapId);
        createBot(map, new Point(entryX, entryY), Job.BEGINNER);
        Monster mob = monster(9300008, 99140 + mapId % 10, new Point(mobX, mobY));
        inject(map, mob);
        assertTrue(Math.abs(mobX - entryX) > 900, "this room only exercises the bug past the old cap");

        PqActions.seekAndAttack(bot);
        assertNotNull(state.moveTarget, "the room's only mob must be chased, not read as quiet");
        assertEquals(mobX, state.moveTarget.x, "the chase must aim at the mob's own floor pixel");
        assertTrue(GCMovement.canPathTo(bot, mobX, mobY), "the mob's shelf must be reachable");

        // End to end: production driver ticks must actually close the gap into attack reach.
        boolean reached = false;
        for (int beat = 0; beat < 400 && !reached; beat++) { // 100s at 250ms/beat
            PqActions.seekAndAttack(bot);
            reached = BotAttackDriver.canReach(bot, mob);
            if (!reached) {
                for (int t = 0; t < 5; t++) tick(); // 250ms of 50ms ticks
            }
        }
        assertTrue(reached, "the bot must walk from the door into the mob's attack reach; ended at "
                + bot.getPosition());
    }

    @Test
    void aStage4LeftExitLandingStillWorks() throws Exception {
        // in03 targets out00 (-1366), 726px from the mob - inside the old cap, so it never stalled.
        MapleMap map = realMap(922010403);
        createBot(map, new Point(-1366, -81), Job.BEGINNER);
        inject(map, monster(9300008, 99145, new Point(-640, 225)));
        PqActions.seekAndAttack(bot);
        assertNotNull(state.moveTarget, "the in-range left-exit landing must keep working");
        assertEquals(-640, state.moveTarget.x);
    }

    @Test
    void aWarpOutOfTheGuardRoomRetiresItsHide() throws Exception {
        MapleMap guardRoom = map(922010506);
        floor(guardRoom, 1, -100, 0, 100);
        createBot(guardRoom, new Point(0, 0), Job.THIEF);
        inject(guardRoom, monster(9300013, 99118, new Point(0, 0)));
        try (var buffs = mockStatic(BotBuffEffects.class)) {
            buffs.when(() -> BotBuffEffects.showBuff(bot, 4001003)).thenAnswer(inv -> {
                BotAuraState.onAuraShown(bot, 4001003);
                return 120000;
            });
            tick();
        }
        assertTrue(BotAuraState.isMonsterImmune(bot));
        MapleMap next = map(922019980);
        floor(next, 1, -100, 0, 100);
        when(bot.getMap()).thenReturn(next); when(bot.getMapId()).thenReturn(next.getId());
        tick();
        assertFalse(BotAuraState.isMonsterImmune(bot));
    }

    @Test
    void aStaleMacroPositionCannotCancelThePhysicsGuardsHide() throws Exception {
        MapleMap map = map(922010506);
        floor(map, 1, -200, -630, 200);
        floor(map, 2, -200, 0, 200);
        createBot(map, new Point(0, -630), Job.THIEF);
        inject(map, monster(9300013, 99119, new Point(0, -443)));
        AtomicReference<Point> position = new AtomicReference<>(new Point(0, -630));
        CountDownLatch sampled = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        when(bot.getPosition()).thenAnswer(inv -> {
            Point snapshot = position.get();
            if (Thread.currentThread().getName().equals("lpq-macro-review")) {
                sampled.countDown();
                assertTrue(resume.await(5, TimeUnit.SECONDS));
            }
            return snapshot;
        });
        try (var macro = Executors.newSingleThreadExecutor(r -> new Thread(r, "lpq-macro-review"));
             var buffs = mockStatic(BotBuffEffects.class)) {
            buffs.when(() -> BotBuffEffects.showBuff(bot, 4001003)).thenAnswer(inv -> {
                BotAuraState.onAuraShown(bot, 4001003);
                return 120000;
            });
            var work = macro.submit(() -> LudiStages.sneakDoorRooms(bot));
            try {
                assertTrue(sampled.await(5, TimeUnit.SECONDS));
                position.set(new Point(0, -443));
                state.lock.lock();
                try {
                    BotAuraState.updateGuardHide(bot);
                } finally {
                    state.lock.unlock();
                }
                assertTrue(BotAuraState.isMonsterImmune(bot));
            } finally {
                resume.countDown();
            }
            work.get(5, TimeUnit.SECONDS);
            assertTrue(BotAuraState.isMonsterImmune(bot), "macro work never owns guard-hide cancellation");
        }
    }

    /**
     * A teleport is not a walk: the anti-tunnel sweep must not span it.
     *
     * <p>Reproduces the reported "hidden thief loses ~500 HP on the safe box ledge": the bot crossed
     * the stage-5 guard room while nobody was on the map (the driver advances such a bot
     * analytically - one tick can be 1-4s of travel), so the contact layer never refreshed its
     * "previous foot pixel". When a real player then entered, the next observed tick swept one
     * rectangle from the entry landing all the way to the box ledge, through the golem standing
     * between them, and the golem's PAD 999 hit landed on a bot that was 189px above it and could
     * not have been touched.
     */
    @Test
    void anUnobservedCrossingCannotLandTheGuardOnArrival() throws Exception {
        MapleMap map = realMap(922010506);
        createBot(map, new Point(179, -223), Job.THIEF);            // st00, the room's entry landing
        when(bot.getCurrentMaxHp()).thenReturn(5000);               // a hit that lands would really cost HP
        inject(map, monster(9300013, 99121, new Point(-80, -441)));

        // One observed contact beat at the landing: the sweep anchor is a real neighbouring pixel.
        ObserverTracker.markObservedNow(map);
        BotContactDamage.tickMobDamage(state, bot);
        assertNotNull(state.lastMobTouchCheckPos, "sanity: an observed beat seeds the anchor");
        verify(bot, never()).safeAddHP(anyInt());

        // The player leaves; the bot crosses the golem's floor to the box ledge with nobody watching.
        // Nothing about that stretch is a physics walk - the driver advances such a bot analytically
        // (tryCoarseAdvance writes the body straight to an interpolated point, one tick being 1-4s of
        // travel), so the contact layer must not keep the landing as "the previous pixel".
        MovementClock.advance(2_500L);
        bot.setPosition(new Point(-83, -630));
        BotContactDamage.tickMobDamage(state, bot);
        assertNull(state.lastMobTouchCheckPos,
                "an unobserved stretch is not a walk: its anchor must not survive into the next sweep");

        // The player walks in: the first observed beat must not read that crossing as a walk.
        ObserverTracker.markObservedNow(map);
        BotContactDamage.tickMobDamage(state, bot);
        verify(bot, never()).safeAddHP(anyInt());
    }

    /**
     * The same rule at the other discontinuity: a rescue / wedge / promotion teleport.
     *
     * <p>{@code resetEntryStateAfterTeleport} is the single funnel every snap goes through, but it
     * only cleared NAV state - the contact sweep's anchor survived, so the first tick after a snap
     * swept the whole teleport distance and hit everything on the way.
     */
    @Test
    void aTeleportCannotLandTheGuardOnArrival() throws Exception {
        MapleMap map = realMap(922010506);
        createBot(map, new Point(179, -223), Job.THIEF);
        when(bot.getCurrentMaxHp()).thenReturn(5000);
        inject(map, monster(9300013, 99122, new Point(-80, -441)));
        ObserverTracker.markObservedNow(map);
        BotContactDamage.tickMobDamage(state, bot);
        assertNotNull(state.lastMobTouchCheckPos, "sanity: an observed beat seeds the anchor");

        // A recover-snap from the entry landing up to the box ledge, then the next contact beat.
        BotPhysicsEngine.teleportTo(state, bot, new Point(-83, -630));
        BotMovementManager.resetEntryStateAfterTeleport(state);
        assertNull(state.lastMobTouchCheckPos, "a teleport is not a walk: the anchor dies with it");

        BotContactDamage.tickMobDamage(state, bot);
        verify(bot, never()).safeAddHP(anyInt());
    }

    @ParameterizedTest
    @CsvSource({"100, 51, true", "200, 151, false"})
    void aRangedRetreatMustStayOnTheWalkableSideOfTheTowerWall(int x, int mobX, boolean canRetreat) throws Exception {
        MapleMap map = realMap(922010300);
        createBot(map, new Point(x, -1247), Job.HUNTER);
        Monster mob = monster(9300007, 99123, new Point(mobX, -1247));
        inject(map, mob);
        try (var attacks = mockStatic(BotAttackDriver.class)) {
            attacks.when(() -> BotAttackDriver.canReach(bot, mob)).thenReturn(true);
            attacks.when(() -> BotAttackDriver.isProjectile(bot)).thenReturn(true);
            attacks.when(() -> BotAttackDriver.attackReachX(bot)).thenReturn(300);
            attacks.when(() -> BotAttackDriver.attackReachY(bot)).thenReturn(80);
            PqActions.seekAndAttack(bot);
        }
        assertEquals(canRetreat ? new Point(x + 90, -1247) : null, state.moveTarget,
                "a same-height foothold beyond FH268 must not become a tracked retreat goal");
    }

    @ParameterizedTest
    @CsvSource({"-175, -126", "175, 126", "-260, -211", "260, 211"})
    void stage7RetreatCannotRunPastItsLandingPlatform(int x, int mobX) throws Exception {
        MapleMap map = realMap(922010700);
        createBot(map, new Point(x, -211), Job.HUNTER);
        state.alertResetScheduled = true;
        Monster mob = monster(9300010, 99131, new Point(mobX, -211));
        inject(map, mob);
        try (var attacks = mockStatic(BotAttackDriver.class)) {
            attacks.when(() -> BotAttackDriver.canReach(bot, mob)).thenReturn(true);
            attacks.when(() -> BotAttackDriver.isProjectile(bot)).thenReturn(true);
            attacks.when(() -> BotAttackDriver.attackReachX(bot)).thenReturn(300);
            attacks.when(() -> BotAttackDriver.attackReachY(bot)).thenReturn(80);
            LudiStages.applyChasePolicy(bot);
            for (int frame = 0; frame < 100; frame++) {
                if (frame % 5 == 0) PqActions.seekAndAttack(bot, true);
                tick();
                assertFalse(state.inAir, "voluntary retreat left the platform at " + bot.getPosition()
                        + "; goal=" + state.moveTarget + "; speed=" + state.hspeed);
                assertEquals(-211, bot.getPosition().y);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"-265, HUNTER", "-264, HUNTER", "264, HUNTER", "265, HUNTER", "-265, CLERIC", "265, CLERIC"})
    void stage7ContactRecoilCannotFallThroughTheBottomFloor(int x, Job job) throws Exception {
        MapleMap map = realMap(922010700);
        int dir = Integer.signum(x);
        createBot(map, new Point(job == Job.CLERIC ? x - dir * 150 : x, -211), job);
        state.alertResetScheduled = true;
        if (job == Job.CLERIC) {
            assertTrue(GCMovement.teleport(bot, x, -211));
            assertEquals(new Point(x, -211), bot.getPosition(), "a real blink can land on the wall column");
        }
        BotContactDamage.reactToHit(state, bot, dir * 9);
        for (int frame = 0; frame < 80 && state.inAir; frame++) {
            BotMovementManager.tickAirborne(state, bot.getPosition());
            MovementClock.advance(50);
            assertTrue(bot.getPosition().y <= -211,
                    "recoil fell below the Rombard floor at " + bot.getPosition());
        }
        assertFalse(state.inAir);
        assertEquals(-211, bot.getPosition().y);
    }

    @ParameterizedTest
    @CsvSource({"-60, 0, 0, false", "-20, 0, 0, true", "0, 60, 0, true", "-60, 0, 100, false"})
    void walkRegionConnectivityMatchesThePhysicalWallEndpoint(int top, int bottom, int leftY, boolean walkable) throws Exception {
        MapleMap map = map(922019930 + top + 60 + leftY);
        Foothold left = new Foothold(new Point(-100, leftY), new Point(0, 0), 1);
        Foothold right = new Foothold(new Point(0, 0), new Point(100, 0), 2);
        left.setNext(2);
        right.setPrev(1);
        Foothold wall = new Foothold(new Point(0, top), new Point(0, bottom), 3);
        Foothold wallFoot = new Foothold(new Point(0, bottom), new Point(100, bottom), 4);
        wall.setNext(4);
        for (Foothold foothold : List.of(left, right, wall, wallFoot)) map.getFootholds().insert(foothold);
        createBot(map, new Point(-50, leftY / 2), Job.BEGINNER);
        BotNavigationGraph graph = BotNavigationGraphProvider.getGraph(map, BotMovementProfile.base());
        boolean blocked = BotPhysicsEngine.isGroundStepBlockedByWall(map, new Point(-1, leftY / 100), 2)
                || BotPhysicsEngine.isGroundStepBlockedByWall(map, new Point(1, 0), -2);
        assertEquals(!walkable, blocked);
        assertEquals(walkable, graph.findRegionId(map, new Point(-50, leftY / 2))
                == graph.findRegionId(map, new Point(50, 0)));
    }

    private void tick() throws Exception {
        ObserverTracker.markObservedNow(bot.getMap());
        runTick();
    }

    private void runTick() throws Exception {
        Method tick = GCMovementDriver.class.getDeclaredMethod("tick", BotMovementState.class);
        tick.setAccessible(true);
        try {
            tick.invoke(null, state);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof AssertionError assertion) throw assertion;
            throw e;
        }
        MovementClock.advance(50);
    }

    private void createBot(MapleMap map, Point initial, Job job) throws Exception {
        // Synthetic rooms reuse some real map ids to exercise map-scoped policy. Their
        // geometry must replace any earlier in-memory graph, never load an unrelated disk cache -
        // but a room whose geometry this class already baked does not need to be baked again.
        TestGraphBake.ensure(map, BotMovementProfile.base());
        AtomicReference<Point> position = new AtomicReference<>(initial);
        int mapId = map.getId();
        bot = mock(Character.class, RETURNS_DEEP_STUBS);
        when(bot.getId()).thenReturn(BOT_ID); when(bot.getMap()).thenReturn(map);
        when(bot.getMapId()).thenReturn(mapId); when(bot.getJob()).thenReturn(job);
        when(bot.getLevel()).thenReturn(40); when(bot.getHp()).thenReturn(5000);
        when(bot.isAlive()).thenReturn(true);
        when(bot.getTotalMoveSpeedStat()).thenReturn(100); when(bot.getTotalJumpStat()).thenReturn(100);
        when(bot.getPosition()).thenAnswer(inv -> position.get());
        when(bot.getParty()).thenReturn(null); when(bot.getEventInstance()).thenReturn(null);
        when(bot.getInventory(any()).getItem(anyShort())).thenReturn(null);
        when(bot.getClient().getChannel()).thenReturn(1); when(bot.getClient().getWorld()).thenReturn(0);
        doAnswer(inv -> { position.set(new Point(inv.getArgument(0))); return null; })
                .when(bot).setPosition(any());
        state = new BotMovementState(bot, null);
        state.movementProfile = BotMovementProfile.base();
        state.lastMap = map; state.lastProfileRefreshMs = Long.MAX_VALUE / 4;
        BotPhysicsEngine.teleportTo(state, bot, initial);
        states().put(BOT_ID, state);
    }

    private static MapleMap map(int id) {
        MapleMap map = new MapleMap(id, 0, 0, 922010000, 0f);
        map.setMapLineBoundings(-4000, 4000, -4000, 4000);
        map.setFootholds(new FootholdTree(new Point(-4000, -4000), new Point(4000, 4000)));
        return map;
    }

    private static MapleMap attackMap() {
        MapleMap map = map(922019995);
        floor(map, 1, -100, 0, 800);
        TestGraphBake.ensure(map, BotMovementProfile.base()); // bake real geometry before Mockito wraps hot accessors
        return spy(map);
    }

    private static MapleMap realMap(int id) {
        var source = org.gms.provider.DataProviderFactory.getDataProvider(org.gms.provider.wz.WZFiles.MAP);
        assumeTrue(source.getData(BotNavigationMapLoader.getMapName(id)) != null, "GMS083 Map.wz required");
        return BotNavigationMapLoader.loadMapGeometry(id);
    }

    private static void floor(MapleMap map, int id, int left, int y, int right) {
        map.getFootholds().insert(new Foothold(new Point(left, y), new Point(right, y), id));
    }

    private static Monster monster(int id, int oid, Point position) {
        Monster mob = mock(Monster.class, RETURNS_DEEP_STUBS);
        when(mob.getId()).thenReturn(id); when(mob.getObjectId()).thenReturn(oid);
        when(mob.getType()).thenReturn(MapObjectType.MONSTER); when(mob.getPosition()).thenReturn(position);
        when(mob.isAlive()).thenReturn(true); when(mob.getName()).thenReturn("regression target");
        return mob;
    }

    private static Reactor reactor(int id, int oid, Point position) {
        Reactor reactor = mock(Reactor.class);
        when(reactor.getId()).thenReturn(id); when(reactor.getObjectId()).thenReturn(oid);
        when(reactor.getType()).thenReturn(MapObjectType.REACTOR); when(reactor.getPosition()).thenReturn(position);
        when(reactor.isAlive()).thenReturn(true); when(reactor.isActive()).thenReturn(true);
        when(reactor.getReactorType()).thenReturn(id == LudiPqData.BOSS_CRYSTAL ? 100 : 0);
        return reactor;
    }

    @SuppressWarnings("unchecked")
    private static void inject(MapleMap map, MapObject object) throws Exception {
        Field objects = MapleMap.class.getDeclaredField("mapobjects"); objects.setAccessible(true);
        ((Map<Integer, MapObject>) objects.get(map)).put(object.getObjectId(), object);
    }

    @SuppressWarnings("unchecked")
    private static Map<Integer, BotMovementState> states() throws Exception {
        Field states = GCMovement.class.getDeclaredField("STATES"); states.setAccessible(true);
        return (Map<Integer, BotMovementState>) states.get(null);
    }
}
