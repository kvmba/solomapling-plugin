package soloMapling.ArtificialPlayer.BotTypes.Zakum;

/**
 * Zakum PQ (the "trials" before Zakum) as its own scripts define it.
 *
 * <p>A mine full of crates. Every room is reactors and nothing else - no monsters at all -
 * and what the party is after is the Fire Ore they yield, which Aura forges into the pendant
 * that lets the party through to Zakum. The exit portal states the bar itself: it refuses
 * while the instance is not cleared, and the instance is cleared when the ore is handed over.
 *
 * <p>That makes this the reactor quest with the least reading to do: break the crates,
 * collect what falls out, and hand it over - and the hand-over, as everywhere else, wants the
 * item in the inventory of whoever talks to the NPC.
 *
 * <p>Sources:
 * <ul>
 *   <li>{@code scripts/event/ZakumPQ.js} - {@code minPlayers 1}, {@code maxPlayers 6},
 *       levels 50+, maps 280010000..280011006</li>
 *   <li>{@code scripts/npc/2030008.js} - the Fire Ore turn-in and the pendant forge</li>
 *   <li>{@code scripts/portal/Zakum03.js} - the exit, which names the requirement</li>
 *   <li>{@code wz/Map.wz/Map/Map9/2800100xx.img.xml} - the crate reactors, which carry no
 *       scripts: the mechanic is the state change</li>
 * </ul>
 */
public final class ZakumPqData {

    private ZakumPqData() {
    }

    public static final int RECRUIT_MAP = 211042300;
    public static final int ENTRY_MAP   = 280010000;
    public static final int LAST_MAP    = 280011006;

    public static final int MIN_PLAYERS = 1;
    public static final int MAX_PLAYERS = 6;
    public static final int MIN_LEVEL = 50;

    public static final int[] CRATES = {2118000, 2118001, 2112012, 2112013};
    /** The final chest in 280011005 consumes a stack of seven mine keys. */
    public static final int ORE_CHEST = 2112014;
    public static final int MINE_KEY = 4001016;
    static final int KEYS_REQUIRED = 7;
    static final int INNER_HUB = 280011000;
    static final int ORE_ROOM = 280011005;
    static final int[] KEY_CRATES = {2112004, 2112011};

    // The routes start at the entrance; the inner mine has a one-way return to it.
    static final int[] ORE_ROUTE = {280010070, 280010071, INNER_HUB, ORE_ROOM};
    static final int[][] KEY_ROUTES = {
            {280010110}, {280010140}, {280010040, 280010041}, {280010090, 280010091},
            {280010070, 280010071, INNER_HUB, 280011002},
            {280010070, 280010071, INNER_HUB, 280011003}, ORE_ROUTE
    };

    static int nextMineRoom(int here, int[] route) {
        if (route != null) {
            if (here == ENTRY_MAP) return route[0];
            for (int i = 0; i < route.length - 1; i++) {
                if (here == route[i]) return route[i + 1];
            }
        }
        if (here > INNER_HUB) return INNER_HUB;
        if (here < INNER_HUB && here % 10 == 1) return here - 1;
        return ENTRY_MAP;
    }

    /**
     * The ore the turn-in wants, and the piece Aura forges for each member after it.
     *
     * <p>4001018 ("Fire Ore") is what Aura checks on the leader; 4031061/4031062 are the
     * refined pieces he hands OUT afterwards - they never drop, and chasing them instead of
     * the ore is what left the bot breaking crates forever while the exit stayed shut.
     */
    public static final int FIRE_ORE = 4001018;
    public static final int FIRE_ORE_REFINED = 4031061;
    public static final int PENDANT = 4001017;

    public static boolean isQuestRoom(int mapId) {
        return mapId >= ENTRY_MAP && mapId <= LAST_MAP;
    }
}
