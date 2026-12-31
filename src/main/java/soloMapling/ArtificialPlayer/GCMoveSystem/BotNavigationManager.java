package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.constants.game.CharacterStance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Foothold;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Rope;

import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

// Ported from GreenCatMS. Credit: NutNNut.
final class BotNavigationManager {
    private static final Logger log = LoggerFactory.getLogger(BotNavigationManager.class);
    private static final int[] NO_CROSS_REGION_COSTS = new int[0];
    private static final SearchOutcome UNREACHABLE = new SearchOutcome(null, Integer.MAX_VALUE, 0, false);
    private static final int EDGE_READY_X_TOLERANCE = 14;
    private static final int NO_MOVEMENT_WALK_TOLERANCE = 4;

    /**
     * How far a bot may stand from a baked blink's anchor and still fire it.
     *
     * <p>Tighter than {@link #EDGE_READY_X_TOLERANCE} because the blink's landing is resolved from
     * the bot's LIVE pixel: off-anchor it is a different move than the baked edge.
     */
    private static final int TELEPORT_ANCHOR_X_TOLERANCE = 4;

    /**
     * The blink's cast delay: the soonest another blink may fire. A player cannot chain blinks in
     * consecutive frames, and doing so renders as one long warp instead of two casts.
     */
    static final int TELEPORT_USE_COOLDOWN_MS = 400;

    /**
     * Whether the bot stands on a blink edge's anchor.
     *
     * <p>ONE predicate for both sides of the blink - the precise-approach decision and the fire
     * gate. Two bands (the generic 14px "ready" tolerance for steering, this one for firing) leave
     * a dead zone where the bot has stopped steering and will not yet blink, i.e. it walks to the
     * row under the goal and waits there.
     */
    private static boolean atBlinkAnchor(Point botPos, BotNavigationGraph.Edge edge) {
        return Math.abs(botPos.x - edge.startPoint.x) <= TELEPORT_ANCHOR_X_TOLERANCE
                && Math.abs(botPos.y - edge.startPoint.y) <= BotMovementManager.cfg.JUMP_Y_THRESH;
    }
    // Stale-edge give-up: after this many consecutive no-movement ticks blocked on a
    // committed edge's position gate ("*-pos"), drop the edge and replan from the live
    // position (6-10 ticks = 300-500ms, jittered per park spot).
    private static final int BLOCKED_POS_GIVE_UP_MIN_TICKS = 6;
    private static final int BLOCKED_POS_GIVE_UP_JITTER_TICKS = 4;
    // Steering anchor inside a launch window: aim a few px inside the nearest window edge
    // (window center when narrower than two insets) instead of the exact boundary pixel.
    // The executable region is the WHOLE window; steering at the boundary pixel parks bots
    // 1-2px outside it whenever arrival tolerances round against them.
    private static final int LAUNCH_WINDOW_STEER_INSET_PX = 4;
    // Horizontal reach for attributing a MID-AIR target (a floating portal, an elevated point) to a
    // rope it hangs beside. The tight grip column is ROPE_GRAB_X (8px); authoring routinely floats an
    // exit portal a little off the rope's axis, and snapping such a point to the floor below collapses
    // the goal onto the bot's own region (the 童话村[井口] bug — see resolvePointTargetRegionId).
    private static final int TARGET_ROPE_ATTACH_X_PX = 24;
    // How far the ground must sit BELOW such a target before the rope is the only way up. A bot can
    // jump ~77px, and GCTravel treats a point within 100px on Y as "at the portal" (ENTER_Y); past
    // that the bot genuinely has to climb to reach it. Below this the point is walk/jump-reachable
    // from the ground and attributing it to the rope would be wrong.
    private static final int TARGET_ROPE_ATTACH_MIN_DROP_PX = 100;
    // After a bot takes a portal, suppress further portal usage for this long. Prevents a bot from
    // immediately re-entering a portal (e.g. bouncing back through the return portal). Gates ONLY
    // portal execution — movement, attacks and every other action continue unaffected.
    private static final long PORTAL_USE_COOLDOWN_MS = 250L;
    // Intra-map portal shortcuts only fire once the bot is LANDED (never midair — e.g. down-jumping
    // from a platform above and clipping the portal below as soon as it's permitted), and then it
    // walks a few extra ticks deeper onto the portal before activating instead of firing the instant
    // it's in range. Positional jitter like a launch window — extra walk ticks, NOT a standing wait.
    private static final int PORTAL_ENTER_EXTRA_TICKS_MAX = 3;
    // Terminal warns are for the absolute worst searches only — the perf monitor already
    // aggregates everything else. Rate-limited so one degenerate map can't flood the console.
    private static final long SLOW_PATHFIND_WARN_NS = 250_000_000L;
    private static final long SLOW_PATHFIND_WARN_COOLDOWN_MS = 10_000L;
    private static final java.util.concurrent.atomic.AtomicLong slowPathfindNextWarnAtMs =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicInteger slowPathfindSuppressed =
            new java.util.concurrent.atomic.AtomicInteger();

    /*
     * Throttle warmup notifications per (ownerId -> mapId -> lastNotifyMs). A stamp only
     * throttles inside its own WINDOW, so the single writer below drops the owner's expired
     * stamps on the way in: an owner keeps at most the maps of the last window instead of one
     * entry per map that player ever followed a bot across.
     */
    private static final Map<Integer, Map<Integer, Long>> WARMUP_NOTIFIED = new ConcurrentHashMap<>();
    /** How long a warmup notice suppresses a repeat for the same (owner, map). */
    private static final long WARMUP_NOTIFY_WINDOW_MS = 10_000L;

    /** Record one warmup notice; stamps past their window can never throttle again and are dropped. */
    static void markWarmupNotified(int ownerId, int mapId, long nowMs) {
        Map<Integer, Long> stamps = WARMUP_NOTIFIED.computeIfAbsent(ownerId, k -> new ConcurrentHashMap<>());
        stamps.values().removeIf(t -> nowMs - t >= WARMUP_NOTIFY_WINDOW_MS);
        stamps.put(mapId, nowMs);
    }

    /** The stamps this owner holds right now (test seam; see {@link #markWarmupNotified}). */
    static Map<Integer, Long> warmupNotifiedStamps(int ownerId) {
        return WARMUP_NOTIFIED.get(ownerId);
    }

    static final class NavigationDirective {
        final Point targetPos;
        final boolean consumedTick;

        NavigationDirective(Point targetPos, boolean consumedTick) {
            this.targetPos = targetPos;
            this.consumedTick = consumedTick;
        }
    }

    // viaPortal: true when this state was reached by a PORTAL edge. It distinguishes "arrived here
    // by teleport" from "arrived by walk/jump/etc." so the search can charge the portal cooldown to
    // a portal that chains straight off another portal (see runSearch). The flag is part of the
    // dedup key, so a region reachable both ways is explored under both costs.
    private static final class SearchState {
        int regionId;
        int x;
        int y;
        boolean viaPortal;
        int cost;
        SearchState previous;
        BotNavigationGraph.Edge incoming;
    }

    /** Per-search table. Probe the full state key without allocating, even for rejected edges. */
    private static final class SearchStates {
        private SearchState[] table = new SearchState[16];
        private SearchState[] pool;
        private int[] occupied;
        private int size;

        SearchStates(boolean reusable) {
            if (reusable) {
                pool = new SearchState[table.length / 2];
                occupied = new int[pool.length];
            }
        }

        SearchState stateAt(int regionId, int x, int y, boolean viaPortal) {
            int index = slot(regionId, x, y, viaPortal);
            SearchState state = table[index];
            if (state == null) {
                if (pool == null || size >= pool.length) {
                    state = new SearchState();
                } else {
                    occupied[size] = index;
                    state = pool[size];
                    if (state == null) pool[size] = state = new SearchState();
                }
                state.regionId = regionId;
                state.x = x;
                state.y = y;
                state.viaPortal = viaPortal;
                state.cost = Integer.MAX_VALUE;
                table[index] = state;
                if (++size == table.length / 2) grow();
            }
            return state;
        }

        private int slot(int regionId, int x, int y, boolean viaPortal) {
            int hash = regionId * 0x9e3779b9 + x * 0x85ebca6b + y * 0xc2b2ae35 + (viaPortal ? 1 : 0);
            int mask = table.length - 1;
            int index = (hash ^ (hash >>> 16)) & mask;
            SearchState state;
            while ((state = table[index]) != null
                    && (state.regionId != regionId || state.x != x || state.y != y || state.viaPortal != viaPortal)) {
                index = (index + 1) & mask;
            }
            return index;
        }

        private void grow() {
            SearchState[] old = table;
            table = new SearchState[old.length * 2];
            if (pool != null && old.length < SearchWorker.MAX_RETAINED_CAPACITY) {
                pool = Arrays.copyOf(pool, old.length);
                occupied = new int[old.length];
                for (int i = 0; i < size; i++) {
                    SearchState state = pool[i];
                    occupied[i] = slot(state.regionId, state.x, state.y, state.viaPortal);
                    table[occupied[i]] = state;
                }
                return;
            }
            for (SearchState state : old) {
                if (state != null) table[slot(state.regionId, state.x, state.y, state.viaPortal)] = state;
            }
        }

        void clear() {
            // A long route can outgrow the retained pool. Drop only the oversized table;
            // the next bot on this worker can still reuse the bounded states and queue.
            boolean oversized = table.length > SearchWorker.MAX_RETAINED_CAPACITY;
            for (int i = 0, n = Math.min(size, pool.length); i < n; i++) {
                SearchState state = pool[i];
                if (!oversized) table[occupied[i]] = null;
                state.previous = null;
                state.incoming = null;
            }
            if (oversized) table = new SearchState[SearchWorker.MAX_RETAINED_CAPACITY];
            size = 0;
        }
    }

    /** Binary heap of cost/score snapshots, without allocating a node per relaxation. */
    private static final class SearchQueue {
        private SearchState[] states = new SearchState[16];
        private int[] costs = new int[16];
        private int[] scores = new int[16];
        private int size;

        void add(SearchState state, int cost, int score) {
            int i = size;
            if (i == states.length) {
                int capacity = i * 2;
                SearchState[] expandedStates = Arrays.copyOf(states, capacity);
                int[] expandedCosts = Arrays.copyOf(costs, capacity);
                int[] expandedScores = Arrays.copyOf(scores, capacity);
                states = expandedStates;
                costs = expandedCosts;
                scores = expandedScores;
            }
            size++;
            while (i > 0) {
                int parent = (i - 1) >>> 1;
                if (score >= scores[parent]) break; // match PriorityQueue's ordering on equal scores
                move(parent, i);
                i = parent;
            }
            set(i, state, cost, score);
        }

        void removeFirst() {
            int last = --size;
            SearchState state = states[last];
            states[last] = null;
            if (last == 0) return;
            int cost = costs[last];
            int score = scores[last];
            int i = 0;
            while (i < (last >>> 1)) {
                int child = (i << 1) + 1;
                int right = child + 1;
                if (right < last && scores[right] < scores[child]) child = right;
                if (score <= scores[child]) break; // prefer left on a tie; never sift down on equal score
                move(child, i);
                i = child;
            }
            set(i, state, cost, score);
        }

        private void move(int from, int to) {
            set(to, states[from], costs[from], scores[from]);
        }

        private void set(int i, SearchState state, int cost, int score) {
            states[i] = state;
            costs[i] = cost;
            scores[i] = score;
        }

        void clear() {
            Arrays.fill(states, 0, size, null);
            size = 0;
        }
    }

    /** Scratch belongs to a fixed movement-pool thread, not to a ThreadLocal or a virtual-thread carrier. */
    static final class SearchWorker extends Thread {
        private static final int MAX_RETAINED_CAPACITY = 8192;
        private SearchWorkspace workspace;
        private boolean searching;

        SearchWorker(Runnable task, String name) {
            super(task, name);
        }

        private SearchWorkspace acquireWorkspace() {
            if (searching) return new SearchWorkspace(false); // reentrant calls cannot borrow a live workspace
            if (workspace == null) workspace = new SearchWorkspace(true);
            searching = true;
            return workspace;
        }

        private void releaseWorkspace(SearchWorkspace used) {
            if (used != workspace) return;
            if (used.open.states.length > MAX_RETAINED_CAPACITY || used.regions.length > MAX_RETAINED_CAPACITY
                    || used.arrivalCapacity > MAX_RETAINED_CAPACITY) {
                workspace = null;
            } else {
                used.open.clear();
                used.states.clear();
                used.clearRegions();
            }
            searching = false;
        }
    }

    private static final class SearchWorkspace {
        final SearchStates states;
        final SearchQueue open = new SearchQueue();
        final SearchTravelCosts travelCosts;
        private SearchRegion[] regions = new SearchRegion[0];
        private Map<Integer, SearchRegion> sparseRegions;
        private int arrivalCapacity;

        SearchWorkspace(boolean reusable) {
            states = new SearchStates(reusable);
            travelCosts = new SearchTravelCosts(reusable);
        }

        void prepare(BotNavigationGraph graph) {
            travelCosts.prepare(graph.movementProfile);
            int size = graph.regions.size() + 1;
            if (regions.length < size) regions = Arrays.copyOf(regions, size);
        }

        SearchRegion regionAt(int id) {
            // Baked graphs number regions from 1 to N. A partial graph can have sparse IDs.
            if (id < 0 || id >= regions.length) {
                if (sparseRegions == null) sparseRegions = new HashMap<>();
                return sparseRegions.computeIfAbsent(id, ignored -> new SearchRegion());
            }
            SearchRegion region = regions[id];
            if (region == null) regions[id] = region = new SearchRegion();
            return region;
        }

        SearchRegion expand(BotNavigationGraph graph, int id) {
            SearchRegion slot = regionAt(id);
            if (slot.outgoing != null) return slot;
            var region = graph.getRegion(id);
            slot.onRope = region != null && region.isRopeRegion;
            slot.hasPortal = graph.portalRegions.contains(id);
            slot.outgoing = graph.getOutgoing(id);
            int size = slot.outgoing.size();
            if (size > slot.arrivals.length) {
                if (id >= 0 && id < regions.length) arrivalCapacity += size - slot.arrivals.length;
                slot.arrivals = new SearchState[size];
            }
            return slot;
        }

        void clearRegions() {
            sparseRegions = null;
            for (SearchRegion region : regions) {
                if (region == null) continue;
                region.livable = null;
                if (region.outgoing != null) {
                    Arrays.fill(region.arrivals, 0, region.outgoing.size(), null);
                    region.outgoing = null;
                }
            }
        }
    }

    /** Exact travel costs, with a bounded lookup for common walking distances. */
    private static final class SearchTravelCosts {
        private final int[] walkByDistance;
        private double walkSpeed;
        private double climbSpeed;

        SearchTravelCosts(boolean reusable) {
            walkByDistance = reusable ? new int[1024] : null;
        }

        void prepare(BotMovementProfile profile) {
            // The same worker can search for a different speed profile on its next tick.
            double speed = Math.max(1.0, profile.walkVelocityPxs());
            if (walkByDistance != null && walkSpeed != speed) Arrays.fill(walkByDistance, 0);
            walkSpeed = speed;
            climbSpeed = Math.max(1, BotMovementManager.cfg.CLIMB_SPEED_PXS);
        }

        int walk(int fromX, int toX) {
            int dx = Math.abs(toX - fromX);
            if (walkByDistance == null || dx < 0 || dx >= walkByDistance.length) return travelMillis(dx, walkSpeed);
            int cached = walkByDistance[dx];
            if (cached == 0) {
                // dx < 1024 and speed >= 1: one-based encoding distinguishes an unset entry from a zero cost.
                walkByDistance[dx] = cached = travelMillis(dx, walkSpeed) + 1;
            }
            return cached - 1;
        }

        int withinRegion(boolean onRope, SearchState from, int toX, int toY) {
            return onRope ? travelMillis(Math.abs(toY - from.y), climbSpeed) : walk(from.x, toX);
        }

        private static int travelMillis(int distance, double speed) {
            return Math.max(0, (int) Math.round((distance * 1000.0) / speed));
        }
    }

