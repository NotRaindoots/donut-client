package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChunkExitTest {
    @Test void firstColumnAcrossEveryBorderIncludingNegativeCoordinates() {
        for (int x = -34; x <= 34; x++)
            for (int z = -34; z <= 34; z++)
                for (var dir : Direction.Plane.HORIZONTAL) {
                    var at = new BlockPos(x, -51, z);
                    int n = ChunkExit.distance(at, dir);
                    assertTrue(n >= 1 && n <= 16);
                    var last = at.relative(dir, n - 1);
                    assertEquals(x >> 4, last.getX() >> 4);
                    assertEquals(z >> 4, last.getZ() >> 4);
                    var next = at.relative(dir, n);
                    assertTrue((x >> 4) != (next.getX() >> 4) || (z >> 4) != (next.getZ() >> 4));
                }
    }

    @Test void incidentalScansDoNotCountAsChunkVisitsAndSavedFootprintsDo() {
        var map = new HuntMap();
        var at = new BlockPos(-5,-51,1);
        map.record(at, 32);
        assertTrue(map.searched(-5,-1));
        assertFalse(map.enteredChunk(at.north(2)));
        assertEquals(Direction.NORTH, ChunkExit.choose(map, at, Direction.EAST, false, step -> 10));
        map.record(at.north(2).west(3), 32);
        var reload = new HuntMap();
        reload.restore(map.snapshot());
        assertTrue(reload.enteredChunk(at.north(2)));
        assertEquals(Direction.EAST, ChunkExit.choose(reload, at, Direction.EAST, false, step -> 10));
        reload.clear();
        assertFalse(reload.enteredChunk(at.north(2)));
    }

    @Test void ignoresPocketsAndPrefersLessMiningWhenItIsFaster() {
        var map = new HuntMap();
        var at = new BlockPos(11, -51, 1);
        for (int blocked : new int[]{4, 9, 15})
            assertEquals(Direction.EAST, ChunkExit.choose(map, at, Direction.EAST, false,
                    step -> step.to().equals(at.north(blocked)) ? Double.POSITIVE_INFINITY : 12));
        assertEquals(Direction.EAST, ChunkExit.choose(map, at, Direction.EAST, false,
                step -> step.to().getX() > 11 ? 0 : 25));
        assertNull(ChunkExit.choose(map, at, Direction.EAST, true, step -> Double.POSITIVE_INFINITY));
        var settings = new BasehunterSettings();
        assertTrue(settings.preferExits());
        settings.adaptiveRouting = false;
        assertFalse(settings.preferExits());
    }

    @Test void escapeDoesNotStepIntoAnotherMobOrThroughTheClosestOne() {
        var at = new BlockPos(3,-51,-2);
        var center = Vec3.atBottomCenterOf(at);
        var threats = List.of(center.add(1,0,0), center.add(-1.5,0,0));
        assertTrue(HostileEscape.clearance(at, Direction.EAST, threats) < 0);
        assertTrue(HostileEscape.clearance(at, Direction.WEST, threats) < 0);
        assertTrue(HostileEscape.clearance(at, Direction.NORTH, threats) > 1);
        assertTrue(HostileEscape.clearance(at, Direction.SOUTH, threats) > 1);
    }

    @Test void previewClearsOnlyHeadroomUntilTheSelectedDepth() {
        var at = new BlockPos(1, -58, 2);
        var route = new TunnelPlanner(at, Direction.EAST, -51);
        assertEquals(7, route.ascent());
        assertEquals(0, route.descent());
        var cuts = route.preview(at);
        for (int i = 0; i < 7; i++) assertEquals(at.above(i + 2), cuts.get(i));
        assertEquals(route.exit().east().above(), cuts.get(7));
        assertEquals(route.exit().east(), cuts.get(8));
        assertEquals(0, new TunnelPlanner(at, Direction.NORTH, -58).ascent());
        assertEquals(0, new TunnelPlanner(at, Direction.NORTH, -59).ascent());
    }
}
