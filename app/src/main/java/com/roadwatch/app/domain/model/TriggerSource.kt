package com.roadwatch.app.domain.model

enum class TriggerSource(val label: String) {
    MANUAL("Manual Flag"),
    ACCIDENT_EMERGENCY("Priority: Accident SOS"),
    AUTO_SEVERE_CRASH("Auto: Severe Crash"),
    AUTO_IMPACT("Auto: Impact / Crash"),
    AUTO_HARD_BRAKE("Auto: Hard Brake"),
    AUTO_SWERVE("Auto: Sharp Swerve"),
    AUTO_MOTION_CUT_IN("Auto: Visual Cut-In"),
    AUTO_ROAD_VIOLATION("Auto: Road Violation AI"),
    ANDROID_AUTO("Android Auto Capture"),
    IMPORTED("Imported Clip");

    val isAccidentPriority: Boolean
        get() = this == ACCIDENT_EMERGENCY || this == AUTO_SEVERE_CRASH

    companion object {
        fun fromName(value: String): TriggerSource =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: MANUAL
    }
}
