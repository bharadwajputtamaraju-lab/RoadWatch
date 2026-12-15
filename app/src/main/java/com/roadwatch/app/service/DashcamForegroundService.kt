package com.roadwatch.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.hardware.camera2.CaptureRequest
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Range
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarNotificationManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.media.InternalEventRetention
import com.roadwatch.app.MainActivity
import com.roadwatch.app.R
import com.roadwatch.app.RoadWatchApp
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.ProcessingProgress
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.domain.model.VideoQualityOption
import com.roadwatch.app.domain.sensor.DrivingContextGate
import com.roadwatch.app.domain.sensor.OrientationHysteresisTracker
import com.roadwatch.app.domain.sensor.SafeZoneEvaluator
import com.roadwatch.app.domain.sensor.SevereCrashEvaluator
import com.roadwatch.app.domain.sensor.ThermalShieldPolicy
import com.roadwatch.app.domain.sensor.ResourceProtection
import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore
import com.roadwatch.app.domain.vision.RoadSceneClassifier
import com.roadwatch.app.location.TelemetryTracker
import com.roadwatch.app.media.OnDeviceTrafficObjectDetector
import com.roadwatch.app.media.RollingBufferManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors

data class ActiveEmergencyAlert(
    val triggerSource: TriggerSource,
    val isSevereCrashCountdown: Boolean = false,
    val countdownSecondsRemaining: Int = 0,
    val autoDialEnabled: Boolean = false,
    val primaryHelpline: String = AppSettings.DEFAULT_EMERGENCY_HELPLINE,
    val emergencyContactNumber: String = "",
    val address: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val roadSideReference: String = "",
    val snapshotPath: String = "",
    val isProcessingPriority: Boolean = true,
    val incidentId: Long? = null,
    val detectedPlate: String = "",
    val statusText: String = "Capturing 30s pre + 15s post & processing first...",
    val createdAtMs: Long = System.currentTimeMillis()
)

data class DashcamServiceState(
    val isServiceRunning: Boolean = false,
    val isRecordingBuffer: Boolean = false,
    val bufferElapsedSec: Int = 0,
    val activeChunkBytes: Long = 0L,
    val activeChunkFilePath: String = "",
    val rawSegmentCount: Int = 0,
    val isCameraBlockedByOs: Boolean = false,
    val isDrivingContextActive: Boolean = false,
    val drivingContextLabel: String = DrivingContextGate.DrivingReason.IDLE_INDOOR.label,
    val isInSafeZone: Boolean = false,
    val activeSafeZoneTitle: String = "",
    val activeSafeZoneReason: String = "",
    val isAutoDetectArmed: Boolean = false,
    val isVisualMotionArmed: Boolean = false,
    val isEcoModeScreenOff: Boolean = false,
    val isFlagPending: Boolean = false,
    val isPostTriggerCapturing: Boolean = false,
    val isAutoZoomActive: Boolean = false,
    val currentZoomRatio: Float = 1.0f,
    val minZoomRatio: Float = 1.0f,
    val maxZoomRatio: Float = 4.0f,
    val batteryTempC: Float = 30.0f,
    val thermalStageLabel: String = ThermalShieldPolicy.ThermalStage.COOL.label,
    val isThermalCameraPaused: Boolean = false,
    val thermalWarningBanner: String? = null,
    val activeTargetFps: Int = 20,
    val ringUsedMb: Int = 0,
    val ringLimitGb: Int = AppSettings.DEFAULT_RING_BUFFER_GB,
    val unscannedChunkCount: Int = 0,
    val isProcessing: Boolean = false,
    val processingProgress: ProcessingProgress? = null,
    val latestRoadSnapshotPath: String = "",
    val latestRoadSnapshotTimestampMs: Long = 0L,
    val activeEmergencyAlert: ActiveEmergencyAlert? = null,
    val lastCaptureSummary: String? = null,
    val errorMessage: String? = null
)

sealed interface DashcamServiceEvent {
    data class OpenReview(val incidentId: Long) : DashcamServiceEvent
    data class AutoCapturedToast(val message: String) : DashcamServiceEvent
}

object DashcamController {
    private val _state = MutableStateFlow(DashcamServiceState())
    val state: StateFlow<DashcamServiceState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<DashcamServiceEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<DashcamServiceEvent> = _events.asSharedFlow()

    @Volatile
    var isAndroidAutoConnected: Boolean = false
        private set

    @Volatile
    var isAppInForeground: Boolean = false
        private set

    @Volatile
    private var appForegroundCallback: ((Boolean) -> Unit)? = null

    internal fun registerAppForegroundCallback(callback: ((Boolean) -> Unit)?) {
        appForegroundCallback = callback
    }

    fun setAppForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
        appForegroundCallback?.invoke(inForeground)
    }

    @Volatile
    private var previewSurfaceProvider: Preview.SurfaceProvider? = null

    @Volatile
    private var previewAttachCallback: ((Preview.SurfaceProvider?) -> Unit)? = null

    @Volatile
    private var zoomRequestCallback: ((Float) -> Unit)? = null

    @Volatile
    private var rotationChangeCallback: ((Int) -> Unit)? = null

    @Volatile
    private var snapshotRequestCallback: (() -> Unit)? = null

    @Volatile
    private var cancelCountdownCallback: (() -> Unit)? = null

    internal fun updateState(transform: (DashcamServiceState) -> DashcamServiceState) {
        _state.update(transform)
    }

    internal fun emitEvent(event: DashcamServiceEvent) {
        _events.tryEmit(event)
    }

    internal fun registerPreviewCallback(callback: ((Preview.SurfaceProvider?) -> Unit)?) {
        previewAttachCallback = callback
        callback?.invoke(previewSurfaceProvider)
    }

    internal fun registerZoomCallback(callback: ((Float) -> Unit)?) {
        zoomRequestCallback = callback
    }

    internal fun registerRotationCallback(callback: ((Int) -> Unit)?) {
        rotationChangeCallback = callback
    }

    internal fun registerSnapshotCallback(callback: (() -> Unit)?) {
        snapshotRequestCallback = callback
    }

    internal fun registerCancelCountdownCallback(callback: (() -> Unit)?) {
        cancelCountdownCallback = callback
    }

    private fun safeStartForegroundService(context: Context, intent: Intent): Boolean {
        return runCatching {
            ContextCompat.startForegroundService(context, intent)
            true
        }.getOrElse {
            _state.update {
                it.copy(
                    isServiceRunning = false,
                    lastCaptureSummary = "Open RoadWatch on phone once to arm camera"
                )
            }
            false
        }
    }

    private fun safeStartService(context: Context, intent: Intent): Boolean {
        return runCatching {
            context.startService(intent)
            true
        }.getOrDefault(false)
    }

    fun requestRoadSnapshot(context: Context): Boolean {
        val cb = snapshotRequestCallback
        if (cb != null && _state.value.isServiceRunning) {
            cb.invoke()
            return true
        }
        val intent = Intent(context, DashcamForegroundService::class.java).apply {
            action = DashcamForegroundService.ACTION_CAPTURE_ROAD_SNAPSHOT
        }
        return safeStartForegroundService(context, intent)
    }

    fun cancelEmergencyCountdown() {
        cancelCountdownCallback?.invoke()
        EmergencyVoiceAssistant.stopSpeaking()
        _state.update {
            it.copy(
                activeEmergencyAlert = it.activeEmergencyAlert?.copy(
                    isSevereCrashCountdown = false,
                    countdownSecondsRemaining = 0,
                    statusText = "Countdown cancelled • Protected clip still saving"
                )
            )
        }
    }

    fun dismissEmergencyAlert() {
        cancelCountdownCallback?.invoke()
        EmergencyVoiceAssistant.stopSpeaking()
        _state.update { it.copy(activeEmergencyAlert = null) }
    }

    fun onDisplayRotationChanged(surfaceRotation: Int) {
        rotationChangeCallback?.invoke(surfaceRotation)
    }

    fun setZoomRatio(ratio: Float) {
        zoomRequestCallback?.invoke(ratio)
    }

    fun attachPreviewSurface(provider: Preview.SurfaceProvider?) {
        previewSurfaceProvider = provider
        previewAttachCallback?.invoke(provider)
    }

    fun setEcoMode(enabled: Boolean) {
        _state.update { it.copy(isEcoModeScreenOff = enabled) }
        if (enabled) {
            previewAttachCallback?.invoke(null)
        } else {
            previewAttachCallback?.invoke(previewSurfaceProvider)
        }
    }

    fun setAndroidAutoConnected(context: Context, connected: Boolean) {
        isAndroidAutoConnected = connected
        val intent = Intent(context, DashcamForegroundService::class.java).apply {
            action = DashcamForegroundService.ACTION_ANDROID_AUTO_STATE
            putExtra(DashcamForegroundService.EXTRA_AA_CONNECTED, connected)
        }
        if (connected) {
            // Attempt background start immediately when CarConnection reports Android Auto projection
            // so RoadWatch records silently behind Google Maps + Music with 0 screen footprint.
            // safeStartForegroundService gracefully absorbs Android 14-16 cold-start restrictions.
            safeStartForegroundService(context, intent)
        } else if (_state.value.isServiceRunning) {
            safeStartService(context, intent)
        }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    fun startDashcam(context: Context, manualOverride: Boolean = false): Boolean {
        val intent = Intent(context, DashcamForegroundService::class.java).apply {
            action = DashcamForegroundService.ACTION_START
            putExtra(DashcamForegroundService.EXTRA_MANUAL_OVERRIDE, manualOverride)
        }
        return safeStartForegroundService(context, intent)
    }

    fun stopDashcam(context: Context) {
        if (!_state.value.isServiceRunning) return
        val intent = Intent(context, DashcamForegroundService::class.java).apply {
            action = DashcamForegroundService.ACTION_STOP
        }
        safeStartService(context, intent)
    }

    fun flagIncident(
        context: Context,
        triggerSource: TriggerSource = TriggerSource.MANUAL,
        forceImmediateAnpr: Boolean = false
    ): Boolean {
        val intent = Intent(context, DashcamForegroundService::class.java).apply {
            action = DashcamForegroundService.ACTION_FLAG_INCIDENT
            putExtra(DashcamForegroundService.EXTRA_TRIGGER_SOURCE, triggerSource.name)
            putExtra(DashcamForegroundService.EXTRA_FORCE_IMMEDIATE_ANPR, forceImmediateAnpr)
        }
        return safeStartForegroundService(context, intent)
    }

    /**
     * Human-triggered Priority Highway Accident pipeline:
     * Immediately captures a road snapshot, locks & protects 30s pre + 15s post (immune to 7d delete),
     * processes this batch FIRST, and speaks exact highway GPS coordinates aloud for hands-free 108/112 call.
     */
    fun reportPriorityAccident(
        context: Context,
        triggerSource: TriggerSource = TriggerSource.ACCIDENT_EMERGENCY
    ): Boolean {
        val intent = Intent(context, DashcamForegroundService::class.java).apply {
            action = DashcamForegroundService.ACTION_REPORT_ACCIDENT
            putExtra(DashcamForegroundService.EXTRA_TRIGGER_SOURCE, triggerSource.name)
        }
        return safeStartForegroundService(context, intent)
    }

    /**
     * On-demand recording trigger (from Android Auto or phone): starts recording immediately even if
     * currently paused/standby, grabs a street snapshot, and locks a standard 35s clip.
     */
    fun captureOnDemand(
        context: Context,
        triggerSource: TriggerSource = TriggerSource.ANDROID_AUTO
    ): Boolean {
        return flagIncident(
            context = context,
            triggerSource = triggerSource,
            forceImmediateAnpr = false
        )
    }
}

