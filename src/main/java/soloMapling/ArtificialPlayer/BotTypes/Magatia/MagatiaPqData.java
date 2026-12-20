package soloMapling.ArtificialPlayer.BotTypes.Magatia;

/**
 * Magatia PQ ("Romeo and Juliet", both the Alcadno and Zenumist versions) as its own scripts
 * define it.
 *
 * <p>Sources:
 * <ul>
 *   <li>{@code scripts/event/MagatiaPQ_A.js} (and {@code _Z}) - the seven stages, the
 *       {@code statusStgN} flags, {@code stage6_combN}, and the Yulete properties</li>
 *   <li>{@code scripts/npc/2112003.js} etc. - the stage NPCs</li>
 *   <li>{@code scripts/npc/2112007.js} / {@code 2112013.js} - the stage-1 gates</li>
 *   <li>{@code scripts/portal/jnr4_r1.js} - the stage-5 area check</li>
 * </ul>
 */
public final class MagatiaPqData {

    private MagatiaPqData() {
    }

    // =========================================================================
    // Maps
    // =========================================================================

    public static final int RECRUIT_MAP_A = 261000021; // Alcadno
    public static final int RECRUIT_MAP_Z = 261000011; // Zenumist

    // The two versions run in parallel map ranges: Alcadno in 92611xxxx, Zenumist in 92610xxxx.
    // They share every mechanic (same statusStgN flags, same stage6_combN keys), so one bot plays
    // either - but it has to recognise both ranges, or a Zenumist run looks like "not in a quest".
    public static final int ENTRY_MAP_A = 926110000;
    public static final int LAST_MAP_A  = 926110600;
    public static final int ENTRY_MAP_Z = 926100000;
    public static final int LAST_MAP_Z  = 926100600;

    /** The two collection rooms in each version, whose monsters can respawn after clearing. */
    public static final int BEAKER_ROOM_A = 926110100;
    public static final int BEAKER_ROOM_Z = 926100100;
    public static final int DOCUMENT_ROOM_A = 926110200;
    public static final int DOCUMENT_ROOM_Z = 926100200;

    /** The document side rooms and Yulete's office (Alcadno range). */
    public static final int SUB_ROOM_201 = 926110201;
    public static final int SUB_ROOM_202 = 926110202;
    public static final int SUB_ROOM_203 = 926110203;

    public static final int MIN_PLAYERS = 4;
    public static final int MAX_PLAYERS = 4;
    /** The host events' own level band ({@code MagatiaPQ_A.js} / {@code MagatiaPQ_Z.js}: 71-85). */
    public static final int MIN_LEVEL = 71;
    public static final int MAX_LEVEL = 85;

    // =========================================================================
    // Stage 6 - personal portal lanes
    // =========================================================================

    public static final int STAGE_6_SLOTS = 4;

    // =========================================================================
    // Investigation, Yulete and the captive
    // =========================================================================

    static final int BOOK_COUNT = 26;
    private static final String[] BOOK_KEYS = new String[BOOK_COUNT];
    static {
        for (int slot = 0; slot < BOOK_KEYS.length; slot++) BOOK_KEYS[slot] = "stg1_b" + slot;
    }

    static String bookKey(int objectId) {
        return BOOK_KEYS[objectId % BOOK_KEYS.length];
    }

    static final int BOOK_A = 2112013;
    static final int BOOK_Z = 2112007;
    static final int YULETE_A = 2112010;
    static final int YULETE_Z = 2112000;
    static final int YULETE_ALERT_RADIUS = 310;
    static final int CAPTIVE_A = 9300138;
    static final int CAPTIVE_Z = 9300137;
    static final int CAPTIVE_ATTACKER = 9300150;

    public static final String YULETE_TIMEOUT = "yuleteTimeout";
    public static final String YULETE_TALKED = "yuleteTalked";
    public static final String YULETE_PASSED = "yuletePassed";
    public static final String LETTER_DELIVERED = "npcShocked";
    public static final int ROMEO_LETTER = 4001130;
    public static final int JULIET_LETTER = 4001131;

    /** Only the two documents require a leader turn-in. */
    public static final int[] QUEST_ITEMS = {ROMEO_LETTER, JULIET_LETTER, 4001132, 4001133, 4001134, 4001135};

    /** The party can still defeat the boss after losing the captive. */
    public static final String ESCORT_FAIL = "escortFail";

    /**
     * A map is one of the quest's rooms if it falls in either version's run: the Alcadno range
     * ({@code 92611xxxx}) or the Zenumist one ({@code 92610xxxx}). Both are needed - the bot is
     * spawned from both lobbies.
     */
    public static boolean isQuestRoom(int mapId) {
        return (mapId >= ENTRY_MAP_A && mapId <= LAST_MAP_A)
                || (mapId >= ENTRY_MAP_Z && mapId <= LAST_MAP_Z);
    }
}
