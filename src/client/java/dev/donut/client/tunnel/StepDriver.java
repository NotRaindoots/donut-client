package dev.donut.client.tunnel;

import dev.donut.client.mixin.BuilderLocalPlayerAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Temporary input owner. Let vanilla integrate movement, gravity and collisions. */
final class StepDriver extends ClientInput {
    final MiningTools tools = new MiningTools();
    private final LocalPlayer player;
    private final ClientInput original;
    private float forward, left;
    private BlockPos pacedCell;
    private int expectedClear;
    private double confirmationTicks = 2;
    private boolean surfacing;
    private int slot;
    private final int originalSlot;
    private float yaw, pitch;
    private Vec3 viewOffset = Vec3.ZERO;
    private long adjustedAt;

    StepDriver(LocalPlayer player) {
        this.player = player;
        original = player.input;
        slot = originalSlot = player.getInventory().getSelectedSlot();
        yaw = player.getYRot();
        pitch = player.getXRot();
        player.input = this;
        player.setSprinting(false);
    }

    @Override public void tick() {
        keyPresses = new Input(forward > 0, forward < 0, left > 0, left < 0, surfacing, false, false);
        float scale = 1 / Math.max(1, Mth.sqrt(forward * forward + left * left));
        moveVector = forward == 0 && left == 0 ? Vec2.ZERO : new Vec2(left * scale, forward * scale);
    }
    @Override public void makeJump() { /* No auto-jump while steering. */ }

