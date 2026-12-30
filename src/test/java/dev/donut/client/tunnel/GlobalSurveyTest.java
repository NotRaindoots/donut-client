package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.tunnel.GlobalSurvey.Leg;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class GlobalSurveyTest {
    private static final BlockPos START = new BlockPos(-107, -51, -111);

    @Test void coversEveryInteriorTileWithoutRetracingAcrossAllRadiiAndBearings() {
        for (int radius = 4; radius <= 32; radius++) {
            var map = new HuntMap();
            var dir = Direction.from2DDataValue(radius % 4);
            var leg = Leg.first(START, dir, radius);
            var at = START;
            map.record(at, radius);
            map.setLeg(leg);
            var walked = new HashSet<BlockPos>();
            walked.add(at);
            // Start and close the outer edge after three four-sided expansions.
            for (int pass = 0; pass < 14; pass++) {
                assertEquals(leg, map.leg());
                for (int n = 0; !at.equals(leg.end()); n++) {
                    if (n % 6 == 0) assertEquals(leg, GlobalSurvey.propose(map, at, dir, radius, p -> true));
                    at = at.relative(leg.heading());
                    assertTrue(walked.add(at), "Repeated column at " + at);
                    map.record(at, radius);
                }
                leg = leg.next();
            }
            assertEquals(walked.size(), map.visited());
            // Check the inner rectangle, including the diagonals at all four corners.
            int inset = 3 * GlobalSurvey.spacing(radius);
            for (int x = -inset; x <= GlobalSurvey.defaultSpan(radius) + inset; x++) {
                for (int z = -inset; z <= inset; z++) {
                    var point = START.relative(dir, x).relative(dir.getClockWise(), z);
                    if (!map.searched(point.getX(), point.getZ()))
                        fail("Unmapped gap at radius " + radius + " near " + point);
                }
            }
        }
    }

    @Test void variedSpiralsKeepTheirSpacingAndShapeAcrossReplansAndReloads(@TempDir Path dir) {
        var turns = new HashSet<Direction>();
        var spans = new HashSet<Integer>();
        for (int seed = 1; seed <= 40; seed++) {
            var map = new HuntMap();
            map.record(START, 16);
            var first = GlobalSurvey.propose(map, START, Direction.NORTH, 16, p -> false, seed);
            assertEquals(first, GlobalSurvey.propose(map, START, Direction.NORTH, 16, p -> false, seed));
            turns.add(first.next().heading());
            spans.add(first.span());
            assertTrue(first.span() >= 56 && first.span() <= 72);
            var leg = first;
            for (int i = 0; i < 16; i++) {
                var opposite = leg.next().next();
                assertEquals(leg.heading().getOpposite(), opposite.heading());
                assertEquals(-GlobalSurvey.spacing(16), leg.remaining(opposite.next().next().end()));
                leg = leg.next();
            }
        }
        assertEquals(java.util.Set.of(Direction.WEST, Direction.EAST), turns);
        assertTrue(spans.size() > 4);
        var map = new HuntMap();
        var store = new HuntMapStore(dir, map);
        store.open("test", -51);
        var saved = new Leg(START.east(12), Direction.EAST, 4, 16, 59, true);
        map.record(START, 16);
        map.setLeg(saved);
        store.save();
        store.flush();
        var restored = new HuntMap();
        new HuntMapStore(dir, restored).open("test", -51);
        assertEquals(saved, restored.leg());
        assertEquals(saved.next(), restored.leg().from(saved.end()));
    }

    @Test void versionTwoSurveyMapsResumeWithTheOriginalShape(@TempDir Path dir) throws Exception {
        var map = new HuntMap();
        var store = new HuntMapStore(dir, map);
        store.open("test", -51);
        map.record(START, 16);
        store.save();
        store.flush();
        var leg = Leg.first(START, Direction.EAST, 16);
        try (var files = Files.list(dir);
             var out = new java.io.DataOutputStream(Files.newOutputStream(files.findFirst().orElseThrow()))) {
            out.writeInt(0x42484d02);
            out.writeInt(0);
            out.writeInt(START.getX());
            out.writeInt(START.getZ());
            out.writeInt(leg.end().getX());
            out.writeInt(leg.end().getZ());
            out.writeInt(0);
            out.writeShort(16);
            out.writeShort(Direction.EAST.get2DDataValue());
        }
        new HuntMapStore(dir, map).open("test", -51);
        assertEquals(leg, map.leg());
        assertEquals(Direction.NORTH, map.leg().next().heading());
    }

    @Test void longRangeRoutingSkipsAnOldAreaEvenWhenItExtendsBeyondTheHud() {
        var map = new HuntMap();
        for (int x = -70; x <= 110; x += 6)
            for (int z = -38; z <= 82; z += 6) map.record(START.offset(x, 0, z), 8);
        map.record(START, 8);
        var straight = Leg.first(START, Direction.EAST, 8);
        map.setLeg(straight);
        assertFalse(GlobalSurvey.addsCoverage(map, START, Direction.EAST, 16, 8));
        var exit = GlobalSurvey.propose(map, START, Direction.EAST, 8, p -> false);
        assertEquals(Direction.NORTH, exit.heading());
        assertEquals(straight, map.leg(), "Planning ahead changed the saved leg");
        // A longer empty passage is cheaper than cutting a new one across rock.
        for (int i = 0; i <= 72; i++) map.record(START.west(i), 8);
        map.record(START, 8);
        map.setLeg(straight);
        assertEquals(Direction.WEST, GlobalSurvey.propose(map, START, Direction.EAST, 8, p -> true).heading());
    }

    @Test void visitedCenterlineCanExposeFreshSideCoverage() {
        var map = new HuntMap();
        for (int i = 0; i <= 32; i++) map.record(START.east(i), 4);
        map.record(START, 16);
        assertTrue(GlobalSurvey.addsCoverage(map, START, Direction.EAST, 16, 16));
        for (int i = 0; i <= 32; i++) map.record(START.east(i), 16);
        assertFalse(GlobalSurvey.addsCoverage(map, START, Direction.EAST, 16, 16));
    }

    @Test void capsPlanningExactlyAtTheTurnAndKeepsTheLaneAfterADetour() {
        for (Direction heading : Direction.Plane.HORIZONTAL) {
            var leg = Leg.first(START, heading, 16);
            BlockPos origin = leg.end().relative(heading.getOpposite(), 3).relative(heading.getClockWise(), 2);
            var route = new TunnelPlanner(origin, heading, -51);
            var path = new TunnelPathfinder(route, origin, false, s -> 1, 20, leg)
                    .advance(10000, Long.MAX_VALUE);
            assertEquals(leg.end(), path.getLast().to());
            assertTrue(path.stream().allMatch(s -> leg.remaining(s.to()) >= 0));
            assertEquals(leg.heading().getCounterClockWise(), leg.from(leg.end()).heading());
        }
    }

    @Test void resumesOnlyTheCorrectLayerAndResetsOnLongMovesOrRadiusChange(@TempDir Path dir) throws Exception {
        var map = new HuntMap();
        var store = new HuntMapStore(dir, map);
        store.open("saved world", -51);
        var leg = Leg.first(START, Direction.SOUTH, 12).next().next();
        var at = leg.end().relative(leg.heading().getOpposite(), 7);
        map.record(at, 12);
        map.setLeg(leg);
        store.save();
        store.flush();
        var fresh = new HuntMap();
        var reload = new HuntMapStore(dir, fresh);
        reload.open("saved world", -51);
        assertEquals(leg, fresh.leg());
        fresh.record(at.west(), 12);
        assertEquals(leg, fresh.leg());
        fresh.record(at.west(), 8);
        assertNull(fresh.leg());
        fresh.setLeg(Leg.first(at, Direction.SOUTH, 8));
        fresh.record(at.north(30), 8);
        assertNull(fresh.leg());
        assertTrue(fresh.walked(at.getX(), at.getZ()));
        fresh.setLeg(Leg.first(at.north(30), Direction.NORTH, 8));
        reload.open("saved world", -20);
        assertNull(fresh.leg());
        reload.open("saved world", -51);
        assertNotNull(fresh.leg());
        fresh.clear();
        reload.save();
        reload.flush();
        assertNull(fresh.leg());
        try (var files = Files.list(dir)) {
            assertEquals(8L, Files.size(files.findFirst().orElseThrow()));
        }
    }

    @Test void settingsPreserveLocalAndFixedHeadingModes() {
        var s = new BasehunterSettings();
        assertTrue(s.surveying());
        s.globalExploration = false;
        assertFalse(s.surveying());
        s.globalExploration = true;
        s.adaptiveRouting = false;
        assertFalse(s.surveying());
    }
}
