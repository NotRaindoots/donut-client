package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import dev.donut.client.tunnel.BasehunterController.Status;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** One toggle, no tool, an impassable wall, a slow break and a discovery. */
public final class MiningContinuityGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("clear @a");
            server.runCommand("fill -7 -55 -8 19 -47 8 minecraft:stone");
            server.runCommand("fill 0 -51 0 0 -50 0 minecraft:air");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:diamond_pickaxe");
            // All three old structure signatures are in range of the tunnel.
            server.runCommand("setblock 0 -51 3 minecraft:trial_spawner");
            server.runCommand("setblock 1 -51 3 minecraft:vault");
            server.runCommand("setblock 1 -51 -3 minecraft:spawner");
            server.runCommand("setblock 2 -51 -3 minecraft:chest");
            server.runCommand("setblock 3 -51 -3 minecraft:mossy_cobblestone");
            server.runCommand("setblock 3 -51 3 minecraft:rail");
            server.runCommand("setblock 4 -51 3 minecraft:cobweb");
            server.runCommand("fill 4 -50 3 5 -50 3 minecraft:oak_fence");
            // The player can start slightly off the centerline. Don't chase
            // block centers with the camera while walking down a straight row.
            server.runCommand("tp @a 0.5 -51 0.61 -90 0");
            ctx.waitTicks(12);
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                bot.settings().radius = 4;
                bot.start(mc);
            });
            var view = new TunnelViewProbe();
            var movingCuts = new java.util.HashSet<Integer>();
            ctx.waitFor(mc -> bot.holdingAttack());
            for (int t = 0; t < 400 && ctx.computeOnClient(mc -> bot.progress() < 6); t++) {
                ctx.runOnClient(mc -> {
                    view.sampleTwoHigh(mc.player, -90);
                    if (bot.holdingAttack() && mc.gameMode.isDestroying() && mc.player.getDeltaMovement().x > .01)
                        movingCuts.add(bot.progress());
                });
                ctx.waitTick();
            }
            ctx.runOnClient(mc -> {
                check(bot.progress() == 6 && bot.breaks() == 12
                        && mc.player.blockPosition().equals(new BlockPos(6, -51, 0)), "Straight tunnel");
                view.verify("standing");
                System.out.println("Basehunter flow mining while moving in columns " + movingCuts);
                check(movingCuts.containsAll(java.util.List.of(1,2,3,4,5)), "Stopped walking before mining");
            });
            checkRestoredCuts(ctx);
            server.runCommand("clear @a");
            server.runCommand("fill -7 -55 -8 19 -47 8 minecraft:deepslate");
            server.runCommand("fill 0 -51 0 0 -50 0 minecraft:air");
            server.runCommand("tp @a 0.5 -51 0.5 -90 0");
            ctx.waitTicks(12);
            var original = ctx.computeOnClient(mc -> mc.player.input);
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                bot.settings().radius = 4;
                bot.start(mc);
            });
            ctx.waitFor(mc -> bot.status() == Status.WAITING);
            ctx.runOnClient(mc -> check(bot.running() && bot.reason().contains("suitable tool")
                    && mc.player.input == original && !mc.options.keyAttack.isDown(), "Tool wait"));
            server.runCommand("fill 1 -51 -42 1 -51 42 minecraft:bedrock");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:wooden_pickaxe");
            ctx.waitFor(mc -> bot.status() == Status.WAITING && bot.reason().contains("Protected"));
            ctx.runOnClient(mc -> check(bot.running() && bot.breaks() == 0 && !mc.options.keyAttack.isDown(),
                    "Unsafe wall wait"));
            server.runCommand("setblock 1 -51 0 minecraft:deepslate");
            ctx.waitFor(mc -> bot.holdingAttack() && mc.gameMode.isDestroying());
            // Receiving a better pick or small server corrections mid-cut must
            // not cause another START, a lost tick or a reset of crack progress.
            server.runCommand("item replace entity @a hotbar.3 with minecraft:diamond_pickaxe");
            int ticks = 0;
            int previous = -1;
            var top = new BlockPos(1,-50,0);
            while (ctx.computeOnClient(mc -> !mc.level.getBlockState(top).isAir()) && ticks++ < 100) {
                int stage = ctx.computeOnClient(mc -> {
                    check(mc.options.keyAttack.isDown() && mc.gameMode.isDestroying() && bot.holdingAttack(),
                            "Interrupted attack");
                    check(mc.player.getMainHandItem().is(Items.WOODEN_PICKAXE), "Changed tool mid-cut");
                    return mc.gameMode.getDestroyStage();
                });
                check(stage >= previous, "Crack progress reset");
                previous = stage;
                if (ticks == 16) server.runCommand("tp @a 0.53 -51 0.5 -90 0");
                if (ticks == 33) server.runCommand("tp @a 0.45 -51 0.5 -90 0");
                ctx.waitTick();
            }
            check(ticks > 20 && ticks < 100 && previous >= 8, "Slow break duration " + ticks);
            System.out.println("Basehunter continuous attack for " + ticks + " ticks, stage " + previous);
            ctx.runOnClient(mc -> check(!mc.options.keyAttack.isDown() && !bot.holdingAttack(),
                    "Attack leaked beyond the cut"));
            ctx.waitFor(mc -> bot.holdingAttack());
            ctx.runOnClient(mc -> check(mc.player.getMainHandItem().is(Items.DIAMOND_PICKAXE),
                    "Did not switch to better tool on next cut"));
            server.runCommand("setblock 0 -51 3 minecraft:chest");
            server.runCommand("setblock 0 -50 3 minecraft:hopper");
            ctx.waitFor(mc -> bot.status() == Status.FOUND);
            ctx.runOnClient(mc -> check(!mc.options.keyAttack.isDown() && !mc.gameMode.isDestroying()
                    && mc.player.input == original && bot.breaks() == 1, "Discovery did not release mining"));
            server.runOnServer(mc -> {
                var level = mc.overworld();
                check(level.getBlockState(top).isAir() && level.getBlockState(top.below()).is(Blocks.DEEPSLATE)
                        && level.getBlockState(top.east()).is(Blocks.DEEPSLATE), "Unintended extra block");
            });

            ctx.runOnClient(mc -> bot.cancel());
            server.runCommand("setblock 0 -51 3 minecraft:deepslate");
            server.runCommand("setblock 0 -50 3 minecraft:deepslate");
            server.runCommand("fill -2 -51 0 -1 -50 0 minecraft:air");
            server.runCommand("difficulty normal");
            server.runCommand("summon minecraft:zombie -1.5 -51 0.5 {NoAI:1b,Silent:1b}");
            ctx.waitTicks(6);
            ctx.runOnClient(mc -> {
                mc.player.setYRot(-90);
                bot.start(mc);
            });
            ctx.waitFor(mc -> !bot.controlling() || bot.holdingAttack() && mc.gameMode.isDestroying());
            ctx.runOnClient(mc -> check(bot.controlling() && bot.reason().contains("away from hostile")
                    && mc.player.getX() >= .45, "Did not mine away from the hostile"));
            server.runCommand("difficulty peaceful");
            ctx.waitFor(mc -> bot.holdingAttack() && !bot.reason().contains("hostile"));
            server.runCommand("damage @p 2 minecraft:generic");
            ctx.waitFor(mc -> bot.status() == Status.WAITING && bot.reason().contains("health"));
            ctx.runOnClient(mc -> check(mc.player.input == original && !mc.options.keyAttack.isDown(),
                    "Damage did not release control"));
            ctx.waitFor(mc -> bot.holdingAttack());
            // Exercise the same detach/reattach path used on respawn without
            // closing the test server. A distant spawn must never be mined.
            int beforeDisconnect = ctx.computeOnClient(mc -> {
                int cuts = bot.breaks(); // Escape may already have cleared a block.
                bot.disconnected();
                return cuts;
            });
            server.runCommand("fill 9 -51 0 9 -50 0 minecraft:air");
            server.runCommand("tp @a 9.5 -51 0.5 -90 0");
            ctx.waitTicks(36);
            ctx.runOnClient(mc -> check(bot.status() == Status.WAITING && !mc.options.keyAttack.isDown()
                    && !mc.gameMode.isDestroying() && bot.breaks() == beforeDisconnect, "Unexpected mining at spawn"));
            server.runOnServer(mc -> {
                for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                    var at = new BlockPos(9,-51,0).relative(d);
                    if (!mc.overworld().getBlockState(at).is(Blocks.DEEPSLATE)
                            || !mc.overworld().getBlockState(at.above()).is(Blocks.DEEPSLATE))
                        throw new AssertionError("Changed the spawn wall " + at);
                }
            });
            server.runCommand("tp @a 0.5 -51 0.5 -90 0");
            ctx.waitFor(mc -> bot.holdingAttack());
            ctx.runOnClient(mc -> {
                bot.toggle(mc);
                check(!bot.running() && !mc.options.keyAttack.isDown() && mc.player.input == original
                        && !mc.gameMode.isDestroying(), "Toggle leaked held attack");
                System.out.println("Basehunter resumed after hostile, damage and return to the tunnel");
            });
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().radius = 16;
            });
        }
    }

    /** Refuse one cut once, then refuse both attempts on the next column. */
    private void checkRestoredCuts(ClientGameTestContext ctx) {
        var active = new AtomicBoolean(true);
        var temporary = new AtomicInteger();
        var permanent = new AtomicInteger();
        var first = new BlockPos(7, -50, 0);
        var next = first.east();
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, entity) -> {
            if (!active.get() || level.isClientSide()) return true;
            if (pos.equals(first)) return temporary.incrementAndGet() > 1;
            if (pos.equals(next)) {
                permanent.incrementAndGet();
                return false;
            }
            return true;
        });
        try {
            var view = new TunnelViewProbe();
            for (int t=0; t<180 && !ctx.computeOnClient(mc -> bot.reason().contains("rerouting")); t++) {
                ctx.runOnClient(mc -> view.sampleTwoHigh(mc.player, -90));
                ctx.waitTick();
            }
            ctx.runOnClient(mc -> {
                check(temporary.get() == 2 && permanent.get() == 2 && bot.reason().contains("rerouting"),
                        "Retry counts " + temporary + ", " + permanent);
                check(bot.progress() == 7 && bot.breaks() == 14 && mc.level.getBlockState(first).isAir()
                        && mc.level.getBlockState(next).is(Blocks.STONE), "Advanced through refused cut");
                view.verify("restored cuts");
                bot.cancel();
            });
        } finally {
            active.set(false);
        }
    }

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message + " | " + bot.status() + " " + bot.reason());
    }
}
