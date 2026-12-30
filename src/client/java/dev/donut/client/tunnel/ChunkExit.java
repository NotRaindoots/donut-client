package dev.donut.client.tunnel;

import dev.donut.client.tunnel.TunnelPlanner.Step;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Compare straight, traversable exits. The ordinary pathfinder handles bends. */
final class ChunkExit {
    private ChunkExit() {}

    static int distance(BlockPos at, Direction dir) {
        int offset = (dir.getStepX() != 0 ? at.getX() : at.getZ()) & 15;
        return dir.getStepX() + dir.getStepZ() > 0 ? 16 - offset : offset + 1;
    }

    static Direction choose(HuntMap map, BlockPos at, Direction forward, boolean crawl,
                            ToDoubleFunction<Step> mining) {
        Direction best = null;
        double fastest = Double.POSITIVE_INFINITY;
        for (var dir : new Direction[]{forward, forward.getCounterClockWise(), forward.getClockWise(),
                forward.getOpposite()}) {
            int distance = distance(at, dir);
            if (map.enteredChunk(at.relative(dir, distance))) continue;
            double ticks = dir == forward ? 0 : dir == forward.getOpposite() ? 8 : 4;
            BlockPos from = at;
            // A one-block exit into a dead end is not a useful new heading.
            for (int i = 1; i <= Math.max(16, distance + 3) && ticks < fastest; i++) {
                BlockPos to = from.relative(dir);
                double cost = mining.applyAsDouble(new Step(from, to, crawl));
                if (!Double.isFinite(cost)) { ticks = Double.POSITIVE_INFINITY; break; }
                if (i <= distance) ticks += Math.max(crawl ? 16 : 4, cost);
                from = to;
            }
            if (ticks < fastest) {
                fastest = ticks;
                best = dir;
            }
        }
        return best;
    }
}
