package dev.donut.client.gui;

import dev.donut.client.config.ClientConfig;
import dev.donut.client.tunnel.BasehunterController;
import dev.donut.client.tunnel.HuntMap;
import net.minecraft.core.BlockPos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Draw only from the job state. No searching or movement in the render loop. */
public final class BasehunterHud {
    private static final int SEARCHED = 0xFF464575, TRAIL = 0xFFB4A8FF, FIND = 0xFF62F4B6, TURN = 0xFFFFC975;
    private static final int CELL = 9, SIDE = CELL * HuntMap.View.WIDTH;
    private BasehunterHud() {}

    public static void render(GuiGraphics g, Minecraft mc, ClientConfig config) {
        var bot = BasehunterController.get();
        var settings = config.basehunter;
        if (!settings.hud || bot.status() == BasehunterController.Status.IDLE || mc.player == null) return;
        int width = Math.min(216, g.guiWidth() - 8);
        int height = bot.hit() == null ? 57 : 71;
        var map = settings.showMap && width >= 210 && g.guiHeight() >= 190 ? bot.mapView() : null;
        if (map != null) height += SIDE + 10;
        // Keep the default map clear of the crosshair even at high GUI scales.
        float scale = map == null ? 1 : Math.min(1, Math.min(g.guiWidth() * .34f / width, g.guiHeight() * .47f / 180));
        int left = 4 + (g.guiWidth() - Math.round(width * scale) - 8) * settings.hudX / 100;
        int top = 4 + Math.max(0, g.guiHeight() - Math.round(height * scale) - 8) * settings.hudY / 100;
        g.pose().pushMatrix();
        try {
            g.pose().translate(left, top);
            g.pose().scale(scale, scale);
            panel(g, mc, config, bot, map, width, height);
        } finally {
            g.pose().popMatrix();
        }
    }

    private static void panel(GuiGraphics g, Minecraft mc, ClientConfig config, BasehunterController bot,
                              HuntMap.View map, int width, int height) {
        var font = mc.font;
        String phase = switch (bot.status()) {
            case FOUND -> "Found";
            case WAITING -> "Waiting";
            default -> bot.upwardStepsLeft() > 0 ? "Climbing to Y " + bot.targetY()
                    : bot.downwardStepsLeft() > 0 ? "Descending to Y " + bot.targetY() : "Searching";
        };
        String detail = bot.hit() == null ? bot.reason()
                : "Possible " + bot.hit().label().toLowerCase(java.util.Locale.ROOT) + " · " + bot.hit().pos().toShortString();
        String progress = bot.upwardStepsLeft() > 0 ? "Climb · " + bot.upwardStepsLeft() + " left"
                : bot.downwardStepsLeft() > 0 ? "Shaft · " + bot.downwardStepsLeft() + " left"
                : (bot.crawling() ? "1×1   " : "1×2   ") + bot.progress() + " blocks";
        String stats = bot.heading() + "   Y " + mc.player.getBlockY() + "   " + progress
                + "   ·   " + bot.breaks() + (bot.breaks() == 1 ? " cut" : " cuts");
        int accent = switch (bot.status()) {
            case FOUND -> 0xFF62F4B6;
            case WAITING -> 0xFFFFC06B;
            default -> 0xFF000000 | config.accentColor;
        };
        UiPaint.shadow(g, 0, 2, width, height, 7, 0x52000000);
        UiPaint.gradient(g, 0, 0, width, height, 7, 0xE01A1E28, 0xE010131B);
        UiPaint.outline(g, 0, 0, width, height, 7, 0x1EFFFFFF);
        UiPaint.strong(g, font, "Basehunter", 10, 7, 0xFFF6F6FF);
        UiPaint.right(g, font, phase, width - 10, 7, accent);
        UiPaint.smallText(g, font, fit(font, detail, width - 20), 10, 22, 0xFFE3E5EC);
        if (bot.hit() != null) UiPaint.smallText(g, font, fit(font, bot.hit().reason(), width - 20), 10, 35, accent);
        if (map != null) drawMap(g, mc, bot, map, 10, height - SIDE - 29);
        UiPaint.smallText(g, font, fit(font, stats, width - 20), 10, height - 21, 0xFFBCC2CD);
        if (bot.downwardStepsLeft() > 0) {
            UiPaint.round(g, 10, height - 7, width - 20, 2, 1, 0xFF363B44);
            int filled = (int) ((width - 20) * bot.descentFraction());
            if (filled > 0) UiPaint.round(g, 10, height - 7, filled, 2, 1, accent);
        }
    }

