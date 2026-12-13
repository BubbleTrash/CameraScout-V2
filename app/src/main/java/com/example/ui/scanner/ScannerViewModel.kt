package com.example.ui.scanner

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.covert.CovertEffectivePolicy
import com.example.core.covert.CovertModePolicy
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.VisionAiBackend
import com.example.data.ai.VisionTelemetryContext
import com.example.data.auth.ownerUserId
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.SignatureIdNormalizer
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.DetectionType
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ScanLog
import com.example.data.model.ScannerFilterMode
import com.example.data.model.SensorSnapshot
import com.example.data.model.ThreatLevel
import com.example.data.preferences.DebouncedPreferenceWriter
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.di.AppContainer
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.OpticalHotspotTracker
import com.example.util.TemporalDetectionConfirmer
import com.example.util.formatUs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ScannerUiState(
    val filterMode: ScannerFilterMode = ScannerFilterMode.OMNI_ELECTRONICS,
    val useFrontCamera: Boolean = false,
    val cameraZoomRatio: Float = 1.0f,
    val maxSupportedZoomRatio: Float = 4.0f,
    val flashlightTorchEnabled: Boolean = false,
    val strobeActive: Boolean = false,
    val isLiveAiPaused: Boolean = false,
    val isAnalyzingFrame: Boolean = false,
    val aiSceneSummary: String = "Point camera steadily at fixtures, vents, or outlets.",
    val fromOfflineFallback: Boolean = false,
    val lastAiLatencyMs: Long = 0L,
    val liveObjects: List<AiRecognizedDevice> = emptyList(),
    val opticalHotspots: List<OpticalAnomalyPoint> = emptyList(),
    val selectedTarget: AiRecognizedDevice? = null,
    val showTuningSheet: Boolean = false,
    val showTorchOverrideConfirm: Boolean = false,
    val pendingTorchOverrideForStrobe: Boolean = false,
    val focusedSignature: DeviceSignatureEntity? = null,
    val cameraBindError: String? = null,
    val cameraBindRetryNonce: Int = 0,
    val defaultRoomName: String = PreferencesRepository.DEFAULT_ROOM_NAME,
    val irSensitivity: Float = 0.30f,
    val glintThreshold: Float = 0.30f,
    val aiDetectorSettings: AiDetectorSettings = AiDetectorSettings(),
    val activeSignaturesCount: Int = 0,
    val covertPolicy: CovertEffectivePolicy = CovertModePolicy.evaluate(ThemeMode.TACTICAL_DARK, true),
    val magnetometerUt: Float = 0f,
    val hasMagnetometerSample: Boolean = false,
    val rfSignalsCount: Int = 0,
    val visionBackendLabel: String = "Offline Vision"
)

