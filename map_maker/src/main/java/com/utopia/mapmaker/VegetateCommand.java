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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import javax.imageio.ImageIO;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

@Command(name = "vegetate", description = "Add clustered trees to a tessellated map.",
         mixinStandardHelpOptions = true)
final class VegetateCommand implements Callable<Integer> {
    @Spec CommandSpec spec;
    @Option(names = "--tiled-map", required = true, description = "Tessellated map JSON.") Path tiledMap;
    @Option(names = "--tile-metadata", defaultValue = "../src/main/resources/assets/tiles.json",
            description = "Tile definitions (default: ${DEFAULT-VALUE}).") Path tileMetadata;
    @Option(names = "--tile-image", defaultValue = "../src/main/resources/assets/tiles.png",
            description = "PNG tile sheet (default: ${DEFAULT-VALUE}).") Path tileImage;
    @Option(names = "--tile-size", description = "Tile size in image pixels; inferred if omitted.") Integer tileSize;
    @Option(names = "--output", defaultValue = "vegetation_map",
            description = "Output file base name (default: ${DEFAULT-VALUE}).") String output;
    @Option(names = "--forest-count", defaultValue = "6",
            description = "Number of forest centres (default: ${DEFAULT-VALUE}).") int forestCount;
    @Option(names = "--tree-coverage", defaultValue = "66",
            description = "Percent of solid grass cells covered by trees (default: ${DEFAULT-VALUE}).") double treeCoverage;
    @Option(names = "--seed", description = "Signed 64-bit seed; random if omitted.") Long seed;

    private static final JsonFactory JSON = new JsonFactory();
    private static final String[] TREE_PARTS = {
        "tree-canopy-left", "tree-canopy-right", "tree-trunk-left", "tree-trunk-right"
    };
    private static final int MAX_CELL_LAYERS = 5; // Background plus four overlapping trees.

