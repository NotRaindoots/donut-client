package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.mixin.BuilderClientLevelAccessor;
import dev.donut.client.tunnel.TunnelPlanner.Step;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Replan after each landed rise. The configured survey layer never changes. */
final class FootingRecovery {
    private BlockPos base;
    private final BlockPos top, destination;
    private Direction ascentHeading;
    private Step stair;
    private BlockPos cut;
    private int sequence = -1, ticks;
    private boolean accepted, jumping, done;
    private Block placed;
    private String label = "Checking footing";

    private FootingRecovery(BlockPos start, BlockPos top, BlockPos destination) {
        this.base = start;
        this.top = top;
        this.destination = destination;
    }

    static FootingRecovery climb(Minecraft mc, BlockPos here, Direction forward, BasehunterSettings settings) {
        if (canRise(mc, here, settings)) {
            var rise = new FootingRecovery(here, here.above(), here.above());
            rise.ascentHeading = forward;
            return rise;
        }
        // A protected ceiling can block this column while the next one is open.
        for (var dir : directions(forward)) {
            var next = here.relative(dir);
            if (clearable(mc, new Step(here, next), settings) && canRise(mc, next, settings))
                return new FootingRecovery(here, here, next);
        }
        return null;
    }

    private static Direction[] directions(Direction forward) {
        return new Direction[]{forward, forward.getCounterClockWise(), forward.getClockWise(), forward.getOpposite()};
    }

    private static boolean canRise(Minecraft mc, BlockPos at, BasehunterSettings settings) {
        for (int height = 1; height <= 2; height++) {
            var ceiling = at.above(height);
            var state = mc.level.getBlockState(ceiling);
            if (!SafetyChecks.canClearHeadroom(mc.level, ceiling)
                    || !state.isAir() && MiningTools.bestSlot(mc.player, state, settings.reserve) < 0) return false;
        }
        return true;
    }

    /** Either change shaft on the current level or go up one block, cross
     * the gap and descend on the first verified floor beyond it. */
    static FootingRecovery around(Minecraft mc, BlockPos here, Direction forward, int targetY,
                                  BasehunterSettings settings, boolean lift) {
        if (lift && (slot(mc) < 0 || !support(mc.level, here.below())
                || !SafetyChecks.canClearHeadroom(mc.level, here.above(2)))) return null;
        var top = lift ? here.above() : here;
        for (var dir : directions(forward)) {
            if (lift && dir != forward) break;
            var at = top;
            for (int i = 1; i <= (lift ? 4 : 1); i++) {
                var to = at.relative(dir);
                var step = new Step(at, to);
                if (!clearable(mc, step, settings)) break;
                if (to.getY() == targetY || SafetyChecks.landing(mc.level, to.below(), targetY) == null)
                    return new FootingRecovery(here, top, to);
                at = to;
            }
        }
        return null;
    }

    private static boolean clearable(Minecraft mc, Step step, BasehunterSettings settings) {
        if (SafetyChecks.inspect(mc.level, step) != null) return false;
        for (BlockPos p : step.cuts()) {
            var state = mc.level.getBlockState(p);
            if (!state.isAir() && MiningTools.bestSlot(mc.player, state, settings.reserve) < 0) return false;
        }
        return mc.level.getEntities(mc.player, new AABB(step.to()).expandTowards(0, 1, 0).deflate(.01),
                entity -> entity.isPickable()).isEmpty();
    }

    private static boolean support(ClientLevel level, BlockPos anchor) {
        var s = level.getBlockState(anchor);
        return SafetyChecks.floor(level, anchor) == null && (SafetyChecks.terrain(s)
                || s.is(Blocks.COBBLESTONE) || s.is(Blocks.COBBLED_DEEPSLATE) || s.is(Blocks.BEDROCK))
                && !(s.getBlock() instanceof net.minecraft.world.level.block.FallingBlock);
    }

