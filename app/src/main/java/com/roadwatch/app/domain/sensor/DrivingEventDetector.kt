package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.SensitivityLevel
import com.roadwatch.app.domain.model.TriggerSource
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure Kotlin ultra-low-power driving event detector that classifies linear acceleration
 * samples (in m/s^2, gravity already removed) into Impact/Crash, Hard Braking, or Sharp Swerve.
 *
 * Designed to run at ~15-20 Hz from the hardware accelerometer (<2 mW battery impact)
 * with a configurable cooldown window so a single incident never triggers duplicate locks.
 */
class DrivingEventDetector(
    private var sensitivity: SensitivityLevel = SensitivityLevel.MEDIUM,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    companion object {
        const val GRAVITY_MS2 = 9.80665f
        const val DEFAULT_COOLDOWN_MS = 20_000L
        private const val HARD_BRAKE_MIN_SAMPLES = 3
    }

    data class DetectedEvent(
        val triggerSource: TriggerSource,
        val peakGForce: Float,
        val timestampMillis: Long
    )

    private var lastTriggerTimeMs: Long = Long.MIN_VALUE
    private var consecutiveHardBrakeSamples: Int = 0
    private var consecutiveSwerveSamples: Int = 0

    fun setSensitivity(level: SensitivityLevel) {
        sensitivity = level
    }

    fun reset() {
        lastTriggerTimeMs = Long.MIN_VALUE
        consecutiveHardBrakeSamples = 0
        consecutiveSwerveSamples = 0
    }

    /**
     * Evaluates a linear acceleration sample (m/s^2) in device coordinates.
     * - Magnitude spike >= impactThresholdG triggers immediate [TriggerSource.AUTO_IMPACT]
     * - Sustained longitudinal/axis deceleration >= hardBrakeThresholdG triggers [TriggerSource.AUTO_HARD_BRAKE]
     * - Sharp lateral spike >= swerveThresholdG triggers [TriggerSource.AUTO_SWERVE]
     */
    fun onLinearAcceleration(
        axMs2: Float,
        ayMs2: Float,
        azMs2: Float,
        timestampMillis: Long
    ): DetectedEvent? {
        if (lastTriggerTimeMs != Long.MIN_VALUE &&
            (timestampMillis - lastTriggerTimeMs) < cooldownMs
        ) {
            return null
        }

        val totalG = sqrt(axMs2 * axMs2 + ayMs2 * ayMs2 + azMs2 * azMs2) / GRAVITY_MS2
        val lateralG = abs(axMs2) / GRAVITY_MS2
        val longitudinalG = maxOf(abs(azMs2), abs(ayMs2)) / GRAVITY_MS2

        // 1. High-G impact / collision triggers immediately on a single strong spike
        if (totalG >= sensitivity.impactThresholdG) {
            return emit(TriggerSource.AUTO_IMPACT, totalG, timestampMillis)
        }

        // 2. Sustained hard braking (e.g., sudden cut-off or emergency stop for a signal jumper)
        if (longitudinalG >= sensitivity.hardBrakeThresholdG) {
            consecutiveHardBrakeSamples++
            if (consecutiveHardBrakeSamples >= HARD_BRAKE_MIN_SAMPLES) {
                return emit(TriggerSource.AUTO_HARD_BRAKE, longitudinalG, timestampMillis)
            }
        } else {
            consecutiveHardBrakeSamples = 0
        }

        // 3. Sharp evasive swerve (lateral G sustained for 2+ samples)
        if (lateralG >= sensitivity.swerveThresholdG) {
            consecutiveSwerveSamples++
            if (consecutiveSwerveSamples >= 2) {
                return emit(TriggerSource.AUTO_SWERVE, lateralG, timestampMillis)
            }
        } else {
            consecutiveSwerveSamples = 0
        }

        return null
    }

    private fun emit(
        source: TriggerSource,
        peakG: Float,
        timestampMillis: Long
    ): DetectedEvent {
        lastTriggerTimeMs = timestampMillis
        consecutiveHardBrakeSamples = 0
        consecutiveSwerveSamples = 0
        return DetectedEvent(
            triggerSource = source,
            peakGForce = peakG,
            timestampMillis = timestampMillis
        )
    }
}
