package dev.donut.client.tunnel;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

/** A run starts measuring at its first grounded map sample. All timestamps
 * in the rolling window use elapsed control time, including mining delays. */
final class RouteDiagnostics {
    private static final long MINUTE = 60_000_000_000L;
    private final LongSupplier clock;
    private final LongOpenHashSet visited = new LongOpenHashSet();
    private final Long2LongOpenHashMap lastSeen = new Long2LongOpenHashMap();
    private final ArrayDeque<Long> recentEntries = new ArrayDeque<>();
    private final ArrayDeque<Long> recentTurns = new ArrayDeque<>();
    private BlockPos previous, lastStep;
    private int turns;
    private long accumulated, started;
    private boolean active;

    RouteDiagnostics(LongSupplier clock) { this.clock = clock; }

    void reset() {
        visited.clear();
        lastSeen.clear();
        recentEntries.clear();
        recentTurns.clear();
        relocated();
        turns = 0;
        accumulated = 0;
        active = false;
    }

    void relocated() {
        previous = lastStep = null;
    }

    void record(BlockPos at) {
        long now = clock.getAsLong();
        if (!active) {
            if (!at.equals(previous)) relocated();
            started = now;
            active = true;
        }
        long elapsed = accumulated + (now - started);
        long chunk = ChunkPos.asLong(at.getX() >> 4, at.getZ() >> 4);
        lastSeen.put(chunk, elapsed);
        if (at.equals(previous)) return;

        // The start is a visited chunk, but standing still earns no new ground.
        if (visited.add(chunk) && visited.size() > 1) recentEntries.addLast(elapsed);
        if (previous != null && at.getY() == previous.getY() && at.distManhattan(previous) == 1) {
            BlockPos step = at.subtract(previous);
            if (lastStep != null && !lastStep.equals(step)) {
                turns++;
                recentTurns.addLast(elapsed);
            }
            lastStep = step;
        } else {
            // A gap between scans gives no evidence of which way we walked.
            lastStep = null;
        }
        previous = at.immutable();
    }

    void suspend() {
        if (active) accumulated += clock.getAsLong() - started;
        active = false;
    }

    void report(int run, Consumer<String> log) {
        if (!active) return;
        long elapsed = accumulated + (clock.getAsLong() - started);
        long cutoff = elapsed - MINUTE;
        lastSeen.long2LongEntrySet().removeIf(entry -> entry.getLongValue() <= cutoff);
        while (!recentEntries.isEmpty() && recentEntries.getFirst() <= cutoff) recentEntries.removeFirst();
        while (!recentTurns.isEmpty() && recentTurns.getFirst() <= cutoff) recentTurns.removeFirst();
        double perMinute = elapsed == 0 ? 0 : (double) MINUTE / elapsed;
        log.accept(String.format(Locale.ROOT,
                "[Basehunter] coverage run=%d activeSeconds=%.2f uniqueChunks=%d newChunksPerMinute=%.2f"
                + " turns=%d turnsPerMinute=%.2f uniqueChunksLast60s=%d newChunksLast60s=%d turnsLast60s=%d",
                run, elapsed / 1e9, visited.size(), (visited.size() - 1) * perMinute,
                turns, turns * perMinute, lastSeen.size(), recentEntries.size(), recentTurns.size()));
    }
}
