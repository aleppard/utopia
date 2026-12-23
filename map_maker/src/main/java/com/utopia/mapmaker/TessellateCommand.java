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
            int fill = touchesWater(source, sourceWidth, sourceHeight, lower)
                && !touchesWater(source, sourceWidth, sourceHeight, upper) ? upper : lower;
            if (!touchesWater(source, sourceWidth, sourceHeight, fill)) roadFill[fill] = true;
        }
        for (int i = 0; i < source.length; i++) if (roadFill[i]) source[i] = 1;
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
            boolean diagonal = diagonalZone[y * w + x];
            int gainMask = diagonal ? supportedRoadGain(source, sourceWidth, sourceHeight,
                x, y, tilesPerPixel) : 0;
            int cacheKey = key + (diagonal ? 81 * (gainMask + 1) : 0);
            int[] domain = cache.computeIfAbsent(cacheKey, k -> diagonal
                ? diagonalTiles(tiles, nw, ne, sw, se, gainMask)
                : matchingTiles(tiles, nw, ne, sw, se));
            domains[y * w + x] = domain;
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

    private static boolean touchesWater(int[] source, int width, int height, int cell) {
        int x = cell % width, y = cell / width;
        for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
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
            int x = pos % w, y = pos / w;
            for (int radius = 2; radius <= 3 && chosen[pos] < 0; radius++) {
                int left = Math.max(0, x - radius), top = Math.max(0, y - radius);
                int right = Math.min(w - 1, x + radius), bottom = Math.min(h - 1, y + radius);
                int patchWidth = right - left + 1, patchHeight = bottom - top + 1;
                int[] positions = new int[patchWidth * patchHeight];
                int[][] options = new int[positions.length][];
                for (int py = 0; py < patchHeight; py++) for (int px = 0; px < patchWidth; px++) {
                    int local = py * patchWidth + px;
                    int cell = (top + py) * w + left + px;
                    positions[local] = cell;
                    options[local] = patchOptions(cell, chosen, domains, initialDomains, tiles);
                }
                int[] assigned = new int[positions.length];
                Arrays.fill(assigned, -1);
                int[] budget = {200_000};
                if (searchPatch(0, assigned, positions, options, chosen, tiles,
                    left, top, patchWidth, patchHeight, w, h, budget)) {
                    for (int i = 0; i < positions.length; i++) chosen[positions[i]] = assigned[i];
                }
            }
        }
    }

    private static int[] patchOptions(int pos, int[] chosen, int[][] domains,
                                      int[][] initialDomains, List<Tile> tiles) {
        List<Integer> result = new ArrayList<>();
        if (chosen[pos] >= 0) result.add(chosen[pos]);
        for (int preference = 0; preference < 2; preference++) {
            for (int[] domain : new int[][] {initialDomains[pos], domains[pos]}) {
                for (int candidate : domain) {
                    if (isDiagonalRoad(tiles.get(candidate)) != (preference == 0)) continue;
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

    private static boolean searchPatch(int local, int[] assigned, int[] positions,
                                       int[][] options, int[] chosen, List<Tile> tiles,
                                       int left, int top, int patchWidth, int patchHeight,
                                       int w, int h, int[] budget) {
        if (local == positions.length) return true;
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
                left, top, patchWidth, patchHeight, w, h, budget)) return true;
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
            || tile.shape.endsWith("-vertical-concave-elbow")
            || tile.shape.endsWith("-horizontal-concave-elbow");
        boolean road = false, grass = false;
        for (int corner : tile.corners) {
            road |= corner == 1;
            grass |= corner == 0;
        }
        return diagonal && road && grass;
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

    private static int[] matchingTiles(List<Tile> tiles, int nw, int ne, int sw, int se) {
        int[] found = new int[tiles.size()]; int n = 0;
        for (int i = 0; i < tiles.size(); i++) {
            Tile t = tiles.get(i);
            if (t.corners[0] == nw && t.corners[1] == ne
                && t.corners[2] == sw && t.corners[3] == se) found[n++] = i;
        }
        return Arrays.copyOf(found, n);
    }

    private static int[] diagonalTiles(List<Tile> tiles, int nw, int ne, int sw, int se,
                                       int gainMask) {
        int[] result = new int[tiles.size()];
        int count = 0;
        for (int pass = 0; pass < 3; pass++) for (int i = 0; i < tiles.size(); i++) {
            Tile tile = tiles.get(i);
            int differences = (tile.corners[0] == nw ? 0 : 1) + (tile.corners[1] == ne ? 0 : 1)
                + (tile.corners[2] == sw ? 0 : 1) + (tile.corners[3] == se ? 0 : 1);
            boolean newRoadShape = tile.shape.endsWith("-diagonal-corner")
                || tile.shape.endsWith("-vertical-concave-elbow")
                || tile.shape.endsWith("-horizontal-concave-elbow");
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

    private record Tile(int index, String shape, int[] corners, String[] connectors) {}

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
            case "top-left-vertical-concave-elbow", "top-left-horizontal-concave-elbow", "top-left-diagonal-corner"
                -> new int[] {b, a, a, a};
            case "top-right-vertical-concave-elbow", "top-right-horizontal-concave-elbow", "top-right-diagonal-corner"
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
