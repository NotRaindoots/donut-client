package dev.donut.client.tunnel;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.slf4j.LoggerFactory;

/** Local coverage and the next survey corner. A map cannot start a job or authorize a step. */
final class HuntMapStore {
    private static final int MAGIC = 0x42484d01; // BHM, format 1
    private static final int WITH_SURVEY = 0x42484d02;
    private static final int WITH_SHAPE = 0x42484d03;
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger("Donut/Basehunter");
    private final Path directory;
    private Path file;
    private final HuntMap map;
    private int saved;
    private CompletableFuture<Void> writes = CompletableFuture.completedFuture(null);

    HuntMapStore(Path directory, HuntMap map) {
        this.directory = directory;
        this.map = map;
    }

    void open(String world, int depth) {
        Path next = world == null ? null : directory.resolve(
                UUID.nameUUIDFromBytes(world.getBytes(StandardCharsets.UTF_8)) + "-y" + depth + ".map");
        if (next != null && next.equals(file)) return;
        save();
        flush();
        file = next;
        map.clear();
        if (file != null && Files.exists(file)) {
            try {
                map.restore(read(file, depth));
            } catch (IOException e) {
                LOG.warn("Cannot load Basehunter coverage from {}", file, e);
            }
        }
        saved = map.revision();
    }

    void checkpoint() {
        if (map.revision() - saved >= 128 && writes.isDone()) save();
    }

    void save() {
        if (file == null || map.revision() == saved) return;
        var snapshot = map.snapshot();
        Path destination = file;
        saved = map.revision();
        // Serialize snapshots in order so a previous write cannot undo a clear.
        writes = writes.thenRunAsync(() -> {
            try {
                write(destination, snapshot);
            } catch (IOException e) {
                LOG.warn("Cannot save Basehunter coverage to {}", destination, e);
            }
        });
    }

    void flush() { writes.join(); }

    private static HuntMap.Snapshot read(Path path, int depth) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            int format = in.readInt();
            if (format != MAGIC && format != WITH_SURVEY && format != WITH_SHAPE) throw new IOException("Unknown map format");
            int count = in.readInt();
            long bytes = 8L + 10L * count + (format == WITH_SHAPE ? 27 : format == WITH_SURVEY ? 24 : 0);
            if (count < 0 || count > HuntMap.LIMIT || Files.size(path) != bytes)
                throw new IOException("Invalid map size");
            var keys = new long[count];
            var masks = new int[count];
            for (int i = 0; i < count; i++) {
                keys[i] = in.readLong();
                masks[i] = in.readUnsignedShort();
            }
            if (format != MAGIC) {
                var last = new BlockPos(in.readInt(), depth, in.readInt());
                var end = new BlockPos(in.readInt(), depth, in.readInt());
                int number = in.readInt(), radius = in.readUnsignedShort(), facing = in.readUnsignedShort();
                int span = format == WITH_SHAPE ? in.readUnsignedShort() : GlobalSurvey.defaultSpan(radius);
                boolean clockwise = format == WITH_SHAPE && in.readBoolean();
                if (radius >= 4 && radius <= 32 && facing < 4 && number >= 0 && number < 20_000_000
                        && span >= 32 && Math.abs(span - GlobalSurvey.defaultSpan(radius)) <= radius / 2
                        && Math.abs((long)end.getX()) <= 30_000_128 && Math.abs((long)end.getZ()) <= 30_000_128) {
                    var leg = new GlobalSurvey.Leg(end, Direction.from2DDataValue(facing), number, radius, span, clockwise);
                    return new HuntMap.Snapshot(keys, masks, leg, last);
                }
            }
            return new HuntMap.Snapshot(keys, masks, null, null);
        }
    }

    private static void write(Path path, HuntMap.Snapshot data) throws IOException {
        Path dir = Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(dir, "hunt-", ".tmp");
        try {
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                var leg = data.leg();
                boolean varied = leg != null && (leg.clockwise() || leg.span() != GlobalSurvey.defaultSpan(leg.radius()));
                out.writeInt(leg == null ? MAGIC : varied ? WITH_SHAPE : WITH_SURVEY);
                out.writeInt(data.keys().length);
                for (int i = 0; i < data.keys().length; i++) {
                    out.writeLong(data.keys()[i]);
                    out.writeShort(data.masks()[i]);
                }
                if (leg != null) {
                    out.writeInt(data.last().getX());
                    out.writeInt(data.last().getZ());
                    out.writeInt(leg.end().getX());
                    out.writeInt(leg.end().getZ());
                    out.writeInt(leg.number());
                    out.writeShort(leg.radius());
                    out.writeShort(leg.heading().get2DDataValue());
                    if (varied) {
                        out.writeShort(leg.span());
                        out.writeBoolean(leg.clockwise());
                    }
                }
            }
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
