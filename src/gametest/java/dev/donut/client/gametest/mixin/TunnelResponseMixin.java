package dev.donut.client.gametest.mixin;

import dev.donut.client.gametest.TunnelResponseGameTest;
import dev.donut.client.tunnel.BasehunterController;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BasehunterController.class, remap = false)
abstract class TunnelResponseMixin {
    @Inject(method = "blockUpdated", at = @At("HEAD"), cancellable = true)
    private void donut$testBlock(BlockPos pos, BlockState state, CallbackInfo ci) {
        BlockPos at = pos.immutable();
        if (TunnelResponseGameTest.defer(() -> BasehunterController.get().blockUpdated(at, state))) ci.cancel();
    }

    @Inject(method = "acknowledged", at = @At("HEAD"), cancellable = true)
    private void donut$testAck(int sequence, CallbackInfo ci) {
        if (TunnelResponseGameTest.defer(() -> BasehunterController.get().acknowledged(sequence))) ci.cancel();
        else TunnelResponseGameTest.acknowledged(sequence);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void donut$testDelivery(Minecraft mc, CallbackInfo ci) {
        TunnelResponseGameTest.deliver();
    }
}
