package soloMapling.ArtificialPlayer.BotTypes.Expedition;

import org.gms.client.Character;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.life.Monster;
import org.gms.server.maps.Portal;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;

import java.util.function.Predicate;

/** Item offerings and reward conversations belong to the player. */
public final class BossRaidBot extends ExpeditionPQBot {
    private static final int FIRST_HEAD = 240060000;
    private static final int SECOND_HEAD = 240060100;
    private static final int CAVE = 240060200;
    private static final int SHOWA_BONUS = 801040101;
    private static final Predicate<Monster> SHOWA_BOSSES = mob ->
            mob.getId() == 9400112 || mob.getId() == 9400113 || mob.getId() == 9400300;

    public BossRaidBot(Character character) {
        super(character, Raid.forLobby(character.getMapId()));
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "BossRaidBot";
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return Raid.bossRoom(mapId) == raid;
    }

    @Override
    protected boolean isFollowingLeader() {
        var instance = getChr().getEventInstance();
        return raid == Raid.HORNTAIL && instance != null && instance == getChr().getMap().getEventInstance()
                && headDefeated(instance, getChr().getMapId());
    }

    @Override
    protected Portal forwardPortal(int leaderMapId) {
        var map = getChr().getMap();
        return map.getId() < leaderMapId ? map.getPortal("next00") : null;
    }

    private static boolean headDefeated(EventInstanceManager instance, int room) {
        return (room == FIRST_HEAD || room == SECOND_HEAD)
                && instance.getIntProperty("defeatedHead") >= (room == FIRST_HEAD ? 1 : 2);
    }

    @Override
    protected boolean fightsOnSweep() {
        var room = getChr().getMap();
        var instance = room.getEventInstance();
        return instance != null && instance == getChr().getEventInstance()
                && (!instance.isEventCleared() || room.getId() == SHOWA_BONUS)
                && !headDefeated(instance, room.getId()) && hasFightingPartner(instance.getLeader());
    }

    @Override
    protected String questChatPool(Beat beat) {
        if (beat == Beat.WORKING && (getChr().getMapId() == SHOWA_BONUS || !fightsOnSweep()
                || !hasTarget(getChr().getMap().getAllMonsters()))) return null;
        return questName;
    }

    private boolean hasTarget(Iterable<Monster> monsters) {
        for (var mob : monsters) {
            if (mob.isAlive() && PqActions.huntFilterAdmits(getChr(), mob)) return true;
        }
        return false;
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        var room = bot.getMap();
        var instance = room.getEventInstance();
        if (!ready(instance)) return false;
        int here = room.getId();
        if (here == SHOWA_BONUS) {
            if (hasPlayerInRunRoom(here) && hasTarget(room.getAllMonsters())) {
                cue("machine");
                fight(bot);
            } else settleRewardRoom(9120203);
            return false;
        }
        if (instance.isEventCleared()) {
            PqActions.stopHunting(bot);
            PqActions.setHuntFilter(bot, null);
            sayStageClearOnce(here);
            if (raid == Raid.SHOWA) followToBonus(9120202, SHOWA_BONUS);
            else settleRewardRoom(switch (raid) {
                case ZAKUM -> 2030010;
                case HORNTAIL -> 2083002;
                case PINK_BEAN -> 2141002;
                case SCARGA -> 9201134;
                default -> throw new IllegalStateException(questName);
            });
            return false;
        }
        if (headDefeated(instance, here)) {
            cue(here == FIRST_HEAD ? "second" : "cave");
            waitAtDoor(bot, room, "next00");
            return false;
        }
        if (!hasFightingPartner(instance.getLeader())) {
            PqActions.stopHunting(bot);
            return false;
        }
        var monsters = room.getAllMonsters();
        if (raid == Raid.SHOWA) {
            // The henchmen respawn continually, even during the three bosses.
            boolean boss = false;
            for (var mob : monsters) {
                if (mob.isAlive() && SHOWA_BOSSES.test(mob)) {
                    boss = true;
                    break;
                }
            }
            PqActions.setHuntFilter(bot, boss ? SHOWA_BOSSES : null);
            cue(boss ? "guards" : "summon");
        }
        if (hasTarget(monsters)) {
            if (raid == Raid.PINK_BEAN && room.getMonsterById(8820001) != null) cue("bean");
            if (raid == Raid.ZAKUM) {
                var body = room.getMonsterById(8800000);
                if (body != null) cue(body.isFake() ? "arms" : "body");
            }
            fight(bot);
        } else {
            PqActions.stopHunting(bot);
            if (here == CAVE) {
                var crystal = room.getReactorById(2401000);
                if (PqActions.isStrikeable(crystal)) {
                    cue("crystal");
                    // Wait for the first strike from the players before helping with the summon.
                    if (crystal.getState() > 0) PqActions.approachReactor(bot, crystal.getObjectId(), false, true);
                }
            } else if (raid == Raid.SCARGA && instance.getIntProperty("defeatedBoss") == 1) {
                cue("other");
            } else if (raid == Raid.SCARGA || raid == Raid.ZAKUM) {
                cue("summon");
            } else if (raid == Raid.PINK_BEAN) {
                cue("wave" + instance.getIntProperty("stage"));
            }
        }
        return false;
    }
}
