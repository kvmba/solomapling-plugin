package soloMapling.ArtificialPlayer.BotTypes.Expedition;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.inventory.WeaponType;
import org.gms.constants.skills.ChiefBandit;
import org.gms.constants.skills.Crusader;
import org.gms.constants.skills.DragonKnight;
import org.gms.constants.skills.Hermit;
import org.gms.constants.skills.Magician;
import org.gms.constants.skills.Pirate;
import org.gms.constants.skills.Ranger;
import org.gms.constants.skills.Sniper;
import org.gms.constants.skills.WhiteKnight;
import org.gms.scripting.event.EventInstanceManager;
import org.gms.server.maps.MapleMap;
import org.gms.server.maps.Portal;
import org.gms.server.maps.Reactor;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.PartyQuest.PqActions;
import soloMapling.ArtificialPlayer.PartyQuest.PqStageChat;

import java.awt.Point;

import static soloMapling.ArtificialPlayer.BotHelpers.isBot;

/** The captain opens the boss waves. Each profession handles its own sigils and weapon. */
public final class CrimsonwoodPQBot extends ExpeditionPQBot {
    private static final int ENTRANCE = 610030100;
    private static final int SIGILS = 610030200;
    private static final int TOWER = 610030300;
    private static final int WIND = 610030400;
    private static final int ARMORY = 610030500;
    public static final int MAGE_TRIAL = 610030521;
    public static final int THIEF_TRIAL = 610030530;
    private static final int BOSS = 610030600;
    private static final int PASSAGE = 610030700;
    private static final int BONUS = 610030800;
    private static final int[] PIRATE_WEAPON = {4001260};

    // Slot order is shared by the sigils, glpqPortal00..04 and the five weapon pedestals.
    private enum Role {
        WARRIOR("in01", 610030510, 9201107, 4001259, 1150),
        ARCHER("in02", 610030540, 9201108, 4001258, 1305),
        MAGE("in03", MAGE_TRIAL, 9201109, 4001257, 912),
        THIEF("in04", THIEF_TRIAL, 9201110, 4001256, 1438),
        PIRATE("in05", 610030550, 0, PIRATE_WEAPON[0], 1350);

        final String door;
        final int room, npc, item, dropX;

        Role(String door, int room, int npc, int item, int dropX) {
            this.door = door;
            this.room = room;
            this.npc = npc;
            this.item = item;
            this.dropX = dropX;
        }

        static Role forJob(Job job) {
            return switch (job.getJobNiche()) {
                case 1 -> WARRIOR;
                case 2 -> MAGE;
                case 3 -> ARCHER;
                case 4 -> THIEF;
                case 5 -> PIRATE;
                default -> throw new IllegalArgumentException("No Crimsonwood trial for " + job);
            };
        }
    }

    private final Role role;
    private boolean climbed;

    public CrimsonwoodPQBot(Character character) {
        super(character, Raid.CRIMSONWOOD);
        dialoguePath = PARTY_QUEST_DIALOGUE_PATH;
        botType = "CrimsonwoodPQBot";
        role = Role.forJob(character.getJob());
    }

    @Override
    protected boolean isInsideQuest(int mapId) {
        return mapId >= ENTRANCE && mapId <= BONUS;
    }

    @Override
    protected boolean isFollowingLeader() {
        int here = getChr().getMapId();
        // The party may be split among five different trials; never chase the captain into theirs.
        var instance = getChr().getEventInstance();
        return instance != null && instance == getChr().getMap().getEventInstance() && open(instance, here)
                && (here != ARMORY || partyLeader().getMapId() >= BOSS);
    }

    @Override
    protected Portal forwardPortal(int leaderMapId) {
        var room = getChr().getMap();
        int here = room.getId();
        if (leaderMapId <= here) return null;
        return room.getPortal(here == TOWER ? "next01" : "next00");
    }

    private static boolean open(EventInstanceManager instance, int room) {
        return switch (room) {
            case ENTRANCE -> instance.getIntProperty("glpq1") != 0;
            case SIGILS -> instance.getIntProperty("glpq2") == 5;
            case TOWER -> instance.getIntProperty("glpq3") >= 5 && instance.getIntProperty("glpq3_p") >= 5;
            case WIND -> instance.getIntProperty("glpq4") >= 5;
            case ARMORY -> instance.getIntProperty("glpq5") >= 5;
            case BOSS -> instance.getIntProperty("glpq6") >= 3;
            case PASSAGE -> true;
            default -> false;
        };
    }