    /** Reuse edge verdicts and landing states within this search only. Portal status stays live. */
    private static final class SearchRegion {
        static final SearchState BLOCKED = new SearchState();
        private static final SearchState[] EMPTY = new SearchState[0];
        Boolean livable;
        boolean onRope;
        boolean hasPortal;
        List<BotNavigationGraph.Edge> outgoing;
        // Indexed by outgoing edge: null means no cached arrival, BLOCKED means it cannot improve the route.
        SearchState[] arrivals = EMPTY;
    }

    private record PathfindProfile(long elapsedNs,
                                   int expandedNodes,
                                   int staleNodes,
                                   int edgeChecks,
                                   int usableEdges,
                                   int relaxations,
                                   int openPeak,
                                   int bestGoalCost,
                                   int resultEdges) {
    }

    static NavigationDirective resolveTarget(BotMovementState entry, Point rawTargetPos, boolean runAiTick) {
        long startedAt = System.nanoTime();
        try {
            // Decide the transient-hold flag once per navigation tick, before any edge work: the
            // tryExecuteJump branches that withhold a ready launch re-raise it below. Clearing here
            // (rather than at each edge swap or dispatch entry) is what keeps it from going stale - a
            // hold left behind by a jump edge that was later swapped for a WALK/DROP/CLIMB/PORTAL edge
            // would otherwise suppress the stuck watchdog for the rest of the session, since only the
            // JUMP path ever visits the raiser.
            entry.launchReadyAwaiting = false;
            Character bot = entry.bot;
            if (bot.getMap().getFootholds() == null) {
                entry.graphWarmupFallback = false;
                clearNavigation(entry);
                return new NavigationDirective(rawTargetPos, false);
            }
            if (bot.getMap().isSwim()) {
                // Swim maps don't use a swim-aware nav graph. Airborne motion is handled
                // by the swim integrator (tickSwimming); on platforms we still need
                // ledge-drops, ropes, and ground jumps. Engage the heuristic fallback —
                // it walks off ledges into water, picks up nearby ropes, and jumps onto
                // higher platforms when useful. tickSwimming consults targetPos directly,
                // so the same rawTargetPos works for both grounded and airborne paths.
                entry.graphWarmupFallback = true;
                clearNavigation(entry);
                return new NavigationDirective(rawTargetPos, false);
            }

            BotNavigationGraph graph = resolveActiveGraph(bot.getMap(), entry.movementProfile);
            if (graph == null) {
                BotNavigationGraphProvider.warmGraphAsync(bot.getMap(), entry.movementProfile);
                entry.graphWarmupFallback = true;
                notifyWarmup(entry, bot);
                entry.lastNavDecision = "graph-warmup";
                clearNavigation(entry);
                Point fallbackTarget = rawTargetPos != null ? new Point(rawTargetPos) : bot.getPosition();
                return new NavigationDirective(fallbackTarget, false);
            }
            if (BotNavigationGraphProvider.peekGraph(bot.getMap(), entry.movementProfile) == null) {
                BotNavigationGraphProvider.warmGraphAsync(bot.getMap(), entry.movementProfile);
                entry.lastNavDecision = "graph-fallback-profile";
            }
            entry.graphWarmupFallback = false;
            if (entry.navRejectedEdges != null
                    && (entry.navGraph != graph || !entry.navRejectedGoal.equals(entry.moveTarget))) {
                entry.navRejectedEdges = null;
                entry.navRejectedGoal = null;
            }
            if (entry.navGraph != graph) {
                // Served graph swapped (exact-profile build finished, or a different closest
                // fallback won): committed edges were calibrated against the old instance —
                // their windows and launch steps don't transfer. Drop and replan right now.
                if (entry.navGraph != null) {
                    BotMovementManager.clearNavigationState(entry);
                }
                entry.navGraph = graph;
            }
            Point botPos = bot.getPosition();
            int startRegionId = resolveCurrentRegionId(graph, entry, bot.getMap(), botPos);
            if (entry.moveTarget != null && entry.reachedMoveLoopLimit(startRegionId)) {
                GCMovement.abandonMove(entry);
                return new NavigationDirective(rawTargetPos, true);
            }
            int targetRegionId = resolveTargetRegionId(graph, entry, bot.getMap(), rawTargetPos);
            // A touch portal is on this ladder. A route via the floor and back can climb
            // straight past the trigger between travel polls.
            if (entry.moveTargetOnRope && entry.climbing && startRegionId >= 0
                    && startRegionId == targetRegionId && rawTargetPos.equals(entry.moveTarget)) {
                clearNavigation(entry);
                return new NavigationDirective(rawTargetPos, false);
            }
            Point pathTargetPos = adjustPathTarget(entry, graph, targetRegionId, rawTargetPos);

            // Stale-edge give-up: a committed edge whose position gate (jump-pos/drop-pos/
            // climb-pos) has rejected the bot for several consecutive ticks WITHOUT the bot
            // moving is parked, not approaching — e.g. a window recorded a few px away from
            // where the bot actually stands (pathlog-Leroy-2026-06-12T141517: stale DROP
            // window [1245,1285], bot at 1287, while a fresh plan's window contained the
            // bot the whole time). Drop the edge and replan from the live position.
            if (runAiTick && entry.navEdge != null
                    && entry.navBlockedPosTicks > 0
                    && entry.navBlockedPosTicks >= entry.navBlockedPosGiveUpTicks) {
                clearNavigation(entry);
            }

            BotNavigationGraph.Edge edge = reuseCommittedEdge(graph, entry, startRegionId, targetRegionId);
            boolean edgeReused = (edge != null);
            if (edgeReused) {
                BotNavigationGraph.Edge refreshedEdge = refreshPendingClimbExitEdge(
                        graph, entry, bot, botPos, startRegionId, targetRegionId, pathTargetPos, edge, runAiTick);
                if (refreshedEdge != edge) {
                    edge = refreshedEdge;
                    edgeReused = edge != null;
                }
                if (edgeReused) {
                    BotNavigationGraph.Edge refreshedGroundEdge = refreshCommittedGroundEdge(
                            graph, entry, startRegionId, targetRegionId, pathTargetPos, edge, runAiTick);
                    if (refreshedGroundEdge != edge) {
                        edge = refreshedGroundEdge;
                        edgeReused = edge != null;
                    }
                }
            }
            if (edge == null && runAiTick && startRegionId >= 0 && targetRegionId >= 0) {
                // Same-region planning is intentionally allowed: intra-region portals appear as
                // self-loop edges (fromRegionId == toRegionId) and A* picks them when the
                // walk-to-entry + walk-from-exit cost beats the direct walk. findPath returns
                // an empty path when direct walk wins, falling through to direct steering.
                edge = findNextEdge(graph, entry, startRegionId, targetRegionId, pathTargetPos);
                if (edge == null && startRegionId != targetRegionId && entry.navRejectedEdges != null) {
                    // A later landing may leave no route that avoids the earlier failure.
                    entry.navRejectedEdges = null;
                    entry.navRejectedGoal = null;
                    edge = findNextEdge(graph, entry, startRegionId, targetRegionId, pathTargetPos);
                }
                if (edge != null) {
                    entry.navEdge = edge;
                    entry.navTargetRegionId = targetRegionId;
                }
            }

            if (edge == null) {
                entry.lastNavDecision = !runAiTick ? "no-ai"
                        : startRegionId < 0 || targetRegionId < 0 ? "no-region"
                        : startRegionId == targetRegionId ? "same-region" : "no-path";
                clearNavigation(entry);
                return new NavigationDirective(rawTargetPos, false);
            }

            if (runAiTick && !pathTargetPos.equals(entry.navPathTargetPos)) {
                entry.navPathTargetPos = new Point(pathTargetPos);
            }
            NavigationDirective executionDirective = tryExecuteEdge(graph, entry, bot, botPos, rawTargetPos, edge, runAiTick);
            if (executionDirective != null) {
                entry.lastNavDecision = "exec";
                entry.navBlockedPosTicks = 0;
                return executionDirective;
            }

            entry.lastNavDecision = edgeReused ? "reuse" : "new";
            trackBlockedPositionGate(entry, botPos, edgeReused);
            entry.navPreciseTarget = shouldUsePreciseTarget(graph, entry, botPos, edge);
            entry.navTargetPos = selectWaypoint(entry, graph, botPos, edge);
            return new NavigationDirective(new Point(entry.navTargetPos), false);
        } finally {
            BotPerformanceMonitor.record("nav-resolve", System.nanoTime() - startedAt);
        }
    }

    static boolean tryExecuteCommittedEdgeAfterGroundMovement(BotMovementState entry, Point rawTargetPos) {
        if (entry == null || entry.bot == null || entry.navEdge == null || entry.inAir || entry.climbing) {
            return false;
        }

        // Validate the edge is still applicable before attempting execution.
        // tickAirborne may have landed the bot at the destination in this same tick; the navEdge
        // isn't cleared until the next resolveTarget call, so reuseCommittedEdge would correctly
        // discard a DROP/JUMP edge whose toRegionId matches the bot's current region. Without this
        // check, tryExecuteDrop re-fires from the landing platform where there's no lower foothold,
        // sending the bot out of the map.
        BotNavigationGraph graph = resolveActiveGraph(entry.bot.getMap(), entry.movementProfile);
        if (graph == null) {
            BotNavigationGraphProvider.warmGraphAsync(entry.bot.getMap(), entry.movementProfile);
            return false;
        }
        Point botPos = entry.bot.getPosition();
        int startRegionId = resolveCurrentRegionId(graph, entry, entry.bot.getMap(), botPos);
        BotNavigationGraph.Edge edge = reuseCommittedEdge(graph, entry, startRegionId, entry.navTargetRegionId);
        if (edge == null) {
            BotMovementManager.clearNavigationState(entry);
            return false;
        }

        NavigationDirective directive = tryExecuteEdge(graph, entry, entry.bot, botPos, rawTargetPos, edge, true);
        if (directive == null || !directive.consumedTick) {
            return false;
        }

        entry.lastNavDecision = "exec";
        return true;
    }

    private static void clearNavigation(BotMovementState entry) {
        BotMovementManager.clearNavigationState(entry);
    }

    /*
     * Counts consecutive ticks spent parked against a committed edge's position gate
     * (block reason "*-pos") without any actual movement. resolveTarget gives the edge up
     * and replans once the count passes a jittered threshold (~300-500ms). Any position
     * change restarts the count, so a slow legal approach (e.g. slippery-ground pulse
     * creep) is never interrupted while it is making progress.
     */
    private static void trackBlockedPositionGate(BotMovementState entry, Point botPos, boolean edgeReused) {
        boolean blockedPos = edgeReused
                && entry.lastEdgeBlockReason != null
                && entry.lastEdgeBlockReason.endsWith("-pos");
        if (!blockedPos) {
            entry.navBlockedPosTicks = 0;
            return;
        }
        if (entry.navBlockedPosTicks == 0
                || botPos.x != entry.navBlockedPosX
                || botPos.y != entry.navBlockedPosY) {
            entry.navBlockedPosTicks = 0;
            entry.navBlockedPosGiveUpTicks = BLOCKED_POS_GIVE_UP_MIN_TICKS
                    + ThreadLocalRandom.current().nextInt(BLOCKED_POS_GIVE_UP_JITTER_TICKS + 1);
            entry.navBlockedPosX = botPos.x;
            entry.navBlockedPosY = botPos.y;
        }
        entry.navBlockedPosTicks++;
    }

    private static void notifyWarmup(BotMovementState entry, Character bot) {
        Character owner = entry.owner;
        if (owner == null) return;
        int ownerId = owner.getId();
        int mapId = bot.getMap().getId();
        long now = MovementClock.nowMs();
        Map<Integer, Long> byMap = WARMUP_NOTIFIED.get(ownerId);
        if (byMap != null) {
            Long last = byMap.get(mapId);
            if (last != null && (now - last) < WARMUP_NOTIFY_WINDOW_MS) return;
        }
        // Only count walkable footholds when we are about to send — lazy, inside throttle gate
        long walkable = bot.getMap().getFootholds().getAllFootholds().stream()
                .filter(fh -> !fh.isWall()).count();
        if (walkable < 100) return;
        markWarmupNotified(ownerId, mapId, now);
        owner.dropMessage(5, bot.getName() + " is warming map navigation cache, using fallback movement...");
    }

    private static BotNavigationGraph.Edge refreshPendingClimbExitEdge(BotNavigationGraph graph,
                                                                       BotMovementState entry,
                                                                       Character bot,
                                                                       Point botPos,
                                                                       int startRegionId,
                                                                       int targetRegionId,
                                                                       Point targetPos,
                                                                       BotNavigationGraph.Edge edge,
                                                                       boolean runAiTick) {
        if (!runAiTick
                || edge == null
                || !entry.climbing
                || edge.type != BotNavigationGraph.EdgeType.CLIMB
                || edge.launchStepX == 0
                || startRegionId < 0
                || targetRegionId < 0
                || startRegionId == targetRegionId) {
            return edge;
        }

        if (canExecuteClimbExitFromCurrentPosition(graph, bot.getMap(), botPos, edge)) {
            return edge;
        }

        BotNavigationGraph.Edge bestEdge = findNextEdge(graph, entry, startRegionId, targetRegionId, targetPos);
        if (sameEdge(edge, bestEdge) || bestEdge == null) {
            return edge;
        }

        entry.navEdge = bestEdge;
        entry.navTargetRegionId = targetRegionId;
        entry.navTargetPos = null;
        entry.navPreciseTarget = false;
        return bestEdge;
    }

    private static BotNavigationGraph.Edge refreshCommittedGroundEdge(BotNavigationGraph graph,
                                                                      BotMovementState entry,
                                                                      int startRegionId,
                                                                      int targetRegionId,
                                                                      Point targetPos,
                                                                      BotNavigationGraph.Edge edge,
                                                                      boolean runAiTick) {
        if (!runAiTick
                || edge == null
                || entry.inAir
                || entry.climbing
                || startRegionId < 0
                || targetRegionId < 0
                || startRegionId == targetRegionId
                || targetPos.equals(entry.navPathTargetPos)) {
            return edge;
        }

        // Replan for a changed destination, not for our own approach movement. Otherwise
        // opposite exits through DIFFERENT regions can alternately win every few pixels
        // (LPQ box9: left to the box floor vs. right through the shelf below).
        BotNavigationGraph.Edge bestEdge = findNextEdge(graph, entry, startRegionId, targetRegionId, targetPos);
        if (bestEdge == null || sameEdge(edge, bestEdge)) {
            return edge;
        }
        if (shouldRetainCommittedGroundEdge(edge, bestEdge)) {
            return edge;
        }

        entry.navEdge = bestEdge;
        entry.navTargetRegionId = targetRegionId;
        entry.navTargetPos = null;
        entry.navPreciseTarget = false;
        return bestEdge;
    }

