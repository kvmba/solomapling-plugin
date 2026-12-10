package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.manager.ServerManager;
import org.gms.net.server.PlayerStorage;
import org.gms.net.server.world.World;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationContext;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.ArtificialPlayer.SkillShowSystem.SkillShowController;
import soloMapling.companion.lifecycle.CompanionLifecycleCoordinator;
import soloMapling.companion.lifecycle.CompanionRuntimeAdapter;
import soloMapling.companion.persistence.CompanionProfileRepository;
import soloMapling.companion.routine.OfflineProgressionPolicy;
import soloMapling.server.ExecutorServiceManager;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BotDespawnLockTest {
    @Test
    void despawnCanDrainAMapTransferWithOneVirtualThreadCarrier(@TempDir Path temp) throws Exception {
        Path args = temp.resolve("java.args");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Files.writeString(args, """
                -Djdk.virtualThreadScheduler.parallelism=1
                -Djdk.virtualThreadScheduler.maxPoolSize=1
                -cp
                "%s"
                %s
                """.formatted(classpath.replace("\\", "\\\\").replace("\"", "\\\""), getClass().getName()));
        Path output = temp.resolve("probe.log");
        Process probe = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "@" + args).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(probe.waitFor(25, SECONDS), "despawn probe did not exit");
            assertEquals(0, probe.exitValue(), Files.readString(output));
        } finally {
            if (probe.isAlive()) probe.destroyForcibly().waitFor(5, SECONDS);
        }
    }

    public static void main(String[] args) throws Exception {
        ApplicationContext context = mock(ApplicationContext.class);
        try (var host = mockStatic(ServerManager.class)) {
            host.when(ServerManager::getApplicationContext).thenReturn(context);
            Character companion = avatar(99101);
            verifyTeardown(companion, companionDespawn(companion));

            Character performer = avatar(99102);
            Field phase = field(SkillShowController.class, "phase");
            Field despawn = field(phase.getType(), "DESPAWN");
            phase.set(null, despawn.get(null));
            field(SkillShowController.class, "bot").set(null, performer);
            verifyTeardown(performer, SkillShowController::stop);
        } finally {
            // Despawn can initialize periodic cleanup workers; this fork owns them.
            ExecutorServiceManager.getScheduledExecutorService().shutdownNow();
        }
    }

    @SuppressWarnings("unchecked")
    private static Runnable companionDespawn(Character bot) throws Exception {
        var runtime = mock(CompanionRuntimeAdapter.class);
        var loaded = mock(CompanionRuntimeAdapter.LoadedCompanion.class);
        doAnswer(call -> {
            BotGeneration.removeBotFromServer(bot);
            return null;
        }).when(runtime).stopSaveAndRemove(loaded, false);
        var coordinator = new CompanionLifecycleCoordinator(mock(CompanionProfileRepository.class),
                runtime, OfflineProgressionPolicy.conservativeDefaults(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                Duration.ofMinutes(1), (task, delay) -> {});
        var online = (Map<Integer, CompanionRuntimeAdapter.LoadedCompanion>)
                field(CompanionLifecycleCoordinator.class, "online").get(coordinator);
        online.put(bot.getId(), loaded);
        return () -> coordinator.despawnNow(bot.getId());
    }

    private static void verifyTeardown(Character bot, Runnable remove) throws Exception {
        var movement = MovementCommands.movementStateLock(bot);
        var transferStarted = new CountDownLatch(1);
        var finishTransfer = new CountDownLatch(1);
        var transfer = new FutureTask<>(() -> {
            movement.lock();
            try {
                transferStarted.countDown();
                assertTrue(finishTransfer.await(10, SECONDS));
            } finally {
                movement.unlock();
            }
            return null;
        });
        var teardown = new FutureTask<>(remove, null);
        Thread.startVirtualThread(transfer);
        try {
            assertTrue(transferStarted.await(5, SECONDS));
            Thread retire = Thread.startVirtualThread(teardown);
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (!movement.hasQueuedThread(retire) && retire.isAlive() && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertTrue(movement.hasQueuedThread(retire), "despawn must wait for the recorded map transfer");
            verify(bot.getMap(), never()).removePlayer(bot);
        } finally {
            finishTransfer.countDown();
        }
        transfer.get(5, SECONDS);
        teardown.get(5, SECONDS);
        verify(bot.getMap()).removePlayer(bot);
    }

    private static Character avatar(int id) {
        Character bot = mock(Character.class);
        World world = mock(World.class);
        MapleMap map = mock(MapleMap.class);
        when(bot.getId()).thenReturn(id);
        when(bot.getMap()).thenReturn(map);
        when(bot.getWorldServer()).thenReturn(world);
        when(world.getChannels()).thenReturn(List.of());
        when(world.getPlayerStorage()).thenReturn(new PlayerStorage());
        AtomicBoolean offline = new AtomicBoolean();
        when(bot.isAwayFromWorld()).thenAnswer(call -> offline.get());
        doAnswer(call -> {
            offline.set(true);
            return null;
        }).when(bot).setDisconnectedFromChannelWorld();
        return bot;
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
