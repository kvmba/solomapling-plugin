package soloMapling.Environment;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import soloMapling.ArtificialPlayer.BotDecoratorSystem.BotDecorate;
import soloMapling.ArtificialPlayer.BotGrindSystem.TrainingRegions;
import soloMapling.ArtificialPlayer.BotTownSystem.TownPresenceConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Auto-verifies EnvironmentPopulation.yaml parsing without starting the game server.
 */
class EnvironmentPopulationConfigTest {

    @AfterEach
    void reset() {
        EnvironmentPopulationConfig.setConfigPath(null);
        EnvironmentPopulationConfig.reload();
    }

    @Test
    void loadsBundledYamlFromClasspathOrFs() {
        var plan = EnvironmentPopulationConfig.reload();
        assertTrue(plan.training().enabled());
        assertEquals(135, plan.training().cohorts().size());
        assertEquals(1535, plan.trainingCohortTotal());
        // Roamers are a SEPARATE, parallel wave: adding them must never disturb the pinned training
        // totals above (the whole point of the parallel list).
        assertTrue(plan.roamers().enabled());
        assertEquals(90, plan.roamerCohortTotal());
        assertTrue(plan.essentials().enabled());
        assertEquals("henesys", plan.essentials().fmRegion());
        assertEquals(5, plan.essentials().fmEntrance().m1());
        assertTrue(plan.loadedFrom() != null && !plan.loadedFrom().isBlank());

        var towns = TownPresenceConfig.towns();
        assertEquals(41, towns.size());
        int social = towns.stream().flatMap(t -> t.maps().stream()).mapToInt(m -> m.count()).sum();
        int wanderers = towns.stream().mapToInt(t -> t.wanderers()).sum();
        assertEquals(1407, social);
        assertEquals(274, wanderers);

        var happyville = towns.stream().filter(t -> t.mainMapId() == 209000000).findFirst().orElseThrow();
        assertEquals(2, happyville.wanderers());
        assertEquals(0, happyville.maps().getFirst().count());
        assertEquals(0, happyville.gacha());
    }

    @Test
    void beginnerIslandCohortsCannotSpawnAdvancedJobs() {
        var cohorts = EnvironmentPopulationConfig.reload().training().cohorts().stream()
                .filter(c -> TrainingRegions.isBeginnerIsland(c.mapId())).toList();
        assertFalse(cohorts.isEmpty());
        for (var cohort : cohorts) {
            assertTrue(cohort.levelLo() >= 1 && cohort.levelHi() < 10,
                    "beginner island spawn band: " + cohort);
            for (int family = 1; family <= 5; family++) {
                assertEquals(0, BotDecorate.selectJobForClass(family, cohort.levelHi()));
            }
        }
    }

    // Towns with stationed SocialBots also have GachaBots to add street activity.
    @Test
    void everyStaffedTownHasOneToThreeGachaBots() {
        var towns = TownPresenceConfig.towns();
        assertFalse(towns.isEmpty());
        int total = 0;
        for (var t : towns) {
            if (t.maps().stream().anyMatch(m -> m.count() > 0)) {
                assertTrue(t.gacha() >= 1 && t.gacha() <= 3,
                        () -> t.name() + " has " + t.gacha() + " gacha bots, expected 1-3");
            }
            total += t.gacha();
        }
        assertEquals(64, total);
    }

    @Test
    void onlyMajorTownMainMapsReserveOneToThreeResidentsForScrolling() {
        var scrollingTowns = new HashSet<String>();
        for (var town : TownPresenceConfig.towns()) {
            for (var share : town.maps()) {
                int count = EnvironmentManager.townScrollBotCount(town, share);
                if (count == 0) continue;
                assertEquals(town.mainMapId(), share.mapId(), town.name());
                assertTrue(count >= 1 && count <= 3 && count <= share.count(), town.name());
                scrollingTowns.add(town.name());
            }
        }
        assertEquals(Set.of("Kerning City", "Ellinia", "Perion", "Nautilus", "Orbis", "El Nath",
                "Ludibrium", "Earth Defense HQ", "Korean Folk Town", "Aquarium", "Leafre", "Mu Lung",
                "Ariant", "Magatia", "Singapore CBD", "New Leaf City", "Shanghai Bund", "Songshan Town",
                "Mushroom Shrine", "Showa Village"), scrollingTowns);
    }

    @Test
    void disablingSpecialtyOrScrollConversionKeepsAllTownResidentsSocial(@TempDir Path tempDir) throws Exception {
        var orbis = TownPresenceConfig.towns().stream()
                .filter(t -> t.mainMapId() == 200000000).findFirst().orElseThrow();
        Path config = tempDir.resolve("environment.yaml");
        for (String setting : List.of("enabled: false", "convert_scroll_bots: false")) {
            Files.writeString(config, "waves:\n  specialty:\n    " + setting + "\n");
            EnvironmentPopulationConfig.setConfigPath(config.toString());
            assertEquals(0, EnvironmentManager.townScrollBotCount(orbis, orbis.maps().getFirst()), setting);
        }
    }

