package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.manager.ServerManager;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class GCMovementDriverTest {
    @Test
    void compensatesForNormalTickExecutionTime() {
        assertEquals(1_050L, GCMovementDriver.nextDeadline(1_000L, 1_018L, 50L));
    }

    @Test
    void skipsMissedDeadlinesAfterAnOverrun() {
        assertEquals(1_150L, GCMovementDriver.nextDeadline(1_000L, 1_120L, 50L));
    }

    @Test
    void preservesLodCadencesAndSupportsTierChanges() {
        assertEquals(1_250L, GCMovementDriver.nextDeadline(1_000L, 1_018L, 250L));
        assertEquals(2_000L, GCMovementDriver.nextDeadline(1_000L, 1_018L, 1_000L));
        assertEquals(1_050L, GCMovementDriver.nextDeadline(1_000L, 1_018L, 50L));
    }

    @Test
    void stoppingRemovesACancelledDeadlineFromTheQueueImmediately() throws Exception {
        Field field = GCMovementDriver.class.getDeclaredField("POOL");
        field.setAccessible(true);
        var pool = (ScheduledThreadPoolExecutor) field.get(null);
        var state = new BotMovementState(null, null);
        var deadline = pool.schedule(() -> {}, 1, TimeUnit.DAYS);
        state.task = deadline;
        try {
            assertTrue(pool.getQueue().contains(deadline));
            GCMovementDriver.stop(state);
            assertTrue(deadline.isCancelled());
            assertFalse(pool.getQueue().contains(deadline));
            assertNull(state.task);
        } finally {
            deadline.cancel(false);
            pool.remove((Runnable) deadline);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOfflineTickRetiresTheSessionWithoutRecreatingAuraState() throws Exception {
        Character bot;
        MapleMap map;
        var context = mock(ApplicationContext.class);
        try (var host = mockStatic(ServerManager.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(context);
            bot = mock(Character.class);
            map = mock(MapleMap.class);
        }
        int id = 99003;
        when(bot.getId()).thenReturn(id);
        when(bot.getJob()).thenReturn(Job.BEGINNER);
        when(bot.getMap()).thenReturn(map); // The host leaves the map reference intact.
        var session = new BotMovementState(bot, null);
        Field statesField = GCMovement.class.getDeclaredField("STATES");
        statesField.setAccessible(true);
        var states = (Map<Integer, BotMovementState>) statesField.get(null);
        var tick = GCMovementDriver.class.getDeclaredMethod(
                "runScheduledTick", BotMovementState.class, long.class, long.class);
        tick.setAccessible(true);
        Field dashSkill = BotAuraState.class.getDeclaredField("DASH_SKILL");
        dashSkill.setAccessible(true);

        BotAuraState.clearBot(id);
        assertTrue(MovementCommands.tryAcquireMovementLock(bot, session));
        states.put(id, session);
        when(bot.isAwayFromWorld()).thenReturn(true);
        try {
            tick.invoke(null, session, session.tickGeneration, 0L);
            assertTrue(session.tickStopped);
            assertNull(GCMovement.stateOf(bot));
            assertFalse(((Map<?, ?>) dashSkill.get(null)).containsKey(id));
        } finally {
            GCMovement.disable(bot);
            MovementCommands.clearMovementState(bot);
            BotAuraState.clearBot(id);
        }
    }

    @Test
    void aiTickFiresEveryOtherObservedTick() {
        BotMovementState st = new BotMovementState(null, null);
        st.lastTickSpanMs = 50L;
        assertFalse(GCMovementDriver.consumeAiTick(st), "first tick only banks half the period");
        assertTrue(GCMovementDriver.consumeAiTick(st), "second tick reaches the 100ms AI period");
        assertFalse(GCMovementDriver.consumeAiTick(st));
        assertTrue(GCMovementDriver.consumeAiTick(st));
    }

    /**
     * The regression 7ad7fd3's cadence-span change left behind: a coarse (1s/4s) wakeup banks the
     * whole span while only one 100ms decision can run per tick, so an unobserved bot accrued
     * ~0.9s of debt per second — on promotion every 50ms tick then fired the heavy AI (double rate)
     * for ~0.9x the unobserved duration, and an int overflow (after ~4 weeks unobserved) froze it
     * for weeks. The accumulator must carry at most ONE pending decision.
     */
    @Test
    void coarseCadenceFiresEveryWakeupWithoutBankingDebt() {
        BotMovementState st = new BotMovementState(null, null);
        st.lastTickSpanMs = 1_000L;
        for (int i = 0; i < 600; i++) { // ten minutes of unobserved 1s wakeups
            assertTrue(GCMovementDriver.consumeAiTick(st), "every coarse wakeup runs one AI decision");
            assertEquals(0, st.aiTickAccumulatorMs, "no debt is banked (i=" + i + ")");
        }
        // Promotion to the observed 50ms cadence: the every-other-tick rate holds immediately —
        // the pre-fix build fired every tick here until the ~540s bank drained.
        st.lastTickSpanMs = 50L;
        assertFalse(GCMovementDriver.consumeAiTick(st));
        assertTrue(GCMovementDriver.consumeAiTick(st));
    }

    @Test
    void anOverrunFiresOnceWithoutBankingTheSkippedSlots() {
        BotMovementState st = new BotMovementState(null, null);
        st.lastTickSpanMs = 250L; // an overrun spanning two skipped 50ms slots
        assertTrue(GCMovementDriver.consumeAiTick(st));
        assertEquals(0, st.aiTickAccumulatorMs);
    }
}
