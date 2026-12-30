package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.server.maps.MapTrap;
import org.gms.server.maps.MapTrap.Bounds;
import org.gms.server.maps.MapTrap.Frame;

import java.awt.Point;
import java.util.List;

/** The host owns the immutable layout. Each observed instance has its own animation clock. */
record BotMapTrapProvider(List<MapTrap> traps, long startedAt) {
    record Hit(int damage, int direction, int forceHp) {}

    Hit firstHit(Point previous, Point current, long previousMs, long now) {
        // Allow normal scheduler jitter, but never replay traps across a missed movement tick.
        boolean sweep = previous != null && previousMs >= startedAt && previousMs < now
                && now - previousMs < 2L * BotPhysicsEngine.cfg.TICK_MS;
        for (int i = 0; i < traps.size(); i++) {
            MapTrap trap = traps.get(i);
            // A scripted activation starts a new motion. Never sweep across a state change.
            long origin = Math.max(startedAt, trap.changedAt());
            long end = Math.max(0, now - origin);
            boolean continuous = sweep && previousMs >= trap.changedAt();
            long start = continuous ? previousMs - origin : end;
            Point from = continuous ? previous : current;
            if (!overlaps(trap, from, current, start, end)) continue;
            Hit hit = contact(trap, from, current, start, end);
            if (hit != null) return hit;
        }
        return null;
    }

