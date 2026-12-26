package dev.donut.client.tunnel;

import dev.donut.client.mixin.BuilderClientLevelAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.phys.*;

/** One vanilla break at a time. The START acknowledgement cannot complete a slow break. */
final class MiningExecutor {
    private BlockPos target;
    private BlockState original;
    private boolean breaking, observedAir;
    private int aimTicks, equipTicks, equipAttempts, stalled, stage;
    private ItemStack heldTool;
    private PendingBreak pending;

    boolean waiting() { return pending != null; }
    int confirmationTicks() { return pending == null ? 0 : pending.elapsedTicks(); }
    boolean targetRestored(Minecraft mc) {
        return pending != null && mc.level.getBlockState(target).is(original.getBlock());
    }
    boolean engaged() { return target != null; }
    boolean holdingAttack() { return breaking && !observedAir; }
    BlockPos target() { return target; }

    /** A vertical correction can leave air between our feet and the same cut. */
    boolean sameShaftCut(Minecraft mc, StepDriver driver, BlockState state) {
        return holdingAttack() && driver.directlyAbove(target) && state.is(original.getBlock())
                && ItemStack.isSameItem(heldTool, mc.player.getMainHandItem());
    }

    void blockUpdated(BlockPos pos, BlockState state) {
        if (!pos.equals(target)) return;
        // The server may break instantly before local tool attributes have caught up.
        if (breaking) observedAir = state.isAir();
        if (pending != null) pending.updated(state.isAir());
    }
    void acknowledged(int sequence) {
        if (pending != null) pending.acknowledged(sequence);
    }
    void abort(Minecraft mc) {
        releaseAttack(mc);
        if (breaking && mc.gameMode != null && mc.player != null && mc.level != null && mc.gameMode.isDestroying())
            mc.gameMode.stopDestroyBlock();
        breaking = false;
        if (!waiting()) reset();
    }
    void reset() {
        target = null;
        original = null;
        breaking = observedAir = false;
        pending = null;
        heldTool = null;
        aimTicks = equipTicks = equipAttempts = stalled = 0;
        stage = -1;
    }

    void releaseAttack(Minecraft mc) {
        if (breaking) mc.options.keyAttack.setDown(false);
    }

    enum Result { EQUIPPING, AIMING, MINING, WAITING, DONE, REALIGN, NO_TOOL, SWAP_FAILED, REFUSED, TIMEOUT }

    boolean observedBreak() { return breaking && observedAir; }

    /** Keep the previous face in view even when vanilla applies a correction
     * between simulation ticks. This only updates the view, never break progress. */
    BlockHitResult aim(StepDriver driver) {
        if (original.getBlock() instanceof TrapDoorBlock)
            return driver.aimAt(target, Vec3.atBottomCenterOf(target).add(0, .08, 0), breaking);
        return driver.aimCut(target, breaking);
    }

    static final class PendingBreak {
        private final int finish;
        private boolean confirmed, rejected;
        private int age;

        PendingBreak(int sequence) { finish = sequence; }
        int elapsedTicks() { return age + 1; } // Include the tick that delivered the confirmation.
        void acknowledged(int sequence) { confirmed |= sequence >= finish; }
        void updated(boolean clear) {
            confirmed |= clear;
            rejected |= !clear;
        }
        Result verify(boolean clear) {
            if (rejected) return Result.REFUSED;
            if (confirmed) return clear ? Result.DONE : Result.REFUSED;
            return ++age > 80 ? Result.TIMEOUT : Result.WAITING;
        }
    }

    Result verify(Minecraft mc) { return pending.verify(mc.level.getBlockState(target).isAir()); }

    Result mine(Minecraft mc, StepDriver driver, BlockPos pos, int reserve) {
        var p = mc.player;
        var state = mc.level.getBlockState(pos);
        // Changing a property such as lit redstone ore doesn't replace the block.
        if (!pos.equals(target) || !state.is(original.getBlock())) {
            abort(mc);
            target = pos;
            original = state;
        }
        if (equipTicks > 0) { equipTicks--; return Result.EQUIPPING; }
        // Don't rerank tools during a break. A pickup or a newly available faster
        // pick should affect the next cut, never reset the current crack progress.
        if (breaking && !ItemStack.isSameItem(heldTool, p.getMainHandItem())) return Result.REALIGN;
        int tool = breaking ? p.getInventory().getSelectedSlot() : MiningTools.bestSlot(p, state, reserve);
        if (tool < 0) return Result.NO_TOOL;
        if (p.getInventory().getSelectedSlot() != tool) {
            if (breaking) return Result.REALIGN;
            if (++equipAttempts > 3) return Result.SWAP_FAILED;
            tool = driver.tools.equip(mc, tool, reserve);
            if (tool < 0) return Result.SWAP_FAILED;
            driver.select(tool);
            // Allow the normal selected-slot change and updated tool attributes to arrive.
            equipTicks = 3;
            return Result.EQUIPPING;
        }
        var hit = aim(driver);
        if (hit == null) return breaking || ++aimTicks > 20 ? Result.REALIGN : Result.AIMING;
        aimTicks = 0;
        if (!breaking) heldTool = p.getMainHandItem().copy();
        // Own the held key, but advance only this validated face once per tick.
        // MinecraftMixin suppresses the second, crosshair-based vanilla attack.
        mc.options.keyAttack.setDown(true);
        var prediction = ((BuilderClientLevelAccessor) mc.level).donut$predictionHandler();
        int before = prediction.currentSequence();
        boolean accepted = breaking ? mc.gameMode.continueDestroyBlock(pos, hit.getDirection())
                : mc.gameMode.startDestroyBlock(pos, hit.getDirection());
        if (!accepted) {
            mc.options.keyAttack.setDown(false);
            return Result.REFUSED;
        }
        p.swing(InteractionHand.MAIN_HAND);
        breaking = true;
        if (!mc.level.getBlockState(pos).isAir()) {
            int current = mc.gameMode.getDestroyStage();
            if (current > stage) { stage = current; stalled = 0; }
            // A slow block can legitimately take more than 400 ticks in total.
            float progress = state.getDestroyProgress(p, mc.level, pos);
            if (++stalled > Math.max(100, progress > 0 ? Math.ceil(.25 / progress) : 100))
                return Result.TIMEOUT;
            return Result.MINING;
        }
        releaseAttack(mc); // Don't hit the exposed block behind a predicted break.
        // Either an instant START or the final STOP prediction. Check the *new* sequence only.
        int finish = prediction.currentSequence();
        if (finish <= before) return Result.REFUSED;
        pending = new PendingBreak(finish);
        breaking = false;
        return Result.WAITING;
    }
}