    @Override
    protected void combatSweep(Character bot) {
        if (bot.getMapId() == BONUS || bot.getMapId() == role.room && (role == Role.THIEF || role == Role.PIRATE)) {
            if (PqActions.reactorBeatArmed(bot)) PqActions.workReactorOnBeat(bot);
            return;
        }
        super.combatSweep(bot);
    }

    @Override
    protected boolean fightsOnSweep() {
        var bot = getChr();
        var room = bot.getMap();
        var instance = room.getEventInstance();
        if (instance == null || instance != bot.getEventInstance() || instance.isEventCleared()) return false;
        int here = room.getId();
        if (room.getSpawnedMonstersOnMap() == 0) return false;
        if (here == role.room) return role != Role.PIRATE && role != Role.THIEF && hasPlayerInRun();
        return (here == BOSS || here == ENTRANCE) && hasFightingPartner(instance.getLeader());
    }

    @Override
    protected String questChatPool(Beat beat) {
        if (beat == Beat.WORKING && (getChr().getMapId() != BOSS || !fightsOnSweep())) return null;
        return questName;
    }

    @Override
    protected boolean workStage() {
        Character bot = getChr();
        MapleMap room = bot.getMap();
        var instance = room.getEventInstance();
        if (!ready(instance)) return false;
        int here = room.getId();
        if (here == BONUS) {
            if (!hasPlayerInRunRoom(BONUS)) {
                settleExitPortal("out00");
                return false;
            }
            if (!PqActions.workBonusBoxes(bot, room, 6102002, 6102005)) waitAtDoor(bot, room, "out00");
        } else if (open(instance, here)) {
            if (here == BOSS) sayStageClearOnce(BOSS);
            waitAtDoor(bot, room, here == TOWER ? "next01" : "next00");
        } else if (here == role.room) {
            trial(bot, room, instance);
        } else switch (here) {
            case ENTRANCE -> {
                if (PqStageChat.isRoomSpeaker(this)) PqActions.walkThroughPortal(bot, room.getPortal("next01"));
                else if (fightsOnSweep()) fight(bot);
                else waitAtDoor(bot, room, "next00");
            }
            case SIGILS, TOWER, WIND -> sigils(bot, room, instance);
            case ARMORY -> armory(bot, room, instance);
            case BOSS -> {
                if (fightsOnSweep()) fight(bot);
                else {
                    int wave = instance.getIntProperty("glpq6");
                    cue(wave == 0 ? "guards" : wave == 1 ? "masters" : "report");
                    PqActions.waitNearStageNpc(bot, 9201115);
                }
            }
        }
        return false;
    }

    private void sigils(Character bot, MapleMap room, EventInstanceManager instance) {
        int here = room.getId();
        boolean wind = here == WIND;
        cue(wind ? "wind" : here == TOWER ? "tower" : "sigils");
        int id = (wind ? 6109016 : 6109000) + role.ordinal();
        for (var seal : room.getReactorsByIdRange(id, id)) {
            // Stage four shuffles the enabled copies alongside inactive and decoy reactors.
            if (!seal.isActive() || seal.getReactorType() != 5) continue;
            int sigilSkill = sigilSkill(bot, seal);
            if (sigilSkill == 0) continue;
            var approach = PqActions.approachReactor(bot, room, seal.getObjectId(), false, false);
            if (approach == PqActions.Approach.STUCK) continue;
            if (approach == PqActions.Approach.IN_POSITION && !status().blocksSkills()) {
                boolean cast = switch (sigilSkill) {
                    case Magician.MAGIC_CLAW -> BotAttack.magicSwing(bot, sigilSkill);
                    case Ranger.STRAFE, Sniper.STRAFE, Hermit.AVENGER -> BotAttack.rangedSwing(bot, sigilSkill);
                    default -> BotAttack.skillSwing(bot, sigilSkill);
                };
                if (cast && bot.getMap() == room && seal.isActive() && seal.getReactorType() == 5) {
                    seal.hitReactor(false, bot.getPosition().x, (short) 0, sigilSkill, bot.getClient());
                }
            }
            return;
        }
        // next00 returns to the same map and credits one ascent; next01 is the actual exit.
        if (here == TOWER && !climbed && instance.getIntProperty("glpq3_p") < 5) {
            var top = room.getPortal("next00");
            if (PqActions.walkToPortal(bot, top) && bot.getMap() == room) {
                int before = instance.getIntProperty("glpq3_p");
                PqActions.enterPortal(bot, top);
                climbed = instance.getIntProperty("glpq3_p") > before;
            }
        } else waitAtDoor(bot, room, here == TOWER ? "next01" : "next00");
    }

