package com.roadwatch.app.ui.dashcam

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.domain.report.ReportFormatter
import com.roadwatch.app.service.ActiveEmergencyAlert
import com.roadwatch.app.service.ConnectivityHelper
import com.roadwatch.app.service.DashcamController
import com.roadwatch.app.service.DashcamServiceState
import com.roadwatch.app.service.EmergencyVoiceAssistant
import com.roadwatch.app.ui.components.AnimatedThemeToggleButton
import com.roadwatch.app.ui.components.BouncyGlassIconButton
import com.roadwatch.app.ui.components.LiquidGlassSurface
import com.roadwatch.app.ui.components.bouncyPress
import com.roadwatch.app.ui.theme.AlertCrimson
import com.roadwatch.app.ui.theme.InfoCyanDark
import com.roadwatch.app.ui.theme.RoadBlue
import com.roadwatch.app.ui.theme.SignalGreen
import com.roadwatch.app.ui.theme.TextPrimary
import com.roadwatch.app.ui.theme.TextSecondary
import com.roadwatch.app.ui.theme.WarningAmber
import com.roadwatch.app.ui.theme.isRoadWatchDark
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private fun requiredPermissions(): Array<String> = buildList {
    add(Manifest.permission.CAMERA)
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        add(Manifest.permission.ACTIVITY_RECOGNITION)
    }
}.toTypedArray()

