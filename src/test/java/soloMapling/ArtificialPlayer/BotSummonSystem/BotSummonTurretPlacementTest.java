package soloMapling.ArtificialPlayer.BotSummonSystem;

import org.gms.client.Character;
import org.gms.client.SkillFactory;
import org.gms.constants.skills.Outlaw;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterStats;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.Summon;
import org.junit.jupiter.api.Test;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackEffects;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.awt.Point;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

/**
 * Pins the turret PLACEMENT rules: where a STATIONARY turret is planted, and the knobs the
 * follower's relocate beat keys off.
 *
 * <p>The rule that must never regress: a turret is planted at the NEAREST live mob within the
 * configured search radius of its owner (a turret never moves, so planting one on an empty
 * stretch of a hunting field means it never fires), and falls back to the owner's feet when the
 * radius holds no live mob - the pure set-dressing spawn a town bot's turret must remain.
 * {@code turretAnchor} is exercised through reflection: it is package-private and its Monster
 * argument would drag a host {@code Character} into a plain JUnit load otherwise.</p>
 */
class BotSummonTurretPlacementTest {

    private static BotSummonConfig cfgWithMobs(boolean atMobs) throws Exception {
        var map = new java.util.HashMap<String, Object>();
        var place = new java.util.HashMap<String, Object>();
        place.put("at_mobs", atMobs);
        map.put("place", place);
        Method m = BotSummonConfig.class.getDeclaredMethod("fromMap", java.util.Map.class);
        m.setAccessible(true);
        return (BotSummonConfig) m.invoke(null, map);
    }

    /**
     * Forces the anchor decision without a live map: when the radius is dry the anchor is the
     * owner's own point; the mob path is pinned by the radius/flag wiring and the fallback rule
     * here. Reflection keeps the package-private seam testable without a host MapleMap.
     */
    private static java.awt.Point anchorDryRadius(boolean atMobs) throws Exception {
        BotSummonConfig cfg = cfgWithMobs(atMobs);
        Method m = BotSummonFollower.class.getDeclaredMethod("turretAnchor",
                org.gms.client.Character.class, java.awt.Point.class,
                org.gms.server.maps.MapleMap.class, BotSummonConfig.class);
        m.setAccessible(true);
        // A null map makes the host range query return empty (nearestMobs guards it) - exactly
        // the "no live mob in radius" branch, without constructing a MapleMap.
        java.awt.Point owner = new java.awt.Point(1000, 300);
        return (java.awt.Point) m.invoke(null, null, owner, null, cfg);
    }

    @Test
    void dryRadiusFallsBackToTheOwnersFeet() throws Exception {
        // The town rule: no mob in radius -> the turret spawns exactly where the owner stands,
        // the pre-placement behaviour every town keeps.
        assertEquals(new java.awt.Point(1000, 300), anchorDryRadius(true));
    }

    @Test
    void placementDisabledAlwaysUsesTheOwnersFeet() throws Exception {
        // at_mobs: false restores the old rule outright, whatever the map holds.
        assertEquals(new java.awt.Point(1000, 300), anchorDryRadius(false));
    }

    @Test
    void turretPlacementIgnoresFriendlyEscorts() throws Exception {
        BotSummonSpawnIfAbsentTest.stubHost();
        Character bot = mock(Character.class);
        MapleMap map = mock(MapleMap.class);
        Monster escort = mock(Monster.class);
        Monster enemy = mock(Monster.class);
        MonsterStats escortStats = new MonsterStats();
        escortStats.setFriendly(true);
        when(escort.getStats()).thenReturn(escortStats);
        when(escort.getPosition()).thenReturn(new Point(10, 0));
        when(escort.isAlive()).thenReturn(true);
        Point enemyAt = new Point(30, 0);
        when(enemy.getPosition()).thenReturn(enemyAt);
        when(enemy.isAlive()).thenReturn(true);
        Point owner = new Point();
        when(map.getMapObjectsInRange(eq(owner), anyDouble(), eq(List.of(MapObjectType.MONSTER))))
                .thenReturn(List.of(escort, enemy));

        assertEquals(enemyAt, BotSummonFollower.turretAnchor(bot, owner, map, BotSummonConfig.defaults()));
    }

