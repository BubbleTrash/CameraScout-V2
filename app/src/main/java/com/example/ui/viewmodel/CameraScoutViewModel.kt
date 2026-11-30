package com.example.ui.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.GroundedIntelResult
import com.example.data.model.MagneticAnomalyEvent
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.ScanLog
import com.example.data.model.ScannerFilterMode
import com.example.data.model.SensorSnapshot
import com.example.data.model.UltrasonicSonarMode
import com.example.data.model.WirelessSignalItem
import com.example.data.network.NetworkReconnectSource
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.UserPreferences
import com.example.data.repository.CustomSignatureCloudSyncPort
import com.example.data.repository.ScanLogRepository
import com.example.data.repository.SignatureCloudSyncState
import com.example.data.repository.SignatureSyncCoordinator
import com.example.data.sensors.DeviceTelemetryManager
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.DeviceSignatureMatcher
import com.example.util.EncryptedPdfAuditExporter
import com.example.util.FrameMotionGate
import com.example.util.GeneratedAuditReport
import com.example.util.LiveObjectFusionEngine
import com.example.util.OpticalHotspotTracker
import com.example.util.TemporalDetectionConfirmer
import kotlin.math.abs
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale

sealed interface LogsUiState {
    data object Loading : LogsUiState
    data class Success(val logs: List<ScanLog>) : LogsUiState
    data class Error(val message: String) : LogsUiState
}

sealed interface AiScanUiState {
    data object Idle : AiScanUiState
    data object Analyzing : AiScanUiState
    data class Success(val summary: String, val devices: List<AiRecognizedDevice>) : AiScanUiState
    data class Error(val message: String) : AiScanUiState
}

sealed interface GroundedLookupUiState {
    data object Idle : GroundedLookupUiState
    data object Loading : GroundedLookupUiState
    data class Success(val result: GroundedIntelResult) : GroundedLookupUiState
    data class Error(val message: String) : GroundedLookupUiState
}

sealed interface PdfExportUiState {
    data object Idle : PdfExportUiState
    data object Exporting : PdfExportUiState
    data class Ready(val report: GeneratedAuditReport) : PdfExportUiState
    data class Error(val message: String) : PdfExportUiState
}

