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
