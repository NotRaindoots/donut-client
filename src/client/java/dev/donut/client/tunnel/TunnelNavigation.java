package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.tunnel.TunnelPlanner.Step;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.ToDoubleFunction;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.state.BlockState;

/** Queue direct moves to a chunk edge or survey corner. A* detours commit at most six moves. */
final class TunnelNavigation {
    private static final int COMMIT = 6;
    private final ArrayDeque<Step> moves = new ArrayDeque<>();
    private final ArrayDeque<BlockPos> recent = new ArrayDeque<>();
    private final Map<BlockPos, Integer> blocked = new HashMap<>();
    private final HuntMap map;
    private final ArrayDeque<Direction> candidates = new ArrayDeque<>();
    private TunnelPlanner plan;
    private GlobalSurvey.Leg preferred, survey;
    private BlockPos failedAt;
    private int holdHeading;
    private boolean starting = true, chunkTurn;
    private int routeSeed;
    private boolean bypass;
    private boolean wider;
    private TunnelPathfinder search;
    private String failure;

    TunnelNavigation(HuntMap map) { this.map = map; }

    TunnelPlanner plan() { return plan; }
    boolean bypass() { return bypass; }
    boolean chunkTurn() { return chunkTurn; }
    void turned(boolean fastExits) { holdHeading = fastExits ? 16 : 12; }
    void commit() {
        if (starting && chunkTurn) turned(true);
        starting = false;
        map.setLeg(survey);
    }

    void reset() {
        invalidate();
        recent.clear();
        blocked.clear();
        failedAt = null;
        holdHeading = 0;
        starting = true;
        routeSeed = ThreadLocalRandom.current().nextInt(1, Integer.MAX_VALUE);
    }

    void invalidate() {
        search = null;
        moves.clear();
        candidates.clear();
        plan = null;
        preferred = survey = null;
        chunkTurn = false;
        failure = null;
        wider = false;
    }

    // Don't let a temporarily blocked or rejected cut win every new A* search.
    void avoid(Step step, int now) {
        invalidate();
        if (step != null) blocked.put(step.to(), now + 200);
    }

    boolean blocked(BlockPos cell, int now) { return blocked.getOrDefault(cell, 0) > now; }

    void resumeAfterEscape(BlockPos at, Direction heading, BasehunterSettings settings) {
        invalidate();
        starting = false;
        failedAt = null;
        turned(settings.preferExits());
        map.setLeg(settings.surveying() && at.getY() == settings.targetY
                ? GlobalSurvey.Leg.first(at, heading, settings.radius, settings.varyRoutes ? routeSeed : 0) : null);
    }

    void arrived(BlockPos at) {
        if (holdHeading > 0 && !at.equals(recent.peekLast())) holdHeading--;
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
        return (plan == null || plan.heading() == route.heading())
                && (map.leg() == null || map.leg().remaining(current.to()) > 0)
                && current.to().equals(current.from().relative(route.heading()))
                && (moves.isEmpty() || moves.peekFirst().to().equals(current.to().relative(route.heading())));
    }

    Step straightSuccessor(TunnelPlanner route, Step current) {
        Step next = moves.peekFirst();
        return next != null && next.from().equals(current.to()) && next.crawl() == current.crawl()
                && straightAhead(route, current) ? next : null;
    }

    Step takeSuccessor() {
        commit();
        return moves.removeFirst();
    }

