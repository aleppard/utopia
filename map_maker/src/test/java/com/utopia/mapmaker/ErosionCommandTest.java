package com.utopia.mapmaker;

import static org.junit.Assert.*;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import picocli.CommandLine;

public class ErosionCommandTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void erodesCreatedMapReproduciblyWithoutChangingSource() throws Exception {
        Path inputBase = temporaryFolder.getRoot().toPath().resolve("source");
        Path outputBase = temporaryFolder.getRoot().toPath().resolve("eroded");
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(
            "create", "--width", "64", "--height", "48", "--seed", "42",
            "--output", inputBase.toString()));
        Path input = Path.of(inputBase + ".json");
        byte[] source = Files.readAllBytes(input);
        String[] args = {"erosion", "--input", input.toString(), "--output", outputBase.toString(),
                         "--seed", "77", "--river-threshold", "0.001"};
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(args));
        Path json = Path.of(outputBase + ".json"), png = Path.of(outputBase + ".png");
        Path waterJson = Path.of(outputBase + "_water.json");
        HeightMapIO.Map original = HeightMapIO.read(input), eroded = HeightMapIO.read(json);
        assertEquals(64, eroded.width());
        assertEquals(48, eroded.height());
        assertFalse(java.util.Arrays.equals(original.heights(), eroded.heights()));
        assertArrayEquals(source, Files.readAllBytes(input));
        BufferedImage image = ImageIO.read(png.toFile());
        assertEquals(64, image.getWidth());
        assertEquals(48, image.getHeight());
        HeightMapIO.Map waterMap = HeightMapIO.read(waterJson);
        assertEquals(64, waterMap.width());
        assertEquals(48, waterMap.height());
        boolean elevatedWater = false;
        for (int i = 0; i < waterMap.heights().length; i++) {
            float tile = waterMap.heights()[i];
            assertTrue(tile == 0 || tile == 1);
            int x = i % waterMap.width(), y = i / waterMap.width();
            assertEquals(tile == 0, (image.getRGB(x, y) & 0xffffff) == TerrainPalette.WATER);
            if (tile == 0 && eroded.heights()[i] > .25f) elevatedWater = true;
        }
        assertTrue("rivers or lakes should mark water above sea level", elevatedWater);
        byte[] firstJson = Files.readAllBytes(json), firstPng = Files.readAllBytes(png);
        byte[] firstWaterJson = Files.readAllBytes(waterJson);
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(args));
        assertArrayEquals(firstJson, Files.readAllBytes(json));
        assertArrayEquals(firstPng, Files.readAllBytes(png));
        assertArrayEquals(firstWaterJson, Files.readAllBytes(waterJson));

        Path wideBase = temporaryFolder.getRoot().toPath().resolve("wide");
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(
            "erosion", "--input", input.toString(), "--output", wideBase.toString(),
            "--seed", "77", "--river-threshold", "0.001", "--river-width", "7"));
        assertArrayEquals(firstJson, Files.readAllBytes(Path.of(wideBase + ".json")));
        assertFalse(java.util.Arrays.equals(firstPng, Files.readAllBytes(Path.of(wideBase + ".png"))));
        assertFalse(java.util.Arrays.equals(firstWaterJson,
                                            Files.readAllBytes(Path.of(wideBase + "_water.json"))));
    }

    @Test
    public void rejectsMalformedMapAndPreservesInput() throws Exception {
        Path input = temporaryFolder.getRoot().toPath().resolve("bad.json");
        Files.writeString(input, "[[0.1, 0.2], [0.3]]");
        Path output = temporaryFolder.getRoot().toPath().resolve("result");
        assertNotEquals(0, new CommandLine(new MapMakerCommand()).execute(
            "erosion", "--input", input.toString(), "--output", output.toString()));
        assertFalse(Files.exists(Path.of(output + ".json")));
        assertEquals("[[0.1, 0.2], [0.3]]", Files.readString(input));
        assertNotEquals(0, new CommandLine(new MapMakerCommand()).execute(
            "erosion", "--input", input.toString(), "--output", input.toString().replace(".json", "")));
    }

    @Test
    public void findsLakeInEnclosedBasin() {
        float[] heights = {
            0, 0, 0, 0, 0,
            0, .7f, .7f, .7f, 0,
            0, .7f, .4f, .7f, 0,
            0, .7f, .7f, .7f, 0,
            0, 0, 0, 0, 0
        };
        HeightMapIO.Map map = new HeightMapIO.Map(5, 5, heights);
        ErosionSimulator.Result result = ErosionSimulator.erode(map, .25, 1, .1, 1, .01, 1);
        assertTrue(result.lakes()[12]);
    }

    @Test
    public void lakeOutletRemainsWaterBelowRiverThreshold() {
        float[] heights = new float[7 * 7];
        java.util.Arrays.fill(heights, .7f);
        for (int x = 0; x < 7; x++) {
            heights[x] = 0;
            heights[6 * 7 + x] = 0;
        }
        for (int y = 0; y < 7; y++) {
            heights[y * 7] = 0;
            heights[y * 7 + 6] = 0;
        }
        heights[3 * 7 + 3] = .4f; // lake behind a .6 spill point
        heights[3 * 7 + 4] = .6f;
        heights[3 * 7 + 5] = .5f;
        HeightMapIO.Map map = new HeightMapIO.Map(7, 7, heights);
        ErosionSimulator.Result result = ErosionSimulator.erode(map, .25, 1, 0, 1, 1, 42);
        assertTrue(result.lakes()[3 * 7 + 3]);
        assertTrue(result.riverRadius()[3 * 7 + 4] > 0);
        assertTrue(result.riverRadius()[3 * 7 + 5] > 0);
        boolean[] water = HeightMapIO.waterTiles(map, .25, result.riverRadius(), result.lakes(), 1);
        for (int x = 3; x <= 6; x++) assertTrue(water[3 * 7 + x]);
    }

    @Test
    public void riverWidthFollowsFlowAndStopsAtWater() throws Exception {
        float[] heights = new float[7 * 7];
        java.util.Arrays.fill(heights, .5f);
        for (int y = 0; y < 7; y++) heights[y * 7] = 0;
        HeightMapIO.Map map = new HeightMapIO.Map(7, 7, heights);
        byte[] radius = new byte[49];
        radius[3 * 7 + 2] = 2;
        Path png = temporaryFolder.getRoot().toPath().resolve("wide-river.png");
        boolean[] water = HeightMapIO.waterTiles(map, .25, radius, new boolean[49], 3);
        HeightMapIO.writePng(png, map, .25, water, new boolean[49]);
        BufferedImage image = ImageIO.read(png.toFile());
        assertEquals(TerrainPalette.WATER, image.getRGB(2, 3) & 0xffffff);
        assertEquals(TerrainPalette.WATER, image.getRGB(3, 3) & 0xffffff);
        assertEquals(TerrainPalette.WATER, image.getRGB(4, 3) & 0xffffff);
        assertEquals(TerrainPalette.WATER, image.getRGB(0, 3) & 0xffffff);
        assertEquals(TerrainPalette.color(.5, .25), image.getRGB(6, 3) & 0xffffff);

        Path wider = temporaryFolder.getRoot().toPath().resolve("wider-river.png");
        boolean[] wideWater = HeightMapIO.waterTiles(map, .25, radius, new boolean[49], 5);
        HeightMapIO.writePng(wider, map, .25, wideWater, new boolean[49]);
        BufferedImage widerImage = ImageIO.read(wider.toFile());
        assertEquals(TerrainPalette.color(.5, .25), image.getRGB(5, 3) & 0xffffff);
        assertEquals(TerrainPalette.WATER, widerImage.getRGB(5, 3) & 0xffffff);
        assertEquals(TerrainPalette.WATER, widerImage.getRGB(0, 3) & 0xffffff);

        boolean[] lakes = new boolean[49];
        lakes[3 * 7 + 5] = true;
        Path lakePng = temporaryFolder.getRoot().toPath().resolve("lake.png");
        boolean[] lakeWater = HeightMapIO.waterTiles(map, .25, radius, lakes, 3);
        HeightMapIO.writePng(lakePng, map, .25, lakeWater, new boolean[49]);
        assertEquals(TerrainPalette.WATER,
                     ImageIO.read(lakePng.toFile()).getRGB(5, 3) & 0xffffff);
    }

    @Test
    public void strengthChangesHeightsAndVisibleChannels() throws Exception {
        Path base = temporaryFolder.getRoot().toPath().resolve("terrain");
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(
            "create", "--width", "128", "--height", "128", "--seed", "42",
            "--output", base.toString()));
        Path input = Path.of(base + ".json");
        Path weak = temporaryFolder.getRoot().toPath().resolve("weak");
        Path strong = temporaryFolder.getRoot().toPath().resolve("strong");
        for (String[] setting : new String[][] {{"0", weak.toString()}, {"1", strong.toString()}}) {
            assertEquals(0, new CommandLine(new MapMakerCommand()).execute(
                "erosion", "--input", input.toString(), "--output", setting[1],
                "--seed", "42", "--strength", setting[0]));
        }
        float[] before = HeightMapIO.read(input).heights();
        float[] unchanged = HeightMapIO.read(Path.of(weak + ".json")).heights();
        float[] eroded = HeightMapIO.read(Path.of(strong + ".json")).heights();
        assertArrayEquals(before, unchanged, 0);
        int visiblyChangedHeights = 0;
        for (int i = 0; i < before.length; i++) {
            if (Math.abs(eroded[i] - before[i]) > 0.01) visiblyChangedHeights++;
        }
        assertTrue(visiblyChangedHeights > 10);
        BufferedImage weakPng = ImageIO.read(Path.of(weak + ".png").toFile());
        BufferedImage strongPng = ImageIO.read(Path.of(strong + ".png").toFile());
        int changedPixels = 0;
        for (int y = 0; y < weakPng.getHeight(); y++) {
            for (int x = 0; x < weakPng.getWidth(); x++) {
                if (weakPng.getRGB(x, y) != strongPng.getRGB(x, y)) changedPixels++;
            }
        }
        assertTrue(changedPixels > 50);
    }

    @Test
    public void erodedRiverChannelsDoNotTurnIntoLakes() {
        double[][] generated = HeightMapGenerator.generate(128, 128, .01, .5, 6, 0, 42);
        float[] heights = new float[128 * 128];
        for (int y = 0; y < 128; y++) {
            for (int x = 0; x < 128; x++) heights[y * 128 + x] = (float) generated[y][x];
        }
        ErosionSimulator.Result uncut = ErosionSimulator.erode(
            new HeightMapIO.Map(128, 128, heights.clone()), .25, 50, 0, 1, .005, 42);
        ErosionSimulator.Result cut = ErosionSimulator.erode(
            new HeightMapIO.Map(128, 128, heights.clone()), .25, 50, 1, 1, .005, 42);
        for (int i = 0; i < heights.length; i++) {
            assertFalse("channel erosion created a lake at cell " + i,
                        cut.lakes()[i] && !uncut.lakes()[i]);
        }
    }
}
