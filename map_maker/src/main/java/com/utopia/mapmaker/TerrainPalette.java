package com.utopia.mapmaker;

/** Six discrete terrain colours, with land bands relative to sea level. */
public final class TerrainPalette {
    public static final int WATER = 0x28628F;
    public static final int BEACH = 0xE5D295;
    public static final int GRASS = 0x70AA61;
    public static final int HIGHLANDS = 0x8C9A66;
    public static final int ROCK = 0x83868D;
    public static final int SNOW = 0xF2F5F7;

    private TerrainPalette() {}

    public static int color(double height, double seaLevel) {
        if (height <= seaLevel) return WATER;
        double landHeight = (height - seaLevel) / (1.0 - seaLevel);
        if (landHeight < 0.07) return BEACH;
        if (landHeight < 0.30) return GRASS;
        if (landHeight < 0.45) return HIGHLANDS;
        if (landHeight < 0.60) return ROCK;
        return SNOW;
    }
}
