package dev.donut.client.gametest;

import dev.donut.client.tunnel.TunnelPlanner;
import dev.donut.client.tunnel.BasehunterController;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Long-running, opt-in Survival fixtures. Run with -PtunnelRoutesOnly=true. */
public final class TunnelRouteGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            // This fixture verifies an indefinitely straight heading. The
            // global survey has its own corner, restart and coverage checks.
            ctx.runOnClient(mc -> bot.settings().globalExploration = false);
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            checkDifferentBlock(ctx, server);
            server.runCommand("effect give @a minecraft:haste infinite 4 true");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            for (Direction dir : Direction.Plane.HORIZONTAL) {
                int y = dir == Direction.EAST ? -20 : dir == Direction.WEST ? 10 : -51;
                exercise(ctx, server, new TunnelPlanner(new BlockPos(-3,y+8,-7), dir, y), 32);
            }
            server.runCommand("item replace entity @a inventory.26 with minecraft:diamond_shovel");
            exercise(ctx, server, new TunnelPlanner(new BlockPos(-12,65,12), Direction.EAST, -51), 140);
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().targetY = -51;
                bot.settings().globalExploration = true;
                bot.settings().actionDelay = 0;
            });
        }
    }

    /** Less than one block of movement can still put a different block underfoot. */
    private void checkDifferentBlock(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill 0 -44 0 1 -44 0 minecraft:deepslate");
        server.runCommand("fill 0 -43 0 1 -42 0 minecraft:air");
        server.runCommand("item replace entity @a hotbar.2 with minecraft:wooden_pickaxe");
        server.runCommand("tp @a 0.5 -43 0.5 0 0");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            mc.setWindowActive(true);
            bot.start(mc);
        });
        ctx.waitFor(mc -> bot.holdingAttack() && mc.gameMode.getDestroyStage() >= 1);
        server.runCommand("tp @a 1.32 -43 0.5 0 0");
        ctx.waitFor(mc -> mc.player.getBlockX() == 1);
        ctx.runOnClient(mc -> {
            if (!bot.running() || bot.holdingAttack() || mc.options.keyAttack.isDown()
                    || mc.gameMode.isDestroying() || bot.breaks() != 0)
                throw new AssertionError("Held the old shaft cut after moving off it");
            bot.cancel();
        });
        server.runOnServer(mc -> {
            for (int x=0; x<=1; x++)
                if (!mc.overworld().getBlockState(new BlockPos(x,-44,0)).is(Blocks.DEEPSLATE))
                    throw new AssertionError("Unexpected shaft cut at x=" + x);
        });
        System.out.println("Basehunter released the old target after crossing into a new column");
    }

    private void exercise(ClientGameTestContext ctx, TestServerContext server, TunnelPlanner route, int distance) {
        boolean surface = route.start().getY() == 65;
        boolean slowShaft = route.heading() == Direction.NORTH;
        int expectedCuts = route.descent() + distance * 2;
        var checkpoint = route.exit().relative(route.heading(), distance);
        server.runOnServer(mc -> {
            var level = mc.overworld();
            BlockPos at = route.start();
            // A three-wide envelope isolates drops and adjacent fluid, including at chunk boundaries.
            for (int i=0; i<=route.descent()+distance+1; i++) {
                BlockPos base = i < route.descent() ? at.below(i) : route.exit().relative(route.heading(), i-route.descent());
                for (int x=-1; x<=1; x++) for (int y=-2; y<=4; y++) for (int z=-1; z<=1; z++)
                    level.setBlock(base.offset(x,y,z), Blocks.STONE.defaultBlockState(), 2);
            }
            level.setBlock(at, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(at.above(), Blocks.AIR.defaultBlockState(), 3);
            if (slowShaft) {
                level.setBlock(at.below(), Blocks.REDSTONE_ORE.defaultBlockState(), 3);
                level.setBlock(at.above(2), Blocks.AIR.defaultBlockState(), 3);
            }
            if (surface) {
                level.setBlock(at.below(), Blocks.GRASS_BLOCK.defaultBlockState(), 3);
                for (int i=2; i<=6; i++)
                    level.setBlock(at.below(i), Blocks.DIRT.defaultBlockState(), 3);
            }
        });
        var start = route.start();
        if (slowShaft) {
            ctx.getInput().resizeWindow(1280, 800);
            server.runCommand("effect give @a minecraft:night_vision infinite 0 true");
            server.runCommand("effect clear @a minecraft:haste");
            server.runCommand("effect give @a minecraft:mining_fatigue infinite 0 true");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:iron_pickaxe");
        }
        server.runCommand("tp @a " + (start.getX()+.5) + " " + start.getY() + " " + (start.getZ()+.5)
                + " " + route.heading().toYRot() + " 0");
        ctx.waitTicks(12);
        if (slowShaft) ctx.runOnClient(mc -> mc.gui.getChat().clearMessages(false));
        ctx.waitFor(mc -> mc.player != null && mc.player.onGround() && mc.player.blockPosition().equals(start));
        ctx.runOnClient(mc -> {
            mc.setWindowActive(true);
            bot.settings().actionDelay = 0;
            bot.settings().targetY = route.targetY();
            bot.toggle(mc);
        });
        if (slowShaft) {
            ctx.waitFor(mc -> bot.holdingAttack());
            int stage = -1;
            int ticks = 0;
            while (ctx.computeOnClient(mc -> !mc.level.getBlockState(start.below()).isAir()) && ++ticks < 120) {
                int current = ctx.computeOnClient(mc -> {
                    if (!bot.holdingAttack() || !mc.options.keyAttack.isDown() || !mc.gameMode.isDestroying()
                            || mc.player.getXRot() < 89 || mc.player.getBlockX() != start.getX()
                            || mc.player.getBlockZ() != start.getZ() || mc.player.getY() < start.getY()
                            || !mc.player.getMainHandItem().is(Items.IRON_PICKAXE))
                        throw new AssertionError("Interrupted vertical break " + bot.reason()
                                + " holding=" + bot.holdingAttack() + " key=" + mc.options.keyAttack.isDown()
                                + " breaking=" + mc.gameMode.isDestroying() + " pitch=" + mc.player.getXRot()
                                + " stage=" + mc.gameMode.getDestroyStage() + " position=" + mc.player.position());
                    return mc.gameMode.getDestroyStage();
                });
                if (current < stage) throw new AssertionError("Shaft crack progress reset");
                stage = current;
                if (ticks == 36) ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-shaft").withSize(1280,800));
                if (ticks == 14 || ticks == 30) server.runCommand("setblock " + start.getX() + " "
                        + (start.getY()-1) + " " + start.getZ() + " minecraft:redstone_ore[lit=" + (ticks == 30) + "]");
                // Raise the player above the very same ore, once across a Y-cell
                // boundary. Both corrections also change yaw and pitch.
                if (ticks == 10 || ticks == 25) server.runCommand("tp @a " + (start.getX()+.66)
                        + " " + (start.getY() + (ticks == 10 ? .18 : 1.04))
                        + " " + (start.getZ()+.36) + " -90 15");
                if (ticks == 22 || ticks == 39)
                    server.runCommand("tp @a " + (start.getX()+(ticks == 22 ? .54 : .48)) + " " + start.getY()
                            + " " + (start.getZ()+.5) + " 0 0");
                ctx.waitTick();
            }
            if (ticks < 40 || ticks >= 120 || stage < 8 || bot.recoveries() != 4)
                throw new AssertionError("Shaft break duration " + ticks + " stage " + stage
                        + " corrections=" + bot.recoveries());
            System.out.println("Basehunter continuous vertical attack for " + ticks + " ticks, stage " + stage);
            ctx.waitFor(mc -> bot.breaks() == 1);
            server.runCommand("effect clear @a minecraft:mining_fatigue");
            server.runCommand("effect give @a minecraft:haste infinite 4 true");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
        }
        if (!surface && route.heading().getAxis() == Direction.Axis.X) {
            // Start off-center before the first cut. Keep the chosen heading
            // even though the server also changes our view.
            String suffix = " " + start.getY() + " " + (start.getZ()+.67) + " 0 0";
            if (route.heading() == Direction.WEST)
                server.runCommand("tp @a " + (start.getX()+.40) + suffix);
            server.runCommand("tp @a " + (start.getX()+.67) + suffix);
            ctx.waitFor(mc -> !bot.running() || bot.recoveries() > 0);
            ctx.runOnClient(mc -> {
                if (!bot.controlling() || bot.recoveries() != 1 || bot.reason().contains("Position adjusted")
                        || !bot.heading().equals(route.heading().name()))
                    throw new AssertionError("Shaft correction " + bot.reason() + " recoveries=" + bot.recoveries());
                System.out.println("Basehunter recentered over shaft " + mc.player.position());
            });
        }
        var straightView = new TunnelViewProbe();
        for (int tick=0; tick<expectedCuts*25 && ctx.computeOnClient(mc -> bot.running() && bot.progress() < distance); tick++) {
            ctx.runOnClient(mc -> {
                if (bot.breaks() > route.descent()) straightView.sampleTwoHigh(mc.player, route.heading().toYRot());
            });
            if (tick % 500 == 0) ctx.runOnClient(mc -> System.out.println("Tunnel progress " + mc.player.blockPosition() + " " + bot.breaks()));
            ctx.waitTick();
        }
        var ahead = checkpoint.relative(route.heading());
        boolean lowerCut = ctx.computeOnClient(mc -> {
            String report = route.heading() + " " + mc.player.blockPosition() + " " + bot.status() + " " + bot.reason() + " cuts=" + bot.breaks();
            System.out.println("Tunnel route " + report);
            straightView.verify(route.heading().getName());
            if (!bot.running() || !mc.player.blockPosition().equals(checkpoint)
                    || !mc.level.getBlockState(ahead.above()).isAir()) throw new AssertionError(report);
            // Instant tools can already have issued one more cut. At most
            // one break can still be awaiting the server's confirmation.
            boolean lower = mc.level.getBlockState(ahead).isAir();
            int issued = expectedCuts + (lower ? 2 : 1);
            if (bot.breaks() < issued - 1 || bot.breaks() > issued) throw new AssertionError(report);
            if (!surface && route.heading().getAxis() == Direction.Axis.X && bot.recoveries() != 1)
                throw new AssertionError("Expected one recovery for the shaft adjustment");
            bot.toggle(mc);
            return lower;
        });
        ctx.waitTicks(6);
        server.runOnServer(mc -> {
            var level = mc.overworld();
            if (surface) {
                var shovel = mc.getPlayerList().getPlayers().getFirst().getInventory().getItem(35);
                if (!shovel.is(Items.DIAMOND_SHOVEL) || shovel.getDamageValue() != 6)
                    throw new AssertionError("Surface shovel did not return after six soil cuts");
            }
            BlockPos at = route.start();
            while (!at.equals(checkpoint)) {
                var step = route.next(at);
                for (BlockPos p : step.cuts()) if (!level.getBlockState(p).isAir()) throw new AssertionError("Not cleared " + p);
                if (step.descending()) {
                    if (step.to().getX() != start.getX() || step.to().getZ() != start.getZ())
                        throw new AssertionError("Shaft drift " + step);
                    if (step.to().getY() > route.targetY()+1) {
                        for (var d : Direction.Plane.HORIZONTAL)
                            if (!level.getBlockState(step.to().relative(d)).is(Blocks.STONE))
                                throw new AssertionError("Shaft side cut at " + step.to());
                    }
                } else if (!level.getBlockState(step.to().below()).is(Blocks.STONE))
                    throw new AssertionError("Missing floor " + step);
                at = step.to();
            }
            if (!level.getBlockState(route.exit().below()).is(Blocks.STONE))
                throw new AssertionError("Dug below Y " + route.targetY());
            BlockPos untouched = ahead.relative(route.heading());
            if (!level.getBlockState(ahead.above()).isAir() || level.getBlockState(ahead).isAir() != lowerCut
                    || !level.getBlockState(ahead.below()).is(Blocks.STONE)
                    || !level.getBlockState(untouched).is(Blocks.STONE) || !level.getBlockState(untouched.above()).is(Blocks.STONE))
                throw new AssertionError("Overrun after toggle");
        });
    }
}
