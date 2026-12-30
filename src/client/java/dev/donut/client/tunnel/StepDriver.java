package dev.donut.client.tunnel;

import dev.donut.client.mixin.BuilderLocalPlayerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Temporary input owner. Let vanilla integrate movement, gravity and collisions. */
final class StepDriver extends ClientInput {
    final MiningTools tools = new MiningTools();
    final HuntPace timing;
    private final LocalPlayer player;
    private final ClientInput original;
    private float forward, left;
    private BlockPos pacedCell, requiredClearance;
    private int expectedClear;
    private double confirmationTicks = 2;
    private boolean surfacing, sprint, sneak, jumping;
    private int slot;
    private final int originalSlot;
    private float yaw, pitch;
    private BlockPos adjustedCut;
    private int lastTurnTick = -1;
    private Vec3 viewOffset = Vec3.ZERO;
    private long adjustedAt;

    StepDriver(LocalPlayer player, HuntPace timing) {
        this.player = player;
        this.timing = timing;
        original = player.input;
        slot = originalSlot = player.getInventory().getSelectedSlot();
        yaw = player.getYRot();
        pitch = player.getXRot();
        player.input = this;
        player.setSprinting(false);
    }

    @Override public void tick() {
        keyPresses = new Input(forward > 0, forward < 0, left > 0, left < 0, surfacing || jumping, sneak, sprint && forward > 0);
        float scale = 1 / Math.max(1, Mth.sqrt(forward * forward + left * left));
        moveVector = forward == 0 && left == 0 ? Vec2.ZERO : new Vec2(left * scale, forward * scale);
    }
    @Override public void makeJump() { /* No auto-jump while steering. */ }

    BlockPos requiredClearance() { return requiredClearance; }
    void hold() { hold(false); }
    void hold(boolean sneak) {
        forward = left = 0;
        requiredClearance = null;
        surfacing = sprint = jumping = false;
        this.sneak = sneak;
        tick();
    }
    void jumpInPlace() {
        hold();
        jumping = true;
        tick();
    }
    void surface(BlockPos exit) {
        if (exit != null) aim(Vec3.atBottomCenterOf(exit).subtract(player.position()), false);
        forward = exit != null ? 1 : 0;
        left = 0;
        requiredClearance = null;
        sprint = sneak = false;
        surfacing = true;
        tick();
    }
    void endSwim() { if (surfacing) hold(); }
    void corrected() {
        hold();
        viewOffset = Vec3.ZERO;
        steadyView();
    }

    private void steadyView() {
        // Vanilla also updates the previous angles on a reposition. Both
        // endpoints must stay on the chosen heading to avoid a one-frame turn.
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
    }

    void steady(Vec3 before) {
        steadyView();
        long now = System.nanoTime();
        Vec3 residual = before.subtract(player.position()).add(cameraOffset(now));
        viewOffset = residual.lengthSqr() <= .3 * .3 ? residual : Vec3.ZERO;
        adjustedAt = now;
    }

    /** First-person rendering only. Never move the actual player or the mining ray. */
    Vec3 cameraOffset(long now) {
        if (viewOffset == Vec3.ZERO) return Vec3.ZERO;
        double weight = 1 - (now - adjustedAt) / 150_000_000.0;
        if (weight <= 0) return viewOffset = Vec3.ZERO;
        return viewOffset.scale(weight * weight);
    }
    void select(int next) {
        player.getInventory().setSelectedSlot(next);
        slot = next;
        pacedCell = null;
    }
    void maintainControl() {
        if (player.getInventory().getSelectedSlot() != slot) select(slot);
        player.setYRot(yaw);
        player.setXRot(pitch);
        if (!sprint && player.isSprinting()) player.setSprinting(false);
    }
    void release(Minecraft mc) {
        hold();
        player.setSprinting(false);
        if (player.input == this) player.input = original;
        tools.restore(mc, player);
        if (player.getInventory().getSelectedSlot() == slot) player.getInventory().setSelectedSlot(originalSlot);
    }
    private void look(double dx, double dz, float angle) {
        rotate(yaw + Mth.wrapDegrees((float)Math.toDegrees(Math.atan2(-dx, dz)) - yaw), angle);
    }

