package dev.donut.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/** Reuse vanilla input, focus and narration. Only the button's paint is custom. */
final class UiButton extends Button {
    private long lastFrame;
    private float hover;

    private UiButton(int x, int y, int width, int height, Component title, OnPress press) {
        super(x, y, width, height, title, press, DEFAULT_NARRATION);
    }

    record Action(Component title, OnPress press) {
        Button bounds(int x, int y, int w, int h) {
            return new UiButton(x, y, w, h, title, press);
        }
    }

    static Action action(Component title, OnPress press) {
        return new Action(title, press);
    }

    @Override protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float delta) {
        long now = System.nanoTime();
        float target = active && isHoveredOrFocused() ? 1 : 0;
        hover += (target - hover) * (float) (1 - Math.exp(-(now - lastFrame) * 16e-9));
        lastFrame = now;
        int x = getX(), y = getY(), w = getWidth(), h = getHeight();
        double previous = UiPaint.pushOpacity(getAlpha() * (active ? 1 : .55));
        try {
            int top = UiPaint.blend(0xFF293545, 0xFF374E64, hover);
            int bottom = UiPaint.blend(0xFF1C2531, 0xFF253C50, hover);
            UiPaint.gradient(g, x, y, w, h, 5, top, bottom);
            UiPaint.outline(g, x, y, w, h, 5, isFocused() ? 0xFF96E6DF : UiPaint.alpha(0xABDAFF, .18 + .42 * hover));
            var font = Minecraft.getInstance().font;
            String label = getMessage().getString();
            if (UiPaint.width(font, label) > w - 8) {
                if (UiPaint.smallWidth(font, label) <= w - 6) {
                    UiPaint.smallText(g, font, label, x + (w - UiPaint.smallWidth(font, label)) * .5f,
                            y + (h - 7) * .5f, 0xFFF0F5FA);
                    return;
                }
                label = UiPaint.fit(font, label, w - 8 - UiPaint.width(font, "…")) + "…";
            }
            UiPaint.center(g, font, label, x + w / 2, y + (h - 8) / 2, 0xFFF0F5FA);
        } finally {
            UiPaint.popOpacity(previous);
        }
    }
}
