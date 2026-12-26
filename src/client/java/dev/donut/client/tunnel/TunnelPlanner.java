package dev.donut.client.tunnel;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Mine the block underfoot to descend. Only level tunnels use horizontal steps. */
public record TunnelPlanner(BlockPos start, Direction heading, int targetY) {
    public TunnelPlanner {
        if (!heading.getAxis().isHorizontal() || targetY > start.getY())
            throw new IllegalArgumentException("Invalid tunnel route");
    }

    public int descent() { return start.getY() - targetY; }
    public BlockPos exit() { return start.atY(targetY); }
    public int progress(BlockPos at) {
        return (at.getX() - exit().getX()) * heading.getStepX() + (at.getZ() - exit().getZ()) * heading.getStepZ();
    }

    public record Step(BlockPos from, BlockPos to, boolean crawl) {
        public Step(BlockPos from, BlockPos to) { this(from, to, false); }
        public BlockPos top() { return crawl || descending() ? to : to.above(); }
        public boolean descending() { return to.getY() < from.getY(); }
        public List<BlockPos> cuts() {
            return crawl || descending() ? List.of(to) : List.of(top(), to);
        }
    }

    public Step next(BlockPos from) {
        return next(from, false);
    }

    public Step next(BlockPos from, boolean crawl) {
        return from.getY() > targetY ? new Step(from, from.below()) : new Step(from, from.relative(heading), crawl);
    }

    /** Preview only. Execution revalidates each cut against the current world. */
    public List<BlockPos> preview(BlockPos from) {
        List<BlockPos> out = new ArrayList<>();
        while (out.size() < 10) {
            Step step = next(from);
            for (BlockPos pos : step.cuts()) if (out.size() < 10) out.add(pos);
            from = step.to();
        }
        return List.copyOf(out);
    }
}
