package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings;
import java.util.random.RandomGenerator;
import net.minecraft.core.BlockPos;

/** Per-run movement and timing. Only count active work, never elapsed wall time. */
final class HuntPace {
    private final RandomGenerator random;
    private final boolean vary;
    private final int interval;
    private int workLeft, restLeft;
    private BlockPos cell;
    private int stretch;
    private float speed = 1, pitch, turnLimit = 24;
    private float targetSpeed, targetPitch;

    HuntPace(BasehunterSettings settings, RandomGenerator random) {
        this.random = random;
        vary = settings.varyPace;
        interval = settings.breakInterval * 20;
        schedule();
    }

    // Pick a style for several columns and ease towards it at cell boundaries.
    // Repeated aim checks on one block must see exactly the same view.
    void enter(BlockPos at) {
        if (!vary || at.equals(cell)) return;
        if (stretch == 0) {
            stretch = random.nextInt(2, 6);
            targetSpeed = random.nextFloat(.68f, 1f);
            targetPitch = random.nextFloat(0f, 1.3f);
            turnLimit = random.nextFloat(18f, 31f);
        }
        stretch--;
        float weight = cell == null ? 1 : .55f;
        cell = at;
        speed += (targetSpeed - speed) * weight;
        pitch += (targetPitch - pitch) * weight;
    }

    float speed() { return speed; }
    float pitch() { return pitch; }
    float turnLimit() { return vary ? turnLimit : Float.POSITIVE_INFINITY; }

    private void schedule() {
        workLeft = interval == 0 ? 0 : random.nextInt(interval / 2, interval * 3 / 2 + 1);
    }

    void worked() {
        if (workLeft > 0 && restLeft == 0) workLeft--;
    }

    boolean due() { return interval > 0 && workLeft == 0; }

    /** Only called on secure footing between actions. Returns ticks including this one. */
    int rest() {
        if (!due()) return 0;
        if (restLeft == 0)
            restLeft = random.nextInt(6) == 0 ? random.nextInt(32, 61) : random.nextInt(6, 23);
        int remaining = restLeft--;
        if (restLeft == 0) schedule();
        return remaining;
    }
}
