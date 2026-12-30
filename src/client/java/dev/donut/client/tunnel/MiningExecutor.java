package dev.donut.client.tunnel;

import dev.donut.client.mixin.BuilderClientLevelAccessor;
import dev.donut.client.mixin.MiningDelayAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.phys.*;

/** One vanilla break at a time. The START acknowledgement cannot complete a slow break. */
final class MiningExecutor {
    private final MiningDiagnostics diagnostics;
    private BlockPos target;
    private BlockState original;
    private boolean breaking, observedAir;
    private int aimTicks, equipTicks, attributeTicks, equipAttempts, stalled, stage;
    private double previousEfficiency;
    private ItemStack heldTool;
    private PendingBreak pending;

    MiningExecutor(MiningDiagnostics diagnostics) { this.diagnostics = diagnostics; }

    boolean waiting() { return pending != null; }
    boolean confirmed(BlockPos face) {
        return pending != null && face.equals(target) && pending.confirmed && !pending.rejected;
    }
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
        diagnostics.endAttempt();
        target = null;
        original = null;
        breaking = observedAir = false;
        pending = null;
        heldTool = null;
        aimTicks = equipTicks = attributeTicks = equipAttempts = stalled = 0;
        stage = -1;
    }

    void releaseAttack(Minecraft mc) {
        if (breaking) mc.options.keyAttack.setDown(false);
    }

    enum Result { EQUIPPING, AIMING, DESCENDING, MINING, WAITING, DONE, REALIGN, NO_TOOL, SWAP_FAILED, REFUSED, TIMEOUT }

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
        // Block updates can be buffered by vanilla's prediction handler until
        // the finish acknowledgement. Only the last state for this face counts.
        void updated(boolean clear) { rejected = !clear; }
        Result verify(boolean clear) {
            if (confirmed) return clear && !rejected ? Result.DONE : Result.REFUSED;
            return ++age > 80 ? Result.TIMEOUT : Result.WAITING;
        }
    }

    Result verify(Minecraft mc) { return pending.verify(mc.level.getBlockState(target).isAir()); }

    /** A held mouse button spends the post-break cooldown even while replies
     * are in transit. Only run vanilla's cooldown branch here. Once it expires
     * the next action must go through the controller's normal validation. */
    void continueCooldown(Minecraft mc) {
        if (pending == null || pending.rejected || mc.gameMode.isDestroying()
                || !mc.level.getBlockState(target).isAir()
                || ((MiningDelayAccessor) mc.gameMode).donut$destroyDelay() <= 0) return;
        var p = mc.player;
        if (p.pick(p.blockInteractionRange(), 1, false) instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK && !mc.level.getBlockState(hit.getBlockPos()).isAir()
                && mc.gameMode.continueDestroyBlock(hit.getBlockPos(), hit.getDirection()))
            p.swing(InteractionHand.MAIN_HAND);
    }

    /** Vanilla divides mining speed by five in midair. A grounded instant break
     * avoids the cooldown of starting the same block as a multi-tick cut. */
    static boolean instantOnlyOnGround(float airborneProgress) {
        return airborneProgress >= 1f / 5f && airborneProgress < 1f;
    }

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
        // A slot update can precede its Efficiency attribute. Only extend the
        // swap while the old value is still visible, and never wait indefinitely.
        if (attributeTicks > 0) {
            if (p.getAttributeValue(Attributes.MINING_EFFICIENCY) == previousEfficiency) {
                attributeTicks--;
                return Result.EQUIPPING;
            }
            attributeTicks = 0;
        }
        // Don't rerank tools during a break. A pickup or a newly available faster
        // pick should affect the next cut, never reset the current crack progress.
        if (breaking && !ItemStack.isSameItem(heldTool, p.getMainHandItem())) return Result.REALIGN;
        int tool = breaking ? p.getInventory().getSelectedSlot() : MiningTools.bestSlot(p, state, reserve);
        if (tool < 0) return Result.NO_TOOL;
        if (p.getInventory().getSelectedSlot() != tool) {
            if (breaking) return Result.REALIGN;
            if (++equipAttempts > 3) return Result.SWAP_FAILED;
            int oldLevel = MiningTools.efficiencyLevel(p, p.getMainHandItem());
            int newLevel = MiningTools.efficiencyLevel(p, p.getInventory().getItem(tool));
            previousEfficiency = p.getAttributeValue(Attributes.MINING_EFFICIENCY);
            tool = driver.tools.equip(mc, tool, reserve);
            if (tool < 0) return Result.SWAP_FAILED;
            driver.select(tool);
            // Allow the normal selected-slot change and updated tool attributes to arrive.
            equipTicks = 3;
            attributeTicks = oldLevel == newLevel ? 0 : 3;
            return Result.EQUIPPING;
        }
        var hit = aim(driver);
        if (hit == null) return breaking || ++aimTicks > 20 ? Result.REALIGN : Result.AIMING;
        aimTicks = 0;
        // Evaluate the equipped tool and current effects on each fall tick.
        // Never interrupt a cut that started before a landing or correction.
        if (!breaking && !p.onGround() && driver.directlyAbove(pos)
                && instantOnlyOnGround(state.getDestroyProgress(p, mc.level, pos))) {
            return Result.DESCENDING;
        }
        if (!breaking) heldTool = p.getMainHandItem().copy();
        // Own the held key, but advance only this validated face once per tick.
        // MinecraftMixin suppresses the second, crosshair-based vanilla attack.
        mc.options.keyAttack.setDown(true);
        var prediction = ((BuilderClientLevelAccessor) mc.level).donut$predictionHandler();
        int before = prediction.currentSequence();
        boolean wasDestroying = mc.gameMode.isDestroying();
        // The held-button path checks the previous cooldown before starting
        // a new block. A fresh click per block used to start it too early.
        boolean accepted = mc.gameMode.continueDestroyBlock(pos, hit.getDirection());
        if (!accepted) {
            mc.options.keyAttack.setDown(false);
            return Result.REFUSED;
        }
        p.swing(InteractionHand.MAIN_HAND);
        int finish = prediction.currentSequence();
        // Cooldown returns true without starting a prediction. A slow cut's
        // final STOP also advances the sequence, but was already in progress.
        if (!wasDestroying && finish > before)
            diagnostics.startAttempt(BuiltInRegistries.BLOCK.getKey(original.getBlock()).toString());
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
        if (finish <= before) return Result.REFUSED;
        pending = new PendingBreak(finish);
        breaking = false;
        return Result.WAITING;
    }
}