    void hold() { forward = left = 0; surfacing = false; tick(); }
    void surface(BlockPos exit) {
        if (exit != null) aim(Vec3.atBottomCenterOf(exit).subtract(player.position()), false);
        forward = exit != null ? 1 : 0;
        left = 0;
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
        player.setSprinting(false);
    }
    void release(Minecraft mc) {
        hold();
        if (player.input == this) player.input = original;
        tools.restore(mc, player);
        if (player.getInventory().getSelectedSlot() == slot) player.getInventory().setSelectedSlot(originalSlot);
    }
    private void look(double dx, double dz, float angle) {
        yaw = player.getYRot() + Mth.wrapDegrees((float)Math.toDegrees(Math.atan2(-dx, dz)) - player.getYRot());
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
    private void faceTunnel(int dx, int dz) {
        look(dx, dz, player.hasPose(Pose.SWIMMING) ? 0 : 24);
    }

    boolean canReachAhead(BlockPos target, Direction heading) {
        faceTunnel(heading.getStepX(), heading.getStepZ());
        return pick(target) != null;
    }

    BlockHitResult aimCut(BlockPos target, boolean continuing) {
        var feet = player.blockPosition();
        int dx = target.getX() - feet.getX(), dz = target.getZ() - feet.getZ();
        int dy = target.getY() - feet.getY();
        int distance = Math.abs(dx) + Math.abs(dz);
        if ((dx == 0 || dz == 0) && distance >= 1 && distance <= 2 && (dy == 0 || dy == 1)) {
            faceTunnel(dx, dz);
            BlockHitResult hit = pick(target);
            if (hit == null && distance == 1 && dy == 0 && !player.hasPose(Pose.SWIMMING)) {
                // A correction against the wall can put the top edge just
                // outside the usual ray. Keep yaw and tilt only two degrees.
                look(dx, dz, 26);
                hit = pick(target);
            }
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
        int dx = step.to().getX() - step.from().getX();
        int dz = step.to().getZ() - step.from().getZ();
        faceTunnel(dx, dz);
        Vec3 delta = Vec3.atBottomCenterOf(destination).subtract(player.position());
        Vec3 velocity = player.getDeltaMovement();
        if (!player.onGround()) return false;
        if (player.blockPosition().equals(destination) && delta.horizontalDistance() <= .22
                && velocity.horizontalDistance() < .035) return true;
        forward = steer(delta.x * dx + delta.z * dz, velocity.x * dx + velocity.z * dz);
        left = trim(delta.x * dz - delta.z * dx, velocity.x * dz - velocity.z * dx);
        tick();
        return false;
    }

    private static int steer(double remaining, double velocity) {
        int direction = remaining < 0 ? -1 : 1;
        return Math.abs(remaining) > .13 + Math.max(0, direction * velocity) * 1.4 ? direction : 0;
    }

    /** Pace movement toward the last confirmed clear cell, even while
     * approaching it. The estimate never authorizes movement into the cut. */
    boolean advanceInCell(BlockPos cell, Direction heading, int extraDelay) {
        BlockPos here = player.blockPosition();
        if (!player.onGround() || !(here.equals(cell) || here.relative(heading).equals(cell))) return false;
        int dx = heading.getStepX(), dz = heading.getStepZ();
        Vec3 delta = Vec3.atBottomCenterOf(cell).subtract(player.position());
        double remaining = delta.x * dx + delta.z * dz;
        double sideways = delta.x * dz - delta.z * dx;
        if (Math.abs(sideways) > .26 || remaining < -.23) return false;
        boolean crawl = player.hasPose(Pose.SWIMMING);
        BlockPos next = cell.relative(heading);
        if (!cell.equals(pacedCell)) {
            pacedCell = cell;
            expectedClear = player.tickCount + cutTicks(next, extraDelay)
                    + (crawl ? 0 : cutTicks(next.above(), extraDelay));
        }
        Vec3 v = player.getDeltaMovement();
        double speed = v.x * dx + v.z * dz;
        double gap = remaining + .5 - player.getBbWidth() / 2 - .01;
        double walk = crawl ? .065 : .216;
        forward = pace(gap, speed, expectedClear - player.tickCount, walk);
        left = trim(sideways, v.x * dz - v.z * dx);
        tick();
        return true;
    }

    /** Check after the cut so an instant break can keep full speed. When
     * a block takes longer than estimated, allow for the remaining coast
     * before the ray would pass the far edge of the lower block. */
    void keepLowerInView(TunnelPlanner.Step step, Direction heading) {
        if (step.crawl() || forward <= 0 || player.level().getBlockState(step.to()).isAir()) return;
        Vec3 remaining = Vec3.atBottomCenterOf(step.from()).subtract(player.position());
        Vec3 coast = player.getDeltaMovement().scale(1 / (1 - .546));
        double room = remaining.subtract(coast).dot(Vec3.atLowerCornerOf(heading.getUnitVec3i())) + .10;
        forward = Math.min(forward, (float)Math.max(0, room / .216));
        tick();
    }

    /** Solve for steady input over the remaining ticks on a normal stone
     * floor. Recompute from measured speed every tick as traction changes.
     * Leave space to accelerate on the final tick of a slower break. */
    static float pace(double gap, double velocity, int ticks, double walk) {
        if (gap <= 0) return 0;
        int n = Math.max(1, ticks);
        double drag = .546;
        double coast = (1 - Math.pow(drag, n)) / (1 - drag);
        double distance = gap - velocity * coast;
        // Save most of one tick's acceleration for the transition into the
        // open column, without releasing forward when the gap is small.
        if (n > 1 && distance > 0) distance -= Math.min(.37 * walk, .9 * distance);
        return (float)Math.clamp(distance / ((n - drag * coast) * walk), 0, 1);
    }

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
        // Budget for normal break cooldown and confirmation. A tool swap
        // may change the estimate, but never delays the next actual action.
        int mining = progress >= 1 ? 0 : 5 + (int)Math.ceil(1 / Math.max(.01f, progress));
        return extraDelay + mining + (int)Math.round(confirmationTicks);
    }

    private static float trim(double error, double speed) {
        double coast = error - 2.2 * speed;
        return Math.abs(coast) < .055 ? 0 : (float)Math.clamp(coast * 2, -.45, .45);
    }

    /** Back toward a dropped trapdoor without looking back and forth. The
     * player's trailing edge must stay under the roof to keep the crawl pose. */
    void backUpForPickup(BlockPos inside, Direction heading) {
        int dx = heading.getStepX(), dz = heading.getStepZ();
        faceTunnel(dx, dz);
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

    boolean centerOver(BlockPos feet) {
        pitch = 90;
        player.setXRot(pitch);
        return centerInCell(feet, .18);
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
