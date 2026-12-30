package dev.donut.client.tunnel;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MiningDiagnosticsTest {
    private final List<String> log = new ArrayList<>();
    private final MiningDiagnostics diagnostics = new MiningDiagnostics(log::add);

    @Test void separateBlocksAndRetriesAndCountACorrectionBurstOncePerAttempt() {
        diagnostics.startRun();
        diagnostics.tick(0, false);
        diagnostics.correction(); // Walking before a cut.
        diagnostics.startAttempt("minecraft:stone");
        diagnostics.confirmed(2);
        diagnostics.endAttempt();
        diagnostics.correction(); // Cooldown before the next cut.
        diagnostics.startAttempt("minecraft:deepslate");
        for (int i = 0; i < 3; i++) diagnostics.correction();
        diagnostics.restored();
        diagnostics.endAttempt();
        diagnostics.startAttempt("minecraft:deepslate");
        diagnostics.confirmed(4);
        diagnostics.endAttempt();
        diagnostics.flush();

        assertEquals(3, log.size());
        assertTrue(log.getFirst().contains("confirmed=2 avgReplyTicks=3.0 maxReplyTicks=4 restored=1 corrections=5"));
        assertTrue(log.getFirst().contains("unattributedCorrections=2"));
        assertTrue(log.get(1).contains("block=minecraft:stone attempts=1 confirmed=1 restored=0 corrections=0"));
        assertTrue(log.get(2).contains("block=minecraft:deepslate attempts=2 confirmed=1 restored=1 corrections=3"
                + " correctedAttempts=1 correctedPct=50.0 correctionsPer100=150.0"));
    }

    @Test void longCutKeepsItsPhaseAndOneAttemptAcrossReportingBoundaries() {
        diagnostics.startRun();
        diagnostics.tick(1, false);
        diagnostics.startAttempt("minecraft:deepslate");
        diagnostics.correction();
        for (int i = 0; i < 200; i++) diagnostics.tick(1, false);
        assertEquals(2, log.size());
        assertTrue(log.getFirst().contains("phase=shaft ticks=200"));
        diagnostics.correction();
        diagnostics.tick(0, true);
        diagnostics.correction();
        diagnostics.confirmed(6);
        diagnostics.endAttempt();
        diagnostics.startAttempt("minecraft:deepslate");
        diagnostics.confirmed(2);
        diagnostics.endAttempt();
        diagnostics.flush();
        assertTrue(log.get(log.size() - 2).contains("phase=shaft block=minecraft:deepslate attempts=1 confirmed=1"
                + " restored=0 corrections=3 correctedAttempts=1 correctedPct=100.0"));
        assertTrue(log.getLast().contains("phase=crawl block=minecraft:deepslate attempts=1 confirmed=1"
                + " restored=0 corrections=0 correctedAttempts=0 correctedPct=0.0"));
    }

    @Test void pausedRunRetainsTotalsAndNewRunClearsThem() {
        diagnostics.startRun();
        diagnostics.tick(0, true);
        diagnostics.startAttempt("example:slate");
        diagnostics.correction();
        diagnostics.timeout();
        diagnostics.endAttempt();
        diagnostics.flush();
        diagnostics.tick(0, true);
        diagnostics.startAttempt("example:slate");
        diagnostics.confirmed(2);
        diagnostics.endAttempt();
        diagnostics.flush();
        assertTrue(log.getLast().contains("run=1 phase=crawl block=example:slate attempts=2 confirmed=1"));
        assertTrue(log.getLast().endsWith("timeouts=1"));
        diagnostics.startRun();
        diagnostics.tick(0, true);
        diagnostics.startAttempt("example:slate");
        diagnostics.confirmed(3);
        diagnostics.endAttempt();
        diagnostics.flush();
        assertTrue(log.getLast().contains("run=2 phase=crawl block=example:slate attempts=1 confirmed=1"
                + " restored=0 corrections=0 correctedAttempts=0"));
        assertEquals(6, log.size());
    }

    @Test void footingCorrectionsAndCenteringAreReportedPerInterval() {
        diagnostics.startRun();
        diagnostics.tick(1, false);
        diagnostics.centering();
        for (boolean kept : new boolean[]{true, true, false}) {
            diagnostics.tick(1, false);
            diagnostics.repairing();
            diagnostics.correction();
            diagnostics.footingCorrection(kept);
        }
        diagnostics.tick(0, false);
        diagnostics.release();
        assertEquals(2, log.size());
        assertTrue(log.getFirst().contains("centeringTicks=1 footingTicks=3 footingKept=2 footingReset=1"));
        assertTrue(log.getLast().contains("centeringTicks=0 footingTicks=0 footingKept=0 footingReset=0"));
    }

    @Test void ascentHasItsOwnPhaseUntilThePlayerReachesTheTunnel() {
        diagnostics.startRun();
        diagnostics.tick(-7, false);
        diagnostics.tick(-1, true);
        diagnostics.tick(0, false);
        diagnostics.release();
        assertTrue(log.getFirst().contains("phase=climb ticks=2"));
        assertTrue(log.getLast().contains("phase=tunnel ticks=1"));
    }

    @Test void idleIntervalsNeverInheritTheLastBlockOrLogAnInventedType() {
        diagnostics.startRun();
        diagnostics.tick(0, false);
        diagnostics.startAttempt("minecraft:stone");
        diagnostics.endAttempt(); // Interrupted before confirmation.
        diagnostics.flush();
        log.clear();
        diagnostics.tick(0, false);
        diagnostics.correction();
        diagnostics.flush();
        diagnostics.flush();
        assertEquals(1, log.size());
        assertTrue(log.getFirst().contains("unattributedCorrections=1"));
        assertFalse(log.getFirst().contains("stone"));
    }
}
