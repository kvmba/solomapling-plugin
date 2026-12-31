package soloMapling.ArtificialPlayer;

import org.gms.client.Character;
import org.gms.client.inventory.BodyPart;
import org.gms.client.inventory.Equip;
import org.gms.client.inventory.InventoryType;
import org.gms.client.inventory.Item;
import org.gms.constants.id.MapId;
import org.gms.constants.inventory.ItemConstants;
import org.gms.server.ItemInformationProvider;
import org.gms.server.life.Monster;
import org.gms.server.life.NPC;
import org.gms.server.life.PlayerNPC;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapObjectType;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Reactor;
import soloMapling.ArtificialPlayer.BotCommandsPack.DropCommands;
import soloMapling.ArtificialPlayer.BotTypes.Amoria.AmoriaPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ariant.AriantPqData;
import soloMapling.ArtificialPlayer.BotTypes.Balrog.BalrogPqData;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.Raid;
import soloMapling.ArtificialPlayer.BotTypes.Carnival.CarnivalPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ellin.EllinPqData;
import soloMapling.ArtificialPlayer.BotTypes.Henesys.HenesysPqData;
import soloMapling.ArtificialPlayer.BotTypes.Holiday.HolidayPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Horntail.HorntailPqData;
import soloMapling.ArtificialPlayer.BotTypes.Kerning.KerningPqData;
import soloMapling.ArtificialPlayer.BotTypes.Ludi.LudiPqData;
import soloMapling.ArtificialPlayer.BotTypes.Magatia.MagatiaPqData;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OrbisPqData;
import soloMapling.ArtificialPlayer.BotTypes.OPQ.OrbisStages;
import soloMapling.ArtificialPlayer.BotTypes.Papulatus.PapulatusPqData;
import soloMapling.ArtificialPlayer.BotTypes.Pirate.PiratePqData;
import soloMapling.ArtificialPlayer.BotTypes.Zakum.ZakumPqData;
import soloMapling.Environment.BotMessages;

import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Collectors;

import static soloMapling.ArtificialPlayer.BotHelpers.checkSecondListInsideFirstList;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.FreeMarketValues.FM_ENTRANCE;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.FreeMarketValues.FM_ROOM_1;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.FreeMarketValues.FM_ROOM_22;
import static soloMapling.DebugUtilities.debugprint;

public class BotLogic {

    // BotLogic - things that are game thinking related, invisible to players

    // Reused read-only type filter for the player scan (getMapObjectsInRect only reads it).
    private static final List<MapObjectType> PLAYER_TYPES = List.of(MapObjectType.PLAYER);

    public static Character waitForPlayerInRange(Character fakechar, int width, int height) {
        Rectangle rect = BotHelpers.createRectangle(fakechar.getPosition(), width, height);
        List<MapObject> playersInRange = getPlayersInRange(fakechar, rect);
        return findFirstPlayerInRange(fakechar, playersInRange);
    }

    // Helper method to get all players in the rectangle
    private static List<MapObject> getPlayersInRange(Character fakeChar, Rectangle rect) {
        return fakeChar.getMap().getMapObjectsInRect(rect, PLAYER_TYPES);
    }

    // Helper method to find the first valid player in the range
    private static Character findFirstPlayerInRange(Character fakeChar, List<MapObject> playersInRange) {
        for (MapObject obj : playersInRange) {
            if (obj instanceof Character) {
                Character player = (Character) obj;
                if (player.getId() != fakeChar.getId()) {
                    return player;
                }
            }
        }
        return null; // No valid player found
    }

    /** Default reach of the at-feet floor scans: the same kill-neighbourhood scale the PQ loot sweeps use (260-400px). */
    private static final int ITEM_SCAN_RANGE_PX = 300;

    /**
     * The id a floor-scan filter uses to ask for MESO drops. A meso drop carries no {@code Item}
     * (its {@code getItemId()} returns the drop's amount), so callers opt in with {@code 0} -
     * the same id the engine's own drop tables use for meso.
     */
    public static final int MESO_DROP_ID = 0;

