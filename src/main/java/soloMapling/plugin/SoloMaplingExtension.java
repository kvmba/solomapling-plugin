package soloMapling.plugin;

import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.command.Command;
import org.gms.extension.api.ArtificialCharacters;
import org.gms.extension.api.CharacterClassifier;
import org.gms.extension.api.HostItemActions;
import org.gms.extension.api.HostMonsterDrops;
import org.gms.extension.api.HostRuntime;
import org.gms.extension.api.ServerExtension;
import org.gms.extension.api.event.ServerReadyEvent;
import org.gms.net.server.Server;
import org.gms.net.server.world.World;
import org.gms.server.life.LifeFactory;
import org.gms.server.life.Monster;
import org.gms.server.life.MonsterInformationProvider;
import org.gms.server.maps.MapFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import soloMapling.ArtificialPlayer.BotBuffRequestSystem.BotBuffRequestHandler;
import soloMapling.ArtificialPlayer.BotClientHandler;
import soloMapling.ArtificialPlayer.BotFlavorSystem.BotLevelUpNotice;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotMessagingSystem.DirectChatBridge;
import soloMapling.ArtificialPlayer.BotMessagingSystem.PlayerChatBridge;
import soloMapling.ArtificialPlayer.BotPartySystem.BotPartyInviteBridge;
import soloMapling.ArtificialPlayer.BotPartySystem.BotPartyTimeout;
import soloMapling.ArtificialPlayer.BotTradeSystem.BotTradeInviteBridge;
import soloMapling.ArtificialPlayer.BotTradeSystem.SoloMaplingTradeParticipantHook;
import soloMapling.ArtificialPlayer.LlmSystem.SocialLlmService;
import soloMapling.ArtificialPlayer.SocialPersonaConfig;
import soloMapling.ArtificialPlayer.BotDetailSystem.BotMedalBook;
import soloMapling.ArtificialPlayer.BotDetailSystem.BotMonsterBook;
import soloMapling.ArtificialPlayer.BotMedalSystem.BotMedalPool;
import soloMapling.Environment.EnvironmentManager;
import soloMapling.Environment.EnvironmentPopulationConfig;
import soloMapling.Environment.SoloMaplingLanguageConfig;
import soloMapling.command.ArtificialPlayerCommand;
import soloMapling.command.BotMoveCommand;
import soloMapling.command.CompanionCommand;
import soloMapling.command.EnvironmentCommand;
import soloMapling.command.FMBotCommand;
import soloMapling.command.GCMoveCommand;
import soloMapling.companion.CompanionRoster;
import soloMapling.companion.lifecycle.CompanionLifecycleAccess;
import soloMapling.companion.lifecycle.CompanionLifecycleCoordinator;
import soloMapling.companion.lifecycle.HostCompanionRuntimeAdapter;
import soloMapling.companion.persistence.CompanionSchemaMigrator;
import soloMapling.companion.persistence.JdbcCompanionProfileRepository;
import soloMapling.companion.routine.OfflineProgressionPolicy;
import soloMapling.companion.execution.CompanionRuntimeCapabilities;
import soloMapling.companion.gear.GearDropSourceProvider;
import soloMapling.companion.intake.CompanionIntakeConfig;
import soloMapling.companion.intake.CompanionIntakeService;
import soloMapling.companion.provisioning.CompanionProvisioningInput;
import soloMapling.companion.provisioning.CompanionProvisioningService;
import soloMapling.companion.provisioning.HostRuntimeCompanionProvisioner;
import soloMapling.companion.provisioning.SecureCompanionIdentityGenerator;
import soloMapling.FreeMarket.FMShopDescGen;
import soloMapling.itemPool.DesirableEquipList;
import soloMapling.itemPool.EquipMetadataCache;
import soloMapling.itemPool.ShopEquipPool;
import soloMapling.server.MethodScheduler;

import java.time.Clock;
import java.util.concurrent.ScheduledFuture;

/**
 * SPI entry for SoloMapling. Discovered via
 * {@code META-INF/services/org.gms.extension.api.ServerExtension}.
 */
public final class SoloMaplingExtension implements ServerExtension {

    private static final Logger log = LoggerFactory.getLogger(SoloMaplingExtension.class);

