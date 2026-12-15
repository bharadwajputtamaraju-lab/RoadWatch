package com.roadwatch.app.ui.history

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.data.preferences.SettingsRepository
import com.roadwatch.app.data.repository.IncidentRepository
import com.roadwatch.app.dispatch.WhatsAppDispatcher
import com.roadwatch.app.domain.model.Incident
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.ProcessingProgress
import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore
import com.roadwatch.app.media.IncidentProcessor
import com.roadwatch.app.media.PhotosVaultExporter
import com.roadwatch.app.media.RawDriveChunk
import com.roadwatch.app.media.RollingBufferManager
import com.roadwatch.app.service.DashcamController
import com.roadwatch.app.service.DashcamServiceState
import com.roadwatch.app.service.DriveRingScannerWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class HistoryRingState(
    val unscannedChunks: Int = 0,
    val ringUsedMb: Int = 0,
    val rawChunks: List<RawDriveChunk> = emptyList(),
    val isLoadingRawChunks: Boolean = false,
    val busyIncidentId: Long? = null,
    val isExtractingRawFlag: Boolean = false,
    val extractProgress: ProcessingProgress? = null,
    val scanMessage: String? = null
)

class HistoryViewModel(
    private val incidentRepository: IncidentRepository,
    private val rollingBufferManager: RollingBufferManager,
    private val settingsRepository: SettingsRepository,
    private val incidentProcessor: IncidentProcessor,
    private val photosVaultExporter: PhotosVaultExporter
) : ViewModel() {

    val incidents: StateFlow<List<Incident>> = incidentRepository.observeIncidents().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    val serviceState: StateFlow<DashcamServiceState> = DashcamController.state

    private val _ringState = MutableStateFlow(HistoryRingState())
    val ringState: StateFlow<HistoryRingState> = _ringState.asStateFlow()

    private val _openIncidentEvents = MutableSharedFlow<Long>(extraBufferCapacity = 2)
    val openIncidentEvents: SharedFlow<Long> = _openIncidentEvents.asSharedFlow()

    init {
        refreshRingStats()
    }

    fun refreshRingStats() {
        viewModelScope.launch {
            _ringState.update { it.copy(isLoadingRawChunks = true) }
            val retentionDays = settingsRepository.settingsFlow.first().retentionDays
            val recoveredCount = runCatching {
                incidentRepository.recoverOrphanedIncidentFiles(
                    photosVaultExporter = photosVaultExporter,
                    retentionDays = retentionDays
                )
            }.getOrDefault(0)
            val activePath = DashcamController.state.value.activeChunkFilePath
            val activeFile = activePath.takeIf { it.isNotBlank() }?.let { File(it) }
            val chunks = rollingBufferManager.listRawDriveChunks(activeFile)
            val unscanned = rollingBufferManager.getUnscannedCompletedChunks(activeFile).size
            val usedMb = (rollingBufferManager.currentRingUsageBytes() / (1024L * 1024L)).toInt()
            _ringState.update {
                it.copy(
                    unscannedChunks = unscanned,
                    ringUsedMb = usedMb,
                    rawChunks = chunks,
                    isLoadingRawChunks = false,
                    scanMessage = if (recoveredCount > 0) {
                        "Recovered $recoveredCount previously recorded clip(s) from device storage."
                    } else {
                        it.scanMessage
                    }
                )
            }
        }
    }

    fun loadSidecarSamples(chunkFile: File, onLoaded: (List<TelemetrySidecarStore.TelemetrySample>) -> Unit) {
        viewModelScope.launch {
            val samples = withContext(Dispatchers.IO) {
                TelemetrySidecarStore.readSamples(TelemetrySidecarStore.sidecarFileFor(chunkFile))
            }
            onLoaded(samples)
        }
    }

    fun togglePinRawChunk(chunk: RawDriveChunk) {
        if (chunk.isActivelyRecording) return
        viewModelScope.launch(Dispatchers.IO) {
            if (chunk.isPinned) {
                rollingBufferManager.unpinChunk(chunk.file)
            } else {
                rollingBufferManager.pinChunk(chunk.file)
            }
            refreshRingStats()
            _ringState.update {
                it.copy(
                    scanMessage = if (chunk.isPinned) {
                        "Clip unlocked — will follow normal ring rollover."
                    } else {
                        "Clip pinned — protected from automatic ring overwrite."
                    }
                )
            }
        }
    }

    fun exportRawChunkToPhotos(chunk: RawDriveChunk) {
        if (chunk.isActivelyRecording) return
        viewModelScope.launch {
            val uri = photosVaultExporter.exportVideoToPhotos(chunk.file)
            _ringState.update {
                it.copy(
                    scanMessage = if (uri.isNotBlank()) {
                        "Full drive clip saved to Google Photos (DCIM/RoadWatch)."
                    } else {
                        "Unable to export clip to Photos."
                    }
                )
            }
        }
    }

    fun deleteRawChunk(chunk: RawDriveChunk) {
        if (chunk.isActivelyRecording) return
        viewModelScope.launch(Dispatchers.IO) {
            rollingBufferManager.deleteRawChunk(chunk.file)
            refreshRingStats()
            _ringState.update { it.copy(scanMessage = "Raw drive clip deleted.") }
        }
    }

    /**
     * Extracts [targetOffsetMs - 15s .. targetOffsetMs + 10s] from a raw drive segment,
     * attaches synced GPS/speed telemetry from its .jsonl sidecar, runs Plate OCR + Face + Watermark,
     * exports to Google Photos (DCIM/RoadWatch), and opens Review & WhatsApp Dispatch.
     */
    fun flagMomentFromRawChunk(chunk: RawDriveChunk, targetOffsetMs: Long) {
        if (_ringState.value.isExtractingRawFlag) return
        viewModelScope.launch {
            _ringState.update {
                it.copy(
                    isExtractingRawFlag = true,
                    extractProgress = ProcessingProgress(0, 1, "Extracting ±15s clip from recording...")
                )
            }
            runCatching {
                incidentProcessor.extractIncidentFromRawChunk(
                    chunkFile = chunk.file,
                    targetOffsetMs = targetOffsetMs,
                    onProgress = { prog ->
                        _ringState.update { it.copy(extractProgress = prog) }
                    }
                )
            }.onSuccess { result ->
                _ringState.update {
                    it.copy(
                        isExtractingRawFlag = false,
                        extractProgress = null,
                        scanMessage = if (result.plateDetected) {
                            "Flagged moment extracted • Plate: ${result.detectedPlate}"
                        } else {
                            "Flagged moment extracted & saved to Photos!"
                        }
                    )
                }
                _openIncidentEvents.tryEmit(result.incidentId)
            }.onFailure { err ->
                _ringState.update {
                    it.copy(
                        isExtractingRawFlag = false,
                        extractProgress = null,
                        scanMessage = err.localizedMessage ?: "Failed to extract clip from recording."
                    )
                }
            }
        }
    }

    fun triggerDriveRingScanNow(context: Context) {
        DriveRingScannerWorker.enqueueImmediateScan(context)
        _ringState.update {
            it.copy(
                scanMessage = if (BuildConfig.INTERNAL_TESTING) {
                    "Sensor-candidate scan requested. Stop dashcam first; cool-device and battery checks apply. No violation verdicts."
                } else "Background scan started on ${it.unscannedChunks} clip segment(s). Detected violations will appear here & in Photos."
            )
        }
    }

    /**
     * 1-Tap "Report on WhatsApp" directly from the Vault:
     * If the clip hasn't been analyzed yet, runs on-device plate/face/violation extraction first,
     * then immediately opens WhatsApp pre-loaded with the grouped evidence bundle & formatted report.
     */
    fun quickReportViaWhatsApp(context: Context, incident: Incident) {
        if (BuildConfig.INTERNAL_TESTING) {
            _ringState.update { it.copy(scanMessage = "Reporting is disabled in RoadWatch Internal. Open the clip for manual review.") }
            return
        }
        if (_ringState.value.busyIncidentId != null) return
        viewModelScope.launch {
            _ringState.update { it.copy(busyIncidentId = incident.id) }
            runCatching {
                val targetIncident = if (incident.status == IncidentStatus.PENDING_ANALYSIS) {
                    incidentProcessor.analyzePendingIncident(incident.id)
                    incidentRepository.getIncident(incident.id) ?: incident
                } else {
                    incident
                }
                val settings = settingsRepository.settingsFlow.first()
                val bundleFiles = listOf(
                    targetIncident.compositeImagePath,
                    targetIncident.plateCropPath,
                    targetIncident.faceCropPath,
                    targetIncident.videoClipPath
                ).filter { it.isNotBlank() }.map { File(it) }

                val outcome = WhatsAppDispatcher.dispatchGroupedEvidenceBundle(
                    context = context,
                    files = bundleFiles,
                    violationType = targetIncident.violationType,
                    plateNumber = targetIncident.plateNumber,
                    timestampMillis = targetIncident.timestampMillis,
                    address = targetIncident.address,
                    latitude = targetIncident.latitude,
                    longitude = targetIncident.longitude,
                    targetPhoneNumber = settings.policeWhatsAppNumber,
                    roadSideReference = targetIncident.roadSideReference
                )
                if (outcome.launched) {
                    incidentRepository.markDispatched(targetIncident.id)
                    _ringState.update {
                        it.copy(
                            busyIncidentId = null,
                            scanMessage = "Opened ${outcome.target.label} with ${outcome.attachmentCount} evidence item(s)."
                        )
                    }
                } else {
                    _ringState.update {
                        it.copy(
                            busyIncidentId = null,
                            scanMessage = outcome.errorMessage ?: "Unable to launch WhatsApp."
                        )
                    }
                }
            }.onFailure { err ->
                _ringState.update {
                    it.copy(
                        busyIncidentId = null,
                        scanMessage = err.localizedMessage ?: "Failed to prepare WhatsApp report."
                    )
                }
            }
        }
    }

    fun clearMessage() {
        _ringState.update { it.copy(scanMessage = null) }
    }

    fun deleteIncident(id: Long) {
        viewModelScope.launch {
            incidentRepository.deleteIncident(id)
        }
    }

    companion object {
        fun factory(
            incidentRepository: IncidentRepository,
            rollingBufferManager: RollingBufferManager,
            settingsRepository: SettingsRepository,
            incidentProcessor: IncidentProcessor,
            photosVaultExporter: PhotosVaultExporter
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return HistoryViewModel(
                    incidentRepository = incidentRepository,
                    rollingBufferManager = rollingBufferManager,
                    settingsRepository = settingsRepository,
                    incidentProcessor = incidentProcessor,
                    photosVaultExporter = photosVaultExporter
                ) as T
            }
        }
    }
}
