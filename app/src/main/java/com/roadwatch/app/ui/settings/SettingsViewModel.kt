package com.roadwatch.app.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.roadwatch.app.data.preferences.SettingsRepository
import com.roadwatch.app.data.repository.IncidentRepository
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.SensitivityLevel
import com.roadwatch.app.domain.model.ThemeMode
import com.roadwatch.app.domain.model.VideoQualityOption
import com.roadwatch.app.location.TelemetryTracker
import com.roadwatch.app.media.RollingBufferManager
import com.roadwatch.app.service.ConnectivityHelper
import com.roadwatch.app.service.DashcamController
import com.roadwatch.app.service.DashcamServiceState
import com.roadwatch.app.service.WifiConnectionInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val storageUsedBytes: Long = 0L,
    val freeDiskGb: Double = 0.0,
    val currentWifi: WifiConnectionInfo = WifiConnectionInfo(),
    val pairedBluetoothDevices: List<String> = emptyList(),
    val statusMessage: String? = null
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val incidentRepository: IncidentRepository,
    private val rollingBufferManager: RollingBufferManager,
    private val telemetryTracker: TelemetryTracker
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppSettings()
    )

    val serviceState: StateFlow<DashcamServiceState> = DashcamController.state

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        refreshStorageUsage()
    }

    fun loadDeviceConnections(context: Context) {
        val btDevices = ConnectivityHelper.getPairedBluetoothDeviceNames(context)
        val wifi = ConnectivityHelper.getCurrentWifiInfo(context)
        _uiState.update {
            it.copy(
                pairedBluetoothDevices = btDevices,
                currentWifi = wifi
            )
        }
    }

    fun saveCurrentLocationAsHome() {
        val snap = telemetryTracker.currentSnapshot()
        if (!snap.hasLocationFix && snap.latitude == 0.0 && snap.longitude == 0.0) {
            _uiState.update { it.copy(statusMessage = "Waiting for GPS lock — step near a window or try again.") }
            return
        }
        viewModelScope.launch {
            val resolved = telemetryTracker.resolveAddressNow(snap)
            val label = resolved.address.takeIf {
                it.isNotBlank() && !it.startsWith("Acquiring") && !it.startsWith("Location Locked")
            } ?: "Saved Home Pin"
            settingsRepository.saveHomeLocation(snap.latitude, snap.longitude, label)
            _uiState.update { it.copy(statusMessage = "Home safe zone saved offline (150m radius).") }
        }
    }

    fun trustCurrentWifiAsHome(context: Context) {
        val wifi = ConnectivityHelper.getCurrentWifiInfo(context)
        _uiState.update { it.copy(currentWifi = wifi) }
        val ssid = wifi.ssid
        if (ssid.isNullOrBlank() && wifi.bssid.isNullOrBlank()) {
            _uiState.update { it.copy(statusMessage = "Connect to your Home Wi-Fi first, or enter its name below.") }
            return
        }
        viewModelScope.launch {
            settingsRepository.saveHomeWifi(ssid ?: "Home Wi-Fi", wifi.bssid ?: "")
            _uiState.update { it.copy(statusMessage = "Trusted Home Wi-Fi saved: ${ssid ?: "Connected Router"}.") }
        }
    }

    fun saveHomeWifiManual(ssid: String) {
        viewModelScope.launch {
            settingsRepository.saveHomeWifi(ssid, "")
            _uiState.update {
                it.copy(statusMessage = if (ssid.isBlank()) "Home Wi-Fi removed." else "Home Wi-Fi saved.")
            }
        }
    }

    fun clearHomeZone() {
        viewModelScope.launch {
            settingsRepository.clearHomeZone()
            _uiState.update { it.copy(statusMessage = "Home safe zone cleared.") }
        }
    }

    fun saveCurrentLocationAsOffice() {
        val snap = telemetryTracker.currentSnapshot()
        if (!snap.hasLocationFix && snap.latitude == 0.0 && snap.longitude == 0.0) {
            _uiState.update { it.copy(statusMessage = "Waiting for GPS lock — try again outdoors or near a window.") }
            return
        }
        viewModelScope.launch {
            val resolved = telemetryTracker.resolveAddressNow(snap)
            val label = resolved.address.takeIf {
                it.isNotBlank() && !it.startsWith("Acquiring") && !it.startsWith("Location Locked")
            } ?: "Saved Office Pin"
            settingsRepository.saveOfficeLocation(snap.latitude, snap.longitude, label)
            _uiState.update { it.copy(statusMessage = "Office safe zone saved offline (150m radius).") }
        }
    }

    fun trustCurrentWifiAsOffice(context: Context) {
        val wifi = ConnectivityHelper.getCurrentWifiInfo(context)
        _uiState.update { it.copy(currentWifi = wifi) }
        val ssid = wifi.ssid
        if (ssid.isNullOrBlank() && wifi.bssid.isNullOrBlank()) {
            _uiState.update { it.copy(statusMessage = "Connect to your Office Wi-Fi first, or enter its name below.") }
            return
        }
        viewModelScope.launch {
            settingsRepository.saveOfficeWifi(ssid ?: "Office Wi-Fi", wifi.bssid ?: "")
            _uiState.update { it.copy(statusMessage = "Trusted Office Wi-Fi saved: ${ssid ?: "Connected Router"}.") }
        }
    }

    fun saveOfficeWifiManual(ssid: String) {
        viewModelScope.launch {
            settingsRepository.saveOfficeWifi(ssid, "")
            _uiState.update {
                it.copy(statusMessage = if (ssid.isBlank()) "Office Wi-Fi removed." else "Office Wi-Fi saved.")
            }
        }
    }

    fun clearOfficeZone() {
        viewModelScope.launch {
            settingsRepository.clearOfficeZone()
            _uiState.update { it.copy(statusMessage = "Office safe zone cleared.") }
        }
    }

    fun selectCarBluetooth(deviceName: String) {
        viewModelScope.launch {
            settingsRepository.updateCarBluetoothName(deviceName)
            _uiState.update {
                it.copy(
                    statusMessage = if (deviceName.isBlank()) "Car Bluetooth auto-start cleared." else "Auto-start paired with $deviceName."
                )
            }
        }
    }

    fun toggleAndroidAutoAutoReturnToMaps(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAndroidAutoAutoReturnToMaps(enabled)
        }
    }

    fun toggleAndroidAutoInstantFlagOnOpen(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAndroidAutoInstantFlagOnOpen(enabled)
        }
    }

    fun savePoliceNumber(number: String) {
        viewModelScope.launch {
            settingsRepository.updatePoliceWhatsAppNumber(number)
            _uiState.update { it.copy(statusMessage = "Helpline number saved.") }
        }
    }

    fun selectEmergencyHelpline(number: String) {
        viewModelScope.launch {
            settingsRepository.updateEmergencyHelpline(number)
            _uiState.update { it.copy(statusMessage = "Primary emergency helpline set to $number.") }
        }
    }

    fun saveEmergencyContact(number: String) {
        viewModelScope.launch {
            settingsRepository.updateEmergencyContactNumber(number)
            _uiState.update {
                it.copy(
                    statusMessage = if (number.isBlank()) "Emergency contact cleared." else "Emergency contact saved."
                )
            }
        }
    }

    fun toggleAutoDialOnSevereCrash(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAutoDialOnSevereCrash(enabled)
        }
    }

    fun selectVideoQuality(quality: VideoQualityOption) {
        viewModelScope.launch {
            settingsRepository.updateVideoQuality(quality)
            _uiState.update { it.copy(statusMessage = "Video quality set to ${quality.shortLabel}.") }
        }
    }

    fun selectRingBufferSizeGb(gb: Int) {
        viewModelScope.launch {
            settingsRepository.updateRingBufferSizeGb(gb)
            _uiState.update { it.copy(statusMessage = "Drive storage limit set to $gb GB.") }
        }
    }

    fun selectThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settingsRepository.updateThemeMode(mode)
        }
    }

    fun toggleLightDarkQuick(currentlyDark: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateThemeMode(if (currentlyDark) ThemeMode.LIGHT else ThemeMode.DARK)
        }
    }

    fun selectRetentionDays(days: Int) {
        viewModelScope.launch {
            settingsRepository.updateRetentionDays(days)
            val label = if (days <= 0) "Never" else "$days days"
            _uiState.update { it.copy(statusMessage = "Photos auto-delete set to $label.") }
        }
    }

    fun toggleAutoDetect(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAutoDetectEnabled(enabled)
        }
    }

    fun toggleVisualMotion(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateVisualMotionAutoCapture(enabled)
        }
    }

    fun toggleBackgroundRingAi(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateBackgroundRingAi(enabled)
        }
    }

    fun toggleAutoEcoScreenOff(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAutoEcoScreenOff(enabled)
        }
    }

    fun toggleEcoFpsCap(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateEcoFpsCap(enabled)
        }
    }

    fun toggleThermalShield(enabled: Boolean) {
        if (com.roadwatch.app.BuildConfig.INTERNAL_TESTING) {
            _uiState.update { it.copy(statusMessage = "Thermal protection cannot be disabled in internal testing.") }
            return
        }
        viewModelScope.launch {
            settingsRepository.updateThermalShield(enabled)
        }
    }

    fun toggleAutoZoom(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAutoZoomOnIncident(enabled)
        }
    }

    fun toggleWideAngle(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateWideAngleDefault(enabled)
        }
    }

    fun toggleDrivingPrivacyGuard(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateDrivingPrivacyGuard(enabled)
        }
    }

    fun selectSensitivity(level: SensitivityLevel) {
        viewModelScope.launch {
            settingsRepository.updateAutoDetectSensitivity(level)
        }
    }

    fun toggleEcoLowPowerGps(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateEcoLowPowerGps(enabled)
        }
    }

    fun runManualCleanup() {
        viewModelScope.launch {
            rollingBufferManager.clearAllBufferSegments()
            val retention = settings.value.retentionDays
            val removed = incidentRepository.purgeExpiredIncidents(retention)
            refreshStorageUsage()
            _uiState.update {
                it.copy(statusMessage = "Temporary footage cleared. Removed $removed expired item(s).")
            }
        }
    }

    fun refreshStorageUsage() {
        viewModelScope.launch {
            val bytes = incidentRepository.calculateStorageBytes()
            val freeGb = rollingBufferManager.availableFreeStorageGb()
            _uiState.update { it.copy(storageUsedBytes = bytes, freeDiskGb = freeGb) }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    companion object {
        fun factory(
            settingsRepository: SettingsRepository,
            incidentRepository: IncidentRepository,
            rollingBufferManager: RollingBufferManager,
            telemetryTracker: TelemetryTracker
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(
                    settingsRepository = settingsRepository,
                    incidentRepository = incidentRepository,
                    rollingBufferManager = rollingBufferManager,
                    telemetryTracker = telemetryTracker
                ) as T
            }
        }
    }
}