    /**
     * Persistent companions keep their native auto-increment character IDs.
     * The historical range remains classified for ephemeral template clones.
     *
     * <p>{@code CharacterStorage.botLoggedIn} is consulted first because it is populated the
     * instant a Character is wrapped in a BotSM, so it is the only source that is already
     * correct for a character that has become a bot but has not yet reached the roster
     * (e.g. a companion being attached). Without it such a character is briefly classified as
     * a real player and the host runs player-facing map scripts against it, which then fail
     * with "Cannot read property 'getMapId' of null" because headless bot clients have no
     * Character. The id-range and roster checks remain as belt-and-braces for characters
     * that are bots by construction but not yet attached (e.g. mid-spawn).
     */
    private static final CharacterClassifier BOT_IDS =
            id -> CharacterStorage.botLoggedIn(id)
                    || CompanionRoster.isCompanion(id)
                    || id > 20000
                    || id == 999;

    /**
     * The host publishes ServerReadyEvent when {@code Server.init()} returns, but the
     * engine is still finishing up behind it. Spawning bots into that contends for CPU
     * the server still needs to boot; waiting costs nothing since the waves are async.
     */
    private static final long ENVIRONMENT_STARTUP_DELAY_MS = 10_000L;

    private final CompanionLifecycleAccess companionLifecycleAccess =
            new CompanionLifecycleAccess();
    private HostRuntime runtime;
    private CompanionLifecycleCoordinator companionLifecycle;
    private CompanionIntakeService companionIntake;
    private ScheduledFuture<?> environmentStartupTask;

    @Override
    public String id() {
        return "solomapling";
    }

    @Override
    public String version() {
        return "0.4.0-SNAPSHOT";
    }

    @Override
    public void onLoad(HostRuntime runtime) {
        this.runtime = runtime;
        int migrationsExecuted = CompanionSchemaMigrator.migrate();
        log.info("SoloMapling plugin onLoad hostId={} spawnBotsOnStartup={}",
                runtime.hostId(),
                runtime.config().getBool("solomapling.spawn-bots-on-startup", false));
        log.info("SoloMapling schema ready migrationsExecuted={}", migrationsExecuted);

        BotGeneration.ensureTemplateCharacter(runtime);

        ArtificialCharacters.register(BOT_IDS);
        SoloMaplingTradeParticipantHook.register();
        log.info("SoloMapling registered ArtificialCharacters classifier + TradeParticipantHook");

        SoloMaplingLanguageConfig.configure(runtime.config());
        log.info("SoloMapling language={} dialoguePack={}",
                SoloMaplingLanguageConfig.languageTag(),
                SoloMaplingLanguageConfig.dialoguePackDirectoryName());

        SocialLlmService.configure(runtime.config());
        SocialPersonaConfig.configure(runtime.config());
        BotLevelUpNotice.loadConfig();
        installCompanionRuntimeCapabilities(runtime);

        String populationPath = runtime.config().getString("solomapling.population-config", "");
        if (populationPath != null && !populationPath.isBlank()) {
            EnvironmentPopulationConfig.setConfigPath(populationPath);
            log.info("SoloMapling population-config override={}", populationPath);
        }
        var plan = EnvironmentPopulationConfig.plan();
        log.info("SoloMapling population plan source={} scale={} trainingScaledTotal={}",
                plan.loadedFrom(), plan.scale(), plan.trainingCohortTotal());

        registerCommands(runtime);

        // Host->bot input bridges. Must be live before any player can chat or invite.
        HostGameplayEventBridge.register(runtime);
        PlayerChatBridge.register();
        BotBuffRequestBridge.register();
        DirectChatBridge.register();
        BotPartyInviteBridge.register(runtime);
        BotTradeInviteBridge.register(runtime);

        runtime.events().subscribe(ServerReadyEvent.class, this::onHostServerReady);

        try {
            EquipMetadataCache.initialize();
            ShopEquipPool.load();
            DesirableEquipList.load();
            BotMedalPool.load();
            BotMonsterBook.load();
            BotMedalBook.load();
            log.info("SoloMapling EquipMetadataCache + DesirableEquipList + ShopEquipPool loaded");
        } catch (Throwable t) {
            log.warn("SoloMapling equip metadata prefetch failed (bots may still start lazily): {}", t.toString());
        }
    }

