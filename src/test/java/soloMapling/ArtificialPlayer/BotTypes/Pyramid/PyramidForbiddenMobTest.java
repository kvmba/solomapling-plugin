package soloMapling.ArtificialPlayer.BotTypes.Pyramid;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

class PyramidForbiddenMobTest {

    @Test
    void bonusRoomYetisAreRewardTargets() {
        assertFalse(PyramidPqData.isForbidden(9700019));
        assertFalse(PyramidPqData.isForbidden(9700029));
    }

    @Test
    void theMarksItemIdIsNotAMonster() {
        // 4032424 is "Missed Mark", the item shown in Duarte's briefing. Treating it as a mob id
        // is exactly the bug this replaces.
        assertFalse(PyramidPqData.isForbidden(4032424), "the mark is an item, not a monster");
    }

    @Test
    void ordinaryPyramidMobsAreNotForbidden() {
        // The mobs the party is supposed to kill must stay attackable, or the bot would never fight.
        for (int mob : new int[]{9700004, 9700005, 9700006, 9700007, 9700008, 9700024}) {
            assertFalse(PyramidPqData.isForbidden(mob), "mob " + mob + " is an ordinary kill");
        }
    }
}
