package com.roadwatch.app.domain.model

import com.roadwatch.app.BuildConfig

enum class TriggerSource(val label: String) {
    MANUAL("Manual Flag"),
    ACCIDENT_EMERGENCY("Priority: Accident SOS"),
    AUTO_SEVERE_CRASH("Auto: Severe Crash"),
    AUTO_IMPACT("Auto: Impact / Crash"),
    AUTO_HARD_BRAKE("Auto: Hard Brake"),
    AUTO_SWERVE("Auto: Sharp Swerve"),
    AUTO_MOTION_CUT_IN(if (BuildConfig.INTERNAL_TESTING) "Auto: Scene Change (Unreviewed)" else "Auto: Visual Cut-In"),
    AUTO_ROAD_VIOLATION(if (BuildConfig.INTERNAL_TESTING) "Auto: Unreviewed Observation" else "Auto: Road Violation AI"),
    ANDROID_AUTO("Android Auto Capture"),
    IMPORTED("Imported Clip"),
    INTERNAL_SENSOR_CANDIDATE("Internal: Sensor Peak (Unreviewed)");

    val isAccidentPriority: Boolean
        get() = this == ACCIDENT_EMERGENCY || this == AUTO_SEVERE_CRASH

    companion object {
        fun fromName(value: String): TriggerSource =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: MANUAL
    }
}
