package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.config.ConfigStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HuntPaceTest {
    private static final BlockPos START = new BlockPos(23, -51, -80);

    @Test void speedAndPitchVaryWithinBoundsAndDoNotRerollOnTheSameBlock() {
        var pace = new HuntPace(new BasehunterSettings(), new Random(12));
        var speeds = new HashSet<Float>();
        var pitches = new HashSet<Float>();
        for (int x = 0; x < 100; x++) {
            var column = START.east(x);
            pace.enter(column);
            float speed = pace.speed(), pitch = pace.pitch();
            assertTrue(speed >= .68f && speed <= 1);
            assertTrue(pace.turnLimit() >= 18 && pace.turnLimit() <= 31);
            assertTrue(pitch >= 0 && pitch <= 1.3f);
            for (int tick = 0; tick < 10; tick++) pace.enter(column);
            assertEquals(speed, pace.speed());
            assertEquals(pitch, pace.pitch());
            speeds.add(speed);
            pitches.add(pitch);
        }
        assertTrue(speeds.size() > 10);
        assertTrue(pitches.size() > 10);
    }

    @Test void dueBreakWaitsForAnActionBoundaryThenCountsDownAndReschedules() {
        var settings = new BasehunterSettings();
        settings.breakInterval = 2;
        settings.varyPace = false;
        var pace = new HuntPace(settings, new Random(2));
        var lengths = new HashSet<Integer>();
        for (int round = 0; round < 100; round++) {
            int work = 0;
            while (!pace.due() && work < 61) {
                assertEquals(0, pace.rest());
                pace.worked();
                work++;
            }
            assertTrue(work >= 20 && work <= 60);
            for (int t = 0; t < 50; t++) pace.worked(); // Still holding attack.
            int rest = pace.rest();
            assertTrue(rest >= 6 && rest <= 22 || rest >= 32 && rest <= 60);
            lengths.add(rest);
            while (--rest > 0) {
                pace.worked();
                assertEquals(rest, pace.rest());
            }
            assertFalse(pace.due());
        }
        assertTrue(lengths.stream().anyMatch(n -> n > 30));
        assertTrue(lengths.stream().anyMatch(n -> n < 23));
    }

    @Test void fixedOptionsPreserveOldInputsAndTiming() {
        var settings = new BasehunterSettings();
        settings.breakInterval = 0;
        settings.varyPace = false;
        var pace = new HuntPace(settings, new Random(42));
        for (int i = 0; i < 5000; i++) {
            pace.worked();
            pace.enter(START.south(i));
            assertFalse(pace.due());
            assertEquals(0, pace.rest());
            assertEquals(1, pace.speed());
            assertEquals(0, pace.pitch());
            assertTrue(Float.isInfinite(pace.turnLimit()));
        }
    }

    @Test void closeDetoursCanUseEitherSideButNeverCrossBlockedGround() {
        var route = new TunnelPlanner(START, Direction.EAST, START.getY());
        var choices = new HashSet<BlockPos>();
        assertEquals(0, TunnelNavigation.routeBias(START, 0));
        for (int seed = 1; seed <= 48; seed++) {
            int run = seed;
            var search = new TunnelPathfinder(route, START, false, s -> s.to().equals(START.east())
                    ? Double.POSITIVE_INFINITY : TunnelNavigation.routeBias(s.to(), run));
            var path = search.advance(10000, Long.MAX_VALUE);
            assertEquals(START.east(TunnelPathfinder.AHEAD), path.getLast().to());
            assertEquals(TunnelPathfinder.AHEAD + 2, path.size());
            assertFalse(path.stream().anyMatch(s -> s.to().equals(START.east())));
            choices.add(path.getFirst().to());
        }
        assertEquals(java.util.Set.of(START.north(), START.south()), choices);
    }

    @Test void settingsSurviveOldProfilesAndCanBeTurnedOff(@TempDir Path dir) throws Exception {
        var file = dir.resolve("profile.json");
        var store = new ConfigStore(file);
        Files.writeString(file, "{\"tunnelSearch\":{\"actionDelay\":4}}");
        var config = store.load();
        var s = config.basehunter;
        assertTrue(s.varyRoutes && s.varyPace);
        assertEquals(12, s.breakInterval);
        assertEquals(16, s.redstoneCheck);
        s.breakInterval = s.redstoneCheck = 999;
        s.sanitize();
        assertEquals(90, s.breakInterval);
        assertEquals(40, s.redstoneCheck);
        s.breakInterval = s.redstoneCheck = -1;
        s.varyPace = s.varyRoutes = false;
        store.saveOrThrow(config);
        var saved = store.load().basehunter;
        assertFalse(saved.varyRoutes || saved.varyPace);
        assertEquals(0, saved.breakInterval);
        assertEquals(0, saved.redstoneCheck);
        assertEquals(4, saved.actionDelay);
    }
}
