package soloMapling.ArtificialPlayer.BotTypes.Expedition;

import org.gms.server.expeditions.ExpeditionType;
import org.gms.server.life.Monster;
import soloMapling.ArtificialPlayer.BotTypes.Balrog.BalrogPqData;
import soloMapling.ArtificialPlayer.PartyQuest.PqRecruitPoints;

/** A lobby supplies one six-person party within the channel's larger expedition. */
public enum Raid {
    BALROG(ExpeditionType.BALROG_NORMAL, "BalrogBattle", BalrogPqData.LOBBY, 6),
    ZAKUM(ExpeditionType.ZAKUM, "ZakumBattle", 211042400, 6),
    HORNTAIL(ExpeditionType.HORNTAIL, "HorntailBattle", 240050400, 6),
    PINK_BEAN(ExpeditionType.PINKBEAN, "PinkBeanBattle", 270050000, 6),
    SCARGA(ExpeditionType.SCARGA, "ScargaBattle", 551030100, 6),
    SHOWA(ExpeditionType.SHOWA, "ShowaBattle", 801040004, 3),
    CRIMSONWOOD(ExpeditionType.CWKPQ, "CWKPQ", 610030020, 6);

    final ExpeditionType type;
    public final PqRecruitPoints.Point point;

    Raid(ExpeditionType type, String event, int lobby, int minimum) {
        this.type = type;
        point = new PqRecruitPoints.Point(event, lobby, type.getMinLevel(), type.getMaxLevel(), minimum, 6);
    }

    static Raid forLobby(int mapId) {
        for (Raid raid : values()) {
            if (raid.point.recruitMap() == mapId) return raid;
        }
        throw new IllegalArgumentException("Unknown expedition lobby: " + mapId);
    }

    public static Raid bossRoom(int mapId) {
        return switch (mapId) {
            case 280030000 -> ZAKUM;
            case 240060000, 240060100, 240060200 -> HORNTAIL;
            case 270050100 -> PINK_BEAN;
            case 551030200 -> SCARGA;
            case 801040100, 801040101 -> SHOWA;
            default -> null;
        };
    }

    /** Also applies to splash, summons and contact damage, independently of target selection. */
    public static boolean isInactive(int mapId, Monster mob) {
        return switch (mapId) {
            case BalrogPqData.BATTLE -> BalrogPqData.isInactive(mapId, mob);
            case 280030000 -> mob.isFake();
            // Horntail's shared HP is driven by damage to its live parts.
            case 240060200 -> mob.getId() >= 8810010 && mob.getId() <= 8810018 || mob.getId() == 8810026;
            // The event script replaces the seated Bean and dormant statues between waves.
            case 270050100 -> mob.getId() == 8820000 || mob.getId() >= 8820019 && mob.getId() <= 8820023;
            case 551030200 -> mob.getId() == 9420541 || mob.getId() == 9420546;
            case 610030400 -> mob.getId() == 9400595; // indestructible wind traps
            default -> false;
        };
    }
}
