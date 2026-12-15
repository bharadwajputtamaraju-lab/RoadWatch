package com.roadwatch.app

import android.app.Application
import com.roadwatch.app.auto.AndroidAutoConnectionMonitor
import com.roadwatch.app.data.local.RoadWatchDatabase
import com.roadwatch.app.data.preferences.SettingsRepository
import com.roadwatch.app.data.repository.IncidentRepository
import com.roadwatch.app.location.TelemetryTracker
import com.roadwatch.app.media.EvidenceCompositor
import com.roadwatch.app.media.IncidentProcessor
import com.roadwatch.app.media.PhotosVaultExporter
import com.roadwatch.app.media.RollingBufferManager
import com.roadwatch.app.service.DriveRingScannerWorker
import com.roadwatch.app.service.LauncherIconSwitcher
import com.roadwatch.app.service.RetentionCleanupWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class RoadWatchApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Ensure single MainActivity launcher is always enabled and cancel legacy solar worker
        LauncherIconSwitcher.ensureMainLauncherEnabled(this)
        LauncherIconSwitcher.cancelLegacySolarWorker(this)
        AndroidAutoConnectionMonitor.start(this)
        RetentionCleanupWorker.scheduleDaily(this)
        DriveRingScannerWorker.scheduleChargingScanner(this)

        // Run immediate legacy migration, orphan clip recovery, ring-budget & 7-day retention on IO thread
        appScope.launch {
            container.rollingBufferManager.migrateLegacyCacheBufferIfNeeded()
            val settings = container.settingsRepository.settingsFlow.first()
            container.incidentRepository.recoverOrphanedIncidentFiles(
                photosVaultExporter = container.photosVaultExporter,
                retentionDays = settings.retentionDays
            )
            container.rollingBufferManager.enforceRingBudget(settings.ringBufferSizeGb)
            container.incidentRepository.purgeExpiredIncidents(settings.retentionDays)
        }
    }
}

class AppContainer(application: Application) {
    /** Application-wide non-cancellable IO scope so in-flight clip saves finish even if service stops. */
    val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val database: RoadWatchDatabase = RoadWatchDatabase.getInstance(application)

    val settingsRepository: SettingsRepository = SettingsRepository(application)
    val incidentRepository: IncidentRepository = IncidentRepository(
        context = application,
        dao = database.incidentDao()
    )
    val rollingBufferManager: RollingBufferManager = RollingBufferManager(application)
    val evidenceCompositor: EvidenceCompositor = EvidenceCompositor(application)
    val photosVaultExporter: PhotosVaultExporter = PhotosVaultExporter(application)
    val telemetryTracker: TelemetryTracker = TelemetryTracker(application)
    val incidentProcessor: IncidentProcessor = IncidentProcessor(
        context = application,
        compositor = evidenceCompositor,
        photosVaultExporter = photosVaultExporter,
        telemetryTracker = telemetryTracker,
        incidentRepository = incidentRepository
    )
}
