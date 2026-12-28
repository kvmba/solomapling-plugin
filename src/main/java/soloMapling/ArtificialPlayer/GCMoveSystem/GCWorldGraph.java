package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.provider.Data;
import org.gms.provider.DataProvider;
import org.gms.provider.DataProviderFactory;
import org.gms.provider.DataTool;
import org.gms.provider.wz.WZFiles;
import org.gms.server.maps.Portal;
import soloMapling.ArtificialPlayer.BotTravelSystem.BotScriptedWarp;

import static soloMapling.server.MapleVersionManager.isPortalinCurrentVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/*
 * Portals-only world connectivity graph for GCTravel: which map walkably connects to
 * which. Scanned once from Map.wz — non-door, unscripted portals with a real target map,
 * following info/link exactly like MapFactory so the edge set matches the runtime map.
 *
 * Pure-movement scope: GreenCat's taxi / ferry / return-scroll / scripted-entrance content
 * edges are intentionally dropped. A route that would need one of those returns null from
 * .route and GCTravel warps that hop instead. Built lazily in-memory on first use
 * (~5k XMLs in a few seconds on a worker pool); not disk-cached.
 */
// Ported from GreenCatMS. Credit: NutNNut.
final class GCWorldGraph {
    private GCWorldGraph() {
    }

    private static final int NO_TARGET_MAPID = 999999999; // tm of spawn points / doors
    private static final int[] EMPTY = new int[0];
    private static volatile Map<Integer, int[]> edges;

    /*
     * Places you go to, not through: a holiday island or a package tour whose only way out is the
     * boat or the agent that brought you. Routing THROUGH one is what made bots visibly cheat — a
     * bot bound for Victoria from Orbis would hop to Florina Beach, get ferried to Lith Harbour and
     * walk the rest, covering a continent in three hops while never boarding the ship it should
     * have sailed on. They stay reachable as destinations; they just can't be a stepping stone.
     */
    private static final Set<Integer> THROUGH_ONLY_IF_DESTINATION = Set.of(
            110000000,  // Florina Beach (gold beach): Pison ferries you back where you came from
            800000000,  // Mushroom Shrine: the travel agent returns you
            550000000,  // Trend Zone: its guide sends you home
            702000000,  // Songshan: same agent, same trip back
            541000000   // Boat Quay Town: the agency's Malay end
    );

    static Map<Integer, int[]> get() {
        Map<Integer, int[]> cached = edges;
        if (cached != null) {
            return cached;
        }
        synchronized (GCWorldGraph.class) {
            if (edges == null) {
                edges = build();
            }
            return edges;
        }
    }

    static boolean isReady() {
        return edges != null;
    }

    /*
     * Raw walkable-portal neighbours of mapId (the visually-adjacent maps) — for the LOD halo.
     * Unlike .neighbors this excludes taxi destinations, and unlike .get it never
     * triggers the world-graph build: returns empty until the graph already exists.
     */
    static int[] portalNeighbors(int mapId) {
        Map<Integer, int[]> g = edges; // read the volatile directly — do NOT force a build
        return g == null ? EMPTY : g.getOrDefault(mapId, EMPTY);
    }

    // Only substitute a real two-portal connection. Scheduled rides, scripted gates and
    // destinations whose return depends on the arrival map have their own travel rules.
    static boolean connectsViaPortals(int from, int via, int to) {
        return !THROUGH_ONLY_IF_DESTINATION.contains(via)
                && Arrays.binarySearch(portalNeighbors(from), via) >= 0
                && Arrays.binarySearch(portalNeighbors(via), to) >= 0;
    }

    // Equal-length paths can land on different floors. Keep the original hop first
    // and avoid loading any intermediate geometry when there is no choice to make.
    static List<Integer> portalPassages(int from, int next, int to, boolean multipleDoors) {
        if (!connectsViaPortals(from, next, to)) return List.of();
        List<Integer> choices = List.of();
        for (int via : portalNeighbors(from)) {
            if (via == next || !connectsViaPortals(from, via, to)) continue;
            if (choices.isEmpty()) {
                choices = new ArrayList<>();
                choices.add(next);
            }
            choices.add(via);
        }
        return choices.isEmpty() && multipleDoors ? List.of(next) : choices;
    }

    static int mapCount() {
        return get().size();
    }

    /*
     * Shortest portal-hop route from fromMapId to toMapId: the ordered map ids to
     * enter, ending with toMapId. Empty list when already there; null when not
     * reachable by walkable portals within maxHops (caller warps instead).
     */
    static List<Integer> route(int fromMapId, int toMapId, int maxHops) {
        if (fromMapId == toMapId) {
            return List.of();
        }
        if (maxHops <= 0) {
            return null;
        }
        Map<Integer, int[]> g = get();
        Map<Integer, Integer> cameFrom = new HashMap<>();
        ArrayDeque<Integer> frontier = new ArrayDeque<>();
        cameFrom.put(fromMapId, fromMapId);
        frontier.add(fromMapId);
        int depth = 0;
        while (!frontier.isEmpty() && depth < maxHops) {
            depth++;
            for (int level = frontier.size(); level > 0; level--) {
                int current = frontier.poll();
                for (int next : neighbors(g, current)) {
                    // A place you only go to is not a shortcut: it is skipped unless it is where we
                    // are headed. (The start needs no exemption — it is already in cameFrom.)
                    if (next != toMapId && THROUGH_ONLY_IF_DESTINATION.contains(next)) {
                        continue;
                    }
                    if (cameFrom.putIfAbsent(next, current) != null) {
                        continue;
                    }
                    if (next == toMapId) {
                        return reconstruct(cameFrom, fromMapId, toMapId);
                    }
                    frontier.add(next);
                }
            }
        }
        return null;
    }

