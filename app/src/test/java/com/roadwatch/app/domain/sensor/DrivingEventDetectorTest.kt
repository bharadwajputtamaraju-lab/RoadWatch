package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.SensitivityLevel
import com.roadwatch.app.domain.model.TriggerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DrivingEventDetectorTest {

    @Test
    fun `detects high-G impact immediately on single spike`() {
        val detector = DrivingEventDetector(SensitivityLevel.MEDIUM)
        // 2.5g impact (~24.5 m/s^2)
        val event = detector.onLinearAcceleration(
            axMs2 = 4f,
            ayMs2 = 8f,
            azMs2 = 23f,
            timestampMillis = 1_000L
        )
        assertNotNull(event)
        assertEquals(TriggerSource.AUTO_IMPACT, event?.triggerSource)
    }

    @Test
    fun `detects real-world car hard braking (0_55g) and ignores brief single bump`() {
        val detector = DrivingEventDetector(SensitivityLevel.MEDIUM)
        val brakeMs2 = 0.55f * DrivingEventDetector.GRAVITY_MS2

        // Single bump then normal driving should NOT trigger
        assertNull(detector.onLinearAcceleration(0f, 0f, brakeMs2, 1_000L))
        assertNull(detector.onLinearAcceleration(0f, 0f, 0.8f, 1_060L))

        // Three consecutive hard-brake samples trigger AUTO_HARD_BRAKE
        assertNull(detector.onLinearAcceleration(0f, 0f, brakeMs2, 2_000L))
        assertNull(detector.onLinearAcceleration(0f, 0f, brakeMs2, 2_060L))
        val triggered = detector.onLinearAcceleration(0f, 0f, brakeMs2, 2_120L)

        assertNotNull(triggered)
        assertEquals(TriggerSource.AUTO_HARD_BRAKE, triggered?.triggerSource)
    }

    @Test
    fun `detects sharp evasive swerve on sustained lateral G`() {
        val detector = DrivingEventDetector(SensitivityLevel.MEDIUM)
        val lateralMs2 = 0.65f * DrivingEventDetector.GRAVITY_MS2

        assertNull(detector.onLinearAcceleration(lateralMs2, 0f, 0f, 5_000L))
        val swerve = detector.onLinearAcceleration(lateralMs2, 0f, 0f, 5_060L)

        assertNotNull(swerve)
        assertEquals(TriggerSource.AUTO_SWERVE, swerve?.triggerSource)
    }

    @Test
    fun `enforces cooldown window so one incident never creates duplicate clips`() {
        val detector = DrivingEventDetector(SensitivityLevel.MEDIUM, cooldownMs = 20_000L)
        val crashMs2 = 2.5f * DrivingEventDetector.GRAVITY_MS2

        assertNotNull(detector.onLinearAcceleration(0f, 0f, crashMs2, 10_000L))
        assertNull(detector.onLinearAcceleration(0f, 0f, crashMs2, 15_000L))
        assertNotNull(detector.onLinearAcceleration(0f, 0f, crashMs2, 31_000L))
    }

    @Test
    fun `respects sensitivity levels between LOW and HIGH`() {
        val lowDetector = DrivingEventDetector(SensitivityLevel.LOW)
        val highDetector = DrivingEventDetector(SensitivityLevel.HIGH)
        val moderateBrake = 0.42f * DrivingEventDetector.GRAVITY_MS2

        repeat(4) { i ->
            assertNull(lowDetector.onLinearAcceleration(0f, 0f, moderateBrake, 1_000L + i * 60L))
        }

        var highTriggered: DrivingEventDetector.DetectedEvent? = null
        repeat(3) { i ->
            highTriggered = highDetector.onLinearAcceleration(0f, 0f, moderateBrake, 1_000L + i * 60L)
        }
        assertNotNull(highTriggered)
        assertEquals(TriggerSource.AUTO_HARD_BRAKE, highTriggered?.triggerSource)
    }
}
