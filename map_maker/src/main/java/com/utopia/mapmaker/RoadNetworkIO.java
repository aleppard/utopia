package com.utopia.mapmaker;

import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

final class RoadNetworkIO {
    private static final int[] BROWNS = {0, 0x704222, 0x96623C, 0xBC8A5C};
    private static final int NODE_BROWN = 0x704222;
    private static final int[] NODE_RADII = {0, 5, 3, 1};

    private RoadNetworkIO() {}

    static void writeRoads(Path path, int width, int height, byte[] roads) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write("[\n");
            for (int y = 0; y < height; y++) {
                writer.write("  [");
                for (int x = 0; x < width; x++) {
                    if (x != 0) writer.write(", ");
                    writer.write('0' + roads[y * width + x]);
                }
                writer.write(y + 1 == height ? "]\n" : "],\n");
            }
            writer.write("]\n");
        }
    }

    static void writePreview(Path path, HeightMapIO.Map map, boolean[] water, byte[] roads,
                             RoadNetworkGenerator.Node[] nodes, double seaLevel) throws IOException {
        int w = map.width(), h = map.height();
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < roads.length; i++) {
            int color = water[i] ? TerrainPalette.WATER
                : map.heights()[i] <= seaLevel ? TerrainPalette.BEACH
                : TerrainPalette.color(map.heights()[i], seaLevel);
            if (roads[i] != 0) color = BROWNS[roads[i]];
            image.setRGB(i % w, i / w, color);
        }
        for (RoadNetworkGenerator.Node node : nodes) {
            int x = node.cell() % w, y = node.cell() / w;
            int radius = NODE_RADII[node.type()];
            for (int dy = -radius; dy <= radius; dy++) {
                int ny = y + dy;
                if (ny < 0 || ny >= h) continue;
                for (int dx = -radius; dx <= radius; dx++) {
                    int nx = x + dx;
                    if (nx < 0 || nx >= w || dx * dx + dy * dy > radius * radius) continue;
                    image.setRGB(nx, ny, NODE_BROWN);
                }
            }
        }
        if (!ImageIO.write(image, "png", path.toFile()))
            throw new IOException("No PNG writer is available");
    }
}