    /** Drops reserved by quest rules, regardless of normal loot ownership. */
    public static boolean reservedQuestDrop(Character bot, MapItem drop) {
        MapObject source = drop.getDropper();
        // A pet sweep can still hold drops from the previous instance after a warp.
        MapleMap origin = source instanceof Monster mob ? mob.getMap()
                : source instanceof Reactor box ? box.getMap() : null;
        if (origin != null && origin != bot.getMap()) return true;
        int mapId = origin == null ? bot.getMapId() : origin.getId();
        // Includes mesos, summons placed by players, and non-boss reward monsters in the bonus room.
        if (Raid.bossRoom(mapId) != null || mapId >= 610030600 && mapId <= 610030800) return true;
        if (source instanceof Reactor && isRewardBoxRoom(mapId)) return true;
        Item item = drop.getItem();
        int id = item == null ? MESO_DROP_ID : item.getItemId();
        // Leave the five weapons on their pedestals until the reactor consumes them.
        if (mapId == 610030500 && id >= 4001256 && id <= 4001260) return true;
        if (source instanceof Monster monster) {
            // Amoria's couples boxes release these monsters instead of spraying the loot directly.
            if (mapId == AmoriaPqData.MARRIED_BONUS_MAP && monster.getId() >= 9400523 && monster.getId() <= 9400525) {
                return true;
            }
            if (monster.isBoss() && isPartyQuestRoom(mapId) && !isBossTurnIn(mapId, id)) return true;
        }
        if (item == null) return false;
        if (id == EllinPqData.RAW_POISON && item.getQuantity() == 1) {
            MapleMap room = bot.getMap();
            var pond = room != null && room.getId() == EllinPqData.FOREST_MAP
                    ? room.getReactorById(EllinPqData.POND_REACTOR) : null;
            // A monster drop inside the pond is already an offering, even while the pond resets.
            return pond != null && pond.isAlive() && pond.getArea().contains(drop.getPosition());
        }
        if (id == HolidayPQBot.SNOW_VIGOR && item.getQuantity() == 1) {
            MapleMap room = bot.getMap();
            var collector = room == null ? null : room.getReactorByName(HolidayPQBot.SNOWMAN_COLLECTOR);
            // A monster drop can trigger the snowman directly; leave it for the delayed absorption.
            return collector != null && collector.isAlive() && collector.getReactorType() == 100
                    && collector.getArea().contains(drop.getPosition());
        }
        if (id == OrbisPqData.STATUE_PIECE_8) {
            var room = bot.getMap();
            if (room != null && (room.getId() == OrbisPqData.STAGE_PAPA || room.getId() == OrbisPqData.TOWER_MAP)) {
                return !OrbisStages.isPapaPlanter(bot, room.getEventInstance());
            }
        }
        return OrbisPqData.isDiaryPage(id)
                || id == HenesysPqData.RICE_CAKE || id == LudiPqData.ALISHAR_TROPHY
                || id == LudiPqData.STAGE7_BOX_TRIGGER
                || id == LudiPqData.PASS && mapId == LudiPqData.STAGE_9
                || id == OrbisPqData.PAPA_TRAP_ITEM && mapId == OrbisPqData.STAGE_STORAGE
                || id == PiratePqData.CHEST_KEY && mapId >= PiratePqData.ENTRY_MAP && mapId <= PiratePqData.EXIT_MAP
                || id == PiratePqData.DOOR_KEY && mapId == PiratePqData.STAGE_4 && source instanceof Character;
    }

    /** Only the stages where a member collects the boss item for the party. */
    private static boolean isBossTurnIn(int mapId, int itemId) {
        return switch (mapId) {
            case KerningPqData.STAGE_5 -> itemId == KerningPqData.PASS;
            case LudiPqData.STAGE_7 -> itemId == LudiPqData.PASS;
            case OrbisPqData.STAGE_PAPA -> itemId == OrbisPqData.PAPA_SEED;
            case AmoriaPqData.BOSS_MAP -> itemId == AmoriaPqData.GEIST_FANG;
            default -> false;
        };
    }

