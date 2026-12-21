package soloMapling.ArtificialPlayer.BotTypes.OPQ;

import org.gms.client.Character;
import org.gms.extension.event.PartyQuestStageClearedEvent;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.maps.MapItem;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Reactor;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotGrindSystem.GrindTickRegistry;
import soloMapling.ArtificialPlayer.PartyQuest.PositionCombination;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;
import soloMapling.Environment.BotMessages;

import java.awt.Point;
import java.util.HashMap;
import java.util.List;

/**
 * What a bot does in each Orbis stage room, in the order the tower hands the rooms out.
 *
 * <p>The tower is the hub, so the shape is always the same: walk to the room's portal in the
 * tower, do the room's work, and walk back out once the stage is clear. The work itself is
 * the only part that differs, and it is listed here stage by stage rather than scattered
 * through the state machine.
 *
 * <p>Stage order follows {@code statusStg0..8}. Only the stages a bot can meaningfully
 * contribute to are listed; the quest's own turn-in checks stay with the player, because
 * {@code cm.haveItem} reads the inventory of whoever is talking to the NPC and the statue
 * pieces belong to whoever gathered them.
 */
public final class OrbisStages {

    private OrbisStages() {
    }

    /**
     * A bot's standing order for a stage: which map it is, the tower portal that reaches it, and
     * where to stand in the tower to take that portal.
     */
    public record StageRoom(int mapId, int portalInTower, Point towerSpot) {
    }

    public static StageRoom roomFor(int stage) {
        return switch (stage) {
            case 1 -> new StageRoom(OrbisPqData.STAGE_WALKWAY, 4,
                    OrbisPqData.towerSpotFor(OrbisPqData.STAGE_WALKWAY));
            case 2 -> new StageRoom(OrbisPqData.STAGE_STORAGE, 12,
                    OrbisPqData.towerSpotFor(OrbisPqData.STAGE_STORAGE));
            case 3 -> new StageRoom(OrbisPqData.STAGE_MUSIC, 5,
                    OrbisPqData.towerSpotFor(OrbisPqData.STAGE_MUSIC));
            case 4 -> new StageRoom(OrbisPqData.STAGE_SEALED, 13,
                    OrbisPqData.towerSpotFor(OrbisPqData.STAGE_SEALED));
            case 5 -> new StageRoom(OrbisPqData.STAGE_LOUNGE, 15,
                    OrbisPqData.towerSpotFor(OrbisPqData.STAGE_LOUNGE));
            case 6 -> new StageRoom(OrbisPqData.STAGE_UP, 14,
                    OrbisPqData.towerSpotFor(OrbisPqData.STAGE_UP));
            default -> null;
        };
    }

    // =========================================================================
    // Which stage is in play
    // =========================================================================

    /**
     * The sentinels the stage picker returns for the three pieces of work that have no room of
     * their own: the six scar reactors left in the tower when the party arrives there, and (once
     * the scars are lit) Papa Pixie's room, which the spring's flag ends; then the final statue
     * base. They are deliberately not 1..6 so a caller can tell them from a room stage.
     */
    public static final int SCARS_STAGE = 7;
    public static final int PAPA_STAGE = 70;
    public static final int STATUE_STAGE = 8;

    /**
     * Which stage of the run after the clouds is still in play, from the instance flags alone.
     *
     * <p>The stages run in strict order. Each {@code statusStgN} starts at -1, moves to 0 as the
     * stage opens, and reaches its cleared value when Eak clears it. That cleared value is 1 for
     * every stage except stage 3, whose music box sets it to 0 and Eak then sets it to 2 - so a
     * plain "{@code == 1}" test would report stage 3 as never clearing.
     *
     * <p>Returned as a plain int, taking the flags as an array indexed 1..8, so the whole
     * decision is testable without a live map. -1 means the run is over.
     *
     * @param stg       {@code statusStg1..8} (-1 when the quest has not touched the flag)
     * @param scarsDone whether all six scar reactors in the tower are already lit
     */
    public static int middleStage(int[] stg, boolean scarsDone) {
        for (int stage = 1; stage <= 6; stage++) {
            if (!cleared(stage, stg[stage])) {
                return stage;
            }
        }
        if (stg[7] != 1) {
            // Stage 7 is two pieces of work under one flag: light the six scars in the tower,
            // then settle Papa Pixie's room, whose spring is what actually sets statusStg7.
            return scarsDone ? PAPA_STAGE : SCARS_STAGE;
        }
        if (stg[8] != 1) {
            return STATUE_STAGE;
        }
        return -1;
    }

