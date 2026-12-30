package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class CrawlGameTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext ctx) {
        var bot = BasehunterController.get();
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:night_vision infinite 0 true");
            server.runCommand("effect give @a minecraft:haste infinite 4 true");
            server.runCommand("clear @a");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            server.runCommand("item replace entity @a hotbar.3 with minecraft:diamond_axe");
            server.runCommand("item replace entity @a inventory.0 with minecraft:oak_trapdoor");
            server.runCommand("fill -6 -56 -8 35 -43 8 minecraft:stone");
            server.runCommand("fill 0 -51 0 0 -50 0 minecraft:air");
            server.runCommand("fill 8 -51 -2 11 -48 2 minecraft:air");
            server.runCommand("setblock 25 -51 0 minecraft:chest");
            server.runCommand("setblock 25 -50 0 minecraft:hopper");
            server.runCommand("tp @a 0.5 -51 0.5 -90 0");
            ctx.waitTicks(12);
            ctx.getInput().resizeWindow(1280, 800);
            ctx.waitFor(mc -> mc.player != null && mc.player.onGround());
            ctx.runOnClient(mc -> {
                mc.setWindowActive(true);
                bot.settings().radius = 4;
                bot.settings().actionDelay = 0;
                bot.settings().varyPace = bot.settings().varyRoutes = true;
                bot.settings().breakInterval = 4;
                bot.toggle(mc);
            });
            boolean shot = false, stoodInCave = false;
            for (int i=0; i<1400 && ctx.computeOnClient(mc -> bot.running()); i++) {
                if (i % 100 == 0) ctx.runOnClient(mc -> System.out.println("Crawl test " + bot.reason() + " "
                        + mc.player.position() + " " + mc.player.getPose() + " " + bot.breaks()));
                if (!stoodInCave) stoodInCave = ctx.computeOnClient(mc -> mc.player.getBlockX() == 9
                        && mc.player.getBlockZ() == 0 && mc.player.onGround() && !bot.crawling());
                if (!shot && ctx.computeOnClient(mc -> bot.progress() >= 15)) {
                    ctx.runOnClient(mc -> {
                        if (!bot.crawling()) throw new AssertionError("Failed to enter 1x1 crawlspace");
                        mc.gui.getChat().clearMessages(false);
                    });
                    ctx.takeScreenshot(TestScreenshotOptions.of("basehunter-crawl").withSize(1280,800));
                    server.runCommand("execute as @a at @s run tp @s ~ ~ ~0.06");
                    shot = true;
                }
                ctx.waitTick();
            }
            if (!stoodInCave) throw new AssertionError("Did not stand up and cross the dry cave");
            ctx.runOnClient(mc -> {
                if (bot.status() != BasehunterController.Status.FOUND || !bot.crawling() || bot.progress() < 20
                        || bot.recoveries() != 1)
                    throw new AssertionError("Crawl test " + bot.status() + " " + bot.reason() + " " + mc.player.position());
            });
            ctx.waitTicks(6);
            server.runOnServer(mc -> {
                var level = mc.overworld();
                var p = mc.getPlayerList().getPlayers().getFirst();
                if (!p.hasPose(Pose.SWIMMING)) throw new AssertionError("Lost crawl pose");
                if (p.getInventory().countItem(Items.OAK_TRAPDOOR) != 1) throw new AssertionError("Trapdoor not recovered");
                if (p.getInventory().getItem(3).getDamageValue() != 2) throw new AssertionError("Expected two trapdoor pickups");
                if (!level.getBlockState(new BlockPos(1,-50,0)).isAir()) throw new AssertionError("Door left behind");
                for (int x=2; x<=21; x++) {
                    if (x>=8 && x<=11) continue;
                    if (!level.getBlockState(new BlockPos(x,-50,0)).is(Blocks.STONE))
                        throw new AssertionError("Mined the crawlspace roof at " + x);
                }
                for (int z=-2; z<=2; z++) for (int x : new int[]{7,12})
                    if (level.getBlockState(new BlockPos(x,-51,z)).isAir() != (z == 0))
                        throw new AssertionError("Wrong cave crossing at " + x + "," + z);
                for (int x=8; x<=11; x++) for (int z : new int[]{-3,3})
                    if (!level.getBlockState(new BlockPos(x,-51,z)).is(Blocks.STONE))
                        throw new AssertionError("Opened a side of the cave");
                if (!level.getBlockState(new BlockPos(25,-51,0)).is(Blocks.CHEST))
                    throw new AssertionError("Damaged the find");
            });
            // Start higher up with a different heading. An iron trapdoor must be skipped.
            server.runCommand("clear @a");
            server.runCommand("item replace entity @a hotbar.0 with minecraft:iron_trapdoor");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:netherite_pickaxe[minecraft:enchantments={efficiency:10}]");
            server.runCommand("item replace entity @a hotbar.5 with minecraft:copper_trapdoor");
            server.runCommand("fill 30 -49 6 30 -48 6 minecraft:air");
            server.runCommand("tp @a 30.5 -49 6.5 90 0");
            ctx.waitTicks(12);
            var input = ctx.computeOnClient(mc -> mc.player.input);
            ctx.runOnClient(mc -> {
                bot.settings().varyPace = bot.settings().varyRoutes = false;
                bot.settings().breakInterval = 0;
                bot.toggle(mc);
            });
            var crawlView = new TunnelViewProbe();
            ctx.waitFor(mc -> {
                if (!bot.controlling()) throw new AssertionError("Interrupted crawl entry " + bot.reason());
                return bot.reason().equals("Picking up trapdoor");
            });
            // Reproduce a drop that bounced toward the shaft, near the limit
            // of picker reach while the player remains under the roof.
            server.runOnServer(mc -> {
                var drops = mc.overworld().getEntitiesOfClass(ItemEntity.class, new AABB(27,-51,6,31,-49,7),
                        item -> item.getItem().is(Items.COPPER_TRAPDOOR));
                if (drops.size() != 1) throw new AssertionError("Missing copper trapdoor drop");
                drops.getFirst().setPos(30.646, -51, 6.125);
                drops.getFirst().setDeltaMovement(Vec3.ZERO);
            });
            // X 24 is the sixth column west of the starting position.
            // Sample all the way to that crossing, then cancel before X 23.
            var next = new BlockPos(24, -51, 6);
            double breakGap = Double.NaN;
            for (int i=0; i<600 && ctx.computeOnClient(mc -> bot.running() && bot.progress()<6); i++) {
                if (Double.isNaN(breakGap) && ctx.computeOnClient(mc -> mc.level.getBlockState(next).isAir()))
                    breakGap = ctx.computeOnClient(mc -> mc.player.getBoundingBox().minX - (next.getX() + 1));
                if (i >= 7) ctx.runOnClient(mc -> crawlView.sample(mc.player, 90));
                ctx.waitTick();
            }
            if (!(breakGap >= 0 && breakGap < .35))
                throw new AssertionError("Wrong distance to westbound crawl face " + breakGap);
            ctx.runOnClient(mc -> {
                if (!bot.running() || bot.progress()!=6 || !bot.crawling() || mc.player.getBlockY()!=-51)
                    throw new AssertionError("Failed to enter after descent " + bot.reason() + " " + mc.player.position());
                crawlView.verify("crawl");
                if (mc.level.getBlockState(next.west()).isAir())
                    throw new AssertionError("Mined through the next face before reaching it");
                bot.toggle(mc);
                if (bot.running() || mc.player.input != input || mc.player.isShiftKeyDown())
                    throw new AssertionError("Toggle did not release control");
            });
            ctx.waitTicks(12);
            server.runOnServer(mc -> {
                var inv = mc.getPlayerList().getPlayers().getFirst().getInventory();
                if (inv.countItem(Items.COPPER_TRAPDOOR)!=1 || inv.countItem(Items.IRON_TRAPDOOR)!=1)
                    throw new AssertionError("Trapdoor inventory changed");
                if (!mc.overworld().getBlockState(next).isAir() || mc.overworld().getBlockState(next.west()).isAir()
                        || !mc.overworld().getBlockState(next.west(2)).is(Blocks.STONE)
                        || !mc.overworld().getBlockState(next.above()).is(Blocks.STONE))
                    throw new AssertionError("Mined after toggle off");
            });
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().actionDelay = 0;
                bot.settings().radius = 16;
            });
        }
    }
}
