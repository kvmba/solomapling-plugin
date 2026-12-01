package soloMapling.ArtificialPlayer.BotTypes.Papulatus;

import org.gms.client.Character;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

/**
 * Fights Papulatus with a real player leading.
 *
 * <p>The shortest loop of any quest bot here, because the room has nothing to work out: it
 * starts empty, the party summons the boss by dropping an item on a reactor, and the three
 * stages revive into each other until the last one dies. So the bot fights while anything is
 * standing and waits with the party otherwise - no stage flags, no boxes, no turn-ins.
 *
 * <p>Two decisions worth stating:
 * <ul>
 *   <li>The item stays the player's. The bot cannot summon (and must not conjure the piece),
 *       so a room with no monster is a room where the party has not dropped it yet - the bot
 *       stands ready rather than inventing work.</li>
 *   <li>The bot stays until the last player leaves. The room has no exit portal;
 *       players leave individually through the tombstone NPC.</li>
 * </ul>
 */
public class PapulatusPQBot extends PartyQuestBot {

    /**
     * Whether this bot has already spent a tick inside the room during the current run.
     *
     * <p>Its only job is to keep the party's own arrival from reading as a departure. The event
     * script registers and warps the party member by member, so on the tick this bot lands the
     * first human may still be a step behind it.
     */
    private boolean seenInsideRoom;

    public PapulatusPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "PapulatusPQBot";
        questName = "PapulatusBattle";
        // The reactor's act() resolves its player through client.getPlayer() when the drop
        // fires five seconds later, so this bot needs a client of its own.
        BotGeneration.adoptPrivateClient(character);
    }

    @Override
    public void updateState() {
        super.updateState();
        if (checkIfNotRunningOrPaused()) {
            return;
        }
        // Every tick outside the room is between runs (or a run this bot has just been recruited
        // into), so the arrival grace is earned again on the next one.
        if (!isInsideQuest(getChr().getMapId())) {
            seenInsideRoom = false;
        }
        tickPartyQuest();
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return PapulatusPqData.isBossRoom(mapId);
    }

    @Override
    protected int lobbyMapId() {
        return PapulatusPqData.RECRUIT_MAP;
    }

    @Override
    protected String questChatPool(Beat beat) {
        return switch (beat) {
            case START -> !isRunCleared() && !hasLiveQuestMonster() ? questName : null;
            case WORKING -> !isRunCleared() && hasLiveQuestMonster() ? questName : null;
            default -> questName;
        };
    }

    @Override
    protected boolean workStage() {
        if (isRunCleared()) {
            settleRewardRoom(2041025);
            return false;
        }
        if (seenInsideRoom && !hasPlayerInRun()) {
            returnToLobby("the players left the run");
            return false;
        }
        seenInsideRoom = true;
        if (!getChr().getMap().getMonsters().isEmpty()) {
            // Fight what is here. The attack driver picks its own target, so the sphere, the
            // clock and the body are all just "something standing in the room" to it - and so
            // are the small darkstars the clock summons.
            PqActions.seekAndAttack(getChr());
        }
        // A room with nothing in it is either one where the party has not dropped the piece yet
        // or one whose clock just fell over. Both are "stay with them": the party is standing
        // right here, and the room has no exit portal for anyone to have walked through.
        return false;
    }

    @Override
    protected boolean fightsOnSweep() {
        return !isRunCleared();
    }

    /** Whether the run's boss is down - the quest's own clear flag. */
    private boolean isRunCleared() {
        var eim = getChr().getEventInstance();
        return eim != null && eim.isEventCleared();
    }

    @Override
    protected void releaseRoomState() {
        super.releaseRoomState();
        seenInsideRoom = false;
    }

    @Override
    public synchronized void stopScheduledTask() {
        super.stopScheduledTask();
        PqActions.leaveEventInstance(getChr());
    }
}
