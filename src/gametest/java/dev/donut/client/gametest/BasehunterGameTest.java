package dev.donut.client.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.freecam.FreecamController;
import dev.donut.client.gui.DonutScreen;
import dev.donut.client.input.ModuleKeybinds;
import dev.donut.client.tunnel.BasehunterController;
import dev.donut.client.tunnel.BasehunterController.Status;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

/** Real vanilla mining, walking, confirmation, structure stops and control restoration. */
public final class BasehunterGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:night_vision infinite 0 true");
            server.runCommand("clear @a");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe");
            server.runCommand("fill -15 -56 -9 44 -38 8 minecraft:stone");
            server.runCommand("fill -8 -49 -1 -8 -48 -1 minecraft:air");
            server.runCommand("setblock -7 -50 -1 minecraft:gravel");
            server.runCommand("setblock -6 -50 -1 minecraft:dirt");
            server.runCommand("setblock -6 -51 -1 minecraft:clay");
            server.runCommand("tp @a -7.5 -49 -0.5 -90 0");
            ctx.waitTicks(12);
            ctx.getInput().resizeWindow(1280, 800);
            world.getClientWorld().waitForChunksRender();
            ctx.waitFor(mc -> mc.player != null && mc.player.onGround());
            var input = ctx.computeOnClient(mc -> mc.player.input);
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                bot.settings().radius = 6;
                bot.settings().actionDelay = 0;
            });
            KeyMapping open = ctx.computeOnClient(mc -> KeyMapping.get("key.donut.open_gui"));
            ctx.getInput().pressKey(open);
            ctx.waitForScreen(DonutScreen.class);
            GuiTestInput.click(ctx, "tab3");
            GuiTestInput.clickOpeningScreen(ctx, "enable" + ModuleKeybinds.BASEHUNTER);
            ctx.waitForScreen(null);
            ctx.waitFor(mc -> !bot.running() || mc.gameMode.isDestroying());
            ctx.runOnClient(mc -> {
                check(bot.running(), "Failed to begin " + bot.reason());
                check(bot.downwardStepsLeft() == 2 && bot.heading().equals("EAST"), "Wrong automatic descent");
                check(mc.gameMode.isDestroying(), "Slow break was not active");
                bot.toggle(mc);
                check(bot.status() == Status.IDLE && mc.player.input == input && !mc.gameMode.isDestroying(),
                        "Toggle off did not release held break");
                bot.toggle(mc);
            });
            // A newly received clue must interrupt the route even while the camera faces away.
            server.runCommand("setblock -8 -49 3 minecraft:chest");
            server.runCommand("setblock -8 -48 3 minecraft:hopper");
            await(ctx, Status.FOUND, 40);
            ctx.runOnClient(mc -> {
                check(bot.hit().label().equals("Player build") && mc.player.input == input, "Missed incoming clue");
                check(!mc.gameMode.isDestroying() && bot.breaks() == 0, "Mining continued through a discovery");
            });
            server.runCommand("setblock -8 -49 3 minecraft:stone");
            server.runCommand("setblock -8 -48 3 minecraft:stone");
            server.runCommand("item replace entity @a inventory.0 with minecraft:diamond_shovel");
            server.runCommand("item replace entity @a inventory.1 with minecraft:diamond_pickaxe[minecraft:enchantments={efficiency:3}]");
            ctx.waitTicks(4);
            ctx.runOnClient(bot::resume);
            var mixedView = new TunnelViewProbe();
            var restoredCuts = new java.util.HashSet<Integer>();
            reach(ctx, 16, 1200, () -> ctx.runOnClient(mc -> {
                if (bot.reason().equals("Rechecking restored block")) restoredCuts.add(bot.breaks());
                check(!bot.reason().contains("rerouting"), "Unexpected detour on clear route at "
                        + mc.player.blockPosition() + " after " + bot.breaks() + " cuts, " + bot.reason());
                // Skip the two shaft cuts and start with the first level cut.
                if (bot.breaks() > 2) mixedView.sampleTwoHigh(mc.player, -90);
            }));
            mixedView.verify("mixed materials, retried after cuts " + restoredCuts);
            // This is a checkpoint on a continuous route. The next upper face
            // can already be predicted clear when the player enters column 16.
            // Freeze that observation before waiting for the borrowed tools.
            var ahead = new BlockPos(9, -51, -1);
            boolean upperIssued = ctx.computeOnClient(mc -> {
                checkFastCheckpoint(mc, 34);
                check(mc.level.getBlockState(ahead).is(Blocks.STONE), "Mined through the checkpoint");
                return mc.level.getBlockState(ahead.above()).isAir();
            });
            int expectedCuts = upperIssued ? 35 : 34;
            ctx.waitTicks(6); // Let the server process return swaps issued on the completion tick.
            ctx.runOnClient(mc -> {
                check(mc.player.getInventory().getItem(9).is(Items.DIAMOND_SHOVEL)
                        && mc.player.getInventory().getItem(10).is(Items.DIAMOND_PICKAXE), "Client did not return tools");
                check(mc.player.input == input && mc.player.getInventory().getSelectedSlot() == 0, "Input or slot leak");
                check(mc.player.blockPosition().equals(new BlockPos(8,-51,-1)), "Wrong level destination");
                check(bot.breaks() == expectedCuts, "Expected " + expectedCuts + " confirmed cuts, got " + bot.breaks());
                bot.cancel();
            });
            server.runOnServer(mc -> {
                var inv = mc.getPlayerList().getPlayers().getFirst().getInventory();
                check(inv.getItem(9).is(Items.DIAMOND_SHOVEL) && inv.getItem(9).getDamageValue() == 3,
                        "Inventory shovel not restored after gravel, dirt and clay");
                check(inv.getItem(10).is(Items.DIAMOND_PICKAXE) && inv.getItem(10).getDamageValue() == expectedCuts - 3,
                        "Failed to prefer and restore the faster enchanted pick");
                check(inv.getItem(2).is(Items.NETHERITE_PICKAXE) && inv.getItem(2).getDamageValue() == 0,
                        "Used slower hotbar pick");
                for (int x=-7; x<=8; x++) {
                    var at = new BlockPos(x,-51,-1);
                    check(mc.overworld().getBlockState(at).isAir() && mc.overworld().getBlockState(at.above()).isAir()
                            && mc.overworld().getBlockState(at.below()).is(Blocks.STONE), "Bad cut at " + at);
                }
                check(mc.overworld().getBlockState(ahead).is(Blocks.STONE)
                        && mc.overworld().getBlockState(ahead.above()).is(upperIssued ? Blocks.AIR : Blocks.STONE)
                        && mc.overworld().getBlockState(ahead.east().above()).is(Blocks.STONE), "Extra block broken");
            });
            automaticRoute(ctx, server);
            server.runCommand("clear @a");
            server.runCommand("fill 10 -43 -1 10 -42 -1 minecraft:air");
            server.runCommand("tp @a 10.5 -43 -0.5 -90 0");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            server.runCommand("effect give @a minecraft:haste infinite 4 true");
            server.runCommand("setblock 14 -49 -3 minecraft:chest");
            server.runCommand("setblock 13 -49 -3 minecraft:hopper");
            ctx.waitTicks(6);
            ctx.runOnClient(mc -> {
                mc.player.setYRot(-90);
                bot.toggle(mc);
            });
            await(ctx, Status.FOUND, 400);
            // A find can arrive during the one-block drop. Wait for vanilla gravity to settle.
            ctx.waitFor(mc -> mc.player.onGround());
            ctx.waitTicks(3);
            ctx.runOnClient(mc -> mc.gui.getChat().clearMessages(false));
            ctx.waitTick();
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-found").withSize(1280,800));
            ctx.runOnClient(mc -> {
                check(bot.hit().label().contains("Player build") && mc.player.input == input, "No player build stop");
                check(mc.player.getBlockY() < -43 && mc.player.getBlockY() > -51, "Did not stop during descent");
                check(bot.downwardStepsLeft() == mc.player.getBlockY() + 51, "HUD did not count the landed step");
                bot.resume(mc);
            });
            reach(ctx, 20, 1000);
            ctx.runOnClient(mc -> {
                check(mc.player.blockPosition().equals(new BlockPos(30,-51,-1)), "Wrong shaft exit or level distance");
                checkFastCheckpoint(mc, 48);
                bot.cancel();
            });
            server.runOnServer(mc -> {
                for (int i=1; i<=8; i++) {
                    var at = new BlockPos(10,-43-i,-1);
                    check(mc.overworld().getBlockState(at).isAir(), "Shaft not cleared " + at);
                    if (i <= 6) check(mc.overworld().getBlockState(at.east()).is(Blocks.STONE), "Dug a stair " + at);
                }
                check(mc.overworld().getBlockState(new BlockPos(14,-49,-3)).is(Blocks.CHEST), "Damaged find");
            });
            server.runCommand("setblock 35 -51 0 minecraft:spawner");
            server.runCommand("setblock 35 -50 0 minecraft:hopper");
            ctx.waitTicks(6);
            ctx.runOnClient(mc -> { mc.player.setYRot(-90); bot.start(mc); });
            await(ctx, Status.FOUND, 30);
            ctx.runOnClient(mc -> {
                check(bot.breaks() == 0 && bot.hit().label().equals("Spawner farm"), "Did not spot farm before swinging");
                bot.cancel();
            });
            server.runCommand("setblock 35 -51 0 minecraft:stone");
            server.runCommand("setblock 35 -50 0 minecraft:stone");
            // The preceding fast run can clear the upper face of column
            // 31 before arrival at 30. Restore the gravel's support block.
            server.runCommand("setblock 31 -50 -1 minecraft:stone");
            // Leave a single exit so these hazards cannot be routed around.
            server.runCommand("fill 31 -51 -42 31 -51 40 minecraft:bedrock");
            server.runCommand("setblock 31 -51 -1 minecraft:chest");
            assertWait(ctx, "Protected");
            server.runCommand("setblock 31 -51 -1 minecraft:stone");
            server.runCommand("setblock 31 -52 -1 minecraft:air");
            ctx.runOnClient(mc -> bot.settings().avoidCaves = false);
            assertWait(ctx, "Unsafe floor");
            server.runCommand("setblock 31 -52 -1 minecraft:stone");
            server.runCommand("setblock 31 -49 -1 minecraft:gravel");
            assertWait(ctx, "Unstable");
            server.runCommand("setblock 31 -49 -1 minecraft:stone");
            server.runCommand("setblock 31 -51 0 minecraft:lava");
            assertWait(ctx, "Fluid");
            server.runCommand("setblock 31 -51 0 minecraft:water");
            assertWait(ctx, "Fluid");
            server.runCommand("setblock 31 -51 0 minecraft:bedrock");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:damage=2028]");
            assertWait(ctx, "suitable tool");
            server.runCommand("fill 31 -51 -42 31 -51 40 minecraft:stone");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            server.runCommand("setblock 31 -52 -1 minecraft:air");
            ctx.waitTicks(5);
            ctx.runOnClient(mc -> {
                bot.settings().avoidCaves = true;
                mc.player.setYRot(-90);
                bot.start(mc);
            });
            reach(ctx, 4, 320);
            ctx.runOnClient(mc -> {
                check(mc.player.blockPosition().equals(new BlockPos(34,-51,-1)), "Did not rejoin route");
                checkFastCheckpoint(mc, 12);
                bot.cancel();
                bot.settings().avoidCaves = true;
                mc.player.setYRot(-90);
                bot.start(mc);
                mc.player.setXRot(45);
                mc.options.keyLeft.setDown(true);
            });
            ctx.waitTicks(4);
            ctx.runOnClient(mc -> {
                mc.options.keyLeft.setDown(false);
                check(bot.running() && mc.player.input != input && bot.heading().equals("EAST"), "Lost automatic steering");
                mc.setScreen(new InventoryScreen(mc.player));
            });
            await(ctx, Status.WAITING, 10);
            ctx.runOnClient(mc -> {
                check(bot.running() && mc.player.input == input && bot.reason().contains("Menu"), "Menu did not release control");
                mc.setScreen(null);
            });
            await(ctx, Status.RUNNING, 20);
            ctx.runOnClient(mc -> {
                check(mc.player.input != input, "Menu did not automatically return control");
                bot.cancel();
                mc.player.setYRot(-90);
                bot.settings().radius = 16;
                bot.settings().actionDelay = 0;
                bot.settings().breakInterval = new BasehunterSettings().breakInterval;
            });
            ctx.waitTicks(4);
            ctx.getInput().pressKey(open);
            ctx.waitForScreen(DonutScreen.class);
            GuiTestInput.click(ctx, "tab3");
            int module = ModuleKeybinds.BASEHUNTER;
            GuiTestInput.click(ctx, "module" + module);
            for (var y : new int[]{-20, 10, -51}) {
                GuiTestInput.click(ctx, "m" + module + ".depth" + y);
                ctx.runOnClient(mc -> check(bot.settings().targetY == y && bot.targetY() == y, "Wrong depth " + y));
            }
            GuiTestInput.click(ctx, "m" + module + ".threshold");
            ctx.runOnClient(mc -> check(bot.settings().threshold == BasehunterSettings.Threshold.STRONG
                    && bot.settings().targetY == -51, "Inspector did not change search options"));
            GuiTestInput.click(ctx, "m" + module + ".varyRoutes");
            GuiTestInput.click(ctx, "m" + module + ".varyPace");
            GuiTestInput.reveal(ctx, "m" + module + ".redstoneCheck");
            GuiTestInput.reveal(ctx, "m" + module + ".breakInterval");
            ctx.runOnClient(mc -> check(bot.settings().varyPace && bot.settings().varyRoutes,
                    "Inspector did not enable movement and route variation"));
            ctx.waitTicks(5);
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-pacing").withSize(1280,800));
            GuiTestInput.reveal(ctx, "detailEnable");
            ctx.waitTicks(6);
            ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-settings").withSize(1280,800));
            GuiTestInput.clickOpeningScreen(ctx, "detailEnable");
            ctx.waitForScreen(null);
            ctx.waitTicks(3);
            ctx.runOnClient(mc -> {
                check(bot.running(), "GUI did not start job " + bot.reason());
                FreecamController.getInstance().setEnabled(true);
                check(bot.status() == Status.WAITING, "Freecam did not release tunnel control");
                FreecamController.getInstance().setEnabled(false);
                check(mc.player.input == input, "Freecam restored stale tunnel steering");
                bot.cancel();
                bot.start(mc);
                mc.setWindowActive(false);
                bot.guard(mc);
                mc.setWindowActive(true);
                check(bot.status() == Status.WAITING && mc.player.input == input, "Focus loss did not release control");
                bot.cancel();
            });
            ctx.runOnClient(mc -> { bot.start(mc); check(bot.running(), "Could not restart before disconnect"); });
        } finally {
            ctx.runOnClient(mc -> {
                check(bot.status() == Status.WAITING && !bot.controlling() && !bot.holdingAttack(),
                        "Disconnect retained control");
                bot.cancel();
                bot.settings().radius = 16;
                bot.settings().actionDelay = 0;
                bot.settings().avoidCaves = true;
                bot.settings().threshold = BasehunterSettings.Threshold.LIKELY;
                bot.settings().targetY = BasehunterSettings.DEFAULT_Y;
            });
        }
    }

    /** A single shortcut press must handle a shaft air gap, a missing tunnel floor and tool exhaustion on its own. */
    private void automaticRoute(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("clear @a");
        for (int i=0; i<9; i++) server.runCommand("item replace entity @a hotbar." + i + " with minecraft:bread 2");
        server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:damage=2022]");
        server.runCommand("item replace entity @a inventory.0 with minecraft:diamond_pickaxe");
        server.runCommand("fill -8 -48 5 -8 -47 5 minecraft:air");
        server.runCommand("setblock -8 -50 5 minecraft:air");
        server.runCommand("setblock -7 -52 5 minecraft:air");
        server.runCommand("tp @a -7.5 -48 5.5 -90 0");
        ctx.waitTicks(10);
        KeyMapping shortcut = ctx.computeOnClient(mc -> ModuleKeybinds.mapping(ModuleKeybinds.BASEHUNTER));
        String original = ctx.computeOnClient(mc -> shortcut.saveString());
        try {
            ctx.runOnClient(mc -> {
                shortcut.setKey(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F8));
                KeyMapping.resetMapping();
            });
            ctx.getInput().pressKey(shortcut);
            ctx.waitTicks(2);
            // At two forward blocks the detour is still one cell to the side.
            // Check the next forward move after returning to the original line.
            reach(ctx, 3, 800);
            ctx.waitTicks(6);
            ctx.runOnClient(mc -> {
                check(mc.player.blockPosition().equals(new BlockPos(-5,-51,5)),
                        "Shortcut route missed the endpoint " + mc.player.blockPosition() + " cuts=" + bot.breaks());
                check(bot.breaks() == 12, "Wrong cut count after shaft gap and floor detour " + bot.breaks());
                bot.cancel();
            });
            server.runOnServer(mc -> {
                var inv = mc.getPlayerList().getPlayers().getFirst().getInventory();
                check(inv.getItem(2).getDamageValue() == 2023, "Missed pickaxe reserve");
                check(inv.getItem(9).is(Items.DIAMOND_PICKAXE) && inv.getItem(9).getDamageValue() == 11,
                        "Failed to fetch and return a replacement pickaxe with a full hotbar");
                check(inv.getItem(0).is(Items.BREAD) && inv.getItem(0).getCount() == 2, "Displaced stack lost");
                check(mc.overworld().getBlockState(new BlockPos(-7,-51,5)).is(Blocks.STONE), "Mined over the hole");
            });
        } finally {
            ctx.runOnClient(mc -> {
                shortcut.setKey(InputConstants.getKey(original));
                KeyMapping.resetMapping();
            });
        }
    }

    private void checkFastCheckpoint(net.minecraft.client.Minecraft mc, int completed) {
        var ahead = mc.player.blockPosition().east();
        int issued = completed + (mc.level.getBlockState(ahead.above()).isAir() ? 1 : 0)
                + (mc.level.getBlockState(ahead).isAir() ? 1 : 0);
        check(bot.breaks() >= completed && bot.breaks() <= issued && issued - bot.breaks() <= 1,
                "Wrong number of confirmed cuts " + bot.breaks() + " of " + issued);
    }

    private void reach(ClientGameTestContext ctx, int blocks, int maxTicks) {
        reach(ctx, blocks, maxTicks, () -> {});
    }

    private void reach(ClientGameTestContext ctx, int blocks, int maxTicks, Runnable sample) {
        for (int i=0; i<maxTicks && ctx.computeOnClient(mc -> bot.running() && bot.progress() < blocks); i++) {
            sample.run();
            ctx.waitTick();
        }
        ctx.runOnClient(mc -> {
            check(bot.running() && bot.progress() == blocks, "Stopped before checkpoint " + blocks + " " + bot.reason());
            bot.yieldControl("Test checkpoint");
        });
    }

    private void assertWait(ClientGameTestContext ctx, String message) {
        ctx.waitTicks(5);
        ctx.runOnClient(mc -> { mc.player.setYRot(-90); bot.start(mc); });
        await(ctx, Status.WAITING, 140);
        ctx.runOnClient(mc -> {
            check(bot.running() && !bot.holdingAttack() && bot.reason().contains(message) && bot.breaks() == 0,
                    "Unexpected retry state " + bot.reason());
            bot.cancel();
        });
    }

    private void await(ClientGameTestContext ctx, Status state, int maxTicks) {
        for (int i=0; i<maxTicks && ctx.computeOnClient(mc -> bot.status() != state); i++) ctx.waitTick();
        ctx.runOnClient(mc -> {
            String report = "Basehunter " + bot.status() + " " + bot.reason() + " " + mc.player.position()
                    + " cuts=" + bot.breaks() + " progress=" + bot.progress();
            System.out.println(report);
            check(bot.status() == state, "Expected " + state + " " + report);
        });
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
