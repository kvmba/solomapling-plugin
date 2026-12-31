package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.MapManager;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Rope;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.CrimsonwoodPQBot;

import java.awt.*;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static soloMapling.DebugUtilities.debugprint;

// Ported from GreenCatMS. Credit: NutNNut.
final class BotNavigationGraphProvider {
    private static final Logger log = LoggerFactory.getLogger(BotNavigationGraphProvider.class);

    // 47: forbidFallDown footholds stay solid during down-jump grace (landing predictions
    //     change on maps with stacked platforms) — caches must rebuild.
    // 48: WZ info/fs reinterpreted as slipperiness (was a bogus ground-speed scale): walk
    //     step on fs maps jumps back to full speed, runways stretch by 1/fs.
    // 49: down-jumps capped at DOWN_JUMP_MAX_DROP_PX (client probes a bounded range below;
    //     Orbis-tower-style 860px down-jump edges must disappear).
    // 50: indexed ground lookups (findBelowIndexed) - tie-breaks between overlapping footholds
    //     can differ from the tree's traversal order (Ellinia: 2 of 5151 edges).
    // 54: client-true landings — touchdown halves carried momentum (packet fit), so slippery
    //     post-landing brake sims stop in ~1/4 the distance and previously-rejected icy hop
    //     edges (El Nath 267->277->278->279) become stable.
    // 55: disasm-true air control (CVecCtrl::CalcFloat @ 0x9b2c3c) — input only nudges vx
    //     inside an 8.93 x fs px/s band (no walkSpeed air cap; counter-strafe pins at the
    //     band edge) and no-input flight drags 1 x fs (100 x fs at terminal fall). Committed
    //     arcs still fly the launch key held, so constant-stepX arc sims stay exact.
    // 79: walk-off drops require a landing from the actual takeoff.
    // 78: wall-clamped falls land on floors on the bot's side of a shared wall endpoint.
    // 77: a launch on a wall face cannot enter its solid side, but may still leave the wall.
    // 76: limit seam wall checks to the connection; a tiny ledge's far wall is not on its seam.
    // 75: walk regions and WALK edges honor the runtime wall collision at foothold seams.
    // 80: walk-offs replay the live contact and pixel snap, and require the runway to start in its own region.
    // 82: bake rope/ladder grabs along each flight segment, using the same sweep as the driver.
    // 83: reject portal entries on floors beyond the host's portal-use range.
    // 84: retain physical descents onto platforms whose only other entrance is a class-skill blink.
    // 85: keep straight down-jump alternatives to jumps and walk-offs onto isolated shelves.
    // 86: v95 down-jump windows, source-only pass-through, and mage descents on no-down-jump maps.
    // 88: coalesce adjacent down-jump windows that land in the same walk region.
    // 89: recover missing stair jumps that require releasing the key on landing.
    // 90: exclude reverse-facing outlines from walk regions and index regions with local portals.
    // 91: mage blinks between adjacent wall-separated cells (Magatia's document room).
    // 92: keep diverging branches at a shared foothold endpoint on separate walk surfaces.
    // 93: exclude vertical rope/ladder entries from platforms too far above the head.
    // 94: short stair jumps with opposite input during flight.
    // 95: overlapping ladder grips, staggered mage cells and Flash Jump gaps in Crimsonwood.
    private static final int GRAPH_VERSION = 95;
    // 74: a walk-off (DROP) edge whose live walk returns null is no longer fallback-baked when the walk stalled ON SOLID GROUND instead of at a real ledge - BotPhysicsEngine.classifyWalkOffStall walks the direction to its furthest walkable pixel and asks the executor own wall predicate there (a stall pixel itself is momentum-dependent and can sit outside the wall band). Two shapes, one failure: 药店 220000002 f1 pins against the map VR side bound, 玩具塔 1层 221020000 floors pin against the end of the authored footholds (x=+-265, well inside VR +-400). Both baked an unexecutable drop, so the bot walked to the edge, stalled, the rescue hop landed it back and the route re-chose the same edge forever. Verified across 20 maps / 78 stalled ends: 0 executable edges removed, 0 unreachable ground pairs added, remaining false-keeps 3 (211000000 overlapping-foothold layer ambiguity, conservative). Edge sets change, so caches must rebuild.  73: the nav graph is CLASS-NEUTRAL again - TELEPORT edges are baked for every profile and filtered per body at query time, so one map is ONE cache file (72 parked a per-class file next to it: `-tp0`/`-tp1`, which doubled the cold-start bakes). Key and filename therefore lose the blink dimension, and old files must not be reused. 72: TELEPORT edges - a 2nd-job+ mage's graph now carries the 快速移动 blinks it can really perform (upward steps only: down is DROP, sideways is WALK), keyed on the profile's blink flag so a warrior's graph never contains them. Baked edge sets change, so caches must rebuild. 71: insetJumpLaunchWindow keeps an INTERIOR thin window's whole validated span instead of collapsing it to the centre pixel (only an edge-pressed window still collapses) - a one-pixel takeoff is stepped straight over by a full-speed bot, which then paces in front of the point (LPQ stage 8's dense stairs: fh210->fh251 has a 4px valid span and the bot swayed at x=41..43 until the rescue hop). Edge.launchMinX/Max are serialized, so the window change must invalidate caches. 70: directional walk-off (DROP) edges are gated on the LIVE walk-off simulation, not on a ballistic fall fired from the authored ledge pixel - where the ledge gap is inside one walk step (LPQ stage 8 crates, 922010800: 8px gap vs a 6px step) the bot walks across instead of falling, so the baked descent was unexecutable and its route ping-ponged between two rows (the crate-stair sway). A dropped edge also re-validates the landing against the ledge it leaves. Landing/walk-off sets change, so caches must rebuild. 69: resolveAirCollision breaks a LAND/WALL progress TIE toward the LAND when that floor spans the wall's clamp pixel (the bot's own side) - a fall crossing a floor row at the wall's exact column used to clamp onto the wall face at (or past) the row's height and then fall through the row (LPQ stage 3's wall column x=-265 over the y=242 pit); a tie landing beyond the wall face still stops at the wall. Landing predictions change, so caches must rebuild. 68: JUMP edges carry the PRE-INSET validated launch span; the executor's ±walkStep launch phase is clamped to it (collapsed windows' phase band used to re-reach pixels the builder rejected — arcs landed two floors down, the LPQ stage-1 shelf chase fell and looped: "追怪但不跳上平台打"); 67: one-way-island repair - shelves with no inbound edge (the LPQ stage-1 tower's -2288/-1924 mob rows: >DOWN_JUMP_MAX_DROP_PX from above, jump-gap unsimulable, no rope) get an escapable-landing-gated straight-drop edge from the row above, so mobs on them stay pathable and the chase never degrades to pacing the floor above; 66: flight bound clamped to the standable foothold AABB (was max(VR, tree bounds)) - arcs that crossed the platform edge into a map's full-height no-foothold VR margin (Eos Tower 920010100's x=220..359 band) free-fell forever; the tightened boundary invalidates baked arcs that reached past the standable extent (old v65 caches parked in dead v65/); 65: dead-region arc prune - DROP/JUMP arcs landing in regions the bot can never leave are cut to a fixpoint (the escape-hatch deep drop must not land the bot in a one-way pit: LPQ stage 3's y-242 pit under a forbidFallDown stage row); 64: escape-hatch deep-drop edge (a region with no capped descent edge gets one full-descent straight drop to its deepest landing, dead ends like the 玩具塔 floor-1 R5 vanish); 51: kinetic slippery model + snowshoes; 52: brake-to-stop landings; 53: glide-unless-edge stop policy (slipperyStopDir); 56: uncap straight-drop launch windows (full droppable span, no +/-20 fragmentation); 57: remove the (empirically wrong) 300px down-jump drop cap - down-jumps fall until landing; 58: rope-grab reach counts descent below the ledge (mid-rope jump-grabs from adjacent platforms); 59: fall-sim caps to map height not 1500ms - long single-fall descents (tall shafts: Ellinia tree, Perion) now generate DROP/JUMP/ROPE edges; 60: re-cap drops for organic descent - walk-offs capped at MAX_DROP_PX, down-jumps at the tighter DOWN_JUMP_MAX_DROP_PX, and down-jumps carry DOWN_JUMP_COST_PENALTY_MS so the pathfinder prefers ropes/walk-offs over plummeting an entire vertical map; 61: widened rope top-exit probe (BotPhysicsEngine.findTopExitLanding) - accept a step-off foothold slightly above/below the rope top and a few px off-axis, so uneven/slanted ladder heads mint a clean CLIMB step-off edge instead of only ballistic top jump-offs; 62: cache filename now encodes snowShoes (the 4th key dimension) - old three-dimension filenames are unreadable by design, and the bump parks them in a dead v61/ directory that can be deleted wholesale; 63: inset every JUMP launch window by one walk step before stamping it on the edge - an edge-pressed window let the executor's +/-walkStep launch phase overfly a small platform and the bot fall to the bottom

    // Walk-offs keep their own distance policy. Legal down-jumps are always considered but
    // carry an extra routing cost, especially when they would skip a long climb.
    private static final int MAX_DROP_PX = 300;
    private static final int LONG_DOWN_JUMP_PX = 200;
    private static final int DOWN_JUMP_COST_PENALTY_MS = 2000;
    private static final int ENDPOINT_ANCHOR_SPACING_PX = 10;
    private static final int SAME_SOLID_NEST_GAP_PX = 8;
    private static final int ROPE_ANCHOR_INTERVAL_PX = 30;
    private static final int JUMP_POST_LANDING_STABILITY_TICKS = 3;
    private static final int MAX_PROFILED_JUMP_REGIONS = 5;
    private static final int FAST_WARMUP_MAX_FOOTHOLDS = 200;
    // The on-disk cache root. Deliberately NOT final, with the accessors below as the supported
    // seam: a test must be able to redirect this away from the server's real working directory.
    // (Poking a static final Path through sun.misc.Unsafe is unsound — once the JIT has
    // constant-folded the field the write is simply not observed, which is how the cache test
    // silently wrote the REAL cache directory under a warm JVM.)
    private static volatile Path CACHE_DIR = defaultCacheDir();

    private static Path defaultCacheDir() {
        return Path.of("cache", "bot-nav", "v" + GRAPH_VERSION);
    }

    /** The cache root currently in effect (the real directory in production). */
    static Path cacheDir() {
        return CACHE_DIR;
    }

    /** Redirect the cache root — the supported test seam (see the field note). */
    static void setCacheDir(Path dir) {
        CACHE_DIR = dir;
    }
    private static final Map<GraphCacheKey, BotNavigationGraph> GRAPHS = new ConcurrentHashMap<>();
    // mapId -> the GraphCacheKeys cached for that map. GRAPHS is keyed by (map, speed, jump, snowshoes),
    // but the three hottest lookups (peekGraph(MapleMap), peekClosestGraph, peekBestGraph) only know the
    // mapId and had to scan the whole cache linearly. At ~1000 cached graphs that measured ~9.2us per
    // call, and peekBestGraph runs on every movement tick (20/s per observed bot, 4/s per coarse bot):
    // ~3.7% of a core at 1000 moving bots. This index turns those scans into a small per-map walk.
    // Maintained at both GRAPHS write sites (rebuildGraph and the async warm/load task).
    private static final Map<Integer, Set<GraphCacheKey>> GRAPH_KEYS_BY_MAP_ID = new ConcurrentHashMap<>();
    private static final Map<GraphCacheKey, GraphLoad> PENDING_GRAPHS = new ConcurrentHashMap<>();
    private static final Map<GraphCacheKey, GraphBuildReport> LAST_BUILD_REPORTS = new ConcurrentHashMap<>();
    private static final Map<Integer, Set<Integer>> COLLIDABLE_WALL_IDS_BY_MAP_ID = new ConcurrentHashMap<>();
    private static final Map<Integer, Set<Integer>> COLLIDABLE_FROM_BELOW_IDS_BY_MAP_ID = new ConcurrentHashMap<>();
    private static final ThreadLocal<BuildProfileBuilder> ACTIVE_BUILD_PROFILE = new ThreadLocal<>();
    // Small fixed pools rather than single threads, so different maps bake in parallel.
    //
    // A single thread serialised them: warmGraphsForRouteAsync runs its loop ON the warmup thread
    // and queues each map's build to that same thread, so a route's maps were built one after
    // another no matter how many cores are free. Building is deduplicated per key by
    // PENDING_GRAPHS below, so parallel workers never build the same graph twice.
    private static final ExecutorService GRAPH_WARMUP_EXECUTOR = newFixedPool("bot-nav-graph-warmup");
    private static final ExecutorService FAST_GRAPH_WARMUP_EXECUTOR = newFixedPool("bot-nav-graph-warmup-fast");

