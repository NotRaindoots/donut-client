package dev.donut.client.gui;

import com.google.gson.Gson;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Logical em-space text layout. No Minecraft, GPU, screen scale or input state. */
final class MsdfLayout {
    private record Atlas(int width, int height, int distanceRange, String yOrigin) { }
    private record Bounds(float left, float top, float right, float bottom) { }
    private record Entry(int unicode, float advance, Bounds planeBounds, Bounds atlasBounds) { }
    private record Metadata(Atlas atlas, Entry[] glyphs) { }

    record Glyph(int index, float advance, float left, float top, float right, float bottom,
                 float u0, float v0, float u1, float v1) { }
    record Run(Glyph[] glyphs, float[] origins, float advance, float left, float top, float right, float bottom) {
        int width(float size) { return (int) Math.ceil(advance * size); }
    }

    private final Glyph[] lookup;
    private final short[] pairs;
    private final int count;
    private final Map<String, Run> cache = new LinkedHashMap<>(128, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Run> eldest) { return size() > 384; }
    };
    private record Paragraph(String value, float size, int maxWidth) { }
    private final Map<Paragraph, List<String>> lineCache = new LinkedHashMap<>(32, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Paragraph, List<String>> eldest) { return size() > 64; }
    };

    private static InputStream open(String file) throws IOException {
        var stream = MsdfLayout.class.getResourceAsStream("/assets/donut/textures/font/" + file);
        if (stream == null) throw new IOException("Missing font resource " + file);
        return stream;
    }

    MsdfLayout(String face) {
        try (var reader = new InputStreamReader(open(face + ".json"), StandardCharsets.UTF_8);
             var data = new DataInputStream(new GZIPInputStream(open(face + ".kern.gz")))) {
            Metadata meta = new Gson().fromJson(reader, Metadata.class);
            Atlas atlas = meta.atlas;
            int[] codepoints = Arrays.stream(meta.glyphs).mapToInt(Entry::unicode).toArray();
            if (atlas.distanceRange != 6 || !"top".equals(atlas.yOrigin) || data.readInt() != Arrays.hashCode(codepoints)) {
                throw new IOException("Mismatched MSDF resources for " + face);
            }
            count = codepoints.length;
            lookup = new Glyph[Arrays.stream(codepoints).max().orElseThrow() + 1];
            pairs = new short[count * count];
            for (int i = 0; i < count; i++) {
                Entry entry = meta.glyphs[i];
                Bounds b = entry.planeBounds, t = entry.atlasBounds;
                lookup[entry.unicode] = b == null
                        ? new Glyph(i, entry.advance, 0, 0, 0, 0, 0, 0, 0, 0)
                        : new Glyph(i, entry.advance, b.left, b.top, b.right, b.bottom,
                                t.left / atlas.width, t.top / atlas.height, t.right / atlas.width, t.bottom / atlas.height);
            }
            for (int i = 0; i < pairs.length; i++) pairs[i] = data.readShort();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    // Atlases contain BMP codepoints. Defer entire formatted, complex or missing runs to vanilla.
    private Glyph glyph(char c) {
        return c >= lookup.length || c == '§' ? null : lookup[c];
    }

    private float kern(Glyph previous, Glyph current) {
        return previous == null ? 0 : pairs[previous.index * count + current.index] / 16384f;
    }

    Run layout(String value) {
        if (value.length() <= 180) {
            Run hit = cache.get(value);
            if (hit != null) return hit;
        }
        Glyph[] glyphs = new Glyph[value.length()];
        float[] origins = new float[glyphs.length];
        float x = 0, left = 0, right = 0, top = 0, bottom = 0;
        Glyph previous = null;
        for (int i = 0; i < glyphs.length; i++) {
            Glyph current = glyph(value.charAt(i));
            if (current == null) return null;
            x += kern(previous, current);
            origins[i] = x;
            glyphs[i] = current;
            if (current.right > current.left) {
                left = Math.min(left, x + current.left);
                right = Math.max(right, x + current.right);
                top = Math.min(top, current.top);
                bottom = Math.max(bottom, current.bottom);
            }
            x += current.advance;
            previous = current;
        }
        Run result = new Run(glyphs, origins, x, left, top, right, bottom);
        if (value.length() <= 180) cache.put(value, result);
        return result;
    }

    String fit(String value, float size, int maxWidth) {
        Run run = layout(value);
        if (run == null) return null;
        if (run.width(size) <= maxWidth) return value;
        int i = 0;
        while (i < value.length() && (run.origins[i] + run.glyphs[i].advance) * size <= maxWidth) i++;
        return value.substring(0, i);
    }

    List<String> wrap(String value, float size, int maxWidth) {
        Paragraph key = new Paragraph(value, size, maxWidth);
        List<String> cached = lineCache.get(key);
        if (cached != null) return cached;
        List<String> lines = new ArrayList<>();
        for (String paragraph : value.split("\n", -1)) {
            if (paragraph.isEmpty()) lines.add("");
            int start = 0;
            while (start < paragraph.length()) {
                int end = start, space = -1;
                float width = 0;
                Glyph previous = null;
                while (end < paragraph.length()) {
                    Glyph current = glyph(paragraph.charAt(end));
                    if (current == null) return null;
                    if (paragraph.charAt(end) == ' ') space = end;
                    width += kern(previous, current);
                    width += current.advance;
                    if (end > start && width * size > maxWidth) break;
                    previous = current;
                    end++;
                }
                if (end < paragraph.length() && space > start) end = space;
                lines.add(paragraph.substring(start, end));
                start = end;
                while (start < paragraph.length() && paragraph.charAt(start) == ' ') start++;
            }
        }
        List<String> result = List.copyOf(lines);
        if (value.length() <= 512) lineCache.put(key, result);
        return result;
    }
}
