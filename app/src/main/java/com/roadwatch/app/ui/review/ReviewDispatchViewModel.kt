package com.roadwatch.app.ui.review

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.data.preferences.SettingsRepository
import com.roadwatch.app.data.repository.IncidentRepository
import com.roadwatch.app.dispatch.WhatsAppDispatcher
import com.roadwatch.app.domain.anpr.IndianPlateRegexParser
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.Incident
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.ProcessingProgress
import com.roadwatch.app.domain.model.ViolationType
import com.roadwatch.app.domain.report.ReportFormatter
import com.roadwatch.app.location.TelemetryTracker
import com.roadwatch.app.media.IncidentProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

data class ReviewDispatchUiState(
    val isLoading: Boolean = true,
    val incident: Incident? = null,
    val editedPlate: String = "",
    val editedAddress: String = "",
    val isPlateFormatValid: Boolean = false,
    val selectedViolation: ViolationType = if (BuildConfig.INTERNAL_TESTING) {
        ViolationType.UNREVIEWED
    } else {
        ViolationType.LANE_CUTTING
    },
    val targetWhatsAppNumber: String = AppSettings.DEFAULT_POLICE_WHATSAPP,
    val compositeImagePath: String = "",
    val imageVersion: Long = 0L,
    val isUpdatingComposite: Boolean = false,
    val isResolvingAddress: Boolean = false,
    val isRunningDeferredAnpr: Boolean = false,
    val anprProgress: ProcessingProgress? = null,
    val deleted: Boolean = false,
    val feedbackMessage: String? = null
) {
    val needsAnprAnalysis: Boolean
        get() = incident?.status == IncidentStatus.PENDING_ANALYSIS

    val groupedFiles: List<File>
        get() {
            val inc = incident ?: return emptyList()
            return listOf(
                compositeImagePath,
                inc.plateCropPath,
                inc.faceCropPath,
                inc.videoClipPath
            ).filter { it.isNotBlank() }
                .map { File(it) }
                .filter { it.exists() && it.length() > 0L }
                .distinctBy { it.absolutePath }
        }

    val formattedReportPreview: String
        get() {
            val inc = incident ?: return ""
            if (BuildConfig.INTERNAL_TESTING) {
                return "INTERNAL EVIDENCE - MANUAL REVIEW REQUIRED\n" +
                    "Plate candidate: ${editedPlate.ifBlank { "Unreadable" }}\n" +
                    "Incident location note (not verified frame GPS): ${editedAddress.ifBlank { "Unavailable" }}\n" +
                    "Speed and traffic offence not established. External reporting disabled."
            }
            return ReportFormatter.formatWhatsAppReport(
                violationType = selectedViolation,
                plateNumber = editedPlate,
                timestampMillis = inc.timestampMillis,
                address = editedAddress.ifBlank { inc.address },
                latitude = inc.latitude,
                longitude = inc.longitude,
                roadSideReference = inc.roadSideReference
            )
        }
}