    static BotNavigationGraph.Edge reuseCommittedEdge(BotNavigationGraph graph,
                                                      BotMovementState entry,
                                                      int startRegionId,
                                                      int targetRegionId) {
        BotNavigationGraph.Edge edge = entry.navEdge;
        if (edge == null) {
            return null;
        }
        if (targetRegionId < 0) {
            return null;
        }
        int previousTargetRegionId = entry.navTargetRegionId;
        // Update stored target in-place rather than discarding. The Y-snap offset causes
        // followBase.x to differ between AI and non-AI ticks, making targetRegionId fluctuate
        // even when the owner hasn't meaningfully moved. Relying on structural checks below
        // (start-region match, usability, arrival) is sufficient to detect actual invalidity.
        entry.navTargetRegionId = targetRegionId;
        if (!isEdgeUsable(graph, entry.bot, edge)) {
            return null;
        }
        if (entry.climbing && isRopeEntryEdge(graph, edge)) {
            return null;
        }
        if (startRegionId == edge.toRegionId && !entry.inAir && !entry.climbing
                && edge.fromRegionId != edge.toRegionId) {
            // Self-loop edges (intra-region portals) inherently start and end in the same
            // region. Completion is signalled by execution (tryExecutePortal teleporting the
            // bot), not by a region change — don't retire on region match.
            return null;
        }
        // Once the resolved target is back in the bot's current region, a committed edge that
        // would leave that region is *usually* stale — follow/formation loops where the bot keeps
        // running toward an old jump/drop/portal after the live follow target snapped back onto the
        // current platform. But "same region" does NOT imply "direct walk reaches it": a region can
        // be two platforms split by a gap (e.g. map 1020000 r11), where the only route to a target
        // on the far platform genuinely loops out through a portal and back. A* commits that
        // leave-region edge *for this same-region target* (previousTargetRegionId == targetRegionId);
        // retiring it every tick made non-AI ticks revert to the raw pin (opposite direction) and the
        // bot thrashed in place. Only treat it as stale when the target actually CHANGED region
        // (the snap-back case) — then the edge was planned for a different target and is truly stale.
        if (!entry.inAir && !entry.climbing
                && startRegionId >= 0 && startRegionId == targetRegionId
                && edge.toRegionId != startRegionId
                && previousTargetRegionId != targetRegionId) {
            return null;
        }
        if (startRegionId == edge.fromRegionId) {
            if (!entry.inAir && !entry.climbing
                    && previousTargetRegionId >= 0
                    && previousTargetRegionId != targetRegionId
                    && edge.toRegionId != targetRegionId) {
                return null;
            }
            return edge;
        }
        // While climbing, always keep the edge — findGroundFoothold gives false positives
        // (returns the platform below/behind the rope as the "current" region), which would
        // otherwise drop the exit edge the moment the bot enters the destination region's Y range.
        if (entry.climbing && (startRegionId < 0 || startRegionId != edge.toRegionId)) {
            return edge;
        }
        // DROP/JUMP arcs may enter the destination region before the bot touches down.
        // Keep the edge until landing. Only retain if the bot is in a region consistent with
        // this arc (destination or unmapped) — prevents looping in a wrong region mid-air.
        if (entry.inAir && (startRegionId < 0 || startRegionId == edge.toRegionId)
                && (edge.type == BotNavigationGraph.EdgeType.DROP
                    || edge.type == BotNavigationGraph.EdgeType.JUMP)) {
            return edge;
        }
        if (entry.inAir && edge.type == BotNavigationGraph.EdgeType.CLIMB
                && (edge.launchStepX != 0 || entry.navFlightEdge == edge)) {
            // Rope-exit arcs use the same sampled ballistic model as JUMP/DROP edges — the directional
            // rope jump-off, the straight-up rope-head ballistic exit, AND the physics-owned top
            // step-off / climb-down drop. All of them land through the authored trajectory (or its
            // physics boundary), so keep the committed edge until the bot actually lands or grabs a
            // rope again; otherwise mid-air replans can steer the bot off the authored landing path.
            // The fired shape is read from the launch-time fact (navFlightEdge) — never re-derived
            // from edge geometry, which cannot tell which branch fired it and drifted once already.
            return edge;
        }
        return null;
    }

    private static NavigationDirective tryExecuteEdge(BotNavigationGraph graph,
                                                      BotMovementState entry,
                                                      Character bot,
                                                      Point botPos,
                                                      Point rawTargetPos,
                                                      BotNavigationGraph.Edge edge,
                                                      boolean runAiTick) {
        if (!runAiTick) {
            return null;
        }

        return switch (edge.type) {
            case JUMP -> tryExecuteJump(graph, entry, bot, rawTargetPos, edge);
            case DROP -> tryExecuteDrop(graph, entry, bot, botPos, rawTargetPos, edge);
            case CLIMB -> tryExecuteClimb(graph, entry, bot, botPos, rawTargetPos, edge);
            case PORTAL -> tryExecutePortalEdge(entry, bot, botPos, rawTargetPos, edge);
            case TELEPORT -> tryExecuteTeleport(graph, entry, bot, rawTargetPos, edge);
            default -> null;
        };
    }

    /**
     * Fire a baked 快速移动 blink.
     *
     * <p>Runs the REAL executor ({@link GCMovementSkills#execTeleport}) rather than writing the
     * landing pixel: which axis, how far, and what counts as a landing are its rules, and the edge
     * was baked from that same {@link GCMovementSkills#landingToward} call - so the warp performed
     * is the warp planned. If the executor refuses (airborne, nothing in reach after a knockback),
     * the edge is dropped and the next tick replans, exactly like a refused portal.
     *
     * <p>Firing only from the anchor is what keeps that promise: the landing is resolved from the
     * bot's LIVE pixel, so a blink released while still walking in is a different move than the one
     * baked for the edge.
     *
     * <p><b>The class gate is mandatory, not defensive.</b> {@code peekBestGraph} serves the closest
     * cached profile while a bot's own graph is still baking, so a warrior standing on a map whose
     * only baked graph belongs to a mage REALLY IS handed TELEPORT edges (measured: a fighter
     * walked the blink chain and reached the stage-5 top door it cannot enter). The graph cannot
     * filter them - A* has no character - so the executor is where "this edge is not mine" is
     * decided. The refusal also keeps the edge from being re-planned forever: the bot's own graph
     * lands within the same window and the route then reads no-path, which is the truth.
     */
    private static NavigationDirective tryExecuteTeleport(BotNavigationGraph graph, BotMovementState entry,
                                                          Character bot,
                                                          Point rawTargetPos,
                                                          BotNavigationGraph.Edge edge) {
        if (entry.inAir || entry.climbing || !atBlinkAnchor(bot.getPosition(), edge)) {
            return null;
        }
        // Read the LIVE job, not the cached profile: a bot that just job-advanced must not be held
        // back by a 20s-stale snapshot. The cost is one Integer range check.
        if (!BotMovementCapabilities.of(bot).teleport()) {
            clearNavigation(entry);
            return null;
        }
        if (MovementClock.nowMs() < entry.teleportUseCooldownUntilMs) {
            return null;
        }
        if (entry.lastTrapCheckMs >= 0 && BotTrapAvoidance.waitForLaunch(entry, edge)) {
            return new NavigationDirective(rawTargetPos, true);
        }
        boolean downward = edge.isDownwardTeleport();
        if (!GCMovementSkills.execTeleport(entry, bot, edge.endPoint.x, edge.endPoint.y,
                downward ? graph : null, edge.toRegionId)) {
            if (downward) {
                // Inside the anchor's tolerance but on the wrong side of a ledge below.
                // Keep walking to the validated column rather than reselecting this edge at rest.
                entry.lastEdgeBlockReason = "blink-pos";
            } else {
                clearNavigation(entry);
            }
            return null;
        }
        // A blink is a cast, not a teleport packet: the skill has a cast delay, so two blinks can
        // never land in consecutive ticks. Chaining them tick-after-tick read as a single long warp
        // (measured: 152px then 115px inside 100ms) and is impossible for a player.
        entry.teleportUseCooldownUntilMs = MovementClock.nowMs() + TELEPORT_USE_COOLDOWN_MS;
        // resetEntryState already clears the navigation state (via clearTransientState); the extra
        // clearNavigation before it would only run twice.
        BotMovementManager.resetEntryState(entry);
        return new NavigationDirective(rawTargetPos, true);
    }

    private static NavigationDirective tryExecuteJump(BotNavigationGraph graph,
                                                      BotMovementState entry,
                                                      Character bot,
                                                      Point rawTargetPos,
                                                      BotNavigationGraph.Edge edge) {
        if (entry.inAir || entry.climbing) {
            return null;
        }
        // F2a (SoloMapling graft): don't COMMIT a jump off a closest-profile fallback graph. While the
        // exact jump/speed-bucket graph bakes off-thread, peekBestGraph (resolveActiveGraph) serves the
        // nearest cached profile; its JUMP edges were validated for a different jump arc, so firing one
        // at the bot's real (post-2026-07-06, taller) jump overshoots tiny platforms. The served graph is
        // the exact one iff it IS the profile's cached instance (peekGraph == graph); otherwise it's a
        // fallback and we withhold only the launch. Route/walk planning keeps using the closest graph
        // (unchanged), and resolveTarget's navGraph-swap replan re-commits a correct jump the instant the
        // exact graph lands. A brief stall at the launch point meanwhile is acceptable and transient.
        if (BotNavigationGraphProvider.peekGraph(bot.getMap(), entry.movementProfile) != graph) {
            entry.lastEdgeBlockReason = "jump-graph-warmup";
            // Holding only because the EXACT-profile graph is still baking (the closest-profile edge is
            // served meanwhile, and its jumps are withheld on purpose). If the bot is already standing in
            // that edge's launch window this hold can last the whole bake - flag it so the stuck watchdog
            // sees a wait, not a wedge, and doesn't rescue-hop the bot off the pixel it walked into.
            entry.launchReadyAwaiting =
                    canExecuteSelectedJumpFromCurrentPosition(graph, entry, bot.getMap(), bot.getPosition(), edge);
            return null;
        }
        Point botPos = bot.getPosition();
        if (!canExecuteSelectedJumpFromCurrentPosition(graph, entry, bot.getMap(), botPos, edge)) {
            // Bot may be standing at the top of a rope region whose bottom is the jump entry.
            // Grab the rope and descend — tickClimbing will naturally drive toward edge.startPoint.
            if (edge.startPoint.y > botPos.y) {
                BotNavigationGraph.Region fromRegion = graph.getRegion(edge.fromRegionId);
                if (fromRegion != null && fromRegion.isRopeRegion) {
                    Rope rope = findRopeForRegion(bot.getMap(), fromRegion);
                    if (rope != null && canGrabRopeAtCurrentPosition(botPos, rope)) {
                        // Attach at bot's current Y — tickClimbing will drive it down to startPoint.
                        // Using edge.startPoint.y would teleport the bot rather than letting it climb.
                        startClimbing(entry, bot, rope, botPos.y);
                        return new NavigationDirective(rawTargetPos, true);
                    }
                }
            }
            entry.lastEdgeBlockReason = "jump-pos";
            return null;
        }

        if (deepenJumpLaunchOneStep(graph, entry, bot.getMap(), edge)) {
            entry.lastEdgeBlockReason = "jump-delay";
            // Deliberate one-step deepening toward the launch x: the bot is walking INTO the window, not
            // wedged - suppress the rescue hop.
            entry.launchReadyAwaiting = true;
            return null; // steering follows the bumped launch X — walk a step deeper first
        }
        // Vertical jumps (launchStepX=0) on slippery ground carry the residual slide into the
        // air (packet-true no-input launch), which would drift the planned straight-up arc.
        // Wait for the stop policy (glide / counter-strafe brake) to shed the slide first.
        // Directional jumps never wait: the launch snaps to ±walkSpeed regardless of slide.
        if (edge.launchStepX == 0
                && BotPhysicsEngine.slipperyGround(bot.getMap())
                && BotPhysicsEngine.carriedAirVelX(bot.getMap(), entry) != 0) {
            entry.lastEdgeBlockReason = "jump-slide";
            // The gate is satisfied (we got past the position test above); we merely wait for the slide to
            // shed. Same deliberate hold - don't let the watchdog treat it as wedged.
            entry.launchReadyAwaiting = true;
            return null;
        }
        if (entry.lastTrapCheckMs >= 0 && BotTrapAvoidance.waitForLaunch(entry, edge)) {
            return new NavigationDirective(rawTargetPos, true);
        }
        entry.lastEdgeBlockReason = null;
        setEdgeExecutionTarget(entry, edge);
        BotMovementManager.initiatePlannedJump(entry, edge);
        // One-shot launch point: a missed arc re-rolls a fresh spot (and a fresh deepen count)
        // on the next approach instead of repeating the identical failure forever.
        entry.navJumpLaunchEdge = null;
        entry.navDirectJumpApproach = null;
        entry.navJumpLaunchX = Integer.MIN_VALUE;
        entry.navJumpLaunchDelaySteps = Integer.MIN_VALUE;
        return new NavigationDirective(rawTargetPos, true);
    }

    /*
     * Launch variation: instead of always firing the instant the bot reaches its selected
     * launch X, sometimes carry 0-2 more walk steps into the window first (rolled once per
     * approach). A borderline arc — e.g. real speed sitting between graph buckets — that
     * misses from one spot is unlikely to also miss a step or two deeper, and the variation
     * reads more human than frame-perfect launches.
     */
    private static boolean deepenJumpLaunchOneStep(BotNavigationGraph graph,
                                                   BotMovementState entry,
                                                   MapleMap map,
                                                   BotNavigationGraph.Edge edge) {
        if (entry.navJumpLaunchX == Integer.MIN_VALUE) {
            return false; // rope-anchored launches have no window to walk around in
        }
        int dir = Integer.signum(edge.launchStepX);
        if (dir == 0) {
            return false; // vertical jump: no launch direction to deepen along
        }
        if (entry.navJumpLaunchDelaySteps == Integer.MIN_VALUE) {
            entry.navJumpLaunchDelaySteps = ThreadLocalRandom.current().nextInt(3);
        }
        if (entry.navJumpLaunchDelaySteps <= 0) {
            return false;
        }
        int deeperX = entry.navJumpLaunchX + dir * BotPhysicsEngine.walkStep(map, entry.movementProfile);
        BotNavigationGraph.Region fromRegion = graph.getRegion(edge.fromRegionId);
        if (!edge.containsLaunchX(deeperX)
                || fromRegion == null || fromRegion.isRopeRegion
                || deeperX < fromRegion.minX || deeperX > fromRegion.maxX) {
            entry.navJumpLaunchDelaySteps = 0; // no legal room deeper — fire from here
            return false;
        }
        entry.navJumpLaunchDelaySteps--;
        entry.navJumpLaunchX = deeperX;
        return true;
    }

    private static NavigationDirective tryExecuteDrop(BotNavigationGraph graph,
                                                      BotMovementState entry,
                                                      Character bot,
                                                      Point botPos,
                                                      Point rawTargetPos,
                                                      BotNavigationGraph.Edge edge) {
        if (entry.inAir || entry.climbing || entry.downJumpPending) {
            return null;
        }

        // Ours: humanlike pause between two down-jumps (see BotPhysicsEngine.downJumpOnCadenceCooldown).
        // Not a "-pos" reason: the bot is not parked against a gate, it is deliberately resting after
        // the previous down-jump, so the blocked-gate give-up must not retire the edge for it. The
        // launch-hold flag is raised with it: a cadence-holding bot stands still in the drop window
        // for the full beat, and without the flag the stuck watchdog reads that stillness as a wedge
        // and rescue-hops the bot off the row it is about to drop from (the Tower's Maze descent
        // loop: hop, re-land, hop, until the move is abandoned). Same deliberate-hold contract as the
        // jump branches' launchReadyAwaiting.
        if (BotPhysicsEngine.downJumpOnCadenceCooldown(entry)) {
            entry.lastEdgeBlockReason = "drop-cadence";
            entry.launchReadyAwaiting = true;
            return null;
        }

        if (edge.launchStepX != 0) {
            // Walk-off drops are not an explicit action. Keep steering in the authored direction
            // and let ground physics carry the bot into a fall with preserved momentum.
            return null;
        }

        if (!canExecuteDropFromCurrentPosition(graph, bot.getMap(), botPos, edge)) {
            entry.lastEdgeBlockReason = "drop-pos";
            return null;
        }

        Foothold contact = BotPhysicsEngine.standingFoothold(entry, botPos);
        BotPhysicsEngine.JumpLanding liveLanding = BotPhysicsEngine.simulateDownJumpLanding(bot.getMap(), botPos,
                contact, BotMovementCapabilities.hasExtendedDownJump(bot));
        if (!downJumpMatchesEdge(graph, edge, contact, liveLanding)) {
            entry.lastEdgeBlockReason = "drop-target-pos";
            return null;
        }

        entry.lastEdgeBlockReason = null;
        setEdgeExecutionTarget(entry, edge);
        BotPhysicsEngine.queueDownJump(entry, bot, edge);
        BotMovementManager.broadcastMovement(entry);
        return new NavigationDirective(rawTargetPos, true);
    }

    static boolean downJumpMatchesEdge(BotNavigationGraph graph, BotNavigationGraph.Edge edge,
                                       Foothold contact, BotPhysicsEngine.JumpLanding landing) {
        if (landing == null) return false;
        if (edge == null) return true; // warmup fallback has no committed edge
        return graph != null && contact != null && edge.containsLaunchX(landing.point().x)
                && (edge.downJumpSourceId == BotNavigationGraph.Edge.NO_DOWN_JUMP_SOURCE
                        || contact.getId() == edge.downJumpSourceId)
                && graph.regionIdByFootholdId.getOrDefault(contact.getId(), -1) == edge.fromRegionId
                && graph.regionIdByFootholdId.getOrDefault(landing.foothold().getId(), -1) == edge.toRegionId;
    }

