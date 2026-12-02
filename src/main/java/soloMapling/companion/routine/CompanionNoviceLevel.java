package soloMapling.companion.routine;

/**
 * Below this level, companions advance through online training without offline rewards.
 */
public final class CompanionNoviceLevel {

    public static final int VALUE = 10;

    private CompanionNoviceLevel() {
    }

    public static boolean isNovice(int level) {
        return level < VALUE;
    }
}
