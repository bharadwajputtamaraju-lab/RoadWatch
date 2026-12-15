package com.roadwatch.app.domain.model

enum class VideoQualityOption(
    val label: String,
    val shortLabel: String,
    val heightPx: Int
) {
    SD_480P("480p (Max Battery)", "480p", 480),
    HD_720P("720p (Balanced)", "720p", 720),
    FHD_1080P("1080p (Sharpest)", "1080p", 1080);

    companion object {
        fun fromName(name: String): VideoQualityOption =
            entries.firstOrNull { it.name == name } ?: HD_720P
    }
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromName(name: String): ThemeMode = when (name) {
            "SUNRISE_SUNSET" -> SYSTEM
            else -> entries.firstOrNull { it.name == name } ?: SYSTEM
        }
    }
}

enum class SensitivityLevel(
    val label: String,
    val impactThresholdG: Float,
    val hardBrakeThresholdG: Float,
    val swerveThresholdG: Float
) {
    LOW("Low", 2.6f, 0.72f, 0.80f),
    MEDIUM("Balanced", 2.0f, 0.50f, 0.60f),
    HIGH("High", 1.6f, 0.38f, 0.45f);

    companion object {
        fun fromName(name: String): SensitivityLevel =
            entries.firstOrNull { it.name == name } ?: MEDIUM
    }
}

data class SafeZonePlace(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val radiusMeters: Float = DEFAULT_RADIUS_METERS,
    val label: String = "",
    val wifiSsid: String = "",
    val wifiBssid: String = ""
) {
    val hasGpsBoundary: Boolean
        get() = latitude != 0.0 || longitude != 0.0

    val hasTrustedWifi: Boolean
        get() = wifiSsid.isNotBlank() || wifiBssid.isNotBlank()

    val isConfigured: Boolean
        get() = hasGpsBoundary || hasTrustedWifi

    companion object {
        const val DEFAULT_RADIUS_METERS = 150f
    }
}

data class AppSettings(
    val policeWhatsAppNumber: String = DEFAULT_POLICE_WHATSAPP,
    val emergencyHelpline: String = DEFAULT_EMERGENCY_HELPLINE,
    val emergencyContactNumber: String = "",
    val autoDialOnSevereCrash: Boolean = false,
    val videoQuality: VideoQualityOption = VideoQualityOption.HD_720P,
    val ringBufferSizeGb: Int = DEFAULT_RING_BUFFER_GB,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val retentionDays: Int = DEFAULT_RETENTION_DAYS,
    val autoDetectEnabled: Boolean = true,
    val visualMotionAutoCapture: Boolean = false,
    val backgroundRingAiEnabled: Boolean = true,
    val autoEcoScreenOffEnabled: Boolean = true,
    val ecoFpsCapEnabled: Boolean = true,
    val thermalShieldEnabled: Boolean = true,
    val autoZoomOnIncident: Boolean = true,
    val wideAngleDefault: Boolean = true,
    val drivingPrivacyGuardEnabled: Boolean = true,
    val homeZone: SafeZonePlace = SafeZonePlace(),
    val officeZone: SafeZonePlace = SafeZonePlace(),
    val carBluetoothName: String = "",
    val androidAutoAutoReturnToMaps: Boolean = true,
    val androidAutoInstantFlagOnOpen: Boolean = false,
    val autoDetectSensitivity: SensitivityLevel = SensitivityLevel.MEDIUM,
    val deferredAnprWhileDriving: Boolean = true,
    val ecoLowPowerGps: Boolean = true
) {
    // Convenience aliases
    val homeWifiSsid: String get() = homeZone.wifiSsid
    val officeWifiSsid: String get() = officeZone.wifiSsid

    companion object {
        const val DEFAULT_POLICE_WHATSAPP = "+919010203626"
        const val DEFAULT_EMERGENCY_HELPLINE = "108"
        const val SECONDARY_EMERGENCY_HELPLINE = "112"
        const val NHAI_HIGHWAY_HELPLINE = "1033"
        const val DEFAULT_RETENTION_DAYS = 7
        const val DEFAULT_RING_BUFFER_GB = 4
    }
}
