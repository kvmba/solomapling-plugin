package soloMapling.ArtificialPlayer.BotTypes.Magatia;

import org.gms.client.Character;
import org.gms.client.inventory.InventoryType;
import org.gms.server.life.Monster;
import org.gms.server.life.NPC;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.BotGrindSystem.MovementStyle;
import soloMapling.ArtificialPlayer.BotGrindSystem.MovementStylePolicy;
import soloMapling.ArtificialPlayer.BotMessagingSystem.CharacterStorage;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.function.Predicate;

/**
 * Plays Magatia PQ ("Romeo and Juliet") with a real player leading.
 *
 * <p>Seven stages that change character as they go, so the bot reads the quest's own stage
 * flags to know which one it is in rather than assuming from the room - several rooms share
 * a stage, and the sub-rooms off {@code 926110200} belong to the same one.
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
    private static final Predicate<Monster> GUARD_TARGETS = mob -> mob.getId() == MagatiaPqData.CAPTIVE_ATTACKER;
    private static final Predicate<Monster> BOSS_TARGETS = GUARD_TARGETS.negate();

    /**
     * The town this bot was recruited from, captured at construction (it is built while standing
     * in its lobby). Returned to when a run ends, so an Alcadno bot goes back to Alcadno and a
     * Zenumist one to Zenumist rather than both piling into one town.
     */
    private final int lobbyMap;

    private final MagatiaLane lane = new MagatiaLane();
    private volatile NPC book;
    private Point bookStand;
    private volatile int failedBooks;
    private boolean labDone;
    private volatile int documentTarget;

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
        int before = getChr().getMapId();
        tickPartyQuest();
        int after = getChr().getMapId();
        // Following through a portal ends this tick. Don't spend up to six seconds of
        // Yulete's ten-second window (or the first attack wave) waiting for the next one.
        if (before != after && (after % 10_000 == 203 || after % 10_000 == 401)) requestTickWithin(0);
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return MagatiaPqData.isQuestRoom(mapId) || mapId == 926110700 || mapId == 926100700;
    }

    @Override
    protected boolean isFollowingLeader() {
        Character bot = getChr();
        int room = bot.getMapId() % 10_000;
        // The leader may have already opened the door before our very first stage tick.
        if (room == 0 && !labDone && bot.getEventInstance() != null) {
            if (keepSearching(bot)) return false;
            book = null; // release our claim for the remaining investigator
        }
        if (room == 200 && hasUndeliveredLetter(bot)) return false;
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
        book = null;
        failedBooks = 0;
        labDone = false;
        documentTarget = 0;
        PqActions.setHuntFilter(getChr(), null);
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
                && !collectionRoomCleared() && (room != 200 || !hasDocumentRoomTurnIn());
    }

    @Override
    protected int[] steppedOnLootIds() {
        return switch (getChr().getMapId() % 10_000) {
            case 100 -> BEAKER_LOOT;
            case 200 -> hasDocumentRoomTurnIn() ? super.steppedOnLootIds() : MagatiaPqData.QUEST_ITEMS;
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

    private static int letterId(Character bot) {
        return bot.getMapId() >= MagatiaPqData.ENTRY_MAP_A
                ? MagatiaPqData.ROMEO_LETTER : MagatiaPqData.JULIET_LETTER;
    }

    private static int recipientId(Character bot) {
        return bot.getMapId() >= MagatiaPqData.ENTRY_MAP_A ? 2112005 : 2112006;
    }

    private static boolean hasUndeliveredLetter(Character bot) {
        return PqActions.countItem(bot, letterId(bot)) > 0
                && PqActions.readEimInt(bot, MagatiaPqData.LETTER_DELIVERED, 0) == 0;
    }

    private boolean hasDocumentRoomTurnIn() {
        Character bot = getChr();
        return PqActions.countItem(bot, DOCUMENT_LOOT[0][0]) > 0
                || PqActions.countItem(bot, DOCUMENT_LOOT[1][0]) > 0 || hasUndeliveredLetter(bot);
    }

    private void deliverDocuments() {
        Character bot = getChr();
        int npc = recipientId(bot);
        if (hasUndeliveredLetter(bot)) {
            PqActions.stopHunting(bot);
            if (PqActions.talkTo(bot, npc)) requestTickWithin(600);
            return;
        }
        for (int[] document : DOCUMENT_LOOT) {
            PqActions.deliverAndWait(bot, document[0], npc);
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
                PqActions.setHuntFilter(bot, null);
                PqActions.stopHunting(bot);
                // The boss summons Juliet/Romeo here after the fight. The success path
                // takes two confirmations; the failed escort needs only the first.
                int npc = recipientId(bot);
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
                searchLab(bot);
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
            case 203 -> {
                if (listenToYulete(bot)) return false;
            }
            case 300 -> {
                takeFreeLane(bot);
                return false;
            }
            case 301, 302, 303, 304 -> {
                if (lane.climb(bot)) requestTickWithin(0);
                return false;
            }
            case 401 -> {
                fightBoss(bot);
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

    private boolean availableForStage() {
        return !checkIfNotRunningOrPaused() && getState() != BotState.FINISHED
                && getState() != BotState.TRADING && !death().isCorpse() && !status().isFrozen();
    }

    private static MagatiaPQBot teammate(Character bot, Character member) {
        return member != bot && member.getMap() == bot.getMap()
                && CharacterStorage.getBotById(member.getId()) instanceof MagatiaPQBot peer
                && peer.availableForStage() ? peer : null;
    }

    private static int botsAhead(Character bot) {
        int ahead = 0;
        for (Character member : bot.getMap().getAllPlayers()) {
            if (member.getId() < bot.getId() && teammate(bot, member) != null) ahead++;
        }
        return ahead;
    }

    // Once the leader leaves, keep one investigator who can actually take the letter.
    private static boolean keepSearching(Character bot) {
        if (bot.getInventory(InventoryType.ETC).isFull() || PqActions.countItem(bot, letterId(bot)) > 0) return false;
        for (Character member : bot.getEventInstance().getPlayers()) {
            if (member.getId() < bot.getId() && teammate(bot, member) != null
                    && !member.getInventory(InventoryType.ETC).isFull()) return false;
        }
        return true;
    }

    // The room has 26 copies of the same NPC. The script keys each search by object id.
    private static int bookBit(NPC npc) {
        return 1 << (npc.getObjectId() % MagatiaPqData.BOOK_COUNT);
    }

    private void searchLab(Character bot) {
        var instance = bot.getEventInstance();
        if (instance == null || !GCMovement.hasGraph(bot)) return;
        // The script consumes the investigation point before checking space for the letter.
        boolean open = instance.getIntProperty("statusStg1") == 1;
        if (labDone || bot.getInventory(InventoryType.ETC).isFull()
                || (open && instance.getIntProperty(MagatiaPqData.LETTER_DELIVERED) == 1)) {
            waitInLab(bot, open);
            return;
        }
        int letter = letterId(bot);
        NPC target = book;
        int claimed = 0;
        for (Character member : instance.getPlayers()) {
            if (open && PqActions.countItem(member, letter) > 0) {
                waitInLab(bot, true);
                return;
            }
            MagatiaPQBot peer = teammate(bot, member);
            NPC other = peer == null ? null : peer.book;
            if (other != null && (target != other || member.getId() < bot.getId())) {
                claimed |= bookBit(other);
            }
        }
        int excluded = claimed | failedBooks;
        if (target == null || (excluded & bookBit(target)) != 0
                || instance.getIntProperty(MagatiaPqData.bookKey(target.getObjectId())) < 0) {
            target = nextBook(bot, excluded);
            book = target;
        }
        if (target == null) {
            if (failedBooks != 0) {
                failedBooks = 0; // retry abandoned walks after trying the other books
            } else if (open && claimed == 0 && GCMovement.isSettled(bot)) {
                waitInLab(bot, true);
            }
            return;
        }
        int bit = bookBit(target);
        if (!PqActions.walkTo(bot, bookStand, () -> failedBooks |= bit)) return;
        synchronized (target) {
            if (bot.getEventInstance() == instance
                    && instance.getIntProperty(MagatiaPqData.bookKey(target.getObjectId())) >= 0) {
                PqActions.startNpcScript(bot, target);
                requestTickWithin(600);
            }
        }
    }

    private void waitInLab(Character bot, boolean done) {
        book = null;
        labDone = done;
        PqActions.waitNearStageNpc(bot, bot.getMapId() == MagatiaPqData.ENTRY_MAP_A ? 2112003 : 2112004);
    }

    private NPC nextBook(Character bot, int claimed) {
        int id = bot.getMapId() == MagatiaPqData.ENTRY_MAP_A ? MagatiaPqData.BOOK_A : MagatiaPqData.BOOK_Z;
        Point here = bot.getPosition();
        var objects = bot.getMap().getMapObjects();
        while (true) {
            NPC nearest = null;
            double best = Double.MAX_VALUE;
            for (var object : objects) {
                if (!(object instanceof NPC npc) || npc.getId() != id || (claimed & bookBit(npc)) != 0) continue;
                double distance = here.distanceSq(npc.getPosition());
                if (distance < best && PqActions.readEimInt(bot, MagatiaPqData.bookKey(npc.getObjectId()), -1) >= 0) {
                    nearest = npc;
                    best = distance;
                }
            }
            if (nearest == null) return null;
            // Only run the navigation search for the best remaining candidate.
            Point at = nearest.getPosition();
            bookStand = GCMovement.nearestReachableGround(bot, new Rectangle(at.x - 70, at.y - 50, 141, 101));
            if (bookStand != null) return nearest;
            claimed |= bookBit(nearest);
        }
    }

    private static int yuleteId(Character bot) {
        return bot.getMapId() >= MagatiaPqData.ENTRY_MAP_A ? MagatiaPqData.YULETE_A : MagatiaPqData.YULETE_Z;
    }

    /** The first entry starts a ten-second window. A single close player spoils the conversation. */
    private boolean listenToYulete(Character bot) {
        if (PqActions.readEimInt(bot, MagatiaPqData.YULETE_TALKED, -1) != 0
                || PqActions.readEimInt(bot, MagatiaPqData.LETTER_DELIVERED, 0) != 1) return false;
        var room = bot.getMap();
        NPC npc = room.getNPCById(yuleteId(bot));
        if (npc == null) return false;
        Point at = npc.getPosition();
        int radius = MagatiaPqData.YULETE_ALERT_RADIUS;
        double distance = bot.getPosition().distanceSq(at);
        // Someone already in speaking range can finish even if a lower-id bot just entered.
        if (distance < radius * radius || distance > (radius + 80) * (radius + 80)) {
            if (distance >= radius * radius && botsAhead(bot) != 0) return true;
            if (!PqActions.walkTo(bot, new Point(at.x - radius - 40, at.y))) return true;
        }
        for (var player : room.getPlayers()) {
            if (player.getPosition().distanceSq(at) < radius * radius) {
                requestTickWithin(300);
                return true;
            }
        }
        synchronized (npc) {
            if (bot.getMap() == room && PqActions.readEimInt(bot, MagatiaPqData.YULETE_TALKED, -1) == 0) {
                PqActions.startNpcScript(bot, npc);
                requestTickWithin(600);
            }
        }
        return true;
    }

    private void fightBoss(Character bot) {
        var instance = bot.getEventInstance();
        if (instance == null) return;
        var room = bot.getMap();
        int guard = bot.getId();
        int speaker = bot.getId();
        for (Character member : instance.getPlayers()) {
            if (teammate(bot, member) == null) continue;
            guard = Math.min(guard, member.getId());
            speaker = Math.max(speaker, member.getId());
        }
        boolean started = instance.getIntProperty("statusStg7") != 0;
        Monster captive = room.getMonsterById(bot.getMapId() >= MagatiaPqData.ENTRY_MAP_A
                ? MagatiaPqData.CAPTIVE_A : MagatiaPqData.CAPTIVE_Z);
        boolean protect = captive != null && captive.isAlive() && instance.getIntProperty(MagatiaPqData.ESCORT_FAIL) == 0;
        if (protect && bot.getId() == guard) {
            // A dedicated guard holds the ledge. A lone bot summons first and fights between waves.
            boolean underAttack = room.getMonsterById(MagatiaPqData.CAPTIVE_ATTACKER) != null;
            if (guard != speaker || (started && underAttack)) {
                PqActions.setHuntFilter(bot, GUARD_TARGETS);
                if (underAttack) {
                    PqActions.seekAndAttack(bot);
                } else {
                    PqActions.stopHunting(bot);
                    PqActions.walkTo(bot, captive.getPosition());
                }
                return;
            }
        }
        PqActions.setHuntFilter(bot, protect ? BOSS_TARGETS : null);
        if (!started && bot.getId() == speaker && hasPlayerInRunRoom(room.getId())) {
            PqActions.stopHunting(bot);
            int npcId = yuleteId(bot);
            NPC npc = room.getNPCById(npcId);
            if (npc == null || !PqActions.walkToNpc(bot, npcId)) return;
            synchronized (npc) {
                if (bot.getMap() == room && !instance.isEventCleared() && instance.getIntProperty("statusStg7") == 0) {
                    PqActions.startNpcScript(bot, npc);
                    requestTickWithin(600);
                }
            }
            return;
        }
        PqActions.seekAndAttack(bot);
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
        int ahead = botsAhead(bot);
        Portal entrance = null;
        for (int slot = 0; slot < MagatiaPqData.STAGE_6_SLOTS; slot++) {
            if ((occupied & (1 << slot)) != 0) continue;
            Portal door = bot.getMap().getPortal("pt0" + slot);
            if (door == null || !door.getPortalStatus()) continue;
            var approach = GCMovement.portalApproachPoint(bot.getMap(), door);
            if (!GCMovement.canPathTo(bot, approach.x, approach.y)) continue;
            entrance = door;
            if (ahead-- == 0) break;
        }
        // Spread out over free lanes, falling back to the last reachable one.
        if (entrance != null) PqActions.walkThroughPortal(bot, entrance);
    }

    private void workDocumentRoom(Character bot) {
        if (hasDocumentRoomTurnIn() || collectionRoomCleared()) {
            documentTarget = 0;
            deliverDocuments();
            return;
        }
        var map = getChr().getMap();
        var instance = bot.getEventInstance();
        String gatePrefix = map.getId() == MagatiaPqData.DOCUMENT_ROOM_A ? "jnr3_out" : "rnj3_out";
        if (instance != null) {
            var team = instance.getPlayers();
            // Anyone can supply either key, but only a Teleport mage can cross the walls in 202.
            boolean mage = MovementStylePolicy.forBot(bot) == MovementStyle.TELEPORT;
            for (int i = 0; i < DOCUMENT_LOOT.length; i++) {
                int side = mage ? 1 - i : i;
                if (!needsDocument(bot, side)) continue;
                int destination = map.getId() + side + 1;
                var gate = map.getReactorByName(gatePrefix + (side + 1));
                if (gate == null) continue;
                boolean open = gate.getState() == 1;
                boolean mageOnly = open && side == 1;
                if ((mageOnly && !mage) || documentRoomTaken(bot, team, destination, mageOnly)) continue;
                if (open) {
                    documentTarget = destination;
                    PqActions.walkThroughPortal(bot, map.getPortal("in0" + side));
                    return;
                }
                if (PqActions.feedReactor(bot, gate.getObjectId(), DOOR_LOOT[0])) {
                    documentTarget = destination;
                    return;
                }
            }
        }
        documentTarget = 0;
        fightAndLoot(bot);
    }

    private boolean documentRoomTaken(Character bot, Iterable<Character> team, int destination, boolean mageOnly) {
        for (Character member : team) {
            if (member == bot || (mageOnly && MovementStylePolicy.forBot(member) != MovementStyle.TELEPORT)) continue;
            if (member.getMapId() == destination && member.isAlive()
                    && (!(CharacterStorage.getBotById(member.getId()) instanceof MagatiaPQBot occupant)
                    || occupant.availableForStage())) return true;
            MagatiaPQBot peer = teammate(bot, member);
            if (peer != null && peer.documentTarget == destination
                    && (documentTarget != destination || member.getId() < bot.getId())) return true;
        }
        return false;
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
