package dev.donut.client.gametest;

import dev.donut.client.gui.DonutScreen;
import dev.donut.client.input.ModuleKeybinds;
import dev.donut.client.tunnel.BasehunterController;
import dev.donut.client.tunnel.BasehunterController.Status;
import dev.donut.client.tunnel.HuntMap;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

/** Exercise real A* decisions, saved coverage and the visible map in Survival. */
public final class HuntMapGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:night_vision infinite 0 true");
            server.runCommand("effect give @a minecraft:haste infinite 4 true");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("clear @a");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            server.runCommand("fill -12 -54 -27 33 -47 22 minecraft:stone");
            server.runCommand("fill 0 -51 0 0 -50 0 minecraft:air");
            server.runCommand("tp @a 0.5 -51 0.5 -90 0");
            ctx.waitTicks(12);
            ctx.getInput().resizeWindow(1280, 800);
            world.getClientWorld().waitForChunksRender();
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                bot.settings().targetY = -51;
                bot.settings().radius = 16;
                bot.settings().adaptiveRouting = true;
                bot.settings().chunkExits = false; // Test the saved east pass and its exact return route.
                bot.settings().showMap = true;
                bot.start(mc);
            });
            reach(ctx, 18);
            ctx.runOnClient(mc -> {
                check(bot.direction() == Direction.EAST && bot.mapView().visited() == 19, "Incorrect outbound trail");
                bot.cancel();
            });
            server.runCommand("tp @a 0.5 -51 0.5 -90 0");
            ctx.waitTicks(12);
            ctx.runOnClient(mc -> {
                mc.gui.getChat().clearMessages(false);
                bot.start(mc);
                check(bot.mapView().visited() == 19, "Toggle forgot the first tunnel");
            });
            reach(ctx, 10);
            ctx.runOnClient(mc -> {
                check(bot.direction() == Direction.NORTH && mc.player.getBlockZ() == -10
                        && bot.mapView().visited() == 29 && !bot.turnReason().isEmpty(), "Retraced an old tunnel");
                check(bot.mapView().at(5, 5) == HuntMap.Tile.WALKED, "Player missing from current tile");
                System.out.println("Basehunter map left a known east tunnel for fresh ground to the north");
            });
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-map").withSize(1280, 800));
            server.runCommand("setblock 7 -51 -22 minecraft:chest");
            server.runCommand("setblock 7 -50 -22 minecraft:hopper");
            ctx.waitFor(mc -> bot.status() == Status.FOUND);
            ctx.runOnClient(mc -> {
                check(!bot.holdingAttack() && !mc.options.keyAttack.isDown() && bot.hit() != null, "Missed discovery");
                mc.gui.getChat().clearMessages(false);
            });
            ctx.waitTicks(5);
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-map-found").withSize(1280, 800));
            int saved = ctx.computeOnClient(mc -> bot.mapView().visited());
            ctx.runOnClient(mc -> bot.cancel());

            server.runCommand("fill -13 -24 -22 16 -16 24 minecraft:stone");
            server.runCommand("fill 7 -20 -43 7 -20 43 minecraft:bedrock");
            server.runCommand("fill 0 -20 0 0 -19 0 minecraft:air");
            server.runCommand("tp @a 0.5 -20 0.5 -90 0");
            ctx.waitTicks(12);
            ctx.runOnClient(mc -> {
                bot.settings().targetY = -20;
                bot.settings().showMap = false;
                bot.start(mc);
                check(bot.mapView().visited() == 0, "Different depths shared coverage");
            });
            reach(ctx, 11);
            ctx.runOnClient(mc -> {
                check(bot.direction() == Direction.NORTH && mc.player.getBlockX() == 6 && mc.player.getBlockZ() == -5
                        && bot.mapView().visited() == 12, "Lost progress while leaving a blocked heading");
                System.out.println("Basehunter map bypassed a persistent wall with the HUD map hidden");
                bot.cancel();
            });
            KeyMapping open = ctx.computeOnClient(mc -> KeyMapping.get("key.donut.open_gui"));
            ctx.getInput().pressKey(open);
            ctx.waitForScreen(DonutScreen.class);
            GuiTestInput.click(ctx, "tab3");
            int module = ModuleKeybinds.BASEHUNTER;
            GuiTestInput.click(ctx, "module" + module);
            String id = "m" + module + ".";
            GuiTestInput.click(ctx, id + "showMap");
            GuiTestInput.click(ctx, id + "globalExploration");
            ctx.runOnClient(mc -> check(bot.settings().adaptiveRouting && !bot.settings().surveying(),
                    "Could not select local routing"));
            GuiTestInput.click(ctx, id + "globalExploration");
            GuiTestInput.click(ctx, id + "adaptiveRouting");
            ctx.runOnClient(mc -> check(!bot.settings().adaptiveRouting && bot.settings().showMap,
                    "Routing and HUD switches were not independent"));
            GuiTestInput.click(ctx, id + "adaptiveRouting");
            GuiTestInput.reveal(ctx, id + "clearMap");
            ctx.waitTicks(5);
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-map-settings").withSize(1280, 800));
            GuiTestInput.click(ctx, id + "clearMap");
            GuiTestInput.click(ctx, id + "clearMap");
            ctx.runOnClient(mc -> {
                mc.setScreen(null);
                bot.start(mc);
                check(bot.mapView().visited() == 0, "Clear did not reset this layer");
                bot.cancel();
                // Return to the first layer without ticking a new job.
                bot.settings().targetY = -51;
                bot.start(mc);
                check(bot.mapView().visited() == saved, "Clearing one depth erased another map");
                bot.cancel();
            });
            server.runOnServer(mc -> check(mc.overworld().getBlockState(new BlockPos(7,-20,0)).is(Blocks.BEDROCK),
                    "Touched the wall"));
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().targetY = -51;
                bot.settings().radius = 16;
                bot.settings().showMap = true;
                bot.settings().adaptiveRouting = true;
                bot.settings().globalExploration = true;
                bot.settings().chunkExits = true;
            });
        }
    }

    private void reach(ClientGameTestContext ctx, int distance) {
        for (int i = 0; i < 600 && ctx.computeOnClient(mc -> bot.running() && bot.progress() < distance); i++)
            ctx.waitTick();
        ctx.runOnClient(mc -> check(bot.running() && bot.progress() == distance, "Missed checkpoint " + distance));
    }

    private void check(boolean success, String message) {
        if (!success) throw new AssertionError(message + " | " + bot.status() + " " + bot.reason()
                + " heading=" + bot.heading() + " distance=" + bot.progress()
                + " visited=" + (bot.mapView() == null ? "-" : bot.mapView().visited()));
    }
}
