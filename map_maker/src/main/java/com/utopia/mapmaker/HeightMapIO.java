package com.utopia.mapmaker;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

final class HeightMapIO {
    record Map(int width, int height, float[] heights) {}

    private HeightMapIO() {}

    static Map read(Path path) throws IOException {
        List<float[]> rows = new ArrayList<>();
        int width = -1;
        try (JsonParser parser = new JsonFactory().createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw invalid("expected an array of rows");
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_ARRAY) throw invalid("expected a row array");
                float[] row = new float[width < 0 ? 64 : width];
                int x = 0;
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (!parser.currentToken().isNumeric()) throw invalid("heights must be numbers");
                    double value = parser.getDoubleValue();
                    if (!Double.isFinite(value) || value < 0 || value > 1)
                        throw invalid("heights must be finite and between 0 and 1");
                    if (x >= 16_000_000) throw invalid("map is too large; the maximum is 16 million cells");
                    if (width >= 0 && x == width) throw invalid("rows have different lengths");
                    if (x == row.length) row = java.util.Arrays.copyOf(row, row.length * 2);
                    row[x++] = (float) value;
                }
                if (x == 0 || (width >= 0 && x != width)) throw invalid("rows must have the same nonzero length");
                if (width < 0) width = x;
                if ((long) (rows.size() + 1) * width > 16_000_000L)
                    throw invalid("map is too large; the maximum is 16 million cells");
                rows.add(java.util.Arrays.copyOf(row, x));
            }
            if (rows.isEmpty()) throw invalid("map must contain at least one row");
            if (parser.nextToken() != null) throw invalid("unexpected content after the height map");
        }
        float[] heights = new float[width * rows.size()];
        for (int y = 0; y < rows.size(); y++)
            System.arraycopy(rows.get(y), 0, heights, y * width, width);
        return new Map(width, rows.size(), heights);
    }

    private static IOException invalid(String message) {
        return new IOException("Invalid height map: " + message);
    }

    static void writeJson(Path path, Map map) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write("[\n");
            for (int y = 0; y < map.height; y++) {
                writer.write("  [");
                for (int x = 0; x < map.width; x++) {
                    if (x != 0) writer.write(", ");
                    writer.write(Float.toString(map.heights[y * map.width + x]));
                }
                writer.write(y + 1 == map.height ? "]\n" : "],\n");
            }
            writer.write("]\n");
        }
    }

    static boolean[] waterTiles(Map map, double seaLevel, byte[] riverRadius,
                                boolean[] lakes, int riverWidth) {
        boolean[] water = new boolean[map.heights.length];
        for (int i = 0; i < water.length; i++) {
            water[i] = map.heights[i] <= seaLevel || lakes[i];
        }
        for (int i = 0; i < riverRadius.length; i++) {
            if (riverRadius[i] == 0) continue;
            int width = riverWidth + 2 * (riverRadius[i] - 1);
            int start = -(width - 1) / 2, end = width / 2;
            int centerOffset = width % 2 == 0 ? 1 : 0;
            int diameter = width % 2 == 0 ? width : width - 1;
            int x = i % map.width, y = i / map.width;
            for (int dy = start; dy <= end; dy++) {
                int ny = y + dy;
                if (ny < 0 || ny >= map.height) continue;
                for (int dx = start; dx <= end; dx++) {
                    int nx = x + dx;
                    int distanceX = 2 * dx - centerOffset, distanceY = 2 * dy - centerOffset;
                    if (nx < 0 || nx >= map.width
                        || distanceX * distanceX + distanceY * distanceY > diameter * diameter) continue;
                    int neighbor = ny * map.width + nx;
                    water[neighbor] = true;
                }
            }
        }
        return water;
    }

    static void writeWaterJson(Path path, Map map, boolean[] water) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write("[\n");
            for (int y = 0; y < map.height; y++) {
                writer.write("  [");
                for (int x = 0; x < map.width; x++) {
                    if (x != 0) writer.write(", ");
                    writer.write(water[y * map.width + x] ? '0' : '1');
                }
                writer.write(y + 1 == map.height ? "]\n" : "],\n");
            }
            writer.write("]\n");
        }
    }

    static void writePng(Path path, Map map, double seaLevel,
                         boolean[] water, boolean[] deltas) throws IOException {
        BufferedImage image = new BufferedImage(map.width, map.height, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < map.heights.length; i++) {
            int color = TerrainPalette.color(map.heights[i], seaLevel);
            if (deltas[i] && map.heights[i] > seaLevel) color = TerrainPalette.BEACH;
            if (water[i]) color = TerrainPalette.WATER;
            image.setRGB(i % map.width, i / map.width, color);
        }
        if (!ImageIO.write(image, "png", path.toFile()))
            throw new IOException("No PNG writer is available");
    }
}
