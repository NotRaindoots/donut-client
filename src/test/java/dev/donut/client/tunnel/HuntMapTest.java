package dev.donut.client.tunnel;

import dev.donut.client.config.ClientConfig;
import dev.donut.client.config.ConfigStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HuntMapTest {
    private static final BlockPos START = new BlockPos(-17, -51, -15);

    @Test void marksCoverageSeparatelyFromExactTravelAndDeduplicatesRollbacks() {
        var map = new HuntMap();
        map.record(START, 16);
        int rev = map.revision();
        map.record(START, 16);
        assertEquals(rev, map.revision());
        assertTrue(map.searched(-12, -15));
        assertFalse(map.walked(-12, -15));
        assertFalse(map.searched(0, -15));
        map.record(START.east(), 16);
        map.record(START, 16);
        assertEquals(2, map.visited());
        var view = map.view(START, 16);
        assertSame(view, map.view(START, 16));
        assertEquals(-5, view.x());
        assertEquals(-4, view.z());
        assertEquals(HuntMap.Tile.WALKED, view.at(5, 5));
        assertEquals(HuntMap.Tile.WALKED, view.at(6, 5));
        assertEquals(HuntMap.Tile.SEARCHED, view.at(7, 5));
        assertEquals(HuntMap.Tile.UNKNOWN, view.at(10, 5));
        assertEquals(8, map.view(START, 32).scale());
        map.clear();
        assertEquals(0, map.view(START, 16).visited());
        assertFalse(map.searched(-12, -15));
    }

    @Test void goesStraightThroughNewGroundAndTurnsAwayFromOldRoutes() {
        for (var dir : Direction.Plane.HORIZONTAL) {
            var map = new HuntMap();
            for (int i = 0; i <= 20; i++) map.record(START.relative(dir, i), 16);
            assertEquals(List.of(dir), map.headings(START.relative(dir, 19), dir, 16, false, p -> true));
            var choices = map.headings(START, dir, 16, false, p -> true);
            assertEquals(dir.getCounterClockWise(), choices.getFirst());
            assertEquals(dir, choices.getLast());
            for (int i = 1; i <= 12; i++) map.record(START.relative(dir.getCounterClockWise(), i), 16);
            assertEquals(dir.getClockWise(), map.headings(START, dir, 16, false, p -> true).getFirst());
        }
    }

    @Test void shortCorrectionsAndReplacedPassagesDoNotCauseTurns() {
        var map = new HuntMap();
        for (int i = 0; i < 6; i++) map.record(START.east(i), 4);
        assertEquals(List.of(Direction.EAST), map.headings(START, Direction.EAST, 4, false, p -> true));
        map.record(START.east(6), 4);
        assertEquals(List.of(Direction.EAST), map.headings(START, Direction.EAST, 4, false, p -> false));
        var retry = map.headings(START, Direction.EAST, 4, true, p -> true);
        assertEquals(Direction.EAST, retry.getFirst());
        assertEquals(4, retry.stream().distinct().count());
        assertEquals(Direction.WEST, retry.getLast());
    }

    @Test void avoidsOverlappingAnEntirePreviouslyScannedStrip() {
        var map = new HuntMap();
        for (int i = 12; i < 40; i++) map.record(START.east(i), 16);
        map.record(START, 16);
        assertFalse(map.walked(START.getX() + 1, START.getZ()));
        assertNotEquals(Direction.EAST, map.headings(START, Direction.EAST, 16, false, p -> true).getFirst());
    }

    @Test void mapsSurviveRestartAndStayLocalToEachWorldDimensionAndDepth(@TempDir Path dir) throws Exception {
        var map = new HuntMap();
        var store = new HuntMapStore(dir, map);
        String world = "server:example.test/minecraft:overworld";
        store.open(world, -51);
        for (int i = 0; i < 16; i++) map.record(new BlockPos(-4 + (i & 3), -51, -4 + (i >> 2)), 16);
        store.open(world, -20);
        assertEquals(0, map.visited());
        map.record(START.atY(-20), 4);
        store.open("server:example.test/minecraft:the_nether", -51);
        assertEquals(0, map.size());
        store.open("save:other/minecraft:overworld", -51);
        assertEquals(0, map.size());
        var loaded = new HuntMap();
        var second = new HuntMapStore(dir, loaded);
        second.open(world, -51);
        assertEquals(16, loaded.visited());
        assertTrue(loaded.walked(-1, -1));
        assertTrue(loaded.searched(4, 0));
        loaded.record(START, 4);
        second.save();
        loaded.clear();
        second.save();
        second.flush();
        store.open(world, -51);
        assertEquals(0, map.size());
        store.open(world, -20);
        assertEquals(1, map.visited());
        try (var files = Files.list(dir)) {
            assertTrue(files.allMatch(path -> path.toString().endsWith(".map") && !path.toString().contains("example.test")));
        }
    }

    @Test void badFilesAndLargeMapsAreBounded(@TempDir Path dir) throws Exception {
        var map = new HuntMap();
        var store = new HuntMapStore(dir, map);
        store.open("save:test", -51);
        for (int i = 0; i < HuntMap.LIMIT; i++) map.record(START.east(i * 4), 4);
        assertEquals(HuntMap.LIMIT, map.size());
        assertFalse(map.walked(START.getX(), START.getZ()));
        assertTrue(map.walked(START.getX() + (HuntMap.LIMIT - 1) * 4, START.getZ()));
        store.save();
        store.flush();
        try (var files = Files.list(dir)) {
            Path file = files.findFirst().orElseThrow();
            assertEquals(8L + 10L * HuntMap.LIMIT, Files.size(file));
            Files.write(file, new byte[]{0x42,0x48,0x4d,1,0x7f,-1,-1,-1});
        }
        var fresh = new HuntMap();
        new HuntMapStore(dir, fresh).open("save:test", -51);
        assertEquals(0, fresh.size());
    }

    @Test void settingsMigrateWithoutEmbeddingAnyTravelHistory(@TempDir Path dir) throws Exception {
        var path = dir.resolve("profile.json");
        Files.writeString(path, "{\"tunnelSearch\":{\"targetY\":-20}}");
        var config = new ConfigStore(path);
        ClientConfig old = config.load();
        assertTrue(old.basehunter.adaptiveRouting && old.basehunter.showMap);
        old.basehunter.adaptiveRouting = false;
        old.basehunter.showMap = false;
        config.saveOrThrow(old);
        var restored = config.load().basehunter;
        assertFalse(restored.adaptiveRouting);
        assertFalse(restored.showMap);
        assertFalse(Files.readString(path).contains("visited"));
    }
}