    /** Whether a stage's flag has reached the value written when the stage clears. */
    private static boolean cleared(int stage, int flag) {
        // Stage 3 is the one stage whose cleared value is not 1 (the music box sets 0, Eak sets 2).
        return stage == 3 ? flag >= 1 : flag == 1;
    }

    // Storage drops its prize on clear; the other rooms expose a box to break. The scars
    // are placed in a different order than the rooms.
    private static final List<StatuePrize> STATUE_PRIZES = List.of(
            new StatuePrize(2, OrbisPqData.STAGE_STORAGE, -1, OrbisPqData.STATUE_PIECE_2, 2008005),
            new StatuePrize(3, OrbisPqData.STAGE_MUSIC, OrbisPqData.MUSIC_STONE_REACTOR, 4001046, 2008000),
            new StatuePrize(4, OrbisPqData.STAGE_SEALED, OrbisPqData.SEALED_STONE_REACTOR, 4001047, 2008002),
            new StatuePrize(6, OrbisPqData.STAGE_UP, OrbisPqData.LEVER_STONE_REACTOR, 4001049, 2008001));

    /** Eak reveals the box before CLEAR. Leave assignment and movement on the bots' own ticks. */
    public static void onStageCleared(PartyQuestStageClearedEvent event) {
        MapleMap room = event.map();
        for (var prize : STATUE_PRIZES) {
            if (prize.mapId == room.getId() && prize.reactorId >= 0 && room.getEventInstance() == event.instance()) {
                PqActions.wakeRoomBots(room, event.instance().getPlayers(), GrindTickRegistry.TICK_MS);
                return;
            }
        }
    }

    static final class StatuePrize {
        final int stage;
        final int mapId;
        final int reactorId; // -1 when the room drops its prize without a swing
        final int[] loot;
        private final int scarId;
        private final String clearFlag;
        private final String collectedFlag;

        private StatuePrize(int stage, int mapId, int reactorId, int itemId, int scarId) {
            this.stage = stage;
            this.mapId = mapId;
            this.reactorId = reactorId;
            this.loot = new int[]{itemId};
            this.scarId = scarId;
            this.clearFlag = "statusStg" + stage;
            this.collectedFlag = "solomapling.opq.collected." + itemId;
        }

        boolean collected(EventInstanceManager instance) {
            return instance.getProperty(collectedFlag) != null;
        }

        boolean heldByTeam(EventInstanceManager instance) {
            return instance.getPlayers().stream().anyMatch(member -> PqActions.countItem(member, loot[0]) > 0);
        }

        private boolean pending(EventInstanceManager instance) {
            if (!cleared(stage, instance.getIntProperty(clearFlag)) || collected(instance)) return false;
            if (!heldByTeam(instance)) {
                // A run may already have this piece in the statue when its bots join or restart.
                var tower = instance.getMapInstance(OrbisPqData.TOWER_MAP);
                Reactor scar = tower == null ? null : tower.getReactorById(scarId);
                if (scar == null || scar.getState() < 1) {
                    if (reactorId >= 0 || tower == null) return true;
                    // The storage prize may already be on the tower floor. Let statue work
                    // recover it instead of sending a collector back to the empty storage room.
                    if (tower.getItems().stream().noneMatch(object -> object instanceof MapItem drop
                            && !drop.isPickedUp() && drop.getItem() != null && drop.getItemId() == loot[0])) return true;
                }
            }
            // Keep the pickup confirmed once the carrier drops the piece on the statue trigger.
            instance.setProperty(collectedFlag, "true");
            return false;
        }
    }

    static StatuePrize pendingStatuePrize(EventInstanceManager instance) {
        for (var prize : STATUE_PRIZES) {
            if (prize.pending(instance)) return prize;
        }
        return null;
    }

    static boolean carriesStatuePiece(Character bot) {
        for (int id = OrbisPqData.STATUE_FRAGMENT_FIRST; id <= OrbisPqData.STATUE_FRAGMENT_LAST; id++) {
            if (PqActions.countItem(bot, id) > 0) return true;
        }
        return PqActions.countItem(bot, OrbisPqData.STATUE_PIECE_8) > 0;
    }

