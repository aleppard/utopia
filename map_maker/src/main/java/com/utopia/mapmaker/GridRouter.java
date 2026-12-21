package com.utopia.mapmaker;

import java.util.Arrays;

/** Reusable, array-backed shortest-path search over the eight-neighbour tile grid. */
final class GridRouter {
    record Path(int[] cells, double cost) {}

    private final int width, height, size, minWaterDistance;
    private final float[] heights;
    private final boolean[] water;
    private final int[] waterDistance;
    private final double[] distance, priority;
    private final int[] previous, state, heap, position;
    private int searchId, heapSize, clearance;

    GridRouter(HeightMapIO.Map map, boolean[] water, int minWaterDistance) {
        width = map.width();
        height = map.height();
        size = map.heights().length;
        heights = map.heights();
        this.water = water;
        this.minWaterDistance = minWaterDistance;
        distance = new double[size];
        priority = new double[size];
        previous = new int[size];
        state = new int[size];
        heap = new int[size];
        position = new int[size];
        waterDistance = minWaterDistance == 0 ? null : calculateWaterDistance();
    }

    Path route(int start, int target, byte[] roads, int roadWidth) {
        begin(start, target, true, roadWidth);
        while (heapSize > 0) {
            int cell = pop();
            if (cell == target) return path(cell);
            expand(cell, roads, target, true, false);
        }
        throw new IllegalStateException("No route exists between nodes");
    }

    Path nearestRoad(int start, byte[] roads, int roadWidth) {
        begin(start, -1, false, roadWidth);
        while (heapSize > 0) {
            int cell = pop();
            if (roads[cell] != 0) return path(cell);
            expand(cell, roads, -1, false, false);
        }
        throw new IllegalStateException("No existing road can be reached");
    }

    double[] costsTo(int start, int[] targets, byte[] roads, int roadWidth) {
        double[] result = new double[targets.length];
        Arrays.fill(result, Double.POSITIVE_INFINITY);
        int remaining = targets.length;
        begin(start, -1, false, roadWidth);
        while (heapSize > 0 && remaining > 0) {
            int cell = pop();
            for (int t = 0; t < targets.length; t++) {
                if (targets[t] == cell && result[t] == Double.POSITIVE_INFINITY) {
                    result[t] = distance[cell];
                    remaining--;
                }
            }
            expand(cell, roads, -1, false, false);
        }
        if (remaining != 0) throw new IllegalStateException("Some nodes cannot be reached");
        return result;
    }

    double roadDistance(int start, int target, byte[] roads) {
        if (roads[start] == 0 || roads[target] == 0) return Double.POSITIVE_INFINITY;
        begin(start, -1, false, 0);
        while (heapSize > 0) {
            int cell = pop();
            if (cell == target) return distance[cell];
            expand(cell, roads, -1, false, true);
        }
        return Double.POSITIVE_INFINITY;
    }

    private void begin(int start, int target, boolean aStar, int roadWidth) {
        if (searchId == Integer.MAX_VALUE) {
            Arrays.fill(state, 0);
            searchId = 0;
        }
        searchId++;
        heapSize = 0;
        clearance = roadWidth == 0 || minWaterDistance == 0 ? 0
            : Math.min(minWaterDistance, Math.max(width, height) + 1) + roadWidth / 2;
        state[start] = searchId;
        distance[start] = 0;
        priority[start] = aStar ? heuristic(start, target) : 0;
        previous[start] = -1;
        push(start);
    }

    private void expand(int cell, byte[] roads, int target, boolean aStar, boolean roadOnly) {
        int x = cell % width, y = cell / width;
        for (int dy = -1; dy <= 1; dy++) {
            int ny = y + dy;
            if (ny < 0 || ny >= height) continue;
            for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx;
                if (nx < 0 || nx >= width || (dx == 0 && dy == 0)) continue;
                int next = ny * width + nx;
                if (state[next] == -searchId || (roadOnly && roads[next] == 0)) continue;
                double step = dx == 0 || dy == 0 ? 1 : Math.sqrt(2);
                if (!roadOnly) {
                    double high = Math.max(heights[cell], heights[next]);
                    double elevation = Math.max(0, high - 0.3);
                    double terrain = 1 + 30 * elevation * elevation
                        + 30 * Math.abs(heights[next] - heights[cell])
                        + (water[next] ? 25 : 0);
                    // Approaching or leaving water can form a bridge. Travel
                    // parallel to nearby water is strongly discouraged.
                    if (clearance > 0 && !water[cell] && !water[next]
                        && waterDistance[cell] == waterDistance[next]
                        && waterDistance[next] < clearance)
                        terrain += 25.0 * (clearance - waterDistance[next]);
                    if (roads[next] != 0) terrain *= 0.2;
                    step *= terrain;
                }
                double proposed = distance[cell] + step;
                if (state[next] != searchId || proposed < distance[next]) {
                    boolean alreadyOpen = state[next] == searchId;
                    state[next] = searchId;
                    distance[next] = proposed;
                    previous[next] = cell;
                    priority[next] = proposed + (aStar ? heuristic(next, target) : 0);
                    if (alreadyOpen) rise(position[next]);
                    else push(next);
                }
            }
        }
    }

    private double heuristic(int cell, int target) {
        int dx = cell % width - target % width;
        int dy = cell / width - target / width;
        return Math.hypot(dx, dy) * 0.2;
    }

    private int[] calculateWaterDistance() {
        int[] result = new int[size];
        Arrays.fill(result, Integer.MAX_VALUE);
        int head = 0, tail = 0;
        // Reuse the search heap as a FIFO queue while initializing the field.
        for (int i = 0; i < size; i++) {
            if (water[i]) {
                result[i] = 0;
                heap[tail++] = i;
            }
        }
        while (head < tail) {
            int cell = heap[head++], x = cell % width, y = cell / width;
            for (int dy = -1; dy <= 1; dy++) {
                int ny = y + dy;
                if (ny < 0 || ny >= height) continue;
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    if (nx < 0 || nx >= width) continue;
                    int next = ny * width + nx;
                    if (result[next] == Integer.MAX_VALUE) {
                        result[next] = result[cell] + 1;
                        heap[tail++] = next;
                    }
                }
            }
        }
        return result;
    }

    private Path path(int end) {
        int length = 0;
        for (int cell = end; cell >= 0; cell = previous[cell]) length++;
        int[] cells = new int[length];
        int cell = end;
        for (int i = length - 1; i >= 0; i--) {
            cells[i] = cell;
            cell = previous[cell];
        }
        return new Path(cells, distance[end]);
    }

    private void push(int cell) {
        int at = heapSize++;
        heap[at] = cell;
        position[cell] = at;
        rise(at);
    }

    private void rise(int at) {
        int cell = heap[at];
        while (at > 0) {
            int parent = (at - 1) / 2;
            if (priority[heap[parent]] <= priority[cell]) break;
            heap[at] = heap[parent];
            position[heap[at]] = at;
            at = parent;
        }
        heap[at] = cell;
        position[cell] = at;
    }

    private int pop() {
        int result = heap[0], last = heap[--heapSize];
        if (heapSize > 0) {
            int at = 0;
            while (true) {
                int left = at * 2 + 1;
                if (left >= heapSize) break;
                int child = left;
                if (left + 1 < heapSize && priority[heap[left + 1]] < priority[heap[left]]) child++;
                if (priority[last] <= priority[heap[child]]) break;
                heap[at] = heap[child];
                position[heap[at]] = at;
                at = child;
            }
            heap[at] = last;
            position[last] = at;
        }
        state[result] = -searchId;
        return result;
    }
}
