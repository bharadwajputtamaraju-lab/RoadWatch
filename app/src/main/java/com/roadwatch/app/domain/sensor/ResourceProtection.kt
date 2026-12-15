package com.roadwatch.app.domain.sensor

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/**
 * Explicit opt-in resource checks for internal testing. A missing battery reading, or a missing
 * OS thermal reading on API 29+, is not treated as a safe reading.
 */
object ResourceProtection {
    const val MIN_ANALYSIS_BATTERY_PERCENT = 20
    const val MAX_ANALYSIS_TEMP_C = 37.5f
    // PowerManager.THERMAL_STATUS_MODERATE. Kept numeric so the pure policy works on API 26.
    const val OS_THERMAL_MODERATE = 2

    data class Snapshot(
        val batteryTempC: Float?,
        val batteryPercent: Int?,
        val batteryLow: Boolean?,
        val charging: Boolean,
        // Screen-off runtime check, not Doze. Background scheduling must also require device idle.
        val deviceIdle: Boolean,
        val osThermalStatus: Int?,
        val osThermalStatusRequired: Boolean
    )

    enum class BlockReason {
        BATTERY_UNKNOWN_OR_LOW, TEMPERATURE_UNKNOWN_OR_HIGH, OS_THERMAL_UNKNOWN_OR_HIGH,
        NOT_CHARGING, NOT_IDLE, DRIVE_ACTIVE
    }

    /** Abort analysis without marking it complete when resources become unsafe. */
    class AnalysisDeferredException(val reason: BlockReason) :
        Exception("Analysis deferred: ${reason.name}")

    /** Null means analysis may start. Re-read before each expensive unit of work. */
    fun analysisBlockReason(snapshot: Snapshot): BlockReason? {
        val percent = snapshot.batteryPercent
        if (percent == null || percent !in MIN_ANALYSIS_BATTERY_PERCENT..100 || snapshot.batteryLow == true) {
            return BlockReason.BATTERY_UNKNOWN_OR_LOW
        }
        val temperature = snapshot.batteryTempC
        if (temperature == null || !temperature.isFinite() || temperature < -20f ||
            temperature >= MAX_ANALYSIS_TEMP_C
        ) {
            return BlockReason.TEMPERATURE_UNKNOWN_OR_HIGH
        }
        val status = snapshot.osThermalStatus
        if ((snapshot.osThermalStatusRequired && status == null) ||
            (status != null && (status !in 0..6 || status >= OS_THERMAL_MODERATE))
        ) {
            return BlockReason.OS_THERMAL_UNKNOWN_OR_HIGH
        }
        return null
    }

    /** Background work also requires charging, a screen-off runtime check, and no active drive.
     * Schedule it with WorkManager's requiresDeviceIdle constraint as well.
     */
    fun backgroundBlockReason(snapshot: Snapshot, driveActive: Boolean): BlockReason? =
        analysisBlockReason(snapshot)
            ?: when {
                !snapshot.charging -> BlockReason.NOT_CHARGING
                !snapshot.deviceIdle -> BlockReason.NOT_IDLE
                driveActive -> BlockReason.DRIVE_ACTIVE
                else -> null
            }

    fun read(context: Context): Snapshot {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = battery?.takeIf { it.hasExtra(BatteryManager.EXTRA_TEMPERATURE) }
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }
            ?.div(10f)
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (scale > 0 && level in 0..scale) (level * 100L / scale).toInt() else null
        val low = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            battery?.takeIf { it.hasExtra(BatteryManager.EXTRA_BATTERY_LOW) }
                ?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, true)
        } else null
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermalRequired = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val thermal = if (thermalRequired && power != null) {
            try {
                power.currentThermalStatus
            } catch (_: RuntimeException) {
                null
            }
        } else null
        return Snapshot(
            batteryTempC = temp,
            batteryPercent = percent,
            batteryLow = low,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
            // Deep Doze generally requires the device to be unplugged, so it cannot be combined
            // with a charging requirement. WorkManager enforces JobScheduler's idle constraint.
            deviceIdle = power?.isInteractive == false,
            osThermalStatus = thermal,
            osThermalStatusRequired = thermalRequired
        )
    }
}