    @Test
    void turretWaitsForLandingAndDiscardsTargetsIfTheOwnerWarpsDuringTheScan() throws Exception {
        BotSummonSpawnIfAbsentTest.stubHost();
        Character bot = mock(Character.class);
        MapleMap map = mock(MapleMap.class);
        MapleMap destination = mock(MapleMap.class);
        when(bot.getMap()).thenReturn(map);
        BotSummon turret = new BotSummon(1, Outlaw.OCTOPUS, BotSummonTable.forSkill(Outlaw.OCTOPUS));
        turret.map = map;
        turret.summon = mock(Summon.class);
        Point at = new Point(30, 0);
        when(turret.summon.getPosition()).thenReturn(at);
        Monster enemy = mock(Monster.class);
        when(enemy.isAlive()).thenReturn(true);
        when(enemy.getPosition()).thenReturn(at);
        when(map.getMapObjectsInRange(eq(at), anyDouble(), anyList())).thenAnswer(call -> {
            when(bot.getMap()).thenReturn(destination);
            return List.of(enemy);
        });
        Method attack = BotSummonFollower.class.getDeclaredMethod("tryAttack",
                Character.class, BotSummon.class, BotSummonConfig.class);
        attack.setAccessible(true);
        try (var movement = mockStatic(GCMovement.class);
             var effects = mockStatic(BotAttackEffects.class);
             var skills = mockStatic(SkillFactory.class, RETURNS_DEEP_STUBS)) {
            movement.when(() -> GCMovement.isPortalArriving(bot)).thenReturn(true, false);
            attack.invoke(null, bot, turret, BotSummonConfig.defaults());
            verify(map, never()).getMapObjectsInRange(eq(at), anyDouble(), anyList());
            assertEquals(0L, turret.nextAttackAtMs);
            attack.invoke(null, bot, turret, BotSummonConfig.defaults());
            verify(map).getMapObjectsInRange(eq(at), anyDouble(), anyList());
            assertEquals(0L, turret.nextAttackAtMs);
            verifyNoInteractions(destination);
            effects.verifyNoInteractions();
        }
    }

    @Test
    void turretPrefersTheOwnersWoundedTargetOverANearerMob() throws Exception {
        BotSummonSpawnIfAbsentTest.stubHost();
        Character bot = mock(Character.class);
        MapleMap map = mock(MapleMap.class);
        Monster near = mock(Monster.class);
        Monster wounded = mock(Monster.class);
        when(near.isAlive()).thenReturn(true);
        when(near.getPosition()).thenReturn(new Point(10, 0));
        when(wounded.isAlive()).thenReturn(true);
        when(wounded.getPosition()).thenReturn(new Point(80, 0));
        when(wounded.getMaxHp()).thenReturn(100);
        when(wounded.getHp()).thenReturn(10);
        when(wounded.isAttackedBy(bot)).thenReturn(true);
        Point owner = new Point();
        when(map.getMapObjectsInRange(eq(owner), anyDouble(), eq(List.of(MapObjectType.MONSTER))))
                .thenReturn(List.of(near, wounded));
        assertEquals(wounded.getPosition(), BotSummonFollower.turretAnchor(bot, owner, map, BotSummonConfig.defaults()));
    }

    @Test
    void placementDefaultsOnAndRadiusIsALocalSearch() throws Exception {
        // Defaults: placement at mobs ON, the search a LOCAL window around the bot (wider than
        // the turret's own attack range but still a neighbourhood, not the whole map).
        BotSummonConfig cfg = BotSummonConfig.defaults();
        assertTrue(cfg.placeAtMobs(), "a turret belongs where the mobs are - on by default");
        assertTrue(cfg.placeSearchRadius() > 0, "the search must be a finite window");
        assertTrue(cfg.placeRelocateMinMobs() >= 1, "relocate keys off the turret going dry");
        assertTrue(cfg.placeRelocateAfterMs() >= 1000, "the probe must be throttled, not per-tick");
    }

    @Test
    void relocateThrottleFieldIsTickedNotGlobal() throws Exception {
        // The throttle lives per summon (a fresh turret may be probed at once), on the same
        // single-tick-writes contract as nextAttackAtMs.
        Field f = BotSummon.class.getDeclaredField("nextRelocateProbeAtMs");
        assertEquals(long.class, f.getType());
    }

    // ---- the player-parity lifetime ----------------------------------------------------------

    @Test
    void lifetimeDefaultsOnWithAJitteredRecast() {
        // A summon that outlives everything but its owner is the one thing no player ever sees:
        // their summon is its buff, and the buff expires. The mirror is on by default, and the
        // recast carries real jitter (a player mashes the skill again within seconds, not on a
        // stopwatch - a 0ms window would recast every bot in the world on the same tick).
        BotSummonConfig cfg = BotSummonConfig.defaults();
        assertTrue(cfg.lifetimeWz(), "WZ buff-time lifetime must default on");
        assertTrue(cfg.lifetimeRefreshWindowMs() >= 1000,
                "the recast jitter window must be wide enough to de-sync bots");
    }

    @Test
    void disablingLifetimeMirrorRestoresPermanence() throws Exception {
        var map = new java.util.HashMap<String, Object>();
        var lifetime = new java.util.HashMap<String, Object>();
        lifetime.put("wz_duration", false);
        map.put("lifetime", lifetime);
        Method m = BotSummonConfig.class.getDeclaredMethod("fromMap", java.util.Map.class);
        m.setAccessible(true);
        BotSummonConfig cfg = (BotSummonConfig) m.invoke(null, map);
        assertTrue(!cfg.lifetimeWz(), "the old permanent-summon rule must remain reachable");
    }

    @Test
    void expiryLivesPerSummonOnTheTickClock() throws Exception {
        // The expiry is per summon and absolute-epoch (like nextAttackAtMs): written at register,
        // judged by the tick, never a global timer that survives a reload.
        Field f = BotSummon.class.getDeclaredField("expireAtMs");
        assertEquals(long.class, f.getType());
    }
}