    private void rotate(float direction, float angle) {
        yaw = direction;
        pitch = angle;
        player.setYRot(yaw);
        player.setXRot(pitch);
    }

    private void aim(Vec3 delta, boolean mining) {
        look(delta.x, delta.z, mining ? (float)-Math.toDegrees(Math.atan2(delta.y, delta.horizontalDistance())) : 10);
    }

    /** Cross the top of the lower block about 1.39 blocks ahead. This
     * exposes the next upper face before reaching the cell boundary and
     * keeps the same view for the lower block as we move forward. */
    private boolean faceTunnel(int dx, int dz, boolean continuing) {
        // Forward input follows yaw. Keep it on the tunnel axis between turns.
        float turn = Mth.wrapDegrees((float)Math.toDegrees(Math.atan2(-dx, dz)) - yaw);
        float angle = player.hasPose(Pose.SWIMMING) ? 0 : 24 + timing.pitch();
        float distance = Math.max(Math.abs(turn), Math.abs(angle - pitch));
        // Lookahead and walking can both request a turn on the same tick.
        // Hold movement until aligned, and never delay an active mining ray.
        if (!continuing && (lastTurnTick == player.tickCount || distance > timing.turnLimit())) {
            if (lastTurnTick != player.tickCount) {
                float fraction = timing.turnLimit() / distance;
                rotate(yaw + turn * fraction, pitch + (angle - pitch) * fraction);
                lastTurnTick = player.tickCount;
            }
            hold();
            return false;
        }
        rotate(yaw + turn, angle);
        return true;
    }

    boolean canReachAhead(BlockPos target, Direction heading) {
        // Let the next upper face come into view as we cross. Chasing a
        // speculative upper block would rock the camera on every column.
        if (target.getY() > player.getBlockY())
            return faceTunnel(heading.getStepX(), heading.getStepZ(), false) && pick(target) != null;
        return tunnelHit(target, heading.getStepX(), heading.getStepZ(), false) != null;
    }

    /** A moving eye can put the 24 degree ray on the wrong side of the
     * horizontal seam. Tilt to the intended face and keep that view while it hits. */
    private BlockHitResult tunnelHit(BlockPos target, int dx, int dz, boolean continuing) {
        if (target.equals(adjustedCut)) {
            var held = pick(target);
            if (held != null) return held;
        }
        adjustedCut = null;
        if (!faceTunnel(dx, dz, continuing)) return null;
        var hit = pick(target);
        if (hit != null || player.hasPose(Pose.SWIMMING)) return hit;
        boolean upper = target.getY() > player.getBlockY();
        double drop = player.getEyeY() - (upper ? target.getY() : target.getY() + 1);
        double distance = Math.abs(dx != 0 ? target.getX() + .5 - player.getX()
                : target.getZ() + .5 - player.getZ());
        // Cross the seam just inside the near edge for the upper face, or
        // before the back edge of the lower block even at wall contact.
        double seam = upper ? distance - .46 : player.getBbWidth() / 2 + .96;
        rotate(yaw, (float)Math.toDegrees(Math.atan2(drop, seam)));
        hit = pick(target);
        if (hit != null) adjustedCut = target;
        return hit;
    }

    BlockHitResult aimCut(BlockPos target, boolean continuing) {
        var feet = player.blockPosition();
        int dx = target.getX() - feet.getX(), dz = target.getZ() - feet.getZ();
        int dy = target.getY() - feet.getY();
        int distance = Math.abs(dx) + Math.abs(dz);
        if ((dx == 0 || dz == 0) && distance >= 1 && distance <= 2 && (dy == 0 || dy == 1)) {
            BlockHitResult hit = tunnelHit(target, dx, dz, continuing);
            if (!continuing && lastTurnTick == player.tickCount) return null;
            if (hit != null) return continuing || viewSent() ? hit : null;
        }
        // An irregular shape or a longer reach can require an exact aim point.
        return aimAt(target, Vec3.atCenterOf(target), continuing);
    }