    private static boolean isRewardBoxRoom(int mapId) {
        return switch (mapId) {
            case LudiPqData.BONUS_MAP, OrbisPqData.TREASURE_MAP,
                    AmoriaPqData.MARRIED_BONUS_MAP, AmoriaPqData.CLEAR_MAP, BalrogPqData.REWARD,
                    PiratePqData.TREASURE_ROOM_1, PiratePqData.TREASURE_ROOM_2,
                    674030300, 990001000, 990001101 -> true; // Treasure and Guild quests
            default -> mapId >= OrbisPqData.STAGE_JAIL + 11 && mapId <= OrbisPqData.STAGE_JAIL + 32
                    && (mapId % 10 == 1 || mapId % 10 == 2);
        };
    }

    // Use the room even for bots without a quest controller and runs without an event instance.
    private static boolean isPartyQuestRoom(int mapId) {
        return mapId >= KerningPqData.STAGE_1 && mapId <= KerningPqData.BONUS_MAP
                || mapId >= LudiPqData.ENTRY_MAP && mapId <= LudiPqData.BONUS_TAIL_MAP
                || mapId >= HenesysPqData.ENTRY_MAP && mapId <= HenesysPqData.BONUS_EXIT_MAP
                || mapId >= AmoriaPqData.ENTRY_MAP && mapId <= AmoriaPqData.CLEAR_MAP
                || mapId >= PiratePqData.ENTRY_MAP && mapId <= PiratePqData.REWARD_MAP
                || OrbisPqData.isOrbisRoom(mapId) || EllinPqData.isQuestRoom(mapId)
                || HorntailPqData.isQuestRoom(mapId) || ZakumPqData.isQuestRoom(mapId)
                || MagatiaPqData.isQuestRoom(mapId) || PapulatusPqData.isBossRoom(mapId)
                || BalrogPqData.isQuestRoom(mapId)
                || HolidayPQBot.isDefenseRoom(mapId) || MapId.isBossRush(mapId)
                || MapId.isPartyDojo(mapId) || MapId.isPartyNettsPyramid(mapId)
                || AriantPqData.isArena(mapId) || CarnivalPqData.isArenaId(mapId)
                || mapId >= 610030100 && mapId <= 610030800  // Crimsonwood
                || mapId == 674030000 || mapId == 674030200 || mapId == 674030300  // Treasure
                || mapId >= 809050000 && mapId <= 809050016  // Ludibrium Maze
                || mapId == 921100300  // El Nath
                || mapId >= 990000000 && mapId <= 990001101; // Guild quest
    }

    public static List<MapObject> checkForItemsOnFloor(Character chr, Point location, int[] itemIds) {
        return checkForItemsOnFloor(chr, location, ITEM_SCAN_RANGE_PX, itemIds);
    }

    /** A RADIUS in px as the squared distance the engine's range scans compare ({@code distanceSq <= rangeSq}). */
    public static double rangeSq(double rangePx) {
        return rangePx * rangePx;
    }

    /**
     * Items on the floor matching {@code itemIds} within {@code rangePx} pixels of {@code location}.
     *
     * <p>The caller talks in PIXELS; the engine's {@code getMapObjectsInRange} compares distanceSq.
     * Every px value must be squared exactly once - here. This used to pass the caller's value
     * straight through as the squared bound, so each "radius" really scanned its square root:
     * PqActions' "2_000" covered ~45px (patched at that one site by 6dc4816) and the hand-off
     * reclaim's "9_000" ~95px (69555d2) - while the sites those patches did not touch (the
     * tutorial hats' 10_000 -> ~100px, OPQ stage 1's 8_000 -> ~89px) silently kept the defect.
     * One boundary, one unit: callers pass px and never square.
     */
    public static List<MapObject> checkForItemsOnFloor(Character chr, Point location, double rangePx, int[] itemIds) {
        List<MapObject> itemsOnFloor = readItemOnFloor(chr, location, rangeSq(rangePx));
        return filterDroppedItems(itemsOnFloor, itemIds);
    }

