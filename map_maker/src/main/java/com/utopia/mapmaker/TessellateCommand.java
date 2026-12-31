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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
        int[][] water;
        byte[] roads;
        List<RoadNetworkIO.Segment> roadSegments;
        List<Tile> tiles;
        BufferedImage sheet;
        try {
            height = HeightMapIO.read(heightMap);
            water = readIntegerMap(waterMap, 1);
            roadSegments = RoadNetworkIO.readRoads(roadMap, height.width(), height.height());
            roads = RoadNetworkIO.rasterize(roadSegments,
                height.width(), height.height());
            tiles = readTiles(tileMetadata);
            sheet = ImageIO.read(tileImage.toFile());
            if (sheet == null) throw new IOException("Tile image is not a readable PNG: " + tileImage);
        } catch (IOException e) {
            throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage());
        }
        if (water.length != height.height() || water[0].length != height.width())
            invalid("Height and water maps must have the same dimensions");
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
                : roads[i] > 0 ? 1 : 0;
        }
        // There are no bridge or road-to-water tiles yet. Keep two source cells
        // clear around water so a small pond still resolves to water tiles.
        // Short gaps can then be routed around the water on dry land.
        int[] withRoads = source.clone();
        for (int y = 0; y < height.height(); y++) for (int x = 0; x < height.width(); x++) {
            if (withRoads[y * height.width() + x] != 1) continue;
            for (int dy = -2; dy <= 2 && source[y * height.width() + x] == 1; dy++)
                for (int dx = -2; dx <= 2; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx >= 0 && ny >= 0 && nx < height.width() && ny < height.height()
                        && withRoads[ny * height.width() + nx] == 2) {
                        source[y * height.width() + x] = 0;
                        break;
                    }
                }
        }
        reconnectRoadsAroundWater(source, roads, height.width(), height.height());
        int[] trimmedRoads = source.clone();
        boolean[] roadFill = new boolean[source.length];
        int sourceWidth = height.width(), sourceHeight = height.height();
        for (int y = 0; y + 1 < sourceHeight; y++) for (int x = 0; x + 1 < sourceWidth; x++) {
            int nw = source[y * sourceWidth + x], ne = source[y * sourceWidth + x + 1];
            int sw = source[(y + 1) * sourceWidth + x], se = source[(y + 1) * sourceWidth + x + 1];
            if (nw == 2 || ne == 2 || sw == 2 || se == 2) continue;
            int lower, upper;
            if (nw == se && nw == 0 && ne == sw && ne == 1) {
                lower = (y + 1) * sourceWidth + x + 1;
                upper = y * sourceWidth + x;
            } else if (nw == se && nw == 1 && ne == sw && ne == 0) {
                lower = (y + 1) * sourceWidth + x;
                upper = y * sourceWidth + x + 1;
            } else {
                lower = upper = -1;
            }
            if (lower < 0) continue;
            int fill = nearWater(source, sourceWidth, sourceHeight, lower)
                && !nearWater(source, sourceWidth, sourceHeight, upper) ? upper : lower;
            if (!nearWater(source, sourceWidth, sourceHeight, fill)
                && !isThreeWayRoadGap(source, sourceWidth, sourceHeight, fill)) roadFill[fill] = true;
        }
        for (int i = 0; i < source.length; i++) if (roadFill[i]) source[i] = 1;
        // A road that ends on a single diagonal source cell tapers to a point.
        // Complete its final 2x2 block so the far edge is a straight cap.
        squareDiagonalRoadEnds(source, trimmedRoads, sourceWidth, sourceHeight);
        simplifyRoadGeometry(source, sourceWidth, sourceHeight);
        boolean hasJunctionTiles = List.of("top-diagonal-corners", "bottom-diagonal-corners",
            "top-v-nick", "bottom-v-nick").stream().allMatch(shape ->
                tiles.stream().anyMatch(tile -> tile.shape.equals(shape)));
        repairRoadCheckerboards(source, sourceWidth, sourceHeight, hasJunctionTiles);
        // Shoreline trimming can leave a lone road pixel. Four rounded tiles
        // around it would render as a disconnected square of road.
        int[] connectedRoads = source.clone();
        for (int y = 0; y < sourceHeight; y++) for (int x = 0; x < sourceWidth; x++) {
            int pos = y * sourceWidth + x;
            if (connectedRoads[pos] != 1) continue;
            boolean connected = (x > 0 && connectedRoads[pos - 1] == 1)
                || (x + 1 < sourceWidth && connectedRoads[pos + 1] == 1)
                || (y > 0 && connectedRoads[pos - sourceWidth] == 1)
                || (y + 1 < sourceHeight && connectedRoads[pos + sourceWidth] == 1);
            if (!connected) source[pos] = 0;
        }
        boolean[] diagonalZone = new boolean[w * h];
        for (int y = 0; y + 1 < sourceHeight; y++) for (int x = 0; x + 1 < sourceWidth; x++) {
            int nw = source[y * sourceWidth + x], ne = source[y * sourceWidth + x + 1];
            int sw = source[(y + 1) * sourceWidth + x], se = source[(y + 1) * sourceWidth + x + 1];
            if (nw == 2 || ne == 2 || sw == 2 || se == 2) continue;
            int roadsInBlock = nw + ne + sw + se;
            if (roadsInBlock == 0 || roadsInBlock == 4) continue;
            if (roadsInBlock == 2 && !(nw == se && ne == sw)) continue;
            // A staircase turn has one or three road corners. Allow diagonal
            // pieces around it even when that slightly changes the road edge.
            int tileX = (x + 1) * tilesPerPixel - 1, tileY = (y + 1) * tilesPerPixel - 1;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int nx = tileX + dx, ny = tileY + dy;
                if (nx >= 0 && ny >= 0 && nx < w && ny < h) diagonalZone[ny * w + nx] = true;
            }
        }
        boolean[] northCornerZone = tilesPerPixel == 1
            && tiles.stream().anyMatch(tile -> tile.shape.equals("bottom-v"))
                ? northDiagonalCornerZone(trimmedRoads, w, h) : new boolean[w * h];
        // Each output tile uses its four source-grid corner terrains. At higher
        // resolution, boundaries occupy the last tile of each source pixel.
        int[][] domains = new int[w * h][];
        byte[] cornerKeys = new byte[w * h];
        Map<Integer, int[]> cache = new HashMap<>();
        Map<int[], int[]> regularDomains = new IdentityHashMap<>();
        Map<int[], int[]> northCornerDomains = new IdentityHashMap<>();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int nw = sample(source, height.width(), height.height(), x, y, tilesPerPixel);
            int ne = sample(source, height.width(), height.height(), x + 1, y, tilesPerPixel);
            int sw = sample(source, height.width(), height.height(), x, y + 1, tilesPerPixel);
            int se = sample(source, height.width(), height.height(), x + 1, y + 1, tilesPerPixel);
            int key = nw + 3 * ne + 9 * sw + 27 * se;
            boolean diagonal = diagonalZone[y * w + x];
            int gainMask = diagonal ? supportedRoadGain(source, sourceWidth, sourceHeight,
                x, y, tilesPerPixel) : 0;
            int cacheKey = key + (diagonal ? 81 * (gainMask + 1) : 0);
            int[] domain = cache.computeIfAbsent(cacheKey, k -> diagonal
                ? diagonalTiles(tiles, nw, ne, sw, se, gainMask)
                : matchingTiles(tiles, nw, ne, sw, se));
            domains[y * w + x] = northCornerZone[y * w + x]
                ? northCornerDomains.computeIfAbsent(domain,
                    candidates -> preferNonElbows(withoutNewV(candidates, tiles, true), tiles))
                : regularDomains.computeIfAbsent(domain,
                    candidates -> withoutNewV(candidates, tiles, false));
            cornerKeys[y * w + x] = (byte) key;
        }
        int[][] initialDomains = domains.clone();
        long effectiveSeed = seed == null ? ThreadLocalRandom.current().nextLong() : seed;
        int[] chosen = solve(tiles, domains, w, h, new SplittableRandom(effectiveSeed));
        // Restore exact terrain matching at gaps, then relax only neighbors
        // whose connectors actually block a tile at a remaining gap.
        for (int attempt = 0; attempt < 8; attempt++) {
            boolean changed = false;
            for (int pos = 0; pos < chosen.length; pos++) {
                if (chosen[pos] < 0)
                    changed |= restoreExactDomain(pos, diagonalZone, cornerKeys, domains, cache, tiles);
            }
            if (!changed) break;
            chosen = solve(tiles, domains, w, h, new SplittableRandom(effectiveSeed));
        }
        for (int attempt = 0; attempt < 4; attempt++) {
            boolean changed = false;
            for (int pos = 0; pos < chosen.length; pos++) {
                if (chosen[pos] >= 0) continue;
                changed |= relaxBlockingNeighbors(pos, chosen, domains, diagonalZone,
                    cornerKeys, cache, tiles, w, h);
            }
            if (!changed) break;
            chosen = solve(tiles, domains, w, h, new SplittableRandom(effectiveSeed));
        }
        improveRoadSymmetry(chosen, domains, tiles, w, h);
        fillMissingCorners(chosen, domains, tiles, w, h);
        fillMissingPatches(chosen, domains, initialDomains, cornerKeys, tiles, w, h);
        smoothDiagonalJoins(chosen, domains, initialDomains, tiles, w, h);
        extendDiagonalJoins(chosen, domains, initialDomains, tiles, w, h);
        removeStraightRoadNicks(chosen, tiles, w, h);
        removeConvexRoadBumps(chosen, tiles, w, h);
        removeSingleJoinNicks(chosen, tiles, w, h);
        removeJunctionNicks(chosen, tiles, w, h);
        if (hasJunctionTiles && tilesPerPixel == 1)
            preferVJunctions(chosen, domains, initialDomains, trimmedRoads, tiles, w, h);
        boolean vectorRoads = roadSegments.stream().anyMatch(segment -> segment.cells().length > 1);
        int[][] roadEdges = vectorRoads ? roadEdgeMasks(tiles, sheet, size) : null;
        int[] roadTiles = chosen;
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferCardinalJunctions(roadTiles, trimmedRoads, tiles, w, h));
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferCardinalRoadEnds(roadTiles, trimmedRoads, tiles, w, h));
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferCardinalCorners(roadTiles, trimmedRoads,
                    tiles, roadEdges, w, h));
        if (tilesPerPixel == 1 && !vectorRoads)
            preferNorthCornerTemplates(chosen, trimmedRoads, tiles, sheet, size, w, h);
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferObliqueCardinalJunctions(roadTiles, trimmedRoads,
                    tiles, roadEdges, w, h));
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferDiagonalJunctionPatterns(roadTiles, trimmedRoads,
                    tiles, roadEdges, w, h));
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferDiagonalSideCorners(roadTiles, trimmedRoads,
                    tiles, roadEdges, w, h));
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferDiagonalAdjustments(roadTiles, trimmedRoads,
                    tiles, sheet, size, roadEdges, w, h));
        if (tilesPerPixel == 1 && vectorRoads)
            applyIfRoadsStayConnected(chosen, roadEdges, w, h,
                () -> preferDiagonalRoadEnds(roadTiles, trimmedRoads,
                    tiles, roadEdges, w, h));
        Path parent = json.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        int missing = writeMissingLog(missingLog, domains, cornerKeys, chosen, w, h);
        writeJson(json, tiles, chosen, w, h);
        writePng(png, sheet, tiles, chosen, w, h, size);
        spec.commandLine().getOut().printf("Seed: %d%nTiles JSON: %s%nPNG: %s%nMissing tiles: %d%nMissing tile log: %s%n",
                                           effectiveSeed, json, png, missing, missingLog);
        return CommandLine.ExitCode.OK;
    }

    static void reconnectRoadsAroundWater(int[] source, byte[] originalRoads,
                                          int width, int height) {
        int[] labels = new int[source.length];
        Arrays.fill(labels, -1);
        int[] parents = new int[source.length];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        int components = 0;
        for (int start = 0; start < source.length; start++) {
            if (source[start] != 1 || labels[start] >= 0) continue;
            parents[components] = components;
            labels[start] = components;
            queue.add(start);
            while (!queue.isEmpty()) {
                int cell = queue.removeFirst(), x = cell % width, y = cell / width;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if ((dx == 0 && dy == 0) || nx < 0 || ny < 0
                        || nx >= width || ny >= height) continue;
                    int neighbor = ny * width + nx;
                    if (source[neighbor] == 1 && labels[neighbor] < 0) {
                        labels[neighbor] = components;
                        queue.add(neighbor);
                    }
                }
            }
            components++;
        }

        boolean[] visited = new boolean[source.length], nearby = new boolean[source.length];
        int[] previous = new int[source.length], distance = new int[source.length];
        int[] stamps = new int[source.length];
        int stamp = 0;
        for (int start = 0; start < source.length; start++) {
            if (originalRoads[start] == 0 || source[start] == 1 || visited[start]) continue;
            List<Integer> gap = new ArrayList<>();
            Set<Integer> endpoints = new HashSet<>();
            visited[start] = true;
            queue.add(start);
            while (!queue.isEmpty()) {
                int cell = queue.removeFirst(), x = cell % width, y = cell / width;
                gap.add(cell);
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if ((dx == 0 && dy == 0) || nx < 0 || ny < 0
                        || nx >= width || ny >= height) continue;
                    int neighbor = ny * width + nx;
                    if (source[neighbor] == 1) endpoints.add(neighbor);
                    else if (originalRoads[neighbor] != 0 && !visited[neighbor]) {
                        visited[neighbor] = true;
                        queue.add(neighbor);
                    }
                }
            }
            // A long water crossing needs a bridge tile. Only reroute short gaps.
            if (gap.size() > 12 || endpoints.size() < 2) continue;
            List<Integer> marked = new ArrayList<>();
            for (int cell : gap) {
                int x = cell % width, y = cell / width;
                for (int dy = -3; dy <= 3; dy++) for (int dx = -3; dx <= 3; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                    int neighbor = ny * width + nx;
                    if (!nearby[neighbor]) {
                        nearby[neighbor] = true;
                        marked.add(neighbor);
                    }
                }
            }
            List<int[]> pairs = new ArrayList<>();
            Integer[] ends = endpoints.toArray(new Integer[0]);
            for (int a = 0; a < ends.length; a++) for (int b = a + 1; b < ends.length; b++) {
                int dx = ends[a] % width - ends[b] % width;
                int dy = ends[a] / width - ends[b] / width;
                if (Math.max(Math.abs(dx), Math.abs(dy)) <= 8)
                    pairs.add(new int[] {ends[a], ends[b], dx * dx + dy * dy});
            }
            pairs.sort((a, b) -> Integer.compare(a[2], b[2]));
            for (int[] pair : pairs) {
                int first = labels[pair[0]], last = labels[pair[1]];
                if (first < 0 || last < 0 || roadRoot(parents, first) == roadRoot(parents, last))
                    continue;
                int[] route = shortLandDetour(source, width, height, pair[0], pair[1],
                    nearby, stamps, ++stamp, previous, distance);
                if (route == null) continue;
                for (int cell : route) {
                    if (labels[cell] >= 0) parents[roadRoot(parents, labels[cell])] = roadRoot(parents, first);
                    source[cell] = 1;
                }
                List<Integer> shoulder = new ArrayList<>();
                for (int cell : route) {
                    int x = cell % width, y = cell / width;
                    int best = -1, bestClearance = -1;
                    for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                        if (Math.abs(dx) + Math.abs(dy) != 1) continue;
                        int nx = x + dx, ny = y + dy;
                        if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                        int neighbor = ny * width + nx;
                        if (source[neighbor] != 0 || nearWater(source, width, height, neighbor))
                            continue;
                        int clearance = waterClearance(source, width, height, neighbor);
                        if (clearance > bestClearance) {
                            best = neighbor;
                            bestClearance = clearance;
                        }
                    }
                    if (best >= 0) shoulder.add(best);
                }
                for (int cell : shoulder) source[cell] = 1;
                parents[roadRoot(parents, last)] = roadRoot(parents, first);
            }
            for (int cell : marked) nearby[cell] = false;
        }
    }

    private static int roadRoot(int[] parents, int label) {
        while (parents[label] != label) {
            parents[label] = parents[parents[label]];
            label = parents[label];
        }
        return label;
    }

    private static int waterClearance(int[] source, int width, int height, int cell) {
        int x = cell % width, y = cell / width, clearance = 5;
        for (int dy = -4; dy <= 4; dy++) for (int dx = -4; dx <= 4; dx++) {
            int nx = x + dx, ny = y + dy;
            if (nx >= 0 && ny >= 0 && nx < width && ny < height
                && source[ny * width + nx] == 2)
                clearance = Math.min(clearance, Math.max(Math.abs(dx), Math.abs(dy)));
        }
        return clearance;
    }

    private static int[] shortLandDetour(int[] source, int width, int height,
                                         int start, int end, boolean[] nearby,
                                         int[] stamps, int stamp, int[] previous,
                                         int[] distance) {
        ArrayDeque<Integer> pending = new ArrayDeque<>();
        pending.add(start);
        stamps[start] = stamp;
        distance[start] = 0;
        while (!pending.isEmpty()) {
            int cell = pending.removeFirst();
            if (cell == end) {
                int[] route = new int[distance[cell] + 1];
                for (int i = route.length - 1; i >= 0; i--) {
                    route[i] = cell;
                    if (i > 0) cell = previous[cell];
                }
                return route;
            }
            if (distance[cell] == 16) continue;
            int x = cell % width, y = cell / width;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, ny = y + dy;
                if ((dx == 0 && dy == 0) || nx < 0 || ny < 0
                    || nx >= width || ny >= height) continue;
                int neighbor = ny * width + nx;
                if (!nearby[neighbor] || stamps[neighbor] == stamp || source[neighbor] == 2
                    || nearWater(source, width, height, neighbor)) continue;
                stamps[neighbor] = stamp;
                previous[neighbor] = cell;
                distance[neighbor] = distance[cell] + 1;
                pending.add(neighbor);
            }
        }
        return null;
    }

    static void squareDiagonalRoadEnds(int[] source, int[] trimmedRoads, int width, int height) {
        boolean[] endFill = new boolean[source.length];
        for (int y = 1; y + 1 < height; y++) for (int x = 1; x + 1 < width; x++) {
            int pos = y * width + x;
            if (trimmedRoads[pos] != 1) continue;
            int cardinal = (trimmedRoads[pos - 1] == 1 ? 1 : 0)
                + (trimmedRoads[pos + 1] == 1 ? 1 : 0)
                + (trimmedRoads[pos - width] == 1 ? 1 : 0)
                + (trimmedRoads[pos + width] == 1 ? 1 : 0);
            if (cardinal != 0) continue;
            int diagonal = 0, dx = 0, dy = 0;
            for (int yy = -1; yy <= 1; yy += 2) for (int xx = -1; xx <= 1; xx += 2)
                if (trimmedRoads[pos + yy * width + xx] == 1) {
                    diagonal++;
                    dx = xx;
                    dy = yy;
                }
            if (diagonal != 1) continue;
            int horizontal = pos + dx, vertical = pos + dy * width;
            if (source[horizontal] != 2 && source[vertical] != 2
                && !nearWater(source, width, height, horizontal)
                && !nearWater(source, width, height, vertical)) {
                endFill[horizontal] = true;
                endFill[vertical] = true;
            }
        }
        for (int i = 0; i < source.length; i++) if (endFill[i]) source[i] = 1;
    }

    static void simplifyRoadGeometry(int[] source, int width, int height) {
        int[] original = source.clone();
        for (int y = 1; y + 1 < height; y++) for (int x = 1; x + 1 < width; x++) {
            int pos = y * width + x;
            if (original[pos] != 0 || nearWater(original, width, height, pos)) continue;
            int neighbors = (original[pos - 1] == 1 ? 1 : 0)
                + (original[pos + 1] == 1 ? 1 : 0)
                + (original[pos - width] == 1 ? 1 : 0)
                + (original[pos + width] == 1 ? 1 : 0);
            if (neighbors >= 3 && !isThreeWayRoadGap(original, width, height, pos)) source[pos] = 1;
        }
        trimStraightRoadLeadIns(source, width, height);
    }

    private static void trimStraightRoadLeadIns(int[] source, int width, int height) {
        int[] original = source.clone();
        for (int y = 2; y + 2 < height; y++) for (int x = 2; x + 2 < width; x++) {
            int pos = y * width + x;
            if (original[pos] != 1 || nearWater(original, width, height, pos)) continue;
            boolean trim = false;
            for (int horizontal : new int[] {-1, 1}) {
                if (original[pos - horizontal] == 1 || original[pos + horizontal] != 1
                    || !hasRoadRun(original, width, pos + horizontal, 1)) continue;
                for (int vertical : new int[] {-1, 1})
                    if (original[pos + vertical * width] == 1
                        && original[pos + horizontal + vertical * width] == 1
                        && original[pos - vertical * width] != 1) trim = true;
            }
            for (int vertical : new int[] {-1, 1}) {
                if (original[pos - vertical * width] == 1 || original[pos + vertical * width] != 1
                    || !hasRoadRun(original, width, pos + vertical * width, width)) continue;
                for (int horizontal : new int[] {-1, 1})
                    if (original[pos + horizontal] == 1
                        && original[pos + horizontal + vertical * width] == 1
                        && original[pos - horizontal] != 1) trim = true;
            }
            if (trim && !createsRoadCheckerboard(original, width, pos)) source[pos] = 0;
        }
    }

    private static boolean createsRoadCheckerboard(int[] source, int width, int removed) {
        for (int dy = -1; dy <= 0; dy++) for (int dx = -1; dx <= 0; dx++) {
            int northwest = removed + dy * width + dx;
            int nw = northwest == removed ? 0 : source[northwest];
            int ne = northwest + 1 == removed ? 0 : source[northwest + 1];
            int sw = northwest + width == removed ? 0 : source[northwest + width];
            int se = northwest + width + 1 == removed ? 0 : source[northwest + width + 1];
            if ((nw == 1 && se == 1 && ne == 0 && sw == 0)
                || (ne == 1 && sw == 1 && nw == 0 && se == 0)) return true;
        }
        return false;
    }

    private static void repairRoadCheckerboards(int[] source, int width, int height,
                                                 boolean hasJunctionTiles) {
        int[] original = source.clone();
        boolean[] fill = new boolean[source.length];
        for (int y = 0; y + 1 < height; y++) for (int x = 0; x + 1 < width; x++) {
            int nw = y * width + x, ne = nw + 1, sw = nw + width, se = sw + 1;
            int candidate = -1;
            if (original[nw] == 1 && original[se] == 1
                && original[ne] == 0 && original[sw] == 0) candidate = sw;
            else if (original[ne] == 1 && original[sw] == 1
                && original[nw] == 0 && original[se] == 0) candidate = se;
            if (candidate >= 0 && !nearWater(original, width, height, candidate)
                && (hasJunctionTiles || !isThreeWayRoadGap(original, width, height, candidate)))
                fill[candidate] = true;
        }
        for (int i = 0; i < source.length; i++) if (fill[i]) source[i] = 1;
    }

    private static boolean isThreeWayRoadGap(int[] source, int width, int height, int pos) {
        int x = pos % width, y = pos / width;
        if (x == 0 || y == 0 || x + 1 == width || y + 1 == height || source[pos] != 0)
            return false;
        int neighbors = (source[pos - 1] == 1 ? 1 : 0)
            + (source[pos + 1] == 1 ? 1 : 0)
            + (source[pos - width] == 1 ? 1 : 0)
            + (source[pos + width] == 1 ? 1 : 0);
        // Keep the first pass narrow where possible. The final checkerboard
        // repair fills any remaining gap so diagonal junctions stay connected.
        return neighbors >= 3 && source[pos - width] == 1;
    }

    private static boolean hasRoadRun(int[] source, int width, int pos, int step) {
        if (source[pos] != 1) return false;
        int x = pos % width, y = pos / width, length = 1;
        for (int direction : new int[] {-1, 1}) {
            for (int distance = 1; distance <= 3; distance++) {
                int nx = x + (step == 1 ? direction * distance : 0);
                int ny = y + (step == width ? direction * distance : 0);
                if (nx < 0 || ny < 0 || nx >= width || ny >= source.length / width
                    || source[pos + direction * distance * step] != 1) break;
                length++;
            }
        }
        return length >= 4;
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

    private static int supportedRoadGain(int[] source, int w, int h, int x, int y, int scale) {
        int mask = 0;
        for (int corner = 0; corner < 4; corner++) {
            int sx = Math.min((x + (corner % 2)) / scale, w - 1);
            int sy = Math.min((y + (corner / 2)) / scale, h - 1);
            if (source[sy * w + sx] != 0) continue;
            int roads = (sx > 0 && source[sy * w + sx - 1] == 1 ? 1 : 0)
                + (sx + 1 < w && source[sy * w + sx + 1] == 1 ? 1 : 0)
                + (sy > 0 && source[(sy - 1) * w + sx] == 1 ? 1 : 0)
                + (sy + 1 < h && source[(sy + 1) * w + sx] == 1 ? 1 : 0);
            if (roads >= 2) mask |= 1 << corner;
        }
        return mask;
    }

    private static boolean nearWater(int[] source, int width, int height, int cell) {
        int x = cell % width, y = cell / width;
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
            int nx = x + dx, ny = y + dy;
            if (nx >= 0 && ny >= 0 && nx < width && ny < height
                && source[ny * width + nx] == 2) return true;
        }
        return false;
    }

    private static boolean restoreExactDomain(int pos, boolean[] diagonalZone, byte[] cornerKeys,
                                              int[][] domains, Map<Integer, int[]> cache,
                                              List<Tile> tiles) {
        if (!diagonalZone[pos]) return false;
        diagonalZone[pos] = false;
        int key = Byte.toUnsignedInt(cornerKeys[pos]);
        int nw = key % 3, ne = (key / 3) % 3;
        int sw = (key / 9) % 3, se = (key / 27) % 3;
        domains[pos] = cache.computeIfAbsent(key,
            k -> matchingTiles(tiles, nw, ne, sw, se));
        return true;
    }

    private static boolean relaxBlockingNeighbors(int pos, int[] chosen, int[][] domains,
                                                   boolean[] diagonalZone, byte[] cornerKeys,
                                                   Map<Integer, int[]> cache, List<Tile> tiles,
                                                   int w, int h) {
        int x = pos % w, y = pos / w;
        int[] neighbors = {y > 0 ? pos - w : -1, x + 1 < w ? pos + 1 : -1,
            y + 1 < h ? pos + w : -1, x > 0 ? pos - 1 : -1};
        int bestMask = 0, bestCount = Integer.MAX_VALUE;
        for (int candidate : domains[pos]) {
            Tile tile = tiles.get(candidate);
            int blockers = 0;
            boolean possible = true;
            for (int side = 0; side < 4; side++) {
                int neighbor = neighbors[side];
                if (neighbor < 0) continue;
                String connector = tile.connectors[side];
                int opposite = (side + 2) % 4;
                boolean matches = chosen[neighbor] >= 0
                    ? connector.equals(tiles.get(chosen[neighbor]).connectors[opposite])
                    : hasConnector(tiles, domains[neighbor], opposite, connector);
                if (matches) continue;
                if (!diagonalZone[neighbor]) {
                    possible = false;
                    break;
                }
                blockers |= 1 << side;
            }
            int count = Integer.bitCount(blockers);
            if (possible && count > 0 && count < bestCount) {
                bestMask = blockers;
                bestCount = count;
            }
        }
        boolean changed = false;
        for (int side = 0; side < 4; side++) {
            if ((bestMask & (1 << side)) != 0)
                changed |= restoreExactDomain(neighbors[side], diagonalZone,
                    cornerKeys, domains, cache, tiles);
        }
        return changed;
    }

    private static void improveRoadSymmetry(int[] chosen, int[][] domains,
                                            List<Tile> tiles, int w, int h) {
        for (int pass = 0; pass < 2; pass++) {
            boolean changed = false;
            for (int pos = 0; pos < chosen.length; pos++) {
                if (chosen[pos] < 0 || !isRoundedRoad(tiles.get(chosen[pos]))) continue;
                int x = pos % w, y = pos / w;
                int[] neighbors = {y > 0 ? pos - w : -1, x + 1 < w ? pos + 1 : -1,
                    y + 1 < h ? pos + w : -1, x > 0 ? pos - 1 : -1};
                boolean nearDiagonal = false;
                for (int neighbor : neighbors)
                    if (neighbor >= 0 && chosen[neighbor] >= 0
                        && isDiagonalRoad(tiles.get(chosen[neighbor]))) nearDiagonal = true;
                if (!nearDiagonal) continue;
                for (int candidate : domains[pos]) {
                    if (!isDiagonalRoad(tiles.get(candidate))) continue;
                    int[] replacements = {-1, -1, -1, -1};
                    boolean possible = true;
                    int deltaDiagonal = 1, deltaRounded = -1;
                    for (int side = 0; side < 4; side++) {
                        int neighbor = neighbors[side];
                        if (neighbor < 0 || chosen[neighbor] < 0) continue;
                        if (tiles.get(candidate).connectors[side].equals(
                            tiles.get(chosen[neighbor]).connectors[(side + 2) % 4])) continue;
                        int replacement = -1;
                        for (int option : domains[neighbor]) {
                            if (matchesNeighbors(option, neighbor, pos, candidate,
                                chosen, tiles, w, h)) {
                                replacement = option;
                                break;
                            }
                        }
                        if (replacement < 0) { possible = false; break; }
                        replacements[side] = replacement;
                        deltaDiagonal += (isDiagonalRoad(tiles.get(replacement)) ? 1 : 0)
                            - (isDiagonalRoad(tiles.get(chosen[neighbor])) ? 1 : 0);
                        deltaRounded += (isRoundedRoad(tiles.get(replacement)) ? 1 : 0)
                            - (isRoundedRoad(tiles.get(chosen[neighbor])) ? 1 : 0);
                    }
                    if (!possible || deltaDiagonal <= 0 || deltaRounded > 0) continue;
                    chosen[pos] = candidate;
                    for (int side = 0; side < 4; side++)
                        if (replacements[side] >= 0) chosen[neighbors[side]] = replacements[side];
                    changed = true;
                    break;
                }
            }
            if (!changed) break;
        }
    }

    private static void fillMissingCorners(int[] chosen, int[][] domains,
                                           List<Tile> tiles, int w, int h) {
        for (int pass = 0; pass < 4; pass++) {
            boolean changed = false;
            for (int pos = 0; pos < chosen.length; pos++) {
                if (chosen[pos] >= 0) continue;
                int x = pos % w, y = pos / w;
                int[] neighbors = {y > 0 ? pos - w : -1, x + 1 < w ? pos + 1 : -1,
                    y + 1 < h ? pos + w : -1, x > 0 ? pos - 1 : -1};
                for (int preference = 0; preference < 2 && chosen[pos] < 0; preference++) {
                    for (int candidate : domains[pos]) {
                        if (isDiagonalRoad(tiles.get(candidate)) != (preference == 0)) continue;
                        int[] replacements = {-1, -1, -1, -1};
                        boolean possible = true;
                        for (int side = 0; side < 4; side++) {
                            int neighbor = neighbors[side];
                            if (neighbor < 0 || chosen[neighbor] < 0) continue;
                            if (tiles.get(candidate).connectors[side].equals(
                                tiles.get(chosen[neighbor]).connectors[(side + 2) % 4])) continue;
                            int replacement = -1;
                            for (int replacementPreference = 0; replacementPreference < 2
                                && replacement < 0; replacementPreference++) {
                                for (int option : domains[neighbor]) {
                                    if (isDiagonalRoad(tiles.get(option)) != (replacementPreference == 0))
                                        continue;
                                    if (matchesNeighbors(option, neighbor, pos, candidate,
                                        chosen, tiles, w, h)) {
                                        replacement = option;
                                        break;
                                    }
                                }
                            }
                            if (replacement < 0) { possible = false; break; }
                            replacements[side] = replacement;
                        }
                        if (!possible) continue;
                        chosen[pos] = candidate;
                        for (int side = 0; side < 4; side++)
                            if (replacements[side] >= 0) chosen[neighbors[side]] = replacements[side];
                        changed = true;
                        break;
                    }
                }
            }
            if (!changed) break;
        }
    }

    private static void fillMissingPatches(int[] chosen, int[][] domains, int[][] initialDomains,
                                           byte[] cornerKeys, List<Tile> tiles, int w, int h) {
        for (int pos = 0; pos < chosen.length; pos++) {
            if (chosen[pos] >= 0 || domains[pos].length == 0) continue;
            int key = Byte.toUnsignedInt(cornerKeys[pos]);
            int nw = key % 3, ne = (key / 3) % 3;
            int sw = (key / 9) % 3, se = (key / 27) % 3;
            if (nw == 2 || ne == 2 || sw == 2 || se == 2) continue;
            int roads = nw + ne + sw + se;
            if (roads != 1 && roads != 3) continue;
            for (int radius = 2; radius <= 3 && chosen[pos] < 0; radius++)
                tryPatch(pos, radius, false, chosen, domains, initialDomains, tiles, w, h);
        }
    }

    private static void smoothDiagonalJoins(int[] chosen, int[][] domains,
                                            int[][] initialDomains, List<Tile> tiles,
                                            int w, int h) {
        for (int pass = 0; pass < 2; pass++) {
            boolean changed = false;
            for (int pos = 0; pos < chosen.length; pos++) {
                if (chosen[pos] < 0 || !isRoundedRoad(tiles.get(chosen[pos]))) continue;
                int x = pos % w, y = pos / w;
                boolean nearConvex = false, nearStraight = false, nearDiagonal = false;
                for (int dy = -2; dy <= 2; dy++)
                    for (int dx = -2; dx <= 2; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if (nx >= 0 && ny >= 0 && nx < w && ny < h) {
                            int nearby = chosen[ny * w + nx];
                            if (nearby >= 0) {
                                Tile tile = tiles.get(nearby);
                                if (Math.abs(dx) <= 1 && Math.abs(dy) <= 1) {
                                    nearConvex |= tile.shape.endsWith("-convex-elbow");
                                    nearStraight |= isStraightRoad(tile);
                                }
                                nearDiagonal |= isDiagonalRoad(tile)
                                    || tile.shape.endsWith("-v-nick");
                            }
                        }
                    }
                if (!nearDiagonal && !nearConvex) continue;
                if (tryPatch(pos, 2, true, chosen, domains, initialDomains, tiles, w, h)
                    || tryPatch(pos, 3, true, chosen, domains, initialDomains, tiles, w, h)
                    || tryPatch(pos, 4, true, chosen, domains, initialDomains, tiles, w, h)
                    || tryPatch(pos, 5, true, chosen, domains, initialDomains, tiles, w, h))
                    changed = true;
            }
            if (!changed) break;
        }
    }

    private static void extendDiagonalJoins(int[] chosen, int[][] domains,
                                            int[][] initialDomains, List<Tile> tiles,
                                            int w, int h) {
        int[] initial = chosen.clone();
        for (int pos = 0; pos < chosen.length; pos++) {
            int selected = initial[pos];
            if (selected < 0 || !isStraightRoad(tiles.get(selected))) continue;
            int x = pos % w, y = pos / w;
            boolean nearConvex = false, nearDiagonal = false;
            for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int neighbor = initial[ny * w + nx];
                if (neighbor < 0) continue;
                String shape = tiles.get(neighbor).shape;
                if (Math.abs(dx) <= 1 && Math.abs(dy) <= 1
                    && shape.endsWith("-convex-elbow")) nearConvex = true;
                if (isDiagonalRoad(tiles.get(neighbor)) || shape.endsWith("-v-nick"))
                    nearDiagonal = true;
            }
            if (!nearConvex || !nearDiagonal || chosen[pos] != selected) continue;
            if (tryPatch(pos, 2, true, chosen, domains, initialDomains, tiles, w, h)) continue;
            tryPatch(pos, 3, true, chosen, domains, initialDomains, tiles, w, h);
        }
    }

    private static void removeStraightRoadNicks(int[] chosen, List<Tile> tiles, int w, int h) {
        for (int y = 0; y < h; y++) for (int x = 0; x + 1 < w; x++) {
            int leftIndex = chosen[y * w + x], rightIndex = chosen[y * w + x + 1];
            if (leftIndex < 0 || rightIndex < 0) continue;
            Tile left = tiles.get(leftIndex), right = tiles.get(rightIndex);
            if (!left.shape.endsWith("-horizontal-convex-elbow")
                || !right.shape.endsWith("-horizontal-convex-elbow")
                || !left.connectors[1].equals(right.connectors[3])) continue;
            for (int candidate = 0; candidate < tiles.size(); candidate++) {
                Tile straight = tiles.get(candidate);
                if (!straight.shape.equals("horizontal")) continue;
                if (left.connectors[0].equals(straight.connectors[0])
                    && right.connectors[0].equals(straight.connectors[0])
                    && left.connectors[2].equals(straight.connectors[2])
                    && right.connectors[2].equals(straight.connectors[2])
                    && left.connectors[3].equals(straight.connectors[3])
                    && right.connectors[1].equals(straight.connectors[1])
                    && !left.connectors[1].equals(straight.connectors[1])) {
                    chosen[y * w + x] = candidate;
                    chosen[y * w + x + 1] = candidate;
                    break;
                }
            }
        }
        for (int y = 0; y + 1 < h; y++) for (int x = 0; x < w; x++) {
            int topIndex = chosen[y * w + x], bottomIndex = chosen[(y + 1) * w + x];
            if (topIndex < 0 || bottomIndex < 0) continue;
            Tile top = tiles.get(topIndex), bottom = tiles.get(bottomIndex);
            if (!top.shape.endsWith("-vertical-convex-elbow")
                || !bottom.shape.endsWith("-vertical-convex-elbow")
                || !top.connectors[2].equals(bottom.connectors[0])) continue;
            for (int candidate = 0; candidate < tiles.size(); candidate++) {
                Tile straight = tiles.get(candidate);
                if (!straight.shape.equals("vertical")) continue;
                if (top.connectors[1].equals(straight.connectors[1])
                    && bottom.connectors[1].equals(straight.connectors[1])
                    && top.connectors[3].equals(straight.connectors[3])
                    && bottom.connectors[3].equals(straight.connectors[3])
                    && top.connectors[0].equals(straight.connectors[0])
                    && bottom.connectors[2].equals(straight.connectors[2])
                    && !top.connectors[2].equals(straight.connectors[2])) {
                    chosen[y * w + x] = candidate;
                    chosen[(y + 1) * w + x] = candidate;
                    break;
                }
            }
        }
        // A nick can also have one or two straight tiles between its elbows.
        // Replace the entire run only when every outside connector remains
        // identical, so adjacent tiles still fit.
        for (int axis = 0; axis < 2; axis++) {
            int length = axis == 0 ? w : h, lanes = axis == 0 ? h : w;
            for (int lane = 0; lane < lanes; lane++) for (int start = 0; start < length; start++)
                for (int run = 3; run <= 4 && start + run <= length; run++) {
                    int first = axis == 0 ? lane * w + start : start * w + lane;
                    int last = first + (run - 1) * (axis == 0 ? 1 : w);
                    if (chosen[first] < 0 || chosen[last] < 0) continue;
                    String elbowSuffix = axis == 0 ? "-horizontal-convex-elbow" : "-vertical-convex-elbow";
                    if (!tiles.get(chosen[first]).shape.endsWith(elbowSuffix)
                        || !tiles.get(chosen[last]).shape.endsWith(elbowSuffix)) continue;
                    int along = axis == 0 ? 1 : 2, opposite = axis == 0 ? 3 : 0;
                    int sideA = axis == 0 ? 0 : 3, sideB = axis == 0 ? 2 : 1;
                    for (int candidate = 0; candidate < tiles.size(); candidate++) {
                        Tile straight = tiles.get(candidate);
                        if (!straight.shape.equals(axis == 0 ? "horizontal" : "vertical")) continue;
                        if (!tiles.get(chosen[first]).connectors[opposite].equals(straight.connectors[opposite])
                            || !tiles.get(chosen[last]).connectors[along].equals(straight.connectors[along]))
                            continue;
                        boolean fits = true;
                        for (int offset = 0; offset < run; offset++) {
                            int pos = first + offset * (axis == 0 ? 1 : w);
                            if (chosen[pos] < 0 || !tiles.get(chosen[pos]).connectors[sideA].equals(straight.connectors[sideA])
                                || !tiles.get(chosen[pos]).connectors[sideB].equals(straight.connectors[sideB])) {
                                fits = false;
                                break;
                            }
                        }
                        if (!fits) continue;
                        for (int offset = 0; offset < run; offset++)
                            chosen[first + offset * (axis == 0 ? 1 : w)] = candidate;
                        break;
                    }
                }
        }
    }

    static void removeConvexRoadBumps(int[] chosen, List<Tile> tiles, int w, int h) {
        for (int axis = 0; axis < 2; axis++) {
            int lanes = axis == 0 ? h : w, length = axis == 0 ? w : h;
            int step = axis == 0 ? 1 : w;
            int forward = axis == 0 ? 1 : 2, back = axis == 0 ? 3 : 0;
            int sideA = axis == 0 ? 0 : 3, sideB = axis == 0 ? 2 : 1;
            String straightShape = axis == 0 ? "horizontal" : "vertical";
            String convexSuffix = axis == 0 ? "-horizontal-convex-elbow" : "-vertical-convex-elbow";
            for (int lane = 0; lane < lanes; lane++) for (int start = 0; start + 3 < length; start++) {
                int first = axis == 0 ? lane * w + start : start * w + lane;
                int second = first + step, third = second + step, last = third + step;
                if (chosen[first] < 0 || chosen[second] < 0
                    || chosen[third] < 0 || chosen[last] < 0) continue;
                int[] positions = {first, second, third, last};
                Tile[] old = new Tile[4];
                for (int i = 0; i < 4; i++) old[i] = tiles.get(chosen[positions[i]]);
                if (!old[1].shape.endsWith(convexSuffix) || !old[2].shape.endsWith(convexSuffix))
                    continue;
                boolean replaced = false;
                for (int middle = 0; middle < tiles.size() && !replaced; middle++) {
                    Tile straight = tiles.get(middle);
                    if (!straight.shape.equals(straightShape)
                        || !straight.connectors[forward].equals(straight.connectors[back])) continue;
                    boolean sidesFit = true;
                    for (int i = 1; i <= 2; i++)
                        sidesFit &= old[i].connectors[sideA].equals(straight.connectors[sideA])
                            && old[i].connectors[sideB].equals(straight.connectors[sideB]);
                    if (!sidesFit) continue;
                    for (int leading = 0; leading < tiles.size() && !replaced; leading++) {
                        Tile a = tiles.get(leading);
                        if (!isDiagonalRoad(a) || a.shape.endsWith("-convex-elbow")
                            || !a.connectors[back].equals(old[0].connectors[back])
                            || !a.connectors[forward].equals(straight.connectors[back])
                            || !a.connectors[sideA].equals(old[0].connectors[sideA])
                            || !a.connectors[sideB].equals(old[0].connectors[sideB])) continue;
                        for (int trailing = 0; trailing < tiles.size(); trailing++) {
                            Tile b = tiles.get(trailing);
                            if (!isDiagonalRoad(b) || b.shape.endsWith("-convex-elbow")
                                || !b.connectors[back].equals(straight.connectors[forward])
                                || !b.connectors[forward].equals(old[3].connectors[forward])
                                || !b.connectors[sideA].equals(old[3].connectors[sideA])
                                || !b.connectors[sideB].equals(old[3].connectors[sideB])) continue;
                            chosen[positions[0]] = leading;
                            chosen[positions[1]] = middle;
                            chosen[positions[2]] = middle;
                            chosen[positions[3]] = trailing;
                            replaced = true;
                            break;
                        }
                    }
                }
            }
        }
    }

    static void removeSingleJoinNicks(int[] chosen, List<Tile> tiles, int w, int h) {
        for (int axis = 0; axis < 2; axis++) {
            int lanes = axis == 0 ? h : w, length = axis == 0 ? w : h;
            int step = axis == 0 ? 1 : w;
            int forward = axis == 0 ? 1 : 2, back = axis == 0 ? 3 : 0;
            int sideA = axis == 0 ? 0 : 3, sideB = axis == 0 ? 2 : 1;
            String straight = axis == 0 ? "horizontal" : "vertical";
            String convex = "-" + straight + "-convex-elbow";
            String concave = "-" + straight + "-concave-elbow";
            for (int lane = 0; lane < lanes; lane++) for (int start = 0; start + 1 < length; start++) {
                int first = axis == 0 ? lane * w + start : start * w + lane;
                int second = first + step;
                if (chosen[first] < 0 || chosen[second] < 0) continue;
                Tile a = tiles.get(chosen[first]), b = tiles.get(chosen[second]);
                boolean convexFirst = a.shape.endsWith(convex);
                if (convexFirst == b.shape.endsWith(convex)) continue;
                if (!(convexFirst ? b : a).shape.endsWith("-diagonal-corner")) continue;
                boolean replaced = false;
                for (int ai = 0; ai < tiles.size() && !replaced; ai++) {
                    Tile replacementA = tiles.get(ai);
                    if (!(convexFirst ? replacementA.shape.equals(straight)
                        : replacementA.shape.endsWith(concave))
                        || !replacementA.connectors[back].equals(a.connectors[back])
                        || !replacementA.connectors[sideA].equals(a.connectors[sideA])
                        || !replacementA.connectors[sideB].equals(a.connectors[sideB])) continue;
                    for (int bi = 0; bi < tiles.size(); bi++) {
                        Tile replacementB = tiles.get(bi);
                        if (!(convexFirst ? replacementB.shape.endsWith(concave)
                            : replacementB.shape.equals(straight))
                            || !replacementB.connectors[forward].equals(b.connectors[forward])
                            || !replacementB.connectors[sideA].equals(b.connectors[sideA])
                            || !replacementB.connectors[sideB].equals(b.connectors[sideB])
                            || !replacementA.connectors[forward].equals(replacementB.connectors[back]))
                            continue;
                        chosen[first] = ai;
                        chosen[second] = bi;
                        replaced = true;
                        break;
                    }
                }
            }
        }
    }

    static void removeJunctionNicks(int[] chosen, List<Tile> tiles, int w, int h) {
        for (int y = 0; y < h; y++) for (int x = 0; x + 1 < w; x++) {
            int leftPos = y * w + x, rightPos = leftPos + 1;
            if (chosen[leftPos] < 0 || chosen[rightPos] < 0) continue;
            Tile left = tiles.get(chosen[leftPos]), right = tiles.get(chosen[rightPos]);
            boolean concaveLeft = left.shape.endsWith("-vertical-concave-elbow");
            if (concaveLeft == right.shape.endsWith("-vertical-concave-elbow")) continue;
            if (!(concaveLeft ? right : left).shape.endsWith("-horizontal-convex-elbow")) continue;
            boolean replaced = false;
            for (int li = 0; li < tiles.size() && !replaced; li++) {
                Tile newLeft = tiles.get(li);
                if (!(concaveLeft ? newLeft.shape.endsWith("-small-rounded-corner")
                    : newLeft.shape.equals("horizontal"))
                    || !newLeft.connectors[0].equals(left.connectors[0])
                    || !newLeft.connectors[2].equals(left.connectors[2])
                    || !newLeft.connectors[3].equals(left.connectors[3])) continue;
                for (int ri = 0; ri < tiles.size(); ri++) {
                    Tile newRight = tiles.get(ri);
                    if (!(concaveLeft ? newRight.shape.equals("horizontal")
                        : newRight.shape.endsWith("-small-rounded-corner"))
                        || !newRight.connectors[0].equals(right.connectors[0])
                        || !newRight.connectors[1].equals(right.connectors[1])
                        || !newRight.connectors[2].equals(right.connectors[2])
                        || !newLeft.connectors[1].equals(newRight.connectors[3])) continue;
                    chosen[leftPos] = li;
                    chosen[rightPos] = ri;
                    replaced = true;
                    break;
                }
            }
        }
        // The same nick can run vertically where a horizontal branch meets a
        // vertical road. Replace the elbow pair with a rounded corner and a
        // straight edge while retaining every connector on the outside.
        for (int y = 0; y + 1 < h; y++) for (int x = 0; x < w; x++) {
            int topPos = y * w + x, bottomPos = topPos + w;
            if (chosen[topPos] < 0 || chosen[bottomPos] < 0) continue;
            Tile top = tiles.get(chosen[topPos]), bottom = tiles.get(chosen[bottomPos]);
            boolean convexTop = top.shape.endsWith("-vertical-convex-elbow");
            if (convexTop == bottom.shape.endsWith("-vertical-convex-elbow")) continue;
            if (!(convexTop ? bottom : top).shape.endsWith("-horizontal-concave-elbow"))
                continue;
            boolean replaced = false;
            for (int ti = 0; ti < tiles.size() && !replaced; ti++) {
                Tile newTop = tiles.get(ti);
                if (!(convexTop ? newTop.shape.equals("vertical")
                    : newTop.shape.endsWith("-small-rounded-corner"))
                    || !newTop.connectors[0].equals(top.connectors[0])
                    || !newTop.connectors[1].equals(top.connectors[1])
                    || !newTop.connectors[3].equals(top.connectors[3])) continue;
                for (int bi = 0; bi < tiles.size(); bi++) {
                    Tile newBottom = tiles.get(bi);
                    if (!(convexTop ? newBottom.shape.endsWith("-small-rounded-corner")
                        : newBottom.shape.equals("vertical"))
                        || !newBottom.connectors[1].equals(bottom.connectors[1])
                        || !newBottom.connectors[2].equals(bottom.connectors[2])
                        || !newBottom.connectors[3].equals(bottom.connectors[3])
                        || !newTop.connectors[2].equals(newBottom.connectors[0])) continue;
                    chosen[topPos] = ti;
                    chosen[bottomPos] = bi;
                    replaced = true;
                    break;
                }
            }
        }
    }

    private static boolean tryPatch(int target, int radius, boolean smoothJoin,
                                    int[] chosen, int[][] domains, int[][] initialDomains,
                                    List<Tile> tiles, int w, int h) {
        int x = target % w, y = target / w;
        int left = Math.max(0, x - radius), top = Math.max(0, y - radius);
        int right = Math.min(w - 1, x + radius), bottom = Math.min(h - 1, y + radius);
        int patchWidth = right - left + 1, patchHeight = bottom - top + 1;
        int[] positions = new int[patchWidth * patchHeight];
        int[][] options = new int[positions.length][];
        for (int py = 0; py < patchHeight; py++) for (int px = 0; px < patchWidth; px++) {
            int local = py * patchWidth + px;
            int cell = (top + py) * w + left + px;
            positions[local] = cell;
            options[local] = patchOptions(cell, chosen, domains, initialDomains,
                tiles, smoothJoin && cell == target);
        }
        int[] assigned = new int[positions.length];
        Arrays.fill(assigned, -1);
        int[] budget = {smoothJoin ? 100_000 : 200_000};
        boolean roundedTarget = smoothJoin && isRoundedRoad(tiles.get(chosen[target]));
        if (!searchPatch(0, assigned, positions, options, chosen, tiles,
            left, top, patchWidth, patchHeight, w, h, budget, smoothJoin,
            roundedTarget)) return false;
        for (int i = 0; i < positions.length; i++) chosen[positions[i]] = assigned[i];
        return true;
    }

    private static int[] patchOptions(int pos, int[] chosen, int[][] domains,
                                      int[][] initialDomains, List<Tile> tiles,
                                      boolean smoothTarget) {
        List<Integer> result = new ArrayList<>();
        if (chosen[pos] >= 0 && !smoothTarget) result.add(chosen[pos]);
        for (int preference = 0; preference < (smoothTarget ? 2 : 3); preference++) {
            for (int[] domain : new int[][] {initialDomains[pos], domains[pos]}) {
                for (int candidate : domain) {
                    Tile tile = tiles.get(candidate);
                    boolean convex = tile.shape.endsWith("-convex-elbow");
                    boolean wanted = smoothTarget
                        ? (preference == 0 ? convex : isDiagonalRoad(tile) && !convex)
                        : (preference == 0 ? convex : preference == 1
                            ? isDiagonalRoad(tile) && !convex : !isDiagonalRoad(tile));
                    if (!wanted) continue;
                    boolean duplicate = false;
                    for (int existing : result)
                        if (Arrays.equals(tiles.get(existing).connectors,
                            tiles.get(candidate).connectors)) { duplicate = true; break; }
                    if (!duplicate) result.add(candidate);
                }
            }
        }
        return result.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void preferCardinalJunctions(int[] chosen, int[] roads,
                                                List<Tile> tiles, int w, int h) {
        int upper = cardinalTile(tiles, "horizontal", 0, 0, 1, 1);
        int lower = cardinalTile(tiles, "horizontal", 1, 1, 0, 0);
        int left = cardinalTile(tiles, "vertical", 0, 1, 0, 1);
        int right = cardinalTile(tiles, "vertical", 1, 0, 1, 0);
        int nw = cardinalTile(tiles, "top-left-small-rounded-corner", 0, 1, 1, 1);
        int ne = cardinalTile(tiles, "top-right-small-rounded-corner", 1, 0, 1, 1);
        int sw = cardinalTile(tiles, "bottom-left-small-rounded-corner", 1, 1, 0, 1);
        int se = cardinalTile(tiles, "bottom-right-small-rounded-corner", 1, 1, 1, 0);
        if (upper < 0 || lower < 0 || left < 0 || right < 0
            || nw < 0 || ne < 0 || sw < 0 || se < 0) return;
        for (int y = 3; y + 3 < h; y++) for (int x = 3; x + 3 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1) continue;
            boolean north = roads[pos - w] == 1 && roads[pos - 2 * w] == 1
                && roads[pos - 3 * w] == 1;
            boolean east = roads[pos + 1] == 1 && roads[pos + 2] == 1
                && roads[pos + 3] == 1;
            boolean south = roads[pos + w] == 1 && roads[pos + 2 * w] == 1
                && roads[pos + 3 * w] == 1;
            boolean west = roads[pos - 1] == 1 && roads[pos - 2] == 1
                && roads[pos - 3] == 1;
            if ((north ? 1 : 0) + (east ? 1 : 0)
                + (south ? 1 : 0) + (west ? 1 : 0) < 3) continue;
            if (containsWater(roads, w, x - 1, y - 1, 2, 2)) continue;
            chosen[(y - 1) * w + x - 1] = north && west ? nw : north ? left : upper;
            chosen[(y - 1) * w + x] = north && east ? ne : north ? right : upper;
            chosen[y * w + x - 1] = south && west ? sw : south ? left : lower;
            chosen[y * w + x] = south && east ? se : south ? right : lower;
            if (west) for (int tx = x - 2; tx >= 0 && roads[y * w + tx + 1] == 1; tx--) {
                chosen[(y - 1) * w + tx] = upper;
                chosen[y * w + tx] = lower;
            }
            if (east) for (int tx = x + 1; tx < w && roads[y * w + tx] == 1; tx++) {
                chosen[(y - 1) * w + tx] = upper;
                chosen[y * w + tx] = lower;
            }
            if (north) for (int ty = y - 2; ty >= 0 && roads[(ty + 1) * w + x] == 1; ty--) {
                chosen[ty * w + x - 1] = left;
                chosen[ty * w + x] = right;
            }
            if (south) for (int ty = y + 1; ty < h && roads[ty * w + x] == 1; ty++) {
                chosen[ty * w + x - 1] = left;
                chosen[ty * w + x] = right;
            }
        }
    }

    private static int cardinalTile(List<Tile> tiles, String shape,
                                    int nw, int ne, int sw, int se) {
        for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            if (tile.shape.equals(shape) && Arrays.equals(tile.corners,
                new int[] {nw, ne, sw, se})) return i;
        }
        return -1;
    }

    private static void preferCardinalCorners(int[] chosen, int[] roads,
                                              List<Tile> tiles, int[][] roadEdges,
                                              int w, int h) {
        int upper = cardinalTile(tiles, "horizontal", 0, 0, 1, 1);
        int lower = cardinalTile(tiles, "horizontal", 1, 1, 0, 0);
        int left = cardinalTile(tiles, "vertical", 0, 1, 0, 1);
        int right = cardinalTile(tiles, "vertical", 1, 0, 1, 0);
        int smallNW = joinTile(tiles, "top-left-small-rounded-corner", 3);
        int smallNE = joinTile(tiles, "top-right-small-rounded-corner", 3);
        int smallSW = joinTile(tiles, "bottom-left-small-rounded-corner", 3);
        int smallSE = joinTile(tiles, "bottom-right-small-rounded-corner", 3);
        int bigNW = joinTile(tiles, "bottom-right-big-rounded-corner", 1);
        int bigNE = joinTile(tiles, "bottom-left-big-rounded-corner", 1);
        int bigSE = joinTile(tiles, "top-right-big-rounded-corner", 1);
        int bigSW = joinTile(tiles, "top-left-big-rounded-corner", 1);
        if (upper < 0 || lower < 0 || left < 0 || right < 0
            || smallNW < 0 || smallNE < 0 || smallSW < 0 || smallSE < 0
            || bigNW < 0 || bigNE < 0 || bigSE < 0 || bigSW < 0) return;
        int[][] northwest = {{upper, bigNE}, {smallSW, right}};
        int[][] northeast = {{bigNW, upper}, {left, smallSE}};
        int[][] southeast = {{left, smallNE}, {bigSE, lower}};
        int[][] southwest = {{smallNW, right}, {lower, bigSW}};
        for (int y = 3; y + 3 < h; y++) for (int x = 3; x + 3 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1) continue;
            boolean north = roads[pos - w] == 1;
            boolean east = roads[pos + 1] == 1;
            boolean south = roads[pos + w] == 1;
            boolean west = roads[pos - 1] == 1;
            if ((north ? 1 : 0) + (east ? 1 : 0)
                + (south ? 1 : 0) + (west ? 1 : 0) != 2) continue;
            int[][] pattern;
            if (west && south && roads[pos - 2] == 1 && roads[pos + 2 * w] == 1)
                pattern = northwest;
            else if (east && south && roads[pos + 2] == 1 && roads[pos + 2 * w] == 1)
                pattern = northeast;
            else if (north && east && roads[pos - 2 * w] == 1 && roads[pos + 2] == 1)
                pattern = southeast;
            else if (north && west && roads[pos - 2 * w] == 1 && roads[pos - 2] == 1)
                pattern = southwest;
            else continue;
            int patchLeft = x - 1, patchTop = y - 1;
            if (containsWater(roads, w, patchLeft, patchTop, 2, 2)) continue;
            int[] replacement = {pattern[0][0], pattern[0][1],
                pattern[1][0], pattern[1][1]};
            if (!preservesRoadBoundary(chosen, replacement, roadEdges,
                patchLeft, patchTop, 2, 2, w, h)
                || !matchesPatchConnectors(chosen, replacement, tiles,
                    patchLeft, patchTop, 2, 2, w, h)) continue;
            chosen[patchTop * w + patchLeft] = replacement[0];
            chosen[patchTop * w + x] = replacement[1];
            chosen[y * w + patchLeft] = replacement[2];
            chosen[y * w + x] = replacement[3];
        }
    }

    private static void preferCardinalRoadEnds(int[] chosen, int[] roads,
                                               List<Tile> tiles, int w, int h) {
        int grass = cardinalTile(tiles, "solid", 0, 0, 0, 0);
        int upper = cardinalTile(tiles, "horizontal", 0, 0, 1, 1);
        int lower = cardinalTile(tiles, "horizontal", 1, 1, 0, 0);
        int left = cardinalTile(tiles, "vertical", 0, 1, 0, 1);
        int right = cardinalTile(tiles, "vertical", 1, 0, 1, 0);
        int capNW = joinTile(tiles, "bottom-right-big-rounded-corner", 1);
        int capSW = joinTile(tiles, "top-right-big-rounded-corner", 1);
        int capNE = joinTile(tiles, "bottom-left-big-rounded-corner", 1);
        int capSE = joinTile(tiles, "top-left-big-rounded-corner", 1);
        if (grass < 0 || upper < 0 || lower < 0 || left < 0 || right < 0
            || capNW < 0 || capSW < 0 || capNE < 0 || capSE < 0) return;
        for (int y = 3; y + 3 < h; y++) for (int x = 3; x + 3 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1) continue;
            boolean north = roads[pos - w] == 1;
            boolean east = roads[pos + 1] == 1;
            boolean south = roads[pos + w] == 1;
            boolean west = roads[pos - 1] == 1;
            if ((north ? 1 : 0) + (east ? 1 : 0)
                + (south ? 1 : 0) + (west ? 1 : 0) != 1) continue;
            if (containsWater(roads, w, x - 3, y - 3, 7, 7)) continue;
            if (south && roads[pos + 2 * w] == 1 && roads[pos + 3 * w] == 1) {
                chosen[(y - 1) * w + x - 1] = grass;
                chosen[(y - 1) * w + x] = grass;
                chosen[y * w + x - 1] = capNW;
                chosen[y * w + x] = capNE;
            } else if (north && roads[pos - 2 * w] == 1 && roads[pos - 3 * w] == 1) {
                chosen[(y - 1) * w + x - 1] = left;
                chosen[(y - 1) * w + x] = right;
                chosen[y * w + x - 1] = capSW;
                chosen[y * w + x] = capSE;
                chosen[(y + 1) * w + x - 1] = grass;
                chosen[(y + 1) * w + x] = grass;
            } else if (west && roads[pos - 2] == 1 && roads[pos - 3] == 1) {
                chosen[(y - 1) * w + x - 2] = upper;
                chosen[y * w + x - 2] = lower;
                chosen[(y - 1) * w + x - 1] = capNE;
                chosen[y * w + x - 1] = capSE;
                chosen[(y - 1) * w + x] = grass;
                chosen[y * w + x] = grass;
            } else if (east && roads[pos + 2] == 1 && roads[pos + 3] == 1) {
                chosen[(y - 1) * w + x - 1] = grass;
                chosen[y * w + x - 1] = grass;
                chosen[(y - 1) * w + x] = capNW;
                chosen[y * w + x] = capSW;
                chosen[(y - 1) * w + x + 1] = upper;
                chosen[y * w + x + 1] = lower;
            }
        }
    }

    private static void preferObliqueCardinalJunctions(int[] chosen, int[] roads,
                                                       List<Tile> tiles, int[][] roadEdges,
                                                       int w, int h) {
        String[] pattern = {
            "cabLR...", "dcaQR...", ".dciR...", "..dPR...",
            "...LR...", "...LR...", "...LR...", "...LR..."
        };
        String[] sourcePattern = {
            ".#..#...", "..###...", "....#...", "....#...",
            "....#...", "....#...", "....#...", "....#..."
        };
        int[] symbols = new int[128];
        Arrays.fill(symbols, -1);
        symbols['.'] = cardinalTile(tiles, "solid", 0, 0, 0, 0);
        symbols['a'] = joinTile(tiles, "top-right-diagonal-corner", 3);
        symbols['b'] = joinTile(tiles, "bottom-left-diagonal-corner", 1);
        symbols['c'] = joinTile(tiles, "bottom-left-diagonal-corner", 3);
        symbols['d'] = joinTile(tiles, "top-right-diagonal-corner", 1);
        symbols['i'] = cardinalTile(tiles, "solid", 1, 1, 1, 1);
        symbols['L'] = cardinalTile(tiles, "vertical", 0, 1, 0, 1);
        symbols['R'] = cardinalTile(tiles, "vertical", 1, 0, 1, 0);
        symbols['P'] = joinTile(tiles, "bottom-left-vertical-concave-elbow", 3);
        symbols['Q'] = joinTile(tiles, "horizontal-with-bottom-left-diagonal-corner", 3);
        for (char symbol : ".abcdiLRPQ".toCharArray())
            if (symbols[symbol] < 0) return;
        for (int y = 1; y + 7 < h; y++) for (int x = 4; x + 4 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1 || roads[pos - w] != 1
                || roads[pos + w] != 1 || roads[pos - 1] != 1) continue;
            applyDiagonalPattern(chosen, roads, symbols, roadEdges, pattern,
                sourcePattern, x - 4, y - 1, w, h);
        }
    }

    private static void preferDiagonalSideCorners(int[] chosen, int[] roads,
                                                  List<Tile> tiles, int[][] roadEdges,
                                                  int w, int h) {
        int[][] east = {
            {joinTile(tiles, "bottom-right-diagonal-corner", 1),
                joinTile(tiles, "top-left-diagonal-corner", 3),
                joinTile(tiles, "bottom-right-diagonal-corner", 3)},
            {joinTile(tiles, "left-v", 2), joinTile(tiles, "right_v_nick", 4),
                joinTile(tiles, "left_diagonal_corners", 2)},
            {joinTile(tiles, "top-right-diagonal-corner", 1),
                joinTile(tiles, "bottom-left-diagonal-corner", 3),
                joinTile(tiles, "top-right-diagonal-corner", 3)}
        };
        int[][] west = {
            {joinTile(tiles, "bottom-left-diagonal-corner", 3),
                joinTile(tiles, "top-right-diagonal-corner", 3),
                joinTile(tiles, "bottom-left-diagonal-corner", 1)},
            {joinTile(tiles, "right_diagonal_corners", 2),
                joinTile(tiles, "left_v_nick", 4), joinTile(tiles, "right-v", 2)},
            {joinTile(tiles, "top-left-diagonal-corner", 3),
                joinTile(tiles, "bottom-right-diagonal-corner", 3),
                joinTile(tiles, "top-left-diagonal-corner", 1)}
        };
        for (int[][] pattern : new int[][][] {east, west})
            for (int[] row : pattern) for (int tile : row) if (tile < 0) return;
        for (int y = 2; y + 2 < h; y++) for (int x = 2; x + 2 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1) continue;
            boolean northwest = roads[pos - w - 1] == 1;
            boolean northeast = roads[pos - w + 1] == 1;
            boolean southwest = roads[pos + w - 1] == 1;
            boolean southeast = roads[pos + w + 1] == 1;
            int[][] pattern;
            int left;
            if (!northwest && northeast && !southwest && southeast
                && roads[pos - 2 * w + 2] == 1 && roads[pos + 2 * w + 2] == 1) {
                pattern = east; left = x - 1;
            } else if (northwest && !northeast && southwest && !southeast
                && roads[pos - 2 * w - 2] == 1 && roads[pos + 2 * w - 2] == 1) {
                pattern = west; left = x - 2;
            } else continue;
            int top = y - 1;
            if (containsWater(roads, w, left, top, 3, 3)) continue;
            int[] replacement = new int[9];
            for (int dy = 0; dy < 3; dy++)
                System.arraycopy(pattern[dy], 0, replacement, dy * 3, 3);
            if (!preservesRoadBoundary(chosen, replacement, roadEdges,
                left, top, 3, 3, w, h)
                || !matchesPatchConnectors(chosen, replacement, tiles,
                    left, top, 3, 3, w, h)) continue;
            for (int dy = 0; dy < 3; dy++) for (int dx = 0; dx < 3; dx++)
                chosen[(top + dy) * w + left + dx] = pattern[dy][dx];
        }
    }

    private static void preferDiagonalJunctionPatterns(int[] chosen, int[] roads,
                                                       List<Tile> tiles, int[][] roadEdges,
                                                       int w, int h) {
        String[] cross = {
            "ab...fh", "cab.fhg", "dcamhge", ".dcige.",
            ".fhiab.", "fhgjcab", "hge.dca", "ge...dc"
        };
        String[] noNorthwest = {
            "....fhg", "...fhge", "..fhge.", ".fhkab.",
            "fhgjcab", "hge.dca", "ge...dc"
        };
        String[] noNortheast = {
            "ab.....", "cab....", "dcab...", ".dcab..",
            ".fhkab.", "fhgjcab", "hge.dca", "ge...dc"
        };
        String[] noNortheastRaised = {
            "ab.....", "cab....", "dcab...", ".pqab..",
            "fhgcab.", "hgedcab", "ge..dca", "e....dc"
        };
        String[] noSoutheast = {
            "cab.fhg", "dcamhge", ".dcige.", ".fhge..",
            "fhge...", "hge....", "ge....."
        };
        String[] noSouthwest = {
            "ab...fh", "cab.fhg", "dcamhge", ".dclge.",
            "..dcab.", "...dcab", "....dca", ".....dc"
        };
        String[] noSouthwestLowered = {
            "ab....f", "cab..fh", "dcabfhg", ".dcahge",
            "..dcrs.", "...dcab", "....dca", ".....dc"
        };
        String[] northCorner = {
            "ab...fh", "cab.fhg", "dcamhge", ".dclge.",
            "..dne..", ".......", "......."
        };
        String[] southCorner = {
            ".......", ".......", "..fob..", ".fhkab.",
            "fhgjcab", "hge.dca", "ge...dc"
        };
        String[] crossRoads = {
            "#......", ".#....#", "..#..#.", "...##..",
            "...##..", "..#..#.", ".#....#", "#......"
        };
        String[] noNorthwestRoads = {
            "......#", ".....#.", "....#..", "...#...",
            "..#.#..", ".#...#.", "#.....#"
        };
        String[] noNortheastRoads = {
            "#......", ".#.....", "..#....", "...#...",
            "..#.#..", ".#...#.", "#.....#", "......."
        };
        String[] noNortheastRaisedRoads = {
            "#......", ".#.....", "..##...", "...##..",
            "..#..#.", ".#....#", "#......", "......."
        };
        String[] noSoutheastRoads = {
            "#.....#", ".#...#.", "..#.#..", "...#...",
            "..#....", ".#.....", "#......"
        };
        String[] noSouthwestRoads = {
            "#.....#", ".#...#.", "..#.#..", "...#...",
            "....#..", ".....#.", "......#", "......."
        };
        String[] noSouthwestLoweredRoads = {
            "#......", ".#....#", "..#..#.", "...##..",
            "...##..", ".....#.", "......#", "......."
        };
        String[] northCornerRoads = {
            "#......", ".#.....", "..#...#", "...#.#.",
            "....#..", ".......", "......."
        };
        String[] southCornerRoads = {
            ".......", ".......", ".......", "...#...",
            "..#.#..", ".#...#.", "#.....#"
        };
        int[] symbols = new int[128];
        Arrays.fill(symbols, -1);
        symbols['.'] = cardinalTile(tiles, "solid", 0, 0, 0, 0);
        symbols['a'] = joinTile(tiles, "top-right-diagonal-corner", 3);
        symbols['b'] = joinTile(tiles, "bottom-left-diagonal-corner", 1);
        symbols['c'] = joinTile(tiles, "bottom-left-diagonal-corner", 3);
        symbols['d'] = joinTile(tiles, "top-right-diagonal-corner", 1);
        symbols['e'] = joinTile(tiles, "top-left-diagonal-corner", 1);
        symbols['f'] = joinTile(tiles, "bottom-right-diagonal-corner", 1);
        symbols['g'] = joinTile(tiles, "bottom-right-diagonal-corner", 3);
        symbols['h'] = joinTile(tiles, "top-left-diagonal-corner", 3);
        symbols['i'] = cardinalTile(tiles, "solid", 1, 1, 1, 1);
        symbols['j'] = joinTile(tiles, "top-diagonal-corners", 2);
        symbols['k'] = joinTile(tiles, "bottom-v-nick", 4);
        symbols['l'] = joinTile(tiles, "top-v-nick", 4);
        symbols['m'] = joinTile(tiles, "bottom-diagonal-corners", 2);
        symbols['n'] = joinTile(tiles, "top-right-diagonal-corner-join", 1);
        symbols['o'] = joinTile(tiles, "bottom-v", 2);
        symbols['p'] = joinTile(tiles, "right_diagonal_corners", 2);
        symbols['q'] = joinTile(tiles, "left_v_nick", 4);
        symbols['r'] = joinTile(tiles, "right_v_nick", 4);
        symbols['s'] = joinTile(tiles, "left_diagonal_corners", 2);
        for (char symbol : ".abcdefghijklmnopqrs".toCharArray())
            if (symbols[symbol] < 0) return;
        // Crossings lie between four source cells; the other joins have one
        // source-cell centre. The patterns preserve the diagonal road width.
        for (int y = 2; y + 2 < h; y++) for (int x = 2; x + 2 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1) continue;
            if (roads[pos + 1] == 1 && roads[pos + w] == 1
                && roads[pos + w + 1] == 1
                && roads[pos - w - 1] == 1 && roads[pos - w + 2] == 1
                && roads[pos + 2 * w - 1] == 1 && roads[pos + 2 * w + 2] == 1) {
                applyDiagonalPattern(chosen, roads, symbols, roadEdges, cross, crossRoads,
                    x - 3, y - 3, w, h);
                continue;
            }
            if (roads[pos - w - 1] == 1 && roads[pos + w - 1] == 1
                && roads[pos + 1] == 1 && roads[pos + w + 2] == 1
                && roads[pos + w + 1] != 1) {
                applyDiagonalPattern(chosen, roads, symbols, roadEdges,
                    noNortheastRaised, noNortheastRaisedRoads,
                    x - 3, y - 3, w, h);
                continue;
            }
            if (roads[pos - w - 1] == 1 && roads[pos - w + 2] == 1
                && roads[pos + 1] == 1 && roads[pos + w + 1] == 1
                && roads[pos - w + 1] != 1) {
                applyDiagonalPattern(chosen, roads, symbols, roadEdges,
                    noSouthwestLowered, noSouthwestLoweredRoads,
                    x - 3, y - 3, w, h);
                applyDiagonalPattern(chosen, roads, symbols, roadEdges,
                    Arrays.copyOf(noSouthwestLowered, 6),
                    Arrays.copyOf(noSouthwestLoweredRoads, 6),
                    x - 3, y - 3, w, h);
                continue;
            }
            if (roads[pos - w] == 1 || roads[pos + 1] == 1
                || roads[pos + w] == 1 || roads[pos - 1] == 1) continue;
            boolean nw = roads[pos - w - 1] == 1, ne = roads[pos - w + 1] == 1;
            boolean sw = roads[pos + w - 1] == 1, se = roads[pos + w + 1] == 1;
            String[] pattern = null, sourcePattern = null;
            int left = x - 3, top = y - 3;
            if (!nw && ne && sw && se) {
                pattern = noNorthwest; sourcePattern = noNorthwestRoads;
            } else if (nw && !ne && sw && se) {
                pattern = noNortheast; sourcePattern = noNortheastRoads;
            } else if (nw && ne && !sw && se) {
                pattern = noSouthwest; sourcePattern = noSouthwestRoads;
            } else if (nw && ne && sw && !se) {
                pattern = noSoutheast; sourcePattern = noSoutheastRoads;
            }
            else if (nw && ne && !sw && !se) {
                pattern = northCorner; sourcePattern = northCornerRoads;
                left = x - 4; top = y - 4;
            } else if (!nw && !ne && sw && se) {
                pattern = southCorner; sourcePattern = southCornerRoads;
            }
            if (pattern != null)
                applyDiagonalPattern(chosen, roads, symbols, roadEdges, pattern, sourcePattern,
                    left, top, w, h);
            if (nw && ne && !sw && se)
                applyDiagonalPattern(chosen, roads, symbols, roadEdges,
                    Arrays.copyOf(noSouthwest, 6), Arrays.copyOf(noSouthwestRoads, 6),
                    left, top, w, h);
        }
    }

    private static void applyDiagonalPattern(int[] chosen, int[] roads, int[] symbols,
                                             int[][] roadEdges,
                                             String[] pattern, String[] sourcePattern,
                                             int left, int top,
                                             int w, int h) {
        if (left < 0 || top < 0 || left + pattern[0].length() > w
            || top + pattern.length > h) return;
        for (int dy = 0; dy < pattern.length; dy++)
            for (int dx = 0; dx < pattern[dy].length(); dx++)
                if (roads[(top + dy) * w + left + dx] == 2
                    || (roads[(top + dy) * w + left + dx] == 1)
                    != (sourcePattern[dy].charAt(dx) == '#')) return;
        int[] replacement = new int[pattern.length * pattern[0].length()];
        for (int dy = 0; dy < pattern.length; dy++)
            for (int dx = 0; dx < pattern[dy].length(); dx++)
                replacement[dy * pattern[0].length() + dx] = symbols[pattern[dy].charAt(dx)];
        if (!preservesRoadBoundary(chosen, replacement, roadEdges, left, top,
            pattern[0].length(), pattern.length, w, h)) return;
        for (int dy = 0; dy < pattern.length; dy++)
            for (int dx = 0; dx < pattern[dy].length(); dx++)
                chosen[(top + dy) * w + left + dx]
                    = replacement[dy * pattern[0].length() + dx];
    }

    private static void preferDiagonalAdjustments(int[] chosen, int[] roads,
                                                   List<Tile> tiles, BufferedImage sheet,
                                                   int size, int[][] roadEdges,
                                                   int w, int h) {
        int grass = cardinalTile(tiles, "solid", 0, 0, 0, 0);
        int[][] canonical = {
            {grass, joinTile(tiles, "bottom-right-diagonal-corner", 1),
                joinTile(tiles, "top-left-diagonal-corner", 3)},
            {grass, joinTile(tiles, "top-left-vertical-convex-elbow", 2),
                joinTile(tiles, "bottom-right-vertical-concave-elbow", 3)},
            {joinTile(tiles, "bottom-right-diagonal-corner", 1),
                joinTile(tiles, "top-left-vertical-concave-elbow", 3),
                joinTile(tiles, "bottom-right-vertical-convex-elbow", 2)},
            {joinTile(tiles, "top-left-diagonal-corner", 3),
                joinTile(tiles, "bottom-right-diagonal-corner", 3),
                joinTile(tiles, "top-left-diagonal-corner", 1)}
        };
        for (int[] row : canonical) for (int tile : row) if (tile < 0) return;

        // The repeated centre column is the one-cell adjustment between the
        // two diagonals. Keep two cells of each arm in the source check, while
        // replacing only the four rows around the adjustment.
        int[][] source = {
            {0, 0, 0, 0, 1},
            {0, 0, 0, 1, 0},
            {0, 0, 0, 1, 0},
            {0, 0, 1, 0, 0},
            {0, 1, 0, 0, 0},
            {1, 0, 0, 0, 0}
        };
        int[][] target = new int[source.length][source[0].length];
        for (int[] row : target) Arrays.fill(row, -1);
        for (int y = 0; y < canonical.length; y++)
            System.arraycopy(canonical[y], 0, target[y], 1, canonical[y].length);
        boolean[][] masks = tileRoadMasks(tiles, sheet, size);
        boolean[] claimed = new boolean[chosen.length];

        // Each road is undirected: southwest is the northeast case traversed
        // backwards, and northwest is the southeast case traversed backwards.
        for (int turn = 0; turn < 2; turn++) {
            if (turn > 0) {
                source = rotateClockwise(source);
                target = rotateClockwise(target);
                for (int[] row : target) for (int x = 0; x < row.length; x++)
                    if (row[x] >= 0) row[x] = rotatedRoadTile(row[x], masks, 1);
            }
            int minX = target[0].length, minY = target.length, maxX = -1, maxY = -1;
            for (int y = 0; y < target.length; y++) for (int x = 0; x < target[y].length; x++)
                if (target[y][x] >= 0) {
                    minX = Math.min(minX, x); minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
                }
            int patchWidth = maxX - minX + 1, patchHeight = maxY - minY + 1;
            int[] replacement = new int[patchWidth * patchHeight];
            for (int y = 0; y < patchHeight; y++) for (int x = 0; x < patchWidth; x++)
                replacement[y * patchWidth + x] = target[minY + y][minX + x];
            if (Arrays.stream(replacement).anyMatch(tile -> tile < 0)) continue;
            for (int top = 0; top + source.length <= h; top++)
                for (int left = 0; left + source[0].length <= w; left++) {
                    boolean matches = true;
                    for (int y = 0; y < source.length && matches; y++)
                        for (int x = 0; x < source[y].length; x++)
                            if (roads[(top + y) * w + left + x] != source[y][x]) {
                                matches = false; break;
                            }
                    if (!matches) continue;
                    int patchLeft = left + minX, patchTop = top + minY;
                    boolean overlaps = false;
                    for (int y = 0; y < patchHeight && !overlaps; y++)
                        for (int x = 0; x < patchWidth; x++)
                            if (claimed[(patchTop + y) * w + patchLeft + x]) {
                                overlaps = true; break;
                            }
                    if (overlaps || !preservesRoadBoundary(chosen, replacement, roadEdges,
                        patchLeft, patchTop, patchWidth, patchHeight, w, h)) continue;
                    for (int y = 0; y < patchHeight; y++) for (int x = 0; x < patchWidth; x++) {
                        chosen[(patchTop + y) * w + patchLeft + x]
                            = replacement[y * patchWidth + x];
                        claimed[(patchTop + y) * w + patchLeft + x] = true;
                    }
                }
        }
        repairDiagonalAdjustmentEdges(chosen, roads, canonical, tiles, masks, roadEdges, w, h);
    }

    private static void repairDiagonalAdjustmentEdges(int[] chosen, int[] roads,
                                                      int[][] canonical,
                                                      List<Tile> tiles, boolean[][] masks,
                                                      int[][] roadEdges, int w, int h) {
        int grass = -2;
        int[][] malformed = {
            {grass, canonical[0][1], canonical[0][2]},
            {grass, canonical[0][1], canonical[0][2]},
            {canonical[2][0], canonical[0][2], canonical[3][1]},
            {canonical[3][0], canonical[3][1], canonical[3][2]}
        };
        int[][] desired = new int[canonical.length][canonical[0].length];
        for (int y = 0; y < canonical.length; y++)
            for (int x = 0; x < canonical[y].length; x++)
                desired[y][x] = malformed[y][x] == grass ? grass : canonical[y][x];
        int[][] continuation = {{5, -2}, {-1, 4}};
        for (int turn = 0; turn < 4; turn++) {
            if (turn > 0) {
                int previousHeight = malformed.length;
                malformed = rotateClockwise(malformed);
                desired = rotateClockwise(desired);
                for (int[] point : continuation) {
                    int x = point[0];
                    point[0] = previousHeight - 1 - point[1];
                    point[1] = x;
                }
                for (int[][] pattern : new int[][][] {malformed, desired})
                    for (int[] row : pattern) for (int x = 0; x < row.length; x++)
                        if (row[x] >= 0) row[x] = rotatedRoadTile(row[x], masks, 1);
            }
            int patchWidth = malformed[0].length, patchHeight = malformed.length;
            for (int top = 0; top + patchHeight <= h; top++)
                for (int left = 0; left + patchWidth <= w; left++) {
                    boolean continuous = true;
                    for (int[] point : continuation) {
                        int x = left + point[0], y = top + point[1];
                        if (x < 0 || y < 0 || x >= w || y >= h
                            || roads[y * w + x] != 1) {
                            continuous = false; break;
                        }
                    }
                    if (!continuous) continue;
                    boolean matches = true;
                    for (int y = 0; y < patchHeight && matches; y++)
                        for (int x = 0; x < patchWidth; x++) {
                            int tile = chosen[(top + y) * w + left + x];
                            int expected = malformed[y][x];
                            if (tile < 0 || expected >= 0 && tile != expected
                                || expected == grass && (!tiles.get(tile).shape.equals("solid")
                                    || tiles.get(tile).corners[0] != 0)) {
                                matches = false; break;
                            }
                        }
                    if (!matches) continue;
                    int[] current = new int[patchWidth * patchHeight];
                    int[] replacement = new int[patchWidth * patchHeight];
                    for (int y = 0; y < patchHeight; y++)
                        for (int x = 0; x < patchWidth; x++) {
                            int tile = chosen[(top + y) * w + left + x];
                            current[y * patchWidth + x] = tile;
                            replacement[y * patchWidth + x]
                                = desired[y][x] == grass ? tile : desired[y][x];
                        }
                    if (matchesPatchConnectors(chosen, current, tiles,
                            left, top, patchWidth, patchHeight, w, h)
                        || Arrays.stream(replacement).anyMatch(tile -> tile < 0)
                        || !preservesRoadBoundary(chosen, replacement, roadEdges,
                            left, top, patchWidth, patchHeight, w, h)
                        || !matchesPatchConnectors(chosen, replacement, tiles,
                            left, top, patchWidth, patchHeight, w, h)) continue;
                    for (int y = 0; y < patchHeight; y++) for (int x = 0; x < patchWidth; x++)
                        chosen[(top + y) * w + left + x]
                            = replacement[y * patchWidth + x];
                }
        }
    }

    private static boolean matchesPatchConnectors(int[] chosen, int[] replacement,
                                                  List<Tile> tiles, int left, int top,
                                                  int patchWidth, int patchHeight,
                                                  int w, int h) {
        for (int y = 0; y < patchHeight; y++) for (int x = 0; x < patchWidth; x++) {
            int tile = replacement[y * patchWidth + x];
            for (int side = 0; side < 4; side++) {
                int nx = left + x + (side == 1 ? 1 : side == 3 ? -1 : 0);
                int ny = top + y + (side == 2 ? 1 : side == 0 ? -1 : 0);
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int neighbor = nx >= left && nx < left + patchWidth
                    && ny >= top && ny < top + patchHeight
                        ? replacement[(ny - top) * patchWidth + nx - left]
                        : chosen[ny * w + nx];
                if (neighbor < 0 || !tiles.get(tile).connectors[side]
                    .equals(tiles.get(neighbor).connectors[(side + 2) % 4])) return false;
            }
        }
        return true;
    }

    private static int[][] rotateClockwise(int[][] cells) {
        int height = cells.length, width = cells[0].length;
        int[][] rotated = new int[width][height];
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
            rotated[x][height - 1 - y] = cells[y][x];
        return rotated;
    }

    private static boolean[][] tileRoadMasks(List<Tile> tiles, BufferedImage sheet, int size) {
        boolean[][] masks = new boolean[tiles.size()][size * size];
        int columns = sheet.getWidth() / size;
        for (int i = 0; i < tiles.size(); i++) {
            int index = tiles.get(i).index;
            int left = (index % columns) * size, top = (index / columns) * size;
            for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
                int color = sheet.getRGB(left + x, top + y);
                masks[i][y * size + x] = (color >>> 24) != 0
                    && ((color >>> 16) & 0xff) > ((color >>> 8) & 0xff);
            }
        }
        return masks;
    }

    private static int rotatedRoadTile(int tile, boolean[][] masks, int turns) {
        if (tile < 0) return -1;
        boolean[] mask = masks[tile];
        boolean hasRoad = false;
        for (boolean pixel : mask) if (pixel) { hasRoad = true; break; }
        if (!hasRoad) return tile;
        int size = (int) Math.sqrt(mask.length);
        for (int candidate = 0; candidate < masks.length; candidate++) {
            boolean same = true;
            for (int y = 0; y < size && same; y++) for (int x = 0; x < size; x++) {
                int fromX = x, fromY = y;
                for (int t = 0; t < turns; t++) {
                    int previousX = fromX;
                    fromX = fromY;
                    fromY = size - 1 - previousX;
                }
                if (mask[fromY * size + fromX] != masks[candidate][y * size + x]) {
                    same = false; break;
                }
            }
            if (same) return candidate;
        }
        return -1;
    }

    private static void preferDiagonalRoadEnds(int[] chosen, int[] roads,
                                               List<Tile> tiles, int[][] roadEdges,
                                               int w, int h) {
        int grass = cardinalTile(tiles, "solid", 0, 0, 0, 0);
        int upperRight = joinTile(tiles, "top-right-diagonal-corner", 3);
        int lowerLeft = joinTile(tiles, "bottom-left-diagonal-corner", 3);
        int upperRightEdge = joinTile(tiles, "top-right-diagonal-corner", 1);
        int upperLeftEdge = joinTile(tiles, "top-left-diagonal-corner", 1);
        int lowerLeftEdge = joinTile(tiles, "bottom-left-diagonal-corner", 1);
        int lowerRightEdge = joinTile(tiles, "bottom-right-diagonal-corner", 1);
        int lowerRight = joinTile(tiles, "bottom-right-diagonal-corner", 3);
        int upperLeft = joinTile(tiles, "top-left-diagonal-corner", 3);
        int topCap = joinTile(tiles, "bottom-v", 2);
        int bottomCap = joinTile(tiles, "top-right-diagonal-corner-join", 1);
        if (grass < 0 || upperRight < 0 || lowerLeft < 0 || upperRightEdge < 0
            || upperLeftEdge < 0 || lowerLeftEdge < 0 || lowerRightEdge < 0
            || lowerRight < 0 || upperLeft < 0 || topCap < 0 || bottomCap < 0) return;
        int[][] northwest = {
            {grass, grass, grass, grass},
            {grass, lowerRightEdge, topCap, lowerLeftEdge},
            {grass, upperRightEdge, lowerLeft, upperRight},
            {grass, grass, upperRightEdge, lowerLeft}
        };
        int[][] northeast = {
            {grass, grass, grass, grass},
            {lowerRightEdge, topCap, lowerLeftEdge, grass},
            {upperLeft, lowerRight, upperLeftEdge, grass},
            {lowerRight, upperLeftEdge, grass, grass}
        };
        int[][] southeast = {
            {upperRight, lowerLeftEdge, grass, grass},
            {lowerLeft, upperRight, lowerLeftEdge, grass},
            {upperRightEdge, bottomCap, upperLeftEdge, grass},
            {grass, grass, grass, grass}
        };
        int[][] southwest = {
            {grass, grass, lowerRightEdge, upperLeft},
            {grass, lowerRightEdge, upperLeft, lowerRight},
            {grass, upperRightEdge, bottomCap, upperLeftEdge},
            {grass, grass, grass, grass}
        };
        for (int y = 3; y + 3 < h; y++) for (int x = 3; x + 3 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1) continue;
            boolean nw = roads[pos - w - 1] == 1;
            boolean ne = roads[pos - w + 1] == 1;
            boolean sw = roads[pos + w - 1] == 1;
            boolean se = roads[pos + w + 1] == 1;
            if ((nw ? 1 : 0) + (ne ? 1 : 0) + (sw ? 1 : 0) + (se ? 1 : 0) != 1)
                continue;
            int[][] pattern;
            int left, top = y - 2;
            if (se && roads[pos + 2 * w + 2] == 1) {
                pattern = northwest; left = x - 3;
            } else if (sw && roads[pos + 2 * w - 2] == 1) {
                pattern = northeast; left = x - 1;
            } else if (nw && roads[pos - 2 * w - 2] == 1) {
                pattern = southeast; left = x - 2;
            } else if (ne && roads[pos - 2 * w + 2] == 1) {
                pattern = southwest; left = x - 3;
            } else continue;
            if (containsWater(roads, w, left, top, 4, 4)) continue;
            int[] replacement = new int[16];
            for (int dy = 0; dy < 4; dy++) for (int dx = 0; dx < 4; dx++)
                replacement[dy * 4 + dx] = pattern[dy][dx];
            if (!preservesRoadBoundary(chosen, replacement, roadEdges,
                left, top, 4, 4, w, h)) continue;
            for (int dy = 0; dy < 4; dy++) for (int dx = 0; dx < 4; dx++)
                chosen[(top + dy) * w + left + dx] = pattern[dy][dx];
        }
    }

    private static boolean containsWater(int[] roads, int width, int left, int top,
                                         int patchWidth, int patchHeight) {
        for (int y = top; y < top + patchHeight; y++)
            for (int x = left; x < left + patchWidth; x++)
                if (roads[y * width + x] == 2) return true;
        return false;
    }

    private static int[][] roadEdgeMasks(List<Tile> tiles, BufferedImage sheet, int size) {
        int[][] masks = new int[tiles.size()][4];
        int columns = sheet.getWidth() / size;
        for (int i = 0; i < tiles.size(); i++) {
            int index = tiles.get(i).index;
            int left = (index % columns) * size, top = (index / columns) * size;
            for (int k = 0; k < 32; k++) {
                int offset = k * size / 32;
                int bit = 1 << k;
                if ((sheet.getRGB(left + offset, top) & 0xffffff) == 0x9e7a36)
                    masks[i][0] |= bit;
                if ((sheet.getRGB(left + size - 1, top + offset) & 0xffffff) == 0x9e7a36)
                    masks[i][1] |= bit;
                if ((sheet.getRGB(left + offset, top + size - 1) & 0xffffff) == 0x9e7a36)
                    masks[i][2] |= bit;
                if ((sheet.getRGB(left, top + offset) & 0xffffff) == 0x9e7a36)
                    masks[i][3] |= bit;
            }
        }
        return masks;
    }

    private static void applyIfRoadsStayConnected(int[] chosen, int[][] roadEdges,
                                                   int w, int h, Runnable fit) {
        int components = roadComponentCount(chosen, roadEdges, w, h);
        int[] previous = chosen.clone();
        fit.run();
        if (roadComponentCount(chosen, roadEdges, w, h) > components)
            System.arraycopy(previous, 0, chosen, 0, chosen.length);
    }

    private static int roadComponentCount(int[] chosen, int[][] roadEdges,
                                          int w, int h) {
        boolean[] seen = new boolean[chosen.length];
        int[] queue = new int[chosen.length];
        int components = 0;
        for (int start = 0; start < chosen.length; start++) {
            int tile = chosen[start];
            if (seen[start] || tile < 0 || (roadEdges[tile][0] | roadEdges[tile][1]
                | roadEdges[tile][2] | roadEdges[tile][3]) == 0) continue;
            components++;
            int head = 0, tail = 0;
            seen[start] = true;
            queue[tail++] = start;
            while (head < tail) {
                int pos = queue[head++], x = pos % w, y = pos / w;
                for (int side = 0; side < 4; side++) {
                    int next = switch (side) {
                        case 0 -> y > 0 ? pos - w : -1;
                        case 1 -> x + 1 < w ? pos + 1 : -1;
                        case 2 -> y + 1 < h ? pos + w : -1;
                        default -> x > 0 ? pos - 1 : -1;
                    };
                    if (next < 0 || seen[next] || chosen[next] < 0
                        || (roadEdges[chosen[pos]][side]
                            & roadEdges[chosen[next]][(side + 2) % 4]) == 0) continue;
                    seen[next] = true;
                    queue[tail++] = next;
                }
            }
        }
        return components;
    }

    private static boolean preservesRoadBoundary(int[] chosen, int[] replacement,
                                                 int[][] roadEdges, int left, int top,
                                                 int pw, int ph, int w, int h) {
        boolean[] beforeConnection = new boolean[4], afterConnection = new boolean[4];
        for (int dy = 0; dy < ph; dy++) for (int dx = 0; dx < pw; dx++) {
            int x = left + dx, y = top + dy, pos = y * w + x;
            int before = chosen[pos], after = replacement[dy * pw + dx];
            for (int side = 0; side < 4; side++) {
                int nx = x + new int[] {0, 1, 0, -1}[side];
                int ny = y + new int[] {-1, 0, 1, 0}[side];
                if (nx < 0 || ny < 0 || nx >= w || ny >= h
                    || nx >= left && nx < left + pw && ny >= top && ny < top + ph)
                    continue;
                int outside = chosen[ny * w + nx];
                if (before >= 0 && outside >= 0
                    && (roadEdges[before][side]
                        & roadEdges[outside][(side + 2) % 4]) != 0)
                    beforeConnection[side] = true;
                if (after >= 0 && outside >= 0
                    && (roadEdges[after][side]
                        & roadEdges[outside][(side + 2) % 4]) != 0)
                    afterConnection[side] = true;
            }
        }
        for (int side = 0; side < 4; side++)
            if (beforeConnection[side] && !afterConnection[side]) return false;
        return localRoadComponents(chosen, replacement, roadEdges,
            left, top, pw, ph, w, h, false)
            >= localRoadComponents(chosen, replacement, roadEdges,
                left, top, pw, ph, w, h, true);
    }

    private static int localRoadComponents(int[] chosen, int[] replacement,
                                           int[][] roadEdges, int left, int top,
                                           int pw, int ph, int w, int h,
                                           boolean useReplacement) {
        int minX = Math.max(0, left - 1), minY = Math.max(0, top - 1);
        int maxX = Math.min(w, left + pw + 1), maxY = Math.min(h, top + ph + 1);
        int width = maxX - minX, height = maxY - minY;
        int[] local = new int[width * height];
        for (int y = minY; y < maxY; y++) for (int x = minX; x < maxX; x++) {
            int tile = chosen[y * w + x];
            if (useReplacement && x >= left && x < left + pw
                && y >= top && y < top + ph)
                tile = replacement[(y - top) * pw + x - left];
            local[(y - minY) * width + x - minX] = tile;
        }
        boolean[] seen = new boolean[local.length];
        int[] queue = new int[local.length];
        int components = 0;
        for (int start = 0; start < local.length; start++) {
            int tile = local[start];
            if (seen[start] || tile < 0 || Arrays.stream(roadEdges[tile]).allMatch(mask -> mask == 0))
                continue;
            components++;
            int head = 0, tail = 0;
            queue[tail++] = start;
            seen[start] = true;
            while (head < tail) {
                int cell = queue[head++], x = cell % width, y = cell / width;
                for (int side = 0; side < 4; side++) {
                    int nx = x + new int[] {0, 1, 0, -1}[side];
                    int ny = y + new int[] {-1, 0, 1, 0}[side];
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                    int next = ny * width + nx, neighbor = local[next];
                    if (seen[next] || neighbor < 0
                        || (roadEdges[local[cell]][side]
                            & roadEdges[neighbor][(side + 2) % 4]) == 0) continue;
                    seen[next] = true;
                    queue[tail++] = next;
                }
            }
        }
        return components;
    }

    private static void preferNorthCornerTemplates(int[] chosen, int[] roads,
                                                   List<Tile> tiles, BufferedImage sheet,
                                                   int size, int w, int h) {
        int[][] compact = {
            {joinTile(tiles, "top-right-diagonal-corner", 3),
                joinTile(tiles, "top-left-diagonal-corner", 3)},
            {joinTile(tiles, "bottom-left-diagonal-corner", 3),
                joinTile(tiles, "bottom-right-diagonal-corner", 3)},
            {joinTile(tiles, "top-right-diagonal-corner-join", 1),
                joinTile(tiles, "top-left-diagonal-corner", 1)}
        };
        int[][] wide = {
            {compact[0][0], joinTile(tiles, "bottom-diagonal-corners", 2), compact[0][1]},
            {compact[1][0], joinTile(tiles, "top-v-nick", 4), compact[1][1]},
            {compact[2][0], joinTile(tiles, "bottom-v", 2), compact[2][1]}
        };
        long[][] roadMasks = roadMasks(tiles, sheet, size);
        for (int y = 4; y + 2 < h; y++) for (int x = 4; x + 4 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1 || roads[pos - w - 1] != 1
                || roads[pos - 2 * w - 2] != 1 || roads[pos - w] == 1
                || roads[pos - 1] == 1 || roads[pos + w - 1] == 1
                || roads[pos + w + 1] == 1) continue;
            boolean aligned = roads[pos - w + 1] == 1
                && roads[pos - 2 * w + 2] == 1 && roads[pos + w] == 0;
            boolean lower = roads[pos + w] == 0 && roads[pos + 1] == 1
                && roads[pos - w + 1] == 0 && roads[pos - w + 2] == 1;
            if (aligned || lower)
                tryNorthCornerTemplate(chosen, tiles, roadMasks, size, w, h, x, y,
                    aligned ? wide : compact, lower);
        }
    }

    private static int joinTile(List<Tile> tiles, String shape, int roadCorners) {
        for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            if (!tile.shape.equals(shape)) continue;
            int count = 0;
            for (int corner : tile.corners) if (corner == 1) count++;
            if (count == roadCorners) return i;
        }
        return -1;
    }

    private static boolean tryNorthCornerTemplate(int[] chosen, List<Tile> tiles,
                                                  long[][] roadMasks, int size,
                                                  int w, int h, int x, int y,
                                                  int[][] template, boolean lower) {
        for (int[] row : template) for (int tile : row) if (tile < 0) return false;
        int left = x - 4, top = y - 4, pw = 9, ph = 6;
        if (left < 0 || top < 0 || left + pw > w || top + ph > h) return false;
        int anchorX = lower ? x : x - 2, anchorY = lower ? y - 1 : y - 2;
        BitSet[] domains = new BitSet[pw * ph];
        int[][] costs = new int[domains.length][tiles.size()];
        int[] positions = new int[domains.length];
        for (int py = 0; py < ph; py++) for (int px = 0; px < pw; px++) {
            int local = py * pw + px, gx = left + px, gy = top + py;
            int cell = gy * w + gx;
            if (chosen[cell] >= 0 && Arrays.stream(tiles.get(chosen[cell]).corners)
                .anyMatch(c -> c == 2)) return false;
            positions[local] = cell;
            int tx = gx - anchorX, ty = gy - anchorY;
            int forced = tx >= 0 && tx < template[0].length
                && ty >= 0 && ty < template.length ? template[ty][tx] : -1;
            BitSet domain = new BitSet(tiles.size());
            long[] ideal = idealCornerMask(px, py,
                (lower ? x : x - 1) - left, (lower ? y : y - 1) - top,
                lower, size);
            for (int i = 0; i < tiles.size(); i++) {
                if (forced >= 0 ? i != forced : !isNorthCornerNeighbor(tiles.get(i)))
                    continue;
                Tile tile = tiles.get(i);
                boolean fitsBoundary = true;
                for (int side = 0; side < 4; side++) {
                    int nx = px + new int[] {0, 1, 0, -1}[side];
                    int ny = py + new int[] {-1, 0, 1, 0}[side];
                    if (nx >= 0 && nx < pw && ny >= 0 && ny < ph) continue;
                    int ax = gx + new int[] {0, 1, 0, -1}[side];
                    int ay = gy + new int[] {-1, 0, 1, 0}[side];
                    if (ax < 0 || ax >= w || ay < 0 || ay >= h) continue;
                    int adjacent = chosen[ay * w + ax];
                    if (adjacent >= 0 && !tile.connectors[side].equals(
                        tiles.get(adjacent).connectors[(side + 2) % 4])) {
                        fitsBoundary = false;
                        break;
                    }
                }
                if (!fitsBoundary) continue;
                domain.set(i);
                costs[local][i] = 4 * maskDifference(roadMasks[i], ideal)
                    + (chosen[cell] < 0 ? 0
                        : maskDifference(roadMasks[i], roadMasks[chosen[cell]]));
            }
            if (domain.isEmpty()) {
                leaveUnmatchedNorthCorner(chosen, tiles, w, h, left, top,
                    pw, ph, anchorX, anchorY, template);
                return true;
            }
            domains[local] = domain;
        }
        int[] result = new CornerPatchSearch(tiles, domains, costs, pw, ph).solve();
        if (result == null) {
            leaveUnmatchedNorthCorner(chosen, tiles, w, h, left, top,
                pw, ph, anchorX, anchorY, template);
            return true;
        }
        for (int i = 0; i < positions.length; i++) chosen[positions[i]] = result[i];
        return true;
    }

    private static void leaveUnmatchedNorthCorner(int[] chosen, List<Tile> tiles,
                                                   int w, int h, int left, int top,
                                                   int pw, int ph, int anchorX,
                                                   int anchorY, int[][] template) {
        for (int py = 0; py < ph; py++) for (int px = 0; px < pw; px++) {
            int pos = (top + py) * w + left + px;
            if (chosen[pos] >= 0 && !isNorthCornerNeighbor(tiles.get(chosen[pos])))
                chosen[pos] = -1;
        }
        for (int ty = 0; ty < template.length; ty++)
            for (int tx = 0; tx < template[ty].length; tx++)
                chosen[(anchorY + ty) * w + anchorX + tx] = template[ty][tx];
        for (int py = 0; py < ph; py++) for (int px = 0; px < pw; px++) {
            int x = left + px, y = top + py, pos = y * w + x;
            if (chosen[pos] < 0) continue;
            boolean templateCell = x >= anchorX && x < anchorX + template[0].length
                && y >= anchorY && y < anchorY + template.length;
            for (int side = 0; side < 4; side++) {
                int nx = x + new int[] {0, 1, 0, -1}[side];
                int ny = y + new int[] {-1, 0, 1, 0}[side];
                if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
                int adjacent = ny * w + nx;
                if (chosen[adjacent] < 0 || tiles.get(chosen[pos]).connectors[side].equals(
                    tiles.get(chosen[adjacent]).connectors[(side + 2) % 4])) continue;
                if (templateCell) chosen[adjacent] = -1;
                else chosen[pos] = -1;
                break;
            }
        }
    }

    private static long[][] roadMasks(List<Tile> tiles, BufferedImage sheet, int size) {
        long[][] masks = new long[tiles.size()][4];
        int columns = sheet.getWidth() / size;
        for (int i = 0; i < tiles.size(); i++) {
            int index = tiles.get(i).index;
            int tileX = (index % columns) * size, tileY = (index / columns) * size;
            for (int sy = 0; sy < 16; sy++) for (int sx = 0; sx < 16; sx++) {
                int color = sheet.getRGB(tileX + sx * size / 16, tileY + sy * size / 16);
                int bit = sy * 16 + sx;
                if (((color >>> 24) & 0xff) > 0
                    && ((color >>> 16) & 0xff) > ((color >>> 8) & 0xff))
                    masks[i][bit / 64] |= 1L << (bit % 64);
            }
        }
        return masks;
    }

    private static long[] idealCornerMask(int px, int py, int centerX, int centerY,
                                          boolean lower, int size) {
        long[] mask = new long[4];
        int apexX = centerX * size + (lower ? size / 2 : 0);
        int apexY = centerY * size + (lower ? size / 16 : -13 * size / 32);
        for (int sy = 0; sy < 16; sy++) for (int sx = 0; sx < 16; sx++) {
            int gx = px * size + sx * size / 16;
            int gy = py * size + sy * size / 16;
            int edge = apexY - Math.abs(gx - apexX);
            if (gy >= edge && gy <= edge + 9 * size / 4) {
                int bit = sy * 16 + sx;
                mask[bit / 64] |= 1L << (bit % 64);
            }
        }
        return mask;
    }

    private static int maskDifference(long[] first, long[] second) {
        int difference = 0;
        for (int i = 0; i < first.length; i++)
            difference += Long.bitCount(first[i] ^ second[i]);
        return difference;
    }

    private static final class CornerPatchSearch {
        private final List<Tile> tiles;
        private final BitSet[] initial;
        private final int[][] costs;
        private final int width, height;
        private int[] best;
        private int bestCost = Integer.MAX_VALUE;
        private int visits;

        CornerPatchSearch(List<Tile> tiles, BitSet[] initial, int[][] costs,
                          int width, int height) {
            this.tiles = tiles;
            this.initial = initial;
            this.costs = costs;
            this.width = width;
            this.height = height;
        }

        int[] solve() {
            search(initial);
            return best;
        }

        private void search(BitSet[] domains) {
            if (++visits > 30_000 || !propagate(domains)) return;
            int bound = 0, next = -1, fewest = Integer.MAX_VALUE;
            for (int cell = 0; cell < domains.length; cell++) {
                int least = Integer.MAX_VALUE;
                for (int tile = domains[cell].nextSetBit(0); tile >= 0;
                     tile = domains[cell].nextSetBit(tile + 1))
                    least = Math.min(least, costs[cell][tile]);
                bound += least;
                int count = domains[cell].cardinality();
                if (count > 1 && count < fewest) {
                    fewest = count;
                    next = cell;
                }
            }
            if (bound >= bestCost) return;
            if (next < 0) {
                bestCost = bound;
                best = new int[domains.length];
                for (int cell = 0; cell < domains.length; cell++)
                    best[cell] = domains[cell].nextSetBit(0);
                return;
            }
            final int cell = next;
            List<Integer> candidates = new ArrayList<>();
            for (int tile = domains[cell].nextSetBit(0); tile >= 0;
                 tile = domains[cell].nextSetBit(tile + 1))
                candidates.add(tile);
            candidates.sort((a, b) -> Integer.compare(costs[cell][a], costs[cell][b]));
            for (int tile : candidates) {
                BitSet[] branch = new BitSet[domains.length];
                for (int i = 0; i < branch.length; i++)
                    branch[i] = (BitSet) domains[i].clone();
                branch[cell].clear();
                branch[cell].set(tile);
                search(branch);
            }
        }

        private boolean propagate(BitSet[] domains) {
            boolean changed;
            do {
                changed = false;
                for (int cell = 0; cell < domains.length; cell++) {
                    int x = cell % width, y = cell / width;
                    int[] neighbors = {y > 0 ? cell - width : -1,
                        x + 1 < width ? cell + 1 : -1,
                        y + 1 < height ? cell + width : -1,
                        x > 0 ? cell - 1 : -1};
                    for (int side = 0; side < 4; side++) {
                        int neighbor = neighbors[side];
                        if (neighbor < 0) continue;
                        Set<String> edges = new HashSet<>();
                        for (int tile = domains[cell].nextSetBit(0); tile >= 0;
                             tile = domains[cell].nextSetBit(tile + 1))
                            edges.add(tiles.get(tile).connectors[side]);
                        int opposite = (side + 2) % 4;
                        for (int tile = domains[neighbor].nextSetBit(0); tile >= 0;) {
                            int following = domains[neighbor].nextSetBit(tile + 1);
                            if (!edges.contains(tiles.get(tile).connectors[opposite])) {
                                domains[neighbor].clear(tile);
                                changed = true;
                            }
                            tile = following;
                        }
                        if (domains[neighbor].isEmpty()) return false;
                    }
                }
            } while (changed);
            return true;
        }
    }

    private static boolean isNorthCornerNeighbor(Tile tile) {
        if (tile.shape.endsWith("-join") || tile.shape.contains("elbow")
            || tile.shape.contains("rounded-corner")
            || Arrays.stream(tile.corners).anyMatch(c -> c == 2))
            return false;
        return !List.of("top-diagonal-corners", "bottom-diagonal-corners",
            "top-v-nick", "bottom-v-nick", "top-v", "bottom-v").contains(tile.shape);
    }

    private static void preferVJunctions(int[] chosen, int[][] domains, int[][] initialDomains,
                                         int[] roads, List<Tile> tiles, int w, int h) {
        // A diagonal road meeting its mirror can solve as a flat bridge. Rematch
        // the small join around the paired V tiles when the connectors allow it.
        int upper = -1, lower = -1;
        for (int i = 0; i < tiles.size(); i++) {
            if (tiles.get(i).shape.equals("bottom-diagonal-corners")) upper = i;
            if (tiles.get(i).shape.equals("top-v-nick")) lower = i;
        }
        if (upper < 0 || lower < 0) return;
        for (int y = 2; y + 1 < h; y++) for (int x = 1; x + 1 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1 || roads[pos - w] != 0
                || roads[pos - w - 1] != 1 || roads[pos - w + 1] != 1) continue;
            tryVJunctionPatch(chosen, domains, initialDomains, tiles, w, h,
                x, y - 2, upper, lower);
        }
        int invertedUpper = -1, invertedLower = -1;
        for (int i = 0; i < tiles.size(); i++) {
            if (tiles.get(i).shape.equals("bottom-v-nick")) invertedUpper = i;
            if (tiles.get(i).shape.equals("top-diagonal-corners")) invertedLower = i;
        }
        if (invertedUpper < 0 || invertedLower < 0) return;
        for (int y = 2; y + 3 < h; y++) for (int x = 2; x + 2 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1 || roads[pos + w] != 0 || roads[pos + w - 1] != 1
                || roads[pos + w + 1] != 1) continue;
            tryWideVJunctionPatch(chosen, domains, initialDomains, roads, tiles, w, h,
                x, y, invertedUpper, invertedLower);
        }
        for (int y = 3; y + 1 < h; y++) for (int x = 2; x + 2 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1 || roads[pos - w] != 0
                || roads[pos - w - 1] != 1 || roads[pos - w + 1] != 1) continue;
            if (chosen[pos - 2 * w] != upper || chosen[pos - w] != lower)
                tryWideVJunctionPatch(chosen, domains, initialDomains, roads, tiles, w, h,
                    x, y - 2, upper, lower);
        }
        // Two diagonal roads can cross between four source cells rather than
        // sharing one. Join their four arms with the two V pairs so the center
        // stays narrow instead of becoming a flat road square.
        for (int y = 1; y + 2 < h; y++) for (int x = 1; x + 2 < w; x++) {
            int nw = y * w + x;
            if (roads[nw] != 1 || roads[nw + 1] != 1
                || roads[nw + w] != 1 || roads[nw + w + 1] != 1
                || roads[nw - w - 1] != 1 || roads[nw - w + 2] != 1
                || roads[nw + 2 * w - 1] != 1 || roads[nw + 2 * w + 2] != 1)
                continue;
            int[] previous = new int[6];
            for (int dy = -1; dy <= 0; dy++) for (int dx = -1; dx <= 1; dx++)
                previous[(dy + 1) * 3 + dx + 1] = chosen[(y + dy) * w + x + dx];
            if (!tryVJunctionPatch(chosen, domains, initialDomains, tiles, w, h,
                x, y - 1, upper, lower)) continue;
            if (tryVJunctionPatch(chosen, domains, initialDomains, tiles, w, h,
                x, y + 1, invertedUpper, invertedLower)) continue;
            for (int dy = -1; dy <= 0; dy++) for (int dx = -1; dx <= 1; dx++)
                chosen[(y + dy) * w + x + dx] = previous[(dy + 1) * 3 + dx + 1];
        }
    }

    private static boolean tryWideVJunctionPatch(int[] chosen, int[][] domains,
                                                 int[][] initialDomains, int[] roads,
                                                 List<Tile> tiles, int w, int h,
                                                 int x, int y, int upper, int lower) {
        int pw = 5, ph = 5;
        int left = x - pw / 2, top = y - 1;
        if (left < 0 || top < 0 || left + pw > w || top + ph > h) return false;
        for (int py = 0; py < ph; py++) for (int px = 0; px < pw; px++)
            if (roads[(top + py) * w + left + px] == 2) return false;
        int[] positions = new int[pw * ph]; int[][] options = new int[pw * ph][];
        for (int py = 0; py < ph; py++) for (int px = 0; px < pw; px++) {
            int local = py * pw + px;
            int cell = (top + py) * w + left + px;
            positions[local] = cell;
            int forced = cell == y * w + x ? upper : cell == (y + 1) * w + x ? lower : -1;
            options[local] = forced >= 0 ? new int[] {forced}
                : patchOptions(cell, chosen, domains, initialDomains, tiles, false);
            boolean preserveVPair = left + px == x
                && forced < 0
                && chosen[cell] >= 0 && (tiles.get(chosen[cell]).shape.equals("bottom-diagonal-corners")
                    || tiles.get(chosen[cell]).shape.equals("top-v-nick")
                    || tiles.get(chosen[cell]).shape.equals("bottom-v-nick")
                    || tiles.get(chosen[cell]).shape.equals("top-diagonal-corners"));
            if (preserveVPair) options[local] = new int[] {chosen[cell]};
            if (Math.abs(left + px - x) <= 1
                && Math.abs(top + py - y) <= 2
                && forced < 0 && !preserveVPair) {
                int[] old = options[local];
                int[] expanded = Arrays.copyOf(old, old.length + tiles.size());
                int count = old.length;
                for (int t = 0; t < tiles.size(); t++) {
                    Tile candidate = tiles.get(t);
                    if (candidate.shape.endsWith("-join")
                        || Arrays.stream(candidate.corners).anyMatch(c -> c == 2)) continue;
                    boolean duplicate = false;
                    for (int prior : old) if (prior == t) duplicate = true;
                    if (!duplicate) expanded[count++] = t;
                }
                options[local] = Arrays.copyOf(expanded, count);
            }
        }
        int[] assigned = new int[positions.length]; Arrays.fill(assigned, -1);
        int[] budget = {20_000};
        if (!searchPatch(0, assigned, positions, options, chosen, tiles,
            left, top, pw, ph, w, h, budget, false, false)) return false;
        for (int i = 0; i < positions.length; i++) chosen[positions[i]] = assigned[i];
        return true;
    }

    private static boolean tryVJunctionPatch(int[] chosen, int[][] domains, int[][] initialDomains,
                                             List<Tile> tiles, int w, int h,
                                             int x, int y, int upper, int lower) {
        if (x < 1 || x + 1 >= w || y < 0 || y + 1 >= h) return false;
        int upperPos = y * w + x, lowerPos = upperPos + w;
        if (Arrays.stream(initialDomains[upperPos]).noneMatch(tile -> tile == upper)
            || Arrays.stream(initialDomains[lowerPos]).noneMatch(tile -> tile == lower)) return false;
        int[] positions = new int[6];
        int[][] options = new int[6][];
        for (int py = 0; py < 2; py++) for (int px = 0; px < 3; px++) {
            int local = py * 3 + px;
            int cell = (y + py) * w + x + px - 1;
            positions[local] = cell;
            options[local] = px == 1 ? new int[] {py == 0 ? upper : lower}
                : patchOptions(cell, chosen, domains, initialDomains, tiles, false);
        }
        int[] assigned = new int[positions.length];
        Arrays.fill(assigned, -1);
        int[] budget = {20_000};
        if (!searchPatch(0, assigned, positions, options, chosen, tiles,
            x - 1, y, 3, 2, w, h, budget, false, false)) return false;
        for (int i = 0; i < positions.length; i++) chosen[positions[i]] = assigned[i];
        return true;
    }

    private static boolean searchPatch(int local, int[] assigned, int[] positions,
                                       int[][] options, int[] chosen, List<Tile> tiles,
                                       int left, int top, int patchWidth, int patchHeight,
                                       int w, int h, int[] budget, boolean smoothJoin,
                                       boolean roundedTarget) {
        if (local == positions.length) {
            if (!smoothJoin) return true;
            int beforeRounded = 0, afterRounded = 0;
            int beforeDiagonal = 0, afterDiagonal = 0;
            int beforeConvex = 0, afterConvex = 0;
            for (int i = 0; i < positions.length; i++) {
                int previous = chosen[positions[i]], current = assigned[i];
                if (previous >= 0) {
                    beforeRounded += isRoundedRoad(tiles.get(previous)) ? 1 : 0;
                    beforeDiagonal += isDiagonalRoad(tiles.get(previous)) ? 1 : 0;
                    beforeConvex += tiles.get(previous).shape.endsWith("-convex-elbow") ? 1 : 0;
                }
                afterRounded += isRoundedRoad(tiles.get(current)) ? 1 : 0;
                afterDiagonal += isDiagonalRoad(tiles.get(current)) ? 1 : 0;
                afterConvex += tiles.get(current).shape.endsWith("-convex-elbow") ? 1 : 0;
            }
            return (roundedTarget ? afterRounded < beforeRounded
                    : afterRounded <= beforeRounded && afterDiagonal > beforeDiagonal)
                && afterDiagonal >= beforeDiagonal && afterConvex >= beforeConvex;
        }
        if (--budget[0] < 0) return false;
        int px = local % patchWidth, py = local / patchWidth;
        int x = left + px, y = top + py;
        int[] neighbors = {y > 0 ? positions[local] - w : -1,
            x + 1 < w ? positions[local] + 1 : -1,
            y + 1 < h ? positions[local] + w : -1,
            x > 0 ? positions[local] - 1 : -1};
        int[] localNeighbors = {py > 0 ? local - patchWidth : -1,
            px + 1 < patchWidth ? local + 1 : -1,
            py + 1 < patchHeight ? local + patchWidth : -1,
            px > 0 ? local - 1 : -1};
        for (int candidate : options[local]) {
            Tile tile = tiles.get(candidate);
            boolean compatible = true;
            for (int side = 0; side < 4; side++) {
                if (neighbors[side] < 0) continue;
                int adjacent = localNeighbors[side] >= 0
                    ? assigned[localNeighbors[side]] : chosen[neighbors[side]];
                int opposite = (side + 2) % 4;
                if (adjacent >= 0) {
                    if (!tile.connectors[side].equals(tiles.get(adjacent).connectors[opposite])) {
                        compatible = false;
                        break;
                    }
                } else if (localNeighbors[side] >= 0 && !hasConnector(
                    tiles, options[localNeighbors[side]], opposite, tile.connectors[side])) {
                    compatible = false;
                    break;
                }
            }
            if (!compatible) continue;
            assigned[local] = candidate;
            if (searchPatch(local + 1, assigned, positions, options, chosen, tiles,
                left, top, patchWidth, patchHeight, w, h, budget, smoothJoin,
                roundedTarget)) return true;
            assigned[local] = -1;
        }
        return false;
    }

    private static boolean matchesNeighbors(int candidate, int pos, int changedPos,
                                            int changedTile, int[] chosen, List<Tile> tiles,
                                            int w, int h) {
        int x = pos % w, y = pos / w;
        int[] neighbors = {y > 0 ? pos - w : -1, x + 1 < w ? pos + 1 : -1,
            y + 1 < h ? pos + w : -1, x > 0 ? pos - 1 : -1};
        for (int side = 0; side < 4; side++) {
            int neighbor = neighbors[side];
            if (neighbor < 0) continue;
            int adjacent = neighbor == changedPos ? changedTile : chosen[neighbor];
            if (adjacent >= 0 && !tiles.get(candidate).connectors[side].equals(
                tiles.get(adjacent).connectors[(side + 2) % 4])) return false;
        }
        return true;
    }

    private static boolean isDiagonalRoad(Tile tile) {
        boolean diagonal = tile.shape.endsWith("-diagonal-corner")
            || tile.shape.endsWith("-diagonal-corners")
            || tile.shape.endsWith("-concave-elbow")
            || tile.shape.endsWith("-convex-elbow");
        boolean road = false, grass = false;
        for (int corner : tile.corners) {
            road |= corner == 1;
            grass |= corner == 0;
        }
        return diagonal && road && grass;
    }

    private static boolean isStraightRoad(Tile tile) {
        if (!tile.shape.equals("horizontal") && !tile.shape.equals("vertical")) return false;
        boolean road = false, grass = false;
        for (int corner : tile.corners) {
            road |= corner == 1;
            grass |= corner == 0;
        }
        return road && grass;
    }

    private static boolean isRoundedRoad(Tile tile) {
        if (!tile.shape.endsWith("-rounded-corner")) return false;
        boolean road = false, grass = false;
        for (int corner : tile.corners) {
            road |= corner == 1;
            grass |= corner == 0;
        }
        return road && grass;
    }

    private static String corners(int nw, int ne, int sw, int se) {
        return "[" + TERRAIN[nw] + ", " + TERRAIN[ne] + ", "
            + TERRAIN[sw] + ", " + TERRAIN[se] + "]";
    }

    private static boolean[] northDiagonalCornerZone(int[] roads, int w, int h) {
        boolean[] zone = new boolean[roads.length];
        for (int y = 2; y + 1 < h; y++) for (int x = 2; x + 2 < w; x++) {
            int pos = y * w + x;
            if (roads[pos] != 1 || roads[pos - w - 1] != 1 || roads[pos - w + 1] != 1
                || roads[pos - 2 * w - 2] != 1 || roads[pos - 2 * w + 2] != 1
                || roads[pos - 1] == 1 || roads[pos + 1] == 1
                || roads[pos + w - 1] == 1 || roads[pos + w] == 1
                || roads[pos + w + 1] == 1) continue;
            for (int direction : new int[] {-1, 1}) {
                int cx = x, cy = y;
                while (cx >= 0 && cx < w && cy >= 0 && roads[cy * w + cx] == 1) {
                    for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
                        int nx = cx + dx, ny = cy + dy;
                        if (nx >= 0 && nx < w && ny >= 0 && ny < h)
                            zone[ny * w + nx] = true;
                    }
                    cx += direction;
                    cy--;
                }
            }
        }
        return zone;
    }

    private static int[] preferNonElbows(int[] domain, List<Tile> tiles) {
        int[] ordered = domain.clone();
        int next = 0;
        for (int candidate : domain)
            if (!tiles.get(candidate).shape.contains("elbow")) ordered[next++] = candidate;
        for (int candidate : domain)
            if (tiles.get(candidate).shape.contains("elbow")) ordered[next++] = candidate;
        return ordered;
    }

    private static int[] withoutNewV(int[] domain, List<Tile> tiles, boolean keepBottomV) {
        int[] filtered = new int[domain.length];
        int count = 0;
        for (int candidate : domain) {
            String shape = tiles.get(candidate).shape;
            if (!shape.equals("top-v") && !shape.equals("left-v")
                && !shape.endsWith("-join")
                && (keepBottomV || !shape.equals("bottom-v")))
                filtered[count++] = candidate;
        }
        return count == domain.length ? domain : Arrays.copyOf(filtered, count);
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

    static int[] diagonalTiles(List<Tile> tiles, int nw, int ne, int sw, int se,
                               int gainMask) {
        if (nw == 1 && ne == 1 && sw == 1 && se == 1)
            return matchingTiles(tiles, nw, ne, sw, se);
        int[] result = new int[tiles.size()];
        int count = 0;
        for (int pass = 0; pass < 3; pass++) for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            int differences = (tile.corners[0] == nw ? 0 : 1) + (tile.corners[1] == ne ? 0 : 1)
                + (tile.corners[2] == sw ? 0 : 1) + (tile.corners[3] == se ? 0 : 1);
            boolean newRoadShape = tile.shape.endsWith("-diagonal-corner")
                || tile.shape.endsWith("-diagonal-corners")
                || tile.shape.endsWith("-concave-elbow")
                || tile.shape.endsWith("-convex-elbow");
            boolean roadAndGrass = Arrays.stream(tile.corners).anyMatch(c -> c == 0)
                && Arrays.stream(tile.corners).anyMatch(c -> c == 1);
            int roadGain = (nw == 0 && tile.corners[0] == 1 ? 1 : 0)
                | (ne == 0 && tile.corners[1] == 1 ? 2 : 0)
                | (sw == 0 && tile.corners[2] == 1 ? 4 : 0)
                | (se == 0 && tile.corners[3] == 1 ? 8 : 0);
            boolean supportedGain = roadGain == 0 || (roadGain & gainMask) != 0;
            if ((pass == 0 && newRoadShape && roadAndGrass && differences == 0)
                || (pass == 1 && newRoadShape && roadAndGrass && differences == 1 && supportedGain)
                || (pass == 2 && differences == 0 && !newRoadShape))
                result[count++] = i;
        }
        return Arrays.copyOf(result, count);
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
                } else if (tile.shape.equals(tiles.get(chosen[pos]).shape)
                    && Arrays.equals(tile.connectors, tiles.get(chosen[pos]).connectors)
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
                    out.write("[");
                    out.write(tileIndex < 0 ? "-1" : Integer.toString(tiles.get(tileIndex).index));
                    out.write("]");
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

    /** Render every tile layer at the sprite sheet's native tile size. */
    static void writeLayeredPng(Path path, int[][][] map, BufferedImage sheet, int size)
            throws IOException {
        int w = map[0].length, h = map.length;
        if ((long) w * size * 4 + 1 > Integer.MAX_VALUE || (long) h * size > Integer.MAX_VALUE)
            throw new IOException("Map dimensions exceed PNG limits");
        int columns = sheet.getWidth() / size;
        int spriteCount = columns * (sheet.getHeight() / size);
        byte[][][] spriteRows = new byte[spriteCount][size][];
        for (int index = 0; index < spriteCount; index++) {
            int tileX = index % columns * size, tileY = index / columns * size;
            for (int sy = 0; sy < size; sy++) {
                byte[] row = new byte[size * 4];
                for (int sx = 0; sx < size; sx++) {
                    int argb = sheet.getRGB(tileX + sx, tileY + sy);
                    int offset = sx * 4;
                    row[offset] = (byte) (argb >>> 16);
                    row[offset + 1] = (byte) (argb >>> 8);
                    row[offset + 2] = (byte) argb;
                    row[offset + 3] = (byte) (argb >>> 24);
                }
                spriteRows[index][sy] = row;
            }
        }
        byte[] outputRow = new byte[w * size * 4 + 1];
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(Files.newOutputStream(path)))) {
            out.write(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});
            byte[] header = new byte[13];
            writeInt(header, 0, w * size);
            writeInt(header, 4, h * size);
            header[8] = 8;
            header[9] = 6;
            writeChunk(out, "IHDR", header, header.length);
            try (DeflaterOutputStream compressed = new DeflaterOutputStream(new IdatStream(out))) {
                for (int y = 0; y < h; y++) for (int sy = 0; sy < size; sy++) {
                    for (int x = 0; x < w; x++) {
                        int offset = 1 + x * size * 4;
                        Arrays.fill(outputRow, offset, offset + size * 4, (byte) 0);
                        for (int index : map[y][x]) {
                            if (index < 0) continue;
                            byte[] sprite = spriteRows[index][sy];
                            for (int sx = 0; sx < size; sx++)
                                compositePixel(outputRow, offset + sx * 4, sprite, sx * 4);
                        }
                    }
                    compressed.write(outputRow);
                }
            }
            writeChunk(out, "IEND", new byte[0], 0);
        }
    }

    private static void compositePixel(byte[] destination, int d, byte[] source, int s) {
        int foregroundAlpha = source[s + 3] & 255;
        if (foregroundAlpha == 0) return;
        if (foregroundAlpha == 255) {
            System.arraycopy(source, s, destination, d, 4);
            return;
        }
        int backgroundAlpha = destination[d + 3] & 255;
        int inverse = 255 - foregroundAlpha;
        int outputAlpha = foregroundAlpha + (backgroundAlpha * inverse + 127) / 255;
        for (int channel = 0; channel < 3; channel++) {
            int numerator = (source[s + channel] & 255) * foregroundAlpha * 255
                + (destination[d + channel] & 255) * backgroundAlpha * inverse;
            destination[d + channel] = (byte) ((numerator + outputAlpha * 127)
                / (outputAlpha * 255));
        }
        destination[d + 3] = (byte) outputAlpha;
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

    static record Tile(int index, String shape, int[] corners, String[] connectors) {}

    static List<Tile> readTiles(Path path) throws IOException {
        List<Tile> tiles = new ArrayList<>();
        Set<Integer> usedIndices = new HashSet<>();
        try (JsonParser parser = JSON.createParser(path.toFile())) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IOException("Invalid tile metadata: expected array");
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.START_OBJECT) throw new IOException("Invalid tile metadata: expected object");
                Integer index = null; String shape = null; List<String> terrain = null, connectors = null;
                boolean background = true;
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    if (parser.currentToken() != JsonToken.FIELD_NAME) throw new IOException("Invalid tile metadata: expected field");
                    String field = parser.currentName();
                    parser.nextToken();
                    switch (field) {
                        case "index" -> index = readIndex(parser);
                        case "shape" -> shape = readString(parser);
                        case "terrain" -> terrain = readStrings(parser);
                        case "connectors" -> connectors = readStrings(parser);
                        case "is_background" -> background = parser.getBooleanValue();
                        case "object" -> readString(parser);
                        default -> throw new IOException("Invalid tile metadata: unknown field " + field);
                    }
                }
                if (!background) continue;
                if (index == null || shape == null || terrain == null || connectors == null)
                    throw new IOException("Invalid tile metadata: index, terrain, shape and connectors are required");
                if (!usedIndices.add(index))
                    throw new IOException("Invalid tile metadata: duplicate index " + index);
                if (connectors.size() != 1 && connectors.size() != 4)
                    throw new IOException("Invalid tile metadata at index " + index + ": expected one or four connectors");
                String[] edges = connectors.size() == 1
                    ? new String[] {connectors.get(0), connectors.get(0), connectors.get(0), connectors.get(0)}
                    : connectors.toArray(new String[0]);
                for (String edge : edges) if (edge.isBlank()) throw new IOException("Invalid tile metadata: blank connector");
                // New sprite cells may have connectors before their shape is
                // named. Keep tessellation usable until the shape is supplied.
                if (shape.equals("pending")) continue;
                int[] corners = shapeCorners(shape, terrain);
                tiles.add(new Tile(index, shape, corners, edges));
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
            case "top-v-nick", "bottom-v-nick", "left_v_nick", "right_v_nick"
                -> new int[] {a, a, a, a};
            case "bottom-v" -> new int[] {b, b, a, a};
            case "top-v" -> new int[] {a, a, b, b};
            case "horizontal" -> new int[] {a, a, b, b};
            case "top-diagonal-corners" -> new int[] {b, b, a, a};
            case "bottom-diagonal-corners" -> new int[] {a, a, b, b};
            case "vertical" -> new int[] {a, b, a, b};
            case "right_diagonal_corners" -> new int[] {a, b, a, b};
            case "left_diagonal_corners" -> new int[] {b, a, b, a};
            case "right-v" -> new int[] {a, b, a, b};
            case "left-v" -> new int[] {b, a, b, a};
            case "top-left-horizontal-convex-elbow", "top-right-horizontal-convex-elbow",
                 "bottom-left-horizontal-convex-elbow", "bottom-right-horizontal-convex-elbow"
                -> new int[] {a, a, b, b};
            case "top-left-vertical-convex-elbow", "top-right-vertical-convex-elbow",
                 "bottom-left-vertical-convex-elbow", "bottom-right-vertical-convex-elbow"
                -> new int[] {a, b, a, b};
            case "horizontal-with-bottom-left-diagonal-corner",
                 "vertical-with-top-right-diagonal-corner"
                -> new int[] {b, a, a, a};
            case "horizontal-with-bottom-right-diagonal-corner",
                 "vertical-with-top-left-diagonal-corner"
                -> new int[] {a, b, a, a};
            case "horizontal-with-top-left-diagonal-corner",
                 "vertical-with-bottom-right-diagonal-corner"
                -> new int[] {a, a, b, a};
            case "horizontal-with-top-right-diagonal-corner",
                 "vertical-with-bottom-left-diagonal-corner"
                -> new int[] {a, a, a, b};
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
            case "top-left-vertical-concave-elbow", "top-left-horizontal-concave-elbow", "top-left-diagonal-corner"
                -> new int[] {b, a, a, a};
            case "top-right-vertical-concave-elbow", "top-right-horizontal-concave-elbow",
                 "top-right-diagonal-corner", "top-right-diagonal-corner-join"
                -> new int[] {a, b, a, a};
            case "bottom-left-vertical-concave-elbow", "bottom-left-horizontal-concave-elbow", "bottom-left-diagonal-corner"
                -> new int[] {a, a, b, a};
            case "bottom-right-vertical-concave-elbow", "bottom-right-horizontal-concave-elbow", "bottom-right-diagonal-corner"
                -> new int[] {a, a, a, b};
            default -> throw new IOException("Invalid tile metadata: unknown shape " + shape);
        };
    }

    private static int terrainCode(String value) throws IOException {
        for (int i = 0; i < TERRAIN.length; i++) if (TERRAIN[i].equals(value)) return i;
        throw new IOException("Invalid tile metadata: unknown terrain " + value);
    }

    private void invalid(String message) { throw new CommandLine.ParameterException(spec.commandLine(), message); }
}
