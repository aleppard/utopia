package com.utopia.mapmaker;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import java.awt.image.BufferedImage;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

@Command(name = "tessellate", description = "Fit terrain tiles to height, water and road maps.",
         mixinStandardHelpOptions = true)
final class TessellateCommand implements Callable<Integer> {
    @Spec CommandSpec spec;

    @Option(names = "--height-map", required = true) Path heightMap;
    @Option(names = "--water-map", required = true) Path waterMap;
    @Option(names = "--road-map", required = true) Path roadMap;
    @Option(names = "--tile-image", required = true, description = "PNG tile sheet.") Path tileImage;
    @Option(names = "--tile-metadata", required = true, description = "JSON tile definitions.") Path tileMetadata;
    @Option(names = "--output", defaultValue = "tessellated",
            description = "Output file base name (default: ${DEFAULT-VALUE}).") String output;
    @Option(names = "--sea-level", defaultValue = "0.25",
            description = "Height threshold for water (default: ${DEFAULT-VALUE}).") double seaLevel;
    @Option(names = "--tiles-per-pixel", defaultValue = "1",
            description = "Tiles along each axis per source pixel (default: ${DEFAULT-VALUE}).") int tilesPerPixel;
    @Option(names = "--tile-size", description = "Tile size in image pixels; inferred from the tile sheet if omitted.")
    Integer tileSize;
    @Option(names = "--seed", description = "Signed 64-bit seed; random if omitted.") Long seed;

    private static final String[] TERRAIN = {"grass", "road", "water"};
    private static final JsonFactory JSON = JsonFactory.builder()
        .enable(JsonReadFeature.ALLOW_UNQUOTED_FIELD_NAMES)
        .enable(JsonReadFeature.ALLOW_TRAILING_COMMA).build();

