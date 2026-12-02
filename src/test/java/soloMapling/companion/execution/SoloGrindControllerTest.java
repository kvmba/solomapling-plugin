package soloMapling.companion.execution;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.Job;
import org.gms.constants.game.ExpTable;
import org.gms.manager.ServerManager;
import org.gms.net.server.guild.GuildCharacter;
import org.gms.net.server.world.World;
import org.gms.property.ServiceProperty;
import org.gms.server.maps.MapleMap;
import org.gms.service.ConfigService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindBrain;
import soloMapling.ArtificialPlayer.BotGrindSystem.MapMobIndex;
import soloMapling.ArtificialPlayer.BotGrindSystem.TrainingMap;
import soloMapling.ArtificialPlayer.BotGrindSystem.TrainingMapChooser;
import soloMapling.ArtificialPlayer.BotGrindSystem.TrainingRegions;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.companion.CompanionRoster;

import java.awt.Point;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Answers.RETURNS_DEEP_STUBS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SoloGrindControllerTest {
    private static final int COMPANION_ID = 1842;
    private static final int BEGINNER_SPAWN = 10_000;
    private static final int EMPTY_NEXT_MAP = 20_000;
    private static final int BEGINNER_FIELD = 50_000;
    private static final int VICTORIA = 100_000_000;

    @BeforeAll
    static void initializeHost() {
        ApplicationContext context = mock(ApplicationContext.class, RETURNS_DEEP_STUBS);
        ConfigService config = mock(ConfigService.class);
        when(config.loadGameConfigs()).thenReturn(List.of());
        when(context.getBean(ConfigService.class)).thenReturn(config);
        var properties = new ServiceProperty();
        properties.setLanguage("zh-CN");
        when(context.getBean(ServiceProperty.class)).thenReturn(properties);
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        when(context.getBean("messageSource", MessageSource.class)).thenReturn(messages);
        when(context.getBean("logSource", MessageSource.class)).thenReturn(messages);
        when(context.getBean("exceptionSource", MessageSource.class)).thenReturn(messages);
        new ServerManager().setApplicationContext(context);
    }

    @Test
    void newlySpawnedCompanionTravelsToTrainAndEarnsExperienceWithoutAPlayer() {
        Character companion = beginner(1);
        CompanionRoster.register(COMPANION_ID);
        try (var movement = mockStatic(GCMovement.class);
             var mobs = mockStatic(MapMobIndex.class)) {
            movement.when(() -> GCMovement.mapsWithinHopsByDepth(BEGINNER_SPAWN, 1))
                    .thenReturn(Map.of(EMPTY_NEXT_MAP, 1));
            movement.when(() -> GCMovement.mapsWithinHopsByDepth(BEGINNER_SPAWN, 64))
                    .thenReturn(Map.of(EMPTY_NEXT_MAP, 1, BEGINNER_FIELD, 4));
            mobs.when(() -> MapMobIndex.level(BEGINNER_SPAWN)).thenReturn(-1);
            mobs.when(() -> MapMobIndex.info(EMPTY_NEXT_MAP)).thenReturn(
                    new MapMobIndex.MapMobInfo(-1, 0, -1, 0, false, List.of(), List.of(), 0));
            mobs.when(() -> MapMobIndex.info(BEGINNER_FIELD)).thenReturn(grindMap(1, 3));
            SoloGrindController solo = new SoloGrindController(mock(GrindBrain.class));
            try {
                solo.tick(companion, 1);
                movement.verify(() -> GCMovement.travel(companion, BEGINNER_FIELD));

                when(companion.getMapId()).thenReturn(BEGINNER_FIELD);
                solo.tick(companion, 1_000);
                solo.tick(companion, 2_000);
                verify(companion, never()).gainExp(anyInt(), eq(false), eq(false), eq(false));
                solo.tick(companion, 3_000);
                verify(companion).gainExp(1, false, false, false);
            } finally {
                solo.stop(companion);
            }
        } finally {
            CompanionRoster.unregister(COMPANION_ID);
        }
    }

    @Test
    void highLevelSoloTrainingCanReachTheHostsLevelCap() {
        int templeField = 270_030_500;
        Character companion = spy(Character.getDefault(mock(Client.class)));
        companion.setLevel(199);
        companion.setJob(Job.BOWMASTER);
        companion.setMap(mock(MapleMap.class));
        companion.setMGC(new GuildCharacter(companion));
        companion.setExp(ExpTable.getExpNeededForLevel(199) - 14_120);
        doReturn(templeField).when(companion).getMapId();
        doReturn(mock(World.class)).when(companion).getWorldServer();
        doReturn(2f).when(companion).getExpRate();
        doReturn(1f).when(companion).getMobExpRate();
        try (var movement = mockStatic(GCMovement.class);
             var maps = mockStatic(TrainingMapChooser.class);
             var mobs = mockStatic(MapMobIndex.class);
             var regions = mockStatic(TrainingRegions.class)) {
            regions.when(() -> TrainingRegions.migrationTarget(templeField, 199)).thenReturn(0);
            maps.when(() -> TrainingMapChooser.choose(eq(companion), eq(templeField), eq(Set.of()), any()))
                    .thenReturn(new TrainingMap(templeField, 131, 0));
            mobs.when(() -> MapMobIndex.info(templeField)).thenReturn(grindMap(131, 7_060));
            SoloGrindController solo = new SoloGrindController(mock(GrindBrain.class));

            solo.tick(companion, 1);
            solo.tick(companion, 4_001);
            verify(companion).gainExp(14_120, false, false, false);
            assertEquals(200, companion.getLevel());
            solo.tick(companion, 8_001);
            assertEquals(200, companion.getLevel());
        }
    }

    @Test
    void departureAtLevelEightStaysActiveWhileWalkingAndCancelsOnlyAfterStalling() {
        Character companion = beginner(8);
        try (var movement = mockStatic(GCMovement.class)) {
            movement.when(() -> GCMovement.isTraveling(companion)).thenReturn(true);
            SoloGrindController solo = new SoloGrindController(mock(GrindBrain.class));

            solo.tick(companion, 1);
            movement.verify(() -> GCMovement.travel(companion, VICTORIA));

            when(companion.getPosition()).thenReturn(new Point(200, 0));
            solo.tick(companion, 121_000);
            movement.verify(() -> GCMovement.cancelTravel(companion), never());

            solo.tick(companion, 242_000);
            movement.verify(() -> GCMovement.cancelTravel(companion));
        }
    }

    @Test
    void failedIslandDepartureCanRetryAfterRest() {
        Character companion = beginner(8);
        try (var movement = mockStatic(GCMovement.class)) {
            SoloGrindController solo = new SoloGrindController(mock(GrindBrain.class));

            solo.tick(companion, 1);
            solo.tick(companion, 2);
            solo.tick(companion, 241_000);
            solo.tick(companion, 241_001);

            movement.verify(() -> GCMovement.travel(companion, VICTORIA), times(2));
        }
    }

    private static Character beginner(int level) {
        Character companion = mock(Character.class);
        when(companion.getId()).thenReturn(COMPANION_ID);
        when(companion.getLevel()).thenReturn(level);
        when(companion.getExpRate()).thenReturn(1f);
        when(companion.getMobExpRate()).thenReturn(1f);
        when(companion.getMap()).thenReturn(mock(MapleMap.class));
        when(companion.getMapId()).thenReturn(BEGINNER_SPAWN);
        when(companion.getPosition()).thenReturn(new Point());
        return companion;
    }

    private static MapMobIndex.MapMobInfo grindMap(int level, int exp) {
        return new MapMobIndex.MapMobInfo(level, 5, level, 5, false, List.of(), List.of(), exp);
    }
}