    public static List<MapObject> checkForItemOnFloor(Character chr, Point location, int itemId) {
//        // Return list of item on floor that matches itemId
        int[] itemToCheck = {itemId};
        return checkForItemsOnFloor(chr, location, itemToCheck);
    }

    /**
     * Engine-facing primitive: floor items within a squared radius. {@code rangeSq} is the
     * value {@code MapleMap.getMapObjectsInRange} compares directly ({@code distanceSq <=
     * rangeSq}) - callers that think in pixels must go through {@link #checkForItemsOnFloor}
     * or square with {@link #rangeSq}, never pass the px value through here raw (that is the
     * sqrt-reach bug this family carried).
     */
    public static List<MapObject> readItemOnFloor(Character character, Point location, double rangeSq) {
        List<MapObject> items = character.getMap().getMapObjectsInRange(location, rangeSq, Arrays.asList(MapObjectType.ITEM));
        return items;
    }

    public static List<MapObject> filterDroppedItems(List<MapObject> items, int[] filterList) {
        // Returns list of items on Floor that ONLY contains items in filterList
        Iterator<MapObject> iterator = items.iterator();
        List<Integer> itemFilterList = Arrays.stream(filterList).boxed().collect(Collectors.toList());
        boolean allowMeso = itemFilterList.contains(MESO_DROP_ID); // a caller that asks for meso...
        while (iterator.hasNext()) {
            MapItem mapItem = (MapItem) iterator.next();
            if (allowMeso && mapItem.getMeso() > 0) {
                continue; // ...gets every meso drop: getItemId() is the AMOUNT on a meso drop, so exact-id matching can never see it
            }
            if (!itemFilterList.contains(mapItem.getItemId())) {
                iterator.remove();
            }
        }
        return items;
    }

    public static List<MapObject> filterPlayersDroppedItems(List<MapObject> items, Character player) {
        // Filter out items that do not belong to the player
        Iterator<MapObject> iterator = items.iterator();
        while (iterator.hasNext()) {
            MapItem mapItem = (MapItem) iterator.next();
            if (mapItem.getOwnerId() != player.getId()) {
                iterator.remove();
            }
        }
        return items;
    }

    public static boolean checkIfItemsOnFloorStill(List<MapObject> itemsToCheck, List<MapObject> itemsAtPlayer) {
        return checkSecondListInsideFirstList(itemsAtPlayer, itemsToCheck); // Check if items on Floor INSIDE Pot. A player may have dropped more items.
    }

    public static boolean isNpcPresent(MapleMap map, int NpcID) {
        for (MapObject mmo : map.getMapObjects()) {
            if (mmo instanceof NPC npc && npc.getId() == NpcID) {
                return true;
            }
        }
        return false;
    }

    public static Item generateCleanItemEquip(int id) {
        Item cleanItem;
        if (ItemConstants.getInventoryType(id) == InventoryType.EQUIP) {
            cleanItem = generateCleanEquip(id);
        } else {
            cleanItem = generateCleanItem(id);
        }
        return cleanItem;
    }

    public static Item generateCleanEquip(int itemId) {
        return ItemInformationProvider.getInstance().getEquipById(itemId);
    }

    public static Item generateCleanItem(int itemId) {
        return generateCleanItemWithQty(itemId, 1);
    }

    public static Item generateCleanItemWithQty(int itemId, int qty) {
        return new Item(itemId, (short) 0, (short) qty);
    }


    public static Equip readPlayerEquipBySlotName(Character fakechar, BodyPart bodyPartName) {
        return readPlayerEquipBySlotName(fakechar, bodyPartName, false);
    }

