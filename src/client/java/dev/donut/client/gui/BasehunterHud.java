package dev.donut.client.gui;

import dev.donut.client.config.ClientConfig;
import dev.donut.client.tunnel.BasehunterController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Draw only from the job state. No searching or movement in the render loop. */
public final class BasehunterHud {
    private BasehunterHud() {}

    public static void render(GuiGraphics g, Minecraft mc, ClientConfig config) {
        var bot = BasehunterController.get();
        var settings = config.basehunter;
        if (!settings.hud || bot.status() == BasehunterController.Status.IDLE || mc.player == null) return;
        var font = mc.font;
        String phase = switch (bot.status()) {
            case FOUND -> "Found";
            case WAITING -> "Waiting";
            default -> bot.downwardStepsLeft() > 0 ? "Descending to Y " + bot.targetY() : "Searching";
        };
        String detail = bot.hit() == null ? bot.reason()
                : "Possible " + bot.hit().label().toLowerCase(java.util.Locale.ROOT) + " · " + bot.hit().pos().toShortString();
        String progress = bot.downwardStepsLeft() > 0 ? "Shaft · " + bot.downwardStepsLeft() + " left"
                : (bot.crawling() ? "1×1   " : "1×2   ") + bot.progress() + " blocks";
        String stats = bot.heading() + "   Y " + mc.player.getBlockY() + "   " + progress
                + "   ·   " + bot.breaks() + (bot.breaks() == 1 ? " cut" : " cuts");
        int width = Math.min(216, g.guiWidth() - 8);
        int height = bot.hit() == null ? 57 : 71;
        int x = 4 + (g.guiWidth() - width - 8) * settings.hudX / 100;
        int y = 4 + Math.max(0, g.guiHeight() - height - 8) * settings.hudY / 100;
        int accent = switch (bot.status()) {
            case FOUND -> 0xFF62F4B6;
            case WAITING -> 0xFFFFC06B;
            default -> 0xFF000000 | config.accentColor;
        };
        UiPaint.round(g, x, y, width, height, 7, 0xE013161E);
        UiPaint.text(g, font, "Basehunter", x + 10, y + 7, 0xFFF6F6FF);
        UiPaint.right(g, font, phase, x + width - 10, y + 7, accent);
        UiPaint.smallText(g, font, fit(font, detail, width - 20), x + 10, y + 22, 0xFFE3E5EC);
        if (bot.hit() != null) UiPaint.smallText(g, font, fit(font, bot.hit().reason(), width - 20), x + 10, y + 35, accent);
        UiPaint.smallText(g, font, fit(font, stats, width - 20), x + 10, y + height - 21, 0xFFBCC2CD);
        if (bot.downwardStepsLeft() > 0) {
            UiPaint.round(g, x + 10, y + height - 7, width - 20, 2, 1, 0xFF363B44);
            int filled = (int) ((width - 20) * bot.descentFraction());
            if (filled > 0) UiPaint.round(g, x + 10, y + height - 7, filled, 2, 1, accent);
        }
    }

    private static String fit(Font font, String text, int width) {
        if (UiPaint.smallWidth(font, text) <= width) return text;
        int end = text.length();
        while (end > 0 && UiPaint.smallWidth(font, text.substring(0, end) + "…") > width) end--;
        return text.substring(0, end) + "…";
    }
}
