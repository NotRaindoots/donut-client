package dev.donut.client.tunnel;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RouteDiagnosticsTest {
    private final List<String> coverage = new ArrayList<>();
    private long seconds;
    private final MiningDiagnostics diagnostics = new MiningDiagnostics(line -> {
        if (line.startsWith("[Basehunter] coverage ")) coverage.add(line);
    }, () -> seconds * 1_000_000_000L);

    private void sample(long at, int x, int z) {
        seconds = at;
        diagnostics.tick(0, false);
        diagnostics.mapped(new BlockPos(x, -51, z));
    }

    @Test void startAndRepeatedScansEarnNoNewChunksOrTurns() {
        diagnostics.startRun();
        diagnostics.tick(1, false);
        seconds = 90;
        diagnostics.flush();
        assertTrue(coverage.isEmpty());
        sample(100, 15, 0);
        diagnostics.flush();
        assertEquals("[Basehunter] coverage run=1 activeSeconds=0.00 uniqueChunks=1 newChunksPerMinute=0.00"
                + " turns=0 turnsPerMinute=0.00 uniqueChunksLast60s=1 newChunksLast60s=0 turnsLast60s=0", coverage.getFirst());
        sample(180, 15, 0);
        diagnostics.release();
        diagnostics.release();
        assertEquals(2, coverage.size());
        assertEquals(coverage.getFirst().replace("activeSeconds=0.00", "activeSeconds=80.00"), coverage.getLast());
    }

    @Test void rollingCountsExpireAndRevisitsOnlyRefreshLastSeen() {
        diagnostics.startRun();
        sample(0, 15, 0);
        sample(10, 16, 0);   // East across the X boundary.
        sample(20, 16, -1);  // North into negative Z.
        sample(30, 15, -1);  // West.
        sample(40, 16, -1);  // Reverse into an old chunk.
        sample(60, 16, -1);
        diagnostics.flush();
        assertEquals("[Basehunter] coverage run=1 activeSeconds=60.00 uniqueChunks=4 newChunksPerMinute=3.00"
                + " turns=3 turnsPerMinute=3.00 uniqueChunksLast60s=3 newChunksLast60s=3 turnsLast60s=3", coverage.getLast());
        sample(80, 16, -1);
        diagnostics.flush();
        assertTrue(coverage.getLast().endsWith("uniqueChunksLast60s=2 newChunksLast60s=1 turnsLast60s=2"));
        sample(120, 16, -1);
        diagnostics.release();
        assertTrue(coverage.getLast().endsWith("uniqueChunks=4 newChunksPerMinute=1.50 turns=3 turnsPerMinute=1.50"
                + " uniqueChunksLast60s=1 newChunksLast60s=0 turnsLast60s=0"));
    }

    @Test void intervalAndPhaseChangesKeepHeadingButReleasedTimeDoesNotCount() {
        diagnostics.startRun();
        sample(0, 0, 0);
        sample(1, -1, 0);
        for (int i = 0; i < 198; i++) diagnostics.tick(0, false);
        sample(10, -1, 0);
        assertTrue(coverage.getFirst().contains("activeSeconds=10.00 uniqueChunks=2 newChunksPerMinute=6.00"));
        seconds = 15;
        diagnostics.tick(0, true);
        diagnostics.mapped(new BlockPos(-1, -51, 1));
        diagnostics.pause();
        seconds = 20;
        diagnostics.release();
        sample(620, -1, 1);
        sample(630, -1, 2);
        diagnostics.release();
        assertEquals("[Basehunter] coverage run=1 activeSeconds=30.00 uniqueChunks=2 newChunksPerMinute=2.00"
                + " turns=1 turnsPerMinute=2.00 uniqueChunksLast60s=2 newChunksLast60s=1 turnsLast60s=1", coverage.getLast());
        diagnostics.startRun();
        sample(640, -1, 2);
        sample(650, -2, 2);
        diagnostics.release();
        assertTrue(coverage.getLast().contains("run=2 activeSeconds=10.00 uniqueChunks=1 newChunksPerMinute=0.00"
                + " turns=0 turnsPerMinute=0.00 uniqueChunksLast60s=1 newChunksLast60s=0 turnsLast60s=0"));
    }

    @Test void correctionsAndGapsCannotManufactureTurns() {
        diagnostics.startRun();
        sample(0, 1, 1);
        sample(1, 2, 1);
        diagnostics.correction();
        diagnostics.relocated();
        sample(2, 1, 1);  // Snapped back one block.
        sample(3, 2, 1);
        sample(4, 3, 2);  // Diagonal gap.
        sample(5, 3, 3);
        sample(6, 3, 7);  // Missed columns.
        sample(7, 4, 7);
        diagnostics.release();
        sample(90, 3, 7); // Moved during a pause.
        sample(91, 4, 7);
        diagnostics.correction(); // Within the same block.
        sample(92, 4, 8);
        diagnostics.release();
        assertTrue(coverage.getFirst().contains(" turns=0 "));
        assertTrue(coverage.getLast().contains(" turns=1 "));
    }
}
