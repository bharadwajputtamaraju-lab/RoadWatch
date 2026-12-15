package com.roadwatch.app.media

import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore.TelemetrySample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySidecarRebaserTest {

    @Test
    fun `rebases to actual mux start and retains telemetry fields`() {
        val beforeClip = sample(offsetMs = 1_234L)
        val firstInClip = sample(offsetMs = 1_235L, hasSpeed = true, speedAgeMillis = 250L)
        val finalInClip = sample(offsetMs = 2_500L, locationAccuracyMeters = 4f)
        val afterLastFrame = sample(offsetMs = 2_501L)

        val rebased = TelemetrySidecarRebaser.rebase(
            samples = listOf(beforeClip, firstInClip, finalInClip, afterLastFrame),
            actualFirstSourcePtsUs = 1_234_567L,
            actualLastVideoPtsUs = 2_500_999L
        )

        assertEquals(listOf(0L, 1_265L), rebased.map { it.offsetMs })
        assertEquals(true, rebased.first().hasSpeed)
        assertEquals(250L, rebased.first().speedAgeMillis)
        assertEquals(4f, rebased.last().locationAccuracyMeters)
        assertEquals(firstInClip.copy(offsetMs = 0L), rebased.first())
        assertEquals(finalInClip.copy(offsetMs = 1_265L), rebased.last())
    }

    @Test
    fun `returns no sidecar samples when no source sample falls within clip`() {
        assertTrue(
            TelemetrySidecarRebaser.rebase(
                samples = listOf(sample(offsetMs = 999L), sample(offsetMs = 2_501L)),
                actualFirstSourcePtsUs = 1_234_567L,
                actualLastVideoPtsUs = 2_500_999L
            ).isEmpty()
        )
    }

    private fun sample(
        offsetMs: Long,
        hasSpeed: Boolean = false,
        speedAgeMillis: Long? = null,
        locationAccuracyMeters: Float? = null
    ) = TelemetrySample(
        offsetMs = offsetMs,
        epochMs = 1_765_692_000_000L + offsetMs,
        lat = 17.44,
        lng = 78.34,
        speedKmh = 42f,
        bearing = 90f,
        hasBearing = true,
        roadSide = "Left",
        gForce = 0.1f,
        hasSpeed = hasSpeed,
        speedAgeMillis = speedAgeMillis,
        locationAccuracyMeters = locationAccuracyMeters
    )
}
