package dev.donut.client.tunnel;

import dev.donut.client.config.BasehunterSettings.Threshold;
import java.util.*;
import net.minecraft.core.BlockPos;

/** Score observed objects only. Each hit retains its supporting observations for dismissal. */
public final class StructureDetector {
    public enum Kind {
        STORAGE("storage"), ENDER("ender chest"), HOPPER("hopper"), MACHINE("machine"),
        REDSTONE("redstone"), SPAWNER("spawner");
        final String label;
        Kind(String label) { this.label = label; }
    }
    public record Clue(BlockPos pos, Kind kind) {}
    public record Hit(BlockPos pos, String label, String reason, Set<Clue> evidence, boolean needsRedstone) {
        public boolean covers(Set<Clue> group) {
            return evidence.containsAll(group);
        }
    }

    private StructureDetector() {}

    public static Hit detect(Collection<Clue> clues, BlockPos origin, int radius,
                             Threshold threshold, List<Hit> dismissed) {
        List<Clue> nearby = clues.stream().filter(c -> c.pos.distSqr(origin) <= radius * radius)
                .sorted(Comparator.comparingDouble((Clue c) -> c.pos.distSqr(origin)).thenComparing(Clue::pos)).toList();
        if (nearby.isEmpty()) return null;
        Map<Long, List<Clue>> bins = new HashMap<>();
        EnumSet<Kind> present = EnumSet.noneOf(Kind.class);
        for (Clue c : nearby) {
            present.add(c.kind);
            bins.computeIfAbsent(bin(c.pos), unused -> new ArrayList<>()).add(c);
        }
        boolean any = threshold == Threshold.ANY;
        boolean likely = threshold != Threshold.STRONG;
        Hit redstone = null;
        for (Clue anchor : nearby) {
            boolean eligible = switch (anchor.kind) {
                case STORAGE -> true;
                case REDSTONE -> redstone == null && (present.contains(Kind.MACHINE) || present.contains(Kind.HOPPER));
                case SPAWNER -> present.contains(Kind.HOPPER) || present.contains(Kind.ENDER);
                default -> false;
            };
            if (!eligible) continue;
            var group = new HashSet<Clue>();
            var counts = new EnumMap<Kind, Integer>(Kind.class);
            for (int x = -8; x <= 8; x += 8) for (int y = -8; y <= 8; y += 8) for (int z = -8; z <= 8; z += 8) {
                for (Clue clue : bins.getOrDefault(bin(anchor.pos.offset(x, y, z)), List.of())) {
                    if (clue.pos.distSqr(anchor.pos) <= 36 && group.add(clue)) counts.merge(clue.kind, 1, Integer::sum);
                }
            }
            if (dismissed.stream().anyMatch(hit -> hit.covers(group))) continue;
            int storage = counts.getOrDefault(Kind.STORAGE, 0);
            int parts = counts.getOrDefault(Kind.REDSTONE, 0);
            boolean hopper = counts.containsKey(Kind.HOPPER);
            boolean base = storage > 0 && (counts.containsKey(Kind.ENDER)
                    || storage >= 2 && hopper && counts.containsKey(Kind.MACHINE)
                    || likely && hopper);
            boolean needsRedstone = false;
            String label;
            if (base) label = "Player build";
            else if (storage >= (any ? 2 : likely ? 3 : 4)) label = "Storage cluster";
            // Natural spawners, even beside loot chests, are not farm evidence.
            else if (anchor.kind == Kind.SPAWNER && (hopper || counts.containsKey(Kind.ENDER))
                    && (likely || counts.containsKey(Kind.MACHINE))) label = "Spawner farm";
            else if (redstone == null && likely && storage > 0 && parts >= 2) {
                label = "Player build";
                needsRedstone = true;
            } else if (redstone == null && (hopper || counts.containsKey(Kind.MACHINE))
                    && parts >= (any ? 1 : likely ? 2 : 3)) {
                label = "Redstone machinery";
                needsRedstone = true;
            } else continue;
            StringJoiner reason = new StringJoiner(", ");
            counts.forEach((kind, count) -> reason.add(count + " " + kind.label));
            Hit hit = new Hit(anchor.pos, label, reason.toString(), Set.copyOf(group), needsRedstone);
            // A nearer circuit must never delay an independent storage or farm find.
            if (!needsRedstone) return hit;
            redstone = hit;
        }
        return redstone;
    }

    private static long bin(BlockPos p) { return BlockPos.asLong(p.getX() >> 3, p.getY() >> 3, p.getZ() >> 3); }
}
