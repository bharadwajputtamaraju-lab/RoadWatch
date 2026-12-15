package com.roadwatch.app.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.RingBufferCalculator
import com.roadwatch.app.domain.model.SafeZonePlace
import com.roadwatch.app.domain.model.SensitivityLevel
import com.roadwatch.app.domain.model.ThemeMode
import com.roadwatch.app.domain.model.VideoQualityOption
import com.roadwatch.app.ui.components.AnimatedThemeToggleButton
import com.roadwatch.app.ui.theme.isRoadWatchDark
import java.util.Locale

private val RETENTION_OPTIONS = listOf(
    3 to "3 Days",
    7 to "7 Days",
    14 to "14 Days",
    30 to "30 Days",
    0 to "Never"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val serviceState by viewModel.serviceState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val colors = MaterialTheme.colorScheme
    val isDark = isRoadWatchDark(settings.themeMode)

    var numberInput by remember(settings.policeWhatsAppNumber) {
        mutableStateOf(settings.policeWhatsAppNumber)
    }
    var emergencyContactInput by remember(settings.emergencyContactNumber) {
        mutableStateOf(settings.emergencyContactNumber)
    }
    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.toggleAutoDialOnSevereCrash(granted)
    }
    var showAdvanced by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.loadDeviceConnections(context)
        viewModel.refreshStorageUsage()
    }

    LaunchedEffect(uiState.statusMessage) {
        uiState.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    Scaffold(
        containerColor = colors.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Settings", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    AnimatedThemeToggleButton(
                        isDark = isDark,
                        onToggle = { viewModel.toggleLightDarkQuick(isDark) },
                        modifier = Modifier.padding(end = 12.dp)
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.surface,
                    titleContentColor = colors.onSurface,
                    navigationIconContentColor = colors.onSurface
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // 1. SAFE ZONES (Home & Office — 100% Offline Suppression)
            SectionBlock(
                title = "Safe Zones & Trusted Wi-Fi",
                subtitle = "Recording automatically pauses at Home or Office — even offline or when GPS is weak."
            ) {
                if (serviceState.isInSafeZone) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.primaryContainer)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = colors.onPrimaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = serviceState.activeSafeZoneReason.ifBlank { "Recording paused in Safe Zone" },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                SafeZoneCard(
                    title = "Home",
                    icon = Icons.Default.Home,
                    zone = settings.homeZone,
                    isActiveNow = serviceState.isInSafeZone && serviceState.activeSafeZoneTitle == "Home",
                    currentWifiSsid = uiState.currentWifi.ssid,
                    onSaveLocation = viewModel::saveCurrentLocationAsHome,
                    onTrustCurrentWifi = { viewModel.trustCurrentWifiAsHome(context) },
                    onSaveWifiManual = viewModel::saveHomeWifiManual,
                    onClear = viewModel::clearHomeZone
                )

                Spacer(modifier = Modifier.height(12.dp))

                SafeZoneCard(
                    title = "Office",
                    icon = Icons.Default.Business,
                    zone = settings.officeZone,
                    isActiveNow = serviceState.isInSafeZone && serviceState.activeSafeZoneTitle == "Office",
                    currentWifiSsid = uiState.currentWifi.ssid,
                    onSaveLocation = viewModel::saveCurrentLocationAsOffice,
                    onTrustCurrentWifi = { viewModel.trustCurrentWifiAsOffice(context) },
                    onSaveWifiManual = viewModel::saveOfficeWifiManual,
                    onClear = viewModel::clearOfficeZone
                )
            }

            // 2. APPEARANCE & DYNAMIC ICON
            SectionBlock(
                title = "Appearance & App Icon",
                subtitle = "Follows your phone's System Dark/Light theme — zero background battery polling."
            ) {
                CleanCard {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            RoadWatchChip(
                                label = mode.label,
                                selected = settings.themeMode == mode,
                                onClick = { viewModel.selectThemeMode(mode) }
                            )
                        }
                    }
                }
            }

            // 2B. HIGHWAY EMERGENCY & CRASH ASSIST
            SectionBlock(
                title = "Highway Emergency & Crash Assist",
                subtitle = "Priority accident clips (30s pre + 15s post) process first and are never auto-deleted."
            ) {
                CleanCard {
                    Text(
                        text = "Primary Emergency Helpline",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RoadWatchChip(
                            label = "108 Ambulance",
                            selected = settings.emergencyHelpline == AppSettings.DEFAULT_EMERGENCY_HELPLINE,
                            onClick = { viewModel.selectEmergencyHelpline(AppSettings.DEFAULT_EMERGENCY_HELPLINE) }
                        )
                        RoadWatchChip(
                            label = "112 Unified ERSS",
                            selected = settings.emergencyHelpline == AppSettings.SECONDARY_EMERGENCY_HELPLINE,
                            onClick = { viewModel.selectEmergencyHelpline(AppSettings.SECONDARY_EMERGENCY_HELPLINE) }
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
                    Spacer(modifier = Modifier.height(12.dp))

                    SettingToggleRow(
                        title = "Auto-Dial After 15s Crash Countdown",
                        subtitle = "Only for severe own-vehicle collisions (>= 3.0g). Speaks a 15-second warning so you can cancel if safe.",
                        checked = settings.autoDialOnSevereCrash,
                        onCheckedChange = { enable ->
                            if (enable) {
                                callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                            } else {
                                viewModel.toggleAutoDialOnSevereCrash(false)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = emergencyContactInput,
                            onValueChange = { input ->
                                emergencyContactInput = input.filter { it.isDigit() || it == '+' || it == ' ' || it == '-' }.take(18)
                            },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("Emergency Contact (Optional)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                        )
                        Button(
                            onClick = { viewModel.saveEmergencyContact(emergencyContactInput) },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Save")
                        }
                    }
                }
            }

            // 3. CAMERA & DRIVE STORAGE
            SectionBlock(
                title = "Camera & Drive Storage",
                subtitle = "Balance clarity, phone temperature, and how many hours of driving stay saved."
            ) {
                CleanCard {
                    Text(
                        text = "Video Quality",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VideoQualityOption.entries.forEach { option ->
                            RoadWatchChip(
                                label = option.label,
                                selected = settings.videoQuality == option,
                                onClick = { viewModel.selectVideoQuality(option) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Rolling Storage Limit",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RingBufferCalculator.SUPPORTED_RING_GB_OPTIONS.forEach { gb ->
                            RoadWatchChip(
                                label = "$gb GB",
                                selected = settings.ringBufferSizeGb == gb,
                                onClick = { viewModel.selectRingBufferSizeGb(gb) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    val durationSummary = RingBufferCalculator.formatDurationSummary(
                        settings.videoQuality,
                        settings.ringBufferSizeGb
                    )
                    val needed8h = RingBufferCalculator.storageNeededGb(settings.videoQuality, 8.0)
                    val lowDisk = uiState.freeDiskGb > 0.0 && uiState.freeDiskGb < (settings.ringBufferSizeGb + 1.0)

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (lowDisk) colors.errorContainer else colors.surfaceVariant)
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "${settings.ringBufferSizeGb} GB at ${settings.videoQuality.shortLabel} holds $durationSummary",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (lowDisk) colors.onErrorContainer else colors.primary
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "8-hour trip needs ~%.1f GB • Available on phone: %.1f GB",
                                    needed8h,
                                    uiState.freeDiskGb
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (lowDisk) colors.onErrorContainer else colors.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
                    Spacer(modifier = Modifier.height(12.dp))

                    SettingToggleRow(
                        title = "Indian-Summer Battery Thermal Shield",
                        subtitle = if (BuildConfig.INTERNAL_TESTING) {
                            "Always enforced internally. Battery temperature and OS thermal pressure shed AI, reduce recording load, or pause the camera. Device tests are required."
                        } else "Automatically cools screen (39°C), drops to 480p 15 FPS (41.5°C), and pauses camera at 44°C to protect battery lifespan. Crash SOS stays active.",
                        checked = BuildConfig.INTERNAL_TESTING || settings.thermalShieldEnabled,
                        onCheckedChange = viewModel::toggleThermalShield
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingToggleRow(
                        title = "Cool 20 FPS Dashcam Mode (Silent Video)",
                        subtitle = if (BuildConfig.INTERNAL_TESTING) {
                            "Requests a 20 FPS cap with no audio. Actual frame rate, heat and battery impact depend on the device."
                        } else "Caps camera to 20 FPS with microphone permanently off — cuts heat & battery drain by ~35%.",
                        checked = settings.ecoFpsCapEnabled,
                        onCheckedChange = viewModel::toggleEcoFpsCap
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingToggleRow(
                        title = "Auto Screen-Off While Driving",
                        subtitle = "Dims display after 15 seconds to keep your phone cool and save battery.",
                        checked = settings.autoEcoScreenOffEnabled,
                        onCheckedChange = viewModel::toggleAutoEcoScreenOff
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingToggleRow(
                        title = "Wide-Angle Lens",
                        subtitle = "Captures more lanes and roadside context by default.",
                        checked = settings.wideAngleDefault,
                        onCheckedChange = viewModel::toggleWideAngle
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingToggleRow(
                        title = "Smart Post-Processing Zoom (No Live Zoom)",
                        subtitle = "Crops & upscales detected vehicles and number plates 2.5x during evidence processing — never zooms live into empty roads or crops lanes.",
                        checked = settings.autoZoomOnIncident,
                        onCheckedChange = viewModel::toggleAutoZoom
                    )
                }
            }

            // 4. ANDROID AUTO & CAR AUTO-START
            SectionBlock(
                title = "Android Auto & Car Auto-Start",
                subtitle = "Runs silently behind Maps & Music; auto-starts when connected to your car."
            ) {
                CleanCard {
                    SettingToggleRow(
                        title = "Auto-Return to Maps After Flag",
                        subtitle = "Automatically returns your car screen to Google Maps + Music 1.2s after tapping Capture Now.",
                        checked = settings.androidAutoAutoReturnToMaps,
                        onCheckedChange = viewModel::toggleAndroidAutoAutoReturnToMaps
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingToggleRow(
                        title = "1-Tap Instant Flag from Android Auto Dock",
                        subtitle = "Tapping the tiny RoadWatch icon on Android Auto's dock immediately flags a 35s clip and returns to Maps in 3s.",
                        checked = settings.androidAutoInstantFlagOnOpen,
                        onCheckedChange = viewModel::toggleAndroidAutoInstantFlagOnOpen
                    )

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = if (settings.carBluetoothName.isNotBlank()) {
                            "Paired vehicle: ${settings.carBluetoothName}"
                        } else {
                            "Select your car audio or helmet Bluetooth"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RoadWatchChip(
                            label = "Off",
                            selected = settings.carBluetoothName.isBlank(),
                            onClick = { viewModel.selectCarBluetooth("") }
                        )
                        uiState.pairedBluetoothDevices.forEach { deviceName ->
                            RoadWatchChip(
                                label = deviceName,
                                selected = settings.carBluetoothName.equals(deviceName, ignoreCase = true),
                                onClick = { viewModel.selectCarBluetooth(deviceName) }
                            )
                        }
                    }
                }
            }

            // 5. VIOLATION REPORTS & RETENTION
            SectionBlock(
                title = "Violation Reports",
                subtitle = "Saved clips appear in Photos so you can choose what to report before auto-deletion."
            ) {
                CleanCard {
                    Text(
                        text = "Auto-Delete Saved Clips After",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RETENTION_OPTIONS.forEach { (days, label) ->
                            RoadWatchChip(
                                label = label,
                                selected = settings.retentionDays == days,
                                onClick = { viewModel.selectRetentionDays(days) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))
                    Spacer(modifier = Modifier.height(14.dp))

                    OutlinedTextField(
                        value = numberInput,
                        onValueChange = { input ->
                            numberInput = input.filter { it.isDigit() || it == '+' || it == ' ' || it == '-' }.take(18)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Traffic Police WhatsApp Helpline") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { viewModel.savePoliceNumber(numberInput) },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save")
                        }
                        OutlinedButton(
                            onClick = {
                                numberInput = AppSettings.DEFAULT_POLICE_WHATSAPP
                                viewModel.savePoliceNumber(AppSettings.DEFAULT_POLICE_WHATSAPP)
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Reset Default")
                        }
                    }
                }
            }

            // 6. COLLAPSIBLE ADVANCED & TROUBLESHOOTING (Keeps main Settings uncluttered!)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                border = BorderStroke(1.dp, colors.outline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showAdvanced = !showAdvanced },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Column {
                                Text(
                                    text = "Advanced & Troubleshooting",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSurface
                                )
                                Text(
                                    text = "Sensor sensitivity, background scanning & cache",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                            }
                        }
                        Icon(
                            imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle Advanced",
                            tint = colors.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(
                        visible = showAdvanced,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column(
                            modifier = Modifier.padding(top = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

                            SettingToggleRow(
                                title = "Automatic Driving Detection",
                                subtitle = "Wait for sustained road speed before recording outside Safe Zones.",
                                checked = settings.drivingPrivacyGuardEnabled,
                                onCheckedChange = viewModel::toggleDrivingPrivacyGuard
                            )
                            SettingToggleRow(
                                title = "Impact & Hard-Brake Protection",
                                subtitle = "Automatically locks footage during sudden braking or collisions.",
                                checked = settings.autoDetectEnabled,
                                onCheckedChange = viewModel::toggleAutoDetect
                            )
                            SettingToggleRow(
                                title = "Periodic Cool Background Scanning",
                                subtitle = if (BuildConfig.INTERNAL_TESTING) {
                                    "One sensor-candidate chunk per eligible run, only when charging, idle, cool and dashcam stopped. No automatic vision verdicts."
                                } else "Reviews saved driving clips in small bursts every 30 minutes while phone is cool (< 38.5°C).",
                                checked = settings.backgroundRingAiEnabled,
                                onCheckedChange = viewModel::toggleBackgroundRingAi
                            )
                            SettingToggleRow(
                                title = "Live Road Motion Triggers",
                                subtitle = "Optional real-time motion capture while driving (uses more battery).",
                                checked = settings.visualMotionAutoCapture,
                                onCheckedChange = viewModel::toggleVisualMotion
                            )
                            SettingToggleRow(
                                title = "Low-Power Offline Location",
                                subtitle = "Uses satellite GPS offline and looks up street names later.",
                                checked = settings.ecoLowPowerGps,
                                onCheckedChange = viewModel::toggleEcoLowPowerGps
                            )

                            Column {
                                Text(
                                    text = "Motion & Braking Sensitivity",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SensitivityLevel.entries.forEach { level ->
                                        RoadWatchChip(
                                            label = level.label,
                                            selected = settings.autoDetectSensitivity == level,
                                            onClick = { viewModel.selectSensitivity(level) }
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = colors.outline.copy(alpha = 0.6f))

                            val mbUsed = uiState.storageUsedBytes / (1024.0 * 1024.0)
                            Text(
                                text = String.format(Locale.US, "Storage used: %.1f MB", mbUsed),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primary
                            )
                            OutlinedButton(
                                onClick = viewModel::runManualCleanup,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Clear Temporary Storage")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SafeZoneCard(
    title: String,
    icon: ImageVector,
    zone: SafeZonePlace,
    isActiveNow: Boolean,
    currentWifiSsid: String?,
    onSaveLocation: () -> Unit,
    onTrustCurrentWifi: () -> Unit,
    onSaveWifiManual: (String) -> Unit,
    onClear: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var showManualWifi by remember { mutableStateOf(false) }
    var wifiDraft by remember(zone.wifiSsid) { mutableStateOf(zone.wifiSsid) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(
            width = if (isActiveNow) 1.5.dp else 1.dp,
            color = if (isActiveNow) colors.primary else colors.outline
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (zone.isConfigured) colors.primaryContainer else colors.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (zone.isConfigured) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface
                        )
                        val statusText = when {
                            isActiveNow -> "Active now • Recording paused"
                            zone.isConfigured -> "Saved offline"
                            else -> "Not configured"
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isActiveNow || zone.isConfigured) colors.primary else colors.onSurfaceVariant
                        )
                    }
                }

                if (zone.isConfigured) {
                    IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Clear $title",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (zone.hasGpsBoundary || zone.hasTrustedWifi) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceVariant)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (zone.hasGpsBoundary) {
                        val locDisplay = zone.label.ifBlank {
                            String.format(Locale.US, "%.4f, %.4f", zone.latitude, zone.longitude)
                        }
                        Text(
                            text = "Location (${zone.radiusMeters.toInt()}m): $locDisplay",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (zone.hasTrustedWifi) {
                        Text(
                            text = "Trusted Wi-Fi: ${zone.wifiSsid.ifBlank { "Saved Network" }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onSaveLocation,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (zone.hasGpsBoundary) "Update Pin" else "Set Location",
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = {
                        if (!currentWifiSsid.isNullOrBlank()) {
                            onTrustCurrentWifi()
                        } else {
                            showManualWifi = !showManualWifi
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (!currentWifiSsid.isNullOrBlank()) {
                            "Trust Wi-Fi"
                        } else {
                            "Add Wi-Fi"
                        },
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
            }

            if (!currentWifiSsid.isNullOrBlank() && !zone.wifiSsid.equals(currentWifiSsid, ignoreCase = true)) {
                Text(
                    text = "Connected Wi-Fi detected: $currentWifiSsid",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            } else {
                TextButton(
                    onClick = { showManualWifi = !showManualWifi },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(
                        text = if (showManualWifi) "Hide manual Wi-Fi" else "Enter Wi-Fi name manually",
                        fontSize = 12.sp
                    )
                }
            }

            AnimatedVisibility(visible = showManualWifi) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = wifiDraft,
                        onValueChange = { wifiDraft = it.take(40) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("$title Wi-Fi Name") }
                    )
                    Button(
                        onClick = {
                            onSaveWifiManual(wifiDraft)
                            showManualWifi = false
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionBlock(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.onSurface
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun CleanCard(
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.outline)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

@Composable
private fun RoadWatchChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = colors.primary,
            selectedLabelColor = colors.onPrimary,
            containerColor = colors.surfaceVariant,
            labelColor = colors.onSurface
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = colors.outline,
            selectedBorderColor = colors.primary
        )
    )
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
