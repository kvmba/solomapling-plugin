package soloMapling.ArtificialPlayer.BotHealthSystem;

import org.gms.client.Character;
import org.gms.manager.ServerManager;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.companion.CompanionRoster;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

/**
 * The host can zero a bot outside the damage layer: a map whose WZ data carries a
 * {@code decHP} value drains HP directly (Aqua Road's underwater breathing damage,
 * El Nath's cold fields), with no floor and no call into {@code BotContactDamage}.
 * A bot left at zero by that path has no episode of its own, so the death state
 * adopts it — otherwise it stands at 0 HP forever (the FSM keeps running) and any
 * subsequent map change moves a corpse.
 */
class BotDeathZeroHpTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void claimsDeathOnceAndReleasesTheMonitorBeforeStoppingMovement(boolean hostDamage) {
        try (var host = mockStatic(ServerManager.class);
             var movement = mockStatic(GCMovement.class);
             var storage = mockStatic(CharacterStorage.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(mock(ApplicationContext.class, RETURNS_DEEP_STUBS));
            Character chr = mock(Character.class);
            when(chr.getId()).thenReturn(999);
            when(chr.getMap()).thenReturn(mock(MapleMap.class));
            BotSM owner = mock(BotSM.class);
            storage.when(() -> CharacterStorage.getBotById(999)).thenReturn(owner);
            BotDeath death = new BotDeath(chr);
            movement.when(() -> GCMovement.setRestHold(chr, false)).thenAnswer(call -> {
                // The driver holds the movement lock while checking for a second adoption.
                assertFalse(Thread.holdsLock(death));
                assertTrue(death.isDead());
                assertFalse(death.adoptIfZeroHp());
                death.kill();
                return null;
            });
            movement.when(() -> GCMovement.stop(chr)).thenAnswer(call -> {
                assertFalse(Thread.holdsLock(death));
                return null;
            });

            if (hostDamage) assertTrue(death.adoptIfZeroHp());
            else death.kill();

            movement.verify(() -> GCMovement.setRestHold(chr, false));
            movement.verify(() -> GCMovement.stop(chr));
            verify(chr, times(hostDamage ? 0 : 1)).updateHp(0);
            verify(chr, times(hostDamage ? 0 : 1)).updatePartyMemberHP();
            verify(owner).requestTickWithin(250L);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hostDamageAdoptsOnlyZeroHpBotsOnAMap(boolean companion) {
        int id = 892010;
        if (companion) CompanionRoster.register(id);
        try (var host = mockStatic(ServerManager.class);
             var bots = mockStatic(BotHelpers.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(mock(ApplicationContext.class, RETURNS_DEEP_STUBS));
            Character chr = mock(Character.class);
            when(chr.getId()).thenReturn(id);
            BotDeath death = new BotDeath(chr);
            bots.when(() -> BotHelpers.isBot(chr)).thenReturn(true);
            assertFalse(death.adoptIfZeroHp());
            MapleMap map = mock(MapleMap.class);
            when(chr.getMap()).thenReturn(map);
            bots.when(() -> BotHelpers.isBot(chr)).thenReturn(false);
            assertFalse(death.adoptIfZeroHp());
            bots.when(() -> BotHelpers.isBot(chr)).thenReturn(true);
            when(chr.getHp()).thenReturn(1);
            assertFalse(death.adoptIfZeroHp());
            when(chr.getHp()).thenReturn(0);
            assertTrue(death.isCorpse());
            assertTrue(death.adoptIfZeroHp());
            assertTrue(death.isDead());
            assertFalse(death.adoptIfZeroHp());
            verify(chr, never()).updateHp(anyInt());
        } finally {
            CompanionRoster.unregister(id);
        }
    }

    @Test
    void adoptingWithoutACharacterIsSafeAndChangesNothing() {
        BotDeath death = new BotDeath(null);
        assertFalse(death.adoptIfZeroHp());
        assertFalse(death.isDead());
        assertFalse(death.isCorpse());
    }
}