    public static Equip readPlayerCashEquipBySlotName(Character fakechar, BodyPart bodyPartName) {
        return readPlayerEquipBySlotName(fakechar, bodyPartName, true);
    }

    public static Equip readPlayerEquipBySlotName(Character fakechar, BodyPart bodyPartName, boolean cash) {
        short dst = getSlotDstValueByEquipSlotName(bodyPartName, cash);
        return readPlayerEquipBySlotId(fakechar, dst);
    }

    public static Equip readPlayerEquipBySlotId(Character fakechar, short slot) {
        Equip target = (Equip) fakechar.getInventory(InventoryType.EQUIPPED).getItem(slot); // Currently equipped item
        if (target != null) {
            return target;
        } else {
            return null;
        }
    }

    public static short getSlotDstValueByEquipSlotName(BodyPart eqSlot, boolean cash) {
        if (cash) {
            return (short) -(eqSlot.getValue() + BodyPart.CASH_BASE.getValue());
        }
        return (short) -eqSlot.getValue();
    }

    public static HashMap<String, Integer> makeItemIdFromNameMap(int[] items) {
        HashMap<String, Integer> itemNameToIdMap = new HashMap<>();
        for (int itemId : items) {
            String itemName = BotHelpers.convertItemIdToName(itemId).toLowerCase();
            itemNameToIdMap.put(itemName, itemId);
        }
        return itemNameToIdMap;
    }

    /**
     * Returns real (non-bot) players within a rectangle around the bot.
     * Lightweight — single spatial query + id filter.
     */
    public static List<Character> getRealPlayersInRange(Character fakechar, int width, int height) {
        Rectangle rect = BotHelpers.createRectangle(fakechar.getPosition(), width, height);
        List<MapObject> objects = getPlayersInRange(fakechar, rect);
        List<Character> realPlayers = new ArrayList<>();
        for (MapObject obj : objects) {
            if (obj instanceof Character player) {
                if (player.getId() != fakechar.getId() && !BotHelpers.isBot(player)) {
                    debugprint("Detected real player: ", player.getName());
                    realPlayers.add(player);
                }
            }
        }
        return realPlayers;
    }

    public static boolean isCharNear(Point p1, Point p2) {
        return isPointNear(p1, p2, 25);
    }

    // isNear()
    public static boolean isPointNear(Point p1, Point p2, double maxDistance) {
        double distance = p1.distance(p2);
        return distance <= maxDistance;
    }

    // To ensure same platform
    public static boolean isPointNearSameY(Point p1, Point p2, double maxXDistance, int yThreshold) {
        if (Math.abs(p1.y - p2.y) > yThreshold) {
            return false;
        }
        return Math.abs(p1.x - p2.x) <= maxXDistance;
    }


    public static Point getFurthestPointFromOrigin(Point basePoint, List<Point> pts) {
        if (pts == null || pts.isEmpty()) {
            return null; // Return null if the list is empty or null
        }

        Point furthestPoint = null;
        double maxDistance = -1;

        for (Point p : pts) {
            double distance = basePoint.distanceSq(p); // Using squared distance to avoid unnecessary sqrt computation
            if (distance > maxDistance) {
                maxDistance = distance;
                furthestPoint = p;
            }
        }

        return furthestPoint;
    }

    public static boolean isWithinPriceRange(double currentPrice, double marketPrice) {
        return isWithinPriceRange(currentPrice, marketPrice, 0.80); // Default 80% tolerance
    }

    public static boolean isWithinPriceRange(double currentPrice, double marketPrice, double tolerancePercentage) {
        if (tolerancePercentage < 0 || tolerancePercentage > 1) {
            throw new IllegalArgumentException("Tolerance percentage must be between 0 and 1");
        }

        double lowerBound = marketPrice * (1 - tolerancePercentage);
        double upperBound = marketPrice * (1 + tolerancePercentage);

        return currentPrice >= lowerBound && currentPrice <= upperBound;
    }

