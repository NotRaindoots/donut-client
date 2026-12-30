package dev.donut.client.tunnel;

import dev.donut.client.mixin.BuilderClientLevelAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Build the entrance one cell ahead. Vanilla collision supplies the crawling pose.
 * Only recover our own confirmed trapdoor, after moving under the permanent roof. */
final class CrawlEntry {
    enum Phase {
        CLEAR("Clearing crawlspace"), PLACE("Placing trapdoor"), OPEN("Opening trapdoor"),
        ENTER("Entering doorway"), CLOSE("Closing trapdoor"), DUCK("Waiting for crawl pose"),
        ADVANCE("Crawling under roof"), RECOVER("Recovering trapdoor"), COLLECT("Picking up trapdoor"),
        DONE("Crawlspace ready");
        final String label;
        Phase(String label) { this.label = label; }
    }

    final BlockPos origin, doorway, door, inside;
    private final Direction heading;
    private final TunnelPlanner.Step tunnel;
    private final Block block;
    private final int count;
    private int sequence = -1, ticks;
    private boolean confirmed;
    private Phase phase = Phase.CLEAR;
    private BlockPos cut;

    private CrawlEntry(LocalPlayer p, TunnelPlanner.Step entrance, Direction heading, Block block) {
        this.heading = heading;
        this.block = block;
        count = p.getInventory().countItem(block.asItem());
        origin = entrance.from();
        doorway = entrance.to();
        door = doorway.above();
        inside = doorway.relative(heading);
        tunnel = new TunnelPlanner.Step(doorway, inside, true);
    }