/**
 * Low-Power Continuous Ring-Buffer Dashcam Service:
 * - Private 1..16 GB Ring Buffer in 2-minute crash-safe MP4 chunks (invisible to Google Photos)
 * - Synchronized 1 Hz JSONL Telemetry Sidecar per chunk (exact GPS + heading + speed + G-force)
 * - 4-Signal In-Vehicle State Machine: Home Wi-Fi Safe Zone, Car Bluetooth, Android Auto,
 *   15-min Signal/Jam Hold, and Hardware Step-Detector Park Exit
 * - Screen-off lockscreen recording (PARTIAL_WAKE_LOCK + dynamic Preview unbind) & thermal monitor
 */
class DashcamForegroundService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.roadwatch.app.action.START_DASHCAM"
        const val ACTION_STOP = "com.roadwatch.app.action.STOP_DASHCAM"
        const val ACTION_FLAG_INCIDENT = "com.roadwatch.app.action.FLAG_INCIDENT"
        const val ACTION_REPORT_ACCIDENT = "com.roadwatch.app.action.REPORT_ACCIDENT"
        const val ACTION_CAPTURE_ROAD_SNAPSHOT = "com.roadwatch.app.action.CAPTURE_ROAD_SNAPSHOT"
        const val ACTION_ANDROID_AUTO_STATE = "com.roadwatch.app.action.ANDROID_AUTO_STATE"
        const val EXTRA_TRIGGER_SOURCE = "extra_trigger_source"
        const val EXTRA_FORCE_IMMEDIATE_ANPR = "extra_force_immediate_anpr"
        const val EXTRA_MANUAL_OVERRIDE = "extra_manual_override"
        const val EXTRA_AA_CONNECTED = "extra_aa_connected"
        const val EXTRA_OPEN_INCIDENT_ID = "extra_open_incident_id"
        const val EXTRA_OPEN_VAULT_TAB = "extra_open_vault_tab"

        private const val POST_TRIGGER_CAPTURE_MS = 5_000L
        private const val COLD_FLAG_MIN_CAPTURE_MS = 8_000L
        private const val POST_ACCIDENT_CAPTURE_MS = 15_000L
        private const val AUTO_ZOOM_HOLD_MS = 3_500L
        private const val AUTO_ZOOM_TARGET_RATIO = 2.2f

        private const val CHANNEL_ID = "roadwatch_dashcam_channel"
        private const val SAVED_EVIDENCE_CHANNEL_ID = "roadwatch_saved_evidence_channel"
        private const val EMERGENCY_CHANNEL_ID = "roadwatch_emergency_alert_channel"
        private const val NOTIFICATION_ID = 1001
        private const val CAPTURE_ALERT_NOTIFICATION_ID = 1002
        private const val EMERGENCY_CAR_NOTIFICATION_ID = 1003
    }

    private val appContainer by lazy { (application as RoadWatchApp).container }
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val drivingGate = DrivingContextGate()
    private val orientationTracker = OrientationHysteresisTracker()
    private val thermalShieldPolicy = ThermalShieldPolicy()

    private var orientationListener: OrientationEventListener? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageAnalysisUseCase: ImageAnalysis? = null
    private var activeRecording: Recording? = null
    private var activeChunkFile: File? = null
    private var rollingLoopJob: Job? = null
    private var postTriggerJob: Job? = null
    private var housekeepingJob: Job? = null
    private var crashCountdownJob: Job? = null
    private var sensorMonitor: DrivingSensorMonitor? = null
    private var motionAnalyzer: CameraMotionAnalyzer? = null

    private var pendingFlagTrigger: TriggerSource? = null
    private var pendingFlagTelemetry: TelemetrySnapshot? = null
    private var pendingForceImmediateAnpr: Boolean = false
    private var pendingIsPriorityAccident: Boolean = false
    @Volatile private var pendingFlagEventId: String = ""
    private data class InterruptedCapture(
        val trigger: TriggerSource,
        val telemetry: TelemetrySnapshot,
        val forceImmediate: Boolean,
        val priority: Boolean,
        val eventId: String
    )
    private val interruptedCaptures = mutableMapOf<File, InterruptedCapture>()
    private var currentQuality: VideoQualityOption = VideoQualityOption.HD_720P
    private var currentTargetFps: Int = 20
    private var currentVisualAiBound: Boolean = false
    private var analysisStreamUnavailable: Boolean = false
    private var lowBatteryAiShed: Boolean = false
    private var latestSettings: AppSettings = AppSettings()
    private var isScreenOff: Boolean = false
    private var isPreviewBound: Boolean = false
    private var isCameraHardwareBound: Boolean = false
    private var isThermalCameraPaused: Boolean = false
    private var lastProcessedFixMs: Long = -1L
    private var backgroundIdleSinceMs: Long = 0L

    @Volatile
    private var isEncoderActivelyWriting: Boolean = false

    @Volatile
    private var currentChunkStartedAtMs: Long = 0L

    @Volatile
    private var hadRecordedInThisSession: Boolean = false

    @Volatile
    private var isThermalAiShedActive: Boolean = false

    @Volatile
    private var pendingThermalPipelineRebind: Boolean = false

    @Volatile
    private var isIndoorScenePaused: Boolean = false

    private val systemEventsReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenOff = true
                    appContainer.telemetryTracker.setScreenInteractive(false)
                    detachPreviewWithoutStoppingVideo()
                    if (!shouldRecordRollingBufferNow()) {
                        unbindCameraHardwareToSavePower()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenOff = false
                    appContainer.telemetryTracker.setScreenInteractive(DashcamController.isAppInForeground)
                    if (!DashcamController.state.value.isEcoModeScreenOff) {
                        if (!isCameraHardwareBound && needsCameraHardwareNow()) {
                            bindCameraAndConfigurePipeline(latestSettings)
                        } else {
                            reattachPreviewIfNeeded()
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val targetBt = latestSettings.carBluetoothName.trim()
                    if (targetBt.isBlank()) return
                    val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val devName = runCatching { device?.name?.trim() }.getOrNull() ?: return
                    if (devName.equals(targetBt, ignoreCase = true)) {
                        val connected = intent.action == BluetoothDevice.ACTION_ACL_CONNECTED
                        drivingGate.setCarBluetoothConnected(connected)
                        syncDrivingGateState(drivingGate.evaluate(System.currentTimeMillis()))
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        drivingGate.setAndroidAutoConnected(DashcamController.isAndroidAutoConnected)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, systemEventsReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        sensorMonitor = DrivingSensorMonitor(
            context = this,
            onLinearAccelSample = { ax, ay, az, nowMs ->
                val gateState = drivingGate.onLinearAcceleration(ax, ay, az, nowMs)
                syncDrivingGateState(gateState)
            },
            onWalkingStep = { nowMs ->
                val gateState = drivingGate.onWalkingStep(nowMs)
                syncDrivingGateState(gateState)
            },
            canAutoTriggerProvider = { isAutoTriggerAllowedNow() },
            onEventDetected = { detected ->
                // Pin current chunk immediately (zero AI cost) + lock pre/post evidence
                if (!BuildConfig.INTERNAL_TESTING) {
                    activeChunkFile?.let { appContainer.rollingBufferManager.pinChunk(it) }
                }
                val currentSpeed = appContainer.telemetryTracker.telemetry.value.speedKmh
                val severity = SevereCrashEvaluator.classifyImpact(
                    triggerSource = detected.triggerSource,
                    peakGForce = detected.peakGForce,
                    currentSpeedKmh = currentSpeed
                )
                if (severity == SevereCrashEvaluator.CrashSeverity.SEVERE_CRASH_COUNTDOWN) {
                    handlePriorityAccidentRequest(
                        triggerSource = TriggerSource.AUTO_SEVERE_CRASH,
                        isSevereCrashCountdown = true,
                        detailNote = String.format(Locale.US, "%.1fg collision", detected.peakGForce)
                    )
                } else {
                    handleFlagRequest(
                        triggerSource = detected.triggerSource,
                        forceImmediateAnpr = false,
                        detailNote = String.format(Locale.US, "%.1fg", detected.peakGForce)
                    )
                }
            }
        )

        motionAnalyzer = CameraMotionAnalyzer(
            canAutoTriggerProvider = {
                isAutoTriggerAllowedNow() && latestSettings.visualMotionAutoCapture &&
                    (!BuildConfig.INTERNAL_TESTING || (!isThermalAiShedActive &&
                        ResourceProtection.analysisBlockReason(ResourceProtection.read(this)) == null))
            },
            headingProvider = {
                val t = appContainer.telemetryTracker.telemetry.value
                t.bearingDegrees to t.hasBearing
            },
            onRoadSideUpdated = { estimate ->
                appContainer.telemetryTracker.updateRoadSideReference(estimate.summaryText)
            },
            onMotionAlert = { alert ->
                handleFlagRequest(
                    triggerSource = TriggerSource.AUTO_MOTION_CUT_IN,
                    forceImmediateAnpr = false,
                    detailNote = alert.reason
                )
            },
            onLiveRoadViolationDetected = { reason ->
                handleFlagRequest(
                    triggerSource = TriggerSource.AUTO_ROAD_VIOLATION,
                    forceImmediateAnpr = false,
                    detailNote = reason
                )
            }
        )

        DashcamController.registerPreviewCallback { provider ->
            if (provider == null || isScreenOff || DashcamController.state.value.isEcoModeScreenOff) {
                detachPreviewWithoutStoppingVideo()
            } else {
                reattachPreviewIfNeeded(provider)
            }
        }

        DashcamController.registerZoomCallback { requestedRatio ->
            applyCameraZoom(requestedRatio, isAutoZoom = false)
        }

        DashcamController.registerRotationCallback { surfaceRotation ->
            if (orientationTracker.forceRotation(surfaceRotation)) {
                applyTargetRotationToCamera(surfaceRotation, rotateActiveSegment = true)
            }
        }

        DashcamController.registerSnapshotCallback {
            captureRoadSnapshotNow()
        }

        DashcamController.registerCancelCountdownCallback {
            crashCountdownJob?.cancel()
            crashCountdownJob = null
        }

        DashcamController.registerAppForegroundCallback { inForeground ->
            appContainer.telemetryTracker.setScreenInteractive(inForeground && !isScreenOff)
            if (inForeground) {
                backgroundIdleSinceMs = 0L
                if (DashcamController.state.value.isServiceRunning &&
                    !isCameraHardwareBound &&
                    needsCameraHardwareNow()
                ) {
                    bindCameraAndConfigurePipeline(latestSettings)
                }
            } else {
                backgroundIdleSinceMs = System.currentTimeMillis()
                detachPreviewWithoutStoppingVideo()
                if (!shouldRecordRollingBufferNow()) {
                    unbindCameraHardwareToSavePower()
                }
            }
        }

        // Track physical phone orientation even when Auto-Rotate is OFF or screen is locked
        // so landscape windshield mounting ALWAYS records upright widescreen MP4s!
        orientationTracker.forceRotation(currentDisplayRotation())
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                val newRotation = orientationTracker.onOrientationDegrees(orientation) ?: return
                applyTargetRotationToCamera(newRotation, rotateActiveSegment = true)
            }
        }.apply {
            if (canDetectOrientation()) enable()
        }

        observeSettingsAndSpeed()
        startHousekeepingLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverythingGracefullyAndSelf()
                return START_NOT_STICKY
            }

            ACTION_ANDROID_AUTO_STATE -> {
                val connected = intent.getBooleanExtra(EXTRA_AA_CONNECTED, false)
                if (connected) isIndoorScenePaused = false
                drivingGate.setAndroidAutoConnected(connected)
                val gateState = drivingGate.evaluate(System.currentTimeMillis())
                syncDrivingGateState(gateState)
                if (connected) {
                    if (!ensureForeground()) return START_NOT_STICKY
                    if (!DashcamController.state.value.isServiceRunning) {
                        startDashcamPipeline(manualOverride = false)
                    }
                } else if (!gateState.isDrivingArmed) {
                    stopEverythingGracefullyAndSelf()
                }
            }

            ACTION_FLAG_INCIDENT -> {
                if (!ensureForeground()) return START_NOT_STICKY
                val sourceName = intent.getStringExtra(EXTRA_TRIGGER_SOURCE) ?: TriggerSource.MANUAL.name
                val forceAnpr = intent.getBooleanExtra(EXTRA_FORCE_IMMEDIATE_ANPR, false)
                val parsedSource = TriggerSource.fromName(sourceName)
                if (parsedSource == TriggerSource.MANUAL || parsedSource == TriggerSource.ANDROID_AUTO) {
                    isIndoorScenePaused = false
                    drivingGate.setExplicitUserOverride(true)
                    syncDrivingGateState(drivingGate.evaluate(System.currentTimeMillis()))
                }
                if (!DashcamController.state.value.isServiceRunning) {
                    startDashcamPipeline(manualOverride = true)
                }
                captureRoadSnapshotNow()
                handleFlagRequest(
                    triggerSource = parsedSource,
                    forceImmediateAnpr = forceAnpr
                )
            }

            ACTION_REPORT_ACCIDENT -> {
                if (!ensureForeground()) return START_NOT_STICKY
                val sourceName = intent.getStringExtra(EXTRA_TRIGGER_SOURCE)
                    ?: TriggerSource.ACCIDENT_EMERGENCY.name
                isIndoorScenePaused = false
                drivingGate.setExplicitUserOverride(true)
                syncDrivingGateState(drivingGate.evaluate(System.currentTimeMillis()))
                if (!DashcamController.state.value.isServiceRunning) {
                    startDashcamPipeline(manualOverride = true)
                }
                handlePriorityAccidentRequest(
                    triggerSource = TriggerSource.fromName(sourceName),
                    isSevereCrashCountdown = false
                )
            }

            ACTION_CAPTURE_ROAD_SNAPSHOT -> {
                if (!ensureForeground()) return START_NOT_STICKY
                if (!DashcamController.state.value.isServiceRunning) {
                    startDashcamPipeline(manualOverride = false)
                }
                captureRoadSnapshotNow()
            }

            else -> {
                val manual = intent?.getBooleanExtra(EXTRA_MANUAL_OVERRIDE, false) ?: false
                if (manual) {
                    isIndoorScenePaused = false
                    drivingGate.setExplicitUserOverride(true)
                }
                if (!ensureForeground()) return START_NOT_STICKY
                if (!DashcamController.state.value.isServiceRunning) {
                    startDashcamPipeline(manualOverride = manual)
                } else if (manual) {
                    syncDrivingGateState(drivingGate.evaluate(System.currentTimeMillis()))
                    ensureRollingLoopMatchesDrivingState()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!DashcamController.isAndroidAutoConnected) {
            stopEverythingAndSelf()
        }
    }

    private fun startHousekeepingLoop() {
        housekeepingJob?.cancel()
        housekeepingJob = lifecycleScope.launch {
            while (isActive) {
                if (DashcamController.state.value.isServiceRunning) {
                    evaluateSafeZonesNow()
                    evaluateThermalShieldNow()
                    checkBackgroundAutoSleep()

                    val ringMb = (appContainer.rollingBufferManager.currentRingUsageBytes() / (1024L * 1024L)).toInt()
                    val unscanned = appContainer.rollingBufferManager.getUnscannedCompletedChunks(activeChunkFile).size
                    val completedCount = appContainer.rollingBufferManager.countCompletedSegments(activeChunkFile)
                    val totalSegs = completedCount + if (isEncoderActivelyWriting) 1 else 0

                    DashcamController.updateState {
                        it.copy(
                            ringUsedMb = ringMb,
                            ringLimitGb = latestSettings.ringBufferSizeGb,
                            unscannedChunkCount = unscanned,
                            rawSegmentCount = totalSegs
                        )
                    }
                }
                delay(8_000L)
            }
        }
    }

    private fun evaluateThermalShieldNow() {
        val resources = if (BuildConfig.INTERNAL_TESTING) ResourceProtection.read(this) else null
        val tempC = if (BuildConfig.INTERNAL_TESTING) resources?.batteryTempC ?: Float.NaN
            else DriveRingScannerWorker.readBatteryTempCelsius(this)
        val decision = if (BuildConfig.INTERNAL_TESTING) {
            thermalShieldPolicy.evaluateProtected(
                requireNotNull(resources), latestSettings.videoQuality, latestSettings.ecoFpsCapEnabled
            )
        } else if (latestSettings.thermalShieldEnabled) {
            thermalShieldPolicy.evaluate(
                batteryTempC = tempC,
                requestedQuality = latestSettings.videoQuality,
                ecoFpsCapEnabled = latestSettings.ecoFpsCapEnabled
            )
        } else {
            ThermalShieldPolicy.ThermalDecision(
                stage = ThermalShieldPolicy.ThermalStage.COOL,
                batteryTempC = tempC,
                effectiveQuality = latestSettings.videoQuality,
                effectiveTargetFps = if (latestSettings.ecoFpsCapEnabled) 20 else 30,
                pauseCameraHardware = false,
                forceEcoScreenOff = false,
                allowLiveAiAndPostOcr = tempC < ThermalShieldPolicy.AI_SHED_ENTER_C,
                allowBackgroundRingScan = tempC < DriveRingScannerWorker.MAX_BG_SCAN_TEMP_C,
                warningBanner = null
            )
        }

        val wasPaused = isThermalCameraPaused
        isThermalCameraPaused = decision.pauseCameraHardware
        if (BuildConfig.INTERNAL_TESTING) {
            val percent = resources?.batteryPercent
            lowBatteryAiShed = when {
                percent == null || percent < 20 || resources?.batteryLow == true -> true
                percent >= 25 -> false
                else -> lowBatteryAiShed
            }
        }
        isThermalAiShedActive = !decision.allowLiveAiAndPostOcr || lowBatteryAiShed
        motionAnalyzer?.isEnabled = latestSettings.visualMotionAutoCapture && !isThermalAiShedActive

        DashcamController.updateState {
            it.copy(
                batteryTempC = tempC,
                thermalStageLabel = decision.stage.label,
                isThermalCameraPaused = decision.pauseCameraHardware,
                thermalWarningBanner = decision.warningBanner,
                activeTargetFps = decision.effectiveTargetFps
            )
        }

        if (decision.forceEcoScreenOff && !DashcamController.state.value.isEcoModeScreenOff &&
            DashcamController.state.value.isRecordingBuffer
        ) {
            DashcamController.setEcoMode(true)
        }

        if (decision.pauseCameraHardware) {
            if (!wasPaused) {
                pendingThermalPipelineRebind = false
                if (BuildConfig.INTERNAL_TESTING && pendingFlagTrigger != null && activeRecording != null) {
                    activeChunkFile?.let { segment ->
                        interruptedCaptures[segment] = InterruptedCapture(
                            checkNotNull(pendingFlagTrigger),
                            pendingFlagTelemetry ?: appContainer.telemetryTracker.currentSnapshot(),
                            pendingForceImmediateAnpr, pendingIsPriorityAccident, pendingFlagEventId
                        )
                        pendingFlagTrigger = null
                        pendingFlagTelemetry = null
                        pendingForceImmediateAnpr = false
                        pendingIsPriorityAccident = false
                    }
                    postTriggerJob?.cancel()
                    DashcamController.updateState { it.copy(isPostTriggerCapturing = false) }
                }
                stopRollingRecordingGracefully(
                    unbindAfterFinalize = true,
                    triggerEndOfDriveScan = false
                )
                EmergencyVoiceAssistant.speak(
                    this,
                    if (tempC.isFinite()) {
                        "Phone temperature reached ${tempC.toInt()} degrees. Dashcam paused to protect battery. Crash SOS remains active."
                    } else "Dashcam paused by thermal protection. Temperature unavailable. Crash SOS remains active."
                )
                updateOngoingNotification()
            }
            return
        }

        val needsRebind = (wasPaused && !decision.pauseCameraHardware) ||
            (isCameraHardwareBound &&
                (decision.effectiveQuality != currentQuality || decision.effectiveTargetFps != currentTargetFps ||
                    (BuildConfig.INTERNAL_TESTING &&
                        currentVisualAiBound != (latestSettings.visualMotionAutoCapture &&
                            !isThermalAiShedActive && !analysisStreamUnavailable))))

        currentQuality = decision.effectiveQuality
        currentTargetFps = decision.effectiveTargetFps

        if (needsRebind && needsCameraHardwareNow()) {
            if (isEncoderActivelyWriting && !wasPaused) {
                pendingThermalPipelineRebind = true
                if (BuildConfig.INTERNAL_TESTING && !DashcamController.state.value.isPostTriggerCapturing) {
                    activeRecording?.stop()
                }
            } else {
                pendingThermalPipelineRebind = false
                bindCameraAndConfigurePipeline(latestSettings)
            }
            updateOngoingNotification()
        }
    }

    /**
     * Prevents idle background battery drain (e.g. phone minimized at Home or parked):
     * When the app is in background without Android Auto and NOT actively recording,
     * automatically stops the foreground service cleanly (15s in Safe Zone, 3 min when parked).
     */
    private fun checkBackgroundAutoSleep() {
        val state = DashcamController.state.value
        if (DashcamController.isAppInForeground ||
            DashcamController.isAndroidAutoConnected ||
            state.isRecordingBuffer ||
            state.isFlagPending ||
            state.isPostTriggerCapturing ||
            state.isProcessing ||
            state.activeEmergencyAlert != null
        ) {
            backgroundIdleSinceMs = 0L
            return
        }

        val now = System.currentTimeMillis()
        if (backgroundIdleSinceMs == 0L) {
            backgroundIdleSinceMs = now
            return
        }

        val idleMs = now - backgroundIdleSinceMs
        val timeoutMs = if (state.isInSafeZone) 15_000L else 180_000L
        if (idleMs >= timeoutMs) {
            stopEverythingAndSelf()
        }
    }

    private fun needsCameraHardwareNow(): Boolean {
        if (isThermalCameraPaused) return false
        if (shouldRecordRollingBufferNow()) return true
        if (DashcamController.state.value.isPostTriggerCapturing) return true
        // Only power camera ISP when user is actively viewing live HUD in foreground
        return DashcamController.isAppInForeground &&
            !isScreenOff &&
            !DashcamController.state.value.isEcoModeScreenOff
    }

    private fun unbindCameraHardwareToSavePower() {
        if (rollingLoopJob?.isActive == true && !DashcamController.state.value.isPostTriggerCapturing) {
            rollingLoopJob?.cancel()
            rollingLoopJob = null
            runCatching { activeRecording?.stop() }
            activeRecording = null
            activeChunkFile = null
            releaseRecordingWakeLock()
            DashcamController.updateState {
                it.copy(isRecordingBuffer = false, bufferElapsedSec = 0)
            }
        }
        if (!isCameraHardwareBound && !isPreviewBound) return
        ContextCompat.getMainExecutor(this).execute {
            runCatching {
                previewUseCase?.setSurfaceProvider(null)
                cameraProvider?.unbindAll()
                boundCamera = null
                isPreviewBound = false
                isCameraHardwareBound = false
            }
        }
    }

    private fun syncTelemetryPowerMode() {
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            appContainer.telemetryTracker.startClock()
            return
        }
        val state = DashcamController.state.value
        val mode = when {
            state.isInSafeZone && !DashcamController.isAppInForeground ->
                TelemetryTracker.GpsPowerMode.OFF
            state.isInSafeZone ->
                TelemetryTracker.GpsPowerMode.OFF
            shouldRecordRollingBufferNow() || DashcamController.isAndroidAutoConnected ->
                TelemetryTracker.GpsPowerMode.DRIVING_ACTIVE
            else ->
                TelemetryTracker.GpsPowerMode.STANDBY_BALANCED
        }
        appContainer.telemetryTracker.startLocationUpdates(
            ecoLowPower = latestSettings.ecoLowPowerGps,
            powerMode = mode
        )
    }

    private fun evaluateSafeZonesNow() {
        val snap = appContainer.telemetryTracker.telemetry.value
        val wifi = ConnectivityHelper.getCurrentWifiInfo(this)
        val result = SafeZoneEvaluator.evaluate(
            homeZone = latestSettings.homeZone,
            officeZone = latestSettings.officeZone,
            currentLat = snap.latitude,
            currentLng = snap.longitude,
            hasLocationFix = snap.hasLocationFix,
            currentWifiSsid = wifi.ssid,
            currentWifiBssid = wifi.bssid
        )

        drivingGate.setSafeZoneStatus(result.isSuppressed, result.suppressionReason)

        DashcamController.updateState {
            it.copy(
                isInSafeZone = result.isSuppressed,
                activeSafeZoneTitle = result.activeZoneTitle,
                activeSafeZoneReason = result.suppressionReason
            )
        }
        syncDrivingGateState(drivingGate.evaluate(System.currentTimeMillis()))
    }

    private fun isAutoTriggerAllowedNow(): Boolean {
        // Home & Office Safe Zones / Trusted Wi-Fi ALWAYS suppress recording & auto-triggers!
        if (DashcamController.state.value.isInSafeZone) return false
        return if (latestSettings.drivingPrivacyGuardEnabled) {
            drivingGate.canAutoTriggerIncident(System.currentTimeMillis())
        } else {
            true
        }
    }

    private fun shouldRecordRollingBufferNow(): Boolean {
        if (isThermalCameraPaused) return false
        // Explicit user tap (FLAG / CAPTURE NOW / SOS / manual Start) always records even in Safe Zones / indoors
        if (drivingGate.isExplicitUserOverrideActive()) return true
        // 1-Frame Indoor / Covered-Lens Vision Gate pauses passive recording until real road movement resumes
        if (isIndoorScenePaused) return false
        // Home & Office Safe Zones / Trusted Wi-Fi unconditionally suppress passive background recording!
        if (DashcamController.state.value.isInSafeZone) return false
        return if (latestSettings.drivingPrivacyGuardEnabled) {
            drivingGate.evaluate(System.currentTimeMillis()).isDrivingArmed
        } else {
            true
        }
    }

    private fun syncDrivingGateState(gateState: DrivingContextGate.GateState) {
        val prev = DashcamController.state.value
        val changed = prev.isDrivingContextActive != gateState.isDrivingArmed ||
            prev.drivingContextLabel != gateState.detailLabel
        if (changed) {
            DashcamController.updateState {
                it.copy(
                    isDrivingContextActive = gateState.isDrivingArmed,
                    drivingContextLabel = gateState.detailLabel
                )
            }
            syncTelemetryPowerMode()
            ensureRollingLoopMatchesDrivingState()
            updateOngoingNotification()
        }
    }

    private fun observeSettingsAndSpeed() {
        lifecycleScope.launch {
            appContainer.settingsRepository.settingsFlow.collectLatest { settings ->
                if (BuildConfig.INTERNAL_TESTING &&
                    ((!latestSettings.visualMotionAutoCapture && settings.visualMotionAutoCapture) ||
                        settings.videoQuality != latestSettings.videoQuality)
                ) analysisStreamUnavailable = false
                latestSettings = settings
                DashcamController.updateState { it.copy(ringLimitGb = settings.ringBufferSizeGb) }
                if (!DashcamController.state.value.isServiceRunning) {
                    currentQuality = settings.videoQuality
                    return@collectLatest
                }
                applySensorAndMotionSettings(settings)
                syncTelemetryPowerMode()
                if (BuildConfig.INTERNAL_TESTING) {
                    evaluateThermalShieldNow()
                    ensureRollingLoopMatchesDrivingState()
                    return@collectLatest
                }
                val desiredFps = if (settings.ecoFpsCapEnabled) 20 else 30
                val pipelineChanged = settings.videoQuality != currentQuality ||
                    desiredFps != currentTargetFps ||
                    settings.visualMotionAutoCapture != currentVisualAiBound
                if (pipelineChanged) {
                    currentQuality = settings.videoQuality
                    currentTargetFps = desiredFps
                    if (needsCameraHardwareNow()) {
                        bindCameraAndConfigurePipeline(settings)
                    }
                } else {
                    ensureRollingLoopMatchesDrivingState()
                }
            }
        }

        lifecycleScope.launch {
            appContainer.telemetryTracker.telemetry.collectLatest { snapshot ->
                if (!DashcamController.state.value.isServiceRunning) return@collectLatest
                // Ignore pure 1-second UI clock ticks; only react when a real GPS fix arrives!
                if (snapshot.lastFixTimestampMillis <= 0L ||
                    snapshot.lastFixTimestampMillis == lastProcessedFixMs
                ) {
                    return@collectLatest
                }
                lastProcessedFixMs = snapshot.lastFixTimestampMillis
                if (snapshot.speedKmh >= 10f && isIndoorScenePaused) {
                    isIndoorScenePaused = false
                }
                evaluateSafeZonesNow()
                val gateState = drivingGate.onSpeedSample(
                    speedKmh = snapshot.speedKmh,
                    timestampMillis = snapshot.timestampMillis,
                    accuracyMeters = if (BuildConfig.INTERNAL_TESTING && !snapshot.hasSpeed) {
                        999f
                    } else snapshot.accuracyMeters
                )
                syncDrivingGateState(gateState)
            }
        }
    }

    private fun startDashcamPipeline(manualOverride: Boolean) {
        if (!hasPermission(Manifest.permission.CAMERA)) {
            DashcamController.updateState {
                it.copy(
                    isServiceRunning = false,
                    errorMessage = "Camera permission required to start dashcam."
                )
            }
            stopSelf()
            return
        }

        if (manualOverride) drivingGate.setExplicitUserOverride(true)

        DashcamController.updateState {
            it.copy(
                isServiceRunning = true,
                isCameraBlockedByOs = false,
                errorMessage = null
            )
        }

        lifecycleScope.launch {
            val settings = appContainer.settingsRepository.settingsFlow.first()
            latestSettings = settings
            currentQuality = settings.videoQuality
            currentTargetFps = if (settings.ecoFpsCapEnabled) 20 else 30

            evaluateSafeZonesNow()
            evaluateThermalShieldNow()
            syncTelemetryPowerMode()
            applySensorAndMotionSettings(settings)
            if (needsCameraHardwareNow()) {
                bindCameraAndConfigurePipeline(settings)
            } else {
                unbindCameraHardwareToSavePower()
            }
        }
    }

    private fun applySensorAndMotionSettings(settings: AppSettings) {
        if (settings.autoDetectEnabled || settings.drivingPrivacyGuardEnabled) {
            sensorMonitor?.start(settings.autoDetectSensitivity)
        } else {
            sensorMonitor?.stop()
        }

        motionAnalyzer?.let { analyzer ->
            analyzer.isEnabled = settings.visualMotionAutoCapture && !isThermalAiShedActive
            analyzer.updateSensitivity(settings.autoDetectSensitivity)
        }

        DashcamController.updateState {
            it.copy(
                isAutoDetectArmed = settings.autoDetectEnabled,
                isVisualMotionArmed = settings.visualMotionAutoCapture
            )
        }
        updateOngoingNotification()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCameraAndConfigurePipeline(settings: AppSettings) {
        if (!needsCameraHardwareNow()) {
            unbindCameraHardwareToSavePower()
            return
        }

        val future = ProcessCameraProvider.getInstance(this)
        val executor = ContextCompat.getMainExecutor(this)

        future.addListener({
            runCatching {
                val provider = future.get()
                cameraProvider = provider

                val initialRotation = orientationTracker.currentRotation
                val fpsUpper = currentTargetFps.coerceIn(15, 30)
                val fpsLower = minOf(15, fpsUpper)
                val fpsRange = Range(fpsLower, fpsUpper)

                val previewBuilder = Preview.Builder()
                    .setTargetRotation(initialRotation)
                Camera2Interop.Extender(previewBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                val preview = previewBuilder.build()
                previewUseCase = preview

                val targetQuality = when (currentQuality) {
                    VideoQualityOption.SD_480P -> Quality.SD
                    VideoQualityOption.HD_720P -> Quality.HD
                    VideoQualityOption.FHD_1080P -> Quality.FHD
                }
                val qualitySelector = QualitySelector.fromOrderedList(
                    listOf(targetQuality, Quality.HD, Quality.SD)
                )
                val recorder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                    .build()
                val captureBuilder = VideoCapture.Builder(recorder)
                    .setTargetRotation(initialRotation)
                Camera2Interop.Extender(captureBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                val capture = captureBuilder.build()
                videoCapture = capture

                // Battery Breakthrough: Only bind continuous ImageAnalysis YUV stream when the user
                // explicitly enables optional Live Road Motion Triggers (default OFF -> 0 mW overhead!)
                val shouldBindAnalysis = settings.visualMotionAutoCapture &&
                    (!BuildConfig.INTERNAL_TESTING || (!isThermalAiShedActive && !analysisStreamUnavailable))
                currentVisualAiBound = shouldBindAnalysis
                val imageAnalysis = if (shouldBindAnalysis) {
                    val resolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(640, 360),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()
                    ImageAnalysis.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .setTargetRotation(initialRotation)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build().also { ia ->
                            motionAnalyzer?.let { analyzer ->
                                analyzer.reset()
                                analyzer.isEnabled = true
                                ia.setAnalyzer(analysisExecutor, analyzer)
                            }
                        }
                } else {
                    motionAnalyzer?.isEnabled = false
                    null
                }
                imageAnalysisUseCase = imageAnalysis

                provider.unbindAll()

                val bindPreviewNow = DashcamController.isAppInForeground &&
                    !isScreenOff &&
                    !DashcamController.state.value.isEcoModeScreenOff

                val useCases = buildList {
                    if (bindPreviewNow) add(preview)
                    add(capture)
                    if (imageAnalysis != null) add(imageAnalysis)
                }.toTypedArray()

                val camera = runCatching {
                    isPreviewBound = bindPreviewNow
                    provider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        *useCases
                    )
                }.getOrElse {
                    // Fallback without ImageAnalysis if camera HAL hits stream limit
                    isPreviewBound = bindPreviewNow
                    currentVisualAiBound = false
                    provider.unbindAll()
                    val fallback = if (bindPreviewNow) {
                        provider.bindToLifecycle(
                            this,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            capture
                        )
                    } else {
                        provider.bindToLifecycle(
                            this,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            capture
                        )
                    }
                    if (BuildConfig.INTERNAL_TESTING && shouldBindAnalysis) {
                        analysisStreamUnavailable = true
                        imageAnalysisUseCase?.clearAnalyzer()
                        imageAnalysisUseCase = null
                        motionAnalyzer?.isEnabled = false
                        Log.w("RoadWatch", "Camera analysis stream unavailable; retaining video-only binding.")
                    }
                    fallback
                }
                boundCamera = camera
                isCameraHardwareBound = true

                val zoomState = camera.cameraInfo.zoomState.value
                val minZ = zoomState?.minZoomRatio ?: 1.0f
                val maxZ = zoomState?.maxZoomRatio ?: 4.0f
                val cruisingZoom = if (settings.wideAngleDefault) {
                    minZ.coerceAtLeast(0.5f)
                } else {
                    1.0f.coerceIn(minZ, maxZ)
                }
                DashcamController.updateState {
                    it.copy(
                        minZoomRatio = minZ,
                        maxZoomRatio = maxZ,
                        currentZoomRatio = cruisingZoom,
                        activeTargetFps = fpsUpper
                    )
                }
                camera.cameraControl.setZoomRatio(cruisingZoom)

                if (bindPreviewNow) {
                    DashcamController.registerPreviewCallback { surfaceProvider ->
                        if (surfaceProvider == null || isScreenOff || DashcamController.state.value.isEcoModeScreenOff) {
                            detachPreviewWithoutStoppingVideo()
                        } else {
                            reattachPreviewIfNeeded(surfaceProvider)
                        }
                    }
                }

                ensureRollingLoopMatchesDrivingState()
            }.onFailure { err ->
                DashcamController.updateState {
                    it.copy(errorMessage = "Camera startup failed: ${err.localizedMessage}")
                }
            }
        }, executor)
    }

    private fun currentDisplayRotation(): Int = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
        }
    }.getOrDefault(Surface.ROTATION_0)

    /**
     * Keeps CameraX Preview, VideoCapture, and ImageAnalysis locked to the phone's true physical
     * orientation (landscape or portrait). When rotated during normal recording, finishes the
     * current segment cleanly so the next chunk starts immediately in upright native orientation.
     */
    private fun applyTargetRotationToCamera(surfaceRotation: Int, rotateActiveSegment: Boolean) {
        ContextCompat.getMainExecutor(this).execute {
            runCatching {
                previewUseCase?.targetRotation = surfaceRotation
                videoCapture?.targetRotation = surfaceRotation
                imageAnalysisUseCase?.targetRotation = surfaceRotation

                if (rotateActiveSegment &&
                    activeRecording != null &&
                    !DashcamController.state.value.isFlagPending &&
                    !DashcamController.state.value.isPostTriggerCapturing
                ) {
                    // Cleanly rotate to a fresh chunk with the new orientation metadata
                    activeRecording?.stop()
                }
            }
        }
    }

    private fun detachPreviewWithoutStoppingVideo() {
        val provider = cameraProvider ?: return
        val preview = previewUseCase ?: return
        if (!isPreviewBound) return
        ContextCompat.getMainExecutor(this).execute {
            runCatching {
                preview.setSurfaceProvider(null)
                provider.unbind(preview)
                isPreviewBound = false
            }
        }
    }

    private fun reattachPreviewIfNeeded(surfaceProvider: Preview.SurfaceProvider? = null) {
        val provider = cameraProvider ?: return
        val preview = previewUseCase ?: return
        if (isScreenOff || DashcamController.state.value.isEcoModeScreenOff) return

        ContextCompat.getMainExecutor(this).execute {
            runCatching {
                if (!isPreviewBound) {
                    val camera = provider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview
                    )
                    boundCamera = camera
                    isPreviewBound = true
                }
                if (surfaceProvider != null) {
                    preview.setSurfaceProvider(surfaceProvider)
                }
            }
        }
    }

    private fun ensureRollingLoopMatchesDrivingState() {
        if (shouldRecordRollingBufferNow()) {
            if (!isCameraHardwareBound || videoCapture == null) {
                bindCameraAndConfigurePipeline(latestSettings)
                return
            }
            val capture = videoCapture ?: return
            if (rollingLoopJob?.isActive != true) {
                acquireRecordingWakeLock()
                startRollingBufferLoop(capture)
            }
        } else {
            if (rollingLoopJob?.isActive == true && !DashcamController.state.value.isPostTriggerCapturing) {
                stopRollingRecordingGracefully(
                    unbindAfterFinalize = !needsCameraHardwareNow(),
                    triggerEndOfDriveScan = true
                )
            } else if (!needsCameraHardwareNow()) {
                // Power down camera hardware completely whenever we aren't recording or showing live HUD!
                unbindCameraHardwareToSavePower()
            }
        }
    }

    private fun applyCameraZoom(ratio: Float, isAutoZoom: Boolean) {
        val camera = boundCamera ?: return
        val zoomState = camera.cameraInfo.zoomState.value
        val minZ = zoomState?.minZoomRatio ?: DashcamController.state.value.minZoomRatio
        val maxZ = zoomState?.maxZoomRatio ?: DashcamController.state.value.maxZoomRatio
        val clamped = ratio.coerceIn(minZ, maxZ)
        camera.cameraControl.setZoomRatio(clamped)
        DashcamController.updateState {
            it.copy(
                currentZoomRatio = clamped,
                minZoomRatio = minZ,
                maxZoomRatio = maxZ,
                isAutoZoomActive = isAutoZoom
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRollingBufferLoop(capture: VideoCapture<Recorder>) {
        rollingLoopJob?.cancel()
        runCatching { activeRecording?.stop() }
        activeRecording = null

        val mainExecutor = ContextCompat.getMainExecutor(this)

        rollingLoopJob = lifecycleScope.launch {
            while (isActive && shouldRecordRollingBufferNow()) {
                val segmentFile = appContainer.rollingBufferManager.createNextSegmentFile()
                val sidecarFile = TelemetrySidecarStore.sidecarFileFor(segmentFile)
                activeChunkFile = segmentFile
                var finalized = false
                var finalizeError = false
                var segmentStartedElapsedMs = SystemClock.elapsedRealtime()

                // Video-only recording: cabin audio is intentionally NEVER captured (privacy + lower battery/heat)
                val fileOptions = FileOutputOptions.Builder(segmentFile).build()
                val pending = capture.output.prepareRecording(this@DashcamForegroundService, fileOptions)

                val recording = pending.start(mainExecutor) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            if (BuildConfig.INTERNAL_TESTING && activeChunkFile != segmentFile) return@start
                            isEncoderActivelyWriting = true
                            currentChunkStartedAtMs = System.currentTimeMillis()
                            segmentStartedElapsedMs = SystemClock.elapsedRealtime()
                            hadRecordedInThisSession = true
                            if (BuildConfig.INTERNAL_TESTING) {
                                appendRecordingTelemetry(sidecarFile, 0L,
                                    appContainer.telemetryTracker.currentSnapshot(), 0f)
                            }
                        }
                        is VideoRecordEvent.Finalize -> {
                            finalized = true
                            finalizeError = event.hasError()
                            val canPreserveOutput = !finalizeError || (BuildConfig.INTERNAL_TESTING &&
                                event.error in setOf(
                                    VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
                                    VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
                                    VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
                                    VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE
                                ))
                            if (BuildConfig.INTERNAL_TESTING && finalizeError) {
                                Log.w("RoadWatch", "Recording finalized with error ${event.error}; playable output requires review.")
                            }
                            val ownsRecording = !BuildConfig.INTERNAL_TESTING || activeChunkFile == segmentFile
                            if (ownsRecording) {
                                isEncoderActivelyWriting = false
                                activeRecording = null
                            }
                            val interrupted = if (BuildConfig.INTERNAL_TESTING) interruptedCaptures.remove(segmentFile) else null
                            val flagTrigger = interrupted?.trigger ?: if (ownsRecording) pendingFlagTrigger else null
                            if (flagTrigger != null && (interrupted != null || !DashcamController.state.value.isPostTriggerCapturing)) {
                                val telemetry = interrupted?.telemetry ?: pendingFlagTelemetry
                                    ?: appContainer.telemetryTracker.currentSnapshot()
                                val forceImmediate = interrupted?.forceImmediate ?: pendingForceImmediateAnpr
                                val isPriority = interrupted?.priority ?: pendingIsPriorityAccident
                                val eventId = interrupted?.eventId ?: pendingFlagEventId
                                if (interrupted == null) {
                                    pendingFlagTrigger = null
                                    pendingFlagTelemetry = null
                                    pendingForceImmediateAnpr = false
                                    pendingIsPriorityAccident = false
                                }

                                val validFile = if (canPreserveOutput && segmentFile.exists() && segmentFile.length() > 1024L) {
                                    if (BuildConfig.INTERNAL_TESTING) {
                                        holdEventSegment(segmentFile, eventId)
                                    } else segmentFile
                                } else {
                                    null
                                }
                                if (BuildConfig.INTERNAL_TESTING && validFile == null) {
                                    val message = "Flagged recording unavailable or invalid; no unrelated clip was substituted."
                                    Log.e("RoadWatch", message)
                                    DashcamController.updateState {
                                        if (eventId != pendingFlagEventId) it else
                                        it.copy(isFlagPending = false, isPostTriggerCapturing = false,
                                            lastCaptureSummary = message,
                                            activeEmergencyAlert = it.activeEmergencyAlert?.copy(
                                                isProcessingPriority = false, statusText = message))
                                    }
                                    DashcamController.emitEvent(DashcamServiceEvent.AutoCapturedToast(message))
                                } else {
                                    processFlaggedClip(validFile, telemetry, flagTrigger, forceImmediate, isPriority, eventId)
                                }
                            } else if (canPreserveOutput) {
                                val completedFile = if (BuildConfig.INTERNAL_TESTING &&
                                    pendingFlagTrigger != null && DashcamController.state.value.isPostTriggerCapturing
                                ) holdEventSegment(segmentFile, pendingFlagEventId) else segmentFile
                                appContainer.rollingBufferManager.registerCompletedSegment(
                                    segmentFile = completedFile,
                                    maxRingSizeGb = latestSettings.ringBufferSizeGb,
                                    activeFile = if (BuildConfig.INTERNAL_TESTING) activeChunkFile else null
                                )
                                // 1-Frame Stationary Indoor / Covered-Lens Vision Sanity Gate:
                                // If recording passively at 0-5 km/h (outside explicit manual test & cool < 38°C),
                                // check 1 frame so desk/room/pocket never burns battery or disk!
                                val currentSpeed = appContainer.telemetryTracker.telemetry.value.speedKmh
                                if (!DashcamController.isAndroidAutoConnected &&
                                    !BuildConfig.INTERNAL_TESTING &&
                                    !drivingGate.isExplicitUserOverrideActive() &&
                                    !isThermalAiShedActive &&
                                    currentSpeed < 5.0f
                                ) {
                                    runOneFrameIndoorSanityCheck(segmentFile, currentSpeed)
                                }
                                // If plugged into car charger AND phone is cool (< 37.5C), lazily scan old chunks before rollover!
                                if (!BuildConfig.INTERNAL_TESTING && latestSettings.backgroundRingAiEnabled &&
                                    DriveRingScannerWorker.isDeviceCharging(this@DashcamForegroundService) &&
                                    DriveRingScannerWorker.readBatteryTempCelsius(this@DashcamForegroundService) <
                                    DriveRingScannerWorker.MAX_BG_SCAN_TEMP_C
                                ) {
                                    DriveRingScannerWorker.scheduleChargingScanner(this@DashcamForegroundService)
                                }
                            }
                        }
                    }
                }
                activeRecording = recording

                val totalSeconds = (RollingBufferManager.SEGMENT_DURATION_MS / 1000L).toInt()
                for (sec in 1..totalSeconds) {
                    if (BuildConfig.INTERNAL_TESTING) delay(1_000L)
                    if (finalized || !isActive) break
                    val snap = appContainer.telemetryTracker.currentSnapshot()
                    val peakG = sensorMonitor?.consumePeakGForce() ?: 0f
                    appendRecordingTelemetry(sidecarFile, if (BuildConfig.INTERNAL_TESTING) {
                        (SystemClock.elapsedRealtime() - segmentStartedElapsedMs).coerceAtLeast(0L)
                    } else sec * 1_000L, snap, peakG)
                    val bytesNow = runCatching { segmentFile.length() }.getOrDefault(0L)
                    val completedCount = appContainer.rollingBufferManager.countCompletedSegments(segmentFile)
                    DashcamController.updateState {
                        it.copy(
                            isRecordingBuffer = true,
                            bufferElapsedSec = sec,
                            activeChunkBytes = bytesNow,
                            activeChunkFilePath = segmentFile.absolutePath,
                            rawSegmentCount = completedCount + 1,
                            isCameraBlockedByOs = false
                        )
                    }
                    if (!BuildConfig.INTERNAL_TESTING) delay(1_000L)
                }

                if (!finalized) {
                    recording.stop()
                    var waited = 0
                    while (!finalized && waited < 30 && isActive) {
                        delay(100L)
                        waited++
                    }
                }
                if (!BuildConfig.INTERNAL_TESTING || activeChunkFile == segmentFile) activeChunkFile = null

                if (finalizeError && isActive) {
                    delay(350L)
                }

                if (pendingThermalPipelineRebind && isActive && !isThermalCameraPaused &&
                    (!BuildConfig.INTERNAL_TESTING || !DashcamController.state.value.isPostTriggerCapturing)
                ) {
                    pendingThermalPipelineRebind = false
                    if (needsCameraHardwareNow()) {
                        bindCameraAndConfigurePipeline(latestSettings)
                    }
                    break
                }
            }
            DashcamController.updateState {
                it.copy(
                    isRecordingBuffer = false,
                    bufferElapsedSec = 0,
                    activeChunkBytes = 0L,
                    activeChunkFilePath = ""
                )
            }
        }
    }

    /**
     * Runs a single-frame EfficientDet-Lite2 + luminance check on a completed stationary segment.
     * If an indoor room (couch/TV/laptop/desk) or covered lens/pocket is detected at < 5 km/h,
     * automatically pauses passive recording (0 mW camera ISP) until real vehicle movement resumes.
     */
    private fun holdEventSegment(segment: File, eventId: String): File {
        try {
            InternalEventRetention.hold(segment, eventId, System.currentTimeMillis())
        } catch (error: java.io.IOException) {
            Log.e("RoadWatch", "Temporary raw protection failed; attempting immediate Vault save.", error)
            DashcamController.emitEvent(DashcamServiceEvent.AutoCapturedToast(
                "Temporary raw protection unavailable; check the saved clip."
            ))
        }
        return segment
    }

    private fun appendRecordingTelemetry(
        sidecarFile: File,
        offsetMs: Long,
        snap: TelemetrySnapshot,
        peakG: Float
    ) {
        TelemetrySidecarStore.appendSample(
            sidecarFile,
            TelemetrySidecarStore.TelemetrySample(
                offsetMs = offsetMs, epochMs = snap.timestampMillis,
                lat = snap.latitude, lng = snap.longitude, speedKmh = snap.speedKmh,
                bearing = snap.bearingDegrees, hasBearing = snap.hasBearing,
                roadSide = if (BuildConfig.INTERNAL_TESTING) "Unverified road-side reference" else snap.roadSideReference,
                gForce = peakG,
                hasSpeed = BuildConfig.INTERNAL_TESTING && snap.hasSpeed,
                speedAgeMillis = if (BuildConfig.INTERNAL_TESTING) snap.speedAgeMillis else null,
                speedAccuracyMetersPerSecond = if (BuildConfig.INTERNAL_TESTING) snap.speedAccuracyMetersPerSecond else null,
                locationAccuracyMeters = if (BuildConfig.INTERNAL_TESTING) snap.locationAccuracyMeters else null,
                lastFixTimestampMillis = if (BuildConfig.INTERNAL_TESTING) snap.lastFixTimestampMillis else 0L,
                hasLocationFix = BuildConfig.INTERNAL_TESTING && snap.hasLocationFix,
                isEstimatedOffline = BuildConfig.INTERNAL_TESTING && snap.isEstimatedOffline,
                fixProvider = if (BuildConfig.INTERNAL_TESTING) snap.fixProvider else null
            )
        )
    }

    private fun runOneFrameIndoorSanityCheck(segmentFile: File, speedKmh: Float) {
        if (!segmentFile.exists() || segmentFile.length() < 8 * 1024L) return
        val appCtx = applicationContext
        appContainer.ioScope.launch(Dispatchers.Default) {
            val retriever = MediaMetadataRetriever()
            var detector: OnDeviceTrafficObjectDetector? = null
            var frame: Bitmap? = null
            try {
                retriever.setDataSource(segmentFile.absolutePath)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.coerceAtLeast(1_000L) ?: 1_000L
                frame = retriever.getFrameAtTime(
                    (durationMs / 2L) * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: return@launch

                val (meanLuma, stdLuma) = RoadSceneClassifier.computeLumaStats(frame)
                detector = OnDeviceTrafficObjectDetector(appCtx)
                val objects = detector.detect(frame)
                val evaluation = RoadSceneClassifier.evaluateScene(
                    objects = objects,
                    speedKmh = speedKmh,
                    meanLuma = meanLuma,
                    lumaStdDev = stdLuma
                )
                if (evaluation.shouldPauseStationaryRecording &&
                    !drivingGate.isExplicitUserOverrideActive() &&
                    appContainer.telemetryTracker.telemetry.value.speedKmh < 5.0f
                ) {
                    isIndoorScenePaused = true
                    withContext(Dispatchers.Main) {
                        DashcamController.updateState {
                            it.copy(lastCaptureSummary = "Paused — ${evaluation.reason}")
                        }
                        stopRollingRecordingGracefully(
                            unbindAfterFinalize = true,
                            triggerEndOfDriveScan = false
                        )
                    }
                }
            } catch (_: Throwable) {
                // Best-effort sanity check; never crash recording pipeline
            } finally {
                frame?.recycle()
                runCatching { detector?.close() }
                runCatching { retriever.release() }
            }
        }
    }

    private fun captureRoadSnapshotNow(onCaptured: ((String) -> Unit)? = null) {
        val outFile = File(cacheDir, "road_snapshot_${System.currentTimeMillis()}.jpg")
        val analyzer = motionAnalyzer
        if (currentVisualAiBound && analyzer != null) {
            analyzer.requestRoadSnapshot(outFile) { saved ->
                publishRoadSnapshot(saved, onCaptured)
            }
            return
        }

        // Zero-idle-power snapshot path: extract 1 crisp frame from the most recent completed MP4 chunk
        // without running a continuous 30 FPS ImageAnalysis pipeline!
        lifecycleScope.launch(Dispatchers.IO) {
            val latestMp4 = appContainer.rollingBufferManager.bufferDir
                .listFiles { f -> f.isFile && f.extension.equals("mp4", true) && f.length() > 8 * 1024L }
                .orEmpty()
                .filter { activeChunkFile == null || it.absolutePath != activeChunkFile?.absolutePath }
                .maxByOrNull { it.lastModified() }

            val extracted = if (latestMp4 != null) {
                extractLastFrameJpeg(latestMp4, outFile)
            } else {
                null
            }
            withContext(Dispatchers.Main) {
                publishRoadSnapshot(extracted, onCaptured)
            }
        }
    }

    private fun extractLastFrameJpeg(mp4File: File, outputFile: File): File? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(mp4File.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(1_000L) ?: 1_000L
            val frame = retriever.getFrameAtTime(
                (durationMs - 500L).coerceAtLeast(0L) * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: return null
            val targetW = 480
            val scaled = if (frame.width > targetW) {
                val targetH = ((frame.height.toFloat() / frame.width.toFloat()) * targetW).toInt().coerceAtLeast(160)
                Bitmap.createScaledBitmap(frame, targetW, targetH, true).also {
                    if (it !== frame) frame.recycle()
                }
            } else {
                frame
            }
            FileOutputStream(outputFile).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            scaled.recycle()
            outputFile
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun publishRoadSnapshot(saved: File?, onCaptured: ((String) -> Unit)?) {
        if (saved != null && saved.exists()) {
            cacheDir.listFiles { f ->
                f.isFile && f.name.startsWith("road_snapshot_") && f.name != saved.name
            }?.forEach { runCatching { it.delete() } }

            val path = saved.absolutePath
            DashcamController.updateState { state ->
                state.copy(
                    latestRoadSnapshotPath = path,
                    latestRoadSnapshotTimestampMs = System.currentTimeMillis(),
                    activeEmergencyAlert = state.activeEmergencyAlert?.let { alert ->
                        if (alert.snapshotPath.isBlank()) alert.copy(snapshotPath = path) else alert
                    }
                )
            }
            onCaptured?.invoke(path)
        } else {
            onCaptured?.invoke("")
        }
    }

    private fun handlePriorityAccidentRequest(
        triggerSource: TriggerSource,
        isSevereCrashCountdown: Boolean,
        detailNote: String? = null
    ) {
        // Priority Accident always preempts any normal violation flag & overrides Safe Zones!
        if (!BuildConfig.INTERNAL_TESTING) {
            activeChunkFile?.let { appContainer.rollingBufferManager.pinChunk(it) }
        }
        drivingGate.setExplicitUserOverride(true)
        ensureRollingLoopMatchesDrivingState()

        val rawTelemetry = appContainer.telemetryTracker.currentSnapshot()
        val helpline = latestSettings.emergencyHelpline.ifBlank { AppSettings.DEFAULT_EMERGENCY_HELPLINE }
        val countdownStart = if (isSevereCrashCountdown) {
            SevereCrashEvaluator.CRASH_COUNTDOWN_SECONDS
        } else {
            0
        }

        // 1. Immediately publish ActiveEmergencyAlert so Android Auto & Phone show Emergency UI right away
        DashcamController.updateState {
            it.copy(
                activeEmergencyAlert = ActiveEmergencyAlert(
                    triggerSource = triggerSource,
                    isSevereCrashCountdown = isSevereCrashCountdown,
                    countdownSecondsRemaining = countdownStart,
                    autoDialEnabled = latestSettings.autoDialOnSevereCrash,
                    primaryHelpline = helpline,
                    emergencyContactNumber = latestSettings.emergencyContactNumber,
                    address = rawTelemetry.address,
                    latitude = rawTelemetry.latitude,
                    longitude = rawTelemetry.longitude,
                    roadSideReference = rawTelemetry.roadSideReference,
                    snapshotPath = it.latestRoadSnapshotPath,
                    isProcessingPriority = true,
                    statusText = "Protected clip (30s pre + 15s post) capturing & processing first..."
                )
            )
        }

        // 2. Capture instant street view snapshot (works even when screen is pitch black!)
        captureRoadSnapshotNow()

        // 3. Resolve exact highway/locality name and speak aloud over Car Bluetooth / speaker
        lifecycleScope.launch {
            val resolved = appContainer.telemetryTracker.resolveAddressNow(rawTelemetry)
            DashcamController.updateState { st ->
                st.copy(
                    activeEmergencyAlert = st.activeEmergencyAlert?.copy(
                        address = resolved.address,
                        latitude = resolved.latitude,
                        longitude = resolved.longitude,
                        roadSideReference = resolved.roadSideReference
                    )
                )
            }
            val speech = EmergencyVoiceAssistant.formatHighwayLocationSpeech(
                telemetry = resolved,
                helpline = helpline,
                isSevereCrashCountdown = isSevereCrashCountdown
            )
            EmergencyVoiceAssistant.speak(this@DashcamForegroundService, speech)

            if (isSevereCrashCountdown) {
                postEmergencyCarHeadsUpNotification(
                    title = "CRASH DETECTED • Call $helpline",
                    subtitle = resolved.address.ifBlank {
                        String.format(Locale.US, "%.4f, %.4f", resolved.latitude, resolved.longitude)
                    }
                )
            }
        }

        // 4. For own-vehicle severe crashes (>= 3.0g), start cancellable 15s countdown
        if (isSevereCrashCountdown) {
            crashCountdownJob?.cancel()
            crashCountdownJob = lifecycleScope.launch {
                for (sec in countdownStart downTo 1) {
                    DashcamController.updateState { st ->
                        st.copy(
                            activeEmergencyAlert = st.activeEmergencyAlert?.copy(
                                isSevereCrashCountdown = true,
                                countdownSecondsRemaining = sec
                            )
                        )
                    }
                    delay(1_000L)
                }
                DashcamController.updateState { st ->
                    st.copy(
                        activeEmergencyAlert = st.activeEmergencyAlert?.copy(
                            isSevereCrashCountdown = false,
                            countdownSecondsRemaining = 0,
                            statusText = if (latestSettings.autoDialOnSevereCrash) {
                                "Dialing $helpline emergency helpline..."
                            } else {
                                "Tap Call $helpline to alert ambulance"
                            }
                        )
                    )
                }
                if (latestSettings.autoDialOnSevereCrash) {
                    EmergencyVoiceAssistant.placeEmergencyCall(
                        context = this@DashcamForegroundService,
                        phoneNumber = helpline,
                        allowDirectCall = true
                    )
                }
            }
        }

        // 5. Lock 30s pre + 15s post and jump directly to front of immediate priority processing!
        postTriggerJob?.cancel()
        pendingFlagTrigger = triggerSource
        if (BuildConfig.INTERNAL_TESTING) pendingFlagEventId = java.util.UUID.randomUUID().toString()
        pendingFlagTelemetry = rawTelemetry
        pendingForceImmediateAnpr = true
        pendingIsPriorityAccident = true

        val note = if (detailNote != null) " ($detailNote)" else ""
        DashcamController.updateState {
            it.copy(
                isFlagPending = true,
                isPostTriggerCapturing = true,
                lastCaptureSummary = "PRIORITY ACCIDENT$note — Recording +15s & processing first..."
            )
        }

        postTriggerJob = lifecycleScope.launch {
            waitForEncoderStartIfCold()
            delay(POST_ACCIDENT_CAPTURE_MS)
            DashcamController.updateState { it.copy(isPostTriggerCapturing = false) }
            val running = activeRecording
            if (running != null) {
                running.stop()
            } else {
                val telemetry = pendingFlagTelemetry ?: appContainer.telemetryTracker.currentSnapshot()
                pendingFlagTrigger = null
                pendingFlagTelemetry = null
                pendingForceImmediateAnpr = false
                pendingIsPriorityAccident = false
                processFlaggedClip(
                    segmentFile = null,
                    telemetry = telemetry,
                    triggerSource = triggerSource,
                    forceImmediateAnpr = true,
                    isPriorityAccident = true
                )
            }
        }
    }

    private suspend fun waitForEncoderStartIfCold() {
        if (isEncoderActivelyWriting) return
        ensureRollingLoopMatchesDrivingState()
        var waited = 0
        while (!isEncoderActivelyWriting && waited < 45) {
            delay(100L)
            waited++
        }
    }

    private fun handleFlagRequest(
        triggerSource: TriggerSource,
        forceImmediateAnpr: Boolean,
        detailNote: String? = null
    ) {
        val current = DashcamController.state.value
        if (current.isFlagPending || current.isPostTriggerCapturing) return

        if (triggerSource == TriggerSource.MANUAL || triggerSource == TriggerSource.ANDROID_AUTO) {
            drivingGate.setExplicitUserOverride(true)
            ensureRollingLoopMatchesDrivingState()
        }

        pendingFlagTrigger = triggerSource
        if (BuildConfig.INTERNAL_TESTING) pendingFlagEventId = java.util.UUID.randomUUID().toString()
        pendingFlagTelemetry = appContainer.telemetryTracker.currentSnapshot()
        pendingForceImmediateAnpr = forceImmediateAnpr
        pendingIsPriorityAccident = triggerSource.isAccidentPriority

        val note = if (detailNote != null) " ($detailNote)" else ""
        DashcamController.updateState {
            it.copy(
                isFlagPending = true,
                isPostTriggerCapturing = true,
                lastCaptureSummary = "${triggerSource.label}$note — Recording clip..."
            )
        }

        postTriggerJob?.cancel()
        postTriggerJob = lifecycleScope.launch {
            waitForEncoderStartIfCold()

            val hasPreBuffer = appContainer.rollingBufferManager.hasCompletedSegments(activeChunkFile)
            val elapsedInCurrentChunkMs = if (currentChunkStartedAtMs > 0L) {
                (System.currentTimeMillis() - currentChunkStartedAtMs).coerceAtLeast(0L)
            } else {
                0L
            }
            val captureDurationMs = if (!hasPreBuffer && elapsedInCurrentChunkMs < 4_000L) {
                COLD_FLAG_MIN_CAPTURE_MS
            } else {
                POST_TRIGGER_CAPTURE_MS
            }

            // Steady unzoomed wide capture: live camera zoom is intentionally disabled so
            // autofocus never hunts, empty roads are never zoomed, and peripheral lanes stay intact.
            // Smart 2.5x vehicle/plate zoom runs strictly during post-processing in IncidentProcessor.
            delay(captureDurationMs)

            DashcamController.updateState { it.copy(isPostTriggerCapturing = false) }

            val running = activeRecording
            if (running != null) {
                running.stop()
            } else {
                val telemetry = pendingFlagTelemetry ?: appContainer.telemetryTracker.currentSnapshot()
                pendingFlagTrigger = null
                pendingFlagTelemetry = null
                pendingForceImmediateAnpr = false
                pendingIsPriorityAccident = false
                processFlaggedClip(
                    segmentFile = null,
                    telemetry = telemetry,
                    triggerSource = triggerSource,
                    forceImmediateAnpr = forceImmediateAnpr,
                    isPriorityAccident = triggerSource.isAccidentPriority
                )
            }
        }
    }

    private fun processFlaggedClip(
        segmentFile: File?,
        telemetry: TelemetrySnapshot,
        triggerSource: TriggerSource,
        forceImmediateAnpr: Boolean,
        isPriorityAccident: Boolean = triggerSource.isAccidentPriority,
        eventId: String = pendingFlagEventId
    ) {
        // Use Application-level non-cancellable ioScope so unplugging Android Auto or stopping
        // DashcamForegroundService right after flagging NEVER cancels an in-flight save!
        val appCtx = applicationContext
        appContainer.ioScope.launch {
            val settings = appContainer.settingsRepository.settingsFlow.first()
            // Foreground phone Manual Flags & Priority Accidents ALWAYS analyze immediately and open Review!
            // Android Auto & background G-sensor triggers save MP4 immediately to Photos + Vault and analyze silently.
            val isForegroundPhoneManual = triggerSource == TriggerSource.MANUAL && DashcamController.isAppInForeground
            val shouldDeferAnpr = BuildConfig.INTERNAL_TESTING || (!isPriorityAccident &&
                !isForegroundPhoneManual &&
                settings.deferredAnprWhileDriving &&
                !forceImmediateAnpr)
            val targetDurationMs = if (isPriorityAccident) 45_000L else 35_000L

            runCatching {
                var preservedSources = emptyList<File>()
                val lockedClip = appContainer.rollingBufferManager.lockIncidentSegments(
                    justFinishedSegment = segmentFile,
                    targetDurationMs = targetDurationMs,
                    onPreservedSources = { preservedSources = it }
                ) ?: throw IllegalStateException("Camera warming up — tap Flag again in 2 seconds.")

                if (shouldDeferAnpr) {
                    val savedId = appContainer.incidentProcessor.saveDeferredIncident(
                        videoFile = lockedClip,
                        telemetry = telemetry,
                        triggerSource = triggerSource,
                        isPriorityAccident = BuildConfig.INTERNAL_TESTING && isPriorityAccident,
                        isProtected = BuildConfig.INTERNAL_TESTING && isPriorityAccident
                    )
                    if (BuildConfig.INTERNAL_TESTING) {
                        for (source in preservedSources) {
                            try {
                                InternalEventRetention.release(source, eventId, System.currentTimeMillis())
                            } catch (error: java.io.IOException) {
                                Log.w("RoadWatch", "Clip saved; temporary event hold cleanup failed and will expire.", error)
                            }
                        }
                    }
                    val retentionText = if (settings.retentionDays > 0) {
                        "auto-deletes in ${settings.retentionDays}d"
                    } else {
                        "kept in Photos"
                    }
                    val summary = if (BuildConfig.INTERNAL_TESTING) {
                        "Internal: ${triggerSource.label} saved; review when parked and cool"
                    } else "✓ ${triggerSource.label} saved to Photos & Vault ($retentionText)"
                    DashcamController.updateState {
                        if (BuildConfig.INTERNAL_TESTING && eventId != pendingFlagEventId) it else it.copy(
                            isFlagPending = false,
                            isPostTriggerCapturing = false,
                            lastCaptureSummary = summary,
                            activeEmergencyAlert = if (BuildConfig.INTERNAL_TESTING && isPriorityAccident) {
                                it.activeEmergencyAlert?.copy(
                                    isProcessingPriority = false, incidentId = savedId,
                                    statusText = "Protected clip saved; analysis deferred to protect battery"
                                )
                            } else it.activeEmergencyAlert
                        )
                    }
                    DashcamController.emitEvent(DashcamServiceEvent.AutoCapturedToast(summary))
                    postCaptureNotification(summary, savedId)

                    // Kick off lightweight background plate + lane-cutting extraction right away ONLY when phone is cool (< 38.0°C)
                    // so battery stays protected in Indian daytime heat!
                    if (!BuildConfig.INTERNAL_TESTING &&
                        DriveRingScannerWorker.readBatteryTempCelsius(appCtx) < ThermalShieldPolicy.AI_SHED_ENTER_C
                    ) {
                        appContainer.ioScope.launch {
                            runCatching {
                                appContainer.incidentProcessor.analyzePendingIncident(savedId)
                            }
                        }
                    }
                } else {
                    DashcamController.updateState {
                        it.copy(
                            isFlagPending = false,
                            isPostTriggerCapturing = false,
                            isProcessing = true,
                            processingProgress = ProcessingProgress(
                                0,
                                1,
                                if (isPriorityAccident) {
                                    "Priority Accident: Extracting location, scene & plates first..."
                                } else {
                                    "Analyzing plates, faces & violation..."
                                }
                            )
                        )
                    }
                    val result = appContainer.incidentProcessor.processVideoIncident(
                        videoFile = lockedClip,
                        telemetry = telemetry,
                        triggerSource = triggerSource,
                        isPriorityAccident = isPriorityAccident,
                        isProtected = isPriorityAccident,
                        onProgress = { progress ->
                            DashcamController.updateState { it.copy(processingProgress = progress) }
                        }
                    )
                    val summary = if (isPriorityAccident) {
                        val plateNote = if (result.plateDetected) " • ${result.detectedPlate}" else ""
                        "★ Priority Accident Protected$plateNote"
                    } else {
                        "✓ Captured: ${result.detectedPlate}"
                    }
                    DashcamController.updateState { st ->
                        st.copy(
                            isProcessing = false,
                            processingProgress = null,
                            lastCaptureSummary = summary,
                            activeEmergencyAlert = if (isPriorityAccident) {
                                st.activeEmergencyAlert?.copy(
                                    isProcessingPriority = false,
                                    incidentId = result.incidentId,
                                    detectedPlate = if (result.plateDetected) result.detectedPlate else "",
                                    snapshotPath = result.compositeImagePath.ifBlank { st.activeEmergencyAlert.snapshotPath },
                                    statusText = if (result.plateDetected) {
                                        "★ Protected • Plate: ${result.detectedPlate} • Ready"
                                    } else {
                                        "★ Protected Clip Ready (Exempt from 7-day delete)"
                                    }
                                )
                            } else {
                                st.activeEmergencyAlert
                            }
                        )
                    }
                    if (!isPriorityAccident) {
                        DashcamController.emitEvent(DashcamServiceEvent.OpenReview(result.incidentId))
                    } else {
                        postCaptureNotification(summary, result.incidentId)
                    }
                }
            }.onFailure { err ->
                val errMsg = err.localizedMessage ?: "Failed to save incident clip."
                DashcamController.updateState { st ->
                    if (BuildConfig.INTERNAL_TESTING && eventId != pendingFlagEventId) st else st.copy(
                        isFlagPending = false,
                        isPostTriggerCapturing = false,
                        isProcessing = false,
                        processingProgress = null,
                        lastCaptureSummary = errMsg,
                        activeEmergencyAlert = if (isPriorityAccident) {
                            st.activeEmergencyAlert?.copy(
                                isProcessingPriority = false,
                                statusText = "Location locked • ${err.localizedMessage ?: "Clip still warming up"}"
                            )
                        } else {
                            st.activeEmergencyAlert
                        },
                        errorMessage = errMsg
                    )
                }
                DashcamController.emitEvent(DashcamServiceEvent.AutoCapturedToast(errMsg))
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireRecordingWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RoadWatch::DashcamLock").apply {
            setReferenceCounted(false)
            acquire(10 * 60 * 60 * 1000L) // Supports 8+ hour highway drives safely
        }
    }

    private fun releaseRecordingWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun ensureForeground(): Boolean {
        val notification = buildOngoingNotification()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                var types = 0
                if (hasPermission(Manifest.permission.CAMERA)) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
                if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
                    hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                ) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
                if (types == 0) {
                    handleForegroundStartBlocked("Open RoadWatch on phone to grant camera & location")
                    return false
                }
                startForeground(NOTIFICATION_ID, notification, types)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: Throwable) {
            // Android 14-16 (targetSdk 36) throws SecurityException / ForegroundServiceStartNotAllowedException
            // when a camera FGS is started from background while MainActivity is closed.
            handleForegroundStartBlocked("Open RoadWatch on phone once to arm camera")
            false
        }
    }

    private fun handleForegroundStartBlocked(message: String) {
        DashcamController.updateState {
            it.copy(
                isServiceRunning = false,
                isRecordingBuffer = false,
                activeChunkBytes = 0L,
                activeChunkFilePath = "",
                isCameraBlockedByOs = true,
                lastCaptureSummary = message
            )
        }
        runCatching {
            val openIntent = PendingIntent.getActivity(
                this,
                NOTIFICATION_ID + 10,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val prompt = NotificationCompat.Builder(this, EMERGENCY_CHANNEL_ID)
                .setContentTitle("Tap Once to Arm RoadWatch Camera")
                .setContentText("Android paused background camera — tap to start recording for Android Auto.")
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .build()
            nm.notify(CAPTURE_ALERT_NOTIFICATION_ID, prompt)
        }
        stopSelf()
    }

    private fun updateOngoingNotification() {
        if (!DashcamController.state.value.isServiceRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildOngoingNotification())
    }

    private fun buildOngoingNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val flagIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DashcamForegroundService::class.java).apply {
                action = ACTION_FLAG_INCIDENT
                putExtra(EXTRA_TRIGGER_SOURCE, TriggerSource.MANUAL.name)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, DashcamForegroundService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val state = DashcamController.state.value
        val subtitle = if (state.isRecordingBuffer) {
            val mb = state.activeChunkBytes / (1024f * 1024f)
            String.format(
                Locale.US,
                "● REC %.1f MB live (%d clips) • %s",
                mb,
                state.rawSegmentCount,
                state.drivingContextLabel
            )
        } else if (state.isCameraBlockedByOs) {
            "Camera locked by Android — tap to arm RoadWatch"
        } else {
            "${state.drivingContextLabel} • ${state.rawSegmentCount} saved raw clips"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RoadWatch Dashcam")
            .setContentText(subtitle)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Flag Clip", flagIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun postCaptureNotification(summary: String, incidentId: Long) {
        val openActivityIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_INCIDENT_ID, incidentId)
        }
        val openIntent = PendingIntent.getActivity(
            applicationContext,
            (2000 + (incidentId % 500L)).toInt(),
            openActivityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notifId = (2000 + (incidentId % 500L)).toInt()
        val phoneBuilder = NotificationCompat.Builder(applicationContext, SAVED_EVIDENCE_CHANNEL_ID)
            .setContentTitle("RoadWatch Saved Video & Photo")
            .setContentText("$summary • Tap to watch")
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setAutoCancel(true)
            .setContentIntent(openIntent)

        // ALWAYS post to the Phone notification shade so tapping opens the exact saved clip directly!
        runCatching {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(notifId, phoneBuilder.build())
        }

        // Additionally send a non-intrusive CarAppExtender alert to Android Auto when projected
        if (DashcamController.isAndroidAutoConnected) {
            val carBuilder = NotificationCompat.Builder(applicationContext, SAVED_EVIDENCE_CHANNEL_ID)
                .setContentTitle("RoadWatch Saved Video")
                .setContentText(summary)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .extend(
                    CarAppExtender.Builder()
                        .setContentTitle("RoadWatch Saved Video")
                        .setContentText(summary)
                        .setImportance(NotificationManager.IMPORTANCE_HIGH)
                        .build()
                )
            runCatching {
                CarNotificationManager.from(applicationContext).notify(notifId, carBuilder)
            }
        }
    }

    private fun postEmergencyCarHeadsUpNotification(title: String, subtitle: String) {
        val openIntent = PendingIntent.getActivity(
            this,
            EMERGENCY_CAR_NOTIFICATION_ID,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, EMERGENCY_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .extend(
                CarAppExtender.Builder()
                    .setContentTitle(title)
                    .setContentText(subtitle)
                    .setImportance(NotificationManager.IMPORTANCE_HIGH)
                    .build()
            )
        runCatching {
            CarNotificationManager.from(this).notify(EMERGENCY_CAR_NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "RoadWatch Dashcam Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps RoadWatch continuous ring buffer & 1 Hz telemetry active with screen off."
        }
        val savedEvidenceChannel = NotificationChannel(
            SAVED_EVIDENCE_CHANNEL_ID,
            "RoadWatch Saved Clips & Evidence",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Confirmations when flagged videos & violation evidence are saved."
        }
        val emergencyChannel = NotificationChannel(
            EMERGENCY_CHANNEL_ID,
            "RoadWatch Crash & Emergency Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Heads-up crash & highway ambulance alerts for phone and Android Auto."
        }
        nm.createNotificationChannel(channel)
        nm.createNotificationChannel(savedEvidenceChannel)
        nm.createNotificationChannel(emergencyChannel)
    }

    /**
     * Gracefully finalizes any in-progress <2-min MP4 chunk before canceling the loop or
     * unbinding CameraX so short drives & functional road tests never lose their tail video,
     * then automatically schedules an End-of-Drive micro-scan.
     */
    private fun stopRollingRecordingGracefully(
        unbindAfterFinalize: Boolean,
        triggerEndOfDriveScan: Boolean
    ) {
        val wasRecording = isEncoderActivelyWriting || activeRecording != null || hadRecordedInThisSession
        runCatching { activeRecording?.stop() }
        lifecycleScope.launch {
            var waited = 0
            while (isEncoderActivelyWriting && waited < 8) {
                delay(100L)
                waited++
            }
            rollingLoopJob?.cancel()
            rollingLoopJob = null
            activeRecording = null
            activeChunkFile = null
            isEncoderActivelyWriting = false
            releaseRecordingWakeLock()
            DashcamController.updateState {
                it.copy(isRecordingBuffer = false, bufferElapsedSec = 0)
            }
            if (triggerEndOfDriveScan && wasRecording && latestSettings.backgroundRingAiEnabled) {
                hadRecordedInThisSession = false
                DriveRingScannerWorker.enqueueEndOfDriveScan(this@DashcamForegroundService)
            }
            if (unbindAfterFinalize && !needsCameraHardwareNow()) {
                unbindCameraHardwareToSavePower()
            }
        }
    }

    private fun stopEverythingGracefullyAndSelf() {
        val needsFinalize = isEncoderActivelyWriting || activeRecording != null
        val shouldScan = hadRecordedInThisSession && latestSettings.backgroundRingAiEnabled
        if (!needsFinalize) {
            if (shouldScan) {
                hadRecordedInThisSession = false
                DriveRingScannerWorker.enqueueEndOfDriveScan(this)
            }
            stopEverythingAndSelf()
            return
        }
        runCatching { activeRecording?.stop() }
        lifecycleScope.launch {
            var waited = 0
            while (isEncoderActivelyWriting && waited < 8) {
                delay(100L)
                waited++
            }
            if (shouldScan) {
                hadRecordedInThisSession = false
                DriveRingScannerWorker.enqueueEndOfDriveScan(this@DashcamForegroundService)
            }
            stopEverythingAndSelf()
        }
    }

    private fun stopEverythingAndSelf() {
        housekeepingJob?.cancel()
        postTriggerJob?.cancel()
        crashCountdownJob?.cancel()
        rollingLoopJob?.cancel()
        rollingLoopJob = null
        runCatching { activeRecording?.stop() }
        activeRecording = null
        activeChunkFile = null
        drivingGate.reset()
        sensorMonitor?.stop()
        motionAnalyzer?.isEnabled = false
        appContainer.telemetryTracker.stopLocationUpdates()
        runCatching { cameraProvider?.unbindAll() }
        boundCamera = null
        isPreviewBound = false
        isCameraHardwareBound = false
        isThermalCameraPaused = false
        thermalShieldPolicy.reset()
        releaseRecordingWakeLock()
        DashcamController.registerPreviewCallback(null)
        DashcamController.registerZoomCallback(null)
        DashcamController.registerRotationCallback(null)
        DashcamController.registerSnapshotCallback(null)
        DashcamController.registerCancelCountdownCallback(null)
        DashcamController.registerAppForegroundCallback(null)
        orientationListener?.disable()
        DashcamController.updateState { DashcamServiceState(isServiceRunning = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(systemEventsReceiver) }
        orientationListener?.disable()
        orientationListener = null
        housekeepingJob?.cancel()
        postTriggerJob?.cancel()
        crashCountdownJob?.cancel()
        rollingLoopJob?.cancel()
        runCatching { activeRecording?.stop() }
        sensorMonitor?.stop()
        motionAnalyzer?.close()
        appContainer.telemetryTracker.stopLocationUpdates()
        runCatching { cameraProvider?.unbindAll() }
        releaseRecordingWakeLock()
        analysisExecutor.shutdownNow()
        DashcamController.registerPreviewCallback(null)
        DashcamController.registerZoomCallback(null)
        DashcamController.registerRotationCallback(null)
        DashcamController.registerSnapshotCallback(null)
        DashcamController.registerCancelCountdownCallback(null)
        DashcamController.registerAppForegroundCallback(null)
        DashcamController.updateState { it.copy(isServiceRunning = false, isRecordingBuffer = false) }
        super.onDestroy()
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
