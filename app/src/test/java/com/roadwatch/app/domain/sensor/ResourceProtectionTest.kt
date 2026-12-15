package com.roadwatch.app.domain.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResourceProtectionTest {
    private val safe = ResourceProtection.Snapshot(
        batteryTempC = 30f,
        batteryPercent = 80,
        batteryLow = false,
        charging = true,
        deviceIdle = true,
        osThermalStatus = 0,
        osThermalStatusRequired = true
    )

    @Test
    fun analysisDeferredExceptionExposesReason() {
        val error = ResourceProtection.AnalysisDeferredException(ResourceProtection.BlockReason.DRIVE_ACTIVE)
        assertEquals(ResourceProtection.BlockReason.DRIVE_ACTIVE, error.reason)
        assertEquals("Analysis deferred: DRIVE_ACTIVE", error.message)
    }

    @Test
    fun backgroundRequiresSafeResourcesChargingIdleAndNoDrive() {
        assertNull(ResourceProtection.backgroundBlockReason(safe, false))
        assertEquals(ResourceProtection.BlockReason.NOT_CHARGING,
            ResourceProtection.backgroundBlockReason(safe.copy(charging = false), false))
        assertEquals(ResourceProtection.BlockReason.NOT_IDLE,
            ResourceProtection.backgroundBlockReason(safe.copy(deviceIdle = false), false))
        assertEquals(ResourceProtection.BlockReason.DRIVE_ACTIVE,
            ResourceProtection.backgroundBlockReason(safe, true))
        // On-demand analysis does not require charging or device idle.
        assertNull(ResourceProtection.analysisBlockReason(safe.copy(charging = false, deviceIdle = false)))
    }

    @Test
    fun unknownLowAndBoundaryBatteryReadingsAreBlocked() {
        for (snapshot in listOf(
            safe.copy(batteryPercent = null),
            safe.copy(batteryPercent = 19),
            safe.copy(batteryPercent = 101),
            safe.copy(batteryLow = true)
        )) {
            assertEquals(ResourceProtection.BlockReason.BATTERY_UNKNOWN_OR_LOW,
                ResourceProtection.analysisBlockReason(snapshot))
        }
        assertNull(ResourceProtection.analysisBlockReason(safe.copy(batteryPercent = 20, batteryLow = null)))
    }

    @Test
    fun unknownAndHighTemperaturesAndOsThermalStatusesAreBlocked() {
        for (temperature in listOf(null, Float.NaN, Float.POSITIVE_INFINITY, -21f, 37.5f, 45f)) {
            assertEquals(ResourceProtection.BlockReason.TEMPERATURE_UNKNOWN_OR_HIGH,
                ResourceProtection.analysisBlockReason(safe.copy(batteryTempC = temperature)))
        }
        for (status in listOf(null, -1, 2, 3, 6, 7)) {
            assertEquals(ResourceProtection.BlockReason.OS_THERMAL_UNKNOWN_OR_HIGH,
                ResourceProtection.analysisBlockReason(safe.copy(osThermalStatus = status)))
        }
        assertNull(ResourceProtection.analysisBlockReason(safe.copy(osThermalStatus = 1)))
        assertNull(ResourceProtection.analysisBlockReason(safe.copy(osThermalStatus = null, osThermalStatusRequired = false)))
    }
}
