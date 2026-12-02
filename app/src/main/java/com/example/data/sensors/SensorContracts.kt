package com.example.data.sensors

import androidx.lifecycle.DefaultLifecycleObserver
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.MagneticAnomalyEvent
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.model.WirelessSignalItem
import kotlinx.coroutines.flow.StateFlow

/**
 * Physics-honest, rotation-compensated 3-axis magnetometer telemetry snapshot (M3 contract).
 *
 * - Starts uncalibrated (`hasReceivedSample = false`, `magnitudeUt = 0f`) until hardware delivers
 *   a real reading — zero fabricated startup seeds.
 * - Uses world-frame transformation (`TYPE_ROTATION_VECTOR`) + hard-iron bias compensation so
 *   full 360° phone rotations produce 0 false alarms.
 * - Gates [stationaryHumRmsUt] to `0f` whenever [isOrientationStable] is `false` so wrist shakes
 *   never misclassify as `SWITCHING_POWER_SUPPLY`.
 */
data class MagnetometerTelemetry(
    val magnitudeUt: Float = 0f,
    val baselineMagnitudeUt: Float = 0f,
    val scalarDeltaUt: Float = 0f,
    val worldVectorDeltaUt: Float = 0f,
    val stationaryHumRmsUt: Float = 0f,
    val isOrientationStable: Boolean = true,
    val signatureClass: ElectronicSignatureType = ElectronicSignatureType.AMBIENT_BASELINE,
    val threatLevel: ThreatLevel = ThreatLevel.LOW,
    val waveformHistory: List<Float> = emptyList(),
    val isHardwareAvailable: Boolean = true,
    val hasReceivedSample: Boolean = false,
    val rawX: Float = 0f,
    val rawY: Float = 0f,
    val rawZ: Float = 0f,
    val filteredX: Float = 0f,
    val filteredY: Float = 0f,
    val filteredZ: Float = 0f,
    val peakMagnitudeUt: Float = 0f,
    val gradientUtPerSec: Float = 0f,
    val uncalibratedBiasUt: Float = 0f,
    val dominantAxis: String = "Z-Axis (Perpendicular)",
    val estimatedDistanceCm: Int = 50,
    val sensorAccuracy: Int = 0,
    val sensorAccuracyLabel: String = "Awaiting Calibration",
    val isAnomalyDetected: Boolean = false
)

/**
 * Contract for the 50 Hz rotation-compensated magnetometer anomaly detector.
 */
interface MagnetometerSource {
    val telemetry: StateFlow<MagnetometerTelemetry>
    val anomalyEvents: StateFlow<List<MagneticAnomalyEvent>>

    fun start()
    fun stop()
    fun zeroBaseline()
    fun resetPeak()
    fun setAlertThresholdUt(threshold: Float)
    fun clearHistory()
    fun setAlertCallback(callback: ((intensityRatio: Float) -> Unit)?)
}

/**
 * Contract for bounded, thread-safe Wi-Fi & BLE RF spectrum scanning and tracker discovery.
 */
interface WirelessScannerPort {
    val wirelessSignals: StateFlow<List<WirelessSignalItem>>
    val isScanning: StateFlow<Boolean>
    val lastScanTimestampMs: StateFlow<Long?>
    val wifiThrottled: StateFlow<Boolean>

    fun startBoundedSweep(
        durationMs: Long = DEFAULT_SWEEP_DURATION_MS,
        includeWifi: Boolean = true,
        includeBle: Boolean = true
    )

    fun stopSweep()
    fun release()

    companion object {
        const val DEFAULT_SWEEP_DURATION_MS: Long = 8_000L
    }
}

/**
 * Contract for full-duplex ultrasonic acoustic sonar & hardware proximity/light fusion.
 */
interface AcousticSonarPort {
    val proximityState: StateFlow<ProximityDetectionState>
    val anomalyEvents: StateFlow<List<ProximityAnomalyEvent>>
    val sonarMode: StateFlow<UltrasonicSonarMode>
    val routingWarning: StateFlow<String?>

    fun setMode(mode: UltrasonicSonarMode)
    fun setSensitivity(value: Float)
    fun zeroBaseline()
    fun clearHistory()
    fun onPauseOrStop()
    fun release()
}

/**
 * Lifecycle observer automatically pausing/releasing hardware sensors, acoustic sonar, and
 * bounded wireless sweeps on `ON_STOP` and resuming active tab sensors on `ON_START`.
 */
interface LifecycleSensorCoordinator : DefaultLifecycleObserver {
    fun setActiveSensorSurface(active: Boolean)
    fun pauseAllHardware()
    fun releaseAll()
}
