package dev.donut.client.gametest;

import dev.donut.client.tunnel.BasehunterController;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/** Isolate benchmarks that assert exact cut ticks, view angles or survey corners. */
final class FixedTunnelSettings implements AutoCloseable {
    private final ClientGameTestContext ctx;
    private final boolean routes, pace, exits;
    private final int interval;

    FixedTunnelSettings(ClientGameTestContext ctx) {
        this.ctx = ctx;
        var settings = ctx.computeOnClient(mc -> BasehunterController.get().settings());
        routes = settings.varyRoutes;
        pace = settings.varyPace;
        exits = settings.chunkExits;
        interval = settings.breakInterval;
        apply(false, false, false, 0);
    }

    private void apply(boolean routes, boolean pace, boolean exits, int interval) {
        ctx.runOnClient(mc -> {
            var settings = BasehunterController.get().settings();
            settings.varyRoutes = routes;
            settings.varyPace = pace;
            settings.chunkExits = exits;
            settings.breakInterval = interval;
        });
    }

    @Override public void close() { apply(routes, pace, exits, interval); }
}
