package com.roadwatch.app.auto

import androidx.car.app.connection.CarConnection
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.serialization.Bundleable
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.service.DashcamServiceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies Android Auto "Maps + Music First" PaneTemplates across Car API levels 2..6:
 * - ActionsConstraints (max 1 custom title in ActionStrip: "Maps" + icon-only Check View)
 * - Snapshot hidden by default for compact layout; shown only when showSnapshotPreview == true & API >= 4
 * - @RequiresCarApi(4) gating on Pane.setImage and Action.FLAG_PRIMARY
 * - @RequiresCarApi(5) gating on Action.setBackgroundColor
 * - Refresh-quota deduplication & Bundleable IPC creation safety
 * - CarConnection projection detection helper
 */
class RoadWatchCarTemplateTest {

    @Test
    fun dashboardPaneTemplateRespectsCarApiLevels2Through6AndHidesSnapshotByDefault() {
        for (apiLevel in 2..6) {
            val compactDefault = buildDashboardPaneTemplate(
                statusTitle = "● REC 720p • 65 km/h • 36°C",
                statusSubtitle = "Runs behind Maps & Music • 4 GB Ring",
                vaultTitle = "7-Day Vault • 2 to review (5 total)",
                vaultSubtitle = "Short trips (<30m) auto-scan on arrival",
                captureButtonLabel = "CAPTURE NOW",
                showSnapshotPreview = false,
                checkViewIcon = CarIcon.ALERT,
                streetSnapshotIcon = CarIcon.APP_ICON,
                carApiLevel = apiLevel,
                onCaptureNow = {},
                onReportAccident = {},
                onBackToMaps = {},
                onCheckView = {}
            )

            assertNotNull(compactDefault.actionStrip)
            assertEquals(2, compactDefault.actionStrip!!.actions.size)
            assertEquals("Maps", compactDefault.actionStrip!!.actions[0].title.toString())
            assertEquals(2, compactDefault.pane.actions.size)
            // Compact by default: never attaches heavy image unless user tapped Check View
            assertNull("Compact default must hide Pane image", compactDefault.pane.image)

            val withSnapshot = buildDashboardPaneTemplate(
                statusTitle = "● REC 720p • 65 km/h • 36°C",
                statusSubtitle = "Runs behind Maps & Music • 4 GB Ring",
                vaultTitle = "7-Day Vault • 2 to review (5 total)",
                vaultSubtitle = "Short trips (<30m) auto-scan on arrival",
                captureButtonLabel = "CAPTURE NOW",
                showSnapshotPreview = true,
                checkViewIcon = CarIcon.ALERT,
                streetSnapshotIcon = CarIcon.APP_ICON,
                carApiLevel = apiLevel,
                onCaptureNow = {},
                onReportAccident = {},
                onBackToMaps = {},
                onCheckView = {}
            )

            val primary = withSnapshot.pane.actions[0]
            val secondary = withSnapshot.pane.actions[1]

            if (apiLevel < 4) {
                assertNull("Pane image must be omitted below Car API 4", withSnapshot.pane.image)
                assertEquals("FLAG_PRIMARY must be omitted below Car API 4", 0, primary.flags)
            } else {
                assertNotNull("Pane image should appear when Check View toggled at Car API >= 4", withSnapshot.pane.image)
                assertEquals(Action.FLAG_PRIMARY, primary.flags and Action.FLAG_PRIMARY)
            }

            if (apiLevel < 5) {
                assertEquals(CarColor.DEFAULT, primary.backgroundColor)
                assertEquals(CarColor.DEFAULT, secondary.backgroundColor)
            } else {
                assertEquals(CarColor.BLUE, primary.backgroundColor)
                assertEquals(CarColor.RED, secondary.backgroundColor)
            }
        }
    }

    @Test
    fun emergencyPaneTemplateRespectsCarApiLevels2Through6AndCountdown() {
        for (apiLevel in 2..6) {
            val template = buildEmergencyPaneTemplate(
                title = "CRASH ALERT • 12s",
                clipTitle = "Auto-dialing 108 in 12s",
                clipStatus = "Capturing 30s pre + 15s post...",
                addressLine = "NH-65 near Patancheru",
                coordsText = "17.5321, 78.2644",
                primaryLabel = "CALL 108 AMBULANCE",
                secondaryLabel = "CANCEL — I'M SAFE",
                isSevereCrashCountdown = true,
                mapPinIcon = CarIcon.ALERT,
                snapshotIcon = CarIcon.APP_ICON,
                carApiLevel = apiLevel,
                onPrimaryCall = {},
                onSecondaryAction = {},
                onCallNhai = {},
                onPinMaps = {}
            )

            assertNotNull(template.actionStrip)
            assertEquals(2, template.actionStrip!!.actions.size)
            assertEquals(2, template.pane.actions.size)

            val primary = template.pane.actions[0]
            val secondary = template.pane.actions[1]

            if (apiLevel < 4) {
                assertNull(template.pane.image)
                assertEquals(0, primary.flags)
            } else {
                assertNotNull(template.pane.image)
                assertEquals(Action.FLAG_PRIMARY, primary.flags and Action.FLAG_PRIMARY)
            }

            if (apiLevel < 5) {
                assertEquals(CarColor.DEFAULT, primary.backgroundColor)
                assertEquals(CarColor.DEFAULT, secondary.backgroundColor)
            } else {
                assertEquals(CarColor.RED, primary.backgroundColor)
                assertEquals(CarColor.GREEN, secondary.backgroundColor)
            }
        }
    }

