package com.roadwatch.app.domain.sensor

import kotlin.math.sqrt

/**
 * Hardened 4-Signal In-Vehicle Driving State Machine:
 * 1. SAFE_ZONE_PAUSED (Highest Priority — Always Respected):
 *    Inside saved Home/Office GPS geofence OR connected to Trusted Home/Office Wi-Fi
 *    unconditionally suppresses recording & auto-triggers indoors.
 * 2. CAR_BLUETOOTH / ANDROID_AUTO:
 *    Arms continuously through slow traffic and red lights (unless parked inside Home/Office Wi-Fi).
 * 3. SUSTAINED ROAD SPEED (Anti-Indoor-GPS-Drift):
 *    Requires accurate GPS (<= 25m) AND 3 consecutive samples >= 15 km/h over >= 3.5 seconds
 *    so a single indoor GPS multipath bounce can NEVER falsely trigger recording!
 *    Once moving, stopping enters a 15-minute Signal/Jam Hold, exiting early on walking steps.
 */
class DrivingContextGate(
    private val speedThresholdKmh: Float = DRIVING_SPEED_THRESHOLD_KMH,
    private val signalJamHoldWindowMs: Long = SIGNAL_JAM_HOLD_MS
) {
    companion object {
        const val DRIVING_SPEED_THRESHOLD_KMH = 15.0f
        const val MAX_TRUSTED_GPS_ACCURACY_M = 25.0f
        const val REQUIRED_CONSECUTIVE_SPEED_SAMPLES = 3
        const val REQUIRED_SPEED_SUSTAIN_MS = 3_500L
        const val SIGNAL_JAM_HOLD_MS = 15 * 60_000L
        const val NON_HUMAN_ACCEL_THRESHOLD_G = 0.42f
        const val NON_HUMAN_ACCEL_MIN_DURATION_MS = 1_500L
        const val EXTREME_CRASH_G = 3.5f
        const val WALKING_EXIT_STEP_THRESHOLD = 12
        const val WALKING_WINDOW_MS = 25_000L
        private const val GRAVITY_MS2 = 9.80665f
    }

    enum class DrivingReason(val label: String) {
        SAFE_ZONE_PAUSED("Paused in Safe Zone"),
        IDLE_INDOOR("Standby"),
        ANDROID_AUTO("Android Auto Active"),
        CAR_BLUETOOTH("Car Bluetooth Active"),
        SPEED_OVER_THRESHOLD("Driving"),
        SIGNAL_OR_JAM_HOLD("Traffic Signal Hold"),
        VEHICLE_ACCELERATION("Vehicle Motion"),
        MANUAL_OVERRIDE("Manual Recording")
    }

    data class GateState(
        val isDrivingArmed: Boolean,
        val reason: DrivingReason,
        val detailLabel: String = reason.label
    )

    private var inSafeZone: Boolean = false
    private var safeZoneDetail: String = ""
    private var androidAutoConnected: Boolean = false
    private var carBluetoothConnected: Boolean = false
    private var manualOverrideActive: Boolean = false
    private var explicitUserOverrideActive: Boolean = false

    private var lastKnownSpeedKmh: Float = 0f
    private var lastDrivingSpeedMillis: Long = Long.MIN_VALUE
    private var lastAccelQualifiedMillis: Long = Long.MIN_VALUE
    private var sustainedAccelStartMs: Long = Long.MIN_VALUE

    // Anti-indoor-GPS-drift consecutive sample tracker
    private var consecutiveFastCount: Int = 0
    private var fastWindowStartMs: Long = Long.MIN_VALUE

    private val recentStepTimestamps = ArrayDeque<Long>()

    fun setSafeZoneStatus(suppressed: Boolean, reasonText: String = "") {
        val newlyEnteredSafeZone = suppressed && !inSafeZone
        inSafeZone = suppressed
        safeZoneDetail = reasonText
        if (suppressed) {
            // Unconditionally clear passive driving & stale manual states when inside a Safe Zone.
            // Only clear explicitUserOverrideActive when TRANSITIONING from road -> Safe Zone,
            // so explicit manual tests/flags tapped while parked at Home/Office aren't killed 8s later!
            lastDrivingSpeedMillis = Long.MIN_VALUE
            lastAccelQualifiedMillis = Long.MIN_VALUE
            consecutiveFastCount = 0
            fastWindowStartMs = Long.MIN_VALUE
            manualOverrideActive = false
            if (newlyEnteredSafeZone) {
                explicitUserOverrideActive = false
            }
        }
    }

    // Backwards-compatible helper
    fun setHomeSafeZoneActive(inSafeZone: Boolean) {
        setSafeZoneStatus(inSafeZone, if (inSafeZone) "Paused in Home Safe Zone" else "")
    }

    fun setAndroidAutoConnected(connected: Boolean) {
        androidAutoConnected = connected
    }

    fun setCarBluetoothConnected(connected: Boolean) {
        carBluetoothConnected = connected
        if (!connected && lastKnownSpeedKmh < 5f) {
            lastDrivingSpeedMillis = Long.MIN_VALUE
            lastAccelQualifiedMillis = Long.MIN_VALUE
        }
    }

    fun setManualOverride(enabled: Boolean) {
        if (inSafeZone && enabled) return // Respect Home/Office Safe Zones for passive triggers
        manualOverrideActive = enabled
        if (!enabled) explicitUserOverrideActive = false
    }

    /**
     * Explicit human button press (FLAG INCIDENT, CAPTURE NOW, SOS 108, or manual Start).
     * Overrides Safe Zone suppression for on-demand recording & testing while keeping
     * automatic G-sensor triggers disabled (`canAutoTriggerIncident` stays false).
     */
    fun setExplicitUserOverride(enabled: Boolean) {
        explicitUserOverrideActive = enabled
        if (enabled) {
            manualOverrideActive = true
        }
    }

    fun isExplicitUserOverrideActive(): Boolean = explicitUserOverrideActive

    fun reset() {
        manualOverrideActive = false
        explicitUserOverrideActive = false
        lastKnownSpeedKmh = 0f
        lastDrivingSpeedMillis = Long.MIN_VALUE
        lastAccelQualifiedMillis = Long.MIN_VALUE
        sustainedAccelStartMs = Long.MIN_VALUE
        consecutiveFastCount = 0
        fastWindowStartMs = Long.MIN_VALUE
        recentStepTimestamps.clear()
    }

    fun onSpeedSample(
        speedKmh: Float,
        timestampMillis: Long,
        accuracyMeters: Float = 10f
    ): GateState {
        // Reject inaccurate indoor GPS/Wi-Fi bounce readings completely!
        if (accuracyMeters > MAX_TRUSTED_GPS_ACCURACY_M) {
            consecutiveFastCount = 0
            fastWindowStartMs = Long.MIN_VALUE
            return evaluate(timestampMillis)
        }

        lastKnownSpeedKmh = speedKmh

        if (speedKmh >= speedThresholdKmh && !inSafeZone) {
            if (consecutiveFastCount == 0) {
                fastWindowStartMs = timestampMillis
            }
            consecutiveFastCount++
            val sustainedMs = timestampMillis - fastWindowStartMs
            val alreadyDriving = lastDrivingSpeedMillis != Long.MIN_VALUE &&
                (timestampMillis - lastDrivingSpeedMillis) <= signalJamHoldWindowMs

            if (alreadyDriving ||
                (consecutiveFastCount >= REQUIRED_CONSECUTIVE_SPEED_SAMPLES && sustainedMs >= REQUIRED_SPEED_SUSTAIN_MS)
            ) {
                lastDrivingSpeedMillis = timestampMillis
                recentStepTimestamps.clear()
            }
        } else {
            consecutiveFastCount = 0
            fastWindowStartMs = Long.MIN_VALUE
        }

        return evaluate(timestampMillis)
    }

    fun onWalkingStep(timestampMillis: Long): GateState {
        if (lastKnownSpeedKmh >= 7f) {
            recentStepTimestamps.clear()
            return evaluate(timestampMillis)
        }
        recentStepTimestamps.addLast(timestampMillis)
        while (recentStepTimestamps.isNotEmpty() &&
            (timestampMillis - recentStepTimestamps.first()) > WALKING_WINDOW_MS
        ) {
            recentStepTimestamps.removeFirst()
        }
        if (recentStepTimestamps.size >= WALKING_EXIT_STEP_THRESHOLD &&
            !androidAutoConnected &&
            !carBluetoothConnected
        ) {
            lastDrivingSpeedMillis = Long.MIN_VALUE
            lastAccelQualifiedMillis = Long.MIN_VALUE
            manualOverrideActive = false
            explicitUserOverrideActive = false
            recentStepTimestamps.clear()
        }
        return evaluate(timestampMillis)
    }

    fun onLinearAcceleration(
        axMs2: Float,
        ayMs2: Float,
        azMs2: Float,
        timestampMillis: Long
    ): GateState {
        if (inSafeZone) return evaluate(timestampMillis)

        val totalG = sqrt(axMs2 * axMs2 + ayMs2 * ayMs2 + azMs2 * azMs2) / GRAVITY_MS2

        if (totalG >= EXTREME_CRASH_G) {
            lastAccelQualifiedMillis = timestampMillis
            return evaluate(timestampMillis)
        }

        if (totalG in NON_HUMAN_ACCEL_THRESHOLD_G..1.35f) {
            if (sustainedAccelStartMs == Long.MIN_VALUE) {
                sustainedAccelStartMs = timestampMillis
            } else if ((timestampMillis - sustainedAccelStartMs) >= NON_HUMAN_ACCEL_MIN_DURATION_MS) {
                lastAccelQualifiedMillis = timestampMillis
            }
        } else {
            sustainedAccelStartMs = Long.MIN_VALUE
        }

        return evaluate(timestampMillis)
    }

    fun evaluate(nowMillis: Long): GateState {
        // Explicit human button press (FLAG / CAPTURE NOW / SOS / manual Start) always works even in Safe Zones
        if (explicitUserOverrideActive) {
            return GateState(true, DrivingReason.MANUAL_OVERRIDE, "Manual Capture Override")
        }
        // Safe Zones (Home/Office Geofence or Trusted Wi-Fi) ALWAYS suppress passive recording indoors!
        if (inSafeZone) {
            return GateState(
                isDrivingArmed = false,
                reason = DrivingReason.SAFE_ZONE_PAUSED,
                detailLabel = safeZoneDetail.ifBlank { DrivingReason.SAFE_ZONE_PAUSED.label }
            )
        }
        if (androidAutoConnected) {
            return GateState(true, DrivingReason.ANDROID_AUTO)
        }
        if (carBluetoothConnected) {
            return GateState(true, DrivingReason.CAR_BLUETOOTH)
        }
        if (lastDrivingSpeedMillis != Long.MIN_VALUE) {
            val elapsed = nowMillis - lastDrivingSpeedMillis
            if (elapsed <= 15_000L) {
                return GateState(true, DrivingReason.SPEED_OVER_THRESHOLD)
            }
            if (elapsed <= signalJamHoldWindowMs) {
                return GateState(true, DrivingReason.SIGNAL_OR_JAM_HOLD)
            }
        }
        if (lastAccelQualifiedMillis != Long.MIN_VALUE &&
            (nowMillis - lastAccelQualifiedMillis) <= signalJamHoldWindowMs
        ) {
            return GateState(true, DrivingReason.VEHICLE_ACCELERATION)
        }
        if (manualOverrideActive) {
            return GateState(true, DrivingReason.MANUAL_OVERRIDE)
        }
        return GateState(false, DrivingReason.IDLE_INDOOR)
    }

    fun canAutoTriggerIncident(nowMillis: Long): Boolean {
        val state = evaluate(nowMillis)
        return state.isDrivingArmed && state.reason != DrivingReason.MANUAL_OVERRIDE
    }
}
