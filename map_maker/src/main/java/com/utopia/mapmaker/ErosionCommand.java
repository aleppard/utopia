package com.utopia.mapmaker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

@Command(name = "erosion", description = "Erode a JSON height map and render rivers and lakes.",
         mixinStandardHelpOptions = true)
final class ErosionCommand implements Callable<Integer> {
    @Spec CommandSpec spec;

    @Option(names = "--input", required = true, description = "Input JSON height map from create.")
    Path input;

    @Option(names = "--output", defaultValue = "eroded", description = "Output file base name (default: ${DEFAULT-VALUE}).")
    String output;

    @Option(names = "--sea-level", defaultValue = "0.25", description = "Water threshold, 0 to 1 (default: ${DEFAULT-VALUE}).")
    double seaLevel;

    @Option(names = "--iterations", defaultValue = "50", description = "Erosion passes, 1 to 1000000 (default: ${DEFAULT-VALUE}).")
    int iterations;

    @Option(names = "--strength", defaultValue = "0.1", description = "Channel erosion and widening, 0 to 1 (default: ${DEFAULT-VALUE}).")
    double strength;

    @Option(names = "--rainfall", defaultValue = "1.0", description = "Rainfall amount, greater than 0 (default: ${DEFAULT-VALUE}).")
    double rainfall;

    @Option(names = "--river-threshold", defaultValue = "0.005", description = "Minimum drainage as a fraction of map area, 0 to 1 (default: ${DEFAULT-VALUE}).")
    double riverThreshold;

    @Option(names = "--river-width", defaultValue = "3", description = "Minimum river width in PNG pixels, 1 to 31 (default: ${DEFAULT-VALUE}).")
    int riverWidth;

    @Option(names = "--seed", description = "Signed 64-bit seed; random if omitted.")
    Long seed;

    @Override
    public Integer call() throws IOException {
        if (!Double.isFinite(seaLevel) || seaLevel < 0 || seaLevel >= 1) invalid("--sea-level must be between 0 (inclusive) and 1 (exclusive)");
        if (iterations < 1 || iterations > 1_000_000) invalid("--iterations must be between 1 and 1000000");
        if (!Double.isFinite(strength) || strength < 0 || strength > 1) invalid("--strength must be between 0 and 1");
        if (!Double.isFinite(rainfall) || rainfall <= 0 || rainfall > 100) invalid("--rainfall must be greater than 0 and at most 100");
        if (!Double.isFinite(riverThreshold) || riverThreshold <= 0 || riverThreshold > 1) invalid("--river-threshold must be greater than 0 and at most 1");
        if (riverWidth < 1 || riverWidth > 31) invalid("--river-width must be between 1 and 31");
        if (output == null || output.isBlank()) invalid("--output must not be blank");
        Path json = Path.of(output + ".json"), png = Path.of(output + ".png");
        Path waterJson = Path.of(output + "_water.json");
        if (input.toAbsolutePath().normalize().equals(json.toAbsolutePath().normalize()))
            invalid("--output must differ from --input so the source map is preserved");
        if (input.toAbsolutePath().normalize().equals(waterJson.toAbsolutePath().normalize()))
            invalid("--output would overwrite --input with the water map");
        HeightMapIO.Map map;
        try {
            map = HeightMapIO.read(input);
        } catch (IOException e) {
            throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage());
        }
        long effectiveSeed = seed == null ? ThreadLocalRandom.current().nextLong() : seed;
        ErosionSimulator.Result result = ErosionSimulator.erode(
            map, seaLevel, iterations, strength, rainfall, riverThreshold, effectiveSeed);
        boolean[] water = HeightMapIO.waterTiles(map, seaLevel, result.riverRadius(), result.lakes(), riverWidth);
        Path parent = json.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        HeightMapIO.writeJson(json, map);
        HeightMapIO.writeWaterJson(waterJson, map, water);
        HeightMapIO.writePng(png, map, seaLevel, water, result.deltas());
        spec.commandLine().getOut().printf("Seed: %d%nJSON: %s%nWater JSON: %s%nPNG: %s%n",
                                           effectiveSeed, json, waterJson, png);
        return CommandLine.ExitCode.OK;
    }

    private void invalid(String message) {
        throw new CommandLine.ParameterException(spec.commandLine(), message);
    }
}
