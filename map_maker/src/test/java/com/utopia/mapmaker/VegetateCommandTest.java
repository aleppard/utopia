package com.utopia.mapmaker;

import static org.junit.Assert.*;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import picocli.CommandLine;

public class VegetateCommandTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void pngCompositesTransparentTreePixelsOverBackground() throws Exception {
        BufferedImage sheet = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        sheet.setRGB(0, 0, 0xff0000ff);
        sheet.setRGB(1, 0, 0x80ff0000);
        Path png = temp.getRoot().toPath().resolve("layers.png");
        TessellateCommand.writeLayeredPng(png, new int[][][] {{{0, 1}}}, sheet, 1);
        int color = ImageIO.read(png.toFile()).getRGB(0, 0);
        assertEquals(0xff80007f, color);
    }

    @Test public void canopyMayOverlapGrassWaterButTrunksRequireSolidGrass() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path input = dir.resolve("shore.json"), metadata = dir.resolve("shore_tiles.json");
        Path sheet = dir.resolve("shore_tiles.png"), output = dir.resolve("shore_trees");
        Files.writeString(input, "[[[2], [2]], [[0], [0]]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","is_background":true},
             {"index":2,"terrain":["grass","water"],"shape":"horizontal","is_background":true},
             {"index":57,"object":"tree-canopy-left","is_background":false},
             {"index":58,"object":"tree-canopy-right","is_background":false},
             {"index":59,"object":"tree-trunk-left","is_background":false},
             {"index":60,"object":"tree-trunk-right","is_background":false}]
            """);
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", sheet.toFile());
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute("vegetate",
            "--tiled-map", input.toString(), "--tile-metadata", metadata.toString(),
            "--tile-image", sheet.toString(), "--tile-size=1", "--output", output.toString(),
            "--seed=7"));
        int[][][] result = readMap(Path.of(output + ".json"));
        assertArrayEquals(new int[] {2, 57}, result[0][0]);
        assertArrayEquals(new int[] {2, 58}, result[0][1]);
        assertArrayEquals(new int[] {0, 59}, result[1][0]);
        assertArrayEquals(new int[] {0, 60}, result[1][1]);
    }

    @Test public void sharedTilesAppearOnlyInsideFourSurroundingTrees() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path input = dir.resolve("dense.json"), metadata = dir.resolve("dense_tiles.json");
        Path sheet = dir.resolve("dense_tiles.png");
        Files.writeString(input, "[[[0],[0],[0],[0]],[[0],[0],[0],[0]],"
            + "[[0],[0],[0],[0]],[[0],[0],[0],[0]]]");
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","is_background":true},
             {"index":57,"object":"tree-canopy-left","is_background":false},
             {"index":58,"object":"tree-canopy-right","is_background":false},
             {"index":59,"object":"tree-trunk-left","is_background":false},
             {"index":60,"object":"tree-trunk-right","is_background":false},
             {"index":61,"object":"tree-trunk-upper-left-and-canopy-lower-right","is_background":false},
             {"index":62,"object":"tree-canopy-lower-left-and-trunk-upper-right","is_background":false}]
            """);
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", sheet.toFile());
        Path dense = dir.resolve("full"), edge = dir.resolve("edge");
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute("vegetate",
            "--tiled-map", input.toString(), "--tile-metadata", metadata.toString(),
            "--tile-image", sheet.toString(), "--tile-size=1", "--seed=7",
            "--tree-coverage=100", "--output", dense.toString()));
        int[][][] full = readMap(Path.of(dense + ".json"));
        assertArrayEquals(new int[] {0, 61}, full[1][1]);
        assertArrayEquals(new int[] {0, 62}, full[1][2]);
        assertArrayEquals(new int[] {0, 62}, full[2][1]);
        assertArrayEquals(new int[] {0, 61}, full[2][2]);
        assertArrayEquals(new int[] {0, 57}, full[0][0]);
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute("vegetate",
            "--tiled-map", input.toString(), "--tile-metadata", metadata.toString(),
            "--tile-image", sheet.toString(), "--tile-size=1", "--seed=7",
            "--tree-coverage=75", "--output", edge.toString()));
        for (int[][] row : readMap(Path.of(edge + ".json")))
            for (int[] cell : row)
                if (cell.length == 2) assertTrue(cell[1] < 61);
    }

    @Test public void placesCompleteTreesOnlyOnSolidGrassAtRequestedCoverage() throws Exception {
        Path dir = temp.getRoot().toPath();
        Path input = dir.resolve("tiled.json"), metadata = dir.resolve("tiles.json");
        Path output = dir.resolve("vegetated");
        Path sheet = dir.resolve("tiles.png");
        StringBuilder map = new StringBuilder("[\n");
        for (int y = 0; y < 8; y++) {
            map.append("  [");
            for (int x = 0; x < 8; x++) {
                if (x > 0) map.append(", ");
                map.append(x < 6 ? "[0]" : "[1]");
            }
            map.append(y == 7 ? "]\n" : "],\n");
        }
        Files.writeString(input, map.append("]\n").toString());
        Files.writeString(metadata, """
            [{"index":0,"terrain":"grass","shape":"solid","connectors":"grass","is_background":true},
             {"index":1,"terrain":"road","shape":"solid","connectors":"road","is_background":true},
             {"index":57,"object":"tree-canopy-left","connectors":"none","is_background":false},
             {"index":58,"object":"tree-canopy-right","connectors":"none","is_background":false},
             {"index":59,"object":"tree-trunk-left","connectors":"none","is_background":false},
             {"index":60,"object":"tree-trunk-right","connectors":"none","is_background":false}]
            """);
        BufferedImage tileSheet = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int index : new int[] {0, 1, 57, 58, 59, 60})
            for (int sy = 0; sy < 2; sy++) for (int sx = 0; sx < 2; sx++)
                tileSheet.setRGB(index % 8 * 2 + sx, index / 8 * 2 + sy,
                    index == 0 ? 0xff876543 : index == 1 ? 0xff888888 : 0xff008800);
        ImageIO.write(tileSheet, "png", sheet.toFile());
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute("vegetate",
            "--tiled-map", input.toString(), "--tile-metadata", metadata.toString(),
            "--tile-image", sheet.toString(), "--tile-size=2", "--output", output.toString(),
            "--tree-coverage=50", "--forest-count=3", "--seed=42"));
        int[][][] result = readMap(Path.of(output + ".json"));
        BufferedImage preview = ImageIO.read(Path.of(output + ".png").toFile());
        assertEquals(16, preview.getWidth());
        assertEquals(16, preview.getHeight());
        int trees = 0;
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
            assertEquals(x < 6 ? 0 : 1, result[y][x][0]);
            if (x >= 6) assertEquals(1, result[y][x].length);
            assertEquals(result[y][x].length == 2 ? 0xff008800 :
                (x < 6 ? 0xff876543 : 0xff888888), preview.getRGB(x * 2, y * 2));
            if (result[y][x].length == 2 && result[y][x][1] == 57) {
                trees++;
                assertEquals(58, result[y][x + 1][1]);
                assertEquals(59, result[y + 1][x][1]);
                assertEquals(60, result[y + 1][x + 1][1]);
            }
        }
        assertEquals(6, trees); // 24 of 48 solid grass cells
    }

    private static int[][][] readMap(Path path) throws Exception {
        List<int[][]> rows = new ArrayList<>();
        try (JsonParser parser = new JsonFactory().createParser(path.toFile())) {
            assertEquals(JsonToken.START_ARRAY, parser.nextToken());
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                List<int[]> row = new ArrayList<>();
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    List<Integer> cell = new ArrayList<>();
                    while (parser.nextToken() != JsonToken.END_ARRAY) cell.add(parser.getIntValue());
                    row.add(cell.stream().mapToInt(Integer::intValue).toArray());
                }
                rows.add(row.toArray(new int[0][]));
            }
        }
        return rows.toArray(new int[0][][]);
    }
}
