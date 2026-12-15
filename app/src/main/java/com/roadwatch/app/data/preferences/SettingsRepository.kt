package com.roadwatch.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.SafeZonePlace
import com.roadwatch.app.domain.model.SensitivityLevel
import com.roadwatch.app.domain.model.ThemeMode
import com.roadwatch.app.domain.model.VideoQualityOption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "roadwatch_settings"
)

/**
 * 100% offline-persistent Jetpack DataStore repository storing Home/Office GPS geofences,
 * Trusted Wi-Fi SSIDs + BSSIDs, theme, camera, and reporting preferences locally on device.
 */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val POLICE_WHATSAPP = stringPreferencesKey("police_whatsapp_number")
        val EMERGENCY_HELPLINE = stringPreferencesKey("emergency_helpline")
        val EMERGENCY_CONTACT = stringPreferencesKey("emergency_contact_number")
        val AUTO_DIAL_ON_CRASH = booleanPreferencesKey("auto_dial_on_severe_crash")
        val VIDEO_QUALITY = stringPreferencesKey("video_quality")
        val RING_BUFFER_GB = intPreferencesKey("ring_buffer_size_gb")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val RETENTION_DAYS = intPreferencesKey("retention_days")
        val AUTO_DETECT_ENABLED = booleanPreferencesKey("auto_detect_enabled")
        val VISUAL_MOTION_ENABLED = booleanPreferencesKey("visual_motion_auto_capture")
        val BACKGROUND_RING_AI = booleanPreferencesKey("background_ring_ai_enabled")
        val AUTO_ECO_SCREEN_OFF = booleanPreferencesKey("auto_eco_screen_off")
        val ECO_FPS_CAP = booleanPreferencesKey("eco_fps_cap_enabled")
        val THERMAL_SHIELD = booleanPreferencesKey("thermal_shield_enabled")
        val AUTO_ZOOM_ENABLED = booleanPreferencesKey("auto_zoom_on_incident")
        val WIDE_ANGLE_DEFAULT = booleanPreferencesKey("wide_angle_default")
        val DRIVING_PRIVACY_GUARD = booleanPreferencesKey("driving_privacy_guard")

        // Offline Home Safe Zone
        val HOME_LAT = doublePreferencesKey("home_lat")
        val HOME_LNG = doublePreferencesKey("home_lng")
        val HOME_RADIUS = floatPreferencesKey("home_radius_m")
        val HOME_LABEL = stringPreferencesKey("home_label")
        val HOME_WIFI_SSID = stringPreferencesKey("home_wifi_ssid")
        val HOME_WIFI_BSSID = stringPreferencesKey("home_wifi_bssid")

        // Offline Office Safe Zone
        val OFFICE_LAT = doublePreferencesKey("office_lat")
        val OFFICE_LNG = doublePreferencesKey("office_lng")
        val OFFICE_RADIUS = floatPreferencesKey("office_radius_m")
        val OFFICE_LABEL = stringPreferencesKey("office_label")
        val OFFICE_WIFI_SSID = stringPreferencesKey("office_wifi_ssid")
        val OFFICE_WIFI_BSSID = stringPreferencesKey("office_wifi_bssid")

        val CAR_BLUETOOTH_NAME = stringPreferencesKey("car_bluetooth_name")
        val AA_AUTO_RETURN_TO_MAPS = booleanPreferencesKey("aa_auto_return_to_maps")
        val AA_INSTANT_FLAG_ON_OPEN = booleanPreferencesKey("aa_instant_flag_on_open")
        val AUTO_DETECT_SENSITIVITY = stringPreferencesKey("auto_detect_sensitivity")
        val DEFERRED_ANPR = booleanPreferencesKey("deferred_anpr_while_driving")
        val ECO_LOW_POWER_GPS = booleanPreferencesKey("eco_low_power_gps")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val home = SafeZonePlace(
            latitude = prefs[Keys.HOME_LAT] ?: 0.0,
            longitude = prefs[Keys.HOME_LNG] ?: 0.0,
            radiusMeters = prefs[Keys.HOME_RADIUS] ?: SafeZonePlace.DEFAULT_RADIUS_METERS,
            label = prefs[Keys.HOME_LABEL] ?: "",
            wifiSsid = prefs[Keys.HOME_WIFI_SSID] ?: "",
            wifiBssid = prefs[Keys.HOME_WIFI_BSSID] ?: ""
        )
        val office = SafeZonePlace(
            latitude = prefs[Keys.OFFICE_LAT] ?: 0.0,
            longitude = prefs[Keys.OFFICE_LNG] ?: 0.0,
            radiusMeters = prefs[Keys.OFFICE_RADIUS] ?: SafeZonePlace.DEFAULT_RADIUS_METERS,
            label = prefs[Keys.OFFICE_LABEL] ?: "",
            wifiSsid = prefs[Keys.OFFICE_WIFI_SSID] ?: "",
            wifiBssid = prefs[Keys.OFFICE_WIFI_BSSID] ?: ""
        )
        AppSettings(
            policeWhatsAppNumber = prefs[Keys.POLICE_WHATSAPP]
                ?: AppSettings.DEFAULT_POLICE_WHATSAPP,
            emergencyHelpline = prefs[Keys.EMERGENCY_HELPLINE]
                ?: AppSettings.DEFAULT_EMERGENCY_HELPLINE,
            emergencyContactNumber = prefs[Keys.EMERGENCY_CONTACT] ?: "",
            autoDialOnSevereCrash = prefs[Keys.AUTO_DIAL_ON_CRASH] ?: false,
            videoQuality = VideoQualityOption.fromName(
                prefs[Keys.VIDEO_QUALITY] ?: VideoQualityOption.HD_720P.name
            ),
            ringBufferSizeGb = prefs[Keys.RING_BUFFER_GB] ?: AppSettings.DEFAULT_RING_BUFFER_GB,
            themeMode = ThemeMode.fromName(
                prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name
            ),
            retentionDays = prefs[Keys.RETENTION_DAYS] ?: AppSettings.DEFAULT_RETENTION_DAYS,
            autoDetectEnabled = prefs[Keys.AUTO_DETECT_ENABLED] ?: true,
            visualMotionAutoCapture = prefs[Keys.VISUAL_MOTION_ENABLED] ?: false,
            backgroundRingAiEnabled = prefs[Keys.BACKGROUND_RING_AI] ?: true,
            autoEcoScreenOffEnabled = prefs[Keys.AUTO_ECO_SCREEN_OFF] ?: true,
            ecoFpsCapEnabled = prefs[Keys.ECO_FPS_CAP] ?: true,
            thermalShieldEnabled = prefs[Keys.THERMAL_SHIELD] ?: true,
            autoZoomOnIncident = prefs[Keys.AUTO_ZOOM_ENABLED] ?: true,
            wideAngleDefault = prefs[Keys.WIDE_ANGLE_DEFAULT] ?: true,
            drivingPrivacyGuardEnabled = prefs[Keys.DRIVING_PRIVACY_GUARD] ?: true,
            homeZone = home,
            officeZone = office,
            carBluetoothName = prefs[Keys.CAR_BLUETOOTH_NAME] ?: "",
            androidAutoAutoReturnToMaps = prefs[Keys.AA_AUTO_RETURN_TO_MAPS] ?: true,
            androidAutoInstantFlagOnOpen = prefs[Keys.AA_INSTANT_FLAG_ON_OPEN] ?: false,
            autoDetectSensitivity = SensitivityLevel.fromName(
                prefs[Keys.AUTO_DETECT_SENSITIVITY] ?: SensitivityLevel.MEDIUM.name
            ),
            deferredAnprWhileDriving = prefs[Keys.DEFERRED_ANPR] ?: true,
            ecoLowPowerGps = prefs[Keys.ECO_LOW_POWER_GPS] ?: true
        )
    }

    suspend fun saveHomeLocation(lat: Double, lng: Double, label: String, radiusMeters: Float = SafeZonePlace.DEFAULT_RADIUS_METERS) {
        context.settingsDataStore.edit {
            it[Keys.HOME_LAT] = lat
            it[Keys.HOME_LNG] = lng
            it[Keys.HOME_RADIUS] = radiusMeters
            it[Keys.HOME_LABEL] = label.trim()
        }
    }

    suspend fun saveHomeWifi(ssid: String, bssid: String = "") {
        context.settingsDataStore.edit {
            it[Keys.HOME_WIFI_SSID] = ssid.trim()
            it[Keys.HOME_WIFI_BSSID] = bssid.trim()
        }
    }

    suspend fun clearHomeZone() {
        context.settingsDataStore.edit {
            it[Keys.HOME_LAT] = 0.0
            it[Keys.HOME_LNG] = 0.0
            it[Keys.HOME_LABEL] = ""
            it[Keys.HOME_WIFI_SSID] = ""
            it[Keys.HOME_WIFI_BSSID] = ""
        }
    }

    suspend fun saveOfficeLocation(lat: Double, lng: Double, label: String, radiusMeters: Float = SafeZonePlace.DEFAULT_RADIUS_METERS) {
        context.settingsDataStore.edit {
            it[Keys.OFFICE_LAT] = lat
            it[Keys.OFFICE_LNG] = lng
            it[Keys.OFFICE_RADIUS] = radiusMeters
            it[Keys.OFFICE_LABEL] = label.trim()
        }
    }

    suspend fun saveOfficeWifi(ssid: String, bssid: String = "") {
        context.settingsDataStore.edit {
            it[Keys.OFFICE_WIFI_SSID] = ssid.trim()
            it[Keys.OFFICE_WIFI_BSSID] = bssid.trim()
        }
    }

    suspend fun clearOfficeZone() {
        context.settingsDataStore.edit {
            it[Keys.OFFICE_LAT] = 0.0
            it[Keys.OFFICE_LNG] = 0.0
            it[Keys.OFFICE_LABEL] = ""
            it[Keys.OFFICE_WIFI_SSID] = ""
            it[Keys.OFFICE_WIFI_BSSID] = ""
        }
    }

    suspend fun updatePoliceWhatsAppNumber(number: String) {
        val trimmed = number.trim().ifBlank { AppSettings.DEFAULT_POLICE_WHATSAPP }
        context.settingsDataStore.edit { it[Keys.POLICE_WHATSAPP] = trimmed }
    }

    suspend fun updateEmergencyHelpline(number: String) {
        val trimmed = number.trim().ifBlank { AppSettings.DEFAULT_EMERGENCY_HELPLINE }
        context.settingsDataStore.edit { it[Keys.EMERGENCY_HELPLINE] = trimmed }
    }

    suspend fun updateEmergencyContactNumber(number: String) {
        context.settingsDataStore.edit { it[Keys.EMERGENCY_CONTACT] = number.trim() }
    }

    suspend fun updateAutoDialOnSevereCrash(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_DIAL_ON_CRASH] = enabled }
    }

    suspend fun updateVideoQuality(quality: VideoQualityOption) {
        context.settingsDataStore.edit { it[Keys.VIDEO_QUALITY] = quality.name }
    }

    suspend fun updateRingBufferSizeGb(gb: Int) {
        context.settingsDataStore.edit { it[Keys.RING_BUFFER_GB] = gb.coerceIn(1, 16) }
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun updateRetentionDays(days: Int) {
        context.settingsDataStore.edit { it[Keys.RETENTION_DAYS] = days }
    }

    suspend fun updateAutoDetectEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_DETECT_ENABLED] = enabled }
    }

    suspend fun updateVisualMotionAutoCapture(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.VISUAL_MOTION_ENABLED] = enabled }
    }

    suspend fun updateBackgroundRingAi(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.BACKGROUND_RING_AI] = enabled }
    }

    suspend fun updateAutoEcoScreenOff(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_ECO_SCREEN_OFF] = enabled }
    }

    suspend fun updateEcoFpsCap(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ECO_FPS_CAP] = enabled }
    }

    suspend fun updateThermalShield(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.THERMAL_SHIELD] = enabled }
    }

    suspend fun updateAutoZoomOnIncident(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_ZOOM_ENABLED] = enabled }
    }

    suspend fun updateWideAngleDefault(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.WIDE_ANGLE_DEFAULT] = enabled }
    }

    suspend fun updateDrivingPrivacyGuard(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.DRIVING_PRIVACY_GUARD] = enabled }
    }

    suspend fun updateHomeWifiSsid(ssid: String) = saveHomeWifi(ssid)

    suspend fun updateCarBluetoothName(deviceName: String) {
        context.settingsDataStore.edit { it[Keys.CAR_BLUETOOTH_NAME] = deviceName.trim() }
    }

    suspend fun updateAndroidAutoAutoReturnToMaps(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AA_AUTO_RETURN_TO_MAPS] = enabled }
    }

    suspend fun updateAndroidAutoInstantFlagOnOpen(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AA_INSTANT_FLAG_ON_OPEN] = enabled }
    }

    suspend fun updateAutoDetectSensitivity(level: SensitivityLevel) {
        context.settingsDataStore.edit { it[Keys.AUTO_DETECT_SENSITIVITY] = level.name }
    }

    suspend fun updateDeferredAnpr(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.DEFERRED_ANPR] = enabled }
    }

    suspend fun updateEcoLowPowerGps(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ECO_LOW_POWER_GPS] = enabled }
    }
}
