package soloMapling.ArtificialPlayer.GCMoveSystem;

import org.gms.server.maps.Foothold;
import org.gms.server.maps.FootholdTree;
import org.gms.server.maps.MapleMap;
import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static soloMapling.ArtificialPlayer.GCMoveSystem.BotPhysicsEngine.resolveAirCollision;

class TerrainCollisionTest {
    private static MapleMap map(Foothold... terrain) {
        var tree = new FootholdTree(new Point(-500, -2000), new Point(500, 2000));
        for (var foothold : terrain) tree.insert(foothold);
        var map = mock(MapleMap.class);
        when(map.getFootholds()).thenReturn(tree);
        return map;
    }

    @Test
    void crossingAnInteriorColumnIncludesBothSidesOfTheHeightWrap() {
        var floor = new Foothold(new Point(0, 0), new Point(8, 0), 1);
        var map = map(new Foothold(new Point(-128, 500), new Point(-120, 500), 2), floor);
        assertSame(floor, resolveAirCollision(map, new Point(-70, -1), new Point(70, 1)).foothold());
        assertSame(floor, resolveAirCollision(map, new Point(70, -1100), new Point(-70, 1100)).foothold());
        assertEquals(BotPhysicsEngine.AirCollisionType.NONE,
                resolveAirCollision(map, new Point(-70, -1025), new Point(70, -1023)).type());
    }

    @Test
    void aSteepSeabedCanCrossTheStartingRowBetweenPixels() {
        var slope = new Foothold(new Point(0, 1000), new Point(2, -1000), 1);
        var map = map(slope);
        when(map.isSwim()).thenReturn(true);
        assertSame(slope, resolveAirCollision(map, new Point(0, 300), new Point(2, 301)).foothold());
    }

    @Test
    void aLeftwardStepHitsTheNearestWallAndKeepsTreeOrderOnTies() {
        var floor = new Foothold(new Point(-50, 0), new Point(50, 0), 1);
        var left = new Foothold(new Point(-50, -100), new Point(-50, 0), 2);
        var right = new Foothold(new Point(50, 0), new Point(50, -100), 3);
        var sameColumn = new Foothold(new Point(50, 0), new Point(50, -80), 4);
        left.setNext(1);
        right.setPrev(1);
        sameColumn.setPrev(1);
        var map = map(floor, right, left, sameColumn);
        assertSame(right, resolveAirCollision(map, new Point(60, -50), new Point(-60, -50)).foothold());
        assertSame(left, resolveAirCollision(map, new Point(-60, -50), new Point(60, -50)).foothold());
    }

    @Test
    void aGapCanOnlyBeStitchedWhenNoSegmentCoversTheColumn() {
        var near = new Foothold(new Point(-10, 0), new Point(-1, 0), 1);
        var high = new Foothold(new Point(1, -100), new Point(10, -100), 2);
        var map = map(near, high);
        var region = new BotNavigationGraph.Region(1, List.of(
                new BotNavigationGraph.Segment(near), new BotNavigationGraph.Segment(high)));
        BotPhysicsEngine.setBuildWalkRegionLookup(map, Map.of(1, region), Map.of(1, 1, 2, 1), Map.of(1, near, 2, high));
        try {
            assertEquals(new Point(-1, 0), BotPhysicsEngine.findWalkRegionGroundPoint(map, near, 0, 0));
            assertNull(BotPhysicsEngine.findWalkRegionGroundPoint(map, near, 1, 0));
        } finally {
            BotPhysicsEngine.clearBuildWalkRegionLookup();
        }
    }
}
