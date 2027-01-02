package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.BuffStat;
import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.Disease;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.Inventory;
import org.gms.client.inventory.Item;
import org.gms.client.inventory.WeaponType;
import org.gms.client.status.MonsterStatus;
import org.gms.config.GameConfig;
import org.gms.constants.skills.Bandit;
import org.gms.constants.skills.Buccaneer;
import org.gms.constants.skills.ChiefBandit;
import org.gms.constants.skills.Corsair;
import org.gms.constants.skills.Crusader;
import org.gms.constants.skills.FPArchMage;
import org.gms.constants.skills.FPMage;
import org.gms.constants.skills.Fighter;
import org.gms.constants.skills.Gunslinger;
import org.gms.constants.skills.Hermit;
import org.gms.constants.skills.Hero;
import org.gms.constants.skills.ILWizard;
import org.gms.constants.skills.Magician;
import org.gms.constants.skills.Marauder;
import org.gms.constants.skills.Marksman;
import org.gms.constants.skills.Outlaw;
import org.gms.constants.skills.Paladin;
import org.gms.constants.skills.Ranger;
import org.gms.constants.skills.Rogue;
import org.gms.constants.skills.Shadower;
import org.gms.constants.skills.Sniper;
import org.gms.constants.skills.Warrior;
import org.gms.constants.skills.WhiteKnight;
import org.gms.net.packet.Packet;
import org.gms.net.server.Server;
import org.gms.net.server.world.Party;
import org.gms.net.server.world.World;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.ItemInformationProvider;
import org.gms.server.StatEffect;
import org.gms.server.life.MobSkill;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterDropEntry;
import org.gms.server.life.MonsterInformationProvider;
import org.gms.server.life.MonsterStats;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapleMap;
import org.gms.util.DatabaseConnection;
import org.gms.util.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotGrindSystem.CombatSpacing;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindBrain;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindTickRegistry;
import soloMapling.ArtificialPlayer.BotGrindSystem.MapMobIndex;
import soloMapling.ArtificialPlayer.BotGrindSystem.MobHitboxIndex;
import soloMapling.ArtificialPlayer.BotGrindSystem.RestSpotFinder;
import soloMapling.ArtificialPlayer.BotGrindSystem.Spot;
import soloMapling.ArtificialPlayer.BotGrindSystem.SpotFinder;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotDeath;
import soloMapling.ArtificialPlayer.BotMapEntryResponder;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.ArtificialPlayer.BotTypes.CompanionBot;
import soloMapling.ArtificialPlayer.BotTypes.TownWandererBot;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.GCMoveSystem.LodCounts;
import soloMapling.companion.CompanionRoster;
import soloMapling.companion.agent.CompanionBrain;
import soloMapling.companion.survival.CompanionSurvivalController;
import soloMapling.server.BotTickService;
import soloMapling.server.BotTiming;
import soloMapling.server.EventMessageSystem.EventBus;
import soloMapling.server.ExecutorServiceManager;
import soloMapling.server.MethodScheduler;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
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
        BotBuffDriver.clearBot(BOT_ID);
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

    @ParameterizedTest
    @ValueSource(ints = {100000000, 910000000, 910000022, 221024500, 200080101, 980000000})
    void publicBotsApproachDrinkAndStrikeBeforeResumingTheirRole(int mapId) {
        Monster mob = placeBot(Job.WARRIOR, 29, 1);
        when(map.getId()).thenReturn(mapId);
        when(map.isTown()).thenReturn(mapId == 100000000);
        when(map.hasRealPlayers()).thenReturn(true);
        when(map.getSpawnedMonstersOnMap()).thenReturn(1);
        when(map.getAllMonsters()).thenReturn(List.of(mob));
        when(bot.getMapId()).thenReturn(mapId);
        when(bot.getHp()).thenReturn(100);
        when(bot.getMaxHp()).thenReturn(1000);
        when(bot.getCurrentMaxHp()).thenReturn(1000);
        Point far = new Point(450, 0);
        when(mob.getPosition()).thenReturn(far);
        Runnable routine = mock(Runnable.class);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var lod = mockStatic(LodCounts.class);
             var movement = mockStatic(GCMovement.class);
             var wander = mockStatic(BotWanderSystem.class);
             var timing = mockStatic(BotTiming.class);
             var events = mockStatic(EventBus.class, RETURNS_DEEP_STUBS);
             var wheel = mockStatic(BotTickService.class)) {
            movement.when(() -> GCMovement.broadcastActiveAttack(eq(bot), any(Packet.class), anyInt())).thenReturn(true);
            movement.when(() -> GCMovement.isEnabled(bot)).thenReturn(true);
            movement.when(() -> GCMovement.canPathTo(bot, far.x, far.y)).thenReturn(true);
            movement.when(() -> GCMovement.moveTracking(eq(bot), eq(far.x), eq(far.y), anyInt())).thenReturn(far);
            BotSM owner = new TownWandererBot(bot) {
                @Override public void updateState() { routine.run(); }
            };
            Runnable tick = startTick(owner, wheel);
            owner.waitFor(60_000); // a pending shout/shop delay must not delay the first response
            tick.run();
            assertFalse(owner.isAvailableForAmbientActions());
            verify(bot).updateHp(400);
            wander.verify(() -> BotWanderSystem.setCombatHold(bot, true));
            movement.verify(() -> GCMovement.moveTracking(eq(bot), eq(far.x), eq(far.y), anyInt()));
            wheel.verify(() -> BotTickService.requestEarlierTick(eq(BOT_ID), same(tick), longThat(ms -> ms <= 250)));

            owner.waitFor(0);
            when(mob.getPosition()).thenReturn(new Point(40, 0));
            tick.run();
            var impact = ArgumentCaptor.forClass(Runnable.class);
            timing.verify(() -> BotTiming.after(anyLong(), impact.capture()));
            impact.getValue().run();
            verify(mob).damage(eq(bot), intThat(damage -> damage > 0), eq(false));
            movement.verify(() -> GCMovement.stopIfTarget(bot, far));
            verifyNoInteractions(routine);

            when(mob.isAlive()).thenReturn(false);
            tick.run();
            assertTrue(owner.isAvailableForAmbientActions());
            wander.verify(() -> BotWanderSystem.setCombatHold(bot, false));
            movement.verify(() -> GCMovement.disableIfIdle(bot), never());
            verify(routine).run();
        }
    }

    @Test
    void anIsolatedMobDoesNotInterruptWorkOrHideAWalkableTarget() {
        Monster isolated = placeBot(Job.WARRIOR, 29, 2);
        Monster other = (Monster) map.getMapObject(2);
        Point far = new Point(450, 0);
        when(isolated.getPosition()).thenReturn(new Point(0, -200));
        when(other.getPosition()).thenReturn(far);
        when(map.isTown()).thenReturn(true);
        when(map.hasRealPlayers()).thenReturn(true);
        when(map.getSpawnedMonstersOnMap()).thenReturn(2);
        when(map.getAllMonsters()).thenReturn(List.of(isolated, other));
        when(bot.getHp()).thenReturn(1000);
        Runnable routine = mock(Runnable.class);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var lod = mockStatic(LodCounts.class);
             var movement = mockStatic(GCMovement.class);
             var wheel = mockStatic(BotTickService.class)) {
            Runnable tick = startTick(new BotSM(bot) {
                @Override public void updateState() { routine.run(); }
            }, wheel);
            tick.run();
            verify(routine).run();
            movement.verify(() -> GCMovement.stop(bot), never());

            movement.when(() -> GCMovement.canPathTo(bot, far.x, far.y)).thenReturn(true);
            movement.when(() -> GCMovement.moveTracking(eq(bot), eq(far.x), eq(far.y), anyInt())).thenReturn(far);
            tick.run();
            movement.verify(() -> GCMovement.moveTracking(eq(bot), eq(far.x), eq(far.y), anyInt()));
            when(map.getSpawnedMonstersOnMap()).thenReturn(0);
            tick.run();
            movement.verify(() -> GCMovement.stopIfTarget(bot, far));
            movement.verify(() -> GCMovement.disableIfIdle(bot));
            verify(routine, times(2)).run();
        }
    }

    @Test
    void defenseIgnoresFriendlyMobsInstancesAndHuntingFields() {
        Monster mob = placeBot(Job.WARRIOR, 29, 1);
        when(bot.getHp()).thenReturn(100);
        when(map.getId()).thenReturn(200080101);
        when(map.hasRealPlayers()).thenReturn(true);
        when(map.getSpawnedMonstersOnMap()).thenReturn(1);
        when(map.getAllMonsters()).thenReturn(List.of(mob));
        when(mob.getStats().isFriendly()).thenReturn(true);
        Runnable routine = mock(Runnable.class);
        try (var weapons = weapon(WeaponType.SWORD1H);
             var lod = mockStatic(LodCounts.class);
             var movement = mockStatic(GCMovement.class);
             var wheel = mockStatic(BotTickService.class)) {
            Runnable tick = startTick(new BotSM(bot) {
                @Override public void updateState() { routine.run(); }
            }, wheel);
            tick.run();
            when(mob.getStats().isFriendly()).thenReturn(false);
            when(map.getEventInstance()).thenReturn(mock(EventInstanceManager.class));
            tick.run();
            when(map.getEventInstance()).thenReturn(null);
            when(map.getId()).thenReturn(100010100);
            tick.run();
            verify(routine, times(3)).run();
            movement.verify(() -> GCMovement.stop(bot), never());
        }
    }

    @ParameterizedTest
    @CsvSource({"100000100,100000000", "200080101,200000000", "910000010,910000000", "221024500,220000000"})
    void publicDeathGoesThroughSanctuaryBeforeResumingOnOriginalMap(int mapId, int homeId) throws Exception {
        MapleMap town = sanctuaryFor(mapId, homeId);
        List<MapleMap> worked = new ArrayList<>();
        try (var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class);
             var wheel = mockStatic(BotTickService.class)) {
            BotSM owner = new BotSM(bot) {
                @Override public void updateState() { worked.add(bot.getMap()); }
            };
            Runnable tick = startTick(owner, wheel);
            killAndExpire(owner.death());
            tick.run(); // host warp lock busy on the way home
            assertSame(map, bot.getMap());
            assertTrue(worked.isEmpty());
            tick.run();
            verify(bot).updateHp(1000);
            assertSame(town, bot.getMap());
            assertTrue(worked.isEmpty());

            tick.run(); // host rejected the first return warp: do not start recruiting here
            movement.verify(() -> GCMovement.changeMap(bot, mapId));
            assertTrue(worked.isEmpty());
            movement.when(() -> GCMovement.changeMap(bot, mapId)).thenAnswer(call -> {
                when(bot.getMap()).thenReturn(map);
                return null;
            });
            tick.run();
            assertEquals(List.of(map), worked);
            assertFalse(owner.death().isRecovering());
        }
    }

    @Test
    void aPartyWarpOutOfTheSanctuaryCancelsTheReturnTrip() throws Exception {
        MapleMap town = sanctuaryFor(200080101, 200000000);
        try (var movement = mockStatic(GCMovement.class)) {
            BotDeath death = new BotDeath(bot);
            killAndExpire(death);
            assertTrue(death.tick());
            assertTrue(death.tick());
            assertSame(town, bot.getMap());
            MapleMap instance = mock(MapleMap.class);
            when(instance.getId()).thenReturn(200000000); // same id, different map instance
            when(bot.getMap()).thenReturn(instance);
            assertFalse(death.tick());
            assertFalse(death.isRecovering());
            movement.verify(() -> GCMovement.changeMap(eq(bot), anyInt()), never());
        }
    }

    private MapleMap sanctuaryFor(int mapId, int homeId) {
        when(bot.getId()).thenReturn(BOT_ID);
        when(bot.getMap()).thenReturn(map);
        MapleMap town = mock(MapleMap.class);
        when(town.getId()).thenReturn(homeId);
        when(map.getId()).thenReturn(mapId);
        when(map.isTown()).thenReturn(mapId == 100000100);
        when(map.getReturnMapId()).thenReturn(homeId);
        when(bot.getMapId()).thenAnswer(call -> bot.getMap().getId());
        when(bot.getCurrentMaxHp()).thenReturn(1000);
        when(bot.getHp()).thenReturn(1000);
        doNothing().doAnswer(call -> {
            when(bot.getMap()).thenReturn(town);
            return null;
        }).when(bot).changeMap(homeId);
        return town;
    }

    private static void killAndExpire(BotDeath death) throws Exception {
        death.kill();
        var deadline = BotDeath.class.getDeclaredField("standUpAtMs");
        deadline.setAccessible(true);
        deadline.setLong(death, 0);
    }

    @Test
    void companionRestartsInterruptedFollowOnceAndRejoinsTheSameTrainingTarget() throws Exception {
        MapleMap town = companionField();
        Character target = mock(Character.class);
        when(target.getMap()).thenReturn(map);
        when(target.getMapId()).thenReturn(100010100);
        try (var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class);
             var wheel = mockStatic(BotTickService.class);
             var registry = mockStatic(GrindTickRegistry.class, RETURNS_DEEP_STUBS);
             var grind = mockConstruction(GrindBrain.class);
             var stocked = mockConstruction(CompanionSurvivalController.class)) {
            movement.when(() -> GCMovement.isEnabled(bot)).thenReturn(true);
            CompanionBot owner = CompanionBot.attach(bot, mock(CompanionBrain.class));
            Runnable tick = startTick(owner, wheel);
            owner.beginTrainingWith(target);
            when(target.getMapId()).thenReturn(101000000);
            tick.run();
            movement.verify(() -> GCMovement.follow(bot, target), times(2));

            killAndExpire(owner.death());
            movement.verify(() -> GCMovement.stop(bot));
            tick.run();
            assertSame(town, bot.getMap());
            tick.run();
            movement.verify(() -> GCMovement.follow(bot, target), times(3));
            when(target.getMap()).thenReturn(town);
            when(target.getMapId()).thenReturn(100000000);
            tick.run();
            verify(grind.constructed().getFirst(), times(2)).start(bot);
        } finally {
            CharacterStorage.removeActiveBot(BOT_ID);
            CompanionRoster.unregister(BOT_ID);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void companionReplansInterruptedShoppingFromTownWithoutWaitingForTimeout(boolean gear) throws Exception {
        MapleMap town = companionField();
        when(bot.getInventory(any())).thenReturn(mock(Inventory.class));
        when(bot.getClient()).thenReturn(mock(Client.class));
        when(bot.getJobStyle()).thenReturn(Job.WARRIOR);
        when(bot.getMeso()).thenReturn(100_000);
        int destination = gear ? 102000001 : 100000102;
        try (var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class);
             var wheel = mockStatic(BotTickService.class);
             var db = mockStatic(DatabaseConnection.class, RETURNS_DEEP_STUBS);
             var items = mockStatic(ItemInformationProvider.class);
             var stocked = gear ? mockConstruction(CompanionSurvivalController.class) : null) {
            movement.when(() -> GCMovement.isEnabled(bot)).thenReturn(true);
            CompanionBot owner = CompanionBot.attach(bot, mock(CompanionBrain.class));
            Runnable tick = startTick(owner, wheel);
            tick.run();
            movement.verify(() -> GCMovement.travel(bot, destination));
            killAndExpire(owner.death());
            // The 15–30s death outlasts both controllers' normal check intervals.
            var controller = CompanionBot.class.getDeclaredField(gear ? "gear" : "survival");
            controller.setAccessible(true);
            Object trip = controller.get(owner);
            var check = trip.getClass().getDeclaredField("nextCheckAt");
            check.setAccessible(true);
            check.setLong(trip, 0);
            tick.run();
            assertSame(town, bot.getMap());
            movement.verify(() -> GCMovement.travel(bot, destination), times(2));
        } finally {
            CharacterStorage.removeActiveBot(BOT_ID);
            CompanionRoster.unregister(BOT_ID);
        }
    }

    private MapleMap companionField() {
        MapleMap town = sanctuaryFor(100010100, 100000000);
        when(bot.isAlive()).thenReturn(true);
        when(bot.getLevel()).thenReturn(35);
        when(bot.getJob()).thenReturn(Job.FIGHTER);
        doAnswer(call -> {
            when(bot.getMap()).thenReturn(town);
            return null;
        }).when(bot).changeMap(100000000);
        return town;
    }

    private Runnable startTick(BotSM owner, MockedStatic<BotTickService> wheel) {
        owner.setRunning(true);
        owner.startScheduledTask();
        var tick = ArgumentCaptor.forClass(Runnable.class);
        wheel.verify(() -> BotTickService.register(eq(BOT_ID), tick.capture(), anyLong(), anyLong()));
        return tick.getValue();
    }

    @Test
    void chaseAndAreaAttacksSkipProtectedBossesUntilTheReactorWeakensThem() {
        Monster bamboo = placeBot(Job.WARRIOR, 29, 3);
        Monster witch = (Monster) map.getMapObject(2);
        Monster dodo = (Monster) map.getMapObject(3);
        when(bamboo.getId()).thenReturn(6090002);
        when(witch.getId()).thenReturn(6090001);
        when(dodo.getId()).thenReturn(8220004); // Also banishes, but needs no reactor.
        var bosses = List.of(bamboo, witch, dodo);
        for (Monster boss : bosses) when(boss.isBoss()).thenReturn(true);
        when(map.getAllMonsters()).thenReturn(bosses);
        assertSame(dodo, SpotFinder.nearestHostileCrossLedge(map, bot.getPosition(), 150, 50));

        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Warrior.SLASH_BLAST, 20, effect(130, 1, 6));
            assertTrue(BotAttackDriver.forceAoe(bot).hit());
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> hits.size() == 1 && hits.containsKey(dodo)),
                    eq(Warrior.SLASH_BLAST), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
            when(dodo.isAlive()).thenReturn(false);
            assertFalse(BotAttackDriver.forceSingle(bot).hit());

            when(witch.isBuffed(MonsterStatus.SEAL_SKILL)).thenReturn(true);
            when(witch.isBuffed(MonsterStatus.AVOID)).thenReturn(true);
            assertSame(witch, SpotFinder.nearestHostileCrossLedge(map, bot.getPosition(), 150, 50));
            assertTrue(BotAttackDriver.canReach(bot, witch));
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
        }
    }

    @Test
    void paladinTurnsBackToFinishItsOneHpTargetInsteadOfHammeringAgain() {
        Monster fresh = placeBot(Job.PALADIN, 160, 3);
        Monster survivor = (Monster) map.getMapObject(3);
        when(survivor.getPosition()).thenReturn(new Point(-70, 0));
        woundedByBot(survivor, 1);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            StatEffect hammer = effect(100, 1, 15);
            when(hammer.getAttackBox(any(), anyBoolean())).thenReturn(new Rectangle(-300, -100, 600, 200));
            skill(skills, Paladin.HEAVENS_HAMMER, 30, hammer);
            assertFalse(BotAttackDriver.canReach(bot, fresh));
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> hits.size() == 1 && hits.containsKey(survivor)),
                    eq(Paladin.BLAST), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
        }
    }

    @Test
    void areaCapKeepsOwnWoundsAndFillsSpareHitsByDistance() {
        Monster fresh = placeBot(Job.WARRIOR, 29, 4);
        Monster someoneElses = (Monster) map.getMapObject(2);
        Monster wounded = (Monster) map.getMapObject(3);
        Monster weakest = (Monster) map.getMapObject(4);
        when(someoneElses.getMaxHp()).thenReturn(100);
        when(someoneElses.getHp()).thenReturn(1);
        woundedByBot(wounded, 60);
        woundedByBot(weakest, 5);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Warrior.SLASH_BLAST, 20, effect(130, 1, 3));
            assertFalse(BotAttackDriver.canReach(bot, someoneElses));
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> List.copyOf(hits.keySet()).equals(List.of(weakest, wounded, fresh))),
                    eq(Warrior.SLASH_BLAST), anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
        }
    }

    @Test
    void aWiderAttackCannotDisplaceThePrimaryTargetPastItsHitCap() {
        Monster focus = placeBot(Job.WARRIOR, 29, 3);
        woundedByBot(focus, 20);
        // Both lie inside Slash Blast's box but beyond the primary attack's reach.
        for (int oid = 2; oid <= 3; oid++) {
            Monster outer = (Monster) map.getMapObject(oid);
            when(outer.getPosition()).thenReturn(new Point(80 + 10 * oid, 0));
            woundedByBot(outer, 5);
        }
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.SWORD1H);
             var movement = mockStatic(GCMovement.class)) {
            skill(skills, Warrior.SLASH_BLAST, 20, effect(130, 1, 2));
            assertTrue(BotAttackDriver.canReach(bot, focus));
        }
    }

    @Test
    void aLocalMistCannotReplaceTheHitOnADistantWoundedTarget() {
        placeBot(Job.FP_MAGE, 100, 2);
        Monster wounded = (Monster) map.getMapObject(2);
        when(wounded.getPosition()).thenReturn(new Point(300, 0));
        woundedByBot(wounded, 5);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.WAND);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, FPMage.POISON_MIST, 30, effect(100, 1, 6));
            movement.when(() -> GCMovement.broadcastActiveAttack(eq(bot), any(), anyInt())).thenReturn(true);
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            strikes.verify(() -> BotAttackEffects.magicStrike(eq(bot), argThat(hits -> hits.containsKey(wounded)),
                    anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyShort()));
        }
    }

    @Test
    void grindersFinishTheirOwnStragglerInsideTheHuntingBoundary() {
        Monster fresh = placeBot(Job.WARRIOR, 29, 4);
        Monster nearby = (Monster) map.getMapObject(2);
        Monster wounded = (Monster) map.getMapObject(3);
        Monster outside = (Monster) map.getMapObject(4);
        when(wounded.getPosition()).thenReturn(new Point(180, 0));
        when(outside.getPosition()).thenReturn(new Point(250, 0));
        woundedByBot(wounded, 20);
        woundedByBot(outside, 1);
        when(map.getAllMonsters()).thenReturn(List.of(fresh, nearby, wounded, outside));
        Point from = bot.getPosition();
        Spot spot = new Spot(from, 0, 200, 3, 3, 400, 1);
        try (var movement = mockStatic(GCMovement.class)) {
            assertSame(wounded, SpotFinder.bestRoamHostile(bot, from, 200, 50, null, 50));
            assertSame(wounded, SpotFinder.bestClusterHostileInBand(bot, from, 200, -200, 200, from, 50));
            assertSame(wounded, SpotFinder.bestStackHostile(bot, List.of(spot), spot, -200, 200, -50, 50, from, 50));
            when(wounded.getHp()).thenReturn(100);
            assertSame(fresh, SpotFinder.bestClusterHostileInBand(bot, from, 200, -200, 200, from, 50));
        }
    }

    private void woundedByBot(Monster mob, int hp) {
        when(mob.getMaxHp()).thenReturn(100);
        when(mob.getHp()).thenReturn(hp);
        when(mob.isAttackedBy(bot)).thenReturn(true);
    }

    @ParameterizedTest
    @CsvSource({"HERO, SWORD1H", "SHADOWER, DAGGER_THIEVES", "BUCCANEER, KNUCKLE"})
    void sealLimitsMeleeToOneBasicHitUntilCured(Job job, WeaponType weapon) throws Exception {
        Monster first = placeBot(job, 120, 3);
        var status = new BotDebuffState(bot);
        try (var statuses = mockStatic(BotDebuffState.class);
             var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(weapon);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            statuses.when(() -> BotDebuffState.of(bot)).thenReturn(status);
            assertTrue(status.apply(Disease.SEAL, mock(MobSkill.class)));
            assertFalse(BotAttackDriver.hasAoeAttack(bot));
            assertEquals(List.of(first), BotAttackDriver.targetsInReach(bot));
            assertTrue(BotAttackDriver.botAttack(bot).damage() > 0);
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot), argThat(hits ->
                            hits.size() == 1 && hits.get(first).size() == 1),
                    eq(0), eq(0), anyInt(), anyInt(), anyInt(), anyShort(), isNull()));

            status.clearAll();
            resetSwingTimer();
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot), anyMap(), intThat(id -> id > 0),
                    anyInt(), anyInt(), anyInt(), anyInt(), anyShort(), any()));
        }
    }

    @ParameterizedTest
    @CsvSource({"HUNTER, BOW", "MARKSMAN, CROSSBOW", "HERMIT, CLAW", "CORSAIR, GUN"})
    void sealedRangedJobsKeepTheirWeaponProjectileAndReach(Job job, WeaponType weapon) {
        Monster mob = placeBot(job, 120, 1);
        when(mob.getPosition()).thenReturn(new Point(350, 0));
        var status = new BotDebuffState(bot);
        try (var statuses = mockStatic(BotDebuffState.class);
             var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(weapon);
             var movement = mockStatic(GCMovement.class);
             var coins = mockStatic(BotShadowMeso.class);
             var web = mockStatic(BotShadowWeb.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            statuses.when(() -> BotDebuffState.of(bot)).thenReturn(status);
            assertTrue(status.apply(Disease.SEAL, mock(MobSkill.class)));
            assertTrue(BotAttackDriver.canReach(bot, mob));
            assertTrue(BotAttackDriver.firingPositions(bot, mob).contains(bot.getPosition()));
            assertFalse(BotAttackDriver.hasAoeAttack(bot));
            assertTrue(BotAttackDriver.botAttack(bot).damage() > 0);
            int ammo = BotAttackData.projectileFor(weapon, bot);
            strikes.verify(() -> BotAttackEffects.rangedStrike(eq(bot), argThat(hits -> hits.get(mob).size() == 1),
                    eq(0), eq(0), eq(ammo), anyInt(), anyInt(), anyInt(), anyShort(), isNull()));
            coins.verifyNoInteractions();
            web.verifyNoInteractions();
        }
    }

    @ParameterizedTest
    @CsvSource({"MAGICIAN, SEAL", "BISHOP, SEAL", "BLAZEWIZARD3, SEAL", "EVAN10, SEAL",
            "FIGHTER, STUN", "HUNTER, SEDUCE"})
    void sealStillStopsMagesAndNeverOverridesImmobilization(Job job, Disease disease) {
        Monster mob = placeBot(job, 120, 1);
        var status = new BotDebuffState(bot);
        try (var statuses = mockStatic(BotDebuffState.class);
             var weapons = weapon(WeaponType.WAND);
             var movement = mockStatic(GCMovement.class)) {
            statuses.when(() -> BotDebuffState.of(bot)).thenReturn(status);
            assertTrue(status.apply(Disease.SEAL, mock(MobSkill.class)));
            if (disease != Disease.SEAL) assertTrue(status.apply(disease, mock(MobSkill.class)));
            assertFalse(BotAttackDriver.canReach(bot, mob));
            assertFalse(BotAttackDriver.botAttack(bot).hit());
        }
    }

    @Test
    void aProtectedBossStillBlocksRestAndMakesASealedMageRetreat() {
        Monster boss = placeBot(Job.MAGICIAN, 29, 1);
        when(boss.getId()).thenReturn(6090001);
        when(map.getId()).thenReturn(-BOT_ID); // Keep the cached rest radius local to this test map.
        when(map.getAllMonsters()).thenReturn(List.of(boss));
        try (var movement = mockStatic(GCMovement.class);
             var spawns = mockStatic(MapMobIndex.class);
             var hitboxes = mockStatic(MobHitboxIndex.class)) {
            movement.when(() -> GCMovement.isMapObserved(map)).thenReturn(true);
            assertTrue(RestSpotFinder.isSpotMobOccupied(bot, boss.getPosition()));

            movement.when(() -> GCMovement.isSettled(bot)).thenReturn(true);
            movement.when(() -> GCMovement.peekLedgeAt(map, 0, 0))
                    .thenReturn(new GCMovement.Ledge(1, -300, 300, 0, 0));
            Point away = new Point(-110, 0);
            movement.when(() -> GCMovement.peekGroundPointInRegion(eq(map), eq(1), intThat(x -> x < 0)))
                    .thenReturn(away);
            assertSame(away, CombatSpacing.sealedRetreatGoal(bot, bot.getPosition()));
        }
    }

    @Test
    void contactAndSummonHitsRequireTheFullAreaBossWeakeningAtImpact() {
        Monster boss = placeBot(Job.MARAUDER, 80, 1);
        when(boss.getId()).thenReturn(6090002);
        when(boss.isBuffed(MonsterStatus.SEAL_SKILL)).thenReturn(true);
        BotAttackEffects.bodyStrike(bot, boss, 200);
        verify(map, never()).broadcastMessage(eq(bot), any(Packet.class), eq(false));

        when(boss.isBuffed(MonsterStatus.AVOID)).thenReturn(true);
        BotAttackEffects.bodyStrike(bot, boss, 200);
        BotAttackEffects.applySummonHit(bot, boss, 300);
        verify(boss).damage(bot, 200, false);
        verify(boss).damage(bot, 300, false);

        when(boss.isBuffed(MonsterStatus.SEAL_SKILL)).thenReturn(false);
        BotAttackEffects.applySummonHit(bot, boss, 400);
        verify(boss, never()).damage(eq(bot), eq(400), anyBoolean());
    }

    @Test
    void aBotKillLeavesDiaryPagesForThePartyButSkipsOtherQuestItems() {
        Monster mob = placeBot(Job.BEGINNER, 60, 1);
        when(map.getId()).thenReturn(920011000);
        when(mob.getId()).thenReturn(9300051);
        when(mob.damage(bot, 150, false)).thenReturn(true);
        when(bot.getParty()).thenReturn(mock(Party.class));
        when(bot.getWorldServer().getDropRate()).thenReturn(1f);
        when(bot.getCardRate(anyInt())).thenReturn(1f);

        var drops = mock(MonsterInformationProvider.class);
        when(drops.retrieveEffectiveDrop(9300051)).thenReturn(List.of(
                new MonsterDropEntry(4001066, 1_000_000, 1, 1, (short) 0),
                new MonsterDropEntry(4001072, 0, 1, 1, (short) 0),
                new MonsterDropEntry(4031000, 1_000_000, 1, 1, (short) 1000)));
        try (var db = mockStatic(DatabaseConnection.class, RETURNS_DEEP_STUBS);
             var config = mockStatic(GameConfig.class);
             var monsters = mockStatic(MonsterInformationProvider.class);
             var info = mockStatic(ItemInformationProvider.class)) {
            var items = mock(ItemInformationProvider.class);
            when(items.isQuestItem(anyInt())).thenReturn(true);
            monsters.when(MonsterInformationProvider::getInstance).thenReturn(drops);
            info.when(ItemInformationProvider::getInstance).thenReturn(items);
            assertTrue(BotAttackEffects.applyExternalHit(bot, mob, 150));
        }
        var drop = ArgumentCaptor.forClass(Item.class);
        verify(map).spawnItemDrop(eq(mob), eq(bot), drop.capture(), any(Point.class), eq((byte) 1), eq(false));
        assertEquals(4001066, drop.getValue().getItemId());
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
    @ValueSource(booleans = {false, true})
    void shadowerPreparesDarkSightAndFallsBackIfTheTargetMoves(boolean targetMoves) throws Exception {
        Monster mob = placeBot(Job.SHADOWER, 120, 1);
        StatEffect darkSight = effect(100, 1, 1);
        when(darkSight.getStatups()).thenReturn(List.of(new Pair<>(BuffStat.DARKSIGHT, 1)));
        StatEffect assassinate = effect(170, 3, 1);
        when(assassinate.getAttackBox(new Point(0, 0), false)).thenReturn(new Rectangle(10, -120, 90, 120));
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.DAGGER_OTHER);
             var movement = mockStatic(GCMovement.class);
             var timing = mockStatic(BotTiming.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Rogue.DARK_SIGHT, 20, darkSight);
            skill(skills, Shadower.ASSASSINATE, 30, assassinate);
            movement.when(() -> GCMovement.broadcastActiveAttack(eq(bot), any(Packet.class), eq(450)))
                    .thenReturn(true);

            assertEquals("preparing Assassinate", BotAttackDriver.botAttack(bot).reason());
            assertTrue(BotAuraState.isAuraLive(bot, Rogue.DARK_SIGHT));
            assertTrue(BotAuraState.isMonsterImmune(bot));
            strikes.verifyNoInteractions();
            resetSwingTimer();
            if (targetMoves) when(mob.getPosition()).thenReturn(new Point(5, 0));

            assertTrue(BotAttackDriver.canReach(bot, mob));
            assertTrue(BotAttackDriver.botAttack(bot).pending());
            int usedSkill = targetMoves ? Bandit.SAVAGE_BLOW : Shadower.ASSASSINATE;
            int action = targetMoves ? 55 : 59;
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot), anyMap(), eq(usedSkill),
                    anyInt(), eq(action), anyInt(), anyInt(), anyShort(), isNull()));

            var timeout = ArgumentCaptor.forClass(Runnable.class);
            timing.verify(() -> BotTiming.after(anyLong(), timeout.capture()));
            timeout.getValue().run();
            assertFalse(BotAuraState.isAuraLive(bot, Rogue.DARK_SIGHT));
            assertFalse(BotAuraState.isMonsterImmune(bot));
        }
    }

    @Test
    void demolitionUsesItsEightLinesOnlyWhileSuperTransformed() throws Exception {
        placeBot(Job.BUCCANEER, 120, 1);
        StatEffect demolition = effect(90, 8, 1);
        when(demolition.getAttackBox(new Point(0, 0), false)).thenReturn(new Rectangle(20, -150, 280, 165));
        StatEffect transform = effect(100, 1, 1);
        when(transform.getDuration()).thenReturn(120_000);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.KNUCKLE);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skill(skills, Buccaneer.DEMOLITION, 30, demolition);
            skill(skills, Marauder.TRANSFORMATION, 20, transform);
            skill(skills, Buccaneer.SUPER_TRANSFORMATION, 20, transform);
            BotAuraState.onAuraShown(bot, Marauder.TRANSFORMATION);
            assertTrue(BotAttackDriver.botAttack(bot).pending());
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot), anyMap(), eq(Buccaneer.BARRAGE),
                    anyInt(), eq(97), anyInt(), anyInt(), anyShort(), isNull()));
            resetSwingTimer();

            BotAuraState.onAuraShown(bot, Buccaneer.SUPER_TRANSFORMATION);
            assertTrue(BotAttackDriver.botAttack(bot).pending());
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> hits.values().iterator().next().size() == 8),
                    eq(Buccaneer.DEMOLITION), eq(1), eq(158), anyInt(), anyInt(), anyShort(), isNull()));
        }
    }

    @Test
    void aRejectedBuffStaysDueWithoutReplayingItsSuccessfulNeighbours() {
        placeBot(Job.CHIEFBANDIT, 80, 1);
        try (var effects = mockStatic(BotBuffEffects.class);
             var scheduler = mockStatic(MethodScheduler.class)) {
            effects.when(() -> BotBuffEffects.castBuff(eq(bot), anyInt(), eq(false))).thenReturn(1_000);
            effects.when(() -> BotBuffEffects.castBuff(bot, ChiefBandit.CHAKRA, false)).thenReturn(0, 1_000);
            scheduler.when(() -> MethodScheduler.runAfterDelay(any(Runnable.class), anyLong())).thenAnswer(inv -> {
                inv.<Runnable>getArgument(0).run();
                return null;
            });
            assertTrue(BotBuffDriver.castDueBuffs(bot, false, false, () -> 100_000L) > 1);
            assertEquals(1, BotBuffDriver.castDueBuffs(bot, false, false, () -> 101_000L));
            assertEquals(0, BotBuffDriver.castDueBuffs(bot, false, false, () -> 102_000L));
            effects.verify(() -> BotBuffEffects.castBuff(bot, ChiefBandit.CHAKRA, false), times(2));
        }
    }

    @Test
    void battleshipRefreshesBeforeTheOtherBuffsAndSkipsStaleMapCasts() {
        placeBot(Job.CORSAIR, 120, 1);
        var clock = new AtomicLong(100_000);
        try (var skills = mockStatic(SkillFactory.class);
             var effects = mockStatic(BotBuffEffects.class);
             var scheduler = mockStatic(MethodScheduler.class)) {
            effects.when(() -> BotBuffEffects.castBuff(eq(bot), anyInt(), eq(false))).thenReturn(200_000);
            effects.when(() -> BotBuffEffects.durationOf(anyInt(), eq(bot))).thenReturn(200_000);
            effects.when(() -> BotBuffEffects.durationOf(Corsair.BATTLE_SHIP, bot)).thenReturn(30_000);
            StatEffect ship = effect(100, 1, 1);
            when(ship.getCooldown()).thenReturn(90);
            skill(skills, Corsair.BATTLE_SHIP, 10, ship);
            int scheduled = BotBuffDriver.castDueBuffs(bot, false, false, clock::get);
            assertTrue(scheduled > 1);
            var initialCasts = ArgumentCaptor.forClass(Runnable.class);
            scheduler.verify(() -> MethodScheduler.runAfterDelay(initialCasts.capture(), anyLong()), times(scheduled));
            clock.addAndGet(5_000);
            initialCasts.getAllValues().forEach(Runnable::run);

            clock.addAndGet(26_000);
            assertEquals(0, BotBuffDriver.castDueBuffs(bot, false, false, clock::get));
            scheduler.clearInvocations();
            effects.clearInvocations();

            clock.addAndGet(1_000);
            assertEquals(1, BotBuffDriver.castDueBuffs(bot, false, false, clock::get));
            var cast = ArgumentCaptor.forClass(Runnable.class);
            scheduler.verify(() -> MethodScheduler.runAfterDelay(cast.capture(), eq(0L)));
            MapleMap otherMap = mock(MapleMap.class);
            when(bot.getMap()).thenReturn(otherMap);
            cast.getValue().run();
            effects.verify(() -> BotBuffEffects.castBuff(bot, Corsair.BATTLE_SHIP, false), never());
        }
    }

    @Test
    void aQueuedSuperTransformationPreventsSchedulingTheBasicForm() {
        placeBot(Job.BUCCANEER, 120, 1);
        var clock = new AtomicLong(100_000);
        try (var effects = mockStatic(BotBuffEffects.class);
             var scheduler = mockStatic(MethodScheduler.class)) {
            int scheduled = BotBuffDriver.castDueBuffs(bot, false, false, clock::get);
            assertTrue(scheduled > 1);
            clock.addAndGet(3_000);
            assertEquals(0, BotBuffDriver.castDueBuffs(bot, false, false, clock::get));

            var casts = ArgumentCaptor.forClass(Runnable.class);
            scheduler.verify(() -> MethodScheduler.runAfterDelay(casts.capture(), anyLong()), times(scheduled));
            casts.getAllValues().forEach(Runnable::run);
            effects.verify(() -> BotBuffEffects.castBuff(bot, Marauder.TRANSFORMATION, false), never());
            effects.verify(() -> BotBuffEffects.castBuff(bot, Buccaneer.SUPER_TRANSFORMATION, false));
        }
    }

    @Test
    void paladinOnlyRefreshesAndReplaysTheCurrentWeaponCharge() {
        placeBot(Job.PALADIN, 120, 1);
        var clock = new AtomicLong(100_000);
        try (var skills = mockStatic(SkillFactory.class);
             var effects = mockStatic(BotBuffEffects.class);
             var scheduler = mockStatic(MethodScheduler.class)) {
            BotAuraState.onAuraShown(bot, WhiteKnight.SWORD_FIRE_CHARGE);
            assertTrue(BotAuraState.isAuraLive(bot, WhiteKnight.SWORD_FIRE_CHARGE));

            int scheduled = BotBuffDriver.castDueBuffs(bot, false, false, clock::get);
            var casts = ArgumentCaptor.forClass(Runnable.class);
            scheduler.verify(() -> MethodScheduler.runAfterDelay(casts.capture(), anyLong()), times(scheduled));
            casts.getAllValues().forEach(Runnable::run);
            effects.verify(() -> BotBuffEffects.castBuff(bot, WhiteKnight.SWORD_FIRE_CHARGE, false), never());
            effects.verify(() -> BotBuffEffects.castBuff(bot, Paladin.SWORD_HOLY_CHARGE, false));

            BotAuraState.onAuraShown(bot, Paladin.SWORD_HOLY_CHARGE);
            assertTrue(BotAuraState.hasWeaponCharge(bot));
            assertFalse(BotAuraState.isAuraLive(bot, WhiteKnight.SWORD_FIRE_CHARGE));
            assertEquals(List.of(Paladin.SWORD_HOLY_CHARGE), BotAuraState.visibleAurasFor(bot));
        }
    }

    @Test
    void aShipAlreadyOnCooldownIsReplayedToPlayersInTheDestinationMap() {
        placeBot(Job.CORSAIR, 120, 1);
        Character observer = mock(Character.class);
        when(observer.getMap()).thenReturn(map);
        when(map.getRealPlayers()).thenReturn(List.of(observer));
        try (var effects = mockStatic(BotBuffEffects.class);
             var timing = mockStatic(BotTiming.class);
             var executors = mockStatic(ExecutorServiceManager.class);
             var movement = mockStatic(GCMovement.class)) {
            effects.when(() -> BotBuffEffects.durationOf(Corsair.BATTLE_SHIP, bot)).thenReturn(30_000);
            executors.when(() -> ExecutorServiceManager.runAsync(any(Runnable.class))).thenAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return null;
            });
            BotAuraState.onAuraShown(bot, Corsair.BATTLE_SHIP);
            BotMapEntryResponder.onBotArrivedObserved(bot);

            var replay = ArgumentCaptor.forClass(Runnable.class);
            timing.verify(() -> BotTiming.afterRandom(anyLong(), anyLong(), replay.capture()));
            effects.clearInvocations();
            replay.getValue().run();
            effects.verify(() -> BotBuffEffects.replayAurasTo(observer, bot, List.of(Corsair.BATTLE_SHIP)));
            effects.verifyNoMoreInteractions();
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
    void gunBoosterRefreshesAndStacksWithPartyInfusionOnlyUpToSpeedTwo() {
        placeBot(Job.GUNSLINGER, 50, 1);
        Character caster = mock(Character.class);
        Party party = mock(Party.class);
        when(caster.getId()).thenReturn(999);
        when(caster.getLevel()).thenReturn(150);
        when(caster.getParty()).thenReturn(party);
        when(caster.getMap()).thenReturn(map);
        when(caster.getPosition()).thenReturn(new Point(20, 0));
        when(bot.getParty()).thenReturn(party);
        var clock = new AtomicLong(100_000);
        when(map.getCharacters()).thenAnswer(inv -> {
            clock.addAndGet(1_000); // time spent between the cast and delivery to the party
            return List.of(bot, caster);
        });
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.GUN);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            movement.when(GCMovement::movementNowMs).thenAnswer(inv -> clock.get());
            var booster = speedEffect(BuffStat.BOOSTER, -2, 10_000);
            var infusion = speedEffect(BuffStat.SPEED_INFUSION, -2, 5_000);
            when(infusion.isPartyBuff()).thenReturn(true);
            skill(skills, Gunslinger.GUN_BOOSTER, 20, booster);
            skill(skills, Buccaneer.SPEED_INFUSION, 20, infusion);

            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            BotBuffEffects.castBuff(bot, Gunslinger.GUN_BOOSTER, true);
            clock.addAndGet(6_000);
            BotBuffEffects.castBuff(bot, Gunslinger.GUN_BOOSTER, true);
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            BotBuffEffects.castBuff(caster, Buccaneer.SPEED_INFUSION, true);
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            assertTrue(BotAuraState.visibleAurasFor(bot).contains(Buccaneer.SPEED_INFUSION));
            assertEquals(4_000, BotAuraState.activeInfusion(BOT_ID).remainingMs());
            clock.addAndGet(4_000);
            assertFalse(BotAuraState.visibleAurasFor(bot).contains(Buccaneer.SPEED_INFUSION));
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            BotAuraState.clearBot(BOT_ID);
            assertTrue(BotAttackDriver.forceSingle(bot).hit());

            var speeds = ArgumentCaptor.forClass(Integer.class);
            strikes.verify(() -> BotAttackEffects.rangedStrike(eq(bot), anyMap(), anyInt(), anyInt(),
                    anyInt(), anyInt(), anyInt(), speeds.capture(), anyShort(), isNull()), times(5));
            assertEquals(List.of(5, 3, 2, 3, 5), speeds.getAllValues());
        } finally {
            BotAuraState.clearBot(999);
        }
    }

    @Test
    void spellBoosterUsesTheLearnedRowAndOnlyStartsAfterAnAcceptedCast() {
        placeBot(Job.FP_MAGE, 70, 1);
        try (var skills = mockStatic(SkillFactory.class);
             var weapons = weapon(WeaponType.WAND);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.HIT)) {
            Skill spell = skill(skills, FPMage.SPELL_BOOSTER, 20, speedEffect(BuffStat.BOOSTER, -2, 200_000));
            var first = speedEffect(BuffStat.BOOSTER, -1, 10_000);
            when(spell.getEffect(1)).thenReturn(first);
            movement.when(GCMovement::movementNowMs).thenReturn(100_000L);
            movement.when(() -> GCMovement.broadcastStationaryCast(eq(bot), any(), anyInt())).thenReturn(false, true);
            assertEquals(0, BotBuffEffects.castBuff(bot, FPMage.SPELL_BOOSTER));
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            assertEquals(10_000, BotBuffEffects.castBuff(bot, FPMage.SPELL_BOOSTER));
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            movement.when(GCMovement::movementNowMs).thenReturn(110_000L);
            assertTrue(BotAttackDriver.forceSingle(bot).hit());
            var speeds = ArgumentCaptor.forClass(Integer.class);
            strikes.verify(() -> BotAttackEffects.magicStrike(eq(bot), anyMap(), anyInt(), anyInt(),
                    anyInt(), anyInt(), speeds.capture(), anyShort()), times(3));
            assertEquals(List.of(4, 3, 4), speeds.getAllValues());
        }
    }

    @Test
    void playerInfusionExpiresEvenWithoutTheLoginTaskAndDoesNotStackWithAnotherInfusion() {
        var infusion = speedEffect(BuffStat.SPEED_INFUSION, -1, 5_000);
        when(infusion.getBuffLocalDuration()).thenReturn(5_000);
        when(bot.getId()).thenReturn(BOT_ID);
        when(bot.getBuffEffect(BuffStat.SPEED_INFUSION)).thenReturn(infusion);
        when(bot.getBuffedStarttime(BuffStat.SPEED_INFUSION)).thenReturn(100_000L);
        Server server = mock(Server.class);
        try (var servers = mockStatic(Server.class); var movement = mockStatic(GCMovement.class)) {
            servers.when(Server::getInstance).thenReturn(server);
            movement.when(GCMovement::movementNowMs).thenReturn(104_999L);
            when(server.getCurrentTime()).thenReturn(104_999L);
            assertEquals(4, BotAuraState.attackSpeed(bot, 4, BotAttackProfile.Route.MAGIC));
            assertEquals(3, BotAuraState.attackSpeed(bot, 4, BotAttackProfile.Route.CLOSE));
            BotAuraState.applyAttackSpeed(bot, BuffStat.SPEED_INFUSION,
                    new BotAuraState.SpeedBuff(Buccaneer.SPEED_INFUSION, infusion, 105_000L));
            assertEquals(3, BotAuraState.attackSpeed(bot, 4, BotAttackProfile.Route.CLOSE));
            BotAuraState.clearBot(BOT_ID);
            when(server.getCurrentTime()).thenReturn(105_000L);
            assertEquals(4, BotAuraState.attackSpeed(bot, 4, BotAttackProfile.Route.CLOSE));
        }
    }

    private static StatEffect speedEffect(BuffStat stat, int modifier, int duration) {
        var effect = mock(StatEffect.class);
        when(effect.getStatups()).thenReturn(List.of(new Pair<>(stat, modifier)));
        when(effect.getX()).thenReturn(modifier);
        when(effect.getDuration()).thenReturn(duration);
        return effect;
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
