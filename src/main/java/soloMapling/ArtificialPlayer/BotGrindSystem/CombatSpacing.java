package soloMapling.ArtificialPlayer.BotGrindSystem;

import org.gms.client.Character;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotAttackDriver;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.awt.Point;

/** Shared approach, kiting and retreat rules for grinding and party quests. */
public final class CombatSpacing {
    private static final double APPROACH_REACH_FRAC = 0.80;
    private static final int KITE_MIN_PX = 150;
    private static final int KITE_STEP_PX = 90;
    private static final long KITE_COOLDOWN_MS = 400;
    private static final int KITE_RETRIGGER_MARGIN_PX = 30;
    private static final int RETREAT_EDGE_MARGIN_PX = 12;

    private long nextKiteMs;
    private int kiteReenterAtDx = KITE_MIN_PX;

    public static int approachX(Character bot) {
        return Math.max(GrindBrain.APPROACH_X, (int) (BotAttackDriver.attackReachX(bot) * APPROACH_REACH_FRAC));
    }

    public static int approachY(Character bot) {
        return Math.max(GrindBrain.APPROACH_Y, (int) (BotAttackDriver.attackReachY(bot) * APPROACH_REACH_FRAC));
    }

    /**
     * At a map end, cross the bodies pinning us and finish the walk before swinging again.
     * A normal move retires on arrival; only its live goal can keep combat on hold.
     */
    public static Point escapeCorner(Character bot, Point previous) {
        if (previous != null && previous.equals(GCMovement.moveTargetOf(bot))) return previous;
        MapleMap map = bot.getMap();
        Point pos = bot.getPosition();
        Point bounds = GCMovement.standableXBounds(map);
        if (bounds == null || pos == null) return null;
        int left = pos.x - bounds.x;
        int right = bounds.y - pos.x;
        if (Math.min(left, right) >= KITE_STEP_PX || !GCMovement.isSettled(bot)
                || GCMovement.isPortalArriving(bot)) return null;
        GCMovement.Ledge ledge = GCMovement.peekLedgeAt(map, pos.x, pos.y);
        if (ledge == null) return null;

        int dir = left < right ? 1 : -1;
        int clearance = GCMovement.distancePastTouchingMobs(map, pos, ledge.regionId(), dir);
        if (clearance == 0) return null;

        int room = dir > 0 ? Math.min(bounds.y, ledge.maxX()) - pos.x
                           : pos.x - Math.max(bounds.x, ledge.minX());
        room -= RETREAT_EDGE_MARGIN_PX;
        if (room < clearance + RETREAT_EDGE_MARGIN_PX) return null; // leave room for arrival tolerance
        int gap = Math.min(approachX(bot), KITE_MIN_PX + KITE_RETRIGGER_MARGIN_PX);
        int step = Math.min(room, Math.max(clearance + KITE_RETRIGGER_MARGIN_PX, gap));
        Point goal = GCMovement.peekGroundPointInRegion(map, ledge.regionId(), pos.x + dir * step);
        if (goal != null) GCMovement.move(bot, goal.x, goal.y);
        return goal;
    }

    /** Walk away from a nearby hostile, staying on the bot's current ledge. */
    public static Point sealedRetreatGoal(Character bot, Point pos) {
        if (pos == null || !GCMovement.isSettled(bot)) {
            return null;
        }
        MapleMap map = bot.getMap();
        Monster threat = SpotFinder.nearestThreat(map, pos, KITE_MIN_PX, GrindBrain.APPROACH_Y);
        if (threat == null) {
            return null;
        }
        GCMovement.Ledge ledge = GCMovement.peekLedgeAt(map, pos.x, pos.y);
        if (ledge == null) {
            return null;
        }
        int threatX = threat.getPosition().x;
        int dir = Integer.compare(pos.x, threatX);
        if (dir == 0) {
            dir = pos.x - ledge.minX() > ledge.maxX() - pos.x ? -1 : 1;
        }
        int goalX = threatX + dir * (KITE_MIN_PX + KITE_RETRIGGER_MARGIN_PX);
        goalX = dir < 0 ? Math.max(goalX, ledge.minX() + RETREAT_EDGE_MARGIN_PX)
                        : Math.min(goalX, ledge.maxX() - RETREAT_EDGE_MARGIN_PX);
        if ((goalX - pos.x) * dir <= RETREAT_EDGE_MARGIN_PX) {
            return null; // cornered or already far enough back
        }
        return GCMovement.peekGroundPointInRegion(map, ledge.regionId(), goalX);
    }

    public void reset() {
        nextKiteMs = 0L;
        kiteReenterAtDx = KITE_MIN_PX;
    }

    /** Zero when comfortable/cooling down; otherwise the same 90px retreat in either mode. */
    public int retreatStep(int dx, long nowMs) {
        return nowMs >= nextKiteMs && dx < KITE_MIN_PX && dx <= kiteReenterAtDx ? KITE_STEP_PX : 0;
    }

    public void retreated(long nowMs) {
        nextKiteMs = nowMs + KITE_COOLDOWN_MS;
        kiteReenterAtDx = KITE_MIN_PX - KITE_RETRIGGER_MARGIN_PX;
    }
}
