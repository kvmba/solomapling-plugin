package soloMapling.ArtificialPlayer.BotTypes;

import org.gms.client.Character;
import soloMapling.ArtificialPlayer.BotChatterSystem.BotChatter;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.time.Clock;

public abstract class FameTraderBot extends TownWandererBot {
    static final long ADVERTISEMENT_INTERVAL_MS = 10_000;
    private static final long READING_TIME_MS = 5_000;

    final Clock clock;
    long nextAdvertisementAt;
    private volatile long resumeRoamingAt;

    FameTraderBot(Character character, Clock clock) {
        super(character);
        this.clock = clock;
    }

    private boolean freeToSpeak() {
        return getRunning() && state == BotState.RUNNING && getChr().getTrade() == null
                && super.isAvailableForAmbientActions();
    }

    @Override
    public final boolean isAvailableForAmbientActions() {
        return clock.millis() >= resumeRoamingAt && freeToSpeak();
    }

    final void pauseRoaming() {
        Character bot = getChr();
        BotChatter.release(bot);
        // Stopping the wander task alone leaves its last walk in progress.
        BotWanderSystem.stop(bot);
        GCMovement.disable(bot);
    }

    abstract boolean canAdvertise();

    abstract void advertise(long now);

    private boolean stopForAdvertisement() {
        Character bot = getChr();
        // Let jumps and climbs finish: re-enabling the driver on a rope snaps it to the floor.
        if (GCMovement.isEnabled(bot) && !GCMovement.isGrounded(bot)) {
            return false;
        }
        pauseRoaming();
        return !GCMovement.isEnabled(bot); // A takeoff during the handoff defers disable until landing.
    }

    @Override
    protected final void updateTownRoutine() {
        long now = clock.millis();
        if (now >= nextAdvertisementAt && canAdvertise() && freeToSpeak() && checkMainPlayersOnMap()) {
            if (!stopForAdvertisement()) {
                requestTickWithin(100);
                return;
            }
            advertise(now);
            now = clock.millis();
            resumeRoamingAt = now + READING_TIME_MS;
        }
        if (nextAdvertisementAt > now) {
            requestTickWithin(nextAdvertisementAt - now);
        }
        if (now < resumeRoamingAt) {
            requestTickWithin(resumeRoamingAt - now);
        } else {
            super.updateTownRoutine();
        }
    }
}