    private static NavigationDirective tryExecuteClimb(BotNavigationGraph graph,
                                                       BotMovementState entry,
                                                       Character bot,
                                                       Point botPos,
                                                       Point rawTargetPos,
                                                       BotNavigationGraph.Edge edge) {
        if (entry.inAir || entry.downJumpPending) {
            return null;
        }

        if (entry.climbing) {
            return tryExecuteClimbExit(graph, entry, bot, botPos, rawTargetPos, edge);
        } else {
            return tryExecuteClimbEntry(graph, entry, bot, botPos, rawTargetPos, edge);
        }
    }

    private static NavigationDirective tryExecuteClimbEntry(BotNavigationGraph graph,
                                                             BotMovementState entry,
                                                             Character bot,
                                                             Point botPos,
                                                             Point rawTargetPos,
                                                             BotNavigationGraph.Edge edge) {
        BotNavigationGraph.Region toRegion = graph.getRegion(edge.toRegionId);
        Rope rope = findRopeForRegion(bot.getMap(), toRegion);
        if (rope == null) {
            return null;
        }
        if (!canExecuteClimbEntryFromCurrentPosition(bot.getMap(), botPos, edge, rope)) {
            entry.lastEdgeBlockReason = "climb-pos";
            return null;
        }

        if (canGrabRopeAtCurrentPosition(botPos, rope)) {
            // Bot is already within the rope's Y range — attach at its current Y, not the edge
            // endPoint. Using endPoint.y (rope top) would teleport a bot at the bottom of the
            // rope all the way to the top instantly.
            entry.lastEdgeBlockReason = null;
            startClimbing(entry, bot, rope, botPos.y);
            return new NavigationDirective(rawTargetPos, true);
        }
        if (canAttachToRopeFromTopPlatform(edge, botPos, rope)) {
            entry.lastEdgeBlockReason = null;
            startClimbing(entry, bot, rope, edge.endPoint.y);
            return new NavigationDirective(rawTargetPos, true);
        }
        if (canGrabRopeFromTopPlatform(edge, botPos, rope)) {
            // Top-of-rope entry is a separate intent from down-jump. Queue it and let grounded
            // physics consume the request on the next tick, just like other input-driven actions.
            entry.lastEdgeBlockReason = null;
            BotPhysicsEngine.queueTopRopeEntry(entry, bot, rope, edge.endPoint.y);
            BotMovementManager.broadcastMovement(entry);
            return new NavigationDirective(rawTargetPos, true);
        }

        if (canExecuteGroundRopeJumpEntryFromCurrentPosition(botPos, edge)) {
            entry.lastEdgeBlockReason = null;
            BotMovementManager.jumpToRope(entry, bot, rope, edge.launchStepX);
            return new NavigationDirective(rawTargetPos, true);
        }

        entry.lastEdgeBlockReason = "climb-reach";
        return null;
    }

    private static NavigationDirective tryExecuteClimbExit(BotNavigationGraph graph,
                                                            BotMovementState entry,
                                                            Character bot,
                                                            Point botPos,
                                                            Point rawTargetPos,
                                                            BotNavigationGraph.Edge edge) {
        if (!canExecuteClimbExitFromCurrentPosition(graph, bot.getMap(), botPos, edge)) {
            return null;
        }
        BotNavigationGraph.Region toRegion = graph.getRegion(edge.toRegionId);

        if (toRegion != null && toRegion.isRopeRegion) {
            // Rope-to-rope: jump to the other rope
            Rope targetRope = findRopeForRegion(bot.getMap(), toRegion);
            if (targetRope == null || BotMovementManager.sameRope(entry.climbRope, targetRope)) {
                return null;
            }
            BotMovementManager.jumpToRope(entry, bot, targetRope, edge.launchStepX);
            return new NavigationDirective(rawTargetPos, true);
        }

        if (edge.launchStepX == 0) {
            Rope rope = findRopeForRegion(bot.getMap(), graph.getRegion(edge.fromRegionId));
            if (rope == null || isTopStepOffExit(rope, botPos, edge)) {
                // Top STEP-OFF (or no rope geometry): physics owns the landing —
                // resolveClimbBoundary lands the bot at the top boundary and the edge completes
                // when the region changes. The climb carries the edge to the boundary, so record
                // that fact for reuseCommittedEdge: the eventual fall out of the boundary belongs
                // to this edge, and a mid-fall replan must not steer off its authored landing.
                entry.navFlightEdge = edge;
                return null;
            }
            // Ours (LPQ stage-1 rope-head loop): a BALLISTIC straight-up exit minted from
            // ropeAnchorYs (startPoint at firstClimbableY, not topY). Two physics-owned shapes
            // keep the old behaviour and must not jump:
            //   - a DOWNWARD exit (endPoint below startPoint): the bot climbs down the rope and
            //     physics drops it at the bottom boundary (Eos r31->r16);
            //   - an exit whose top-boundary probe already lands in THIS edge's target region
            //     (Eos r31->r15's landing IS the top exit).
            // What remains is the stranded shape: an upward exit whose physics top landing is a
            // DIFFERENT region than the edge targets. On the LPQ stage-1 tower the probe resolves
            // back onto the platform the bot grabbed the rope FROM (r63: y=-1399 r44) while the
            // edge targets r42 — physics wedges the bot at the rope head forever (climb, land
            // back, replan the same path, repeat: the "追上方怪小步卡顿、不上去打" report). Fly the
            // authored arc for that shape, exactly like the directional exits: jumpOffRope with no
            // direction, and fixedAirArc keeps the flight the constant-stepX trajectory the graph
            // validated (simulateRopeJumpLanding).
            if (edge.endPoint.y >= edge.startPoint.y) {
                // Downward exit: physics owns the climb-down and the bottom drop. The edge stays
                // committed through the descent, so record the boundary-ownership fact.
                entry.navFlightEdge = edge;
                return null;
            }
            Point topLanding = BotPhysicsEngine.findTopExitLanding(bot.getMap(), rope);
            Foothold topFoothold = (topLanding != null)
                    ? BotPhysicsEngine.findGroundFoothold(bot.getMap(), topLanding) : null;
            if (topFoothold != null
                    && graph.regionIdByFootholdId.getOrDefault(topFoothold.getId(), -1) == edge.toRegionId) {
                entry.navFlightEdge = edge; // physics lands this edge's target; no jump
                return null;
            }
            if (botPos.y != edge.startPoint.y) {
                startClimbing(entry, bot, rope, edge.startPoint.y); // re-seat at the validated anchor
            }
            BotMovementManager.jumpOffRope(entry, bot, 0);
            entry.fixedAirArc = true;
            entry.navFlightEdge = edge; // this flight belongs to this edge (reuseCommittedEdge)
            return new NavigationDirective(rawTargetPos, true);
        }

        // Jump off rope
        Rope sourceRope = findRopeForRegion(bot.getMap(), graph.getRegion(edge.fromRegionId));
        if (isTopRopeJumpExitReady(sourceRope, botPos, edge) && botPos.y != edge.startPoint.y) {
            startClimbing(entry, bot, sourceRope, edge.startPoint.y);
        }
        BotMovementManager.jumpOffRope(entry, bot, edge.launchStepX);
        // The graph authored this directional exit as its constant-stepX arc
        // (simulateRopeJumpLanding); fixedAirArc holds the launch key so the real flight keeps
        // that velocity instead of getting the free-flight drag (same contract as the ballistic
        // branch above, which set it since fb4cb83).
        entry.fixedAirArc = true;
        entry.navFlightEdge = edge; // this flight belongs to this edge (reuseCommittedEdge)
        return new NavigationDirective(rawTargetPos, true);
    }

    static boolean canExecuteDropFromCurrentPosition(BotNavigationGraph graph,
                                                     MapleMap map,
                                                     Point botPos,
                                                     BotNavigationGraph.Edge edge) {
        if (edge.type != BotNavigationGraph.EdgeType.DROP) {
            return false;
        }
        if (edge.launchStepX != 0) {
            return false;
        }
        if (!isWithinDropLaunchWindow(graph, botPos, edge)) {
            return false;
        }
        return true;
    }

    private static NavigationDirective tryExecutePortalEdge(BotMovementState entry,
                                                            Character bot,
                                                            Point botPos,
                                                            Point rawTargetPos,
                                                            BotNavigationGraph.Edge edge) {
        // Landed gate: never activate a portal while airborne. A down-jump or knockback that clips
        // the portal's trigger box mid-fall must NOT warp — the bot lands and walks in first.
        if (entry.inAir || !isReadyForPortal(bot.getMap(), botPos, edge)) {
            entry.portalEnterReadyTicks = -1;
            return null;
        }
        // Positional jitter: once eligible, keep walking deeper onto the portal for a few extra ticks
        // (selectWaypoint/precise targeting keep steering to startPoint) instead of firing the instant
        // it's permitted. Tick-counted inward movement, not a standing wait.
        if (entry.portalEnterReadyTicks < 0) {
            entry.portalEnterReadyTicks = ThreadLocalRandom.current().nextInt(PORTAL_ENTER_EXTRA_TICKS_MAX + 1);
        }
        if (entry.portalEnterReadyTicks > 0) {
            entry.portalEnterReadyTicks--;
            return null;
        }
        entry.portalEnterReadyTicks = -1;
        return tryExecutePortal(entry, bot, rawTargetPos, edge);
    }

    private static NavigationDirective tryExecutePortal(BotMovementState entry,
                                                        Character bot,
                                                        Point rawTargetPos,
                                                        BotNavigationGraph.Edge edge) {
        if (MovementClock.nowMs() < entry.portalUseCooldownUntilMs) {
            return null;
        }
        if (!usePortal(bot, edge.portalId)) {
            return null;
        }

        entry.portalUseCooldownUntilMs = MovementClock.nowMs() + PORTAL_USE_COOLDOWN_MS;
        BotMovementManager.resetEntryState(entry);
        return new NavigationDirective(rawTargetPos, true);
    }

    private static boolean shouldUsePreciseTarget(BotNavigationGraph graph,
                                                  BotMovementState entry,
                                                  Point botPos,
                                                  BotNavigationGraph.Edge edge) {
        if (entry.inAir) {
            return false;
        }
        return switch (edge.type) {
            case WALK -> shouldUsePreciseWalkTarget(edge);
            case JUMP -> !canExecuteSelectedJumpFromCurrentPosition(graph, entry, entry.bot.getMap(), botPos, edge);
            case DROP -> edge.launchStepX == 0
                    && !canExecuteDropFromCurrentPosition(graph, entry.bot.getMap(), botPos, edge);
            case CLIMB -> entry.climbing
                    ? edge.launchStepX != 0
                    && !canExecuteClimbExitFromCurrentPosition(graph, entry.bot.getMap(), botPos, edge)
                    : !canExecuteClimbEntryFromCurrentPosition(entry.bot.getMap(), botPos, edge,
                    findRopeForRegion(entry.bot.getMap(), graph.getRegion(edge.toRegionId)));
            case PORTAL -> !isReadyForPortal(entry.bot.getMap(), botPos, edge) || entry.portalEnterReadyTicks > 0;
            // Precise until the bot is on the anchor: see atBlinkAnchor. The generic ready band
            // (14px) is wider than the gate that fires the blink (4px), so trusting it stopped
            // the bot mid-approach and left it standing in the gap - "walked to the door row and
            // waited", the very symptom this feature exists to fix.
            case TELEPORT -> edge.isDownwardTeleport() || !atBlinkAnchor(botPos, edge);
        };
    }

    private static Point selectWaypoint(BotMovementState entry, BotNavigationGraph graph, Point botPos, BotNavigationGraph.Edge edge) {
        return switch (edge.type) {
            case WALK -> new Point(edge.endPoint);
            case CLIMB -> selectClimbWaypoint(graph, entry, botPos, edge);
            case JUMP -> entry.inAir ? new Point(edge.endPoint) : selectJumpWaypoint(graph, entry, botPos, edge);
            case DROP -> selectDropWaypoint(entry, graph, botPos, edge);
            case PORTAL -> new Point(edge.startPoint); // always head to the portal entrance; it only fires once landed there
            case TELEPORT -> new Point(edge.startPoint); // the anchor: blink as soon as the bot is on it
        };
    }

    static Point selectJumpWaypoint(BotMovementState entry, Point botPos, BotNavigationGraph.Edge edge) {
        BotNavigationGraph graph = BotNavigationGraphProvider.getGraph(entry.bot.getMap(), entry.movementProfile);
        return selectJumpWaypoint(graph, entry, botPos, edge);
    }

    static Point selectJumpWaypoint(BotNavigationGraph graph, Point botPos, BotNavigationGraph.Edge edge) {
        return selectJumpWaypoint(graph, null, botPos, edge);
    }

    static Point selectJumpWaypoint(BotNavigationGraph graph,
                                    BotMovementState entry,
                                    Point botPos,
                                    BotNavigationGraph.Edge edge) {
        BotNavigationGraph.Region fromRegion = graph.getRegion(edge.fromRegionId);
        if (fromRegion == null || fromRegion.isRopeRegion) {
            return new Point(edge.startPoint);
        }
        int targetX = entry == null ? Math.clamp(botPos.x, edge.launchMinX, edge.launchMaxX)
                : selectedJumpLaunchX(entry, graph, edge);
        int dir = Integer.compare(targetX, botPos.x);
        var cached = entry == null ? null : entry.navDirectJumpApproach;
        boolean sameApproach = cached != null && cached.edge == edge && cached.launchX == targetX && cached.dir == dir;
        if (sameApproach && cached.direct && (botPos.x - cached.fromX) * dir >= 0) {
            // The probe already reached the launch. Keep the straight approach through its joins.
            return fromRegion.pointAt(targetX);
        }
        Point waypoint = fromRegion.jumpApproach(botPos, targetX);
        if (entry == null || entry.bot == null || dir == 0 || Integer.compare(waypoint.x, botPos.x) == dir) {
            return waypoint;
        }
        // A geometric join can require going back even when live ground motion can cross to
        // the launch tread directly (overlapping slopes or a shallow step at a tread's end).
        // Taking that unnecessary turn can re-enter the same tread and start the turn again.
        MapleMap map = entry.bot.getMap();
        var standing = BotPhysicsEngine.standingFoothold(entry, botPos);
        if (standing == null) return waypoint;
        int walkStep = BotPhysicsEngine.walkStep(map, entry.movementProfile);
        if (sameApproach && !cached.direct && cached.fromFoothold == standing.getId()
                && Math.abs(botPos.x - cached.fromX) <= walkStep) return waypoint;
        Point launch = fromRegion.pointAt(targetX);
        int launchFoothold = fromRegion.segmentAt(launch.x, launch.y).footholdId;
        boolean direct = canWalkStraightToLaunch(map, graph, edge, botPos, standing, targetX, launchFoothold,
                entry.movementProfile);
        entry.navDirectJumpApproach = new DirectJumpApproach(edge, targetX, dir, standing.getId(), botPos.x, direct);
        return direct ? launch : waypoint;
    }

    record DirectJumpApproach(BotNavigationGraph.Edge edge, int launchX, int dir, int fromFoothold,
                              int fromX, boolean direct) {}

    static boolean canWalkStraightToLaunch(MapleMap map, BotNavigationGraph graph, BotNavigationGraph.Edge edge,
                                            Point feet, Foothold standing, int launchX, int launchFoothold,
                                            BotMovementProfile profile) {
        int dir = Integer.compare(launchX, feet.x);
        int tolerance = BotPhysicsEngine.walkStep(map, profile);
        boolean slippery = BotPhysicsEngine.slipperyGround(map) && !profile.snowShoes();
        var travel = BotPhysicsEngine.initialGroundTravelState(feet);
        for (int stationary = 0; dir != 0 && Integer.compare(launchX, feet.x) == dir;) {
            var step = BotPhysicsEngine.simulateGroundMotion(map, feet, standing, dir, travel, profile);
            if (step.lostGround()) return false;
            int advance = Integer.compare(step.point().x, feet.x);
            if (advance == -dir) return false;
            stationary = advance == 0 ? stationary + 1 : 0;
            if (stationary == 8) return false;
            feet = step.point();
            standing = step.foothold();
            if (standing == null || graph.regionIdByFootholdId.getOrDefault(standing.getId(), -1) != edge.fromRegionId) {
                return false;
            }
            if (Math.abs(feet.x - launchX) <= tolerance && standing.getId() == launchFoothold
                    && canExecuteJumpFromCurrentPosition(graph, map, feet, edge)) return true;
            travel = slippery ? step.state()
                    : new BotPhysicsEngine.GroundTravelState(feet.x, step.state().hspeed(), step.state().carryMs());
        }
        return false;
    }

