package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Track every tick of a straight stretch, including the walks between cuts. */
final class TunnelViewProbe {
    private int samples, lowerSamples;
    private float minPitch = 90, maxPitch = -90, yawError;

    void sampleTwoHigh(LocalPlayer player, float heading) {
        // A confirmed top cut can leave the lower face outside the usual ray.
        // Allow the wall-contact angle only, and check what an active cut hits.
        float pitch = player.getXRot();
        if (Math.abs(pitch - 24) > .5f) {
            if (Math.abs(pitch - 26.2f) > .1f) throw new AssertionError("Unexpected pitch " + pitch);
            if (BasehunterController.get().holdingAttack()
                    && (!(player.pick(player.blockInteractionRange(), 1, false) instanceof BlockHitResult hit)
                    || hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().getY() != player.getBlockY()))
                throw new AssertionError("Adjusted ray missed the lower block");
            lowerSamples++;
        }
        sample(player, heading);
    }

    void sample(LocalPlayer player, float heading) {
        minPitch = Math.min(minPitch, player.getXRot());
        maxPitch = Math.max(maxPitch, player.getXRot());
        yawError = Math.max(yawError, Math.abs(Mth.wrapDegrees(player.getYRot() - heading)));
        samples++;
    }

    void verify(String label) {
        String report = "Basehunter view " + label + " samples=" + samples + " pitch=" + minPitch
                + ".." + maxPitch + " yaw error=" + yawError + " lower-aim samples=" + lowerSamples;
        System.out.println(report);
        if (samples < 20 || lowerSamples == 0 && maxPitch - minPitch > .5f || yawError > .5f)
            throw new AssertionError(report);
    }
}
