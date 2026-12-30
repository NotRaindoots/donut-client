package dev.donut.client.tunnel;

import dev.donut.client.tunnel.TunnelPlanner.Step;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** One incremental A* search. Edges are executable mining and movement steps.
 * The goal advances indefinitely with the player. All reads stay on the client thread. */
final class TunnelPathfinder {
    static final int AHEAD = 16, WIDTH = 20;
    private static final int BACKTRACK = 4;
    private record Node(BlockPos at, int forward, int side, double cost, int remaining,
                        int order, Node parent, Step step) {
        double priority() { return cost + remaining; }
    }

    private final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::priority)
            .thenComparingInt(Node::remaining).thenComparingInt(Node::order));
    private final Map<BlockPos, Double> best = new HashMap<>();
    private final TunnelPlanner route;
    private final Direction sideDirection;
    private final ToDoubleFunction<Step> miningTicks;
    private final boolean crawl;
    private final int goalForward, goalSide, walkTicks, width;
    private Node alternate;
    private int serial;
    private List<Step> result;

    TunnelPathfinder(TunnelPlanner route, BlockPos origin, boolean crawl, ToDoubleFunction<Step> miningTicks) {
        this(route, origin, crawl, miningTicks, WIDTH);
    }

    TunnelPathfinder(TunnelPlanner route, BlockPos origin, boolean crawl, ToDoubleFunction<Step> miningTicks, int width) {
        this(route, origin, crawl, miningTicks, width, null);
    }

    TunnelPathfinder(TunnelPlanner route, BlockPos origin, boolean crawl, ToDoubleFunction<Step> miningTicks,
                     int width, GlobalSurvey.Leg survey) {
        this.route = route;
        this.width = width;
        this.miningTicks = miningTicks;
        this.crawl = crawl;
        if (origin.getY() != route.targetY()) throw new IllegalArgumentException("A* requires level tunnel depth");
        walkTicks = crawl ? 16 : 8;
        sideDirection = route.heading().getClockWise();
        // A survey leg can outlive its original route after a restart. Keep
        // its planned line, and never queue cuts past the upcoming turn.
        var line = survey == null ? route.start() : survey.end();
        goalForward = survey == null ? AHEAD : Math.clamp(survey.remaining(origin), 1, AHEAD);
        int offset = (line.getX() - origin.getX()) * sideDirection.getStepX()
                + (line.getZ() - origin.getZ()) * sideDirection.getStepZ();
        goalSide = Math.clamp(offset, -width, width);
        best.put(origin, 0.0);
        open.add(new Node(origin, 0, 0, 0, estimate(0, 0), serial++, null, null));
    }

    // Manhattan distance times the cheapest legal movement. Ignoring mining is admissible.
    private int estimate(int forward, int side) {
        return (goalForward - forward + Math.abs(side - goalSide)) * walkTicks;
    }

    /** Returns null while planning, an empty path if even partial forward progress is impossible. */
    List<Step> advance(int budget, long deadline) {
        if (result != null) return result;
        while (budget-- > 0 && !open.isEmpty()) {
            var node = open.remove();
            if (node.cost > best.get(node.at)) continue; // Superseded by a cheaper route.
            if (node.remaining == 0) return finish(node);
            if (node.forward > 0 && (alternate == null || node.forward > alternate.forward
                    || node.forward == alternate.forward && node.priority() < alternate.priority())) alternate = node;

            if (node.forward < goalForward)
                visit(node, route.next(node.at, crawl), node.forward + 1, node.side);
            if (node.side > -width)
                visit(node, new Step(node.at, node.at.relative(sideDirection.getOpposite()), crawl), node.forward, node.side-1);
            if (node.side < width)
                visit(node, new Step(node.at, node.at.relative(sideDirection), crawl), node.forward, node.side+1);
            if (node.forward > -BACKTRACK)
                visit(node, new Step(node.at, node.at.relative(route.heading().getOpposite()), crawl),
                        node.forward-1, node.side);
            if (System.nanoTime() >= deadline) break;
        }
        return open.isEmpty() ? finish(alternate) : null;
    }

    private void visit(Node node, Step step, int forward, int side) {
        double old = best.getOrDefault(step.to(), Double.POSITIVE_INFINITY);
        double cost = node.cost + walkTicks
                + (forward < node.forward ? 8 : 0) + .5 * Math.abs(side - goalSide);
        if (cost >= old) return;
        double mining = miningTicks.applyAsDouble(step);
        if (!Double.isFinite(mining) || mining < 0 || cost + mining >= old) return;
        cost += mining;
        best.put(step.to(), cost);
        open.add(new Node(step.to(), forward, side, cost, estimate(forward, side), serial++, node, step));
    }

    private List<Step> finish(Node end) {
        var path = new ArrayDeque<Step>();
        for (Node n=end; n != null && n.step != null; n=n.parent) path.addFirst(n.step);
        result = List.copyOf(path);
        return result;
    }
}
