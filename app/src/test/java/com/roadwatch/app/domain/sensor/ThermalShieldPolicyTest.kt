package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.VideoQualityOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalShieldPolicyTest {

    private val resources = ResourceProtection.Snapshot(
        batteryTempC = 30f, batteryPercent = 80, batteryLow = false,
        charging = true, deviceIdle = true, osThermalStatus = 0, osThermalStatusRequired = true
    )

    @Test
    fun protectedDecisionHonorsOsSeverityAndRetainsTemperatureHysteresis() {
        val policy = ThermalShieldPolicy()
        val quality = VideoQualityOption.FHD_1080P
        assertFalse(policy.evaluateProtected(resources.copy(osThermalStatus = 1), quality).allowLiveAiAndPostOcr)
        assertEquals(ThermalShieldPolicy.ThermalStage.WARM,
            policy.evaluateProtected(resources.copy(osThermalStatus = 2), quality).stage)
        assertEquals(ThermalShieldPolicy.ThermalStage.HOT,
            policy.evaluateProtected(resources.copy(osThermalStatus = 3), quality).stage)
        assertTrue(policy.evaluateProtected(resources.copy(osThermalStatus = 4), quality).pauseCameraHardware)
        assertTrue(policy.evaluateProtected(resources.copy(batteryTempC = null), quality).pauseCameraHardware)
        assertTrue(policy.evaluateProtected(resources.copy(osThermalStatus = null), quality).pauseCameraHardware)
        assertEquals(ThermalShieldPolicy.ThermalStage.COOL, policy.evaluateProtected(resources, quality).stage)
    }

    @Test
    fun protectedUnknownThermalReadingsDoNotEnableAi() {
        val quality = VideoQualityOption.HD_720P
        for (snapshot in listOf(
            resources.copy(batteryTempC = null),
            resources.copy(batteryTempC = Float.NaN),
            resources.copy(osThermalStatus = null),
            resources.copy(osThermalStatus = 99)
        )) {
            val decision = ThermalShieldPolicy().evaluateProtected(snapshot, quality)
            assertFalse(decision.allowLiveAiAndPostOcr)
            assertFalse(decision.allowBackgroundRingScan)
        }
        assertTrue(ThermalShieldPolicy().evaluateProtected(
            resources.copy(osThermalStatus = null, osThermalStatusRequired = false), quality
        ).allowLiveAiAndPostOcr)
    }

    @Test
    fun protectedUnknownReadingsDoNotClearWarmShield() {
        val policy = ThermalShieldPolicy()
        val quality = VideoQualityOption.HD_720P
        policy.evaluateProtected(resources.copy(batteryTempC = 39f), quality)
        val unknown = policy.evaluateProtected(resources.copy(batteryTempC = null), quality)
        assertEquals(ThermalShieldPolicy.ThermalStage.WARM, unknown.stage)
        assertFalse(unknown.allowLiveAiAndPostOcr)
    }

    @Test
    fun stepsDownProgressivelyAndPausesCameraAtCriticalTemp() {
        val policy = ThermalShieldPolicy()

        val cool = policy.evaluate(34.0f, VideoQualityOption.FHD_1080P, ecoFpsCapEnabled = true)
        assertEquals(ThermalShieldPolicy.ThermalStage.COOL, cool.stage)
        assertEquals(VideoQualityOption.FHD_1080P, cool.effectiveQuality)
        assertEquals(20, cool.effectiveTargetFps)
        assertFalse(cool.pauseCameraHardware)
        assertTrue(cool.allowBackgroundRingScan)
        assertNull(cool.warningBanner)

        val warm = policy.evaluate(39.5f, VideoQualityOption.FHD_1080P)
        assertEquals(ThermalShieldPolicy.ThermalStage.WARM, warm.stage)
        assertEquals(VideoQualityOption.HD_720P, warm.effectiveQuality)
        assertEquals(18, warm.effectiveTargetFps)
        assertTrue(warm.forceEcoScreenOff)
        assertFalse(warm.allowBackgroundRingScan)

        val hot = policy.evaluate(42.0f, VideoQualityOption.FHD_1080P)
        assertEquals(ThermalShieldPolicy.ThermalStage.HOT, hot.stage)
        assertEquals(VideoQualityOption.SD_480P, hot.effectiveQuality)
        assertEquals(15, hot.effectiveTargetFps)
        assertFalse(hot.pauseCameraHardware)

        val critical = policy.evaluate(44.5f, VideoQualityOption.FHD_1080P)
        assertEquals(ThermalShieldPolicy.ThermalStage.CRITICAL_PAUSED, critical.stage)
        assertTrue(critical.pauseCameraHardware)
        assertEquals(0, critical.effectiveTargetFps)
    }

    @Test
    fun hysteresisPreventsCameraThrashingAroundCriticalThreshold() {
        val policy = ThermalShieldPolicy()

        // Hit critical 44.2C -> camera pauses
        assertTrue(policy.evaluate(44.2f, VideoQualityOption.HD_720P).pauseCameraHardware)

        // Drops slightly to 42.0C -> stays paused until <= 40.5C!
        assertTrue(policy.evaluate(42.0f, VideoQualityOption.HD_720P).pauseCameraHardware)

        // Cools to 40.2C -> safely resumes in HOT (480p 15 FPS) mode
        val resumed = policy.evaluate(40.2f, VideoQualityOption.HD_720P)
        assertFalse(resumed.pauseCameraHardware)
        assertEquals(ThermalShieldPolicy.ThermalStage.HOT, resumed.stage)
        assertEquals(VideoQualityOption.SD_480P, resumed.effectiveQuality)
    }

    @Test
    fun shedsLiveAiAndBackgroundOcrAt38CWithHysteresisWhileKeepingVideoActive() {
        val policy = ThermalShieldPolicy()

        // Below 38C -> AI + recording fully allowed
        val cool = policy.evaluate(36.5f, VideoQualityOption.FHD_1080P)
        assertEquals(ThermalShieldPolicy.ThermalStage.COOL, cool.stage)
        assertTrue(cool.allowLiveAiAndPostOcr)
        assertTrue(cool.allowBackgroundRingScan)
        assertFalse(cool.pauseCameraHardware)
        assertNull(cool.warningBanner)

        // Hits 38.0C -> sheds live AI & background OCR while keeping 1080p video active
        val aiShed = policy.evaluate(38.0f, VideoQualityOption.FHD_1080P)
        assertEquals(ThermalShieldPolicy.ThermalStage.COOL, aiShed.stage)
        assertEquals(VideoQualityOption.FHD_1080P, aiShed.effectiveQuality)
        assertFalse(aiShed.allowLiveAiAndPostOcr)
        assertFalse(aiShed.allowBackgroundRingScan)
        assertFalse(aiShed.pauseCameraHardware)
        assertNotNull(aiShed.warningBanner)

        // Hysteresis check: 37.5C (> 37.2C exit threshold) stays in AI-shed state
        val stillShed = policy.evaluate(37.5f, VideoQualityOption.FHD_1080P)
        assertFalse(stillShed.allowLiveAiAndPostOcr)
        assertFalse(stillShed.allowBackgroundRingScan)

        // Cools to 37.0C (<= 37.2C exit threshold) -> re-enables AI cleanly
        val recovered = policy.evaluate(37.0f, VideoQualityOption.FHD_1080P)
        assertTrue(recovered.allowLiveAiAndPostOcr)
        assertTrue(recovered.allowBackgroundRingScan)
        assertNull(recovered.warningBanner)
    }
}
