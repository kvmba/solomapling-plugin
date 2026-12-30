package soloMapling.ArtificialPlayer.BotTypes.Pirate;

import org.gms.client.Character;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.manipulator.InventoryManipulator;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotHelpers;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;
import soloMapling.ArtificialPlayer.PartyQuest.PqStageChat;
import soloMapling.Environment.BotMessages;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Plays Pirate PQ ("Lord Pirate") with a real player leading.
 *
 * <p>The medal room has three leader turn-ins. In the other rooms the bot fights, breaks
 * ordinary boxes in grind mode, or closes the spawn doors with keys.
 *
 * <p>Which room the party is in is taken from the map, which is also what the quest itself
 * keys on - it bumps its {@code curStage} as the leader walks into each room, so the map is
 * the leading signal rather than a flag that follows it.
 */
public class PiratePQBot extends PartyQuestBot {

    private static final int MEDALS_PER_ROUND = 20;
    private static final int STAGE_NPC = 2094002;
    private static final String CHEST_KEY_HOLDER = "solomapling.pirate.chestKeyHolder";
    private static final int[] DOOR_KEY_LOOT = {PiratePqData.DOOR_KEY};
    private static final int[][] MEDAL_LOOT_BY_ROUND = {{4001120}, {4001121}, {4001122}};
    private static final int MEDAL_CHAT_VARIANTS = 40;
    private static final int FINAL_MEDAL_CHAT_VARIANTS = 20;
    private EventInstanceManager keyRun;
    // The combat sweep can stand down without scanning the room's reactors every 250 ms.
    private volatile MapleMap waitingAtExit;

