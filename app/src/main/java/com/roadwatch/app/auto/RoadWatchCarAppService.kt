package com.roadwatch.app.auto

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import com.roadwatch.app.BuildConfig
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.roadwatch.app.R
import com.roadwatch.app.RoadWatchApp
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.service.ActiveEmergencyAlert
import com.roadwatch.app.service.DashcamController
import com.roadwatch.app.service.DashcamServiceState
import com.roadwatch.app.service.EmergencyVoiceAssistant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Android Auto "Zero-Footprint Highway Co-Pilot" Cockpit:
 * - Runs silently behind Google Maps + Music via [AndroidAutoConnectionMonitor].
 * - Compact Dashboard Screen: 1-tap CAPTURE NOW (auto-returns to Maps in 1.2s by default),
 *   SOS 108 ACCIDENT, top-strip "Maps" quick-return + optional Check View street snapshot toggle.
 * - Optional Mode B ("1-Tap Instant Flag from Dock"): immediately flags on open and returns to Maps in 3s.
 * - Dedicated Highway Emergency Screen: Priority protected batch status, Bluetooth-spoken GPS,
 *   1-tap Call 108 Ambulance / Call 112 ERSS / 1033 NHAI / Pin Crash in Maps.
 */
class RoadWatchCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = RoadWatchCarSession()
}

class RoadWatchCarSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // Belt-and-suspenders: ensure background dashcam knows AA is projected.
                // Note: Do NOT set connected=false in onDestroy, because returning to Google Maps
                // closes this UI session while Android Auto projection remains active!
                // Actual cable/wireless disconnect is handled by AndroidAutoConnectionMonitor.
                DashcamController.setAndroidAutoConnected(carContext, true)
            }
        })
        return RoadWatchCarDashboardScreen(carContext)
    }
}

internal const val MIN_CAR_TELEMETRY_REFRESH_MS: Long = 3_000L
private const val AUTO_RETURN_AFTER_CAPTURE_MS: Long = 1_200L
private const val AUTO_RETURN_INSTANT_FLAG_MS: Long = 3_000L
private const val INSTANT_FLAG_DEBOUNCE_MS: Long = 4_000L

/**
 * Switches Android Auto cleanly back to the active navigation app (Google Maps / Waze),
 * restoring the Coolwalk Maps + Music split-screen dashboard while RoadWatch continues
 * recording in the background.
 */
internal fun returnToCarMaps(carContext: CarContext) {
    val switchedToNav = runCatching {
        carContext.startCarApp(Intent(CarContext.ACTION_NAVIGATE))
        true
    }.getOrDefault(false)
    if (!switchedToNav) {
        runCatching { carContext.finishCarApp() }
    }
}

/**
 * Immutable UI model for Android Auto Dashboard screen.
 * Excludes 1 Hz `bufferElapsedSec` and `timestampMillis` ticks and buckets speed (5 km/h)
 * and battery temp (2°C) so Android Auto's template refresh quota is never tripped.
 */
