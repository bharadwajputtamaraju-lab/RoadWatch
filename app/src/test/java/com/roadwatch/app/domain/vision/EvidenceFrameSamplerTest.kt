package com.roadwatch.app.domain.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceFrameSamplerTest {
    @Test
    fun `long clips cover the recording with bounded work and no faster than one FPS`() {
        val timestamps = EvidenceFrameSampler.timestamps(120_000_000L)
        assertTrue(timestamps.size <= 32)
        assertEquals(0L, timestamps.first())
        assertTrue(timestamps.last() >= 119_000_000L)
        assertTrue(timestamps.last() < 120_000_000L)
        assertTrue(timestamps.zipWithNext().all { (a, b) -> b - a >= 1_000_000L })
    }

    @Test
    fun `short clips do not request past end`() {
        assertEquals(listOf(0L), EvidenceFrameSampler.timestamps(100_000L))
    }
}
