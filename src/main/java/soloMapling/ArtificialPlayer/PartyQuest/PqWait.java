package soloMapling.ArtificialPlayer.PartyQuest;

import org.gms.client.Character;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.awt.Point;
import java.util.concurrent.ThreadLocalRandom;

import static soloMapling.ArtificialPlayer.PartyQuest.PqActions.ARRIVAL_EPS_PX;

/** One continuous wait. Keep the original anchor so successive steps never drift across the room. */
final class PqWait {
    enum Reason {
        MONSTER("pq.wait.monster"), NPC("pq.wait.npc"), REACTOR("pq.wait.reactor"), POSITION(null);

        final String pool;

        Reason(String pool) {
            this.pool = pool;
        }
    }

    private static final int RADIUS = 32;
    private static final int MIN_STEP = 16;
    private static final int EDGE_MARGIN = 12;

    final MapleMap room;
    final Reason reason;
    final Point anchor;
    private Point step;
    private long nextActionAt;

    PqWait(MapleMap room, Reason reason, Point here, long now) {
        this.room = room;
        this.reason = reason;
        anchor = new Point(here);
        nextActionAt = now + ThreadLocalRandom.current().nextLong(2_000, 5_001);
    }

    boolean nearby(Point here) {
        return Math.abs(here.x - anchor.x) <= RADIUS + ARRIVAL_EPS_PX && Math.abs(here.y - anchor.y) <= ARRIVAL_EPS_PX;
    }

    boolean stepping(Character bot) {
        return step != null && step.equals(GCMovement.moveTargetOf(bot));
    }

    void stopStep(Character bot) {
        if (step != null && bot.getMap() == room) GCMovement.stopWanderIfTarget(bot, step);
    }

    boolean act(Character bot, Point here, int npcX, long now) {
        if (now < nextActionAt) return false;
        var random = ThreadLocalRandom.current();
        nextActionAt = now + random.nextLong(5_000, 12_001);
        // A scoring spot, a narrow ledge or an unbaked graph only allows a change of facing.
        step = reason == Reason.POSITION || (step != null && random.nextInt(3) == 0) ? null : stepFrom(here, npcX);
        if (step == null) {
            GCMovement.turnAround(bot);
        } else {
            // No stage shield or arrival callback: combat, drops and doors can take over immediately.
            GCMovement.wanderTo(bot, step.x, step.y, () -> bot.getMap() == room && !GCMovement.isMoving(bot));
        }
        return true;
    }

    private Point stepFrom(Point here, int npcX) {
        var ledge = GCMovement.peekLedgeAt(room, here.x, here.y);
        if (ledge == null) return null;
        int left = here.x - Math.max(ledge.minX() + EDGE_MARGIN, anchor.x - RADIUS);
        int right = Math.min(ledge.maxX() - EDGE_MARGIN, anchor.x + RADIUS) - here.x;
        if (reason == Reason.NPC) {
            if (here.x > npcX) left = Math.min(left, here.x - npcX - MIN_STEP);
            if (here.x < npcX) right = Math.min(right, npcX - here.x - MIN_STEP);
        }
        if (left < MIN_STEP && right < MIN_STEP) return null;
        var random = ThreadLocalRandom.current();
        boolean goLeft = right < MIN_STEP || left >= MIN_STEP && random.nextBoolean();
        int distance = random.nextInt(MIN_STEP, Math.min(RADIUS, goLeft ? left : right) + 1);
        int x = here.x + (goLeft ? -distance : distance);
        Point step = GCMovement.peekGroundPointInRegion(room, ledge.regionId(), x);
        return step != null && nearby(step) ? step : null;
    }
}