@Composable
fun DashcamScreen(
    viewModel: DashcamViewModel,
    volumeDownEvents: SharedFlow<Unit>,
    onNavigateToReview: (Long) -> Unit,
    onNavigateToHistory: (Int) -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val serviceState by viewModel.serviceState.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()

    val isDark = isRoadWatchDark(settings.themeMode)
    val hudAccent = if (isDark) SignalGreen else RoadBlue
    val snackbarHostState = remember { SnackbarHostState() }

    var hasCameraPermission by remember { mutableStateOf(context.hasPermission(Manifest.permission.CAMERA)) }
    var suggestedWifiSsid by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasCameraPermission = grants[Manifest.permission.CAMERA]
            ?: context.hasPermission(Manifest.permission.CAMERA)
        if (hasCameraPermission) {
            viewModel.startDashcamService(context)
        }
    }

    val importVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            viewModel.importAndProcessVideo(uri)
        }
    }

    // Detect connected Wi-Fi for effortless 1-tap Home Wi-Fi Safe Zone onboarding
    LaunchedEffect(settings.homeZone.wifiSsid, hasCameraPermission) {
        suggestedWifiSsid = if (settings.homeZone.wifiSsid.isBlank()) {
            ConnectivityHelper.getCurrentWifiSsid(context)
        } else {
            null
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(requiredPermissions())
        } else {
            viewModel.startDashcamService(context)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is DashcamUiEvent.OpenReview -> onNavigateToReview(event.incidentId)
                is DashcamUiEvent.ShowMessage -> snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    LaunchedEffect(Unit) {
        volumeDownEvents.collect {
            if (hasCameraPermission && !serviceState.isProcessing && !importState.isImporting) {
                viewModel.flagIncident(context, TriggerSource.MANUAL)
            }
        }
    }

    val combinedError = importState.errorMessage ?: serviceState.errorMessage
    LaunchedEffect(combinedError) {
        combinedError?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearErrors()
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    // Auto-Cool Screen-Off after 15 seconds of active driving
    LaunchedEffect(
        settings.autoEcoScreenOffEnabled,
        serviceState.isRecordingBuffer,
        serviceState.isEcoModeScreenOff
    ) {
        if (settings.autoEcoScreenOffEnabled &&
            serviceState.isRecordingBuffer &&
            !serviceState.isEcoModeScreenOff
        ) {
            delay(15_000L)
            viewModel.toggleEcoMode(true)
        }
    }

    // Ultra-low screen brightness while Eco Black Screen is active to keep device cool
    DisposableEffect(serviceState.isEcoModeScreenOff) {
        val window = (context as? Activity)?.window
        if (window != null) {
            val lp = window.attributes
            lp.screenBrightness = if (serviceState.isEcoModeScreenOff) {
                0.01f
            } else {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            window.attributes = lp
        }
        onDispose {
            val w = (context as? Activity)?.window
            if (w != null) {
                val lp = w.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                w.attributes = lp
            }
        }
    }

    // Notify DashcamForegroundService of exact display rotation whenever phone rotates
    // (handles both ROTATION_90 left-landscape and ROTATION_270 right-landscape cleanly!)
    LaunchedEffect(configuration.orientation) {
        val rotation = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                (context as? Activity)?.display?.rotation ?: Surface.ROTATION_0
            } else {
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
            }
        }.getOrDefault(Surface.ROTATION_0)
        DashcamController.onDisplayRotationChanged(rotation)
    }

    DisposableEffect(hasCameraPermission, serviceState.isEcoModeScreenOff, configuration.orientation) {
        if (hasCameraPermission && !serviceState.isEcoModeScreenOff) {
            DashcamController.attachPreviewSurface(previewView.surfaceProvider)
        } else {
            DashcamController.attachPreviewSurface(null)
        }
        onDispose {
            DashcamController.attachPreviewSurface(null)
        }
    }

    val isBusyProcessing = serviceState.isProcessing || importState.isImporting
    val activeProgress = importState.progress ?: serviceState.processingProgress

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (!hasCameraPermission) {
            PermissionGateOverlay(
                onGrantPermissions = { permissionLauncher.launch(requiredPermissions()) },
                onImportVideo = { importVideoLauncher.launch("video/*") },
                onOpenHistory = { onNavigateToHistory(0) },
                onOpenSettings = onNavigateToSettings
            )
        } else if (serviceState.isEcoModeScreenOff) {
            EcoBlackScreenOverlay(
                serviceState = serviceState,
                telemetry = telemetry,
                accentColor = hudAccent,
                onWakeScreen = { viewModel.toggleEcoMode(false) },
                onFlagIncident = { viewModel.flagIncident(context, TriggerSource.MANUAL) },
                onReportAccident = { viewModel.reportPriorityAccident(context) }
            )
        } else {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )

            // Subtle vignette scrims for readability without obscuring the road
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xA6000000), Color.Transparent)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xCC000000))
                        )
                    )
            )

            if (isLandscape) {
                LandscapeHudLayout(
                    telemetry = telemetry,
                    serviceState = serviceState,
                    isDark = isDark,
                    accentColor = hudAccent,
                    qualityShort = settings.videoQuality.shortLabel,
                    suggestedWifiSsid = suggestedWifiSsid,
                    onToggleTheme = { viewModel.toggleThemeQuick(isDark) },
                    onQuickTrustHomeWifi = { viewModel.quickTrustCurrentWifiAsHome(context) },
                    onZoomSelected = { DashcamController.setZoomRatio(it) },
                    onFlagIncident = { viewModel.flagIncident(context, TriggerSource.MANUAL) },
                    onReportAccident = { viewModel.reportPriorityAccident(context) },
                    onToggleEcoScreen = { viewModel.toggleEcoMode(true) },
                    onToggleRecording = {
                        if (serviceState.isRecordingBuffer) viewModel.stopDashcamService(context)
                        else viewModel.startDashcamService(context, manualOverride = true)
                    },
                    onImportVideo = { importVideoLauncher.launch("video/*") },
                    onOpenHistory = { onNavigateToHistory(0) },
                    onOpenRawFootage = { onNavigateToHistory(1) },
                    onOpenSettings = onNavigateToSettings
                )
            } else {
                PortraitHudLayout(
                    telemetry = telemetry,
                    serviceState = serviceState,
                    isDark = isDark,
                    accentColor = hudAccent,
                    qualityShort = settings.videoQuality.shortLabel,
                    suggestedWifiSsid = suggestedWifiSsid,
                    onToggleTheme = { viewModel.toggleThemeQuick(isDark) },
                    onQuickTrustHomeWifi = { viewModel.quickTrustCurrentWifiAsHome(context) },
                    onZoomSelected = { DashcamController.setZoomRatio(it) },
                    onFlagIncident = { viewModel.flagIncident(context, TriggerSource.MANUAL) },
                    onReportAccident = { viewModel.reportPriorityAccident(context) },
                    onToggleEcoScreen = { viewModel.toggleEcoMode(true) },
                    onToggleRecording = {
                        if (serviceState.isRecordingBuffer) viewModel.stopDashcamService(context)
                        else viewModel.startDashcamService(context, manualOverride = true)
                    },
                    onImportVideo = { importVideoLauncher.launch("video/*") },
                    onOpenHistory = { onNavigateToHistory(0) },
                    onOpenRawFootage = { onNavigateToHistory(1) },
                    onOpenSettings = onNavigateToSettings
                )
            }
        }

        serviceState.activeEmergencyAlert?.let { activeAlert ->
            EmergencyAlertOverlay(
                alert = activeAlert,
                onCallPrimary = {
                    DashcamController.cancelEmergencyCountdown()
                    EmergencyVoiceAssistant.placeEmergencyCall(context, activeAlert.primaryHelpline)
                },
                onCallSecondary = {
                    val secondary = if (activeAlert.primaryHelpline == AppSettings.DEFAULT_EMERGENCY_HELPLINE) {
                        AppSettings.SECONDARY_EMERGENCY_HELPLINE
                    } else {
                        AppSettings.DEFAULT_EMERGENCY_HELPLINE
                    }
                    EmergencyVoiceAssistant.placeEmergencyCall(context, secondary)
                },
                onPinInMaps = {
                    EmergencyVoiceAssistant.openCrashPinInMaps(
                        context = context,
                        latitude = activeAlert.latitude,
                        longitude = activeAlert.longitude
                    )
                },
                onOpenIncident = { id ->
                    DashcamController.dismissEmergencyAlert()
                    onNavigateToReview(id)
                },
                onCancelCountdown = { DashcamController.cancelEmergencyCountdown() },
                onDismiss = { DashcamController.dismissEmergencyAlert() }
            )
        }

        if (isBusyProcessing && serviceState.activeEmergencyAlert == null) {
            ProcessingOverlay(
                progress = activeProgress?.let {
                    if (it.totalFrames > 0) it.currentFrame.toFloat() / it.totalFrames.toFloat() else null
                },
                message = activeProgress?.stageMessage ?: "Preparing evidence report..."
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 148.dp, start = 16.dp, end = 16.dp)
        )
    }
}

