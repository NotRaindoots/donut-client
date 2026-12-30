package dev.donut.client.gui;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;

/** One GUI submission per label. Minecraft owns, caches and reloads atlas textures. */
final class MsdfText {
    static final MsdfText UI = new MsdfText("ui");
    static final MsdfText BODY = new MsdfText("geist-medium");
    static final MsdfText STRONG = new MsdfText("geist-semibold");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(
            RenderPipeline.builder(RenderPipelines.GUI_SNIPPET)
                    .withLocation(id("pipeline/msdf"))
                    .withVertexShader(id("core/msdf"))
                    .withFragmentShader(id("core/msdf"))
                    .withSampler("Sampler0")
                    .withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS)
                    .withCull(false).withDepthWrite(false).build());

    final MsdfLayout metrics;
    private final Identifier texture;
    private GpuTextureView cachedView;
    private TextureSetup binding;

    private MsdfText(String name) {
        metrics = new MsdfLayout(name);
        texture = id("textures/font/" + name + ".png");
    }

    static void initialize() { }

    private TextureSetup binding() {
        var view = Minecraft.getInstance().getTextureManager().getTexture(texture).getTextureView();
        if (cachedView != view) {
            cachedView = view;
            binding = TextureSetup.singleTexture(view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        }
        return binding;
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath("donut", path);
    }

    boolean draw(GuiGraphics g, String text, float x, float baseline, float size, int argb) {
        if (text.isEmpty() || (argb >>> 24) == 0 || size <= 0) return true;
        MsdfLayout.Run run = metrics.layout(text);
        if (run == null) return false;
        if (run.top() == run.bottom()) return true;
        int left = (int) Math.floor(x + run.left() * size);
        int top = (int) Math.floor(baseline + run.top() * size);
        var box = new ScreenRectangle(left, top, (int) Math.ceil(x + run.right() * size) - left,
                (int) Math.ceil(baseline + run.bottom() * size) - top).transformMaxBounds(g.pose());
        var clip = g.scissorStack.peek();
        if (clip != null) box = box.intersection(clip);
        if (box != null && box.width() > 0 && box.height() > 0) {
            g.guiRenderState.submitGuiElement(new Label(new Matrix3x2f(g.pose()), clip, box,
                    this, run, x, baseline, size, argb));
        }
        return true;
    }

    private record Label(Matrix3x2fc pose, ScreenRectangle scissorArea, ScreenRectangle bounds,
                         MsdfText face, MsdfLayout.Run run, float x, float baseline,
                         float size, int color) implements GuiElementRenderState {
        @Override public RenderPipeline pipeline() { return PIPELINE; }

        @Override public TextureSetup textureSetup() { return face.binding(); }

        @Override public void buildVertices(VertexConsumer out) {
            for (int i = 0; i < run.glyphs().length; i++) {
                var glyph = run.glyphs()[i];
                if (glyph.right() <= glyph.left()) continue;
                float origin = x + run.origins()[i] * size;
                float l = origin + glyph.left() * size, r = origin + glyph.right() * size;
                float t = baseline + glyph.top() * size, b = baseline + glyph.bottom() * size;
                out.addVertexWith2DPose(pose, l, t).setUv(glyph.u0(), glyph.v0()).setColor(color);
                out.addVertexWith2DPose(pose, l, b).setUv(glyph.u0(), glyph.v1()).setColor(color);
                out.addVertexWith2DPose(pose, r, b).setUv(glyph.u1(), glyph.v1()).setColor(color);
                out.addVertexWith2DPose(pose, r, t).setUv(glyph.u1(), glyph.v0()).setColor(color);
            }
        }
    }
}