internal data class CarDashboardUiModel(
    val isRecording: Boolean = false,
    val isFlagSaving: Boolean = false,
    val isCameraBlockedByOs: Boolean = false,
    val activeChunkMbBucket: Int = 0,
    val rawSegmentCount: Int = 0,
    val isThermalPaused: Boolean = false,
    val thermalBanner: String? = null,
    val batteryTempBucketC: Int? = 30,
    val activeFps: Int = 20,
    val qualityShort: String = "720p",
    val ringLimitGb: Int = AppSettings.DEFAULT_RING_BUFFER_GB,
    val speedBucketKmh: Int? = 0,
    val isSafeZone: Boolean = false,
    val safeZoneReason: String = "",
    val locationLine: String = "Left Side (India LHT)",
    val pendingReviewCount: Int = 0,
    val protectedCount: Int = 0,
    val totalVaultCount: Int = 0,
    val lastSummary: String = "Runs silently behind Maps & Music",
    val snapshotPath: String = "",
    val snapshotTimestampMs: Long = 0L,
    val autoReturnToMaps: Boolean = true,
    val instantFlagOnOpen: Boolean = false
) {
    fun hasImmediateStateChangeFrom(previous: CarDashboardUiModel?): Boolean {
        if (previous == null) return true
        return isRecording != previous.isRecording ||
            isFlagSaving != previous.isFlagSaving ||
            isCameraBlockedByOs != previous.isCameraBlockedByOs ||
            rawSegmentCount != previous.rawSegmentCount ||
            isThermalPaused != previous.isThermalPaused ||
            thermalBanner != previous.thermalBanner ||
            isSafeZone != previous.isSafeZone ||
            totalVaultCount != previous.totalVaultCount ||
            pendingReviewCount != previous.pendingReviewCount ||
            protectedCount != previous.protectedCount ||
            lastSummary != previous.lastSummary ||
            snapshotPath != previous.snapshotPath ||
            snapshotTimestampMs != previous.snapshotTimestampMs ||
            autoReturnToMaps != previous.autoReturnToMaps ||
            instantFlagOnOpen != previous.instantFlagOnOpen
    }

    companion object {
        fun from(
            serviceState: DashcamServiceState,
            telemetry: TelemetrySnapshot,
            pendingReviewCount: Int,
            protectedCount: Int,
            totalVaultCount: Int,
            settings: AppSettings
        ): CarDashboardUiModel {
            val cleanAddr = telemetry.address.takeIf {
                it.isNotBlank() &&
                    !it.startsWith("Acquiring", ignoreCase = true) &&
                    !it.startsWith("Location Locked", ignoreCase = true)
            }
            return CarDashboardUiModel(
                isRecording = serviceState.isRecordingBuffer,
                isFlagSaving = serviceState.isFlagPending || serviceState.isPostTriggerCapturing,
                isCameraBlockedByOs = serviceState.isCameraBlockedByOs,
                activeChunkMbBucket = ((serviceState.activeChunkBytes / (1024L * 1024L)).toInt() / 5) * 5,
                rawSegmentCount = serviceState.rawSegmentCount,
                isThermalPaused = serviceState.isThermalCameraPaused,
                thermalBanner = serviceState.thermalWarningBanner,
                batteryTempBucketC = serviceState.batteryTempC.takeIf { it.isFinite() }
                    ?.let { (it.roundToInt() / 2) * 2 },
                activeFps = serviceState.activeTargetFps,
                qualityShort = settings.videoQuality.shortLabel,
                ringLimitGb = settings.ringBufferSizeGb,
                speedBucketKmh = telemetry.speedKmh.takeIf {
                    it.isFinite() && (!BuildConfig.INTERNAL_TESTING || telemetry.hasSpeed)
                }?.let { ((it / 5f).roundToInt() * 5).coerceAtLeast(0) },
                isSafeZone = serviceState.isInSafeZone,
                safeZoneReason = serviceState.activeSafeZoneReason,
                locationLine = cleanAddr ?: telemetry.roadSideReference,
                pendingReviewCount = pendingReviewCount,
                protectedCount = protectedCount,
                totalVaultCount = totalVaultCount,
                lastSummary = serviceState.lastCaptureSummary ?: "Runs silently behind Maps & Music",
                snapshotPath = serviceState.latestRoadSnapshotPath,
                snapshotTimestampMs = serviceState.latestRoadSnapshotTimestampMs,
                autoReturnToMaps = settings.androidAutoAutoReturnToMaps,
                instantFlagOnOpen = settings.androidAutoInstantFlagOnOpen
            )
        }
    }
}

/**
 * Immutable UI model for Android Auto Emergency screen.
 * Buckets crash countdown into 3-second steps (15, 12, 9, 6, 3, 0) so a 15s countdown emits
 * at most 5 template refreshes instead of 15.
 */
internal data class CarEmergencyUiModel(
    val isSevereCrashCountdown: Boolean = false,
    val countdownDisplaySec: Int = 0,
    val autoDialEnabled: Boolean = false,
    val primaryHelpline: String = AppSettings.DEFAULT_EMERGENCY_HELPLINE,
    val addressLine: String = "",
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val statusText: String = "30s pre + 15s post saved & immune to 7-day delete",
    val snapshotPath: String = "",
    val snapshotTimestampMs: Long = 0L
) {
    companion object {
        fun bucketCountdownSeconds(remainingSec: Int): Int {
            if (remainingSec <= 0) return 0
            return ((remainingSec + 2) / 3) * 3
        }

        fun from(
            alert: ActiveEmergencyAlert?,
            telemetry: TelemetrySnapshot,
            settings: AppSettings,
            latestSnapshotPath: String,
            latestSnapshotTimestampMs: Long
        ): CarEmergencyUiModel {
            val rawLat = alert?.latitude?.takeIf { it != 0.0 } ?: telemetry.latitude
            val rawLng = alert?.longitude?.takeIf { it != 0.0 } ?: telemetry.longitude
            val roundedLat = (rawLat * 10_000.0).roundToInt() / 10_000.0
            val roundedLng = (rawLng * 10_000.0).roundToInt() / 10_000.0
            val address = alert?.address?.ifBlank { telemetry.address } ?: telemetry.address
            val configuredPrimary = settings.emergencyHelpline.ifBlank { AppSettings.DEFAULT_EMERGENCY_HELPLINE }
            val primaryNum = alert?.primaryHelpline?.ifBlank { configuredPrimary } ?: configuredPrimary
            val previewPath = alert?.snapshotPath?.ifBlank { latestSnapshotPath } ?: latestSnapshotPath
            val isCountdown = alert?.isSevereCrashCountdown == true

            return CarEmergencyUiModel(
                isSevereCrashCountdown = isCountdown,
                countdownDisplaySec = if (isCountdown) {
                    bucketCountdownSeconds(alert?.countdownSecondsRemaining ?: 0)
                } else {
                    0
                },
                autoDialEnabled = alert?.autoDialEnabled == true,
                primaryHelpline = primaryNum,
                addressLine = address,
                lat = roundedLat,
                lng = roundedLng,
                statusText = alert?.statusText ?: "30s pre + 15s post saved & immune to 7-day delete",
                snapshotPath = previewPath,
                snapshotTimestampMs = latestSnapshotTimestampMs
            )
        }
    }
}

