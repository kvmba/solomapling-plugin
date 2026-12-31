package soloMapling.ArtificialPlayer.BotTypes.Balrog;

import org.gms.server.life.Monster;

public final class BalrogPqData {
    public static final int LOBBY = 105100100;
    public static final int BATTLE = 105100300;
    public static final int REWARD = 105100301;

    private BalrogPqData() {}

    public static boolean isQuestRoom(int mapId) {
        return mapId == BATTLE || mapId == REWARD;
    }

    // BalrogBattle releases the second claw on a timer and unmasks the body after both claws die.
    public static boolean isInactive(int mapId, Monster mob) {
        if (mapId != BATTLE) return false;
        return switch (mob.getId()) {
            case 8830000 -> mob.isFake();
            case 8830003, 8830004, 8830005, 8830006 -> true; // seal, claw remnants, timed placeholder
            default -> false;
        };
    }
}
