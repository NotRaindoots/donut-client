package dev.donut.client.tunnel;

import dev.donut.client.tunnel.StructureDetector.Hit;
import java.util.random.RandomGenerator;

/** Debounce only discoveries that depend on redstone. Count complete scans. */
final class RedstoneCheck {
    private final RandomGenerator random;
    private Hit candidate;
    private int remaining;

    RedstoneCheck(RandomGenerator random) { this.random = random; }
    int remaining() { return remaining; }
    void clear() { candidate = null; remaining = 0; }

    Hit observe(Hit current, int maxTicks) {
        if (current == null || !current.needsRedstone() || maxTicks == 0) {
            clear();
            return current;
        }
        // Walking can change the nearest anchor or reveal more of the circuit.
        // A replacement group must earn its own full confirmation interval.
        if (candidate == null || !current.covers(candidate.evidence())) {
            candidate = current;
            remaining = random.nextInt((maxTicks + 1) / 2, maxTicks + 1);
        } else if (--remaining == 0) {
            clear();
            return current;
        }
        return null;
    }
}