@OptIn(ExperimentalCoroutinesApi::class)
class ScannerViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ScannerUiState(visionBackendLabel = resolveVisionBackendLabel())
    )
    val uiState: StateFlow<ScannerUiState> = _uiState.asStateFlow()

    private val prefWriter = DebouncedPreferenceWriter(
        scope = viewModelScope,
        debounceMs = 150L,
        context = container.dispatchers.io
    )
    private val hotspotTracker = OpticalHotspotTracker()
    private val retentionEngine = DetectionWindowRetentionEngine()
    private val temporalConfirmer = TemporalDetectionConfirmer()

    private var activeSignatures: List<DeviceSignatureEntity> = emptyList()
    private var latestAiRawDevices: List<AiRecognizedDevice> = emptyList()
    private var latestMotionAnchors: List<AiRecognizedDevice> = emptyList()

    init {
        viewModelScope.launch {
            container.preferencesRepository.preferencesFlow.collectLatest { prefs ->
                _uiState.update {
                    it.copy(
                        defaultRoomName = prefs.defaultRoomName,
                        irSensitivity = prefs.irSensitivity,
                        glintThreshold = prefs.glintThreshold
                    )
                }
            }
        }

        viewModelScope.launch {
            container.preferencesRepository.aiDetectorSettingsFlow.collectLatest { settings ->
                _uiState.update { it.copy(aiDetectorSettings = settings) }
                recomputeFusedObjects()
            }
        }

        viewModelScope.launch {
            container.covertRuntimeState.collectLatest { runtime ->
                val policy = runtime.policy
                _uiState.update { state ->
                    val forceTorchOff = !policy.torchAndStrobeAllowed
                    state.copy(
                        covertPolicy = policy,
                        flashlightTorchEnabled = if (forceTorchOff) false else state.flashlightTorchEnabled,
                        strobeActive = if (forceTorchOff) false else state.strobeActive,
                        filterMode = if (policy.isCovertActive && state.filterMode == ScannerFilterMode.NATURAL) {
                            ScannerFilterMode.NIGHT_COVERT
                        } else {
                            state.filterMode
                        }
                    )
                }
            }
        }

        viewModelScope.launch {
            container.authSessionRepository.sessionState
                .flatMapLatest { session ->
                    container.deviceSignatureStore.observeActive(session.ownerUserId)
                }
                .collectLatest { sigs ->
                    activeSignatures = sigs
                    _uiState.update { it.copy(activeSignaturesCount = sigs.size) }
                    recomputeFusedObjects()
                }
        }

        viewModelScope.launch {
            container.focusedScanSignature.collectLatest { sig ->
                _uiState.update { state ->
                    if (sig == null) {
                        state.copy(focusedSignature = null)
                    } else {
                        val recommendedFilter = when {
                            sig.emitsNearIr -> ScannerFilterMode.IR_THERMAL
                            sig.hasRetroReflectiveGlint -> ScannerFilterMode.LENS_REFLECTION
                            else -> ScannerFilterMode.OMNI_ELECTRONICS
                        }
                        state.copy(
                            focusedSignature = sig,
                            filterMode = if (state.covertPolicy.isCovertActive) ScannerFilterMode.NIGHT_COVERT else recommendedFilter
                        )
                    }
                }
            }
        }

        viewModelScope.launch {
            container.magnetometerSource.telemetry.collectLatest { mag ->
                _uiState.update {
                    it.copy(
                        magnetometerUt = mag.magnitudeUt,
                        hasMagnetometerSample = mag.hasReceivedSample
                    )
                }
            }
        }

        viewModelScope.launch {
            container.wirelessScanner.wirelessSignals.collectLatest { signals ->
                _uiState.update { it.copy(rfSignalsCount = signals.size) }
            }
        }

        viewModelScope.launch {
            container.apiKeyVault.apiKeyFlow.collectLatest {
                val label = resolveVisionBackendLabel()
                _uiState.update { it.copy(visionBackendLabel = label) }
            }
        }
    }

    fun selectFilterMode(mode: ScannerFilterMode) {
        val normalized = if (mode == ScannerFilterMode.AI_OBJECT_DETECTOR) {
            ScannerFilterMode.OMNI_ELECTRONICS
        } else {
            mode
        }
        _uiState.update { it.copy(filterMode = normalized) }
    }

    fun toggleCameraLens() {
        _uiState.update { state ->
            val nextFront = !state.useFrontCamera
            state.copy(
                useFrontCamera = nextFront,
                cameraZoomRatio = 1.0f,
                flashlightTorchEnabled = if (nextFront) false else state.flashlightTorchEnabled,
                strobeActive = if (nextFront) false else state.strobeActive
            )
        }
    }

    fun setCameraZoomRatio(ratio: Float) {
        _uiState.update { state ->
            val clamped = ratio.coerceIn(1.0f, state.maxSupportedZoomRatio.coerceAtLeast(1.0f))
            state.copy(cameraZoomRatio = clamped)
        }
    }

    fun updateHardwareMaxZoomRatio(maxRatio: Float) {
        val safeMax = if (maxRatio.isNaN() || maxRatio.isInfinite()) 1.0f else maxRatio.coerceIn(1.0f, 10.0f)
        _uiState.update { state ->
            state.copy(
                maxSupportedZoomRatio = safeMax,
                cameraZoomRatio = state.cameraZoomRatio.coerceIn(1.0f, safeMax)
            )
        }
    }

    fun requestToggleTorch() {
        val state = _uiState.value
        if (state.useFrontCamera) {
            container.postStatusMessage("Rear LED torch is unavailable on the front camera.")
            return
        }
        if (state.flashlightTorchEnabled) {
            _uiState.update { it.copy(flashlightTorchEnabled = false) }
            return
        }
        if (!state.covertPolicy.torchAndStrobeAllowed) {
            _uiState.update {
                it.copy(
                    showTorchOverrideConfirm = true,
                    pendingTorchOverrideForStrobe = false
                )
            }
            return
        }
        _uiState.update { it.copy(flashlightTorchEnabled = true, strobeActive = false) }
    }

    fun requestToggleStrobe() {
        val state = _uiState.value
        if (state.useFrontCamera) {
            container.postStatusMessage("Differential torch-strobe requires the rear camera.")
            return
        }
        if (state.strobeActive) {
            _uiState.update { it.copy(strobeActive = false, flashlightTorchEnabled = false) }
            return
        }
        if (!state.covertPolicy.torchAndStrobeAllowed) {
            _uiState.update {
                it.copy(
                    showTorchOverrideConfirm = true,
                    pendingTorchOverrideForStrobe = true
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                strobeActive = true,
                flashlightTorchEnabled = false,
                filterMode = if (it.filterMode == ScannerFilterMode.NATURAL) ScannerFilterMode.LENS_REFLECTION else it.filterMode
            )
        }
    }

    fun confirmCovertTorchOverride() {
        val forStrobe = _uiState.value.pendingTorchOverrideForStrobe
        container.setTorchOverrideConfirmed(true)
        _uiState.update {
            it.copy(
                showTorchOverrideConfirm = false,
                pendingTorchOverrideForStrobe = false,
                strobeActive = forStrobe,
                flashlightTorchEnabled = !forStrobe
            )
        }
    }

    fun dismissCovertTorchOverride() {
        _uiState.update {
            it.copy(
                showTorchOverrideConfirm = false,
                pendingTorchOverrideForStrobe = false
            )
        }
    }

    fun togglePauseLiveAi() {
        _uiState.update { it.copy(isLiveAiPaused = !it.isLiveAiPaused) }
    }

    fun engageBlackoutVeil() {
        _uiState.update { it.copy(flashlightTorchEnabled = false, strobeActive = false) }
        container.setBlackoutVeilActive(true)
    }

    fun openTuningSheet() {
        _uiState.update { it.copy(showTuningSheet = true) }
    }

    fun closeTuningSheet() {
        _uiState.update { it.copy(showTuningSheet = false) }
    }

    fun selectTarget(device: AiRecognizedDevice?) {
        _uiState.update { it.copy(selectedTarget = device) }
    }

    fun clearFocusedSignature() {
        container.setFocusedScanSignature(null)
    }

    fun setCameraBindError(message: String?) {
        _uiState.update { it.copy(cameraBindError = message) }
    }

    fun retryCameraBind() {
        _uiState.update {
            it.copy(
                cameraBindError = null,
                cameraBindRetryNonce = it.cameraBindRetryNonce + 1
            )
        }
    }

    fun setIrSensitivity(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _uiState.update { it.copy(irSensitivity = clamped) }
        prefWriter.submit("ir_sens") { container.preferencesRepository.setIrSensitivity(clamped) }
    }

    fun setGlintThreshold(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _uiState.update { it.copy(glintThreshold = clamped) }
        prefWriter.submit("glint_thresh") { container.preferencesRepository.setGlintThreshold(clamped) }
    }

    fun updateAiSettings(transform: (AiDetectorSettings) -> AiDetectorSettings) {
        val updated = transform(_uiState.value.aiDetectorSettings)
        _uiState.update { it.copy(aiDetectorSettings = updated) }
        viewModelScope.launch(container.dispatchers.io) {
            container.preferencesRepository.saveAiDetectorSettings(updated)
        }
        recomputeFusedObjects()
    }

    fun resetAiSettingsToDefaults() {
        val defaults = AiDetectorSettings()
        _uiState.update { it.copy(aiDetectorSettings = defaults) }
        viewModelScope.launch(container.dispatchers.io) {
            container.preferencesRepository.resetAiDetectorSettings()
        }
        recomputeFusedObjects()
        container.postStatusMessage("Scanner AI tuning reset to defaults.")
    }

    fun onOpticalHotspotsSampled(points: List<OpticalAnomalyPoint>, isStrobeMode: Boolean) {
        val state = _uiState.value
        val activeSens = if (isStrobeMode || state.filterMode == ScannerFilterMode.LENS_REFLECTION) {
            state.glintThreshold
        } else {
            maxOf(state.irSensitivity, state.glintThreshold)
        }
        val result = hotspotTracker.processFrame(
            points = points,
            sensitivity = activeSens,
            nowUptimeMs = container.clock.uptimeMs(),
            isStrobeMode = isStrobeMode
        )
        _uiState.update { it.copy(opticalHotspots = result.confirmedPoints) }
        if (result.shouldTriggerAlert) {
            val runtime = container.covertRuntimeState.value
            container.alertFeedback.triggerAlert(
                intensityRatio = result.confirmedPoints.maxOfOrNull { it.intensity } ?: 0.90f,
                audioAllowed = runtime.policy.audioAllowed,
                hapticEnabled = runtime.userHapticEnabled
            )
        }
        recomputeFusedObjects()
    }

    fun onMotionAnchorsUpdated(anchors: List<AiRecognizedDevice>) {
        latestMotionAnchors = retentionEngine.updateTrackedObjects(
            tracked = anchors,
            settings = _uiState.value.aiDetectorSettings,
            nowUptimeMs = container.clock.uptimeMs()
        )
        recomputeFusedObjects()
    }

    fun analyzeFrameNow(bitmap: Bitmap?, isContinuousBackground: Boolean = false) {
        val state = _uiState.value
        if (state.isAnalyzingFrame) return
        val useFast = AiObjectRecognitionService.resolveUseFastModel(
            precisionMode = state.aiDetectorSettings.aiModelMode,
            cadenceMode = state.aiDetectorSettings.cadenceMode,
            isContinuousBackground = isContinuousBackground
        )
        _uiState.update { it.copy(isAnalyzingFrame = true) }

        viewModelScope.launch {
            val jpegBytes = if (bitmap != null && !bitmap.isRecycled) {
                CameraFrameCaptureBuffer.encodeBitmapToJpeg(bitmap, maxDimension = if (useFast) 896 else 1024)
            } else {
                ByteArray(0)
            }
            val mag = container.magnetometerSource.telemetry.value
            val rfSignals = container.wirelessScanner.wirelessSignals.value
            val ctx = VisionTelemetryContext(
                filterModeName = state.filterMode.name,
                opticalHotspots = state.opticalHotspots,
                currentMagneticUt = mag.magnitudeUt,
                magneticDeltaUt = mag.scalarDeltaUt,
                acRippleRmsUt = mag.stationaryHumRmsUt,
                wirelessSignals = rfSignals,
                cameraZoomRatio = state.cameraZoomRatio,
                targetFilterFocus = state.aiDetectorSettings.targetFilter.name
            )
            val digest = activeSignatures.take(12).joinToString("\n") { sig ->
                "[${sig.id}] ${sig.name} (${sig.category}): ${sig.cameraAppearance.take(80)}"
            }
            val result = container.visionAiPort.analyzeFrame(
                frameJpeg = jpegBytes,
                width = bitmap?.width ?: 1280,
                height = bitmap?.height ?: 720,
                roomLocation = state.defaultRoomName,
                telemetryContext = ctx,
                activeCatalogDigest = digest,
                useFastModel = useFast
            )
            result.fold(
                onSuccess = { frameRes ->
                    val now = container.clock.uptimeMs()
                    val stamped = frameRes.devices.map { it.copy(detectedAtUptimeMs = now) }
                    val confirmed = temporalConfirmer.evaluateScan(
                        devices = stamped,
                        isContinuousBackground = isContinuousBackground,
                        nowUptimeMs = now
                    )
                    latestAiRawDevices = confirmed.displayDevices
                    _uiState.update {
                        it.copy(
                            isAnalyzingFrame = false,
                            aiSceneSummary = frameRes.sceneSummary,
                            fromOfflineFallback = frameRes.fromOfflineFallback,
                            lastAiLatencyMs = frameRes.latencyMs
                        )
                    }
                    recomputeFusedObjects()
                    if (confirmed.confirmedAlertDevices.isNotEmpty() && state.aiDetectorSettings.alertOnCovertDeviceLock) {
                        val runtime = container.covertRuntimeState.value
                        container.alertFeedback.triggerAlert(
                            intensityRatio = 0.92f,
                            audioAllowed = runtime.policy.audioAllowed,
                            hapticEnabled = runtime.userHapticEnabled
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isAnalyzingFrame = false,
                            aiSceneSummary = err.localizedMessage ?: "Scan unavailable — local sensors remain active."
                        )
                    }
                }
            )
        }
    }

    fun clearActiveDetections() {
        latestAiRawDevices = emptyList()
        latestMotionAnchors = emptyList()
        hotspotTracker.clear()
        retentionEngine.clear()
        temporalConfirmer.clear()
        _uiState.update {
            it.copy(
                liveObjects = emptyList(),
                opticalHotspots = emptyList(),
                selectedTarget = null,
                aiSceneSummary = "Cleared active scanner overlays."
            )
        }
    }

    /**
     * Persists a finding from either an AI-detected [target] or a manual optical sweep snapshot,
     * optionally saving an annotated private evidence photo on disk before writing the log.
     *
     * @param target Detected AI device to log, or `null` for a manual optical sweep snapshot.
     * @param snapshotBitmap Optional captured camera frame to annotate and persist privately.
     * @param recycleSnapshotAfterSave When `true`, recycles [snapshotBitmap] safely in `finally`
     *   once evidence persistence completes; defaults to `false` so callers control bitmap lifecycle.
     */
    fun saveCurrentFinding(
        target: AiRecognizedDevice? = null,
        snapshotBitmap: Bitmap? = null,
        recycleSnapshotAfterSave: Boolean = false
    ) {
        if (!viewModelScope.isActive) {
            if (recycleSnapshotAfterSave && snapshotBitmap != null && !snapshotBitmap.isRecycled) {
                snapshotBitmap.recycle()
            }
            return
        }

        val state = _uiState.value
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val mag = container.magnetometerSource.telemetry.value
        val measuredMagUt = mag.magnitudeUt.toDouble().takeIf { mag.hasReceivedSample && it > 0.0 }
        val createdAtMs = container.clock.wallTimeMs()
        val logId = SignatureIdNormalizer.canonicalId(rawId = null, prefix = "log")

        val topSpot = if (target == null) state.opticalHotspots.firstOrNull() else null
        val manualTitle = if (topSpot != null) {
            "${topSpot.label} — ${state.defaultRoomName}"
        } else {
            "Optical Sweep (${state.filterMode.label}) — ${state.defaultRoomName}"
        }
        val manualThreat = if (topSpot != null) ThreatLevel.HIGH else ThreatLevel.LOW
        val manualConfidence = if (topSpot != null) (topSpot.intensity * 100).toInt().coerceIn(60, 99) else 75

        viewModelScope.launch {
            val savedPath: String? = try {
                if (snapshotBitmap != null && !snapshotBitmap.isRecycled) {
                    withContext(container.dispatchers.io) {
                        if (snapshotBitmap.isRecycled) {
                            null
                        } else if (target != null) {
                            val targetThreat = ThreatLevel.fromCode(target.threatLevel)
                            container.evidencePhotoStore.saveAnnotatedSnapshot(
                                logId = logId,
                                sourceBitmap = snapshotBitmap,
                                boxXMin = target.boxXMin,
                                boxYMin = target.boxYMin,
                                boxXMax = target.boxXMax,
                                boxYMax = target.boxYMax,
                                labelText = "${target.objectName} • ${target.threatLevel} • ${target.confidence}%",
                                boxColorInt = evidenceBoxColorForThreat(targetThreat)
                            )
                        } else {
                            val spotHalf = 0.08f
                            container.evidencePhotoStore.saveAnnotatedSnapshot(
                                logId = logId,
                                sourceBitmap = snapshotBitmap,
                                boxXMin = topSpot?.let { (it.normalizedX - spotHalf).coerceIn(0f, 0.98f) },
                                boxYMin = topSpot?.let { (it.normalizedY - spotHalf).coerceIn(0f, 0.98f) },
                                boxXMax = topSpot?.let { (it.normalizedX + spotHalf).coerceIn(0.02f, 1f) },
                                boxYMax = topSpot?.let { (it.normalizedY + spotHalf).coerceIn(0.02f, 1f) },
                                labelText = if (topSpot != null) {
                                    "${topSpot.label} • ${manualThreat.name} • $manualConfidence%"
                                } else {
                                    "$manualTitle • ${state.filterMode.label}"
                                },
                                boxColorInt = evidenceBoxColorForThreat(manualThreat)
                            )
                        }
                    }
                } else {
                    null
                }
            } finally {
                if (recycleSnapshotAfterSave && snapshotBitmap != null && !snapshotBitmap.isRecycled) {
                    snapshotBitmap.recycle()
                }
            }

            val log = if (target != null) {
                val detType = when {
                    target.irSignalStatus.contains("Locked", ignoreCase = true) -> DetectionType.OPTICAL_IR
                    target.glintSignature.contains("Locked", ignoreCase = true) -> DetectionType.LENS_GLINT
                    else -> DetectionType.AI_VISION
                }
                ScanLog.create(
                    id = logId,
                    userId = ownerId,
                    title = target.objectName,
                    detectionType = detType,
                    threatLevel = ThreatLevel.fromCode(target.threatLevel),
                    roomLocation = state.defaultRoomName,
                    sensorSummary = "${target.shapeProfile} • ${target.electronicSignature} • Conf ${target.confidence}%",
                    aiAnalysis = "${target.explanation} ${target.mitigationStep}".trim(),
                    confidenceScore = target.confidence,
                    peakMagnitudeUt = measuredMagUt,
                    signalStrengthDbm = null,
                    macOrBssid = null,
                    notes = "Captured via Unified Optical/AI Scanner (${state.filterMode.label})",
                    createdAtEpochMs = createdAtMs,
                    evidenceImagePath = savedPath
                )
            } else {
                val detType = when {
                    topSpot?.signatureKind == "IR_SIGNAL" || state.filterMode == ScannerFilterMode.IR_THERMAL -> DetectionType.OPTICAL_IR
                    topSpot?.signatureKind == "CAMERA_GLINT" || state.filterMode == ScannerFilterMode.LENS_REFLECTION -> DetectionType.LENS_GLINT
                    else -> DetectionType.MANUAL_INSPECTION
                }
                ScanLog.create(
                    id = logId,
                    userId = ownerId,
                    title = manualTitle,
                    detectionType = detType,
                    threatLevel = manualThreat,
                    roomLocation = state.defaultRoomName,
                    sensorSummary = "Filter: ${state.filterMode.label} • Hotspots: ${state.opticalHotspots.size} • Zoom: ${state.cameraZoomRatio.formatUs(1)}x",
                    aiAnalysis = state.aiSceneSummary,
                    confidenceScore = manualConfidence,
                    peakMagnitudeUt = measuredMagUt,
                    signalStrengthDbm = null,
                    macOrBssid = null,
                    notes = "Logged from Unified Scanner",
                    createdAtEpochMs = createdAtMs,
                    evidenceImagePath = savedPath
                )
            }

            val res = container.scanLogStore.createLog(ownerId, log)
            res.fold(
                onSuccess = {
                    _uiState.update { it.copy(selectedTarget = null) }
                    container.postStatusMessage("Saved \"${log.title}\" to Audit Reports.")
                },
                onFailure = { err ->
                    if (savedPath != null) {
                        withContext(container.dispatchers.io) {
                            container.evidencePhotoStore.deleteEvidence(savedPath)
                        }
                    }
                    container.postStatusMessage("Unable to save finding: ${err.localizedMessage ?: "Storage error"}")
                }
            )
        }
    }

    /**
     * Logs a manual optical/IR/glint sweep snapshot without a specific AI target selection.
     *
     * @param snapshotBitmap Optional captured camera frame to annotate and persist privately.
     * @param recycleSnapshotAfterSave When `true`, recycles [snapshotBitmap] safely in `finally`
     *   once evidence persistence completes; defaults to `false` so callers control bitmap lifecycle.
     */
    fun saveManualSnapshotFinding(
        snapshotBitmap: Bitmap? = null,
        recycleSnapshotAfterSave: Boolean = false
    ) {
        saveCurrentFinding(
            target = null,
            snapshotBitmap = snapshotBitmap,
            recycleSnapshotAfterSave = recycleSnapshotAfterSave
        )
    }

    private fun resolveVisionBackendLabel(): String {
        val svc = container.visionAiPort as? AiObjectRecognitionService
        return when (svc?.activeBackend) {
            VisionAiBackend.FIREBASE_CLOUD -> "Firebase AI"
            VisionAiBackend.DIRECT_API_KEY -> "Gemini BYOK"
            else -> if (container.visionAiPort.isCloudConfigured) "Cloud AI" else "Offline Vision"
        }
    }

    private fun evidenceBoxColorForThreat(threatLevel: ThreatLevel): Int = when (threatLevel) {
        ThreatLevel.CRITICAL -> 0xFFFF2E54.toInt()
        ThreatLevel.HIGH -> 0xFFFF7A1A.toInt()
        ThreatLevel.MEDIUM -> 0xFFFFB800.toInt()
        ThreatLevel.LOW -> 0xFF00E5FF.toInt()
    }

    private fun recomputeFusedObjects() {
        val state = _uiState.value
        val mag = container.magnetometerSource.telemetry.value
        val sensorSnap = SensorSnapshot(
            magnitudeUt = mag.magnitudeUt,
            baselineUt = mag.baselineMagnitudeUt,
            deltaUt = mag.scalarDeltaUt,
            acRippleRmsUt = mag.stationaryHumRmsUt,
            signatureType = mag.signatureClass,
            hasHardwareMagnetometer = mag.isHardwareAvailable
        )
        val fused = container.fusionEngine.fuse(
            aiDetections = latestAiRawDevices,
            motionAnchors = latestMotionAnchors,
            opticalHotspots = state.opticalHotspots,
            sensorSnapshot = sensorSnap,
            wirelessSignals = container.wirelessScanner.wirelessSignals.value,
            settings = state.aiDetectorSettings,
            activeSignatures = activeSignatures,
            nowUptimeMs = container.clock.uptimeMs()
        )
        _uiState.update { it.copy(liveObjects = fused) }
    }

    override fun onCleared() {
        prefWriter.cancelAll()
        super.onCleared()
    }
}
