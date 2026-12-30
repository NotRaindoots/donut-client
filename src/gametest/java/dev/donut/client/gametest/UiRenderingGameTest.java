package dev.donut.client.gametest;

import dev.donut.client.config.ClientConfig;
import dev.donut.client.gui.DonutScreen;
import dev.donut.client.input.ModuleKeybinds;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;

/** Exercise both panel pipelines, framebuffer resizing and texture reload with a live inspector. */
public final class UiRenderingGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        int initialScale = ctx.computeOnClient(client -> client.options.guiScale().get());
        var config = new ClientConfig();
        try (var world = ctx.worldBuilder().create()) {
            world.getClientWorld().waitForChunksRender();
            resize(ctx, 1440, 900, 1);
            ctx.setScreen(() -> new DonutScreen(config, () -> {}));
            ctx.waitForScreen(DonutScreen.class);
            GuiTestInput.settle(ctx);
            GuiTestInput.click(ctx, "tab3");
            GuiTestInput.click(ctx, "module" + ModuleKeybinds.BASEHUNTER);
            GuiTestInput.assertGlassReady(ctx);
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-glass").withSize(1440, 900));

            ctx.runOnClient(client -> config.clickGuiStyle.liquidGlass = false);
            GuiTestInput.assertGlassReleased(ctx);
            resize(ctx, 960, 640, 2);
            GuiTestInput.settle(ctx);
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-compact").withSize(960, 640));
            var reload = ctx.computeOnClient(client -> client.reloadResourcePacks());
            ctx.waitFor(client -> reload.isDone() && client.getOverlay() == null);
            reload.join();
            ctx.runOnClient(client -> config.clickGuiStyle.liquidGlass = true);
            ctx.waitTicks(5);
            GuiTestInput.assertGlassReady(ctx);
            GuiTestInput.click(ctx, "m" + ModuleKeybinds.BASEHUNTER + ".depth-20");
            if (ctx.computeOnClient(client -> config.basehunter.targetY) != -20)
                throw new AssertionError("Inspector hit targets changed after resize or resource reload");
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-reloaded").withSize(960, 640));
            ctx.runOnClient(client -> client.setScreen(null));
            GuiTestInput.assertGlassReleased(ctx);
        } finally {
            resize(ctx, 1280, 800, initialScale);
        }
    }

    private static void resize(ClientGameTestContext ctx, int width, int height, int scale) {
        ctx.getInput().resizeWindow(width, height);
        ctx.runOnClient(client -> {
            client.options.guiScale().set(scale);
            client.resizeDisplay();
        });
        ctx.waitTicks(3);
    }
}