    /* Walkable-portal neighbours plus taxi (cab) destinations and curated scripted warps (e.g. the
     * subway entrance), so town↔town and scripted-only training routes are routable. */
    private static int[] neighbors(Map<Integer, int[]> g, int mapId) {
        int[] portals = g.getOrDefault(mapId, EMPTY);
        int[] taxi = GCTaxi.destinations(mapId);
        int[] warp = BotScriptedWarp.destinations(mapId);
        if (taxi.length == 0 && warp.length == 0) {
            return portals;
        }
        int[] all = new int[portals.length + taxi.length + warp.length];
        System.arraycopy(portals, 0, all, 0, portals.length);
        System.arraycopy(taxi, 0, all, portals.length, taxi.length);
        System.arraycopy(warp, 0, all, portals.length + taxi.length, warp.length);
        return all;
    }

    private static List<Integer> reconstruct(Map<Integer, Integer> cameFrom, int from, int to) {
        List<Integer> hops = new ArrayList<>();
        for (int at = to; at != from; at = cameFrom.get(at)) {
            hops.add(at);
        }
        Collections.reverse(hops);
        return List.copyOf(hops);
    }

    private static Map<Integer, int[]> build() {
        Map<Integer, int[]> out = new ConcurrentHashMap<>();
        // A CACHE-style ThreadLocal: one WZ DataProvider per worker thread, because a
        // DataProvider is not documented as thread-safe so it cannot simply be shared.
        //
        // This is ONLY safe because the pool below is a FIXED PLATFORM-THREAD pool - the
        // ThreadLocal is populated once per long-lived thread and reused across tasks.
        //
        // DO NOT swap that pool for virtual threads (or run this on the shared virtual-thread
        // executor). Bot ticks are dispatched one-virtual-thread-per-tick, so a virtual thread
        // here would rebuild the entire Map.wz DataProvider for every task - each construction
        // walks the whole tree (~65ms, 5.7k files). That is the exact trap already documented
        // and avoided in MapMobIndex and MobHitboxIndex, which use a SHARED provider instead.
        ThreadLocal<DataProvider> mapSources =
                ThreadLocal.withInitial(() -> DataProviderFactory.getDataProvider(WZFiles.MAP));
        ExecutorService pool = Executors.newFixedThreadPool(
                Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors())));
        Path mapRoot = Path.of(WZFiles.MAP.getFilePath(), "Map");
        for (int area = 0; area <= 9; area++) {
            Path areaDir = mapRoot.resolve("Map" + area);
            if (!Files.isDirectory(areaDir)) {
                continue;
            }
            try (var files = Files.list(areaDir)) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    String name = file.getFileName().toString();
                    if (!name.endsWith(".img.xml")) {
                        continue;
                    }
                    final int fileArea = area;
                    try {
                        int mapId = Integer.parseInt(name.substring(0, name.length() - ".img.xml".length()));
                        pool.execute(() -> {
                            try {
                                readMap(mapSources.get(), fileArea, mapId, out);
                            } catch (RuntimeException ignored) {
                                // skip an unparseable map file
                            }
                        });
                    } catch (NumberFormatException ignored) {
                        // non-map file (e.g. AreaCode.img.xml)
                    }
                }
            } catch (IOException ignored) {
                // can't list an area dir — skip it
            }
        }
        pool.shutdown();
        try {
            pool.awaitTermination(10, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return Collections.unmodifiableMap(out);
    }

    private static void readMap(DataProvider mapSource, int area, int mapId, Map<Integer, int[]> out) {
        Data mapData = mapSource.getData(mapImgPath(area, mapId));
        if (mapData == null) {
            return;
        }
        Data info = mapData.getChildByPath("info");
        String link = info != null ? DataTool.getString("link", info, "") : "";
        if (!link.isEmpty()) {
            try {
                int linkId = Integer.parseInt(link);
                mapData = mapSource.getData(mapImgPath(linkId / 100000000, linkId));
                if (mapData == null) {
                    out.put(mapId, EMPTY);
                    return;
                }
            } catch (NumberFormatException ignored) {
                // malformed link — read the map as-is
            }
        }
        Data portals = mapData.getChildByPath("portal");
        if (portals == null) {
            out.put(mapId, EMPTY);
            return;
        }
        Set<Integer> targets = new TreeSet<>();
        for (Data portal : portals) {
            int targetMapId = DataTool.getInt("tm", portal, NO_TARGET_MAPID);
            if (targetMapId == NO_TARGET_MAPID || targetMapId == mapId) {
                continue;
            }
            if (DataTool.getInt("pt", portal, 0) == Portal.DOOR_PORTAL) {
                continue;
            }
            String script = DataTool.getString("script", portal, "");
            if (!script.isEmpty()) {
                continue; // scripted portals execute their own warp — out of pure-movement scope
            }
            if (!isPortalinCurrentVersion(targetMapId)) {
                continue; // destination is gated out of the current server version (e.g. Nautilus on v55) —
                          // real players are blocked at the portal, so bots must not path there either
            }
            targets.add(targetMapId);
        }
        int[] arr = new int[targets.size()];
        int i = 0;
        for (int t : targets) {
            arr[i++] = t;
        }
        out.put(mapId, arr);
    }

    private static String mapImgPath(int area, int mapId) {
        return "Map/Map" + area + "/" + String.format("%09d", mapId) + ".img";
    }
}
