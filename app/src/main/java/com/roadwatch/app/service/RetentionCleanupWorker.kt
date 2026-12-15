package com.roadwatch.app.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.roadwatch.app.RoadWatchApp
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Daily WorkManager background worker that enforces the 7-day (configurable) auto-deletion
 * policy across local incident files, Room DB records, and Photos app MediaStore videos/images.
 */
class RetentionCleanupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? RoadWatchApp ?: return Result.success()
        val settings = app.container.settingsRepository.settingsFlow.first()
        app.container.rollingBufferManager.purgeExpiredSegments()
        app.container.incidentRepository.purgeExpiredIncidents(settings.retentionDays)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "roadwatch_daily_retention_cleanup"

        fun scheduleDaily(context: Context) {
            val request = PeriodicWorkRequestBuilder<RetentionCleanupWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.HOURS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