    // =========================================================================
    // Stage 1 - walkway: kill 9300045..9300047 for 30 of 4001050
    // =========================================================================

    static final int[] WALKWAY_LOOT = {OrbisPqData.STATUE_PIECE_1};

    // =========================================================================
    // Stage 4 - sealed room: stand in the three areas
    // =========================================================================

    /**
     * Put this bot on the platform the party's current candidate assigns to it.
     *
     * <p>The quest picks three numbers summing to 3 and compares them against the player count
     * inside each rectangle, so the party has to stand <em>exactly</em> so. Those numbers are
     * published as {@code stage4_0..2}; this searches the space instead - every spread of three
     * bodies over three platforms is a candidate, walked in a fixed order
     * ({@link PositionCombination}), and a candidate leaves the walk only when a talk provably
     * judged it wrong - with each round allowed to peek at the published numbers, 0% on the
     * first and 0.5% more after every failed one.
     *
     * <p>{@code index} is this bot's slot among the bots taking part.
     *
     * @return the candidate to announce to the players who still need to take a spot
     */
    public static PositionCombination.Plan standOnSealedPlatform(Character bot, int index) {
        return PositionCombination.standOn(bot, index, sealedCandidates(),
                OrbisPqData.SEALED_AREA_RECTS, null,
                PositionCombination.countsAnswer("stage4_0", "stage4_1", "stage4_2"),
                () -> PqActions.waitNearPuzzleNpc(bot, OrbisPqData.EAK));
    }

    /**
     * Every way to put the room's three bodies on its three platforms.
     *
     * <p>The script accepts any layout whose total is exactly three
     * ({@code total != 3 -> "There needs to be exactly 3 players on these platforms"}), so the
     * space is the ten compositions of 3 into 3 parts - (3,0,0), (2,1,0) and so on - NOT the six
     * one-per-platform permutations. Getting this wrong would hide most of the answers: a party
     * that has to put all three bodies on one platform would never present it.
     */
    static List<PositionCombination.Candidate> sealedCandidates() {
        List<PositionCombination.Candidate> out = new java.util.ArrayList<>();
        for (long[] pattern : PositionCombination.countCandidates(
                OrbisPqData.SEALED_PLAYERS, OrbisPqData.SEALED_PLAYERS)) {
            List<Point> spots = new java.util.ArrayList<>(OrbisPqData.SEALED_PLAYERS);
            for (int area : PositionCombination.areasOf(pattern[0])) {
                spots.add(OrbisPqData.SEALED_AREAS[area]);
            }
            out.add(new PositionCombination.Candidate(pattern[0], spots));
        }
        return out;
    }

    // =========================================================================
    // Stage 5 - lounge: kill 9300041..9300043 for 40 of 4001052, plus the room-604 reactors
    // =========================================================================

    static final int[] LOUNGE_LOOT = {OrbisPqData.STATUE_PIECE_5};

    /** Work this visit's drops before breaking another reactor or walking out. */
    public static boolean gatherLounge(Character bot) {
        if (PqActions.reactorBeatArmed(bot)
                || PqActions.collectPartyQuestLoot(bot, LOUNGE_LOOT) != PqActions.LootBeat.NONE
                || bot.getMap().countMonsters() > 0) return false;
        var room = bot.getMap();
        return room.getId() != OrbisPqData.LOUNGE_BOX_ROOM || !PqActions.workBonusBoxes(bot, room,
                OrbisPqData.LOUNGE_REACTOR, OrbisPqData.LOUNGE_REACTOR);
    }

    // =========================================================================
    // Stage 7 - assemble the statue in the tower, then settle Papa Pixie's room
    // =========================================================================

    static final int[] PAPA_PRIZE_LOOT = {OrbisPqData.STATUE_PIECE_8};
    private static final String PAPA_SPRING_SEED = "solomapling.opq.papaSpringSeed";

    enum PapaPhase {
        POTS(OrbisPqData.PAPA_MEDAL, OrbisPqData.PAPA_TRAP_ITEM, OrbisPqData.PAPA_SEED),
        TRAP(OrbisPqData.PAPA_TRAP_ITEM, OrbisPqData.PAPA_SEED),
        BOSS(),
        SPRING(OrbisPqData.PAPA_SEED);