    @Override public Integer call() throws IOException {
        if (!Double.isFinite(seaLevel) || seaLevel < 0 || seaLevel > 1)
            invalid("--sea-level must be between 0 and 1");
        if (tilesPerPixel < 1) invalid("--tiles-per-pixel must be positive");
        if (tileSize != null && tileSize < 1) invalid("--tile-size must be positive");
        if (output == null || output.isBlank()) invalid("--output must not be blank");
        Path json = Path.of(output + ".json"), png = Path.of(output + ".png");
        Path missingLog = Path.of(output + "_missing_tiles.log");
        for (Path input : new Path[] {heightMap, waterMap, roadMap, tileImage, tileMetadata}) {
            if (json.toAbsolutePath().normalize().equals(input.toAbsolutePath().normalize())
                || png.toAbsolutePath().normalize().equals(input.toAbsolutePath().normalize())
                || missingLog.toAbsolutePath().normalize().equals(input.toAbsolutePath().normalize()))
                invalid("Output must not overwrite an input file");
        }
        HeightMapIO.Map height;
        int[][] water, roads;
        List<Tile> tiles;
        BufferedImage sheet;
        try {
            height = HeightMapIO.read(heightMap);
            water = readIntegerMap(waterMap, 1);
            roads = readIntegerMap(roadMap, 3);
            tiles = readTiles(tileMetadata);
            sheet = ImageIO.read(tileImage.toFile());
            if (sheet == null) throw new IOException("Tile image is not a readable PNG: " + tileImage);
        } catch (IOException e) {
            throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage());
        }
        if (water.length != height.height() || roads.length != height.height()
            || water[0].length != height.width() || roads[0].length != height.width())
            invalid("Height, water and road maps must have the same dimensions");
        int maxIndex = tiles.stream().mapToInt(t -> t.index).max().orElseThrow();
        int size = tileSize == null ? inferSize(sheet, maxIndex) : tileSize;
        if (sheet.getWidth() % size != 0 || sheet.getHeight() % size != 0
            || maxIndex >= (long) (sheet.getWidth() / size) * (sheet.getHeight() / size))
            invalid("Tile indices do not fit the tile image at size " + size);
        long wLong = (long) height.width() * tilesPerPixel;
        long hLong = (long) height.height() * tilesPerPixel;
        if (wLong * hLong > 16_000_000L || wLong > Integer.MAX_VALUE || hLong > Integer.MAX_VALUE)
            invalid("Output is too large; the maximum is 16 million tiles");
        int w = (int) wLong, h = (int) hLong;
        long pixelWidth = wLong * size, pixelHeight = hLong * size;
        if (pixelWidth > (Integer.MAX_VALUE - 1L) / 4 || pixelHeight > Integer.MAX_VALUE)
            invalid("Output PNG dimensions are too large");
        int[] source = new int[height.width() * height.height()];
        for (int y = 0; y < height.height(); y++) for (int x = 0; x < height.width(); x++) {
            int i = y * height.width() + x;
            source[i] = water[y][x] == 0 || height.heights()[i] <= seaLevel ? 2
                : roads[y][x] > 0 ? 1 : 0;
        }
        // There are no bridge or road-to-water tiles yet. End roads before the
        // shoreline so a grass tile can separate the two terrains.
        int[] withRoads = source.clone();
        for (int y = 0; y < height.height(); y++) for (int x = 0; x < height.width(); x++) {
            if (withRoads[y * height.width() + x] != 1) continue;
            for (int dy = -1; dy <= 1 && source[y * height.width() + x] == 1; dy++)
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx >= 0 && ny >= 0 && nx < height.width() && ny < height.height()
                        && withRoads[ny * height.width() + nx] == 2) {
                        source[y * height.width() + x] = 0;
                        break;
                    }
                }
        }
        // Each output tile uses its four source-grid corner terrains. At higher
        // resolution, boundaries occupy the last tile of each source pixel.
        int[][] domains = new int[w * h][];
        byte[] cornerKeys = new byte[w * h];
        Map<Integer, int[]> cache = new HashMap<>();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int nw = sample(source, height.width(), height.height(), x, y, tilesPerPixel);
            int ne = sample(source, height.width(), height.height(), x + 1, y, tilesPerPixel);
            int sw = sample(source, height.width(), height.height(), x, y + 1, tilesPerPixel);
            int se = sample(source, height.width(), height.height(), x + 1, y + 1, tilesPerPixel);
            int key = nw + 3 * ne + 9 * sw + 27 * se;
            int[] domain = cache.computeIfAbsent(key, k -> matchingTiles(tiles, nw, ne, sw, se));
            domains[y * w + x] = domain;
            cornerKeys[y * w + x] = (byte) key;
        }
        long effectiveSeed = seed == null ? ThreadLocalRandom.current().nextLong() : seed;
        int[] chosen = solve(tiles, domains, w, h, new SplittableRandom(effectiveSeed));
        Path parent = json.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        int missing = writeMissingLog(missingLog, domains, cornerKeys, chosen, w, h);
        writeJson(json, tiles, chosen, w, h);
        writePng(png, sheet, tiles, chosen, w, h, size);
        spec.commandLine().getOut().printf("Seed: %d%nTiles JSON: %s%nPNG: %s%nMissing tiles: %d%nMissing tile log: %s%n",
                                           effectiveSeed, json, png, missing, missingLog);
        return CommandLine.ExitCode.OK;
    }

    private int inferSize(BufferedImage sheet, int maxIndex) {
        int width = sheet.getWidth(), height = sheet.getHeight();
        for (int size = Math.min(width, height); size >= 1; size--)
            if (width % size == 0 && height % size == 0
                && (long) (width / size) * (height / size) > maxIndex)
                return size;
        invalid("Cannot infer tile size from image and metadata; supply --tile-size");
        return 0;
    }

    private static int sample(int[] source, int w, int h, int x, int y, int scale) {
        return source[Math.min(y / scale, h - 1) * w + Math.min(x / scale, w - 1)];
    }

    private static String corners(int nw, int ne, int sw, int se) {
        return "[" + TERRAIN[nw] + ", " + TERRAIN[ne] + ", "
            + TERRAIN[sw] + ", " + TERRAIN[se] + "]";
    }

    private static int[] matchingTiles(List<Tile> tiles, int nw, int ne, int sw, int se) {
        int[] found = new int[tiles.size()]; int n = 0;
        for (int i = 0; i < tiles.size(); i++) {
            Tile t = tiles.get(i);
            if (t.corners[0] == nw && t.corners[1] == ne
                && t.corners[2] == sw && t.corners[3] == se) found[n++] = i;
        }
        return Arrays.copyOf(found, n);
    }

    private int[] solve(List<Tile> tiles, int[][] domains, int w, int h, SplittableRandom random) {
        int[] chosen = new int[domains.length];
        Arrays.fill(chosen, -1);
        for (int pos = 0; pos < chosen.length; pos++) {
            int[] domain = domains[pos];
            int compatible = 0;
            for (int candidate : domain) {
                Tile tile = tiles.get(candidate);
                if (pos >= w && chosen[pos - w] >= 0
                    && !tile.connectors[0].equals(tiles.get(chosen[pos - w]).connectors[2])) continue;
                if (pos % w > 0 && chosen[pos - 1] >= 0
                    && !tile.connectors[3].equals(tiles.get(chosen[pos - 1]).connectors[1])) continue;
                if (pos % w + 1 < w && domains[pos + 1].length > 0
                    && !hasConnector(tiles, domains[pos + 1], 3, tile.connectors[1])) continue;
                if (pos / w + 1 < h && domains[pos + w].length > 0
                    && !hasConnector(tiles, domains[pos + w], 0, tile.connectors[2])) continue;
                if (chosen[pos] < 0) {
                    chosen[pos] = candidate;
                    compatible = 1;
                } else if (Arrays.equals(tile.connectors, tiles.get(chosen[pos]).connectors)
                    && random.nextInt(++compatible) == 0) {
                    chosen[pos] = candidate;
                }
            }
        }
        return chosen;
    }

    private static int writeMissingLog(Path path, int[][] domains, byte[] cornerKeys,
                                       int[] chosen, int w, int h) throws IOException {
        int missing = 0;
        try (BufferedWriter out = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            out.write("x,y: [north-west, north-east, south-west, south-east] - reason\n");
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                int pos = y * w + x;
                if (chosen[pos] >= 0) continue;
                int key = Byte.toUnsignedInt(cornerKeys[pos]);
                int nw = key % 3, ne = (key / 3) % 3, sw = (key / 9) % 3, se = (key / 27) % 3;
                out.write(x + "," + y + ": " + corners(nw, ne, sw, se)
                    + (domains[pos].length == 0 ? " - missing shape\n" : " - no matching connectors\n"));
                missing++;
            }
        }
        return missing;
    }

    private static boolean hasConnector(List<Tile> tiles, int[] domain, int side, String value) {
        for (int id : domain) if (tiles.get(id).connectors[side].equals(value)) return true;
        return false;
    }

    private static void writeJson(Path path, List<Tile> tiles, int[] chosen, int w, int h) throws IOException {
        try (BufferedWriter out = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            out.write("[\n");
            for (int y = 0; y < h; y++) {
                out.write("  [");
                for (int x = 0; x < w; x++) {
                    if (x > 0) out.write(", ");
                    int tileIndex = chosen[y * w + x];
                    out.write(tileIndex < 0 ? "-1" : Integer.toString(tiles.get(tileIndex).index));
                }
                out.write(y + 1 == h ? "]\n" : "],\n");
            }
            out.write("]\n");
        }
    }

    private static void writePng(Path path, BufferedImage sheet, List<Tile> tiles,
                                 int[] chosen, int w, int h, int size) throws IOException {
        byte[][][] spriteRows = new byte[tiles.size()][size][];
        int sheetColumns = sheet.getWidth() / size;
        for (int t = 0; t < tiles.size(); t++) {
            Tile tile = tiles.get(t);
            int tileX = tile.index % sheetColumns, tileY = tile.index / sheetColumns;
            for (int sy = 0; sy < size; sy++) {
                byte[] row = new byte[size * 4];
                for (int sx = 0; sx < size; sx++) {
                    int argb = sheet.getRGB(tileX * size + sx, tileY * size + sy);
                    int offset = sx * 4;
                    row[offset] = (byte) (argb >>> 16);
                    row[offset + 1] = (byte) (argb >>> 8);
                    row[offset + 2] = (byte) argb;
                    row[offset + 3] = (byte) (argb >>> 24);
                }
                spriteRows[t][sy] = row;
            }
        }
        byte[] outputRow = new byte[w * size * 4 + 1]; // PNG filter 0, then RGBA pixels
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(Files.newOutputStream(path)))) {
            out.write(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});
            byte[] header = new byte[13];
            writeInt(header, 0, w * size);
            writeInt(header, 4, h * size);
            header[8] = 8; // bit depth
            header[9] = 6; // RGBA
            writeChunk(out, "IHDR", header, header.length);
            try (DeflaterOutputStream compressed = new DeflaterOutputStream(new IdatStream(out))) {
                for (int y = 0; y < h; y++) for (int sy = 0; sy < size; sy++) {
                    for (int x = 0; x < w; x++) {
                        int offset = 1 + x * size * 4;
                        int tileIndex = chosen[y * w + x];
                        if (tileIndex < 0) Arrays.fill(outputRow, offset, offset + size * 4, (byte) 0);
                        else {
                            byte[] spriteRow = spriteRows[tileIndex][sy];
                            System.arraycopy(spriteRow, 0, outputRow, offset, spriteRow.length);
                        }
                    }
                    compressed.write(outputRow);
                }
            }
            writeChunk(out, "IEND", new byte[0], 0);
        }
    }

    private static void writeInt(byte[] data, int offset, int value) {
        data[offset] = (byte) (value >>> 24);
        data[offset + 1] = (byte) (value >>> 16);
        data[offset + 2] = (byte) (value >>> 8);
        data[offset + 3] = (byte) value;
    }

    private static void writeChunk(DataOutputStream out, String type, byte[] data, int length)
            throws IOException {
        byte[] label = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(label);
        crc.update(data, 0, length);
        out.writeInt(length);
        out.write(label);
        out.write(data, 0, length);
        out.writeInt((int) crc.getValue());
    }

    private static final class IdatStream extends OutputStream {
        private final DataOutputStream out;
        private final byte[] buffer = new byte[65536];
        private int length;

        IdatStream(DataOutputStream out) { this.out = out; }

        @Override public void write(int value) throws IOException {
            buffer[length++] = (byte) value;
            if (length == buffer.length) flush();
        }

        @Override public void write(byte[] data, int offset, int count) throws IOException {
            while (count > 0) {
                int amount = Math.min(count, buffer.length - length);
                System.arraycopy(data, offset, buffer, length, amount);
                length += amount;
                offset += amount;
                count -= amount;
                if (length == buffer.length) flush();
            }
        }

        @Override public void flush() throws IOException {
            if (length > 0) {
                writeChunk(out, "IDAT", buffer, length);
                length = 0;
            }
        }

        @Override public void close() throws IOException { flush(); }
    }

    private static int[][] readIntegerMap(Path path, int max) throws IOException {
        List<int[]> rows = new ArrayList<>(); int width = -1;
        try (JsonParser parser = JSON.createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IOException("Invalid map " + path + ": expected rows");
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_ARRAY) throw new IOException("Invalid map " + path + ": expected row");
                List<Integer> row = new ArrayList<>();
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) throw new IOException("Invalid map " + path + ": expected integer");
                    int value = parser.getIntValue();
                    if (value < 0 || value > max) throw new IOException("Invalid map " + path + ": values must be 0 to " + max);
                    row.add(value);
                }
                if (row.isEmpty() || (width >= 0 && row.size() != width)) throw new IOException("Invalid map " + path + ": rows must have the same nonzero length");
                width = row.size();
                if ((long) (rows.size() + 1) * width > 16_000_000L) throw new IOException("Invalid map " + path + ": too large");
                rows.add(row.stream().mapToInt(Integer::intValue).toArray());
            }
            if (rows.isEmpty() || parser.nextToken() != null) throw new IOException("Invalid map " + path);
        }
        return rows.toArray(new int[0][]);
    }

    private record Tile(int index, int[] corners, String[] connectors) {}

    private static List<Tile> readTiles(Path path) throws IOException {
        List<Tile> tiles = new ArrayList<>();
        Set<Integer> usedIndices = new HashSet<>();
        try (JsonParser parser = JSON.createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IOException("Invalid tile metadata: expected array");
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Invalid tile metadata: expected object");
                Integer index = null; String shape = null; List<String> terrain = null, connectors = null;
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    if (parser.currentToken() != JsonToken.FIELD_NAME) throw new IOException("Invalid tile metadata: expected field");
                    String field = parser.currentName();
                    parser.nextToken();
                    switch (field) {
                        case "index" -> index = readIndex(parser);
                        case "shape" -> shape = readString(parser);
                        case "terrain" -> terrain = readStrings(parser);
                        case "connectors" -> connectors = readStrings(parser);
                        default -> throw new IOException("Invalid tile metadata: unknown field " + field);
                    }
                }
                if (index == null || shape == null || terrain == null || connectors == null)
                    throw new IOException("Invalid tile metadata: index, terrain, shape and connectors are required");
                if (!usedIndices.add(index))
                    throw new IOException("Invalid tile metadata: duplicate index " + index);
                int[] corners = shapeCorners(shape, terrain);
                if (connectors.size() != 1 && connectors.size() != 4)
                    throw new IOException("Invalid tile metadata at index " + index + ": expected one or four connectors");
                String[] edges = connectors.size() == 1
                    ? new String[] {connectors.get(0), connectors.get(0), connectors.get(0), connectors.get(0)}
                    : connectors.toArray(new String[0]);
                for (String edge : edges) if (edge.isBlank()) throw new IOException("Invalid tile metadata: blank connector");
                tiles.add(new Tile(index, corners, edges));
            }
            if (tiles.isEmpty() || parser.nextToken() != null) throw new IOException("Invalid tile metadata: expected nonempty array only");
        }
        return tiles;
    }

    private static Integer readIndex(JsonParser p) throws IOException {
        if (p.currentToken() != JsonToken.VALUE_NUMBER_INT || p.getIntValue() < 0)
            throw new IOException("Invalid tile metadata: index must be a nonnegative integer");
        return p.getIntValue();
    }

    private static String readString(JsonParser p) throws IOException {
        if (p.currentToken() != JsonToken.VALUE_STRING) throw new IOException("Invalid tile metadata: expected string");
        return p.getText();
    }

    private static List<String> readStrings(JsonParser p) throws IOException {
        if (p.currentToken() == JsonToken.VALUE_STRING) return List.of(p.getText());
        if (p.currentToken() != JsonToken.START_ARRAY) throw new IOException("Invalid tile metadata: expected string or array");
        List<String> values = new ArrayList<>();
        while (p.nextToken() != JsonToken.END_ARRAY) values.add(readString(p));
        return values;
    }

    private static int[] shapeCorners(String shape, List<String> terrain) throws IOException {
        int expected = shape.equals("solid") ? 1 : 2;
        if (terrain.size() != expected) throw new IOException("Invalid tile metadata: " + shape + " requires " + expected + " terrain values");
        int a = terrainCode(terrain.get(0)), b = expected == 1 ? a : terrainCode(terrain.get(1));
        if (expected == 2 && a == b) throw new IOException("Invalid tile metadata: mixed shape requires two different terrains");
        return switch (shape) {
            case "solid" -> new int[] {a, a, a, a};
            case "horizontal" -> new int[] {a, a, b, b};
            case "vertical" -> new int[] {a, b, a, b};
            case "top-left-small-rounded-corner" -> new int[] {b, a, a, a};
            case "top-right-small-rounded-corner" -> new int[] {a, b, a, a};
            case "bottom-left-small-rounded-corner" -> new int[] {a, a, b, a};
            case "bottom-right-small-rounded-corner" -> new int[] {a, a, a, b};
            case "bottom-left-and-top-right-small-rounded-corner" -> new int[] {a, b, b, a};
            case "top-left-and-bottom-right-small-rounded-corner" -> new int[] {b, a, a, b};
            case "top-left-big-rounded-corner" -> new int[] {b, a, a, a};
            case "top-right-big-rounded-corner" -> new int[] {a, b, a, a};
            case "bottom-left-big-rounded-corner" -> new int[] {a, a, b, a};
            case "bottom-right-big-rounded-corner" -> new int[] {a, a, a, b};
            default -> throw new IOException("Invalid tile metadata: unknown shape " + shape);
        };
    }

    private static int terrainCode(String value) throws IOException {
        for (int i = 0; i < TERRAIN.length; i++) if (TERRAIN[i].equals(value)) return i;
        throw new IOException("Invalid tile metadata: unknown terrain " + value);
    }

    private void invalid(String message) { throw new CommandLine.ParameterException(spec.commandLine(), message); }
}