    /** Commit a straight stretch up to the next boundary. Never queue through
     * a corner, a known obstruction or the end of loaded terrain. */
    private Step directExit(ClientLevel level, LocalPlayer player, BasehunterSettings settings,
                            TunnelPlanner route, BlockPos at, boolean crawl, int seed, Direction forward) {
        var saved = map.leg();
        if (holdHeading > 0 && saved != null && saved.remaining(at) > 0 && saved.heading() == route.heading()) {
            preferred = saved;
            forward = saved.heading();
        }
        survey = preferred;
        var costs = new MiningCost(level, player, settings, at, seed);
        int length = ChunkExit.distance(at, forward);
        int limit = preferred == null ? length : Math.min(length, preferred.remaining(at));
        boolean straight = true;
        for (int i = 0; i < limit; i++) {
            var from = at.relative(forward, i);
            if (!Double.isFinite(costs.exitTicks(new Step(from, from.relative(forward), crawl)))) {
                // A short first exit can put us at another planning boundary
                // immediately. Keep its clear approach until the actual bend.
                if (holdHeading > 0 && i > 0 && forward == route.heading()) limit = i;
                else straight = false;
                break;
            }
        }
        boolean oldRoute = preferred == null && holdHeading == 0
                && map.headings(at, forward, settings.radius, false,
                pos -> level.hasChunkAt(pos) && level.getBlockState(pos).isAir()).getFirst() != forward;
        boolean newRun = starting && saved == null;
        boolean covered = holdHeading == 0 && map.enteredChunk(at.relative(forward, length));
        chunkTurn = false;
        if (newRun || oldRoute || !straight || bypass || covered) {
            Direction exit = ChunkExit.choose(map, at, forward, crawl, costs::exitTicks);
            if (exit == null) {
                if (!straight || oldRoute || bypass) return null;
            } else {
                chunkTurn = true;
                if (exit != forward) {
                    forward = exit;
                    limit = ChunkExit.distance(at, exit);
                    survey = settings.surveying() ? GlobalSurvey.Leg.first(at, exit, settings.radius, seed) : null;
                }
            }
        }
        if (limit <= 0) return null;
        plan = forward == route.heading() ? route : new TunnelPlanner(at, forward, route.targetY());
        for (int i = 0; i < limit; i++) {
            BlockPos from = at.relative(forward, i);
            moves.addLast(new Step(from, from.relative(forward), crawl));
        }
        failedAt = null;
        return moves.removeFirst();
    }

    Step next(ClientLevel level, LocalPlayer player, BasehunterSettings settings,
              TunnelPlanner route, BlockPos at, boolean crawl) {
        if (failure != null) return null;
        if (!moves.isEmpty()) {
            Step first = moves.peekFirst();
            if (first.from().equals(at) && first.crawl() == crawl && SafetyChecks.inspect(level, first) == null)
                return moves.removeFirst();
            invalidate();
        }
        if (search == null) {
            int seed = settings.varyRoutes ? routeSeed : 0;
            blocked.values().removeIf(until -> until <= player.tickCount);
            if (plan == null || !wider) {
                if (candidates.isEmpty()) {
                    bypass = at.equals(failedAt);
                    java.util.function.Predicate<BlockPos> open =
                            pos -> level.hasChunkAt(pos) && level.getBlockState(pos).isAir();
                    preferred = settings.surveying()
                            ? GlobalSurvey.propose(map, at, route.heading(), settings.radius, open, seed) : null;
                    Direction forward = preferred == null ? route.heading() : preferred.heading();
                    if (settings.preferExits()) {
                        Step direct = directExit(level, player, settings, route, at, crawl, seed, forward);
                        if (direct != null) return direct;
                        forward = preferred == null ? route.heading() : preferred.heading();
                    }
                    if (settings.adaptiveRouting && (bypass || preferred == null && holdHeading == 0))
                        candidates.addAll(map.headings(at, forward, settings.radius, bypass, open));
                    else candidates.add(forward);
                }
                var direction = candidates.removeFirst();
                survey = preferred != null && direction != preferred.heading()
                        ? GlobalSurvey.Leg.first(at, direction, settings.radius, seed) : preferred;
                plan = direction == route.heading() ? route : new TunnelPlanner(at, direction, route.targetY());
            }
            var costs = new MiningCost(level, player, settings, at, seed);
            search = new TunnelPathfinder(plan, at, crawl, costs, TunnelPathfinder.WIDTH * (wider ? 2 : 1), survey);
        }
        var path = search.advance(64, System.nanoTime() + 2_000_000L);
        if (path == null) return null;
        search = null;
        boolean alternative = preferred == null ? plan.heading() != route.heading() : survey != preferred;
        // Do not leave a working heading for a short pocket or an enclosed loop.
        if (path.isEmpty() || alternative && (plan.progress(path.getLast().to()) - plan.progress(at) < 4
                || path.stream().allMatch(s -> map.walked(s.to().getX(), s.to().getZ())))) {
            var straight = preferred == null ? route.heading() : preferred.heading();
            var obstacle = SafetyChecks.inspect(level, new Step(at, at.relative(straight), crawl));
            boolean obstruction = obstacle != null && obstacle.risk() != SafetyChecks.Risk.UNKNOWN || !blocked.isEmpty();
            if (!alternative && !wider && (obstacle != null || !blocked.isEmpty())) {
                wider = true;
                return null;
            }
            wider = false;
            if (!candidates.isEmpty() && (alternative || obstruction)) return null;
            // Allow a normal retry before abandoning a blocked heading. Missing
            // chunks or tools alone are never evidence of a dead end.
            failedAt = obstruction ? at : null;
            failure = obstacle != null ? obstacle.message() : !blocked.isEmpty()
                    ? "Waiting for a clear route" : "Waiting for a suitable tool";
            return null;
        }
        candidates.clear();
        failedAt = null;
        wider = false;
        moves.addAll(path.subList(0, Math.min(path.size(), COMMIT)));
        return moves.removeFirst();
    }

