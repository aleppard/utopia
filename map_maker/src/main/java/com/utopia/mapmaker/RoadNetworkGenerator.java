package com.utopia.mapmaker;

import java.util.Arrays;
import java.util.SplittableRandom;

/** Places nodes, connects primary roads, then attaches secondary and tertiary paths. */
final class RoadNetworkGenerator {
    record Node(int type, int cell) {}
    record Result(byte[] roads, Node[] nodes) {}

    private final HeightMapIO.Map map;
    private final boolean[] water;
    private final int[] counts, widths;
    private final double[] nearWaterProbability;
    private final int minSpacing;
    private final SplittableRandom random;
    private final byte[] roads;
    private final GridRouter router;
    private final Node[] nodes;
    private final int[] nearWater, inland;
    private int nearCount, inlandCount, placed;

    RoadNetworkGenerator(HeightMapIO.Map map, boolean[] water, int[] counts, double[] probabilities,
                         int[] widths, int minSpacing, int minWaterDistance, long seed) {
        this.map = map;
        this.water = water;
        this.counts = counts;
        this.widths = widths;
        nearWaterProbability = probabilities;
        this.minSpacing = minSpacing;
        random = new SplittableRandom(seed);
        roads = new byte[water.length];
        nodes = new Node[counts[0] + counts[1] + counts[2]];
        nearWater = new int[water.length];
        inland = new int[water.length];
        classifyLand();
        router = new GridRouter(map, water, minWaterDistance);
    }

    Result generate() {
        int[] primary = new int[counts[0]];
        for (int i = 0; i < primary.length; i++) primary[i] = place(1);
        connectPrimary(primary);
        for (int i = 0; i < counts[1]; i++) {
            int secondary = place(2);
            double[] costs = router.costsTo(secondary, primary, roads, widths[1]);
            int first = 0, second = 1;
            if (costs[second] < costs[first]) { first = 1; second = 0; }
            for (int p = 2; p < primary.length; p++) {
                if (costs[p] < costs[first]) { second = first; first = p; }
                else if (costs[p] < costs[second]) second = p;
            }
            paint(router.route(secondary, primary[first], roads, widths[1]).cells(), 2, widths[1], null);
            paint(router.route(secondary, primary[second], roads, widths[1]).cells(), 2, widths[1], null);
        }
        for (int i = 0; i < counts[2]; i++) {
            int tertiary = place(3);
            paint(router.nearestRoad(tertiary, roads, widths[2]).cells(), 3, widths[2], null);
        }
        return new Result(roads, nodes);
    }

