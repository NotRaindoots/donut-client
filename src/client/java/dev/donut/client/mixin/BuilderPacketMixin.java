package dev.donut.client.mixin;

import dev.donut.client.autobuild.AutoBuilderController;
import dev.donut.client.combat.AnchorMacroController;
import dev.donut.client.tunnel.BasehunterController;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe server confirmations after vanilla applies them. */
@Mixin(ClientPacketListener.class)
abstract class BuilderPacketMixin {
    @Inject(method = "handleBlockUpdate", at = @At("RETURN"))
    private void donut$block(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        AutoBuilderController.get().serverBlockUpdate(packet.getPos(), packet.getBlockState());
        AnchorMacroController.blockUpdated(packet.getPos(), packet.getBlockState());
        BasehunterController.get().blockUpdated(packet.getPos(), packet.getBlockState());
    }
    @Inject(method = "handleChunkBlocksUpdate", at = @At("RETURN"))
    private void donut$section(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        var builder = AutoBuilderController.get();
        packet.runUpdates((pos, state) -> {
            builder.serverBlockUpdate(pos, state);
            AnchorMacroController.blockUpdated(pos, state);
            BasehunterController.get().blockUpdated(pos, state);
        });
    }
    @Inject(method = "handleBlockChangedAck", at = @At("RETURN"))
    private void donut$ack(ClientboundBlockChangedAckPacket packet, CallbackInfo ci) {
        AutoBuilderController.get().serverAcknowledged(packet.sequence());
        AnchorMacroController.acknowledged(packet.sequence());
        BasehunterController.get().acknowledged(packet.sequence());
    }
    @Unique private Vec3 donut$beforeCorrection;

    @Inject(method = "handleMovePlayer", at = @At("HEAD"))
    private void donut$rememberPosition(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        var client = Minecraft.getInstance();
        // The network thread can enter this method before vanilla schedules it on the client.
        if (client.isSameThread()) donut$beforeCorrection = client.player == null ? null : client.player.position();
    }

    @Inject(method = "handleMovePlayer", at = @At("RETURN"))
    private void donut$correction(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        AutoBuilderController.get().positionCorrected();
        BasehunterController.get().corrected(donut$beforeCorrection);
        donut$beforeCorrection = null;
    }
}