    static CrawlEntry prepare(Minecraft mc, TunnelPlanner.Step entrance, Direction heading) {
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            var stack = mc.player.getInventory().getItem(i);
            if (!stack.is(ItemTags.TRAPDOORS) || stack.is(Items.IRON_TRAPDOOR)
                    || !(stack.getItem() instanceof BlockItem item) || !(item.getBlock() instanceof TrapDoorBlock)) continue;
            var entry = new CrawlEntry(mc.player, entrance, heading, item.getBlock());
            if (!SafetyChecks.roof(mc.level, entry.inside.above()) || SafetyChecks.inspect(mc.level, entry.tunnel) != null
                    || mc.level.hasNeighborSignal(entry.door)) return null;
            return entry;
        }
        return null;
    }

    boolean contains(BlockPos pos) { return pos.equals(origin) || pos.equals(doorway) || pos.equals(inside); }
    boolean unplaced() { return phase == Phase.CLEAR || phase == Phase.PLACE && sequence < 0; }

    /** Re-enter the movement phase if a small correction displaced us. Never repeat a pending click. */
    boolean reconcile(BlockPos at) {
        if (!contains(at)) return false;
        if (sequence >= 0) return true;
        if (phase == Phase.CLOSE) advance(Phase.ENTER);
        if (phase == Phase.RECOVER && at.equals(doorway)) advance(Phase.ADVANCE);
        return switch (phase) {
            case DUCK, ADVANCE, RECOVER -> !at.equals(origin);
            case COLLECT -> !at.equals(origin);
            case DONE -> at.equals(inside);
            default -> true;
        };
    }
    boolean done() { return phase == Phase.DONE; }
    String label() { return phase.label; }
    BlockPos cut() { return cut; }
    void acknowledged(int id) { if (sequence >= 0 && id >= sequence) confirmed = true; }

    private void advance(Phase next) {
        phase = next;
        ticks = 0;
        sequence = -1;
        confirmed = false;
    }

    private boolean matches(Minecraft mc, boolean open) {
        var s = mc.level.getBlockState(door);
        return s.is(block) && s.getValue(TrapDoorBlock.OPEN) == open
                && s.getValue(TrapDoorBlock.HALF) == Half.BOTTOM
                && s.getValue(TrapDoorBlock.FACING) == heading.getOpposite()
                && !s.getValue(TrapDoorBlock.POWERED) && s.getFluidState().isEmpty();
    }

    String risk(Minecraft mc) {
        var level = mc.level;
        if (!SafetyChecks.roof(level, inside.above())) return "Crawl roof changed";
        var floor = SafetyChecks.floor(level, doorway.below());
        if (floor != null) return floor.message();
        var issue = SafetyChecks.inspect(level, tunnel);
        if (issue != null) return issue.message();
        if (!level.getBlockState(doorway).isAir()
                || (phase != Phase.CLEAR && !level.getBlockState(inside).isAir())
                || level.hasNeighborSignal(door)) return "Crawl entrance changed.";
        if ((phase == Phase.ENTER && !matches(mc, true)) ||
                ((phase == Phase.DUCK || phase == Phase.ADVANCE) && !matches(mc, false)))
            return "Trapdoor changed during entry.";
        return null;
    }

    /** Each interaction waits for the server sequence before the following movement or click. */
    String tick(Minecraft mc, StepDriver driver, int reserve) {
        cut = null;
        var p = mc.player;
        String risk = risk(mc);
        if (risk != null) return risk;
        if (++ticks > 120 && phase != Phase.CLEAR && phase != Phase.RECOVER)
            return "Crawl entry timed out while " + phase.label.toLowerCase(java.util.Locale.ROOT) + ".";
        if (sequence >= 0) {
            if (!confirmed) return null;
            if (!matches(mc, phase == Phase.OPEN)) return "Trapdoor interaction rejected.";
            advance(switch (phase) {
                case PLACE -> Phase.OPEN;
                case OPEN -> Phase.ENTER;
                case CLOSE -> Phase.DUCK;
                default -> throw new IllegalStateException("No interaction in " + phase);
            });
            return null;
        }

        switch (phase) {
            case CLEAR -> {
                if (!mc.level.getBlockState(door).isAir()) return "Crawl entrance occupied.";
                if (mc.level.getBlockState(inside).isAir()) advance(Phase.PLACE);
                else cut = inside;
            }
            case PLACE, OPEN, CLOSE -> {
                boolean placing = phase == Phase.PLACE;
                if (placing) {
                    if (!mc.level.getBlockState(door).isAir()) return "Crawl entrance occupied.";
                    // Momentum through the last cut can leave the player's
                    // hitbox in the doorway. Make room before placing the door.
                    if (!driver.centerInCell(origin, .14)) return null;
                    if (!p.getMainHandItem().is(block.asItem())) {
                        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
                            if (!p.getInventory().getItem(i).is(block.asItem())) continue;
                            int slot = driver.tools.equip(mc, i, reserve);
                            if (slot < 0) return "Cannot equip trapdoor.";
                            driver.select(slot);
                            return null;
                        }
                        return "Trapdoor unavailable.";
                    }
                } else if (!matches(mc, phase == Phase.CLOSE)) return "Trapdoor changed.";
                BlockPos target = placing ? inside.above() : door;
                Vec3 aim = Vec3.atBottomCenterOf(target).add(0, placing ? .25 : .08, 0);
                if (placing) aim = aim.relative(heading, -.499);
                if (phase == Phase.CLOSE) aim = Vec3.atCenterOf(door).relative(heading, .41);
                var hit = driver.aimAt(target, aim);
                if (hit == null) return null;
                if (placing && (hit.getDirection() != heading.getOpposite()
                        || hit.getLocation().y - door.getY() >= .5)) {
                    // Aim at the lower half of the exposed face, not the center of its block.
                    return "Invalid trapdoor mounting face.";
                }
                var prediction = ((BuilderClientLevelAccessor) mc.level).donut$predictionHandler();
                int before = prediction.currentSequence();
                var result = mc.gameMode.useItemOn(p, InteractionHand.MAIN_HAND, hit);
                if (!result.consumesAction() || prediction.currentSequence() <= before)
                    return "Could not use trapdoor.";
                sequence = prediction.currentSequence();
                p.swing(InteractionHand.MAIN_HAND);
            }
            case ENTER, ADVANCE -> {
                boolean entering = phase == Phase.ENTER;
                if (!entering && !p.hasPose(Pose.SWIMMING)) return "Crawl pose lost.";
                var target = entering ? doorway : inside;
                var box = new AABB(target).deflate(.02);
                if (!mc.level.getEntities(p, box, e -> e.isPickable()).isEmpty()) return "Crawl entrance obstructed.";
                if (driver.walk(target)) advance(entering ? Phase.CLOSE : Phase.RECOVER);
            }
            case DUCK -> {
                if (p.hasPose(Pose.SWIMMING)) advance(Phase.ADVANCE);
            }
            case RECOVER -> {
                if (!p.hasPose(Pose.SWIMMING) || !p.blockPosition().equals(inside))
                    return "Crawlspace not secured.";
                if (mc.level.getBlockState(door).isAir()) advance(Phase.COLLECT);
                else if (matches(mc, false)) cut = door;
                else return "Trapdoor changed. Leaving it in place.";
            }
            case COLLECT -> {
                if (!p.hasPose(Pose.SWIMMING)) return "Crawl pose lost while retrieving trapdoor.";
                if (p.getInventory().countItem(block.asItem()) >= count || ticks >= 36) {
                    if (driver.walkTunnel(tunnel, inside)) advance(Phase.DONE);
                } else if (ticks >= 6) {
                    // Drops can bounce back into the doorway. Edge closer while keeping
                    // part of the player's hitbox under the roof, then center before routing.
                    driver.backUpForPickup(inside, heading);
                }
            }
            case DONE -> { }
        }
        return null;
    }
}
