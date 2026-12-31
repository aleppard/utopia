package com.utopia.mapmaker;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import javax.imageio.ImageIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import picocli.CommandLine;

@RunWith(Parameterized.class)
public class TessellateRoadSnapshotTest {
    private static final int SOURCE_TILES = 10;
    private static final int TILE_SIZE = 32;

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> cases() {
        return Arrays.asList(new Object[][] {
            {"straight_horizontal", 4, 4}, {"straight_vertical", 4, 4},
            {"cardinal_crossroads", 3, 3},
            {"cardinal_t_no_north", 3, 4}, {"cardinal_t_no_east", 3, 3},
            {"cardinal_t_no_south", 3, 3}, {"cardinal_t_no_west", 4, 3},
            {"cardinal_adjust_horizontal_up", 4, 3},
            {"cardinal_adjust_horizontal_down", 4, 3},
            {"cardinal_adjust_vertical_left", 3, 4},
            {"cardinal_adjust_vertical_right", 3, 4},
            {"cardinal_northwest_corner", 2, 3},
            {"cardinal_northeast_corner", 2, 3},
            {"cardinal_southeast_corner", 2, 3},
            {"cardinal_southwest_corner", 2, 3},
            {"diagonal_sw_to_ne", 4, 3},
            {"diagonal_nw_to_se", 3, 4},
            {"diagonal_crossroads", 2, 3},
            {"diagonal_t_no_northwest", 3, 3},
            {"diagonal_t_no_northeast", 3, 3},
            {"diagonal_t_no_northeast2", 2, 3},
            {"diagonal_t_no_southeast", 3, 1},
            {"diagonal_t_no_southwest", 3, 3},
            {"diagonal_t_no_southwest2", 4, 3},
            {"diagonal_t_no_southwest_then_south", 3, 2},
            {"diagonal_adjust_northeast", 2, 2},
            {"diagonal_adjust_southeast", 4, 2},
            {"diagonal_north_corner", 3, 3},
            {"diagonal_south_corner", 3, 3},
            {"diagonal_east_corner", 3, 4},
            {"diagonal_west_corner", 3, 3},
            {"cardinal_oblique_t", 2, 1},
            {"road_end_north", 3, 4}, {"road_end_east", 3, 3},
            {"road_end_south", 3, 3}, {"road_end_west", 4, 3},
            {"road_end_northwest", 2, 3}, {"road_end_northeast", 5, 3},
            {"road_end_southeast", 4, 4}, {"road_end_southwest", 2, 4}
        });
    }

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private final String name;
    private final int cropX, cropY;

    public TessellateRoadSnapshotTest(String name, int cropX, int cropY) {
        this.name = name;
        this.cropX = cropX;
        this.cropY = cropY;
    }

    @Test public void rendersExpectedRoad() throws IOException, URISyntaxException {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json");
        Path water = dir.resolve("water.json");
        String heightRow = "[" + String.join(",", java.util.Collections.nCopies(SOURCE_TILES, "0.5")) + "]";
        String waterRow = "[" + String.join(",", java.util.Collections.nCopies(SOURCE_TILES, "1")) + "]";
        Files.writeString(height, "[" + String.join(",", java.util.Collections.nCopies(SOURCE_TILES, heightRow)) + "]");
        Files.writeString(water, "[" + String.join(",", java.util.Collections.nCopies(SOURCE_TILES, waterRow)) + "]");

        Path vectors = resource(name + ".json");
        Path expectedPng = resource(name + ".png");
        Path output = dir.resolve(name);
        Path assets = Path.of("..", "src", "main", "resources", "assets");
        int status = new CommandLine(new MapMakerCommand()).execute(
            "tessellate", "--height-map", height.toString(), "--water-map", water.toString(),
            "--road-map", vectors.toString(), "--tile-image", assets.resolve("tiles.png").toString(),
            "--tile-metadata", assets.resolve("tiles.json").toString(),
            "--output", output.toString(), "--seed=42");
        assertEquals(name + " command status", 0, status);
        assertEquals(name + " missing tiles", 1,
            Files.readAllLines(Path.of(output + "_missing_tiles.log")).size());

        BufferedImage expected = ImageIO.read(expectedPng.toFile());
        BufferedImage actual = ImageIO.read(Path.of(output + ".png").toFile());
        assertNotNull(name + " expected PNG", expected);
        assertNotNull(name + " actual PNG", actual);
        assertEquals(SOURCE_TILES * TILE_SIZE, actual.getWidth());
        assertEquals(SOURCE_TILES * TILE_SIZE, actual.getHeight());
        assertEquals(name + " reference width", 0, expected.getWidth() % TILE_SIZE);
        assertEquals(name + " reference height", 0, expected.getHeight() % TILE_SIZE);
        boolean[] expectedRoad = roadMask(expected);
        boolean[] actualRoad = roadMask(actual);
        assertTrue(name + " crop within output width",
            cropX * TILE_SIZE + expected.getWidth() <= actual.getWidth());
        assertTrue(name + " crop within output height",
            cropY * TILE_SIZE + expected.getHeight() <= actual.getHeight());
        for (int y = 0; y < expected.getHeight(); y++)
            for (int x = 0; x < expected.getWidth(); x++) {
                if ((expected.getRGB(x, y) >>> 24) == 0) continue;
                boolean wanted = expectedRoad[y * expected.getWidth() + x];
                boolean got = actualRoad[(cropY * TILE_SIZE + y) * actual.getWidth()
                    + cropX * TILE_SIZE + x];
                assertEquals(name + " road at pixel (" + x + ", " + y + ")", wanted, got);
            }
    }

    private static boolean[] roadMask(BufferedImage image) {
        int width = image.getWidth(), height = image.getHeight();
        boolean[] candidate = new boolean[width * height];
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int color = image.getRGB(x, y);
            candidate[y * width + x] = (color >>> 24) != 0
                && ((color >>> 16) & 0xff) > ((color >>> 8) & 0xff);
        }
        boolean[] seen = new boolean[candidate.length], result = new boolean[candidate.length];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        java.util.ArrayList<Integer> component = new java.util.ArrayList<>();
        for (int start = 0; start < candidate.length; start++) {
            if (!candidate[start] || seen[start]) continue;
            queue.add(start);
            seen[start] = true;
            component.clear();
            while (!queue.isEmpty()) {
                int pos = queue.removeFirst();
                component.add(pos);
                int x = pos % width, y = pos / width;
                int[] neighbors = {x > 0 ? pos - 1 : -1, x + 1 < width ? pos + 1 : -1,
                    y > 0 ? pos - width : -1, y + 1 < height ? pos + width : -1};
                for (int next : neighbors) {
                    if (next >= 0 && candidate[next] && !seen[next]) {
                        seen[next] = true;
                        queue.add(next);
                    }
                }
            }
            if (component.size() >= 100) for (int pos : component) result[pos] = true;
        }
        return result;
    }

    private static Path resource(String file) throws URISyntaxException {
        var url = TessellateRoadSnapshotTest.class.getResource("/road_cases/" + file);
        assertNotNull("Missing road fixture: " + file, url);
        return Path.of(url.toURI());
    }
}