    public PiratePQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "PiratePQBot";
        questName = "PiratePQ";
        // The quest's box scripts resolve their player through client.getPlayer() when they
        // run, so this bot needs a client of its own rather than the shared per-channel one.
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
        return mapId >= PiratePqData.ENTRY_MAP && mapId <= PiratePqData.REWARD_MAP
                || mapId == PiratePqData.EXIT_MAP;
    }

    @Override
    protected Portal forwardPortal(int leaderMapId) {
        var map = getChr().getMap();
        int room = map.getId();
        int stage = room - room % 100;
        if (leaderMapId < stage + 100 || stage >= PiratePqData.STAGE_5) {
            return null;
        }
        // The alternate in01 script resets the side room's monsters; don't trail a leader into it.
        return map.getPortal(exitName(room));
    }

    private static String exitName(int room) {
        return room % 100 == 0 ? "next00" : "out00";
    }

    @Override
    protected int lobbyMapId() {
        return PiratePqData.RECRUIT_MAP;
    }

    @Override
    protected String questChatPool(Beat beat) {
        Character bot = getChr();
        int room = bot.getMapId();
        if (beat == Beat.START && room != PiratePqData.ENTRY_MAP) return null;
        if (beat != Beat.WORKING) return questName;
        return switch (room) {
            case PiratePqData.STAGE_1 -> steppedOnLootIds().length == 0 ? null : questName;
            case PiratePqData.STAGE_4 -> bot.getMap() == waitingAtExit ? null : questName + ".keys";
            case PiratePqData.STAGE_5 -> !waitingForWuYang(bot) && hasLiveQuestMonster() ? questName + ".boss" : null;
            default -> null;
        };
    }

    @Override
    protected boolean fightsOnSweep(int[] lootIds) {
        Character bot = getChr();
        int mapId = bot.getMapId();
        if (bot.getMap() == waitingAtExit || mapId == PiratePqData.REWARD_MAP
                || mapId == PiratePqData.EXIT_MAP || waitingForWuYang(bot)) {
            return false;
        }
        if (mapId != PiratePqData.STAGE_1) {
            return mapId == PiratePqData.STAGE_4 ? lootIds == DOOR_KEY_LOOT : lootIds.length == 0;
        }
        // Each round has its own cached array. Never use the new round's quota to
        // authorize a beat that was already aimed at the previous round's medal.
        return lootIds.length > 0 && lootIds == steppedOnLootIds()
                && PqActions.needsHuntForLeader(bot, lootIds[0], MEDALS_PER_ROUND);
    }

    @Override
    protected int[] steppedOnLootIds() {
        if (getChr().getMapId() == PiratePqData.STAGE_4) return DOOR_KEY_LOOT;
        if (getChr().getMapId() == PiratePqData.STAGE_1) {
            int round = PqActions.readEimInt(getChr(), "stage2", -1);
            if (isMedalRound(round)) return MEDAL_LOOT_BY_ROUND[round];
        }
        return super.steppedOnLootIds();
    }

    private static boolean isMedalRound(int round) {
        return round >= 0 && round < MEDAL_LOOT_BY_ROUND.length;
    }

    public static void announceMedalPickup(Character bot, MapleMap room, int itemId) {
        int round = PqActions.readEimInt(bot, "stage2", -1);
        if (!isMedalRound(round) || MEDAL_LOOT_BY_ROUND[round][0] != itemId || bot.getMap() != room) return;
        int remaining = PqActions.remainingForLeader(bot, itemId, MEDALS_PER_ROUND, room);
        // The leader can turn in this round while we count the party's medals.
        if (remaining < 0 || bot.getMap() != room || PqActions.readEimInt(bot, "stage2", -1) != round) return;
        // Pets can keep picking up surplus medals after the party stops hunting.
        if (remaining == 0 && !PqStageChat.claimRoomLine(bot, "pirate.medals", Integer.toString(round))) return;

        boolean close = remaining <= 5;
        String beat = remaining == 0 ? "done" : close ? "close" : "remaining";
        int variants = close ? FINAL_MEDAL_CHAT_VARIANTS : MEDAL_CHAT_VARIANTS;
        int variant = ThreadLocalRandom.current().nextInt(1, variants + 1);
        String line = BotMessages.getOr("pq.collection.pirate." + beat + "." + variant, "",
                remaining, MEDALS_PER_ROUND - remaining);
        if (!line.isBlank()) SocialCommands.BotFullChat(bot, room, line);
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        var map = bot.getMap();
        if (map.getId() == PiratePqData.REWARD_MAP) {
            settleRewardRoom(PiratePqData.WU_YANG);
            return false;
        }
        if (map.getId() == PiratePqData.EXIT_MAP) {
            settleRewardRoom(STAGE_NPC);
            return false;
        }
        if (waitingForWuYang(bot)) {
            PqActions.stopHunting(bot);
            PqActions.waitNearStageNpc(bot, PiratePqData.WU_YANG);
            return false;
        }
        if (map.getId() == PiratePqData.STAGE_1) {
            int round = PqActions.readEimInt(bot, "stage2", -1);
            if (waitIfCleared(bot, map, round == MEDAL_LOOT_BY_ROUND.length)) return false;
            if (isMedalRound(round)) {
                PqActions.collectForLeader(bot, MEDAL_LOOT_BY_ROUND[round], MEDALS_PER_ROUND, STAGE_NPC);
            }
            return false;
        }

        if (map.getId() == PiratePqData.STAGE_4) {
            int closedDoors = 0;
            for (var door : map.getReactorsByIdRange(PiratePqData.DOOR_FIRST, PiratePqData.DOOR_LAST)) {
                if (door.getState() >= 1) closedDoors++;
                else if (PqActions.feedReactor(bot, door.getObjectId(), PiratePqData.DOOR_KEY)) return false;
            }
            if (waitIfCleared(bot, map, closedDoors == 4 && map.getMonsters().isEmpty())) return false;
            PqActions.seekAndAttack(bot, false, DOOR_KEY_LOOT);
            PqActions.loot(bot, bot.getPosition(), 1_200, DOOR_KEY_LOOT);
            return false;
        }
        var instance = map.getEventInstance();
        if (map.getId() < PiratePqData.STAGE_4) supplyChestKey(bot, instance);
        boolean empty = map.getMonsters().isEmpty();
        int[] boxes = PiratePqData.boxesIn(map.getId());
        if (boxes.length > 0) {
            if (instance == null || bot.getEventInstance() != instance) return false;
            // davy_next0/2/3 check the whole reactor range in grind mode.
            boolean grind = instance.getIntProperty("grindMode") != 0;
            boolean cleared = empty && (!grind || instance.activatedAllReactorsOnMap(map, 2511000, 2517999));
            if (waitIfCleared(bot, map, cleared)) return false;
            if (grind && PqActions.workActiveReactors(bot, map, boxes)) return false;
        } else if (map.getId() == PiratePqData.TREASURE_ROOM_1 || map.getId() == PiratePqData.TREASURE_ROOM_2) {
            if (empty && openTreasureChest(bot, map, instance)) return false;
            if (waitIfCleared(bot, map, empty)) return false;
        }
        if (!empty) {
            PqActions.seekAndAttack(bot);
        }
        // Hand any other quest items the bot picked up to the leader.
        for (int itemId : PiratePqData.QUEST_ITEMS) {
            PqActions.handItemsToLeader(getChr(), itemId);
        }
        return false;
    }

    private boolean waitIfCleared(Character bot, MapleMap map, boolean cleared) {
        if (cleared) {
            waitingAtExit = map;
            waitAtDoor(bot, map, exitName(map.getId()));
        } else {
            leaveExit(bot, map);
        }
        return cleared;
    }

    private void leaveExit(Character bot, MapleMap map) {
        if (waitingAtExit == map) {
            PqActions.releasePuzzleHold(bot);
            waitingAtExit = null;
        }
    }

    private static Character chestKeyHolder(EventInstanceManager instance, boolean bot) {
        for (Character member : instance.getPlayers()) {
            if (BotHelpers.isBot(member) == bot && PqActions.countItem(member, PiratePqData.CHEST_KEY) > 0) return member;
        }
        return null;
    }

    // Keep the assignment on the run even after the key is spent or its carrier leaves.
    private synchronized void supplyChestKey(Character bot, EventInstanceManager instance) {
        if (instance == null || instance == keyRun || bot.getEventInstance() != instance) return;
        synchronized (instance) {
            Object holder = instance.getObjectProperty(CHEST_KEY_HOLDER);
            if (holder == null) {
                holder = chestKeyHolder(instance, true);
                if (holder == null) {
                    if (!InventoryManipulator.addById(bot.getClient(), PiratePqData.CHEST_KEY, (short) 1)) return;
                    holder = bot;
                }
                instance.setObjectProperty(CHEST_KEY_HOLDER, holder);
            }
            // The host registers party members one at a time. A later arrival may already have a key.
            if (holder != bot) removeChestKey(bot);
            keyRun = instance;
        }
    }

    private static void removeChestKey(Character bot) {
        if (PqActions.countItem(bot, PiratePqData.CHEST_KEY) > 0) {
            InventoryManipulator.removeById(bot.getClient(), InventoryType.ETC, PiratePqData.CHEST_KEY, 1, true, false);
        }
    }

    private synchronized boolean openTreasureChest(Character bot, MapleMap map, EventInstanceManager instance) {
        if (instance == null || bot.getEventInstance() != instance) return false;
        Object holder = instance.getObjectProperty(CHEST_KEY_HOLDER);
        boolean hasKey = holder == bot && PqActions.countItem(bot, PiratePqData.CHEST_KEY) > 0;
        boolean waiting = waitingAtExit == map;
        if (waiting && !hasKey) return false;
        var chest = map.getReactorById(PiratePqData.TREASURE_CHEST);
        if (chest == null) return false;
        int state = chest.getState();
        if (state > 1 || waiting && state == 0) return false;
        // Keep waiting at the exit while the player's dropped key triggers the chest.
        if (state == 1 && map.getDroppedItemCount() > 0
                && PqActions.findReactorOffering(map, chest.getArea(), PiratePqData.CHEST_KEY, 1) != null) return false;
        Character player = chestKeyHolder(instance, false);
        // Anyone can yield to a player, but only the spare's carrier can volunteer.
        if (!waiting && (player != null || holder == bot || holder == null)) {
            announceChest(bot, map, player, hasKey);
        }
        if (state != 1 || !hasKey || player != null) return false;
        // The leader's NPC conversation can reveal the chest during the walk to out00.
        leaveExit(bot, map);
        // The host removes a player's offering and advances the reactor under this lock.
        chest.hitLockReactor();
        try {
            return PqActions.feedReactorStep(bot, chest, PiratePqData.CHEST_KEY, null) == PqActions.FeedResult.WORKING;
        } finally {
            chest.hitUnlockReactor();
        }
    }

    private void announceChest(Character bot, MapleMap map, Character player, boolean hasKey) {
        Character leader = partyLeader();
        if (leader == null || leader.getMap() != map || !PqStageChat.claimRoomLine(bot, "pirate.chest", "clear")) return;
        String line;
        if (player == null) line = hasKey ? "bot" : "empty";
        else line = player == leader || PqActions.countItem(leader, PiratePqData.CHEST_KEY) > 0 ? "leader" : "party";
        SocialCommands.BotFullChat(bot, map, BotMessages.get("pq.pirate.chest." + line));
    }

    @Override
    protected synchronized void releaseRoomState() {
        super.releaseRoomState();
        waitingAtExit = null;
        if (keyRun != null) removeChestKey(getChr());
        keyRun = null;
    }

    private static boolean waitingForWuYang(Character bot) {
        return bot.getMapId() == PiratePqData.STAGE_5
                && bot.getMap().getNPCById(PiratePqData.WU_YANG) != null;
    }
}
