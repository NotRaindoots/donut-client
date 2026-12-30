package dev.donut.client.tunnel;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Vertical previews describe the floor to dig or the headroom to clear.
 * FootingRecovery validates each actual climb against live terrain. */
public record TunnelPlanner(BlockPos start, Direction heading, int targetY) {
    public TunnelPlanner {
        if (!heading.getAxis().isHorizontal())
            throw new IllegalArgumentException("Invalid tunnel route");
    }

    public int descent() { return Math.max(0, start.getY() - targetY); }
    public int ascent() { return Math.max(0, targetY - start.getY()); }
    public BlockPos exit() { return start.atY(targetY); }
    public int progress(BlockPos at) {
        return (at.getX() - exit().getX()) * heading.getStepX() + (at.getZ() - exit().getZ()) * heading.getStepZ();
    }

    public record Step(BlockPos from, BlockPos to, boolean crawl) {
        public Step(BlockPos from, BlockPos to) { this(from, to, false); }
        public BlockPos top() { return crawl || descending() ? to : to.above(); }
        public boolean descending() { return to.getY() < from.getY(); }
        public List<BlockPos> cuts() {
            if (to.getY() > from.getY()) return List.of(to.above());
            return crawl || descending() ? List.of(to) : List.of(top(), to);
        }
    }

    public Step next(BlockPos from) {
        return next(from, false);
    }

    public Step next(BlockPos from, boolean crawl) {
        if (from.getY() < targetY) return new Step(from, from.above());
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
