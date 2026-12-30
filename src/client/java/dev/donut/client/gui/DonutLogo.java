package dev.donut.client.gui;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;

/** The spinning pastry is evaluated on one clipped quad, with no per-frame mesh sorting. */
final class DonutLogo {
    private static final long EPOCH = System.nanoTime();
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("donut", "core/donut_logo");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(
            RenderPipeline.builder(RenderPipelines.GUI_SNIPPET)
                    .withLocation(Identifier.fromNamespaceAndPath("donut", "pipeline/donut_logo"))
                    .withVertexShader(SHADER).withFragmentShader(SHADER)
                    .withVertexFormat(VertexFormat.builder()
                            .add("Position", VertexFormatElement.POSITION)
                            .add("Color", VertexFormatElement.COLOR)
                            .add("UV0", VertexFormatElement.UV0)
                            .add("UV1", VertexFormatElement.UV1).build(), VertexFormat.Mode.QUADS)
                    .withCull(false).withDepthWrite(false).build());

    private DonutLogo() { }

    static void initialize() { }

    static void draw(GuiGraphics g, float x, float y, float size, double motionSpeed) {
        int color = UiPaint.withOpacity(0xFFFFFFFF);
        if (size <= 0 || (color >>> 24) == 0) return;
        int left = (int) Math.floor(x), top = (int) Math.floor(y);
        var bounds = new ScreenRectangle(left, top, (int) Math.ceil(x + size) - left,
                (int) Math.ceil(y + size) - top).transformMaxBounds(g.pose());
        var clip = g.scissorStack.peek();
        if (clip != null) bounds = clip.intersection(bounds);
        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) return;
        double angle = (System.nanoTime() - EPOCH) * 7e-10 * motionSpeed - .38;
        int yaw = (int) Math.round(Math.IEEEremainder(angle, Math.TAU) * 8192);
        int roll = (int) Math.round(.13 * Math.sin(angle * .7) * 8192);
        UiPaint.shadow(g, x + size * .22f, y + size * .9f, size * .56f, size * .04f, size * .02f, 0x38000000);
        g.guiRenderState.submitGuiElement(new Logo(new Matrix3x2f(g.pose()), clip, bounds, x, y, size, color, yaw, roll));
    }

    private record Logo(Matrix3x2fc pose, ScreenRectangle scissorArea, ScreenRectangle bounds,
                        float x, float y, float size, int color, int yaw, int roll) implements GuiElementRenderState {
        @Override public RenderPipeline pipeline() { return PIPELINE; }
        @Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }

        @Override public void buildVertices(VertexConsumer out) {
            vertex(out, 0, 0);
            vertex(out, 0, 1);
            vertex(out, 1, 1);
            vertex(out, 1, 0);
        }

        private void vertex(VertexConsumer out, float u, float v) {
            out.addVertexWith2DPose(pose, x + u * size, y + v * size)
                    .setColor(color).setUv(u, v).setUv1(yaw, roll);
        }
    }
}