    static Point selectClimbWaypoint(BotMovementState entry, Point botPos, BotNavigationGraph.Edge edge) {
        BotNavigationGraph graph = resolveActiveGraph(entry.bot.getMap(), entry.movementProfile);
        return selectClimbWaypoint(graph, entry, botPos, edge);
    }

    static Point selectClimbWaypoint(BotNavigationGraph graph, BotMovementState entry, Point botPos, BotNavigationGraph.Edge edge) {
        if (entry.inAir) {
            return new Point(edge.endPoint);
        }
        if (entry.climbing && edge.launchStepX != 0) {
            // Jump-off and rope-to-rope exits: only hold position when the exit can execute
            // immediately; otherwise keep steering toward the authored launch anchor.
            // Graphgen and physics both treat edge.startPoint as the required on-rope launch Y;
            // steering toward edge.endPoint here would be a runtime-only model mismatch because
            // a climbing bot cannot physically approach the off-rope landing point.
            if (graph != null && canExecuteClimbExitFromCurrentPosition(graph, entry.bot.getMap(), botPos, edge)) {
                return new Point(botPos);
            }
            return new Point(edge.startPoint);
        }
        if (entry.climbing) {
            // launchStepX==0: keep holding climb direction on the rope and let physics dismount
            // the bot at the boundary. The on-rope steering target should stay on the rope X;
            // trying to snap to an off-rope landing point is a runtime-only constraint and can
            // re-clamp the bot back onto the rope top/bottom.
            int ropeX = entry.climbRope != null ? entry.climbRope.x() : edge.startPoint.x;
            return new Point(ropeX, edge.endPoint.y);
        }
        if (edge.launchStepX != 0 && edge.launchMaxX > edge.launchMinX) {
            // Grounded rope-jump entry: the gate accepts the whole launch window, so steer
            // to the nearest in-window x (inset), not the authored startPoint pixel.
            return new Point(steerXWithinLaunchWindow(edge, botPos.x), edge.startPoint.y);
        }
        return new Point(edge.startPoint);
    }

    /* Nearest in-window steering x, inset from the window boundary (center when narrow). */
    static int steerXWithinLaunchWindow(BotNavigationGraph.Edge edge, int botX) {
        int inset = Math.min((edge.launchMaxX - edge.launchMinX) / 2, LAUNCH_WINDOW_STEER_INSET_PX);
        return Math.clamp(botX, edge.launchMinX + inset, edge.launchMaxX - inset);
    }

    private static BotNavigationGraph resolveActiveGraph(MapleMap map, BotMovementProfile movementProfile) {
        return BotNavigationGraphProvider.peekBestGraph(map, movementProfile);
    }

    static Point selectDropWaypoint(BotMovementState entry,
                                    BotNavigationGraph graph,
                                    Point botPos,
                                    BotNavigationGraph.Edge edge) {
        if (entry.inAir) {
            return new Point(edge.endPoint);
        }
        if (edge.launchStepX == 0) {
            BotNavigationGraph.Region fromRegion = graph != null ? graph.getRegion(edge.fromRegionId) : null;
            if (fromRegion == null || fromRegion.isRopeRegion) {
                return new Point(edge.startPoint);
            }
            var tread = fromRegion.segmentByFootholdId(edge.downJumpSourceId);
            Foothold contact = tread == null ? null : BotPhysicsEngine.standingFoothold(entry, botPos);
            boolean onSource = tread == null || contact != null && contact.getId() == tread.footholdId;
            int targetX = edge.containsLaunchX(botPos.x) && onSource
                    ? botPos.x : steerXWithinLaunchWindow(edge, botPos.x);
            return tread == null ? fromRegion.pointAt(targetX) : fromRegion.jumpApproach(botPos, targetX, tread);
        }

        BotNavigationGraph.Region fromRegion = graph.getRegion(edge.fromRegionId);
        if (fromRegion == null || fromRegion.isRopeRegion) return new Point(edge.endPoint);
        // Aim beyond the lip, even when a wall puts the landing back behind it. Use a fixed
        // waypoint so the progress watchdog sees the approach, instead of resetting every tick.
        int walkOffX = edge.launchStepX > 0 ? Math.max(edge.endPoint.x, fromRegion.maxX + edge.launchStepX)
                : Math.min(edge.endPoint.x, fromRegion.minX + edge.launchStepX);
        Point walkOff = new Point(walkOffX, edge.endPoint.y);
        if (hasReachedDirectionalDropRunway(botPos, edge)) return walkOff;

        BotPhysicsEngine.WalkOffLanding liveOutcome = BotPhysicsEngine.simulateWalkOffLanding(
                entry.bot.getMap(), botPos, Integer.signum(edge.launchStepX),
                new BotPhysicsEngine.GroundTravelState(entry.physX, entry.hspeed, entry.groundPhysicsCarryMs),
                entry.movementProfile);
        if (matchesDirectionalDrop(edge, graph, liveOutcome)) {
            // Like rope top step-offs, once the continuous-control exit is naturally executable
            // we stop targeting an intermediate anchor and just keep feeding the authored
            // direction until physics performs the dismount.
            return walkOff;
        }
        return fromRegion.jumpApproach(botPos, edge.startPoint.x);
    }

    private static boolean hasReachedDirectionalDropRunway(Point botPos, BotNavigationGraph.Edge edge) {
        if (botPos == null || edge == null || edge.launchStepX == 0) {
            return false;
        }

        int direction = Integer.signum(edge.launchStepX);
        return direction > 0
                ? botPos.x >= edge.startPoint.x
                : botPos.x <= edge.startPoint.x;
    }

    private static boolean matchesDirectionalDrop(BotNavigationGraph.Edge edge,
                                                  BotNavigationGraph graph,
                                                  BotPhysicsEngine.WalkOffLanding outcome) {
        if (outcome == null || outcome.landing() == null) {
            return false;
        }
        Foothold landingFoothold = outcome.landing().foothold();
        if (landingFoothold == null) {
            return false;
        }
        if (graph.regionIdByFootholdId.getOrDefault(landingFoothold.getId(), -1) != edge.toRegionId) {
            return false;
        }
        int xTolerance = Math.max(6, Math.abs(edge.launchStepX) + 2);
        int yTolerance = BotMovementManager.cfg.JUMP_Y_THRESH * 2;
        return Math.abs(outcome.landing().point().x - edge.endPoint.x) <= xTolerance
                && Math.abs(outcome.landing().point().y - edge.endPoint.y) <= yTolerance;
    }

    /** Try another route before taking a wrong walk-off or rescue-hopping off a jump window. */
    static boolean rerouteFailedGroundEdge(BotMovementState entry, Foothold footing,
                                           BotPhysicsEngine.JumpLanding landing) {
        var edge = entry.navEdge;
        var graph = entry.navGraph;
        Point goal = entry.navPathTargetPos;
        if (entry.moveTarget == null || edge == null || graph == null || goal == null || footing == null
                || (edge.type != BotNavigationGraph.EdgeType.JUMP
                    && (edge.type != BotNavigationGraph.EdgeType.DROP || edge.launchStepX == 0))
                || graph.regionIdByFootholdId.getOrDefault(footing.getId(), -1) != edge.fromRegionId
                || landingRegionId(graph, landing) == edge.toRegionId) {
            return false;
        }
        if (entry.navRejectedEdges == null) {
            entry.navRejectedEdges = new HashSet<>();
            entry.navRejectedGoal = entry.moveTarget;
        }
        entry.navRejectedEdges.add(edge);
        int goalRegion = entry.navTargetRegionId;
        var alternate = findNextEdge(graph, entry, edge.fromRegionId, goalRegion, goal);
        if (alternate == null) {
            entry.navRejectedEdges.remove(edge);
            if (entry.navRejectedEdges.isEmpty()) {
                entry.navRejectedEdges = null;
                entry.navRejectedGoal = null;
            }
            return false;
        }
        clearNavigation(entry);
        entry.navEdge = alternate;
        entry.navTargetRegionId = goalRegion;
        entry.navPathTargetPos = goal;
        entry.stuckMs = 0;
        entry.stuckCheckX = Integer.MIN_VALUE;
        return true;
    }

    private static BotNavigationGraph.Edge findNextEdge(BotNavigationGraph graph,
                                                        BotMovementState entry,
                                                        int startRegionId,
                                                        int targetRegionId,
                                                        Point targetPos) {
        List<BotNavigationGraph.Edge> path =
                findPath(graph, entry.bot, startRegionId, targetRegionId, targetPos, entry.navRejectedEdges);
        if (path == null || path.isEmpty()) {
            return null;
        }
        return collapseLeadingWalkEdges(path);
    }

    static List<BotNavigationGraph.Edge> findPath(BotNavigationGraph graph,
                                                  Character bot,
                                                  int startRegionId,
                                                  int targetRegionId,
                                                  Point targetPos) {
        return findPath(graph, bot, startRegionId, targetRegionId, targetPos, null);
    }

    private static List<BotNavigationGraph.Edge> findPath(BotNavigationGraph graph, Character bot,
                                                          int startRegionId, int targetRegionId, Point targetPos,
                                                          Set<BotNavigationGraph.Edge> rejectedEdges) {
        // The bot knows its own move set; a class-neutral graph does not. Route it around blinks
        // it cannot cast instead of planning them and having the executor refuse each one.
        return runSearch(graph, bot.getMap(), bot.getPosition(), startRegionId, targetRegionId,
                targetPos, null, useAdmissibleHeuristic, true, routeSeed(bot),
                BotMovementCapabilities.of(bot), rejectedEdges).path();
    }

    static List<BotNavigationGraph.Edge> findPath(BotNavigationGraph graph,
                                                  MapleMap map,
                                                  Point startPos,
                                                  int startRegionId,
                                                  int targetRegionId,
                                                  Point targetPos) {
        return findPath(graph, map, startPos, startRegionId, targetRegionId, targetPos, BotMovementCapabilities.TELEPORT_ONLY);
    }

    /** As above for a body whose move set is known: {@code canBlink=false} excludes blinks. */
    static List<BotNavigationGraph.Edge> findPath(BotNavigationGraph graph,
                                                  MapleMap map,
                                                  Point startPos,
                                                  int startRegionId,
                                                  int targetRegionId,
                                                  Point targetPos,
                                                  boolean canBlink) {
        return findPath(graph, map, startPos, startRegionId, targetRegionId, targetPos,
                canBlink ? BotMovementCapabilities.TELEPORT_ONLY : BotMovementCapabilities.NONE);
    }

