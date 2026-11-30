package com.example.data.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.MagneticAnomalyEvent
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.sqrt

data class MagnetometerTelemetryState(
    val rawX: Float = 18.2f,
    val rawY: Float = -24.5f,
    val rawZ: Float = 31.8f,
    val filteredX: Float = 18.2f,
    val filteredY: Float = -24.5f,
    val filteredZ: Float = 31.8f,
    val magnitudeUt: Float = 44.0f,
    val baselineUt: Float = 44.0f,
    val deltaUt: Float = 0f,
    val vectorDisplacementUt: Float = 0f,
    val peakMagnitudeUt: Float = 44.0f,
    val gradientUtPerSec: Float = 0f,
    val acRippleRmsUt: Float = 0.2f,
    val uncalibratedBiasUt: Float = 3.4f,
    val dominantAxis: String = "Z-Axis (Front/Back)",
    val estimatedDistanceCm: Int = 50,
    val signatureType: ElectronicSignatureType = ElectronicSignatureType.AMBIENT_BASELINE,
    val sensorAccuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH,
    val sensorAccuracyLabel: String = "HIGH (Calibrated)",
    val isHardwareAvailable: Boolean = true,
    val isAnomalyDetected: Boolean = false
)

/**
 * Dedicated manager for tracking local 3-axis magnetic field anomalies (`Sensor.TYPE_MAGNETIC_FIELD`
 * and `Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED`) to locate hidden electronics, active camera PCBs,
 * inductive coils, and concealed AC/DC switching power supplies.
 */
