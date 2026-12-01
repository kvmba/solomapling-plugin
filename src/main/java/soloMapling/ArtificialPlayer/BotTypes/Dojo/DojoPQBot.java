package soloMapling.ArtificialPlayer.BotTypes.Dojo;

import org.gms.client.Character;
import org.gms.constants.id.MapId;
import org.gms.net.server.world.PartyCharacter;
import org.gms.server.maps.Portal;
import soloMapling.ArtificialPlayer.BotGeneration;
import soloMapling.ArtificialPlayer.PartyQuest.PartyQuestBot;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import java.util.List;

/**
 * Coaches a party up the Mu Lung Dojo.
 *
 * <p>A tower of bosses and nothing else: each room is a fight, the door to the next opens when
 * the room is clear, and the party climbs until it runs out of time or people. So the bot adds
 * damage and stays with the group, and the interesting part of this quest is not in the bot at
 * all - it is in getting in.
 *
 * <p>Entry is the risky step, and this bot deliberately does not attempt it. The channel hands
 * out five party slots as a shared resource and a bot party would occupy one a player party
 * then cannot have; and the level rule is a spread of thirty rather than a range, so a bot
 * added carelessly can block an otherwise legal party from entering. Both are decisions for
 * whoever is assembling the party, not for a bot to take on its own.
 */
public class DojoPQBot extends PartyQuestBot {

    private static final int CLEAR_MAP = 925020003;

    public DojoPQBot(Character character) {
        super(character);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "DojoPQBot";
        questName = "Dojo";
        // The tower's spawns and the party warps resolve their player through
        // client.getPlayer(), so this bot needs a client of its own.
        BotGeneration.adoptPrivateClient(character);
    }

    @Override
    public void updateState() {
        super.updateState();
        if (checkIfNotRunningOrPaused()) {
            return;
        }
        tickPartyQuest();
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return DojoPqData.isPartyDojo(mapId) || mapId == MapId.DOJO_EXIT || mapId == CLEAR_MAP;
    }

    @Override
    protected boolean runsOnOwnClock() {
        return true;
    }

    @Override
    protected Portal forwardPortal(int leaderMapId) {
        var map = getChr().getMap();
        int here = map.getId();
        return (leaderMapId > here && (leaderMapId - here) % 100 == 0
                || leaderMapId == CLEAR_MAP && here / 100 % 100 == 38)
                ? map.getPortal("out001") : null;
    }

    @Override
    protected int lobbyMapId() {
        return DojoPqData.DOJO_HALL;
    }

    @Override
    protected boolean canRecruitWith(Character player) {
        if (player == null) return true;
        var party = player.getParty();
        var levels = party == null ? List.of(player.getLevel())
                : party.getMembers().stream().map(PartyCharacter::getLevel).toList();
        return !DojoPqData.wouldBlockParty(getChr().getLevel(), levels);
    }

    @Override
    protected String questChatPool(Beat beat) {
        int room = getChr().getMapId();
        if (room == CLEAR_MAP || room == MapId.DOJO_EXIT || beat == Beat.WORKING && !hasLiveQuestMonster()) return null;
        return questName;
    }

    @Override
    protected boolean workStage() {
        var map = getChr().getMap();
        if (map.getId() == MapId.DOJO_EXIT || map.getId() == CLEAR_MAP) {
            settleExitPortal("out00");
            return false;
        }
        // The dojo's rooms are one boss each and the door opens when it is down, so there is
        // nothing to read - just fight while anything is standing.
        if (!map.getMonsters().isEmpty()) {
            PqActions.seekAndAttack(getChr());
        }
        return false;
    }
}
