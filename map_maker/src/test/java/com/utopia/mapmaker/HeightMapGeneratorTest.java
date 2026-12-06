package com.utopia.mapmaker;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HeightMapGeneratorTest {
    @Test
    public void centralLandmassIsHigherThanCoast() {
        double[][] heights = HeightMapGenerator.generate(128, 128, 0.01, 0.5, 6, 0, 42);
        double centerSum = 0;
        double edgeSum = 0;
        int centerCells = 0;
        int edgeCells = 0;
        for (int y = 0; y < 128; y++) {
            for (int x = 0; x < 128; x++) {
                if (x >= 32 && x < 96 && y >= 32 && y < 96) {
                    centerSum += heights[y][x];
                    centerCells++;
                }
                if (x < 8 || x >= 120 || y < 8 || y >= 120) {
                    edgeSum += heights[y][x];
                    edgeCells++;
                }
            }
        }
        assertTrue(centerSum / centerCells > edgeSum / edgeCells + 0.20);
        assertTrue(heights[64][64] > 0.25);
        assertTrue(heights[0][0] <= 0.25);
    }
}
