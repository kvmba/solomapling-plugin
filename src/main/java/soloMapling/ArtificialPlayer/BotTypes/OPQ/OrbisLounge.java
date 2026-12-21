package soloMapling.ArtificialPlayer.BotTypes.OPQ;

import org.gms.client.Character;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import java.awt.Point;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/** Stage 5 room assignments and the GMS083 two-row portal climb to rooms 302/303. */
final class OrbisLounge {
    private static final int ABOVE_301_ROOMS = 0b110;
    private static final String[][] GUESS_DOORS = {
            {"r4rp11", "r4rp12", "r4rp13"},
            {"r4rp21", "r4rp22", "r4rp23"}
    };
    private static final int ALL_CHOICES = 0b111;
    static final long ROOM_DROP_SETTLE_MS = 1_000;

    enum Beat { NO_WORK, WALKING, ADVANCED }

    private int failedWalks;
    private boolean blockedSecondRow;
    private Walk walk;
    private MapleMap quietRoom;
    private long quietSince;

    private static final class Walk {
        final Portal portal;
        final Point approach;
        final int row;
        final int choice;
        int refusedEntries;
        volatile boolean abandoned;

        Walk(Portal portal, Point approach, int row, int choice) {
            this.portal = portal;
            this.approach = approach;
            this.row = row;
            this.choice = choice;
        }
    }

    /** Shared puzzle progress and room assignments; any reachable room can take helpers until cleared. */
    static final class Puzzle {
        private final int[] choices = {ALL_CHOICES, ALL_CHOICES};
        private final Map<OPQBot, Integer> assignments = new HashMap<>();
        private final int[] workers = new int[OrbisPqData.LOUNGE_ROOMS.size()];
        private int remaining = (1 << workers.length) - 1;

        synchronized int remainingRooms() {
            return remaining;
        }

        synchronized Walk assign(OPQBot bot, Walk[] routes) {
            var instance = bot.getChr().getEventInstance();
            Integer current = assignments.get(bot);
            if (current != null && (routes[current] == null
                    || !bot.canKeepLoungeRoom(instance, OrbisPqData.LOUNGE_ROOMS.get(current)))) {
                assignments.remove(bot);
                current = null;
            }
            Arrays.fill(workers, 0);
            for (var it = assignments.entrySet().iterator(); it.hasNext(); ) {
                var entry = it.next();
                if (entry.getKey() == bot) continue;
                int room = entry.getValue();
                if (entry.getKey().canKeepLoungeRoom(instance, OrbisPqData.LOUNGE_ROOMS.get(room))) {
                    workers[room]++;
                } else {
                    it.remove();
                }
            }
            int best = -1;
            for (int i = 0; i < routes.length; i++) {
                if (routes[i] == null || (remaining & (1 << i)) == 0) continue;
                if (best < 0 || betterRoom(i, routes[i], best, routes[best], workers, current)) best = i;
            }
            if (best < 0) {
                assignments.remove(bot);
                return null;
            }
            assignments.put(bot, best);
            return routes[best];
        }

        private static boolean betterRoom(int room, Walk route, int best, Walk bestRoute,
                                          int[] workers, Integer current) {
            if (workers[room] != workers[best]) return workers[room] < workers[best];
            if (current != null && room == current) return true;
            if (current != null && best == current) return false;
            if ((route.row < 0) != (bestRoute.row < 0)) return route.row < 0;
            return room < best;
        }

        synchronized void release(OPQBot bot) {
            assignments.remove(bot);
        }

        synchronized void finishedRoom(int roomId) {
            int room = OrbisPqData.LOUNGE_ROOMS.indexOf(roomId);
            remaining &= ~(1 << room);
            assignments.values().removeIf(assigned -> assigned == room);
        }

        synchronized int choices(int row) {
            return choices[row];
        }

        synchronized boolean validWalk(OPQBot worker, Walk walk) {
            return assignments.containsKey(worker) && (walk.row < 0 || (choices[walk.row] & (1 << walk.choice)) != 0);
        }

        synchronized boolean enter(OPQBot worker, Walk walk) {
            Character bot = worker.getChr();
            // The walk can finish after a teammate took the room or ruled out this guess.
            if (!validWalk(worker, walk)) {
                PqActions.releasePuzzleHold(bot, walk.portal);
                return true;
            }
            MapleMap hall = bot.getMap();
            PqActions.enterPortal(bot, walk.portal);
            if (bot.getMap() != hall) return true;
            if (walk.row < 0) return false;
            int bit = 1 << walk.choice;
            Point arrival = bot.getPosition();
            if (atPortal(hall, arrival, "fail")) {
                choices[walk.row] &= ~bit;
                return true;
            }
            String success = walk.row == 0 ? GUESS_DOORS[1][walk.choice] : "success";
            if (atPortal(hall, arrival, success)) {
                choices[walk.row] = bit;
                return true;
            }
            return false;
        }

        private static boolean atPortal(MapleMap hall, Point position, String name) {
            Portal portal = hall.getPortal(name);
            return portal != null && GCMovement.withinArrivalBox(position, portal.getPosition());
        }
    }

