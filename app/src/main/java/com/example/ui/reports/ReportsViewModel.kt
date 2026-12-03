package com.example.ui.reports

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ai.SafetyLocatorResult
import com.example.data.auth.SessionState
import com.example.data.auth.ownerUserId
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.data.pdf.ExportedAuditPdf
import com.example.data.pdf.PdfPassphrasePolicy
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.PrivacyPostureCalculator
import com.example.di.AppContainer
import com.example.util.uppercaseUs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface PdfExportUiState {
    data object Idle : PdfExportUiState
    data object Exporting : PdfExportUiState
    data class Ready(val report: ExportedAuditPdf, val shareIntent: Intent) : PdfExportUiState
    data class Error(val message: String) : PdfExportUiState
}

data class ReportsUiState(
    val allLogs: List<ScanLog> = emptyList(),
    val filteredLogs: List<ScanLog> = emptyList(),
    val activeFilter: String = "all",
    val privacyPostureScore: Int = 100,
    val defaultRoomName: String = PreferencesRepository.DEFAULT_ROOM_NAME,
    val auditorLabel: String = "Local Guest Inspector",
    val showEditorDialog: Boolean = false,
    val editingLog: ScanLog? = null,
    val pendingDeleteLog: ScanLog? = null,
    val showPdfDialog: Boolean = false,
    val pdfExportState: PdfExportUiState = PdfExportUiState.Idle,
    val locatorQuery: String = "",
    val isSearchingLocator: Boolean = false,
    val locatorResult: SafetyLocatorResult? = null,
    val locatorError: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class ReportsViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReportsUiState())
    val uiState: StateFlow<ReportsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            container.preferencesRepository.preferencesFlow.collectLatest { prefs ->
                _uiState.update { it.copy(defaultRoomName = prefs.defaultRoomName) }
            }
        }

        viewModelScope.launch {
            container.authSessionRepository.sessionState.collectLatest { session ->
                val label = when (session) {
                    is SessionState.Authenticated -> session.email ?: session.displayName ?: session.uid
                    SessionState.LocalGuest -> "Local Guest Inspector"
                }
                _uiState.update { it.copy(auditorLabel = label) }
            }
        }

        viewModelScope.launch {
            container.authSessionRepository.sessionState
                .flatMapLatest { session ->
                    container.scanLogStore.observeLogs(session.ownerUserId)
                }
                .collectLatest { logs ->
                    _uiState.update { state ->
                        state.copy(
                            allLogs = logs,
                            filteredLogs = applyFilter(logs, state.activeFilter),
                            privacyPostureScore = PrivacyPostureCalculator.calculateScore(logs)
                        )
                    }
                }
        }
    }

    fun selectFilter(filterKey: String) {
        _uiState.update { state ->
            state.copy(
                activeFilter = filterKey,
                filteredLogs = applyFilter(state.allLogs, filterKey)
            )
        }
    }

    fun openAddManualDialog() {
        _uiState.update { it.copy(showEditorDialog = true, editingLog = null) }
    }

    fun openEditDialog(log: ScanLog) {
        _uiState.update { it.copy(showEditorDialog = true, editingLog = log) }
    }

    fun dismissEditorDialog() {
        _uiState.update { it.copy(showEditorDialog = false, editingLog = null) }
    }

    fun saveLogFromEditor(
        title: String,
        roomLocation: String,
        detectionType: DetectionType,
        threatLevel: ThreatLevel,
        status: ScanLogStatus,
        notes: String
    ) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            container.postStatusMessage("Finding title cannot be empty.")
            return
        }
        val cleanRoom = roomLocation.trim().ifEmpty { _uiState.value.defaultRoomName }
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val editing = _uiState.value.editingLog

        viewModelScope.launch {
            if (editing == null) {
                val created = ScanLog.create(
                    userId = ownerId,
                    title = cleanTitle,
                    detectionType = detectionType,
                    threatLevel = threatLevel,
                    status = status,
                    roomLocation = cleanRoom,
                    sensorSummary = "Manual inspector entry (${detectionType.displayLabel})",
                    aiAnalysis = "Inspector physical verification",
                    confidenceScore = 100,
                    peakMagnitudeUt = null,
                    signalStrengthDbm = null,
                    macOrBssid = null,
                    notes = notes.trim(),
                    createdAtEpochMs = container.clock.wallTimeMs()
                )
                container.scanLogStore.createLog(ownerId, created).fold(
                    onSuccess = {
                        _uiState.update { it.copy(showEditorDialog = false, editingLog = null) }
                        container.postStatusMessage("Added finding \"${created.title}\".")
                    },
                    onFailure = { err ->
                        container.postStatusMessage("Failed to add finding: ${err.localizedMessage ?: "Error"}")
                    }
                )
            } else {
                container.scanLogStore.updateLog(
                    ownerUserId = ownerId,
                    logId = editing.id,
                    status = status,
                    threatLevel = threatLevel,
                    roomLocation = cleanRoom,
                    notes = notes.trim()
                ).fold(
                    onSuccess = {
                        _uiState.update { it.copy(showEditorDialog = false, editingLog = null) }
                        container.postStatusMessage("Updated finding \"${editing.title}\".")
                    },
                    onFailure = { err ->
                        container.postStatusMessage("Failed to update finding: ${err.localizedMessage ?: "Error"}")
                    }
                )
            }
        }
    }

    fun toggleResolveLog(log: ScanLog) {
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val nextStatus = if (log.statusEnum == ScanLogStatus.RESOLVED) {
            ScanLogStatus.ACTIVE
        } else {
            ScanLogStatus.RESOLVED
        }
        viewModelScope.launch {
            container.scanLogStore.updateLog(
                ownerUserId = ownerId,
                logId = log.id,
                status = nextStatus,
                threatLevel = log.threatLevelEnum,
                roomLocation = log.roomLocation,
                notes = log.notes
            ).onSuccess {
                container.postStatusMessage("Marked \"${log.title}\" as ${nextStatus.displayLabel}.")
            }
        }
    }

    fun requestDeleteLog(log: ScanLog) {
        _uiState.update { it.copy(pendingDeleteLog = log) }
    }

    fun cancelDeleteLog() {
        _uiState.update { it.copy(pendingDeleteLog = null) }
    }

    fun confirmDeleteLog() {
        val target = _uiState.value.pendingDeleteLog ?: return
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        _uiState.update { it.copy(pendingDeleteLog = null) }
        viewModelScope.launch {
            container.scanLogStore.deleteLog(ownerId, target.id).onSuccess {
                container.postStatusMessage("Deleted finding \"${target.title}\".")
            }
        }
    }

    // ---- PDF Export Flow ----
    fun openPdfDialog() {
        _uiState.update { it.copy(showPdfDialog = true, pdfExportState = PdfExportUiState.Idle) }
    }

    fun dismissPdfDialog() {
        _uiState.update { it.copy(showPdfDialog = false, pdfExportState = PdfExportUiState.Idle) }
    }

    fun exportPdf(
        facilityName: String,
        passphrase: String,
        unencryptedExplicit: Boolean
    ) {
        val cleanFacility = facilityName.trim().ifEmpty { _uiState.value.defaultRoomName }
        val policy = if (unencryptedExplicit) {
            PdfPassphrasePolicy.UnencryptedExplicit
        } else {
            if (passphrase.isBlank()) {
                _uiState.update {
                    it.copy(
                        pdfExportState = PdfExportUiState.Error(
                            "Enter a passphrase for AES-256 encryption, or explicitly opt into unencrypted export."
                        )
                    )
                }
                return
            }
            PdfPassphrasePolicy.Encrypted(passphrase)
        }

        _uiState.update { it.copy(pdfExportState = PdfExportUiState.Exporting) }
        val logsSnapshot = _uiState.value.allLogs
        val auditor = _uiState.value.auditorLabel

        viewModelScope.launch {
            container.pdfExporter.exportAuditPdf(
                logs = logsSnapshot,
                roomName = cleanFacility,
                passphrasePolicy = policy,
                auditorLabel = auditor
            ).fold(
                onSuccess = { report ->
                    val shareIntent = container.pdfExporter.createShareIntent(report)
                    _uiState.update {
                        it.copy(pdfExportState = PdfExportUiState.Ready(report, shareIntent))
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            pdfExportState = PdfExportUiState.Error(
                                err.localizedMessage ?: "PDF export failed."
                            )
                        )
                    }
                }
            )
        }
    }

    // ---- Neutral Safety Locator ----
    fun onLocatorQueryChanged(query: String) {
        _uiState.update { it.copy(locatorQuery = query, locatorError = null) }
    }

    fun searchSafetyLocator() {
        val query = _uiState.value.locatorQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(locatorError = "Enter your city, area, or address first.") }
            return
        }
        _uiState.update { it.copy(isSearchingLocator = true, locatorError = null) }
        viewModelScope.launch {
            container.visionAiPort.locateSafetyResources(query).fold(
                onSuccess = { res ->
                    _uiState.update { it.copy(isSearchingLocator = false, locatorResult = res, locatorError = null) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSearchingLocator = false,
                            locatorError = err.localizedMessage ?: "Safety resource search failed."
                        )
                    }
                }
            )
        }
    }

    private fun applyFilter(logs: List<ScanLog>, filterKey: String): List<ScanLog> {
        return when (filterKey.uppercaseUs()) {
            "ALL" -> logs
            "ACTIVE" -> logs.filter { it.statusEnum == ScanLogStatus.ACTIVE }
            "RESOLVED" -> logs.filter { it.statusEnum == ScanLogStatus.RESOLVED }
            "FALSE_POSITIVE" -> logs.filter { it.statusEnum == ScanLogStatus.FALSE_POSITIVE }
            "CRITICAL" -> logs.filter { it.threatLevelEnum == ThreatLevel.CRITICAL }
            "HIGH" -> logs.filter { it.threatLevelEnum == ThreatLevel.HIGH }
            else -> {
                val detType = DetectionType.fromCodeOrNull(filterKey)
                if (detType != null) logs.filter { it.detectionTypeEnum == detType } else logs
            }
        }
    }
}
