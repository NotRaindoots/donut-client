package dev.donut.client.tunnel;

import dev.donut.client.autobuild.MaterialTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;

final class SafetyChecks {
    enum Risk { UNKNOWN, DROP, FLUID, FALLING, PROTECTED, BLOCKED, CAVE }
    record Obstacle(Risk risk, BlockPos pos, String reason) {
        String message() { return reason + " at " + pos.toShortString(); }
    }

    private SafetyChecks() {}

    private static boolean vegetation(BlockState s) {
        return s.is(Blocks.SHORT_GRASS) || s.is(Blocks.TALL_GRASS) || s.is(Blocks.FERN) || s.is(Blocks.LARGE_FERN);
    }

    static boolean terrain(BlockState s) {
        return !s.hasBlockEntity() && (s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.BASE_STONE_NETHER)
                || vegetation(s) || s.is(Blocks.DIRT) || s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.COARSE_DIRT)
                || s.is(Blocks.PODZOL) || s.is(Blocks.MYCELIUM) || s.is(Blocks.MOSS_BLOCK)
                || s.is(Blocks.SAND) || s.is(Blocks.RED_SAND) || s.is(Blocks.GRAVEL)
                || s.is(Blocks.SANDSTONE) || s.is(Blocks.RED_SANDSTONE)
                || s.is(Blocks.ROOTED_DIRT) || s.is(Blocks.CLAY) || s.is(Blocks.CALCITE)
                || s.is(Blocks.DRIPSTONE_BLOCK) || s.is(Blocks.SOUL_SOIL)
                || s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES)
                || s.is(BlockTags.GOLD_ORES) || s.is(BlockTags.REDSTONE_ORES) || s.is(BlockTags.LAPIS_ORES)
                || s.is(BlockTags.DIAMOND_ORES) || s.is(BlockTags.EMERALD_ORES));
    }

    static Obstacle floor(ClientLevel level, BlockPos p) {
        if (!known(level, p)) return unknown(p);
        var s = level.getBlockState(p);
        if (!s.getFluidState().isEmpty()) return fluid(p);
        if (!s.isCollisionShapeFullBlock(level, p) || s.is(Blocks.MAGMA_BLOCK) || s.is(Blocks.POWDER_SNOW)
                || s.is(Blocks.CACTUS) || s.is(Blocks.CAMPFIRE) || s.is(Blocks.SOUL_CAMPFIRE))
            return new Obstacle(Risk.DROP, p, "Unsafe floor");
        if (s.hasBlockEntity() || s.is(Blocks.TNT)) return new Obstacle(Risk.PROTECTED, p, "Protected floor");
        return null;
    }

    /** Look through a short air gap, without opening an unknown drop or
     * punching through the intended landing. Also check the shaft walls. */
    static Obstacle landing(ClientLevel level, BlockPos cut, int targetY) {
        if (!known(level, cut)) return unknown(cut);
        var state = level.getBlockState(cut);
        if (!state.isAir() && !terrain(state)) return new Obstacle(Risk.PROTECTED, cut, "Protected shaft");
        for (int depth = 0; depth <= 2; depth++) {
            BlockPos pos = cut.below(depth);
            if (pos.getY() < targetY) return new Obstacle(Risk.DROP, pos, "Drop below target");
            for (var dir : Direction.Plane.HORIZONTAL) {
                var wall = pos.relative(dir);
                if (!known(level, wall)) return unknown(wall);
                var neighbor = level.getBlockState(wall);
                if (!neighbor.getFluidState().isEmpty()) return fluid(wall);
                if (neighbor.is(Blocks.FIRE) || neighbor.is(Blocks.SOUL_FIRE) || neighbor.is(Blocks.TNT))
                    return new Obstacle(Risk.BLOCKED, wall, "Hazard");
            }
            var below = pos.below();
            if (!known(level, below)) return unknown(below);
            if (!level.getBlockState(below).isAir()) return floor(level, below);
        }
        return new Obstacle(Risk.DROP, cut, "Unsafe shaft drop");
    }

    static boolean canClearHeadroom(ClientLevel level, BlockPos pos) {
        if (!known(level, pos)) return false;
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return true;
        if (!terrain(state) || !state.getFluidState().isEmpty() || state.getDestroySpeed(level, pos) < 0)
            return false;
        for (var d : Direction.values()) {
            BlockPos near = pos.relative(d);
            if (!known(level, near)) return false;
            var n = level.getBlockState(near);
            if (!n.getFluidState().isEmpty() || n.hasBlockEntity() || n.is(Blocks.TNT)
                    || n.is(Blocks.FIRE) || n.is(Blocks.SOUL_FIRE) || n.is(Blocks.POINTED_DRIPSTONE)
                    || d == Direction.UP && n.getBlock() instanceof FallingBlock) return false;
        }
        return true;
    }

    static Obstacle inspect(ClientLevel level, TunnelPlanner.Step step) {
        var ground = floor(level, step.to().below());
        if (ground != null) return ground;
        if (step.crawl() && !roof(level, step.to().above())) {
            // At an open exit vanilla will stand the player up. Validate the
            // entire standing volume, including the new overhead hazards.
            if (!known(level, step.to().above()) || !level.getBlockState(step.to().above()).isAir())
                return new Obstacle(Risk.CAVE, step.to().above(), "Unsafe crawl roof");
            step = new TunnelPlanner.Step(step.from(), step.to());
        }
        for (BlockPos p : step.cuts()) {
            if (!known(level, p)) return unknown(p);
            BlockState s = level.getBlockState(p);
            if (!s.getFluidState().isEmpty()) return fluid(p);
            if (s.getBlock() instanceof FallingBlock && !terrain(s)) return falling(p);
            if (!s.isAir() && (!terrain(s) || s.getDestroySpeed(level, p) < 0))
                return new Obstacle(Risk.PROTECTED, p, "Protected " + s.getBlock().getName().getString());
        }
        for (BlockPos p : step.cuts()) {
            BlockState s = level.getBlockState(p);
            for (var d : Direction.values()) {
                var q = p.relative(d);
                if (!known(level, q)) return unknown(q);
                var n = level.getBlockState(q);
                if (!n.getFluidState().isEmpty()) return fluid(q);
                if (n.is(Blocks.FIRE) || n.is(Blocks.SOUL_FIRE) || n.is(Blocks.TNT))
                    return new Obstacle(Risk.BLOCKED, q, "Hazard");
                // Cuts run top to bottom. A sand/gravel cell inside the cut will be gone
                // before its support is mined. Never disturb an unstable ceiling above it.
                if (d == Direction.UP && ((n.getBlock() instanceof FallingBlock && p.equals(step.top()))
                        || n.is(Blocks.POINTED_DRIPSTONE)))
                    return falling(q);
                if (!s.isAir() && !n.isAir() && !vegetation(n) && (n.hasBlockEntity() || !n.isCollisionShapeFullBlock(level, q)
                        || !n.canSurvive(level, q)))
                    return new Obstacle(Risk.PROTECTED, q, "Adjacent " + n.getBlock().getName().getString());
            }
        }
        return null;
    }

    static boolean roof(ClientLevel level, BlockPos p) {
        if (!known(level, p)) return false;
        var state = level.getBlockState(p);
        return terrain(state) && state.isCollisionShapeFullBlock(level, p)
                && !(state.getBlock() instanceof FallingBlock) && state.getFluidState().isEmpty();
    }

    /** A preference for shelter only applies inside a broad opening. A
     * straight tunnel or a wall beside a cave costs nothing extra. */
    static boolean chamber(ClientLevel level, BlockPos p) {
        if (!open(level, p) || p.getY() > 0 && level.canSeeSky(p)) return false;
        int sides = 0;
        for (var d : Direction.Plane.HORIZONTAL)
            if (open(level, p.relative(d)) && ++sides >= 3) return true;
        return false;
    }

    private static boolean open(ClientLevel level, BlockPos p) {
        return known(level, p) && known(level, p.above()) && level.getBlockState(p).isAir()
                && level.getBlockState(p.above()).isAir();
    }

    private static boolean known(ClientLevel level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos)
                && MaterialTracker.isLoaded(level, pos);
    }
    private static Obstacle fluid(BlockPos p) { return new Obstacle(Risk.FLUID, p, "Fluid exposure"); }
    private static Obstacle falling(BlockPos p) { return new Obstacle(Risk.FALLING, p, "Unstable material"); }
    private static Obstacle unknown(BlockPos p) { return new Obstacle(Risk.UNKNOWN, p, "Terrain unavailable"); }
}