    private void registerCommands(HostRuntime runtime) {
        bindCommand(runtime, "smping", 4, "SoloMapling plugin ping",
                (characterId, args) -> log.info("SoloMapling !smping from characterId={} args={}",
                        characterId, String.join(" ", args == null ? new String[0] : args)));
        bindCommand(runtime, "env", 4, "SoloMapling environment commands", new EnvironmentCommand());
        bindCommand(runtime, "bot", 4, "SoloMapling artificial player commands", new ArtificialPlayerCommand());
        bindCommand(runtime, "move", 4, "SoloMapling bot move commands", new BotMoveCommand());
        bindCommand(runtime, "fmbot", 4, "SoloMapling FM bot commands", new FMBotCommand());
        bindCommand(runtime, "gcmove", 4, "SoloMapling GCMove commands", new GCMoveCommand());
        bindCommand(runtime, "botpet", 4, "SoloMapling bot pet commands", new soloMapling.command.BotPetCommand());
        bindCommand(runtime, "botsummon", 4, "SoloMapling bot summon commands", new soloMapling.command.BotSummonCommand());
        bindCommand(runtime, "companion", 4,
                "Persistent companion provisioning and diagnostics",
                new CompanionCommand(runtime, companionLifecycleAccess));
    }

    private static void installCompanionRuntimeCapabilities(HostRuntime runtime) {
        HostItemActions itemActions = runtime.itemActions().orElse(null);
        HostMonsterDrops monsterDrops = runtime.monsterDrops().orElse(null);
        CompanionRuntimeCapabilities.install(
                (sourceId, targetId, inventoryType, slot, quantity) -> {
                    if (itemActions == null) {
                        return new CompanionRuntimeCapabilities.GiftResult(
                                false, "HOST_ITEM_ACTIONS_UNAVAILABLE");
                    }
                    HostItemActions.DropResult result = itemActions.dropToCharacter(
                            sourceId, targetId, inventoryType, slot, quantity);
                    return new CompanionRuntimeCapabilities.GiftResult(
                            result.success(), result.code());
                },
                itemId -> {
                    if (monsterDrops == null) {
                        return java.util.List.of();
                    }
                    return monsterDrops.findSources(itemId, 8).stream()
                            .map(SoloMaplingExtension::toGearDropSource)
                            .toList();
                });
        log.info("SoloMapling companion host capabilities itemActions={} monsterDrops={}",
                itemActions != null, monsterDrops != null);
    }

    private static GearDropSourceProvider.DropSource toGearDropSource(
            HostMonsterDrops.DropSource source) {
        MonsterInformationProvider monsters = MonsterInformationProvider.getInstance();
        String mobName = monsters.getMobNameFromId(source.dropperId());
        int mapId = parseMapId(MapFactory.getMapIdByLifeId(source.dropperId()));
        boolean boss = false;
        try {
            Monster monster = LifeFactory.getMonster(source.dropperId());
            boss = monster != null && monster.isBoss();
        } catch (RuntimeException ignored) {
            // Name/drop facts remain useful even when a mob template cannot be loaded.
        }
        return new GearDropSourceProvider.DropSource(
                source.dropperId(),
                mobName == null ? "monster-" + source.dropperId() : mobName,
                mapId,
                mapId < 0 ? "" : "map-" + mapId,
                source.chance() / 1_000_000.0,
                boss);
    }