    // Linear motion can be clipped in one pass. Sample curves at the same rate as damage.
    boolean blocksLine(Point from, Point to, long now, int ticks) {
        int tick = BotPhysicsEngine.cfg.TICK_MS;
        int duration = ticks * tick;
        for (int i = 0; i < traps.size(); i++) {
            MapTrap trap = traps.get(i);
            long start = Math.max(0, now - Math.max(startedAt, trap.changedAt()));
            long end = start + duration;
            if (!overlaps(trap, from, to, start, end)) continue;
            if (trap.template().moveW() == 0 && trap.template().moveH() == 0) {
                if (contact(trap, from, to, start, end) != null) return true;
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

    // MakeObjLayer starts a flowing origin 100 px behind the placement and moves it
    // by 100 px every 20000 / abs(rate) ms, independently of the local oscillation.
    private static int flow(int rate, long time) {
        if (rate == 0) return 0;
        return Integer.signum(rate) * ((int) Math.round(100.0 * time / (20000 / Math.abs(rate))) - 100);
    }

    private static boolean overlaps(MapTrap trap, Point from, Point to, long start, long end) {
        var template = trap.template();
        if (template == null) return false;
        Bounds bounds = template.bounds();
        int dy = Math.abs(template.moveH());
        int y0 = from.y - trap.y() - flow(trap.flowY(), start);
        int y1 = to.y - trap.y() - flow(trap.flowY(), end);
        if (Math.max(y0, y1) < bounds.top() - dy
                || Math.min(y0, y1) > bounds.bottom() + dy + BotContactDamage.MOB_TOUCH_SWEEP_HEIGHT) return false;
        int dx = Math.abs(template.moveW());
        int x0 = from.x - trap.x() - flow(trap.flowX(), start);
        int x1 = to.x - trap.x() - flow(trap.flowX(), end);
        return Math.max(x0, x1) >= (trap.flipped() ? -bounds.right() : bounds.left()) - dx
                && Math.min(x0, x1) <= (trap.flipped() ? -bounds.left() : bounds.right()) + dx;
    }

    private static int offset(int amplitude, int period, long time, boolean sine) {
        if (amplitude == 0) return 0;
        double angle = (time % period) * (Math.TAU / period);
        return (int) Math.round(amplitude * (sine ? Math.sin(angle) : Math.cos(angle)));
    }

    private static Hit contact(MapTrap trap, Point from, Point to, long start, long end) {
        var template = trap.template();
        int width = template.moveW(), height = template.moveH(), period = template.periodMs();
        int x0 = from.x - trap.x() - flow(trap.flowX(), start);
        int y0 = from.y - trap.y() - flow(trap.flowY(), start);
        int x1 = to.x - trap.x() - flow(trap.flowX(), end);
        int y1 = to.y - trap.y() - flow(trap.flowY(), end);
        int span = (int) (end - start);
        if (width == 0 && height == 0) return frameHit(trap, x0, y0, x1, y1, start, span, true);

        // Single-axis motion starts at the signed endpoint. Ellipses start on the X axis.
        boolean ellipse = width != 0 && height != 0;
        int phase = template.phaseMs();
        int ax = x0 - offset(width, period, start + phase, false);
        int ay = y0 - offset(height, period, start + phase, ellipse);
        if (span == 0) return frameHit(trap, ax, ay, ax, ay, start, 0, true);
        int bx = x1 - offset(width, period, end + phase, false);
        int by = y1 - offset(height, period, end + phase, ellipse);
        int afterTurn = (int) ((end + phase) % (period / (ellipse ? 4 : 2)));
        if (afterTurn >= span) return frameHit(trap, ax, ay, bx, by, start, span, true);

        // Split at either axis's extremum. The exact turn belongs to the outgoing segment.
        int beforeTurn = span - afterTurn;
        long turn = start + beforeTurn;
        double tx = x0 + (double) (x1 - x0) * beforeTurn / span - offset(width, period, turn + phase, false);
        double ty = y0 + (double) (y1 - y0) * beforeTurn / span - offset(height, period, turn + phase, ellipse);
        Hit incoming = frameHit(trap, ax, ay, tx, ty, start, beforeTurn, false);
        return incoming != null ? incoming : frameHit(trap, tx, ty, bx, by, turn, afterTurn, true);
    }

    private static Hit frameHit(MapTrap trap, double x0, double y0, double x1, double y1,
                                long start, int span, boolean includeEnd) {
        if (trap.flipped()) {
            x0 = -x0;
            x1 = -x1;
        }
        List<Frame> frames = trap.template().frames();
        int limit = includeEnd ? span + 1 : span;
        if (frames.size() == 1) {
            Frame frame = frames.getFirst();
            return intersects(frame.hitbox(), x0, y0, x1, y1, span, 0, limit) ? hit(trap, frame, x1, start) : null;
        }
        // A lever spear plays once. A torch plays its ignition once, then loops from frame 5.
        int repeat = trap.template().repeatFrom();
        int duration = frames.getLast().endMs();
        if (repeat < 0 && start >= duration) return null;
        int intro = repeat > 0 ? frames.get(repeat - 1).endMs() : 0;
        int period = duration - intro;
        int phase = start < duration ? (int) start : intro + (int) ((start - duration) % period);
        int i = 0;
        while (phase >= frames.get(i).endMs()) i++;
        int cycle = -phase;
        for (int offset = 0; offset < limit; ) {
            Frame frame = frames.get(i);
            int until = cycle + frame.endMs();
            if (frame.hitbox() != null && intersects(frame.hitbox(), x0, y0, x1, y1, span, offset, Math.min(until, limit))) {
                return hit(trap, frame, x1, start);
            }
            offset = until;
            if (++i == frames.size()) {
                if (repeat < 0) break;
                i = repeat;
                cycle += period;
            }
        }
        return null;
    }

    private static Hit hit(MapTrap trap, Frame frame, double localX, long time) {
        var template = trap.template();
        boolean left;
        if (template.moveW() != 0 && template.moveH() == 0) {
            left = (template.moveW() > 0) == ((time + template.phaseMs()) % template.periodMs() < template.periodMs() / 2);
        } else {
            // Retain the bot's side-based recoil for vertical spikes and unspecified directions.
            int dir = frame.direction();
            left = (dir % 6 == 0 ? localX < 0 : dir > 6) != trap.flipped();
        }
        return new Hit(template.damage(), left ? 0 : 1, template.forceHp());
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
