package com.roadwatch.app.ui.dashcam

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.roadwatch.app.data.preferences.SettingsRepository
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.ProcessingProgress
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.domain.model.ThemeMode
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.location.TelemetryTracker
import com.roadwatch.app.media.IncidentProcessor
import com.roadwatch.app.media.RollingBufferManager
import com.roadwatch.app.service.ConnectivityHelper
import com.roadwatch.app.service.DashcamController
import com.roadwatch.app.service.DashcamServiceEvent
import com.roadwatch.app.service.DashcamServiceState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ImportUiState(
    val isImporting: Boolean = false,
    val progress: ProcessingProgress? = null,
    val errorMessage: String? = null
)

sealed interface DashcamUiEvent {
    data class OpenReview(val incidentId: Long) : DashcamUiEvent
    data class ShowMessage(val message: String) : DashcamUiEvent
}

class DashcamViewModel(
    private val rollingBufferManager: RollingBufferManager,
    private val incidentProcessor: IncidentProcessor,
    private val telemetryTracker: TelemetryTracker,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    val telemetry: StateFlow<TelemetrySnapshot> = telemetryTracker.telemetry
    val serviceState: StateFlow<DashcamServiceState> = DashcamController.state

    val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AppSettings()
    )

    private val _importState = MutableStateFlow(ImportUiState())
    val importState: StateFlow<ImportUiState> = _importState.asStateFlow()

    private val _events = MutableSharedFlow<DashcamUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<DashcamUiEvent> = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            DashcamController.events.collect { svcEvent ->
                when (svcEvent) {
                    is DashcamServiceEvent.OpenReview ->
                        _events.tryEmit(DashcamUiEvent.OpenReview(svcEvent.incidentId))
                    is DashcamServiceEvent.AutoCapturedToast ->
                        _events.tryEmit(DashcamUiEvent.ShowMessage(svcEvent.message))
                }
            }
        }
    }

    fun startDashcamService(context: Context, manualOverride: Boolean = false) {
        DashcamController.startDashcam(context, manualOverride = manualOverride)
    }

    fun stopDashcamService(context: Context) {
        DashcamController.stopDashcam(context)
    }

    fun toggleEcoMode(enabled: Boolean) {
        DashcamController.setEcoMode(enabled)
    }

    fun toggleThemeQuick(currentlyDark: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateThemeMode(if (currentlyDark) ThemeMode.LIGHT else ThemeMode.DARK)
        }
    }

    fun quickTrustCurrentWifiAsHome(context: Context) {
        val wifi = ConnectivityHelper.getCurrentWifiInfo(context)
        val ssid = wifi.ssid ?: return
        viewModelScope.launch {
            settingsRepository.saveHomeWifi(ssid, wifi.bssid ?: "")
            _events.tryEmit(DashcamUiEvent.ShowMessage("Saved \"$ssid\" as Home Wi-Fi — recording paused here."))
        }
    }

    fun flagIncident(context: Context, triggerSource: TriggerSource = TriggerSource.MANUAL) {
        DashcamController.flagIncident(
            context = context,
            triggerSource = triggerSource,
            forceImmediateAnpr = false
        )
    }

    fun reportPriorityAccident(context: Context) {
        DashcamController.reportPriorityAccident(
            context = context,
            triggerSource = TriggerSource.ACCIDENT_EMERGENCY
        )
    }

    fun importAndProcessVideo(uri: Uri) {
        if (_importState.value.isImporting) return
        val snapshot = telemetryTracker.currentSnapshot()

        viewModelScope.launch {
            _importState.update {
                it.copy(
                    isImporting = true,
                    progress = ProcessingProgress(0, 1, "Importing external dashcam video..."),
                    errorMessage = null
                )
            }

            runCatching {
                val importedFile = rollingBufferManager.importExternalVideo(uri)
                incidentProcessor.processVideoIncident(
                    videoFile = importedFile,
                    telemetry = snapshot,
                    triggerSource = TriggerSource.IMPORTED,
                    onProgress = { progress ->
                        _importState.update { it.copy(progress = progress) }
                    }
                )
            }.onSuccess { result ->
                _importState.update { it.copy(isImporting = false, progress = null) }
                _events.tryEmit(DashcamUiEvent.OpenReview(result.incidentId))
            }.onFailure { err ->
                _importState.update {
                    it.copy(
                        isImporting = false,
                        progress = null,
                        errorMessage = err.localizedMessage ?: "Unable to import or analyze video."
                    )
                }
            }
        }
    }

    fun clearErrors() {
        _importState.update { it.copy(errorMessage = null) }
        DashcamController.clearError()
    }

    companion object {
        fun factory(
            rollingBufferManager: RollingBufferManager,
            incidentProcessor: IncidentProcessor,
            telemetryTracker: TelemetryTracker,
            settingsRepository: SettingsRepository
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DashcamViewModel(
                    rollingBufferManager = rollingBufferManager,
                    incidentProcessor = incidentProcessor,
                    telemetryTracker = telemetryTracker,
                    settingsRepository = settingsRepository
                ) as T
            }
        }
    }
}