    private static int parseMapId(String raw) {
        if (raw == null) return -1;
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("(\\d{9})(?:\\.img)?$").matcher(raw);
        if (!matcher.find()) return -1;
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private void bindCommand(HostRuntime runtime, String syntax, int level, String description, Command command) {
        runtime.commands().register(syntax, level, description, (characterId, args) -> {
            Character chr = findOnlineCharacter(characterId);
            if (chr == null) {
                log.warn("SoloMapling command !{}: characterId={} not online", syntax, characterId);
                return;
            }
            Client client = chr.getClient();
            if (client == null) {
                log.warn("SoloMapling command !{}: characterId={} has no client", syntax, characterId);
                return;
            }
            command.execute(client, args == null ? new String[0] : args);
        });
    }

    private void bindCommand(HostRuntime runtime, String syntax, int level, String description,
                             org.gms.extension.api.HostCommandHandler handler) {
        runtime.commands().register(syntax, level, description, handler);
    }

    /*
     * Newcomers, at a trickle. The settings come from the plugin's own
     * Environment/CompanionIntake.yaml, not from the host's application.yml:
     * a plugin should not need its host edited to be configured. interval-seconds
     * is the switch — above zero a companion is provisioned every that-many
     * seconds, zero or absent means the world keeps the companions it has.
     *
     * Read once, at startup: there is no hot reload.
     */
    private void startCompanionIntake() {
        CompanionIntakeConfig config = CompanionIntakeConfig.load();
        if (!config.enabled()) {
            log.info("SoloMapling companion intake disabled (interval-seconds={}, source={})",
                    config.intervalSeconds(), config.source());
            return;
        }
        // One guard instead of one per setting: the service rejects a bad
        // max-total, world-id or timezone itself, and a bad intake setting must
        // not take the rest of onServerReady down with it — the ambient
        // population spawns after this.
        try {
            CompanionIntakeService intake = new CompanionIntakeService(
                    new CompanionProvisioningService(
                            new HostRuntimeCompanionProvisioner(runtime),
                            new SecureCompanionIdentityGenerator()),
                    companionLifecycleAccess,
                    // The ambient bots' own name pool: the same list a player
                    // sees walking around, so a newcomer does not stand out.
                    FMShopDescGen::getRandomCharacterIGN,
                    config.intervalSeconds() * 1000L,
                    config.maxTotal(),
                    config.worldId(),
                    CompanionProvisioningInput.validateTimezone(config.timezone()));
            intake.start();
            companionIntake = intake;
            log.info("SoloMapling companion intake started every {}s up to {} (source={})",
                    config.intervalSeconds(), config.maxTotal(), config.source());
        } catch (RuntimeException e) {
            log.warn("SoloMapling companion intake disabled: {}", e.getMessage());
        }
    }

    private static Character findOnlineCharacter(int characterId) {
        for (World world : Server.getInstance().getWorlds()) {
            Character chr = world.getPlayerStorage().getCharacterById(characterId);
            if (chr != null) {
                return chr;
            }
        }
        return null;
    }

    private void onHostServerReady(ServerReadyEvent event) {
        log.info("SoloMapling received ServerReadyEvent at {}", event.readyAtEpochMs());
    }

    @Override
    public void onServerReady() {
        boolean spawn = runtime != null
                && runtime.config().getBool("solomapling.spawn-bots-on-startup", false);
        boolean companionsEnabled = runtime != null
                && runtime.config().getBool("solomapling.companions.enabled", false);
        log.info("SoloMapling onServerReady spawnBotsOnStartup={} companionsEnabled={}",
                spawn, companionsEnabled);
        try {
            BotClientHandler.initHeadlessBotClient();
            log.info("SoloMapling BotClientHandler headless client initialized");
        } catch (Throwable t) {
            log.error("SoloMapling failed to init headless BotClient", t);
            return;
        }
        BotPartyTimeout.getInstance().start();
        BotBuffRequestHandler.startAutoBuffs();
        try {
            soloMapling.ArtificialPlayer.BotPetSystem.BotPetSystem.bootstrap();
        } catch (Throwable t) {
            log.warn("SoloMapling bot-pet bootstrap failed (feature idle): {}", t.toString());
        }
        try {
            soloMapling.ArtificialPlayer.BotSummonSystem.BotSummonSystem.bootstrap();
        } catch (Throwable t) {
            log.warn("SoloMapling bot-summon bootstrap failed (feature idle): {}", t.toString());
        }
        try {
            CompanionRoster.refreshFromDatabase();
        } catch (Throwable t) {
            // Keep legacy ambient bots available when a developer runs the
            // plugin before applying the companion schema migration.
            log.warn("SoloMapling companion roster unavailable; persistent companions disabled: {}",
                    t.toString());
        }
        if (companionsEnabled) {
            CompanionLifecycleCoordinator lifecycle = new CompanionLifecycleCoordinator(
                    new JdbcCompanionProfileRepository(),
                    new HostCompanionRuntimeAdapter(),
                    OfflineProgressionPolicy.conservativeDefaults(),
                    Clock.systemUTC());
            lifecycle.start();
            companionLifecycle = lifecycle;
            companionLifecycleAccess.register(lifecycle);
            log.info("SoloMapling persistent companion lifecycle started");
            startCompanionIntake();
        } else {
            // The plugin's own file may ask for newcomers while the host has not
            // opened the companion system, leaving no lifecycle coordinator to
            // bring them online. Say so, rather than leave an operator watching
            // an empty island with a config that looks switched on.
            CompanionIntakeConfig intakeConfig = CompanionIntakeConfig.load();
            if (intakeConfig.enabled()) {
                log.warn("SoloMapling companion intake is configured (interval-seconds={}) but "
                                + "solomapling.companions.enabled is false on the host — no "
                                + "companion will be provisioned",
                        intakeConfig.intervalSeconds());
            }
        }
        if (spawn) {
            environmentStartupTask = MethodScheduler.scheduleAfterDelay(() -> {
                try {
                    EnvironmentManager.environmentLoadStartup();
                } catch (Throwable t) {
                    log.error("SoloMapling environmentLoadStartup failed", t);
                }
            }, ENVIRONMENT_STARTUP_DELAY_MS);
            log.info("SoloMapling scheduled environmentLoadStartup in {}ms",
                    ENVIRONMENT_STARTUP_DELAY_MS);
        }
    }

    @Override
    public void onUnload() {
        log.info("SoloMapling plugin onUnload");
        BotBuffRequestHandler.stopAutoBuffs();
        BotPartyTimeout.getInstance().stop();
        soloMapling.ArtificialPlayer.PartyQuest.PqLobbyRotation.stop();
        try {
            soloMapling.ArtificialPlayer.BotPetSystem.BotPetSystem.shutdown();
        } catch (Throwable ignored) {
            // best-effort
        }
        try {
            soloMapling.ArtificialPlayer.BotSummonSystem.BotSummonSystem.shutdown();
        } catch (Throwable ignored) {
            // best-effort
        }
        CompanionIntakeService intake = companionIntake;
        companionIntake = null;
        if (intake != null) {
            intake.stop();
        }
        CompanionLifecycleCoordinator lifecycle = companionLifecycle;
        companionLifecycleAccess.clear(lifecycle);
        companionLifecycle = null;
        if (lifecycle != null) {
            lifecycle.stop();
        }
        SoloMaplingTradeParticipantHook.unregister();
        CompanionRuntimeCapabilities.clear();
        ArtificialCharacters.unregister(BOT_IDS);
        CompanionRoster.clear();
        // Disarm a still-pending wave: it would otherwise fire after this point and
        // spawn bots into a torn-down plugin.
        ScheduledFuture<?> startupTask = environmentStartupTask;
        environmentStartupTask = null;
        if (startupTask != null) {
            startupTask.cancel(false);
        }
        // Release every carnival field this plugin opened. Without this the poll keeps running
        // against a torn-down plugin, and the bot parties it registered stay in the world's party
        // table with nothing left that would ever disband them.
        try {
            soloMapling.ArtificialPlayer.BotTypes.Carnival.CarnivalArena.releaseAll();
        } catch (Throwable ignored) {
            // best-effort, same contract as the other shutdowns above
        }
        // Arm the hall seeding for the next load: the "already seeded" flag is process-wide, and
        // without this a reload would find it set and leave the halls empty of recruits.
        try {
            soloMapling.ArtificialPlayer.PartyQuest.PqBotSpawner.resetCarnivalHallsSeeded();
        } catch (Throwable ignored) {
            // best-effort
        }
        // Stop the Ariant expedition poll for the same reason as the carnival arena poll above:
        // an un-cancelled poll keeps enrolling bots into a torn-down plugin, and a reload would
        // find its "already running" handle set and schedule nothing.
        try {
            soloMapling.ArtificialPlayer.BotTypes.Ariant.AriantExpedition.release();
        } catch (Throwable ignored) {
            // best-effort
        }
        runtime = null;
    }
}
