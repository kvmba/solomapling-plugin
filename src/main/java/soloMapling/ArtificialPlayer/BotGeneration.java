package soloMapling.ArtificialPlayer;

import org.gms.client.BotClient;
import org.gms.client.Character;
import org.gms.client.Client;
import org.gms.client.Job;
import org.gms.config.GameConfig;
import org.gms.constants.id.MapId;
import org.gms.extension.api.HostCharacterProvisionRequest;
import org.gms.extension.api.HostCharacterProvisionResult;
import org.gms.extension.api.HostCharacterProvisioner;
import org.gms.extension.api.HostRuntime;
import org.gms.net.server.channel.Channel;
import org.gms.net.server.services.task.world.CharacterSaveService;
import org.gms.net.server.world.World;
import org.gms.server.maps.MapleMap;
import org.gms.util.DatabaseConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffDriver;
import soloMapling.ArtificialPlayer.BotBuffRequestSystem.BotBuffRequestHandler;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotPotionSim;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.ArtificialPlayer.BotPartySystem.BotPartyCommands;
import soloMapling.ArtificialPlayer.BotPartySystem.BotRecruitManager;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;
import soloMapling.companion.CompanionRoster;
import soloMapling.server.BotChannelRouter;
import soloMapling.server.SoloMaplingConstants;
import soloMapling.server.SoloMaplingUtilities;

import java.awt.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.OptionalInt;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static soloMapling.ArtificialPlayer.BotClientHandler.getBotClient;
import static soloMapling.ArtificialPlayer.BotCommandsPack.WarpCommands.botEnterPortalDropDown;
import soloMapling.ArtificialPlayer.BotDecoratorSystem.BotFame;
import soloMapling.ArtificialPlayer.BotDecoratorSystem.BotDecorate;
import soloMapling.ArtificialPlayer.BotDetailSystem.BotDetailWindow;
import soloMapling.ArtificialPlayer.BotMedalSystem.BotMedal;
import static soloMapling.ArtificialPlayer.BotDecoratorSystem.BotDecorate.setBotVariables;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands.microTurnAroundToLeft;
import static soloMapling.DebugUtilities.debugprint;
import static soloMapling.FreeMarket.FMShopDescGen.getRandomCharacterIGN;
import soloMapling.FreeMarket.BotNamePool;
import static soloMapling.server.ExecutorServiceManager.runAsync;
import static soloMapling.server.SoloMaplingUtilities.getChr;
import static soloMapling.server.SoloMaplingUtilities.channel;
import static soloMapling.server.SoloMaplingUtilities.getMapleMapById;
import static soloMapling.server.SoloMaplingUtilities.world;

public class BotGeneration {

    private static final Logger log = LoggerFactory.getLogger(BotGeneration.class);

    public static final String TEMPLATE_ACCOUNT_NAME = "fmbot";
    public static final String TEMPLATE_CHARACTER_NAME = "fmbot";
    private static final String TEMPLATE_PASSWORD = "password";
    private static final int TEMPLATE_WORLD_ID = 0;

    // Bot generation - handles anything related to putting the bots in the server

    // Atomic because bots spawn in parallel - a plain int would let two threads
    // grab the same id, silently overwriting one bot with another in storage.
    private static final AtomicInteger currentBotCount = new AtomicInteger(100);

    /** Resolved once: prefer character named "fmbot", else fall back to CID 2. */
    private static volatile int templateCharacterId = -1;

    /**
     * Ensures the clone template exists using the host atomic provisioner
     * (same API as Companion native account/character creation).
     */
    public static void ensureTemplateCharacter(HostRuntime runtime) {
        OptionalInt existing = findTemplateCharacterId();
        if (existing.isPresent()) {
            templateCharacterId = existing.getAsInt();
            log.info("fmbot template already present id={}", templateCharacterId);
            return;
        }
        if (runtime == null) {
            log.warn("fmbot template missing and HostRuntime is unavailable");
            return;
        }
        HostCharacterProvisioner provisioner = runtime.characterProvisioner().orElse(null);
        if (provisioner == null) {
            log.warn("fmbot template missing and host has no HostCharacterProvisioner");
            return;
        }

        char[] credential = TEMPLATE_PASSWORD.toCharArray();
        try {
            HostCharacterProvisionResult result = provisioner.provision(
                    new HostCharacterProvisionRequest(
                            TEMPLATE_ACCOUNT_NAME,
                            credential,
                            TEMPLATE_CHARACTER_NAME,
                            TEMPLATE_WORLD_ID));
            templateCharacterId = result.characterId();
            log.info("provisioned fmbot template accountId={} characterId={}",
                    result.accountId(), result.characterId());
        } catch (Exception e) {
            log.error("failed to provision fmbot template via HostCharacterProvisioner", e);
        } finally {
            Arrays.fill(credential, '\0');
        }
    }

