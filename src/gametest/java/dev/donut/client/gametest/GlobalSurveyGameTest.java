package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import dev.donut.client.tunnel.GlobalSurvey;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;

/** Verify real movement at three survey corners and a restart on the first pass. */
public final class GlobalSurveyGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:night_vision infinite 0 true");
            server.runCommand("effect give @a minecraft:haste infinite 4 true");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("clear @a");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            server.runCommand("fill -20 -54 -22 52 -47 22 minecraft:stone");
            server.runCommand("fill 0 -51 0 0 -50 0 minecraft:air");
            server.runCommand("tp @a 0.5 -51 0.5 -90 0");
            ctx.waitTicks(12);
            ctx.getInput().resizeWindow(1280, 800);
            world.getClientWorld().waitForChunksRender();
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                bot.settings().radius = 6;
                bot.settings().targetY = -51;
                bot.settings().adaptiveRouting = bot.settings().globalExploration = true;
                bot.start(mc);
            });
            reach(ctx, 28);
            ctx.runOnClient(mc -> {
                check(bot.surveyPass() == 1 && new BlockPos(32,-51,0).equals(bot.surveyCorner()), "Wrong first corner");
                bot.cancel();
            });
            ctx.waitTicks(8);
            ctx.runOnClient(mc -> {
                mc.player.setYRot(90);
                mc.gui.getChat().clearMessages(false);
                bot.start(mc);
            });
            reach(ctx, 7);
            ctx.runOnClient(mc -> {
                check(bot.surveyPass() == 2 && bot.direction() == Direction.NORTH, "Missed first turn");
                check(mc.player.getBlockX() == 32 && mc.player.getBlockZ() == -3, "Wrong north leg");
                check(bot.surveyCorner().equals(new BlockPos(32, -51, -GlobalSurvey.spacing(6))), "Wrong spacing");
            });
            reach(ctx, 24);
            ctx.runOnClient(mc -> {
                check(bot.surveyPass() == 3 && bot.direction() == Direction.WEST, "Missed second turn");
                check(mc.player.getBlockX() == 22 && mc.player.getBlockZ() == -10, "Wrong west leg");
                mc.gui.getChat().clearMessages(false);
            });
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-global").withSize(1280,800));
            reach(ctx, 62);
            ctx.runOnClient(mc -> {
                check(bot.surveyPass() == 4 && bot.direction() == Direction.SOUTH, "Missed third turn");
                check(mc.player.getBlockX() == -10 && mc.player.getBlockZ() == -4, "Wrong south leg");
                check(bot.mapView().visited() == 91, "Duplicate or missing columns");
                System.out.println("Basehunter survey completed 90 steps, three turns and a restart with 91 distinct columns");
                bot.cancel();
            });
            ctx.waitTicks(4);
            server.runOnServer(mc -> {
                for (var point : new BlockPos[]{new BlockPos(33,-51,0), new BlockPos(32,-51,-11), new BlockPos(-11,-51,-10)})
                    if (!mc.overworld().getBlockState(point).is(Blocks.STONE)
                            || !mc.overworld().getBlockState(point.above()).is(Blocks.STONE))
                        throw new AssertionError("Overshot corner " + point);
            });

            // Make a large completed scan inside the old passage. At the
            // smaller radius there is no fresh ground in the local A* window.
            server.runCommand("tp @a 12.5 -51 0.5 -90 0");
            ctx.waitTicks(10);
            ctx.runOnClient(mc -> {
                bot.settings().radius = 32;
                bot.start(mc);
            });
            ctx.waitFor(mc -> !bot.running() || bot.surveyCorner() != null
                    && bot.surveyCorner().distManhattan(mc.player.blockPosition()) > 96);
            ctx.runOnClient(mc -> {
                check(bot.running(), "Unexpected find during wide scan");
                bot.cancel();
            });
            server.runCommand("tp @a 12.5 -51 0.5 180 0");
            ctx.waitTicks(10);
            ctx.runOnClient(mc -> {
                bot.settings().radius = 4;
                bot.start(mc);
            });
            reach(ctx, 10);
            ctx.runOnClient(mc -> {
                check(bot.direction() == Direction.EAST && mc.player.getBlockX() == 22
                        && mc.player.getBlockZ() == 0 && bot.breaks() == 0 && !bot.holdingAttack(),
                        "Dug through surveyed ground instead of walking the old tunnel");
                System.out.println("Basehunter survey reused ten known tunnel columns with zero cuts");
                bot.cancel();
            });
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().radius = 16;
            });
        }
    }

    private void reach(ClientGameTestContext ctx, int progress) {
        for (int i = 0; i < 750 && ctx.computeOnClient(mc -> bot.running() && bot.progress() < progress); i++) ctx.waitTick();
        ctx.runOnClient(mc -> check(bot.running() && bot.progress() == progress, "Missed " + progress + " at " + mc.player.position()));
    }

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message + " | " + bot.status() + " " + bot.reason()
                + " heading=" + bot.heading() + " distance=" + bot.progress() + " pass=" + bot.surveyPass()
                + " corner=" + bot.surveyCorner() + " visited=" + bot.mapView().visited());
    }
}
