package com.utopia.mapmaker;

import static org.junit.Assert.*;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import picocli.CommandLine;

public class MapMakerCommandTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void createsReproducibleJsonAndPng() throws Exception {
        Path base = temporaryFolder.getRoot().toPath().resolve("terrain");
        String[] args = {"create", "--width", "40", "--height", "30",
                         "--seed", "12345", "--octaves", "4", "--smoothness", "2",
                         "--output", base.toString()};
        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(args));

        Path json = Path.of(base + ".json");
        Path png = Path.of(base + ".png");
        byte[] firstJson = Files.readAllBytes(json);
        byte[] firstPng = Files.readAllBytes(png);
        String contents = Files.readString(json);
        assertTrue(contents.startsWith("[\n  ["));
        assertTrue(contents.endsWith("]\n"));
        Matcher numbers = Pattern.compile("-?\\d+(?:\\.\\d+)?(?:[Ee][+-]?\\d+)?").matcher(contents);
        int count = 0;
        while (numbers.find()) {
            double value = Double.parseDouble(numbers.group());
            assertTrue(value >= 0.0 && value <= 1.0);
            count++;
        }
        assertEquals(40 * 30, count);

        BufferedImage image = ImageIO.read(png.toFile());
        assertEquals(40, image.getWidth());
        assertEquals(30, image.getHeight());
        assertEquals(TerrainPalette.WATER, image.getRGB(0, 0) & 0xffffff);
        assertNotEquals(TerrainPalette.WATER,
                        image.getRGB(image.getWidth() / 2, image.getHeight() / 2) & 0xffffff);

        assertEquals(0, new CommandLine(new MapMakerCommand()).execute(args));
        assertArrayEquals(firstJson, Files.readAllBytes(json));
        assertArrayEquals(firstPng, Files.readAllBytes(png));
    }

    @Test
    public void rejectsInvalidOctaveCount() {
        Path base = temporaryFolder.getRoot().toPath().resolve("invalid");
        int status = new CommandLine(new MapMakerCommand()).execute(
            "create", "--width", "8", "--height", "8", "--octaves", "0",
            "--output", base.toString());
        assertNotEquals(0, status);
        assertFalse(Files.exists(Path.of(base + ".json")));
    }
}
