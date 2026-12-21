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

@Command(name = "paths", description = "Place nodes and route a three-level road network.",
         mixinStandardHelpOptions = true)
final class PathsCommand implements Callable<Integer> {
    @Spec CommandSpec spec;

    @Option(names = "--height-map", required = true, description = "Height JSON from erosion.")
    Path heightMap;

    @Option(names = "--water-map", required = true, description = "Binary water JSON from erosion (0 water, 1 land).")
    Path waterMap;

    @Option(names = "--output", defaultValue = "paths", description = "Output file base name (default: ${DEFAULT-VALUE}).")
    String output;

    @Option(names = "--primary-count", defaultValue = "6", description = "Number of primary nodes (default: ${DEFAULT-VALUE}).")
    int primaryCount;

    @Option(names = "--secondary-count", defaultValue = "12", description = "Number of secondary nodes (default: ${DEFAULT-VALUE}).")
    int secondaryCount;

    @Option(names = "--tertiary-count", defaultValue = "24", description = "Number of tertiary nodes (default: ${DEFAULT-VALUE}).")
    int tertiaryCount;

    @Option(names = {"--primary-near-water-probability", "--primary-near-water"}, defaultValue = "0.6", description = "Primary probability of placement next to water (default: ${DEFAULT-VALUE}).")
    double primaryNearWater;

    @Option(names = {"--secondary-near-water-probability", "--secondary-near-water"}, defaultValue = "0.3", description = "Secondary probability of placement next to water (default: ${DEFAULT-VALUE}).")
    double secondaryNearWater;

    @Option(names = {"--tertiary-near-water-probability", "--tertiary-near-water"}, defaultValue = "0.1", description = "Tertiary probability of placement next to water (default: ${DEFAULT-VALUE}).")
    double tertiaryNearWater;

    @Option(names = "--primary-road-width", defaultValue = "2", description = "Primary road width in tiles (default: ${DEFAULT-VALUE}).")
    int primaryWidth;

    @Option(names = "--secondary-road-width", defaultValue = "1", description = "Secondary road width in tiles (default: ${DEFAULT-VALUE}).")
    int secondaryWidth;

    @Option(names = "--tertiary-road-width", defaultValue = "1", description = "Tertiary road width in tiles (default: ${DEFAULT-VALUE}).")
    int tertiaryWidth;

    @Option(names = "--min-spacing", description = "Minimum straight-line spacing in tiles (default: 3%% of shorter map dimension, at least 3; 0 disables).")
    Integer minSpacing;

    @Option(names = "--min-path-distance-from-water", paramLabel = "TILES", defaultValue = "3", description = "Preferred minimum distance from water when following it, in tiles (default: ${DEFAULT-VALUE}; 0 disables).")
    int minPathDistanceFromWater;

    @Option(names = "--sea-level", defaultValue = "0.25", description = "Terrain colour threshold for PNG preview (default: ${DEFAULT-VALUE}).")
    double seaLevel;

    @Option(names = "--seed", description = "Signed 64-bit seed; random if omitted.")
    Long seed;

    @Override
    public Integer call() throws IOException {
        int[] counts = {primaryCount, secondaryCount, tertiaryCount};
        int[] widths = {primaryWidth, secondaryWidth, tertiaryWidth};
        double[] probabilities = {primaryNearWater, secondaryNearWater, tertiaryNearWater};
        for (int count : counts) if (count < 0) invalid("Node counts must be zero or greater");
        if (primaryCount == 0 && secondaryCount == 0 && tertiaryCount == 0)
            invalid("At least one node count must be greater than zero");
        if (secondaryCount > 0 && primaryCount < 2)
            invalid("Secondary nodes require at least two primary nodes");
        if (tertiaryCount > 0 && primaryCount < 2)
            invalid("Tertiary nodes require an existing road network (at least two primary nodes)");
        for (int width : widths) if (width < 1 || width > 31) invalid("Road widths must be between 1 and 31");
        for (double probability : probabilities)
            if (!Double.isFinite(probability) || probability < 0 || probability > 1)
                invalid("Near-water probabilities must be between 0 and 1");
        if (minSpacing != null && minSpacing < 0) invalid("--min-spacing must be zero or greater");
        if (minPathDistanceFromWater < 0) invalid("--min-path-distance-from-water must be zero or greater");
        if (!Double.isFinite(seaLevel) || seaLevel < 0 || seaLevel >= 1)
            invalid("--sea-level must be between 0 (inclusive) and 1 (exclusive)");
        if (output == null || output.isBlank()) invalid("--output must not be blank");
        Path roadJson = Path.of(output + "_roads.json"), png = Path.of(output + ".png");
        Path absoluteRoadJson = roadJson.toAbsolutePath().normalize();
        if (absoluteRoadJson.equals(heightMap.toAbsolutePath().normalize())
            || absoluteRoadJson.equals(waterMap.toAbsolutePath().normalize()))
            invalid("Road output must not overwrite an input map");

        HeightMapIO.Map heights;
        HeightMapIO.Map waterValues;
        try {
            heights = HeightMapIO.read(heightMap);
            waterValues = HeightMapIO.read(waterMap);
        } catch (IOException e) {
            throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage());
        }
        if (heights.width() != waterValues.width() || heights.height() != waterValues.height())
            invalid("Height and water maps must have the same dimensions");
        if ((long) primaryCount + secondaryCount + tertiaryCount > heights.heights().length)
            invalid("More nodes were requested than there are map tiles");
        boolean[] water = new boolean[waterValues.heights().length];
        for (int i = 0; i < water.length; i++) {
            float value = waterValues.heights()[i];
            if (value != 0 && value != 1) invalid("Water map values must be 0 (water) or 1 (land)");
            water[i] = value == 0;
        }
        int spacing = minSpacing == null
            ? Math.max(3, (int) Math.round(Math.min(heights.width(), heights.height()) * 0.03))
            : minSpacing;
        long effectiveSeed = seed == null ? ThreadLocalRandom.current().nextLong() : seed;
        RoadNetworkGenerator.Result result;
        try {
            result = new RoadNetworkGenerator(heights, water, counts, probabilities, widths,
                                              spacing, minPathDistanceFromWater, effectiveSeed).generate();
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new CommandLine.ParameterException(spec.commandLine(), e.getMessage());
        }
        Path parent = roadJson.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        RoadNetworkIO.writeRoads(roadJson, heights.width(), heights.height(), result.roads());
        RoadNetworkIO.writePreview(png, heights, water, result.roads(), result.nodes(), seaLevel);
        spec.commandLine().getOut().printf("Seed: %d%nRoads JSON: %s%nPNG: %s%n",
                                           effectiveSeed, roadJson, png);
        return CommandLine.ExitCode.OK;
    }

    private void invalid(String message) {
        throw new CommandLine.ParameterException(spec.commandLine(), message);
    }
}