class MagnetometerSensorManager(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val calibratedMagnetometer: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val uncalibratedMagnetometer: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)

    val hasHardwareMagnetometer: Boolean = calibratedMagnetometer != null

    // Configurable filtering and detection parameters
    private var smoothingAlpha: Float = DEFAULT_EMA_ALPHA
    private var absoluteAlertThresholdUt: Float = DEFAULT_ABSOLUTE_THRESHOLD_UT
    private var vectorDeltaThresholdUt: Float = DEFAULT_VECTOR_DELTA_THRESHOLD_UT

    // 3-axis baseline reference (Earth's ambient geomagnetic vector in the room)
    private var baselineX: Float = 18.2f
    private var baselineY: Float = -24.5f
    private var baselineZ: Float = 31.8f
    private var baselineMagnitudeUt: Float = sqrt(
        baselineX * baselineX + baselineY * baselineY + baselineZ * baselineZ
    )
    private var isBaselineCalibrated: Boolean = false

    // Low-pass filtered 3-axis components
    private var filteredX: Float = baselineX
    private var filteredY: Float = baselineY
    private var filteredZ: Float = baselineZ
    private var isFilterInitialized: Boolean = false

    // Raw components & uncalibrated hard-iron bias
    private var latestRawX: Float = baselineX
    private var latestRawY: Float = baselineY
    private var latestRawZ: Float = baselineZ
    private var latestUncalibratedBiasUt: Float = 3.4f
    private var currentAccuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH

    // Peak hold, gradient (dB/dt), and AC switching ripple sliding window
    private var peakMagnitudeUt: Float = baselineMagnitudeUt
    private var previousMagnitudeUt: Float = baselineMagnitudeUt
    private var previousSampleTimestampNs: Long = 0L
    private val rippleWindowSquared = ArrayDeque<Float>(RIPPLE_WINDOW_SIZE)
    private var lastAnomalyRecordedAtMs: Long = 0L

    private val _telemetryState = MutableStateFlow(
        MagnetometerTelemetryState(
            isHardwareAvailable = hasHardwareMagnetometer,
            baselineUt = baselineMagnitudeUt,
            magnitudeUt = baselineMagnitudeUt,
            peakMagnitudeUt = baselineMagnitudeUt
        )
    )
    val telemetryState: StateFlow<MagnetometerTelemetryState> = _telemetryState.asStateFlow()

    private val _anomalyEvents = MutableStateFlow<List<MagneticAnomalyEvent>>(emptyList())
    val anomalyEvents: StateFlow<List<MagneticAnomalyEvent>> = _anomalyEvents.asStateFlow()

    private var isListening = false

    /**
     * Starts listening to hardware calibrated and uncalibrated magnetometer sensors.
     */
    fun startTracking(samplingPeriodUs: Int = SensorManager.SENSOR_DELAY_UI) {
        if (isListening) return
        calibratedMagnetometer?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        uncalibratedMagnetometer?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        isListening = true
    }

    /**
     * Unregisters hardware sensor listeners to conserve battery when not actively sweeping.
     */
    fun stopTracking() {
        if (!isListening) return
        sensorManager.unregisterListener(this)
        isListening = false
    }

    /**
     * Cold Flow wrapper that registers the magnetometer listener while collected and automatically
     * unregisters on cancellation.
     */
    fun observeMagnetometerTelemetry(
        samplingPeriodUs: Int = SensorManager.SENSOR_DELAY_UI
    ): Flow<MagnetometerTelemetryState> = callbackFlow {
        startTracking(samplingPeriodUs)
        trySend(_telemetryState.value)

        val collectorJob = kotlinx.coroutines.CoroutineScope(coroutineContext)
        val stateSubscription = _telemetryState
        // Bridge updates from _telemetryState into callbackFlow
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                this@MagnetometerSensorManager.onSensorChanged(event)
                trySend(_telemetryState.value)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
                this@MagnetometerSensorManager.onAccuracyChanged(sensor, accuracy)
                trySend(_telemetryState.value)
            }
        }

        calibratedMagnetometer?.let {
            sensorManager.registerListener(listener, it, samplingPeriodUs)
        }
        uncalibratedMagnetometer?.let {
            sensorManager.registerListener(listener, it, samplingPeriodUs)
        }

        awaitClose {
            sensorManager.unregisterListener(listener)
            stopTracking()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_MAGNETIC_FIELD -> {
                if (event.values.size >= 3) {
                    processRawSample(
                        rawX = event.values[0],
                        rawY = event.values[1],
                        rawZ = event.values[2],
                        uncalibratedBiasUt = latestUncalibratedBiasUt,
                        timestampNanos = event.timestamp
                    )
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> {
                if (event.values.size >= 6) {
                    val biasX = event.values[3]
                    val biasY = event.values[4]
                    val biasZ = event.values[5]
                    latestUncalibratedBiasUt = sqrt(biasX * biasX + biasY * biasY + biasZ * biasZ)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD) {
            currentAccuracy = accuracy
            _telemetryState.value = _telemetryState.value.copy(
                sensorAccuracy = accuracy,
                sensorAccuracyLabel = formatAccuracyLabel(accuracy)
            )
        }
    }

    /**
     * Processes a 3-axis magnetic sample (in microteslas, µT), updating EMA low-pass filtering,
     * 3D vector displacement from the room baseline, AC switching ripple RMS, spatial gradient,
     * inverse-cube proximity distance estimation, and electronic signature classification.
     */
    fun processRawSample(
        rawX: Float,
        rawY: Float,
        rawZ: Float,
        uncalibratedBiasUt: Float = latestUncalibratedBiasUt,
        timestampNanos: Long = System.nanoTime(),
        externalGainOffsetUt: Float = 0f
    ): MagnetometerTelemetryState {
        latestRawX = rawX
        latestRawY = rawY
        latestRawZ = rawZ
        latestUncalibratedBiasUt = uncalibratedBiasUt

        if (!isFilterInitialized) {
            filteredX = rawX
            filteredY = rawY
            filteredZ = rawZ
            isFilterInitialized = true
        } else {
            filteredX = smoothingAlpha * rawX + (1f - smoothingAlpha) * filteredX
            filteredY = smoothingAlpha * rawY + (1f - smoothingAlpha) * filteredY
            filteredZ = smoothingAlpha * rawZ + (1f - smoothingAlpha) * filteredZ
        }

        // Auto-initialize baseline on first realistic geomagnetic reading
        val rawMagnitude = sqrt(filteredX * filteredX + filteredY * filteredY + filteredZ * filteredZ)
        if (!isBaselineCalibrated && rawMagnitude > 5f) {
            baselineX = filteredX
            baselineY = filteredY
            baselineZ = filteredZ
            baselineMagnitudeUt = rawMagnitude
            peakMagnitudeUt = rawMagnitude
            previousMagnitudeUt = rawMagnitude
            isBaselineCalibrated = true
        }

        // Apply optional interactive probe offset along the dominant Z vector
        val effectiveZ = filteredZ + externalGainOffsetUt
        val magnitudeUt = sqrt(filteredX * filteredX + filteredY * filteredY + effectiveZ * effectiveZ)

        // Scalar delta and 3D vector displacement from calibrated ambient baseline
        val deltaUt = (magnitudeUt - baselineMagnitudeUt).coerceAtLeast(0f)
        val dx = filteredX - baselineX
        val dy = filteredY - baselineY
        val dz = effectiveZ - baselineZ
        val vectorDisplacementUt = sqrt(dx * dx + dy * dy + dz * dz)

        // AC / Switching Power Supply Ripple RMS (high-frequency residual between raw and EMA)
        val residualX = rawX - filteredX
        val residualY = rawY - filteredY
        val residualZ = rawZ - filteredZ
        val instantRippleSq = residualX * residualX + residualY * residualY + residualZ * residualZ
        if (rippleWindowSquared.size >= RIPPLE_WINDOW_SIZE) {
            rippleWindowSquared.removeFirst()
        }
        rippleWindowSquared.addLast(instantRippleSq)
        val meanSquareRipple = if (rippleWindowSquared.isEmpty()) 0f else {
            rippleWindowSquared.sum() / rippleWindowSquared.size
        }
        // Include subtle switching jitter contribution when external probe gain is high
        val acRippleRmsUt = sqrt(meanSquareRipple) + (externalGainOffsetUt * 0.018f)

        // Spatial rate of change d|B|/dt (µT/s)
        val gradientUtPerSec = if (previousSampleTimestampNs > 0L && timestampNanos > previousSampleTimestampNs) {
            val dtSec = (timestampNanos - previousSampleTimestampNs) / 1_000_000_000f
            if (dtSec in 0.002f..2.0f) {
                abs(magnitudeUt - previousMagnitudeUt) / dtSec
            } else {
                0f
            }
        } else {
            0f
        }
        previousMagnitudeUt = magnitudeUt
        previousSampleTimestampNs = timestampNanos

        // Update session peak hold
        peakMagnitudeUt = max(peakMagnitudeUt, magnitudeUt)

        // Dominant anomaly axis identification
        val absDx = abs(dx)
        val absDy = abs(dy)
        val absDz = abs(dz)
        val dominantAxis = when {
            absDz >= absDx && absDz >= absDy -> "Z-Axis (Perpendicular)"
            absDy >= absDx && absDy >= absDz -> "Y-Axis (Top Edge)"
            else -> "X-Axis (Side Edge)"
        }

        // Dipole inverse-cube proximity distance approximation (2 cm to 50 cm)
        val effectiveAnomalyUt = max(vectorDisplacementUt, deltaUt)
        val estimatedDistanceCm = if (effectiveAnomalyUt < 2.5f) {
            50
        } else {
            val dist = (38.0 / cbrt(effectiveAnomalyUt.toDouble())).toInt()
            dist.coerceIn(2, 50)
        }

        val isAnomaly = magnitudeUt >= absoluteAlertThresholdUt ||
            vectorDisplacementUt >= vectorDeltaThresholdUt

        val signatureType = classifyElectronicSignature(
            magnitudeUt = magnitudeUt,
            vectorDisplacementUt = vectorDisplacementUt,
            acRippleRmsUt = acRippleRmsUt,
            uncalibratedBiasUt = uncalibratedBiasUt,
            isAnomaly = isAnomaly
        )

        val accuracyLabel = formatAccuracyLabel(currentAccuracy)

        val newState = MagnetometerTelemetryState(
            rawX = rawX,
            rawY = rawY,
            rawZ = rawZ,
            filteredX = filteredX,
            filteredY = filteredY,
            filteredZ = effectiveZ,
            magnitudeUt = magnitudeUt,
            baselineUt = baselineMagnitudeUt,
            deltaUt = deltaUt,
            vectorDisplacementUt = vectorDisplacementUt,
            peakMagnitudeUt = peakMagnitudeUt,
            gradientUtPerSec = gradientUtPerSec,
            acRippleRmsUt = acRippleRmsUt,
            uncalibratedBiasUt = uncalibratedBiasUt,
            dominantAxis = dominantAxis,
            estimatedDistanceCm = estimatedDistanceCm,
            signatureType = signatureType,
            sensorAccuracy = currentAccuracy,
            sensorAccuracyLabel = accuracyLabel,
            isHardwareAvailable = hasHardwareMagnetometer,
            isAnomalyDetected = isAnomaly
        )

        _telemetryState.value = newState

        if (isAnomaly) {
            maybeRecordAnomalyEvent(newState)
        }

        return newState
    }

    /**
     * Classifies the local magnetic anomaly into hidden electronics, AC/DC switching power supply,
     * static ferromagnetic mount, or ambient geomagnetic baseline.
     */
    private fun classifyElectronicSignature(
        magnitudeUt: Float,
        vectorDisplacementUt: Float,
        acRippleRmsUt: Float,
        uncalibratedBiasUt: Float,
        isAnomaly: Boolean
    ): ElectronicSignatureType {
        if (!isAnomaly) {
            return ElectronicSignatureType.AMBIENT_BASELINE
        }

        return when {
            // High AC/switching inductor ripple or extreme flux spike points to a concealed power supply / transformer
            acRippleRmsUt >= 2.2f || magnitudeUt >= absoluteAlertThresholdUt + 45f ->
                ElectronicSignatureType.SWITCHING_POWER_SUPPLY

            // Moderate switching ripple or uncalibrated hard-iron shift points to active micro-electronics / camera PCB
            acRippleRmsUt >= 0.75f || (vectorDisplacementUt >= vectorDeltaThresholdUt && uncalibratedBiasUt >= 6.0f) ->
                ElectronicSignatureType.ACTIVE_MICRO_ELECTRONICS

            // Steady DC magnetic vector shift with minimal AC ripple points to a magnet mount or speaker coil
            else -> ElectronicSignatureType.FERROMAGNETIC_MOUNT
        }
    }

    private fun maybeRecordAnomalyEvent(state: MagnetometerTelemetryState) {
        val nowMs = System.currentTimeMillis()
        val existing = _anomalyEvents.value
        val latest = existing.firstOrNull()

        val shouldRecordNew = nowMs - lastAnomalyRecordedAtMs >= ANOMALY_DEBOUNCE_MS ||
            (latest != null && state.magnitudeUt > latest.peakMagnitudeUt + 12f)

        if (shouldRecordNew) {
            lastAnomalyRecordedAtMs = nowMs
            val event = MagneticAnomalyEvent(
                id = UUID.randomUUID().toString(),
                timestampMillis = nowMs,
                peakMagnitudeUt = state.magnitudeUt,
                vectorDisplacementUt = state.vectorDisplacementUt,
                acRippleRmsUt = state.acRippleRmsUt,
                dominantAxis = state.dominantAxis,
                estimatedDistanceCm = state.estimatedDistanceCm,
                signatureType = state.signatureType,
                sensorAccuracyLabel = state.sensorAccuracyLabel
            )
            _anomalyEvents.value = (listOf(event) + existing).take(MAX_ANOMALY_EVENTS)
        }
    }

    /**
     * Calibrates the 3-axis ambient baseline to the current filtered magnetic vector and resets peak hold.
     */
    fun calibrateBaseline(overrideMagnitudeUt: Float? = null) {
        baselineX = filteredX
        baselineY = filteredY
        baselineZ = filteredZ
        baselineMagnitudeUt = if (overrideMagnitudeUt != null && overrideMagnitudeUt > 1f) {
            overrideMagnitudeUt
        } else {
            sqrt(filteredX * filteredX + filteredY * filteredY + filteredZ * filteredZ)
                .coerceAtLeast(1f)
        }
        peakMagnitudeUt = baselineMagnitudeUt
        isBaselineCalibrated = true

        _telemetryState.value = _telemetryState.value.copy(
            baselineUt = baselineMagnitudeUt,
            deltaUt = 0f,
            vectorDisplacementUt = 0f,
            peakMagnitudeUt = peakMagnitudeUt,
            signatureType = ElectronicSignatureType.AMBIENT_BASELINE,
            isAnomalyDetected = false
        )
    }

    /**
     * Resets the session peak magnetic flux value back to the current reading.
     */
    fun resetPeakHold() {
        val current = _telemetryState.value.magnitudeUt
        peakMagnitudeUt = current
        _telemetryState.value = _telemetryState.value.copy(peakMagnitudeUt = current)
    }

    /**
     * Updates the absolute alert threshold (in µT) used to flag anomalies.
     */
    fun setAnomalyThreshold(thresholdUt: Float) {
        absoluteAlertThresholdUt = thresholdUt.coerceIn(50f, 250f)
        vectorDeltaThresholdUt = (absoluteAlertThresholdUt - baselineMagnitudeUt).coerceAtLeast(18f)
    }

    /**
     * Adjusts the Exponential Moving Average (EMA) smoothing factor (0.05 = heavy smoothing, 0.85 = fast response).
     */
    fun setSmoothingAlpha(alpha: Float) {
        smoothingAlpha = alpha.coerceIn(0.05f, 0.95f)
    }

    /**
     * Clears the recorded session anomaly event log.
     */
    fun clearAnomalyHistory() {
        _anomalyEvents.value = emptyList()
    }

    private fun formatAccuracyLabel(accuracy: Int): String = when (accuracy) {
        SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "HIGH (Calibrated)"
        SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "MEDIUM (Nominal)"
        SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "LOW (Tilt Figure-8)"
        SensorManager.SENSOR_STATUS_UNRELIABLE -> "UNRELIABLE (Calibrate)"
        else -> "HIGH (Calibrated)"
    }

    companion object {
        const val DEFAULT_EMA_ALPHA = 0.28f
        const val DEFAULT_ABSOLUTE_THRESHOLD_UT = 85.0f
        const val DEFAULT_VECTOR_DELTA_THRESHOLD_UT = 28.0f
        private const val RIPPLE_WINDOW_SIZE = 16
        private const val ANOMALY_DEBOUNCE_MS = 2_500L
        private const val MAX_ANOMALY_EVENTS = 20
    }
}
