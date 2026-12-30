package dev.donut.client.gui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** Native text, caret and selection all use the same inset origin. The frame remains clickable. */
final class UiEditBox extends EditBox {
    private static final int PAD = 4;
    private final int insetY;

    UiEditBox(Font font, int x, int y, int w, int h, Component message) {
        super(font, x + PAD, y + (h - 8) / 2, Math.max(1, w - 2 * PAD), 8, message);
        insetY = (h - 8) / 2;
        setBordered(false);
        setTextShadow(false);
        setTextColor(0xFFE8F1FA);
    }

    @Override public boolean isMouseOver(double x, double y) {
        return isActive() && x >= getX() - PAD && x < getX() + getWidth() + PAD
                && y >= getY() - insetY && y < getY() + getHeight() + insetY;
    }

    @Override public void renderWidget(GuiGraphics g, int mx, int my, float delta) {
        int x = getX() - PAD, y = getY() - insetY;
        int w = getWidth() + 2 * PAD, h = getHeight() + 2 * insetY;
        UiPaint.round(g, x, y, w, h, 4, 0xD90B121C);
        UiPaint.outline(g, x, y, w, h, 4, isFocused() ? 0xFF96E6DF : isMouseOver(mx, my) ? 0x879DCFE9 : 0x454F789A);
        super.renderWidget(g, mx, my, delta);
    }
}
