package dev.donut.client.tunnel;

import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** One search depth. A tile covers 4x4 columns. Its presence means its center
 * was searched, and its 16 bits record the precise columns walked. */
public final class HuntMap {
    static final int LIMIT = 65_536;
    private final Long2IntLinkedOpenHashMap tiles = new Long2IntLinkedOpenHashMap();
    private int visited;
    private int revision;
    private BlockPos last;
    private int lastRadius;
    private View cached;
    private GlobalSurvey.Leg leg;

    GlobalSurvey.Leg leg() { return leg; }
    void setLeg(GlobalSurvey.Leg next) {
        if (java.util.Objects.equals(leg, next)) return;
        leg = next;
        revision++;
    }

    private static long key(int x, int z) { return (long)x << 32 | (z & 0xffffffffL); }
    private static int bit(int x, int z) { return 1 << ((x & 3) + 4 * (z & 3)); }

    int size() { return tiles.size(); }
    int revision() { return revision; }
    int visited() { return visited; }
    boolean walked(int x, int z) { return (tiles.get(key(x >> 2, z >> 2)) & bit(x, z)) != 0; }
    boolean searched(int x, int z) { return tiles.containsKey(key(x >> 2, z >> 2)); }
    // A scan can overlap several chunks. Only a real footstep counts as entry.
    boolean enteredChunk(BlockPos at) {
        int x = (at.getX() >> 4) * 4, z = (at.getZ() >> 4) * 4;
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++)
                if (tiles.get(key(x + i, z + j)) != 0) return true;
        return false;
    }
    boolean interior(BlockPos at, int radius) {
        int x = at.getX(), z = at.getZ(), offset = radius + 2;
        return searched(x, z) && searched(x + offset, z) && searched(x - offset, z)
                && searched(x, z + offset) && searched(x, z - offset);
    }

    void clear() {
        tiles.clear();
        last = null;
        leg = null;
        cached = null;
        visited = 0;
        revision++;
    }

    // Called only after the live structure index has checked a grounded position.
    void record(BlockPos feet, int radius) {
        if (feet.equals(last) && radius == lastRadius) return;
        if (leg != null) {
            if (radius != leg.radius() || last == null || last.distSqr(feet) > 64) leg = null;
            else leg = leg.from(feet);
        }
        last = feet.immutable();
        lastRadius = radius;
        int x = feet.getX(), z = feet.getZ();
        for (int tx = (x - radius) >> 2; tx <= (x + radius) >> 2; tx++) {
            for (int tz = (z - radius) >> 2; tz <= (z + radius) >> 2; tz++) {
                // Doubled coordinates keep the center of each even-sized tile exact.
                int dx = tx * 8 + 3 - 2 * x, dz = tz * 8 + 3 - 2 * z;
                if (dx * dx + dz * dz > 4 * radius * radius) continue;
                long id = key(tx, tz);
                int mask = tiles.get(id);
                if (tx == (x >> 2) && tz == (z >> 2)) mask |= bit(x, z);
                put(id, mask);
            }
        }
        cached = null;
        revision++;
    }

    private void put(long id, int mask) {
        int old = tiles.putAndMoveToLast(id, mask);
        visited += Integer.bitCount(mask) - Integer.bitCount(old);
        if (tiles.size() > LIMIT) visited -= Integer.bitCount(tiles.removeFirstInt());
    }

    record Snapshot(long[] keys, int[] masks, GlobalSurvey.Leg leg, BlockPos last) {}
    Snapshot snapshot() { return new Snapshot(tiles.keySet().toLongArray(), tiles.values().toIntArray(), leg, last); }
    void restore(Snapshot data) {
        clear();
        for (int i = 0; i < data.keys.length; i++) put(data.keys[i], data.masks[i]);
        leg = data.leg;
        last = data.last;
        lastRadius = leg == null ? 0 : leg.radius();
    }

    private record Choice(Direction direction, int walked, int covered, int penalty) {
        int score() { return 4 * walked + covered + penalty; }
    }

    // Compare the NEW strip each heading would expose beyond the current scan.
    // Repeated feet matter more than incidental overlap at the edge of a search.
    private Choice score(BlockPos at, Direction dir, int radius, int penalty, Predicate<BlockPos> open) {
        int walked = 0, covered = 0, dx = dir.getStepX(), dz = dir.getStepZ();
        for (int i = 1; i <= 12; i++)
            if (walked(at.getX() + dx * i, at.getZ() + dz * i) && open.test(at.relative(dir, i))) walked++;
        for (int dist = radius + 4; dist <= radius + 12; dist += 4) {
            for (int i = -2; i <= 2; i++) {
                int side = i * radius / 2;
                if (searched(at.getX() + dx * dist - dz * side, at.getZ() + dz * dist + dx * side)) covered++;
            }
        }
        return new Choice(dir, walked, covered, penalty);
    }

    /** Candidate headings only. Each must still pass the normal live A* search. */
    List<Direction> headings(BlockPos at, Direction forward, int radius, boolean blocked, Predicate<BlockPos> open) {
        var ahead = score(at, forward, radius, 0, open);
        if (!blocked && ahead.walked < 6 && ahead.covered < 12) return List.of(forward);
        var sides = new ArrayList<>(List.of(score(at, forward.getCounterClockWise(), radius, 3, open),
                score(at, forward.getClockWise(), radius, 3, open), score(at, forward.getOpposite(), radius, 10, open)));
        sides.sort(Comparator.comparingInt(Choice::score));
        List<Direction> result = new ArrayList<>(4);
        if (blocked) result.add(forward); // Recheck the obstruction once before turning.
        for (var side : sides)
            if (blocked || side.score() + 5 <= ahead.score()) result.add(side.direction);
        if (!blocked) result.add(forward);
        return result;
    }

    public enum Tile { UNKNOWN, SEARCHED, WALKED }
    public record View(int x, int z, int scale, int visited, List<Tile> cells) {
        public static final int HALF = 5, WIDTH = 2 * HALF + 1;
        public Tile at(int col, int row) { return cells.get(row * WIDTH + col); }
    }

    /** A north-up, immutable window. Panning or changing a tile invalidates it. */
    View view(BlockPos center, int radius) {
        int scale = radius > 16 ? 8 : 4;
        int x = Math.floorDiv(center.getX(), scale), z = Math.floorDiv(center.getZ(), scale);
        if (cached != null && cached.x == x && cached.z == z && cached.scale == scale) return cached;
        int group = scale / 4;
        var cells = new ArrayList<Tile>(View.WIDTH * View.WIDTH);
        for (int tz = z - View.HALF; tz <= z + View.HALF; tz++) {
            for (int tx = x - View.HALF; tx <= x + View.HALF; tx++) {
                Tile tile = Tile.UNKNOWN;
                for (int i = 0; i < group; i++) for (int j = 0; j < group; j++) {
                    int mask = tiles.getOrDefault(key(tx * group + i, tz * group + j), -1);
                    if (mask > 0) tile = Tile.WALKED;
                    else if (mask == 0 && tile == Tile.UNKNOWN) tile = Tile.SEARCHED;
                }
                cells.add(tile);
            }
        }
        return cached = new View(x, z, scale, visited, List.copyOf(cells));
    }
}
