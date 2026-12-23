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

final class RoadNetworkIO {
    record Segment(int type, int[] cells) {}

    private static final String[] TYPES = {"", "primary", "secondary", "tertiary"};
    private static final int[] BROWNS = {0, 0x704222, 0x96623C, 0xBC8A5C};
    private static final int NODE_BROWN = 0x704222;
    private static final int[] NODE_RADII = {0, 5, 3, 1};

    private RoadNetworkIO() {}

    static void writeRoads(Path path, int width, List<Segment> segments) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write("[\n");
            for (int s = 0; s < segments.size(); s++) {
                Segment segment = segments.get(s);
                writer.write("  {\"type\": \"");
                writer.write(TYPES[segment.type()]);
                writer.write("\", \"points\": [");
                int written = 0;
                for (int p = 0; p < segment.cells().length; p++) {
                    if (p > 0 && p + 1 < segment.cells().length
                        && sameDirection(segment.cells()[p - 1], segment.cells()[p],
                                         segment.cells()[p + 1], width)) continue;
                    if (written++ > 0) writer.write(", ");
                    int cell = segment.cells()[p];
                    writer.write("[" + (cell % width) + ", " + (cell / width) + "]");
                }
                writer.write(s + 1 == segments.size() ? "]}\n" : "]},\n");
            }
            writer.write("]\n");
        }
    }

    private static boolean sameDirection(int previous, int current, int next, int width) {
        return current % width - previous % width == next % width - current % width
            && current / width - previous / width == next / width - current / width;
    }

    static List<Segment> readRoads(Path path, int width, int height) throws IOException {
        List<Segment> segments = new ArrayList<>();
        int points = 0;
        try (JsonParser parser = new JsonFactory().createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_ARRAY)
                throw invalid("expected an array of road segments");
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_OBJECT)
                    throw invalid("expected a road segment object");
                Integer type = null;
                int[] cells = null;
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    if (parser.currentToken() != JsonToken.FIELD_NAME)
                        throw invalid("expected a segment field");
                    String field = parser.currentName();
                    parser.nextToken();
                    if (field.equals("type")) {
                        if (type != null || parser.currentToken() != JsonToken.VALUE_STRING)
                            throw invalid("type must be primary, secondary or tertiary");
                        String value = parser.getText();
                        for (int i = 1; i < TYPES.length; i++) if (TYPES[i].equals(value)) type = i;
                        if (type == null) throw invalid("unknown road type: " + value);
                    } else if (field.equals("points")) {
                        if (cells != null || parser.currentToken() != JsonToken.START_ARRAY)
                            throw invalid("points must be an array");
                        List<Integer> route = new ArrayList<>();
                        while (parser.nextToken() != JsonToken.END_ARRAY) {
                            if (parser.currentToken() != JsonToken.START_ARRAY)
                                throw invalid("each point must be [x, y]");
                            int x = coordinate(parser.nextToken(), parser, width, "x");
                            int y = coordinate(parser.nextToken(), parser, height, "y");
                            if (parser.nextToken() != JsonToken.END_ARRAY)
                                throw invalid("each point must be [x, y]");
                            route.add(y * width + x);
                            if (++points > 16_000_000) throw invalid("too many road points");
                        }
                        if (route.isEmpty()) throw invalid("points must contain at least one point");
                        cells = route.stream().mapToInt(Integer::intValue).toArray();
                    } else throw invalid("unknown segment field: " + field);
                }
                if (type == null || cells == null) throw invalid("each segment needs type and points");
                segments.add(new Segment(type, cells));
            }
            if (parser.nextToken() != null) throw invalid("unexpected content after road segments");
        }
        return segments;
    }

    private static int coordinate(JsonToken token, JsonParser parser, int limit, String axis)
            throws IOException {
        if (token != JsonToken.VALUE_NUMBER_INT || parser.getLongValue() < 0
            || parser.getLongValue() >= limit)
            throw invalid(axis + " coordinate must be an integer from 0 to " + (limit - 1));
        return parser.getIntValue();
    }

    private static IOException invalid(String message) {
        return new IOException("Invalid road segments: " + message);
    }

    static byte[] rasterize(List<Segment> segments, int width, int height) {
        byte[] roads = new byte[width * height];
        for (Segment segment : segments) {
            int[] cells = segment.cells();
            for (int i = 0; i < cells.length; i++) {
                if (i == 0) { paint(roads, cells[i], segment.type()); continue; }
                int from = cells[i - 1], to = cells[i];
                int x = from % width, y = from / width;
                int targetX = to % width, targetY = to / width;
                int dx = Math.abs(targetX - x), sx = x < targetX ? 1 : -1;
                int dy = -Math.abs(targetY - y), sy = y < targetY ? 1 : -1;
                int error = dx + dy;
                while (x != targetX || y != targetY) {
                    int twiceError = 2 * error;
                    if (twiceError >= dy) { error += dy; x += sx; }
                    if (twiceError <= dx) { error += dx; y += sy; }
                    paint(roads, y * width + x, segment.type());
                }
            }
        }
        return roads;
    }

    private static void paint(byte[] roads, int cell, int type) {
        if (roads[cell] == 0 || type < roads[cell]) roads[cell] = (byte) type;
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
