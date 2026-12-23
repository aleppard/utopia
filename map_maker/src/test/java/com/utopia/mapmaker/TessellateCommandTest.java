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

public class TessellateCommandTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void matchesTerrainAndConnectorsAndScalesOutput() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("result");
        Files.writeString(height, "[[0.5, 0.5, 0.5]]");
        Files.writeString(water, "[[1, 1, 1]]");
        Files.writeString(roads, "[[0, 3, 3]]");
        Files.writeString(metadata, """
            [
              {"index":2,"terrain":"road","shape":"solid","connectors":"road"},
              {"index":1,"terrain":["grass","road"],"shape":"vertical",
               "connectors":["grass|road","road","grass|road","grass"]},
              {"index":0,"terrain":"grass","shape":"solid","connectors":"grass"}
            ]
            """);
        BufferedImage image = new BufferedImage(6, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) for (int x = 0; x < 6; x++)
            image.setRGB(x, y, x < 2 ? 0x00ff00 : x < 4 ? 0x888800 : 0x884400);
        ImageIO.write(image, "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--tiles-per-pixel=2"));
        assertEquals("[\n  [0, 1, 2, 2, 2, 2],\n  [0, 1, 2, 2, 2, 2]\n]\n",
            Files.readString(Path.of(output + ".json")));
        BufferedImage rendered = ImageIO.read(Path.of(output + ".png").toFile());
        assertEquals(12, rendered.getWidth());
        assertEquals(4, rendered.getHeight());
        assertEquals(0x884400, rendered.getRGB(7, 0) & 0xffffff);
    }

    @Test public void reportsGapWhenShapeIsMissing() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("result");
        Files.writeString(height, "[[0.5, 0.5, 0.5]]");
        Files.writeString(water, "[[1, 1, 1]]");
        Files.writeString(roads, "[[0, 1, 1]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","connectors":"grass"},
             {"index":1,"terrain":"road","shape":"solid","connectors":"road"}]
            """);
        BufferedImage tileSheet = new BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 32; x++)
            tileSheet.setRGB(x, y, 0xffffff);
        ImageIO.write(tileSheet, "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output));
        assertTrue(Files.readString(Path.of(output + ".json")).contains("-1"));
        assertTrue(Files.readString(Path.of(output + "_missing_tiles.log")).contains("missing shape"));
        assertEquals(0, ImageIO.read(Path.of(output + ".png").toFile()).getRGB(0, 0) >>> 24);
    }

    @Test public void reportsGapWhenConnectorsDoNotMatch() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("result");
        Files.writeString(height, "[[0.5, 0.5, 0.5]]");
        Files.writeString(water, "[[1, 1, 1]]");
        Files.writeString(roads, "[[0, 1, 1]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":["grass","road"],"shape":"vertical",
              "connectors":["grass|road","wrong","grass|road","grass"]},
             {"index":1,"terrain":"road","shape":"solid","connectors":"road"}]
            """);
        ImageIO.write(new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output));
        assertTrue(Files.readString(Path.of(output + ".json")).contains("-1"));
        assertTrue(Files.readString(Path.of(output + "_missing_tiles.log")).contains("no matching connectors"));
    }

    @Test public void removesIsolatedRoadSquare() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("isolated");
        Files.writeString(height, "[[0.5,0.5,0.5],[0.5,0.5,0.5],[0.5,0.5,0.5]]");
        Files.writeString(water, "[[1,1,1],[1,1,1],[1,1,1]]");
        Files.writeString(roads, "[[0,0,0],[0,1,0],[0,0,0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","connectors":"grass"},
             {"index":1,"terrain":"road","shape":"solid","connectors":"road"},
             {"index":2,"terrain":["grass","road"],"shape":"top-left-big-rounded-corner",
              "connectors":"grass"}]
            """);
        ImageIO.write(new BufferedImage(3, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output));
        assertEquals("[\n  [0, 0, 0],\n  [0, 0, 0],\n  [0, 0, 0]\n]\n",
            Files.readString(Path.of(output + ".json")));
    }

    @Test public void bigCornerUsesFirstTerrainAsMajority() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("corner");
        Files.writeString(height, "[[0.5, 0.5], [0.5, 0.5]]");
        Files.writeString(water, "[[0, 1], [1, 1]]");
        Files.writeString(roads, "[[0, 0], [0, 0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":["grass","water"],"shape":"top-left-big-rounded-corner",
              "connectors":["water|grass","grass","grass","water|grass"]},
             {"index":1,"terrain":"grass","shape":"solid","connectors":"grass"}]
            """);
        ImageIO.write(new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output));
        assertTrue(Files.readString(Path.of(output + ".json")).contains("[0, 1]"));
    }

    @Test public void fitsTwoCornerShorelineTile() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("diagonal");
        Files.writeString(height, "[[0.5, 0.5], [0.5, 0.5]]");
        Files.writeString(water, "[[0, 1], [1, 0]]");
        Files.writeString(roads, "[[0, 0], [0, 0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":["water","grass"],
              "shape":"bottom-left-and-top-right-small-rounded-corner",
              "connectors":["water|grass","grass-water","grass|water","water-grass"]},
             {"index":1,"terrain":["grass","water"],"shape":"horizontal",
              "connectors":["grass","grass-water","water","grass-water"]},
             {"index":2,"terrain":["grass","water"],"shape":"vertical",
              "connectors":["grass|water","water","grass|water","grass"]},
             {"index":3,"terrain":"water","shape":"solid","connectors":"water"}]
            """);
        ImageIO.write(new BufferedImage(4, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output));
        assertEquals("[\n  [0, 1],\n  [2, 3]\n]\n",
            Files.readString(Path.of(output + ".json")));
        assertFalse(Files.readString(Path.of(output + "_missing_tiles.log")).contains("missing shape"));
    }

    @Test public void connectsDiagonalRoadUsingDiagonalCorner() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("diagonal-road");
        Files.writeString(height, "[[0.5, 0.5], [0.5, 0.5]]");
        Files.writeString(water, "[[1, 1], [1, 1]]");
        Files.writeString(roads, "[[0, 1], [1, 0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"road","shape":"solid","connectors":"road"},
             {"index":1,"terrain":["road","grass"],"shape":"top-left-diagonal-corner",
              "connectors":["mixed","road","road","mixed"]}]
            """);
        ImageIO.write(new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        assertEquals("[\n  [1, 0],\n  [0, 0]\n]\n",
            Files.readString(Path.of(output + ".json")));
        assertEquals(1, Files.readAllLines(Path.of(output + "_missing_tiles.log")).size());
    }

    @Test public void prefersDiagonalCornerAtRoadBend() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("bend");
        Files.writeString(height, "[[0.5, 0.5], [0.5, 0.5]]");
        Files.writeString(water, "[[1, 1], [1, 1]]");
        Files.writeString(roads, "[[0, 1], [1, 1]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"road","shape":"solid","connectors":"road"},
             {"index":1,"terrain":"grass","shape":"solid","connectors":"grass"},
             {"index":2,"terrain":["road","grass"],"shape":"top-left-small-rounded-corner",
              "connectors":["grass","road","road","grass"]},
             {"index":3,"terrain":["road","grass"],"shape":"top-left-diagonal-corner",
              "connectors":["grass","road","road","grass"]}]
            """);
        ImageIO.write(new BufferedImage(4, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        assertEquals("[\n  [3, 0],\n  [0, 0]\n]\n",
            Files.readString(Path.of(output + ".json")));
    }

    @Test public void avoidsWideningRoadIntoUnsupportedGrass() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("width");
        Files.writeString(height, "[[0.5,0.5,0.5],[0.5,0.5,0.5],[0.5,0.5,0.5]]");
        Files.writeString(water, "[[1,1,1],[1,1,1],[1,1,1]]");
        Files.writeString(roads, "[[0,1,0],[1,1,0],[1,1,0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","connectors":"same"},
             {"index":1,"terrain":"road","shape":"solid","connectors":"same"},
             {"index":2,"terrain":["road","grass"],"shape":"vertical","connectors":"same"},
             {"index":3,"terrain":["road","grass"],"shape":"top-right-diagonal-corner",
              "connectors":"same"},
             {"index":4,"terrain":["road","grass"],"shape":"top-left-diagonal-corner",
              "connectors":"same"}]
            """);
        ImageIO.write(new BufferedImage(5, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        assertTrue(Files.readString(Path.of(output + ".json")).contains("[4, 2, 0]"));
    }

    @Test public void variesEquivalentGrassTilesAndReproducesSeed() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("grass");
        String heights = "[" + String.join(",", java.util.Collections.nCopies(10, "0.5")) + "]";
        String land = "[" + String.join(",", java.util.Collections.nCopies(10, "1")) + "]";
        String noRoad = "[" + String.join(",", java.util.Collections.nCopies(10, "0")) + "]";
        Files.writeString(height, "[" + String.join(",", java.util.Collections.nCopies(10, heights)) + "]");
        Files.writeString(water, "[" + String.join(",", java.util.Collections.nCopies(10, land)) + "]");
        Files.writeString(roads, "[" + String.join(",", java.util.Collections.nCopies(10, noRoad)) + "]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","connectors":"grass"},
             {"index":1,"terrain":"grass","shape":"solid","connectors":"grass"},
             {"index":2,"terrain":"grass","shape":"solid","connectors":"grass"}]
            """);
        ImageIO.write(new BufferedImage(3, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        byte[] first = Files.readAllBytes(Path.of(output + ".json"));
        String result = new String(first, java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(result.contains("0"));
        assertTrue(result.contains("1"));
        assertTrue(result.contains("2"));
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        assertArrayEquals(first, Files.readAllBytes(Path.of(output + ".json")));
    }

    private static int run(Path height, Path water, Path roads, Path metadata, Path sheet,
                           Path output, String... options) {
        String[] args = new String[13 + options.length];
        String[] base = {"tessellate", "--height-map", height.toString(), "--water-map", water.toString(),
            "--road-map", roads.toString(), "--tile-metadata", metadata.toString(),
            "--tile-image", sheet.toString(), "--output", output.toString()};
        System.arraycopy(base, 0, args, 0, base.length);
        System.arraycopy(options, 0, args, base.length, options.length);
        return new CommandLine(new MapMakerCommand()).execute(args);
    }
}
