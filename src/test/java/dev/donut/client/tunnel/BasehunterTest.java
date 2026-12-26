package dev.donut.client.tunnel;

import dev.donut.client.config.ClientConfig;
import dev.donut.client.config.ConfigStore;
import dev.donut.client.config.BasehunterSettings.*;
import dev.donut.client.tunnel.StructureDetector.Clue;
import dev.donut.client.tunnel.StructureDetector.Kind;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static dev.donut.client.tunnel.StructureDetector.detect;
import static dev.donut.client.tunnel.StructureDetector.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class BasehunterTest {
    private static final BlockPos ORIGIN = new BlockPos(-16, -51, -1);

    @Test void forwardPacingLeavesRoomForTheWallAndCarriesMomentumThroughTheOpening() {
        // One arrival tick, two confirmations, and either instant cuts
        // or two six-tick breaks with the normal five-tick cooldown.
        for (int duration : new int[]{3, 5, 11, 21, 27, 33, 43}) {
            double x = .068, velocity = .106;
            for (int ticks = duration; ticks > 0; ticks--) {
                float input = StepDriver.pace(.69 - x, velocity, ticks, .216);
                assertTrue(input > 0 && input <= 1);
                double travel = velocity + .098 * input;
                x += travel;
                velocity = travel * .546;
                assertTrue(x < .7, "Ran into the wall while cutting");
            }
            for (int tick = 0; tick < 2; tick++) {
                x += velocity + .098;
                velocity = (velocity + .098) * .546;
            }
            assertTrue(x >= 1 && x < 1.1, "Lost momentum leaving the cut");
        }
        assertEquals(0, StepDriver.pace(0, .05, 3, .216));
        assertEquals(0, StepDriver.pace(.01, .1, 2, .216));
        assertEquals(1, StepDriver.pace(.5, 0, -1, .216));
    }

    @Test void waitForFinishOrMatchingUpdateEvenIfLocallyAir() {
        var action = new MiningExecutor.PendingBreak(14);
        action.acknowledged(13);
        assertEquals(MiningExecutor.Result.WAITING, action.verify(true));
        action.acknowledged(14);
        assertEquals(MiningExecutor.Result.DONE, action.verify(true));
        assertEquals(2, action.elapsedTicks());
        var instant = new MiningExecutor.PendingBreak(15);
        instant.updated(true);
        assertEquals(MiningExecutor.Result.DONE, instant.verify(true));
        assertEquals(1, instant.elapsedTicks());
    }

    @Test void rejectedAndUnconfirmedCutsDoNotAuthorizeMovement() {
        var rejected = new MiningExecutor.PendingBreak(4);
        rejected.updated(false);
        rejected.acknowledged(5);
        assertEquals(MiningExecutor.Result.REFUSED, rejected.verify(true));
        var changed = new MiningExecutor.PendingBreak(6);
        changed.acknowledged(6);
        assertEquals(MiningExecutor.Result.REFUSED, changed.verify(false));
        var late = new MiningExecutor.PendingBreak(7);
        for (int t = 0; t < 80; t++) assertEquals(MiningExecutor.Result.WAITING, late.verify(true));
        assertEquals(MiningExecutor.Result.TIMEOUT, late.verify(true));
        late.acknowledged(7);
        assertEquals(MiningExecutor.Result.DONE, late.verify(true));
    }

    @Test void allHeadingsDescendInPlaceThenContinueBeyondOldLimits() {
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            for (int[] example : List.of(new int[]{116,128,372}, new int[]{8,32,72}, new int[]{0,16,32})) {
                BlockPos at = ORIGIN.above(example[0]);
                TunnelPlanner plan = new TunnelPlanner(at, facing, -51);
                assertEquals(10, plan.preview(at).size());
                var floors = new HashSet<BlockPos>();
                var cut = new HashSet<BlockPos>();
                for (int i=0; i<example[0]+example[1]; i++) {
                    if (i >= example[0]) floors.add(at.below());
                    var step = plan.next(at);
                    assertEquals(i < example[0], step.descending());
                    if (step.descending()) {
                        assertEquals(at.below(), step.to());
                        assertEquals(List.of(at.below()), step.cuts());
                        assertEquals(0, plan.progress(step.to()));
                    } else assertEquals(at.relative(facing).above(), step.cuts().getFirst());
                    assertEquals(step.to(), step.cuts().getLast());
                    for (var cell : step.cuts()) assertTrue(cut.add(cell));
                    at = step.to();
                }
                floors.add(at.below());
                assertTrue(Collections.disjoint(floors, cut));
                assertEquals(example[2], cut.size());
                assertEquals(ORIGIN.relative(facing, example[1]), at);
                assertEquals(example[1], plan.progress(at));
                for (int i=0; i<2048; i++) {
                    var next = plan.next(at, true);
                    assertEquals(List.of(at.relative(facing)), next.cuts());
                    at = next.to();
                }
                assertEquals(-51, at.getY());
                assertEquals(example[1] + 2048, plan.progress(at));
            }
        }
    }

    private static List<TunnelPlanner.Step> path(TunnelPlanner plan, boolean crawl,
                                                 java.util.function.Predicate<TunnelPlanner.Step> allowed) {
        var search = new TunnelPathfinder(plan, plan.start(), crawl, s -> allowed.test(s) ? 0 : Double.POSITIVE_INFINITY);
        return search.advance(10000, Long.MAX_VALUE);
    }

    @Test void boundedDetoursRejoinTheOriginalLine() {
        var plan = new TunnelPlanner(ORIGIN, Direction.NORTH, -51);
        for (int width : new int[]{1,3,7,15}) {
            var steps = path(plan, true, s -> s.to().getZ() != ORIGIN.getZ()-1
                    || Math.abs(s.to().getX() - ORIGIN.getX()) >= width);
            assertEquals(TunnelPathfinder.AHEAD + 2 * width, steps.size());
            assertEquals(ORIGIN.north(2), steps.get(1 + 2 * width).to());
            assertTrue(steps.stream().allMatch(s -> s.cuts().size() == 1));
            assertTrue(steps.stream().noneMatch(s -> s.to().equals(ORIGIN.north())));
        }
        var parallel = path(plan, false, s -> s.to().getX() != ORIGIN.getX());
        assertEquals(TunnelPathfinder.AHEAD, plan.progress(parallel.getLast().to()));
        assertTrue(path(plan, false, s -> false).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new TunnelPlanner(ORIGIN, Direction.NORTH, -50));
    }

    @Test void previewTransitionsFromOneVerticalCutToHorizontalHeadAndFeet() {
        for (var facing : Direction.Plane.HORIZONTAL) {
            var plan = new TunnelPlanner(ORIGIN.above(3), facing, -51);
            assertEquals(ORIGIN, plan.exit());
            assertEquals(List.of(ORIGIN.above(2), ORIGIN.above(), ORIGIN,
                    ORIGIN.relative(facing).above(), ORIGIN.relative(facing)), plan.preview(plan.start()).subList(0,5));
            assertThrows(IllegalArgumentException.class,
                    () -> new TunnelPathfinder(plan, plan.start(), false, s -> 1));
        }
    }

    @Test void incrementalSearchChoosesLessMiningEvenWhenItCostsMoreSteps() {
        var plan = new TunnelPlanner(ORIGIN, Direction.EAST, -51);
        var slow = ORIGIN.east(4);
        var search = new TunnelPathfinder(plan, ORIGIN, false, s -> s.to().equals(slow) ? 80 : 1);
        assertNull(search.advance(1, Long.MAX_VALUE));
        assertNull(search.advance(20, 0));
        var path = search.advance(10000, Long.MAX_VALUE);
        assertEquals(TunnelPathfinder.AHEAD + 2, path.size());
        assertTrue(path.stream().noneMatch(s -> s.to().equals(slow)));
        var faster = new TunnelPathfinder(plan, ORIGIN, false, s -> s.to().equals(slow) ? 10 : 1);
        assertEquals(TunnelPathfinder.AHEAD, faster.advance(10000, Long.MAX_VALUE).size());
    }

    @Test void searchCanBackOutOfAPocketAndUseAPartialRouteAtTheLoadedEdge() {
        var route = new TunnelPlanner(ORIGIN, Direction.EAST, -51);
        var steps = path(route, false, s -> !s.from().equals(ORIGIN) || s.to().equals(ORIGIN.west()));
        assertEquals(ORIGIN.west(), steps.getFirst().to());
        assertEquals(ORIGIN.east(TunnelPathfinder.AHEAD), steps.getLast().to());
        var partial = path(route, false, s -> route.progress(s.to()) <= 6);
        assertEquals(ORIGIN.east(6), partial.getLast().to());
    }

    @Test void minorCorrectionsRequireStableGroundAndLargerDisplacementsStop() {
        var anchor = net.minecraft.world.phys.Vec3.atBottomCenterOf(ORIGIN);
        var recovery = new PositionRecovery();
        assertTrue(recovery.begin(anchor, anchor.add(.4, 0, 0)));
        assertEquals(PositionRecovery.State.WAIT, recovery.settle(anchor, false, 0));
        assertEquals(PositionRecovery.State.WAIT, recovery.settle(anchor, true, .1));
        assertEquals(PositionRecovery.State.WAIT, recovery.settle(anchor, true, 0));
        assertEquals(PositionRecovery.State.READY, recovery.settle(anchor, true, 0));
        recovery.clear();
        assertFalse(recovery.begin(anchor, anchor.add(0, 1.5, 0)));
        recovery.clear();
        assertTrue(recovery.begin(anchor, anchor.add(1,0,0)));
        assertFalse(recovery.begin(anchor.add(1,0,0), anchor.add(2,0,0)));
        recovery.clear();
        assertTrue(recovery.begin(anchor, anchor));
        for (int i=0;i<40;i++) assertEquals(PositionRecovery.State.WAIT, recovery.settle(anchor,false,0));
        assertEquals(PositionRecovery.State.UNSAFE, recovery.settle(anchor, false, 0));
    }

    @Test void secondCorrectionRestartsSettlingButKeepsTheBurstOrigin() {
        var anchor = net.minecraft.world.phys.Vec3.atBottomCenterOf(ORIGIN);
        var recovery = new PositionRecovery();
        var next = anchor.add(.55, 0, 0);
        assertTrue(recovery.begin(anchor, next));
        assertEquals(PositionRecovery.State.WAIT, recovery.settle(next, true, 0));
        assertTrue(recovery.begin(next, anchor.add(.6,0,0)));
        assertEquals(PositionRecovery.State.WAIT, recovery.settle(next, true, 0));
        assertEquals(PositionRecovery.State.READY, recovery.settle(next, true, 0));
        assertFalse(recovery.begin(next, anchor.add(1.6,0,0)));
    }

    private static Clue at(int x, Kind kind) { return new Clue(ORIGIN.east(x),kind); }

    @Test void localEvidenceCrossesBordersAndDoesNotDoubleCount() {
        var chest = at(-1, STORAGE);
        var group = List.of(chest, chest, at(1, HOPPER), at(2,MACHINE));
        assertNull(detect(group, ORIGIN,16,Threshold.STRONG,List.of()));
        var hit = detect(group, ORIGIN,16,Threshold.LIKELY,List.of());
        assertEquals("Player build", hit.label());
        assertEquals(3, hit.evidence().size());
        assertNull(detect(group, ORIGIN,16,Threshold.LIKELY,List.of(hit)));
        var changed = new ArrayList<>(group);
        changed.add(at(3,STORAGE));
        assertNotNull(detect(changed, ORIGIN,16,Threshold.STRONG,List.of(hit)));
    }

    @Test void sensitivitiesAndRangeLimitFalseStops() {
        var chest = at(0,STORAGE);
        assertNull(detect(List.of(chest), ORIGIN,16,Threshold.LIKELY,List.of()));
        assertNull(detect(List.of(chest), ORIGIN,16,Threshold.ANY,List.of()));
        assertNull(detect(List.of(chest,at(7,HOPPER)), ORIGIN,16,Threshold.LIKELY,List.of()));
        assertNull(detect(List.of(chest,at(5,HOPPER)), ORIGIN,4,Threshold.LIKELY,List.of()));
        assertNull(detect(List.of(chest,new Clue(ORIGIN.above(17), HOPPER)), ORIGIN,16,Threshold.ANY,List.of()));
        assertEquals("Player build", detect(List.of(chest,at(1,SPAWNER),at(-1,HOPPER)), ORIGIN,16,Threshold.LIKELY,List.of()).label());
    }

    @Test void onlyQualifiedFindsStopMining() {
        for (var kind : Kind.values())
            assertNull(detect(List.of(at(1,kind)), ORIGIN,16,Threshold.ANY,List.of()));
        var pair = List.of(at(0,STORAGE), at(1,STORAGE));
        assertNull(detect(pair, ORIGIN,16,Threshold.LIKELY,List.of()));
        assertEquals("Storage cluster", detect(pair, ORIGIN,16,Threshold.ANY,List.of()).label());
        var group = List.of(at(0,STORAGE), at(1,STORAGE), at(2,STORAGE));
        assertEquals("Storage cluster", detect(group, ORIGIN,16,Threshold.LIKELY,List.of()).label());
        var machine = List.of(at(-1,REDSTONE),at(0,MACHINE),at(2,REDSTONE));
        assertEquals("Redstone machinery", detect(machine, ORIGIN,16,Threshold.LIKELY,List.of()).label());
        assertNull(detect(machine, ORIGIN,16,Threshold.STRONG,List.of()));
    }

    @Test void ordinarySpawnersNeedEvidenceOfAPlayerFarm() {
        var spawner = at(0,SPAWNER);
        for (var threshold : Threshold.values()) {
            assertNull(detect(List.of(spawner,at(2,STORAGE)), ORIGIN,16,threshold,List.of()));
            assertNull(detect(List.of(spawner,at(3,SPAWNER)), ORIGIN,16,threshold,List.of()));
        }
        var farm = List.of(spawner, at(2,HOPPER));
        assertEquals("Spawner farm", detect(farm, ORIGIN,16,Threshold.LIKELY,List.of()).label());
        assertNull(detect(farm, ORIGIN,16,Threshold.STRONG,List.of()));
    }

    @Test void widerRetryCanBypassAWallBeyondNormalSearch() {
        var route = new TunnelPlanner(ORIGIN, Direction.NORTH, -51);
        java.util.function.ToDoubleFunction<TunnelPlanner.Step> cost = step ->
                step.to().getZ() == ORIGIN.getZ()-1 && Math.abs(step.to().getX()-ORIGIN.getX()) < 23
                        ? Double.POSITIVE_INFINITY : 1;
        assertTrue(new TunnelPathfinder(route, ORIGIN, false, cost).advance(10000, Long.MAX_VALUE).isEmpty());
        var detour = new TunnelPathfinder(route, ORIGIN, false, cost, TunnelPathfinder.WIDTH * 2)
                .advance(10000, Long.MAX_VALUE);
        assertEquals(ORIGIN.north(TunnelPathfinder.AHEAD), detour.getLast().to());
        assertTrue(detour.stream().anyMatch(s -> Math.abs(s.to().getX()-ORIGIN.getX()) == 23));
    }

    @Test void displayCapDoesNotHideEvidence() {
        List<Clue> clues = new ArrayList<>();
        for (int x=-7; x<8; x++) for (int z=-7; z<8; z++) for (int y=-5; y<=5; y++)
            clues.add(new Clue(ORIGIN.offset(x,y,z), MACHINE));
        clues.add(at(14,STORAGE));
        clues.add(at(15,HOPPER));
        assertEquals("Player build", detect(clues, ORIGIN,16,Threshold.LIKELY,List.of()).label());
    }

    @Test void upgradeOldDelayAndClampTarget(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("client.json");
        var store = new ConfigStore(file);
        Files.writeString(file, "{\"tunnelSearch\":{\"target\":\"STRUCTURES\",\"actionDelay\":2,\"targetY\":-123}}");
        var settings = store.load().basehunter;
        assertEquals(0, settings.actionDelay);
        assertEquals(-63, settings.targetY);
        Files.writeString(file, "{\"tunnelSearch\":{\"target\":\"BOTH\",\"actionDelay\":5,\"targetY\":999}}");
        settings = store.load().basehunter;
        assertEquals(5, settings.actionDelay);
        assertEquals(317, settings.targetY);
    }

    @Test void settingsMigrateClampAndNeverStoreAJob(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("client.json");
        var store = new ConfigStore(file);
        Files.writeString(file, "{\"tunnelSearch\":null}");
        assertNotNull(store.load().basehunter);
        assertEquals(-51,store.load().basehunter.targetY);
        Files.writeString(file, "{\"tunnelSearch\":{\"target\":\"bad\",\"threshold\":null,\"digDown\":false,\"targetY\":-20,\"distance\":0,\"radius\":800,\"reserve\":-4,\"hudX\":900}}");
        var settings = store.load().basehunter;
        assertEquals(-20, settings.targetY);
        assertEquals(Threshold.LIKELY,settings.threshold);
        assertThrows(NoSuchFieldException.class, () -> settings.getClass().getField("target"));
        assertThrows(NoSuchFieldException.class, () -> settings.getClass().getField("digDown"));
        assertThrows(NoSuchFieldException.class, () -> settings.getClass().getField("distance"));
        assertTrue(settings.avoidCaves && settings.crawl);
        assertEquals(32,settings.radius);
        assertEquals(1,settings.reserve);
        assertEquals(100,settings.hudX);
        ClientConfig base = new ClientConfig();
        base.basehunter.favorite = true;
        base.basehunter.targetY = 10;
        base.basehunter.actionDelay = 2;
        base.basehunter.threshold = Threshold.STRONG;
        store.saveOrThrow(base);
        ClientConfig loaded = new ClientConfig();
        loaded.applyProfile(store.load());
        assertTrue(loaded.basehunter.favorite);
        assertEquals(10, loaded.basehunter.targetY);
        assertEquals(2, loaded.basehunter.actionDelay);
        assertEquals(Threshold.STRONG,loaded.basehunter.threshold);
        assertThrows(NoSuchFieldException.class, () -> loaded.basehunter.getClass().getField("enabled"));
    }
}
