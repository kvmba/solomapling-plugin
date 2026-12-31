package soloMapling.ArtificialPlayer.BotTypes.Balrog;

import org.gms.client.Character;
import org.gms.server.expeditions.Expedition;
import org.gms.server.expeditions.ExpeditionType;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffDriver;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import static soloMapling.ArtificialPlayer.BotHelpers.isBot;

public final class BalrogPQBot extends PartyQuestBot {
    private static final int EXIT_NPC = 1061018;
    private Expedition registration;

    public BalrogPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "BalrogPQBot";
        questName = "BalrogBattle";
        BotGeneration.adoptPrivateClient(character);
    }

    @Override
    public void updateState() {
        super.updateState();
        if (!checkIfNotRunningOrPaused()) tickPartyQuest();
    }

    @Override
    protected int lobbyMapId() {
        return BalrogPqData.LOBBY;
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return BalrogPqData.isQuestRoom(mapId);
    }

    @Override
    protected void tickLobby(Character bot) {
        super.tickLobby(bot);
        var party = bot.getParty();
        if (party == null && registration == null) return;
        var lobby = bot.getMap();
        if (lobby.getId() != lobbyMapId() || bot.getEventInstance() != null) return;

        // NPC 1061014 can cancel and replace a registration between ticks. Only act on the live list.
        registration = null;
        var type = ExpeditionType.BALROG_NORMAL;
        Character captain = partyLeader();
        if (captain != null && captain.getMap() == lobby) requestTickWithin(500);
        for (var expedition : lobby.getChannelServer().getExpeditions()) {
            if (expedition.getType() != type || !expedition.isRegistering()
                    || expedition.getRecruitingMap() != lobby) continue;
            Character leader = expedition.getLeader();
            if (party == null || leader.getParty() != party || leader.getMap() != lobby || isBot(leader)
                    || bot.getLevel() < type.getMinLevel() || bot.getLevel() > type.getMaxLevel()) {
                if (expedition.contains(bot)) expedition.removeMember(bot);
            } else if (expedition.contains(bot) || expedition.addMemberInt(bot) == 0) {
                registration = expedition;
            }
            return;
        }
    }

    @Override
    protected boolean fightsOnSweep() {
        var room = getChr().getMap();
        var instance = room.getEventInstance();
        return room.getId() == BalrogPqData.BATTLE && instance != null && instance == getChr().getEventInstance()
                && !instance.isEventCleared() && hasFightingPartner(instance.getLeader());
    }

    private boolean hasFightingPartner(Character leader) {
        // Avoid copying the party roster on every combat sweep while the expedition leader is here.
        Character bot = getChr();
        return (leader != null && leader.getMap() == bot.getMap()
                && leader.getParty() == bot.getParty() && !isBot(leader))
                || hasPlayerInRunRoom(BalrogPqData.BATTLE);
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
            Character leader = partyLeader();
            var next = leader == null ? null : leader.getMap();
            if (next != null && next.getId() == BalrogPqData.REWARD
                    && next.getEventInstance() == instance) {
                if (PqActions.walkToNpc(bot, EXIT_NPC) && bot.getMap() == room && leader.getMap() == next) {
                    GCMovement.changeMap(bot, next, next.getPortal(0));
                }
            } else {
                PqActions.waitNearStageNpc(bot, EXIT_NPC);
            }
        } else {
            // The host can warp a member before its leader. Give the first empty tick to entry.
            boolean accompanied = hasFightingPartner(instance.getLeader());
            if (shouldLeaveBonusRoom(accompanied)) {
                returnToLobby("the players left Balrog's tomb");
            } else if (accompanied) {
                if (!status().blocksSkills()) BotBuffDriver.botBuff(bot);
                PqActions.seekAndAttack(bot);
            }
        }
        return false;
    }

    @Override
    protected void releaseRoomState() {
        if (registration != null && registration.isRegistering()) registration.removeMember(getChr());
        registration = null;
        super.releaseRoomState();
    }

    @Override
    public synchronized void stopScheduledTask() {
        super.stopScheduledTask();
        BotBuffDriver.clearBot(getChr().getId());
        PqActions.leaveEventInstance(getChr());
    }
}