    private static void drawMap(GuiGraphics g, Minecraft mc, BasehunterController bot, HuntMap.View map, int x, int y) {
        UiPaint.round(g, x - 1, y - 1, SIDE + 2, SIDE + 2, 4, 0xD40C0E19);
        for (int row = 0; row < HuntMap.View.WIDTH; row++) {
            for (int col = 0; col < HuntMap.View.WIDTH; col++) {
                int left = x + col * CELL, top = y + row * CELL;
                var tile = map.at(col, row);
                if (tile == HuntMap.Tile.UNKNOWN) {
                    g.fill(left + 4, top + 4, left + 5, top + 5, 0x3A9194BE);
                } else {
                    UiPaint.round(g, left + .7f, top + .7f, CELL - 1.4f, CELL - 1.4f, 1.4f,
                            tile == HuntMap.Tile.WALKED ? TRAIL : SEARCHED);
                }
            }
        }
        // Sub-tile offsets place the find and player in the same coordinate system.
        float unit = (float) CELL / map.scale();
        float ox = x + HuntMap.View.HALF * CELL, oz = y + HuntMap.View.HALF * CELL;
        float px = ox + (float)(mc.player.getX() - map.x() * map.scale()) * unit;
        float pz = oz + (float)(mc.player.getZ() - map.z() * map.scale()) * unit;
        BlockPos corner = bot.downwardStepsLeft() == 0 && bot.upwardStepsLeft() == 0 ? bot.surveyCorner() : null;
        if (corner != null && bot.hit() == null) {
            float tx = ox + (corner.getX() - map.x() * map.scale() + .5f) * unit;
            float tz = oz + (corner.getZ() - map.z() * map.scale() + .5f) * unit;
            float cx = x + SIDE * .5f, cz = y + SIDE * .5f;
            float ratio = Math.max(1, Math.max(Math.abs(tx - cx), Math.abs(tz - cz)) / (SIDE * .5f - 4));
            UiPaint.outline(g, cx + (tx - cx) / ratio - 3, cz + (tz - cz) / ratio - 3, 6, 6, 1.2f, TURN);
        }
        int dx = bot.direction().getStepX(), dz = bot.direction().getStepZ();
        UiPaint.round(g, px - 3.9f, pz - 3.9f, 7.8f, 7.8f, 4, 0xEA101422);
        UiPaint.round(g, px - 2.6f, pz - 2.6f, 5.2f, 5.2f, 3, 0xFFFFFFFF);
        for (int sign = -1; sign <= 1; sign += 2) {
            UiPaint.line(g, px + dx * 8, pz + dz * 8,
                    px + dx * 5 - sign * dz * 2.5f, pz + dz * 5 + sign * dx * 2.5f, 0xFFFFFFFF);
        }
        if (bot.hit() != null) {
            BlockPos hit = bot.hit().pos();
            float hx = ox + (hit.getX() - map.x() * map.scale() + .5f) * unit;
            float hz = oz + (hit.getZ() - map.z() * map.scale() + .5f) * unit;
            // Once stopped the player can walk away. Keep the marker inside
            // the grid in the direction of the find, clear of the legend.
            float cx = x + SIDE * .5f, cz = y + SIDE * .5f;
            float ratio = Math.max(1, Math.max(Math.abs(hx - cx), Math.abs(hz - cz)) / (SIDE * .5f - 5));
            diamond(g, cx + (hx - cx) / ratio, cz + (hz - cz) / ratio, 4.5f);
        }
        int right = x + SIDE + 10;
        var font = mc.font;
        UiPaint.strong(g, font, "Map · Y " + bot.targetY(), right, y + 3, 0xFFF1F1FF);
        UiPaint.smallText(g, font, map.visited() + " visited", right, y + 17, 0xFFC1C5D6);
        String hint = corner != null ? "Pass " + bot.surveyPass() : !bot.settings().adaptiveRouting ? "Fixed heading"
                : bot.settings().surveying() ? "Global search"
                : bot.turnReason().isEmpty() ? "Adaptive" : bot.turnReason();
        UiPaint.smallText(g, font, hint, right, y + 29, TRAIL);
        UiPaint.round(g, right, y + 45, 7, 7, 1, SEARCHED);
        UiPaint.smallText(g, font, "Scanned", right + 13, y + 45, 0xFFE3E5EC);
        UiPaint.round(g, right, y + 58, 7, 7, 1, TRAIL);
        UiPaint.smallText(g, font, "Trail", right + 13, y + 58, 0xFFE3E5EC);
        if (bot.hit() != null) {
            diamond(g, right + 3.5f, y + 74.5f, 3.5f);
            UiPaint.smallText(g, font, "Find", right + 13, y + 71, FIND);
        } else if (corner != null) {
            UiPaint.outline(g, right, y + 71, 7, 7, 1, TURN);
            int distance = corner.distManhattan(mc.player.blockPosition());
            UiPaint.smallText(g, font, "Turn · " + distance + " blocks", right + 13, y + 71, TURN);
        }
        UiPaint.smallText(g, font, "N up · " + map.scale() + " blocks/tile", right, y + 88, 0xFFADB3C8);
    }

    private static void diamond(GuiGraphics g, float x, float y, float r) {
        UiPaint.line(g, x - r, y, x, y - r, FIND);
        UiPaint.line(g, x, y - r, x + r, y, FIND);
        UiPaint.line(g, x + r, y, x, y + r, FIND);
        UiPaint.line(g, x, y + r, x - r, y, FIND);
    }

    private static String fit(Font font, String text, int width) {
        if (UiPaint.smallWidth(font, text) <= width) return text;
        int end = text.length();
        while (end > 0 && UiPaint.smallWidth(font, text.substring(0, end) + "…") > width) end--;
        return text.substring(0, end) + "…";
    }
}
