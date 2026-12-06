package soloMapling.ArtificialPlayer.BotTypes.Ellin;

import org.gms.client.Character;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.manipulator.InventoryManipulator;
import org.gms.constants.id.ItemId;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import org.gms.util.PacketCreator;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import java.awt.Point;

/**
 * Plays Ellin PQ ("Ellin Forest") with a real player leading.
 *
 * <p>Use the forest's two item-triggered reactors, reach the maze's NPC, purify weakened
 * creatures without killing them, and bring the leader the stone that opens the altar.
 */
public class EllinPQBot extends PartyQuestBot {

    /** The NPC standing in the maze whose talk warps the team out of it. */
    private static final int MAZE_NPC = 2133001;
    private static final int STONE_MAP = 930000500;
    private static final int ALTAR_MAP = 930000600;
    private static final int STONE_NPC = 2133004;
    private static final int DILUTED_POISON = 4001162;
    private static final int MAGIC_STONE = 4001163;
    private static final int MARBLES_REQUIRED = 20;
    private static final int[] POISON_LOOT = {EllinPqData.RAW_POISON, DILUTED_POISON};
    private static final int[] PURIFIER_LOOT = {ItemId.EPQ_PURIFICATION_MARBLE};
    private static final int[] STONE_LOOT = {MAGIC_STONE};