class ReviewDispatchViewModel(
    private val incidentId: Long,
    private val incidentRepository: IncidentRepository,
    private val settingsRepository: SettingsRepository,
    private val incidentProcessor: IncidentProcessor,
    private val telemetryTracker: TelemetryTracker
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReviewDispatchUiState())
    val uiState: StateFlow<ReviewDispatchUiState> = _uiState.asStateFlow()

    private var initialPlateOnComposite: String = ""
    private var initialAddressOnComposite: String = ""

    init {
        viewModelScope.launch {
            val settings = settingsRepository.settingsFlow.first()
            val incident = incidentRepository.getIncident(incidentId)
            if (incident == null) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        feedbackMessage = "Incident record not found."
                    )
                }
            } else {
                initialPlateOnComposite = incident.plateNumber
                initialAddressOnComposite = incident.address
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        incident = incident,
                        editedPlate = incident.plateNumber,
                        editedAddress = incident.address,
                        isPlateFormatValid = IndianPlateRegexParser.isValidPlateFormat(incident.plateNumber),
                        selectedViolation = if (BuildConfig.INTERNAL_TESTING) {
                            ViolationType.UNREVIEWED
                        } else {
                            incident.violationType
                        },
                        targetWhatsAppNumber = settings.policeWhatsAppNumber,
                        compositeImagePath = incident.compositeImagePath,
                        imageVersion = System.currentTimeMillis(),
                        feedbackMessage = if (BuildConfig.INTERNAL_TESTING &&
                            incident.status == IncidentStatus.PENDING_ANALYSIS
                        ) incident.aiViolationReason else null
                    )
                }
            }
        }
    }

    fun runDeferredAnprAnalysis() {
        val inc = _uiState.value.incident ?: return
        if (_uiState.value.isRunningDeferredAnpr) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRunningDeferredAnpr = true,
                    anprProgress = ProcessingProgress(
                        0, 1,
                        if (BuildConfig.INTERNAL_TESTING) "Checking resources for bounded review..."
                        else "Extracting frames at 2 FPS..."
                    )
                )
            }
            try {
                val result = incidentProcessor.analyzePendingIncident(
                    incidentId = inc.id,
                    onProgress = { prog ->
                        _uiState.update { it.copy(anprProgress = prog) }
                    }
                )
                val refreshed = incidentRepository.getIncident(inc.id)
                val plateText = refreshed?.plateNumber ?: ""
                val resolvedAddr = refreshed?.address ?: inc.address
                initialPlateOnComposite = plateText
                initialAddressOnComposite = resolvedAddr
                val faceNote = if (!refreshed?.faceCropPath.isNullOrBlank()) " + Face detected" else ""
                _uiState.update {
                    it.copy(
                        incident = refreshed,
                        editedPlate = plateText,
                        editedAddress = resolvedAddr,
                        selectedViolation = if (BuildConfig.INTERNAL_TESTING) {
                            it.selectedViolation
                        } else {
                            refreshed?.violationType ?: it.selectedViolation
                        },
                        isPlateFormatValid = IndianPlateRegexParser.isValidPlateFormat(plateText),
                        compositeImagePath = result.compositeImagePath,
                        imageVersion = System.currentTimeMillis(),
                        feedbackMessage = if (result.plateDetected) {
                            "Grouped evidence ready: ${result.detectedPlate}$faceNote"
                        } else {
                            "Plate unreadable — enter manually$faceNote"
                        }
                    )
                }
            } catch (timeout: TimeoutCancellationException) {
                if (!BuildConfig.INTERNAL_TESTING) throw timeout
                _uiState.update {
                    it.copy(feedbackMessage = "Analysis time budget reached. The saved raw clip remains available for retry.")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(
                        feedbackMessage = err.localizedMessage?.takeIf { message -> message.isNotBlank() }
                            ?: "Analysis failed or was deferred. Please try again."
                    )
                }
            } finally {
                _uiState.update { it.copy(isRunningDeferredAnpr = false, anprProgress = null) }
            }
        }
    }

    fun resolveOfflineAddressNow() {
        val inc = _uiState.value.incident ?: return
        if (inc.latitude == 0.0 && inc.longitude == 0.0) {
            _uiState.update { it.copy(feedbackMessage = "No GPS coordinates stored — enter location manually.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isResolvingAddress = true) }
            val resolved = telemetryTracker.resolveAddressOnline(inc.latitude, inc.longitude)
            if (!resolved.isNullOrBlank()) {
                incidentRepository.updateIncidentDetails(
                    id = inc.id,
                    plateNumber = _uiState.value.editedPlate,
                    violationType = _uiState.value.selectedViolation,
                    address = resolved
                )
                val refreshed = incidentRepository.getIncident(inc.id)
                _uiState.update {
                    it.copy(
                        incident = refreshed,
                        editedAddress = resolved,
                        isResolvingAddress = false,
                        feedbackMessage = "Resolved street address: $resolved"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isResolvingAddress = false,
                        feedbackMessage = "Still offline — you can type the landmark/road manually."
                    )
                }
            }
        }
    }

    fun onAddressChanged(newAddress: String) {
        _uiState.update { it.copy(editedAddress = newAddress.take(120)) }
    }

    fun dismissAndDeleteIncident() {
        val inc = _uiState.value.incident ?: return
        viewModelScope.launch {
            incidentRepository.deleteIncident(inc.id)
            _uiState.update { it.copy(deleted = true) }
        }
    }

    fun toggleProtected() {
        val inc = _uiState.value.incident ?: return
        val newProtected = !inc.isProtected
        viewModelScope.launch {
            incidentRepository.setProtected(inc.id, newProtected)
            val refreshed = incidentRepository.getIncident(inc.id)
            _uiState.update {
                it.copy(
                    incident = refreshed ?: inc.copy(isProtected = newProtected),
                    feedbackMessage = if (newProtected) {
                        "Clip protected — exempt from automatic 7-day deletion."
                    } else {
                        "Protection removed — follows normal auto-delete schedule."
                    }
                )
            }
        }
    }

    fun onPlateChanged(newValue: String) {
        val cleaned = newValue.uppercase(Locale.US).filter {
            it in 'A'..'Z' || it in '0'..'9' || it == ' ' || it == '-'
        }.take(16)

        _uiState.update {
            it.copy(
                editedPlate = cleaned,
                isPlateFormatValid = IndianPlateRegexParser.isValidPlateFormat(cleaned)
            )
        }
    }

    fun onViolationSelected(violationType: ViolationType) {
        _uiState.update { it.copy(selectedViolation = violationType) }
        persistDraftChanges()
    }

    fun onTargetNumberChanged(number: String) {
        val cleaned = number.filter { it.isDigit() || it == '+' || it == ' ' || it == '-' }.take(18)
        _uiState.update { it.copy(targetWhatsAppNumber = cleaned) }
    }

    fun restampCompositeWithCurrentEdits() {
        val state = _uiState.value
        val inc = state.incident ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingComposite = true) }
            val updatedPath = incidentProcessor.restampCompositeImage(
                incident = inc,
                updatedPlate = state.editedPlate,
                updatedAddress = state.editedAddress.ifBlank { inc.address }
            )
            if (updatedPath != null) {
                initialPlateOnComposite = state.editedPlate
                initialAddressOnComposite = state.editedAddress
                incidentRepository.updateIncidentDetails(
                    id = inc.id,
                    plateNumber = state.editedPlate,
                    violationType = state.selectedViolation,
                    address = state.editedAddress,
                    compositeImagePath = updatedPath
                )
                val refreshed = incidentRepository.getIncident(inc.id)
                _uiState.update {
                    it.copy(
                        incident = refreshed,
                        compositeImagePath = updatedPath,
                        imageVersion = System.currentTimeMillis(),
                        isUpdatingComposite = false,
                        feedbackMessage = "Composite evidence re-stamped."
                    )
                }
            } else {
                incidentRepository.updateIncidentDetails(
                    id = inc.id,
                    plateNumber = state.editedPlate,
                    violationType = state.selectedViolation,
                    address = state.editedAddress
                )
                _uiState.update {
                    it.copy(isUpdatingComposite = false, feedbackMessage = "Saved edits.")
                }
            }
        }
    }

    /**
     * Dispatches the full grouped evidence bundle (Composite + Plate Zoom + Face Photo + Video)
     * in one WhatsApp report.
     */
    fun dispatchGroupedBundleViaWhatsApp(context: Context) {
        if (blockInternalDispatch()) return
        val state = _uiState.value
        val inc = state.incident ?: return

        viewModelScope.launch {
            val activeCompositePath = ensureCompositeUpToDate(state, inc)
            val bundleFiles = listOf(
                activeCompositePath,
                inc.plateCropPath,
                inc.faceCropPath,
                inc.videoClipPath
            ).filter { it.isNotBlank() }.map { File(it) }

            val outcome = WhatsAppDispatcher.dispatchGroupedEvidenceBundle(
                context = context,
                files = bundleFiles,
                violationType = state.selectedViolation,
                plateNumber = state.editedPlate,
                timestampMillis = inc.timestampMillis,
                address = state.editedAddress.ifBlank { inc.address },
                latitude = inc.latitude,
                longitude = inc.longitude,
                targetPhoneNumber = state.targetWhatsAppNumber,
                roadSideReference = inc.roadSideReference
            )

            handleDispatchOutcome(inc, outcome)
        }
    }

    fun dispatchImageViaWhatsApp(context: Context) {
        if (blockInternalDispatch()) return
        val state = _uiState.value
        val inc = state.incident ?: return

        viewModelScope.launch {
            val activeCompositePath = ensureCompositeUpToDate(state, inc)
            val outcome = WhatsAppDispatcher.dispatchEvidenceImage(
                context = context,
                compositeImageFile = File(activeCompositePath),
                violationType = state.selectedViolation,
                plateNumber = state.editedPlate,
                timestampMillis = inc.timestampMillis,
                address = state.editedAddress.ifBlank { inc.address },
                latitude = inc.latitude,
                longitude = inc.longitude,
                targetPhoneNumber = state.targetWhatsAppNumber,
                roadSideReference = inc.roadSideReference
            )
            handleDispatchOutcome(inc, outcome)
        }
    }

    fun dispatchVideoViaWhatsApp(context: Context) {
        if (blockInternalDispatch()) return
        val state = _uiState.value
        val inc = state.incident ?: return

        viewModelScope.launch {
            incidentRepository.updateIncidentDetails(
                id = inc.id,
                plateNumber = state.editedPlate,
                violationType = state.selectedViolation,
                address = state.editedAddress
            )
            val outcome = WhatsAppDispatcher.dispatchVideoClip(
                context = context,
                videoClipFile = File(inc.videoClipPath),
                violationType = state.selectedViolation,
                plateNumber = state.editedPlate,
                timestampMillis = inc.timestampMillis,
                address = state.editedAddress.ifBlank { inc.address },
                latitude = inc.latitude,
                longitude = inc.longitude,
                targetPhoneNumber = state.targetWhatsAppNumber,
                roadSideReference = inc.roadSideReference
            )
            handleDispatchOutcome(inc, outcome)
        }
    }

    private fun blockInternalDispatch(): Boolean {
        if (!BuildConfig.INTERNAL_TESTING) return false
        _uiState.update {
            it.copy(feedbackMessage = "WhatsApp and police reporting are disabled in internal testing.")
        }
        return true
    }

    private suspend fun ensureCompositeUpToDate(state: ReviewDispatchUiState, inc: Incident): String {
        var activeCompositePath = state.compositeImagePath
        val editsChanged = state.editedPlate.trim() != initialPlateOnComposite.trim() ||
            state.editedAddress.trim() != initialAddressOnComposite.trim()

        if (editsChanged && inc.sourceFramePath.isNotBlank()) {
            _uiState.update { it.copy(isUpdatingComposite = true) }
            val updatedPath = incidentProcessor.restampCompositeImage(
                incident = inc,
                updatedPlate = state.editedPlate,
                updatedAddress = state.editedAddress.ifBlank { inc.address }
            )
            if (updatedPath != null) {
                activeCompositePath = updatedPath
                initialPlateOnComposite = state.editedPlate
                initialAddressOnComposite = state.editedAddress
            }
            _uiState.update {
                it.copy(
                    compositeImagePath = activeCompositePath,
                    imageVersion = System.currentTimeMillis(),
                    isUpdatingComposite = false
                )
            }
        }

        incidentRepository.updateIncidentDetails(
            id = inc.id,
            plateNumber = state.editedPlate,
            violationType = state.selectedViolation,
            address = state.editedAddress,
            compositeImagePath = activeCompositePath
        )
        return activeCompositePath
    }

    private suspend fun handleDispatchOutcome(
        inc: Incident,
        outcome: WhatsAppDispatcher.DispatchOutcome
    ) {
        if (outcome.launched) {
            incidentRepository.markDispatched(inc.id)
            val updatedIncident = incidentRepository.getIncident(inc.id)
            _uiState.update {
                it.copy(
                    incident = updatedIncident ?: inc.copy(status = IncidentStatus.DISPATCHED),
                    feedbackMessage = "Opened ${outcome.target.label} with ${outcome.attachmentCount} grouped evidence item(s)."
                )
            }
        } else {
            _uiState.update {
                it.copy(feedbackMessage = outcome.errorMessage ?: "Dispatch failed.")
            }
        }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }

    private fun persistDraftChanges() {
        val state = _uiState.value
        val inc = state.incident ?: return
        viewModelScope.launch {
            incidentRepository.updateIncidentDetails(
                id = inc.id,
                plateNumber = state.editedPlate,
                violationType = state.selectedViolation,
                address = state.editedAddress
            )
        }
    }

    companion object {
        fun factory(
            incidentId: Long,
            incidentRepository: IncidentRepository,
            settingsRepository: SettingsRepository,
            incidentProcessor: IncidentProcessor,
            telemetryTracker: TelemetryTracker
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ReviewDispatchViewModel(
                    incidentId = incidentId,
                    incidentRepository = incidentRepository,
                    settingsRepository = settingsRepository,
                    incidentProcessor = incidentProcessor,
                    telemetryTracker = telemetryTracker
                ) as T
            }
        }
    }
}
