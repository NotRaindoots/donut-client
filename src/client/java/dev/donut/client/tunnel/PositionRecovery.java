package dev.donut.client.tunnel;

import net.minecraft.world.phys.Vec3;

/** Compare real pre/post packet positions, including the cumulative displacement of a burst. */
final class PositionRecovery {
    enum State { WAIT, READY, UNSAFE }
    private Vec3 origin;
    private int elapsed, stable;

    boolean active() { return origin != null; }

    void clear() {
        origin = null;
        elapsed = stable = 0;
    }

    boolean begin(Vec3 before, Vec3 after) {
        if (!active()) origin = before;
        stable = 0;
        return before != null && minor(before, after) && minor(origin, after);
    }

    private static boolean minor(Vec3 from, Vec3 to) {
        return Math.abs(to.y - from.y) <= 1.01 && from.distanceToSqr(to) <= 1.5 * 1.5;
    }

    State settle(Vec3 at, boolean grounded, double speedSquared) {
        if (++elapsed > 40 || !minor(origin, at)) return State.UNSAFE;
        stable = grounded && speedSquared < .04 * .04 ? stable + 1 : 0;
        return stable >= 2 ? State.READY : State.WAIT;
    }
}
