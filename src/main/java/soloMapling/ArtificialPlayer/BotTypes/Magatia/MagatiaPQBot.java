package soloMapling.ArtificialPlayer.BotTypes.Magatia;

import org.gms.client.Character;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

/**
 * Plays Magatia PQ ("Romeo and Juliet") with a real player leading.
 *
 * <p>Seven stages that change character as they go, so the bot reads the quest's own stage
 * flags to know which one it is in rather than assuming from the room - several rooms share
 * a stage, and the sub-rooms off {@code 926110200} belong to the same one.
 *
 * <p>The stage-6 combination is the part worth reading: the quest publishes each slot's answer
 * as its own property, so the bot fetches them instead of trying arrangements. The escort at
 * the end is driven by talking to Yulete and then surviving what follows, and the talking is
 * the leader's - a bot cannot start a conversation that decides the run's outcome.
 *
 * <p>Both versions run the same mechanics in parallel map ranges (Alcadno {@code 92611xxxx},
 * Zenumist {@code 92610xxxx}) and recruit in different towns, so the bot is spawned in and
 * works out of whichever lobby it was placed in.
 */
public class MagatiaPQBot extends PartyQuestBot {

    private static final int[][] DOCUMENT_LOOT = {{4001134}, {4001135}};
    private static final int[] DOCUMENT_BOXES = {2612002, 2612001};
    private static final int[] BEAKER_LOOT = {4001132};
    // The host runs the completion hook on the hit from state 6 to 7.
    private static final int LAST_BEAKER_FILL_STATE = 6;
    private static final int[] DOOR_LOOT = {4001133};
    private static final int REWARD_NPC = 2112018;
    private static final int BOSS_TURN_IN_NPC = 2112005;

    /**
     * The town this bot was recruited from, captured at construction (it is built while standing
     * in its lobby). Returned to when a run ends, so an Alcadno bot goes back to Alcadno and a
     * Zenumist one to Zenumist rather than both piling into one town.
     */
    private final int lobbyMap;

    private final MagatiaLane lane = new MagatiaLane();

