package com.utopia.mapmaker;

/** Generates a repeatable height field from fractal value noise. */
public final class HeightMapGenerator {
    private static final double NOISE_SPREAD = Math.tanh(2.0);

    private HeightMapGenerator() {}

    public static double[][] generate(int width, int height, double baseFrequency,
                                      double roughness, int octaves, int smoothness,
                                      long seed) {
        double[][] heights = new double[height][width];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double amplitude = 1.0;
                double amplitudeSum = 0.0;
                double frequency = baseFrequency;
                double sum = 0.0;
                for (int octave = 0; octave < octaves; octave++) {
                    sum += amplitude * valueNoise(x * frequency, y * frequency, seed + octave);
                    amplitudeSum += amplitude;
                    amplitude *= roughness;
                    frequency *= 2.0;
                }
                // A fixed transform keeps heights comparable between seeds. It does
                // not stretch each individual map to its observed minimum and maximum.
                double noise = sum / amplitudeSum;
                double detail = 0.5 + 0.5 * Math.tanh(2.0 * noise) / NOISE_SPREAD;
                double continent = continentalShape(x, y, width, height, seed);
                heights[y][x] = 0.08 + 0.45 * continent
                    + detail * (0.13 + 0.15 * continent);
            }
        }

        if (smoothness > 0) heights = gaussianBlur(heights, smoothness);
        return heights;
    }

    private static double continentalShape(int x, int y, int width, int height, long seed) {
        double nx = (x - (width - 1) / 2.0) / Math.max(1.0, (width - 1) / 2.0);
        double ny = (y - (height - 1) / 2.0) / Math.max(1.0, (height - 1) / 2.0);
        double coastline = 0.20 * valueNoise(nx * 2.5 + 13.7, ny * 2.5 - 8.3, seed ^ 0x4F1BBCDCBFA5400DL)
                         + 0.08 * valueNoise(nx * 5.0 - 3.2, ny * 5.0 + 19.1, seed ^ 0x6A09E667F3BCC909L);
        double radius = Math.hypot(nx, ny) + coastline;
        double t = Math.max(0.0, Math.min(1.0, (radius - 0.35) / 0.65));
        return 1.0 - smootherStep(t);
    }

    private static double valueNoise(double x, double y, long seed) {
        long x0 = (long) Math.floor(x);
        long y0 = (long) Math.floor(y);
        double fx = smootherStep(x - x0);
        double fy = smootherStep(y - y0);
        double top = lerp(lattice(x0, y0, seed), lattice(x0 + 1, y0, seed), fx);
        double bottom = lerp(lattice(x0, y0 + 1, seed), lattice(x0 + 1, y0 + 1, seed), fx);
        return lerp(top, bottom, fy);
    }

    private static double lattice(long x, long y, long seed) {
        long value = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL);
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return 2.0 * ((value >>> 11) * 0x1.0p-53) - 1.0;
    }

    private static double smootherStep(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static double[][] gaussianBlur(double[][] source, int radius) {
        int height = source.length;
        int width = source[0].length;
        double sigma = Math.max(0.5, radius / 2.0);
        double[] kernel = new double[2 * radius + 1];
        double weightSum = 0.0;
        for (int offset = -radius; offset <= radius; offset++) {
            double weight = Math.exp(-(double) offset * offset / (2.0 * sigma * sigma));
            kernel[offset + radius] = weight;
            weightSum += weight;
        }
        for (int i = 0; i < kernel.length; i++) kernel[i] /= weightSum;

        double[][] horizontal = new double[height][width];
        double[][] result = new double[height][width];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double sum = 0.0;
                for (int offset = -radius; offset <= radius; offset++) {
                    sum += source[y][clamp(x + offset, 0, width - 1)] * kernel[offset + radius];
                }
                horizontal[y][x] = sum;
            }
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double sum = 0.0;
                for (int offset = -radius; offset <= radius; offset++) {
                    sum += horizontal[clamp(y + offset, 0, height - 1)][x] * kernel[offset + radius];
                }
                result[y][x] = sum;
            }
        }
        return result;
    }

    private static int clamp(int value, int low, int high) {
        return Math.max(low, Math.min(high, value));
    }
}