internal fun shouldInvalidateDashboard(
    previous: CarDashboardUiModel?,
    next: CarDashboardUiModel,
    elapsedSinceLastInvalidateMs: Long,
    minTelemetryIntervalMs: Long = MIN_CAR_TELEMETRY_REFRESH_MS
): Boolean {
    if (previous == next) return false
    if (next.hasImmediateStateChangeFrom(previous)) return true
    return elapsedSinceLastInvalidateMs >= minTelemetryIntervalMs
}

internal fun buildDashboardPaneTemplate(
    statusTitle: String,
    statusSubtitle: String,
    vaultTitle: String,
    vaultSubtitle: String,
    captureButtonLabel: String,
    showSnapshotPreview: Boolean,
    checkViewIcon: CarIcon?,
    streetSnapshotIcon: CarIcon?,
    carApiLevel: Int = 2,
    onCaptureNow: () -> Unit,
    onReportAccident: () -> Unit,
    onBackToMaps: () -> Unit,
    onCheckView: () -> Unit
): PaneTemplate {
    val captureNowBuilder = Action.Builder()
        .setTitle(captureButtonLabel.ifBlank { "CAPTURE NOW" })
        .setOnClickListener(onCaptureNow)
    if (carApiLevel >= 5) {
        captureNowBuilder.setBackgroundColor(CarColor.BLUE)
    }
    if (carApiLevel >= 4) {
        captureNowBuilder.setFlags(Action.FLAG_PRIMARY)
    }
    val captureNowAction = captureNowBuilder.build()

    val reportAccidentBuilder = Action.Builder()
        .setTitle("SOS 108 ACCIDENT")
        .setOnClickListener(onReportAccident)
    if (carApiLevel >= 5) {
        reportAccidentBuilder.setBackgroundColor(CarColor.RED)
    }
    val reportAccidentAction = reportAccidentBuilder.build()

    val paneBuilder = Pane.Builder()
        .addRow(
            Row.Builder()
                .setTitle(statusTitle.ifBlank { "RoadWatch Co-Pilot" })
                .addText(statusSubtitle.ifBlank { "Runs behind Maps & Music" })
                .build()
        )
        .addRow(
            Row.Builder()
                .setTitle(vaultTitle.ifBlank { "7-Day Vault • 0 to review" })
                .addText(vaultSubtitle.ifBlank { "Short trips (<30m) auto-scan on arrival" })
                .build()
        )
        .addAction(captureNowAction)
        .addAction(reportAccidentAction)

    // Keep layout clean & compact by default; only show street snapshot when user taps Check View
    // and host supports Car API Level 4 (@RequiresCarApi(4)).
    if (showSnapshotPreview && carApiLevel >= 4 && streetSnapshotIcon != null) {
        paneBuilder.setImage(streetSnapshotIcon)
    }

    // ACTIONS_CONSTRAINTS_SIMPLE allows max 2 actions and AT MOST 1 custom text title!
    // "Maps" is the single titled action (1 title); Check View is icon-only (0 titles).
    val actionStripBuilder = ActionStrip.Builder()
        .addAction(
            Action.Builder()
                .setTitle("Maps")
                .setOnClickListener(onBackToMaps)
                .build()
        )
    if (checkViewIcon != null) {
        actionStripBuilder.addAction(
            Action.Builder()
                .setIcon(checkViewIcon)
                .setOnClickListener(onCheckView)
                .build()
        )
    }

    return PaneTemplate.Builder(paneBuilder.build())
        .setTitle("RoadWatch")
        .setHeaderAction(Action.APP_ICON)
        .setActionStrip(actionStripBuilder.build())
        .build()
}

