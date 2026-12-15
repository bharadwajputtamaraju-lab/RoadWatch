package com.roadwatch.app.domain.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadSideReferenceAnalyzerTest {

    @Test
    fun `converts compass bearings to accurate 16-point cardinal directions`() {
        assertEquals("N", RoadSideReferenceAnalyzer.bearingToCardinal(0f))
        assertEquals("NNE", RoadSideReferenceAnalyzer.bearingToCardinal(24f))
        assertEquals("E", RoadSideReferenceAnalyzer.bearingToCardinal(90f))
        assertEquals("SW", RoadSideReferenceAnalyzer.bearingToCardinal(225f))
        assertEquals("N", RoadSideReferenceAnalyzer.bearingToCardinal(358f))
    }

    @Test
    fun `identifies India LHT left-side road position when left curb texture dominates`() {
        val grid = ByteArray(VisualMotionDetector.GRID_W * VisualMotionDetector.GRID_H) { 100.toByte() }
        // Simulate high-contrast curb/vegetation along left edge (cols 0..9) and smooth asphalt on right
        for (y in 11..16) {
            val row = y * VisualMotionDetector.GRID_W
            for (x in 0..9) {
                grid[row + x] = if (x % 2 == 0) 40.toByte() else 160.toByte()
            }
        }

        val estimate = RoadSideReferenceAnalyzer.estimateFromLumaGrid(
            grid = grid,
            headingDegrees = 24f,
            hasHeading = true
        )

        assertEquals(RoadSideReferenceAnalyzer.RoadSidePosition.LEFT_LANE_CORRECT, estimate.position)
        assertTrue(estimate.summaryText.contains("024° NNE"))
        assertTrue(estimate.summaryText.contains("Left Side"))
    }
}
