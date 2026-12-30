package dev.donut.client.tunnel;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Local route coverage, motion intervals and counts by block for the current run.
 * No positions, server identifiers, chat or packet contents. */
final class MiningDiagnostics {
    private static final Logger LOG = LoggerFactory.getLogger("Donut/Basehunter");
    private final Consumer<String> log;
    private final RouteDiagnostics route;
    private final Map<Material, Counts> totals = new LinkedHashMap<>();
    private int run;
    private String phase;
    private int ticks, confirmed, totalWait, maxWait, restored, corrections, unattributed, paused, terrain, timeouts;
    private int centeringTicks, footingTicks, footingKept, footingReset;
    private Counts active;
    private boolean corrected;

    private record Material(String phase, String block) {}

    private static final class Counts {
        int attempts, confirmed, restored, corrections, correctedAttempts, timeouts;
        boolean changed;

        double perHundred(int count) {
            return Math.round(1000.0 * count / attempts) / 10.0;
        }
    }

    MiningDiagnostics() { this(LOG::info); }
    MiningDiagnostics(Consumer<String> log) { this(log, System::nanoTime); }
    MiningDiagnostics(Consumer<String> log, LongSupplier clock) {
        this.log = log;
        route = new RouteDiagnostics(clock);
    }

    void startRun() {
        run++;
        route.reset();
        totals.clear();
        endAttempt();
    }

    void mapped(BlockPos at) { route.record(at); }
    void relocated() { route.relocated(); }

    void release() {
        flush();
        route.suspend();
    }

    void tick(int aboveTarget, boolean crawling) {
        String current = aboveTarget < 0 ? "climb" : aboveTarget > 0 ? "shaft" : crawling ? "crawl" : "tunnel";
        if (ticks >= 200 || phase != null && !current.equals(phase)) flush();
        phase = current;
        ticks++;
    }

    // Hold the original ID and phase through local air prediction and reply
    // processing. A log interval can end halfway through a single attempt.
    void startAttempt(String block) {
        active = totals.computeIfAbsent(new Material(phase, block), ignored -> new Counts());
        active.attempts++;
        active.changed = true;
        corrected = false;
    }

    void endAttempt() { active = null; }

    void confirmed(int wait) {
        if (ticks > 0) {
            confirmed++;
            totalWait += wait;
            maxWait = Math.max(maxWait, wait);
        }
        if (active != null) {
            active.confirmed++;
            active.changed = true;
        }
    }

    void restored() {
        if (ticks > 0) restored++;
        if (active != null) {
            active.restored++;
            active.changed = true;
        }
    }

    void correction() {
        corrections++;
        if (active == null) {
            unattributed++;
            return;
        }
        active.corrections++;
        if (!corrected) active.correctedAttempts++;
        corrected = true;
        active.changed = true;
    }

    void pause() { paused++; }
    void terrainWait() { terrain++; }
    void centering() { centeringTicks++; }
    void repairing() { footingTicks++; }
    void footingCorrection(boolean kept) {
        if (kept) footingKept++;
        else footingReset++;
    }
    void timeout() {
        timeouts++;
        if (active != null) {
            active.timeouts++;
            active.changed = true;
        }
    }

    void flush() {
        if (ticks > 0) {
            route.report(run, log);
            log.accept("[Basehunter] motion phase=" + phase + " ticks=" + ticks + " confirmed=" + confirmed
                    + " avgReplyTicks=" + (confirmed == 0 ? 0 : Math.round(10.0 * totalWait / confirmed) / 10.0)
                    + " maxReplyTicks=" + maxWait + " restored=" + restored + " corrections=" + corrections
                    + " scheduledPauseTicks=" + paused + " terrainWaitTicks=" + terrain + " timeouts=" + timeouts
                    + " unattributedCorrections=" + unattributed
                    + " centeringTicks=" + centeringTicks + " footingTicks=" + footingTicks
                    + " footingKept=" + footingKept + " footingReset=" + footingReset + " run=" + run);
        }
        totals.forEach((key, c) -> {
            if (!c.changed) return;
            log.accept("[Basehunter] block run=" + run + " phase=" + key.phase + " block=" + key.block
                    + " attempts=" + c.attempts + " confirmed=" + c.confirmed + " restored=" + c.restored
                    + " corrections=" + c.corrections + " correctedAttempts=" + c.correctedAttempts
                    + " correctedPct=" + c.perHundred(c.correctedAttempts)
                    + " correctionsPer100=" + c.perHundred(c.corrections) + " timeouts=" + c.timeouts);
            c.changed = false;
        });
        ticks = confirmed = totalWait = maxWait = restored = corrections = unattributed = paused = terrain = timeouts = 0;
        centeringTicks = footingTicks = footingKept = footingReset = 0;
        phase = null;
    }
}