internal fun buildEmergencyPaneTemplate(
    title: String,
    clipTitle: String,
    clipStatus: String,
    addressLine: String,
    coordsText: String,
    primaryLabel: String,
    secondaryLabel: String,
    isSevereCrashCountdown: Boolean,
    mapPinIcon: CarIcon?,
    snapshotIcon: CarIcon?,
    carApiLevel: Int = 2,
    onPrimaryCall: () -> Unit,
    onSecondaryAction: () -> Unit,
    onCallNhai: () -> Unit,
    onPinMaps: () -> Unit
): PaneTemplate {
    val primaryBuilder = Action.Builder()
        .setTitle(primaryLabel.ifBlank { "CALL 108 AMBULANCE" })
        .setOnClickListener(onPrimaryCall)
    if (carApiLevel >= 5) {
        primaryBuilder.setBackgroundColor(CarColor.RED)
    }
    if (carApiLevel >= 4) {
        primaryBuilder.setFlags(Action.FLAG_PRIMARY)
    }
    val primaryAction = primaryBuilder.build()

    val secondaryBuilder = Action.Builder()
        .setTitle(secondaryLabel.ifBlank { if (isSevereCrashCountdown) "CANCEL — I'M SAFE" else "CALL 112 ERSS" })
        .setOnClickListener(onSecondaryAction)
    if (carApiLevel >= 5) {
        secondaryBuilder.setBackgroundColor(if (isSevereCrashCountdown) CarColor.GREEN else CarColor.YELLOW)
    }
    val secondaryAction = secondaryBuilder.build()

    val paneBuilder = Pane.Builder()
        .addRow(
            Row.Builder()
                .setTitle(clipTitle.ifBlank { "★ Protected Clip • Priority First" })
                .addText(clipStatus.ifBlank { "30s pre + 15s post saved & immune to 7-day delete" })
                .build()
        )
        .addRow(
            Row.Builder()
                .setTitle("Location (Spoken over Bluetooth)")
                .addText(addressLine.ifBlank { coordsText.ifBlank { "Acquiring GPS..." } })
                .addText("GPS: ${coordsText.ifBlank { "Acquiring GPS..." }}")
                .build()
        )
        .addAction(primaryAction)
        .addAction(secondaryAction)

    // Pane.Builder.setImage requires Car API Level 4 (@RequiresCarApi(4))
    if (carApiLevel >= 4 && snapshotIcon != null) {
        paneBuilder.setImage(snapshotIcon)
    }

    // ACTIONS_CONSTRAINTS_SIMPLE allows AT MOST 1 custom text title in ActionStrip:
    // "1033 NHAI" is the single titled action (1 title); Pin Maps is icon-only (0 titles).
    val actionStripBuilder = ActionStrip.Builder()
        .addAction(
            Action.Builder()
                .setTitle("1033 NHAI")
                .setOnClickListener(onCallNhai)
                .build()
        )
    if (mapPinIcon != null) {
        actionStripBuilder.addAction(
            Action.Builder()
                .setIcon(mapPinIcon)
                .setOnClickListener(onPinMaps)
                .build()
        )
    }

    return PaneTemplate.Builder(paneBuilder.build())
        .setTitle(title.ifBlank { "Priority Accident Logged" })
        .setHeaderAction(Action.BACK)
        .setActionStrip(actionStripBuilder.build())
        .build()
}

internal fun buildMinimalFallbackPaneTemplate(
    title: String,
    rowTitle: String,
    rowText: String,
    actionTitle: String,
    headerAction: Action,
    onAction: () -> Unit
): PaneTemplate {
    val pane = Pane.Builder()
        .addRow(
            Row.Builder()
                .setTitle(rowTitle)
                .addText(rowText)
                .build()
        )
        .addAction(
            Action.Builder()
                .setTitle(actionTitle)
                .setOnClickListener(onAction)
                .build()
        )
        .build()
    return PaneTemplate.Builder(pane)
        .setTitle(title)
        .setHeaderAction(headerAction)
        .build()
}

private fun Screen.safeInvalidate() {
    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
        runCatching { invalidate() }
    }
}

private fun Screen.safePush(nextScreen: () -> Screen) {
    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
        runCatching { screenManager.push(nextScreen()) }
    }
}

private fun CarContext.safeCarApiLevel(): Int =
    runCatching { carAppApiLevel }.getOrDefault(2)

class RoadWatchCarDashboardScreen(carContext: CarContext) : Screen(carContext) {

    private val appContainer = (carContext.applicationContext as RoadWatchApp).container

