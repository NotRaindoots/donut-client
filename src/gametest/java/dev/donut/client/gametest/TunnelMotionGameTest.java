package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import java.util.HashSet;
import java.util.Set;

/** Measure on the client tick, independently of rendering frame rate. */
public final class TunnelMotionGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("fill -5 -55 -7 45 -40 8 minecraft:stone");
            run(ctx, server, 0, 24, true);
            run(ctx, server, 4, 8, false);
            shaft(ctx, server);
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().radius = 16;
            });
        }
    }

    private void run(ClientGameTestContext ctx, TestServerContext server, int z, int length, boolean instant) {
        server.runCommand("clear @a");
        server.runCommand("fill 0 -51 " + z + " 0 -50 " + z + " minecraft:air");
        server.runCommand("tp @a 0.5 -51 " + (z+.5) + " -90 0");
        server.runCommand("item replace entity @a hotbar.2 with minecraft:" + (instant
                ? "netherite_pickaxe[minecraft:enchantments={efficiency:10}]" : "diamond_pickaxe"));
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            mc.setWindowActive(true);
            bot.settings().radius = 4;
            bot.start(mc);
        });
        var stats = new Motion();
        boolean corrected = false;
        for (int i=0; i<800 && ctx.computeOnClient(mc -> bot.running() && bot.progress() < length); i++) {
            ctx.runOnClient(stats::sample);
            if (!corrected && ctx.computeOnClient(mc -> bot.progress() >= 3 && bot.breaks() == 8
                    && (bot.holdingAttack() || bot.reason().equals("Confirming break")))) {
                server.runCommand("execute as @a at @s run tp @s ~ ~ ~0.11 130 0");
                corrected = true;
            }
            ctx.waitTick();
        }
        var beyond = new BlockPos(length + 1, -51, z);
        var remaining = ctx.computeOnClient(mc -> {
            System.out.println("Basehunter motion instant=" + instant + " " + stats.report() + " cuts=" + bot.breaks()
                    + " progress=" + bot.progress() + " recoveries=" + bot.recoveries());
            if (bot.progress() != length || bot.breaks() < 2*length || bot.breaks() > 2*length+2 || bot.recoveries() != 1)
                throw new AssertionError("Motion route " + bot.reason() + " " + bot.progress() + " " + bot.breaks());
            if (stats.settling != 0 || stats.yaw > .5f || stats.pitch > .5f || stats.planning > 1
                    || stats.stationary > 2 || stats.releases > 2 || stats.maxBetween > 2
                    || stats.maxGap > (instant ? 6 : 33) || stats.ticks > (instant ? 118 : 192))
                throw new AssertionError("Interrupted straight tunnel " + stats.report());
            for (int x = 2; x <= length; x++) {
                if (!stats.early.contains(x)) throw new AssertionError("Waited to enter column " + (x-1));
            }
            boolean lower = mc.level.getBlockState(beyond).isAir();
            boolean upper = mc.level.getBlockState(beyond.above()).isAir();
            if (!instant && (!bot.holdingAttack() || upper || lower)) throw new AssertionError("Lost the active cut");
            bot.toggle(mc);
            if (mc.options.keyAttack.isDown() || mc.gameMode.isDestroying() || bot.running())
                throw new AssertionError("Attack still active after toggle");
            return (upper ? 1 : 0) + (lower ? 1 : 0);
        });
        ctx.waitTicks(6);
        server.runOnServer(mc -> {
            var level = mc.overworld();
            if (level.getBlockState(beyond.above()).isAir() != (remaining >= 1)
                    || level.getBlockState(beyond).isAir() != (remaining == 2)
                    || level.getBlockState(beyond.east().above()).isAir() || level.getBlockState(beyond.east()).isAir())
                throw new AssertionError("Mined past the last issued cut after toggle");
        });
    }

    private void shaft(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill 20 -44 -4 20 -43 -4 minecraft:air");
        server.runCommand("tp @a 20.5 -44 -3.5 0 0");
        ctx.waitTicks(10);
        ctx.runOnClient(bot::start);
        ctx.waitFor(mc -> bot.breaks() == 1);
        ctx.runOnClient(mc -> {
            if (mc.player.onGround() || !bot.holdingAttack() || !mc.gameMode.isDestroying())
                throw new AssertionError("Did not start the next cut in midair " + bot.reason() + " " + mc.player.position());
        });
        server.runCommand("execute as @a at @s run tp @s ~0.12 ~ ~0.10 145 0");
        var view = new TunnelViewProbe();
        var airborne = new HashSet<Integer>();
        for (int i=0; i<180 && ctx.computeOnClient(mc -> bot.breaks()<4); i++) {
            ctx.runOnClient(mc -> {
                if (!bot.controlling() || bot.reason().contains("Position adjusted")
                        || mc.player.getXRot() < 89.9f) throw new AssertionError("Shaft stutter " + bot.reason());
                view.sample(mc.player, 0);
                if (!mc.player.onGround() && bot.holdingAttack() && mc.options.keyAttack.isDown()
                        && mc.gameMode.isDestroying()) airborne.add(bot.breaks());
            });
            ctx.waitTick();
        }
        ctx.runOnClient(mc -> {
            view.verify("shaft");
            if (!airborne.containsAll(Set.of(1, 2, 3))) throw new AssertionError("Missed airborne cuts " + airborne);
            if (bot.breaks()!=4 || bot.recoveries()!=1) throw new AssertionError("Missed shaft correction");
            bot.cancel();
        });
    }

    private final class Motion {
        final Set<Integer> early = new HashSet<>();
        int ticks, planning, releases, settling, maxGap, lastColumn, gap;
        int between, maxBetween, stationary;
        double lastX = Double.NaN;
        float yaw, pitch;
        void sample(Minecraft mc) {
            var p = mc.player;
            // Observe actual predicted air or vanilla destruction on the
            // second column while the player is still behind the first.
            var target = p.blockPosition().east(2).above();
            if (bot.breaks() == 2 * (target.getX() - 1)) {
                if (mc.level.getBlockState(target).isAir()) early.add(target.getX());
                else if (p.pick(p.blockInteractionRange(), 1, false) instanceof BlockHitResult ray
                        && ray.getType() == HitResult.Type.BLOCK && ray.getBlockPos().equals(target)) {
                    if (!bot.holdingAttack() || !mc.gameMode.isDestroying())
                        throw new AssertionError("Reachable upper block left idle " + target + " " + bot.reason());
                    early.add(target.getX());
                }
            }
            if (bot.progress() < 1) return;
            ticks++;
            if (bot.reason().contains("Planning")) planning++;
            if (bot.reason().contains("Position adjusted")) settling++;
            if (!p.input.keyPresses.forward()) releases++;
            if (Math.abs(lastX - p.getX()) < .0001) stationary++;
            lastX = p.getX();
            if (bot.reason().equals("Advancing")) maxBetween = Math.max(maxBetween, ++between);
            else between = 0;
            yaw = Math.max(yaw, Math.abs(Mth.wrapDegrees(p.getYRot()+90)));
            pitch = Math.max(pitch, Math.abs(p.getXRot()-24));
            if (lastColumn != bot.progress()) {
                lastColumn = bot.progress();
                gap = 0;
            }
            maxGap = Math.max(++gap, maxGap);
        }
        String report() {
            return "ticks=" + ticks + " planning=" + planning + " keyUp=" + releases
                    + " settling=" + settling + " maxColumnTicks=" + maxGap + " yawError=" + yaw + " pitchError=" + pitch
                    + " stationary=" + stationary + " maxBetween=" + maxBetween + " early=" + early.size();
        }
    }
}
