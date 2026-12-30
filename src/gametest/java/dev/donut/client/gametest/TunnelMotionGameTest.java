package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Measure on the client tick, independently of rendering frame rate. */
public final class TunnelMotionGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("fill -5 -55 -7 45 -40 8 minecraft:stone");
            run(ctx, server, 0, 24, true);
            run(ctx, server, 4, 8, false);
            shaft(ctx, server);
            restoredShaft(ctx, server);
            mixedShaft(ctx, server);
            shaftPause(ctx, server);
            straightWithPacing(ctx, server);
            variedTunnel(ctx, server);
            redstone(ctx, server);
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().radius = 16;
                bot.settings().targetY = -51;
            });
        }
    }

    private void shaftPause(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill 10 -42 -4 11 -41 -4 minecraft:air");
        server.runCommand("tp @a 10.82 -42 -3.5 0 0");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            bot.settings().breakInterval = 1;
            bot.start(mc);
        });
        // Facing south, only a rightward correction can bring us to the center.
        ctx.waitFor(mc -> {
            if (mc.player.input.keyPresses.left())
                throw new AssertionError("Reversed while centering over the shaft");
            return bot.reason().startsWith("Micro-break") || !bot.controlling() || bot.downwardStepsLeft() == 0;
        });
        int before = ctx.computeOnClient(mc -> {
            if (!bot.controlling() || bot.downwardStepsLeft() == 0 || !mc.player.onGround() || bot.holdingAttack()
                    || mc.options.keyAttack.isDown() || mc.gameMode.isDestroying()
                    || mc.level.getBlockState(mc.player.blockPosition().below()).isAir())
                throw new AssertionError("Unsafe or missed shaft pause " + bot.reason() + " " + mc.player.position());
            return bot.breaks();
        });
        ctx.waitTicks(3);
        ctx.runOnClient(mc -> {
            if (!mc.player.onGround() || bot.breaks() != before || !bot.reason().startsWith("Micro-break"))
                throw new AssertionError("Cut through shaft pause");
        });
        ctx.waitFor(mc -> bot.breaks() > before);
        ctx.runOnClient(mc -> {
            System.out.println("Basehunter rested on the shaft floor after " + before + " cuts and resumed");
            bot.cancel();
        });
    }

    private void straightWithPacing(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill 0 -47 0 0 -46 0 minecraft:air");
        server.runCommand("tp @a 0.5 -47 0.5 -90 0");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            bot.settings().targetY = -47;
            bot.settings().varyPace = true;
            bot.settings().breakInterval = 0;
            bot.start(mc);
        });
        record Sample(int progress, boolean strafe, double drift, float yawError) {}
        int strafeTicks = 0;
        double drift = 0;
        float yawError = 0;
        for (int tick = 0; tick < 500; tick++) {
            var sample = ctx.computeOnClient(mc -> {
                if (!bot.controlling()) throw new AssertionError("Straight tunnel interrupted " + bot.reason());
                var input = mc.player.input.keyPresses;
                return new Sample(bot.progress(), input.left() || input.right(), Math.abs(mc.player.getZ() - .5),
                        Math.abs(Mth.wrapDegrees(mc.player.getYRot() + 90)));
            });
            if (sample.strafe()) strafeTicks++;
            drift = Math.max(drift, sample.drift());
            yawError = Math.max(yawError, sample.yawError());
            if (sample.progress() >= 24) break;
            ctx.waitTick();
        }
        int progress = ctx.computeOnClient(mc -> bot.progress());
        ctx.runOnClient(mc -> bot.cancel());
        String report = "Basehunter paced straight tunnel progress=" + progress + " strafeTicks=" + strafeTicks
                + " drift=" + drift + " yawError=" + yawError;
        System.out.println(report);
        if (progress != 24 || strafeTicks != 0 || drift > .001 || yawError > .01f)
            throw new AssertionError(report);
    }

    private void variedTunnel(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill 0 -44 4 0 -43 4 minecraft:air");
        server.runCommand("fill 9 -44 4 9 -43 4 minecraft:bedrock");
        server.runCommand("tp @a 0.5 -44 4.5 -90 0");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            bot.settings().targetY = -44;
            bot.settings().varyRoutes = bot.settings().varyPace = true;
            bot.settings().breakInterval = 1;
            bot.start(mc);
        });
        var angles = new HashSet<Float>();
        var pauses = new HashSet<Integer>();
        float previous = -90;
        boolean turned = false;
        for (int tick = 0; tick < 1000 && ctx.computeOnClient(mc -> bot.progress() < 18); tick++) {
            float last = previous;
            previous = ctx.computeOnClient(mc -> {
                if (!bot.controlling() || Math.abs(mc.player.getBlockZ() - 4) > 2 || !mc.player.onGround())
                    throw new AssertionError("Left the tunnel " + mc.player.position() + " " + bot.reason());
                float yaw = mc.player.getYRot();
                float change = Math.abs(Mth.wrapDegrees(yaw - last));
                if (change > 31.1f || change > 4 && (bot.holdingAttack() || mc.options.keyAttack.isDown()))
                    throw new AssertionError("Unsafe turn " + last + " -> " + yaw + " " + bot.reason());
                if (bot.progress() > 0) angles.add(yaw);
                if (bot.reason().startsWith("Micro-break")) {
                    pauses.add(bot.breaks());
                    if (!mc.player.input.keyPresses.equals(Input.EMPTY) || bot.holdingAttack()
                            || mc.options.keyAttack.isDown() || mc.gameMode.isDestroying())
                        throw new AssertionError("Active input during a pause");
                }
                return yaw;
            });
            turned |= Math.abs(Mth.wrapDegrees(previous + 90)) > 70;
            ctx.waitTick();
        }
        if (!turned) throw new AssertionError("Never turned around the obstacle");
        ctx.runOnClient(mc -> {
            if (bot.progress() != 18 || mc.player.getBlockZ() != 4 || pauses.size() < 2 || angles.size() < 3)
                throw new AssertionError("Varied tunnel " + bot.progress() + " " + bot.reason() + " pauses=" + pauses);
            System.out.println("Basehunter varied motion over 18 blocks, pauses at cuts " + pauses);
            bot.cancel();
        });
    }

    private void redstone(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("effect clear @a minecraft:haste");
        server.runCommand("clear @a");
        server.runCommand("item replace entity @a hotbar.2 with minecraft:wooden_pickaxe");
        server.runCommand("fill 33 -44 0 33 -43 0 minecraft:air");
        server.runCommand("fill 34 -44 0 35 -43 0 minecraft:deepslate");
        server.runCommand("setblock 33 -44 2 minecraft:furnace");
        server.runCommand("setblock 33 -44 3 minecraft:redstone_block");
        server.runCommand("tp @a 33.5 -44 0.5 -90 0");
        ctx.waitTicks(12);
        var input = ctx.computeOnClient(mc -> mc.player.input);
        ctx.runOnClient(mc -> {
            bot.settings().breakInterval = 0;
            bot.settings().radius = 6;
            bot.start(mc);
        });
        ctx.waitFor(mc -> bot.holdingAttack());
        server.runCommand("setblock 33 -44 4 minecraft:redstone_block");
        ctx.waitFor(mc -> bot.reason().startsWith("Checking redstone") || !bot.running());
        ctx.runOnClient(mc -> {
            if (!bot.holdingAttack() || bot.hit() != null)
                throw new AssertionError("Interrupted a safe cut on the first redstone scan");
        });
        server.runCommand("setblock 33 -44 4 minecraft:stone");
        ctx.waitTicks(5);
        ctx.runOnClient(mc -> {
            if (!bot.controlling() || bot.reason().startsWith("Checking redstone"))
                throw new AssertionError("Transient circuit was retained");
        });
        server.runCommand("setblock 33 -44 4 minecraft:redstone_block");
        ctx.waitFor(mc -> bot.reason().startsWith("Checking redstone") || !bot.running());
        int ticks = 0;
        while (ticks < 24 && ctx.computeOnClient(mc -> bot.running())) {
            ctx.waitTick();
            ticks++;
        }
        int elapsed = ticks;
        ctx.runOnClient(mc -> {
            if (elapsed < 8 || elapsed > 16 || !bot.resumable() || !bot.hit().needsRedstone()
                    || mc.player.input != input || mc.options.keyAttack.isDown() || mc.gameMode.isDestroying())
                throw new AssertionError("Redstone stop after " + elapsed + " ticks " + bot.reason());
            System.out.println("Basehunter dismissed a transient circuit and confirmed a persistent one after " + elapsed + " ticks");
            bot.resume(mc);
        });
        ctx.waitFor(mc -> bot.breaks() > 0 || !bot.running());
        ctx.runOnClient(mc -> {
            if (!bot.controlling()) throw new AssertionError("Dismissed redstone stopped the route again");
            bot.cancel();
        });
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
            if (mc.player.onGround() || !bot.holdingAttack() || !mc.options.keyAttack.isDown()
                    || mc.gameMode.isDestroying() || !bot.reason().equals("Mining cooldown"))
                throw new AssertionError("Expected a held button during the stone cooldown " + bot.reason());
        });
        server.runCommand("execute as @a at @s run tp @s ~0.12 ~ ~0.10 145 0");
        var view = new TunnelViewProbe();
        var airborne = new HashSet<Integer>();
        var active = new HashSet<Integer>();
        for (int i=0; i<180 && ctx.computeOnClient(mc -> bot.breaks()<4); i++) {
            ctx.runOnClient(mc -> {
                if (!bot.controlling() || bot.reason().contains("Position adjusted")
                        || mc.player.getXRot() < 89.9f) throw new AssertionError("Shaft stutter " + bot.reason());
                view.sample(mc.player, 0);
                if (bot.holdingAttack() && mc.options.keyAttack.isDown()) {
                    if (!mc.player.onGround()) airborne.add(bot.breaks());
                    if (mc.gameMode.isDestroying()) active.add(bot.breaks());
                }
            });
            ctx.waitTick();
        }
        ctx.runOnClient(mc -> {
            view.verify("shaft");
            if (!airborne.containsAll(Set.of(1, 2, 3)) || !active.containsAll(Set.of(1, 2, 3)))
                throw new AssertionError("Missing held inputs or active cuts " + airborne + " " + active);
            if (bot.breaks()!=4 || bot.recoveries()!=1) throw new AssertionError("Missed shaft correction");
            bot.cancel();
        });
    }

    /** A restored floor gets one immediate retry. A second refusal must release attack. */
    private void restoredShaft(ClientGameTestContext ctx, TestServerContext server) {
        var first = new BlockPos(39, -46, -4);
        var second = first.below(4);
        var temporary = new AtomicInteger();
        var blocked = new AtomicInteger();
        var active = new AtomicBoolean(true);
        server.runCommand("clear @a");
        server.runCommand("item replace entity @a hotbar.2 with minecraft:diamond_pickaxe[minecraft:enchantments={efficiency:5}]");
        server.runCommand("fill 39 -42 -4 39 -41 -4 minecraft:air");
        server.runCommand("tp @a 39.5 -42 -3.5 -90 90");
        ctx.waitTicks(12);
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, entity) -> {
            if (!active.get() || level.isClientSide()) return true;
            if (pos.equals(first)) return temporary.incrementAndGet() > 1;
            if (pos.equals(second)) {
                blocked.incrementAndGet();
                return false;
            }
            return true;
        });
        try {
            ctx.runOnClient(bot::start);
            checkShaftRetry(ctx, first, temporary, 3);
            checkShaftRetry(ctx, second, blocked, 7);
            ctx.waitFor(mc -> !bot.controlling() || blocked.get() > 2);
            ctx.waitTicks(4);
            ctx.runOnClient(mc -> {
                if (temporary.get() != 2 || blocked.get() != 2 || bot.status() != BasehunterController.Status.WAITING
                        || bot.breaks() != 7 || mc.options.keyAttack.isDown() || mc.gameMode.isDestroying()
                        || !mc.level.getBlockState(first).isAir() || mc.level.getBlockState(second).isAir())
                    throw new AssertionError("Repeated shaft refusal " + temporary + "/" + blocked + " " + bot.reason());
            });
        } finally {
            active.set(false);
            ctx.runOnClient(mc -> bot.cancel());
        }
    }

    private void checkShaftRetry(ClientGameTestContext ctx, BlockPos cut, AtomicInteger attempts, int confirmed) {
        ctx.waitFor(mc -> !bot.controlling() || attempts.get() > 0 && !mc.level.getBlockState(cut).isAir());
        int restored = ctx.computeOnClient(mc -> mc.player.tickCount);
        ctx.waitFor(mc -> !bot.controlling() || bot.holdingAttack() || mc.player.onGround());
        ctx.runOnClient(mc -> {
            int elapsed = mc.player.tickCount - restored;
            if (attempts.get() != 1 || bot.breaks() != confirmed || !mc.player.onGround()
                    || !mc.player.blockPosition().below().equals(cut) || !bot.holdingAttack()
                    || !mc.options.keyAttack.isDown() || !(mc.gameMode.isDestroying() || bot.reason().equals("Mining cooldown")))
                throw new AssertionError("Missed grounded retry at " + cut + " after " + elapsed + " ticks " + bot.reason());
            System.out.println("Basehunter retried " + cut + " on landing after " + elapsed + " ticks");
        });
    }

    /** A single tool encounters all three timing cases in one descent. */
    private void mixedShaft(ClientGameTestContext ctx, TestServerContext server) {
        var start = new BlockPos(24, -43, -4);
        server.runCommand("clear @a");
        server.runCommand("fill 24 -43 -4 24 -42 -4 minecraft:air");
        server.runCommand("setblock 24 -46 -4 minecraft:deepslate");
        server.runCommand("setblock 24 -49 -4 minecraft:netherrack");
        server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:5}]");
        server.runCommand("effect give @a minecraft:haste infinite 4 true");
        server.runCommand("tp @a 24.5 -43 -3.5 0 0");
        ctx.waitTicks(12);
        ctx.runOnClient(bot::start);

        ctx.waitFor(mc -> mc.gameMode.isDestroying() || mc.level.getBlockState(start.below()).isAir());
        ctx.runOnClient(mc -> {
            if (bot.holdingAttack() || mc.gameMode.isDestroying())
                throw new AssertionError("Started the first stone before the new tool's Efficiency applied");
        });
        // Stone breaks instantly only on the ground. Check the first landing tick.
        ctx.waitFor(mc -> bot.breaks() == 1);
        ctx.runOnClient(mc -> {
            if (!bot.controlling() || mc.player.onGround() || bot.holdingAttack() || mc.gameMode.isDestroying()
                    || mc.options.keyAttack.isDown() || mc.level.getBlockState(start.below(2)).isAir())
                throw new AssertionError("Started a grounded instant cut too early: " + bot.reason());
        });
        ctx.waitFor(mc -> mc.player.onGround());
        ctx.runOnClient(mc -> {
            if (!mc.player.blockPosition().equals(start.below()) || !mc.level.getBlockState(start.below(2)).isAir())
                throw new AssertionError("Missed the landing tick: " + bot.reason());
        });

        // Deepslate needs multiple ticks even on the ground. Netherrack is instant even in air.
        ctx.waitFor(mc -> bot.breaks() == 2);
        ctx.runOnClient(mc -> {
            if (mc.player.onGround() || !bot.holdingAttack() || !mc.options.keyAttack.isDown() || !mc.gameMode.isDestroying())
                throw new AssertionError("Failed to start deepslate in midair: " + bot.reason());
        });
        ctx.waitFor(mc -> bot.breaks() == 5);
        ctx.runOnClient(mc -> {
            if (mc.player.onGround() || !mc.level.getBlockState(start.below(6)).isAir())
                throw new AssertionError("Delayed an airborne instant cut: " + bot.reason());
        });
        ctx.waitFor(mc -> bot.breaks() == 8 && mc.player.onGround());
        ctx.runOnClient(mc -> {
            if (mc.player.getBlockY() != -51 || bot.recoveries() != 0)
                throw new AssertionError("Unexpected mixed shaft landing: " + mc.player.position());
            bot.cancel();
        });
        server.runOnServer(mc -> {
            for (int i = 1; i <= 8; i++)
                if (!mc.overworld().getBlockState(start.below(i)).isAir()) throw new AssertionError("Uncleared shaft at " + i);
            if (mc.overworld().getBlockState(start.below(9)).isAir()) throw new AssertionError("Cut through the floor");
        });
        System.out.println("Basehunter mixed shaft: stone on landing, deepslate and netherrack in midair");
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
                    if (!bot.holdingAttack() || !mc.options.keyAttack.isDown()
                            || !(mc.gameMode.isDestroying() || bot.reason().equals("Mining cooldown")))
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
