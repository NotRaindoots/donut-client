package dev.donut.client.tunnel;

import java.util.SplittableRandom;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Long-range goals in map coordinates. Only the local A* planner reads terrain. */
public final class GlobalSurvey {
    private GlobalSurvey() {}

    // Nested rectangular turns have a diagonal gap at their outer corner.
    // Spacing <= (1 + 1/sqrt(2)) * radius covers that gap on a flat layer.
    public static int spacing(int radius) { return radius * 5 / 3; }
    static int defaultSpan(int radius) { return Math.max(32, radius * 4); }

    record Leg(BlockPos end, Direction heading, int number, int radius, int span, boolean clockwise) {
        static Leg first(BlockPos start, Direction heading, int radius) {
            return first(start, heading, radius, 0);
        }

        static Leg first(BlockPos start, Direction heading, int radius, int seed) {
            int span = defaultSpan(radius);
            boolean clockwise = false;
            if (seed != 0) {
                var random = new SplittableRandom(start.asLong() ^ seed);
                span = random.nextInt(Math.max(32, span - radius / 2), span + radius / 2 + 1);
                clockwise = random.nextBoolean();
            }
            return new Leg(start.relative(heading, span), heading, 0, radius, span, clockwise);
        }

        int remaining(BlockPos at) {
            return (end.getX() - at.getX()) * heading.getStepX()
                    + (end.getZ() - at.getZ()) * heading.getStepZ();
        }

        boolean onLine(BlockPos at) {
            return heading.getStepX() == 0 ? at.getX() == end.getX() : at.getZ() == end.getZ();
        }

        Leg next() {
            Direction turn = clockwise ? heading.getClockWise() : heading.getCounterClockWise();
            // Keep the same base length on both long sides, so parallel passes
            // are still exactly spacing(radius) apart even after a restart.
            int distance = ((number & 1) == 1 ? span : 0) + (number / 2 + 1) * spacing(radius);
            return new Leg(end.relative(turn, distance), turn, number + 1, radius, span, clockwise);
        }

        Leg from(BlockPos at) {
            if (remaining(at) > 0) return this;
            var turn = next();
            // A wide detour can put us beyond the next corner as well.
            return turn.remaining(at) > 0 ? turn
                    : new Leg(at.relative(turn.heading, span), turn.heading, 0, radius, span, clockwise);
        }
    }

    /** Preview a goal without advancing the saved sweep. The caller may still
     * be mining the last column before the corner, or be rolled back. */
    static Leg propose(HuntMap map, BlockPos at, Direction facing, int radius, Predicate<BlockPos> open) {
        return propose(map, at, facing, radius, open, 0);
    }

    static Leg propose(HuntMap map, BlockPos at, Direction facing, int radius, Predicate<BlockPos> open, int seed) {
        Leg saved = map.leg();
        Leg leg = saved == null ? Leg.first(at, map.headings(at, facing, radius, false, open).getFirst(), radius, seed)
                : saved.from(at);
        int ahead = Math.min(TunnelPathfinder.AHEAD, leg.remaining(at));
        if (ahead < 6 || addsCoverage(map, at, leg.heading, ahead, radius)) return leg;

        // Deep inside an existing survey, find the least expensive way to its
        // edge, including exits well beyond the HUD and loaded chunks.
        Direction exit = bestExit(map, at, leg.heading, radius);
        return exit == leg.heading ? leg : Leg.first(at, exit, radius, seed);
    }

    /** Test the whole strip swept by the detector, including both sides of
     * the tunnel. A covered centerline often exposes fresh ground at the edges. */
    static boolean addsCoverage(HuntMap map, BlockPos at, Direction direction, int distance, int radius) {
        int x = at.getX(), z = at.getZ();
        int ex = x + direction.getStepX() * distance, ez = z + direction.getStepZ() * distance;
        int minX = Math.min(x, ex), minZ = Math.min(z, ez), maxX = Math.max(x, ex), maxZ = Math.max(z, ez);
        int rr = 4 * radius * radius;
        for (int tx = (minX - radius) >> 2; tx <= (maxX + radius) >> 2; tx++) {
            for (int tz = (minZ - radius) >> 2; tz <= (maxZ + radius) >> 2; tz++) {
                int cx = 8 * tx + 3, cz = 8 * tz + 3;
                int dx = cx - 2 * x, dz = cz - 2 * z;
                if (dx * dx + dz * dz <= rr) continue; // Already in this scan, even during lookahead.
                dx = cx - Math.clamp(cx, 2 * minX, 2 * maxX);
                dz = cz - Math.clamp(cz, 2 * minZ, 2 * maxZ);
                if (dx * dx + dz * dz <= rr && !map.searched(tx * 4, tz * 4)) return true;
            }
        }
        return false;
    }

    private static Direction bestExit(HuntMap map, BlockPos at, Direction heading, int radius) {
        Direction best = heading;
        int cheapest = Integer.MAX_VALUE;
        for (Direction dir : new Direction[]{heading, heading.getCounterClockWise(), heading.getClockWise(),
                heading.getOpposite()}) {
            int cost = dir == heading ? 0 : dir == heading.getOpposite() ? 12 : 5;
            int dx = dir.getStepX(), dz = dir.getStepZ();
            // Four linear probes, independent of the number of saved tiles.
            for (int i = 1; i <= 1024 && cost < cheapest; i++) {
                int x = at.getX() + i * dx, z = at.getZ() + i * dz;
                cost += map.walked(x, z) ? 1 : 4;
                if (!map.searched(x + (radius - 2) * dx, z + (radius - 2) * dz)) {
                    if (cost < cheapest) {
                        cheapest = cost;
                        best = dir;
                    }
                    break;
                }
            }
        }
        return best;
    }
}
