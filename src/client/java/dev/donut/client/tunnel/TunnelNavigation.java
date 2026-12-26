package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.tunnel.TunnelPlanner.Step;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.state.BlockState;

/** Receding horizon. Carry at most six moves into execution before looking ahead again. */
final class TunnelNavigation {
    private static final int COMMIT = 6;
    private final ArrayDeque<Step> moves = new ArrayDeque<>();
    private final ArrayDeque<BlockPos> recent = new ArrayDeque<>();
    private final Map<BlockPos, Integer> blocked = new HashMap<>();
    private boolean wider;
    private TunnelPathfinder search;
    private String failure;

    void reset() {
        invalidate();
        recent.clear();
        blocked.clear();
    }

    void invalidate() {
        search = null;
        moves.clear();
        failure = null;
        wider = false;
    }

    // Don't let a temporarily blocked or rejected cut win every new A* search.
    void avoid(Step step, int now) {
        invalidate();
        if (step != null) blocked.put(step.to(), now + 200);
    }

    void arrived(BlockPos at) {
        if (recent.size() >= 48) recent.removeFirst();
        recent.addLast(at);
    }

    BlockPos dryExit(ClientLevel level, BlockPos here) {
        // Only swim back into a dry cell we actually visited, never into a new cave.
        for (var it = recent.descendingIterator(); it.hasNext();) {
            var at = it.next();
            if (at.getY() != here.getY() || here.distManhattan(at) != 1) continue;
            if (SafetyChecks.floor(level, at.below()) == null && level.getBlockState(at).isAir()
                    && level.getBlockState(at.above()).isAir()) return at;
        }
        return null;
    }

    void changed(BlockPos pos) {
        // Never restart an in-progress search for unrelated block updates. Validate its
        // result against the live world when consuming each move.
        for (Step s : moves) {
            if (Math.abs(pos.getX() - s.to().getX()) <= 2 && Math.abs(pos.getZ() - s.to().getZ()) <= 2
                    && Math.abs(pos.getY() - s.to().getY()) <= 4) {
                invalidate();
                break;
            }
        }
    }

    String failure() { return failure; }

    /** Overlap the next bounded search with mining or crossing the final
     * queued column. The controller still checks live terrain before use. */
    void planAhead(ClientLevel level, LocalPlayer player, BasehunterSettings settings,
                   TunnelPlanner route, Step current) {
        if (!moves.isEmpty() || failure != null) return;
        Step first = next(level, player, settings, route, current.to(), current.crawl());
        if (first != null) moves.addFirst(first);
    }

    boolean straightAhead(TunnelPlanner route, Step current) {
        return current.to().equals(current.from().relative(route.heading()))
                && (moves.isEmpty() || moves.peekFirst().to().equals(current.to().relative(route.heading())));
    }

    Step straightSuccessor(TunnelPlanner route, Step current) {
        Step next = moves.peekFirst();
        return next != null && next.from().equals(current.to()) && next.crawl() == current.crawl()
                && straightAhead(route, current) ? next : null;
    }

    Step takeSuccessor() { return moves.removeFirst(); }

    SafetyChecks.Obstacle risk(ClientLevel level, Step step, boolean avoidCaves) {
        // A rollback can put us one step behind our own freshly dug passage.
        return SafetyChecks.routeRisk(level, step, avoidCaves && !recent.contains(step.to()));
    }

    Step next(ClientLevel level, LocalPlayer player, BasehunterSettings settings,
              TunnelPlanner route, BlockPos at, boolean crawl) {
        if (!moves.isEmpty()) {
            Step first = moves.peekFirst();
            if (first.from().equals(at) && first.crawl() == crawl && risk(level, first, settings.avoidCaves) == null)
                return moves.removeFirst();
            invalidate();
        }
        if (search == null) {
            failure = null;
            blocked.values().removeIf(until -> until <= player.tickCount);
            var costs = new MiningCost(level, player, settings);
            search = new TunnelPathfinder(route, at, crawl, costs, TunnelPathfinder.WIDTH * (wider ? 2 : 1));
        }
        var path = search.advance(64, System.nanoTime() + 2_000_000L);
        if (path == null) return null;
        search = null;
        if (path.isEmpty()) {
            var obstacle = risk(level, route.next(at, crawl), settings.avoidCaves);
            if (!wider && (obstacle != null || !blocked.isEmpty())) {
                wider = true;
                return null;
            }
            wider = false;
            failure = obstacle != null ? obstacle.message() : !blocked.isEmpty()
                    ? "Waiting for a clear route" : "Waiting for a suitable tool";
            return null;
        }
        wider = false;
        moves.addAll(path.subList(0, Math.min(path.size(), COMMIT)));
        return moves.removeFirst();
    }

    /** Estimate ticks per edge, using the same harvest, enchantment and reserve rules
     * as the executor. A fresh cache is used for every search, never across jobs. */
    private final class MiningCost implements ToDoubleFunction<Step> {
        private final ClientLevel level;
        private final LocalPlayer player;
        private final BasehunterSettings settings;
        private final Map<BlockState, MiningTools.Choice> tools = new HashMap<>();
        private final double speedFactor;

        MiningCost(ClientLevel level, LocalPlayer player, BasehunterSettings settings) {
            this.level = level;
            this.player = player;
            this.settings = settings;
            var haste = player.getEffect(MobEffects.HASTE);
            var fatigue = player.getEffect(MobEffects.MINING_FATIGUE);
            speedFactor = (haste == null ? 1 : 1 + .2 * (haste.getAmplifier() + 1))
                    * (fatigue == null ? 1 : Math.pow(.3, Math.min(4, fatigue.getAmplifier() + 1)));
        }

        @Override public double applyAsDouble(Step step) {
            if (blocked.containsKey(step.to())) return Double.POSITIVE_INFINITY;
            if (risk(level, step, settings.avoidCaves) != null) return Double.POSITIVE_INFINITY;
            double ticks = 0;
            int slot = -1;
            for (BlockPos cut : step.cuts()) {
                var state = level.getBlockState(cut);
                if (state.isAir()) continue;
                var tool = tools.computeIfAbsent(state, s -> MiningTools.choose(player, s, settings.reserve));
                if (tool.slot() < 0) return Double.POSITIVE_INFINITY;
                double hardness = state.getDestroySpeed(level, cut);
                ticks += Math.max(1, Math.ceil(30 * hardness / (tool.speed() * speedFactor))) + settings.actionDelay;
                if (slot != tool.slot() && (slot != -1 || !Inventory.isHotbarSlot(tool.slot()))) ticks += 4;
                slot = tool.slot();
            }
            return ticks;
        }
    }
}
