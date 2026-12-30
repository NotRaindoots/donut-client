package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;

/** Survival checks for chunk exits, mining away from danger and vertical repairs. */
public final class AdaptiveTunnelGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        var s = ctx.computeOnClient(mc -> bot.settings());
        int radius = s.radius, depth = s.targetY, delay = s.actionDelay;
        boolean adaptive = s.adaptiveRouting, global = s.globalExploration, crawl = s.crawl, caves = s.avoidCaves;
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("fill -20 -56 -24 31 -45 23 minecraft:stone");
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                s.chunkExits = s.adaptiveRouting = s.globalExploration = true;
                s.targetY = -51;
                s.radius = 6;
                s.actionDelay = 0;
                s.crawl = false;
            });

            start(ctx, server, 11, -51, 1);
            until(ctx, "nearest exit", mc -> mc.player.getBlockZ() <= -17, 270);
            ctx.runOnClient(mc -> {
                if (bot.direction() != Direction.NORTH || mc.player.getBlockX() != 11
                        || bot.mapView().visited() < 18 || bot.mapView().visited() > 19)
                    throw new AssertionError("Unexpected detour " + mc.player.position() + " " + bot.heading());
                bot.cancel();
            });

            // North is only two moves away, but that route would turn again
            // before leaving the next chunk. The westbound lane stays clear.
            server.runCommand("setblock 21 -51 8 minecraft:bedrock");
            start(ctx, server, 21, -51, 17);
            until(ctx, "pocket", mc -> mc.player.getBlockX() <= 15, 150);
            ctx.runOnClient(mc -> {
                if (bot.direction() != Direction.WEST || mc.player.getBlockZ() != 17)
                    throw new AssertionError("Turned into the short pocket " + mc.player.position());
                bot.cancel();
            });

            server.runCommand("fill 1 -51 9 3 -50 9 minecraft:air");
            server.runCommand("difficulty normal");
            server.runCommand("summon minecraft:zombie 3.5 -51 9.5 {NoAI:1b,Silent:1b}");
            start(ctx, server, 1, -51, 9);
            until(ctx, "hostile retreat", mc -> mc.player.getBlockX() <= -7, 400);
            ctx.runOnClient(mc -> {
                if (!bot.controlling() || bot.direction() != Direction.WEST || bot.breaks() < 16
                        || mc.player.getBlockZ() != 9 || bot.reason().contains("hostile"))
                    throw new AssertionError("Lost search after retreat " + bot.reason() + " " + mc.player.position());
                bot.cancel();
            });
            server.runCommand("difficulty peaceful");

            // A trapped bot must leave bedrock alone and automatically use a
            // new opening even while the same hostile remains in sight.
            server.runCommand("fill -12 -51 14 -10 -50 14 minecraft:air");
            for (var side : new String[]{"-13 -51 14", "-12 -51 13", "-12 -51 15"})
                server.runCommand("setblock " + side + " minecraft:bedrock");
            server.runCommand("difficulty normal");
            server.runCommand("summon minecraft:zombie -9.5 -51 14.5 {NoAI:1b,Silent:1b}");
            start(ctx, server, -12, -51, 14);
            until(ctx, "blocked", mc -> !bot.controlling() && bot.reason().contains("No safe exit"), 80);
            ctx.runOnClient(mc -> {
                if (bot.breaks() != 0 || mc.options.keyAttack.isDown()) throw new AssertionError("Mined while trapped");
            });
            server.runCommand("setblock -13 -51 14 minecraft:stone");
            until(ctx, "exit reopened", mc -> mc.player.getBlockX() <= -14, 140);
            ctx.runOnClient(mc -> bot.cancel());
            server.runCommand("difficulty peaceful");

            server.runCommand("fill -9 -52 -8 -9 -49 -8 minecraft:air");
            start(ctx, server, -9, -47, -8);
            until(ctx, "shaft detour", mc -> mc.player.getBlockY() == -51 && mc.player.onGround(), 260);
            ctx.runOnClient(mc -> {
                if (mc.player.getBlockX() != -8 || mc.player.getBlockZ() != -8)
                    throw new AssertionError("Did not move shaft " + mc.player.position());
                bot.cancel();
            });
            server.runOnServer(serverMc -> {
                if (!serverMc.overworld().getBlockState(new BlockPos(-9, -48, -8)).is(Blocks.STONE))
                    throw new AssertionError("Opened the unsafe drop");
            });
            correctedShaftDetour(ctx, server);
            changedShaftDetour(ctx, server);

            // Block every possible stair so the only way back is a pillar.
            server.runCommand("fill 4 -52 16 6 -52 18 minecraft:bedrock");
            start(ctx, server, 5, -51, 17);
            server.runCommand("fill 5 -53 17 5 -52 17 minecraft:air");
            until(ctx, "fall", mc -> mc.player.getBlockY() == -53 && mc.player.onGround(), 60);
            until(ctx, "supply wait", mc -> !bot.controlling() && bot.reason().contains("to climb"), 80);
            server.runCommand("item replace entity @a hotbar.1 with minecraft:cobblestone 4");
            until(ctx, "pillar", mc -> mc.player.getBlockY() == -51 && mc.player.onGround()
                    && mc.player.blockPosition().distManhattan(new BlockPos(5,-51,17)) >= 2, 250);
            ctx.runOnClient(mc -> {
                if (!bot.controlling()) throw new AssertionError("Lost control after climb");
                bot.cancel();
            });
            server.runOnServer(serverMc -> {
                for (int y : new int[]{-53,-52})
                    if (!serverMc.overworld().getBlockState(new BlockPos(5,y,17)).is(Blocks.COBBLESTONE))
                        throw new AssertionError("Missing support at " + y);
            });

            // Three sealed sides, with an intact stone wall over the missing floor.
            for (var side : new String[]{"18 -51 2", "19 -51 1", "19 -51 3"})
                server.runCommand("setblock " + side + " minecraft:bedrock");
            server.runCommand("setblock 20 -52 2 minecraft:air");
            start(ctx, server, 19, -51, 2);
            server.runCommand("item replace entity @a inventory.0 with minecraft:cobblestone 4");
            until(ctx, "over gap", mc -> mc.player.getBlockX() >= 21 && mc.player.getBlockY() == -51
                    && mc.player.onGround(), 360);
            ctx.runOnClient(mc -> bot.cancel());
            ctx.waitTicks(5);
            server.runOnServer(serverMc -> {
                var l = serverMc.overworld();
                if (!l.getBlockState(new BlockPos(19,-51,2)).is(Blocks.COBBLESTONE)
                        || !l.getBlockState(new BlockPos(20,-51,2)).is(Blocks.STONE)
                        || !l.getBlockState(new BlockPos(20,-52,2)).isAir()
                        || !l.getBlockState(new BlockPos(21,-51,2)).isAir())
                    throw new AssertionError("Unsafe raised crossing");
            });
            climbAndResume(ctx, server);
            blockedAndCorrectedClimb(ctx, server);
            crossOpenGround(ctx, server);
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                s.radius = radius;
                s.targetY = depth;
                s.actionDelay = delay;
                s.adaptiveRouting = adaptive;
                s.globalExploration = global;
                s.crawl = crawl;
                s.avoidCaves = caves;
            });
        }
    }

    private void climbAndResume(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill -9 -61 -23 6 -45 -17 minecraft:stone");
        start(ctx, server, -6, -58, -20);
        ctx.runOnClient(mc -> {
            if (!bot.running() || bot.upwardStepsLeft() != 7 || bot.downwardStepsLeft() != 0)
                throw new AssertionError("Rejected a start below target " + bot.reason());
        });
        server.runCommand("item replace entity @a hotbar.1 with minecraft:cobblestone 12");
        until(ctx, "seven-level climb", mc -> mc.player.getBlockY() == -51 && mc.player.onGround()
                && bot.upwardStepsLeft() == 0, 400);
        until(ctx, "search after climb", mc -> bot.progress() >= 2, 120);
        ctx.runOnClient(mc -> bot.cancel());
        server.runOnServer(mc -> {
            for (int y = -58; y < -51; y++)
                if (!mc.overworld().getBlockState(new BlockPos(-6, y, -20)).is(Blocks.COBBLESTONE))
                    throw new AssertionError("Missing support at " + y);
            if (!mc.overworld().getBlockState(new BlockPos(-6, -49, -20)).is(Blocks.STONE))
                throw new AssertionError("Dug beyond the necessary headroom");
        });

        start(ctx, server, 2, -51, -20);
        server.runCommand("item replace entity @a hotbar.1 with minecraft:cobblestone 10");
        server.runCommand("fill 2 -57 -20 2 -52 -20 minecraft:air");
        until(ctx, "deep fall", mc -> mc.player.getBlockY() == -57 && mc.player.onGround(), 80);
        until(ctx, "deep recovery", mc -> mc.player.getBlockY() == -51 && mc.player.onGround()
                && bot.controlling() && bot.upwardStepsLeft() == 0, 360);
        ctx.runOnClient(mc -> bot.cancel());
        server.runOnServer(mc -> {
            for (int y = -57; y < -51; y++)
                if (!mc.overworld().getBlockState(new BlockPos(2, y, -20)).is(Blocks.COBBLESTONE))
                    throw new AssertionError("Fall left an unsupported column at " + y);
        });

        // No blocks in inventory and no stone to collect directly overhead.
        server.runCommand("setblock -6 -51 -11 minecraft:air");
        start(ctx, server, -6, -53, -11);
        until(ctx, "mined stair", mc -> mc.player.getBlockX() == -5 && mc.player.getBlockY() == -52
                && mc.player.onGround(), 160);
        until(ctx, "stair recovery", mc -> mc.player.getBlockY() == -51 && mc.player.onGround()
                && bot.upwardStepsLeft() == 0, 160);
        ctx.runOnClient(mc -> bot.cancel());
        server.runOnServer(mc -> {
            if (!mc.overworld().getBlockState(new BlockPos(-5, -53, -11)).is(Blocks.STONE))
                throw new AssertionError("Mined the step needed for landing");
        });
    }

    private void blockedAndCorrectedClimb(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("setblock 19 -51 -20 minecraft:bedrock");
        start(ctx, server, 19, -53, -20);
        server.runCommand("item replace entity @a hotbar.1 with minecraft:cobblestone 3");
        until(ctx, "blocked ceiling", mc -> mc.player.onGround() && mc.player.getBlockY() == -51
                && bot.upwardStepsLeft() == 0, 200);
        ctx.runOnClient(mc -> {
            if (mc.player.getBlockX() != 20 || mc.player.getBlockZ() != -20)
                throw new AssertionError("Failed to climb beside the blocked column");
            bot.cancel();
        });
        server.runCommand("setblock -14 -50 -3 minecraft:deepslate");
        start(ctx, server, -14, -52, -3, "minecraft:wooden_pickaxe");
        server.runCommand("item replace entity @a hotbar.1 with minecraft:cobblestone 2");
        until(ctx, "overhead cut", mc -> bot.holdingAttack() && mc.gameMode.getDestroyStage() >= 1, 90);
        for (int i = 0; i < 3; i++) {
            int stage = ctx.computeOnClient(mc -> mc.gameMode.getDestroyStage());
            server.runCommand("tp @a " + (i == 1 ? "-13.58" : "-13.45") + " -52 -2.5 120 0");
            ctx.waitTicks(6);
            ctx.runOnClient(mc -> {
                if (!bot.holdingAttack() || mc.gameMode.getDestroyStage() <= stage)
                    throw new AssertionError("Lost overhead cut after correction " + bot.reason());
            });
        }
        until(ctx, "corrected climb", mc -> mc.player.onGround() && mc.player.getBlockY() == -51
                && bot.upwardStepsLeft() == 0, 130);
        ctx.runOnClient(mc -> bot.cancel());
    }

    private void crossOpenGround(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill 4 -54 3 29 -46 12 minecraft:stone");
        server.runCommand("fill 13 -51 4 17 -48 10 minecraft:air");
        ctx.runOnClient(mc -> bot.settings().avoidCaves = true);
        start(ctx, server, 11, -51, 7);
        until(ctx, "fast exit through cave", mc -> {
            if (mc.player.getBlockZ() != 7 || mc.player.getBlockY() != -51 || mc.player.getBlockX() < 11)
                throw new AssertionError("Abandoned a safe east exit " + mc.player.position());
            return mc.player.getBlockX() >= 19;
        }, 160);
        ctx.runOnClient(mc -> bot.cancel());
        server.runCommand("fill -1 -54 -11 22 -46 -2 minecraft:stone");
        server.runCommand("fill 3 -51 -9 6 -48 -3 minecraft:air");
        server.runCommand("fill 9 -51 -10 9 -50 -2 minecraft:air");
        server.runCommand("setblock 14 -52 -6 minecraft:air");
        ctx.runOnClient(mc -> {
            bot.settings().adaptiveRouting = false;
            bot.settings().avoidCaves = true;
        });
        start(ctx, server, 0, -51, -6);
        until(ctx, "open cave and tunnel", mc -> {
            if (mc.player.getBlockZ() != -6 || mc.player.getBlockY() != -51)
                throw new AssertionError("Detoured around dry open ground " + mc.player.position());
            return mc.player.getBlockX() >= 11;
        }, 210);
        until(ctx, "actual gap detour", mc -> {
            if (mc.player.getBlockY() < -51 || mc.player.getBlockX() == 14 && mc.player.getBlockZ() == -6)
                throw new AssertionError("Stepped into the unsupported cell");
            return mc.player.getBlockX() >= 16;
        }, 240);
        ctx.runOnClient(mc -> bot.cancel());
    }

    /** Reassert a position partway across the original block whenever the player
     * sets out again. A valid crossing can walk straight through this point. */
    private void correctedShaftDetour(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill -15 -52 5 -15 -49 5 minecraft:air");
        server.runCommand("fill -14 -47 5 -14 -46 5 minecraft:air");
        start(ctx, server, -15, -47, 5);
        int updates = 0, centered = 0, lastUpdate = -6;
        for (int tick = 0; tick < 110; tick++) {
            if (ctx.computeOnClient(mc -> mc.player.getBlockX() == -14)) break;
            if (tick - lastUpdate >= 6 && ctx.computeOnClient(mc -> bot.reason().equals("Moving to stable ground")
                    && mc.player.getX() > -14.32 && mc.player.getX() < -14)) {
                server.runCommand("tp @a -14.25 -47 5.5 -90 24");
                updates++;
                lastUpdate = tick;
            }
            if (updates > 0 && ctx.computeOnClient(mc -> bot.reason().equals("Centering over shaft"))) centered++;
            ctx.waitTick();
        }
        System.out.println("CHUNK shaft crossing updates=" + updates + " oldCenterTicks=" + centered
                + " breaks=" + ctx.computeOnClient(mc -> bot.breaks()));
        if (updates == 0 || centered > 0 || !ctx.computeOnClient(mc -> mc.player.getBlockX() == -14 && bot.recoveries() > 0))
            throw new AssertionError("Shaft detour restarted after a small position update");
        until(ctx, "corrected shaft", mc -> mc.player.getBlockY() == -51 && mc.player.onGround(), 140);
        ctx.runOnClient(mc -> {
            if (mc.player.getBlockX() != -14 || mc.player.getBlockZ() != 5 || bot.breaks() != 4)
                throw new AssertionError("Failed to descend in the new shaft " + mc.player.position());
            bot.cancel();
        });
        server.runOnServer(serverMc -> {
            var level = serverMc.overworld();
            if (!level.getBlockState(new BlockPos(-15, -48, 5)).is(Blocks.STONE)
                    || !level.getBlockState(new BlockPos(-14, -51, 5)).isAir())
                throw new AssertionError("Incorrect shaft opened after correction");
        });
    }

    /** Keep a valid side cut through small adjustments, then invalidate the
     * floor mid-cut. The next safe column is north of the original shaft. */
    private void changedShaftDetour(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("fill -15 -52 -14 -15 -49 -14 minecraft:air");
        server.runCommand("setblock -14 -46 -14 minecraft:deepslate");
        start(ctx, server, -15, -47, -14, "minecraft:wooden_pickaxe");
        until(ctx, "side cut", mc -> bot.holdingAttack() && mc.gameMode.getDestroyStage() >= 1, 90);
        for (int i = 0; i < 3; i++) {
            int stage = ctx.computeOnClient(mc -> mc.gameMode.getDestroyStage());
            // 0.19 off center, just outside the centering tolerance, with
            // 0.01 blocks of clearance between the player's box and the wall.
            server.runCommand("tp @a " + (i == 1 ? "-14.46" : "-14.31") + " -47 -13.5 140 0");
            ctx.waitTicks(6);
            ctx.runOnClient(mc -> {
                if (!bot.holdingAttack() || !mc.gameMode.isDestroying() || mc.gameMode.getDestroyStage() <= stage)
                    throw new AssertionError("Restarted a valid side cut " + bot.reason());
            });
        }
        server.runCommand("setblock -14 -48 -14 minecraft:air");
        server.runCommand("tp @a -14.36 -47 -13.5 140 0");
        until(ctx, "lost support", mc -> !bot.holdingAttack() && !mc.options.keyAttack.isDown()
                && !mc.gameMode.isDestroying() && mc.level.getBlockState(new BlockPos(-14, -48, -14)).isAir(), 12);
        server.runCommand("item replace entity @a hotbar.0 with minecraft:diamond_pickaxe[minecraft:enchantments={efficiency:10}]");
        until(ctx, "replanned shaft", mc -> mc.player.getBlockY() == -51 && mc.player.onGround(), 200);
        ctx.runOnClient(mc -> {
            if (mc.player.getBlockX() != -15 || mc.player.getBlockZ() != -15 || bot.recoveries() < 3)
                throw new AssertionError("Failed to replan after losing support " + mc.player.position());
            bot.cancel();
        });
        server.runOnServer(serverMc -> {
            var level = serverMc.overworld();
            if (!level.getBlockState(new BlockPos(-15,-48,-14)).is(Blocks.STONE)
                    || !level.getBlockState(new BlockPos(-14,-46,-14)).is(Blocks.DEEPSLATE))
                throw new AssertionError("Mined into the drop after the floor changed");
        });
    }

    private void start(ClientGameTestContext ctx, TestServerContext server, int x, int y, int z) {
        start(ctx, server, x, y, z, "minecraft:diamond_pickaxe[minecraft:enchantments={efficiency:10}]");
    }

    private void start(ClientGameTestContext ctx, TestServerContext server, int x, int y, int z, String tool) {
        server.runCommand("clear @a");
        server.runCommand("item replace entity @a hotbar.0 with " + tool);
        server.runCommand("fill " + x + " " + y + " " + z + " " + x + " " + (y + 1) + " " + z + " minecraft:air");
        server.runCommand("tp @a " + (x + .5) + " " + y + " " + (z + .5) + " -90 0");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> { bot.clearMap(mc); bot.start(mc); });
    }

    private void until(ClientGameTestContext ctx, String test, Predicate<Minecraft> complete, int limit) {
        for (int i = 0; i < limit; i++) {
            if (ctx.computeOnClient(complete::test)) {
                System.out.println("CHUNK " + test + " ticks=" + i);
                return;
            }
            if (i % 60 == 59) ctx.runOnClient(mc -> System.out.println("CHUNK " + test + " " + bot.reason()
                    + " " + mc.player.position() + " " + bot.heading()));
            ctx.waitTick();
        }
        ctx.runOnClient(mc -> { throw new AssertionError(test + " " + bot.reason() + " " + mc.player.position()); });
    }
}
