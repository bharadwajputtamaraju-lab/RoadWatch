package com.roadwatch.app.domain.model

import org.junit.Assert.assertTrue
import org.junit.Test

class RingBufferCalculatorTest {

    @Test
    fun `calculates accurate storage per hour and continuous hours across 480p, 720p, and 1080p`() {
        val rate480 = RingBufferCalculator.gbPerHour(VideoQualityOption.SD_480P)
        val rate720 = RingBufferCalculator.gbPerHour(VideoQualityOption.HD_720P)
        val rate1080 = RingBufferCalculator.gbPerHour(VideoQualityOption.FHD_1080P)

        assertTrue(rate480 in 0.7..0.9)
        assertTrue(rate720 in 1.6..1.9)
        assertTrue(rate1080 in 3.3..3.8)

        assertTrue(RingBufferCalculator.estimatedHoursForRing(VideoQualityOption.SD_480P, 8) >= 8.0)

        val needed1080 = RingBufferCalculator.storageNeededGb(VideoQualityOption.FHD_1080P, 8.0)
        assertTrue(needed1080 in 26.0..30.5)

        val callout = RingBufferCalculator.formatEightHourCallout(VideoQualityOption.FHD_1080P, 4)
        assertTrue(callout.contains("1080p"))
        assertTrue(callout.contains("4 GB"))
    }
}
