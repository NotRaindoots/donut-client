package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.tunnel.TunnelPlanner.Step;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Choose a reachable, dry exit that increases separation from nearby enemies. */
final class HostileEscape {
    private final List<Vec3> threats = new ArrayList<>();
    private int sampled = -1;
    private Direction heading;
    private boolean active;

    void scan(ClientLevel level, LocalPlayer player) {
        if (sampled == player.tickCount) return;
        sampled = player.tickCount;
        threats.clear();
        for (var e : level.getEntities(player, player.getBoundingBox().inflate(5),
                e -> e instanceof Enemy && e.isAlive() && player.hasLineOfSight(e)))
            threats.add(e.position());
    }

    boolean nearby() { return !threats.isEmpty(); }
    boolean active() { return active; }
    Direction heading() { return heading; }
    void begin() { active = true; }
    void reset() {
        active = false;
        heading = null;
        sampled = -1;
        threats.clear();
    }

    static double clearance(BlockPos at, Direction dir, List<Vec3> threats) {
        double min = Double.POSITIVE_INFINITY;
        for (var threat : threats) {
            double x = at.getX() + .5 - threat.x, z = at.getZ() + .5 - threat.z;
            double dx = dir.getStepX(), dz = dir.getStepZ();
            // Check the closest point on the whole step, including the approach.
            double along = Math.clamp(-(x * dx + z * dz), 0, 1);
            double near = Math.hypot(x + dx * along, z + dz * along);
            if (near < Math.min(2, Math.hypot(x, z)) - .001) return -1;
            min = Math.min(min, Math.hypot(x + dx, z + dz));
        }
        return min;
    }

    boolean safer(BlockPos at, Direction dir) {
        if (!nearby()) return true;
        double before = Double.POSITIVE_INFINITY;
        for (var e : threats)
            before = Math.min(before, Math.hypot(at.getX() + .5 - e.x, at.getZ() + .5 - e.z));
        return clearance(at, dir, threats) > before + .01;
    }

    Step choose(ClientLevel level, LocalPlayer player, BasehunterSettings settings, TunnelNavigation nav,
                BlockPos at, Direction forward, boolean crawl) {
        Step best = null;
        double score = -1;
        Direction selected = null;
        for (var dir : new Direction[]{forward, forward.getCounterClockWise(), forward.getClockWise(),
                forward.getOpposite()}) {
            if (!safer(at, dir)) continue;
            var option = new Step(at, at.relative(dir), crawl);
            if (nav.blocked(option.to(), player.tickCount) || SafetyChecks.inspect(level, option) != null)
                continue;
            var box = new AABB(option.to()).expandTowards(0, crawl ? 0 : .8, 0).deflate(.01);
            if (!level.getEntities(player, box, e -> e.isPickable()).isEmpty()) continue;
            int cuts = 0;
            for (var pos : option.cuts()) {
                var state = level.getBlockState(pos);
                if (!state.isAir()) {
                    if (MiningTools.bestSlot(player, state, settings.reserve) < 0) { cuts = -1; break; }
                    cuts++;
                }
            }
            if (cuts < 0) continue;
            double value = clearance(at, dir, threats) + (dir == heading ? .6 : 0) + (cuts == 0 ? .75 : 0);
            if (value > score) {
                score = value;
                best = option;
                selected = dir;
            }
        }
        heading = selected;
        return best;
    }
}
