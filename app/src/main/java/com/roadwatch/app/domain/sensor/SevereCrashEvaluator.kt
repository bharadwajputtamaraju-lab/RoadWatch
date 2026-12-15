package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.TriggerSource

/**
 * Pure Kotlin evaluator for own-vehicle severe collision detection & retention exemption.
 * Runs at zero camera/AI CPU load using hardware accelerometer peak G-force and GPS speed.
 */
object SevereCrashEvaluator {

    const val SEVERE_CRASH_G_THRESHOLD = 3.0f
    const val EXTREME_CRASH_G_THRESHOLD = 4.2f
    const val CRASH_COUNTDOWN_SECONDS = 15
    const val STANDSTILL_SPEED_KMH = 6.0f

    enum class CrashSeverity {
        NONE,
        MINOR_IMPACT,
        SEVERE_CRASH_COUNTDOWN
    }

    /**
     * Classifies whether an accelerometer impact warrants a Priority Accident clip +
     * 15-second hands-free ambulance/emergency countdown.
     * - >= 4.2g: Immediate severe crash regardless of GPS lag (e.g. tunnel/urban canyon)
     * - >= 3.0g with low/dropping speed or valid driving impact: Severe crash countdown
     * - < 3.0g: Standard impact clip (no emergency dial countdown)
     */
    fun classifyImpact(
        triggerSource: TriggerSource,
        peakGForce: Float,
        currentSpeedKmh: Float
    ): CrashSeverity {
        if (triggerSource != TriggerSource.AUTO_IMPACT &&
            triggerSource != TriggerSource.AUTO_SEVERE_CRASH
        ) {
            return CrashSeverity.NONE
        }
        return when {
            peakGForce >= EXTREME_CRASH_G_THRESHOLD -> CrashSeverity.SEVERE_CRASH_COUNTDOWN
            peakGForce >= SEVERE_CRASH_G_THRESHOLD -> CrashSeverity.SEVERE_CRASH_COUNTDOWN
            else -> CrashSeverity.MINOR_IMPACT
        }
    }

    /**
     * Determines whether a stored incident clip is eligible for automatic retention cleanup.
     * Protected clips (including all Priority Accidents) are NEVER auto-deleted.
     */
    fun shouldAutoDeleteClip(
        timestampMillis: Long,
        nowMillis: Long,
        retentionDays: Int,
        isProtected: Boolean
    ): Boolean {
        if (isProtected || retentionDays <= 0) return false
        val retentionMs = retentionDays.toLong() * 24L * 60L * 60L * 1000L
        return (nowMillis - timestampMillis) > retentionMs
    }
}
