package soloMapling.ArtificialPlayer.BotTypes.Zakum;

import org.gms.client.Character;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

/**
 * Plays Zakum PQ with a real player leading.
 *
 * <p>Explore the key rooms, bring the keys together to open the ore chest, and carry
 * the ore back to Aura for the leader's turn-in.
 */
public class ZakumPQBot extends PartyQuestBot {

    private static final int[] ORE_LOOT = {ZakumPqData.FIRE_ORE};
    private static final int[] KEY_LOOT = {ZakumPqData.MINE_KEY};
    private static final int AURA = 2032002;

    private EventInstanceManager mine;
    private MapleMap chestRoom;
    private int searchedRooms;

    public ZakumPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "ZakumPQBot";
        questName = "ZakumPQ";
        // The crates' state changes are read through the reactor API, which resolves its
        // player via client.getPlayer(), so this bot needs a client of its own.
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
        return ZakumPqData.isQuestRoom(mapId);
    }

    @Override
    protected int lobbyMapId() {
        return ZakumPqData.RECRUIT_MAP;
    }

    @Override
    protected boolean isFollowingLeader() {
        return false; // the mine work owns the side-room trips and the return to Aura
    }

    @Override
    protected void releaseRoomState() {
        super.releaseRoomState();
        mine = null;
        chestRoom = null;
        searchedRooms = 0;
    }

    @Override
    protected String questChatPool(Beat beat) {
        if (beat == Beat.START && getChr().getMapId() != ZakumPqData.ENTRY_MAP) return null;
        if (beat == Beat.WORKING && !needsOre()) return null;
        return questName;
    }

    @Override
    protected int[] steppedOnLootIds() {
        return ORE_LOOT;
    }

    @Override
    protected boolean fightsOnSweep() {
        return needsOre();
    }

    private boolean needsOre() {
        return PqActions.needsHuntForLeader(getChr(), ZakumPqData.FIRE_ORE, 1);
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        if (PqActions.resumePortalWalk(bot)) return false;
        PqActions.armReactorBeat(bot, -1);
        var room = bot.getMap();
        int mapId = room.getId();
        var instance = room.getEventInstance();
        if (mine != instance) {
            mine = instance;
            chestRoom = null;
            searchedRooms = 0;
        }
        if ((mine != null && mine.isEventCleared()) || !needsOre()) {
            deliverOre(bot);
            return false;
        }
        int chest = PqActions.findReactorOid(bot, ZakumPqData.ORE_CHEST);
        if (chest >= 0 && PqActions.feedReactor(bot, chest, ZakumPqData.MINE_KEY)) return false;

        switch (PqActions.collectPartyQuestLoot(bot, ORE_LOOT)) {
            case PICKED_UP -> {
                deliverOre(bot);
                return false;
            }
            case COLLECTING -> { return false; }
            case NONE -> { }
        }
        if (mine == null) return false;
        if (chestRoom == null) chestRoom = mine.getMapInstance(ZakumPqData.ORE_ROOM);
        var oreChest = chestRoom.getReactorById(ZakumPqData.ORE_CHEST);
        boolean chestOpened = oreChest != null && oreChest.getState() != 0;
        if (chestOpened || !PqActions.needsHuntForLeader(bot, ZakumPqData.MINE_KEY,
                ZakumPqData.KEYS_REQUIRED, chestRoom) || !searchKeyRooms(bot)) {
            if (mapId != ZakumPqData.ORE_ROOM) {
                walkMine(bot, ZakumPqData.ORE_ROUTE);
            } else if (!chestOpened) {
                PqActions.recoverUngatheredHandoffs(bot, ZakumPqData.MINE_KEY);
                PqActions.handItemsToLeader(bot, ZakumPqData.MINE_KEY);
            }
        }
        return false;
    }

    private static void deliverOre(Character bot) {
        if (bot.getMapId() == ZakumPqData.ENTRY_MAP) {
            PqActions.deliverAndWait(bot, ZakumPqData.FIRE_ORE, AURA);
        } else {
            walkMine(bot, null);
        }
    }

    private boolean searchKeyRooms(Character bot) {
        if (PqActions.collectPartyQuestLoot(bot, KEY_LOOT) != PqActions.LootBeat.NONE) return true;
        int[][] routes = ZakumPqData.KEY_ROUTES;
        // Start at different rooms so bots do not all work the same first box.
        int start = Math.floorMod(bot.getId(), routes.length);
        for (int offset = 0; offset < routes.length; offset++) {
            int index = (start + offset) % routes.length;
            int bit = 1 << index;
            if ((searchedRooms & bit) != 0) continue;
            int[] route = routes[index];
            if (bot.getMapId() != route[route.length - 1]) {
                walkMine(bot, route);
                return true;
            }
            if (PqActions.workActiveReactors(bot, ZakumPqData.KEY_CRATES)) return true;
            searchedRooms |= bit;
        }
        return false;
    }

    private static void walkMine(Character bot, int[] route) {
        var room = bot.getMap();
        int next = ZakumPqData.nextMineRoom(room.getId(), route);
        for (var portal : room.getPortals()) {
            if (portal.getTargetMapId() == next && portal.getPortalStatus()) {
                PqActions.walkThroughPortal(bot, portal);
                return;
            }
        }
    }
}