    @Test
    void aZeroCountAnnexDoesNotTakeOverAnExistingTownsWanderers(@TempDir Path tempDir) throws Exception {
        Path config = tempDir.resolve("environment.yaml");
        Files.writeString(config, """
                waves:
                  town_presence:
                    towns:
                      - name: Town
                        wanderers: 2
                        maps:
                          - {map: 211000001, count: 0}
                          - {map: 211000000, count: 3}
                """);
        EnvironmentPopulationConfig.setConfigPath(config.toString());
        var town = TownPresenceConfig.reload().getFirst();
        assertEquals(211000000, town.mainMapId());
        assertEquals(1, town.maps().size());
    }

    @Test
    void scaleHalvesTrainingTotal() throws Exception {
        Path tmp = Files.createTempFile("env-pop-", ".yaml");
        Files.writeString(tmp, """
                version: 1
                scale: 0.5
                waves:
                  essentials:
                    enabled: false
                  fm_buildout:
                    enabled: false
                  henesys_population:
                    enabled: false
                  expand_fm_market:
                    enabled: false
                  henesys_sub_areas:
                    enabled: false
                  specialty:
                    enabled: false
                  late_arrivals:
                    enabled: false
                  training:
                    enabled: true
                    cohorts:
                      - {map: 100000000, count: 10, level_lo: 10, level_hi: 20}
                      - {map: 103000000, count: 4, level_lo: 1, level_hi: 9}
                  town_presence:
                    enabled: false
                """);
        try {
            EnvironmentPopulationConfig.setConfigPath(tmp.toString());
            var plan = EnvironmentPopulationConfig.reload();
            assertEquals(0.5, plan.scale(), 1e-9);
            assertEquals(7, plan.trainingCohortTotal()); // round(10*0.5)+round(4*0.5)=5+2
            assertFalse(plan.essentials().enabled());
            assertFalse(plan.townPresence().enabled());
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void bundledYamlDisablesSpawnPacing() {
        var plan = EnvironmentPopulationConfig.reload();
        // Bundled config sets spawn_rate_per_second: 0 => unlimited (pacing disabled). Pinned to
        // the exact shipped value: a near-tautological `<= 0` would pass just as well on a bug
        // that ignored the field entirely, so the pin has to name the value the file carries.
        assertEquals(0, plan.spawnRatePerSecond());
    }

    @Test
    void spawnRateReadsFromYamlAndDefaultsWhenAbsent() throws Exception {
        Path configured = Files.createTempFile("env-pop-rate-", ".yaml");
        Files.writeString(configured, """
                version: 1
                spawn_rate_per_second: 25
                waves:
                  training:
                    enabled: false
                """);
        Path absent = Files.createTempFile("env-pop-norate-", ".yaml");
        Files.writeString(absent, """
                version: 1
                waves:
                  training:
                    enabled: false
                """);
        try {
            EnvironmentPopulationConfig.setConfigPath(configured.toString());
            assertEquals(25, EnvironmentPopulationConfig.reload().spawnRatePerSecond());

            EnvironmentPopulationConfig.setConfigPath(absent.toString());
            assertEquals(EnvironmentPopulationConfig.DEFAULT_SPAWN_RATE_PER_SECOND,
                    EnvironmentPopulationConfig.reload().spawnRatePerSecond());
        } finally {
            Files.deleteIfExists(configured);
            Files.deleteIfExists(absent);
        }
    }

    @Test
    void zeroSpawnRateMeansUnlimited() throws Exception {
        Path tmp = Files.createTempFile("env-pop-unlimited-", ".yaml");
        Files.writeString(tmp, """
                version: 1
                spawn_rate_per_second: 0
                waves:
                  training:
                    enabled: false
                """);
        try {
            EnvironmentPopulationConfig.setConfigPath(tmp.toString());
            // The documented sentinel is exactly 0 ("unlimited"); the exact pin catches a parser
            // that mis-reads the value (e.g. a negative default leaking through).
            assertEquals(0, EnvironmentPopulationConfig.reload().spawnRatePerSecond());
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void missingOverrideFallsBack() {
        EnvironmentPopulationConfig.setConfigPath("/tmp/does-not-exist-env-pop.yaml");
        var plan = EnvironmentPopulationConfig.reload();
        // Still finds DEFAULT_FS_PATH, cwd root, or PluginResources after missing override
        assertTrue(plan.training().cohorts().size() >= 1
                || new File(EnvironmentPopulationConfig.DEFAULT_FS_PATH).isFile()
                || plan.loadedFrom().contains("built-in")
                || plan.loadedFrom().contains("plugin:")
                || plan.loadedFrom().contains("EnvironmentPopulation"));
    }
}
