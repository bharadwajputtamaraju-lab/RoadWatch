package com.roadwatch.app.service

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.RoadWatchApp
import com.roadwatch.app.domain.sensor.ResourceProtection
import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore
import com.roadwatch.app.media.InternalScanFailureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Thermal-Safe Violation Miner for Both Short Journeys (< 30m) & Long Highway Drives:
 * 1. End-of-Drive Micro-Scan ([enqueueEndOfDriveScan]): triggers automatically whenever a drive
 *    ends (even a 1-min test or 15-min office commute) without requiring a charger, as long as
 *    battery >= 30% and temp < 38.5°C.
 * 2. Periodic Charging Micro-Batch ([scheduleChargingScanner]): processes remaining chunks on
 *    long 4–8h highway trips while charging and cool (< 37.5°C).
 * 3. Manual Scan ([enqueueImmediateScan]): on-demand scan from Saved Clips screen.
 */
class DriveRingScannerWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return if (BuildConfig.INTERNAL_TESTING) doProtectedWork() else doLegacyWork()
    }

    private suspend fun doLegacyWork(): Result {
        val app = applicationContext as? RoadWatchApp ?: return Result.success()
        val settings = app.container.settingsRepository.settingsFlow.first()
        val isManual = inputData.getBoolean(KEY_MANUAL_SCAN, false)
        val isEndOfDrive = inputData.getBoolean(KEY_END_OF_DRIVE_SCAN, false)

        if (!isManual && !settings.backgroundRingAiEnabled) {
            return Result.success()
        }

        val charging = isDeviceCharging(applicationContext)
        val batteryPct = readBatteryPercent(applicationContext)
        val initialTempC = readBatteryTempCelsius(applicationContext)

        val tempCeiling = when {
            isManual -> 43.0f
            isEndOfDrive -> MAX_END_OF_DRIVE_TEMP_C
            else -> MAX_BG_SCAN_TEMP_C
        }

        if (!isManual) {
            if (isEndOfDrive) {
                if (batteryPct < MIN_END_OF_DRIVE_BATTERY_PCT || initialTempC >= MAX_END_OF_DRIVE_TEMP_C) {
                    return Result.success()
                }
            } else {
                // Periodic long-drive scanner stays charging-only & cool
                if (!charging || initialTempC >= MAX_BG_SCAN_TEMP_C) {
                    return Result.success()
                }
            }
        }

        val chunks = app.container.rollingBufferManager.getUnscannedCompletedChunks()
        if (chunks.isEmpty()) return Result.success()

        val maxChunksThisBurst = when {
            isManual -> chunks.size
            isEndOfDrive -> MAX_CHUNKS_END_OF_DRIVE
            else -> MAX_CHUNKS_PER_CHARGING_BURST
        }

        var scannedCount = 0
        var promotedCount = 0

        for (chunk in chunks.take(maxChunksThisBurst)) {
            if (!isManual && readBatteryTempCelsius(applicationContext) >= tempCeiling) {
                break
            }

            runCatching {
                val found = app.container.incidentProcessor.scanRingChunkForViolations(chunk)
                promotedCount += found
                app.container.rollingBufferManager.markChunkScanned(chunk)
                scannedCount++
            }
        }

        return Result.success(
            workDataOf(
                KEY_SCANNED_CHUNKS to scannedCount,
                KEY_PROMOTED_CLIPS to promotedCount
            )
        )
    }

    private suspend fun doProtectedWork(): Result = try {
        doProtectedWorkLocked()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Internal scan setup failed: ${e.javaClass.simpleName}")
        Result.failure(workDataOf(KEY_FAILURE_REASON to "setup_failed"))
    }

    private suspend fun doProtectedWorkLocked(): Result = scanMutex.withLock {
        val app = applicationContext as? RoadWatchApp
            ?: run {
                Log.e(TAG, "Internal scan failed: application unavailable")
                return@withLock Result.failure(workDataOf(KEY_FAILURE_REASON to "application_unavailable"))
            }
        val manual = inputData.getBoolean(KEY_MANUAL_SCAN, false)
        // Old persisted work from a stable install may not carry the new idle constraint.
        if (!manual && !inputData.getBoolean(KEY_INTERNAL_IDLE_CONSTRAINED, false)) {
            Log.w(TAG, "Internal scan cannot run: rescheduling with idle constraint required")
            return@withLock Result.failure(workDataOf(KEY_FAILURE_REASON to "reschedule_required"))
        }
        if (!manual && !app.container.settingsRepository.settingsFlow.first().backgroundRingAiEnabled) {
            return@withLock Result.success()
        }

        fun blockReason(): ResourceProtection.BlockReason? {
            val snapshot = ResourceProtection.read(applicationContext)
            val state = DashcamController.state.value
            // Driving/post-capture flags can be stale after service destruction. A running
            // service is conservatively treated as active, including camera startup transitions.
            val driveActive = state.isServiceRunning || state.isRecordingBuffer
            return if (manual) {
                ResourceProtection.analysisBlockReason(snapshot)
                    ?: if (driveActive) ResourceProtection.BlockReason.DRIVE_ACTIVE else null
            } else {
                ResourceProtection.backgroundBlockReason(snapshot, driveActive)
            }
        }

        fun deferred(reason: String): Result {
            val retry = runAttemptCount < MAX_INTERNAL_RETRIES
            Log.w(TAG, "Internal scan deferred: $reason (attempt ${runAttemptCount + 1}, retry=$retry)")
            return if (retry) Result.retry()
            else Result.failure(workDataOf(KEY_FAILURE_REASON to reason))
        }

        blockReason()?.let { return@withLock deferred(it.name) }
        val candidates = app.container.rollingBufferManager.getUnscannedCompletedChunks()
        val chunk = candidates.firstOrNull {
            InternalScanFailureStore.canAttempt(it, System.currentTimeMillis())
        } ?: return@withLock if (candidates.isEmpty()) {
            Result.success(workDataOf(KEY_SCANNED_CHUNKS to 0, KEY_PROMOTED_CLIPS to 0))
        } else deferred("chunk_retry_cooldown")

        try {
            val promoted = withTimeout(INTERNAL_CHUNK_TIMEOUT_MS) {
                coroutineScope {
                    val blocked = AtomicReference<ResourceProtection.BlockReason?>(null)
                    val scan = async {
                        app.container.incidentProcessor.scanRingChunkForViolations(
                            chunk, allowBackground = !manual
                        )
                    }
                    val monitor = launch {
                        while (isActive) {
                            delay(INTERNAL_RESOURCE_CHECK_MS)
                            val reason = blockReason()
                            if (reason != null) {
                                blocked.set(reason)
                                scan.cancel()
                                break
                            }
                        }
                    }
                    try {
                        val result = try {
                            scan.await()
                        } catch (e: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            blocked.get()?.let { throw ResourceProtection.AnalysisDeferredException(it) }
                            throw e
                        }
                        currentCoroutineContext().ensureActive()
                        (blocked.get() ?: blockReason())?.let {
                            throw ResourceProtection.AnalysisDeferredException(it)
                        }
                        result
                    } finally {
                        monitor.cancel()
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            InternalScanFailureStore.clear(chunk)
            app.container.rollingBufferManager.markChunkScanned(chunk)
            if (!TelemetrySidecarStore.scannedMarkerFor(chunk).exists()) {
                return@withLock deferred("marker_write_failed")
            }
            Result.success(workDataOf(KEY_SCANNED_CHUNKS to 1, KEY_PROMOTED_CLIPS to promoted))
        } catch (e: ResourceProtection.AnalysisDeferredException) {
            deferred(e.reason.name)
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            deferred("scan_timed_out")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Exception messages can contain clip paths; log only the type.
            Log.e(TAG, "Internal scan failed: ${e.javaClass.simpleName}")
            try {
                InternalScanFailureStore.recordFailure(chunk, System.currentTimeMillis())
            } catch (stateError: java.io.IOException) {
                Log.e(TAG, "Could not persist internal scan failure: ${stateError.javaClass.simpleName}")
                return@withLock Result.failure(workDataOf(KEY_FAILURE_REASON to "failure_state_write_failed"))
            }
            deferred("scan_failed")
        }
    }

    companion object {
        const val KEY_MANUAL_SCAN = "manual_scan"
        const val KEY_END_OF_DRIVE_SCAN = "end_of_drive_scan"
        const val KEY_SCANNED_CHUNKS = "scanned_chunks"
        const val KEY_PROMOTED_CLIPS = "promoted_clips"
        const val KEY_FAILURE_REASON = "failure_reason"
        const val MAX_BG_SCAN_TEMP_C = 37.5f
        const val MAX_END_OF_DRIVE_TEMP_C = 38.0f
        const val MIN_END_OF_DRIVE_BATTERY_PCT = 30
        const val MAX_CHUNKS_PER_CHARGING_BURST = 8 // ~16 min of footage per 45-min cool charging burst
        const val MAX_CHUNKS_END_OF_DRIVE = 15 // ~30 min of driving — covers short office commutes completely

        private const val TAG = "DriveRingScanner"
        private const val PERIODIC_WORK_NAME = "roadwatch_charging_ring_scanner"
        private const val IMMEDIATE_WORK_NAME = "roadwatch_manual_ring_scanner"
        private const val END_OF_DRIVE_WORK_NAME = "roadwatch_end_of_drive_ring_scanner"
        private const val KEY_INTERNAL_IDLE_CONSTRAINED = "internal_idle_constrained"
        private const val MAX_INTERNAL_RETRIES = 3
        private const val INTERNAL_CHUNK_TIMEOUT_MS = 120_000L
        private const val INTERNAL_RESOURCE_CHECK_MS = 5_000L
        private val scanMutex = Mutex()

        fun readBatteryTempCelsius(context: Context): Float {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenthsC = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
            return tenthsC / 10f
        }

        fun readBatteryPercent(context: Context): Int {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level < 0 || scale <= 0) return 50
            return ((level * 100f) / scale).toInt().coerceIn(0, 100)
        }

        fun isDeviceCharging(context: Context): Boolean {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            return status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }

        fun scheduleChargingScanner(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .apply { if (BuildConfig.INTERNAL_TESTING) setRequiresDeviceIdle(true) }
                .build()

            val request = PeriodicWorkRequestBuilder<DriveRingScannerWorker>(45, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .apply {
                    if (BuildConfig.INTERNAL_TESTING) {
                        setInputData(workDataOf(KEY_INTERNAL_IDLE_CONSTRAINED to true))
                    }
                }
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        /**
         * Automatically scans completed clips right after any short or long drive ends
         * (no 30–45 minute wait and no charger required; guards battery >= 30% & temp < 38.5°C).
         */
        fun enqueueEndOfDriveScan(context: Context) {
            val request = OneTimeWorkRequestBuilder<DriveRingScannerWorker>()
                .setInputData(workDataOf(KEY_END_OF_DRIVE_SCAN to true))
                .apply {
                    if (BuildConfig.INTERNAL_TESTING) {
                        setInputData(workDataOf(
                            KEY_END_OF_DRIVE_SCAN to true,
                            KEY_INTERNAL_IDLE_CONSTRAINED to true
                        ))
                        setConstraints(
                            Constraints.Builder().setRequiresCharging(true)
                                .setRequiresBatteryNotLow(true).setRequiresDeviceIdle(true).build()
                        )
                    }
                }
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                END_OF_DRIVE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediateScan(context: Context) {
            val request = OneTimeWorkRequestBuilder<DriveRingScannerWorker>()
                .setInputData(workDataOf(KEY_MANUAL_SCAN to true))
                .apply {
                    if (BuildConfig.INTERNAL_TESTING) {
                        setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                    }
                }
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