    private static int templateCharacterId() {
        if (templateCharacterId > 0) {
            return templateCharacterId;
        }
        synchronized (BotGeneration.class) {
            if (templateCharacterId > 0) {
                return templateCharacterId;
            }
            OptionalInt existing = findTemplateCharacterId();
            if (existing.isPresent()) {
                templateCharacterId = existing.getAsInt();
                debugprint("[BotGeneration] template character fmbot id=" + templateCharacterId);
                return templateCharacterId;
            }
            templateCharacterId = 2; // Cosmic default
            debugprint("[BotGeneration] falling back to template CID 2");
            return templateCharacterId;
        }
    }

    private static OptionalInt findTemplateCharacterId() {
        try (Connection con = DatabaseConnection.getConnection();
             PreparedStatement ps = con.prepareStatement(
                     "SELECT id FROM characters WHERE name = ? LIMIT 1")) {
            ps.setString(1, TEMPLATE_CHARACTER_NAME);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return OptionalInt.of(rs.getInt("id"));
                }
            }
        } catch (Exception e) {
            log.warn("failed to resolve fmbot template character: {}", e.toString());
        }
        return OptionalInt.empty();
    }

    /**
     * Worst-case duration of the spawn choreography (pre-drop delay 0.5-1.2s
     * + portal lag 1.5s + drop-down playback + optional turn-around delay
     * 1.0-1.5s + turn playback). Anything that must visually wait for a freshly
     * spawned bot to finish arriving (FSM first tick, shop opening, chair sits,
     * facing adjustments) should delay by at least this much.
     */
    public static final long SPAWN_CHOREOGRAPHY_MAX_MS = 7000;

    /** Total number of bots created since server start (for startup logging). */
    public static int getBotsCreatedCount() {
        return currentBotCount.get() - 100;
    }


    public static Character getConsoleBot() {
        Character consoleBot = getChr(999);
        if (consoleBot != null) {
            return consoleBot;
        }

        int botId = 999;
        int baseId = templateCharacterId();

        consoleBot = Character.loadCharFromDB(baseId, getBotClient(), false);

        consoleBot = setConsoleBot(consoleBot, botId); // Bot onDemandBot
        // Console bot skips BotDecorate (fixed level/job, no decoration), so its
        // fame would otherwise stay at whatever the template character carries.
        BotFame.apply(consoleBot);
        addBotToServer(consoleBot);
        return consoleBot;
    }

    public static int createBot(Point pos, MapleMap map) {
        return createBot(pos, map, 0, 0, 0);
    }

    public static int createBot(Point pos, MapleMap map, int baseClass, int minLevel, int maxLevel) {
        return createBot(pos, map, baseClass, minLevel, maxLevel, 0);
    }

    // forcedJobId > 0 pins the exact job (GM 'trainhere' test spawn); 0 = a random job for the class.
    //
    // Every ambient bot is born on channel 1, which is where the ambient world lives - the shops,
    // the merchants and the town crowds. Training bots are the exception: they go through
    // createBotOnChannel because their cohort count is a per-channel quota.
    public static int createBot(Point pos, MapleMap map, int baseClass, int minLevel, int maxLevel,
                                int forcedJobId) {
        return createBotOn(pos, map, baseClass, minLevel, maxLevel, forcedJobId,
                BotChannelRouter.nextChannel(BotChannelRouter.DEFAULT_CHANNEL), null);
    }

    /**
     * Creates the bot on one specific channel.
     *
     * <p>Used by the training cohorts: their {@code count} is a per-channel quota, so the spawn
     * loop asks for this cohort on channel 1, then on channel 2, and so on, and each channel
     * ends up with its own full set of grinders.
     *
     * <p>The map argument is resolved to that channel's own instance - a map is a per-channel
     * object, so a bot must be placed in the instance of the channel it lives on or its spawn
     * is broadcast to the wrong channel's players.
     *
     * @param channel 1-based channel id; must already exist.
     * @return the new bot id, or -1 when that channel is at capacity.
     */
    public static int createBotOnChannel(Point pos, MapleMap map, int baseClass, int minLevel,
                                         int maxLevel, int forcedJobId, int channel) {
        int resolved = BotChannelRouter.resolveChannel(channel);
        return createBotOn(pos, map, baseClass, minLevel, maxLevel, forcedJobId, resolved, null);
    }

    /** Creates and starts a PQ lobby recruit with a dynamic portal arrival. */
    public static int createLobbyRecruit(Point pos, MapleMap map, int level, int jobId, int channel,
                                        BotTypeManager.BotType type) {
        int resolved = BotChannelRouter.resolveChannel(channel);
        return createBotOn(pos, map, jobId / 100, level, level, jobId, resolved, type);
    }

    private static int createBotOn(Point pos, MapleMap map, int baseClass, int minLevel,
                                   int maxLevel, int forcedJobId, int channel, BotTypeManager.BotType recruitType) {
        // NONE means every channel is at capacity - skip the spawn rather than
        // squeezing one in past the cap.
        //
        // Checked BEFORE the throttle takes a permit: acquire() blocks to enforce
        // spawn_rate_per_second, and a bot that is about to be skipped must not pay that wait.
        // Once the channels are full a whole wave would otherwise spend its permits - and its
        // seconds - queueing for spawns that are then thrown away, which reads as a hang.
        if (channel == BotChannelRouter.NONE) {
            return -1;
        }

        // Pace arrivals. Every spawn below is a full character load (~10+ SQL
        // queries) plus an O(map population) spawn broadcast; an unpaced flood
        // pins the CPU and starves the DB pool. Configured by
        // spawn_rate_per_second in EnvironmentPopulation.yaml (<=0 = unlimited).
        // Taken BEFORE the expensive work so the wait is the cheap part.
        BotSpawnThrottle.acquire();

        int cid = templateCharacterId();

        // Resolve the job category once, up front, so the name and the job agree. The name must be
        // set before the bot is broadcast onto its map (addBotToServer below), i.e. before
        // BotDecorate rolls the job - so the base class is decided here and handed to both. The
        // baseClass<=0 overload used to let BotDecorate roll its own rollBaseClass(); doing it here
        // instead keeps the name category and the actual job on the same roll. A forced job pins the
        // category to that job's class; a level band that can produce a beginner (min < 10, which
        // selectJobForClass turns into the classless job 0) draws a neutral name instead.
        int effectiveBaseClass = baseClass <= 0 ? BotDecorate.rollBaseClass() : baseClass;
        int nameMinLevel = baseClass <= 0 ? 10 : minLevel;
        int nameCategory = BotNamePool.nameCategoryFor(effectiveBaseClass, nameMinLevel, forcedJobId);

        Character bot = null;
        bot = Character.loadCharFromDB(cid, BotClientHandler.clientFor(channel), false);
        int botId = SoloMaplingConstants.GameConstants.BOT_BASE_ID + currentBotCount.getAndIncrement();
        bot = setBotStats(bot, botId, nameCategory); // Bot onDemandBot
        addBotToServer(bot);
        // Re-resolve the map on the bot's OWN channel. Callers pass a map instance taken from
        // whichever channel they were on (a GM's, or channel 1's), and a map is a per-channel
        // object: putting the bot in another channel's instance would broadcast it to that
        // channel's players instead of the ones who should see it.
        MapleMap ownMap = map;
        if (map != null && bot.getClient() != null && bot.getClient().getChannelServer() != null) {
            MapleMap resolved = bot.getClient().getChannelServer()
                    .getMapFactory().getMap(map.getId());
            if (resolved != null) {
                ownMap = resolved;
            }
        }
        placeBotOnMap(bot, pos, ownMap);
        // Decorate before the drop-down plays so the bot arrives fully dressed
        // (decoration is an in-memory cache lookup, takes microseconds). This mirrors the original
        // branch exactly (baseClass<=0 -> the default 10..80 band), except the no-class path reuses
        // effectiveBaseClass (already rolled above) instead of letting BotDecorate roll a second
        // class - so the job matches the name category. A forced job still flows through the
        // baseClass<=0 branch, where selectJobForClass ignores baseClass and uses the forced id.
        if (baseClass <= 0) {
            setBotVariables(bot, effectiveBaseClass, 10, 80, forcedJobId);
        } else {
            setBotVariables(bot, baseClass, minLevel, maxLevel, forcedJobId);
        }
        BotPotionSim.initializeTemplate(bot);
        // Pets, if the policy grants them. Level/job/gear are settled above, and
        // the bot is already on its map, so the pets can be shown right away.
        soloMapling.ArtificialPlayer.BotPetSystem.BotPetSystem.grant(bot);
        // Summon, if this job owns one and the roll says so. Same point as pets: level/job/gear
        // are settled and the bot is on its map, so the entity can be shown right away.
        soloMapling.ArtificialPlayer.BotSummonSystem.BotSummonSystem.grant(bot);
        // placeOnMap already sent the raised spawn frame. The recruit's movement driver
        // takes over at FSM startup and lands the bot from that same height.
        if (recruitType != null) {
            BotTypeManager.startLobbyRecruit(bot, recruitType);
            return botId;
        }
        // Choreography sleeps ~2.5-6s in total; play it on a virtual thread so
        // mass spawning isn't gated on each bot's arrival animation. Drop-down ->
        // turn-around ordering is preserved because it's one sequential task.
        Character finalBot = bot;
        runAsync(() -> playSpawnChoreography(finalBot));
        return botId;
    }

    /**
     * Loads a registered companion's native character state and places it in
     * the channel world. Unlike {@link #createBot(Point, MapleMap)}, this path
     * never clones the fmbot template or overwrites the database character ID.
     */
    public static Character loadPersistentBot(int characterId) {
        if (!CompanionRoster.isCompanion(characterId)) {
            throw new IllegalArgumentException("Character is not an enabled companion: " + characterId);
        }
        Character existing = getChr(characterId);
        if (existing != null) {
            if (!(existing.getClient() instanceof BotClient)) {
                throw new IllegalStateException("Companion character is already logged in: " + characterId);
            }
            return existing;
        }

        // Companions are bots too: they get a channel of their own rather than every one of
        // them piling onto channel 1.
        int channel = BotChannelRouter.nextChannel(0);
        if (channel == BotChannelRouter.NONE) {
            throw new IllegalStateException("All channels are at capacity; cannot load companion "
                    + characterId);
        }
        // Native loading opens a save session on this client. Keep the same private
        // client for the whole online lifetime, including the final save.
        Client companionClient = new BotClient(SoloMaplingConstants.GameConstants.WORLD_SCANIA, channel);
        Character companion =
                Character.loadCharFromDB(characterId, companionClient, true);
        if (companion == null) {
            throw new IllegalStateException("Unable to load companion character " + characterId);
        }
        // Autosave must not pick up the character until its initial placement succeeds.
        companion.setLoggedIn(false);
        boolean registered = false;
        try {
            companionClient.setPlayer(companion);
            MapleMap map = companion.getMap();
            if (map == null) {
                throw new IllegalStateException("Companion has no valid map: " + characterId);
            }
            if (map.getId() == MapId.BEIDOU_BEGINNER) {
                // Old companion records can still point to the starter room with no exit.
                map = companionClient.getChannelServer().getMapFactory().getMap(MapId.MUSHROOM_TOWN);
                companion.setMap(map);
                companion.setInitialSpawnPoint(0);
                companion.setPosition(map.getPortal(0).getPosition());
            }
            if (GameConfig.getServerBoolean("use_add_rates_by_level")) {
                companion.setPlayerRates();
            }
            companion.setWorldRates();
            addBotToServer(companion);
            registered = true;
            map.addPlayer(companion);
            // Character.loadCharFromDB creates a fresh Character instance, while an
            // existing PartyCharacter may still reference the instance from before a
            // companion restart. Publish the live instance through the host's normal
            // silent-update path instead of teaching EXP distribution about companions.
            if (companion.getParty() != null) {
                companion.silentPartyUpdate();
            }
            // Reroll replaces old decorations instead of accumulating them across loads.
            BotMedal.reroll(companion);
            BotDetailWindow.reroll(companion);
            // Headless companions need help landing from the map's raised entry frame.
            runAsync(() -> playSpawnChoreography(companion));
        } catch (RuntimeException | Error failure) {
            if (registered) {
                try {
                    removeBotFromServer(companion);
                } catch (Throwable cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            CharacterSaveService.getInstance().abandonLoad(companionClient.getCharacterSaveSession());
            throw failure;
        }
        companion.setLoggedIn(true);
        debugprint("[BotGeneration] loaded persistent companion "
                + companion.getName() + " (" + companion.getId() + ")");
        return companion;
    }

    /**
     * Saves a persistent companion through BeiDou's native character
     * persistence path before removing it from the simulated online world.
     */
    public static void saveAndRemovePersistentBot(Character companion, boolean resumeOnSaveFailure) {
        if (companion == null || !CompanionRoster.isCompanion(companion.getId())) {
            throw new IllegalArgumentException("Character is not a persistent companion");
        }
        boolean wasRunning = removalMustStopFsm(CharacterStorage.getBotById(companion.getId()));
        if (wasRunning) {
            BotTypeManager.manuallyStopBot(companion);
        }
        try {
            Character.SaveResult result = companion.saveForSessionHandoff();
            if (result != Character.SaveResult.SAVED) {
                throw new IllegalStateException(
                        "Companion final save failed: " + companion.getId() + " (" + result + ")");
            }
        } catch (RuntimeException failure) {
            if (wasRunning && resumeOnSaveFailure) {
                BotTypeManager.manuallyStartBot(companion, 0L);
            }
            throw failure;
        }
        removeBotFromServer(companion);
        companion.setLoggedIn(false);
    }


    /**
     * Places the bot on a map + position and plays the portal drop-down animation
     * so the spawn looks like a real player arriving. Sequence runs inline so the
     * caller waits for the full spawn choreography to finish before continuing —
     * use this (not createBot's async path) when downstream actions must not race
     * the drop-down / turn-around (e.g. OPQ map transitions).
     *
     * This method blocks the calling thread for roughly 2.5-6s total. Callers
     * should already be running on a pooled executor (not the client thread).
     */
    public static void warpBotToLocation(Character fakechar, Point pos, MapleMap map) {
        placeBotOnMap(fakechar, pos, map);
        playSpawnChoreography(fakechar);
    }

    private static void placeBotOnMap(Character fakechar, Point pos, MapleMap map) {
        GCMovement.placeOnMap(fakechar, pos, map);
    }

    /**
     * The spawn arrival choreography. Blocks the calling thread while it plays:
     *   - drop-down fires 500-1200ms after the bot is added to the map
     *     (plus ~1.5s portal lag inside botEnterPortalDropDown)
     *   - a random-direction micro turn-around fires 1000-1500ms after the
     *     drop-down playback completes - the strict ordering matters, the turn
     *     must never overlap the drop-down packets
     * Worst case is bounded by {@link #SPAWN_CHOREOGRAPHY_MAX_MS}.
     */
    private static void playSpawnChoreography(Character fakechar) {
        long dropDelayMs = ThreadLocalRandom.current().nextLong(500, 1201);
        if (!BotHelpers.blockingSleep(dropDelayMs)) return;
        botEnterPortalDropDown(fakechar);

        // Bots spawn facing right by default, so a 50% roll to flip to left gives
        // roughly even left/right distribution without a no-op right-turn.
        if (ThreadLocalRandom.current().nextBoolean()) {
            long turnDelayMs = ThreadLocalRandom.current().nextLong(1000, 1501);
            if (!BotHelpers.blockingSleep(turnDelayMs)) return;
            // A dynamic-controlled bot owns its own stance; replaying the recorded turn on top
            // would fight its driver. Flip its facing through the engine instead. Guards the
            // conversion race too: a bot that enabled GC between here and the spawn still takes
            // the engine path, never the recorded one.
            if (soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement.isEnabled(fakechar)) {
                soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement.turnAround(fakechar);
            } else {
                microTurnAroundToLeft(fakechar);
            }
        }
    }

    private static Character setConsoleBot(Character baseChr, int botId) {
        Character onDemandBot = baseChr; // Character.getDefault(c)
        onDemandBot.setClient(getBotClient());
        onDemandBot.setName("Console");

        onDemandBot.setTemporaryId(botId);
        onDemandBot.setLevel(69);
        onDemandBot.setJob(Job.getById(420));

        return onDemandBot;
    }

    private static Character setBotStats(Character baseChr, int botId, int nameCategory) {
        Character onDemandBot = baseChr; // Character.getDefault(c)
        // Keep the channel-specific client loadCharFromDB was given: overwriting it with the
        // channel-1 client would put the bot back on channel 1 (and its ChannelServer, map
        // factory and player storage would all resolve there).
        if (onDemandBot.getClient() == null) {
            onDemandBot.setClient(getBotClient());
        }
        // Name before the job is rolled (BotDecorate runs later, after the bot is on its map), so
        // the category is passed in from createBotOn rather than read off the - not yet set - job.
        onDemandBot.setName(getRandomCharacterIGN(nameCategory));
        onDemandBot.setTemporaryId(botId);
        return onDemandBot;
    }

    /**
     * Swap a bot onto a client whose player slot belongs to it alone, so
     * {@code client.getPlayer()} still answers with that bot <em>later</em>, on whatever
     * thread the engine calls back on.
     *
     * <p>The shared per-channel client ({@link BotClientHandler#clientFor}) is right for
     * ambient bots: they only need something to route packets and read a channel from, and
     * sharing one saves a socket-less object per bot. It is wrong wherever the engine
     * dereferences {@code c.getPlayer()} from a callback that outlives the call which
     * scheduled it, and {@link BotClientBinding} cannot cover those - it holds the client
     * monitor only for the duration of an operation, while a party-quest reactor waits five
     * seconds on a {@code TimerManager} thread before running its script. By then
     * {@code getPlayer()} names whatever character happens to sit on the shared client:
     * null, or a different bot entirely.
     *
     * <p>Publishing the character here makes that permanently true instead. The client
     * reports the bot's current channel, so channel routing, map resolution and
     * {@code removeBotFromServer} all keep working as before.
     *
     * <p>Worth it only for bots that are few and whose engine interactions outlive their
     * call site - party-quest participants, not the thousands of ambient walkers.
     */
    public static void adoptPrivateClient(Character bot) {
        if (bot == null) {
            return;
        }
        int channel = BotChannelRouter.channelOf(bot);
        if (channel == BotChannelRouter.NONE) {
            return;
        }
        Client privateClient =
                new BotClient(SoloMaplingConstants.GameConstants.WORLD_SCANIA, channel);
        bot.setClient(privateClient);
        privateClient.setPlayer(bot);
        debugprint("[BotGeneration] " + bot.getName() + " moved to a private client on channel "
                + channel);
    }

    /**
     * Whether a removal must stop this character's FSM first (see {@link #removeBotFromServer}):
     * only a BotSM that is still RUNNING. Every stopper in the codebase pairs
     * {@code setRunning(false)} with {@code stopScheduledTask()}, so a false flag means the tick
     * wheel entry, the shared combat-sweep registration and the dynamic movement session are
     * already gone - re-stopping would only log a second shutdown for a stop its caller did.
     */
    static boolean removalMustStopFsm(BotSM fsm) {
        return fsm != null && fsm.getRunning();
    }

    /**
     * Retire a bot's Free Market stall from every registry that can still reach it.
     *
     * <p>{@code removeBotFromServer} never goes through the host's
     * {@code Character.closePlayerInteractions()} - that path returns the remaining stock to the
     * owner's inventory via {@code InventoryManipulator.addFromDrop(c, ...)}, which dereferences
     * {@code c.getPlayer()} and NPEs for a bot (all bots share headless clients whose player slot
     * holds some other character, if any). So the stall's world registration outlived the bot: the
     * owl search and {@code FMBot}'s shop tour both walk {@code World.activePlayerShops}, and
     * nothing ever removed this entry - the shop, its whole item list and its owner Character
     * stayed reachable for the life of the process, and its goods kept being offered although the
     * keeper was gone.
     *
     * <p>The stock is deliberately not returned to anyone: a bot's stall items are generated in
     * memory and belong to nobody's inventory, so there is nothing to hand back. The shop is simply
     * closed and unregistered, exactly like a sold-out stall (see {@code PlayerShop.botBuy}).
     */
    private static void closeBotStall(Character bot) {
        // Look the stall up through the WORLD registry, not through bot.getPlayerShop(): a stall
        // that sold out has already run owner.setPlayerShop(null) (PlayerShop.botBuy) while staying
        // registered, so the field alone would miss exactly the stalls that need retiring most.
        org.gms.net.server.world.World worldServer = bot.getWorldServer();
        org.gms.server.maps.PlayerShop shop =
                worldServer == null ? null : worldServer.getPlayerShop(bot.getId());
        if (shop != null && shop.isOwner(bot)) {
            shop.setOpen(false);
            worldServer.unregisterPlayerShop(shop);
            shop.closeShop(); // unmaps the box and clears the owner's reference
            return;
        }
        // Not a keeper: the bot was only browsing somebody else's stall.
        org.gms.server.maps.PlayerShop visited = bot.getPlayerShop();
        if (visited != null && !visited.isOwner(bot)) {
            visited.forceRemoveVisitor(bot);
        }
    }

    private static void markDisconnected(Character bot) {
        if (bot.isAwayFromWorld()) return;
        try {
            bot.setDisconnectedFromChannelWorld();
        } catch (NullPointerException failure) {
            // BeiDou sets the flag before touching the channel's away-player list.
            Client client = bot.getClient();
            if (!bot.isAwayFromWorld() || (client != null && client.getChannelServer() != null)) {
                throw failure;
            }
        }
    }

    public static void removeBotFromServer(Character fakechar) {
        markDisconnected(fakechar);
        // Stop the FSM FIRST: the BotSM owns the tick-wheel entry, the shared combat-sweep
        // registration and the dynamic movement session, and NONE of them end with the
        // character's own removal (MapleMap.removePlayer leaves the character's map and running
        // flag intact) - a removal that skipped the stop left the bot ticking as a ghost (the
        // !bot dcallmap path). Callers that already stopped the bot just skip; the running flag
        // is where the whole codebase records that stop.
        if (removalMustStopFsm(CharacterStorage.getBotById(fakechar.getId()))) {
            BotTypeManager.manuallyStopBot(fakechar);
        }
        // GM movement and travel can run without a state machine.
        BotWanderSystem.stop(fakechar);
        GCMovement.disable(fakechar);
        MovementCommands.clearMovementState(fakechar);
        // Removing the avatar from a map does not fire the event's change-map callback.
        PqActions.leaveEventInstance(fakechar);
        BotPartyCommands.detachOnDespawn(fakechar);
        // Detach pets first: they must be shown leaving while the bot is still on
        // its map. Ambient bots keep pets in memory only, so nothing is left
        // behind; companions are skipped here (their saved pets persist).
        soloMapling.ArtificialPlayer.BotPetSystem.BotPetSystem.remove(fakechar);
        soloMapling.ArtificialPlayer.BotPetSystem.BotPetSystem.onBotRemoved(fakechar.getId());
        // Detach the summon before the bot leaves the map: a stationary summon is NOT removed by
        // the host's own leave-map path, so it must be torn down here or it would linger as a ghost.
        soloMapling.ArtificialPlayer.BotSummonSystem.BotSummonSystem.remove(fakechar);
        closeBotStall(fakechar);
        MapleMap map = fakechar.getMap();
        if (map != null) map.removePlayer(fakechar);
        // Remove from the channel this bot actually lives on. Removing from a fixed channel
        // would leave a ghost entry behind on every other channel once bots are spread out.
        Client owner = fakechar.getClient();
        int channel = BotChannelRouter.channelOf(fakechar);
        World botWorld = fakechar.getWorldServer();
        if (botWorld == null) botWorld = world;
        Channel storageChannel = owner == null ? null : owner.getChannelServer();
        if (storageChannel == null || !storageChannel.removePlayer(fakechar)) {
            for (Channel candidate : botWorld.getChannels()) {
                if (candidate != storageChannel && candidate.removePlayer(fakechar)) break;
            }
        }
        botWorld.getPlayerStorage().removePlayer(fakechar.getId());
        // Paired with the noteBotAdded() in addBotToServer. Both take the channel the bot
        // actually lives on, so the counter cannot drift.
        BotChannelRouter.noteBotRemoved(channel);
        CharacterStorage.removeActiveBot(fakechar.getId());//
        // Addressed chat queues are per bot: a removed bot's queue would otherwise sit in the
        // registry (holding its last player Character references) for the life of the process.
        soloMapling.ArtificialPlayer.BotMessagingSystem.MessageQueue.getInstance()
                .forgetBot(fakechar.getId());
        // A removed bot never converts back out, so its recruit handoffs would linger in the
        // static maps forever (and a reused character id could inherit them).
        BotRecruitManager.clearHandoffs(fakechar.getId());
        // Pending invites are keyed by character id and outlive the Character they point at: without
        // this the entry keeps the inviter's Character (and, for a re-loaded companion, an invite the
        // bot can no longer answer) alive for the life of the process.
        soloMapling.ArtificialPlayer.BotPartySystem.BotPartyQueue.getInstance()
                .forgetBot(fakechar.getId());
        soloMapling.ArtificialPlayer.BotTradeSystem.BotTradeQueue.getInstance()
                .forgetBot(fakechar.getId());
        BotBuffDriver.clearBot(fakechar.getId());   // Phase 3a: release buff recast timers
        soloMapling.ArtificialPlayer.BotAttackSystem.BotAuraState.clearBot(fakechar.getId()); // release dash/disguise aura state
        BotBuffRequestHandler.clearBot(fakechar.getId());   // release chat-buff-request cooldown
        soloMapling.ArtificialPlayer.BotAttackSystem.BotEnergyCharge.clearBot(fakechar.getId()); // release energy-charge state
        soloMapling.ArtificialPlayer.BotAttackSystem.BotComboOrb.clearBot(fakechar.getId()); // release combo-orb state
        soloMapling.ArtificialPlayer.BotAttackSystem.BotFinalAttack.clearBot(fakechar.getId()); // release final-attack cooldown
        soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver.clearBot(fakechar.getId()); // release swing/ultimate cooldowns + the meso-bomb / shadow-meso / ground-mist / shadow-web timers
        GCMovement.clearBotContactState(fakechar.getId()); // release the last-attacker register (retaliate-when-hit)
        soloMapling.ArtificialPlayer.BotStatusSystem.BotDebuffApplier.clearBot(fakechar.getId()); // release debuff cooldowns
        soloMapling.ArtificialPlayer.BotMountSystem.BotMount.forget(fakechar.getId()); // release mount cooldown state
    }

    private static void addBotToServer(Character fakechar) {
        // Mark bot as present in channel world so isLoggedInWorld() gates pass.
        // Avoid setEnteredChannelWorld() — it touches PartySearch / playerAway maps
        // and deadlocks under mass parallel spawn.
        fakechar.markPresentInWorld();
        // Register on the bot's OWN channel. Pinning to channel 1 here would put every bot in
        // one channel's player storage no matter which channel its client reports.
        Client owner = fakechar.getClient();
        int channel = BotChannelRouter.channelOf(fakechar);
        if (owner != null && owner.getChannelServer() != null) {
            owner.getChannelServer().addPlayer(fakechar);
        } else {
            SoloMaplingUtilities.channel.addPlayer(fakechar);
        }
        world.getPlayerStorage().addPlayer(fakechar);
        // Capacity gate input. Counted here rather than read from PlayerStorage: the routing
        // path reads this counter on every spawn, and reading the storage instead is what
        // deadlocked startup (see BotChannelRouter.BOTS_ON_CHANNEL).
        BotChannelRouter.noteBotAdded(channel);
    }

    public static void spawnBotFm(Character fakechar, Point pt) {
        int fmMap = 910000000;
        MapleMap spawnMap = getBotClient().getChannelServer().getMapFactory().getMap(fmMap);
        fakechar.setMap(spawnMap);
        fakechar.setPosition(pt);
        fakechar.setStance(5);
        spawnMap.addPlayer(fakechar);
    }

    /*
    Creates a bot on demand. The bot is registered in channel storage synchronously
    inside createBot, so it's normally ready on the first check - the 100ms poll
    loop only kicks in as a fallback. If the bot isn't ready after 3000ms, returns null.
     */
    public static Character createBotPollReadiness(Point position, int mapId) {
        return createBotPollReadiness(position, mapId, 0);
    }

    /**
     * Same as {@link #createBotPollReadiness(Point, int)}, but pins the bot to one channel.
     *
     * <p>Content that lives on a single channel (a Monster Carnival field, an instance room) has
     * to find its bots on <em>that</em> channel: the arena reads the field's party list from its
     * own channel's storage. A bot routed to another channel by the capacity fallback would be
     * invisible to it, so a caller that knows which channel it is filling asks for it here and
     * gets {@code null} rather than a bot standing in the wrong place.
     *
     * @param channel 1-based channel id, or {@code <= 0} to let the router pick
     */
    public static Character createBotPollReadiness(Point position, int mapId, int channel) {
        MapleMap map = getMapleMapById(mapId);
        int botId = channel > 0
                ? BotGeneration.createBotOnChannel(position, map, 0, 0, 0, 0, channel)
                : BotGeneration.createBot(position, map);
        if (botId <= 0) {
            return null; // that channel is at capacity - nothing was created to wait for
        }
        for (int i = 0; i < 30; i++) { // 30 * 100ms = 3000ms max
            Character fakechar = BotHelpers.getCharFromChannelStorage(botId);
            if (fakechar != null) {
                if (i > 0) {
                    debugprint("Bot " + botId + " ready after " + (i * 100) + "ms");
                }
                return fakechar;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }

        System.err.println("Bot " + botId + " not ready after 3 seconds, skipping store");
        return null;
    }

}
