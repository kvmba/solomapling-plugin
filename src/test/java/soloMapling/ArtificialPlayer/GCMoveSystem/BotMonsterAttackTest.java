package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.WeaponType;
import org.gms.constants.skills.Magician;
import org.gms.extension.event.MonsterAttackEvent;
import org.gms.net.opcodes.SendOpcode;
import org.gms.net.packet.Packet;
import org.gms.provider.wz.WZFiles;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotDefense;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotDeath;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffState;
import soloMapling.companion.CompanionRoster;

import java.awt.Point;
import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class BotMonsterAttackTest {
    private static final int BOT_ID = 890032;
    private static final int SNACK_BAR = 8220009;
    private final List<Hit> packets = new ArrayList<>();
    private final Point feet = new Point();
    private final RandomGenerator random = mock(RandomGenerator.class);
    private final Character bot = mock(Character.class);
    private final MapleMap map = mock(MapleMap.class);
    private final BotMovementState state = new BotMovementState(bot, null);
    private int hp = 5000;

    private record Hit(int from, int damage, int mobId) {}

    @BeforeAll
    static void boot() throws Exception {
        PqParkDoorExecutionSimTest.stubHostEnvironment();
    }

    @BeforeEach
    void setup() {
        MovementClock.useVirtual(1_000_000L);
        when(bot.getId()).thenReturn(BOT_ID);
        when(bot.getMap()).thenReturn(map);
        when(bot.getPosition()).thenReturn(feet);
        when(bot.getJob()).thenReturn(Job.BEGINNER);
        when(bot.getHp()).thenAnswer(i -> hp);
        when(bot.getCurrentMaxHp()).thenReturn(5000);
        when(bot.safeAddHP(anyInt())).thenAnswer(i -> {
            int delta = i.getArgument(0);
            hp += delta;
            return delta;
        });
        when(map.getAllPlayers()).thenReturn(List.of(bot));
        when(random.nextDouble()).thenReturn(0.9);
        state.alertResetScheduled = true;
        state.climbing = true; // keep the target stationary
        doAnswer(i -> {
            Packet packet = i.getArgument(1);
            ByteBuffer p = ByteBuffer.wrap(packet.getBytes()).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(SendOpcode.DAMAGE_PLAYER.getValue(), p.getShort());
            assertEquals(BOT_ID, p.getInt());
            packets.add(new Hit(p.get(), p.getInt(), p.getInt()));
            return null;
        }).when(map).broadcastMessage(eq(bot), any(Packet.class), eq(false));
    }

    @AfterEach
    void cleanup() {
        BotContactDamage.clearBot(BOT_ID);
        BotDefense.clearBot(BOT_ID);
        MovementClock.reset();
    }

    private Monster monster(int id, int oid, int x, int y, int power) {
        Monster mob = mock(Monster.class);
        MonsterStats stats = mock(MonsterStats.class);
        when(mob.getStats()).thenReturn(stats);
        when(mob.getId()).thenReturn(id);
        when(mob.getObjectId()).thenReturn(oid);
        when(mob.getPosition()).thenReturn(new Point(x, y));
        when(mob.getPADamage()).thenReturn(power);
        when(stats.getMADamage()).thenReturn(520);
        when(mob.isAlive()).thenReturn(true);
        when(map.getMonsterByOid(oid)).thenReturn(mob);
        return mob;
    }

    private void launch(Monster boss, int action, boolean left) {
        assumeTrue(Files.isRegularFile(WZFiles.MOB.getBaseFile().resolve("8220009.img.xml")));
        try (var gc = mockStatic(GCMovement.class, CALLS_REAL_METHODS)) {
            gc.when(() -> GCMovement.stateOf(bot)).thenReturn(state);
            GCMovement.onMonsterAttack(new MonsterAttackEvent(map, boss, action, left, 0, 0));
        }
    }

    private void tick(int ms) {
        MovementClock.advance(ms);
        ObserverTracker.markObservedNow(map);
        BotContactDamage.tickMobDamage(state, bot, random);
    }

    @ParameterizedTest
    @CsvSource({"0,1520,-200,1000", "1,2000,-120,1040", "2,2100,-400,1040"})
    void snackBarHitsOnceAtTheWzImpactFrame(int index, int delay, int x, int damage) {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        when(boss.isBoss()).thenReturn(true);
        launch(boss, index, true);
        tick(delay - 1);
        assertTrue(packets.isEmpty());
        feet.x = x;
        tick(1);
        assertEquals(List.of(new Hit(index, damage, SNACK_BAR)), packets);
        assertEquals(5000 - damage, hp);
        assertTrue(state.pendingMobAttacks.isEmpty());
        assertTrue(state.mobHitCooldownMs > 0);
    }

    @Test
    void launchFacingAndPositionStayFixedButTheTargetCanDodge() {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        feet.x = -400;
        launch(boss, 2, true);
        feet.x = 400;
        tick(2100);
        assertTrue(packets.isEmpty());
        launch(boss, 2, false);
        when(boss.getPosition()).thenReturn(new Point(600, 0));
        tick(2100);
        assertEquals(List.of(new Hit(2, 520, SNACK_BAR)), packets);
        assertTrue(state.pendingMobAttacks.isEmpty());
    }

    @Test
    void iceDrakeRadiusIsMirroredAroundTheMonster() {
        assumeTrue(Files.isRegularFile(WZFiles.MOB.getBaseFile().resolve("6230600.img.xml")));
        var attack = BotMobHitboxProvider.attack(6230600, 0);
        assertEquals(1210, attack.delayMs());
        assertTrue(attack.hits(-348, 0, 50, true));
        assertFalse(attack.hits(-349, 0, 50, true));
        assertFalse(attack.hits(-348, 0, 50, false));
        assertTrue(attack.hits(348, 0, 50, false));
    }

    @Test
    void leavingAndReturningBeforeTheNextDamageTickCancelsTheOldAttack() {
        feet.x = -400;
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        state.lastMap = map;
        launch(boss, 2, true);
        assertFalse(state.pendingMobAttacks.isEmpty());
        MapleMap other = mock(MapleMap.class);
        try (var physics = mockStatic(BotPhysicsEngine.class);
             var graphs = mockStatic(BotNavigationGraphProvider.class)) {
            when(bot.getMap()).thenReturn(other);
            GCMovementDriver.onMapChange(state, bot);
            when(bot.getMap()).thenReturn(map);
            GCMovementDriver.onMapChange(state, bot);
        }
        tick(2100);
        assertTrue(packets.isEmpty());
    }

    @Test
    void aRemovedMonsterOrAnInvulnerableImpactCannotHitLater() {
        feet.x = -400;
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        launch(boss, 2, true);
        when(map.getMonsterByOid(1)).thenReturn(null);
        tick(2100);
        when(map.getMonsterByOid(1)).thenReturn(boss);
        launch(boss, 2, true);
        state.mobHitCooldownMs = 1;
        tick(2100);
        tick(50);
        assertTrue(packets.isEmpty());
        assertTrue(state.pendingMobAttacks.isEmpty());
    }

    private void touchTick(Monster... mobs) {
        try (var boxes = mockStatic(BotMobHitboxProvider.class)) {
            boxes.when(() -> BotMobHitboxProvider.getMobBounds(anyInt(), any(), anyBoolean()))
                    .thenReturn(new Rectangle(-50, -50, 100, 50));
            when(map.getMapObjectsInRect(any(), anyList())).thenReturn(List.of(mobs));
            tick(50);
        }
    }

    @Test
    void aMissProtectsForTheWholeWindowWithoutRegisteringAnAttacker() {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        state.climbing = false;
        when(random.nextDouble()).thenReturn(0.0, 0.9);
        touchTick(boss);
        assertEquals(List.of(new Hit(-1, 0, SNACK_BAR)), packets);
        assertEquals(5000, hp);
        assertFalse(state.inAir);
        for (int ms = 50; ms < 2500; ms += 50) tick(50);
        assertEquals(1, packets.size());
        verify(random).nextDouble();
        assertNull(BotContactDamage.lastAttacker(BOT_ID));
        state.climbing = true;
        touchTick(boss);
        assertEquals(4520, hp);
        assertTrue(state.mobHitCooldownMs > 0);
        assertEquals(1, BotContactDamage.lastAttacker(BOT_ID).mobOid());
    }

    @ParameterizedTest
    @CsvSource({"0.9,480", "0.0,0"})
    void equallyCloseMonstersRollIndependentlyAndExcludeTheFartherBody(double firstRoll, int firstDamage) {
        Monster drake = monster(5130100, 1, -32, 12, 165);
        Monster a = monster(SNACK_BAR, 2, 0, 10, 480);
        Monster b = monster(SNACK_BAR, 3, -6, 8, 400);
        when(random.nextDouble()).thenReturn(firstRoll, 0.9);
        touchTick(drake, a, b);
        touchTick(drake, a, b);
        assertEquals(List.of(new Hit(-1, firstDamage, SNACK_BAR), new Hit(-1, 400, SNACK_BAR)), packets);
        assertEquals(4600 - firstDamage, hp);
    }

    @Test
    void anAttackSupersedesItsOwnBodyAndSharesTheClosestDistanceWithAnotherMonster() {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        Monster other = monster(SNACK_BAR, 2, 0, 0, 400);
        launch(boss, 0, true);
        when(map.getMapObjectsInRect(any(), anyList())).thenReturn(List.of(other, boss));
        tick(1520);
        assertEquals(List.of(new Hit(0, 500, SNACK_BAR), new Hit(-1, 400, SNACK_BAR)), packets);
        assertEquals(4100, hp);
    }

    @ParameterizedTest
    @CsvSource({
            "BEGINNER,,100", "MAGICIAN,,100", "BISHOP,,100", "EVAN4,,100",
            "WARRIOR,,50", "DRAGONKNIGHT,,50", "ARAN2,,50", "DAWNWARRIOR3,,50",
            "BOWMASTER,,85", "MARKSMAN,,85", "WINDARCHER1,,85",
            "THIEF,,65", "THIEF,DAGGER_THIEVES,65", "THIEF,CLAW,85",
            "ASSASSIN,,85", "SHADOWER,,65", "NIGHTWALKER2,,85",
            "PIRATE,,65", "PIRATE,KNUCKLE,65", "PIRATE,GUN,85",
            "BUCCANEER,,65", "CORSAIR,,85", "THUNDERBREAKER2,,65"
    })
    void jobAndFirstJobWeaponDetermineContactDamage(Job job, WeaponType weapon, int percent) {
        when(bot.getJob()).thenReturn(job);
        Monster normal = monster(5130100, 1, 0, 0, 100);
        Monster boss = monster(SNACK_BAR, 2, 0, 0, 100);
        when(boss.isBoss()).thenReturn(true);
        try (var attacks = mockStatic(BotAttack.class)) {
            attacks.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(weapon);
            touchTick(normal, boss);
        }
        assertEquals(List.of(new Hit(-1, percent, 5130100), new Hit(-1, 2 * percent, SNACK_BAR)), packets);
        assertEquals(5000 - 3 * percent, hp);
    }

    @Test
    void bossSpreadAndWeakenApplyBeforeTheCriticalHealthWakeup() {
        when(bot.getJob()).thenReturn(Job.BOWMAN);
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 1400);
        when(boss.isBoss()).thenReturn(true);
        when(random.nextDouble(-0.2, 0.2)).thenReturn(0.1);
        BotSM owner = mock(BotSM.class);
        BotDebuffState status = mock(BotDebuffState.class);
        when(owner.status()).thenReturn(status);
        when(status.takenFactor()).thenReturn(1.35);
        try (var storage = mockStatic(CharacterStorage.class)) {
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(owner);
            touchTick(boss);
            // round(1400 * .85 * 2 * 1.1) = 2618; round(2618 * 1.35) = 3534.
            assertEquals(1466, hp);
            verify(owner).requestTickWithin(0);
        }
    }

    @Test
    void bossAttackUsesCompanionMpOnlyAfterDoublingTheHit() {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        when(boss.isBoss()).thenReturn(true);
        when(bot.getJob()).thenReturn(Job.BISHOP);
        when(bot.isAlive()).thenReturn(true);
        when(bot.getLevel()).thenReturn(120);
        when(bot.getMp()).thenReturn(612, 600);
        when(map.getSpawnedMonstersOnMap()).thenReturn(1);
        Skill guard = mock(Skill.class);
        StatEffect effect = mock(StatEffect.class);
        when(guard.getId()).thenReturn(Magician.MAGIC_GUARD);
        when(bot.getSkillLevel(guard)).thenReturn((byte) 20);
        when(guard.getEffect(20)).thenReturn(effect);
        when(effect.getMpCon()).thenReturn((short) 12);
        when(effect.getX()).thenReturn(80);
        when(effect.getDuration()).thenReturn(600_000);
        CompanionRoster.register(BOT_ID);
        try (var skills = mockStatic(SkillFactory.class)) {
            skills.when(() -> SkillFactory.getSkill(Magician.MAGIC_GUARD)).thenReturn(guard);
            ObserverTracker.markObservedNow(map);
            BotDefense.maintainGuard(bot);
            launch(boss, 2, true);
            feet.x = -400;
            tick(2100);
            verify(bot).addMP(-12);
            verify(bot).addMP(-600);
            assertEquals(List.of(new Hit(2, 440, SNACK_BAR)), packets);
            assertEquals(4560, hp);
        } finally {
            CompanionRoster.unregister(BOT_ID);
        }
    }

    @Test
    void lethalBossContactSendsCompanionHomeAtFullHpAfterOneDeath() throws Exception {
        CompanionRoster.register(BOT_ID);
        BotDeath death = new BotDeath(bot);
        BotSM owner = mock(BotSM.class);
        when(owner.death()).thenReturn(death);
        when(map.getReturnMapId()).thenReturn(100000000);
        doAnswer(i -> hp = i.getArgument(0)).when(bot).updateHp(anyInt());
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 2500);
        when(boss.isBoss()).thenReturn(true);
        try (var storage = mockStatic(CharacterStorage.class)) {
            storage.when(() -> CharacterStorage.getBotById(BOT_ID)).thenReturn(owner);
            touchTick(boss);
            assertTrue(death.isDead());
            assertEquals(0, hp);
            assertFalse(death.adoptIfZeroHp());
            death.kill();
            verify(bot).updateHp(0);
            verify(owner).requestTickWithin(250L);
            var deadline = BotDeath.class.getDeclaredField("standUpAtMs");
            deadline.setAccessible(true);
            deadline.setLong(death, 0L);
            death.tick();
            verify(bot).changeMap(100000000);
            assertEquals(5000, hp);
            assertFalse(death.isCorpse());
        } finally {
            CompanionRoster.unregister(BOT_ID);
        }
    }
}