    static List<BotNavigationGraph.Edge> findPath(BotNavigationGraph graph, MapleMap map, Point startPos,
                                                 int startRegionId, int targetRegionId, Point targetPos,
                                                 BotMovementCapabilities capabilities) {
        return runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos,
                null, useAdmissibleHeuristic, true, 0L, capabilities).path();
    }

    static SearchOutcome findCoarsePath(BotNavigationGraph graph, MapleMap map, Point startPos,
                                        int startRegionId, int targetRegionId, Point targetPos,
                                        BotMovementCapabilities capabilities) {
        boolean exact = useAdmissibleHeuristic;
        int[] costs = exact ? NO_CROSS_REGION_COSTS : null;
        int regionCount = graph.regions.size();
        // Within one region the direct walk already gives a bound on the first expansion.
        if (exact && startRegionId != targetRegionId
                && startRegionId > 0 && startRegionId <= regionCount
                && targetRegionId > 0 && targetRegionId <= regionCount) {
            costs = graph.coarseCostsTo(targetRegionId, capabilities.teleport());
            if (costs[startRegionId] == Integer.MAX_VALUE) {
                return UNREACHABLE;
            }
        }
        return runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos,
                "coarse-move", exact, true, 0L, capabilities, null, costs);
    }

    static List<BotNavigationGraph.Edge> findPathForTargetScore(BotNavigationGraph graph,
                                                                MapleMap map,
                                                                Point startPos,
                                                                int startRegionId,
                                                                int targetRegionId,
                                                                Point targetPos) {
        return findPath(graph, map, startPos, startRegionId, targetRegionId, targetPos, "target-score");
    }

    /*
     * Production pathfinding heuristic toggle. When true (default) the search runs the
     * admissible h=0 (Dijkstra) variant: optimal-cost paths, no portal-skipping. Flip to
     * false to restore the legacy dx/walk-speed heuristic (faster per search, but on
     * Kerning City ~19% of cross-region paths were non-optimal and ~7% walked past a usable
     * portal — see BotNavigationProbe --measure). The legacy .heuristic and the
     * .runSearch zeroHeuristic branch are both retained; this is the single knob.
     */
    static boolean useAdmissibleHeuristic = true;

    private static List<BotNavigationGraph.Edge> findPath(BotNavigationGraph graph,
                                                          MapleMap map,
                                                          Point startPos,
                                                          int startRegionId,
                                                          int targetRegionId,
                                                          Point targetPos,
                                                          String pathfindCaller) {
        return findPath(graph, map, startPos, startRegionId, targetRegionId, targetPos, pathfindCaller, 0L);
    }

    private static List<BotNavigationGraph.Edge> findPath(BotNavigationGraph graph,
                                                          MapleMap map,
                                                          Point startPos,
                                                          int startRegionId,
                                                          int targetRegionId,
                                                          Point targetPos,
                                                          String pathfindCaller,
                                                          long routeSeed) {
        return runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos,
                pathfindCaller, useAdmissibleHeuristic, true, routeSeed).path();
    }

    /*
     * Core region-graph A* search. With zeroHeuristic=true it runs an admissible h=0
     * search (degenerates to Dijkstra) that always returns the optimal-cost path; the default
     * dx-based heuristic can over-estimate across zero-cost PORTAL edges (and faster-than-walk
     * jumps) and return a longer route. instrument=false skips slow-path logging and the
     * perf record so measurement callers can run the search twice cheaply.
     */
    static SearchOutcome runSearch(BotNavigationGraph graph,
                                   MapleMap map,
                                   Point startPos,
                                   int startRegionId,
                                   int targetRegionId,
                                   Point targetPos,
                                   String pathfindCaller,
                                   boolean zeroHeuristic,
                                   boolean instrument,
                                   long routeSeed) {
        return runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos,
                pathfindCaller, zeroHeuristic, instrument, routeSeed, true);
    }

    /*
     * As above, honouring THIS body's move set: {@code canBlink=false} makes TELEPORT edges
     * unplannable. The graph itself is class-neutral (one map = one bake shared by every body -
     * see BotNavigationGraphProvider.addTeleportEdges), so the class filter has to live here.
     */
    static SearchOutcome runSearch(BotNavigationGraph graph,
                                   MapleMap map,
                                   Point startPos,
                                   int startRegionId,
                                   int targetRegionId,
                                   Point targetPos,
                                   String pathfindCaller,
                                   boolean zeroHeuristic,
                                   boolean instrument,
                                   long routeSeed,
                                   boolean canBlink) {
        return runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos, pathfindCaller,
                zeroHeuristic, instrument, routeSeed,
                canBlink ? BotMovementCapabilities.TELEPORT_ONLY : BotMovementCapabilities.NONE);
    }

    private static SearchOutcome runSearch(BotNavigationGraph graph, MapleMap map, Point startPos,
                                           int startRegionId, int targetRegionId, Point targetPos,
                                           String pathfindCaller, boolean zeroHeuristic, boolean instrument,
                                           long routeSeed, BotMovementCapabilities capabilities) {
        return runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos, pathfindCaller,
                zeroHeuristic, instrument, routeSeed, capabilities, null);
    }

    private static SearchOutcome runSearch(BotNavigationGraph graph, MapleMap map, Point startPos,
                                           int startRegionId, int targetRegionId, Point targetPos,
                                           String pathfindCaller, boolean zeroHeuristic, boolean instrument,
                                           long routeSeed, BotMovementCapabilities capabilities,
                                           Set<BotNavigationGraph.Edge> rejectedEdges) {
        return runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos, pathfindCaller,
                zeroHeuristic, instrument, routeSeed, capabilities, rejectedEdges, null);
    }

    private static SearchOutcome runSearch(BotNavigationGraph graph, MapleMap map, Point startPos,
                                           int startRegionId, int targetRegionId, Point targetPos,
                                           String pathfindCaller, boolean zeroHeuristic, boolean instrument,
                                           long routeSeed, BotMovementCapabilities capabilities,
                                           Set<BotNavigationGraph.Edge> rejectedEdges, int[] coarseCosts) {
        if (coarseCosts == null || coarseCosts.length == 0) {
            int[] cached = startRegionId > 0 && startRegionId <= graph.regions.size()
                    ? graph.cachedCoarseCostsTo(targetRegionId, capabilities.teleport()) : null;
            if (cached != null && cached[startRegionId] == Integer.MAX_VALUE) return UNREACHABLE;
            if (startRegionId == targetRegionId) {
                int directCost = directCostIfNoShortcut(graph, startRegionId, startPos, targetPos,
                        capabilities.teleport(), cached);
                if (directCost >= 0) {
                    return new SearchOutcome(List.of(), directCost, 0, false);
                }
            }
        }
        long startedAt = System.nanoTime();
        PathfindProfile profile = null;
        // routeSeed != 0 (per-bot) diversifies routes so 100 bots don't stack on one optimal
        // path, and switches the search from h=0 Dijkstra (full-graph scan) to a per-bot
        // weighted A* that prunes. Seed 0 = exact legacy behavior (probes/calibration/non-bot).
        boolean randomized = routeSeed != 0;
        double epsilon = randomized ? 1.0 + hashFrac(routeSeed, EPSILON_SALT) * EPSILON_SPAN : 0.0;
        boolean bounded = coarseCosts != null;
        boolean crossRegionBounds = bounded && coarseCosts.length != 0;
        // currentThread() returns the virtual thread itself on a virtual-thread call, never its carrier.
        SearchWorker worker = Thread.currentThread() instanceof SearchWorker movementWorker ? movementWorker : null;
        SearchWorkspace workspace = worker == null ? new SearchWorkspace(false) : worker.acquireWorkspace();
        try {
            SearchQueue open = workspace.open;
            SearchStates states = workspace.states;
            SearchTravelCosts travel = workspace.travelCosts;
            workspace.prepare(graph);
            SearchState startState = states.stateAt(startRegionId, startPos.x, startPos.y, false);
            startState.cost = 0;
            SearchState bestGoalState = null;
            int bestGoalCost = Integer.MAX_VALUE;
            int expandedNodes = 0;
            int staleNodes = 0;
            int edgeChecks = 0;
            int usableEdges = 0;
            int relaxations = 0;
            int openPeak = 1;

            int startScore = crossRegionBounds ? coarseCosts[startRegionId]
                    : hValue(travel, startState.x, targetPos, zeroHeuristic, randomized, epsilon);
            open.add(startState, 0, startScore);

            while (open.size != 0) {
                SearchState state = open.states[0];
                int currentCost = open.costs[0];
                int currentScore = open.scores[0];
                if (bestGoalState != null && currentScore >= bestGoalCost) {
                    break;
                }
                open.removeFirst();
                // Keep the cost and score snapshots in the queue. A better route changes the
                // state's best cost, not the ordering of entries already in the heap.
                if (currentCost != state.cost) {
                    staleNodes++;
                    continue;
                }
                expandedNodes++;

                SearchRegion region = workspace.expand(graph, state.regionId);
                boolean onRope = region.onRope;
                if (state.regionId == targetRegionId) {
                    int goalCost = currentCost + travel.withinRegion(onRope, state, targetPos.x, targetPos.y);
                    if (goalCost < bestGoalCost) {
                        bestGoalCost = goalCost;
                        bestGoalState = state;
                    }
                }

                // The graph stores outgoing edges in ArrayLists; visit them in their original order.
                List<BotNavigationGraph.Edge> outgoing = region.outgoing;
                SearchState[] arrivals = region.arrivals;
                boolean hasPortal = region.hasPortal;
                int goalBudget = bestGoalCost - currentCost;
                for (int i = 0, n = outgoing.size(); i < n; i++) {
                    BotNavigationGraph.Edge edge = outgoing.get(i);
                    edgeChecks++;
                    if (rejectedEdges != null && rejectedEdges.contains(edge)) continue;
                    SearchState nextState = arrivals[i];
                    if (nextState == SearchRegion.BLOCKED) continue;
                    int remaining = crossRegionBounds ? coarseCosts[edge.toRegionId] : 0;
                    int stepBudget = goalBudget - remaining;
                    boolean isPortal = edge.type == BotNavigationGraph.EdgeType.PORTAL;
                    boolean straightDrop = edge.type == BotNavigationGraph.EdgeType.DROP && edge.launchStepX == 0;
                    if (bounded) {
                        int edgeMinimum = isPortal ? 0 : edge.cost;
                        // Within a region the heuristic is constant, so later expansions there
                        // cannot arrive earlier. A fixed landing already reached this cheaply
                        // will never improve; a straight drop can still reach a new column.
                        if (edgeMinimum >= stepBudget
                                || (nextState != null && !straightDrop
                                && edgeMinimum >= nextState.cost - currentCost)) {
                            arrivals[i] = SearchRegion.BLOCKED;
                            continue;
                        }
                    }
                    if ((isPortal || nextState == null)
                            && !isEdgeUsable(graph, map, edge, capabilities, workspace)) {
                        if (!isPortal) arrivals[i] = SearchRegion.BLOCKED;
                        continue;
                    }
                    usableEdges++;
                    // Approach and jitter only add cost. A fixed landing already reached more
                    // cheaply needs no pricing here. A* may expand a cheaper approach later,
                    // so leave this edge available for the next state in the region.
                    if (!bounded && nextState != null && !straightDrop && !isPortal
                            && edge.cost >= nextState.cost - currentCost) continue;

                    // Portals are free on their own (edge.cost == 0). Charge PORTAL_USE_COOLDOWN_MS
                    // only when the bot enters a portal *through the exit* of the one it just took —
                    // i.e. it landed on a portal and immediately re-enters without walking. A
                    // viaPortal state's point IS the previous portal's exit, so this is exactly when
                    // that exit coincides with this portal's entry. That covers the "return to old
                    // position" round-trip and co-located A>B>C hops, but NOT A>B>walk>C>D (the bot
                    // walked off the exit first, so the entry points differ and it stays free).
                    boolean enteredThroughExit = isPortal && state.viaPortal
                            && state.x == edge.startPoint.x && state.y == edge.startPoint.y;
                    int edgeCost = enteredThroughExit ? (int) PORTAL_USE_COOLDOWN_MS : edge.cost;
                    // A straight DROP (launchStepX==0) falls in place: it executes from the nearest
                    // in-window x to the bot (selectDropWaypoint) and lands at that same x, NOT from/at
                    // the authored window-midpoint start/end points. Cost the approach to that nearest
                    // in-window x AND land the next state there, so A* matches execution across the whole
                    // window. Otherwise a wide drop window inflates BOTH the approach (to the midpoint
                    // startPoint) and the downstream goal-walk (from the midpoint landing), which can
                    // lose a strictly-cheaper direct drop to a rope detour. Scoped to DROP+stepX==0
                    // only: directional drops and JUMPs keep their authored start/end geometry.
                    int approachX = straightDrop ? edge.nearestLaunchX(state.x) : edge.startPoint.x;
                    int landingX = straightDrop ? approachX : edge.endPoint.x;
                    int stepCost = travel.withinRegion(onRope, state, approachX, edge.startPoint.y) + edgeCost;
                    if (randomized) {
                        // On a portal's floor, price the approach consistently across all exits.
                        // Otherwise a round trip can make the very same walk appear cheaper.
                        int jitterBase = hasPortal ? edgeCost : stepCost;
                        stepCost += (int) Math.round(jitterBase * JITTER_FRAC * hashFrac(routeSeed, edgeKey(edge)));
                    }
                    if (bounded && stepCost >= stepBudget) continue;
                    int tentativeCost = currentCost + stepCost;
                    if (tentativeCost == Integer.MAX_VALUE) continue;
                    int landingY = edge.endPoint.y;
                    // A straight drop can reach a different column from another arrival in this region.
                    if (nextState == null || nextState.x != landingX || nextState.y != landingY) {
                        nextState = states.stateAt(edge.toRegionId, landingX, landingY, isPortal);
                        arrivals[i] = nextState;
                    }
                    if (tentativeCost >= nextState.cost) {
                        continue;
                    }

                    nextState.cost = tentativeCost;
                    nextState.previous = state;
                    nextState.incoming = edge;
                    relaxations++;
                    int fScore = tentativeCost + (bounded ? remaining
                            : hValue(travel, edge.endPoint.x, targetPos, zeroHeuristic, randomized, epsilon));
                    open.add(nextState, tentativeCost, fScore);
                    openPeak = Math.max(openPeak, open.size);
                }
            }

            List<BotNavigationGraph.Edge> path = reconstructPath(startState, bestGoalState);
            profile = new PathfindProfile(
                    System.nanoTime() - startedAt,
                    expandedNodes,
                    staleNodes,
                    edgeChecks,
                    usableEdges,
                    relaxations,
                    openPeak,
                    bestGoalCost,
                    path == null ? 0 : path.size());
            boolean usesPortal = false;
            if (path != null) {
                for (BotNavigationGraph.Edge edge : path) {
                    if (edge.type == BotNavigationGraph.EdgeType.PORTAL) {
                        usesPortal = true;
                        break;
                    }
                }
            }
            return new SearchOutcome(path, bestGoalCost, expandedNodes, usesPortal);
        } finally {
            if (worker != null) worker.releaseWorkspace(workspace);
            if (instrument) {
                if (profile == null) {
                    profile = new PathfindProfile(
                            System.nanoTime() - startedAt,
                            0,
                            0,
                            0,
                            0,
                            0,
                            0,
                            Integer.MAX_VALUE,
                            0);
                }
                logSlowPathfind(graph, map, startPos, startRegionId, targetRegionId, targetPos, pathfindCaller, profile);
                BotPerformanceMonitor.recordPathfind(pathfindCaller, System.nanoTime() - startedAt);
            }
        }
    }

    // A detour has to pay for its first edge and a return to this region. If the lower bound
    // cannot beat walking, the start state is the cheapest goal. Being on one region never
    // rules out a shortcut: a zero-cost portal can even land on a different point of it.
    private static int directCostIfNoShortcut(BotNavigationGraph graph, int regionId, Point start,
                                              Point target, boolean canBlink, int[] returnCosts) {
        var region = graph.getRegion(regionId);
        boolean onRope = region != null && region.isRopeRegion;
        double speed = onRope ? Math.max(1, BotMovementManager.cfg.CLIMB_SPEED_PXS)
                : Math.max(1.0, graph.movementProfile.walkVelocityPxs());
        int distance = onRope ? Math.abs(target.y - start.y) : Math.abs(target.x - start.x);
        int directCost = SearchTravelCosts.travelMillis(distance, speed);
        List<BotNavigationGraph.Edge> edges = graph.getOutgoing(regionId);
        for (int i = 0, n = edges.size(); i < n; i++) {
            var edge = edges.get(i);
            if (edge.type == BotNavigationGraph.EdgeType.TELEPORT && !canBlink) continue;
            int budget = directCost - edge.cost;
            if (returnCosts != null) budget -= returnCosts[edge.toRegionId];
            if (budget <= 0) continue;
            int launchX = edge.type == BotNavigationGraph.EdgeType.DROP && edge.launchStepX == 0
                    ? edge.nearestLaunchX(start.x) : edge.startPoint.x;
            int approach = onRope ? Math.abs(edge.startPoint.y - start.y) : Math.abs(launchX - start.x);
            if (SearchTravelCosts.travelMillis(approach, speed) < budget) return -1;
        }
        return directCost;
    }

    /* Result of a single .runSearch call. */
    record SearchOutcome(List<BotNavigationGraph.Edge> path, int cost, int expandedNodes, boolean usesPortal) {
    }

    /* Side-by-side comparison of the production heuristic vs the admissible (h=0) optimal search. */
    record PathOptimality(int currentCost, int optimalCost, boolean currentUsesPortal,
                          boolean optimalUsesPortal, int currentExpanded, int optimalExpanded) {
        boolean reachable() {
            return currentCost != Integer.MAX_VALUE && optimalCost != Integer.MAX_VALUE;
        }

        boolean suboptimal() {
            return reachable() && currentCost > optimalCost;
        }

        int costDelta() {
            return reachable() ? currentCost - optimalCost : 0;
        }

        /* True when the heuristic walked a longer route while the optimal path took a portal. */
        boolean portalSkipped() {
            return suboptimal() && optimalUsesPortal && !currentUsesPortal;
        }
    }

    /*
     * Measurement helper: runs the same start/target search with the production heuristic and with
     * the admissible h=0 heuristic, returning both costs so callers can quantify how often (and by
     * how much) the current heuristic returns a non-optimal path. Not used on any production path.
     */
    static PathOptimality measureOptimality(BotNavigationGraph graph,
                                            MapleMap map,
                                            Point startPos,
                                            int startRegionId,
                                            int targetRegionId,
                                            Point targetPos) {
        SearchOutcome current = runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos,
                "measure", false, false, 0L);
        SearchOutcome optimal = runSearch(graph, map, startPos, startRegionId, targetRegionId, targetPos,
                "measure", true, false, 0L);
        return new PathOptimality(current.cost(), optimal.cost(), current.usesPortal(),
                optimal.usesPortal(), current.expandedNodes(), optimal.expandedNodes());
    }

    private static void logSlowPathfind(BotNavigationGraph graph,
                                        MapleMap map,
                                        Point startPos,
                                        int startRegionId,
                                        int targetRegionId,
                                        Point targetPos,
                                        String pathfindCaller,
                                        PathfindProfile profile) {
        if (profile.elapsedNs() < SLOW_PATHFIND_WARN_NS) {
            return;
        }
        long now = MovementClock.nowMs();
        long next = slowPathfindNextWarnAtMs.get();
        if (now < next || !slowPathfindNextWarnAtMs.compareAndSet(next, now + SLOW_PATHFIND_WARN_COOLDOWN_MS)) {
            slowPathfindSuppressed.incrementAndGet();
            return;
        }
        int suppressed = slowPathfindSuppressed.getAndSet(0);
        int regionCount = graph != null && graph.regions != null ? graph.regions.size() : -1;
        int outgoingFromStart = graph != null ? graph.getOutgoing(startRegionId).size() : -1;
        String caller = pathfindCaller == null || pathfindCaller.isBlank() ? "default" : pathfindCaller;
        int bestGoalCost = profile.bestGoalCost() == Integer.MAX_VALUE ? -1 : profile.bestGoalCost();
        log.warn(
                "Slow bot pathfind (suppressedSinceLast=" + suppressed
                        + "): caller={} took {} ms map={} startRegion={} targetRegion={} regions={} startOut={} startPos=({}, {}) targetPos=({}, {}) expanded={} stale={} edgeChecks={} usableEdges={} relaxations={} openPeak={} bestGoalCost={} resultEdges={}",
                caller,
                String.format("%.1f", profile.elapsedNs() / 1_000_000.0),
                map != null ? map.getId() : -1,
                startRegionId,
                targetRegionId,
                regionCount,
                outgoingFromStart,
                startPos != null ? startPos.x : -1,
                startPos != null ? startPos.y : -1,
                targetPos != null ? targetPos.x : -1,
                targetPos != null ? targetPos.y : -1,
                profile.expandedNodes(),
                profile.staleNodes(),
                profile.edgeChecks(),
                profile.usableEdges(),
                profile.relaxations(),
                profile.openPeak(),
                bestGoalCost,
                profile.resultEdges());
    }

    private static List<BotNavigationGraph.Edge> reconstructPath(SearchState startState, SearchState goalState) {
        if (goalState == null) {
            return null; // no goal reached at all: UNREACHABLE, distinct from "same region, walk"
        }
        if (goalState == startState) {
            // The goal state is the start state itself (a same-region goal): an empty path.
            return List.of();
        }

        List<BotNavigationGraph.Edge> path = new ArrayList<>();
        for (SearchState cursor = goalState; cursor != startState; cursor = cursor.previous) {
            path.add(cursor.incoming);
        }
        Collections.reverse(path);
        return path;
    }

    static BotNavigationGraph.Edge collapseLeadingWalkEdges(List<BotNavigationGraph.Edge> path) {
        BotNavigationGraph.Edge first = path.get(0);
        if (first.type != BotNavigationGraph.EdgeType.WALK) {
            return first;
        }

        if (!isNoMovementWalk(first.startPoint, first.endPoint)) {
            return first;
        }

        int totalCost = 0;
        int walkCount = 0;
        while (walkCount < path.size()) {
            BotNavigationGraph.Edge edge = path.get(walkCount);
            if (edge.type != BotNavigationGraph.EdgeType.WALK
                    || !isNoMovementWalk(edge.startPoint, edge.endPoint)) {
                break;
            }
            totalCost += edge.cost;
            walkCount++;
        }

        if (walkCount >= path.size()) {
            return null;
        }

        BotNavigationGraph.Edge next = path.get(walkCount);
        return new BotNavigationGraph.Edge(first.fromRegionId, next.toRegionId, next.type,
                next.startPoint, next.endPoint, next.launchMinX, next.launchMaxX, next.launchValidMinX, next.launchValidMaxX,
                next.launchStepX, next.portalId, next.ropeX, next.ropeTopY, next.ropeBottomY, totalCost + next.cost,
                next.downJumpSourceId, next.requiresExtendedDownJump, next.brakeInAir, next.flashJump);
    }

    private static boolean isEdgeUsable(BotNavigationGraph graph, Character bot, BotNavigationGraph.Edge edge) {
        return isEdgeUsable(graph, bot.getMap(), edge, BotMovementCapabilities.of(bot));
    }

    private static boolean sameEdge(BotNavigationGraph.Edge left, BotNavigationGraph.Edge right) {
        return left == right || (left != null
                && right != null
                && left.fromRegionId == right.fromRegionId
                && left.toRegionId == right.toRegionId
                && left.type == right.type
                && left.launchMinX == right.launchMinX
                && left.launchMaxX == right.launchMaxX
                && left.launchStepX == right.launchStepX
                && left.brakeInAir == right.brakeInAir
                && left.flashJump == right.flashJump
                && left.portalId == right.portalId
                && left.ropeX == right.ropeX
                && left.ropeTopY == right.ropeTopY
                && left.ropeBottomY == right.ropeBottomY
                && left.startPoint.equals(right.startPoint)
                && left.endPoint.equals(right.endPoint));
    }

    static boolean shouldRetainCommittedGroundEdge(BotNavigationGraph.Edge current,
                                                   BotNavigationGraph.Edge replacement) {
        if (current == null || replacement == null) {
            return false;
        }
        if (current.fromRegionId != replacement.fromRegionId
                || current.toRegionId != replacement.toRegionId) {
            return false;
        }
        // Equivalent first exits into the same downstream region can trade off a few pixels of
        // approach cost as the bot shuffles on the source platform. Replacing the committed edge
        // every AI tick creates oscillation loops like the John 2026-05-01 down-jump trace,
        // where nav flips between a straight DROP and a nearby JUMP before either can execute.
        return current.type != BotNavigationGraph.EdgeType.WALK
                && replacement.type != BotNavigationGraph.EdgeType.WALK;
    }

    static boolean isEdgeUsable(BotNavigationGraph graph, MapleMap map, BotNavigationGraph.Edge edge,
                                BotMovementCapabilities capabilities) {
        return isEdgeUsable(graph, map, edge, capabilities, null);
    }

    private static boolean isEdgeUsable(BotNavigationGraph graph, MapleMap map, BotNavigationGraph.Edge edge,
                                        BotMovementCapabilities capabilities, SearchWorkspace workspace) {
        return switch (edge.type) {
            case WALK, CLIMB -> true;
            case TELEPORT -> capabilities.teleport() && (edge.isDownwardTeleport()
                    ? GCMovementSkills.needsDownwardTeleportEdges(map)
                        && landingRegionIsLivable(graph, map, edge, capabilities)
                    : map == null || GCMovementSkills.mapAllowsTeleport(map));
            case JUMP, DROP -> {
                if (edge.flashJump && capabilities.flashJumpScale() < 1f) yield false;
                if (edge.type == BotNavigationGraph.EdgeType.DROP && edge.launchStepX == 0
                        && (map != null && !BotPhysicsEngine.mapAllowsDownJump(map)
                            || edge.requiresExtendedDownJump && !capabilities.extendedDownJump())) {
                    yield false;
                }
                // Launch positions may differ, but the landing safety check is per region.
                // Scope reuse to this search; portals below must still read live state.
                if (workspace == null) yield landingRegionIsLivable(graph, map, edge, capabilities);
                SearchRegion destination = workspace.regionAt(edge.toRegionId);
                if (destination.livable == null) {
                    destination.livable = landingRegionIsLivable(graph, map, edge, capabilities);
                }
                yield destination.livable;
            }
            case PORTAL -> {
                Portal portal = map.getPortal(edge.portalId);
                yield portal != null && portal.getPortalStatus();
            }
        };
    }

    private static boolean landingRegionIsLivable(BotNavigationGraph graph, MapleMap map,
                                                         BotNavigationGraph.Edge edge, BotMovementCapabilities capabilities) {
        // The graph is shared across classes. A landing that only a mage can exit is not a
        // landing for everyone else. The escape verdict is shared by the whole region.
        var destination = graph.getRegion(edge.toRegionId);
        if (destination == null || destination.isRopeRegion) return false;
        Foothold member = BotPhysicsEngine.footholdById(map, destination.segments.getFirst().footholdId);
        return DeadPitGuard.isLivableSurface(map, member, graph.movementProfile, capabilities);
    }

    private static boolean usePortal(Character bot, int portalId) {
        Portal portal = bot.getMap().getPortal(portalId);
        if (portal == null || !portal.getPortalStatus()) {
            return false;
        }

        int oldMapId = bot.getMapId();
        Point oldPos = bot.getPosition();
        // Bots are clientless (shared BotClient) — warp the bot Character directly, never
        // portal.enterPortal(client). See GCPortals.
        GCPortals.enter(bot, portal);
        return bot.getMapId() != oldMapId || !bot.getPosition().equals(oldPos);
    }

    private static boolean isReadyForPortal(MapleMap map, Point feet, BotNavigationGraph.Edge edge) {
        if (Math.abs(feet.x - edge.startPoint.x) > EDGE_READY_X_TOLERANCE
                || Math.abs(feet.y - edge.startPoint.y) > BotMovementManager.cfg.JUMP_Y_THRESH * 2) {
            return false;
        }
        Portal portal = map.getPortal(edge.portalId);
        return portal != null && GCPortals.withinEntryRange(portal.getPosition(), feet.x, feet.y);
    }

    static boolean canExecuteJumpFromCurrentPosition(BotNavigationGraph graph,
                                                     MapleMap map,
                                                     Point botPos,
                                                     BotNavigationGraph.Edge edge) {
        if (edge.type != BotNavigationGraph.EdgeType.JUMP) {
            return false;
        }
        if (!isWithinJumpLaunchWindow(graph, botPos, edge)) {
            return false;
        }
        return arcLaunchesFrom(botPos, graph, map, edge);
    }

    /*
     * The launch window only bounds WHERE the bot may take off — it does not promise the arc from an
     * arbitrary pixel inside the executor's ±walkStep phase actually CLEARS to the edge's target. On a
     * small ledge (Eos Tower's stacked mini-platforms) an arc from a pixel even one step outside the
     * validated span lands back on the source platform: the bot "jumps", comes down where it started,
     * walks back in, fires from the same spot, and paces forever — the reported "bounces in place at
     * the ledge and never makes the jump to the platform beside it", until the travel/grind watchdog
     * warps it away. Re-simulate the real flight from the bot's CURRENT pixel and require it to land
     * in the edge's target region — the same predicate the graph builder validated each launch pixel
     * with, so execution can only fire an arc that actually crosses.
     *
     * The window membership test keeps the executor's ±walkStep phase; this turns "inside the phase
     * band" into "inside the band AND the arc crosses". For a window wide enough to inset, the band
     * equals the validated span and this is redundant; for a window too thin to inset (collapsed to
     * one pixel) the band reaches past the validated span, and this is what stops the bounce.
     */
    private static boolean arcLaunchesFrom(Point botPos, BotNavigationGraph graph, MapleMap map,
                                           BotNavigationGraph.Edge edge) {
        if (graph == null || map == null || botPos == null) {
            return true; // no geometry to disagree with — never strand a bot on a missing map
        }
        return BotNavigationGraphProvider.jumpArcReachesTarget(
                map, botPos, edge, graph.regionIdByFootholdId, graph.movementProfile);
    }

    private static boolean canExecuteSelectedJumpFromCurrentPosition(BotNavigationGraph graph,
                                                                     BotMovementState entry,
                                                                     MapleMap map,
                                                                     Point botPos,
                                                                     BotNavigationGraph.Edge edge) {
        if (!canExecuteJumpFromCurrentPosition(graph, map, botPos, edge)) {
            return false;
        }
        // The arc from here is valid. Don't spend the escape window walking to a
        // random takeoff or deepening it while the spikes underfoot extend.
        if (entry.lastTrapCheckMs >= 0 && BotTrapAvoidance.unsafeToDelayLaunch(entry, botPos)) {
            entry.navJumpLaunchEdge = edge;
            entry.navJumpLaunchX = botPos.x;
            entry.navJumpLaunchDelaySteps = 0;
            return true;
        }
        int launchX = selectedJumpLaunchX(entry, graph, edge);
        int tolerance = BotPhysicsEngine.walkStep(map, entry.movementProfile);
        return Math.abs(botPos.x - launchX) <= tolerance;
    }

    private static boolean isReachableWithinRegion(BotNavigationGraph graph,
                                                   MapleMap map,
                                                   int regionId,
                                                   Point fromPos,
                                                   Point toPos) {
        BotNavigationGraph.Region region = graph.getRegion(regionId);
        if (region == null || fromPos == null || toPos == null) {
            return false;
        }
        if (region.isRopeRegion) {
            return fromPos.x == toPos.x;
        }

        int dir = Integer.compare(toPos.x, fromPos.x);
        Point previous = region.pointAt(fromPos.x);
        if (graph.findRegionId(map, previous) != regionId) {
            return false;
        }
        if (dir == 0) {
            return Math.abs(toPos.y - previous.y) <= BotMovementManager.cfg.JUMP_Y_THRESH;
        }

        for (int x = fromPos.x + dir; x != toPos.x + dir; x += dir) {
            Point current = region.pointAt(x);
            if (graph.findRegionId(map, current) != regionId) {
                return false;
            }
            if (!BotPhysicsEngine.isWalkableEndpointStep(Math.abs(current.x - previous.x), current.y - previous.y)) {
                return false;
            }
            previous = current;
        }
        return true;
    }

    static boolean isWithinJumpLaunchWindow(BotNavigationGraph graph,
                                            Point botPos,
                                            BotNavigationGraph.Edge edge) {
        if (botPos == null || edge.type != BotNavigationGraph.EdgeType.JUMP) {
            return false;
        }
        // Membership runs the SAME one-walk-step launch phase the executor fires within
        // (canExecuteSelectedJumpFromCurrentPosition tolerates |botX - launchX| <= walkStep, and the
        // graph builder insets the window by that same walk step, jumpLaunchMargin). A zero-tolerance
        // test instead rejects the bot one pixel short of the window: jump approaches run at stopDist 0
        // (the release-on-momentum rule is skipped for stopDist 0 — see updateStepX), so the bot
        // strides full walkStep steps straight across a window the inset collapsed to a single pixel
        // (insetJumpLaunchWindow), overshoots, the target flips behind it, it walks back, and it paces
        // left-right in front of the ledge forever without ever taking the jump.
        //
        // A window wide enough to inset accepts exactly [launchMinX - walkStep, launchMaxX + walkStep],
        // i.e. the pre-inset span the builder validated — the arc the builder validated is the arc the
        // executor flies. A window too thin to inset collapses to its centre (insetJumpLaunchWindow),
        // so its tolerance can reach a few px past that validated span; the alternative there is a
        // single-pixel window a walkStep-stepping bot can never hit, which strands it entirely.
        int tolerance = Math.max(1, BotPhysicsEngine.walkStep(null, graph.movementProfile));
        if (!edge.acceptsLaunchX(botPos.x, tolerance)) {
            return false;
        }

        BotNavigationGraph.Region fromRegion = graph.getRegion(edge.fromRegionId);
        if (fromRegion == null) {
            return false;
        }

        Point expectedLaunchPoint = fromRegion.pointAt(botPos.x);
        return Math.abs(botPos.y - expectedLaunchPoint.y) <= BotMovementManager.cfg.JUMP_Y_THRESH;
    }

    static boolean isWithinDropLaunchWindow(BotNavigationGraph graph,
                                            Point botPos,
                                            BotNavigationGraph.Edge edge) {
        if (botPos == null
                || edge.type != BotNavigationGraph.EdgeType.DROP
                || edge.launchStepX != 0
                || !edge.containsLaunchX(botPos.x)) {
            return false;
        }

        if (graph == null) {
            return Math.abs(botPos.y - edge.startPoint.y) <= BotMovementManager.cfg.JUMP_Y_THRESH;
        }

        BotNavigationGraph.Region fromRegion = graph.getRegion(edge.fromRegionId);
        if (fromRegion == null || fromRegion.isRopeRegion) {
            return false;
        }

        var tread = fromRegion.segmentByFootholdId(edge.downJumpSourceId);
        Point expectedLaunchPoint = tread == null ? fromRegion.pointAt(botPos.x) : tread.pointAt(botPos.x);
        return Math.abs(botPos.y - expectedLaunchPoint.y) <= BotMovementManager.cfg.JUMP_Y_THRESH;
    }

    private static int selectedJumpLaunchX(BotMovementState entry,
                                           BotNavigationGraph graph,
                                           BotNavigationGraph.Edge edge) {
        if (entry == null || graph == null || edge == null || edge.type != BotNavigationGraph.EdgeType.JUMP) {
            return edge != null ? edge.startPoint.x : 0;
        }
        BotNavigationGraph.Region fromRegion = graph.getRegion(edge.fromRegionId);
        if (fromRegion == null || fromRegion.isRopeRegion) {
            return edge.startPoint.x;
        }
        if (sameEdge(entry.navJumpLaunchEdge, edge)
                && entry.navJumpLaunchX >= edge.launchMinX
                && entry.navJumpLaunchX <= edge.launchMaxX) {
            return entry.navJumpLaunchX;
        }

        int minX = Math.max(edge.launchMinX, fromRegion.minX);
        int maxX = Math.min(edge.launchMaxX, fromRegion.maxX);
        // Ours (LPQ shelf loop): never select a launch pixel the builder's per-pixel validation
        // rejected. A collapsed window (validated span < 2 x walkStep) is the failure shape — its
        // stamped single pixel plus the executor's ±walkStep phase reaches rejected pixels, and the
        // arc from there lands two floors down (the chase fell and looped). Clamping the SELECTION
        // into the pre-inset validated span keeps every arc the executor can fly inside the span
        // the builder validated; the phase gate (acceptsLaunchX) clamps the FIRE position the same
        // way, so walk-in drift past the selection is also contained.
        if (edge.launchValidMinX != BotNavigationGraph.Edge.NO_VALID_SPAN
                || edge.launchValidMaxX != BotNavigationGraph.Edge.NO_VALID_SPAN) {
            minX = Math.max(minX, edge.launchValidMinX);
            maxX = Math.min(maxX, edge.launchValidMaxX);
        }
        if (minX > maxX) {
            minX = edge.launchMinX;
            maxX = edge.launchMaxX;
        }

        int width = Math.max(0, maxX - minX);
        int margin = Math.min(width / 2, Math.max(1, BotPhysicsEngine.walkStep(entry.bot.getMap(), entry.movementProfile) * 2));
        int randomMinX = minX + margin;
        int randomMaxX = maxX - margin;
        if (randomMinX > randomMaxX) {
            randomMinX = minX;
            randomMaxX = maxX;
        }

        int selectedX = randomMinX >= randomMaxX
                ? randomMinX
                : ThreadLocalRandom.current().nextInt(randomMinX, randomMaxX + 1);
        entry.navJumpLaunchEdge = edge;
        entry.navJumpLaunchX = selectedX;
        return selectedX;
    }

    // ponytail: route-diversification knobs — calibrated on map 10000 via BotRouteDiversityTest.
    // jitter spreads routes; epsilon trades diversity for a perf prune. At 0.55/0.15 the modal
    // corridor drops from 43% to ~28% of bots (12 distinct routes) for ~29% worst-case overhead.
    // Raising jitter further mostly buys overhead, not spread; lower epsilon = more spread, less prune.
    static double JITTER_FRAC = 0.55;    // per-edge cost perturbation 0..55%, stable per (bot, edge)
    static double EPSILON_SPAN = 0.15;   // weighted-A* heuristic inflation: epsilon in [1.0, 1.15) per bot
    private static final long EPSILON_SALT = 0xE95011L;

    /* Heuristic value: zeroSeed callers keep h=0/legacy; per-bot search uses an inflated (weighted) admissible h to prune. */
    private static int hValue(SearchTravelCosts travel, int fromX, Point targetPos,
                              boolean zeroHeuristic, boolean randomized, double epsilon) {
        if (randomized) {
            return (int) Math.round(epsilon * travel.walk(fromX, targetPos.x));
        }
        return zeroHeuristic ? 0 : travel.walk(fromX, targetPos.x);
    }

    /* Per-bot route seed; non-zero so the search takes the randomized branch. */
    private static long routeSeed(Character bot) {
        return mix64(bot.getId()) | 1L;
    }

    /* Stable identity for an edge so jitter is deterministic per (bot, edge), not per tick. */
    private static long edgeKey(BotNavigationGraph.Edge edge) {
        long k = edge.toRegionId;
        k = k * 31 + edge.startPoint.x;
        k = k * 31 + edge.startPoint.y;
        k = k * 31 + edge.type.ordinal();
        return k;
    }

    /* SplitMix64 finalizer mixing seed and key into a stable fraction in [0, 1). */
    private static double hashFrac(long seed, long key) {
        long h = mix64(seed ^ (key * 0x9E3779B97F4A7C15L));
        return (h >>> 11) * 0x1.0p-53;
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    static boolean shouldUsePreciseWalkTarget(BotNavigationGraph.Edge edge) {
        return edge != null
                && edge.type == BotNavigationGraph.EdgeType.WALK
                && !isNoMovementWalk(edge.startPoint, edge.endPoint);
    }

    private static boolean isNoMovementWalk(Point start, Point end) {
        return Math.abs(end.x - start.x) <= NO_MOVEMENT_WALK_TOLERANCE
                && Math.abs(end.y - start.y) <= NO_MOVEMENT_WALK_TOLERANCE;
    }

    private static boolean canGrabRopeAtCurrentPosition(Point botPos, Rope rope) {
        return Math.abs(botPos.x - rope.x()) <= BotMovementManager.cfg.ROPE_GRAB_X
                && botPos.y >= BotPhysicsEngine.firstClimbableY(rope)
                && botPos.y <= rope.bottomY();
    }

    private static boolean canAttachToRopeFromTopPlatform(BotNavigationGraph.Edge edge, Point botPos, Rope rope) {
        return Math.abs(botPos.x - rope.x()) <= BotMovementManager.cfg.ROPE_GRAB_X
                && edge.endPoint.y == BotPhysicsEngine.firstClimbableY(rope)
                && botPos.y < rope.topY()
                && !BotPhysicsEngine.tooFarAboveRope(botPos, rope);
    }

    private static boolean canGrabRopeFromTopPlatform(BotNavigationGraph.Edge edge, Point botPos, Rope rope) {
        return edge.startPoint.y <= rope.topY() + BotMovementManager.cfg.JUMP_Y_THRESH
                && Math.abs(botPos.x - rope.x()) <= BotMovementManager.cfg.ROPE_GRAB_X
                && !BotPhysicsEngine.tooFarAboveRope(botPos, rope);
    }

    private static boolean canExecuteClimbEntryFromCurrentPosition(MapleMap map,
                                                                   Point botPos,
                                                                   BotNavigationGraph.Edge edge,
                                                                   Rope rope) {
        // Reject the whole vertical entry before it can fall through to a ground jump.
        if (rope == null || edge.launchStepX == 0 && BotPhysicsEngine.tooFarAboveRope(botPos, rope)) {
            return false;
        }
        return canGrabRopeAtCurrentPosition(botPos, rope)
                || canAttachToRopeFromTopPlatform(edge, botPos, rope)
                || canGrabRopeFromTopPlatform(edge, botPos, rope)
                || canExecuteGroundRopeJumpEntryFromCurrentPosition(botPos, edge);
    }

    private static boolean canExecuteGroundRopeJumpEntryFromCurrentPosition(Point botPos,
                                                                           BotNavigationGraph.Edge edge) {
        if (botPos == null || edge == null || edge.type != BotNavigationGraph.EdgeType.CLIMB) {
            return false;
        }
        return edge.containsLaunchX(botPos.x)
                && Math.abs(botPos.y - edge.startPoint.y) <= BotMovementManager.cfg.JUMP_Y_THRESH * 2;
    }

    private static boolean canExecuteClimbExitFromCurrentPosition(BotNavigationGraph graph,
                                                                  MapleMap map,
                                                                  Point botPos,
                                                                  BotNavigationGraph.Edge edge) {
        if (edge.type != BotNavigationGraph.EdgeType.CLIMB) {
            return false;
        }

        if (edge.launchStepX != 0 && botPos.y != edge.startPoint.y) {
            Rope rope = findRopeForRegion(map, graph.getRegion(edge.fromRegionId));
            if (!isTopRopeJumpExitReady(rope, botPos, edge)) {
                // Rope-exit jump edges are authored from a specific climb height. Launching from
                // any other Y changes the ballistic arc; climb movement reaches the authored
                // first climbable pixel before this executes.
                return false;
            }
        }

        BotNavigationGraph.Region toRegion = graph.getRegion(edge.toRegionId);
        if (toRegion != null && toRegion.isRopeRegion) {
            return Math.abs(botPos.y - edge.startPoint.y) <= BotMovementManager.cfg.JUMP_Y_THRESH * 2;
        }

        if (edge.launchStepX == 0) {
            Rope rope = findRopeForRegion(map, graph.getRegion(edge.fromRegionId));
            return rope != null && (isTopStepOffExit(rope, botPos, edge)
                    || isAtRopeLaunchAnchor(rope, botPos, edge));
        }

        return Math.abs(botPos.y - edge.startPoint.y) <= BotMovementManager.cfg.JUMP_Y_THRESH * 2;
    }

    private static boolean isTopRopeJumpExitReady(Rope rope, Point botPos, BotNavigationGraph.Edge edge) {
        // Top-of-rope tolerance window only: the bot lands at firstClimbableY when grabbing
        // from above (canTopGrab/canTopStep), and the launch arc is invariant within the first
        // climbStep below the top. Non-top anchors are single-point launch windows whose arcs
        // are precomputed by simulateRopeJumpLanding — launching from any other Y misses the
        // destination. The bot reaches non-top anchors exactly via the precise-target snap in
        // BotMovementManager.shouldSnapToClimbTarget (sub-tick clamp; the only one in the
        // physics path), so the bypass `botPos.y == edge.startPoint.y` in
        // canExecuteClimbExitFromCurrentPosition covers those without tolerance here.
        if (rope == null || botPos == null || edge == null || edge.launchStepX == 0) {
            return false;
        }
        int firstClimbableY = BotPhysicsEngine.firstClimbableY(rope);
        return edge.startPoint.x == rope.x()
                && edge.startPoint.y == firstClimbableY
                && botPos.x == rope.x()
                && botPos.y >= firstClimbableY
                && botPos.y <= firstClimbableY + BotPhysicsEngine.climbStepPerTick() + 2;
    }

    private static void startClimbing(BotMovementState entry, Character bot, Rope rope, int climbY) {
        BotPhysicsEngine.attachToRope(entry, bot, rope, climbY);
        BotMovementManager.broadcastMovement(entry);
    }

    private static void setEdgeExecutionTarget(BotMovementState entry, BotNavigationGraph.Edge edge) {
        entry.navPreciseTarget = false;
        entry.navTargetPos = new Point(edge.endPoint);
    }

    private static Point adjustPathTarget(BotMovementState entry,
                                          BotNavigationGraph graph,
                                          int targetRegionId,
                                          Point rawTargetPos) {
        if (rawTargetPos == null || !entry.grinding || targetRegionId < 0) {
            return rawTargetPos;
        }

        BotNavigationGraph.Region targetRegion = graph.getRegion(targetRegionId);
        if (targetRegion == null || targetRegion.isRopeRegion) {
            return rawTargetPos;
        }

        int safeLeft = targetRegion.minX + BotMovementManager.cfg.GRIND_EDGE_MARGIN;
        int safeRight = targetRegion.maxX - BotMovementManager.cfg.GRIND_EDGE_MARGIN;
        if (safeLeft >= safeRight) {
            return rawTargetPos;
        }

        int clampedX = Math.max(safeLeft, Math.min(safeRight, rawTargetPos.x));
        return targetRegion.pointAt(clampedX);
    }

    private static int landingRegionId(BotNavigationGraph graph, BotPhysicsEngine.JumpLanding landing) {
        if (landing == null) {
            return -1;
        }
        return graph.regionIdByFootholdId.getOrDefault(landing.foothold().getId(), -1);
    }

    static int resolveCurrentRegionId(BotNavigationGraph graph,
                                      BotMovementState entry,
                                      MapleMap map,
                                      Point botPos) {
        if (entry.climbing || (entry.bot != null && CharacterStance.isClimbing(entry.bot.getStance()))) {
            // Rope climbing state is authoritative. Ground lookup below a rope often resolves to
            // the nearby platform instead of the rope region, which can replan from the wrong side
            // of the rope and bounce between entry/exit climb edges.
            int ropeX = entry.climbRope != null ? entry.climbRope.x() : botPos.x;
            int ropeRegionId = graph.findRopeRegionId(new Point(ropeX, botPos.y));
            if (ropeRegionId >= 0) {
                return ropeRegionId;
            }
        }
        if (entry.inAir) {
            // Airborne points do not have a meaningful "current region". A ground lookup from an
            // in-flight point resolves to whatever foothold is below the arc, which can be an
            // unrelated upper platform. That makes runtime navigation discard the committed jump
            // edge even though the authored graph and ballistic landing simulation still agree.
            return -1;
        }
        Foothold contact = BotPhysicsEngine.standingFoothold(entry, botPos);
        int ground = contact == null ? -1 : graph.regionIdByFootholdId.getOrDefault(contact.getId(), -1);
        return ground >= 0 ? ground : graph.findRopeRegionId(botPos);
    }

    static int resolveTargetRegionId(BotNavigationGraph graph,
                                     BotMovementState entry,
                                     MapleMap map,
                                     Point targetPos) {
        if (targetPos == null) {
            return -1;
        }
        if (entry.moveTargetOnRope && targetPos.equals(entry.moveTarget)) {
            return graph.findNearestRopeRegionId(targetPos, 0);
        }

        // GCMoveSystem: the follow anchor is simply the followed character (set as entry.owner
        // by GCFollow). Replaces BotManager.resolveFollowAnchor (owner/formation resolution).
        Character followAnchor = entry.owner;
        if (entry.following
                && entry.moveTarget == null
                && entry.farmAnchor == null
                && !entry.shopVisitPending
                && !entry.grinding
                && followAnchor != null
                && followAnchor.getMap() == map) {
            // Follow mode + owner climbing: prioritise a rope target. The follow
            // resolver may have already snapped targetPos to a rope's X, so the
            // exact equality check below would miss — explicitly look for a rope
            // at targetPos, and fall back to the follow anchor's own rope region if none
            // is found there. This keeps the bot climbing onto rope alongside
            // the anchor instead of clamping to the platform below the rope.
            if (CharacterStance.isClimbing(followAnchor.getStance())) {
                int ropeRegionId = graph.findRopeRegionId(targetPos);
                if (ropeRegionId >= 0) {
                    return ropeRegionId;
                }
                return resolveCharacterRegionId(graph, map, followAnchor);
            }
            if (targetPos.equals(followAnchor.getPosition())) {
                return resolveCharacterRegionId(graph, map, followAnchor);
            }
        }

        return resolvePointTargetRegionId(graph, map, targetPos);
    }

    static int resolveCharacterRegionId(BotNavigationGraph graph,
                                        MapleMap map,
                                        Character character) {
        if (character == null) {
            return -1;
        }

        Point position = character.getPosition();
        if (position == null) {
            return -1;
        }

        if (CharacterStance.isClimbing(character.getStance())) {
            int ropeRegionId = graph.findRopeRegionId(position);
            if (ropeRegionId >= 0) {
                return ropeRegionId;
            }
        }

        return resolvePointTargetRegionId(graph, map, position);
    }

    static int resolvePointTargetRegionId(BotNavigationGraph graph,
                                          MapleMap map,
                                          Point position) {
        int ropeRegionId = graph.findRopeRegionId(position);
        if (ropeRegionId >= 0 && shouldPreferRopeRegion(map, position)) {
            return ropeRegionId;
        }
        // A target authored a little off the rope's axis — the well-head exit portal of 童话村
        // [井口] (222000001) floats 20px off a rope whose top reaches it — misses the tight grip
        // column above, and the ground lookup below would snap the goal onto the floor UNDER the
        // rope: the bot's own region. Same-region then plans no climb and the bot paces the floor
        // forever. When a rope spans the point beside it AND the ground is far too low to walk/jump
        // to, the rope is the only way up, so attribute the point to that rope. The cheap indexed
        // ground probe gates the (O(regions)) rope scan, so ordinary targets pay neither.
        if (groundTooLowForWalk(map, position)) {
            int widerRopeRegionId = graph.findNearestRopeRegionId(position, TARGET_ROPE_ATTACH_X_PX);
            if (widerRopeRegionId >= 0) {
                return widerRopeRegionId;
            }
        }
        return graph.findRegionId(map, position);
    }

    private static boolean shouldPreferRopeRegion(MapleMap map, Point position) {
        return BotPhysicsEngine.isGroundFarBelow(map, position);
    }

    private static boolean groundTooLowForWalk(MapleMap map, Point position) {
        Point ground = BotPhysicsEngine.findGroundPoint(map, position);
        return ground == null || ground.y - position.y > TARGET_ROPE_ATTACH_MIN_DROP_PX;
    }

    private static boolean isRopeEntryEdge(BotNavigationGraph graph, BotNavigationGraph.Edge edge) {
        if (edge.type != BotNavigationGraph.EdgeType.CLIMB) {
            return false;
        }

        BotNavigationGraph.Region from = graph.getRegion(edge.fromRegionId);
        BotNavigationGraph.Region to = graph.getRegion(edge.toRegionId);
        return from != null && to != null && !from.isRopeRegion && to.isRopeRegion;
    }

    static boolean isTopStepOffExit(Rope rope, Point botPos, BotNavigationGraph.Edge edge) {
        if (rope == null || botPos == null || edge == null || edge.launchStepX != 0) {
            return false;
        }
        return edge.startPoint.y == rope.topY()
                && Math.abs(edge.endPoint.y - rope.topY()) <= BotMovementManager.cfg.JUMP_Y_THRESH * 2
                && botPos.y <= rope.topY() + BotMovementManager.cfg.JUMP_Y_THRESH * 2;
    }

    /*
     * The ballistic straight-up rope exit's launch anchor: the bot must be on the rope at (or
     * within one climb step of) the authored startPoint.y before firing — the graph validated the
     * arc from exactly that pixel (simulateRopeJumpLanding), and a launch from any other height
     * would fly a different trajectory. addRopeExitEdges mints these from ropeAnchorYs (the
     * first-climbable pixel and then every ~30px), so the anchor can be anywhere along the rope.
     * Top step-offs (startPoint.y == topY) are excluded: those land by physics at the top boundary
     * (isTopStepOffExit / resolveClimbBoundary) and never need a launch.
     */
    static boolean isAtRopeLaunchAnchor(Rope rope, Point botPos, BotNavigationGraph.Edge edge) {
        if (rope == null || botPos == null || edge == null) {
            return false;
        }
        return edge.startPoint.x == rope.x()
                && botPos.x == rope.x()
                && Math.abs(botPos.y - edge.startPoint.y) <= BotPhysicsEngine.climbStepPerTick() + 2;
    }

    private static Rope findRopeForRegion(MapleMap map, BotNavigationGraph.Region region) {
        return BotNavigationGraphProvider.findRopeFromRegion(map, region);
    }

}
