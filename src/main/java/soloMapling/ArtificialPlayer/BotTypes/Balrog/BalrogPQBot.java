package soloMapling.ArtificialPlayer.BotTypes.Balrog;

import org.gms.client.Character;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.ExpeditionPQBot;
import soloMapling.ArtificialPlayer.BotTypes.Expedition.Raid;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

public final class BalrogPQBot extends ExpeditionPQBot {
    private static final int EXIT_NPC = 1061018;

    public BalrogPQBot(Character character) {
        super(character, Raid.BALROG);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "BalrogPQBot";
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return BalrogPqData.isQuestRoom(mapId);
    }

    @Override
    protected boolean fightsOnSweep() {
        var room = getChr().getMap();
        var instance = room.getEventInstance();
        return room.getId() == BalrogPqData.BATTLE && instance != null && instance == getChr().getEventInstance()
                && !instance.isEventCleared() && hasFightingPartner(instance.getLeader());
    }

    @Override
    protected String questChatPool(Beat beat) {
        return beat == Beat.CLEAR || fightsOnSweep() ? questName : null;
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        var room = bot.getMap();
        var instance = room.getEventInstance();
        if (instance == null || instance != bot.getEventInstance()) {
            returnToLobby("the expedition ended");
        } else if (room.getId() == BalrogPqData.REWARD) {
            // The exit script awards an item. Let players use it and leave via the normal bot cleanup.
            settleExitPortal("out99");
        } else if (instance.isEventCleared()) {
            sayStageClearOnce(BalrogPqData.BATTLE);
            PqActions.stopHunting(bot);
            followToBonus(EXIT_NPC, BalrogPqData.REWARD);
        } else {
            // The host can warp a member before its leader. Give the first empty tick to entry.
            boolean accompanied = hasFightingPartner(instance.getLeader());
            if (shouldLeaveBonusRoom(accompanied)) {
                returnToLobby("the players left Balrog's tomb");
            } else if (accompanied) {
                fight(bot);
            }
        }
        return false;
    }
}
