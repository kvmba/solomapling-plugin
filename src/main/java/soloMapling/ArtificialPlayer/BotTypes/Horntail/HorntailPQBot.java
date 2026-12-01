package soloMapling.ArtificialPlayer.BotTypes.Horntail;

import org.gms.client.Character;
import org.gms.server.maps.Portal;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

/**
 * Plays Horntail PQ ("Cave of Trial") with a real player leading.
 *
 * <p>Feed each cave's crystal to its seal, then deliver the crystals sent back to Aura.
 * The leader opens the return portal with a red key and chooses the final branch.
 */
public class HorntailPQBot extends PartyQuestBot {

    private static final int RED_KEY = 4001092;
    private static final int BLUE_KEY = 4001093;
    private static final int DARK_KEY_BOX = 2402006;
    private static final int[] RED_LOOT = {RED_KEY};
    private static final int[] SIDE_KEYS = {RED_KEY, BLUE_KEY};
    private static final int[] ENTRANCE_KEYS = new int[HorntailPqData.KEY_COUNT];
    private static final int[][] CAVE_KEY_LOOT = new int[HorntailPqData.KEY_COUNT][1];

    static {
        for (int i = 0; i < CAVE_KEY_LOOT.length; i++) {
            int key = HorntailPqData.keyForRoom(i);
            ENTRANCE_KEYS[i] = key;
            CAVE_KEY_LOOT[i][0] = key;
        }
    }

    public HorntailPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "HorntailPQBot";
        questName = "HorntailPQ";
        // The rooms' reactor scripts resolve their player through client.getPlayer() when
        // they run, so this bot needs a client of its own rather than the shared one.
        BotGeneration.adoptPrivateClient(character);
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
        return HorntailPqData.isQuestRoom(mapId) || mapId == HorntailPqData.REWARD_MAP;
    }

    @Override
    protected Portal forwardPortal(int leaderMapId) {
        var map = getChr().getMap();
        int here = map.getId();
        if (here < HorntailPqData.LAST_ROOM && leaderMapId > here && leaderMapId <= HorntailPqData.LAST_ROOM
                || here > HorntailPqData.ENTRY_MAP && here <= HorntailPqData.LAST_ROOM
                        && leaderMapId == HorntailPqData.ENTRY_MAP
                        && PqActions.readEimString(getChr(), "5stageclear") != null) {
            return map.getPortal("in00");
        }
        return null;
    }

    @Override
    protected int lobbyMapId() {
        return HorntailPqData.RECRUIT_MAP;
    }

    @Override
    protected String questChatPool(Beat beat) {
        int room = getChr().getMapId();
        if (beat == Beat.START && room != HorntailPqData.ENTRY_MAP) return null;
        if (beat == Beat.WORKING && (room > HorntailPqData.LAST_ROOM || !hasLiveQuestMonster())) return null;
        return questName;
    }

    @Override
    protected boolean fightsOnSweep() {
        int mapId = getChr().getMapId();
        if (mapId == HorntailPqData.REWARD_MAP) return false;
        if (mapId == HorntailPqData.LIGHT_ROOM || mapId == HorntailPqData.DARK_ROOM) {
            return needsSideKeys();
        }
        return mapId != HorntailPqData.LAST_ROOM || PqActions.needsHuntForLeader(getChr(), RED_KEY, 1);
    }

    private boolean needsSideKeys() {
        return PqActions.needsHuntForLeader(getChr(), RED_KEY, 1)
                || PqActions.needsHuntForLeader(getChr(), BLUE_KEY, 6);
    }

    @Override
    protected int[] steppedOnLootIds() {
        int room = getChr().getMapId();
        return switch (room) {
            case HorntailPqData.ENTRY_MAP -> ENTRANCE_KEYS;
            case HorntailPqData.LAST_ROOM -> RED_LOOT;
            case HorntailPqData.LIGHT_ROOM, HorntailPqData.DARK_ROOM -> SIDE_KEYS;
            default -> {
                int index = HorntailPqData.roomIndexOf(room);
                yield index >= 0 ? CAVE_KEY_LOOT[index] : super.steppedOnLootIds();
            }
        };
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        switch (bot.getMapId()) {
            case HorntailPqData.ENTRY_MAP -> workEntrance(bot);
            case HorntailPqData.LAST_ROOM -> workRedKey(bot);
            case HorntailPqData.LIGHT_ROOM, HorntailPqData.DARK_ROOM -> workSideKeys(bot);
            case HorntailPqData.REWARD_MAP -> settleRewardRoom(HorntailPqData.REWARD_NPC);
            case HorntailPqData.FORK_ROOM -> PqActions.waitNearStageNpc(bot, HorntailPqData.REWARD_NPC);
            default -> workSeal(bot);
        }
        return false;
    }

    private static void workEntrance(Character bot) {
        // The seals send key drops back here. Keep the first key with its holder until the
        // leader returns: the entrance portal won't let whoever holds that key into the caves.
        if (PqActions.collectPartyQuestLoot(bot, ENTRANCE_KEYS) != PqActions.LootBeat.NONE) return;
        int first = PqActions.readEimString(bot, "5stageclear") == null ? 1 : 0;
        for (int i = first; i < ENTRANCE_KEYS.length; i++) {
            PqActions.recoverUngatheredHandoffs(bot, ENTRANCE_KEYS[i]);
            PqActions.handItemsToLeader(bot, ENTRANCE_KEYS[i]);
        }
    }

    private static void workSeal(Character bot) {
        int index = HorntailPqData.roomIndexOf(bot.getMapId());
        if (index <= 0 || PqActions.readEimString(bot, index + "stageclear") != null) return;
        var seal = bot.getMap().getReactorByName("passKey" + index);
        if (seal == null || !PqActions.feedReactor(bot, seal.getObjectId(), HorntailPqData.keyForRoom(index))) {
            PqActions.approachRoomLoot(bot, CAVE_KEY_LOOT[index]);
        }
    }

    private static void workRedKey(Character bot) {
        if (PqActions.countItem(bot, RED_KEY) > 0) {
            PqActions.handItemsToLeader(bot, RED_KEY);
        } else {
            PqActions.approachRoomLoot(bot, RED_LOOT);
            PqActions.recoverUngatheredHandoffs(bot, RED_KEY);
        }
    }

    private void workSideKeys(Character bot) {
        if (!needsSideKeys()) {
            PqActions.armReactorBeat(bot, -1);
            for (int key : SIDE_KEYS) {
                PqActions.deliverAndWait(bot, key, HorntailPqData.AURA);
            }
        } else if (bot.getMapId() == HorntailPqData.DARK_ROOM) {
            PqActions.armReactorBeat(bot, -1);
            if (PqActions.collectPartyQuestLoot(bot, SIDE_KEYS) == PqActions.LootBeat.NONE) {
                PqActions.workActiveReactors(bot, DARK_KEY_BOX);
            }
        } else {
            PqActions.approachRoomLoot(bot, SIDE_KEYS);
        }
    }
}
