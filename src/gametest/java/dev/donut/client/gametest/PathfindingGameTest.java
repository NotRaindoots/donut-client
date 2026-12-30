package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import dev.donut.client.tunnel.BasehunterController.Status;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

/** Real server corrections, including a rollback to a previous cell with a new hazard ahead. */
public final class PathfindingGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("clear @a");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:diamond_pickaxe");
            server.runCommand("fill -8 -55 -9 34 -46 9 minecraft:stone");
            server.runCommand("fill 0 -51 0 0 -50 0 minecraft:air");
            server.runCommand("tp @a 0.5 -51 0.5 -90 0");
            ctx.waitTicks(12);
            ctx.waitFor(mc -> mc.player != null && mc.player.onGround());
            var original = ctx.computeOnClient(mc -> mc.player.input);
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                bot.settings().radius = 4;
                bot.settings().actionDelay = 0;
                bot.toggle(mc);
            });
            ctx.waitFor(mc -> !bot.running() || mc.gameMode.isDestroying());
            server.runCommand("tp @a 0.34 -51 0.5 180 0");
            ctx.waitFor(mc -> !bot.running() || bot.recoveries() == 1);
            ctx.runOnClient(mc -> check(bot.running() && bot.heading().equals("EAST") && mc.player.input != original,
                    "First minor correction required manual intervention"));
            ctx.waitFor(mc -> !bot.running() || bot.progress() >= 2 && mc.gameMode.isDestroying());
            server.runCommand("tp @a 1.5 -51 0.5 0 0");
            ctx.waitFor(mc -> !bot.running() || bot.recoveries() == 2);
            ctx.runOnClient(mc -> check(bot.running() && bot.progress() == 1 && bot.heading().equals("EAST"),
                    "Did not re-anchor on the server's corrected position"));
            ctx.waitFor(mc -> !bot.running() || bot.progress() >= 2);
            server.runCommand("setblock 5 -51 0 minecraft:lava");
            server.runCommand("setblock 16 -51 0 minecraft:chest");
            server.runCommand("setblock 16 -50 0 minecraft:hopper");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            server.runCommand("effect give @a minecraft:haste infinite 4 true");
            for (int i=0; i<800 && ctx.computeOnClient(mc -> bot.running()); i++) ctx.waitTick();
            ctx.runOnClient(mc -> {
                check(bot.status() == Status.FOUND && bot.recoveries() == 2 && bot.progress() >= 11
                        && mc.player.input == original, "Did not find the base after dynamic replanning");
                System.out.println("Basehunter recovered twice, avoided new lava and stopped at " + mc.player.position());
                bot.cancel();
            });
            server.runOnServer(mc -> {
                var level = mc.overworld();
                var lava = new BlockPos(5,-51,0);
                check(level.getBlockState(lava).is(Blocks.LAVA), "Lava changed");
                for (var direction : net.minecraft.core.Direction.values())
                    check(level.getBlockState(lava.relative(direction)).is(Blocks.STONE), "Exposed lava");
                check(level.getBlockState(new BlockPos(16,-51,0)).is(Blocks.CHEST), "Damaged discovery");
            });

            server.runCommand("fill 20 -51 -6 20 -50 -6 minecraft:air");
            server.runCommand("fill 26 -51 -6 26 -50 -6 minecraft:air");
            server.runCommand("tp @a 20.5 -51 -5.5 -90 0");
            ctx.waitTicks(10);
            ctx.runOnClient(bot::toggle);
            ctx.waitTicks(2);
            server.runCommand("tp @a 26.5 -51 -5.5 -90 0");
            ctx.waitTicks(6);
            ctx.runOnClient(mc -> check(bot.status() == Status.WAITING && bot.reason().contains("Large position")
                    && mc.player.input == original && !mc.gameMode.isDestroying(), "Unsafe immediate restart"));
            ctx.waitFor(mc -> bot.controlling() && bot.breaks() > 0);
            ctx.runOnClient(mc -> check(bot.heading().equals("EAST") && bot.progress() >= 6,
                    "Did not resume automatically after a stable landing"));
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().radius = 16;
                bot.settings().actionDelay = 0;
            });
        }
    }

    private void check(boolean value, String message) {
        if (!value) throw new AssertionError(message + " | " + bot.status() + " " + bot.reason()
                + " progress=" + bot.progress() + " recoveries=" + bot.recoveries());
    }
}