class CameraScoutViewModel(
    private val repository: ScanLogRepository,
    private val preferencesRepository: PreferencesRepository,
    private val telemetryManager: DeviceTelemetryManager,
    private val aiService: AiObjectRecognitionService,
    private val signatureRepository: DeviceSignatureRepository,
    private val currentUserId: String,
    customSignatureCloudRepository: CustomSignatureCloudSyncPort? = null,
    networkReconnectSource: NetworkReconnectSource? = null
) : ViewModel() {

    private val signatureSyncCoordinator = SignatureSyncCoordinator(
        localRepository = signatureRepository,
        cloudPort = customSignatureCloudRepository,
        currentUserId = currentUserId,
        networkReconnectSource = networkReconnectSource
    )
    private val opticalHotspotTracker = OpticalHotspotTracker()
    private val windowRetentionEngine = DetectionWindowRetentionEngine(maxRetainedTrackedWindows = 6)
    private val temporalConfirmer = TemporalDetectionConfirmer()
    private val frameMotionGate = FrameMotionGate()

    val signatureCloudSyncState: StateFlow<SignatureCloudSyncState> = signatureSyncCoordinator.syncState

    init {
        signatureSyncCoordinator.start(viewModelScope)
        telemetryManager.proximityLightSensorManager.setAlertCallback { intensity ->
            val prefs = preferences.value
            telemetryManager.triggerAlertFeedback(
                enableAudio = prefs.audioGeigerEnabled,
                enableHaptic = prefs.hapticFeedbackEnabled,
                intensityRatio = intensity
            )
        }
        viewModelScope.launch {
            preferencesRepository.aiDetectorSettingsFlow
                .catch { Log.e(TAG, "Failed reading persisted AI settings", it) }
                .collect { persisted ->
                    _aiDetectorSettings.value = persisted
                }
        }
        viewModelScope.launch {
            preferencesRepository.preferencesFlow
                .catch { Log.e(TAG, "Failed reading persisted user preferences", it) }
                .collect { prefs ->
                    telemetryManager.proximityLightSensorManager.setSensitivity(prefs.proximitySensitivity)
                }
        }
    }

    val allDeviceSignatures: StateFlow<List<DeviceSignatureEntity>> = signatureRepository.allSignatures
        .catch { emit(DeviceSignatureCatalog.defaultSignatures) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = DeviceSignatureCatalog.defaultSignatures
        )

    val activeDeviceSignatures: StateFlow<List<DeviceSignatureEntity>> = signatureRepository.activeSignatures
        .catch { emit(DeviceSignatureCatalog.defaultSignatures) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = DeviceSignatureCatalog.defaultSignatures
        )

    // 500ms lightweight clock used strictly while UI observes live detection windows so on-screen
    // detection overlays expire cleanly after `settings.detectionWindowDurationSec`.
    private val windowClockUptimeMs: StateFlow<Long> = flow {
        while (true) {
            emit(SystemClock.uptimeMillis())
            delay(500L)
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(2000L),
        initialValue = SystemClock.uptimeMillis()
    )

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = UserPreferences(hasCompletedOnboarding = true)
        )

    private val _manualOnboardingTrigger = MutableStateFlow(false)
    val manualOnboardingTrigger: StateFlow<Boolean> = _manualOnboardingTrigger.asStateFlow()

    // Real-time cloud logs with mandatory two-tier Flow error unwrapping
    val logsState: StateFlow<LogsUiState> = repository.observeScanLogs(currentUserId)
        .map<List<ScanLog>, LogsUiState> { LogsUiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.e(TAG, "Failed to observe scan logs", rootError)
            emit(LogsUiState.Error(rootError.message ?: "Unable to sync cloud scan logs"))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = LogsUiState.Loading
        )

    private val _probeOffsetUt = MutableStateFlow(0f)
    val probeOffsetUt: StateFlow<Float> = _probeOffsetUt.asStateFlow()

    val sensorTelemetry: StateFlow<SensorSnapshot> = combine(
        telemetryManager.observeSensorTelemetry(),
        telemetryManager.magnetometerSensorManager.telemetryState,
        _probeOffsetUt
    ) { baseSnapshot, magState, probeOffset ->
        baseSnapshot.copy(
            magneticX = magState.filteredX,
            magneticY = magState.filteredY,
            magneticZ = magState.filteredZ,
            rawMagneticX = magState.rawX,
            rawMagneticY = magState.rawY,
            rawMagneticZ = magState.rawZ,
            magnitudeUt = magState.magnitudeUt,
            baselineUt = magState.baselineUt,
            deltaUt = magState.deltaUt,
            vectorDisplacementUt = magState.vectorDisplacementUt,
            peakMagnitudeUt = magState.peakMagnitudeUt,
            gradientUtPerSec = magState.gradientUtPerSec,
            acRippleRmsUt = magState.acRippleRmsUt,
            dominantAxis = magState.dominantAxis,
            estimatedDistanceCm = magState.estimatedDistanceCm,
            signatureType = magState.signatureType,
            sensorAccuracyLabel = magState.sensorAccuracyLabel,
            uncalibratedBiasMagnitude = magState.uncalibratedBiasUt,
            isInteractiveProbeActive = probeOffset > 0.5f
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = SensorSnapshot()
    )

    val magneticAnomalyEvents: StateFlow<List<MagneticAnomalyEvent>> =
        telemetryManager.magneticAnomalyEvents

    val proximityDetectionState: StateFlow<ProximityDetectionState> =
        telemetryManager.proximityDetectionState

    val proximityAnomalyEvents: StateFlow<List<ProximityAnomalyEvent>> =
        telemetryManager.proximityAnomalyEvents

    private val _sensorRadarSelectedTab = MutableStateFlow(0)
    val sensorRadarSelectedTab: StateFlow<Int> = _sensorRadarSelectedTab.asStateFlow()

    private val _useFrontCamera = MutableStateFlow(false)
    val useFrontCamera: StateFlow<Boolean> = _useFrontCamera.asStateFlow()

    private val _filterMode = MutableStateFlow(ScannerFilterMode.OMNI_ELECTRONICS)
    val filterMode: StateFlow<ScannerFilterMode> = _filterMode.asStateFlow()

    private val _cameraZoomRatio = MutableStateFlow(1.0f)
    val cameraZoomRatio: StateFlow<Float> = _cameraZoomRatio.asStateFlow()

    private val _maxSupportedZoomRatio = MutableStateFlow(5.0f)
    val maxSupportedZoomRatio: StateFlow<Float> = _maxSupportedZoomRatio.asStateFlow()

    private val _flashlightTorchEnabled = MutableStateFlow(false)
    val flashlightTorchEnabled: StateFlow<Boolean> = _flashlightTorchEnabled.asStateFlow()

    private val _strobeReflectionPulse = MutableStateFlow(false)
    val strobeReflectionPulse: StateFlow<Boolean> = _strobeReflectionPulse.asStateFlow()

    private val _opticalHotspots = MutableStateFlow<List<OpticalAnomalyPoint>>(emptyList())
    val opticalHotspots: StateFlow<List<OpticalAnomalyPoint>> = _opticalHotspots.asStateFlow()

    private val _isAiCameraWindowOpen = MutableStateFlow(false)
    val isAiCameraWindowOpen: StateFlow<Boolean> = _isAiCameraWindowOpen.asStateFlow()

    private val _aiDetectorSettings = MutableStateFlow(AiDetectorSettings())
    val aiDetectorSettings: StateFlow<AiDetectorSettings> = _aiDetectorSettings.asStateFlow()

    private val _aiDetectedObjects = MutableStateFlow<List<AiRecognizedDevice>>(emptyList())
    private val _mlKitTrackedObjects = MutableStateFlow<List<AiRecognizedDevice>>(emptyList())

    private val liveTelemetryAndSettings = combine(
        _opticalHotspots,
        sensorTelemetry,
        _aiDetectorSettings,
        activeDeviceSignatures,
        windowClockUptimeMs
    ) { hotspots, magSnap, settings, activeSigs, nowMs ->
        LiveFusionContext(hotspots, magSnap, settings, activeSigs, nowMs)
    }

    val liveCombinedAiObjects: StateFlow<List<AiRecognizedDevice>> = combine(
        _aiDetectedObjects,
        _mlKitTrackedObjects,
        liveTelemetryAndSettings
    ) { geminiRawList, mlKitList, ctx ->
        LiveObjectFusionEngine.fuse(
            geminiRawList = geminiRawList,
            mlKitList = mlKitList,
            hotspots = ctx.hotspots,
            magSnap = ctx.magSnap,
            wirelessSignals = telemetryManager.wirelessSignals.value,
            settings = ctx.settings,
            activeSignatures = ctx.activeSigs,
            nowUptimeMs = ctx.nowMs
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = emptyList()
    )

    private val _aiScanState = MutableStateFlow<AiScanUiState>(AiScanUiState.Idle)
    val aiScanState: StateFlow<AiScanUiState> = _aiScanState.asStateFlow()

    private val _lastAiLatencyMs = MutableStateFlow(0L)
    val lastAiLatencyMs: StateFlow<Long> = _lastAiLatencyMs.asStateFlow()

    private val _aiCompletedScansCount = MutableStateFlow(0)
    val aiCompletedScansCount: StateFlow<Int> = _aiCompletedScansCount.asStateFlow()

    private val _isStaticScenePaused = MutableStateFlow(false)
    val isStaticScenePaused: StateFlow<Boolean> = _isStaticScenePaused.asStateFlow()

    private val _searchGroundingState = MutableStateFlow<GroundedLookupUiState>(GroundedLookupUiState.Idle)
    val searchGroundingState: StateFlow<GroundedLookupUiState> = _searchGroundingState.asStateFlow()

    private val _mapsGroundingState = MutableStateFlow<GroundedLookupUiState>(GroundedLookupUiState.Idle)
    val mapsGroundingState: StateFlow<GroundedLookupUiState> = _mapsGroundingState.asStateFlow()

    private val _pdfExportState = MutableStateFlow<PdfExportUiState>(PdfExportUiState.Idle)
    val pdfExportState: StateFlow<PdfExportUiState> = _pdfExportState.asStateFlow()

    private val _statusBannerMessage = MutableStateFlow<String?>(null)
    val statusBannerMessage: StateFlow<String?> = _statusBannerMessage.asStateFlow()

    val wirelessSignals: StateFlow<List<WirelessSignalItem>> = telemetryManager.wirelessSignals
    val isScanningNetworks: StateFlow<Boolean> = telemetryManager.isScanningNetworks

    fun openOnboardingOverlay() {
        _manualOnboardingTrigger.value = true
    }

    fun completeOnboardingOverlay() {
        _manualOnboardingTrigger.value = false
        viewModelScope.launch {
            preferencesRepository.setHasCompletedOnboarding(true)
        }
    }

    fun toggleCameraLens() {
        _useFrontCamera.value = !_useFrontCamera.value
        frameMotionGate.reset()
        temporalConfirmer.clear()
        _isStaticScenePaused.value = false
        if (_useFrontCamera.value) {
            _flashlightTorchEnabled.value = false
        }
    }

    fun setCameraZoomRatio(zoom: Float) {
        val maxZ = _maxSupportedZoomRatio.value.coerceIn(1.0f, 10.0f)
        val clamped = zoom.coerceIn(1.0f, maxZ)
        if (abs(clamped - _cameraZoomRatio.value) >= 0.1f) {
            frameMotionGate.reset()
            _isStaticScenePaused.value = false
        }
        _cameraZoomRatio.value = clamped
    }

    fun updateHardwareMaxZoomRatio(maxZoom: Float) {
        val clampedMax = maxZoom.coerceIn(1.0f, 10.0f)
        _maxSupportedZoomRatio.value = clampedMax
        if (_cameraZoomRatio.value > clampedMax) {
            _cameraZoomRatio.value = clampedMax
        }
    }

    fun setScannerFilterMode(mode: ScannerFilterMode) {
        if (mode == ScannerFilterMode.AI_OBJECT_DETECTOR) {
            _isAiCameraWindowOpen.value = true
        } else {
            if (_filterMode.value != mode) {
                frameMotionGate.reset()
                _isStaticScenePaused.value = false
            }
            _filterMode.value = mode
        }
    }

    fun openAiCameraWindow() {
        frameMotionGate.reset()
        _isStaticScenePaused.value = false
        _isAiCameraWindowOpen.value = true
    }

    fun closeAiCameraWindow() {
        frameMotionGate.reset()
        _isStaticScenePaused.value = false
        _isAiCameraWindowOpen.value = false
        if (_filterMode.value == ScannerFilterMode.AI_OBJECT_DETECTOR) {
            _filterMode.value = ScannerFilterMode.OMNI_ELECTRONICS
        }
    }

    fun updateAiDetectorSettings(transform: (AiDetectorSettings) -> AiDetectorSettings) {
        val previous = _aiDetectorSettings.value
        val updated = transform(previous)
        _aiDetectorSettings.value = updated
        if (previous.targetFilter != updated.targetFilter || previous.aiModelMode != updated.aiModelMode) {
            frameMotionGate.reset()
            temporalConfirmer.clear()
            _isStaticScenePaused.value = false
        }
        viewModelScope.launch {
            preferencesRepository.saveAiDetectorSettings(updated)
        }
    }

    fun resetAiDetectorSettings() {
        val defaults = AiDetectorSettings()
        _aiDetectorSettings.value = defaults
        viewModelScope.launch {
            preferencesRepository.saveAiDetectorSettings(defaults)
        }
        showBanner("AI camera identifier settings restored to defaults")
    }

    fun toggleDeviceSignatureActive(id: String, isActive: Boolean) {
        val isCustom = allDeviceSignatures.value.any { it.id == id && it.isCustomUserEntry }
        viewModelScope.launch(Dispatchers.IO) {
            signatureSyncCoordinator.toggleSignatureActive(id, isActive, isCustom)
        }
    }

    fun setSignatureCategoryActive(category: String, isActive: Boolean) {
        val customInCategory = allDeviceSignatures.value
            .filter { it.isCustomUserEntry && it.category == category }
        viewModelScope.launch(Dispatchers.IO) {
            signatureSyncCoordinator.setCategoryActive(category, isActive, customInCategory)
        }
        showBanner(if (isActive) "Enabled all profiles in category" else "Muted all profiles in category")
    }

    fun addCustomDeviceSignature(signature: DeviceSignatureEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            signatureSyncCoordinator.saveCustomSignature(signature)
        }
        showBanner("Saved & synced \"${signature.name}\" to visual detection database")
    }

    fun deleteCustomDeviceSignature(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            signatureSyncCoordinator.deleteCustomSignature(id)
        }
        showBanner("Removed custom device signature from device & cloud")
    }

    fun retryCustomSignatureCloudSync() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = signatureSyncCoordinator.retryPendingCloudUploads()
            result.fold(
                onSuccess = { flushed ->
                    if (flushed > 0) {
                        showBanner("Synced $flushed pending custom ${if (flushed == 1) "profile" else "profiles"} with cloud")
                    } else {
                        showBanner("Custom signature library verified with cloud")
                    }
                },
                onFailure = { err ->
                    showBanner("Cloud sync still offline: ${err.localizedMessage ?: "Check connection"}")
                }
            )
        }
    }

    fun focusScanOnSignature(signature: DeviceSignatureEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            if (!signature.isActiveInDetector) {
                signatureSyncCoordinator.toggleSignatureActive(
                    id = signature.id,
                    isActive = true,
                    isCustomEntry = signature.isCustomUserEntry
                )
            }
        }
        val isCovert = signature.category in listOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE", "TRACKER_RF_BUG")
        updateAiDetectorSettings {
            it.copy(
                enableSignatureDbMatching = true,
                targetFilter = if (isCovert) AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY else AiDetectionTargetFilter.ALL_FIXTURES
            )
        }
        _filterMode.value = when {
            signature.emitsNearIr -> ScannerFilterMode.IR_THERMAL
            signature.hasRetroReflectiveGlint -> ScannerFilterMode.LENS_REFLECTION
            else -> ScannerFilterMode.OMNI_ELECTRONICS
        }
        showBanner("Live detector tuned for ${signature.name}")
    }

    fun updateMlKitTrackedObjects(tracked: List<AiRecognizedDevice>) {
        val updated = windowRetentionEngine.updateTrackedObjects(
            tracked = tracked,
            settings = _aiDetectorSettings.value,
            nowUptimeMs = SystemClock.uptimeMillis()
        )
        if (updated.isNotEmpty() || _mlKitTrackedObjects.value.isNotEmpty()) {
            _mlKitTrackedObjects.value = updated
        }
    }

    fun toggleFlashlightTorch() {
        if (!_useFrontCamera.value) {
            _flashlightTorchEnabled.value = !_flashlightTorchEnabled.value
        }
    }

    fun toggleStrobePulse() {
        _strobeReflectionPulse.value = !_strobeReflectionPulse.value
    }

    fun updateOpticalHotspots(points: List<OpticalAnomalyPoint>) {
        val prefs = preferences.value
        val activeSens = if (_filterMode.value == ScannerFilterMode.LENS_REFLECTION) {
            prefs.glintThreshold
        } else {
            maxOf(prefs.irSensitivity, prefs.glintThreshold)
        }

        val frameResult = opticalHotspotTracker.processFrame(
            points = points,
            sensitivity = activeSens,
            nowUptimeMs = SystemClock.uptimeMillis()
        )
        if (frameResult.confirmedPoints.isNotEmpty() || _opticalHotspots.value.isNotEmpty()) {
            _opticalHotspots.value = frameResult.confirmedPoints
        }
        if (frameResult.shouldTriggerAlert) {
            telemetryManager.triggerAlertFeedback(
                enableAudio = prefs.audioGeigerEnabled,
                enableHaptic = prefs.hapticFeedbackEnabled,
                intensityRatio = 0.75f
            )
        }
    }

    fun setProbeOffsetUt(offset: Float) {
        val clamped = offset.coerceIn(0f, 220f)
        _probeOffsetUt.value = clamped
        val currentMag = telemetryManager.magnetometerSensorManager.telemetryState.value
        val updatedState = telemetryManager.magnetometerSensorManager.processRawSample(
            rawX = currentMag.rawX,
            rawY = currentMag.rawY,
            rawZ = currentMag.rawZ,
            uncalibratedBiasUt = currentMag.uncalibratedBiasUt,
            externalGainOffsetUt = clamped
        )
        val threshold = preferences.value.magneticAlertThresholdUt
        if (updatedState.magnitudeUt >= threshold || updatedState.isAnomalyDetected) {
            telemetryManager.triggerAlertFeedback(
                enableAudio = preferences.value.audioGeigerEnabled,
                enableHaptic = preferences.value.hapticFeedbackEnabled,
                intensityRatio = ((updatedState.magnitudeUt - threshold) / 120f).coerceIn(0.3f, 1.0f)
            )
        }
    }

    fun calibrateMagnetometerBaseline() {
        val current = sensorTelemetry.value.magnitudeUt
        telemetryManager.calibrateBaseline(current)
        _probeOffsetUt.value = 0f
        showBanner("3-axis magnetometer baseline calibrated at ${String.format(Locale.US, "%.1f", current)} µT")
    }

    fun resetMagnetometerPeakHold() {
        telemetryManager.resetPeakHold()
        showBanner("Magnetometer peak hold reset")
    }

    fun clearMagneticAnomalyHistory() {
        telemetryManager.clearMagneticAnomalyHistory()
        showBanner("Cleared session magnetic anomaly log")
    }

    fun selectSensorRadarTab(tabIndex: Int) {
        _sensorRadarSelectedTab.value = tabIndex.coerceIn(0, 2)
    }

    fun setProximityModuleActive(active: Boolean) {
        if (active) {
            telemetryManager.proximityLightSensorManager.startHardwareSensors()
        } else {
            telemetryManager.proximityLightSensorManager.stopSonar()
        }
    }

    fun setUltrasonicSonarMode(mode: UltrasonicSonarMode) {
        telemetryManager.proximityLightSensorManager.startHardwareSensors()
        telemetryManager.proximityLightSensorManager.setSonarMode(viewModelScope, mode)
    }

    fun calibrateProximityBaseline() {
        telemetryManager.proximityLightSensorManager.calibrateBaseline()
        showBanner("Proximity, ambient light, and ultrasonic noise baseline calibrated")
    }

    fun setProximitySensitivity(sensitivity: Float) {
        val clamped = sensitivity.coerceIn(0.15f, 1.0f)
        telemetryManager.proximityLightSensorManager.setSensitivity(clamped)
        viewModelScope.launch { preferencesRepository.setProximitySensitivity(clamped) }
    }

    fun clearProximityAnomalyHistory() {
        telemetryManager.proximityLightSensorManager.clearAnomalyHistory()
        showBanner("Cleared session proximity & ultrasonic anomaly log")
    }

    fun runWirelessSpectrumSweep(hasPermissions: Boolean) {
        telemetryManager.startNetworkAndBleSweep(hasPermissions)
    }

    fun runAiFrameObjectRecognition(
        bitmap: Bitmap,
        roomLocation: String,
        isContinuousBackground: Boolean = false
    ) {
        if (_aiScanState.value is AiScanUiState.Analyzing) {
            if (!bitmap.isRecycled) bitmap.recycle()
            return
        }
        val gateNowMs = SystemClock.uptimeMillis()
        val motionDecision = frameMotionGate.evaluateFrame(
            bitmap = bitmap,
            isContinuousBackground = isContinuousBackground,
            hasPendingTemporalCandidate = temporalConfirmer.hasPendingCandidates(gateNowMs),
            nowUptimeMs = gateNowMs
        )
        if (!motionDecision.shouldAnalyze) {
            _isStaticScenePaused.value = true
            if (!bitmap.isRecycled) bitmap.recycle()
            return
        }
        _isStaticScenePaused.value = false

        viewModelScope.launch {
            val startMs = SystemClock.uptimeMillis()
            _aiScanState.value = AiScanUiState.Analyzing
            try {
                val currentMag = sensorTelemetry.value.magnitudeUt + _probeOffsetUt.value
                val settings = _aiDetectorSettings.value
                val rfSummary = telemetryManager.wirelessSignals.value.take(3).joinToString("; ") {
                    "${it.nameOrSsid} (${it.rssiDbm} dBm, ${it.vendorHint})"
                }.ifBlank { "Active 2.4GHz/5GHz Wi-Fi & BLE Scan" }

                val useFastModel = when (settings.aiModelMode) {
                    AiModelPrecisionMode.GEMINI_FLASH_DEEP -> false
                    AiModelPrecisionMode.GEMINI_LITE_TURBO -> true
                    AiModelPrecisionMode.AUTO_HYBRID -> isContinuousBackground && settings.cadenceMode.useFastModel
                }

                val catalogDigest = if (settings.enableSignatureDbMatching) {
                    signatureRepository.buildVisionPromptCatalogDigest(
                        activeProfiles = activeDeviceSignatures.value,
                        targetFilterFocus = settings.targetFilter.name
                    )
                } else {
                    ""
                }

                val result = aiService.analyzeCameraFrame(
                    bitmap = bitmap,
                    roomLocation = roomLocation,
                    filterModeName = _filterMode.value.label,
                    opticalHotspotsCount = _opticalHotspots.value.size,
                    currentMagneticUt = currentMag,
                    useFastModel = useFastModel,
                    targetFilterFocus = settings.targetFilter.name,
                    cameraZoomRatio = _cameraZoomRatio.value,
                    activeWirelessSummary = rfSummary,
                    signatureCatalogDigest = catalogDigest
                )
                result.fold(
                    onSuccess = { (summary, rawDevices) ->
                        // Pass 2: Zoomed high-resolution ROI crop verification for small/distant or borderline candidates
                        val verifiedDevices = if (rawDevices.isNotEmpty()) {
                            aiService.verifySmallOrBorderlineCandidates(
                                fullBitmap = bitmap,
                                candidates = rawDevices,
                                roomLocation = roomLocation
                            )
                        } else {
                            emptyList()
                        }

                        val completedNow = SystemClock.uptimeMillis()
                        _lastAiLatencyMs.value = (completedNow - startMs).coerceAtLeast(120L)
                        _aiCompletedScansCount.value += 1

                        val catalog = allDeviceSignatures.value
                        val hydratedDevices = verifiedDevices.map { dev ->
                            val hydrated = if (settings.enableSignatureDbMatching) {
                                DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(dev, catalog)
                            } else {
                                dev
                            }
                            hydrated.copy(detectedAtUptimeMs = completedNow)
                        }

                        // Pass 3: Multi-frame temporal confirmation (high-confidence >= 80% alerts immediately;
                        // borderline continuous detections require 2 consecutive IoU >= 0.30 frames before alert/log)
                        val confirmation = temporalConfirmer.evaluateScan(
                            devices = hydratedDevices,
                            isContinuousBackground = isContinuousBackground,
                            nowUptimeMs = completedNow
                        )
                        val displayDevices = confirmation.displayDevices
                        val alertDevices = confirmation.confirmedAlertDevices

                        val resolvedSummary = when {
                            rawDevices.isNotEmpty() && displayDevices.isEmpty() ->
                                "Clear — close-up verification rejected false candidate."
                            else -> summary
                        }

                        if (displayDevices.isNotEmpty() || !settings.keepWindowsUntilCleared) {
                            _aiDetectedObjects.value = displayDevices
                        }
                        _aiScanState.value = AiScanUiState.Success(resolvedSummary, displayDevices)

                        if (settings.alertOnCovertDeviceLock && alertDevices.any {
                                it.deviceCategory in listOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE", "TRACKER_RF_BUG") ||
                                    it.threatLevel.uppercase(Locale.US) in listOf("HIGH", "CRITICAL")
                            }
                        ) {
                            val prefs = preferences.value
                            telemetryManager.triggerAlertFeedback(
                                enableAudio = prefs.audioGeigerEnabled,
                                enableHaptic = prefs.hapticFeedbackEnabled,
                                intensityRatio = 0.85f
                            )
                        }

                        val shouldAutoLog = !isContinuousBackground ||
                            (settings.autoLogCriticalThreats && alertDevices.any { it.threatLevel.uppercase(Locale.US) in listOf("HIGH", "CRITICAL") })
                        if (shouldAutoLog) {
                            alertDevices.firstOrNull()?.let { top ->
                                logDetectionToCloud(
                                    title = "AI Vision: ${top.objectName}",
                                    detectionType = "AI_OBJECT",
                                    threatLevel = top.threatLevel,
                                    roomLocation = roomLocation,
                                    sensorSummary = "Filter: ${_filterMode.value.label} | ${displayDevices.size} AI objects${top.matchedSignatureId?.let { " | DB:$it" } ?: ""}",
                                    aiAnalysis = "${top.explanation} Action: ${top.mitigationStep}",
                                    confidenceScore = top.confidence.toLong(),
                                    peakMagnitudeUt = currentMag.toDouble(),
                                    signalStrengthDbm = -48L,
                                    macOrBssid = "OPTICAL-AI-FRAME",
                                    notes = resolvedSummary
                                )
                            }
                        }
                    },
                    onFailure = { err ->
                        Log.e(TAG, "AI vision scan failed (background=$isContinuousBackground)", err)
                        // Allow immediate retry on next cycle instead of gating out after a transient network error
                        frameMotionGate.reset()
                        _aiScanState.value = AiScanUiState.Error(
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: "AI Vision scan failed. Check internet connection and retry."
                        )
                    }
                )
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    fun clearAiScanState() {
        _aiScanState.value = AiScanUiState.Idle
        _aiDetectedObjects.value = emptyList()
        _isStaticScenePaused.value = false
        windowRetentionEngine.clear()
        temporalConfirmer.clear()
        frameMotionGate.reset()
        _mlKitTrackedObjects.value = emptyList()
    }

    fun runGoogleSearchThreatLookup(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch {
            _searchGroundingState.value = GroundedLookupUiState.Loading
            val result = aiService.lookupThreatWithGoogleSearch(query.trim())
            result.fold(
                onSuccess = { _searchGroundingState.value = GroundedLookupUiState.Success(it) },
                onFailure = { err ->
                    _searchGroundingState.value = GroundedLookupUiState.Error(
                        err.localizedMessage ?: "Google Search threat lookup failed."
                    )
                }
            )
        }
    }

    fun clearSearchGroundingState() {
        _searchGroundingState.value = GroundedLookupUiState.Idle
    }

    fun runGoogleMapsSafetyLookup(locationQuery: String) {
        if (locationQuery.isBlank()) return
        viewModelScope.launch {
            _mapsGroundingState.value = GroundedLookupUiState.Loading
            val result = aiService.findSafetyHelpWithGoogleMaps(locationQuery.trim())
            result.fold(
                onSuccess = { _mapsGroundingState.value = GroundedLookupUiState.Success(it) },
                onFailure = { err ->
                    _mapsGroundingState.value = GroundedLookupUiState.Error(
                        err.localizedMessage ?: "Google Maps lookup failed."
                    )
                }
            )
        }
    }

    fun clearMapsGroundingState() {
        _mapsGroundingState.value = GroundedLookupUiState.Idle
    }

    fun logDetectionToCloud(
        title: String,
        detectionType: String,
        threatLevel: String,
        roomLocation: String = preferences.value.defaultRoomName,
        sensorSummary: String,
        aiAnalysis: String,
        confidenceScore: Long = 88L,
        peakMagnitudeUt: Double = (sensorTelemetry.value.magnitudeUt + _probeOffsetUt.value).toDouble(),
        signalStrengthDbm: Long = -50L,
        macOrBssid: String = "N/A",
        notes: String = ""
    ) {
        viewModelScope.launch {
            val log = ScanLog(
                userId = currentUserId,
                title = title,
                detectionType = detectionType,
                threatLevel = threatLevel,
                status = "ACTIVE",
                roomLocation = roomLocation,
                sensorSummary = sensorSummary,
                aiAnalysis = aiAnalysis,
                confidenceScore = confidenceScore,
                peakMagnitudeUt = peakMagnitudeUt,
                signalStrengthDbm = signalStrengthDbm,
                macOrBssid = macOrBssid,
                notes = notes
            )
            val result = repository.createScanLog(log)
            if (result.isSuccess) {
                showBanner("Logged \"$title\" to encrypted cloud dossier")
            } else {
                showBanner("Cloud log failed: ${result.exceptionOrNull()?.localizedMessage ?: "Permission error"}")
            }
        }
    }

    fun updateLogEntry(
        logId: String,
        status: String,
        threatLevel: String,
        roomLocation: String,
        notes: String
    ) {
        viewModelScope.launch {
            val res = repository.updateScanLogStatusAndNotes(
                logId = logId,
                status = status,
                threatLevel = threatLevel,
                roomLocation = roomLocation,
                notes = notes
            )
            if (res.isSuccess) {
                showBanner("Updated detection status to $status")
            } else {
                showBanner("Update failed: ${res.exceptionOrNull()?.localizedMessage}")
            }
        }
    }

    fun deleteLogEntry(logId: String) {
        viewModelScope.launch {
            val res = repository.deleteScanLog(logId)
            if (res.isSuccess) {
                showBanner("Removed scan log entry")
            }
        }
    }

    fun exportEncryptedAuditPdf(
        context: Context,
        passphrase: String,
        inspectorEmail: String,
        facilityName: String
    ) {
        viewModelScope.launch {
            _pdfExportState.value = PdfExportUiState.Exporting
            val currentLogs = (logsState.value as? LogsUiState.Success)?.logs.orEmpty()
            val result = EncryptedPdfAuditExporter.generateEncryptedAuditPdf(
                context = context,
                logs = currentLogs,
                passphrase = passphrase,
                inspectorEmail = inspectorEmail,
                facilityName = facilityName,
                repository = repository,
                userId = currentUserId
            )
            result.fold(
                onSuccess = { _pdfExportState.value = PdfExportUiState.Ready(it) },
                onFailure = { e ->
                    _pdfExportState.value = PdfExportUiState.Error(
                        e.localizedMessage ?: "Failed to generate encrypted PDF report"
                    )
                }
            )
        }
    }

    fun resetPdfExportState() {
        _pdfExportState.value = PdfExportUiState.Idle
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferencesRepository.setThemeMode(mode) }
    }

    fun setIrSensitivity(value: Float) {
        viewModelScope.launch { preferencesRepository.setIrSensitivity(value) }
    }

    fun setGlintThreshold(value: Float) {
        viewModelScope.launch { preferencesRepository.setGlintThreshold(value) }
    }

    fun setMagneticThreshold(value: Float) {
        telemetryManager.setMagneticAlertThreshold(value)
        viewModelScope.launch { preferencesRepository.setMagneticThreshold(value) }
    }

    fun setAudioGeigerEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAudioGeigerEnabled(enabled) }
    }

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setHapticFeedbackEnabled(enabled) }
    }

    fun setDefaultRoomName(room: String) {
        viewModelScope.launch { preferencesRepository.setDefaultRoomName(room) }
    }

    fun dismissBanner() {
        _statusBannerMessage.value = null
    }

    private fun showBanner(msg: String) {
        _statusBannerMessage.value = msg
    }

    override fun onCleared() {
        super.onCleared()
        opticalHotspotTracker.clear()
        temporalConfirmer.clear()
        frameMotionGate.reset()
        telemetryManager.release()
    }

    private data class LiveFusionContext(
        val hotspots: List<OpticalAnomalyPoint>,
        val magSnap: SensorSnapshot,
        val settings: AiDetectorSettings,
        val activeSigs: List<DeviceSignatureEntity>,
        val nowMs: Long
    )

    private companion object {
        const val TAG = "CameraScoutVM"
    }
}