    private static ExecutorService newFixedPool(String name) {
        return Executors.newFixedThreadPool(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())),
                r -> {
                    Thread thread = new Thread(r, name);
                    thread.setDaemon(true);
                    return thread;
                });
    }

    private record GraphCacheKey(int mapId, int totalSpeedStat, int totalJumpStat, boolean snowShoes) {
        static GraphCacheKey from(int mapId, BotMovementProfile profile) {
            BotMovementProfile effective = profile == null ? BotMovementProfile.base() : profile;
            return new GraphCacheKey(mapId, effective.totalSpeedStat(), effective.totalJumpStat(),
                    effective.snowShoes());
        }
    }

    /* Snowshoes only change physics on slippery ground (fs < 1): strip the flag everywhere
     *  else so a snowshoe-wearing bot shares the normal map graphs instead of duplicating them. */
    private static BotMovementProfile canonicalProfile(MapleMap map, BotMovementProfile profile) {
        if (profile == null || !profile.snowShoes() || BotPhysicsEngine.slipperyGround(map)) {
            return profile;
        }
        return new BotMovementProfile(profile.totalSpeedStat(), profile.totalJumpStat(), false,
                profile.teleport());
    }

    static final class GraphBuildReport {
        final long buildAnchorPointsNs;
        final int mapId;
        final int totalSpeedStat;
        final int totalJumpStat;
        final int footholdCount;
        final int walkableFootholdCount;
        final int ropeCount;
        final int regionCount;
        final int totalEdgeCount;
        final int walkEdgeCount;
        final int jumpEdgeCount;
        final int dropEdgeCount;
        final int climbEdgeCount;
        final int portalEdgeCount;
        final int teleportEdgeCount;
        final long collectFootholdsNs;
        final long buildRegionsNs;
        final long addRopeRegionsNs;
        final long buildFeatureXsNs;
        final long buildWalkEdgesNs;
        final long buildDropEdgesNs;
        final long buildJumpEdgesNs;
        final long buildRopeEntryEdgesNs;
        final long buildRopeExitEdgesNs;
        final long buildPortalEdgesNs;
        final long totalBuildNs;
        final long jumpSampleCount;
        final long jumpCacheHitCount;
        final long jumpCacheMissCount;
        final long jumpBoundaryRefineProbeCount;
        final List<JumpRegionProfile> slowestJumpRegions;

        GraphBuildReport(int mapId,
                         int totalSpeedStat,
                         int totalJumpStat,
                         int footholdCount,
                         int walkableFootholdCount,
                         int ropeCount,
                         int regionCount,
                         int totalEdgeCount,
                         int walkEdgeCount,
                         int jumpEdgeCount,
                         int dropEdgeCount,
                         int climbEdgeCount,
                         int portalEdgeCount,
                         int teleportEdgeCount,
                         long buildAnchorPointsNs,
                         long collectFootholdsNs,
                         long buildRegionsNs,
                         long addRopeRegionsNs,
                         long buildFeatureXsNs,
                         long buildWalkEdgesNs,
                         long buildDropEdgesNs,
                         long buildJumpEdgesNs,
                         long buildRopeEntryEdgesNs,
                         long buildRopeExitEdgesNs,
                         long buildPortalEdgesNs,
                         long totalBuildNs,
                         long jumpSampleCount,
                         long jumpCacheHitCount,
                         long jumpCacheMissCount,
                         long jumpBoundaryRefineProbeCount,
                         List<JumpRegionProfile> slowestJumpRegions) {
            this.buildAnchorPointsNs = buildAnchorPointsNs;
            this.mapId = mapId;
            this.totalSpeedStat = totalSpeedStat;
            this.totalJumpStat = totalJumpStat;
            this.footholdCount = footholdCount;
            this.walkableFootholdCount = walkableFootholdCount;
            this.ropeCount = ropeCount;
            this.regionCount = regionCount;
            this.totalEdgeCount = totalEdgeCount;
            this.walkEdgeCount = walkEdgeCount;
            this.jumpEdgeCount = jumpEdgeCount;
            this.dropEdgeCount = dropEdgeCount;
            this.climbEdgeCount = climbEdgeCount;
            this.portalEdgeCount = portalEdgeCount;
            this.teleportEdgeCount = teleportEdgeCount;
            this.collectFootholdsNs = collectFootholdsNs;
            this.buildRegionsNs = buildRegionsNs;
            this.addRopeRegionsNs = addRopeRegionsNs;
            this.buildFeatureXsNs = buildFeatureXsNs;
            this.buildWalkEdgesNs = buildWalkEdgesNs;
            this.buildDropEdgesNs = buildDropEdgesNs;
            this.buildJumpEdgesNs = buildJumpEdgesNs;
            this.buildRopeEntryEdgesNs = buildRopeEntryEdgesNs;
            this.buildRopeExitEdgesNs = buildRopeExitEdgesNs;
            this.buildPortalEdgesNs = buildPortalEdgesNs;
            this.totalBuildNs = totalBuildNs;
            this.jumpSampleCount = jumpSampleCount;
            this.jumpCacheHitCount = jumpCacheHitCount;
            this.jumpCacheMissCount = jumpCacheMissCount;
            this.jumpBoundaryRefineProbeCount = jumpBoundaryRefineProbeCount;
            this.slowestJumpRegions = new ArrayList<>(slowestJumpRegions);
        }
    }

    record JumpRegionProfile(int regionId,
                             int width,
                             int sampleCount,
                             int edgeCount,
                             int cacheHits,
                             int cacheMisses,
                             long elapsedNs) {
    }

    private static final class BuildProfileBuilder {
        private long buildAnchorPointsNs;
        private final int mapId;
        private final int totalSpeedStat;
        private final int totalJumpStat;
        private final long buildStartedAtNs = System.nanoTime();
        private int footholdCount;
        private int walkableFootholdCount;
        private int ropeCount;
        private int regionCount;
        private int totalEdgeCount;
        private int walkEdgeCount;
        private int jumpEdgeCount;
        private int dropEdgeCount;
        private int climbEdgeCount;
        private int portalEdgeCount;
        private int teleportEdgeCount;
        private long collectFootholdsNs;
        private long buildRegionsNs;
        private long addRopeRegionsNs;
        private long buildFeatureXsNs;
        private long buildWalkEdgesNs;
        private long buildDropEdgesNs;
        private long buildJumpEdgesNs;
        private long buildRopeEntryEdgesNs;
        private long buildRopeExitEdgesNs;
        private long buildPortalEdgesNs;
        private long jumpSampleCount;
        private long jumpCacheHitCount;
        private long jumpCacheMissCount;
        private long jumpBoundaryRefineProbeCount;
        private final List<JumpRegionProfile> slowestJumpRegions = new ArrayList<>();

        private BuildProfileBuilder(int mapId, BotMovementProfile movementProfile) {
            this.mapId = mapId;
            this.totalSpeedStat = movementProfile.totalSpeedStat();
            this.totalJumpStat = movementProfile.totalJumpStat();
        }

        private void recordEdge(BotNavigationGraph.EdgeType type) {
            totalEdgeCount++;
            switch (type) {
                case WALK -> walkEdgeCount++;
                case JUMP -> jumpEdgeCount++;
                case DROP -> dropEdgeCount++;
                case CLIMB -> climbEdgeCount++;
                case PORTAL -> portalEdgeCount++;
                case TELEPORT -> teleportEdgeCount++;
            }
        }

        private void recordJumpSample(boolean cacheHit) {
            jumpSampleCount++;
            if (cacheHit) {
                jumpCacheHitCount++;
            } else {
                jumpCacheMissCount++;
            }
        }

        private void recordJumpBoundaryRefineProbe() {
            jumpBoundaryRefineProbeCount++;
        }

        private void recordJumpRegion(JumpRegionProfile profile) {
            slowestJumpRegions.add(profile);
            slowestJumpRegions.sort(Comparator.comparingLong(JumpRegionProfile::elapsedNs).reversed());
            if (slowestJumpRegions.size() > MAX_PROFILED_JUMP_REGIONS) {
                slowestJumpRegions.removeLast();
            }
        }

        private GraphBuildReport finish() {
            return new GraphBuildReport(
                    mapId,
                    totalSpeedStat,
                    totalJumpStat,
                    footholdCount,
                    walkableFootholdCount,
                    ropeCount,
                    regionCount,
                    totalEdgeCount,
                    walkEdgeCount,
                    jumpEdgeCount,
                    dropEdgeCount,
                    climbEdgeCount,
                    portalEdgeCount,
                    teleportEdgeCount,
                    buildAnchorPointsNs,
                    collectFootholdsNs,
                    buildRegionsNs,
                    addRopeRegionsNs,
                    buildFeatureXsNs,
                    buildWalkEdgesNs,
                    buildDropEdgesNs,
                    buildJumpEdgesNs,
                    buildRopeEntryEdgesNs,
                    buildRopeExitEdgesNs,
                    buildPortalEdgesNs,
                    System.nanoTime() - buildStartedAtNs,
                    jumpSampleCount,
                    jumpCacheHitCount,
                    jumpCacheMissCount,
                    jumpBoundaryRefineProbeCount,
                    slowestJumpRegions);
        }
    }

    private record JumpLaunchWindow(int minX, int maxX, int validMinX, int validMaxX,
                                    Point startPoint, Point endPoint, int landingTimeMs) {
    }

    private static final class JumpBuildStats {
        int sampleCount;
        int edgeCount;
        int cacheHits;
        int cacheMisses;
    }

    private record JumpLandingKey(int x, int y, int launchStepX) {
    }

    private static final class JumpLandingCache {
        // A release probe reuses the normal flight, but not its ground steps or window verdicts.
        private final JumpLandingCache held;
        private final boolean brakeInAir;
        private final Map<JumpLandingKey, BotPhysicsEngine.PostLandingJump> hits = new HashMap<>();
        private final Set<JumpLandingKey> misses = new HashSet<>();
        // Full "does a launch here reach that target" verdicts. The same pixel is re-probed by
        // every boundary search and by every anchor's contiguous sweep, so without this a wide
        // region re-derives one answer thousands of times: map 922000000 (one 7087px, 81-segment
        // region) ran 4.6M probes for 29k distinct flight sims, 99.4% of its jump phase wasted.
        private final Map<JumpVerdictKey, Boolean> verdicts = new HashMap<>();

        JumpLandingCache(JumpLandingCache held, boolean brakeInAir) {
            this.held = held;
            this.brakeInAir = brakeInAir;
        }

        boolean releaseOnLanding() {
            return brakeInAir || held != null;
        }
    }

    private record JumpVerdictKey(int regionId, int launchX, int launchStepX, int targetRegionId) {
    }

    private record RopeGrabKey(int x, int y, int launchStepX, int ropeX, int ropeTopY, int ropeBottomY) {
    }

    private static final class RopeGrabCache {
        private final Map<RopeGrabKey, Point> hits = new HashMap<>();
        private final Set<RopeGrabKey> misses = new HashSet<>();
    }

    static BotNavigationGraph getGraph(MapleMap map) {
        return getGraph(map, BotMovementProfile.base());
    }

    /** Synchronous callers claim queued warmups instead of waiting behind unrelated maps. */
    static BotNavigationGraph getGraph(MapleMap map, BotMovementProfile movementProfile) {
        if (map == null) {
            return null;
        }
        movementProfile = canonicalProfile(map, movementProfile);
        GraphCacheKey key = GraphCacheKey.from(map.getId(), movementProfile);
        BotNavigationGraph cached = GRAPHS.get(key);
        if (cached != null) {
            return cached;
        }
        return getOrStartGraphLoad(map, movementProfile, key, false).join();
    }

    /* Returns the cached graph without triggering a build. */
    static BotNavigationGraph peekGraph(MapleMap map) {
        if (map == null) {
            return null;
        }
        Set<GraphCacheKey> keys = GRAPH_KEYS_BY_MAP_ID.get(map.getId());
        if (keys == null || keys.isEmpty()) {
            return null;
        }
        // The old full-cache scan returned whichever entry ConcurrentHashMap happened to yield
        // first — arbitrary. Stats are bucketed, so a map holds only a handful of profile keys;
        // pick the smallest one so the answer is deterministic and order-independent.
        GraphCacheKey bestKey = null;
        BotNavigationGraph bestGraph = null;
        for (GraphCacheKey key : keys) {
            BotNavigationGraph graph = GRAPHS.get(key);
            if (graph == null) {
                continue;
            }
            if (bestKey == null || compareKeys(key, bestKey) < 0) {
                bestKey = key;
                bestGraph = graph;
            }
        }
        return bestGraph;
    }

    /* Returns the cached graph for the requested profile without triggering a build. */
    static BotNavigationGraph peekGraph(MapleMap map, BotMovementProfile movementProfile) {
        if (map == null) {
            return null;
        }
        return GRAPHS.get(GraphCacheKey.from(map.getId(), canonicalProfile(map, movementProfile)));
    }

    /* Returns the closest cached graph for this map when the exact profile graph is unavailable. */
    static BotNavigationGraph peekClosestGraph(MapleMap map, BotMovementProfile movementProfile) {
        if (map == null) {
            return null;
        }

        GraphCacheKey requested = GraphCacheKey.from(map.getId(), canonicalProfile(map, movementProfile));
        BotNavigationGraph bestGraph = null;
        int bestDistance = Integer.MAX_VALUE;
        GraphCacheKey bestKey = null;
        Set<GraphCacheKey> keys = GRAPH_KEYS_BY_MAP_ID.get(map.getId());
        if (keys == null || keys.isEmpty()) {
            return null;
        }
        for (GraphCacheKey key : keys) {
            BotNavigationGraph graph = GRAPHS.get(key);
            if (graph == null) {
                continue;
            }

            // A slip/no-slip mismatch is structurally wrong (different runway/glide physics) —
            // dominate any speed/jump distance, but stay a usable last-resort fallback.
            int distance = Math.abs(key.totalSpeedStat() - requested.totalSpeedStat())
                    + Math.abs(key.totalJumpStat() - requested.totalJumpStat())
                    + (key.snowShoes() != requested.snowShoes() ? 1_000 : 0);
            // (No class-based exclusion here any more: the graph describes the MAP, so every
            // cached row is a legal fallback for every body. See addTeleportEdges.)
            // Ties are common (two speed/jump buckets equally far away), and the old full-cache
            // scan broke them by ConcurrentHashMap iteration order — arbitrary and unstable. Now
            // that we scan a small per-map set, break ties on the key itself so the chosen graph
            // is deterministic and independent of insertion/iteration order.
            if (bestGraph == null || distance < bestDistance
                    || (distance == bestDistance && bestKey != null && compareKeys(key, bestKey) < 0)) {
                bestGraph = graph;
                bestDistance = distance;
                bestKey = key;
            }
        }
        return bestGraph;
    }

    // Deterministic ordering for tie-breaking: mapId, then speed, then jump, then snowshoes,
    // then the blink flag.
    private static int compareKeys(GraphCacheKey a, GraphCacheKey b) {
        int c = Integer.compare(a.mapId(), b.mapId());
        if (c != 0) {
            return c;
        }
        c = Integer.compare(a.totalSpeedStat(), b.totalSpeedStat());
        if (c != 0) {
            return c;
        }
        c = Integer.compare(a.totalJumpStat(), b.totalJumpStat());
        if (c != 0) {
            return c;
        }
        return Boolean.compare(a.snowShoes(), b.snowShoes());
    }

    /*
     * Best cached graph for the requested profile: the exact-profile graph if cached, otherwise the
     * closest cached profile for this map (by speed/jump distance), or null if none cached.
     * Single source of truth for "which cached graph should a bot of this profile navigate against",
     * replacing the bare .peekGraph(MapleMap) arbitrary-first-entry pick at profile-aware
     * call sites and the open-coded exact-then-closest fallback duplicated across callers.
     */
    static BotNavigationGraph peekBestGraph(MapleMap map, BotMovementProfile movementProfile) {
        BotNavigationGraph exact = peekGraph(map, movementProfile);
        return exact != null ? exact : peekClosestGraph(map, movementProfile);
    }

    static void warmGraphAsync(MapleMap map, BotMovementProfile movementProfile) {
        if (map == null) {
            return;
        }
        movementProfile = canonicalProfile(map, movementProfile);
        GraphCacheKey key = GraphCacheKey.from(map.getId(), movementProfile);
        if (GRAPHS.containsKey(key)) {
            return;
        }
        getOrStartGraphLoad(map, movementProfile, key, true);
    }

    /*
     * Route-ahead prewarm for multi-hop travel: load each map and queue its graph warmup, so
     * the bot doesn't land in graph-warmup fallback at every hop. MapManager.getMap
     * itself loads the map from WZ on first touch — heavy, hence the whole loop runs on the
     * warmup executor, never on a bot tick thread.
     */
    static void warmGraphsForRouteAsync(MapManager mapFactory, List<Integer> mapIds,
                                        BotMovementProfile movementProfile) {
        GRAPH_WARMUP_EXECUTOR.execute(() -> {
            for (int mapId : mapIds) {
                try {
                    warmGraphAsync(mapFactory.getMap(mapId), movementProfile);
                } catch (RuntimeException e) {
                    log.warn("Route prewarm failed for map {}", mapId, e);
                }
            }
        });
    }

    static BotNavigationGraph rebuildGraph(MapleMap map) {
        return rebuildGraph(map, BotMovementProfile.base());
    }

    static BotNavigationGraph rebuildGraph(MapleMap map, BotMovementProfile movementProfile) {
        GraphCacheKey key = GraphCacheKey.from(map.getId(), movementProfile);
        BotNavigationGraph rebuilt = buildGraph(map, movementProfile);
        GRAPHS.put(key, rebuilt);
        onGraphPublished(key);
        GraphLoad pending = PENDING_GRAPHS.remove(key);
        if (pending != null) {
            pending.complete(rebuilt);
        }
        saveGraph(rebuilt);
        return rebuilt;
    }

    private static GraphLoad getOrStartGraphLoad(MapleMap map, BotMovementProfile movementProfile,
                                                 GraphCacheKey key, boolean async) {
        GraphLoad load = PENDING_GRAPHS.get(key);
        if (load == null) {
            GraphLoad candidate = new GraphLoad(map, movementProfile, key);
            load = PENDING_GRAPHS.putIfAbsent(key, candidate);
            if (load == null) {
                load = candidate;
                if (async) selectWarmupExecutor(map).execute(load);
            }
        }
        if (!async) load.run();
        return load;
    }

    private static final class GraphLoad extends CompletableFuture<BotNavigationGraph> implements Runnable {
        private final MapleMap map;
        private final BotMovementProfile movementProfile;
        private final GraphCacheKey key;
        private final AtomicBoolean started = new AtomicBoolean();

        GraphLoad(MapleMap map, BotMovementProfile movementProfile, GraphCacheKey key) {
            this.map = map;
            this.movementProfile = movementProfile;
            this.key = key;
        }

        @Override
        public void run() {
            // A synchronous caller may run the task before the warmup worker reaches it.
            if (!started.compareAndSet(false, true) || isDone()) return;
            try {
                BotNavigationGraph graph = GRAPHS.get(key);
                if (graph == null) {
                    graph = loadOrBuildGraph(map, movementProfile, key);
                    BotNavigationGraph published = GRAPHS.putIfAbsent(key, graph);
                    if (published == null) onGraphPublished(key);
                    else graph = published; // an explicit rebuild may already have published a graph
                }
                complete(graph);
            } catch (Throwable t) {
                completeExceptionally(t);
                log.warn("Failed to warm bot nav graph for map {} speed={} jump={}",
                        key.mapId(), key.totalSpeedStat(), key.totalJumpStat(), t);
            } finally {
                PENDING_GRAPHS.remove(key, this);
            }
        }
    }

    private static void onGraphPublished(GraphCacheKey key) {
        GRAPH_KEYS_BY_MAP_ID.computeIfAbsent(key.mapId(), ignored -> ConcurrentHashMap.newKeySet()).add(key);
        BotPhysicsEngine.invalidateWalkRegionLookup(key.mapId());
    }

    private static ExecutorService selectWarmupExecutor(MapleMap map) {
        return isFastWarmupCandidate(map) ? FAST_GRAPH_WARMUP_EXECUTOR : GRAPH_WARMUP_EXECUTOR;
    }

    private static boolean isFastWarmupCandidate(MapleMap map) {
        if (map == null || map.getFootholds() == null) {
            return false;
        }
        return map.getFootholds().getAllFootholds().size() <= FAST_WARMUP_MAX_FOOTHOLDS;
    }

    private static BotNavigationGraph loadOrBuildGraph(MapleMap map,
                                                       BotMovementProfile movementProfile,
                                                       GraphCacheKey key) {
        BotNavigationGraph cached = loadGraph(key);
        if (cached != null) {
            return cached;
        }

        BotNavigationGraph built = buildGraph(map, movementProfile);
        saveGraph(built);
        return built;
    }

    private static BotNavigationGraph loadGraph(GraphCacheKey key) {
        Path file = graphFile(key);
        if (!Files.isRegularFile(file)) {
            return null;
        }

        return readGraphFile(file, key);
    }

    private static BotNavigationGraph readGraphFile(Path file, GraphCacheKey key) {
        // Buffered: a graph is a few hundred KB of many small serialized fields, and an unbuffered
        // read syscalled (and stream-decoded) per field. Measured over the 200-map PQ audit: 1.9s
        // unbuffered vs 0.3s buffered - a real share of a cold start's "warm the map" latency.
        try (ObjectInputStream in = new ObjectInputStream(new BufferedInputStream(
                Files.newInputStream(file), 1 << 16))) {
            Object loaded = in.readObject();
            if (!(loaded instanceof BotNavigationGraph graph)) {
                return null;
            }
            // Every key dimension is now in the filename, so validate all of them. A mismatch
            // means the file is for a different key (or a stale pre-snowshoe cache) — never
            // hand the caller a graph whose physics disagrees with the profile it asked for.
            if (graph.version != GRAPH_VERSION
                    || graph.mapId != key.mapId()
                    || graph.movementProfile.totalSpeedStat() != key.totalSpeedStat()
                    || graph.movementProfile.totalJumpStat() != key.totalJumpStat()
                    || graph.movementProfile.snowShoes() != key.snowShoes()) {
                // Name the dimension that actually differs. This branch fires on any mismatch, so
                // a message that always blamed snowShoes would send the next reader down the wrong
                // path — the common case here is a GRAPH_VERSION bump, not a profile collision.
                log.warn("Discarding bot nav graph cache {}: {} (map {} speed {} jump {} snowshoes {}"
                                + " vs wanted map {} speed {} jump {} snowshoes {})",
                        file.getFileName(),
                        graph.version != GRAPH_VERSION ? "version " + graph.version + " != " + GRAPH_VERSION
                                : "key mismatch",
                        graph.mapId, graph.movementProfile.totalSpeedStat(),
                        graph.movementProfile.totalJumpStat(), graph.movementProfile.snowShoes(),
                        key.mapId(), key.totalSpeedStat(), key.totalJumpStat(), key.snowShoes());
                return null;
            }
            seedCachedFootholdCollisionIds(graph);
            return graph;
        } catch (IOException | ClassNotFoundException e) {
            // Warn, not debug: a cache that will not load is silently rebuilt on every boot, so at
            // debug the only symptom is "why is startup slow / why do maps re-bake constantly"
            // with nothing in the log to explain it. The stack trace distinguishes a corrupt or
            // half-written file (StreamCorrupted / EOF) from a schema change (ClassNotFound /
            // InvalidClass) from an unreadable disk.
            log.warn("Failed to load bot nav graph cache {} for map {} speed={} jump={}; "
                            + "the graph will be rebuilt in memory (and the file rewritten)",
                    file.getFileName(), key.mapId(), key.totalSpeedStat(), key.totalJumpStat(), e);
            return null;
        }
    }

    private static void saveGraph(BotNavigationGraph graph) {
        Path target = graphFile(GraphCacheKey.from(graph.mapId, graph.movementProfile));
        // Two builds of the same key can race here: an async warm on the warmup executor and a
        // !gcmove bake (rebuildGraph) on the command thread. Writing straight to `target` opens it
        // with TRUNCATE_EXISTING, so the two ObjectOutputStreams interleave into one truncated
        // file and the next loadGraph fails on a half-written stream. Write a private temp file
        // and rename instead: the rename makes `target` always either the previous complete graph
        // or a complete new one, never a torn mixture.
        // No lock is needed — the loser's bytes are simply replaced by the winner's, and both
        // wrote equivalent data (same mapId + profile).
        Path tmp = null;
        try {
            Files.createDirectories(CACHE_DIR);
            tmp = Files.createTempFile(CACHE_DIR, target.getFileName() + ".", ".tmp");
            try (ObjectOutputStream out = new ObjectOutputStream(new BufferedOutputStream(
                    Files.newOutputStream(tmp), 1 << 16))) {
                out.writeObject(graph);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // Some network/overlay mounts cannot rename atomically. A non-atomic replace of a
                // complete file is still far better than two interleaved writes.
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // Warn, not debug: a cache that cannot be written means every map re-bakes on every
            // restart, permanently — usually a full disk or a permissions problem on CACHE_DIR.
            // At debug that failure is invisible and the only symptom is a slow startup.
            log.warn("Failed to save bot nav graph cache {} for map {} (the graph stays in memory "
                            + "for this session, but every restart will re-bake it)",
                    target.getFileName(), graph.mapId, e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp); // no-op once the rename succeeded
                } catch (IOException ignored) {
                    // best-effort: a leftover temp file is harmless, just untidy
                }
            }
        }
    }

    /*
     * The cache filename must encode every dimension of GraphCacheKey. It used to omit snowShoes,
     * so on a slippery map (where canonicalProfile keeps the flag) a shod and an unshod bot hashed
     * to different keys but the same file — each overwrote the other on every visit, and loadGraph
     * only validated three dimensions so it could not tell it had loaded the wrong graph.
     */
    private static Path graphFile(GraphCacheKey key) {
        return CACHE_DIR.resolve(key.mapId()
                + "-s" + key.totalSpeedStat()
                + "-j" + key.totalJumpStat()
                + "-ss" + (key.snowShoes() ? 1 : 0)
                + ".bin"); // one map = one file: the edge set no longer depends on the body
    }

    private static BotNavigationGraph buildGraph(MapleMap map, BotMovementProfile movementProfile) {
        movementProfile = movementProfile == null ? BotMovementProfile.base() : movementProfile;
        BuildProfileBuilder buildProfile = new BuildProfileBuilder(map.getId(), movementProfile);
        ACTIVE_BUILD_PROFILE.set(buildProfile);
        try {
            List<Foothold> footholds = map.getFootholds() == null ? List.of() : map.getFootholds().getAllFootholds();
            Map<Integer, Foothold> footholdsById = new HashMap<>();
            List<Foothold> walkableFootholds = new ArrayList<>();
            long phaseStartedAt = System.nanoTime();
            Set<Integer> collidableWallIds = new HashSet<>();
            Set<Integer> collidableFromBelowIds;
            for (Foothold foothold : footholds) {
                footholdsById.put(foothold.getId(), foothold);
                if (BotPhysicsEngine.isWalkableFoothold(foothold)) {
                    walkableFootholds.add(foothold);
                }
            }
            collidableFromBelowIds = classifyCollidableFromBelowFootholds(footholdsById);
            for (Foothold foothold : footholds) {
                if (Foothold.isCollidableWall(foothold, footholdsById)) {
                    collidableWallIds.add(foothold.getId());
                }
            }
            buildProfile.collectFootholdsNs = System.nanoTime() - phaseStartedAt;
            buildProfile.footholdCount = footholds.size();
            buildProfile.walkableFootholdCount = walkableFootholds.size();
            buildProfile.ropeCount = map.getRopes().size();
            COLLIDABLE_WALL_IDS_BY_MAP_ID.put(map.getId(), new HashSet<>(collidableWallIds));
            COLLIDABLE_FROM_BELOW_IDS_BY_MAP_ID.put(map.getId(), new HashSet<>(collidableFromBelowIds));

            List<BotNavigationGraph.Region> regions = new ArrayList<>();
            Map<Integer, BotNavigationGraph.Region> regionsById = new HashMap<>();
            Map<Integer, Integer> regionIdByFootholdId = new HashMap<>();
            phaseStartedAt = System.nanoTime();
            buildRegions(map, walkableFootholds, footholdsById, collidableFromBelowIds, regions, regionsById, regionIdByFootholdId);
            buildProfile.buildRegionsNs = System.nanoTime() - phaseStartedAt;

            phaseStartedAt = System.nanoTime();
            int nextRegionId = regions.stream().mapToInt(r -> r.id).max().orElse(0) + 1;
            for (Rope rope : map.getRopes()) {
                BotNavigationGraph.Region ropeRegion = new BotNavigationGraph.Region(
                        nextRegionId++, rope.x(), rope.topY(), rope.bottomY(), rope.isLadder());
                regions.add(ropeRegion);
                regionsById.put(ropeRegion.id, ropeRegion);
            }
            buildProfile.addRopeRegionsNs = System.nanoTime() - phaseStartedAt;
            buildProfile.regionCount = regions.size();

            phaseStartedAt = System.nanoTime();
            Map<Integer, List<Integer>> featureXsByRegionId = buildFeatureXsByRegionId(map, regions, regionIdByFootholdId);
            buildProfile.buildFeatureXsNs = System.nanoTime() - phaseStartedAt;
            phaseStartedAt = System.nanoTime();
            Map<Integer, List<Point>> anchorsByRegionId = buildAnchorsByRegionId(map, regions, featureXsByRegionId, movementProfile);
            buildProfile.buildAnchorPointsNs = System.nanoTime() - phaseStartedAt;
            List<BotNavigationGraph.Region> groundRegions = new ArrayList<>();
            List<BotNavigationGraph.Region> ropeRegions = new ArrayList<>();
            for (BotNavigationGraph.Region region : regions) {
                if (region.isRopeRegion) {
                    ropeRegions.add(region);
                } else {
                    groundRegions.add(region);
                }
            }
            Map<Integer, Rope> ropeByRegionId = buildRopeByRegionId(map, ropeRegions);
            Map<Integer, List<BotNavigationGraph.Edge>> outgoing = new HashMap<>();
            Set<String> edgeKeys = new HashSet<>();
            JumpLandingCache jumpLandingCache = new JumpLandingCache(null, false);
            JumpLandingCache braked = new JumpLandingCache(null, true);
            RopeGrabCache ropeGrabCache = new RopeGrabCache();

            BotPhysicsEngine.setBuildWalkRegionLookup(map, regionsById, regionIdByFootholdId, footholdsById);

            phaseStartedAt = System.nanoTime();
            for (Foothold foothold : walkableFootholds) {
                addWalkEdges(map, foothold, footholdsById, regionsById, regionIdByFootholdId, outgoing, edgeKeys, movementProfile);
            }
            buildProfile.buildWalkEdgesNs = System.nanoTime() - phaseStartedAt;

            phaseStartedAt = System.nanoTime();
            // Every drop edge lands in a different ground region, so a single region needs no probes.
            if (groundRegions.size() > 1) {
                for (BotNavigationGraph.Region region : groundRegions) {
                    addDirectionalDropEdge(region, map, regionsById, regionIdByFootholdId,
                            -1, outgoing, edgeKeys, movementProfile);
                    addDirectionalDropEdge(region, map, regionsById, regionIdByFootholdId,
                            1, outgoing, edgeKeys, movementProfile);
                    if (BotPhysicsEngine.mapAllowsDownJump(map) && !map.isSwim()) {
                        addDownJumpEdges(region, map, footholdsById, regionIdByFootholdId, outgoing);
                    }
                }
            }
            buildProfile.buildDropEdgesNs = System.nanoTime() - phaseStartedAt;

            phaseStartedAt = System.nanoTime();
            for (BotNavigationGraph.Region region : groundRegions) {
                addJumpEdges(region, map, regionsById, regionIdByFootholdId,
                        anchorsByRegionId.getOrDefault(region.id, List.of()), outgoing, edgeKeys,
                        jumpLandingCache, braked, movementProfile);
                if (map.getId() == CrimsonwoodPQBot.THIEF_TRIAL) {
                    addFlashJumps(region, map, regionIdByFootholdId, outgoing, movementProfile);
                }
            }
            buildProfile.buildJumpEdgesNs = System.nanoTime() - phaseStartedAt;

            // Baked for EVERY profile: the edge set describes what the MAP affords, not what the
            // body that happened to bake it can do. Keying the cache by class split one map into
            // two bakes (a mage's and everybody else's), and a cold start then had to pay both
            // before any bot could navigate - measured: loading a cached graph costs 153ms,
            // re-baking costs 1041ms, so doubling the bakes is hours on a large fleet. Who may
            // actually fire a blink is decided per bot when the plan is made and executed
            // (BotNavigationManager.runSearch(..., canBlink) and tryExecuteTeleport).
            if (GCMovementSkills.mapAllowsTeleport(map)) {
                for (BotNavigationGraph.Region region : groundRegions) {
                    addTeleportEdges(region, map, regionsById, regionIdByFootholdId, outgoing, edgeKeys);
                    if (map.getId() != CrimsonwoodPQBot.MAGE_TRIAL && !collidableWallIds.isEmpty()) {
                        addWallTeleports(region, map, regionsById, regionIdByFootholdId, outgoing, edgeKeys);
                    }
                }
            }

            phaseStartedAt = System.nanoTime();
            for (BotNavigationGraph.Region region : ropeRegions) {
                addRopeEntryEdges(region, groundRegions, ropeByRegionId, map, anchorsByRegionId,
                        outgoing, edgeKeys, ropeGrabCache, movementProfile);
            }
            buildProfile.buildRopeEntryEdgesNs = System.nanoTime() - phaseStartedAt;

            phaseStartedAt = System.nanoTime();
            for (BotNavigationGraph.Region region : ropeRegions) {
                addRopeExitEdges(region, ropeRegions, ropeByRegionId, map, regionsById, regionIdByFootholdId, outgoing, edgeKeys, movementProfile);
            }
            buildProfile.buildRopeExitEdgesNs = System.nanoTime() - phaseStartedAt;

            phaseStartedAt = System.nanoTime();
            for (Portal portal : map.getPortals()) {
                addPortalEdges(portal, map, regionsById, regionIdByFootholdId, outgoing, edgeKeys);
            }
            // A rope or portal can be the landing region's only way out.
            pruneDeadRegionArcEdges(regions, outgoing);
            buildProfile.buildPortalEdgesNs = System.nanoTime() - phaseStartedAt;

            BotNavigationGraph graph = new BotNavigationGraph(
                    map.getId(), GRAPH_VERSION, movementProfile, regions, regionsById, regionIdByFootholdId, outgoing,
                    collidableWallIds, collidableFromBelowIds);
            GraphBuildReport report = buildProfile.finish();
            LAST_BUILD_REPORTS.put(GraphCacheKey.from(map.getId(), movementProfile), report);
            debugprint("Built bot nav graph map {} speed={} jump={} in {} ms (regions={}, edges={}, drop={} ms, jump={} ms, jumpSamples={}, cacheHits={})",
                    map.getId(),
                    movementProfile.totalSpeedStat(),
                    movementProfile.totalJumpStat(),
                    String.format("%.2f", report.totalBuildNs / 1_000_000.0),
                    report.regionCount,
                    report.totalEdgeCount,
                    String.format("%.2f", report.buildDropEdgesNs / 1_000_000.0),
                    String.format("%.2f", report.buildJumpEdgesNs / 1_000_000.0),
                    report.jumpSampleCount,
                    report.jumpCacheHitCount);
            // The per-column segment tables only pay off while an edge phase is sampling the same
            // ledges millions of times. Released here so a fully baked world does not carry them
            // (~20MB of int arrays across the ~1200 mob maps); a later lookup rebuilds in place.
            graph.releaseRegionTables();
            return graph;
        } finally {
            BotPhysicsEngine.clearBuildWalkRegionLookup();
            ACTIVE_BUILD_PROFILE.remove();
        }
    }

    static GraphBuildReport getLastBuildReport(int mapId) {
        return getLastBuildReport(mapId, BotMovementProfile.base());
    }

    static GraphBuildReport getLastBuildReport(int mapId, BotMovementProfile movementProfile) {
        return LAST_BUILD_REPORTS.get(GraphCacheKey.from(mapId, movementProfile));
    }

    static Set<Integer> getCachedCollidableWallIds(int mapId) {
        return COLLIDABLE_WALL_IDS_BY_MAP_ID.get(mapId);
    }

    static Set<Integer> getCachedCollidableFromBelowIds(int mapId) {
        return COLLIDABLE_FROM_BELOW_IDS_BY_MAP_ID.get(mapId);
    }

    static Set<Integer> computeCollidableFromBelowIds(MapleMap map) {
        if (map == null || map.getFootholds() == null) {
            return Set.of();
        }
        Set<Integer> cached = COLLIDABLE_FROM_BELOW_IDS_BY_MAP_ID.get(map.getId());
        if (cached != null) {
            return cached;
        }
        Map<Integer, Foothold> footholdsById = new HashMap<>();
        for (Foothold foothold : map.getFootholds().getAllFootholds()) {
            footholdsById.put(foothold.getId(), foothold);
        }
        Set<Integer> computed = classifyCollidableFromBelowFootholds(footholdsById);
        COLLIDABLE_FROM_BELOW_IDS_BY_MAP_ID.put(map.getId(), new HashSet<>(computed));
        return computed;
    }

    private static void seedCachedFootholdCollisionIds(BotNavigationGraph graph) {
        COLLIDABLE_WALL_IDS_BY_MAP_ID.put(graph.mapId, new HashSet<>(graph.collidableWallIds));
        COLLIDABLE_FROM_BELOW_IDS_BY_MAP_ID.put(graph.mapId, new HashSet<>(graph.collidableFromBelowIds));
    }

    static Set<Integer> classifyCollidableFromBelowFootholds(Map<Integer, Foothold> footholdsById) {
        List<ClassifiedLoop> loops = classifyClosedLoops(buildClosedLoops(footholdsById));
        if (loops.isEmpty()) {
            return Set.of();
        }

        Set<Integer> result = new HashSet<>();
        for (ClassifiedLoop classifiedLoop : loops) {
            if (!classifiedLoop.solid()) {
                continue;
            }

            ClosedLoop loop = classifiedLoop.loop();
            for (int footholdId : loop.footholdIds()) {
                Foothold foothold = footholdsById.get(footholdId);
                if (foothold == null || foothold.isWall() || foothold.getY1() != foothold.getY2()) {
                    continue;
                }

                double midX = (foothold.getX1() + foothold.getX2()) / 2.0;
                double y = foothold.getY1();
                boolean insideAbove = isPointInLoop(loop, midX, y - 1.0);
                boolean insideBelow = isPointInLoop(loop, midX, y + 1.0);
                if (insideAbove && !insideBelow) {
                    result.add(foothold.getId());
                }
            }
        }
        return result;
    }

    private record ClosedLoop(int[] footholdIds, double[] xs, double[] ys, double minX, double maxX, double minY, double maxY) {}

    private record ClassifiedLoop(ClosedLoop loop, int depth, boolean solid) {}

    private static List<ClosedLoop> buildClosedLoops(Map<Integer, Foothold> footholdsById) {
        List<ClosedLoop> loops = new ArrayList<>();
        Set<Integer> visited = new HashSet<>();
        for (Foothold start : footholdsById.values()) {
            if (visited.contains(start.getId())) {
                continue;
            }

            List<Foothold> chain = new ArrayList<>();
            Set<Integer> seenInChain = new HashSet<>();
            Foothold current = start;
            boolean closed = false;
            while (current != null && seenInChain.add(current.getId()) && chain.size() <= footholdsById.size()) {
                chain.add(current);
                Foothold next = footholdsById.get(current.getNext());
                if (next != null && next.getId() == start.getId()) {
                    closed = true;
                    break;
                }
                current = next;
            }

            if (!closed || chain.size() < 3 || !isEndpointConnectedLoop(chain)) {
                continue;
            }

            visited.addAll(seenInChain);
            loops.add(toClosedLoop(chain));
        }
        return loops;
    }

    private static boolean isEndpointConnectedLoop(List<Foothold> chain) {
        for (int i = 0; i < chain.size(); i++) {
            Foothold current = chain.get(i);
            Foothold next = chain.get((i + 1) % chain.size());
            if (current.getX2() != next.getX1() || current.getY2() != next.getY1()) {
                return false;
            }
        }
        return true;
    }

    private static ClosedLoop toClosedLoop(List<Foothold> chain) {
        int size = chain.size();
        int[] footholdIds = new int[size];
        double[] xs = new double[size];
        double[] ys = new double[size];
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < size; i++) {
            Foothold foothold = chain.get(i);
            footholdIds[i] = foothold.getId();
            xs[i] = foothold.getX1();
            ys[i] = foothold.getY1();
            minX = Math.min(minX, Math.min(foothold.getX1(), foothold.getX2()));
            maxX = Math.max(maxX, Math.max(foothold.getX1(), foothold.getX2()));
            minY = Math.min(minY, Math.min(foothold.getY1(), foothold.getY2()));
            maxY = Math.max(maxY, Math.max(foothold.getY1(), foothold.getY2()));
        }
        return new ClosedLoop(footholdIds, xs, ys, minX, maxX, minY, maxY);
    }

    private static List<ClassifiedLoop> classifyClosedLoops(List<ClosedLoop> loops) {
        List<ClosedLoop> ordered = new ArrayList<>(loops);
        ordered.sort(Comparator.comparingDouble(BotNavigationGraphProvider::loopBoundingArea).reversed());

        List<ClassifiedLoop> classified = new ArrayList<>(ordered.size());
        for (ClosedLoop loop : ordered) {
            ClassifiedLoop parent = null;
            double parentArea = Double.POSITIVE_INFINITY;
            for (ClassifiedLoop candidate : classified) {
                if (loopContainsLoop(candidate.loop(), loop)) {
                    double area = loopBoundingArea(candidate.loop());
                    if (area < parentArea) {
                        parent = candidate;
                        parentArea = area;
                    }
                }
            }

            int depth = parent == null ? 0 : parent.depth() + 1;
            boolean solid = parent == null
                    || isThinNestedShell(parent.loop(), loop)
                    ? parent == null || parent.solid()
                    : !parent.solid();
            ClassifiedLoop classifiedLoop = new ClassifiedLoop(loop, depth, solid);
            classified.add(classifiedLoop);
        }
        return classified;
    }

    private static double loopBoundingArea(ClosedLoop loop) {
        return (loop.maxX() - loop.minX()) * (loop.maxY() - loop.minY());
    }

    private static boolean loopContainsLoop(ClosedLoop outer, ClosedLoop inner) {
        if (outer.minX() > inner.minX() || outer.maxX() < inner.maxX()
                || outer.minY() > inner.minY() || outer.maxY() < inner.maxY()) {
            return false;
        }
        return isPointInLoop(outer, inner.xs()[0], inner.ys()[0]);
    }

    private static boolean isThinNestedShell(ClosedLoop outer, ClosedLoop inner) {
        return inner.minX() - outer.minX() <= SAME_SOLID_NEST_GAP_PX
                && outer.maxX() - inner.maxX() <= SAME_SOLID_NEST_GAP_PX
                && inner.minY() - outer.minY() <= SAME_SOLID_NEST_GAP_PX
                && outer.maxY() - inner.maxY() <= SAME_SOLID_NEST_GAP_PX;
    }

    private static boolean isPointInLoop(ClosedLoop loop, double x, double y) {
        boolean inside = false;
        double[] xs = loop.xs();
        double[] ys = loop.ys();
        for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
            boolean intersects = ((ys[i] > y) != (ys[j] > y))
                    && (x < (xs[j] - xs[i]) * (y - ys[i]) / ((ys[j] - ys[i]) + 0.0) + xs[i]);
            if (intersects) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static void buildRegions(MapleMap map,
                                     List<Foothold> footholds,
                                     Map<Integer, Foothold> footholdsById,
                                     Set<Integer> collidableFromBelowIds,
                                     List<BotNavigationGraph.Region> regions,
                                     Map<Integer, BotNavigationGraph.Region> regionsById,
                                     Map<Integer, Integer> regionIdByFootholdId) {
        UnionFind unionFind = new UnionFind();
        for (Foothold foothold : footholds) {
            unionFind.add(foothold.getId());
        }

        for (Foothold foothold : footholds) {
            unionWalkableFootholds(map, unionFind, foothold, footholdsById, foothold.getPrev());
            unionWalkableFootholds(map, unionFind, foothold, footholdsById, foothold.getNext());
        }

        Map<Integer, List<Foothold>> groupedFootholds = new HashMap<>();
        for (Foothold foothold : footholds) {
            groupedFootholds.computeIfAbsent(unionFind.find(foothold.getId()), ignored -> new ArrayList<>()).add(foothold);
        }

        List<List<Foothold>> groups = new ArrayList<>(groupedFootholds.values());
        groups.sort(Comparator
                .comparingInt(BotNavigationGraphProvider::groupMinY)
                .thenComparingInt(BotNavigationGraphProvider::groupMinX));

        int nextRegionId = 1;
        for (List<Foothold> group : groups) {
            group.sort(Comparator
                    .comparingInt(BotNavigationGraphProvider::footholdMinX)
                    .thenComparingInt(foothold -> Math.min(foothold.getY1(), foothold.getY2()))
                    .thenComparingInt(Foothold::getId));

            List<BotNavigationGraph.Segment> segments = new ArrayList<>(group.size());
            for (Foothold foothold : group) {
                segments.add(new BotNavigationGraph.Segment(
                        foothold,
                        collidableFromBelowIds.contains(foothold.getId())));
            }

            BotNavigationGraph.Region region = new BotNavigationGraph.Region(nextRegionId++, segments);
            regions.add(region);
            regionsById.put(region.id, region);
            for (Foothold foothold : group) {
                regionIdByFootholdId.put(foothold.getId(), region.id);
            }
        }
    }

    private static void unionWalkableFootholds(MapleMap map, UnionFind unionFind, Foothold from,
                                               Map<Integer, Foothold> byId, int neighborId) {
        Foothold to = byId.get(neighborId);
        if (BotPhysicsEngine.canWalkAcrossFootholds(map, from, to) && !divergingFork(from, to, byId)) {
            unionFind.union(from.getId(), neighborId);
        }
    }

    // A one-way WZ link can point back into a chain that already continues along another
    // floor. Joining both lets the planner walk by X between stacked floors.
    private static boolean divergingFork(Foothold branch, Foothold junction, Map<Integer, Foothold> byId) {
        if (junction.getNext() == branch.getId() || junction.getPrev() == branch.getId()) return false;
        boolean right = meetAtSeam(junction, branch);
        if (!right && !meetAtSeam(branch, junction)) return false;

        // Follow both branches away from the fork. Check each segment end: short stairs
        // stay within a walkable step, while a ramp may separate only after several treads.
        Foothold other = continueBranch(junction, byId, right);
        while (branch != null && other != null && branch != other) {
            int endX = right ? branch.getX2() : branch.getX1();
            int otherEndX = right ? other.getX2() : other.getX1();
            int x = right ? Math.min(endX, otherEndX) : Math.max(endX, otherEndX);
            int dy = BotPhysicsEngine.downJumpFootholdY(branch, x) - BotPhysicsEngine.downJumpFootholdY(other, x);
            if (!BotPhysicsEngine.isWalkableEndpointStep(0, dy)
                    || !BotPhysicsEngine.isWalkableEndpointStep(0, -dy)) return true;
            if (x == endX) branch = continueBranch(branch, byId, right);
            if (x == otherEndX) other = continueBranch(other, byId, right);
        }
        return false;
    }

    private static Foothold continueBranch(Foothold tread, Map<Integer, Foothold> byId, boolean right) {
        Foothold next = byId.get(right ? tread.getNext() : tread.getPrev());
        if (!BotPhysicsEngine.isWalkableFoothold(next)) return null;
        return (right ? meetAtSeam(tread, next) : meetAtSeam(next, tread)) ? next : null;
    }

    private static boolean meetAtSeam(Foothold left, Foothold right) {
        return left.getX2() == right.getX1() && left.getY2() == right.getY1();
    }

    private static void addWalkEdges(MapleMap map,
                                     Foothold foothold,
                                     Map<Integer, Foothold> footholdsById,
                                     Map<Integer, BotNavigationGraph.Region> regionsById,
                                     Map<Integer, Integer> regionIdByFootholdId,
                                     Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                     Set<String> edgeKeys,
                                     BotMovementProfile movementProfile) {
        addWalkEdge(map, foothold, footholdsById.get(foothold.getPrev()), regionsById, regionIdByFootholdId, outgoing, edgeKeys, movementProfile);
        addWalkEdge(map, foothold, footholdsById.get(foothold.getNext()), regionsById, regionIdByFootholdId, outgoing, edgeKeys, movementProfile);
    }

    private static void addWalkEdge(MapleMap map,
                                    Foothold fromFoothold,
                                    Foothold targetFoothold,
                                    Map<Integer, BotNavigationGraph.Region> regionsById,
                                    Map<Integer, Integer> regionIdByFootholdId,
                                    Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                    Set<String> edgeKeys,
                                    BotMovementProfile movementProfile) {
        if (!BotPhysicsEngine.isWalkableFoothold(targetFoothold)) {
            return;
        }

        int fromRegionId = regionIdByFootholdId.getOrDefault(fromFoothold.getId(), -1);
        int toRegionId = regionIdByFootholdId.getOrDefault(targetFoothold.getId(), -1);
        if (fromRegionId < 0 || toRegionId < 0 || fromRegionId == toRegionId) {
            return;
        }

        EndpointConnection connection = closestEndpointConnection(fromFoothold, targetFoothold);
        // Coincident endpoints were already considered for union. A zero-length WALK
        // here would reconnect the two floors of a fork.
        if (connection == null || connection.from.equals(connection.to) || !isWalkConnection(connection)
                || BotPhysicsEngine.isWalkConnectionBlockedByWall(map, fromFoothold, targetFoothold)) {
            return;
        }

        BotNavigationGraph.Region from = regionsById.get(fromRegionId);
        BotNavigationGraph.Region to = regionsById.get(toRegionId);
        if (from == null || to == null) {
            return;
        }

        Point start = from.pointAt(connection.from.x);
        Point end = to.pointAt(connection.to.x);
        int cost = estimateWalkCost(start, end, movementProfile);
        addEdge(from.id, to.id, BotNavigationGraph.EdgeType.WALK, start, end, 0, 0, cost, outgoing, edgeKeys);
        addEdge(to.id, from.id, BotNavigationGraph.EdgeType.WALK, end, start, 0, 0, cost, outgoing, edgeKeys);
    }

    private static void addDownJumpEdges(BotNavigationGraph.Region from, MapleMap map,
                                         Map<Integer, Foothold> footholdsById,
                                         Map<Integer, Integer> regionIdByFootholdId,
                                         Map<Integer, List<BotNavigationGraph.Edge>> outgoing) {
        // A region may have stacked treads at the same X. Scan each actual foothold once, and
        // only join adjacent columns that can reach the same destination with the same capability.
        for (BotNavigationGraph.Segment segment : from.segments) {
            Foothold source = footholdsById.get(segment.footholdId);
            if (source.isForbidFallDown()) continue;
            // The drop simulation starts on the foothold. It cannot tell whether ground motion
            // can get to the endpoint when the last step from inside the segment hits a wall.
            int lo = segment.minX;
            int hi = segment.maxX;
            if (BotPhysicsEngine.isFootholdEndpointBlocked(map, source, lo, 1)) lo++;
            if (BotPhysicsEngine.isFootholdEndpointBlocked(map, source, hi, -1)) hi--;
            BotPhysicsEngine.DownJumpLanding previous = null;
            int runStart = lo;
            for (int x = lo; x <= hi; x++) {
                Point feet = new Point(x, BotPhysicsEngine.downJumpFootholdY(source, x));
                BotPhysicsEngine.DownJumpLanding next = BotPhysicsEngine.planDownJump(map, feet, source);
                if (next != null) {
                    int to = regionIdByFootholdId.getOrDefault(next.landing().foothold().getId(), -1);
                    if (to < 0 || to == from.id) next = null;
                }
                // The executor validates the destination by REGION, not by the representative
                // foothold stored on the edge. Adjacent floors joined into one walk region can
                // therefore share a window; keeping them separate multiplied A* edge checks on
                // tall maps without adding an executable distinction.
                int nextRegion = next == null ? -1
                        : regionIdByFootholdId.getOrDefault(next.landing().foothold().getId(), -1);
                int previousRegion = previous == null ? -1
                        : regionIdByFootholdId.getOrDefault(previous.landing().foothold().getId(), -1);
                if (previous != null && (next == null || nextRegion != previousRegion
                        || next.requiresExtendedRange() != previous.requiresExtendedRange())) {
                    addDownJumpWindow(from, source, map, regionIdByFootholdId, outgoing, runStart, x - 1);
                    previous = null;
                }
                if (previous == null) runStart = x;
                previous = next;
            }
            if (previous != null) {
                addDownJumpWindow(from, source, map, regionIdByFootholdId, outgoing, runStart, hi);
            }
        }
    }

    private static void addDownJumpWindow(BotNavigationGraph.Region from, Foothold source, MapleMap map,
                                          Map<Integer, Integer> regionIdByFootholdId,
                                          Map<Integer, List<BotNavigationGraph.Edge>> outgoing, int lo, int hi) {
        int x = lo + (hi - lo) / 2;
        Point feet = new Point(x, BotPhysicsEngine.downJumpFootholdY(source, x));
        BotPhysicsEngine.DownJumpLanding plan = BotPhysicsEngine.planDownJump(map, feet, source);
        BotPhysicsEngine.JumpLanding landing = plan.landing();
        int to = regionIdByFootholdId.get(landing.foothold().getId());
        int extraDepth = Math.max(0, landing.point().y - feet.y - LONG_DOWN_JUMP_PX);
        int cost = landing.timeMs() + DOWN_JUMP_COST_PENALTY_MS + extraDepth * 5;
        outgoing.computeIfAbsent(from.id, ignored -> new ArrayList<>()).add(BotNavigationGraph.Edge.downJump(
                from.id, to, feet, landing.point(), lo, hi, source.getId(), plan.requiresExtendedRange(), cost));
        BuildProfileBuilder profile = ACTIVE_BUILD_PROFILE.get();
        if (profile != null) profile.recordEdge(BotNavigationGraph.EdgeType.DROP);
    }

    /**
     * Cut every arc (DROP / JUMP) edge whose landing region is a DEAD REGION - one the bot can
     * never leave. The dead set is computed to a fixpoint: a region is dead when none of its
     * outgoing edges leads to a live region (or when all it can reach is more death), starting
     * from "no outgoing edges at all" and widening until stable. The survivors are exactly the
     * ground the bot can live on - every region that can still walk/climb/portal its way back
     * to a door.
     *
     * <p>This is the constructive guarantee the map's own footprint gives: the bot's flight
     * arcs are never allowed to land outside the livable set, on ANY map, without a per-map
     * carve-out. LPQ stage 3's bottom pit (a y 242 floor under a WZ forbidFallDown stage row,
     * no rope, no portal) loses its one-way drop ticket; the stage-2 tower base keeps its arc
     * because its ladder chain climbs back out.
     *
     * <p>PORTAL edges are exempt in both directions: a portal is the quest's own door, planted
     * by the event script, and walking through it re-homes the bot regardless of geometry.
     *
     * <p>Runs after every edge phase (the verdict is global), on the finished edge set.
     */
    private static void pruneDeadRegionArcEdges(List<BotNavigationGraph.Region> regions,
                                                Map<Integer, List<BotNavigationGraph.Edge>> outgoing) {
        // Fixpoint: start from the provably dead (no exit at all), then a region dies too
        // once every arc it could take lands in the dead set. PORTAL exits count as alive.
        Set<Integer> dead = new java.util.HashSet<>();
        boolean widened = true;
        while (widened) {
            widened = false;
            for (BotNavigationGraph.Region region : regions) {
                if (dead.contains(region.id)) {
                    continue;
                }
                List<BotNavigationGraph.Edge> out = outgoing.get(region.id);
                boolean anyEscape = false;
                if (out != null) {
                    for (BotNavigationGraph.Edge edge : out) {
                        if (edge.type == BotNavigationGraph.EdgeType.PORTAL
                                || edge.toRegionId == region.id
                                || !dead.contains(edge.toRegionId)) {
                            anyEscape = true;
                            break;
                        }
                    }
                }
                if (!anyEscape) {
                    dead.add(region.id);
                    widened = true;
                }
            }
        }
        if (dead.isEmpty()) {
            return;
        }

        for (List<BotNavigationGraph.Edge> edges : outgoing.values()) {
            edges.removeIf(e -> e.type != BotNavigationGraph.EdgeType.PORTAL
                    && e.toRegionId != e.fromRegionId
                    && dead.contains(e.toRegionId));
        }
        debugprint("Dead-region arc prune: map regions with no way out = {} ({} regions dead)",
                dead, dead.size());
    }

    private static void addDirectionalDropEdge(BotNavigationGraph.Region from,
                                               MapleMap map,
                                               Map<Integer, BotNavigationGraph.Region> regionsById,
                                               Map<Integer, Integer> regionIdByFootholdId,
                                               int direction,
                                               Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                               Set<String> edgeKeys,
                                               BotMovementProfile movementProfile) {
        if (direction == 0) {
            return;
        }
        Point endpoint = direction < 0 ? from.leftPoint() : from.rightPoint();
        if (from.isForbidFallDownAt(endpoint.x)) {
            return;
        }

        // O(1) runway: place the edge startPoint so the bot has room to accelerate
        // to (near) max walk speed before walking off. No candidate iteration, no
        // runway simulation — just constants from config.
        int runwayPx = BotPhysicsEngine.launchRunwayPx(map, movementProfile);
        int launchX;
        if (direction < 0) {
            launchX = Math.min(from.maxX, endpoint.x + runwayPx);
        } else {
            launchX = Math.max(from.minX, endpoint.x - runwayPx);
        }
        // Skip if region too small to fit a meaningful runway — no directional drop here.
        int actualRunway = Math.abs(launchX - endpoint.x);
        if (actualRunway < Math.min(runwayPx, 20)) {
            return;
        }
        Point startPoint = from.pointAt(launchX);
        Foothold contact = BotPhysicsEngine.findGroundFoothold(map, startPoint);
        if (contact == null || regionIdByFootholdId.getOrDefault(contact.getId(), -1) != from.id
                || BotPhysicsEngine.isGroundRunwayBlockedByWall(map, startPoint, endpoint)) {
            return;
        }

        // The ground step can cross a wall endpoint before flight starts (100040003, FH 299).
        // A fall simulated from the ledge itself would hit the wall from the other side and
        // report a landing the executor, which starts beyond the wall, cannot reach.
        BotPhysicsEngine.WalkOffLanding walkOff = BotPhysicsEngine.simulateWalkOffLanding(
                map, startPoint, direction, movementProfile);
        if (walkOff == null) {
            return;
        }
        BotPhysicsEngine.JumpLanding landing = walkOff.landing();

        int toRegionId = regionIdByFootholdId.getOrDefault(landing.foothold().getId(), -1);
        BotNavigationGraph.Region below = regionsById.get(toRegionId);
        if (below == null || below.id == from.id) {
            return;
        }
        int drop = landing.point().y - walkOff.launchPoint().y;
        if (drop <= 4 || drop > MAX_DROP_PX) {
            return;
        }

        addEdge(from.id, below.id, BotNavigationGraph.EdgeType.DROP,
                startPoint,
                landing.point(),
                BotPhysicsEngine.walkStep(map, movementProfile) * direction,
                0,
                walkOff.travelTimeMs(),
                outgoing,
                edgeKeys);
    }

    // Sealed cells have no WALK edge even when the floors are level. Probe each partition
    // from the left and require a safe, reversible blink between the two wall faces.
    private static void addWallTeleports(BotNavigationGraph.Region from, MapleMap map,
                                         Map<Integer, BotNavigationGraph.Region> regionsById,
                                         Map<Integer, Integer> regionIdByFootholdId,
                                         Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                         Set<String> edgeKeys) {
        if (from.width() < 2 * TELEPORT_ANCHOR_INSET_PX) return;
        Point anchor = from.pointAt(from.maxX - TELEPORT_ANCHOR_INSET_PX);
        if (!BotPhysicsEngine.isGroundRunwayBlockedByWall(map, anchor, from.rightPoint())) return;
        Point landing = GCMovementSkills.horizontalTeleportLanding(map, anchor, 1);
        if (landing == null || landing.y != anchor.y
                || !anchor.equals(GCMovementSkills.horizontalTeleportLanding(map, landing, -1))) return;
        BotNavigationGraph.Region to = findRegionBelow(map, regionsById, regionIdByFootholdId, landing);
        if (to == null || to.minX <= from.maxX || landing.x < to.minX + TELEPORT_ANCHOR_INSET_PX
                || landing.x > to.maxX - TELEPORT_ANCHOR_INSET_PX
                || !BotPhysicsEngine.isGroundRunwayBlockedByWall(map, landing, to.leftPoint())) return;
        addEdge(from.id, to.id, BotNavigationGraph.EdgeType.TELEPORT, anchor, landing, 0, 0,
                BotNavigationManager.TELEPORT_USE_COOLDOWN_MS, outgoing, edgeKeys);
        addEdge(to.id, from.id, BotNavigationGraph.EdgeType.TELEPORT, landing, anchor, 0, 0,
                BotNavigationManager.TELEPORT_USE_COOLDOWN_MS, outgoing, edgeKeys);
    }

    /**
     * Bake vertical blinks up steps a jump cannot clear and down where down-jumps are disabled.
     *
     * <p>The landing comes from the blink's OWN rule
     * ({@link GCMovementSkills#landingToward}) - the call the executor makes - so a baked edge is
     * exactly the warp the bot performs from that pixel. Anything the executor would resolve
     * differently is simply not baked, which is what keeps "planned" and "executable" the same
     * claim.
     *
     * <p>Duplicate (source region -> destination) pairs are dropped by the edge key: one edge per
     * step is all A* can use, and the anchors along one ledge otherwise agree on the same step.
     */
    private static void addTeleportEdges(BotNavigationGraph.Region from,
                                         MapleMap map,
                                         Map<Integer, BotNavigationGraph.Region> regionsById,
                                         Map<Integer, Integer> regionIdByFootholdId,
                                         Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                         Set<String> edgeKeys) {
        // The reach threshold must NOT come from the body that happens to be baking this graph:
        // the graph is shared by everyone, so a taller-jumping baker would silently drop the blinks
        // its own legs could clear and hand every shorter body a wall (measured: baking 922010100
        // from jump 110 vs 115 produced 181 vs 143 blink edges - 113 present in one and not the
        // other, for the SAME map).
        //
        // Take the SHORTEST jump in the game instead. The predicate is "a jump cannot make this
        // step", so measuring it with the weakest legs keeps every step that is a wall for anybody
        // - which is exactly the step a blink exists for (stage 5's top door is 100px: a jump-110
        // body rises 93px, so it MUST stay). Erring this way only adds redundant blinks where a
        // jump also happens to reach; the jump edges are still there and cost less.
        int jumpReach = (int) Math.floor(BotPhysicsEngine.calculateMaxJumpHeight(
                new BotMovementProfile(BotMovementProfile.BASE_TOTAL_STAT,
                        BotMovementProfile.MIN_JUMP_STAT)));
        // Columns come from the REGION, not from the passed-in anchors: those are the jump-edge
        // samples, sized by the baker's walk step and jump apex, so reusing them made a blink's
        // presence depend on who baked the map (jump 110 -> jumpInset 45, jump 115 -> 52, hence a
        // different sample set and different blinks for the same map). A blink only needs to know
        // "is there a wall on this column", which a fixed stride answers for every body alike.
        int first = from.minX + TELEPORT_ANCHOR_INSET_PX;
        int last = from.maxX - TELEPORT_ANCHOR_INSET_PX;
        if (first > last) {
            // A ledge narrower than the lip insets. Skipping it would drop the blink from exactly
            // the platforms that need it most (a narrow shelf is where a step is hardest), so
            // sample the middle instead of nothing.
            first = last = from.minX + from.width() / 2;
        }
        boolean allowDownwardBlink = GCMovementSkills.needsDownwardTeleportEdges(map);
        boolean mageTrial = map.getId() == CrimsonwoodPQBot.MAGE_TRIAL;
        for (int x = first; x <= last; x += TELEPORT_ANCHOR_STRIDE_PX) {
            Point anchor = from.pointAt(x);
            // The mage trial has one-way gaps and staggered cells. Test both directions
            // with the same landing search used by the cast, leaving room for approach error.
            if (mageTrial) {
                for (int dir = -1; dir <= 1; dir += 2) {
                    Point landing = GCMovementSkills.horizontalTeleportLanding(map, anchor, dir);
                    if (landing == null) continue;
                    var cell = findRegionBelow(map, regionsById, regionIdByFootholdId, landing);
                    if (cell == null || cell == from || landing.x < cell.minX + TELEPORT_ANCHOR_INSET_PX
                            || landing.x > cell.maxX - TELEPORT_ANCHOR_INSET_PX) continue;
                    addEdge(from.id, cell.id, BotNavigationGraph.EdgeType.TELEPORT, anchor, landing, 0, 0,
                            BotNavigationManager.TELEPORT_USE_COOLDOWN_MS, outgoing, edgeKeys);
                }
            }
            if (allowDownwardBlink) {
                Point below = GCMovementSkills.downTeleportLanding(map, anchor);
                if (below != null) {
                    Foothold footing = BotPhysicsEngine.findGroundFoothold(map, below);
                    int to = footing == null ? -1 : regionIdByFootholdId.getOrDefault(footing.getId(), -1);
                    if (to >= 0 && to != from.id) {
                        addEdge(from.id, to, BotNavigationGraph.EdgeType.TELEPORT, anchor, below, 0, 0,
                                BotNavigationManager.TELEPORT_USE_COOLDOWN_MS, outgoing, edgeKeys);
                    }
                }
            }
            Point above = BotPhysicsEngine.findGroundPointAbove(map, anchor,
                    GCMovementSkills.TELEPORT_RANGE_PX);
            if (above == null) {
                continue; // nothing overhead: no vertical step here at all
            }
            if (anchor.y - above.y <= jumpReach) {
                continue; // a jump already covers this step - the JUMP edges own it
            }
            // Ask the executor's own rule, aiming at the platform above on this very column.
            // The profile is fixed (weakest legs) for the same reason as jumpReach: this answer
            // decides an EDGE, so it must not vary with whoever baked the map.
            Point landing = GCMovementSkills.landingToward(map, anchor, anchor.x, above.y,
                    new BotMovementProfile(BotMovementProfile.BASE_TOTAL_STAT,
                            BotMovementProfile.MIN_JUMP_STAT),
                    BotMovementCapabilities.NONE);
            if (landing == null) {
                continue;
            }
            BotNavigationGraph.Region to = findRegionBelow(map, regionsById, regionIdByFootholdId,
                    new Point(landing.x, landing.y - BotPhysicsEngine.cfg.MAX_SNAP_DROP));
            if (to == null || to.id == from.id) {
                continue; // the same platform: not a step
            }
            addEdge(from.id, to.id, BotNavigationGraph.EdgeType.TELEPORT,
                    anchor, landing, 0, 0, 0, outgoing, edgeKeys);
        }
    }

    /** Blink sample stride along a ledge: dense enough to find narrow doors, sparse enough to stay cheap. */
    private static final int TELEPORT_ANCHOR_STRIDE_PX = 20;
    /** Keep blink samples off the very lip of a ledge (a blink fired while sliding off it misses). */
    private static final int TELEPORT_ANCHOR_INSET_PX = 8;

    /*
     * Jump-edge launch state: the three launchStepX classes {-walkStep, 0, +walkStep} are
     * COMPLETE even on slippery ground — no extra launch-speed classes or momentum chaining
     * state are needed. Packet-verified client physics (see Config.AIR_CONTROL_ACCEL_PXSS):
     * a jump with a direction held snaps to ±walkSpeed at takeoff regardless of ground speed
     * (so a directional hop needs no runway and loses nothing to a slow icy start or a
     * halved post-landing slide), and a no-input jump carries the current hspeed (bounded by
     * ±walkSpeed, and the executor brakes vertical jumps to ~0 first — "jump-slide" gate).
     * Holding the launch direction keeps vx constant above the air input band.
     * Braked jumps start at the same speed and hold the opposite direction in flight.
     */
    private static void addJumpEdges(BotNavigationGraph.Region from,
                                     MapleMap map,
                                     Map<Integer, BotNavigationGraph.Region> regionsById,
                                     Map<Integer, Integer> regionIdByFootholdId,
                                     List<Point> anchors,
                                     Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                     Set<String> edgeKeys,
                                     JumpLandingCache jumpLandingCache,
                                     JumpLandingCache braked,
                                     BotMovementProfile movementProfile) {
        long startedAt = System.nanoTime();
        int jumpStep = BotPhysicsEngine.walkStep(map, movementProfile);
        JumpBuildStats stats = new JumpBuildStats();
        List<JumpVerdictKey> missedAscents = new ArrayList<>();
        for (Point anchor : anchors) {
            for (int launchStepX : new int[]{-jumpStep, 0, jumpStep}) {
                BotPhysicsEngine.PostLandingJump simulatedLanding = simulateJumpLandingCached(
                        map, anchor, launchStepX, jumpLandingCache, stats, movementProfile);
                if (simulatedLanding == null) {
                    continue;
                }
                BotPhysicsEngine.JumpLanding landing = simulatedLanding.landing();
                if (simulatedLanding.lostGround() && (launchStepX == 0 || landing.point().y >= anchor.y)) {
                    continue;
                }
                Foothold floor = simulatedLanding.lostGround() ? landing.foothold() : simulatedLanding.finalFoothold();
                int toRegionId = regionIdByFootholdId.getOrDefault(floor.getId(), -1);
                BotNavigationGraph.Region to = regionsById.get(toRegionId);
                if (to == null || to.id == from.id) {
                    continue;
                }
                if (Math.abs(landing.point().x - anchor.x) < 6 && Math.abs(landing.point().y - anchor.y) < 6) {
                    continue;
                }

                if (simulatedLanding.lostGround()) {
                    missedAscents.add(new JumpVerdictKey(from.id, anchor.x, launchStepX, to.id));
                } else {
                    addJumpWindow(from, map, regionIdByFootholdId, anchor.x, launchStepX, to.id,
                            stats, jumpLandingCache, movementProfile, outgoing, edgeKeys);
                }
            }
        }

        // When the full jump spans the entire tread, even taking off at the back
        // can overshoot the next stair. Braking in flight gives a wider takeoff
        // window than waiting until touchdown to release the key.
        boolean narrow = !map.isSwim() && from.width() < 2 * jumpStep * BotPhysicsEngine.jumpForcePerTick(movementProfile)
                / BotPhysicsEngine.gravityPerTick();
        if (narrow || !missedAscents.isEmpty()) {
            Set<Integer> reached = new HashSet<>();
            for (var edge : outgoing.getOrDefault(from.id, List.of())) {
                if (edge.type == BotNavigationGraph.EdgeType.JUMP) reached.add(edge.toRegionId);
            }
            if (narrow) {
                for (int dx = -jumpStep; dx <= jumpStep; dx += 2 * jumpStep) {
                    Point start = dx > 0 ? from.leftPoint() : from.rightPoint();
                    var jump = simulateJumpLandingCached(map, start, dx, braked, stats, movementProfile);
                    if (jump == null || jump.lostGround()) continue;
                    int target = regionIdByFootholdId.getOrDefault(jump.finalFoothold().getId(), -1);
                    if (target < 0 || target == from.id || reached.contains(target)) continue;
                    if (addJumpWindow(from, map, regionIdByFootholdId, start.x, dx, target,
                            stats, braked, movementProfile, outgoing, edgeKeys)) {
                        reached.add(target);
                    }
                }
            }
            if (!missedAscents.isEmpty()) {
                JumpLandingCache released = new JumpLandingCache(jumpLandingCache, false);
                for (var jump : missedAscents) {
                    if (!reached.contains(jump.targetRegionId())) {
                        addJumpWindow(from, map, regionIdByFootholdId, jump.launchX(), jump.launchStepX(),
                                jump.targetRegionId(), stats, released, movementProfile, outgoing, edgeKeys);
                    }
                }
            }
        }

        BuildProfileBuilder profile = ACTIVE_BUILD_PROFILE.get();
        if (profile != null) {
            profile.recordJumpRegion(new JumpRegionProfile(
                    from.id,
                    from.width(),
                    stats.sampleCount,
                    stats.edgeCount,
                    stats.cacheHits,
                    stats.cacheMisses,
                    System.nanoTime() - startedAt));
        }
    }

    // The thief trial has several ascents and a 290px gap that a walking jump cannot clear.
    // Check both ends of the approach tolerance. The live takeoff pixel is checked again on launch.
    private static void addFlashJumps(BotNavigationGraph.Region from, MapleMap map, Map<Integer, Integer> regions,
                                      Map<Integer, List<BotNavigationGraph.Edge>> outgoing, BotMovementProfile profile) {
        int step = BotPhysicsEngine.walkStep(map, profile);
        Set<Integer> reached = new HashSet<>();
        for (var edge : outgoing.getOrDefault(from.id, List.of())) reached.add(edge.toRegionId);
        for (int dir = -1; dir <= 1; dir += 2) {
            for (int x = from.minX + step; x <= from.maxX - step; x += step) {
                Point start = from.pointAt(x);
                var landing = BotPhysicsEngine.simulateFlashJumpLanding(map, start, dir, profile, 1f);
                if (landing == null || landing.point().y > start.y) continue;
                int to = regions.getOrDefault(landing.foothold().getId(), -1);
                if (to < 0 || to == from.id || reached.contains(to)) continue;
                if (!arcLandsInTargetRegion(BotPhysicsEngine.simulateFlashJumpLanding(
                        map, from.pointAt(x - step), dir, profile, 1f), to, regions)
                        || !arcLandsInTargetRegion(BotPhysicsEngine.simulateFlashJumpLanding(
                        map, from.pointAt(x + step), dir, profile, 1f), to, regions)) continue;
                reached.add(to);
                outgoing.computeIfAbsent(from.id, ignored -> new ArrayList<>()).add(
                        BotNavigationGraph.Edge.flashJump(from.id, to, start, landing.point(), dir * step, landing.timeMs()));
            }
        }
    }

    private static boolean addJumpWindow(BotNavigationGraph.Region from, MapleMap map,
                                      Map<Integer, Integer> regionIdByFootholdId, int anchorX,
                                      int launchStepX, int targetId, JumpBuildStats stats,
                                      JumpLandingCache cache, BotMovementProfile movementProfile,
                                      Map<Integer, List<BotNavigationGraph.Edge>> outgoing, Set<String> edgeKeys) {
        JumpLaunchWindow window = expandJumpLaunchWindow(from, map, regionIdByFootholdId,
                anchorX, launchStepX, targetId, stats, cache, movementProfile);
        if (window == null) return false;
        addEdge(from.id, targetId, BotNavigationGraph.EdgeType.JUMP,
                window.startPoint(), window.endPoint(), window.minX(), window.maxX(),
                window.validMinX(), window.validMaxX(), launchStepX, cache.brakeInAir, window.landingTimeMs(),
                outgoing, edgeKeys);
        stats.edgeCount++;
        return true;
    }

    private static BotPhysicsEngine.PostLandingJump simulateJumpLandingCached(MapleMap map,
                                                                              Point start,
                                                                              int launchStepX,
                                                                              JumpLandingCache jumpLandingCache,
                                                                              JumpBuildStats stats,
                                                                              BotMovementProfile movementProfile) {
        JumpLandingKey key = new JumpLandingKey(start.x, start.y, launchStepX);
        BotPhysicsEngine.PostLandingJump cachedLanding = jumpLandingCache.hits.get(key);
        if (cachedLanding != null) {
            recordJumpSample(stats, true);
            return cachedLanding;
        }
        if (jumpLandingCache.misses.contains(key)) {
            recordJumpSample(stats, true);
            return null;
        }

        BotPhysicsEngine.PostLandingJump landing;
        if (!jumpLandingCache.releaseOnLanding()) {
            landing = BotPhysicsEngine.simulateJumpLandingWithPostLandingTicks(
                    map, start, launchStepX, movementProfile, JUMP_POST_LANDING_STABILITY_TICKS);
        } else {
            var held = jumpLandingCache.held == null ? null : jumpLandingCache.held.hits.get(key);
            var touchdown = held != null ? held.landing()
                    : BotPhysicsEngine.simulateJumpLanding(map, start, launchStepX, movementProfile,
                            jumpLandingCache.brakeInAir);
            landing = touchdown != null && touchdown.point().y < start.y
                    ? BotPhysicsEngine.simulatePostLandingGroundTicks(map, touchdown, 0,
                        movementProfile, JUMP_POST_LANDING_STABILITY_TICKS)
                    : null;
        }
        if (landing == null) {
            jumpLandingCache.misses.add(key);
        } else {
            jumpLandingCache.hits.put(key, landing);
        }
        recordJumpSample(stats, false);
        return landing;
    }

    private static Point simulateGroundJumpRopeGrabCached(MapleMap map,
                                                          Point start,
                                                          int launchStepX,
                                                          Rope rope,
                                                          RopeGrabCache ropeGrabCache,
                                                          JumpBuildStats stats,
                                                          BotMovementProfile movementProfile) {
        RopeGrabKey key = new RopeGrabKey(start.x, start.y, launchStepX,
                rope.x(), rope.topY(), rope.bottomY());
        Point cachedGrab = ropeGrabCache.hits.get(key);
        if (cachedGrab != null) {
            recordJumpSample(stats, true);
            return new Point(cachedGrab);
        }
        if (ropeGrabCache.misses.contains(key)) {
            recordJumpSample(stats, true);
            return null;
        }

        Point grab = BotPhysicsEngine.simulateGroundJumpRopeGrab(map, start, launchStepX, rope, movementProfile);
        if (grab == null) {
            ropeGrabCache.misses.add(key);
        } else {
            ropeGrabCache.hits.put(key, new Point(grab));
        }
        recordJumpSample(stats, false);
        return grab;
    }

    private static void recordJumpSample(JumpBuildStats stats, boolean cacheHit) {
        BuildProfileBuilder profile = ACTIVE_BUILD_PROFILE.get();
        if (profile != null) {
            profile.recordJumpSample(cacheHit);
        }
        stats.sampleCount++;
        if (cacheHit) {
            stats.cacheHits++;
        } else {
            stats.cacheMisses++;
        }
    }

    private static Map<Integer, List<Point>> buildAnchorsByRegionId(MapleMap map,
                                                                    List<BotNavigationGraph.Region> regions,
                                                                    Map<Integer, List<Integer>> featureXsByRegionId,
                                                                    BotMovementProfile movementProfile) {
        Map<Integer, List<Point>> anchorsByRegionId = new HashMap<>();
        for (BotNavigationGraph.Region region : regions) {
            if (region.isRopeRegion) {
                continue;
            }
            anchorsByRegionId.put(region.id, anchorPoints(map, region, featureXsByRegionId.getOrDefault(region.id, List.of()), movementProfile));
        }
        return anchorsByRegionId;
    }

    private static JumpLaunchWindow expandJumpLaunchWindow(BotNavigationGraph.Region from,
                                                           MapleMap map,
                                                           Map<Integer, Integer> regionIdByFootholdId,
                                                           int anchorX,
                                                           int launchStepX,
                                                           int targetRegionId,
                                                           JumpBuildStats stats,
                                                           JumpLandingCache jumpLandingCache,
                                                           BotMovementProfile movementProfile) {
        if (!isValidJumpLaunchX(from, map, regionIdByFootholdId, anchorX, launchStepX, targetRegionId,
                stats, jumpLandingCache, movementProfile)) {
            return null;
        }

        int minX = findJumpBoundary(from, map, regionIdByFootholdId, anchorX, launchStepX, targetRegionId,
                true, stats, jumpLandingCache, movementProfile);
        int maxX = findJumpBoundary(from, map, regionIdByFootholdId, anchorX, launchStepX, targetRegionId,
                false, stats, jumpLandingCache, movementProfile);
        // Ours (LPQ stage-1 shelf loop): the pre-inset validated span rides on the edge, so the
        // executor's ±walkStep launch phase can be clamped to it. When the inset below collapses
        // the window (validated span < 2 x margin), the phase band around the single stamped pixel
        // otherwise re-reaches the REJECTED pixels outside the span — the arc fires, overshots,
        // falls two floors, and the chase loops (the "追怪但不跳上平台" report).
        int validMinX = minX;
        int validMaxX = maxX;
        // Inset the window by the executor's launch phase before it is stamped onto the edge, so the
        // whole reachable takeoff span sits strictly inside the validated window (see jumpLaunchMargin:
        // an edge-pressed window is what lets a small-platform jump overfly its target and fall).
        int[] inset = insetJumpLaunchWindow(from, minX, maxX, jumpLaunchMargin(map, movementProfile));
        minX = inset[0];
        maxX = inset[1];
        // Ours (dense-stair sway, review): the two boundary searches only find the ENDS of the
        // valid run, so on a map whose landing flips between regions every few px (a stair lattice
        // whose arcs skim a neighbouring tread) the span can contain interior pixels that do NOT
        // reach toRegionId. The inset above can now hand back a multi-pixel interior span instead
        // of one pixel, so it must not assume contiguity: shrink the window around its centre to a
        // run whose EVERY pixel the builder validates. Without this the executor could fire from a
        // rejected pixel - the very overfly-the-target failure the inset exists to prevent.
        int[] contiguous = contiguousValidJumpSpan(from, map, regionIdByFootholdId, minX, maxX,
                launchStepX, targetRegionId, stats, jumpLandingCache, movementProfile);
        if (contiguous == null) {
            return null;
        }
        minX = contiguous[0];
        maxX = contiguous[1];

        int representativeX = (minX + maxX) / 2;
        Point representativeStart = from.pointAt(representativeX);
        BotPhysicsEngine.PostLandingJump representativeSimulation =
                simulateJumpLandingCached(map, representativeStart, launchStepX, jumpLandingCache, stats, movementProfile);
        if (representativeSimulation == null || representativeSimulation.lostGround()) {
            return null;
        }

        int landingRegionId = regionIdByFootholdId.getOrDefault(representativeSimulation.finalFoothold().getId(), -1);
        if (landingRegionId != targetRegionId) {
            return null;
        }

        return new JumpLaunchWindow(minX, maxX, validMinX, validMaxX,
                representativeStart, representativeSimulation.landing().point(),
                representativeSimulation.landing().timeMs());
    }

    private static int[] contiguousValidJumpSpan(BotNavigationGraph.Region from,
                                                 MapleMap map,
                                                 Map<Integer, Integer> regionIdByFootholdId,
                                                 int minX,
                                                 int maxX,
                                                 int launchStepX,
                                                 int targetRegionId,
                                                 JumpBuildStats stats,
                                                 JumpLandingCache jumpLandingCache,
                                                 BotMovementProfile movementProfile) {
        int lo = Math.clamp(minX, from.minX, from.maxX);
        int hi = Math.clamp(maxX, from.minX, from.maxX);
        if (lo > hi) {
            return null;
        }
        // Walk outward from the centre while the pixel validates, so the result is always a
        // contiguous run of validated pixels. The centre is not necessarily valid (a bad pixel can
        // sit mid-span on a stair lattice), so it is tested too and a fully-invalid span yields
        // null - the caller then drops the edge rather than stamping an unflyable window.
        int centre = Math.clamp((lo + hi) / 2, lo, hi);
        if (!isValidJumpLaunchX(from, map, regionIdByFootholdId, centre, launchStepX, targetRegionId,
                stats, jumpLandingCache, movementProfile)) {
            return null;
        }
        int left = centre;
        while (left - 1 >= lo && isValidJumpLaunchX(from, map, regionIdByFootholdId, left - 1, launchStepX,
                targetRegionId, stats, jumpLandingCache, movementProfile)) {
            left--;
        }
        int right = centre;
        while (right + 1 <= hi && isValidJumpLaunchX(from, map, regionIdByFootholdId, right + 1, launchStepX,
                targetRegionId, stats, jumpLandingCache, movementProfile)) {
            right++;
        }
        return new int[]{left, right};
    }

    private static int findJumpBoundary(BotNavigationGraph.Region from,
                                        MapleMap map,
                                        Map<Integer, Integer> regionIdByFootholdId,
                                        int startX,
                                        int launchStepX,
                                        int targetRegionId,
                                        boolean searchLeft,
                                        JumpBuildStats stats,
                                        JumpLandingCache jumpLandingCache,
                                        BotMovementProfile movementProfile) {
        int limitX = searchLeft ? from.minX : from.maxX;
        int validX = startX;
        int invalidX = startX;
        int step = 1;

        while (true) {
            int probeX = searchLeft
                    ? Math.max(limitX, startX - step)
                    : Math.min(limitX, startX + step);
            if (probeX == validX) {
                break;
            }

            if (!isValidJumpLaunchX(from, map, regionIdByFootholdId, probeX,
                    launchStepX, targetRegionId, stats, jumpLandingCache, movementProfile)) {
                invalidX = probeX;
                break;
            }

            validX = probeX;
            if (probeX == limitX) {
                return probeX;
            }
            // A wall can kill the landing momentum just beyond an unsafe pixel. For a
            // jump that releases on landing the entire pre-inset span must be safe, including the
            // executor's one-step tolerance, so stop at the first gap on either side.
            step = jumpLandingCache.releaseOnLanding() ? step + 1 : step * 2;
        }

        while (Math.abs(validX - invalidX) > 1) {
            int probeX = (validX + invalidX) / 2;
            if (isValidJumpLaunchX(from, map, regionIdByFootholdId, probeX,
                    launchStepX, targetRegionId, stats, jumpLandingCache, movementProfile)) {
                validX = probeX;
            } else {
                invalidX = probeX;
            }
        }
        return validX;
    }

    /*
     * How far inside a jump launch window the executor may actually take off — one walk step. The
     * navigator fires the jump the instant the bot is within one walk step of the selected launch x
     * (BotNavigationManager.canExecuteSelectedJumpFromCurrentPosition) and the deepen pass walks a
     * further step or two into the window, so a takeoff pixel can sit a whole walk step past the
     * window's far end. On a small platform whose arc only just clears its edge, that phase error
     * overflies the target and the bot falls — the reported "jump to another platform misses and it
     * plunges to the bottom". Insetting every window end by this keeps the whole reachable takeoff
     * span inside the window, so the arc that the builder validated is the arc the executor flies.
     * Measured on the Orbis Tower floors: with the un-inset windows ~6.5% of same-or-higher jumps
     * missed; the inset cut that to ~1.3%, and no ground region became unreachable.
     *
     * The inset never grows past the ledge, and a window narrower than two walk steps is clamped to
     * its own centre rather than emptied, so no platform loses its only launch.
     */
    static int jumpLaunchMargin(MapleMap map, BotMovementProfile movementProfile) {
        return Math.max(1, BotPhysicsEngine.walkStep(map, movementProfile));
    }

    /*
     * Inset a validated launch window's ends by the executor's launch phase, keeping at least one
     * usable pixel (or the window's own centre when it is too thin to inset). Returns {minX, maxX}.
     */
    static int[] insetJumpLaunchWindow(BotNavigationGraph.Region from, int minX, int maxX,
                                       int margin) {
        int lo = minX + margin;
        int hi = maxX - margin;
        if (lo > hi) {
            // Ours (dense-stair sway): a window too narrow to inset must not always collapse to one
            // pixel. Collapsing protects an edge-pressed window (the last pixels of a small ledge,
            // where a takeoff one phase-step past the validated span overflies the target and the
            // bot falls - the Orbis Tower / LPQ shelf-1 report). It actively hurts an INTERIOR thin
            // window: the takeoff span itself is only a few px wide, a full-speed bot strides ~one
            // walk step per tick, and a single-pixel target is stepped straight over. It then paces
            // in front of the takeoff point (the reported "低处往上走、路过密集台阶时原地左右摇摆")
            // until the 500 ms no-progress watchdog rescue-hops it.
            //
            // Both concerns are satisfied by keeping the whole validated span ONLY when the window
            // does not touch the ledge edge: nothing can be overflown past a ledge that is not
            // there. An edge-pressed window keeps the old centre collapse.
            boolean pressedAgainstEdge = minX <= from.minX || maxX >= from.maxX;
            int clampedLo = Math.clamp(minX, from.minX, from.maxX);
            int clampedHi = Math.clamp(maxX, from.minX, from.maxX);
            if (!pressedAgainstEdge && clampedLo <= clampedHi) {
                return new int[]{clampedLo, clampedHi};
            }
            int center = Math.clamp((minX + maxX) / 2, from.minX, from.maxX);
            return new int[]{center, center};
        }
        return new int[]{lo, hi};
    }


    private static boolean isValidJumpLaunchX(BotNavigationGraph.Region from,
                                              MapleMap map,
                                              Map<Integer, Integer> regionIdByFootholdId,
                                              int launchX,
                                              int launchStepX,
                                              int targetRegionId,
                                              JumpBuildStats stats,
                                              JumpLandingCache jumpLandingCache,
                                              BotMovementProfile movementProfile) {
        // The verdict depends only on (region, launch pixel, launch class, target), so memoize it:
        // a pixel's answer is asked for again by the next anchor's window search on the same ledge.
        JumpVerdictKey key = new JumpVerdictKey(from.id, launchX, launchStepX, targetRegionId);
        Boolean cached = jumpLandingCache.verdicts.get(key);
        if (cached != null) {
            return cached;
        }
        boolean valid = computeJumpLaunchValid(from, map, regionIdByFootholdId, launchX, launchStepX,
                targetRegionId, stats, jumpLandingCache, movementProfile);
        jumpLandingCache.verdicts.put(key, valid);
        return valid;
    }

    private static boolean computeJumpLaunchValid(BotNavigationGraph.Region from,
                                                  MapleMap map,
                                                  Map<Integer, Integer> regionIdByFootholdId,
                                                  int launchX,
                                                  int launchStepX,
                                                  int targetRegionId,
                                                  JumpBuildStats stats,
                                                  JumpLandingCache jumpLandingCache,
                                                  BotMovementProfile movementProfile) {
        if (!isApproachableJumpLaunchX(from, map, launchX)) {
            return false;
        }
        BotPhysicsEngine.PostLandingJump landing = simulateJumpLandingCached(
                map, from.pointAt(launchX), launchStepX, jumpLandingCache, stats, movementProfile);
        return landing != null
                && !landing.lostGround()
                && regionIdByFootholdId.getOrDefault(landing.finalFoothold().getId(), -1) == targetRegionId;
    }

    /*
     * Does a jump fired from {@code from} with {@code launchStepX} actually land in {@code targetRegionId}?
     *
     * The graph builder stamped an edge's launch window by validating each pixel inside it with this
     * flight sim (isValidJumpLaunchX). Execution, however, fires whenever the bot is within one walk
     * step of the selected launch x (isWithinJumpLaunchWindow tolerates the ±walkStep launch phase), and
     * a window too thin to inset collapses to a single pixel (insetJumpLaunchWindow) — so the phase
     * band can reach past the validated span. On a small ledge that pixel's arc falls back onto the
     * SOURCE platform, and the bot bounces there forever. The runtime gate re-runs this predicate from
     * the bot's live pixel, so execution can only launch an arc the builder would have accepted.
     */
    static boolean jumpArcReachesTarget(MapleMap map,
                                        Point from,
                                        BotNavigationGraph.Edge edge,
                                        Map<Integer, Integer> regionIdByFootholdId,
                                        BotMovementProfile movementProfile) {
        if (map == null || from == null || regionIdByFootholdId == null) {
            return true; // no geometry to disagree with — never strand a bot on a missing map
        }
        var landing = edge.flashJump
                ? BotPhysicsEngine.simulateFlashJumpLanding(map, from, Integer.signum(edge.launchStepX), movementProfile, 1f)
                : BotPhysicsEngine.simulateJumpLanding(map, from, edge.launchStepX, movementProfile, edge.brakeInAir);
        return arcLandsInTargetRegion(landing, edge.toRegionId, regionIdByFootholdId);
    }

    /* The decision half of jumpArcReachesTarget, split out so the accept/reject rule is unit-testable
     * without a MapleMap (a real one cannot be built in a test — see SwimWallClimbSimulationTest). */
    static boolean arcLandsInTargetRegion(BotPhysicsEngine.JumpLanding landing,
                                          int targetRegionId,
                                          Map<Integer, Integer> regionIdByFootholdId) {
        if (landing == null || landing.foothold() == null) {
            return false;
        }
        return regionIdByFootholdId.getOrDefault(landing.foothold().getId(), -1) == targetRegionId;
    }

    private static boolean isApproachableJumpLaunchX(BotNavigationGraph.Region from, MapleMap map, int launchX) {
        if (from == null || from.isRopeRegion || map == null) {
            return false;
        }
        Point launchPoint = from.pointAt(launchX);
        if (isBlockedWallBoundaryLaunch(map, launchPoint)) {
            return false;
        }
        if (launchX > from.minX && canWalkToLaunchX(from, map, launchX - 1, launchX)) {
            return true;
        }
        return launchX < from.maxX && canWalkToLaunchX(from, map, launchX + 1, launchX);
    }

    private static JumpLaunchWindow expandRopeGrabLaunchWindow(BotNavigationGraph.Region from,
                                                               MapleMap map,
                                                               int anchorX,
                                                               int launchStepX,
                                                               Rope rope,
                                                               JumpBuildStats stats,
                                                               RopeGrabCache ropeGrabCache,
                                                               BotMovementProfile movementProfile) {
        if (!isValidRopeGrabLaunchX(from, map, anchorX, launchStepX, rope, stats, ropeGrabCache, movementProfile)) {
            return null;
        }

        int minX = findRopeGrabBoundary(from, map, anchorX, launchStepX, rope,
                true, stats, ropeGrabCache, movementProfile);
        int maxX = findRopeGrabBoundary(from, map, anchorX, launchStepX, rope,
                false, stats, ropeGrabCache, movementProfile);

        int representativeX = (minX + maxX) / 2;
        Point representativeStart = from.pointAt(representativeX);
        Point representativeGrab = simulateGroundJumpRopeGrabCached(
                map, representativeStart, launchStepX, rope, ropeGrabCache, stats, movementProfile);
        if (representativeGrab == null) {
            return null;
        }

        int travelMs = BotPhysicsEngine.estimateGroundJumpRopeGrabTimeMs(
                map, representativeStart, launchStepX, rope, movementProfile);
        return new JumpLaunchWindow(minX, maxX, minX, maxX, representativeStart, representativeGrab, travelMs);
    }

    private static int findRopeGrabBoundary(BotNavigationGraph.Region from,
                                            MapleMap map,
                                            int startX,
                                            int launchStepX,
                                            Rope rope,
                                            boolean searchLeft,
                                            JumpBuildStats stats,
                                            RopeGrabCache ropeGrabCache,
                                            BotMovementProfile movementProfile) {
        int limitX = searchLeft ? from.minX : from.maxX;
        int validX = startX;
        int invalidX = startX;
        int step = 1;

        while (true) {
            int probeX = searchLeft
                    ? Math.max(limitX, startX - step)
                    : Math.min(limitX, startX + step);
            if (probeX == validX) {
                break;
            }

            if (!isValidRopeGrabLaunchX(from, map, probeX, launchStepX, rope, stats, ropeGrabCache, movementProfile)) {
                invalidX = probeX;
                break;
            }

            validX = probeX;
            if (probeX == limitX) {
                return probeX;
            }
            step *= 2;
        }

        while (Math.abs(validX - invalidX) > 1) {
            int probeX = (validX + invalidX) / 2;
            if (isValidRopeGrabLaunchX(from, map, probeX, launchStepX, rope, stats, ropeGrabCache, movementProfile)) {
                validX = probeX;
            } else {
                invalidX = probeX;
            }
        }
        return validX;
    }

    private static boolean isValidRopeGrabLaunchX(BotNavigationGraph.Region from,
                                                  MapleMap map,
                                                  int launchX,
                                                  int launchStepX,
                                                  Rope rope,
                                                  JumpBuildStats stats,
                                                  RopeGrabCache ropeGrabCache,
                                                  BotMovementProfile movementProfile) {
        if (!isApproachableJumpLaunchX(from, map, launchX)) {
            return false;
        }
        Point grab = simulateGroundJumpRopeGrabCached(
                map, from.pointAt(launchX), launchStepX, rope, ropeGrabCache, stats, movementProfile);
        return grab != null;
    }

    private static boolean isBlockedWallBoundaryLaunch(MapleMap map, Point launchPoint) {
        if (map == null || map.getFootholds() == null || launchPoint == null) {
            return false;
        }

        // Probe the shared per-tree collision index instead of recollecting every foothold:
        // map.getFootholds().getAllFootholds() rebuilds a whole LinkedList on every call, and
        // this probe sits inside the launch-boundary search and runs thousands of times per bake
        // (measured: 115k recollects / 98.7M items on a 854-foothold map, ~35% of build time).
        // The index's wall list carries exactly the CollidableWall subset (same isCollidableWall
        // predicate, same source list), so the answer is unchanged — verified graph-identical.
        for (Foothold foothold : BotPhysicsEngine.collidableWalls(map)) {
            if (foothold.getX1() != launchPoint.x) {
                continue;
            }

            int minY = Math.min(foothold.getY1(), foothold.getY2());
            int maxY = Math.max(foothold.getY1(), foothold.getY2());
            if (launchPoint.y > minY && launchPoint.y <= maxY) {
                return true;
            }
        }
        return false;
    }

    private static boolean canWalkToLaunchX(BotNavigationGraph.Region from, MapleMap map, int fromX, int launchX) {
        Point fromPoint = from.pointAt(fromX);
        Point launchPoint = from.pointAt(launchX);
        if (fromPoint == null || launchPoint == null || fromPoint.equals(launchPoint)) {
            return false;
        }
        return BotPhysicsEngine.canWalkGroundStep(map, fromPoint, launchPoint.x - fromPoint.x);
    }

    // --- Rope entry edges: ground/rope region → rope region ---

    private static void addRopeEntryEdges(BotNavigationGraph.Region ropeRegion,
                                          List<BotNavigationGraph.Region> groundRegions,
                                          Map<Integer, Rope> ropeByRegionId,
                                          MapleMap map,
                                          Map<Integer, List<Point>> anchorsByRegionId,
                                          Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                          Set<String> edgeKeys,
                                          RopeGrabCache ropeGrabCache,
                                          BotMovementProfile movementProfile) {
        Rope rope = ropeByRegionId.get(ropeRegion.id);
        if (rope == null) {
            return;
        }

        int ropeX = rope.x();
        int walkStep = BotMovementManager.walkStep(map, movementProfile);
        JumpBuildStats stats = new JumpBuildStats();
        for (BotNavigationGraph.Region ground : groundRegions) {
            for (Point anchor : anchorsByRegionId.getOrDefault(ground.id, List.of())) {
                if (BotPhysicsEngine.tooFarAboveRope(anchor, rope)) continue;
                int firstClimbableY = BotPhysicsEngine.firstClimbableY(rope);
                boolean canGrab = Math.abs(anchor.x - ropeX) <= BotMovementManager.cfg.ROPE_GRAB_X
                        && anchor.y >= firstClimbableY && anchor.y <= rope.bottomY();
                boolean canTopGrab = Math.abs(anchor.x - ropeX) <= BotMovementManager.cfg.ROPE_GRAB_X
                        && anchor.y < rope.topY();
                boolean canJumpGrab = BotMovementManager.canReachRopeFromGround(map, anchor, rope, movementProfile);
                boolean canTopStep = anchor.y <= rope.topY() + BotMovementManager.cfg.JUMP_Y_THRESH
                        && Math.abs(anchor.x - ropeX) <= BotMovementManager.cfg.ROPE_GRAB_X;

                if (canGrab) {
                    Point ropePoint = new Point(ropeX, Math.max(firstClimbableY, Math.min(anchor.y, rope.bottomY())));
                    addEdge(ground.id, ropeRegion.id, BotNavigationGraph.EdgeType.CLIMB,
                            anchor, ropePoint, 0, 0, BotPhysicsEngine.cfg.TICK_MS, outgoing, edgeKeys);
                    continue;
                }

                if (canTopGrab) {
                    addEdge(ground.id, ropeRegion.id, BotNavigationGraph.EdgeType.CLIMB,
                            anchor, new Point(ropeX, firstClimbableY), 0, 0, BotPhysicsEngine.cfg.TICK_MS, outgoing, edgeKeys);
                    continue;
                }

                if (canTopStep) {
                    Point ropeGrab = BotPhysicsEngine.simulateTopRopeEntryGrab(map, anchor, rope);
                    if (ropeGrab != null) {
                        int cost = BotPhysicsEngine.estimateTopRopeEntryGrabTimeMs(map, anchor, rope);
                        addEdge(ground.id, ropeRegion.id, BotNavigationGraph.EdgeType.CLIMB,
                                anchor, ropeGrab, 0, 0, cost, outgoing, edgeKeys);
                    }
                }

                if (canJumpGrab) {
                    for (int jumpStep : new int[]{-walkStep, 0, walkStep}) {
                        JumpLaunchWindow launchWindow = expandRopeGrabLaunchWindow(
                                ground, map, anchor.x, jumpStep, rope, stats, ropeGrabCache, movementProfile);
                        if (launchWindow == null) {
                            continue;
                        }
                        addEdge(ground.id, ropeRegion.id, BotNavigationGraph.EdgeType.CLIMB,
                                launchWindow.startPoint(), launchWindow.endPoint(),
                                launchWindow.minX(), launchWindow.maxX(),
                                jumpStep, 0, launchWindow.landingTimeMs(), outgoing, edgeKeys);
                    }
                }
            }
        }
    }

    // --- Rope exit edges: rope region → ground/rope region ---

    private static void addRopeExitEdges(BotNavigationGraph.Region ropeRegion,
                                         List<BotNavigationGraph.Region> ropeRegions,
                                         Map<Integer, Rope> ropeByRegionId,
                                         MapleMap map,
                                         Map<Integer, BotNavigationGraph.Region> regionsById,
                                         Map<Integer, Integer> regionIdByFootholdId,
                                         Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                         Set<String> edgeKeys,
                                         BotMovementProfile movementProfile) {
        Rope rope = ropeByRegionId.get(ropeRegion.id);
        if (rope == null) {
            return;
        }

        int ropeX = rope.x();
        int jumpStep = BotMovementManager.walkStep(map, movementProfile);
        int maxRopeJumpDx = BotPhysicsEngine.maxRopeGrabSimulationHorizontalTravel(map, movementProfile);

        // Direct step-off at the top of the rope
        addTopStepOffEdge(ropeRegion, rope, map, regionsById, regionIdByFootholdId, outgoing, edgeKeys);

        // Jump-off / step-off to ground at various heights along the rope
        for (int anchorY : ropeAnchorYs(rope)) {
            Point ropePoint = new Point(ropeX, anchorY);
            for (int stepX : new int[]{-jumpStep, 0, jumpStep}) {
                BotMovementManager.JumpLanding landing = BotMovementManager.simulateRopeJumpLanding(map, ropePoint, stepX, movementProfile);
                if (landing == null) {
                    continue;
                }

                int toRegionId = regionIdByFootholdId.getOrDefault(landing.foothold().getId(), -1);
                BotNavigationGraph.Region toRegion = regionsById.get(toRegionId);
                if (toRegion == null || toRegion.isRopeRegion) {
                    continue;
                }

                int cost = BotPhysicsEngine.estimateRopeJumpLandingTimeMs(map, ropePoint, stepX, movementProfile);
                addEdge(ropeRegion.id, toRegion.id, BotNavigationGraph.EdgeType.CLIMB,
                        ropePoint, landing.point(), stepX, 0, cost, outgoing, edgeKeys);
            }
        }

        // Rope-to-rope transfers need a tighter vertical sweep than generic rope exits.
        for (int anchorY : ropeTransferAnchorYs(rope)) {
            Point ropePoint = new Point(ropeX, anchorY);
            for (BotNavigationGraph.Region otherRope : ropeRegions) {
                if (otherRope.id == ropeRegion.id) {
                    continue;
                }

                Rope targetRope = ropeByRegionId.get(otherRope.id);
                if (targetRope == null) {
                    continue;
                }

                int dx = Math.abs(ropeX - targetRope.x());
                if (dx > maxRopeJumpDx || dx <= BotPhysicsEngine.cfg.ROPE_GRAB_X
                        && rope.topY() == targetRope.topY() && rope.bottomY() == targetRope.bottomY()) {
                    continue;
                }

                int launchDir = targetRope.x() > ropeX ? jumpStep : -jumpStep;
                Point ropeGrab = BotPhysicsEngine.simulateRopeJumpGrab(map, ropePoint, launchDir, targetRope, movementProfile);
                if (ropeGrab == null) {
                    continue;
                }

                int cost = BotPhysicsEngine.estimateRopeJumpGrabTimeMs(map, ropePoint, launchDir, targetRope, movementProfile);
                addEdge(ropeRegion.id, otherRope.id, BotNavigationGraph.EdgeType.CLIMB,
                        ropePoint, ropeGrab, launchDir, 0, cost, outgoing, edgeKeys);
            }
        }
    }

    private static void addTopStepOffEdge(BotNavigationGraph.Region ropeRegion,
                                          Rope rope,
                                          MapleMap map,
                                          Map<Integer, BotNavigationGraph.Region> regionsById,
                                          Map<Integer, Integer> regionIdByFootholdId,
                                          Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                          Set<String> edgeKeys) {
        // Same widened top-exit probe the runtime uses (BotPhysicsEngine.findTopExitLanding), so a
        // clean CLIMB step-off edge exists wherever physics would actually land the climb — otherwise
        // pathing falls back to ballistic top jump-offs that read as janky on uneven ground.
        Point landPoint = BotPhysicsEngine.findTopExitLanding(map, rope);
        if (landPoint == null) {
            return;
        }

        Foothold foothold = BotPhysicsEngine.findGroundFoothold(map, landPoint);
        if (foothold == null) {
            return;
        }

        BotNavigationGraph.Region ground = regionsById.get(regionIdByFootholdId.getOrDefault(foothold.getId(), -1));
        if (ground == null || ground.isRopeRegion) {
            return;
        }

        Point ropePoint = new Point(rope.x(), rope.topY());
        addEdge(ropeRegion.id, ground.id, BotNavigationGraph.EdgeType.CLIMB,
                ropePoint, landPoint, 0, 0, BotPhysicsEngine.cfg.TICK_MS, outgoing, edgeKeys);
    }
    private static List<Integer> ropeAnchorYs(Rope rope) {
        List<Integer> ys = new ArrayList<>();
        int firstClimbableY = BotPhysicsEngine.firstClimbableY(rope);
        ys.add(firstClimbableY);
        for (int y = rope.topY() + ROPE_ANCHOR_INTERVAL_PX; y < rope.bottomY(); y += ROPE_ANCHOR_INTERVAL_PX) {
            if (y > firstClimbableY) {
                ys.add(y);
            }
        }
        if (ys.getLast() != rope.bottomY()) {
            ys.add(rope.bottomY());
        }
        return ys;
    }

    private static Map<Integer, Rope> buildRopeByRegionId(MapleMap map, List<BotNavigationGraph.Region> ropeRegions) {
        Map<Integer, Rope> ropeByRegionId = new HashMap<>();
        for (BotNavigationGraph.Region ropeRegion : ropeRegions) {
            Rope rope = findRopeFromRegion(map, ropeRegion);
            if (rope != null) {
                ropeByRegionId.put(ropeRegion.id, rope);
            }
        }
        return ropeByRegionId;
    }

    private static List<Integer> ropeTransferAnchorYs(Rope rope) {
        List<Integer> ys = new ArrayList<>();
        int step = Math.max(1, BotPhysicsEngine.climbStepPerTick());
        int firstClimbableY = BotPhysicsEngine.firstClimbableY(rope);
        for (int y = firstClimbableY; y <= rope.bottomY(); y += step) {
            ys.add(y);
        }
        if (ys.isEmpty() || ys.getLast() != rope.bottomY()) {
            ys.add(rope.bottomY());
        }
        return ys;
    }

    static Rope findRopeFromRegion(MapleMap map, BotNavigationGraph.Region ropeRegion) {
        if (ropeRegion == null || !ropeRegion.isRopeRegion) {
            return null;
        }
        for (Rope rope : map.getRopes()) {
            if (rope.x() == ropeRegion.minX && rope.topY() == ropeRegion.minY && rope.bottomY() == ropeRegion.maxY) {
                return rope;
            }
        }
        return null;
    }

    static Portal localPortalTarget(MapleMap map, Portal portal) {
        if (portal.getTargetMapId() != map.getId()) return null;
        Portal target = map.getPortal(portal.getTarget());
        return target != null && target.getId() != portal.getId() ? target : null;
    }

    static Foothold portalFoothold(MapleMap map, Point point) {
        return BotPhysicsEngine.findBelowIndexed(map, new Point(point.x, point.y - BotPhysicsEngine.cfg.MAX_SNAP_DROP));
    }

    static Foothold portalEntryFoothold(MapleMap map, Portal portal) {
        Point entrance = portal.getPosition();
        Foothold floor = portalFoothold(map, entrance);
        if (floor == null) return null;
        return GCPortals.withinEntryRange(entrance, entrance.x, portalFloorYAt(floor, entrance.x)) ? floor : null;
    }

    private static int portalFloorYAt(Foothold floor, int x) {
        return (int) Math.round(floor.getY1() + floor.slope() * (x - floor.getX1()));
    }

    private static void addPortalEdges(Portal portal,
                                       MapleMap map,
                                       Map<Integer, BotNavigationGraph.Region> regionsById,
                                       Map<Integer, Integer> regionIdByFootholdId,
                                       Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                       Set<String> edgeKeys) {
        Portal targetPortal = localPortalTarget(map, portal);
        if (targetPortal == null) return;

        Foothold entryFloor = portalEntryFoothold(map, portal);
        if (entryFloor == null) return;
        Foothold exitFloor = portalFoothold(map, targetPortal.getPosition());
        if (exitFloor == null) return;
        BotNavigationGraph.Region from = regionsById.get(regionIdByFootholdId.get(entryFloor.getId()));
        BotNavigationGraph.Region to = regionsById.get(regionIdByFootholdId.get(exitFloor.getId()));
        if (from == null || to == null) {
            return;
        }

        int entryX = portal.getPosition().x;
        Point start = new Point(entryX, portalFloorYAt(entryFloor, entryX));
        Point end = to.pointAt(targetPortal.getPosition().x);
        // A single portal is instantaneous, so its base edge cost is 0. The only real time a
        // portal costs is the post-use cooldown the bot pays when it chains straight into another
        // portal; that is modelled path-dependently in BotNavigationManager's A* (the viaPortal
        // state flag), not as a flat per-edge cost. See PORTAL_USE_COOLDOWN_MS.
        addEdge(from.id, to.id, BotNavigationGraph.EdgeType.PORTAL, start, end, 0, portal.getId(), 0, outgoing, edgeKeys);
    }

    private static Map<Integer, List<Integer>> buildFeatureXsByRegionId(MapleMap map,
                                                                        List<BotNavigationGraph.Region> regions,
                                                                        Map<Integer, Integer> regionIdByFootholdId) {
        Map<Integer, Set<Integer>> featureXs = new HashMap<>();

        for (Rope rope : map.getRopes()) {
            addFeatureX(featureXs, findRegionIdBelow(map, regionIdByFootholdId, new Point(rope.x(), rope.bottomY() - 1)), rope.x());
            addFeatureX(featureXs, findRegionIdBelow(map, regionIdByFootholdId, new Point(rope.x(), rope.topY() - 1)), rope.x());
            addFeatureX(featureXs, findRegionIdBelow(map, regionIdByFootholdId,
                    new Point(rope.x(), rope.topY() - BotMovementManager.cfg.JUMP_Y_THRESH * 2)), rope.x());
        }

        for (Portal portal : map.getPortals()) {
            int snapUp = BotPhysicsEngine.cfg.MAX_SNAP_DROP;
            Point portalProbe = new Point(portal.getPosition().x, portal.getPosition().y - snapUp);
            addFeatureX(featureXs, findRegionIdBelow(map, regionIdByFootholdId, portalProbe), portal.getPosition().x);
            if (portal.getTargetMapId() != map.getId()) {
                continue;
            }

            Portal targetPortal = map.getPortal(portal.getTarget());
            if (targetPortal != null) {
                Point targetProbe = new Point(targetPortal.getPosition().x, targetPortal.getPosition().y - snapUp);
                addFeatureX(featureXs, findRegionIdBelow(map, regionIdByFootholdId, targetProbe), targetPortal.getPosition().x);
            }
        }

        for (BotNavigationGraph.Region region : regions) {
            if (region.isRopeRegion) {
                continue;
            }
            // Left/right endpoints of any platform are X positions where a jump trajectory
            // from the region below qualitatively changes (clears the platform vs. lands on it).
            // Without these as feature anchors, narrow launch windows for "jump-over" or
            // "land-on-intermediate" edges can have zero seeded samples and be missed.
            projectRegionXsToRegionBelow(featureXs, map, regionIdByFootholdId, region.leftPoint());
            projectRegionXsToRegionBelow(featureXs, map, regionIdByFootholdId, region.rightPoint());
            if (region.width() <= 64) {
                projectRegionXsToRegionBelow(featureXs, map, regionIdByFootholdId, region.centerPoint());
            }
        }

        Map<Integer, List<Integer>> featuresByRegionId = new HashMap<>();
        for (Map.Entry<Integer, Set<Integer>> entry : featureXs.entrySet()) {
            List<Integer> xs = new ArrayList<>(entry.getValue());
            xs.sort(Integer::compareTo);
            featuresByRegionId.put(entry.getKey(), xs);
        }
        return featuresByRegionId;
    }

    private static void projectRegionXsToRegionBelow(Map<Integer, Set<Integer>> featureXs,
                                                     MapleMap map,
                                                     Map<Integer, Integer> regionIdByFootholdId,
                                                     Point point) {
        if (point == null) {
            return;
        }
        addFeatureX(featureXs, findRegionIdBelow(map, regionIdByFootholdId, new Point(point.x, point.y + 1)), point.x);
    }

    private static void addFeatureX(Map<Integer, Set<Integer>> featureXs, int regionId, int x) {
        if (regionId < 0) {
            return;
        }
        featureXs.computeIfAbsent(regionId, ignored -> new HashSet<>()).add(x);
    }

    private static int findRegionIdBelow(MapleMap map,
                                         Map<Integer, Integer> regionIdByFootholdId,
                                         Point point) {
        if (map.getFootholds() == null) {
            return -1;
        }

        Foothold foothold = BotPhysicsEngine.findBelowIndexed(map, point);
        if (foothold == null) {
            return -1;
        }

        return regionIdByFootholdId.getOrDefault(foothold.getId(), -1);
    }

    private static BotNavigationGraph.Region findRegionBelow(MapleMap map,
                                                             Map<Integer, BotNavigationGraph.Region> regionsById,
                                                             Map<Integer, Integer> regionIdByFootholdId,
                                                             Point point) {
        int regionId = findRegionIdBelow(map, regionIdByFootholdId, point);
        if (regionId < 0) {
            return null;
        }
        return regionsById.get(regionId);
    }

    private static List<Point> anchorPoints(MapleMap map,
                                            BotNavigationGraph.Region region,
                                            List<Integer> featureXs,
                                            BotMovementProfile movementProfile) {
        List<Point> points = new ArrayList<>();
        addAnchor(points, region.leftPoint());
        // Near-edge anchors for better jump/drop accuracy at platform boundaries
        int edgeInset = Math.max(8, (int) Math.round(movementProfile.walkVelocityPxs() * BotPhysicsEngine.cfg.TICK_MS / 1000.0));
        if (region.width() > edgeInset * 2) {
            addAnchor(points, region.pointAt(region.minX + edgeInset), ENDPOINT_ANCHOR_SPACING_PX);
            addAnchor(points, region.pointAt(region.maxX - edgeInset), ENDPOINT_ANCHOR_SPACING_PX);
        }
        int ticksToApex = Math.max(1, (int) Math.ceil(
                BotPhysicsEngine.jumpForcePerTick(movementProfile) / Math.max(0.001f, BotPhysicsEngine.gravityPerTick())));
        int jumpInset = Math.max(edgeInset * 3, BotPhysicsEngine.walkStep(map, movementProfile) * ticksToApex);
        if (region.width() > jumpInset * 2) {
            addAnchor(points, region.pointAt(region.minX + jumpInset), ENDPOINT_ANCHOR_SPACING_PX);
            addAnchor(points, region.pointAt(region.maxX - jumpInset), ENDPOINT_ANCHOR_SPACING_PX);
        }
        // Interior densification: narrow launch windows for jumps over or onto platforms above
        // can sit in the middle of a wide region with no naturally-derived feature X. Without
        // dense interior sampling, findJumpBoundary has no seed and the edge is missed entirely.
        // Spacing matches walkStep so a launch window as narrow as a single pre-launch tick
        // (≈walkStep px) is guaranteed at least one seed sample. Repeated sims are absorbed by
        // jumpLandingCache.
        int walkStep = BotPhysicsEngine.walkStep(map, movementProfile);
        int interiorSpacing = Math.max(walkStep, 1);
        if (region.width() > edgeInset * 2) {
            for (int x = region.minX + edgeInset;
                 x <= region.maxX - edgeInset;
                 x += interiorSpacing) {
                addAnchor(points, region.pointAt(x), 0);
            }
        }
        for (BotNavigationGraph.Segment segment : region.segments) {
            addAnchor(points, new Point(segment.x1, segment.y1), ENDPOINT_ANCHOR_SPACING_PX);
            addAnchor(points, new Point(segment.x2, segment.y2), ENDPOINT_ANCHOR_SPACING_PX);
        }
        if (region.width() >= Math.max(BotMovementManager.cfg.FOLLOW_DIST * 2, 140)) {
            addAnchor(points, region.centerPoint());
        }
        if (region.width() >= Math.max(BotMovementManager.cfg.FOLLOW_DIST * 4, 260)) {
            addAnchor(points, region.pointAt(region.minX + region.width() / 3));
            addAnchor(points, region.pointAt(region.maxX - region.width() / 3));
        }
        addAnchor(points, region.rightPoint());
        for (int featureX : featureXs) {
            if (featureX >= region.minX && featureX <= region.maxX) {
                addAnchor(points, region.pointAt(featureX));
            }
        }
        points.sort(Comparator.comparingInt((Point point) -> point.x).thenComparingInt(point -> point.y));
        return points;
    }

    private static void addAnchor(List<Point> points, Point point) {
        addAnchor(points, point, 0);
    }

    private static void addAnchor(List<Point> points, Point point, int minSpacingPx) {
        for (Point existing : points) {
            if (existing.equals(point)) {
                return;
            }
            if (minSpacingPx > 0
                    && Math.abs(existing.x - point.x) <= minSpacingPx
                    && Math.abs(existing.y - point.y) <= 8) {
                return;
            }
        }
        points.add(point);
    }

    private static boolean isWalkConnection(EndpointConnection connection) {
        int dx = Math.abs(connection.to.x - connection.from.x);
        int dy = connection.to.y - connection.from.y;
        return BotPhysicsEngine.isWalkableEndpointStep(dx, dy);
    }

    private static void addEdge(int fromRegionId,
                                int toRegionId,
                                BotNavigationGraph.EdgeType type,
                                Point startPoint,
                                Point endPoint,
                                int launchMinX,
                                int launchMaxX,
                                int launchStepX,
                                int portalId,
                                int cost,
                                Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                Set<String> edgeKeys) {
        addEdge(fromRegionId, toRegionId, type, startPoint, endPoint, launchMinX, launchMaxX, launchStepX, portalId,
                0, 0, 0, cost, outgoing, edgeKeys);
    }

    // Ours (LPQ shelf loop): as above, plus the pre-inset validated span the executor's launch
    // phase is clamped to (see BotNavigationGraph.Edge.acceptsLaunchX).
    private static void addEdge(int fromRegionId,
                                int toRegionId,
                                BotNavigationGraph.EdgeType type,
                                Point startPoint,
                                Point endPoint,
                                int launchMinX,
                                int launchMaxX,
                                int launchValidMinX,
                                int launchValidMaxX,
                                int launchStepX,
                                boolean brakeInAir,
                                int cost,
                                Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                Set<String> edgeKeys) {
        addEdge(fromRegionId, toRegionId, type, startPoint, endPoint, launchMinX, launchMaxX,
                launchValidMinX, launchValidMaxX, launchStepX, 0, 0, 0, 0, cost, brakeInAir, outgoing, edgeKeys);
    }

    private static void addEdge(int fromRegionId,
                                int toRegionId,
                                BotNavigationGraph.EdgeType type,
                                Point startPoint,
                                Point endPoint,
                                int launchStepX,
                                int portalId,
                                int cost,
                                Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                Set<String> edgeKeys) {
        addEdge(fromRegionId, toRegionId, type, startPoint, endPoint, startPoint.x, startPoint.x, launchStepX, portalId,
                0, 0, 0, cost, outgoing, edgeKeys);
    }

    private static void addEdge(int fromRegionId,
                                int toRegionId,
                                BotNavigationGraph.EdgeType type,
                                Point startPoint,
                                Point endPoint,
                                int launchMinX,
                                int launchMaxX,
                                int launchStepX,
                                int portalId,
                                int ropeX,
                                int ropeTopY,
                                int ropeBottomY,
                                int cost,
                                Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                Set<String> edgeKeys) {
        addEdge(fromRegionId, toRegionId, type, startPoint, endPoint,
                launchMinX, launchMaxX, launchMinX, launchMaxX, launchStepX, portalId,
                ropeX, ropeTopY, ropeBottomY, cost, false, outgoing, edgeKeys);
    }

    private static void addEdge(int fromRegionId,
                                int toRegionId,
                                BotNavigationGraph.EdgeType type,
                                Point startPoint,
                                Point endPoint,
                                int launchMinX,
                                int launchMaxX,
                                int launchValidMinX,
                                int launchValidMaxX,
                                int launchStepX,
                                int portalId,
                                int ropeX,
                                int ropeTopY,
                                int ropeBottomY,
                                int cost,
                                boolean brakeInAir,
                                Map<Integer, List<BotNavigationGraph.Edge>> outgoing,
                                Set<String> edgeKeys) {
        String key = fromRegionId + ":" + toRegionId + ":" + type + ":" + startPoint.x + ":" + startPoint.y + ":"
                + endPoint.x + ":" + endPoint.y + ":" + launchStepX + ":" + portalId + ":"
                + ropeX + ":" + ropeTopY + ":" + ropeBottomY + ":" + launchMinX + ":" + launchMaxX;
        if (!edgeKeys.add(key)) {
            return;
        }

        outgoing.computeIfAbsent(fromRegionId, ignored -> new ArrayList<>())
                .add(new BotNavigationGraph.Edge(fromRegionId, toRegionId, type, startPoint, endPoint,
                        launchMinX, launchMaxX, launchValidMinX, launchValidMaxX, launchStepX, portalId,
                        ropeX, ropeTopY, ropeBottomY, cost, BotNavigationGraph.Edge.NO_DOWN_JUMP_SOURCE, false, brakeInAir, false));
        BuildProfileBuilder profile = ACTIVE_BUILD_PROFILE.get();
        if (profile != null) {
            profile.recordEdge(type);
        }
    }

    private static EndpointConnection closestEndpointConnection(Foothold first, Foothold second) {
        Point[] firstEndpoints = new Point[]{
                new Point(first.getX1(), first.getY1()),
                new Point(first.getX2(), first.getY2())
        };
        Point[] secondEndpoints = new Point[]{
                new Point(second.getX1(), second.getY1()),
                new Point(second.getX2(), second.getY2())
        };

        EndpointConnection best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (Point from : firstEndpoints) {
            for (Point to : secondEndpoints) {
                int distance = Math.abs(to.x - from.x) + Math.abs(to.y - from.y);
                if (distance < bestDistance) {
                    best = new EndpointConnection(from, to);
                    bestDistance = distance;
                }
            }
        }
        return best;
    }

    private static EndpointConnection sharedEndpointConnection(Foothold first, Foothold second) {
        Point[] firstEndpoints = new Point[]{
                new Point(first.getX1(), first.getY1()),
                new Point(first.getX2(), first.getY2())
        };
        Point[] secondEndpoints = new Point[]{
                new Point(second.getX1(), second.getY1()),
                new Point(second.getX2(), second.getY2())
        };

        for (Point from : firstEndpoints) {
            for (Point to : secondEndpoints) {
                if (from.equals(to)) {
                    return new EndpointConnection(from, to);
                }
            }
        }
        return null;
    }

    private static int footholdMinX(Foothold foothold) {
        return Math.min(foothold.getX1(), foothold.getX2());
    }

    private static int groupMinX(List<Foothold> footholds) {
        int minX = Integer.MAX_VALUE;
        for (Foothold foothold : footholds) {
            minX = Math.min(minX, footholdMinX(foothold));
        }
        return minX;
    }

    private static int groupMinY(List<Foothold> footholds) {
        int minY = Integer.MAX_VALUE;
        for (Foothold foothold : footholds) {
            minY = Math.min(minY, Math.min(foothold.getY1(), foothold.getY2()));
        }
        return minY;
    }

    private static int estimateWalkCost(Point start, Point end) {
        return estimateWalkCost(start, end, BotMovementProfile.base());
    }

    private static int estimateWalkCost(Point start, Point end, BotMovementProfile movementProfile) {
        return estimateHorizontalTravelTimeMs(Math.abs(end.x - start.x), movementProfile);
    }

    private static int estimateHorizontalTravelTimeMs(int dx, BotMovementProfile movementProfile) {
        return Math.max(0, (int) Math.round((dx * 1000.0) / Math.max(1.0, movementProfile.walkVelocityPxs())));
    }

    private record EndpointConnection(Point from, Point to) {
    }



    private static final class UnionFind {
        private final Map<Integer, Integer> parent = new HashMap<>();
        private final Map<Integer, Integer> rank = new HashMap<>();

        void add(int value) {
            parent.putIfAbsent(value, value);
            rank.putIfAbsent(value, 0);
        }

        int find(int value) {
            Integer parentValue = parent.get(value);
            if (parentValue == null) {
                add(value);
                return value;
            }
            if (parentValue == value) {
                return value;
            }

            int root = find(parentValue);
            parent.put(value, root);
            return root;
        }

        void union(int first, int second) {
            int firstRoot = find(first);
            int secondRoot = find(second);
            if (firstRoot == secondRoot) {
                return;
            }

            int firstRank = rank.getOrDefault(firstRoot, 0);
            int secondRank = rank.getOrDefault(secondRoot, 0);
            if (firstRank < secondRank) {
                parent.put(firstRoot, secondRoot);
                return;
            }
            if (firstRank > secondRank) {
                parent.put(secondRoot, firstRoot);
                return;
            }

            parent.put(secondRoot, firstRoot);
            rank.put(firstRoot, firstRank + 1);
        }
    }
}