    @Test
    fun dashboardStandbyAndFallbackTemplatesBuildCleanly() {
        val standby = buildDashboardPaneTemplate(
            statusTitle = "",
            statusSubtitle = "",
            vaultTitle = "",
            vaultSubtitle = "",
            captureButtonLabel = "",
            showSnapshotPreview = false,
            checkViewIcon = null,
            streetSnapshotIcon = null,
            carApiLevel = 2,
            onCaptureNow = {},
            onReportAccident = {},
            onBackToMaps = {},
            onCheckView = {}
        )
        assertEquals(1, standby.actionStrip!!.actions.size)
        assertEquals(2, standby.pane.actions.size)

        val fallback = buildMinimalFallbackPaneTemplate(
            title = "RoadWatch",
            rowTitle = "RoadWatch Co-Pilot Ready",
            rowText = "Tap Capture Now or SOS 108",
            actionTitle = "CAPTURE NOW",
            headerAction = Action.APP_ICON,
            onAction = {}
        )
        assertEquals(1, fallback.pane.rows.size)
        assertEquals(1, fallback.pane.actions.size)
        assertNull(fallback.pane.image)
    }

    @Test
    fun oneSecondBufferAndClockTicksDoNotTriggerRedundantInvalidates() {
        val settings = AppSettings()
        val stateSec1 = DashcamServiceState(
            isServiceRunning = true,
            isRecordingBuffer = true,
            bufferElapsedSec = 1,
            batteryTempC = 34.2f
        )
        val stateSec2 = stateSec1.copy(bufferElapsedSec = 2, batteryTempC = 34.4f)

        val telemetryTick1 = TelemetrySnapshot(
            speedKmh = 61.2f,
            address = "NH-65 Westbound",
            timestampMillis = 1_000L
        )
        val telemetryTick2 = telemetryTick1.copy(
            speedKmh = 62.1f,
            timestampMillis = 2_000L
        )

        val model1 = CarDashboardUiModel.from(
            serviceState = stateSec1,
            telemetry = telemetryTick1,
            pendingReviewCount = 1,
            protectedCount = 0,
            totalVaultCount = 2,
            settings = settings
        )
        val model2 = CarDashboardUiModel.from(
            serviceState = stateSec2,
            telemetry = telemetryTick2,
            pendingReviewCount = 1,
            protectedCount = 0,
            totalVaultCount = 2,
            settings = settings
        )

        assertEquals(model1, model2)
        assertFalse(shouldInvalidateDashboard(model1, model2, elapsedSinceLastInvalidateMs = 5_000L))

        val fasterModel = model1.copy(speedBucketKmh = 70)
        assertFalse(shouldInvalidateDashboard(model1, fasterModel, elapsedSinceLastInvalidateMs = 1_500L))
        assertTrue(shouldInvalidateDashboard(model1, fasterModel, elapsedSinceLastInvalidateMs = 3_000L))

        val pausedModel = model1.copy(isRecording = false)
        assertTrue(shouldInvalidateDashboard(model1, pausedModel, elapsedSinceLastInvalidateMs = 0L))
    }

    @Test
    fun emergencyCountdownBucketsToThreeSecondSteps() {
        assertEquals(15, CarEmergencyUiModel.bucketCountdownSeconds(15))
        assertEquals(15, CarEmergencyUiModel.bucketCountdownSeconds(14))
        assertEquals(15, CarEmergencyUiModel.bucketCountdownSeconds(13))
        assertEquals(12, CarEmergencyUiModel.bucketCountdownSeconds(12))
        assertEquals(12, CarEmergencyUiModel.bucketCountdownSeconds(10))
        assertEquals(3, CarEmergencyUiModel.bucketCountdownSeconds(1))
        assertEquals(0, CarEmergencyUiModel.bucketCountdownSeconds(0))
    }

    @Test
    fun carConnectionProjectionHelperDetectsProjectedAndNativeStates() {
        assertFalse(AndroidAutoConnectionMonitor.isCarProjected(CarConnection.CONNECTION_TYPE_NOT_CONNECTED))
        assertTrue(AndroidAutoConnectionMonitor.isCarProjected(CarConnection.CONNECTION_TYPE_PROJECTION))
        assertTrue(AndroidAutoConnectionMonitor.isCarProjected(CarConnection.CONNECTION_TYPE_NATIVE))
    }

    @Test
    fun templatesSerializeCleanlyThroughBundleableIpc() {
        val dashboard = buildDashboardPaneTemplate(
            statusTitle = "● REC 720p • 60 km/h • 34°C",
            statusSubtitle = "Runs behind Maps & Music • 4 GB Ring",
            vaultTitle = "7-Day Vault • 0 to review (0 total)",
            vaultSubtitle = "Short trips (<30m) auto-scan on arrival",
            captureButtonLabel = "CAPTURE NOW",
            showSnapshotPreview = false,
            checkViewIcon = CarIcon.ALERT,
            streetSnapshotIcon = null,
            carApiLevel = 6,
            onCaptureNow = {},
            onReportAccident = {},
            onBackToMaps = {},
            onCheckView = {}
        )
        val emergency = buildEmergencyPaneTemplate(
            title = "Priority Accident Logged",
            clipTitle = "★ Protected Clip",
            clipStatus = "30s pre + 15s post saved",
            addressLine = "NH-65",
            coordsText = "17.5321, 78.2644",
            primaryLabel = "CALL 108 AMBULANCE",
            secondaryLabel = "CALL 112 ERSS",
            isSevereCrashCountdown = false,
            mapPinIcon = CarIcon.ALERT,
            snapshotIcon = null,
            carApiLevel = 6,
            onPrimaryCall = {},
            onSecondaryAction = {},
            onCallNhai = {},
            onPinMaps = {}
        )

        assertNotNull(Bundleable.create(dashboard))
        assertNotNull(Bundleable.create(emergency))
    }
}
