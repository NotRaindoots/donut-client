package dev.donut.client.tunnel;

import dev.donut.client.autobuild.MaterialTracker;
import dev.donut.client.chunkfinder.SuspectObjects;
import dev.donut.client.config.BasehunterSettings;
import dev.donut.client.tunnel.StructureDetector.*;
import java.util.*;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

/** Temporary near-player section cache. Uses the same applied updates as Base Finder,
 * but has no dependency on marker filters, render limits or the camera. */
final class StructureIndex {
    private final Map<SectionPos, List<Clue>> sections = new HashMap<>();
    private final List<Hit> dismissed = new ArrayList<>();
    private BlockPos checked;
    private List<SectionPos> required = List.of();
    private int lastRadius;
    private BlockPos center;
    private int gaps;

    void clear() {
        sections.clear();
        checked = center = null;
        required = List.of();
        gaps = 0;
        dismissed.clear();
    }

    void invalidate(BlockPos p) {
        if (sections.remove(SectionPos.of(p)) != null) checked = null;
    }

    void invalidateChunk(int x, int z) {
        if (sections.keySet().removeIf(s -> s.x() == x && s.z() == z)) checked = null;
    }

    void dismiss(Hit hit) {
        dismissed.add(hit);
        checked = null;
    }

    int gaps() { return gaps; }

    /** A missing section is unknown, never empty. Yield between sections on the client thread. */
    boolean ready(ClientLevel level, BlockPos feet, int r) {
        if (!feet.equals(center) || lastRadius != r) {
            center = feet;
            lastRadius = r;
            checked = null;
            var needed = new ArrayList<SectionPos>();
            for (int x = (feet.getX()-r)>>4; x <= (feet.getX()+r)>>4; x++)
                for (int z = (feet.getZ()-r)>>4; z <= (feet.getZ()+r)>>4; z++)
                    for (int y = Math.max(level.getMinY(),feet.getY()-r)>>4; y <= Math.min(level.getMaxY(),feet.getY()+r)>>4; y++) {
                        var s = SectionPos.of(x,y,z);
                        BlockPos closest = new BlockPos(Math.clamp(feet.getX(), s.minBlockX(), s.maxBlockX()),
                                Math.clamp(feet.getY(), s.minBlockY(), s.maxBlockY()),
                                Math.clamp(feet.getZ(), s.minBlockZ(), s.maxBlockZ()));
                        if (feet.distSqr(closest) <= r*r) needed.add(s);
                    }
            needed.sort(Comparator.comparingDouble(s -> s.center().distSqr(feet)));
            required = needed;
            sections.keySet().retainAll(new HashSet<>(needed));
        }
        long deadline = System.nanoTime() + 2_000_000L;
        gaps = 0;
        for (var s : required) {
            if (!MaterialTracker.isLoaded(level, s.origin())) {
                sections.remove(s);
                checked = null;
                gaps++;
                continue;
            }
            if (sections.containsKey(s)) continue;
            if (System.nanoTime() >= deadline) { gaps++; continue; }
            var section = level.getChunk(s.x(), s.z()).getSection(level.getSectionIndexFromSectionY(s.y()));
            List<Clue> objects = new ArrayList<>();
            if (!section.hasOnlyAir() && section.maybeHas(state -> identify(state) != null)) {
                for (int x=0; x<16; x++) for (int y=0; y<16; y++) for (int z=0; z<16; z++) {
                    var kind = identify(section.getBlockState(x, y, z));
                    if (kind != null) objects.add(new Clue(s.origin().offset(x,y,z), kind));
                }
            }
            sections.put(s, objects);
            checked = null;
        }
        return gaps == 0;
    }

    Hit find(ClientLevel level, BlockPos feet, BasehunterSettings settings) {
        if (feet.equals(checked)) return null;
        dismissed.removeIf(hit -> hit.evidence().stream().anyMatch(c -> !MaterialTracker.isLoaded(level, c.pos())
                || identify(level.getBlockState(c.pos())) != c.kind()));
        var clues = new ArrayList<Clue>();
        for (var list : sections.values()) {
            for (var c : list) if (identify(level.getBlockState(c.pos())) == c.kind()) clues.add(c);
        }
        var hit = StructureDetector.detect(clues, feet, settings.radius, settings.threshold, dismissed);
        if (hit == null) checked = feet;
        return hit;
    }

    void refresh() { checked = center = null; sections.clear(); }

    private static Kind identify(BlockState s) {
        var category = SuspectObjects.category(s);
        if (category == null) return null;
        return switch (category) {
            case CONTAINERS -> s.hasProperty(ChestBlock.TYPE) && s.getValue(ChestBlock.TYPE) == ChestType.RIGHT
                    ? null : Kind.STORAGE;
            case ENDER_STORAGE -> Kind.ENDER;
            case HOPPERS -> Kind.HOPPER;
            case MACHINES -> Kind.MACHINE;
            case REDSTONE -> Kind.REDSTONE;
            case SPAWNERS -> s.is(Blocks.SPAWNER) ? Kind.SPAWNER : null;
            default -> null;
        };
    }
}