    public static boolean isInsideFMRooms(Character fakechar) {
        int map = fakechar.getMapId();
        return map >= FM_ROOM_1 && map <= FM_ROOM_22;
    }

    public static boolean isAtFMEntrance(Character fakechar) {
        return fakechar.getMapId() == FM_ENTRANCE;
    }

    public static boolean isInsideFM(Character fakechar) {
        return isInsideFMRooms(fakechar) || isAtFMEntrance(fakechar);
    }

    //

//    public static List<Integer> calculateFall(int originalY, int finalY, int seconds) {
//        List<Integer> yPositions = new ArrayList<>();
//
//        // Constants
//        double fallSpeedFactor = 1;
//        int distance = Math.abs(finalY - originalY);
//        double adjustedSeconds = seconds * fallSpeedFactor; // Scale time
//        double gravity = 2.0 * distance / (adjustedSeconds * adjustedSeconds); // Adjusted acceleration
//        int direction = (finalY > originalY) ? 1 : -1; // Determine fall direction
//
//        // Calculate Y position at each second
//        for (int t = 0; t <= seconds; t++) {
//            double scaledT = t * fallSpeedFactor; // Adjust time step for slower fall
//            double y = originalY + direction * (0.5 * gravity * scaledT * scaledT); // Update position
//            int roundedY = (int) Math.round(y); // Round to nearest integer
//
//            // Clamp value to avoid overshooting
//            if ((direction == 1 && roundedY > finalY) || (direction == -1 && roundedY < finalY)) {
//                roundedY = finalY;
//            }
//
//            yPositions.add(roundedY);
//        }
//
//        return yPositions;
//    }


    // THESE ARE CASINO BOT-NAMED METHODS ONLY
    // todo refactor to generic
    // todo casino bot only


    // todo refactor to generic
    // todo casino bot only
    public static StringBuilder cleanUpBetsString(List<MapObject> items, StringBuilder betString) {
        // Clean up string for Casino Stamps
        for (MapObject item : items) {
            MapItem mapItem = (MapItem) item;
            int mapItemId = mapItem.getItemId();
            int qty = mapItem.getItem().getQuantity();
            String itemName = BotHelpers.convertItemIdToName(mapItemId);
            betString.append(BotMessages.get("casino.bet_entry", qty, itemName))
                    .append(BotMessages.get("casino.bet_separator"));
        }
        betString = new StringBuilder(betString.toString().replace("'s Stamp", ""));
        betString = new StringBuilder(betString.toString().replace(" Stamp", ""));
        betString = new StringBuilder(betString.toString().replace(" the Really Old", ""));
        betString = new StringBuilder(betString.toString().replace(" Pierce", ""));
        return betString;
    }

    // todo refactor to generic
    // todo casino bot only
    public static String announceBetString(Character better, List<MapObject> items) {
        StringBuilder betString = new StringBuilder(
                BotMessages.get("casino.bet_prefix", better.getName()));
        betString = BotLogic.cleanUpBetsString(items, betString);
        return betString.toString();
    }

    // todo refactor to generic
    // todo casino bot only
    /** {@code rangeSq} is the engine's squared bound (see {@link #readItemOnFloor}); legacy callers' values ("5000") are in those terms. */
    public static List<MapObject> readPlayersBetsStamps(Character player, double rangeSq) {
        return readPlayersBetsStamps(player, player.getPosition(), rangeSq);
    }

    // todo refactor to generic
    // todo casino bot only
    public static List<MapObject> readPlayersBetsStamps(Character player, Point location, double rangeSq) {
        List<MapObject> items = readItemOnFloor(player, location, rangeSq);
        items = filterPlayersDroppedItems(items, player);

        int[] stamps = {4002000, 4002001, 4002002, 4002003, 4031558, 4031559, 4031560, 4031561};
        items = filterDroppedItems(items, stamps);

        return items;
    }


}