    public EllinPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "EllinPQBot";
        questName = "EllinPQ";
        // The quest's reactor scripts resolve their player through client.getPlayer() when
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
        return EllinPqData.isQuestRoom(mapId);
    }

    @Override
    protected Portal forwardPortal(int leaderMapId) {
        var map = getChr().getMap();
        return map.getId() < EllinPqData.MAZE_MAP && leaderMapId >= map.getId() + 100
                ? map.getPortal("east00") : null;
    }

    @Override
    protected int lobbyMapId() {
        return EllinPqData.RECRUIT_MAP;
    }

    @Override
    protected String questChatPool(Beat beat) {
        int mapId = getChr().getMapId();
        if (beat == Beat.START && mapId != EllinPqData.ENTRY_MAP) return null;
        if (beat != Beat.WORKING) return questName;
        return switch (mapId) {
            case EllinPqData.MAZE_MAP -> questName + ".maze";
            case EllinPqData.FROG_ROOM -> hasLiveQuestMonster() ? questName : null;
            case EllinPqData.FOREST_MAP -> blockingSpine(getChr().getMap()) != null
                    ? questName + ".forest" : null;
            default -> null;
        };
    }

    @Override
    protected int[] steppedOnLootIds() {
        return switch (getChr().getMapId()) {
            case EllinPqData.FOREST_MAP -> POISON_LOOT;
            case STONE_MAP -> STONE_LOOT;
            default -> super.steppedOnLootIds();
        };
    }

    @Override
    protected boolean wantsQuestLoot(int itemId) {
        Character bot = getChr();
        if (itemId == ItemId.EPQ_PURIFICATION_MARBLE && bot.getMapId() == EllinPqData.FROG_ROOM) {
            return PqActions.countItem(bot, itemId) == 0;
        }
        return super.wantsQuestLoot(itemId);
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        MapleMap room = bot.getMap();
        switch (room.getId()) {
            case EllinPqData.ENTRY_MAP -> waitAtDoor(bot, room, "east00");
            case 930000700 -> settleRewardRoom(MAZE_NPC);
            case EllinPqData.FOREST_MAP -> workForest(bot, room);
            case EllinPqData.MAZE_MAP -> workMaze(bot);
            case EllinPqData.FROG_ROOM -> workFrogRoom(bot, room);
            case STONE_MAP -> workStoneRoom(bot);
            case ALTAR_MAP -> {
                if (altarCleared(room)) {
                    waitAtDoor(bot, room, "out00");
                } else if (!feed(bot, 3001000, MAGIC_STONE)) {
                    PqActions.seekAndAttack(bot);
                }
            }
            case EllinPqData.LAST_ROOM -> settleExitPortal("east00");
            default -> {
                if (room.getMonsters().isEmpty()) {
                    waitAtDoor(bot, room, "east00");
                } else {
                    PqActions.seekAndAttack(bot);
                }
            }
        }
        return false;
    }

    private static void waitAtDoor(Character bot, MapleMap room, String name) {
        Portal door = room.getPortal(name);
        if (door != null) {
            PqActions.stopHunting(bot);
            PqActions.waitAtPuzzlePost(bot, GCMovement.portalApproachPoint(room, door));
        }
    }

    private static Reactor blockingSpine(MapleMap room) {
        Reactor spine = room.getReactorByName(EllinPqData.SPINE_NAME);
        return spine != null && spine.getState() < 4 ? spine : null;
    }

    private static boolean altarCleared(MapleMap room) {
        var instance = room.getEventInstance();
        return instance != null && instance.isEventCleared();
    }

    private static void workForest(Character bot, MapleMap room) {
        Reactor spine = blockingSpine(room);
        if (spine == null) {
            waitAtDoor(bot, room, "east00");
            return;
        }
        if (PqActions.feedReactor(bot, spine.getObjectId(), DILUTED_POISON)) return;
        Reactor pond = room.getReactorById(EllinPqData.POND_REACTOR);
        // The pond's artwork is below the walkable floor. Approach the offering's actual landing.
        if (pond != null && PqActions.feedReactorStep(bot, pond, EllinPqData.RAW_POISON, pond.getPosition())
                == PqActions.FeedResult.WORKING) return;
        PqActions.seekAndAttack(bot, false, POISON_LOOT);
        PqActions.loot(bot, bot.getPosition(), 1_200, POISON_LOOT);
    }

    private static boolean feed(Character bot, int reactorId, int itemId) {
        int oid = PqActions.findReactorOid(bot, reactorId);
        return oid >= 0 && PqActions.feedReactor(bot, oid, itemId);
    }

    private static void workMaze(Character bot) {
        var map = bot.getMap();
        var portals = map.getPortals();
        Point position = bot.getPosition();
        Portal cell = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (Portal portal : portals) {
            String name = portal.getName();
            if (name.length() != 4 || !name.endsWith("st") || portal.getTargetMapId() != map.getId()) continue;
            double distance = position.distanceSq(portal.getPosition());
            if (distance < nearest) {
                cell = portal;
                nearest = distance;
            }
        }
        if (cell == null || "16st".equals(cell.getName())) {
            PqActions.talkTo(bot, MAZE_NPC, 0);
            return;
        }
        // Every exit in a cell runs the same script. It may send us to the NPC cell
        // or the next cell, so walk to a reachable exit and let the script roll.
        String script = "party6_stage5" + cell.getName().substring(0, 2);
        Portal exit = null;
        nearest = Double.POSITIVE_INFINITY;
        for (Portal portal : portals) {
            if (!script.equals(portal.getScriptName()) || !portal.getPortalStatus()) continue;
            Point approach = GCMovement.portalApproachPoint(map, portal);
            double distance = position.distanceSq(approach);
            if (distance < nearest && GCMovement.canReachOnFoot(bot, approach.x, approach.y)) {
                exit = portal;
                nearest = distance;
            }
        }
        if (exit != null) PqActions.walkThroughPortal(bot, exit);
    }

    private static void workStoneRoom(Character bot) {
        if (!PqActions.needsHuntForLeader(bot, MAGIC_STONE, 1)) {
            PqActions.deliverAndWait(bot, MAGIC_STONE, STONE_NPC);
            return;
        }
        PqActions.loot(bot, bot.getPosition(), 1_200, STONE_LOOT);
        int box = PqActions.findReactorOid(bot, 3002001);
        if (box >= 0) PqActions.approachReactor(bot, box, false, true);
    }

    private static boolean needsMonsterMarbles(Character bot) {
        return PqActions.needsHuntForLeader(bot, ItemId.EPQ_MONSTER_MARBLE, MARBLES_REQUIRED);
    }

    private static void workFrogRoom(Character bot, MapleMap room) {
        if (!needsMonsterMarbles(bot)) {
            PqActions.stopPartyLoot(bot);
            PqActions.deliverAndWait(bot, ItemId.EPQ_MONSTER_MARBLE, MAZE_NPC);
            return;
        }
        int purifier = ItemId.EPQ_PURIFICATION_MARBLE;
        if (PqActions.countItem(bot, purifier) == 0) {
            PqActions.stopHunting(bot);
            if (PqActions.collectPartyQuestLoot(bot, PURIFIER_LOOT) == PqActions.LootBeat.NONE) {
                PqActions.waitNearStageNpc(bot, MAZE_NPC);
            }
            return;
        }
        var position = bot.getPosition();
        Monster target = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (Monster monster : room.getAllMonsters()) {
            if (!EllinPqData.canPurify(monster)) continue;
            double distance = position.distanceSq(monster.getPosition());
            if (distance < nearest) {
                target = monster;
                nearest = distance;
            }
        }
        if (target == null || !PqActions.walkTo(bot, target.getPosition())) return;
        target.lockMonster();
        try {
            if (bot.getMap() != room || room.getMonsterByOid(target.getObjectId()) != target
                    || !EllinPqData.canPurify(target)) return;
            var supplies = bot.getInventory(InventoryType.USE);
            supplies.lockInventory();
            try {
                if (PqActions.countItem(bot, purifier) == 0
                        || !InventoryManipulator.addById(bot.getClient(), ItemId.EPQ_MONSTER_MARBLE, (short) 1)) return;
                InventoryManipulator.removeById(bot.getClient(), InventoryType.USE, purifier, 1, true, true);
            } finally {
                supplies.unlockInventory();
            }
            room.broadcastMessage(PacketCreator.catchMonster(target.getObjectId(), purifier, (byte) 1));
            room.killMonster(target, null, false);
        } finally {
            target.unlockMonster();
        }
    }

    @Override
    protected boolean fightsOnSweep() {
        Character bot = getChr();
        MapleMap room = bot.getMap();
        return switch (room.getId()) {
            case EllinPqData.ENTRY_MAP, 930000700, EllinPqData.LAST_ROOM -> false;
            case EllinPqData.CLEARING_MAP -> room.getSpawnedMonstersOnMap() > 0;
            case EllinPqData.FOREST_MAP -> blockingSpine(room) != null;
            case EllinPqData.FROG_ROOM -> PqActions.countItem(bot, ItemId.EPQ_PURIFICATION_MARBLE) > 0
                    && needsMonsterMarbles(bot);
            case STONE_MAP -> PqActions.needsHuntForLeader(bot, MAGIC_STONE, 1);
            case ALTAR_MAP -> !altarCleared(room);
            default -> true;
        };
    }
}
