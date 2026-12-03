package soloMapling.ArtificialPlayer.GCMoveSystem;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Lower bounds on travel time that can be shared by every bot using a baked graph. */
final class CoarsePathBounds {
    private static final int CACHED_TARGETS = 16;
    private final List<List<Crossing>> incoming;
    private final AtomicReferenceArray<Target> targets = new AtomicReferenceArray<>(CACHED_TARGETS);

    CoarsePathBounds(BotNavigationGraph graph) {
        // Graph baking assigns dense, one-based ids to ground and rope regions.
        int size = graph.regions.size() + 1;
        incoming = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            incoming.add(new ArrayList<>());
        }

        // Collapse parallel launch anchors to the cheapest directed crossing between regions.
        // Walking/climbing to a launch, closed portals, cooldowns, and landing checks
        // can only make the real trip more expensive than this relaxed graph.
        int[] cheapest = new int[size];
        int[] withoutBlink = new int[size];
        Arrays.fill(cheapest, Integer.MAX_VALUE);
        Arrays.fill(withoutBlink, Integer.MAX_VALUE);
        int[] destinations = new int[size];
        for (var region : graph.regions) {
            int count = 0;
            for (var edge : graph.getOutgoing(region.id)) {
                int to = edge.toRegionId;
                if (to == region.id) continue;
                int cost = edge.type == BotNavigationGraph.EdgeType.PORTAL ? 0 : edge.cost;
                if (cheapest[to] == Integer.MAX_VALUE) destinations[count++] = to;
                cheapest[to] = Math.min(cheapest[to], cost);
                if (edge.type != BotNavigationGraph.EdgeType.TELEPORT) {
                    withoutBlink[to] = Math.min(withoutBlink[to], cost);
                }
            }
            for (int i = 0; i < count; i++) {
                int to = destinations[i];
                incoming.get(to).add(new Crossing(region.id, cheapest[to], withoutBlink[to]));
                cheapest[to] = Integer.MAX_VALUE;
                withoutBlink[to] = Integer.MAX_VALUE;
            }
        }
    }

    int[] toRegion(int regionId, boolean canBlink) {
        int[] cached = cachedToRegion(regionId, canBlink);
        if (cached != null) return cached;

        int[] costs = computeCosts(regionId, canBlink);
        targets.set(slot(regionId, canBlink), new Target(regionId, canBlink, costs));
        return costs;
    }

    int[] cachedToRegion(int regionId, boolean canBlink) {
        Target target = targets.get(slot(regionId, canBlink));
        return target != null && target.regionId == regionId && target.canBlink == canBlink ? target.costs : null;
    }

    private static int slot(int regionId, boolean canBlink) {
        return Math.floorMod(regionId + (canBlink ? CACHED_TARGETS / 2 : 0), CACHED_TARGETS);
    }

    private int[] computeCosts(int targetRegion, boolean canBlink) {
        int[] costs = new int[incoming.size()];
        Arrays.fill(costs, Integer.MAX_VALUE);
        costs[targetRegion] = 0;
        PriorityQueue<Visit> pending = new PriorityQueue<>(Comparator.comparingInt(Visit::cost));
        pending.add(new Visit(targetRegion, 0));
        while (!pending.isEmpty()) {
            Visit visit = pending.remove();
            if (visit.cost != costs[visit.regionId]) continue;
            for (Crossing edge : incoming.get(visit.regionId)) {
                long cost = (long) visit.cost + (canBlink ? edge.cost : edge.costWithoutBlink);
                if (cost < costs[edge.fromRegion]) {
                    costs[edge.fromRegion] = (int) cost;
                    pending.add(new Visit(edge.fromRegion, (int) cost));
                }
            }
        }
        return costs;
    }

    private record Crossing(int fromRegion, int cost, int costWithoutBlink) {}
    private record Visit(int regionId, int cost) {}
    private record Target(int regionId, boolean canBlink, int[] costs) {}
}
