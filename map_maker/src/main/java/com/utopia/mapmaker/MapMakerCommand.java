package com.utopia.mapmaker;

import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;

import javax.imageio.ImageIO;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

@Command(name = "map_maker", description = "Create tile height maps.", version = "1.0-SNAPSHOT",
         mixinStandardHelpOptions = true,
         subcommands = {MapMakerCommand.Create.class, ErosionCommand.class, PathsCommand.class,
                        TessellateCommand.class, VegetateCommand.class})
public final class MapMakerCommand implements Callable<Integer> {
    @Spec CommandSpec spec;

    public static void main(String[] args) {
        System.exit(new CommandLine(new MapMakerCommand()).execute(args));
    }

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getOut());
        return CommandLine.ExitCode.USAGE;
    }

    @Command(name = "create", description = "Generate a JSON height matrix and a PNG terrain map.",
             version = "1.0-SNAPSHOT",
             mixinStandardHelpOptions = true)
    static final class Create implements Callable<Integer> {
        @Spec CommandSpec spec;

        @Option(names = "--width", required = true, description = "Map width in tiles.")
        int width;

        @Option(names = "--height", required = true, description = "Map height in tiles.")
        int height;

        @Option(names = "--base-frequency", defaultValue = "0.01",
                description = "Noise cycles per tile (default: ${DEFAULT-VALUE}).")
        double baseFrequency;

        @Option(names = "--roughness", defaultValue = "0.5",
                description = "Amplitude retained at each finer octave, 0 to 1 (default: ${DEFAULT-VALUE}).")
        double roughness;

        @Option(names = "--octaves", defaultValue = "6",
                description = "Number of fBm octaves, 1 to 16 (default: ${DEFAULT-VALUE}).")
        int octaves;

        @Option(names = "--sea-level", defaultValue = "0.25",
                description = "Water threshold, 0 to 1 (default: ${DEFAULT-VALUE}).")
        double seaLevel;

        @Option(names = "--smoothness", defaultValue = "0",
                description = "Gaussian blur radius in tiles (default: ${DEFAULT-VALUE}).")
        int smoothness;

        @Option(names = "--seed", description = "Signed 64-bit seed; random if omitted.")
        Long seed;

        @Option(names = "--output", defaultValue = "map",
                description = "Output file base name (default: ${DEFAULT-VALUE}).")
        String output;

        @Override
        public Integer call() throws IOException {
            validate();
            long effectiveSeed = seed == null ? ThreadLocalRandom.current().nextLong() : seed;
            double[][] heights = HeightMapGenerator.generate(
                width, height, baseFrequency, roughness, octaves, smoothness, effectiveSeed);
            Path jsonPath = Path.of(output + ".json");
            Path pngPath = Path.of(output + ".png");
            Path parent = jsonPath.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            writeJson(jsonPath, heights);
            writePng(pngPath, heights, seaLevel);
            spec.commandLine().getOut().printf("Seed: %d%nJSON: %s%nPNG: %s%n",
                                               effectiveSeed, jsonPath, pngPath);
            return CommandLine.ExitCode.OK;
        }

        private void validate() {
            if (width <= 0 || height <= 0)
                invalid("--width and --height must be positive");
            if ((long) width * height > 16_000_000L)
                invalid("Map is too large; the maximum is 16 million cells");
            if (!Double.isFinite(baseFrequency) || baseFrequency <= 0.0 || baseFrequency > 1.0)
                invalid("--base-frequency must be greater than 0 and at most 1");
            if (!Double.isFinite(roughness) || roughness < 0.0 || roughness > 1.0)
                invalid("--roughness must be between 0 and 1");
            if (octaves < 1 || octaves > 16)
                invalid("--octaves must be between 1 and 16");
            if (!Double.isFinite(seaLevel) || seaLevel < 0.0 || seaLevel > 1.0)
                invalid("--sea-level must be between 0 and 1");
            if (smoothness < 0 || smoothness > Math.max(width, height))
                invalid("--smoothness must be between 0 and the larger map dimension");
            if (output == null || output.isBlank())
                invalid("--output must not be blank");
        }

        private void invalid(String message) {
            throw new CommandLine.ParameterException(spec.commandLine(), message);
        }

        private static void writeJson(Path path, double[][] heights) throws IOException {
            try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                writer.write("[\n");
                for (int y = 0; y < heights.length; y++) {
                    writer.write("  [");
                    for (int x = 0; x < heights[y].length; x++) {
                        if (x > 0) writer.write(", ");
                        writer.write(Double.toString(heights[y][x]));
                    }
                    writer.write(y + 1 == heights.length ? "]\n" : "],\n");
                }
                writer.write("]\n");
            }
        }

        private static void writePng(Path path, double[][] heights, double seaLevel) throws IOException {
            BufferedImage image = new BufferedImage(heights[0].length, heights.length,
                                                    BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < heights.length; y++) {
                for (int x = 0; x < heights[y].length; x++) {
                    image.setRGB(x, y, TerrainPalette.color(heights[y][x], seaLevel));
                }
            }
            if (!ImageIO.write(image, "png", path.toFile()))
                throw new IOException("No PNG writer is available");
        }
    }
}
