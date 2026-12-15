package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.SensitivityLevel
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VisualMotionDetectorTest {

    private fun solidGrid(luma: Int): ByteArray =
        ByteArray(VisualMotionDetector.GRID_W * VisualMotionDetector.GRID_H) { luma.toByte() }

    private fun centerObjectGrid(bgLuma: Int, centerLuma: Int): ByteArray {
        val grid = solidGrid(bgLuma)
        for (y in 5..15) {
            for (x in 10..21) {
                grid[y * VisualMotionDetector.GRID_W + x] = centerLuma.toByte()
            }
        }
        return grid
    }

    @Test
    fun `detects sudden looming object in center threat zone after warmup`() {
        val detector = VisualMotionDetector(SensitivityLevel.MEDIUM)

        // Warm up baseline with steady low-motion cruising frames
        repeat(5) { i ->
            assertNull(detector.onLumaGrid(solidGrid(80 + (i % 2) * 2), 1_000L + i * 500L))
        }

        // Two consecutive frames with strong center threat-zone change
        assertNull(detector.onLumaGrid(centerObjectGrid(80, 170), 4_000L))
        val alert = detector.onLumaGrid(centerObjectGrid(80, 95), 4_500L)

        assertNotNull(alert)
    }

    @Test
    fun `ignores uniform global lighting flash such as exiting a tunnel`() {
        val detector = VisualMotionDetector(SensitivityLevel.MEDIUM)

        repeat(5) { i ->
            detector.onLumaGrid(solidGrid(40), 1_000L + i * 500L)
        }

        // Uniform exposure jump across left, center, and right simultaneously
        assertNull(detector.onLumaGrid(solidGrid(180), 4_000L))
        assertNull(detector.onLumaGrid(solidGrid(60), 4_500L))
    }

    @Test
    fun `candidate mode reports only neutral scene change reason`() {
        val detector = VisualMotionDetector(candidateOnlyMode = true)

        repeat(5) { i ->
            assertNull(detector.onLumaGrid(solidGrid(80), 1_000L + i * 500L))
        }
        assertNull(detector.onLumaGrid(centerObjectGrid(80, 170), 3_500L))

        val alert = detector.onLumaGrid(centerObjectGrid(80, 95), 4_000L)
        assertNotNull(alert)
        org.junit.Assert.assertEquals("Scene change - review video", alert?.reason)
    }

    @Test
    fun `candidate mode ignores motion after irregular sampling gap`() {
        val detector = VisualMotionDetector(candidateOnlyMode = true)

        repeat(5) { i ->
            assertNull(detector.onLumaGrid(solidGrid(80), 1_000L + i * 500L))
        }

        // A delayed frame resets the candidate baseline; it is not interpreted as motion.
        assertNull(detector.onLumaGrid(centerObjectGrid(80, 170), 8_000L))
        assertNull(detector.onLumaGrid(centerObjectGrid(80, 95), 8_500L))
    }
}
