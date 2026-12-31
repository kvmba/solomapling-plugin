package soloMapling.ArtificialPlayer.BotTypes.Expedition;

import org.gms.client.Character;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.expeditions.Expedition;
import soloMapling.ArtificialPlayer.BotAttackSystem.BotBuffDriver;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;
import soloMapling.ArtificialPlayer.PartyQuest.PqStageChat;
import soloMapling.Environment.BotMessages;

import static soloMapling.ArtificialPlayer.BotHelpers.isBot;

/** Party invitations and the expedition's registration window are separate server operations. */
public abstract class ExpeditionPQBot extends PartyQuestBot {
    protected final Raid raid;
    private Expedition signup;
    private String lastCue;

    protected ExpeditionPQBot(Character character, Raid raid) {
        super(character);
        this.raid = raid;
        questName = raid.point.name();
        BotGeneration.adoptPrivateClient(character);
    }

    @Override
    public final void updateState() {
        super.updateState();
        if (!checkIfNotRunningOrPaused()) tickPartyQuest();
    }

    @Override
    protected final int lobbyMapId() {
        return raid.point.recruitMap();
    }

    @Override
    protected final void tickLobby(Character bot) {
        super.tickLobby(bot);
        var party = bot.getParty();
        if (party == null && signup == null) return;
        var lobby = bot.getMap();
        if (lobby.getId() != lobbyMapId() || bot.getEventInstance() != null) return;

        // A captain can cancel and open a new expedition between two lobby ticks.
        Expedition previous = signup;
        signup = null;
        Character captain = partyLeader();
        if (captain != null && captain.getMap() == lobby) requestTickWithin(500);
        for (var expedition : lobby.getChannelServer().getExpeditions()) {
            if (expedition.getType() != raid.type || !expedition.isRegistering()
                    || expedition.getRecruitingMap() != lobby) continue;
            Character leader = expedition.getLeader();
            if (party == null || leader.getParty() != party || leader.getMap() != lobby || isBot(leader)
                    || !raid.point.levelEligible(bot.getLevel())) {
                if (expedition.contains(bot)) expedition.removeMember(bot);
                return;
            }
            if (expedition != previous && !expedition.contains(bot)) {
                // Use the NPC's entry point: addMemberInt skips the daily boss limit.
                expedition.addMember(bot);
                if (!expedition.contains(bot)) {
                    // A full roster can reopen. Other refusals stand for this registration window.
                    if (!expedition.isRegistering() || expedition.getMembers().size() >= expedition.getMaxSize()) return;
                    leader.dropMessage(5, BotMessages.get("pq.raid.signupFailed", bot.getName()));
                }
            }
            signup = expedition;
            return;
        }
    }

    protected final boolean hasFightingPartner(Character leader) {
        Character bot = getChr();
        return (leader != null && leader.getMap() == bot.getMap()
                && leader.getParty() == bot.getParty() && !isBot(leader))
                || hasPlayerInRunRoom(bot.getMapId());
    }

    protected final void fight(Character bot) {
        if (!status().blocksSkills()) BotBuffDriver.botBuff(bot);
        PqActions.seekAndAttack(bot);
    }

    /** The exit NPC grants personal rewards. Walk up to it, then join the leader without claiming one. */
    protected final void followToBonus(int npc, int bonusId) {
        Character bot = getChr();
        var room = bot.getMap();
        Character leader = partyLeader();
        var destination = leader == null ? null : leader.getMap();
        if (destination == null || destination.getId() != bonusId
                || destination.getEventInstance() != room.getEventInstance()) {
            PqActions.waitNearStageNpc(bot, npc);
        } else if (PqActions.walkToNpc(bot, npc) && bot.getMap() == room && leader.getMap() == destination) {
            GCMovement.changeMap(bot, destination, destination.getPortal(0));
        }
    }

    /** Team warps register members one at a time. Let a human reach the instance before leaving. */
    protected final boolean ready(EventInstanceManager instance) {
        if (instance == null || instance != getChr().getEventInstance()) {
            returnToLobby("the expedition ended");
            return false;
        }
        boolean accompanied = hasPlayerInRun();
        if (shouldLeaveBonusRoom(accompanied)) returnToLobby("the players left the expedition");
        return accompanied;
    }

    /** A mechanic hint belongs to the whole instance, even when several parties enter together. */
    protected final void cue(String phase) {
        Character bot = getChr();
        if (phase.equals(lastCue) || !GCMovement.isMapObserved(bot.getMap())) return;
        lastCue = phase;
        if (PqStageChat.isRoomSpeaker(this) && PqStageChat.claimRoomLine(bot, "raid." + phase, "1")) {
            PqActions.say(bot, BotMessages.get("pq.raid." + questName + "." + phase));
        }
    }

    @Override
    protected void releaseRoomState() {
        if (signup != null && signup.isRegistering() && signup.contains(getChr())) signup.removeMember(getChr());
        signup = null;
        lastCue = null;
        PqActions.setHuntFilter(getChr(), null);
        super.releaseRoomState();
    }

    @Override
    public synchronized void stopScheduledTask() {
        super.stopScheduledTask();
        BotBuffDriver.clearBot(getChr().getId());
        PqActions.leaveEventInstance(getChr());
    }
}
