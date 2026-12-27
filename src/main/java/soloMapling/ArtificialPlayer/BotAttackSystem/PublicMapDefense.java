package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapleMap;
import soloMapling.ArtificialPlayer.BotChatterSystem.BotChatter;
import soloMapling.ArtificialPlayer.BotGrindSystem.CombatSpacing;
import soloMapling.ArtificialPlayer.BotGrindSystem.SpotFinder;
import soloMapling.ArtificialPlayer.BotHealthSystem.BotPotionSim;
import soloMapling.ArtificialPlayer.BotMovementSystem.MovementCommands;
import soloMapling.ArtificialPlayer.BotSM;
import soloMapling.ArtificialPlayer.BotTypes.Carnival.CarnivalPqData;
import soloMapling.ArtificialPlayer.BotWanderSystem.BotWanderSystem;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;
import soloMapling.ArtificialPlayer.PartyQuest.PqRecruitPoints;
import soloMapling.companion.CompanionRoster;

import java.awt.Point;

import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.FreeMarketValues.FM_ENTRANCE;
import static soloMapling.ArtificialPlayer.BotMovementSystem.MovementStructures.MovementEnums.FreeMarketValues.FM_ROOM_22;

/** Temporary combat on the bot's own macro tick, without switching its role or joining a grind. */
public final class PublicMapDefense {
    private static final int CHASE_LEASH_PX = 40;
    private volatile MapleMap defending; // ambient actions also check from other bots' ticks
    private Point chaseGoal;
    private Point escapeGoal;
    private boolean temporaryMovement;

    public boolean isActive() {
        return defending != null;
    }

    public static boolean isPublicArea(MapleMap map) {
        if (map.getEventInstance() != null) return false;
        int id = map.getId();
        if (map.isTown() || (id >= FM_ENTRANCE && id <= FM_ROOM_22)
                || id == PqRecruitPoints.ORBIS.recruitMap() || CarnivalPqData.isHall(id)) return true;
        for (int i = 0, n = PqRecruitPoints.ALL.size(); i < n; i++) {
            if (PqRecruitPoints.ALL.get(i).recruitMap() == id) return true;
        }
        return false;
    }

    public boolean tick(BotSM owner, BotPotionSim potions) {
        Character bot = owner.getChr();
        MapleMap map = bot.getMap();
        Monster target = nearbyThreat(owner, bot, map);
        boolean threatened = target != null && bot.getMap() == map;
        if (isActive() && (!threatened || defending != map)) finish(bot);
        if (!threatened) return false;
        Point approach = null;
        if (!isActive()) {
            // A monster on an isolated ledge must not keep cancelling a shop walk or a stroll.
            approach = approachTo(bot, map, target);
            if (approach == null && BotAttackDriver.targetsInReach(bot).isEmpty()) return false;
            defending = map;
            BotChatter.release(bot);
            BotWanderSystem.setCombatHold(bot, true);
            if (bot.getChair() > 0) MovementCommands.botCancelChair(bot);
            GCMovement.setRestHold(bot, false);
            GCMovement.stop(bot);
        }
        potions.tick(bot);
        var status = owner.status();
        if (status.isFrozen()) return true;
        boolean needsDriver = !GCMovement.isEnabled(bot);
        escapeGoal = CombatSpacing.escapeCorner(bot, escapeGoal);
        if (escapeGoal != null) {
            temporaryMovement |= needsDriver;
            chaseGoal = escapeGoal;
            return true;
        }
        if (status.sealPreventsAttack(bot.getJob()) || GCMovement.isAttacking(bot)
                || System.currentTimeMillis() < BotAttackDriver.nextAttackEpochMs(bot.getId())) return true;

        if (BotAttackDriver.botAttack(bot).hit()) {
            stopChase(bot);
            return true;
        }
        // A jump or climb is not a new pathfinding origin. Let the accepted move land.
        if (chaseGoal != null && GCMovement.hasMoveTarget(bot) && !GCMovement.isSettled(bot)) return true;
        if (approach == null) approach = approachTo(bot, map, target);
        if (approach != null) {
            Point goal = GCMovement.moveTracking(bot, approach.x, approach.y, CHASE_LEASH_PX);
            if (goal != null) {
                temporaryMovement |= needsDriver;
                chaseGoal = goal;
                return true;
            }
        }
        finish(bot);
        return false;
    }

    private static Point approachTo(Character bot, MapleMap map, Monster nearest) {
        Point goal = walkableGround(bot, map, nearest.getPosition());
        if (goal != null) return goal;

        // Only search beyond the closest threat when the navigation graph rules it out.
        Point from = bot.getPosition();
        double best = Double.MAX_VALUE;
        for (Monster mob : map.getAllMonsters()) {
            if (mob == nearest || !SpotFinder.isHostile(mob)) continue;
            Point pos = mob.getPosition();
            if (pos == null || Math.abs(pos.x - from.x) > BotAttackDriver.SEEK_RANGE
                    || Math.abs(pos.y - from.y) > BotAttackDriver.SEEK_RANGE) continue;
            double distance = from.distanceSq(pos);
            if (distance >= best) continue;
            Point ground = walkableGround(bot, map, pos);
            if (ground != null) {
                best = distance;
                goal = ground;
            }
        }
        return goal;
    }

    private static Point walkableGround(Character bot, MapleMap map, Point pos) {
        Point ground = GCMovement.groundPointBelow(map, pos.x, pos.y);
        if (ground == null) ground = pos;
        return GCMovement.canPathTo(bot, ground.x, ground.y) ? ground : null;
    }

    private static Monster nearbyThreat(BotSM owner, Character bot, MapleMap map) {
        if (map == null || map.getSpawnedMonstersOnMap() <= 0 || !owner.getRunning()) return null;
        BotSM.BotState state = owner.getState();
        if ((state != BotSM.BotState.RUNNING && state != BotSM.BotState.IDLE)
                || !owner.checkMainPlayersOnMap() || !isPublicArea(map)
                || !bot.isAlive() || bot.getEventInstance() != null || CompanionRoster.isCompanion(bot.getId())
                || bot.getTrade() != null || bot.getPlayerShop() != null || bot.getHiredMerchant() != null
                || bot.getMiniGame() != null || GCMovement.isTraveling(bot) || GCMovement.isFollowing(bot)) return null;
        return SpotFinder.nearestHostileCrossLedge(map, bot.getPosition(),
                BotAttackDriver.SEEK_RANGE, BotAttackDriver.SEEK_RANGE);
    }

    public void finish(Character bot) {
        stopChase(bot);
        if (temporaryMovement) {
            GCMovement.disableIfIdle(bot);
            temporaryMovement = false;
        }
        BotWanderSystem.setCombatHold(bot, false);
        defending = null;
    }

    private void stopChase(Character bot) {
        if (chaseGoal != null && defending == bot.getMap()) {
            GCMovement.stopIfTarget(bot, chaseGoal);
        }
        chaseGoal = null;
        escapeGoal = null;
    }
}
