package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import java.util.ArrayDeque;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;

/** Delay only the module's notifications in this local fixture. Vanilla still
 * receives, applies and acknowledges every packet without modification. */
public final class TunnelResponseGameTest implements FabricClientGameTest {
    private record Notice(int tick, Runnable delivery) {}
    private static final ArrayDeque<Notice> queue = new ArrayDeque<>();
    private static int tick, lag, starts, stops, early, previousStop, shortest, airborne;
    private static int lastAck, lastFinish, unconfirmed;
    private static boolean active, delivering;

    public static boolean defer(Runnable action) {
        if (!active || delivering || lag == 0) return false;
        // The next controller tick would normally consume this notification.
        queue.addLast(new Notice(tick + 1 + lag, action));
        return true;
    }

    public static void deliver() {
        if (!active) return;
        delivering = true;
        try {
            tick++;
            while (!queue.isEmpty() && queue.peekFirst().tick() <= tick) queue.removeFirst().delivery().run();
        } finally {
            delivering = false;
        }
    }

    public static void observe(Packet<?> packet) {
        if (!active || !(packet instanceof ServerboundPlayerActionPacket action)) return;
        var p = Minecraft.getInstance().player;
        switch (action.getAction()) {
            case START_DESTROY_BLOCK -> {
                starts++;
                if (lastAck < lastFinish) unconfirmed++;
                if (!p.onGround()) airborne++;
                if (previousStop >= 0) {
                    int interval = p.tickCount - previousStop;
                    shortest = Math.min(shortest, interval);
                    if (interval <= 5) early++;
                }
            }
            case STOP_DESTROY_BLOCK -> {
                previousStop = p.tickCount;
                lastFinish = action.getSequence();
                stops++;
            }
        }
    }

    public static void acknowledged(int sequence) {
        if (active) lastAck = Math.max(lastAck, sequence);
    }

    @Override public void runTest(ClientGameTestContext ctx) {
        var bot = BasehunterController.get();
        var s = ctx.computeOnClient(mc -> bot.settings());
        int radius = s.radius, depth = s.targetY, delay = s.actionDelay;
        boolean crawl = s.crawl, adaptive = s.adaptiveRouting;
        try (var fixed = new FixedTunnelSettings(ctx); var world = ctx.worldBuilder().create()) {
            var server = world.getServer();
            server.runCommand("difficulty peaceful");
            server.runCommand("gamemode survival @a");
            server.runCommand("effect give @a minecraft:saturation infinite 1 true");
            server.runCommand("fill -4 -57 -6 20 -38 19 minecraft:stone");
            server.runCommand("clear @a");
            server.runCommand("item replace entity @a hotbar.0 with minecraft:diamond_pickaxe[minecraft:enchantments={efficiency:5}]");
            int i = 0;
            for (int extra : new int[]{0, 2, 6}) {
                run(ctx, server, true, i * 8 - 4, extra);
                run(ctx, server, false, i * 8, extra);
                i++;
            }
        } finally {
            ctx.runOnClient(mc -> {
                active = false;
                queue.clear();
                bot.cancel();
                s.radius = radius;
                s.targetY = depth;
                s.actionDelay = delay;
                s.crawl = crawl;
                s.adaptiveRouting = adaptive;
            });
        }
    }

    private static void run(ClientGameTestContext ctx, TestServerContext server, boolean shaft, int z, int extra) {
        var bot = BasehunterController.get();
        int y = shaft ? -43 : -51;
        server.runCommand("fill 0 " + y + " " + z + " 0 " + (y + 1) + " " + z + " minecraft:air");
        server.runCommand("tp @a 0.5 " + y + " " + (z + .5) + " -90 " + (shaft ? 90 : 24));
        ctx.waitTicks(10);
        ctx.runOnClient(mc -> {
            mc.setWindowActive(true);
            var settings = bot.settings();
            settings.targetY = -51;
            settings.radius = 4;
            settings.actionDelay = 0;
            settings.crawl = settings.adaptiveRouting = false;
            tick = starts = stops = early = airborne = 0;
            lastAck = lastFinish = unconfirmed = 0;
            shortest = Integer.MAX_VALUE;
            previousStop = -1;
            lag = extra;
            active = true;
            bot.start(mc);
        });
        int ticks = 0;
        while (ticks++ < 420 && ctx.computeOnClient(mc -> bot.controlling()
                && (shaft ? bot.breaks() < 8 || !mc.player.onGround() : bot.progress() < 4))) ctx.waitTick();
        int elapsed = ticks - 1;
        ctx.runOnClient(mc -> {
            active = false;
            queue.clear();
            String result = "RESPONSE " + (shaft ? "shaft" : "forward") + " extra=" + extra
                    + " ticks=" + elapsed + " starts=" + starts + " stops=" + stops
                    + " early=" + early + " minInterval=" + shortest + " airborne=" + airborne
                    + " unconfirmed=" + unconfirmed;
            System.out.println(result);
            if (!bot.controlling() || early != 0 || unconfirmed != 0 || bot.breaks() < 8 || stops < 8 || starts < 8
                    || mc.player.getBlockY() != -51 || mc.level.getBlockState(mc.player.blockPosition().below()).isAir()
                    || shaft && (bot.breaks() != 8 || !mc.player.blockPosition().equals(new BlockPos(0, -51, z)))
                    || !shaft && bot.progress() != 4)
                throw new AssertionError(result + " " + bot.reason());
            bot.cancel();
        });
    }
}
