package com.utopia.mapmaker;

import java.util.Arrays;
import java.util.SplittableRandom;

/** Priority-flood drainage followed by rainfall-driven channel erosion and sediment transport. */
final class ErosionSimulator {
    record Result(byte[] riverRadius, boolean[] lakes, boolean[] deltas) {}

    private ErosionSimulator() {}

    static Result erode(HeightMapIO.Map map, double seaLevel, int iterations,
                        double strength, double rainfall, double riverThreshold, long seed) {
        int w = map.width(), h = map.height(), n = map.heights().length;
        float[] output = map.heights();
        double[] z = new double[n];
        for (int i = 0; i < n; i++) z[i] = output[i];
        float[] spill = new float[n];
        int[] downstream = new int[n];
        int[] order = new int[n];
        boolean[] seen = new boolean[n];
        Arrays.fill(downstream, -1);
        Heap heap = new Heap(n, spill);
        for (int i = 0; i < n; i++) {
            int x = i % w, y = i / w;
            if (x == 0 || y == 0 || x == w - 1 || y == h - 1) {
                seen[i] = true;
                spill[i] = (float) Math.max(z[i], seaLevel);
                heap.add(i);
            }
        }
        int count = 0;
        while (!heap.empty()) {
            int cell = heap.remove();
            order[count++] = cell;
            int x = cell % w, y = cell / w;
            for (int dy = -1; dy <= 1; dy++) {
                int ny = y + dy;
                if (ny < 0 || ny >= h) continue;
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    if (nx < 0 || nx >= w || (dx == 0 && dy == 0)) continue;
                    int neighbor = ny * w + nx;
                    if (seen[neighbor]) continue;
                    seen[neighbor] = true;
                    spill[neighbor] = (float) Math.max(z[neighbor], spill[cell]);
                    downstream[neighbor] = cell;
                    heap.add(neighbor);
                }
            }
        }

        // Only pre-existing depressions are lakes. Channel cutting can lower a
        // river below its original spill height without making a new lake.
        boolean[] originalLakes = new boolean[n];
        for (int i = 0; i < n; i++) {
            originalLakes[i] = z[i] > seaLevel && spill[i] - z[i] > 0.012;
        }

        float[] flow = new float[n];
        SplittableRandom random = new SplittableRandom(seed);
        for (int i = 0; i < n; i++) {
            if (z[i] > seaLevel) flow[i] = (float) (rainfall * (0.8 + 0.4 * random.nextDouble()));
        }
        for (int k = n - 1; k >= 0; k--) {
            int i = order[k], next = downstream[i];
            if (next >= 0) flow[next] += flow[i];
        }
        float riverFlow = (float) Math.max(1.0, riverThreshold * n);
        float[] sediment = new float[n];
        boolean[] deltas = new boolean[n];
        // The drainage graph is fixed for this run. Each pass moves sediment downstream.
        for (int pass = 0; pass < iterations; pass++) {
            Arrays.fill(sediment, 0);
            for (int k = n - 1; k >= 0; k--) {
                int i = order[k], next = downstream[i];
                double carried = sediment[i];
                if (z[i] <= seaLevel) {
                    if (carried > 0 && z[i] > seaLevel - 0.025 && flow[i] >= riverFlow) {
                        z[i] = Math.min(1, z[i] + carried * 0.35);
                        if (z[i] > seaLevel) deltas[i] = true;
                    }
                    continue;
                }
                boolean lake = originalLakes[i] && spill[i] - z[i] > 0.012;
                double slope = next < 0 ? 0 : Math.max(0, z[i] - z[next]);
                if (!lake && next >= 0 && flow[i] >= riverFlow) {
                    double cut = strength / iterations * 0.18
                        * Math.min(3, Math.sqrt(flow[i] / riverFlow))
                        * Math.min(1, slope * 30);
                    cut = Math.min(cut, z[i]);
                    z[i] -= cut;
                    carried += cut;
                    // Flowing water also removes soil from the banks beside the channel.
                    int x = i % w, y = i / w;
                    float bankCut = (float) (strength / iterations * 0.08
                        * Math.min(2, Math.sqrt(flow[i] / riverFlow)));
                    for (int dy = -1; dy <= 1; dy++) {
                        int ny = y + dy;
                        if (ny < 0 || ny >= h) continue;
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = x + dx;
                            if (nx < 0 || nx >= w || (dx == 0 && dy == 0)) continue;
                            int bank = ny * w + nx;
                            if (flow[bank] >= riverFlow || originalLakes[bank]) continue;
                            float available = (float) Math.max(0, z[bank] - seaLevel - 0.005);
                            float removed = Math.min(available, bankCut * (dx == 0 || dy == 0 ? 1 : 0.65f));
                            z[bank] -= removed;
                            carried += removed;
                        }
                    }
                }
                if (lake) {
                    double deposit = Math.min(carried * 0.5, Math.max(0, spill[i] - z[i]) * 0.5);
                    z[i] = Math.min(1, z[i] + deposit);
                    carried -= deposit;
                }
                if (next >= 0 && z[next] <= seaLevel && flow[i] >= riverFlow) {
                    double deposit = carried * 0.4;
                    z[i] = Math.min(1, z[i] + deposit);
                    carried -= deposit;
                    if (deposit > 0.00001f) deltas[i] = true;
                }
                if (next >= 0) sediment[next] += carried;
            }
        }
        byte[] riverRadius = new byte[n];
        boolean[] lakes = new boolean[n];
        for (int i = 0; i < n; i++) {
            output[i] = (float) Math.max(0, Math.min(1, z[i]));
            if (z[i] <= seaLevel) continue;
            lakes[i] = originalLakes[i] && spill[i] - z[i] > 0.012;
        }
        // A lake's outlet remains a river even when its catchment is smaller
        // than the user-selected threshold. Propagate along the drainage tree.
        boolean[] lakeOutflow = lakes.clone();
        for (int k = n - 1; k >= 0; k--) {
            int i = order[k], next = downstream[i];
            if (lakeOutflow[i] && next >= 0 && z[next] > seaLevel)
                lakeOutflow[next] = true;
        }
        for (int i = 0; i < n; i++) {
            if (z[i] <= seaLevel || lakes[i]) continue;
            if (flow[i] >= riverFlow || lakeOutflow[i]) {
                double ratio = flow[i] / riverFlow;
                int baseRadius = ratio >= 16 ? 3 : ratio >= 4 ? 2 : 1;
                riverRadius[i] = (byte) (baseRadius + Math.round((float) strength * 2));
            }
        }
        return new Result(riverRadius, lakes, deltas);
    }

    private static final class Heap {
        private final int[] nodes;
        private final float[] keys;
        private int size;

        Heap(int capacity, float[] keys) {
            nodes = new int[capacity];
            this.keys = keys;
        }

        boolean empty() { return size == 0; }

        void add(int value) {
            int child = size++;
            while (child > 0) {
                int parent = (child - 1) / 2;
                if (keys[nodes[parent]] <= keys[value]) break;
                nodes[child] = nodes[parent];
                child = parent;
            }
            nodes[child] = value;
        }

        int remove() {
            int result = nodes[0], last = nodes[--size];
            if (size == 0) return result;
            int parent = 0;
            while (true) {
                int left = parent * 2 + 1;
                if (left >= size) break;
                int child = left;
                if (left + 1 < size && keys[nodes[left + 1]] < keys[nodes[left]]) child++;
                if (keys[last] <= keys[nodes[child]]) break;
                nodes[parent] = nodes[child];
                parent = child;
            }
            nodes[parent] = last;
            return result;
        }
    }
}
