package com.example.ui.sensors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.covert.CovertEffectivePolicy
import com.example.core.covert.CovertModePolicy
import com.example.data.ai.ThreatIntelResult
import com.example.data.auth.ownerUserId
import com.example.data.model.DetectionType
import com.example.data.model.MagneticAnomalyEvent
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.model.WirelessSignalItem
import com.example.data.preferences.DebouncedPreferenceWriter
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.sensors.MagnetometerTelemetry
import com.example.data.sensors.WirelessScannerPort
import com.example.di.AppContainer
import com.example.util.formatUs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SensorSubTab(val label: String) {
    MAGNETIC("Magnetic EMF"),
    PROXIMITY("Sonar & Lux"),
    WIRELESS("Wi-Fi / BLE")
}

data class SensorRadarUiState(
    val selectedTab: SensorSubTab = SensorSubTab.MAGNETIC,
    val defaultRoomName: String = PreferencesRepository.DEFAULT_ROOM_NAME,
    val magneticAlertThresholdUt: Float = 85.0f,
    val magTelemetry: MagnetometerTelemetry = MagnetometerTelemetry(),
    val magAnomalyEvents: List<MagneticAnomalyEvent> = emptyList(),
    val proximityState: ProximityDetectionState = ProximityDetectionState(),
    val proximityAnomalyEvents: List<ProximityAnomalyEvent> = emptyList(),
    val sonarMode: UltrasonicSonarMode = UltrasonicSonarMode.STANDBY,
    val sonarRoutingWarning: String? = null,
    val wirelessSignals: List<WirelessSignalItem> = emptyList(),
    val isScanningWireless: Boolean = false,
    val lastWirelessScanMs: Long? = null,
    val wifiThrottled: Boolean = false,
    val intelQuery: String = "",
    val isSearchingIntel: Boolean = false,
    val intelResult: ThreatIntelResult? = null,
    val intelError: String? = null,
    val covertPolicy: CovertEffectivePolicy = CovertModePolicy.evaluate(ThemeMode.TACTICAL_DARK, true)
)

class SensorRadarViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val _uiState = MutableStateFlow(SensorRadarUiState())
    val uiState: StateFlow<SensorRadarUiState> = _uiState.asStateFlow()

    private val prefWriter = DebouncedPreferenceWriter(
        scope = viewModelScope,
        debounceMs = 150L,
        context = container.dispatchers.io
    )

    init {
        viewModelScope.launch {
            container.preferencesRepository.preferencesFlow.collectLatest { prefs ->
                _uiState.update {
                    it.copy(
                        defaultRoomName = prefs.defaultRoomName,
                        magneticAlertThresholdUt = prefs.magneticAlertThresholdUt
                    )
                }
            }
        }

        viewModelScope.launch {
            container.covertRuntimeState.collectLatest { rt ->
                _uiState.update { it.copy(covertPolicy = rt.policy) }
            }
        }

        viewModelScope.launch {
            container.magnetometerSource.telemetry.collectLatest { mag ->
                _uiState.update { it.copy(magTelemetry = mag) }
            }
        }

        viewModelScope.launch {
            container.magnetometerSource.anomalyEvents.collectLatest { events ->
                _uiState.update { it.copy(magAnomalyEvents = events) }
            }
        }

        viewModelScope.launch {
            container.acousticSonar.proximityState.collectLatest { prox ->
                _uiState.update { it.copy(proximityState = prox) }
            }
        }

        viewModelScope.launch {
            container.acousticSonar.anomalyEvents.collectLatest { events ->
                _uiState.update { it.copy(proximityAnomalyEvents = events) }
            }
        }

        viewModelScope.launch {
            container.acousticSonar.sonarMode.collectLatest { mode ->
                _uiState.update { it.copy(sonarMode = mode) }
            }
        }

        viewModelScope.launch {
            container.acousticSonar.routingWarning.collectLatest { warn ->
                _uiState.update { it.copy(sonarRoutingWarning = warn) }
            }
        }

        viewModelScope.launch {
            container.wirelessScanner.wirelessSignals.collectLatest { list ->
                _uiState.update { it.copy(wirelessSignals = list) }
            }
        }

        viewModelScope.launch {
            container.wirelessScanner.isScanning.collectLatest { scanning ->
                _uiState.update { it.copy(isScanningWireless = scanning) }
            }
        }

        viewModelScope.launch {
            container.wirelessScanner.lastScanTimestampMs.collectLatest { ts ->
                _uiState.update { it.copy(lastWirelessScanMs = ts) }
            }
        }

        viewModelScope.launch {
            container.wirelessScanner.wifiThrottled.collectLatest { throttled ->
                _uiState.update { it.copy(wifiThrottled = throttled) }
            }
        }
    }

    fun selectTab(tab: SensorSubTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun setSensorsSurfaceActive(active: Boolean) {
        container.lifecycleSensorCoordinator.setActiveSensorSurface(active)
    }

    // ---- Magnetometer Actions ----
    fun zeroMagnetometerBaseline() {
        container.magnetometerSource.zeroBaseline()
        container.postStatusMessage("Magnetometer geomagnetic baseline zeroed.")
    }

    fun resetMagnetometerPeak() {
        container.magnetometerSource.resetPeak()
    }

    fun clearMagnetometerHistory() {
        container.magnetometerSource.clearHistory()
    }

    fun logMagneticAnomaly() {
        val state = _uiState.value
        val mag = state.magTelemetry
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val peakUt = (if (mag.peakMagnitudeUt > 0f) mag.peakMagnitudeUt else mag.magnitudeUt).toDouble()
        val log = ScanLog.create(
            userId = ownerId,
            title = "${mag.signatureClass.label} (${mag.magnitudeUt.formatUs(1)} µT)",
            detectionType = DetectionType.MAGNETIC_EMF,
            threatLevel = mag.threatLevel,
            roomLocation = state.defaultRoomName,
            sensorSummary = "Flux: ${mag.magnitudeUt.formatUs(1)} µT • Δ: ${mag.scalarDeltaUt.formatUs(1)} µT • Hum: ${mag.stationaryHumRmsUt.formatUs(2)} µT",
            aiAnalysis = mag.signatureClass.description,
            confidenceScore = if (mag.isAnomalyDetected) 88 else 70,
            peakMagnitudeUt = peakUt.takeIf { it > 0.0 },
            signalStrengthDbm = null,
            macOrBssid = null,
            notes = "Logged from 3-Axis Rotation-Compensated Magnetometer",
            createdAtEpochMs = container.clock.wallTimeMs()
        )
        viewModelScope.launch {
            container.scanLogStore.createLog(ownerId, log).onSuccess {
                container.postStatusMessage("Logged magnetic reading to Reports.")
            }
        }
    }

    // ---- Acoustic Sonar & Proximity Actions ----
    fun selectSonarMode(requested: UltrasonicSonarMode) {
        val policy = _uiState.value.covertPolicy
        val effective = policy.effectiveSonarMode(requested)
        if (effective != requested) {
            container.postStatusMessage("Covert Stealth interlock blocked active chirp — switched to silent Passive Ultrasonic.")
        }
        container.acousticSonar.setMode(effective)
    }

    fun setProximitySensitivity(value: Float) {
        val clamped = value.coerceIn(0.15f, 1.0f)
        container.acousticSonar.setSensitivity(clamped)
        prefWriter.submit("prox_sens") { container.preferencesRepository.setProximitySensitivity(clamped) }
    }

    fun zeroProximityBaseline() {
        container.acousticSonar.zeroBaseline()
        container.postStatusMessage("Proximity & ambient lux baseline calibrated.")
    }

    fun clearProximityHistory() {
        container.acousticSonar.clearHistory()
    }

    fun logProximitySonarAnomaly() {
        val state = _uiState.value
        val prox = state.proximityState
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val distText = prox.effectiveDistanceCm?.let { "${it.formatUs(1)} cm" } ?: "No echo lock"
        val log = ScanLog.create(
            userId = ownerId,
            title = "${prox.signature.label} ($distText)",
            detectionType = DetectionType.PROXIMITY_SONAR,
            threatLevel = ThreatLevel.fromCode(prox.signature.threatSeverity),
            roomLocation = state.defaultRoomName,
            sensorSummary = "Mode: ${prox.sonarMode.label} • Range: $distText • Band: ${prox.ultrasonicBandEnergyDb.formatUs(1)} dBFS • Lux: ${prox.ambientLux.formatUs(0)}",
            aiAnalysis = prox.signature.description,
            confidenceScore = prox.fluctuationScore.coerceIn(45, 99),
            peakMagnitudeUt = null,
            signalStrengthDbm = null,
            macOrBssid = null,
            notes = "Logged from Proximity & Ultrasonic Sonar",
            createdAtEpochMs = container.clock.wallTimeMs()
        )
        viewModelScope.launch {
            container.scanLogStore.createLog(ownerId, log).onSuccess {
                container.postStatusMessage("Logged acoustic/proximity reading to Reports.")
            }
        }
    }

    // ---- Wireless RF & Trackers Actions ----
    fun toggleWirelessSweep() {
        if (_uiState.value.isScanningWireless) {
            container.wirelessScanner.stopSweep()
        } else {
            container.wirelessScanner.startBoundedSweep(
                durationMs = WirelessScannerPort.DEFAULT_SWEEP_DURATION_MS,
                includeWifi = true,
                includeBle = true
            )
        }
    }

    fun logWirelessSignal(item: WirelessSignalItem) {
        val state = _uiState.value
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val log = ScanLog.create(
            userId = ownerId,
            title = "${item.protocol}: ${item.nameOrSsid}",
            detectionType = DetectionType.RF_WIRELESS,
            threatLevel = ThreatLevel.fromCode(item.threatLevel),
            roomLocation = state.defaultRoomName,
            sensorSummary = "${item.vendorHint} • ${item.rssiDbm} dBm • ${item.frequencyMhz} MHz",
            aiAnalysis = item.riskReason,
            confidenceScore = if (ThreatLevel.fromCode(item.threatLevel).severityRank >= ThreatLevel.HIGH.severityRank) 90 else 72,
            peakMagnitudeUt = null,
            signalStrengthDbm = item.rssiDbm,
            macOrBssid = item.bssidOrMac,
            notes = "Logged from Bounded Wi-Fi/BLE Spectrum Sweep",
            createdAtEpochMs = container.clock.wallTimeMs()
        )
        viewModelScope.launch {
            container.scanLogStore.createLog(ownerId, log).onSuccess {
                container.postStatusMessage("Logged ${item.nameOrSsid} to Reports.")
            }
        }
    }

    fun onIntelQueryChanged(query: String) {
        _uiState.update { it.copy(intelQuery = query, intelError = null) }
    }

    fun runThreatIntelLookup() {
        val query = _uiState.value.intelQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(intelError = "Enter an SSID, MAC OUI prefix, or camera model.") }
            return
        }
        _uiState.update { it.copy(isSearchingIntel = true, intelError = null) }
        viewModelScope.launch {
            container.visionAiPort.lookupThreatIntel(query).fold(
                onSuccess = { result ->
                    _uiState.update { it.copy(isSearchingIntel = false, intelResult = result, intelError = null) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSearchingIntel = false,
                            intelError = err.localizedMessage ?: "Lookup failed."
                        )
                    }
                }
            )
        }
    }

    override fun onCleared() {
        prefWriter.cancelAll()
        super.onCleared()
    }
}
