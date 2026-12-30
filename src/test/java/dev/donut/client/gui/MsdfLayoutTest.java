package dev.donut.client.gui;

import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MsdfLayoutTest {
    private static final List<String> FACES = List.of("geist-medium", "geist-semibold", "ui");

    @Test void eachFaceHasUsableAtlasAndKernedPositions() throws Exception {
        for (String face : FACES) {
            var font = new MsdfLayout(face);
            var run = font.layout("AV");
            float advance = font.layout("A").advance();
            assertTrue(run.origins()[1] < advance, face);
            assertEquals(run.origins()[1] + font.layout("V").advance(), run.advance(), .00001f);
            assertEquals(Math.ceil(run.advance() * 17.5f), run.width(17.5f));
            assertSame(run, font.layout("AV"));
            try (var input = getClass().getResourceAsStream("/assets/donut/textures/font/" + face + ".png")) {
                var image = ImageIO.read(input);
                assertNotNull(image);
                var glyph = run.glyphs()[0];
                assertTrue(glyph.u0() >= 0 && glyph.u1() <= 1 && glyph.v0() >= 0 && glyph.v1() <= 1);
                assertEquals((glyph.right() - glyph.left()) * 40, image.getWidth() * (glyph.u1() - glyph.u0()), .001);
                assertEquals((glyph.bottom() - glyph.top()) * 40, image.getHeight() * (glyph.v1() - glyph.v0()), .001);
            }
        }
    }

    @Test void fittingAndWrappingUseDrawingAdvances() {
        var font = new MsdfLayout("geist-medium");
        float scale = 13.75f;
        int w = font.layout("Basehunter").width(scale);
        assertEquals("Basehunter", font.fit("Basehunter!", scale, w));
        assertNotEquals("Basehunter", font.fit("Basehunter", scale, w - 1));
        assertEquals(List.of("Basehunter", "HUD", "Tools"), font.wrap("Basehunter HUD\nTools", scale, w));
        assertEquals(List.of("A", "V"), font.wrap("AV", scale, 1));
        assertTrue(font.layout("A V").advance() > font.layout("AV").advance());
        assertEquals("", font.fit("X", scale, 0));
    }

    @Test void deferUnsupportedAndFormattedTextToTheNativeFont() {
        var font = new MsdfLayout("ui");
        assertNull(font.layout("Player 🍩"));
        assertNull(font.layout("§fTest"));
        assertNull(font.wrap("Hello 世界", 16, 48));
        assertNull(font.fit("世界", 16, 48));
        assertEquals(0, font.layout("").width(12));
    }
}
