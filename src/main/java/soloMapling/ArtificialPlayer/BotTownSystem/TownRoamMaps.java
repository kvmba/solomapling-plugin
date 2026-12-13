package soloMapling.ArtificialPlayer.BotTownSystem;

import soloMapling.ArtificialPlayer.BotGrindSystem.MapMobIndex;
import soloMapling.ArtificialPlayer.BotTravelSystem.BotScriptedWarp;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

// SocialBots share a town's residents across its mutually reachable streets and interiors.
//
// Maps that pass the town test (WZ `town=1`, no mobs, one portal hop from a real town) but are actually
// vertical shafts a community bot must never make its destination: the whole map is one rope/ladder the
// full height of the shaft, with the only floor at the bottom - so a bot that enters spends its life
// climbing and falling and reads as a stuck statue. The town consumers that pick a cross-map destination
// by "mob-free neighbour" (TownWandererBot's map family, SocialBot's cross-map stroll) consult this list
// and treat these as non-destinations, exactly as they already skip a mob-bearing neighbour.
//
// Grinders are unaffected by construction: TrainingMapFinder only ever targets maps that HAVE mobs, and
// these have none. GCTravel routing is likewise untouched - these maps stay valid intermediate hops for a
// trip that genuinely has to pass through; only a roam/station DESTINATION is forbidden.
//
// The list is data the owner curates (add an id + a why-comment). Modelled on TownOverrides.isBanned.
//
// Re-derive the candidates any time with scripts/scan_shaft_maps.py: it scans Map.wz for narrow, tall
// maps whose one connector spans most of the shaft, and reports which of them a town bot can actually
// select (one walkable portal hop from a configured town map). The last run found 11 shaft-shaped maps,
// of which exactly these two were selectable; the rest sit in instance/maze sub-maps no town reaches.
public final class TownRoamMaps {

    private static final double ONE_WAY_STROLL_CHANCE = 0.35;
    private final Map<Integer, Integer> residents;
    private final Map<Integer, Street> streets = new ConcurrentHashMap<>();

    TownRoamMaps(Map<Integer, Integer> residents) {
        this.residents = residents;
    }

    // 222000001 童话村[井口]: a well whose only floor is 977px below the exit portal; the single rope
    // (x=-51, span [-499,474]) is the only way up.
    // 221000001 地球防御本部[通道]: the connector shaft whose single ladder (x=76, span [-957,76]) climbs
    // ~1033px between the town and the 本部.
    private static final Set<Integer> BANNED = Set.of(
            222000001,
            221000001
    );

    /** True when mapId is a shaft-shaped town map a roaming/stationed bot must not pick as a destination. */
    public static boolean isBanned(int mapId) {
        return BANNED.contains(mapId);
    }

    public record Stroll(int destination, int settleOn) {}

    private static final class Street {
        final int id;
        final List<Street> exits = new ArrayList<>();
        double flow;

        Street(int id) {
            this.id = id;
        }
    }

    // Pick one town exit uniformly. A rejected proposal spends this outing at home; rerolling
    // until one succeeds would send every bot on a dead-end street through its only exit.
    public Stroll pickStroll(int home, RandomGenerator random) {
        Street from = streets.get(home);
        if (from == null) from = discover(home);
        if (from.exits.isEmpty()) return null;
        Street to = from.exits.get(random.nextInt(from.exits.size()));
        if (from.flow > to.flow && random.nextDouble() * from.flow >= to.flow) return null;
        return new Stroll(to.id, random.nextDouble() < ONE_WAY_STROLL_CHANCE ? to.id : home);
    }

    // Cache one connected town per population plan. Only reciprocal local links allow a resident
    // to leave again; some (e.g. Leafre dock -> ticket hall) use a scripted portal on one side.
    private synchronized Street discover(int home) {
        Street known = streets.get(home);
        if (known != null) return known;
        Street start = new Street(home);
        if (isBanned(home) || !MapMobIndex.isTown(home)) return start;
        Map<Integer, Street> family = new HashMap<>();
        List<Street> queue = new ArrayList<>();
        family.put(home, start);
        queue.add(start);
        int total = 0;
        for (int i = 0; i < queue.size(); i++) {
            Street from = queue.get(i);
            total += residents.getOrDefault(from.id, 0);
            for (int id : localExits(from.id)) {
                if (isBanned(id) || !MapMobIndex.isTown(id)) continue;
                Street to = family.get(id);
                if (to == null) {
                    to = new Street(id);
                    family.put(id, to);
                    queue.add(to);
                }
                from.exits.add(to);
            }
        }
        if (start.exits.isEmpty()) return start; // the world graph may not be ready yet

        // Give an unseeded room the town-wide mean weight (including the empty rooms).
        // E.g. 54 residents and one airport -> weights 54:27 -> 36 in town and 18 at the airport.
        double roomWeight = total > 0 ? (double) total / family.size() : 1;
        for (Street street : queue) {
            int count = residents.getOrDefault(street.id, 0);
            street.flow = (count > 0 ? count : roomWeight) / street.exits.size();
        }
        streets.putAll(family);
        return start;
    }

    private static List<Integer> localExits(int mapId) {
        List<Integer> exits = new ArrayList<>();
        for (int dest : GCMovement.walkableNeighbors(mapId)) {
            if (hasPortal(dest, mapId) || BotScriptedWarp.edge(dest, mapId) != null) exits.add(dest);
        }
        // A script may complete a walking route, not open a transit route (e.g. the dragon flight).
        for (var script : BotScriptedWarp.from(mapId)) {
            if (hasPortal(script.toMapId(), mapId)) exits.add(script.toMapId());
        }
        return exits;
    }

    private static boolean hasPortal(int mapId, int home) {
        for (int exit : GCMovement.walkableNeighbors(mapId)) {
            if (exit == home) return true;
        }
        return false;
    }
}
