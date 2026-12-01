package soloMapling.ArtificialPlayer.BotAttackSystem;

import org.gms.client.Character;
import org.gms.client.Job;
import org.gms.client.Skill;
import org.gms.client.SkillFactory;
import org.gms.client.inventory.WeaponType;
import org.gms.constants.skills.Brawler;
import org.gms.constants.skills.Gunslinger;
import org.gms.constants.skills.Pirate;
import org.gms.server.StatEffect;
import org.gms.server.life.Monster;
import org.gms.server.maps.MapObject;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import soloMapling.ArtificialPlayer.BotCommandsPack.BotAttack;
import soloMapling.ArtificialPlayer.GCMoveSystem.GCMovement;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyShort;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

class PirateAoeTest {
    private static final int BOT_ID = 893002;

    @BeforeAll
    static void bootHost() throws Exception {
        RangedShotArcTest.bootHost();
    }

    @AfterEach
    void release() {
        BotAttackDriver.clearBot(BOT_ID);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void backspinHitsThreeGroundedMobsBehindThePose(int side) {
        List<Monster> targets = List.of(mobAt(side * 40), mobAt(side * 90), mobAt(side * 140));
        assertAoe(Job.BRAWLER, 40, Brawler.BACK_SPIN_BLOW, new Rectangle(0, -50, 140, 50),
                side > 0, targets, List.of(mobAt(-side * 20, 1), mobAt(side * 140), mobAt(side * 141)));
    }

    @Test
    void somersaultKickHitsGroundedMobsInFrontOfAKnucklePirate() {
        assertAoe(Job.PIRATE, 20, Pirate.SOMERSAULT_KICK, new Rectangle(-81, -71, 76, 71),
                true, List.of(mobAt(-50), mobAt(-81)), List.of(mobAt(-82), mobAt(4)));
    }

    @Test
    void somersaultKickIsUnavailableBeforeFirstJobOrWithAGun() {
        assertNull(BotAttackConfig.resolve(Job.PIRATE, WeaponType.KNUCKLE, 9).aoe());
        assertNull(BotAttackConfig.resolve(Job.PIRATE, WeaponType.GUN, 20).aoe());
        assertEquals(Gunslinger.INVISIBLE_SHOT,
                BotAttackConfig.resolve(Job.GUNSLINGER, WeaponType.GUN, 40).aoe().skillId);
    }

    private static void assertAoe(Job job, int level, int skillId, Rectangle leftBox, boolean facingLeft,
                                  List<Monster> targets, List<Monster> excluded) {
        Character bot = mock(Character.class);
        MapleMap map = mock(MapleMap.class);
        Point origin = new Point(0, 0);
        when(bot.getMap()).thenReturn(map);
        when(bot.getPosition()).thenReturn(origin);
        when(bot.getId()).thenReturn(BOT_ID);
        when(bot.getJob()).thenReturn(job);
        when(bot.getLevel()).thenReturn(level);
        List<MapObject> mobs = new ArrayList<>(targets);
        mobs.addAll(excluded);
        when(map.getMapObjectsInRange(eq(origin), anyDouble(), anyList())).thenReturn(mobs);

        Skill skill = mock(Skill.class);
        StatEffect effect = mock(StatEffect.class);
        when(skill.getId()).thenReturn(skillId);
        when(skill.getMaxLevel()).thenReturn(20);
        when(skill.getEffect(anyInt())).thenReturn(effect);
        when(effect.getAttackBox(origin, true)).thenReturn(leftBox);
        when(effect.getAttackBox(origin, false)).thenReturn(
                new Rectangle(-leftBox.x - leftBox.width, leftBox.y, leftBox.width, leftBox.height));
        int facingMask = facingLeft ? BotAttackData.FACING_LEFT_MASK : BotAttackData.FACING_RIGHT_MASK;

        try (var skills = mockStatic(SkillFactory.class);
             var attacks = mockStatic(BotAttack.class);
             var movement = mockStatic(GCMovement.class);
             var strikes = mockStatic(BotAttackEffects.class, ignored -> BotAttackEffects.StrikeResult.PENDING)) {
            skills.when(() -> SkillFactory.getSkill(skillId)).thenReturn(skill);
            attacks.when(() -> BotAttack.resolveEquippedWeaponType(bot)).thenReturn(WeaponType.KNUCKLE);
            movement.when(() -> GCMovement.isEnabled(bot)).thenReturn(true);

            for (Monster target : targets) {
                assertTrue(BotAttackDriver.canReach(bot, target), "AUTO should reach " + target.getPosition());
            }
            for (Monster target : excluded) {
                assertFalse(BotAttackDriver.canReach(bot, target));
            }
            assertTrue(BotAttackDriver.botAttack(bot).hit());
            assertTrue(BotAttackDriver.forceAoe(bot).hit());
            movement.verify(() -> GCMovement.face(bot, facingLeft), times(2));
            strikes.verify(() -> BotAttackEffects.meleeStrike(eq(bot),
                    argThat(hits -> List.copyOf(hits.keySet()).equals(targets)
                            && hits.values().stream().allMatch(lines -> lines.size() == 1)),
                    eq(skillId), eq(20), anyInt(), eq(facingMask), anyInt(), anyShort(), isNull()), times(2));
        }
    }

    private static Monster mobAt(int x) {
        return mobAt(x, 0);
    }

    private static Monster mobAt(int x, int y) {
        Monster monster = mock(Monster.class);
        when(monster.getPosition()).thenReturn(new Point(x, y));
        when(monster.isAlive()).thenReturn(true);
        return monster;
    }
}
