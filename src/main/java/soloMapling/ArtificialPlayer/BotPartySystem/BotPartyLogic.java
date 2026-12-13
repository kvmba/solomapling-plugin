package soloMapling.ArtificialPlayer.BotPartySystem;

import org.gms.client.Character;
import org.gms.net.server.world.Party;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotCommandsPack.SocialCommands;
import soloMapling.ArtificialPlayer.BotDialogueHandler;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

public class BotPartyLogic {

    /** Speak once on both channels before travel can move the bot off the hunting map. */
    public static boolean announceTownTrip(Character bot, int destinationMapId) {
        Party party = bot.getParty();
        MapleMap field = bot.getMap();
        if (party == null || field == null || field.getId() == destinationMapId || field.isTown()
                || !GCMovement.isGrinding(bot)) {
            return false;
        }
        for (Character player : field.getRealPlayers()) {
            if (player.getParty() != party || player.getMap() != field) {
                continue;
            }
            String line = BotDialogueHandler.getRandomResolvedLine(
                    "TrainingBotDialogue.yaml", "TrainingBot", "PartyTownTrip", bot, player);
            if (line == null) {
                return false;
            }
            SocialCommands.BotReplyParty(bot, line);
            SocialCommands.BotFullChat(bot, field, line);
            return true;
        }
        return false;
    }

    // Poll method for a bot's state machine tick. Accepts any pending invite.
    // Later we can layer blocklist / whitelist / leader-only checks here, mirroring BotTradeLogic.
    public static boolean checkPartyQueue(Character fakechar) {
        if (!BotPartyQueue.getInstance().hasPendingInvite(fakechar)) {
            return false;
        }
        return BotPartyCommands.botAcceptPartyInvite(fakechar);
    }
}
