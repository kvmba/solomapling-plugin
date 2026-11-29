package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;

import java.awt.Point;

/*
 * Client-free portal entry for the (clientless) dynamic bots.
 *
 * All SoloMapling bots share a single BotClient, so portal.enterPortal(client)
 * would warp whatever character that shared client currently points at — not this bot. The
 * dynamic engine therefore never touches a client: it resolves the destination map + target portal
 * straight off the SERVER (map -> channel -> map factory) and changeMaps the bot
 * Character directly. Mirrors WarpCommands.botWarpMapOnPortal (the recorded engine's
 * approach).
 */
// Ported from GreenCatMS. Credit: NutNNut.
final class GCPortals {
    // Match the host's ChangeMapHandler, including portals above their approach floor.
    private static final int MAX_ENTRY_DISTANCE_SQ = 400_000;

    private GCPortals() {
    }

    static boolean withinEntryRange(Point entrance, int x, int y) {
        return entrance.distanceSq(x, y) <= MAX_ENTRY_DISTANCE_SQ;
    }

    /* Step a bot through a nearby portal to its destination. */
    static boolean enter(Character bot, Portal portal) {
        if (bot == null || portal == null || bot.getMap() == null) {
            return false;
        }
        if (GCTravel.isDead(bot)) {
            return false; // a corpse does not step through portals — see GCTravel.isDead
        }
        Point feet = bot.getPosition();
        if (!withinEntryRange(portal.getPosition(), feet.x, feet.y)) {
            return false;
        }

        int targetMapId = portal.getTargetMapId();
        try {
            MapleMap to = bot.getEventInstance() == null
                    ? bot.getMap().getChannelServer().getMapFactory().getMap(targetMapId)
                    : bot.getEventInstance().getMapInstance(targetMapId);
            if (to == null) {
                bot.changeMap(targetMapId);
                return true;
            }
            Portal pto = to.getPortal(portal.getTarget());
            if (pto == null) {
                pto = to.getPortal(0); // fallback for a missing named target portal
            }
            bot.changeMap(to, pto);
            return true;
        } catch (Exception e) {
            try {
                bot.changeMap(targetMapId); // any resolution/lifecycle hiccup -> plain warp
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }
}