@Composable
private fun ZoomSelectorPill(
    serviceState: DashcamServiceState,
    accentColor: Color,
    onZoomSelected: (Float) -> Unit
) {
    val wideRatio = serviceState.minZoomRatio.coerceAtLeast(0.5f)
    val presets = buildList {
        if (wideRatio < 0.95f) {
            add(wideRatio to String.format(Locale.US, "%.1fx", wideRatio))
        }
        add(1.0f to "1x")
        if (serviceState.maxZoomRatio >= 2.0f) {
            add(2.0f to "2x")
        }
    }

    LiquidGlassSurface(
        shape = RoundedCornerShape(24.dp),
        accentBorderColor = if (serviceState.isAutoZoomActive) WarningAmber else null
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (serviceState.isAutoZoomActive) {
                Icon(
                    imageVector = Icons.Default.CenterFocusStrong,
                    contentDescription = null,
                    tint = WarningAmber,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = String.format(Locale.US, "AUTO %.1fx", serviceState.currentZoomRatio),
                    color = WarningAmber,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            } else {
                presets.forEach { (ratio, label) ->
                    val selected = abs(serviceState.currentZoomRatio - ratio) < 0.18f
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .bouncyPress(interaction, pressedScale = 0.9f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (selected) accentColor else Color.Transparent)
                            .clickable(interactionSource = interaction, indication = null) {
                                onZoomSelected(ratio)
                            }
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.Black.takeIf { accentColor == SignalGreen } ?: Color.White else Color.White,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EcoBlackScreenOverlay(
    serviceState: DashcamServiceState,
    telemetry: TelemetrySnapshot,
    accentColor: Color,
    onWakeScreen: () -> Unit,
    onFlagIncident: () -> Unit,
    onReportAccident: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(onClick = onWakeScreen)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp)
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.BatterySaver,
                contentDescription = null,
                tint = accentColor.copy(alpha = 0.7f),
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = "COOL SCREEN-OFF MODE",
                color = accentColor.copy(alpha = 0.8f),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            val liveMb = serviceState.activeChunkBytes / (1024f * 1024f)
            Text(
                text = if (serviceState.isRecordingBuffer) {
                    String.format(
                        Locale.US,
                        "● REC %02d:%02d • %.1f MB LIVE • %d clips",
                        serviceState.bufferElapsedSec / 60,
                        serviceState.bufferElapsedSec % 60,
                        liveMb,
                        serviceState.rawSegmentCount
                    )
                } else {
                    "STANDBY • ${serviceState.rawSegmentCount} drive clip(s)"
                },
                color = if (serviceState.isRecordingBuffer) accentColor else WarningAmber,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            Text(
                text = "${if (BuildConfig.INTERNAL_TESTING && !telemetry.hasSpeed) "--" else telemetry.speedKmh.roundToInt().toString()} KM/H • ${if (serviceState.batteryTempC.isFinite()) String.format(Locale.US, "%.0f°C", serviceState.batteryTempC) else "--°C"} • ${serviceState.ringUsedMb} MB / ${serviceState.ringLimitGb} GB",
                color = TextSecondary.copy(alpha = 0.72f),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
            Text(
                text = "${serviceState.drivingContextLabel} • Safe to lock phone",
                color = TextSecondary.copy(alpha = 0.55f),
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Tap anywhere to wake • Volume Down flags incident",
                color = TextSecondary.copy(alpha = 0.45f),
                fontSize = 11.sp
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(0.92f),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val sosInteraction = remember { MutableInteractionSource() }
            Button(
                onClick = onReportAccident,
                interactionSource = sosInteraction,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .bouncyPress(sosInteraction),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlertCrimson.copy(alpha = 0.85f),
                    contentColor = Color.White
                )
            ) {
                Text(
                    text = "SOS ACCIDENT",
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            val flagInteraction = remember { MutableInteractionSource() }
            OutlinedButton(
                onClick = onFlagIncident,
                interactionSource = flagInteraction,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .bouncyPress(flagInteraction),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.6f))
            ) {
                Text(
                    text = "FLAG CLIP",
                    color = accentColor.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun PortraitHudLayout(
    telemetry: TelemetrySnapshot,
    serviceState: DashcamServiceState,
    isDark: Boolean,
    accentColor: Color,
    qualityShort: String,
    suggestedWifiSsid: String?,
    onToggleTheme: () -> Unit,
    onQuickTrustHomeWifi: () -> Unit,
    onZoomSelected: (Float) -> Unit,
    onFlagIncident: () -> Unit,
    onReportAccident: () -> Unit,
    onToggleEcoScreen: () -> Unit,
    onToggleRecording: () -> Unit,
    onImportVideo: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenRawFootage: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LiquidGlassHudCard(
                telemetry = telemetry,
                serviceState = serviceState,
                isDark = isDark,
                accentColor = accentColor,
                qualityShort = qualityShort,
                onToggleTheme = onToggleTheme,
                onOpenHistory = onOpenHistory,
                onOpenSettings = onOpenSettings
            )

            DriveFootageLivePill(
                serviceState = serviceState,
                accent = accentColor,
                onClick = onOpenRawFootage
            )

            serviceState.thermalWarningBanner?.let { thermalWarn ->
                StatusGlassPill(
                    text = thermalWarn,
                    accent = if (serviceState.isThermalCameraPaused) AlertCrimson else WarningAmber
                )
            }

            // Reassuring Safe Zone visual banner OR 1-tap Home Wi-Fi onboarding pill
            if (serviceState.isInSafeZone) {
                SafeZoneBannerPill(
                    text = serviceState.activeSafeZoneReason.ifBlank { "Paused in Safe Zone" },
                    accent = accentColor
                )
            } else if (!suggestedWifiSsid.isNullOrBlank()) {
                QuickTrustWifiPill(
                    ssid = suggestedWifiSsid,
                    accent = accentColor,
                    onClick = onQuickTrustHomeWifi
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ZoomSelectorPill(
                serviceState = serviceState,
                accentColor = accentColor,
                onZoomSelected = onZoomSelected
            )

            serviceState.lastCaptureSummary?.let { summary ->
                StatusGlassPill(
                    text = summary,
                    accent = if (serviceState.isPostTriggerCapturing) WarningAmber else InfoCyanDark
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val sosInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = onReportAccident,
                    interactionSource = sosInteraction,
                    enabled = serviceState.isServiceRunning,
                    modifier = Modifier
                        .weight(0.42f)
                        .height(62.dp)
                        .bouncyPress(sosInteraction, pressedScale = 0.95f),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFD50000),
                        contentColor = Color.White
                    )
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Emergency, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(
                            text = "SOS 108",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 11.sp
                        )
                    }
                }

                val flagInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = onFlagIncident,
                    interactionSource = flagInteraction,
                    enabled = serviceState.isServiceRunning && !serviceState.isFlagPending && !serviceState.isProcessing,
                    modifier = Modifier
                        .weight(1f)
                        .height(62.dp)
                        .bouncyPress(flagInteraction, pressedScale = 0.96f),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlertCrimson,
                        contentColor = Color.White,
                        disabledContainerColor = AlertCrimson.copy(alpha = 0.4f)
                    )
                ) {
                    Icon(Icons.Default.Report, contentDescription = null, modifier = Modifier.size(24.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.Start) {
                        Text(
                            text = when {
                                serviceState.isPostTriggerCapturing -> "SAVING CLIP..."
                                serviceState.isFlagPending -> "SAVING CLIP..."
                                else -> "FLAG INCIDENT"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (serviceState.isInSafeZone && !serviceState.isRecordingBuffer) {
                                "Safe Zone paused • Tap to capture anyway"
                            } else {
                                "Volume Down works hands-free"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.88f),
                            maxLines = 1
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassActionPill(
                    icon = Icons.Default.BatterySaver,
                    label = "Screen Off",
                    accentColor = accentColor,
                    enabled = serviceState.isServiceRunning,
                    onClick = onToggleEcoScreen,
                    modifier = Modifier.weight(1f)
                )
                GlassActionPill(
                    icon = if (serviceState.isRecordingBuffer) Icons.Default.Pause else Icons.Default.PlayArrow,
                    label = if (serviceState.isRecordingBuffer) "Stop" else "Start",
                    accentColor = Color.White,
                    enabled = true,
                    onClick = onToggleRecording,
                    modifier = Modifier.weight(0.85f)
                )
                GlassActionPill(
                    icon = Icons.Default.FolderOpen,
                    label = "Import",
                    accentColor = accentColor,
                    enabled = !serviceState.isProcessing,
                    onClick = onImportVideo,
                    modifier = Modifier.weight(0.95f)
                )
            }
        }
    }
}

@Composable
private fun LandscapeHudLayout(
    telemetry: TelemetrySnapshot,
    serviceState: DashcamServiceState,
    isDark: Boolean,
    accentColor: Color,
    qualityShort: String,
    suggestedWifiSsid: String?,
    onToggleTheme: () -> Unit,
    onQuickTrustHomeWifi: () -> Unit,
    onZoomSelected: (Float) -> Unit,
    onFlagIncident: () -> Unit,
    onReportAccident: () -> Unit,
    onToggleEcoScreen: () -> Unit,
    onToggleRecording: () -> Unit,
    onImportVideo: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenRawFootage: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .displayCutoutPadding()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidGlassHudCard(
                    telemetry = telemetry,
                    serviceState = serviceState,
                    isDark = isDark,
                    accentColor = accentColor,
                    qualityShort = qualityShort,
                    onToggleTheme = null,
                    onOpenHistory = null,
                    onOpenSettings = null,
                    modifier = Modifier.fillMaxWidth(0.68f)
                )
                DriveFootageLivePill(
                    serviceState = serviceState,
                    accent = accentColor,
                    onClick = onOpenRawFootage
                )
                if (serviceState.isInSafeZone) {
                    SafeZoneBannerPill(
                        text = serviceState.activeSafeZoneReason.ifBlank { "Paused in Safe Zone" },
                        accent = accentColor
                    )
                } else if (!suggestedWifiSsid.isNullOrBlank()) {
                    QuickTrustWifiPill(
                        ssid = suggestedWifiSsid,
                        accent = accentColor,
                        onClick = onQuickTrustHomeWifi
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ZoomSelectorPill(
                    serviceState = serviceState,
                    accentColor = accentColor,
                    onZoomSelected = onZoomSelected
                )
                serviceState.lastCaptureSummary?.let { summary ->
                    StatusGlassPill(
                        text = summary,
                        accent = if (serviceState.isPostTriggerCapturing) WarningAmber else InfoCyanDark
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .width(196.dp)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AnimatedThemeToggleButton(
                    isDark = isDark,
                    onToggle = onToggleTheme,
                    useGlassStyle = true
                )
                BouncyGlassIconButton(
                    icon = Icons.Default.BatterySaver,
                    contentDescription = "Screen Off Mode",
                    contentColor = accentColor,
                    onClick = onToggleEcoScreen
                )
                BouncyGlassIconButton(
                    icon = Icons.Default.History,
                    contentDescription = "Saved Clips",
                    onClick = onOpenHistory
                )
                BouncyGlassIconButton(
                    icon = Icons.Default.Settings,
                    contentDescription = "Settings",
                    onClick = onOpenSettings
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val sosInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = onReportAccident,
                    interactionSource = sosInteraction,
                    enabled = serviceState.isServiceRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .bouncyPress(sosInteraction, pressedScale = 0.96f),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFD50000),
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Default.Emergency, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "SOS ACCIDENT (108)",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 11.sp
                    )
                }

                val flagInteraction = remember { MutableInteractionSource() }
                Button(
                    onClick = onFlagIncident,
                    interactionSource = flagInteraction,
                    enabled = serviceState.isServiceRunning && !serviceState.isFlagPending && !serviceState.isProcessing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .bouncyPress(flagInteraction, pressedScale = 0.96f),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlertCrimson,
                        contentColor = Color.White
                    )
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Report, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(
                            text = if (serviceState.isPostTriggerCapturing) "SAVING CLIP..." else "FLAG INCIDENT",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassActionPill(
                        icon = if (serviceState.isRecordingBuffer) Icons.Default.Pause else Icons.Default.PlayArrow,
                        label = if (serviceState.isRecordingBuffer) "Stop" else "Start",
                        accentColor = Color.White,
                        enabled = true,
                        onClick = onToggleRecording,
                        modifier = Modifier.weight(1f)
                    )
                    GlassActionPill(
                        icon = Icons.Default.FolderOpen,
                        label = "Import",
                        accentColor = accentColor,
                        enabled = !serviceState.isProcessing,
                        onClick = onImportVideo,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun LiquidGlassHudCard(
    telemetry: TelemetrySnapshot,
    serviceState: DashcamServiceState,
    isDark: Boolean,
    accentColor: Color,
    qualityShort: String,
    onToggleTheme: (() -> Unit)?,
    onOpenHistory: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val (latStr, lngStr) = ReportFormatter.formatCoordinates(telemetry.latitude, telemetry.longitude)
    val timeStr = ReportFormatter.formatBannerTimestampIst(telemetry.timestampMillis)

    LiquidGlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        accentBorderColor = if (serviceState.isInSafeZone) accentColor else null
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    serviceState.isInSafeZone -> accentColor
                                    serviceState.isRecordingBuffer -> AlertCrimson
                                    else -> WarningAmber
                                }
                            )
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    val liveMb = serviceState.activeChunkBytes / (1024f * 1024f)
                    Text(
                        text = when {
                            serviceState.isCameraBlockedByOs -> "CAMERA LOCKED • TAP START"
                            serviceState.isRecordingBuffer -> String.format(
                                Locale.US,
                                "REC %02d:%02d • %.1f MB • %s • %.0f°C",
                                serviceState.bufferElapsedSec / 60,
                                serviceState.bufferElapsedSec % 60,
                                liveMb,
                                qualityShort,
                                serviceState.batteryTempC
                            )
                            serviceState.isInSafeZone -> "SAFE ZONE • PAUSED"
                            else -> "STANDBY • $qualityShort"
                        },
                        color = when {
                            serviceState.isCameraBlockedByOs -> AlertCrimson
                            serviceState.isRecordingBuffer || serviceState.isInSafeZone -> accentColor
                            else -> WarningAmber
                        },
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (onToggleTheme != null && onOpenHistory != null && onOpenSettings != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AnimatedThemeToggleButton(
                            isDark = isDark,
                            onToggle = onToggleTheme,
                            useGlassStyle = true,
                            modifier = Modifier.size(34.dp)
                        )
                        BouncyGlassIconButton(
                            icon = Icons.Default.History,
                            contentDescription = "Saved Clips",
                            size = 34.dp,
                            iconSize = 17.dp,
                            onClick = onOpenHistory
                        )
                        BouncyGlassIconButton(
                            icon = Icons.Default.Settings,
                            contentDescription = "Settings",
                            size = 34.dp,
                            iconSize = 17.dp,
                            onClick = onOpenSettings
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = timeStr,
                        color = Color.White,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp
                    )
                    Text(
                        text = if (telemetry.hasLocationFix) {
                            "$latStr, $lngStr"
                        } else {
                            "Acquiring GPS..."
                        },
                        color = Color(0xFFB8C5D6),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                    Text(
                        text = telemetry.address,
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x99000000))
                        .border(1.dp, accentColor.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = if (BuildConfig.INTERNAL_TESTING && !telemetry.hasSpeed) "--" else telemetry.speedKmh.roundToInt().toString(),
                            color = accentColor,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp
                        )
                    }
                    Text(
                        text = "KM/H",
                        color = Color(0xFFB8C5D6),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accentColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    LiquidGlassSurface(
        modifier = modifier
            .height(44.dp)
            .bouncyPress(interaction, pressedScale = 0.93f)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        tintColor = if (enabled) Color(0xA6060A12) else Color(0x55060A12)
    ) {
        Row(
            modifier = Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) accentColor else Color.Gray,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                color = if (enabled) Color.White else Color.Gray,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun DriveFootageLivePill(
    serviceState: DashcamServiceState,
    accent: Color,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val liveMb = serviceState.activeChunkBytes / (1024f * 1024f)
    val label = if (serviceState.isRecordingBuffer) {
        String.format(
            Locale.US,
            "Drive Footage: %d clip(s) • %.1f MB live • Tap to View",
            serviceState.rawSegmentCount.coerceAtLeast(1),
            liveMb
        )
    } else {
        "Drive Footage: ${serviceState.rawSegmentCount} clip(s) (${serviceState.ringUsedMb} MB) • Tap to Watch & Flag"
    }
    LiquidGlassSurface(
        modifier = Modifier
            .bouncyPress(interaction, pressedScale = 0.96f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        accentBorderColor = if (serviceState.isRecordingBuffer) AlertCrimson else accent
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Videocam,
                contentDescription = null,
                tint = if (serviceState.isRecordingBuffer) AlertCrimson else accent,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                color = Color.White,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SafeZoneBannerPill(text: String, accent: Color) {
    LiquidGlassSurface(
        shape = RoundedCornerShape(14.dp),
        accentBorderColor = accent
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QuickTrustWifiPill(
    ssid: String,
    accent: Color,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    LiquidGlassSurface(
        modifier = Modifier
            .bouncyPress(interaction, pressedScale = 0.96f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        accentBorderColor = accent
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Wifi,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = "On \"$ssid\" — Tap to save as Home Wi-Fi",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatusGlassPill(text: String, accent: Color) {
    LiquidGlassSurface(
        shape = RoundedCornerShape(12.dp),
        accentBorderColor = accent
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.FiberManualRecord,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(8.dp)
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = text,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ProcessingOverlay(
    progress: Float?,
    message: String
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000)),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .padding(16.dp),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = colors.surface),
            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    color = colors.primary,
                    strokeWidth = 4.dp,
                    modifier = Modifier.size(42.dp)
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Analyzing Footage",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = colors.primary,
                        trackColor = colors.outline
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = colors.primary,
                        trackColor = colors.outline
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionGateOverlay(
    onGrantPermissions: () -> Unit,
    onImportVideo: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Videocam,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(56.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Welcome to RoadWatch",
            style = MaterialTheme.typography.headlineSmall,
            color = colors.onBackground
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Allow Camera, Location, and Notifications for silent video-only dashcam recording, safe-zone pausing at Home & Office, and automatic violation reports.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onGrantPermissions,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text("Enable Permissions")
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = onImportVideo,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("Import Dashcam Video")
        }
        Spacer(modifier = Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onOpenHistory) {
                Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Saved Clips")
            }
            OutlinedButton(onClick = onOpenSettings) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Settings")
            }
        }
    }
}

@Composable
private fun EmergencyAlertOverlay(
    alert: ActiveEmergencyAlert,
    onCallPrimary: () -> Unit,
    onCallSecondary: () -> Unit,
    onPinInMaps: () -> Unit,
    onOpenIncident: (Long) -> Unit,
    onCancelCountdown: () -> Unit,
    onDismiss: () -> Unit
) {
    val coordsText = if (alert.latitude != 0.0 || alert.longitude != 0.0) {
        String.format(Locale.US, "%.4f, %.4f", alert.latitude, alert.longitude)
    } else {
        "Acquiring GPS..."
    }
    val secondaryHelpline = if (alert.primaryHelpline == AppSettings.DEFAULT_EMERGENCY_HELPLINE) {
        AppSettings.SECONDARY_EMERGENCY_HELPLINE
    } else {
        AppSettings.DEFAULT_EMERGENCY_HELPLINE
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE8000000))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF140708)),
            border = BorderStroke(2.dp, AlertCrimson)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Emergency,
                            contentDescription = null,
                            tint = AlertCrimson,
                            modifier = Modifier.size(28.dp)
                        )
                        Text(
                            text = if (alert.isSevereCrashCountdown) {
                                "CRASH DETECTED • ${alert.countdownSecondsRemaining}s"
                            } else {
                                "PRIORITY ACCIDENT LOGGED"
                            },
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp
                        )
                    }
                    if (!alert.isSevereCrashCountdown) {
                        BouncyGlassIconButton(
                            icon = Icons.Default.Close,
                            contentDescription = "Dismiss",
                            onClick = onDismiss
                        )
                    }
                }

                Text(
                    text = alert.statusText,
                    color = WarningAmber,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth()
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF221012))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = alert.address.ifBlank { coordsText },
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "GPS: $coordsText • Protected from 7-day auto-delete",
                        color = TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    )
                }

                if (alert.isProcessingPriority) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = AlertCrimson,
                        trackColor = Color(0xFF3A1A1D)
                    )
                }

                Button(
                    onClick = onCallPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFD50000),
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Default.Call, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (alert.primaryHelpline == "108") {
                            "CALL 108 AMBULANCE"
                        } else {
                            "CALL ${alert.primaryHelpline} EMERGENCY"
                        },
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onCallSecondary,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, WarningAmber.copy(alpha = 0.7f))
                    ) {
                        Text(
                            text = if (secondaryHelpline == "112") "Call 112 ERSS" else "Call 108",
                            color = WarningAmber,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                    OutlinedButton(
                        onClick = onPinInMaps,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, InfoCyanDark.copy(alpha = 0.7f))
                    ) {
                        Icon(Icons.Default.Map, contentDescription = null, tint = InfoCyanDark, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Pin in Maps",
                            color = InfoCyanDark,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }

                if (alert.isSevereCrashCountdown) {
                    Button(
                        onClick = onCancelCountdown,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SignalGreen,
                            contentColor = Color.Black
                        )
                    ) {
                        Text(
                            text = "CANCEL — I AM SAFE",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp
                        )
                    }
                } else if (alert.incidentId != null) {
                    OutlinedButton(
                        onClick = { onOpenIncident(alert.incidentId) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = "Open Priority Evidence Bundle",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}

private fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