    private void classifyLand() {
        int w = map.width(), h = map.height();
        for (int cell = 0; cell < water.length; cell++) {
            if (water[cell]) continue;
            int x = cell % w, y = cell / w;
            boolean adjacent = false;
            for (int dy = -1; dy <= 1 && !adjacent; dy++) {
                int ny = y + dy;
                if (ny < 0 || ny >= h) continue;
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    if (nx >= 0 && nx < w && water[ny * w + nx]) {
                        adjacent = true;
                        break;
                    }
                }
            }
            if (adjacent) nearWater[nearCount++] = cell;
            else inland[inlandCount++] = cell;
        }
    }

    private int place(int type) {
        boolean near = random.nextDouble() < nearWaterProbability[type - 1];
        int[] candidates = near ? nearWater : inland;
        int count = near ? nearCount : inlandCount;
        if (count == 0) throw new IllegalArgumentException(
            "No " + (near ? "water-adjacent" : "inland") + " land tiles are available for node placement");
        int start = random.nextInt(count);
        for (int offset = 0; offset < count; offset++) {
            int cell = candidates[(start + offset) % count];
            if (farEnough(cell)) {
                nodes[placed++] = new Node(type, cell);
                return cell;
            }
        }
        throw new IllegalArgumentException("Cannot place all nodes with --min-spacing " + minSpacing);
    }

    private boolean farEnough(int cell) {
        int x = cell % map.width(), y = cell / map.width();
        for (int i = 0; i < placed; i++) {
            int other = nodes[i].cell();
            int dx = x - other % map.width(), dy = y - other / map.width();
            if (dx == 0 && dy == 0) return false;
            if ((long) dx * dx + (long) dy * dy < (long) minSpacing * minSpacing) return false;
        }
        return true;
    }

    private void connectPrimary(int[] primary) {
        int n = primary.length;
        if (n < 2) return;
        double[][] costs = new double[n][n];
        for (int i = 0; i < n; i++) costs[i] = router.costsTo(primary[i], primary, roads, widths[0]);
        boolean[][] linked = new boolean[n][n];
        boolean[] inTree = new boolean[n];
        inTree[0] = true;
        for (int edges = 1; edges < n; edges++) {
            int from = -1, to = -1;
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i < n; i++) {
                if (!inTree[i]) continue;
                for (int j = 0; j < n; j++) {
                    if (!inTree[j] && costs[i][j] < best) {
                        best = costs[i][j]; from = i; to = j;
                    }
                }
            }
            paint(router.route(primary[from], primary[to], roads, widths[0]).cells(), 1, widths[0], null);
            linked[from][to] = linked[to][from] = true;
            inTree[to] = true;
        }
        addUsefulShortcuts(primary, linked);
    }

    private void addUsefulShortcuts(int[] primary, boolean[][] linked) {
        int n = primary.length;
        while (true) {
            int bestFrom = -1, bestTo = -1;
            double bestSaving = 0;
            int[] bestPath = null;
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    if (linked[i][j]) continue;
                    double before = router.roadDistance(primary[i], primary[j], roads);
                    double direct = Math.hypot(primary[i] % map.width() - primary[j] % map.width(),
                                               primary[i] / map.width() - primary[j] / map.width());
                    if (before <= 2 * direct) continue;
                    int[] candidate = router.route(primary[i], primary[j], roads, widths[0]).cells();
                    Changes changes = new Changes();
                    paint(candidate, 1, widths[0], changes);
                    double after = router.roadDistance(primary[i], primary[j], roads);
                    changes.restore(roads);
                    if (after <= before * 0.5 && before - after > bestSaving) {
                        bestSaving = before - after;
                        bestFrom = i; bestTo = j; bestPath = candidate;
                    }
                }
            }
            if (bestFrom < 0) return;
            paint(bestPath, 1, widths[0], null);
            linked[bestFrom][bestTo] = linked[bestTo][bestFrom] = true;
        }
    }

    private void paint(int[] path, int type, int width, Changes changes) {
        int w = map.width(), h = map.height();
        int start = -(width - 1) / 2, end = width / 2;
        int offset = width % 2 == 0 ? 1 : 0;
        int diameter = width % 2 == 0 ? width : width - 1;
        for (int cell : path) {
            int x = cell % w, y = cell / w;
            for (int dy = start; dy <= end; dy++) {
                int ny = y + dy;
                if (ny < 0 || ny >= h) continue;
                for (int dx = start; dx <= end; dx++) {
                    int nx = x + dx;
                    int ddx = 2 * dx - offset, ddy = 2 * dy - offset;
                    if (nx < 0 || nx >= w || ddx * ddx + ddy * ddy > diameter * diameter) continue;
                    int index = ny * w + nx;
                    if (roads[index] == 0 || type < roads[index]) {
                        if (changes != null) changes.record(index, roads[index]);
                        roads[index] = (byte) type;
                    }
                }
            }
        }
    }

    private static final class Changes {
        private int[] indices = new int[64];
        private byte[] previous = new byte[64];
        private int size;

        void record(int index, byte value) {
            if (size == indices.length) {
                indices = Arrays.copyOf(indices, size * 2);
                previous = Arrays.copyOf(previous, size * 2);
            }
            indices[size] = index;
            previous[size++] = value;
        }

        void restore(byte[] roads) {
            for (int i = 0; i < size; i++) roads[indices[i]] = previous[i];
        }
    }
}
