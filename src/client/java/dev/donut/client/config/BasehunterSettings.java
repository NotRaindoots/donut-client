package dev.donut.client.config;

/** Preferences only. A route and its evidence belong to one live session. */
public final class BasehunterSettings {
    public enum Threshold { LIKELY, STRONG, ANY }

    public static final int MIN_Y = -63, MAX_Y = 317, DEFAULT_Y = -51;
    public int targetY = DEFAULT_Y;
    public boolean favorite;
    public boolean avoidCaves = true;
    public boolean crawl = true;
    public int radius = 16;
    public Threshold threshold = Threshold.LIKELY;
    public int reserve = 8;
    public int actionDelay;
    // The retired "Find" selector identifies old profiles with the two-tick default.
    @com.google.gson.annotations.SerializedName("target")
    private String legacyTarget;
    public boolean hud = true;
    public int hudX = 2, hudY = 25;

    public void sanitize() {
        if (legacyTarget != null && actionDelay == 2) actionDelay = 0;
        legacyTarget = null;
        targetY = Math.clamp(targetY, MIN_Y, MAX_Y);
        if (threshold == null) threshold = Threshold.LIKELY;
        radius = Math.clamp(radius, 4, 32);
        reserve = Math.clamp(reserve, 1, 100);
        actionDelay = Math.clamp(actionDelay, 0, 20);
        hudX = Math.clamp(hudX, 0, 100);
        hudY = Math.clamp(hudY, 0, 100);
    }
}