    public MagatiaPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "MagatiaPQBot";
        questName = "MagatiaPQ";
        // The stage scripts resolve their speaker through client.getPlayer() when they run,
        // and the escort reads its own properties, so this bot needs its own client.
        BotGeneration.adoptPrivateClient(character);
        this.lobbyMap = character.getMapId() == MagatiaPqData.RECRUIT_MAP_Z
                ? MagatiaPqData.RECRUIT_MAP_Z
                : MagatiaPqData.RECRUIT_MAP_A;
    }

    @Override
    public void updateState() {
        super.updateState();
        if (checkIfNotRunningOrPaused()) {
            return;
        }
        tickPartyQuest();
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return MagatiaPqData.isQuestRoom(mapId) || mapId == 926110700 || mapId == 926100700;
    }

    @Override
    protected boolean isFollowingLeader() {
        int room = getChr().getMapId() % 10_000;
        return room != 201 && room != 202 && (room < 301 || room > 304);
    }

    @Override
    protected Portal forwardPortal(int leaderMapId) {
        var map = getChr().getMap();
        int here = map.getId();
        if (here / 10_000 != leaderMapId / 10_000) {
            return null; // the Alcadno and Zenumist maps are separate runs
        }
        int room = here % 10_000;
        int leaderRoom = leaderMapId % 10_000;
        // The four puzzle entrances are exclusive slots. Let the room scripts assign them;
        // following the leader's slot would try a door that's already taken.
        String door = switch (room) {
            case 0, 1, 100, 400 -> leaderRoom > room ? "pt00" : null;
            case 200 -> leaderRoom >= 203 ? "pt00" : null;
            case 203 -> leaderRoom >= 300 ? "out00" : null;
            default -> null;
        };
        return door == null ? null : map.getPortal(door);
    }

    @Override
    protected void releaseRoomState() {
        super.releaseRoomState();
        lane.reset();
    }

    @Override
    protected int lobbyMapId() {
        return lobbyMap;
    }

    @Override
    protected String questChatPool(Beat beat) {
        Character bot = getChr();
        int room = bot.getMapId() % 10_000;
        if (beat == Beat.START && room > 1) return null;
        if (beat != Beat.WORKING) return questName;
        return switch (room) {
            case 100 -> collectionRoomCleared() ? null : questName + ".beakers";
            case 200 -> collectionRoomCleared() ? null : questName;
            case 300, 301, 302, 303, 304 -> questName + ".lanes";
            default -> null;
        };
    }

    @Override
    protected boolean fightsOnSweep() {
        var instance = getChr().getEventInstance();
        int room = getChr().getMapId() % 10_000;
        return room < 600 && (instance == null || !instance.isEventCleared())
                && !collectionRoomCleared() && (room != 200 || !carryingDocumentsForLeader());
    }

    @Override
    protected int[] steppedOnLootIds() {
        return switch (getChr().getMapId() % 10_000) {
            case 100 -> BEAKER_LOOT;
            case 200 -> carryingDocumentsForLeader() ? super.steppedOnLootIds() : MagatiaPqData.QUEST_ITEMS;
            case 1, 201, 202, 203 -> MagatiaPqData.QUEST_ITEMS;
            default -> super.steppedOnLootIds();
        };
    }

    private boolean collectionRoomCleared() {
        Character bot = getChr();
        return switch (bot.getMapId()) {
            case MagatiaPqData.BEAKER_ROOM_A, MagatiaPqData.BEAKER_ROOM_Z ->
                    PqActions.readEimInt(bot, "statusStg3", 0) == 3;
            case MagatiaPqData.DOCUMENT_ROOM_A, MagatiaPqData.DOCUMENT_ROOM_Z ->
                    PqActions.readEimInt(bot, "statusStg4", 0) == 1 || documentsReady();
            default -> false;
        };
    }

    private boolean documentsReady() {
        return !needsDocument(getChr(), 0) && !needsDocument(getChr(), 1);
    }

    private static boolean needsDocument(Character bot, int side) {
        return PqActions.needsHuntForLeader(bot, DOCUMENT_LOOT[side][0], 1);
    }

    private boolean carryingDocumentsForLeader() {
        Character bot = getChr();
        int letter = bot.getMapId() == MagatiaPqData.DOCUMENT_ROOM_A
                ? MagatiaPqData.ROMEO_LETTER : MagatiaPqData.JULIET_LETTER;
        return PqActions.countItem(bot, DOCUMENT_LOOT[0][0]) > 0 || PqActions.countItem(bot, DOCUMENT_LOOT[1][0]) > 0
                || (PqActions.readEimInt(bot, MagatiaPqData.LETTER_DELIVERED, 0) == 0
                        && PqActions.countItem(bot, letter) > 0);
    }

    private void deliverDocuments() {
        Character bot = getChr();
        int npc = bot.getMapId() == MagatiaPqData.DOCUMENT_ROOM_A ? 2112005 : 2112006;
        for (int[] document : DOCUMENT_LOOT) {
            PqActions.deliverAndWait(bot, document[0], npc);
        }
        if (PqActions.readEimInt(bot, MagatiaPqData.LETTER_DELIVERED, 0) == 0) {
            int letter = bot.getMapId() == MagatiaPqData.DOCUMENT_ROOM_A
                    ? MagatiaPqData.ROMEO_LETTER : MagatiaPqData.JULIET_LETTER;
            PqActions.deliverAndWait(bot, letter, npc);
        }
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        int room = bot.getMapId() % 10_000;
        if (room == 600) {
            settleRewardRoom(REWARD_NPC);
            return false;
        }
        if (room == 700) {
            settleExitPortal("out00");
            return false;
        }
        var instance = bot.getEventInstance();
        if (instance != null && instance.isEventCleared()) {
            if (room == 500) {
                int npc = bot.getMapId() == 926110500 ? 2112011 : 2112001;
                if (hasPlayerInRunRoom(bot.getMapId() + 100)) {
                    PqActions.talkTo(bot, npc, 1, 0);
                } else {
                    PqActions.waitNearStageNpc(bot, npc);
                }
                return false;
            }
            if (room == 401) {
                // The boss summons Juliet/Romeo here after the fight. The success path
                // takes two confirmations; the failed escort needs only the first.
                int npc = lobbyMap == MagatiaPqData.RECRUIT_MAP_A ? BOSS_TURN_IN_NPC : 2112006;
                if (hasPlayerInRunRoom(bot.getMapId() + 99) || hasPlayerInRunRoom(bot.getMapId() + 199)) {
                    if (PqActions.readEimInt(bot, MagatiaPqData.ESCORT_FAIL, 0) == 1) {
                        PqActions.talkTo(bot, npc, 0);
                    } else {
                        PqActions.talkTo(bot, npc, 0, 0);
                    }
                } else {
                    PqActions.waitNearStageNpc(bot, npc);
                }
                return false;
            }
        }
        switch (room) {
            case 0 -> {
                PqActions.waitNearStageNpc(bot, townNpc());
                return false;
            }
            case 200 -> {
                workDocumentRoom(bot);
                return false;
            }
            case 201, 202 -> {
                workDocumentSideRoom(bot, room - 201);
                return false;
            }
            case 300 -> {
                takeFreeLane(bot);
                return false;
            }
            case 301, 302, 303, 304 -> {
                if (lane.climb(bot)) requestTickWithin(0);
                return false;
            }
            default -> { }
        }
        if (collectionRoomCleared()) {
            PqActions.stopHunting(bot);
            PqActions.waitNearStageNpc(bot,
                    bot.getMapId() == MagatiaPqData.BEAKER_ROOM_A ? 2112003 : 2112004);
            return false;
        }

        if (room == 100) {
            fillBeakers(bot);
        } else {
            fightAndLoot(bot);
        }
        return false;
    }

    private int townNpc() {
        return lobbyMap == MagatiaPqData.RECRUIT_MAP_A ? 2112003 : 2112004;
    }

    private static void fillBeakers(Character bot) {
        Reactor beaker = null;
        for (Reactor reactor : bot.getMap().getAllReactors()) {
            if (reactor.getId() == 2618000 && reactor.isAlive() && reactor.getState() <= LAST_BEAKER_FILL_STATE
                    && (beaker == null || reactor.getState() > beaker.getState())) {
                beaker = reactor;
            }
        }
        if (beaker != null && PqActions.feedReactor(bot, beaker.getObjectId(), BEAKER_LOOT[0])) return;
        PqActions.seekAndAttack(bot, false, BEAKER_LOOT);
        PqActions.loot(bot, bot.getPosition(), 1_200, BEAKER_LOOT);
    }

    private static void takeFreeLane(Character bot) {
        int occupied = PqActions.readEimInt(bot, "statusStg5", 0);
        for (int slot = 0; slot < MagatiaPqData.STAGE_6_SLOTS; slot++) {
            if ((occupied & (1 << slot)) == 0) {
                Portal door = bot.getMap().getPortal("pt0" + slot);
                if (door == null || !door.getPortalStatus()) continue;
                var approach = GCMovement.portalApproachPoint(bot.getMap(), door);
                if (!GCMovement.canPathTo(bot, approach.x, approach.y)) continue;
                PqActions.walkThroughPortal(bot, door);
                return; // the game's own entrance script reserves the slot
            }
        }
    }

    private void workDocumentRoom(Character bot) {
        if (carryingDocumentsForLeader() || collectionRoomCleared()) {
            deliverDocuments();
            return;
        }
        var map = getChr().getMap();
        var instance = bot.getEventInstance();
        String gatePrefix = map.getId() == MagatiaPqData.DOCUMENT_ROOM_A ? "jnr3_out" : "rnj3_out";
        if (instance != null) {
            var team = instance.getPlayers();
            for (int side = 0; side < DOCUMENT_LOOT.length; side++) {
                if (!needsDocument(bot, side)) continue;
                int destination = map.getId() + side + 1;
                if (team.stream().anyMatch(member -> member.getMapId() == destination && member.isAlive())) continue;
                var gate = map.getReactorByName(gatePrefix + (side + 1));
                if (gate == null) continue;
                if (gate.getState() == 1) {
                    PqActions.walkThroughPortal(bot, map.getPortal("in0" + side));
                    return;
                }
                if (PqActions.feedReactor(bot, gate.getObjectId(), DOOR_LOOT[0])) return;
            }
        }
        fightAndLoot(bot);
    }

    private static void workDocumentSideRoom(Character bot, int side) {
        if (PqActions.resumePortalWalk(bot)) return;
        PqActions.armReactorBeat(bot, -1);
        if (PqActions.readEimInt(bot, "statusStg4", 0) != 1 && needsDocument(bot, side)) {
            if (PqActions.collectReactorLoot(bot, DOCUMENT_LOOT[side]) != PqActions.LootBeat.NONE
                    || PqActions.workActiveReactors(bot, DOCUMENT_BOXES[side])) return;
        }
        PqActions.walkThroughPortal(bot, bot.getMap().getPortal("out00"));
    }

    private static void fightAndLoot(Character bot) {
        if (!bot.getMap().getMonsters().isEmpty()) {
            PqActions.seekAndAttack(bot);
        }
        PqActions.loot(bot, bot.getPosition(), 2_000, MagatiaPqData.QUEST_ITEMS);
    }
}