        final int[] loot;

        PapaPhase(int... loot) {
            this.loot = loot;
        }
    }

    static PapaPhase papaPhase(MapleMap room) {
        var papa = room.getMonsterById(OrbisPqData.PAPA_MOB_LOW);
        if (papa != null && papa.isAlive()) return PapaPhase.BOSS;
        // The trap stays spent after Papa dies, including while the root is still dropping.
        for (Reactor trap : room.getReactorsByIdRange(OrbisPqData.PAPA_TRAP, OrbisPqData.PAPA_TRAP)) {
            if (trap.getState() > 0) return PapaPhase.SPRING;
        }
        // The pots also stop accepting medals as soon as the dark flower appears.
        return room.getSummonState() ? PapaPhase.POTS : PapaPhase.TRAP;
    }

    static boolean papaSpringPlanted(MapleMap room) {
        Reactor spring = room.getReactorById(OrbisPqData.PAPA_SPRING_REACTOR);
        return spring != null && spring.getState() > 0;
    }

    /**
     * Feed Papa Pixie's item-triggered reactors; the combat sweep supplies their items.
     *
     * <p>The reactors start at {@code type 100} and need the matching item dropped inside
     * their box. Feeding a pot ({@code 2001000/2001001}) its medal
     * {@code 4001053} makes the room's mobs appear; those mobs drop the medal the pots take, and
     * the darker one drops {@code 4001074} that the traps ({@code 2001016}) take. Feeding a trap a
     * {@code 4001074} ends the room and brings Papa Pixie ({@code 9300039}) out; he drops the Root
     * of Life ({@code 4001054}). Feeding the spring ({@code 2002003}) grows the grass;
     * breaking it sets {@code statusStg7}.
     *
     * <p>This is the honest limit of a non-leader bot here: the mobs drop each item on whoever
     * kills them, so the bot loots its own share and feeds the reactors exactly as a player does.
     * If another member carries the item, the helper's copy is what the flag needs; the loop just
     * keeps working the room until the flag moves.
     */
    static void feedPapaReactors(Character bot, MapleMap room, EventInstanceManager instance) {
        if (bot.getMap() != room || bot.getEventInstance() != instance) return;
        PapaPhase phase = papaPhase(room);
        if (phase == PapaPhase.BOSS || feedPapaSpring(bot, room, instance)) return;
        if (phase == PapaPhase.SPRING || feedReactor(bot, OrbisPqData.PAPA_TRAP, OrbisPqData.PAPA_TRAP_ITEM)) return;
        if (phase == PapaPhase.POTS && !feedReactor(bot, OrbisPqData.PAPA_POT, OrbisPqData.PAPA_MEDAL)) {
            feedReactor(bot, OrbisPqData.PAPA_POT_ALT, OrbisPqData.PAPA_MEDAL);
        }
    }

    private static boolean feedPapaSpring(Character bot, MapleMap room, EventInstanceManager instance) {
        Reactor spring = room.getReactorById(OrbisPqData.PAPA_SPRING_REACTOR);
        if (spring == null) return false;
        boolean feeding = PqActions.feedReactorStep(bot, spring, OrbisPqData.PAPA_SEED, null)
                == PqActions.FeedResult.WORKING;
        // Read the offering under the same lock the host uses to consume it and grow the grass.
        spring.hitLockReactor();
        try {
            if (spring.getState() > 0) return true;
            MapItem seed = PqActions.findReactorOffering(room, spring.getArea(), OrbisPqData.PAPA_SEED, 1);
            instance.setObjectProperty(PAPA_SPRING_SEED, seed);
            return feeding || seed != null;
        } finally {
            spring.hitUnlockReactor();
        }
    }

    /** The consumed seed identifies the same character in the garden and at the statue base. */
    public static boolean isPapaPlanter(Character bot, EventInstanceManager instance) {
        if (instance == null || bot.getEventInstance() != instance
                || !(instance.getObjectProperty(PAPA_SPRING_SEED) instanceof MapItem seed)
                || !(seed.getDropper() instanceof Character planter) || planter.getId() != bot.getId()) {
            return false;
        }
        seed.lockItem();
        try {
            // A bot's offered stack starts at slot zero. A normal pickup assigns an inventory slot.
            return seed.isPickedUp() && seed.getItem().getPosition() == 0;
        } finally {
            seed.unlockItem();
        }
    }

