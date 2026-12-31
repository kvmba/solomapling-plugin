package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Mount;
import soloMapling.ArtificialPlayer.BotGrindSystem.FlashJumpTiers;
import soloMapling.ArtificialPlayer.BotMountSystem.BotMount;

/*
 * The movement-skill abilities a bot's class grants, as far as the dead-pit verdict needs them: a
 * 2nd-job+ magician can blink (Teleport) out of a pocket, a Hermit/Night Lord can dash (Flash Jump).
 * The verdict is keyed on this value, so a warrior can never be handed a mage's "livable" answer —
 * "a real player can leave" must mean "THIS bot's player can leave".
 *
 * The job tables mirror FlashJumpTiers (dash tiers) and reuse the movement profile's own teleport
 * predicate — one table, because the graph bakes TELEPORT edges from that same predicate.
 */
record BotMovementCapabilities(boolean teleport, float flashJumpScale, boolean extendedDownJump) {

    static final BotMovementCapabilities NONE = new BotMovementCapabilities(false, 0f);
    static final BotMovementCapabilities TELEPORT_ONLY = new BotMovementCapabilities(true, 0f);

    // Hermit / Night Lord ids and the dash tiers (see FlashJumpTiers).
    private static final int HERMIT = 411;
    private static final int NIGHT_LORD = 412;
    private static final float HERMIT_DEVELOPING_SCALE = 0.75f;
    private static final int EXTENDED_DOWN_JUMP_MOUNT = 1932016;

    BotMovementCapabilities(boolean teleport, float flashJumpScale) {
        this(teleport, flashJumpScale, false);
    }

    static BotMovementCapabilities of(Character bot) {
        if (bot == null) {
            return NONE;
        }
        var job = bot.getJob();
        int jobId = job == null ? 0 : job.getId();
        boolean extended = hasExtendedDownJump(bot);
        if (isTeleportMage(jobId)) {
            return extended ? new BotMovementCapabilities(true, 0f, true) : TELEPORT_ONLY;
        }
        float dash = job == null ? 0f : flashJumpScale(jobId, bot.getLevel());
        return dash == 0f && !extended ? NONE : new BotMovementCapabilities(false, dash, extended);
    }

    static boolean hasExtendedDownJump(Character bot) {
        if (!BotMount.isRiding(bot)) {
            return false;
        }
        Mount mount = bot.getMapleMount();
        return mount != null && mount.getItemId() == EXTENDED_DOWN_JUMP_MOUNT;
    }

    /**
     * Magician 2nd job and above (base Magician 200 has not learned the skill): 210-212 F/P,
     * 220-222 I/L, 230-232 Cleric.
     *
     * <p>Delegates to the movement profile's table so the graph (which bakes TELEPORT edges) and
     * this verdict (which decides whether a pocket is escapable) can never disagree.
     */
    private static boolean isTeleportMage(int jobId) {
        return BotMovementProfile.hasTeleportSkill(jobId);
    }

    private static float flashJumpScale(int jobId, int level) {
        if (jobId == NIGHT_LORD) {
            return 1f;
        }
        if (jobId == HERMIT) {
            return level >= FlashJumpTiers.MAXED_LEVEL ? 1f : HERMIT_DEVELOPING_SCALE;
        }
        return 0f;
    }
}