    /** Wait until the server has been sent this view and vanilla can actually hit the target. */
    BlockHitResult aimAt(BlockPos pos, Vec3 point) {
        return aimAt(pos, point, false);
    }

    boolean directlyAbove(BlockPos pos) {
        return player.getBlockX() == pos.getX() && player.getBlockZ() == pos.getZ()
                && player.getBlockY() > pos.getY();
    }

    /** Use the real downward ray, including through an existing air gap. */
    BlockPos shaftTarget(int targetY) {
        pitch = 90;
        player.setXRot(pitch);
        if (player.pick(player.blockInteractionRange(), 1, false) instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = hit.getBlockPos();
            if (pos.getY() >= targetY && directlyAbove(pos)) return pos;
        }
        return null;
    }

    BlockHitResult aimAt(BlockPos pos, Vec3 point, boolean continuing) {
        if (directlyAbove(pos)) {
            // Vertical pitch has no meaningful yaw. Keep the chosen heading.
            pitch = 90;
            player.setXRot(pitch);
        } else aim(point.subtract(player.getEyePosition()), true);
        // Wait for the initial rotation once. A correction to the view shouldn't
        // cost a tick of an active break if the ray still hits that same block.
        return continuing || viewSent() ? pick(pos) : null;
    }

    private boolean viewSent() {
        var sent = (BuilderLocalPlayerAccessor) player;
        return Math.abs(Mth.wrapDegrees(sent.donut$lastSentYaw() - player.getYRot())) <= .1f
                && Math.abs(sent.donut$lastSentPitch() - player.getXRot()) <= .1f;
    }

