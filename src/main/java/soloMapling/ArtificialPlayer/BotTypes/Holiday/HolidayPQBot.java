package soloMapling.ArtificialPlayer.BotTypes.Holiday;

import org.gms.client.Character;
import soloMapling.ArtificialPlayer.BotCommandsPack.WarpCommands;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

/** Defends and feeds the snowman while the human leader handles the Holiday PQ coordinator. */
public final class HolidayPQBot extends PartyQuestBot {
    public static final int EASY_LOBBY = 889100000;
    public static final int NORMAL_LOBBY = 889100010;
    public static final int HARD_LOBBY = 889100020;
    public static final int SNOW_VIGOR = 4032094;
    public static final int FAKE_SNOW_VIGOR = 4032095;
    public static final String SNOWMAN_COLLECTOR = "snowmanCollector";

    private static final int COORDINATOR_NPC = 9105004;
    private static final int FULL_SNOWMAN_LEVEL = 5;
    private static final int[] SNOW_VIGOR_LOOT = {SNOW_VIGOR};
    private static final int[] NO_LOOT = {};

    private enum Phase { OUTSIDE_RUN, WAITING, DEFENDING, BOSS, CLEARED }

    private final int lobbyMap;

    public HolidayPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "HolidayPQBot";
        // Each difficulty has a lobby, a fight room and an exit in the same ten-map block.
        int originLobby = character.getMapId() / 10 * 10;
        lobbyMap = originLobby == NORMAL_LOBBY || originLobby == HARD_LOBBY ? originLobby : EASY_LOBBY;
        questName = "HolidayPQ_" + (1 + (lobbyMap - EASY_LOBBY) / 10);
        BotGeneration.adoptPrivateClient(character);
    }

    @Override
    public void updateState() {
        super.updateState();
        if (!checkIfNotRunningOrPaused()) {
            tickPartyQuest();
        }
    }

    @Override
    protected int lobbyMapId() {
        return lobbyMap;
    }

    public static boolean isDefenseRoom(int mapId) {
        return mapId == EASY_LOBBY + 1 || mapId == NORMAL_LOBBY + 1 || mapId == HARD_LOBBY + 1;
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return mapId == lobbyMap + 1;
    }

    private boolean shouldWaitForParty() {
        Character leader = partyLeader();
        if (leader != null && leader.getMap() != getChr().getMap()) {
            // A quick leader can cross both maps between two bot ticks.
            int destination = leader.getMapId();
            if (destination == lobbyMap + 2 || destination == lobbyMap) return false;
        }
        return hasPlayerInRun();
    }

    @Override
    protected boolean exitClearedRunIfReady() {
        if (shouldWaitForParty()) return false;

        // NPC 9105005 warps to the public exit. The event's changedMap unregisters each arrival.
        Character bot = getChr();
        var exit = WarpCommands.mapForBot(bot, lobbyMap + 2);
        GCMovement.changeMap(bot, exit, exit.getPortal(0));
        return true;
    }

    @Override
    protected void tickLobby(Character bot) {
        if (bot.getMapId() != lobbyMap + 2) {
            super.tickLobby(bot);
            return;
        }
        var portal = bot.getMap().getPortal("st01");
        if (shouldWaitForParty()) {
            PqActions.waitAtPuzzlePost(bot, portal.getPosition());
        } else {
            PqActions.walkThroughPortal(bot, portal);
        }
    }

    @Override
    protected void combatSweep(Character bot) {
        // Keep defending in reach, but don't chase a monster off the post before the drop tick.
        if (phase() == Phase.DEFENDING && PqActions.countItem(bot, SNOW_VIGOR) > 0) {
            PqActions.attack(bot);
        } else {
            super.combatSweep(bot);
        }
    }

    @Override
    protected boolean fightsOnSweep() {
        Phase phase = phase();
        return phase == Phase.DEFENDING || phase == Phase.BOSS;
    }

    @Override
    protected int[] steppedOnLootIds() {
        return phase() == Phase.DEFENDING && PqActions.countItem(getChr(), SNOW_VIGOR) == 0
                ? SNOW_VIGOR_LOOT : NO_LOOT;
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        Phase phase = phase();
        if (phase == Phase.DEFENDING) {
            workSnowVigor(bot);
            return false;
        }

        PqActions.stopPartyLoot(bot);
        PqActions.stopObsoleteReactorFeed(bot, bot.getMap(), NO_LOOT);
        switch (phase) {
            case OUTSIDE_RUN -> returnToLobby("outside the Holiday PQ instance");
            case WAITING, CLEARED -> {
                PqActions.stopHunting(bot);
                PqActions.waitNearStageNpc(bot, COORDINATOR_NPC);
            }
            default -> { } // The shared combat sweep fights Scrooge.
        }
        return false;
    }

    private Phase phase() {
        var instance = getChr().getEventInstance();
        if (instance == null) {
            return Phase.OUTSIDE_RUN;
        }
        if (instance.isEventCleared()) {
            return Phase.CLEARED;
        }
        return switch (instance.getIntProperty("statusStg1")) {
            case 0 -> instance.getIntProperty("snowmanLevel") < FULL_SNOWMAN_LEVEL ? Phase.DEFENDING : Phase.WAITING;
            case 1 -> Phase.BOSS;
            default -> Phase.WAITING;
        };
    }

    private static void workSnowVigor(Character bot) {
        if (PqActions.countItem(bot, SNOW_VIGOR) == 0) {
            PqActions.approachRoomLoot(bot, SNOW_VIGOR_LOOT);
            return;
        }
        PqActions.stopPartyLoot(bot);
        var collector = bot.getMap().getReactorByName(SNOWMAN_COLLECTOR);
        if (collector == null || PqActions.reactorApproachDeferred(bot, collector.getObjectId())) {
            return;
        }
        var result = PqActions.feedReactorStep(bot, collector, SNOW_VIGOR, collector.getPosition());
        if (result == PqActions.FeedResult.STUCK) {
            PqActions.deferReactorApproach(bot, collector.getObjectId());
        }
    }
}