    /** Feed the first live reactor of a data id its item; false when none is standing. */
    private static boolean feedReactor(Character bot, int reactorDataId, int itemId) {
        int oid = findReactorOid(bot, reactorDataId);
        if (oid < 0) {
            return false;
        }
        return PqActions.feedReactor(bot, oid, itemId);
    }

    /**
     * The oid of the first reactor of a data id that is still armed, or -1 when none is.
     *
     * <p>"Armed" is the engine's own test for an item-triggered reactor: {@code getReactorType()
     * == 100}. Once one has fired it advances past its item state and reads a different type, so
     * it must be skipped - feeding or hitting a spent one does nothing, and a loop that kept
     * picking it would never move on.
     */
    private static int findReactorOid(Character bot, int dataId) {
        return bot.getMap().getAllReactors().stream()
                .filter(r -> r.getId() == dataId && r.isAlive() && r.getReactorType() == 100)
                .mapToInt(r -> r.getObjectId())
                .findFirst().orElse(-1);
    }

    // =========================================================================
    // Statue assembly - six pieces before Papa Pixie, then the last piece on the base
    // =========================================================================

    private static final int DROP_FLOOR_LOOKUP_OFFSET_PX = 85;

    /** Fit carried pieces first; recover misplaced pieces from the leader or the final piece's planter. */
    static void fitStatuePieces(Character bot, MapleMap tower, boolean finalPiece) {
        var instance = tower.getEventInstance();
        if (bot.getMap() != tower) return;
        if (finalPiece && !isPapaPlanter(bot, instance)) {
            PqActions.waitForReactor(bot);
            return;
        }
        int first = finalPiece ? OrbisPqData.STATUE_BASE_REACTOR : OrbisPqData.SCAR_FIRST;
        int last = finalPiece ? OrbisPqData.STATUE_BASE_REACTOR : OrbisPqData.SCAR_LAST;
        var missing = new HashMap<Integer, Point>();
        for (Reactor reactor : tower.getReactorsByIdRange(first, last)) {
            if (!reactor.isAlive() || reactor.getReactorType() != 100) continue;
            var required = reactor.getReactItem(reactor.getEventState());
            if (required == null) continue;
            int itemId = required.getLeft();
            // Start the host's floor search at the top of the trigger. Scar4 has a shelf
            // above its box that catches drops aimed directly at the reactor's position.
            var area = reactor.getArea();
            Point origin = new Point(reactor.getPosition().x, area.y + DROP_FLOOR_LOOKUP_OFFSET_PX);
            if (PqActions.countItem(bot, itemId) < required.getRight()) {
                Point floor = tower.calcDropPos(new Point(origin), origin);
                if (area.contains(floor)) missing.put(itemId, floor);
            } else if (PqActions.feedReactorStep(bot, reactor, itemId, origin)
                    == PqActions.FeedResult.WORKING) return;
        }
        if (missing.isEmpty() || bot.getMap() != tower || (!finalPiece && carriesStatuePiece(bot))) return;
        Character dropper = finalPiece ? bot : (instance == null ? null : instance.getLeader());
        var loot = dropper == null ? PqActions.LootBeat.NONE : PqActions.collectMisplacedOfferings(bot, missing, dropper);
        if (loot == PqActions.LootBeat.PICKED_UP) {
            SocialCommands.BotSpeak(bot, BotMessages.get("opq.statue_piece_recovered"));
        } else if (loot == PqActions.LootBeat.NONE) {
            PqActions.waitForReactor(bot);
        }
    }

    // =========================================================================
    // helpers
    // =========================================================================

    /** One combat beat. A pickup walk owns steering but must not suppress a swing in range. */
    static void fightAndCollect(Character bot, int[] loot) {
        if (loot.length == 0) {
            PqActions.stopPartyLoot(bot);
        } else if (PqActions.collectPartyQuestLoot(bot, loot) != PqActions.LootBeat.NONE) {
            PqActions.attack(bot);
            return;
        }
        PqActions.seekAndAttack(bot);
    }
}
