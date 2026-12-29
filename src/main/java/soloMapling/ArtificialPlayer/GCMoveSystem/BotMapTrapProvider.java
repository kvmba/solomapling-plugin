package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.server.maps.MapTrap;
import org.gms.server.maps.MapTrap.Bounds;
import org.gms.server.maps.MapTrap.Frame;

import java.awt.Point;
import java.util.List;

/** The host owns the immutable layout. Each observed instance has its own animation clock. */
final class BotMapTrapProvider {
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
            if (!touches(trap, from, current, start, end)) continue;
            int width = trap.template().moveW();
            boolean left = width == 0 ? current.x < trap.x() : width * Math.sin(end * .001) > 0;
            return new Hit(trap.template().damage(), left ? 0 : 1);
        }
        return null;
    }

    private static boolean touches(MapTrap trap, Point from, Point to, long start, long end) {
        int x0 = from.x - trap.x(), x1 = to.x - trap.x();
        int y0 = from.y - trap.y(), y1 = to.y - trap.y();
        var template = trap.template();
        Bounds bounds = template.bounds();
        int width = template.moveW();
        if (Math.max(y0, y1) < bounds.top() || Math.min(y0, y1) > bounds.bottom() + BotContactDamage.MOB_TOUCH_SWEEP_HEIGHT
                || Math.max(x0, x1) < bounds.left() - Math.abs(width)
                || Math.min(x0, x1) > bounds.right() + Math.abs(width)) return false;

        int span = (int) (end - start);
        if (width != 0) {
            // Horizontal javelins have no explicit moveP. Approximate their displacement in seconds.
            return intersects(bounds, x0 - width * Math.cos(start * .001), y0,
                    x1 - width * Math.cos(end * .001), y1, span, 0, span + 1);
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
                return true;
            }
            offset = until;
            if (++i == frames.size()) {
                i = 0;
                cycle += period;
            }
        }
        return false;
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