    private val checkViewIcon: CarIcon? = runCatching {
        CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_camera_view)).build()
    }.getOrNull()

    private var uiModel: CarDashboardUiModel = CarDashboardUiModel()
    private var lastInvalidatedElapsedMs: Long = 0L
    private var emergencyAutoPushedAtMs: Long = 0L
    private var showSnapshotPreview: Boolean = false
    private var isReturningToMaps: Boolean = false
    private var autoReturnJob: Job? = null
    private var lastInstantFlagElapsedMs: Long = 0L

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                isReturningToMaps = false
                lifecycleScope.launch {
                    val settings = runCatching {
                        appContainer.settingsRepository.settingsFlow.first()
                    }.getOrNull() ?: return@launch
                    val hasActiveAlert = DashcamController.state.value.activeEmergencyAlert != null
                    val now = SystemClock.elapsedRealtime()
                    if (settings.androidAutoInstantFlagOnOpen &&
                        !hasActiveAlert &&
                        (now - lastInstantFlagElapsedMs) > INSTANT_FLAG_DEBOUNCE_MS
                    ) {
                        lastInstantFlagElapsedMs = now
                        triggerInstantFlagOnDockOpen()
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                autoReturnJob?.cancel()
                autoReturnJob = null
                isReturningToMaps = false
                showSnapshotPreview = false
            }
        })

        lifecycleScope.launch {
            combine(
                DashcamController.state,
                appContainer.telemetryTracker.telemetry,
                appContainer.incidentRepository.observeIncidents(),
                appContainer.settingsRepository.settingsFlow
            ) { serviceState, telemetry, incidents, settings ->
                val pendingCount = incidents.count { it.status != IncidentStatus.DISPATCHED }
                val protectedCount = incidents.count { it.isProtected }
                val model = CarDashboardUiModel.from(
                    serviceState = serviceState,
                    telemetry = telemetry,
                    pendingReviewCount = pendingCount,
                    protectedCount = protectedCount,
                    totalVaultCount = incidents.size,
                    settings = settings
                )
                model to serviceState.activeEmergencyAlert
            }.distinctUntilChanged().collect { (nextModel, activeAlert) ->
                if (activeAlert != null &&
                    activeAlert.isSevereCrashCountdown &&
                    activeAlert.createdAtMs != emergencyAutoPushedAtMs
                ) {
                    emergencyAutoPushedAtMs = activeAlert.createdAtMs
                    autoReturnJob?.cancel()
                    safePush { RoadWatchEmergencyCarScreen(carContext) }
                }

                val prevModel = uiModel
                val snapshotChanged = nextModel.snapshotPath.isNotBlank() &&
                    (nextModel.snapshotPath != prevModel.snapshotPath ||
                        nextModel.snapshotTimestampMs != prevModel.snapshotTimestampMs)

                val nowMs = SystemClock.elapsedRealtime()
                val elapsedMs = if (lastInvalidatedElapsedMs == 0L) {
                    MIN_CAR_TELEMETRY_REFRESH_MS
                } else {
                    nowMs - lastInvalidatedElapsedMs
                }

                val needsRefresh = shouldInvalidateDashboard(
                    previous = if (lastInvalidatedElapsedMs == 0L) null else prevModel,
                    next = nextModel,
                    elapsedSinceLastInvalidateMs = elapsedMs
                )
                uiModel = nextModel

                if (snapshotChanged && showSnapshotPreview) {
                    launch {
                        val decoded = CarSnapshotCache.loadAndCache(
                            path = nextModel.snapshotPath,
                            versionTag = nextModel.snapshotTimestampMs
                        )
                        if (decoded != null) {
                            lastInvalidatedElapsedMs = SystemClock.elapsedRealtime()
                            safeInvalidate()
                        }
                    }
                }

                if (needsRefresh) {
                    lastInvalidatedElapsedMs = nowMs
                    safeInvalidate()
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        return runCatching {
            val model = uiModel
            val statusTitle = when {
                isReturningToMaps -> "✓ Clip Flagged — Returning to Maps..."
                model.isCameraBlockedByOs -> "⚠️ Camera Locked — Tap Phone Notification"
                model.isThermalPaused -> "Thermal Shield (${model.batteryTempBucketC ?: "--"}°C) • SOS Active"
                model.isRecording -> {
                    val mbTag = if (model.activeChunkMbBucket > 0) " • ${model.activeChunkMbBucket}MB+" else ""
                    "● REC ${model.qualityShort}$mbTag • ${model.speedBucketKmh ?: "--"} km/h"
                }
                model.isSafeZone -> "Safe Zone Paused • Tap Capture Anyway"
                else -> "Standby • Tap Capture Now"
            }

            val statusSubtitle = when {
                model.isCameraBlockedByOs -> "Open RoadWatch on phone once to unlock background camera"
                !model.thermalBanner.isNullOrBlank() -> model.thermalBanner
                model.isFlagSaving -> "Saving clip to Photos & 7-day Vault..."
                model.isRecording -> "Runs behind Maps & Music • ${model.rawSegmentCount} drive clip(s)"
                else -> model.lastSummary
            }

            val vaultTitle = buildString {
                append("7-Day Vault • ${model.pendingReviewCount} to review (${model.totalVaultCount} total)")
                if (model.protectedCount > 0) append(" • ${model.protectedCount} SOS")
            }

            val vaultSubtitle = if (model.lastSummary.startsWith("✓")) {
                model.lastSummary
            } else {
                "Short trips (<30m) auto-scan on arrival"
            }

            val captureButtonLabel = if (model.isFlagSaving) "SAVING CLIP..." else "CAPTURE NOW"

            buildDashboardPaneTemplate(
                statusTitle = statusTitle,
                statusSubtitle = statusSubtitle,
                vaultTitle = vaultTitle,
                vaultSubtitle = vaultSubtitle,
                captureButtonLabel = captureButtonLabel,
                showSnapshotPreview = showSnapshotPreview,
                checkViewIcon = checkViewIcon,
                streetSnapshotIcon = if (showSnapshotPreview) CarSnapshotCache.getCached(model.snapshotPath) else null,
                carApiLevel = carContext.safeCarApiLevel(),
                onCaptureNow = { handleCaptureNowClick() },
                onReportAccident = { handleReportAccidentClick() },
                onBackToMaps = {
                    autoReturnJob?.cancel()
                    returnToCarMaps(carContext)
                },
                onCheckView = { handleCheckViewClick() }
            )
        }.getOrElse {
            buildMinimalFallbackPaneTemplate(
                title = "RoadWatch",
                rowTitle = "RoadWatch Co-Pilot Ready",
                rowText = "Tap Capture Now or SOS 108",
                actionTitle = "CAPTURE NOW",
                headerAction = Action.APP_ICON,
                onAction = { handleCaptureNowClick() }
            )
        }
    }

    private fun triggerInstantFlagOnDockOpen() {
        val wasRunningOrFg = DashcamController.state.value.isServiceRunning || DashcamController.isAppInForeground
        val started = DashcamController.captureOnDemand(
            context = carContext,
            triggerSource = TriggerSource.ANDROID_AUTO
        )
        if (!started) {
            CarToast.makeText(
                carContext,
                "⚠️ Camera locked by Android — tap RoadWatch notification on phone once",
                CarToast.LENGTH_LONG
            ).show()
            return
        }
        if (wasRunningOrFg) {
            isReturningToMaps = true
            safeInvalidate()
            CarToast.makeText(
                carContext,
                "✓ Instant-Flagged clip! Returning to Maps in 3s...",
                CarToast.LENGTH_SHORT
            ).show()
            scheduleReturnToMaps(AUTO_RETURN_INSTANT_FLAG_MS)
        } else {
            // Verify Android 14–16 didn't block cold background camera FGS before confirming
            lifecycleScope.launch {
                delay(350L)
                if (DashcamController.state.value.isCameraBlockedByOs) {
                    isReturningToMaps = false
                    autoReturnJob?.cancel()
                    safeInvalidate()
                    CarToast.makeText(
                        carContext,
                        "⚠️ Camera locked by Android — tap RoadWatch notification on phone once to arm",
                        CarToast.LENGTH_LONG
                    ).show()
                } else {
                    isReturningToMaps = true
                    safeInvalidate()
                    CarToast.makeText(
                        carContext,
                        "✓ Instant-Flagged clip! Returning to Maps in 3s...",
                        CarToast.LENGTH_SHORT
                    ).show()
                    scheduleReturnToMaps(AUTO_RETURN_INSTANT_FLAG_MS)
                }
            }
        }
    }

    private fun scheduleReturnToMaps(delayMs: Long) {
        autoReturnJob?.cancel()
        autoReturnJob = lifecycleScope.launch {
            delay(delayMs)
            returnToCarMaps(carContext)
        }
    }

    private fun handleCaptureNowClick() {
        val wasRunningOrFg = DashcamController.state.value.isServiceRunning || DashcamController.isAppInForeground
        val started = DashcamController.captureOnDemand(
            context = carContext,
            triggerSource = TriggerSource.ANDROID_AUTO
        )
        if (!started) {
            CarToast.makeText(
                carContext,
                "⚠️ Camera locked by Android — tap RoadWatch notification on phone once",
                CarToast.LENGTH_LONG
            ).show()
            return
        }
        val confirmAndReturn = {
            if (uiModel.autoReturnToMaps) {
                isReturningToMaps = true
                safeInvalidate()
                CarToast.makeText(
                    carContext,
                    "✓ Saving clip to Photos & Vault — returning to Maps...",
                    CarToast.LENGTH_SHORT
                ).show()
                scheduleReturnToMaps(AUTO_RETURN_AFTER_CAPTURE_MS)
            } else {
                CarToast.makeText(
                    carContext,
                    "✓ Saving clip to Photos & 7-day Vault...",
                    CarToast.LENGTH_SHORT
                ).show()
            }
        }
        if (wasRunningOrFg) {
            confirmAndReturn()
        } else {
            lifecycleScope.launch {
                delay(350L)
                if (DashcamController.state.value.isCameraBlockedByOs) {
                    isReturningToMaps = false
                    autoReturnJob?.cancel()
                    safeInvalidate()
                    CarToast.makeText(
                        carContext,
                        "⚠️ Camera locked by Android — tap RoadWatch notification on phone once to arm",
                        CarToast.LENGTH_LONG
                    ).show()
                } else {
                    confirmAndReturn()
                }
            }
        }
    }

    private fun handleReportAccidentClick() {
        autoReturnJob?.cancel()
        isReturningToMaps = false
        val started = DashcamController.reportPriorityAccident(
            context = carContext,
            triggerSource = TriggerSource.ACCIDENT_EMERGENCY
        )
        if (!started) {
            val snap = appContainer.telemetryTracker.currentSnapshot()
            val speech = EmergencyVoiceAssistant.formatHighwayLocationSpeech(
                telemetry = snap,
                helpline = AppSettings.DEFAULT_EMERGENCY_HELPLINE,
                isSevereCrashCountdown = false
            )
            EmergencyVoiceAssistant.speak(carContext, speech)
            CarToast.makeText(
                carContext,
                "Emergency SOS ready — open phone app to record video",
                CarToast.LENGTH_LONG
            ).show()
        } else {
            CarToast.makeText(
                carContext,
                "Priority accident locked — processing first...",
                CarToast.LENGTH_SHORT
            ).show()
        }
        safePush { RoadWatchEmergencyCarScreen(carContext) }
    }

    private fun handleCheckViewClick() {
        autoReturnJob?.cancel()
        isReturningToMaps = false
        showSnapshotPreview = !showSnapshotPreview
        if (showSnapshotPreview) {
            val currentPath = uiModel.snapshotPath
            if (currentPath.isNotBlank()) {
                lifecycleScope.launch {
                    CarSnapshotCache.loadAndCache(currentPath, uiModel.snapshotTimestampMs)
                    safeInvalidate()
                }
            }
            val requested = DashcamController.requestRoadSnapshot(carContext)
            if (requested) {
                CarToast.makeText(
                    carContext,
                    "Updating street view snapshot...",
                    CarToast.LENGTH_SHORT
                ).show()
            } else {
                CarToast.makeText(
                    carContext,
                    "Wake RoadWatch on phone once to allow camera",
                    CarToast.LENGTH_LONG
                ).show()
            }
        }
        safeInvalidate()
    }
}

/**
 * Dedicated Highway Emergency & Ambulance Dispatch Screen on Android Auto:
 * - Shows protected 30s pre + 15s post priority processing progress
 * - Displays & speaks exact highway coordinates over Car Bluetooth
 * - 1-tap hands-free dialing for 108 Ambulance, 112 ERSS, 1033 NHAI Highway Patrol, and Pin in Maps
 */
class RoadWatchEmergencyCarScreen(carContext: CarContext) : Screen(carContext) {

    private val appContainer = (carContext.applicationContext as RoadWatchApp).container

    private val mapPinIcon: CarIcon? = runCatching {
        CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_map_pin)).build()
    }.getOrNull()

    private var uiModel: CarEmergencyUiModel = CarEmergencyUiModel.from(
        alert = DashcamController.state.value.activeEmergencyAlert,
        telemetry = appContainer.telemetryTracker.telemetry.value,
        settings = AppSettings(),
        latestSnapshotPath = DashcamController.state.value.latestRoadSnapshotPath,
        latestSnapshotTimestampMs = DashcamController.state.value.latestRoadSnapshotTimestampMs
    )

    init {
        lifecycleScope.launch {
            combine(
                DashcamController.state,
                appContainer.telemetryTracker.telemetry,
                appContainer.settingsRepository.settingsFlow
            ) { svcState, telemetry, settings ->
                CarEmergencyUiModel.from(
                    alert = svcState.activeEmergencyAlert,
                    telemetry = telemetry,
                    settings = settings,
                    latestSnapshotPath = svcState.latestRoadSnapshotPath,
                    latestSnapshotTimestampMs = svcState.latestRoadSnapshotTimestampMs
                )
            }.distinctUntilChanged().collect { nextModel ->
                val prevModel = uiModel
                val snapshotChanged = nextModel.snapshotPath.isNotBlank() &&
                    (nextModel.snapshotPath != prevModel.snapshotPath ||
                        nextModel.snapshotTimestampMs != prevModel.snapshotTimestampMs)
                uiModel = nextModel

                if (snapshotChanged) {
                    launch {
                        val decoded = CarSnapshotCache.loadAndCache(
                            path = nextModel.snapshotPath,
                            versionTag = nextModel.snapshotTimestampMs
                        )
                        if (decoded != null) {
                            safeInvalidate()
                        }
                    }
                }
                safeInvalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        return runCatching {
            val model = uiModel
            val coordsText = if (model.lat != 0.0 || model.lng != 0.0) {
                String.format(Locale.US, "%.4f, %.4f", model.lat, model.lng)
            } else {
                "Acquiring GPS..."
            }

            val primaryNum = model.primaryHelpline.ifBlank { AppSettings.DEFAULT_EMERGENCY_HELPLINE }
            val secondaryNum = if (primaryNum == AppSettings.DEFAULT_EMERGENCY_HELPLINE) {
                AppSettings.SECONDARY_EMERGENCY_HELPLINE
            } else {
                AppSettings.DEFAULT_EMERGENCY_HELPLINE
            }
            val primaryLabel = if (primaryNum == "108") "CALL 108 AMBULANCE" else "CALL $primaryNum EMERGENCY"
            val isCountdown = model.isSevereCrashCountdown
            val secondaryLabel = when {
                isCountdown -> "CANCEL — I'M SAFE"
                secondaryNum == "112" -> "CALL 112 ERSS"
                else -> "CALL 108 AMBULANCE"
            }

            val title = if (isCountdown) {
                "CRASH ALERT • ${model.countdownDisplaySec}s"
            } else {
                "Priority Accident Logged"
            }

            val clipTitle = if (isCountdown) {
                if (model.autoDialEnabled) {
                    "Auto-dialing $primaryNum in ${model.countdownDisplaySec}s"
                } else {
                    "Severe impact detected • Protected clip saving"
                }
            } else {
                "★ Protected Clip • Priority First"
            }

            buildEmergencyPaneTemplate(
                title = title,
                clipTitle = clipTitle,
                clipStatus = model.statusText,
                addressLine = model.addressLine.ifBlank { coordsText },
                coordsText = coordsText,
                primaryLabel = primaryLabel,
                secondaryLabel = secondaryLabel,
                isSevereCrashCountdown = isCountdown,
                mapPinIcon = mapPinIcon,
                snapshotIcon = CarSnapshotCache.getCached(model.snapshotPath),
                carApiLevel = carContext.safeCarApiLevel(),
                onPrimaryCall = {
                    DashcamController.cancelEmergencyCountdown()
                    startCarEmergencyCall(carContext, primaryNum)
                },
                onSecondaryAction = {
                    if (isCountdown) {
                        DashcamController.cancelEmergencyCountdown()
                        CarToast.makeText(
                            carContext,
                            "Emergency countdown cancelled",
                            CarToast.LENGTH_SHORT
                        ).show()
                    } else {
                        startCarEmergencyCall(carContext, secondaryNum)
                    }
                },
                onCallNhai = {
                    startCarEmergencyCall(carContext, AppSettings.NHAI_HIGHWAY_HELPLINE)
                },
                onPinMaps = {
                    openCrashPinOnCarMaps(carContext, model.lat, model.lng)
                }
            )
        }.getOrElse {
            buildMinimalFallbackPaneTemplate(
                title = "RoadWatch Emergency",
                rowTitle = "Emergency SOS Active",
                rowText = "Tap below to dial 108 Ambulance hands-free",
                actionTitle = "CALL 108 AMBULANCE",
                headerAction = Action.BACK,
                onAction = {
                    DashcamController.cancelEmergencyCountdown()
                    startCarEmergencyCall(carContext, AppSettings.DEFAULT_EMERGENCY_HELPLINE)
                }
            )
        }
    }

    private fun startCarEmergencyCall(carContext: CarContext, number: String) {
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number"))
        val launched = runCatching {
            carContext.startCarApp(dialIntent)
            true
        }.getOrDefault(false)
        if (!launched) {
            EmergencyVoiceAssistant.placeEmergencyCall(
                context = carContext,
                phoneNumber = number,
                allowDirectCall = false
            )
        }
        CarToast.makeText(carContext, "Dialing $number hands-free...", CarToast.LENGTH_SHORT).show()
    }

    private fun openCrashPinOnCarMaps(carContext: CarContext, lat: Double, lng: Double) {
        if (lat == 0.0 && lng == 0.0) {
            CarToast.makeText(carContext, "Waiting for GPS lock...", CarToast.LENGTH_SHORT).show()
            return
        }
        val navIntent = Intent(
            CarContext.ACTION_NAVIGATE,
            Uri.parse("geo:$lat,$lng?q=$lat,$lng(Accident)")
        )
        val launched = runCatching {
            carContext.startCarApp(navIntent)
            true
        }.getOrDefault(false)
        if (!launched) {
            EmergencyVoiceAssistant.openCrashPinInMaps(carContext, lat, lng, "RoadWatch Accident")
        }
        CarToast.makeText(
            carContext,
            "Opened crash pin in Maps — tap Report Crash",
            CarToast.LENGTH_LONG
        ).show()
    }
}

/**
 * Off-main-thread bounded snapshot cache for Android Auto Binder IPC safety.
 * Scales bitmaps down to <= 320x180 in RGB_565 (~115 KB max) so Binder IPC never hits
 * TransactionTooLargeException and onGetTemplate() performs zero Main-thread disk I/O.
 */
private object CarSnapshotCache {
    private const val MAX_WIDTH = 320
    private const val MAX_HEIGHT = 180

    private data class CachedEntry(
        val path: String,
        val lastModified: Long,
        val versionTag: Long,
        val icon: CarIcon
    )

    @Volatile
    private var latestEntry: CachedEntry? = null

    fun getCached(path: String): CarIcon? {
        if (path.isBlank()) return null
        val entry = latestEntry ?: return null
        return if (entry.path == path) entry.icon else null
    }

    suspend fun loadAndCache(path: String, versionTag: Long): CarIcon? {
        if (path.isBlank()) return null
        return withContext(Dispatchers.IO) {
            val file = File(path)
            if (!file.exists() || file.length() < 512L) return@withContext null
            val lastMod = file.lastModified()
            val existing = latestEntry
            if (existing != null &&
                existing.path == path &&
                existing.lastModified == lastMod &&
                existing.versionTag == versionTag
            ) {
                return@withContext existing.icon
            }
            val icon = runCatching {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
                if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@runCatching null

                var sample = 1
                while ((boundsOpts.outWidth / sample) > MAX_WIDTH * 2 ||
                    (boundsOpts.outHeight / sample) > MAX_HEIGHT * 2
                ) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                    ?: return@runCatching null

                val finalBitmap = if (decoded.width > MAX_WIDTH || decoded.height > MAX_HEIGHT) {
                    val scale = minOf(
                        MAX_WIDTH.toFloat() / decoded.width.toFloat(),
                        MAX_HEIGHT.toFloat() / decoded.height.toFloat()
                    )
                    val targetW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
                CarIcon.Builder(IconCompat.createWithBitmap(finalBitmap)).build()
            }.getOrNull() ?: return@withContext null

            latestEntry = CachedEntry(
                path = path,
                lastModified = lastMod,
                versionTag = versionTag,
                icon = icon
            )
            icon
        }
    }
}
