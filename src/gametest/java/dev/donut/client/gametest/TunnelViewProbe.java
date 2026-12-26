package dev.donut.client.gametest;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

/** Track every tick of a straight stretch, including the walks between cuts. */
final class TunnelViewProbe {
    private int samples;
    private float minPitch = 90, maxPitch = -90, yawError;

    void sample(LocalPlayer player, float heading) {
        minPitch = Math.min(minPitch, player.getXRot());
        maxPitch = Math.max(maxPitch, player.getXRot());
        yawError = Math.max(yawError, Math.abs(Mth.wrapDegrees(player.getYRot() - heading)));
        samples++;
    }

    void verify(String label) {
        String report = "Basehunter view " + label + " samples=" + samples + " pitch=" + minPitch
                + ".." + maxPitch + " yaw error=" + yawError;
        System.out.println(report);
        if (samples < 20 || maxPitch - minPitch > .5f || yawError > .5f)
            throw new AssertionError(report);
    }
}