    // A small nonnegative cost varies close decisions without changing the A*
    // lower bound. A given cell must cost the same on every visit and retry.
    static double routeBias(BlockPos cell, int seed) {
        if (seed == 0) return 0;
        return (Mth.getSeed(cell.getX(), seed, cell.getZ()) & 1023L) / 1024.0;
    }

    /** Estimate ticks per edge, using the same harvest, enchantment and reserve rules
     * as the executor. A fresh cache is used for every search, never across jobs. */
    private final class MiningCost implements ToDoubleFunction<Step> {
        private final ClientLevel level;
        private final LocalPlayer player;
        private final BasehunterSettings settings;
        private final Map<BlockState, MiningTools.Choice> tools = new HashMap<>();
        private final double speedFactor;
        private final boolean freshPass;
        private final int seed;

        MiningCost(ClientLevel level, LocalPlayer player, BasehunterSettings settings, BlockPos origin, int seed) {
            this.level = level;
            this.player = player;
            this.settings = settings;
            this.seed = seed;
            freshPass = survey != null && GlobalSurvey.addsCoverage(map, origin, survey.heading(),
                    Math.min(TunnelPathfinder.AHEAD, survey.remaining(origin)), settings.radius);
            var haste = player.getEffect(MobEffects.HASTE);
            var fatigue = player.getEffect(MobEffects.MINING_FATIGUE);
            speedFactor = (haste == null ? 1 : 1 + .2 * (haste.getAmplifier() + 1))
                    * (fatigue == null ? 1 : Math.pow(.3, Math.min(4, fatigue.getAmplifier() + 1)));
        }

        @Override public double applyAsDouble(Step step) {
            return cost(step, false);
        }

        double exitTicks(Step step) { return cost(step, true); }

        private double cost(Step step, boolean exit) {
            if (blocked.containsKey(step.to())) return Double.POSITIVE_INFINITY;
            if (SafetyChecks.inspect(level, step) != null) return Double.POSITIVE_INFINITY;
            double ticks = 0;
            int slot = -1;
            for (BlockPos cut : step.cuts()) {
                var state = level.getBlockState(cut);
                if (state.isAir()) continue;
                var tool = tools.computeIfAbsent(state, s -> MiningTools.choose(player, s, settings.reserve));
                if (tool.slot() < 0) return Double.POSITIVE_INFINITY;
                double hardness = state.getDestroySpeed(level, cut);
                double work = Math.max(1, Math.ceil(30 * hardness / (tool.speed() * speedFactor)));
                if (exit) work = work == 1 ? 2 : work + 6;
                ticks += work + settings.actionDelay;
                if (slot != tool.slot() && (slot != -1 || !Inventory.isHotbarSlot(tool.slot()))) ticks += 4;
                slot = tool.slot();
            }
            // At most one extra tick per open cell. Even a full planning
            // window cannot justify a long detour solely for shelter.
            int exposure = settings.avoidCaves && ticks == 0 && SafetyChecks.chamber(level, step.to())
                    && !recent.contains(step.to()) ? 1 : 0;
            if (exit) return Math.max(step.crawl() ? 16 : 4, ticks) + exposure;
            if (survey != null) {
                // Reuse a passage for transit. On a productive pass a cheap
                // parallel tunnel can steal the route and leave a scan gap.
                if (ticks > 0 && map.interior(step.to(), settings.radius)) ticks += 24;
                if (freshPass && ticks == 0 && map.walked(step.to().getX(), step.to().getZ())
                        && !survey.onLine(step.to())) ticks += 32;
            } else if (settings.adaptiveRouting && ticks == 0 && map.walked(step.to().getX(), step.to().getZ())) ticks += 5;
            return ticks + exposure + routeBias(step.to(), seed);
        }
    }
}
