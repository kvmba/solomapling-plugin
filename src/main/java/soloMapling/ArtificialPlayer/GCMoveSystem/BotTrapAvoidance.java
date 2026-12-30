package soloMapling.ArtificialPlayer.GCMoveSystem;

import java.awt.Point;

/** Delay a move at a safe position, leaving damage and the committed route intact. */
final class BotTrapAvoidance {
    private static final int LOOK_AHEAD_MS = 650;
    // A fall and climb can take exactly two javelin cycles. On that rope, look far
    // enough ahead to see the entire crossing (72 px at 100 px/s) before entering it.
    private static final int RETRY_LOOK_AHEAD_MS = 1_050;
    private static final int REACTION_MS = 200;
    private static final int LAUNCH_WINDOW_MS = LOOK_AHEAD_MS + REACTION_MS;
    private static final int MAX_WAIT_MS = 1_500;

    record Warning(long since, BotNavigationGraph.Edge launch) {}

    private BotTrapAvoidance() {}

    static boolean waitForPath(BotMovementState entry, Point target, boolean runAiTick) {
        if (entry.mobHitCooldownMs > 0 || entry.ropeEntryPending || entry.downJumpPending) return false;
        var warning = entry.trapWarning;
        // A launch can only execute on an AI tick. Don't walk off its anchor in between.
        if (!runAiTick && warning != null && warning.launch != null && warning.launch == entry.navEdge) {
            return hold(entry);
        }
        var traps = ObserverTracker.traps(entry.bot.getMap());
        if (traps == null) return false;
        Point feet = entry.bot.getPosition();
        int distance = entry.climbing ? target.y - feet.y : target.x - feet.x;
        int speed = entry.climbing ? BotPhysicsEngine.climbStepPerTick()
                : BotPhysicsEngine.walkStep(entry.bot.getMap(), entry.movementProfile);
        int horizon = entry.climbing && entry.climbRope.equals(entry.lastTrapFallRope)
                ? RETRY_LOOK_AHEAD_MS : LOOK_AHEAD_MS;
        int ticks = Math.min(horizon / BotPhysicsEngine.cfg.TICK_MS, (Math.abs(distance) + speed - 1) / speed);
        int delta = Math.clamp(distance, -speed * ticks, speed * ticks);
        Point to = entry.climbing ? new Point(feet.x, feet.y + delta) : new Point(feet.x + delta, feet.y);
        boolean blocked = ticks > 0 && traps.blocksLine(feet, to, entry.lastTrapCheckMs, ticks);
        return shouldWait(entry, traps, feet, null, blocked, horizon);
    }

    static boolean unsafeToDelayLaunch(BotMovementState entry, Point feet) {
        if (entry.mobHitCooldownMs > 0) return false;
        var traps = ObserverTracker.traps(entry.bot.getMap());
        return traps != null && traps.blocksLine(feet, feet, entry.lastTrapCheckMs,
                LAUNCH_WINDOW_MS / BotPhysicsEngine.cfg.TICK_MS);
    }

    static boolean waitForLaunch(BotMovementState entry, BotNavigationGraph.Edge edge) {
        if (entry.mobHitCooldownMs > 0) return false;
        var traps = ObserverTracker.traps(entry.bot.getMap());
        if (traps == null) return false;
        Point feet = entry.bot.getPosition();
        int tick = BotPhysicsEngine.cfg.TICK_MS;
        boolean blocked;
        if (edge.type == BotNavigationGraph.EdgeType.TELEPORT) {
            // Blinks skip the intervening space. Allow time to move off the arrival point.
            Point landing = new Point(feet.x + edge.endPoint.x - edge.startPoint.x, edge.endPoint.y);
            blocked = traps.blocksLine(landing, landing, entry.lastTrapCheckMs + tick, REACTION_MS / tick);
        } else {
            blocked = jumpBlocked(entry, traps, feet, edge);
        }
        // Stacked spikes can extend together. Leave immediately if the launch
        // platform is about to become dangerous too.
        return shouldWait(entry, traps, feet, edge, blocked, LAUNCH_WINDOW_MS);
    }

    private static boolean jumpBlocked(BotMovementState entry, BotMapTrapProvider traps, Point feet,
                                       BotNavigationGraph.Edge edge) {
        Point from = new Point(feet), to = new Point(feet);
        float gravity = BotPhysicsEngine.gravityPerTick();
        float maxFall = BotPhysicsEngine.maxFallPerTick();
        float vy = -BotPhysicsEngine.jumpForcePerTick(entry.movementProfile);
        var map = entry.bot.getMap();
        int brakeDir = edge.brakeInAir ? -Integer.signum(edge.launchStepX) : 0;
        double vx = edge.launchStepX;
        double x = feet.x, y = feet.y;
        // Launch sets the velocity; the first airborne step follows one tick later.
        int tick = BotPhysicsEngine.cfg.TICK_MS;
        long now = entry.lastTrapCheckMs + tick;
        for (int elapsed = tick; elapsed < LAUNCH_WINDOW_MS; elapsed += tick) {
            if (brakeDir != 0) vx = BotPhysicsEngine.steeredAirStep(map, entry.movementProfile, vx, brakeDir);
            x += vx;
            to.x = (int) Math.round(x);
            y += vy + 0.5f * gravity;
            vy = Math.min(vy + gravity, maxFall);
            to.y = (int) Math.round(y);
            boolean landed = vy > 0 && to.y >= edge.endPoint.y;
            if (landed) to.y = edge.endPoint.y;
            if (traps.firstHit(from, to, now, now + tick) != null) return true;
            // The next move needs a decision tick. Don't land just as a spike extends.
            if (landed) return traps.blocksLine(to, to, now + tick, REACTION_MS / tick);
            from.setLocation(to);
            now += tick;
        }
        return false;
    }

    private static boolean shouldWait(BotMovementState entry, BotMapTrapProvider traps, Point feet,
                                      BotNavigationGraph.Edge launch, boolean blocked, int safeMs) {
        if (!blocked) {
            entry.trapWarning = null;
            return false;
        }
        long now = entry.lastTrapCheckMs;
        var warning = entry.trapWarning;
        if (warning == null || warning.launch != launch) {
            warning = new Warning(now, launch);
            entry.trapWarning = warning;
        }
        long age = now - warning.since;
        if (age >= MAX_WAIT_MS || (launch == null && age < REACTION_MS)) return false;
        // Waiting inside a javelin's lane or on an extending spike would guarantee a hit.
        if (traps.blocksLine(feet, feet, now, safeMs / BotPhysicsEngine.cfg.TICK_MS)) return false;
        return hold(entry);
    }

    private static boolean hold(BotMovementState entry) {
        // A deliberate pause must not count towards replanning or a forced dismount.
        entry.moveProgressAtMs = entry.lastTrapCheckMs;
        entry.stuckMs = 0;
        entry.navBlockedPosTicks = 0;
        entry.climbStallY = Integer.MIN_VALUE;
        if (entry.climbing) BotPhysicsEngine.holdClimb(entry, entry.bot);
        else BotPhysicsEngine.idleOnGround(entry, entry.bot);
        BotMovementManager.broadcastMovement(entry);
        return true;
    }
}
