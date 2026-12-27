package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.extension.event.MonsterAttackEvent;
import org.gms.net.opcodes.SendOpcode;
import org.gms.net.packet.Packet;
import org.gms.provider.wz.WZFiles;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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
    @CsvSource({"0,1520,-200,250", "1,2000,-120,260", "2,2100,-400,260"})
    void snackBarHitsOnceAtTheWzImpactFrame(int index, int delay, int x, int damage) {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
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
        assertEquals(List.of(new Hit(2, 260, SNACK_BAR)), packets);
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
    void aMissDoesNotBlockNextTickOrRegisterAnAttacker() {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        when(random.nextDouble()).thenReturn(0.0, 0.9);
        touchTick(boss);
        assertEquals(List.of(new Hit(-1, 0, SNACK_BAR)), packets);
        assertEquals(5000, hp);
        assertEquals(0, state.mobHitCooldownMs);
        assertNull(BotContactDamage.lastAttacker(BOT_ID));
        touchTick(boss);
        assertEquals(4760, hp);
        assertTrue(state.mobHitCooldownMs > 0);
        assertEquals(1, BotContactDamage.lastAttacker(BOT_ID).mobOid());
    }

    @ParameterizedTest
    @CsvSource({"0.9,240", "0.0,0"})
    void equallyCloseMonstersRollIndependentlyAndExcludeTheFartherBody(double firstRoll, int firstDamage) {
        Monster drake = monster(5130100, 1, -32, 12, 165);
        Monster a = monster(SNACK_BAR, 2, 0, 10, 480);
        Monster b = monster(SNACK_BAR, 3, -6, 8, 400);
        when(random.nextDouble()).thenReturn(firstRoll, 0.9);
        touchTick(drake, a, b);
        touchTick(drake, a, b);
        assertEquals(List.of(new Hit(-1, firstDamage, SNACK_BAR), new Hit(-1, 200, SNACK_BAR)), packets);
        assertEquals(4800 - firstDamage, hp);
    }

    @Test
    void anAttackSupersedesItsOwnBodyAndSharesTheClosestDistanceWithAnotherMonster() {
        Monster boss = monster(SNACK_BAR, 1, 0, 0, 480);
        Monster other = monster(SNACK_BAR, 2, 0, 0, 400);
        launch(boss, 0, true);
        when(map.getMapObjectsInRect(any(), anyList())).thenReturn(List.of(other, boss));
        tick(1520);
        assertEquals(List.of(new Hit(0, 250, SNACK_BAR), new Hit(-1, 200, SNACK_BAR)), packets);
        assertEquals(4550, hp);
    }
}