    private static int slot(Minecraft mc) {
        var inventory = mc.player.getInventory();
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            var stack = inventory.getItem(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) continue;
            Block b = item.getBlock();
            if (b == Blocks.COBBLESTONE || b == Blocks.COBBLED_DEEPSLATE || b == Blocks.STONE
                    || b == Blocks.DEEPSLATE || b == Blocks.DIRT || b == Blocks.NETHERRACK
                    || b == Blocks.TUFF || b == Blocks.ANDESITE || b == Blocks.DIORITE || b == Blocks.GRANITE)
                return i;
        }
        return -1;
    }

    void acknowledged(int id) { if (sequence >= 0 && id >= sequence) accepted = true; }
    boolean pending() { return sequence >= 0; }
    boolean done() { return done; }
    BlockPos cut() { return cut; }
    String label() { return label; }

    private Step crossing() {
        return new Step(base, base.offset(Integer.compare(destination.getX(), base.getX()), 0,
                Integer.compare(destination.getZ(), base.getZ())));
    }

    /** Keep small adjustments on the same verified step. A position update
     * cannot acknowledge a placement or substitute for a grounded landing. */
    boolean onPath(Minecraft mc, BasehunterSettings settings, BlockPos before) {
        var here = mc.player.blockPosition();
        if (ascentHeading != null) {
            if (stair != null) return onStair(before) && onStair(here) && clearable(mc, stair, settings)
                    && mc.level.getBlockState(base.above(2)).isAir();
            if (!before.equals(here)) return false;
            if (pending()) return here.equals(top) && mc.level.getBlockState(base).is(placed)
                    && support(mc.level, base);
            return (here.equals(base) || jumping && here.equals(top))
                    && SafetyChecks.floor(mc.level, base.below()) == null && canRise(mc, base, settings);
        }
        if (jumping || pending() || base.getY() != top.getY() || base.equals(destination)) return false;
        var step = crossing();
        return (before.equals(base) || before.equals(step.to()))
                && (here.equals(base) || here.equals(step.to()))
                && SafetyChecks.floor(mc.level, base.below()) == null
                && clearable(mc, step, settings);
    }

    private boolean onStair(BlockPos at) {
        return at.equals(base) || at.equals(top) || at.equals(stair.to());
    }

    /** Without blocks, clear a two-high opening one level up. Keep the block
     * beneath the opening intact so the jump has somewhere to land. */
    private String takeStair(Minecraft mc, StepDriver driver, BasehunterSettings settings, BlockPos heldCut) {
        if (stair == null) {
            for (var dir : directions(ascentHeading)) {
                var option = new Step(top, top.relative(dir));
                if (!clearable(mc, option, settings)) continue;
                if (stair == null) stair = option;
                if (mc.level.getBlockState(option.to()).isAir() && mc.level.getBlockState(option.top()).isAir()) {
                    stair = option;
                    break;
                }
            }
            if (stair == null) return "Need stone, cobblestone or dirt to climb";
        }
        var p = mc.player;
        var here = p.blockPosition();
        if (!onStair(here)
                || !clearable(mc, stair, settings) || !mc.level.getBlockState(base.above(2)).isAir())
            return "Climbing route changed";
        for (var pos : stair.cuts()) {
            if (mc.level.getBlockState(pos).isAir()) continue;
            if (!here.equals(base) || !p.onGround()) return "Climbing step obstructed";
            label = "Mining a step up";
            if (pos.equals(heldCut) || driver.centerInCell(base, .08)) cut = pos;
            return null;
        }
        label = "Stepping up";
        done = driver.stepUp(stair);
        return null;
    }

    String tick(Minecraft mc, StepDriver driver, BasehunterSettings settings, BlockPos heldCut) {
        if (cut != null) ticks = 0; // The miner has its own progress timeout.
        cut = null;
        var p = mc.player;
        var level = mc.level;
        BlockPos here = p.blockPosition();
        if (++ticks > 120) return "Footing recovery timed out";
        if (pending()) {
            label = "Confirming support block";
            if (!accepted) return null;
            if (!level.getBlockState(base).is(placed) || !support(level, base)) return "Support placement rejected";
            if (!p.onGround()) return null;
            if (!here.equals(base.above())) return "Missed support block";
            sequence = -1;
            accepted = jumping = false;
            base = here;
            ticks = 0;
        }
        if (stair != null) return takeStair(mc, driver, settings, heldCut);
        if (base.getY() < top.getY()) {
            if ((!here.equals(base) && !(jumping && here.equals(base.above())))
                    || SafetyChecks.floor(level, base.below()) != null || !level.getBlockState(base).isAir())
                return "Support changed";
            // Clear the roof first, even with an empty inventory. Its drops
            // may supply the next support. A crawlspace can require two cuts.
            var ceiling = level.getBlockState(base.above()).isAir() ? base.above(2) : base.above();
            if (!SafetyChecks.canClearHeadroom(level, ceiling)) return "Unsafe ceiling above recovery";
            label = "Building back up";
            if (!level.getBlockState(ceiling).isAir()) {
                if (jumping) return "Ceiling changed during jump";
                if (MiningTools.bestSlot(p, level.getBlockState(ceiling), settings.reserve) < 0)
                    return "Need a tool for headroom";
                label = "Clearing headroom";
                if (p.onGround() && (ceiling.equals(heldCut) || driver.centerInCell(base, .14)))
                    cut = ceiling;
                return null;
            }
            int source = slot(mc);
            if (jumping && p.onGround() && here.equals(base)) jumping = false;
            if (!jumping && ascentHeading != null && (source < 0 || !support(level, base.below())))
                return takeStair(mc, driver, settings, heldCut);
            if (source < 0 || !support(level, base.below())) return "Need solid support to climb";
            if (!jumping) {
                if (!p.onGround() || !driver.centerInCell(base, .14)) return null;
                if (p.getInventory().getSelectedSlot() != source) {
                    int slot = driver.tools.equip(mc, source, settings.reserve);
                    if (slot < 0) return "Cannot equip support block";
                    driver.select(slot);
                    return null;
                }
            }
            var anchor = base.below();
            var hit = driver.aimAt(anchor, Vec3.atBottomCenterOf(base));
            if (hit == null || hit.getDirection() != Direction.UP) return null;
            if (!jumping) {
                jumping = true;
                driver.jumpInPlace();
                return null;
            }
            if (p.getY() < base.getY() + 1.001) return null;
            if (source != p.getInventory().getSelectedSlot()
                    || !level.getEntities(p, new AABB(base), e -> e.isPickable()).isEmpty())
                return "Placement obstructed";
            placed = ((BlockItem)p.getMainHandItem().getItem()).getBlock();
            var prediction = ((BuilderClientLevelAccessor)level).donut$predictionHandler();
            int before = prediction.currentSequence();
            var result = mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, hit);
            if (!result.consumesAction() || prediction.currentSequence() <= before) return "Cannot place support";
            sequence = prediction.currentSequence();
            p.swing(InteractionHand.MAIN_HAND);
            return null;
        }
        if (base.equals(destination)) {
            done = here.equals(base) && p.onGround() && SafetyChecks.floor(level, base.below()) == null;
            return done ? null : "Unsafe landing";
        }
        var step = crossing();
        var next = step.to();
        if ((!here.equals(base) && !here.equals(next)) || !clearable(mc, step, settings)) return "Recovery route changed";
        label = "Moving to stable ground";
        for (var pos : step.cuts()) {
            if (level.getBlockState(pos).isAir()) continue;
            if (pos.equals(heldCut) || driver.centerInCell(base, .18)) cut = pos;
            return null;
        }
        if (driver.walkTunnel(step, next)) {
            base = next;
            ticks = 0;
        }
        return null;
    }
}
