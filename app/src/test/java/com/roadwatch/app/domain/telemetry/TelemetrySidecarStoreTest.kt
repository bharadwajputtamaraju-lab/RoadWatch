package com.roadwatch.app.domain.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class TelemetrySidecarStoreTest {

    @Test
    fun `roundtrips JSONL telemetry line and linearly interpolates exact frame GPS coordinates`() {
        val s1 = TelemetrySidecarStore.TelemetrySample(
            offsetMs = 42_000L,
            epochMs = 1_765_692_042_000L,
            lat = 17.460000,
            lng = 78.330000,
            speedKmh = 40.0f,
            bearing = 24.0f,
            hasBearing = true,
            roadSide = "024° NNE | Left Side (Correct — India LHT)",
            gForce = 0.12f
        )
        val s2 = TelemetrySidecarStore.TelemetrySample(
            offsetMs = 43_000L,
            epochMs = 1_765_692_043_000L,
            lat = 17.462000,
            lng = 78.334000,
            speedKmh = 50.0f,
            bearing = 25.0f,
            hasBearing = true,
            roadSide = "025° NNE | Left Side (Correct — India LHT)",
            gForce = 0.58f
        )

        val parsed1 = TelemetrySidecarStore.parseLine(TelemetrySidecarStore.serializeLine(s1))
        val parsed2 = TelemetrySidecarStore.parseLine(TelemetrySidecarStore.serializeLine(s2))
        assertNotNull(parsed1)
        assertNotNull(parsed2)

        val interpolated = TelemetrySidecarStore.lookupAtOffset(
            listOf(parsed1!!, parsed2!!),
            targetOffsetMs = 42_500L
        )
        assertNotNull(interpolated)
        assertEquals(17.461000, interpolated!!.latitude, 0.00001)
        assertEquals(78.332000, interpolated.longitude, 0.00001)
        assertEquals(45.0f, interpolated.speedKmh, 0.1f)
        assertEquals(1_765_692_042_500L, interpolated.timestampMillis)
    }

    @Test
    fun `raw video scrubber lookup clamps cleanly at start and end of recording`() {
        val start = TelemetrySidecarStore.TelemetrySample(
            offsetMs = 1_000L,
            epochMs = 1_765_692_001_000L,
            lat = 17.440000,
            lng = 78.340000,
            speedKmh = 32.0f,
            bearing = 90.0f,
            hasBearing = true,
            roadSide = "Left Side (India LHT)",
            gForce = 0.05f
        )
        val end = start.copy(offsetMs = 60_000L, epochMs = 1_765_692_060_000L, speedKmh = 58.0f)

        val atZero = TelemetrySidecarStore.lookupAtOffset(listOf(start, end), targetOffsetMs = 0L)
        assertNotNull(atZero)
        assertEquals(32.0f, atZero!!.speedKmh, 0.1f)

        val pastEnd = TelemetrySidecarStore.lookupAtOffset(listOf(start, end), targetOffsetMs = 120_000L)
        assertNotNull(pastEnd)
        assertEquals(58.0f, pastEnd!!.speedKmh, 0.1f)
    }
}