    @Override public Integer call() throws IOException {
        if (forestCount < 1) invalid("--forest-count must be positive");
        if (!Double.isFinite(treeCoverage) || treeCoverage < 0 || treeCoverage > 100)
            invalid("--tree-coverage must be between 0 and 100");
        if (output == null || output.isBlank()) invalid("--output must not be blank");
        if (tileSize != null && tileSize < 1) invalid("--tile-size must be positive");
        Path result = Path.of(output + ".json");
        Path preview = Path.of(output + ".png");
        if (result.toAbsolutePath().normalize().equals(tiledMap.toAbsolutePath().normalize())
            || result.toAbsolutePath().normalize().equals(tileMetadata.toAbsolutePath().normalize())
            || result.toAbsolutePath().normalize().equals(tileImage.toAbsolutePath().normalize())
            || preview.toAbsolutePath().normalize().equals(tiledMap.toAbsolutePath().normalize())
            || preview.toAbsolutePath().normalize().equals(tileMetadata.toAbsolutePath().normalize())
            || preview.toAbsolutePath().normalize().equals(tileImage.toAbsolutePath().normalize()))
            invalid("Output must not overwrite an input file");

        int[][][] map;
        Map<Integer, Tile> tiles;
        BufferedImage sheet;
        try {
            map = readMap(tiledMap);
            tiles = readTiles(tileMetadata);
            sheet = ImageIO.read(tileImage.toFile());
            if (sheet == null) throw new IOException("Tile image is not a readable PNG: " + tileImage);
        } catch (IOException e) {
            throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage());
        }
        int[] tree = new int[TREE_PARTS.length];
        for (int i = 0; i < tree.length; i++) {
            int part = i;
            tree[i] = tiles.values().stream()
                .filter(tile -> !tile.background && TREE_PARTS[part].equals(tile.object))
                .mapToInt(tile -> tile.index).findFirst()
                .orElseThrow(() -> new CommandLine.ParameterException(spec.commandLine(),
                    "Missing foreground tile " + TREE_PARTS[part]));
        }
        int width = map[0].length, height = map.length;
        int maxIndex = tiles.keySet().stream().mapToInt(Integer::intValue).max().orElseThrow();
        int size = tileSize == null ? inferSize(sheet, maxIndex) : tileSize;
        if (sheet.getWidth() % size != 0 || sheet.getHeight() % size != 0
            || maxIndex >= (long) (sheet.getWidth() / size) * (sheet.getHeight() / size))
            invalid("Tile indices do not fit the tile image at size " + size);
        List<Integer> grass = new ArrayList<>();
        boolean[] solidGrass = new boolean[width * height];
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int[] cell = map[y][x];
            for (int i = 0; i < cell.length; i++) {
                if (cell[i] == -1 && i == 0) continue;
                Tile tile = tiles.get(cell[i]);
                if (tile == null || tile.background != (i == 0))
                    invalid("Invalid tile index " + cell[i] + " at " + x + ", " + y);
            }
            if (isGrass(cell, tiles)) {
                int location = y * width + x;
                grass.add(location);
                solidGrass[location] = true;
            }
        }
        int target = (int) Math.ceil(grass.size() * treeCoverage / 100.0);
        long effectiveSeed = seed == null ? ThreadLocalRandom.current().nextLong() : seed;
        SplittableRandom random = new SplittableRandom(effectiveSeed);
        int treeCount = 0;
        int coveredGrass = 0;
        if (target > 0) {
            if (grass.isEmpty()) invalid("No solid grass cells can hold trees");
            List<int[]> candidates = treeSites(map, tiles);
            if (candidates.isEmpty()) invalid("No complete tree sites are available");
            Forest[] forests = new Forest[forestCount];
            double baseSize = Math.sqrt((double) grass.size() / forestCount / (4 * Math.PI));
            for (int i = 0; i < forests.length; i++) {
                int centre = grass.get(random.nextInt(grass.size()));
                forests[i] = new Forest(centre % width, centre / width,
                    Math.max(1.0, baseSize * (0.7 + random.nextDouble() * 0.9)));
            }
            List<Site> sites = new ArrayList<>(candidates.size());
            for (int[] candidate : candidates) {
                double weight = 0;
                for (Forest forest : forests) {
                    double dx = candidate[0] + 0.5 - forest.x;
                    double dy = candidate[1] + 0.5 - forest.y;
                    weight = Math.max(weight,
                        Math.exp(-(dx * dx + dy * dy) / (2 * forest.size * forest.size)));
                }
                sites.add(new Site(candidate[0], candidate[1], weight * (0.8 + random.nextDouble() * 0.4)));
            }
            sites.sort(Comparator.comparingDouble(Site::score).reversed());
            boolean[] covered = new boolean[solidGrass.length];
            List<Site> selected = new ArrayList<>();
            for (Site site : sites) {
                selected.add(site);
                coveredGrass += cover(covered, solidGrass, site.y * width + site.x);
                coveredGrass += cover(covered, solidGrass, site.y * width + site.x + 1);
                coveredGrass += cover(covered, solidGrass, (site.y + 1) * width + site.x);
                coveredGrass += cover(covered, solidGrass, (site.y + 1) * width + site.x + 1);
                if (coveredGrass >= target) break;
            }
            if (coveredGrass < target)
                invalid("Requested coverage needs " + target + " solid grass cells, but only "
                    + coveredGrass + " can be covered by complete trees");
            // Later layers draw above earlier ones. Southern trees go on top;
            // even start columns take priority over odd columns on the same row.
            selected.sort(Comparator.comparingInt(Site::y)
                .thenComparingInt(site -> site.x % 2 == 0 ? 1 : 0)
                .thenComparingInt(Site::x));
            for (Site site : selected) {
                map[site.y][site.x] = append(map[site.y][site.x], tree[0]);
                map[site.y][site.x + 1] = append(map[site.y][site.x + 1], tree[1]);
                map[site.y + 1][site.x] = append(map[site.y + 1][site.x], tree[2]);
                map[site.y + 1][site.x + 1] = append(map[site.y + 1][site.x + 1], tree[3]);
            }
            treeCount = selected.size();
        }
        Path parent = result.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        writeMap(result, map);
        TessellateCommand.writeLayeredPng(preview, map, sheet, size);
        spec.commandLine().getOut().printf("Seed: %d%nTrees: %d%nCovered grass: %d/%d%nTiles JSON: %s%nPNG: %s%n",
            effectiveSeed, treeCount, coveredGrass, grass.size(), result, preview);
        return CommandLine.ExitCode.OK;
    }

    private void invalid(String message) {
        throw new CommandLine.ParameterException(spec.commandLine(), message);
    }

    private static boolean isGrass(int[] cell, Map<Integer, Tile> tiles) {
        if (cell.length != 1) return false;
        return hasSolidGrassBase(cell, tiles);
    }

    private static boolean hasSolidGrassBase(int[] cell, Map<Integer, Tile> tiles) {
        Tile tile = tiles.get(cell[0]);
        return tile != null && tile.background && "solid".equals(tile.shape)
            && tile.terrain != null && tile.terrain.equals(List.of("grass"));
    }

    private static int cover(boolean[] covered, boolean[] solidGrass, int location) {
        if (!solidGrass[location] || covered[location]) return 0;
        covered[location] = true;
        return 1;
    }

    private static boolean canHoldCanopy(int[] cell, Map<Integer, Tile> tiles) {
        if (isGrass(cell, tiles)) return true;
        if (cell.length != 1) return false;
        Tile tile = tiles.get(cell[0]);
        return tile != null && tile.background && tile.terrain != null
            && tile.terrain.contains("grass") && tile.terrain.contains("water");
    }

    private static List<int[]> treeSites(int[][][] map, Map<Integer, Tile> tiles) {
        List<int[]> sites = new ArrayList<>();
        int height = map.length, width = map[0].length;
        for (int y = 0; y + 1 < height; y++) for (int x = 0; x + 1 < width; x++)
            if (canHoldCanopy(map[y][x], tiles) && canHoldCanopy(map[y][x + 1], tiles)
                && isGrass(map[y + 1][x], tiles) && isGrass(map[y + 1][x + 1], tiles))
                sites.add(new int[] {x, y});
        return sites;
    }

    private static int[] append(int[] cell, int index) {
        int[] added = java.util.Arrays.copyOf(cell, cell.length + 1);
        added[cell.length] = index;
        return added;
    }

    private static int[][][] readMap(Path path) throws IOException {
        List<int[][]> rows = new ArrayList<>();
        try (JsonParser parser = JSON.createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IOException("Expected map rows in " + path);
            int width = -1;
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_ARRAY) throw new IOException("Invalid map row in " + path);
                List<int[]> row = new ArrayList<>();
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    if (parser.currentToken() == JsonToken.VALUE_NUMBER_INT) {
                        row.add(new int[] {parser.getIntValue()});
                        continue;
                    }
                    if (parser.currentToken() != JsonToken.START_ARRAY)
                        throw new IOException("Expected tile arrays in " + path);
                    List<Integer> cell = new ArrayList<>();
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT)
                            throw new IOException("Invalid tile index in " + path);
                        cell.add(parser.getIntValue());
                    }
                    if (cell.isEmpty() || cell.size() > MAX_CELL_LAYERS)
                        throw new IOException("Invalid tile count in " + path);
                    row.add(cell.stream().mapToInt(Integer::intValue).toArray());
                }
                if (width < 0) width = row.size();
                if (row.size() != width || width == 0 || (long) (rows.size() + 1) * width > 16_000_000)
                    throw new IOException("Invalid map dimensions in " + path);
                rows.add(row.toArray(new int[0][]));
            }
            if (rows.isEmpty() || parser.nextToken() != null) throw new IOException("Invalid map in " + path);
        }
        return rows.toArray(new int[0][][]);
    }

    private static Map<Integer, Tile> readTiles(Path path) throws IOException {
        Map<Integer, Tile> tiles = new HashMap<>();
        try (JsonParser parser = JSON.createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IOException("Invalid tile metadata");
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Invalid tile metadata");
                Integer index = null;
                List<String> terrain = null;
                String shape = null, object = null;
                boolean background = true;
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    String field = parser.currentName();
                    parser.nextToken();
                    switch (field) {
                        case "index" -> index = parser.getIntValue();
                        case "terrain" -> {
                            if (parser.currentToken() == JsonToken.VALUE_STRING) {
                                terrain = List.of(parser.getText());
                            } else if (parser.currentToken() == JsonToken.START_ARRAY) {
                                terrain = new ArrayList<>();
                                while (parser.nextToken() != JsonToken.END_ARRAY) {
                                    if (parser.currentToken() != JsonToken.VALUE_STRING)
                                        throw new IOException("Invalid tile terrain in " + path);
                                    terrain.add(parser.getText());
                                }
                            } else {
                                throw new IOException("Invalid tile terrain in " + path);
                            }
                        }
                        case "shape" -> shape = parser.getText();
                        case "object" -> object = parser.getText();
                        case "is_background" -> background = parser.getBooleanValue();
                        default -> parser.skipChildren();
                    }
                }
                if (index == null || tiles.put(index, new Tile(index, background, terrain, shape, object)) != null)
                    throw new IOException("Invalid or duplicate tile index in " + path);
            }
        }
        return tiles;
    }

    private static void writeMap(Path path, int[][][] map) throws IOException {
        try (BufferedWriter out = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            out.write("[\n");
            for (int y = 0; y < map.length; y++) {
                out.write("  [");
                for (int x = 0; x < map[y].length; x++) {
                    if (x > 0) out.write(", ");
                    out.write("[");
                    for (int i = 0; i < map[y][x].length; i++) {
                        if (i > 0) out.write(", ");
                        out.write(Integer.toString(map[y][x][i]));
                    }
                    out.write("]");
                }
                out.write(y + 1 == map.length ? "]\n" : "],\n");
            }
            out.write("]\n");
        }
    }

    private static int inferSize(BufferedImage sheet, int maxIndex) throws IOException {
        for (int size = Math.min(sheet.getWidth(), sheet.getHeight()); size >= 1; size--)
            if (sheet.getWidth() % size == 0 && sheet.getHeight() % size == 0
                && (long) (sheet.getWidth() / size) * (sheet.getHeight() / size) > maxIndex)
                return size;
        throw new IOException("Cannot infer tile size from image and metadata; supply --tile-size");
    }

    private record Tile(int index, boolean background, List<String> terrain, String shape, String object) {}
    private record Forest(int x, int y, double size) {}
    private record Site(int x, int y, double score) {}
}