    private BlockHitResult pick(BlockPos pos) {
        if (!(player.pick(player.blockInteractionRange(), 1, false) instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK || !pos.equals(hit.getBlockPos())) return null;
        return hit;
    }

    /** Use the movement keys to center in the passage. Looking at the center
     * every tick causes a turn just before arrival, even on a straight path. */
    boolean walkTunnel(TunnelPlanner.Step step, BlockPos destination) {
        return walkTunnel(step, destination, false);
    }

    /** Jump into an already cleared opening. Keep steering during the jump,
     * then use normal ground braking before accepting the new position. */
    boolean stepUp(TunnelPlanner.Step landing) {
        if (player.onGround() && player.blockPosition().equals(landing.to()))
            return walkTunnel(landing, landing.to());
        int dx = landing.to().getX() - landing.from().getX();
        int dz = landing.to().getZ() - landing.from().getZ();
        if (!faceTunnel(dx, dz, false)) return false;
        var delta = Vec3.atBottomCenterOf(landing.to()).subtract(player.position());
        var v = player.getDeltaMovement();
        jumping = player.onGround();
        forward = steer(delta.x * dx + delta.z * dz, v.x * dx + v.z * dz);
        left = trim(delta.x * dz - delta.z * dx, v.x * dz - v.z * dx);
        tick();
        return false;
    }

    boolean walkTunnel(TunnelPlanner.Step step, BlockPos destination, boolean straight) {
        int dx = step.to().getX() - step.from().getX();
        int dz = step.to().getZ() - step.from().getZ();
        timing.enter(destination);
        if (!faceTunnel(dx, dz, false)) return false;
        Vec3 delta = Vec3.atBottomCenterOf(destination).subtract(player.position());
        Vec3 velocity = player.getDeltaMovement();
        if (!player.onGround()) return false;
        if (player.blockPosition().equals(destination) && delta.horizontalDistance() <= .22
                && velocity.horizontalDistance() < .035) return true;
        sprint = straight && !player.isMovingSlowly();
        forward = straight ? 1 : timing.speed() * steer(delta.x * dx + delta.z * dz, velocity.x * dx + velocity.z * dz);
        left = trim(delta.x * dz - delta.z * dx, velocity.x * dz - velocity.z * dx);
        tick();
        return false;
    }

    private static int steer(double remaining, double velocity) {
        int direction = remaining < 0 ? -1 : 1;
        return Math.abs(remaining) > .13 + Math.max(0, direction * velocity) * 1.4 ? direction : 0;
    }

    enum Approach { UNAVAILABLE, CLOSING, READY }

    /** Pace movement toward the last confirmed clear cell. CLOSING means
     * keep moving but wait to start the next crawl cut. */
    Approach advanceInCell(BlockPos cell, Direction heading, int extraDelay, boolean startingCut) {
        BlockPos here = player.blockPosition();
        if (lastTurnTick == player.tickCount || !player.onGround()
                || !(here.equals(cell) || here.relative(heading).equals(cell))) return Approach.UNAVAILABLE;
        int dx = heading.getStepX(), dz = heading.getStepZ();
        Vec3 delta = Vec3.atBottomCenterOf(cell).subtract(player.position());
        double remaining = delta.x * dx + delta.z * dz;
        double sideways = delta.x * dz - delta.z * dx;
        if (Math.abs(sideways) > .26 || remaining < -.23) return Approach.UNAVAILABLE;
        boolean crawl = player.hasPose(Pose.SWIMMING);
        timing.enter(cell);
        if (crawl && startingCut && !faceTunnel(dx, dz, false)) return Approach.CLOSING;
        BlockPos next = cell.relative(heading);
        if (!cell.equals(pacedCell)) {
            pacedCell = cell;
            expectedClear = player.tickCount + cutTicks(next, extraDelay)
                    + (crawl ? 0 : cutTicks(next.above(), extraDelay));
        }
        Vec3 v = player.getDeltaMovement();
        double speed = v.x * dx + v.z * dz;
        double gap = remaining + .5 - player.getBbWidth() / 2 - .01;
        // Request sprint through vanilla input. Crawl speed follows the player's
        // actual sneaking attribute, including Swift Sneak.
        sprint = !crawl && !player.isMovingSlowly();
        double fullSpeed = sprint ? .281 : .216 * player.getAttributeValue(Attributes.SNEAKING_SPEED);
        int ticks = expectedClear - player.tickCount;
        // The first column is already clear. While crossing into it, pace for
        // the last cut, then include its acknowledgement as we approach the wall.
        // Instant cuts only have the two acknowledgement windows.
        int confirmation = (int)Math.round(confirmationTicks);
        if (!crawl && !here.equals(cell) && ticks > 2 * confirmation) ticks -= confirmation;
        if (crawl && confirmation > 1) ticks--;
        forward = pace(gap, speed, ticks, fullSpeed);
        // A confirmation can arrive between now and the next movement tick.
        // Queue the same stride for that tick only. The pre-movement guard
        // cancels it unless this particular face has actually been cleared.
        if (crawl && ticks == 0 && fullSpeed > 0 && player.level().getBlockState(next).isAir()) {
            requiredClearance = next;
            forward = (float)Math.clamp(speed / (.546 * fullSpeed), 0, 1);
        }
        left = trim(sideways, v.x * dz - v.z * dx);
        tick();
        // Fast picks used to remove the next face while we were still a
        // whole column behind it. Walk off the spare distance at full input.
        // Never interrupt a cut in progress or delay its confirmation.
        if (crawl && startingCut && closeGapFirst(gap, speed, ticks, fullSpeed)) {
            expectedClear++;
            return Approach.CLOSING;
        }
        return Approach.READY;
    }

    private static double coasting(double velocity) { return velocity / (1 - .546); }

    static boolean closeGapFirst(double gap, double velocity, int ticks, double fullSpeed) {
        // Take another full step only if the whole cut still fits afterward.
        // Rounding up here avoids tapping the brakes on every instant cut.
        return fullSpeed > 0 && gap - coasting(velocity) > (Math.max(1, ticks) + 1) * fullSpeed;
    }

    /** Use full input where possible. Spread the available approach over
     * slow cuts, reserving room for coasting if confirmation arrives late. */
    static float pace(double gap, double velocity, int ticks, double fullSpeed) {
        if (gap <= 0 || fullSpeed <= 0) return 0;
        double available = gap - coasting(velocity);
        return (float)Math.clamp(available / (Math.max(1, ticks) * fullSpeed), 0, 1);
    }

    void waitingForToolOrAim() { expectedClear++; }

    // Measure successful confirmations only. A single delayed response
    // shouldn't make the next several columns feel unnecessarily slow.
    void confirmedAfter(int ticks) {
        confirmationTicks = (confirmationTicks + Math.min(10, ticks)) / 2;
    }

    private int cutTicks(BlockPos pos, int extraDelay) {
        var level = player.level();
        var state = level.getBlockState(pos);
        if (state.isAir()) return 0;
        float progress = state.getDestroyProgress(player, level, pos);
        int confirmation = (int)Math.round(confirmationTicks);
        if (progress >= 1) return extraDelay + confirmation;
        // The first five held ticks after a slow break are vanilla cooldown.
        // The next cut needs both a free tick and confirmation of the old cut.
        return extraDelay + Math.max(6, confirmation) + (int)Math.ceil(1 / Math.max(.01f, progress));
    }

    /** Release input when momentum will carry us to center. Only correct a real offset. */
    static float trim(double error, double speed) {
        double direction = Math.signum(error);
        double remaining = Math.abs(error) - 2.2 * Math.max(0, speed * direction);
        return remaining < .055 ? 0 : (float)(direction * Math.min(.45, remaining * 2));
    }

    /** Back toward a dropped trapdoor without looking back and forth. The
     * player's trailing edge must stay under the roof to keep the crawl pose. */
    void backUpForPickup(BlockPos inside, Direction heading) {
        int dx = heading.getStepX(), dz = heading.getStepZ();
        look(dx, dz, 0);
        if (!player.onGround()) return;
        Vec3 offset = Vec3.atBottomCenterOf(inside).subtract(player.position());
        Vec3 v = player.getDeltaMovement();
        double back = offset.x * dx + offset.z * dz;
        double speed = Math.max(0, -v.x * dx - v.z * dz);
        // Account for coasting after releasing the key and leave one crawl
        // tick of margin before the hitbox clears the roof.
        double limit = .5 + player.getBbWidth() / 2 - .07;
        forward = back + speed * 2.2 < limit ? -1 : 0;
        left = 0;
        tick();
    }

    /** Line up using movement alone, keeping the current view. */
    boolean centerInCell(BlockPos feet, double tolerance) {
        Vec3 delta = Vec3.atBottomCenterOf(feet).subtract(player.position());
        Vec3 v = player.getDeltaMovement();
        if (delta.horizontalDistance() <= tolerance && v.horizontalDistance() < .025) return true;
        double dx = -Math.sin(Math.toRadians(yaw)), dz = Math.cos(Math.toRadians(yaw));
        forward = trim(delta.x * dx + delta.z * dz, v.x * dx + v.z * dz);
        left = trim(delta.x * dz - delta.z * dx, v.x * dz - v.z * dx);
        tick();
        return false;
    }

    boolean walk(BlockPos destination) {
        Vec3 target = Vec3.atBottomCenterOf(destination);
        if (player.onGround() && player.blockPosition().equals(destination)
                && target.subtract(player.position()).horizontalDistance() <= .22
                && player.getDeltaMovement().horizontalDistance() < .035) return true;
        approach(target);
        return false;
    }

    private void approach(Vec3 target) {
        Vec3 delta = target.subtract(player.position());
        double distance = delta.horizontalDistance();
        if (player.onGround() && distance > .16) {
            aim(delta, false);
            forward = distance > .13 + player.getDeltaMovement().horizontalDistance() * 1.4 ? 1 : 0;
            left = 0;
            tick();
        }
    }
}