    boolean roomClear(MapleMap room, boolean quiet) {
        if (!quiet) {
            quietRoom = null;
            return false;
        }
        // A last kill/terminal reactor state can be visible before the host creates its drops.
        long now = GCMovement.movementNowMs();
        if (quietRoom == room) return now - quietSince >= ROOM_DROP_SETTLE_MS;
        quietRoom = room;
        quietSince = now;
        return false;
    }

    void resetHallWalks() {
        walk = null;
        failedWalks = 0;
        blockedSecondRow = false;
        quietRoom = null;
    }

    void stopWalking(Character bot) {
        if (walk != null) {
            GCMovement.stopIfTarget(bot, walk.approach);
            PqActions.releasePuzzleHold(bot, walk.portal);
            walk = null;
        }
    }

    Beat step(OPQBot worker, Puzzle puzzle) {
        Character bot = worker.getChr();
        MapleMap hall = bot.getMap();
        if (walk != null && walk.abandoned) {
            failedWalks |= 1 << walk.portal.getId();
            walk = null;
        }
        if (walk != null && (!walk.portal.getPortalStatus() || !puzzle.validWalk(worker, walk))) {
            // Don't clear a climber's goal mid-rope to switch to another door.
            if (!GCMovement.isSettled(bot) && GCMovement.hasMoveTarget(bot)) return Beat.WALKING;
            stopWalking(bot);
        }
        if (walk == null) {
            if (!GCMovement.isSettled(bot) && !GCMovement.isClimbing(bot)) return Beat.WALKING;
            walk = chooseDoor(worker, hall, puzzle);
            if (walk == null) return Beat.NO_WORK;
        }
        Walk attempt = walk;
        if (!PqActions.walkToPortal(bot, attempt.portal, () -> attempt.abandoned = true)) {
            return Beat.WALKING;
        }
        if (puzzle.enter(worker, attempt)) {
            walk = null;
            if (bot.getMap() != hall) resetHallWalks();
            return Beat.ADVANCED;
        }
        // A refused script/warp is not a wrong guess. Let one transient refusal retry locally.
        if (++attempt.refusedEntries < 2) return Beat.WALKING;
        failedWalks |= 1 << attempt.portal.getId();
        walk = null;
        return Beat.ADVANCED;
    }

    private Walk chooseDoor(OPQBot worker, MapleMap hall, Puzzle puzzle) {
        int rooms = puzzle.remainingRooms();
        if (rooms == 0) return null;
        Character bot = worker.getChr();
        // Build the exact jump profile outside the run lock, as for record boxes.
        var reachable = GCMovement.reachableFrom(bot);
        if (bot.getMap() != hall) return null;
        Walk[] routes = new Walk[OrbisPqData.LOUNGE_ROOMS.size()];
        while (rooms != 0) {
            int room = Integer.numberOfTrailingZeros(rooms);
            rooms &= rooms - 1;
            Portal door = hall.getPortal(OrbisPqData.loungeEntryPortal(room));
            if (!usable(door)) continue;
            Point approach = GCMovement.portalApproachPoint(hall, door);
            if (reachable.test(approach)) {
                routes[room] = new Walk(door, approach, -1, -1);
            } else if ((ABOVE_301_ROOMS & (1 << room)) != 0) {
                routes[room] = guessDoor(bot, hall, puzzle, reachable, approach);
            }
        }
        return puzzle.assign(worker, routes);
    }

    private Walk guessDoor(Character bot, MapleMap hall, Puzzle puzzle, Predicate<Point> reachable, Point destination) {
        if (blockedSecondRow) return null;
        Portal success = hall.getPortal("success");
        Portal secondRow = hall.getPortal("r4rp20");
        if (success == null || secondRow == null) return null;
        int secondChoices = puzzle.choices(1);
        if (secondChoices == 0) return null;
        int y = bot.getPosition().y;
        // The climb would only put us back here, with the same unreachable continuation.
        if (y <= success.getPosition().y + 12) return null;
        // The script ends on the 302 floor. A reachable guess doesn't imply a route to 303.
        if (!GCMovement.canPathBetween(bot, success.getPosition(), destination)) return null;
        int row = y <= secondRow.getPosition().y + 32 ? 1 : 0;
        int choices = row == 1 ? secondChoices : puzzle.choices(0);
        while (choices != 0) {
            int choice = Integer.numberOfTrailingZeros(choices);
            choices &= choices - 1;
            Portal portal = hall.getPortal(GUESS_DOORS[row][choice]);
            if (!usable(portal)) continue;
            Point approach = GCMovement.portalApproachPoint(hall, portal);
            if (reachable.test(approach)) return new Walk(portal, approach, row, choice);
        }
        // After falling back to Eak, do not walk back up just to retry a blocked second row.
        if (row == 1) blockedSecondRow = true;
        return null;
    }

    private boolean usable(Portal portal) {
        return portal != null && portal.getPortalStatus() && (failedWalks & (1 << portal.getId())) == 0;
    }
}
