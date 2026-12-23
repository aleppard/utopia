package com.utopia.mapmaker;

import static org.junit.Assert.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import picocli.CommandLine;

public class PathsCommandTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void writesReproducibleRoadsOverTheInputTerrain() throws Exception {
        HeightMapIO.Map map = sampleMap();
        boolean[] water = water(map);
        Path heightPath = temporaryFolder.getRoot().toPath().resolve("height.json");
        Path waterPath = temporaryFolder.getRoot().toPath().resolve("water.json");
        Path output = temporaryFolder.getRoot().toPath().resolve("network");
        HeightMapIO.writeJson(heightPath, map);
        HeightMapIO.writeWaterJson(waterPath, map, water);
        String[] args = {"paths", "--height-map", heightPath.toString(),
                         "--water-map", waterPath.toString(), "--output", output.toString(),
                         "--primary-count", "4", "--secondary-count", "2",
                         "--tertiary-count", "3", "--min-spacing", "3", "--seed", "42"};
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(args));
        Path roadsPath = Path.of(output + "_roads.json"), pngPath = Path.of(output + ".png");
        List<RoadNetworkIO.Segment> segments = RoadNetworkIO.readRoads(roadsPath, 48, 48);
        assertTrue(Files.readString(roadsPath).contains("\"type\": \"primary\""));
        int[] counts = new int[4];
        for (RoadNetworkIO.Segment segment : segments) {
            assertTrue(segment.cells().length > 0);
            counts[segment.type()]++;
            for (int cell : segment.cells()) assertTrue(cell >= 0 && cell < 48 * 48);
        }
        assertTrue(counts[1] > 0);
        assertTrue(counts[2] > 0);
        assertTrue(counts[3] > 0);
        byte[] roads = RoadNetworkIO.rasterize(segments, 48, 48);
        RoadNetworkGenerator.Result generated = new RoadNetworkGenerator(map, water,
            new int[] {4, 2, 3}, new double[] {.6, .3, .1}, 3, 3, 42).generate();
        assertArrayEquals(generated.roads(), roads);
        int roadCells = 0;
        for (byte road : roads) if (road > 0) roadCells++;
        assertTrue(roadCells > 0);
        BufferedImage png = ImageIO.read(pngPath.toFile());
        assertEquals(48, png.getWidth());
        assertEquals(48, png.getHeight());
        assertEquals(TerrainPalette.WATER, png.getRGB(0, 0) & 0xffffff);
        byte[] firstRoads = Files.readAllBytes(roadsPath), firstPng = Files.readAllBytes(pngPath);
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(args));
        assertArrayEquals(firstRoads, Files.readAllBytes(roadsPath));
        assertArrayEquals(firstPng, Files.readAllBytes(pngPath));
    }

    @Test
    public void spacesNodesByWaterAndConnectsPrimaryNetwork() {
        HeightMapIO.Map map = sampleMap();
        boolean[] water = water(map);
        RoadNetworkGenerator.Result result = new RoadNetworkGenerator(map, water,
            new int[] {4, 2, 3}, new double[] {1, 1, 1}, 3, 3, 42).generate();
        assertArrayEquals(result.roads(), RoadNetworkIO.rasterize(result.segments(), 48, 48));
        for (RoadNetworkGenerator.Node node : result.nodes()) {
            int cell = node.cell(), x = cell % 48, y = cell / 48;
            assertFalse(water[cell]);
            boolean adjacent = false;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (water[(y + dy) * 48 + x + dx]) adjacent = true;
                }
            }
            assertTrue(adjacent);
        }
        for (int i = 0; i < result.nodes().length; i++) {
            for (int j = i + 1; j < result.nodes().length; j++) {
                int a = result.nodes()[i].cell(), b = result.nodes()[j].cell();
                int dx = a % 48 - b % 48, dy = a / 48 - b / 48;
                assertTrue(dx * dx + dy * dy >= 9);
            }
        }
        boolean[] seen = new boolean[result.roads().length];
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        int start = result.nodes()[0].cell();
        queue.add(start);
        seen[start] = true;
        while (!queue.isEmpty()) {
            int cell = queue.removeFirst(), x = cell % 48, y = cell / 48;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx, ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= 48 || ny >= 48) continue;
                    int next = ny * 48 + nx;
                    if (!seen[next] && result.roads()[next] != 0) {
                        seen[next] = true;
                        queue.add(next);
                    }
                }
            }
        }
        for (int i = 0; i < 4; i++) assertTrue(seen[result.nodes()[i].cell()]);
    }

    @Test
    public void rasterizesSegmentsThatJoinInTheMiddle() throws Exception {
        Path path = temporaryFolder.getRoot().toPath().resolve("junction.json");
        Files.writeString(path, """
            [
              {"type":"primary","points":[[1,2],[5,2]]},
              {"type":"secondary","points":[[3,4],[3,2]]},
              {"type":"tertiary","points":[[5,2],[6,3]]}
            ]
            """);
        List<RoadNetworkIO.Segment> segments = RoadNetworkIO.readRoads(path, 7, 5);
        assertEquals(3, segments.size());
        assertEquals(3, segments.get(1).cells()[1] % 7);
        byte[] roads = RoadNetworkIO.rasterize(segments, 7, 5);
        assertEquals(1, roads[2 * 7 + 2]); // filled between the primary endpoints
        assertEquals(1, roads[2 * 7 + 3]); // primary wins at the junction
        assertEquals(2, roads[3 * 7 + 3]);
        assertEquals(3, roads[3 * 7 + 6]);
        assertEquals(0, roads[1 * 7 + 1]); // all roads have one-cell width
    }

    @Test
    public void rejectsRoadMatrixAndOutOfBoundsPoints() throws Exception {
        Path path = temporaryFolder.getRoot().toPath().resolve("invalid-roads.json");
        Files.writeString(path, "[[0,1],[1,0]]");
        assertThrows(IOException.class, () -> RoadNetworkIO.readRoads(path, 2, 2));
        Files.writeString(path, "[{\"type\":\"primary\",\"points\":[[2,0]]}]");
        assertThrows(IOException.class, () -> RoadNetworkIO.readRoads(path, 2, 2));
    }

    @Test
    public void previewShowsBridgeOverWater() throws Exception {
        float[] heights = {.5f, .5f, .5f, .5f, .5f, .5f, .5f, .5f, .5f};
        HeightMapIO.Map map = new HeightMapIO.Map(3, 3, heights);
        boolean[] water = new boolean[9];
        water[4] = true;
        byte[] roads = new byte[9];
        roads[4] = 1;
        Path pngPath = temporaryFolder.getRoot().toPath().resolve("bridge.png");
        RoadNetworkIO.writePreview(pngPath, map, water, roads,
                                   new RoadNetworkGenerator.Node[0], .25);
        BufferedImage image = ImageIO.read(pngPath.toFile());
        assertEquals(0x704222, image.getRGB(1, 1) & 0xffffff);
        roads[4] = 0;
        RoadNetworkIO.writePreview(pngPath, map, water, roads,
                                   new RoadNetworkGenerator.Node[0], .25);
        assertEquals(TerrainPalette.WATER, ImageIO.read(pngPath.toFile()).getRGB(1, 1) & 0xffffff);
    }

    @Test
    public void previewDrawsNodeLevelsAsBrownCircles() throws Exception {
        int size = 36;
        float[] heights = new float[size * size];
        java.util.Arrays.fill(heights, .5f);
        HeightMapIO.Map map = new HeightMapIO.Map(size, size, heights);
        RoadNetworkGenerator.Node[] nodes = {
            new RoadNetworkGenerator.Node(1, 9 * size + 9),
            new RoadNetworkGenerator.Node(2, 9 * size + 27),
            new RoadNetworkGenerator.Node(3, 27 * size + 18)
        };
        Path pngPath = temporaryFolder.getRoot().toPath().resolve("nodes.png");
        RoadNetworkIO.writePreview(pngPath, map, new boolean[size * size],
                                   new byte[size * size], nodes, .25);
        BufferedImage image = ImageIO.read(pngPath.toFile());
        int background = TerrainPalette.color(.5, .25);
        assertEquals(0x704222, image.getRGB(12, 13) & 0xffffff); // radius 5: 3-4-5
        assertEquals(background, image.getRGB(13, 13) & 0xffffff);
        assertEquals(0x704222, image.getRGB(27, 12) & 0xffffff); // radius 3
        assertEquals(background, image.getRGB(27, 13) & 0xffffff);
        assertEquals(0x704222, image.getRGB(19, 27) & 0xffffff); // radius 1
        assertEquals(background, image.getRGB(19, 28) & 0xffffff);
    }

    @Test
    public void pathWaterDistanceAvoidsFollowingShoreButAllowsBridge() {
        int size = 24;
        float[] heights = new float[size * size];
        java.util.Arrays.fill(heights, .4f);
        HeightMapIO.Map map = new HeightMapIO.Map(size, size, heights);
        byte[] roads = new byte[size * size];
        boolean[] shoreline = new boolean[size * size];
        for (int y = 0; y < size; y++) shoreline[y * size] = true;
        int start = 2 * size + 1, target = 21 * size + 1;
        GridRouter.Path noClearance = new GridRouter(map, shoreline, 0).route(start, target, roads, 1);
        GridRouter.Path withClearance = new GridRouter(map, shoreline, 3).route(start, target, roads, 1);
        GridRouter.Path wideRoad = new GridRouter(map, shoreline, 3).route(start, target, roads, 2);
        assertTrue(java.util.Arrays.stream(noClearance.cells())
            .anyMatch(cell -> cell / size == 12 && cell % size == 1));
        assertTrue(java.util.Arrays.stream(withClearance.cells())
            .anyMatch(cell -> cell / size == 12 && cell % size >= 3));
        assertTrue(java.util.Arrays.stream(wideRoad.cells())
            .anyMatch(cell -> cell / size == 12 && cell % size >= 4));

        boolean[] river = new boolean[size * size];
        for (int y = 0; y < size; y++) river[y * size + 12] = true;
        GridRouter.Path crossing = new GridRouter(map, river, 3)
            .route(12 * size + 6, 12 * size + 18, roads, 1);
        assertTrue(java.util.Arrays.stream(crossing.cells())
            .anyMatch(cell -> cell / size == 12 && cell % size == 12));
    }

    @Test
    public void rejectsMissingWorkAndNonBinaryWater() throws Exception {
        HeightMapIO.Map map = sampleMap();
        Path heightPath = temporaryFolder.getRoot().toPath().resolve("height.json");
        Path waterPath = temporaryFolder.getRoot().toPath().resolve("water.json");
        Path output = temporaryFolder.getRoot().toPath().resolve("invalid");
        HeightMapIO.writeJson(heightPath, map);
        HeightMapIO.writeWaterJson(waterPath, map, water(map));
        assertNotEquals(0, new CommandLine(new MapMakerCommand()).execute(
            "paths", "--height-map", heightPath.toString(), "--water-map", waterPath.toString(),
            "--output", output.toString(), "--primary-count", "0", "--secondary-count", "0",
            "--tertiary-count", "0"));
        assertFalse(Files.exists(Path.of(output + "_roads.json")));
        float[] invalidWater = new float[48 * 48];
        java.util.Arrays.fill(invalidWater, 1);
        invalidWater[0] = .5f;
        HeightMapIO.writeJson(waterPath, new HeightMapIO.Map(48, 48, invalidWater));
        assertNotEquals(0, new CommandLine(new MapMakerCommand()).execute(
            "paths", "--height-map", heightPath.toString(), "--water-map", waterPath.toString(),
            "--output", output.toString(), "--primary-count", "1", "--secondary-count", "0",
            "--tertiary-count", "0"));
        assertFalse(Files.exists(Path.of(output + "_roads.json")));
    }

    private static HeightMapIO.Map sampleMap() {
        float[] heights = new float[48 * 48];
        for (int y = 0; y < 48; y++) {
            for (int x = 0; x < 48; x++) {
                heights[y * 48 + x] = x < 2 || y < 2 || x >= 46 || y >= 46
                    ? .1f : .35f + .3f * (float) Math.hypot(x - 24, y - 24) / 34;
            }
        }
        return new HeightMapIO.Map(48, 48, heights);
    }

    private static boolean[] water(HeightMapIO.Map map) {
        boolean[] result = new boolean[map.heights().length];
        for (int i = 0; i < result.length; i++) result[i] = map.heights()[i] < .25;
        return result;
    }

}