    private static int sigilSkill(Character bot, Reactor seal) {
        // Use direct attacks only. Some WZ alternatives are buffs, summons or require dropped mesos.
        var skills = seal.getStats().getActiveSkills(seal.getState(), (byte) 0);
        if (skills == null) return 0;
        for (int skill : skills) {
            if (!bot.getJob().isA(Job.getById(skill / 10000))) continue;
            switch (skill) {
                case Crusader.SHOUT, WhiteKnight.CHARGE_BLOW, Magician.MAGIC_CLAW, Ranger.STRAFE,
                        Sniper.STRAFE, Hermit.AVENGER, ChiefBandit.BAND_OF_THIEVES, Pirate.FLASH_FIST -> {
                    return skill;
                }
                case DragonKnight.SPEAR_DRAGON_FURY, DragonKnight.POLE_ARM_DRAGON_FURY -> {
                    var weapon = BotAttack.resolveEquippedWeaponType(bot);
                    if (skill == DragonKnight.POLE_ARM_DRAGON_FURY
                            ? weapon == WeaponType.POLE_ARM_SWING || weapon == WeaponType.POLE_ARM_STAB
                            : weapon == WeaponType.SPEAR_SWING || weapon == WeaponType.SPEAR_STAB) return skill;
                }
            }
        }
        return 0;
    }

    private boolean claimed(EventInstanceManager instance) {
        return (instance.getIntProperty("glpq5_room") & (1 << getChr().getJob().getJobNiche())) != 0;
    }

    private void armory(Character bot, MapleMap room, EventInstanceManager instance) {
        cue("weapons");
        var pedestal = room.getReactorById(6109005 + role.ordinal());
        if (pedestal != null && pedestal.getReactorType() == 100) {
            if (PqActions.countItem(bot, role.item) > 0) {
                // The weapon sockets are offset from the sprites. MapleMap searches 85px above a drop.
                var origin = new Point(role.dropX, pedestal.getArea().y + 85);
                PqActions.feedReactorStep(bot, pedestal, role.item, origin);
                return;
            }
            if (!claimed(instance) && PqActions.findReactorOffering(room, pedestal.getArea(), role.item, 1) == null
                    && ownsTrial(bot, instance)) {
                PqActions.walkThroughPortal(bot, room.getPortal(role.door));
                return;
            }
        }
        waitAtDoor(bot, room, "next00");
    }

    private boolean ownsTrial(Character bot, EventInstanceManager instance) {
        for (Character peer : instance.getPlayers()) {
            if (peer == bot || !peer.isAlive() || peer.getJob().getJobNiche() != bot.getJob().getJobNiche()) continue;
            if (peer.getMapId() == role.room || PqActions.countItem(peer, role.item) > 0
                    || peer.getMapId() == ARMORY && isBot(peer) && peer.getId() < bot.getId()) return false;
        }
        return true;
    }

    private void trial(Character bot, MapleMap room, EventInstanceManager instance) {
        if (PqActions.countItem(bot, role.item) > 0 || claimed(instance) || instance.getIntProperty("glpq5") >= 5) {
            PqActions.clearReactorBeat(bot.getId());
            PqActions.walkThroughPortal(bot, room.getPortal("out00"));
        } else if (role == Role.PIRATE) {
            if (PqActions.collectReactorLoot(bot, PIRATE_WEAPON) == PqActions.LootBeat.NONE) {
                PqActions.workActiveReactors(bot, room, 6102001);
            }
        } else if (role == Role.THIEF) {
            if (!PqActions.workActiveReactors(bot, room, 6108004)) PqActions.talkTo(bot, role.npc);
        } else if (room.getSpawnedMonstersOnMap() == 0) {
            PqActions.talkTo(bot, role.npc);
        } else {
            fight(bot);
        }
    }

    @Override
    protected void releaseRoomState() {
        climbed = false;
        super.releaseRoomState();
    }
}
