package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/** Same tool and floor, with walking space, a two-high face or a crawlspace. */
public final class TunnelStrideGameTest implements FabricClientGameTest {
    private final BasehunterController bot = BasehunterController.get();

    @Override public void runTest(ClientGameTestContext ctx) {
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("effect give @a minecraft:night_vision infinite 0 true");
            server.runCommand("fill -5 -62 -9 35 -51 9 minecraft:deepslate");
            ctx.getInput().resizeWindow(1280, 720);
            shaft(ctx, server);
            run(ctx, server, "open", 0, 20);
            missedLower(ctx, server);
            run(ctx, server, "standing", 5, 10);
            run(ctx, server, "crawl", -5, 13);
            run(ctx, server, "crawl-swift", 8, 13);
            run(ctx, server, "crawl-instant", -8, 13);
        } finally {
            ctx.runOnClient(mc -> {
                bot.cancel();
                bot.settings().targetY = -51;
                bot.settings().radius = 16;
                bot.settings().avoidCaves = true;
                bot.settings().adaptiveRouting = true;
            });
        }
    }

    private void shaft(ClientGameTestContext ctx, TestServerContext server) {
        server.runCommand("clear @a");
        server.runCommand("item replace entity @a hotbar.0 with minecraft:diamond_pickaxe[minecraft:enchantments={efficiency:5}]");
        server.runCommand("fill -3 -57 -2 -3 -42 -2 minecraft:stone");
        server.runCommand("fill -3 -41 -2 -3 -40 -2 minecraft:air");
        server.runCommand("tp @a -2.5 -41 -1.5 -90 0");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            mc.setWindowActive(true);
            var s = bot.settings();
            s.radius = 4;
            s.targetY = -57;
            s.varyPace = true;
            bot.start(mc);
        });
        int samples = 0, shifted = 0, crouched = 0, lastBreak = 0, longest = 0, previous = 0;
        record Drop(boolean landing, boolean shifted, boolean crouched, int cuts) {}
        for (int i = 0; i < 400; i++) {
            var drop = ctx.computeOnClient(mc -> {
                var p = mc.player;
                if (!bot.controlling()) throw new AssertionError("Shaft interrupted " + bot.reason());
                if (bot.breaks() > 0 && (p.getXRot() != 90 || Math.abs(p.getX() + 2.5) > .001
                        || Math.abs(p.getZ() + 1.5) > .001 || p.input.keyPresses.sprint()))
                    throw new AssertionError("Unsteady descent " + p.position());
                if (Boolean.getBoolean("donut.traceStride"))
                    System.out.printf(Locale.ROOT, "DROP %d %d %.4f %b %b %b %b %s%n", p.tickCount,
                            bot.breaks(), p.getY(), p.onGround(), p.isShiftKeyDown(), p.isCrouching(), bot.holdingAttack(), bot.reason());
                return new Drop(p.getBlockY() == -57 && p.onGround(), p.isShiftKeyDown(), p.isCrouching(), bot.breaks());
            });
            if (drop.landing()) break;
            // One client tick to take control and one for vanilla to update the pose.
            if (i > 1) {
                samples++;
                if (drop.shifted()) shifted++;
                if (drop.crouched()) crouched++;
            }
            if (drop.cuts() > 0 && drop.cuts() != lastBreak) {
                lastBreak = drop.cuts();
                if (lastBreak > 1) longest = Math.max(longest, i - previous);
                previous = i;
                if (lastBreak == 8) {
                    server.runOnServer(mc -> {
                        if (!mc.getPlayerList().getPlayers().getFirst().isShiftKeyDown())
                            throw new AssertionError("The server did not see Shift during the drop");
                    });
                    screenshot(ctx, "basehunter-descent");
                }
            }
            ctx.waitTick();
        }
        System.out.printf("DROP SUMMARY ticks=%d shift=%d crouch=%d cuts=%d maxInterval=%d%n",
                samples, shifted, crouched, lastBreak, longest);
        if (lastBreak != 16 || samples < 80 || shifted != samples || crouched != samples || longest > 11)
            throw new AssertionError("Interrupted crouching descent");
        ctx.runOnClient(mc -> {
            if (!mc.player.onGround() || mc.player.getBlockY() != -57 || mc.player.isShiftKeyDown()
                    || mc.level.getBlockState(mc.player.blockPosition().below()).isAir())
                throw new AssertionError("Did not release Shift at the intact tunnel floor");
            bot.cancel();
        });
    }

    private void run(ClientGameTestContext ctx, TestServerContext server, String mode, int z, int length) {
        server.runCommand("clear @a");
        boolean crawl = mode.startsWith("crawl");
        int efficiency = mode.equals("crawl-instant") ? 10 : 5;
        server.runCommand("item replace entity @a hotbar.0 with minecraft:diamond_pickaxe[minecraft:enchantments={efficiency:" + efficiency + "}]");
        if (mode.equals("crawl-swift"))
            server.runCommand("item replace entity @a armor.legs with minecraft:diamond_leggings[minecraft:enchantments={swift_sneak:3}]");
        if (crawl) {
            server.runCommand("item replace entity @a hotbar.1 with minecraft:oak_trapdoor");
            server.runCommand("item replace entity @a hotbar.2 with minecraft:diamond_axe");
        }
        int end = mode.equals("open") ? 28 : 0;
        server.runCommand("fill 0 -57 " + z + " " + end + " -56 " + z + " minecraft:air");
        server.runCommand("tp @a 0.5 -57 " + (z + .5) + " -90 0");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            mc.setWindowActive(true);
            var s = bot.settings();
            s.radius = 4;
            s.targetY = -57;
            s.varyPace = true;
            s.avoidCaves = false;
            s.adaptiveRouting = false;
            bot.start(mc);
        });
        var stats = new Stats();
        for (int i = 0; i < 700 && ctx.computeOnClient(mc -> bot.running() && bot.progress() < length); i++) {
            ctx.runOnClient(mc -> stats.tick(mc, mode));
            ctx.waitTick();
        }
        ctx.runOnClient(mc -> {
            System.out.printf(Locale.ROOT, "STRIDE SUMMARY %s blocks=%d cuts=%d ticks=%d sprint=%d forwardOff=%d stopped=%d collisions=%d speed=%.4f max=%.4f maxChange=%.4f%n",
                    mode, bot.progress(), bot.breaks(), stats.ticks, stats.sprint, stats.off, stats.stopped, stats.collisions,
                    20 * stats.moved / stats.ticks, 20 * stats.peak, stats.maxChange);
            if (crawl) System.out.printf(Locale.ROOT, "FACE %s count=%d min=%.4f average=%.4f max=%.4f onConfirmation=%.4f%n",
                    mode, stats.faces, stats.minGap, stats.sumGap / stats.faces, stats.maxGap,
                    stats.confirmedGap / stats.confirmations);
            if (bot.progress() != length || bot.crawling() != crawl || stats.collisions != 0)
                throw new AssertionError("Incorrect route " + mode + " " + bot.reason() + " " + mc.player.position());
            if (mode.equals("open") && (bot.breaks() != 0 || stats.sprint != stats.ticks
                    || stats.moved * 20 / stats.ticks < 5.55 || stats.peak * 20 > 5.65))
                throw new AssertionError("Failed to sustain default sprint in an empty passage");
            if (stats.stopped > 0 || stats.off > 0 || stats.maxChange > .02)
                throw new AssertionError("Interrupted forward movement in " + mode);
            if (crawl && (stats.sprint != 0 || 20 * stats.moved / stats.ticks < (mode.equals("crawl-swift") ? 1.70 : 1.25)))
                throw new AssertionError("Crawl was throttled or sprinted");
            if (crawl && (stats.faces < 8 || stats.minGap < 0 || stats.maxGap > .38
                    || stats.confirmations < 8 || stats.confirmedGap / stats.confirmations > .14))
                throw new AssertionError("Broke a crawl block away from the leading edge " + stats.maxGap);
        });
        if (mode.equals("crawl")) {
            // Move a fraction of a block back across the last confirmed boundary.
            server.runCommand("tp @a 12.88 -57 -4.5 -90 0");
            for (int i = 0; i < 14; i++) {
                ctx.runOnClient(mc -> {
                    if (!bot.controlling() || bot.reason().startsWith("Position adjusted"))
                        throw new AssertionError("Stopped on a small crawl correction " + bot.reason());
                });
                ctx.waitTick();
            }
            ctx.runOnClient(mc -> {
                if (bot.recoveries() != 1 || mc.player.getX() < 13.4 || !bot.crawling())
                    throw new AssertionError("Failed to resume crawl at " + mc.player.position());
            });
            restoredFace(ctx, z);
            ctx.waitFor(mc -> mc.player.getX() >= 16.39 || !bot.controlling());
            screenshot(ctx, "basehunter-crawl-face");
        }
        ctx.runOnClient(mc -> {
            bot.cancel();
            if (mc.player.isSprinting() || mc.player.input.keyPresses.sprint())
                throw new AssertionError("Sprint leaked after cancellation");
        });
    }

    private void screenshot(ClientGameTestContext ctx, String name) {
        ctx.runOnClient(mc -> {
            mc.gui.getChat().clearMessages(false);
            mc.getToastManager().clear();
        });
        ctx.takeScreenshot(TestScreenshotOptions.of(name).withSize(1280, 720));
    }

    /** Reject the first break at the edge. Even predicted air must not
     * let the player cross the face before the retry succeeds. */
    private void restoredFace(ClientGameTestContext ctx, int z) {
        BlockPos wall = new BlockPos(16, -57, z);
        var attempts = new AtomicInteger();
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, entity) ->
                level.isClientSide() || !wall.equals(pos) || attempts.getAndIncrement() != 0);
        ctx.waitFor(mc -> {
            if (!bot.controlling() || !bot.crawling())
                throw new AssertionError("Lost the crawl after a restored block " + bot.reason());
            if (attempts.get() >= 2) return true;
            if (mc.player.getBoundingBox().maxX > wall.getX())
                throw new AssertionError("Entered a restored block " + mc.player.position());
            return false;
        });
        ctx.waitFor(mc -> mc.player.getBlockX() == wall.getX() || !bot.controlling());
        ctx.runOnClient(mc -> {
            if (attempts.get() != 2 || !bot.controlling() || !mc.level.getBlockState(wall).isAir()
                    || mc.level.getBlockState(wall.above()).isAir() || mc.level.getBlockState(wall.below()).isAir())
                throw new AssertionError("Wrong crawl retry " + attempts + " " + bot.reason());
            System.out.println("Basehunter retried the restored crawl face without entering it");
        });
    }

    private void missedLower(ClientGameTestContext ctx, TestServerContext server) {
        var lower = new BlockPos(1, -57, 2);
        server.runCommand("fill 0 -57 2 0 -56 2 air");
        server.runCommand("setblock 1 -56 2 air");
        server.runCommand("tp @a 0.69 -57 2.5 -90 24");
        // Seal the open lane so A* cannot use it to bypass the test face.
        server.runCommand("fill 0 -57 0 28 -56 0 minecraft:deepslate");
        ctx.waitTicks(12);
        ctx.runOnClient(mc -> {
            if (mc.player.pick(mc.player.blockInteractionRange(), 1, false) instanceof BlockHitResult hit
                    && hit.getBlockPos().equals(lower)) throw new AssertionError("Expected initial ray to miss");
            bot.start(mc);
        });
        ctx.waitFor(mc -> bot.holdingAttack() || !bot.controlling());
        ctx.runOnClient(mc -> {
            var p = mc.player;
            if (!bot.holdingAttack() || p.getXRot() <= 24 || p.getXRot() > 27 || p.getYRot() != -90
                    || !(p.pick(p.blockInteractionRange(), 1, false) instanceof BlockHitResult hit)
                    || hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(lower))
                throw new AssertionError("Missed lower block after adjustment " + p.position()
                        + " pitch=" + p.getXRot() + " yaw=" + p.getYRot() + " " + bot.reason());
            System.out.println("Basehunter recovered lower face at pitch " + p.getXRot());
        });
        ctx.waitFor(mc -> bot.breaks() >= 1 || !bot.controlling());
        ctx.runOnClient(mc -> {
            if (!mc.level.getBlockState(lower).isAir() || mc.level.getBlockState(lower.below()).isAir()
                    || mc.level.getBlockState(lower.east()).isAir()) throw new AssertionError("Wrong block broken");
            bot.cancel();
        });
    }

    private final class Stats {
        int ticks, sprint, off, stopped, collisions;
        int face, faces, pendingFace, lastCuts, confirmations;
        double minGap = Double.MAX_VALUE, sumGap, maxGap, confirmedGap;
        double moved, peak, previous, maxChange, last = Double.NaN;
        void tick(Minecraft mc, String mode) {
            var p = mc.player;
            double dx = p.getX() - last;
            last = p.getX();
            if (Boolean.getBoolean("donut.traceStride"))
                System.out.printf(Locale.ROOT, "STRIDE %s %d %d %d %.4f %.4f %.3f %b %.2f %s%n",
                    mode, p.tickCount, bot.progress(), bot.breaks(), last, dx, p.input.getMoveVector().y, p.isSprinting(), p.getXRot(), bot.reason());
            if (bot.progress() < 4) return;
            if (bot.crawling()) {
                if (p.getXRot() != 0 || Math.abs(Mth.wrapDegrees(p.getYRot() + 90)) > .001f || p.input.keyPresses.shift()
                        || p.input.keyPresses.left() || p.input.keyPresses.right())
                    throw new AssertionError("Drifting crawl camera or input " + p.getXRot() + " "
                            + p.getYRot() + " " + p.input.keyPresses);
                // Record the distance from the front of the hitbox to the old
                // face on the exact tick the block disappears on the client.
                var wall = p.blockPosition().east();
                while (wall.getX() < p.getBlockX() + 4 && mc.level.getBlockState(wall).isAir()) wall = wall.east();
                if (face > 0 && wall.getX() != face) {
                    double gap = face - p.getBoundingBox().maxX;
                    minGap = Math.min(minGap, gap);
                    maxGap = Math.max(maxGap, gap);
                    sumGap += gap;
                    faces++;
                    pendingFace = face;
                    if (Boolean.getBoolean("donut.traceStride"))
                        System.out.printf(Locale.ROOT, "FACE BREAK %s %d %.4f%n", mode, face, gap);
                }
                face = wall.getX();
                if (pendingFace > 0) {
                    double gap = pendingFace - p.getBoundingBox().maxX;
                    if (gap < 0) throw new AssertionError("Crossed an unconfirmed crawl face " + gap);
                    if (bot.breaks() > lastCuts) {
                        confirmedGap += gap;
                        confirmations++;
                        pendingFace = 0;
                    }
                }
                lastCuts = bot.breaks();
            }
            if (ticks > 0) maxChange = Math.max(maxChange, Math.abs(dx - previous));
            previous = dx;
            ticks++;
            if (p.isSprinting()) sprint++;
            if (!p.input.keyPresses.forward()) off++;
            if (dx < .0001) stopped++;
            if (p.horizontalCollision) collisions++;
            moved += dx;
            peak = Math.max(peak, dx);
        }
    }
}
