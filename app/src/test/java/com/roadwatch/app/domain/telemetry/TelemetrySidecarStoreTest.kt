package com.roadwatch.app.domain.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySidecarStoreTest {

    private fun sample(offset: Long, speed: Float = 0f, age: Long = 0L) =
        TelemetrySidecarStore.TelemetrySample(
            offsetMs = offset, epochMs = 1_000_000L + offset, lat = 17.0, lng = 78.0,
            speedKmh = speed, bearing = 0f, hasBearing = false, roadSide = "Left",
            gForce = 0f, hasSpeed = true, speedAgeMillis = age,
            speedAccuracyMetersPerSecond = 0.6f, locationAccuracyMeters = 4f,
            lastFixTimestampMillis = 1_000_000L + offset - age,
            hasLocationFix = true, fixProvider = "gps"
        )

    @Test
    fun `monotonic age rejects absent future stale and invalid speed but accepts zero`() {
        assertNull(SpeedMeasurement.ageMillis(0L, 10_000_000L))
        assertNull(SpeedMeasurement.ageMillis(20_000_000L, 10_000_000L))
        assertEquals(5_001L, SpeedMeasurement.ageMillis(1_000_000L, 5_002_000_000L))
        assertFalse(SpeedMeasurement.isUsable(false, 0f, 0))
        assertFalse(SpeedMeasurement.isUsable(true, 0f, null))
        assertFalse(SpeedMeasurement.isUsable(true, 0f, 5_001))
        assertFalse(SpeedMeasurement.isUsable(true, Float.NaN, 0))
        assertFalse(SpeedMeasurement.isUsable(true, -1f, 0))
        assertTrue(SpeedMeasurement.isUsable(true, 0f, 5_000))
    }

    @Test
    fun `metadata roundtrips and zero is a valid exact speed`() {
        val original = sample(10_000, age = 1_000)
        val parsed = TelemetrySidecarStore.parseLine(TelemetrySidecarStore.serializeLine(original))!!
        assertEquals(original, parsed)
        val result = TelemetrySidecarStore.lookupAtOffset(listOf(parsed), 10_000, strict = true)!!
        assertTrue(result.hasSpeed)
        assertEquals(0f, result.speedKmh, 0f)
        assertEquals(1_000L, result.speedAgeMillis)
        assertEquals(0.6f, result.speedAccuracyMetersPerSecond!!, 0f)
        assertEquals(4f, result.locationAccuracyMeters!!, 0f)
        assertEquals(original.lastFixTimestampMillis, result.lastFixTimestampMillis)
        assertEquals("gps", result.fixProvider)
    }

    @Test
    fun `strict interpolation uses fix times and carries conservative accuracy`() {
        val a = sample(10_000, 20f, 1_000)
        val b = sample(12_000, 50f, 0).copy(
            speedAccuracyMetersPerSecond = 1.2f, locationAccuracyMeters = 9f
        )
        val result = TelemetrySidecarStore.lookupAtOffset(listOf(a, b), 10_500, strict = true)!!
        assertTrue(result.hasSpeed)
        assertEquals(35f, result.speedKmh, 0.001f)
        assertEquals(1_500L, result.speedAgeMillis)
        assertEquals(1.2f, result.speedAccuracyMetersPerSecond!!, 0f)
        assertEquals(9f, result.accuracyMeters, 0f)
        assertEquals(a.lastFixTimestampMillis, result.lastFixTimestampMillis)
    }

    @Test
    fun `strict lookup retains fresh latest fix and location without a speed measurement`() {
        val a = sample(10_000, 20f, 500).copy(lat = 17.0, lng = 78.0)
        val b = sample(11_000, 40f, 500).copy(lat = 17.001, lng = 78.001)
        val latest = TelemetrySidecarStore.lookupAtOffset(listOf(a, b), 10_750, strict = true)!!
        assertTrue(latest.hasSpeed)
        assertEquals(250L, latest.speedAgeMillis)
        assertEquals(b.lat, latest.latitude, 0.0000001)

        val stationary = TelemetrySidecarStore.lookupAtOffset(
            listOf(a.copy(hasSpeed = false), b.copy(hasSpeed = false)), 10_250, strict = true
        )!!
        assertFalse(stationary.hasSpeed)
        assertTrue(stationary.hasLocationFix)
        assertEquals(17.00075, stationary.latitude, 0.0000001)
    }

    @Test
    fun `strict coordinates follow measurement times rather than sampling times`() {
        val a = sample(10_000, 20f, 500).copy(lat = 17.0, lng = 78.0)
        val b = sample(11_000, 40f, 500).copy(lat = 17.001, lng = 78.001)
        val result = TelemetrySidecarStore.lookupAtOffset(listOf(a, b), 10_500, strict = true)!!
        assertTrue(result.hasLocationFix)
        assertEquals(b.lat, result.latitude, 0.0000001)
        assertEquals(b.lng, result.longitude, 0.0000001)
        assertEquals(b.speedKmh, result.speedKmh, 0.001f)

        val conflictingFix = b.copy(speedKmh = a.speedKmh, speedAgeMillis = 1_500)
        val unknown = TelemetrySidecarStore.lookupAtOffset(listOf(a, conflictingFix), 10_500, strict = true)!!
        assertFalse(unknown.hasLocationFix)
        assertEquals(0.0, unknown.latitude, 0.0)
    }

    @Test
    fun `strict lookup does not expose invalid or stale coordinates`() {
        val valid = sample(10_000, 20f)
        val invalid = listOf(
            valid.copy(hasLocationFix = false),
            valid.copy(isEstimatedOffline = true),
            valid.copy(speedAgeMillis = 5_001),
            valid.copy(lat = Double.NaN),
            valid.copy(locationAccuracyMeters = 26f)
        )
        for (entry in invalid) {
            val result = TelemetrySidecarStore.lookupAtOffset(listOf(entry), 10_000, strict = true)!!
            assertFalse(result.hasLocationFix)
            assertEquals(0.0, result.latitude, 0.0)
            assertEquals(0.0, result.longitude, 0.0)
        }
        val interpolated = TelemetrySidecarStore.lookupAtOffset(
            listOf(valid, sample(12_000, 30f).copy(hasLocationFix = false)),
            11_000, strict = true
        )!!
        assertFalse(interpolated.hasLocationFix)
        assertEquals(0.0, interpolated.latitude, 0.0)
        assertEquals(0.0, interpolated.longitude, 0.0)
    }

    @Test
    fun `strict lookup rejects stale gaps missing fixes extrapolation and legacy`() {
        val a = sample(10_000, 10f)
        val b = sample(12_000, 30f)
        fun valid(samples: List<TelemetrySidecarStore.TelemetrySample>, target: Long) =
            TelemetrySidecarStore.lookupAtOffset(samples, target, strict = true)!!.hasSpeed
        assertFalse(valid(listOf(a), 9_999))
        assertFalse(valid(listOf(a), 10_001))
        assertFalse(valid(listOf(a.copy(speedAgeMillis = 5_001)), 10_000))
        assertFalse(valid(listOf(a.copy(hasSpeed = false)), 10_000))
        assertFalse(valid(listOf(a.copy(hasLocationFix = false)), 10_000))
        assertFalse(valid(listOf(a.copy(isEstimatedOffline = true)), 10_000))
        assertFalse(valid(listOf(a, b.copy(offsetMs = 20_000)), 15_000))
        assertFalse(valid(listOf(a, b.copy(hasSpeed = false)), 11_000))
        // A later sample can establish a fresh measurement at this recorded frame's time.
        val held = TelemetrySidecarStore.lookupAtOffset(
            listOf(a, b.copy(speedAgeMillis = 1_500)), 11_000, strict = true
        )!!
        assertTrue(held.hasSpeed)
        assertEquals(500L, held.speedAgeMillis)
        assertEquals(30f, held.speedKmh, 0f)

        val legacy = """{"o":10000,"t":1010000,"lat":17,"lng":78,"spd":42,"hdg":0,"hb":false,"g":0,"side":"Left"}"""
        val parsed = TelemetrySidecarStore.parseLine(legacy)!!
        assertFalse(valid(listOf(parsed), 10_000))
        assertEquals(42f, TelemetrySidecarStore.lookupAtOffset(listOf(parsed), 10_000)!!.speedKmh, 0f)
    }

    @Test
    fun `strict lookup can hold the same fresh measurement but not stale or inconsistent values`() {
        val a = sample(10_000, 25f)
        val same = sample(12_000, 25f, age = 2_000)
        val result = TelemetrySidecarStore.lookupAtOffset(listOf(a, same), 11_000, strict = true)!!
        assertTrue(result.hasSpeed)
        assertEquals(25f, result.speedKmh, 0f)
        assertEquals(1_000L, result.speedAgeMillis)
        assertFalse(TelemetrySidecarStore.lookupAtOffset(
            listOf(a, same.copy(speedKmh = 26f)), 11_000, strict = true
        )!!.hasSpeed)
    }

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
