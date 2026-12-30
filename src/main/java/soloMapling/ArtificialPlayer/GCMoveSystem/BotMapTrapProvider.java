package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.server.maps.MapTrap;
import org.gms.server.maps.MapTrap.Bounds;
import org.gms.server.maps.MapTrap.Frame;

import java.awt.Point;
import java.util.List;

/** The host owns the immutable layout. Each observed instance has its own animation clock. */
final class BotMapTrapProvider {
    // Both javelin templates omit moveP. The client defaults one full rotation to 5000 ms.
    private static final int JAVELIN_PERIOD_MS = 5_000;

    private final List<MapTrap> traps;
    private final long startedAt;

    BotMapTrapProvider(List<MapTrap> traps, long startedAt) {
        this.traps = traps;
        this.startedAt = startedAt;
    }

    record Hit(int damage, int direction) {}

    Hit firstHit(Point previous, Point current, long previousMs, long now) {
        long end = Math.max(0, now - startedAt);
        // Allow normal scheduler jitter, but never replay traps across a missed movement tick.
        boolean sweep = previous != null && previousMs >= startedAt && previousMs < now
                && now - previousMs < 2L * BotPhysicsEngine.cfg.TICK_MS;
        long start = sweep ? previousMs - startedAt : end;
        Point from = sweep ? previous : current;
        for (int i = 0; i < traps.size(); i++) {
            MapTrap trap = traps.get(i);
            if (!overlaps(trap, from, current)) continue;
            Hit hit = contact(trap, from, current, start, end);
            if (hit != null) return hit;
        }
        return null;
    }

    // A walk, climb or stationary wait can span several future ticks. Clip spikes to
    // the whole line, but sample the curved javelin motion at the same rate as damage.
    boolean blocksLine(Point from, Point to, long now, int ticks) {
        long start = Math.max(0, now - startedAt);
        int tick = BotPhysicsEngine.cfg.TICK_MS;
        for (int i = 0; i < traps.size(); i++) {
            MapTrap trap = traps.get(i);
            if (!overlaps(trap, from, to)) continue;
            if (trap.template().moveW() == 0) {
                if (contact(trap, from, to, start, start + ticks * tick) != null) return true;
                continue;
            }
            Point a = new Point(from), b = new Point();
            long time = start;
            for (int step = 1; step <= ticks; step++) {
                b.x = from.x + (to.x - from.x) * step / ticks;
                b.y = from.y + (to.y - from.y) * step / ticks;
                if (contact(trap, a, b, time, time + tick) != null) return true;
                a.setLocation(b);
                time += tick;
            }
        }
        return false;
    }

    private static int javelinOffset(int width, long elapsedMs) {
        double angle = (elapsedMs % JAVELIN_PERIOD_MS) * (Math.TAU / JAVELIN_PERIOD_MS);
        return (int) Math.round(width * Math.cos(angle));
    }

    private static Hit javelinHit(MapTrap.Template template, long elapsedMs) {
        boolean left = (template.moveW() > 0) == (elapsedMs % JAVELIN_PERIOD_MS < JAVELIN_PERIOD_MS / 2);
        return new Hit(template.damage(), left ? 0 : 1);
    }

    private static boolean overlaps(MapTrap trap, Point from, Point to) {
        var template = trap.template();
        Bounds bounds = template.bounds();
        int reach = Math.abs(template.moveW());
        return Math.max(from.y, to.y) >= trap.y() + bounds.top()
                && Math.min(from.y, to.y) <= trap.y() + bounds.bottom() + BotContactDamage.MOB_TOUCH_SWEEP_HEIGHT
                && Math.max(from.x, to.x) >= trap.x() + bounds.left() - reach
                && Math.min(from.x, to.x) <= trap.x() + bounds.right() + reach;
    }

    private static Hit contact(MapTrap trap, Point from, Point to, long start, long end) {
        int x0 = from.x - trap.x(), x1 = to.x - trap.x();
        int y0 = from.y - trap.y(), y1 = to.y - trap.y();
        var template = trap.template();
        Bounds bounds = template.bounds();
        int width = template.moveW();
        int span = (int) (end - start);
        if (width != 0) {
            int first = x0 - javelinOffset(width, start);
            int last = span == 0 ? first : x1 - javelinOffset(width, end);
            int afterTurn = (int) (end % (JAVELIN_PERIOD_MS / 2));
            if (afterTurn >= span) {
                return intersects(bounds, first, y0, last, y1, span, 0, span + 1) ? javelinHit(template, end) : null;
            }
            // Check the incoming segment first. The exact turn belongs to the outgoing segment.
            int beforeTurn = span - afterTurn;
            // Divide last so an exact pixel boundary stays exact (e.g. 25 * 28 / 50).
            double turnX = x0 + (double) (x1 - x0) * beforeTurn / span - javelinOffset(width, start + beforeTurn);
            double turnY = y0 + (double) (y1 - y0) * beforeTurn / span;
            if (intersects(bounds, first, y0, turnX, turnY, beforeTurn, 0, beforeTurn)) {
                return javelinHit(template, start);
            }
            return intersects(bounds, turnX, turnY, last, y1, afterTurn, 0, afterTurn + 1)
                    ? javelinHit(template, end) : null;
        }

        List<Frame> frames = template.frames();
        int period = frames.getLast().endMs();
        int phase = (int) (start % period);
        int i = 0;
        while (phase >= frames.get(i).endMs()) i++;
        int cycle = -phase;
        for (int offset = 0; offset <= span; ) {
            Frame frame = frames.get(i);
            int until = cycle + frame.endMs();
            if (frame.hitbox() != null && intersects(frame.hitbox(), x0, y0, x1, y1, span, offset, until)) {
                return new Hit(template.damage(), x1 < 0 ? 0 : 1);
            }
            offset = until;
            if (++i == frames.size()) {
                i = 0;
                cycle += period;
            }
        }
        return null;
    }

    // Clip the time the feet spend inside each axis to the frame's [from, until) interval.
    // The step endpoint is included; an exact frame boundary belongs only to the new frame.
    private static boolean intersects(Bounds box, double x0, double y0, double x1, double y1,
                                      int span, int from, int until) {
        double enter = from, leave = span;
        if (x0 == x1) {
            if (x0 < box.left() || x0 > box.right()) return false;
        } else {
            double a = (box.left() - x0) * span / (x1 - x0);
            double b = (box.right() - x0) * span / (x1 - x0);
            enter = Math.max(enter, Math.min(a, b));
            leave = Math.min(leave, Math.max(a, b));
        }
        int bottom = box.bottom() + BotContactDamage.MOB_TOUCH_SWEEP_HEIGHT;
        if (y0 == y1) {
            if (y0 < box.top() || y0 > bottom) return false;
        } else {
            double a = (box.top() - y0) * span / (y1 - y0);
            double b = (bottom - y0) * span / (y1 - y0);
            enter = Math.max(enter, Math.min(a, b));
            leave = Math.min(leave, Math.max(a, b));
        }
        return enter <= leave && enter < until;
    }
}
