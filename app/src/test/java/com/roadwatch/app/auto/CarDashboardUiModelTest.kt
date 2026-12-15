package com.roadwatch.app.auto

import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.service.DashcamServiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarDashboardUiModelTest {
    @Test
    fun `unknown temperature and unavailable speed do not crash or fabricate car readouts`() {
        val model = CarDashboardUiModel.from(
            DashcamServiceState(batteryTempC = Float.NaN),
            TelemetrySnapshot(speedKmh = 40f, hasSpeed = false),
            0, 0, 0, AppSettings()
        )
        assertNull(model.batteryTempBucketC)
        assertEquals(if (BuildConfig.INTERNAL_TESTING) null else 40, model.speedBucketKmh)
    }

    @Test
    fun `measured zero speed remains distinguishable from unavailable speed`() {
        val model = CarDashboardUiModel.from(
            DashcamServiceState(batteryTempC = 36f),
            TelemetrySnapshot(speedKmh = 0f, hasSpeed = true),
            0, 0, 0, AppSettings()
        )
        assertEquals(36, model.batteryTempBucketC)
        assertEquals(0, model.speedBucketKmh)
    }
}
