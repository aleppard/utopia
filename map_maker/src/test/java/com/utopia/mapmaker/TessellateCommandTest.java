package com.utopia.mapmaker;

import static org.junit.Assert.*;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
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
        Files.writeString(roads, "[{\"type\":\"primary\",\"points\":[[1,0],[2,0]]}]");
        Files.writeString(metadata, """
            [
              {"index":2,"terrain":"road","shape":"solid","connectors":"road"},
              {"index":1,"terrain":["grass","road"],"shape":"vertical",
               "connectors":["grass|road","road","grass|road","grass"]},
              {"index":0,"terrain":"grass","shape":"solid","connectors":"grass","is_background":true},
              {"index":3,"object":"tree-canopy-left","connectors":"none","is_background":false}
            ]
            """);
        BufferedImage image = new BufferedImage(6, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) for (int x = 0; x < 6; x++)
            image.setRGB(x, y, x < 2 ? 0x00ff00 : x < 4 ? 0x888800 : 0x884400);
        ImageIO.write(image, "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--tiles-per-pixel=2"));
        assertEquals("[\n  [[0], [1], [2], [2], [2], [2]],\n  [[0], [1], [2], [2], [2], [2]]\n]\n",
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
        writeRoadVectors(roads, "[[0, 1, 1]]");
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
        writeRoadVectors(roads, "[[0, 1, 1]]");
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
        writeRoadVectors(roads, "[[0,0,0],[0,1,0],[0,0,0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","connectors":"grass"},
             {"index":1,"terrain":"road","shape":"solid","connectors":"road"},
             {"index":2,"terrain":["grass","road"],"shape":"top-left-big-rounded-corner",
              "connectors":"grass"}]
            """);
        ImageIO.write(new BufferedImage(3, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output));
        assertEquals("[\n  [[0], [0], [0]],\n  [[0], [0], [0]],\n  [[0], [0], [0]]\n]\n",
            Files.readString(Path.of(output + ".json")));
    }

    @Test public void bigCornerUsesFirstTerrainAsMajority() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("corner");
        Files.writeString(height, "[[0.5, 0.5], [0.5, 0.5]]");
        Files.writeString(water, "[[0, 1], [1, 1]]");
        writeRoadVectors(roads, "[[0, 0], [0, 0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":["grass","water"],"shape":"top-left-big-rounded-corner",
              "connectors":["water|grass","grass","grass","water|grass"]},
             {"index":1,"terrain":"grass","shape":"solid","connectors":"grass"}]
            """);
        ImageIO.write(new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output));
        assertTrue(Files.readString(Path.of(output + ".json")).contains("[[0], [1]]"));
    }

    @Test public void fitsTwoCornerShorelineTile() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("diagonal");
        Files.writeString(height, "[[0.5, 0.5], [0.5, 0.5]]");
        Files.writeString(water, "[[0, 1], [1, 0]]");
        writeRoadVectors(roads, "[[0, 0], [0, 0]]");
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
        assertEquals("[\n  [[0], [1]],\n  [[2], [3]]\n]\n",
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
        writeRoadVectors(roads, "[[0, 1], [1, 0]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"road","shape":"solid","connectors":"road"},
             {"index":1,"terrain":["road","grass"],"shape":"top-left-diagonal-corner",
              "connectors":["mixed","road","road","mixed"]}]
            """);
        ImageIO.write(new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        assertEquals("[\n  [[1], [0]],\n  [[0], [0]]\n]\n",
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
        writeRoadVectors(roads, "[[0, 1], [1, 1]]");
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
        assertEquals("[\n  [[3], [0]],\n  [[0], [0]]\n]\n",
            Files.readString(Path.of(output + ".json")));
    }

    @Test public void avoidsWideningRoadIntoUnsupportedGrass() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("width");
        Files.writeString(height, "[[0.5,0.5,0.5],[0.5,0.5,0.5],[0.5,0.5,0.5]]");
        Files.writeString(water, "[[1,1,1],[1,1,1],[1,1,1]]");
        writeRoadVectors(roads, "[[0,1,0],[1,1,0],[1,1,0]]");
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
        assertTrue(Files.readString(Path.of(output + ".json")).contains("[[4], [2], [0]]"));
    }

    @Test public void replacesPairedConvexElbowsWithStraightRoad() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), metadata = dir.resolve("tiles.json");
        Path sheet = dir.resolve("tiles.png"), output = dir.resolve("straight");
        Files.writeString(height, "[[0.5,0.5],[0.5,0.5]]");
        Files.writeString(water, "[[1,1],[1,1]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","connectors":"grass"},
             {"index":1,"terrain":"road","shape":"solid","connectors":"road"},
             {"index":2,"terrain":["grass","road"],"shape":"top-right-horizontal-convex-elbow",
              "connectors":["grass","grass2-road","road","grass-2road"]},
             {"index":3,"terrain":["grass","road"],"shape":"top-left-horizontal-convex-elbow",
              "connectors":["grass","grass-2road","road","grass2-road"]},
             {"index":4,"terrain":["grass","road"],"shape":"horizontal",
              "connectors":["grass","grass-2road","road","grass-2road"]},
             {"index":5,"terrain":["grass","road"],"shape":"bottom-left-vertical-convex-elbow",
              "connectors":["grass|2road","road","grass2|road","grass"]},
             {"index":6,"terrain":["grass","road"],"shape":"top-left-vertical-convex-elbow",
              "connectors":["grass2|road","road","grass|2road","grass"]},
             {"index":7,"terrain":["grass","road"],"shape":"vertical",
              "connectors":["grass|2road","road","grass|2road","grass"]}]
            """);
        ImageIO.write(new BufferedImage(8, 1, BufferedImage.TYPE_INT_RGB), "png", sheet.toFile());
        writeRoadVectors(roads, "[[0,0],[1,1]]");
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        assertEquals("[\n  [[4], [4]],\n  [[1], [1]]\n]\n",
            Files.readString(Path.of(output + ".json")));
        writeRoadVectors(roads, "[[0,1],[0,1]]");
        assertEquals(0, run(height, water, roads, metadata, sheet, output, "--seed=42"));
        assertEquals("[\n  [[7], [1]],\n  [[7], [1]]\n]\n",
            Files.readString(Path.of(output + ".json")));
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
        writeRoadVectors(roads, "[" + String.join(",", java.util.Collections.nCopies(10, noRoad)) + "]");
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

    @Test public void squaresDiagonalRoadEndWithoutCrossingWater() {
        int[] road = new int[25];
        road[2 + 2 * 5] = 1;
        road[3 + 3 * 5] = 1;
        int[] source = road.clone();
        TessellateCommand.squareDiagonalRoadEnds(source, road, 5, 5);
        assertEquals(1, source[2 + 3 * 5]);
        assertEquals(1, source[3 + 2 * 5]);

        source = road.clone();
        source[3 + 2 * 5] = 2;
        TessellateCommand.squareDiagonalRoadEnds(source, road, 5, 5);
        assertEquals(2, source[3 + 2 * 5]);
        assertEquals(0, source[2 + 3 * 5]);
    }

    @Test public void replacesConvexBumpAtDiagonalJunction() {
        java.util.List<TessellateCommand.Tile> tiles = java.util.List.of(
            new TessellateCommand.Tile(39, "bottom-right-diagonal-corner", new int[] {1, 1, 1, 0},
                new String[] {"road", "road-2grass", "road|2grass", "road"}),
            new TessellateCommand.Tile(54, "top-right-vertical-convex-elbow", new int[] {1, 0, 1, 0},
                new String[] {"road|2grass", "grass", "road2|grass", "road"}),
            new TessellateCommand.Tile(55, "bottom-right-vertical-convex-elbow", new int[] {1, 0, 1, 0},
                new String[] {"road2|grass", "grass", "road|2grass", "road"}),
            new TessellateCommand.Tile(40, "top-right-diagonal-corner", new int[] {1, 0, 1, 1},
                new String[] {"road|2grass", "grass2-road", "road", "road"}),
            new TessellateCommand.Tile(43, "bottom-right-vertical-concave-elbow", new int[] {1, 1, 1, 0},
                new String[] {"road", "road-2grass", "road2|grass", "road"}),
            new TessellateCommand.Tile(7, "vertical", new int[] {1, 0, 1, 0},
                new String[] {"road2|grass", "grass", "road2|grass", "road"}),
            new TessellateCommand.Tile(44, "top-right-vertical-concave-elbow", new int[] {1, 0, 1, 1},
                new String[] {"road2|grass", "grass2-road", "road", "road"})
        );
        int[] chosen = {0, 1, 2, 3};
        TessellateCommand.removeConvexRoadBumps(chosen, tiles, 1, 4);
        assertArrayEquals(new int[] {4, 5, 5, 6}, chosen);
    }

    @Test public void removesSingleNickInsideDiagonalJoin() {
        java.util.List<TessellateCommand.Tile> tiles = java.util.List.of(
            new TessellateCommand.Tile(39, "bottom-right-diagonal-corner", new int[] {1, 1, 1, 0},
                new String[] {"road", "road-2grass", "road|2grass", "road"}),
            new TessellateCommand.Tile(54, "top-right-vertical-convex-elbow", new int[] {1, 0, 1, 0},
                new String[] {"road|2grass", "grass", "road2|grass", "road"}),
            new TessellateCommand.Tile(43, "bottom-right-vertical-concave-elbow", new int[] {1, 1, 1, 0},
                new String[] {"road", "road-2grass", "road2|grass", "road"}),
            new TessellateCommand.Tile(7, "vertical", new int[] {1, 0, 1, 0},
                new String[] {"road2|grass", "grass", "road2|grass", "road"})
        );
        int[] chosen = {0, 1};
        TessellateCommand.removeSingleJoinNicks(chosen, tiles, 1, 2);
        assertArrayEquals(new int[] {2, 3}, chosen);
    }

    @Test public void removesSingleNickBeforeHorizontalRoad() {
        java.util.List<TessellateCommand.Tile> tiles = java.util.List.of(
            new TessellateCommand.Tile(49, "top-right-horizontal-convex-elbow", new int[] {0, 1, 1, 0},
                new String[] {"grass", "grass2-road", "road", "grass-2road"}),
            new TessellateCommand.Tile(41, "top-left-diagonal-corner", new int[] {0, 1, 1, 1},
                new String[] {"grass2|road", "road", "road", "grass2-road"}),
            new TessellateCommand.Tile(6, "horizontal", new int[] {0, 0, 1, 1},
                new String[] {"grass", "grass-2road", "road", "grass-2road"}),
            new TessellateCommand.Tile(45, "top-left-horizontal-concave-elbow", new int[] {1, 0, 1, 1},
                new String[] {"grass2|road", "road", "road", "grass-2road"})
        );
        int[] chosen = {0, 1};
        TessellateCommand.removeSingleJoinNicks(chosen, tiles, 2, 1);
        assertArrayEquals(new int[] {2, 3}, chosen);
    }

    @Test public void roundsNorthEastJunctionWithoutNick() {
        java.util.List<TessellateCommand.Tile> tiles = java.util.List.of(
            new TessellateCommand.Tile(44, "top-right-vertical-concave-elbow", new int[] {1, 0, 1, 1},
                new String[] {"road2|grass", "grass2-road", "road", "road"}),
            new TessellateCommand.Tile(48, "top-left-horizontal-convex-elbow", new int[] {0, 1, 1, 0},
                new String[] {"grass", "grass-2road", "road", "grass2-road"}),
            new TessellateCommand.Tile(10, "top-right-small-rounded-corner", new int[] {1, 0, 1, 1},
                new String[] {"road2|grass", "grass-2road", "road", "road"}),
            new TessellateCommand.Tile(6, "horizontal", new int[] {0, 0, 1, 1},
                new String[] {"grass", "grass-2road", "road", "grass-2road"})
        );
        int[] chosen = {0, 1};
        TessellateCommand.removeJunctionNicks(chosen, tiles, 2, 1);
        assertArrayEquals(new int[] {2, 3}, chosen);
    }

    @Test public void roundsBothSidesOfStraightTJunction() {
        java.util.List<TessellateCommand.Tile> tiles = java.util.List.of(
            new TessellateCommand.Tile(49, "top-right-horizontal-convex-elbow", new int[] {0, 1, 1, 0},
                new String[] {"grass", "grass2-road", "road", "grass-2road"}),
            new TessellateCommand.Tile(42, "top-left-vertical-concave-elbow", new int[] {1, 1, 1, 0},
                new String[] {"grass|2road", "road", "road", "grass2-road"}),
            new TessellateCommand.Tile(44, "top-right-vertical-concave-elbow", new int[] {1, 0, 1, 1},
                new String[] {"road2|grass", "grass2-road", "road", "road"}),
            new TessellateCommand.Tile(48, "top-left-horizontal-convex-elbow", new int[] {0, 1, 1, 0},
                new String[] {"grass", "grass-2road", "road", "grass2-road"}),
            new TessellateCommand.Tile(6, "horizontal", new int[] {0, 0, 1, 1},
                new String[] {"grass", "grass-2road", "road", "grass-2road"}),
            new TessellateCommand.Tile(8, "top-left-small-rounded-corner", new int[] {0, 1, 1, 1},
                new String[] {"grass|2road", "road", "road", "grass-2road"}),
            new TessellateCommand.Tile(10, "top-right-small-rounded-corner", new int[] {1, 0, 1, 1},
                new String[] {"road2|grass", "grass-2road", "road", "road"})
        );
        int[] chosen = {0, 1, 2, 3};
        TessellateCommand.removeJunctionNicks(chosen, tiles, 4, 1);
        assertArrayEquals(new int[] {4, 5, 6, 4}, chosen);
    }

    @Test public void keepsSolidRoadAtJunctionCenter() {
        java.util.List<TessellateCommand.Tile> tiles = java.util.List.of(
            new TessellateCommand.Tile(0, "top-left-diagonal-corner", new int[] {0, 1, 1, 1},
                new String[] {"same", "same", "same", "same"}),
            new TessellateCommand.Tile(1, "solid", new int[] {1, 1, 1, 1},
                new String[] {"same", "same", "same", "same"})
        );
        assertArrayEquals(new int[] {1}, TessellateCommand.diagonalTiles(tiles, 1, 1, 1, 1, 0));
    }

    @Test public void trimsLeadInBeforeStraightRoad() {
        int[] road = new int[9 * 9];
        for (int x = 2; x <= 4; x++) road[2 * 9 + x] = 1;
        for (int x = 3; x <= 5; x++) road[3 * 9 + x] = 1;
        for (int x = 4; x <= 8; x++) road[4 * 9 + x] = 1;
        TessellateCommand.simplifyRoadGeometry(road, 9, 9);
        assertEquals(0, road[4 * 9 + 4]);
        assertEquals(1, road[4 * 9 + 5]);
        assertEquals(1, road[3 * 9 + 5]);
    }

    @Test public void newJunctionTilesHaveMatchingCornersAndConnectors() throws Exception {
        List<TessellateCommand.Tile> tiles = TessellateCommand.readTiles(asset("tiles.json"));
        TessellateCommand.Tile topCorners = tile(tiles, 61), bottomNick = tile(tiles, 62);
        TessellateCommand.Tile topNick = tile(tiles, 63), bottomCorners = tile(tiles, 64);
        assertArrayEquals(new int[] {1, 1, 0, 0}, topCorners.corners());
        assertArrayEquals(new int[] {1, 1, 1, 1}, bottomNick.corners());
        assertArrayEquals(new int[] {1, 1, 1, 1}, topNick.corners());
        assertArrayEquals(new int[] {0, 0, 1, 1}, bottomCorners.corners());
        assertEquals("road-∧-grass", topCorners.connectors()[0]);
        assertEquals("road-∨-grass", topNick.connectors()[0]);
        assertEquals(bottomNick.connectors()[2], topCorners.connectors()[0]);
        assertEquals(bottomCorners.connectors()[2], topNick.connectors()[0]);
        assertEquals("grass2-road", bottomCorners.connectors()[1]);
        assertEquals("grass2-road", bottomCorners.connectors()[3]);
        TessellateCommand.Tile bottomV = tile(tiles, 66), topV = tile(tiles, 67);
        assertArrayEquals(new int[] {0, 0, 1, 1}, bottomV.corners());
        assertArrayEquals(new int[] {1, 1, 0, 0}, topV.corners());
        assertEquals("grass-2road", bottomV.connectors()[1]);
        assertEquals(bottomV.connectors()[1], bottomV.connectors()[3]);
        assertEquals("road-2grass", topV.connectors()[1]);
        assertEquals(topV.connectors()[1], topV.connectors()[3]);
        BufferedImage sheet = ImageIO.read(asset("tiles.png").toFile());
        int tileSize = 32, columns = sheet.getWidth() / tileSize;
        int bottomVTop = sheet.getRGB((bottomV.index() % columns) * tileSize + 16,
            (bottomV.index() / columns) * tileSize);
        int bottomVBottom = sheet.getRGB((bottomV.index() % columns) * tileSize + 16,
            (bottomV.index() / columns) * tileSize + 31);
        assertFalse("bottom-v sprite must have grass at its top", redAboveGreen(bottomVTop));
        assertTrue("bottom-v sprite must have road at its bottom", redAboveGreen(bottomVBottom));
    }

    private static boolean redAboveGreen(int color) {
        return ((color >>> 16) & 0xff) > ((color >>> 8) & 0xff);
    }

    @Test public void keepsDiagonalAndVerticalJunctionConnected() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), output = dir.resolve("t-junction");
        writePlainLand(height, water);
        writeRoadCells(roads, new int[][] {
            {2, 2}, {3, 3}, {4, 4}, {5, 2}, {5, 3}, {5, 4},
            {5, 5}, {5, 6}, {5, 7}, {5, 8}, {6, 3}
        });
        assertEquals(0, run(height, water, roads, asset("tiles.json"), asset("tiles.png"),
            output, "--seed=42"));
        assertOneConnectedRoad(Path.of(output + ".png"));
    }

    @Test public void connectsDiagonalCrossroadsWithLowerVPair() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), output = dir.resolve("crossroads");
        writePlainLand(height, water);
        List<int[]> cells = new ArrayList<>();
        cells.add(new int[] {5, 5});
        for (int dx : new int[] {-1, 1}) for (int dy : new int[] {-1, 1})
            for (int distance = 1; distance <= 3; distance++)
                cells.add(new int[] {5 + dx * distance, 5 + dy * distance});
        writeRoadCells(roads, cells.toArray(new int[0][]));
        assertEquals(0, run(height, water, roads, asset("tiles.json"), asset("tiles.png"),
            output, "--seed=42"));
        Path map = Path.of(output + ".json");
        assertEquals(64, tileAt(map, 5, 3));
        assertEquals(63, tileAt(map, 5, 4));
        assertEquals(62, tileAt(map, 5, 5));
        assertEquals(61, tileAt(map, 5, 6));
        assertEquals(1, Files.readAllLines(Path.of(output + "_missing_tiles.log")).size());
        assertOneConnectedRoad(Path.of(output + ".png"));
    }

    @Test public void leavesUnsupportedOffsetCornerMissing() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), output = dir.resolve("right-angle");
        writePlainLand(height, water);
        writeRoadCells(roads, new int[][] {
            {0, 0}, {1, 1}, {2, 2}, {3, 3}, {4, 4}, {5, 5},
            {6, 4}, {7, 3}, {8, 2}, {9, 1}, {10, 0}
        });
        assertEquals(0, run(height, water, roads, asset("tiles.json"), asset("tiles.png"),
            output, "--seed=42"));
        assertTrue(Files.readAllLines(Path.of(output + "_missing_tiles.log")).size() > 1);
    }

    @Test public void prefersInvertedVPairAtTheRightAngle() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), output = dir.resolve("inverted-right-angle");
        writePlainLand(height, water);
        writeRoadCells(roads, new int[][] {
            {5, 5}, {4, 6}, {3, 7}, {2, 8}, {6, 6}, {7, 7}, {8, 8}
        });
        assertEquals(0, run(height, water, roads, asset("tiles.json"), asset("tiles.png"),
            output, "--seed=42"));
        Path map = Path.of(output + ".json");
        assertEquals(62, tileAt(map, 5, 5));
        assertEquals(61, tileAt(map, 5, 6));
        assertEquals(1, Files.readAllLines(Path.of(output + "_missing_tiles.log")).size());
        assertOneConnectedRoad(Path.of(output + ".png"));
    }

    @Test public void keepsDiagonalTurnWithShortStraightJogConnected() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json"), output = dir.resolve("jogged-right-angle");
        writePlainLand(height, water);
        writeRoadCells(roads, new int[][] {
            {2, 8}, {3, 7}, {4, 6}, {5, 5}, {6, 5}, {7, 6}, {8, 7}
        });
        assertEquals(0, run(height, water, roads, asset("tiles.json"), asset("tiles.png"),
            output, "--seed=42"));
        assertEquals(1, Files.readAllLines(Path.of(output + "_missing_tiles.log")).size());
        assertOneConnectedRoad(Path.of(output + ".png"));
    }

    @Test public void routesAroundSmallWaterGapButNotAcrossRiver() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path height = dir.resolve("height.json"), water = dir.resolve("water.json");
        Path roads = dir.resolve("roads.json");
        writePlainLand(height, water);
        writeRoadCells(roads, new int[][] {
            {1, 5}, {2, 5}, {3, 5}, {4, 5}, {5, 5}, {6, 5}, {7, 5}, {8, 5}, {9, 5}
        });
        int[][] cells = new int[11][11];
        for (int[] row : cells) Arrays.fill(row, 1);
        cells[5][5] = 0;
        Files.writeString(water, Arrays.deepToString(cells));
        Path pond = dir.resolve("pond");
        assertEquals(0, run(height, water, roads, asset("tiles.json"), asset("tiles.png"),
            pond, "--seed=42"));
        assertOneConnectedRoad(Path.of(pond + ".png"));
        assertEquals(1, Files.readAllLines(Path.of(pond + "_missing_tiles.log")).size());
        int pondCenter = ImageIO.read(Path.of(pond + ".png").toFile()).getRGB(5 * 32, 5 * 32);
        assertTrue((pondCenter & 255) > ((pondCenter >>> 16) & 255));

        for (int y = 0; y < 11; y++) cells[y][5] = 0;
        Files.writeString(water, Arrays.deepToString(cells));
        Path river = dir.resolve("river");
        assertEquals(0, run(height, water, roads, asset("tiles.json"), asset("tiles.png"),
            river, "--seed=42"));
        assertRoadComponents(Path.of(river + ".png"), 2);
    }

    private static Path asset(String name) {
        return Path.of("..", "src", "main", "resources", "assets", name).toAbsolutePath();
    }

    private static TessellateCommand.Tile tile(List<TessellateCommand.Tile> tiles, int index) {
        return tiles.stream().filter(tile -> tile.index() == index).findFirst().orElseThrow();
    }

    private static void writePlainLand(Path height, Path water) throws IOException {
        writePlainLand(height, water, 11);
    }

    private static void writePlainLand(Path height, Path water, int size) throws IOException {
        String heightRow = "[" + String.join(",", java.util.Collections.nCopies(size, "0.5")) + "]";
        String waterRow = "[" + String.join(",", java.util.Collections.nCopies(size, "1")) + "]";
        Files.writeString(height, "[" + String.join(",", java.util.Collections.nCopies(size, heightRow)) + "]");
        Files.writeString(water, "[" + String.join(",", java.util.Collections.nCopies(size, waterRow)) + "]");
    }

    private static void writeRoadCells(Path path, int[][] coordinates) throws IOException {
        writeRoadCells(path, coordinates, 11);
    }

    private static void writeRoadCells(Path path, int[][] coordinates, int size) throws IOException {
        int[][] cells = new int[size][size];
        for (int[] coordinate : coordinates) cells[coordinate[1]][coordinate[0]] = 1;
        writeRoadVectors(path, Arrays.deepToString(cells));
    }

    private static int tileAt(Path path, int wantedX, int wantedY) throws IOException {
        try (JsonParser parser = new JsonFactory().createParser(path.toFile())) {
            assertEquals(JsonToken.START_ARRAY, parser.nextToken());
            int y = 0;
            while (parser.nextToken() == JsonToken.START_ARRAY) {
                int x = 0;
                while (parser.nextToken() == JsonToken.START_ARRAY) {
                    assertEquals(JsonToken.VALUE_NUMBER_INT, parser.nextToken());
                    int tile = parser.getIntValue();
                    assertEquals(JsonToken.END_ARRAY, parser.nextToken());
                    if (x == wantedX && y == wantedY) return tile;
                    x++;
                }
                y++;
            }
        }
        throw new AssertionError("Tile outside map: " + wantedX + ", " + wantedY);
    }

    private static void assertOneConnectedRoad(Path path) throws IOException {
        assertRoadComponents(path, 1);
    }

    private static void assertRoadComponents(Path path, int expected) throws IOException {
        BufferedImage image = ImageIO.read(path.toFile());
        int width = image.getWidth(), height = image.getHeight();
        Path mapPath = Path.of(path.toString().replaceFirst("\\.png$", ".json"));
        List<int[]> rows = new ArrayList<>();
        try (JsonParser parser = new JsonFactory().createParser(mapPath.toFile())) {
            assertEquals(JsonToken.START_ARRAY, parser.nextToken());
            while (parser.nextToken() == JsonToken.START_ARRAY) {
                List<Integer> values = new ArrayList<>();
                while (parser.nextToken() == JsonToken.START_ARRAY) {
                    assertEquals(JsonToken.VALUE_NUMBER_INT, parser.nextToken());
                    values.add(parser.getIntValue());
                    assertEquals(JsonToken.END_ARRAY, parser.nextToken());
                }
                rows.add(values.stream().mapToInt(Integer::intValue).toArray());
            }
        }
        int[][] tileIds = rows.toArray(new int[0][]);
        int tileSize = width / tileIds[0].length;
        List<TessellateCommand.Tile> tiles = TessellateCommand.readTiles(asset("tiles.json"));
        boolean[] roadTile = new boolean[tiles.stream().mapToInt(TessellateCommand.Tile::index)
            .max().orElseThrow() + 1];
        for (TessellateCommand.Tile tile : tiles)
            for (int corner : tile.corners()) if (corner == 1) roadTile[tile.index()] = true;
        boolean[] road = new boolean[width * height], seen = new boolean[road.length];
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int color = image.getRGB(x, y);
            int tile = tileIds[y / tileSize][x / tileSize];
            road[y * width + x] = tile >= 0 && roadTile[tile]
                && (color & 0xffffff) == 0x9e7a36;
        }
        int largeComponents = 0;
        for (int start = 0; start < road.length; start++) {
            if (!road[start] || seen[start]) continue;
            ArrayDeque<Integer> pending = new ArrayDeque<>();
            pending.add(start);
            seen[start] = true;
            int pixels = 0;
            while (!pending.isEmpty()) {
                int current = pending.remove();
                pixels++;
                int x = current % width, y = current / width;
                for (int[] next : new int[][] {{x - 1, y}, {x + 1, y}, {x, y - 1}, {x, y + 1}}) {
                    int nx = next[0], ny = next[1];
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue;
                    int neighbor = ny * width + nx;
                    if (road[neighbor] && !seen[neighbor]) {
                        seen[neighbor] = true;
                        pending.add(neighbor);
                    }
                }
            }
            if (pixels > 100) largeComponents++;
        }
        assertEquals(expected, largeComponents);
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

    private static void writeRoadVectors(Path path, String matrix) throws IOException {
        List<int[]> rows = new ArrayList<>();
        try (JsonParser parser = new JsonFactory().createParser(matrix)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IOException("Invalid test road matrix");
            while (parser.nextToken() == JsonToken.START_ARRAY) {
                List<Integer> values = new ArrayList<>();
                while (parser.nextToken() == JsonToken.VALUE_NUMBER_INT)
                    values.add(parser.getIntValue());
                rows.add(values.stream().mapToInt(Integer::intValue).toArray());
            }
        }
        int width = rows.get(0).length;
        List<RoadNetworkIO.Segment> segments = new ArrayList<>();
        for (int y = 0; y < rows.size(); y++) for (int x = 0; x < width; x++) {
            int type = rows.get(y)[x];
            if (type > 0) segments.add(new RoadNetworkIO.Segment(type, new int[] {y * width + x}));
        }
        RoadNetworkIO.writeRoads(path, width, segments);
    }
}
