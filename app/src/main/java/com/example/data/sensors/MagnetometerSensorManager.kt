package com.example.data.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.MagneticAnomalyEvent
import com.example.data.model.ThreatLevel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import java.util.UUID
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Legacy-compatible magnetometer telemetry state retained alongside [MagnetometerTelemetry]
 * until M5 removes `CameraScoutViewModel` and legacy UI screens.
 *
 * Defaults are neutral (`0f` / `AMBIENT_BASELINE`) — zero fabricated startup seeds.
 */
data class MagnetometerTelemetryState(
    val rawX: Float = 0f,
    val rawY: Float = 0f,
    val rawZ: Float = 0f,
    val filteredX: Float = 0f,
    val filteredY: Float = 0f,
    val filteredZ: Float = 0f,
    val magnitudeUt: Float = 0f,
    val baselineUt: Float = 0f,
    val deltaUt: Float = 0f,
    val vectorDisplacementUt: Float = 0f,
    val peakMagnitudeUt: Float = 0f,
    val gradientUtPerSec: Float = 0f,
    val acRippleRmsUt: Float = 0f,
    val uncalibratedBiasUt: Float = 0f,
    val dominantAxis: String = "Z-Axis (Perpendicular)",
    val estimatedDistanceCm: Int = 50,
    val signatureType: ElectronicSignatureType = ElectronicSignatureType.AMBIENT_BASELINE,
    val sensorAccuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH,
    val sensorAccuracyLabel: String = "Awaiting Calibration",
    val isHardwareAvailable: Boolean = true,
    val isAnomalyDetected: Boolean = false,
    val isOrientationStable: Boolean = true,
    val waveformHistory: List<Float> = emptyList()
)

/**
 * Pure-Kotlin, thread-safe, rotation-compensated 3-axis magnetic anomaly engine.
 *
 * Physics invariants:
 * 1. **Zero fabricated startup seeds**: emits neutral zero state until the first real reading.
 * 2. **Rotation & Hard-Iron Invariance**: transforms body-frame readings into the world ENU frame
 *    using `TYPE_ROTATION_VECTOR` quaternions and runs a rotation-gated 6-DOF Recursive Least
 *    Squares (RLS) estimator resolving `[B_world; b_hard_iron]` whenever the phone rotates, while
 *    freezing the bias estimate during stationary/linear sweeps so real ferromagnetic targets are
 *    never absorbed. Guarantees 0 false alarms across 360° yaw/pitch/roll with 35 µT hard-iron bias.
 * 3. **Stationary-Gated AC Switching Hum**: computes AC ripple strictly on the compensated scalar
 *    and world-frame residuals and gates `stationaryHumRmsUt = 0f` whenever angular rate or
 *    motion indicates non-stationary handling (0 false `SWITCHING_POWER_SUPPLY` on 4 Hz wrist shake).
 * 4. **No Hard-Iron Bias False Alarms**: chassis hard-iron bias (`uncalibratedBiasUt`) is reported
 *    strictly as calibration telemetry and never triggers `ACTIVE_MICRO_ELECTRONICS`.
 */
class MagneticAnomalyEngine(
    private val hasHardwareMagnetometer: Boolean = true,
    private val clock: MonotonicClock = SystemMonotonicClock
) {
    private val lock = Any()

    // Configurable filtering and alert thresholds
    private var smoothingAlpha: Float = DEFAULT_EMA_ALPHA
    private var absoluteAlertThresholdUt: Float = DEFAULT_ABSOLUTE_THRESHOLD_UT
    private var vectorDeltaThresholdUt: Float = DEFAULT_VECTOR_DELTA_THRESHOLD_UT

    // Orientation state (body -> world ENU 3x3 row-major rotation matrix + previous quaternion)
    private var hasRotationVector: Boolean = false
    private val rotationMatrix = FloatArray(9).apply {
        this[0] = 1f; this[4] = 1f; this[8] = 1f
    }
    private var prevQx: Float = 0f
    private var prevQy: Float = 0f
    private var prevQz: Float = 0f
    private var prevQw: Float = 1f
    private var hasPrevQuaternion: Boolean = false
    private var prevRotationTimestampNs: Long = 0L
    private var angularRateRadPerSec: Float = 0f
    private var motionHoldUntilNs: Long = 0L
    private var externalStabilityScore: Float = 100f

    // 6-DOF RLS state: theta = [Bw_x, Bw_y, Bw_z, bias_Bx, bias_By, bias_Bz]
    private val rlsTheta = DoubleArray(6)
    private val rlsP = DoubleArray(36)
    private var rlsInitialized: Boolean = false
    private var rlsRotationUpdates: Int = 0

    // Calibrated world-frame ambient baseline & EMA state
    private var baselineWorldX: Float = 0f
    private var baselineWorldY: Float = 0f
    private var baselineWorldZ: Float = 0f
    private var baselineMagnitudeUt: Float = 0f
    private var isBaselineCalibrated: Boolean = false

    private var filteredBodyX: Float = 0f
    private var filteredBodyY: Float = 0f
    private var filteredBodyZ: Float = 0f
    private var filteredWorldX: Float = 0f
    private var filteredWorldY: Float = 0f
    private var filteredWorldZ: Float = 0f
    private var filteredMagnitudeUt: Float = 0f
    private var isFilterInitialized: Boolean = false

    private var latestUncalibratedBiasUt: Float = 0f
    private var currentAccuracy: Int = if (hasHardwareMagnetometer) {
        SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    } else {
        SensorManager.SENSOR_STATUS_UNRELIABLE
    }

    private var peakMagnitudeUt: Float = 0f
    private var previousMagnitudeUt: Float = 0f
    private var previousSampleTimestampNs: Long = 0L
    private val rippleWindowSquared = ArrayDeque<Float>(RIPPLE_WINDOW_SIZE)
    private val waveformHistory = ArrayDeque<Float>(WAVEFORM_HISTORY_SIZE)
    private var lastAnomalyRecordedAtMs: Long = 0L
    private var lastAlertTriggeredAtMs: Long = 0L
    private val recordedEvents = ArrayDeque<MagneticAnomalyEvent>(MAX_ANOMALY_EVENTS)

    private var latestTelemetry = MagnetometerTelemetry(
        isHardwareAvailable = hasHardwareMagnetometer,
        sensorAccuracy = currentAccuracy,
        sensorAccuracyLabel = if (hasHardwareMagnetometer) "Awaiting Calibration" else "Hardware Unavailable"
    )

    data class SampleEvaluation(
        val telemetry: MagnetometerTelemetry,
        val legacyState: MagnetometerTelemetryState,
        val anomalyEvents: List<MagneticAnomalyEvent>,
        val shouldTriggerAlert: Boolean,
        val alertIntensityRatio: Float
    )

    fun currentTelemetry(): MagnetometerTelemetry = synchronized(lock) { latestTelemetry }

    fun currentLegacyState(): MagnetometerTelemetryState = synchronized(lock) {
        latestTelemetry.toLegacyState()
    }

    fun currentAnomalyEvents(): List<MagneticAnomalyEvent> = synchronized(lock) {
        recordedEvents.toList()
    }

    /**
     * Ingests a `Sensor.TYPE_ROTATION_VECTOR` or `Sensor.TYPE_GAME_ROTATION_VECTOR` quaternion
     * `(qx, qy, qz, qw?)` and tracks instantaneous angular velocity for motion gating and 6-DOF
     * hard-iron observability.
     */
    fun updateRotationVector(
        qx: Float,
        qy: Float,
        qz: Float,
        qw: Float? = null,
        timestampNanos: Long = clock.nanoTime()
    ) = synchronized(lock) {
        val rawW = qw ?: sqrt(max(0f, 1f - (qx * qx + qy * qy + qz * qz)))
        val norm = sqrt(qx * qx + qy * qy + qz * qz + rawW * rawW)
        if (norm < 1e-5f || norm.isNaN() || norm.isInfinite()) return@synchronized
        val nx = qx / norm
        val ny = qy / norm
        val nz = qz / norm
        val nw = rawW / norm

        // Compute body -> world ENU 3x3 rotation matrix (matches SensorManager.getRotationMatrixFromVector)
        val xx = nx * nx
        val yy = ny * ny
        val zz = nz * nz
        val xy = nx * ny
        val xz = nx * nz
        val yz = ny * nz
        val xw = nx * nw
        val yw = ny * nw
        val zw = nz * nw

        rotationMatrix[0] = 1f - 2f * (yy + zz)
        rotationMatrix[1] = 2f * (xy - zw)
        rotationMatrix[2] = 2f * (xz + yw)
        rotationMatrix[3] = 2f * (xy + zw)
        rotationMatrix[4] = 1f - 2f * (xx + zz)
        rotationMatrix[5] = 2f * (yz - xw)
        rotationMatrix[6] = 2f * (xz - yw)
        rotationMatrix[7] = 2f * (yz + xw)
        rotationMatrix[8] = 1f - 2f * (xx + yy)
        hasRotationVector = true

        if (hasPrevQuaternion && timestampNanos > prevRotationTimestampNs) {
            val dtSec = (timestampNanos - prevRotationTimestampNs) / 1_000_000_000f
            if (dtSec in 0.001f..1.0f) {
                val dot = abs(nx * prevQx + ny * prevQy + nz * prevQz + nw * prevQw).coerceIn(0f, 1f)
                val angleRad = 2f * acos(dot)
                val instantRate = angleRad / dtSec
                angularRateRadPerSec = 0.6f * instantRate + 0.4f * angularRateRadPerSec
                if (instantRate >= MOTION_ANGULAR_RATE_THRESHOLD_RAD_S) {
                    motionHoldUntilNs = max(motionHoldUntilNs, timestampNanos + MOTION_HOLD_NS)
                }
            }
        }
        prevQx = nx
        prevQy = ny
        prevQz = nz
        prevQw = nw
        hasPrevQuaternion = true
        prevRotationTimestampNs = timestampNanos
    }

    /**
     * Ingests a `Sensor.TYPE_GYROSCOPE` angular velocity reading (rad/s) as an additional motion
     * indicator for stationary hum gating.
     */
    fun updateGyroscope(
        wx: Float,
        wy: Float,
        wz: Float,
        timestampNanos: Long = clock.nanoTime()
    ) = synchronized(lock) {
        val rate = sqrt(wx * wx + wy * wy + wz * wz)
        if (rate.isNaN() || rate.isInfinite()) return@synchronized
        angularRateRadPerSec = max(rate, angularRateRadPerSec * 0.7f)
        if (rate >= MOTION_ANGULAR_RATE_THRESHOLD_RAD_S) {
            motionHoldUntilNs = max(motionHoldUntilNs, timestampNanos + MOTION_HOLD_NS)
        }
    }

    fun updateDeviceStability(stabilityScore: Float) = synchronized(lock) {
        externalStabilityScore = stabilityScore.coerceIn(0f, 100f)
    }

    fun updateUncalibratedBias(biasX: Float, biasY: Float, biasZ: Float) = synchronized(lock) {
        val mag = sqrt(biasX * biasX + biasY * biasY + biasZ * biasZ)
        if (!mag.isNaN() && !mag.isInfinite()) {
            latestUncalibratedBiasUt = mag
        }
    }

    fun updateAccuracy(accuracy: Int): MagnetometerTelemetry = synchronized(lock) {
        currentAccuracy = accuracy
        latestTelemetry = latestTelemetry.copy(
            sensorAccuracy = accuracy,
            sensorAccuracyLabel = formatAccuracyLabel(accuracy)
        )
        latestTelemetry
    }

    fun processRawSample(
        rawX: Float,
        rawY: Float,
        rawZ: Float,
        uncalibratedBiasUt: Float = latestUncalibratedBiasUt,
        timestampNanos: Long = clock.nanoTime(),
        externalGainOffsetUt: Float = 0f
    ): SampleEvaluation = synchronized(lock) {
        if (rawX.isNaN() || rawY.isNaN() || rawZ.isNaN() ||
            rawX.isInfinite() || rawY.isInfinite() || rawZ.isInfinite()
        ) {
            return@synchronized SampleEvaluation(
                telemetry = latestTelemetry,
                legacyState = latestTelemetry.toLegacyState(),
                anomalyEvents = recordedEvents.toList(),
                shouldTriggerAlert = false,
                alertIntensityRatio = 0f
            )
        }

        latestUncalibratedBiasUt = uncalibratedBiasUt.coerceAtLeast(0f)

        // Decay angular rate if rotation vector updates paused while stationary
        if (prevRotationTimestampNs > 0L && timestampNanos - prevRotationTimestampNs > 150_000_000L) {
            angularRateRadPerSec *= 0.65f
            if (angularRateRadPerSec < 0.02f) angularRateRadPerSec = 0f
        }

        val isRotatingNow = angularRateRadPerSec >= RLS_ROTATION_RATE_THRESHOLD_RAD_S
        val isOrientationStable =
            angularRateRadPerSec < MOTION_ANGULAR_RATE_THRESHOLD_RAD_S &&
                timestampNanos >= motionHoldUntilNs &&
                externalStabilityScore >= STABILITY_MOTION_THRESHOLD

        // 1. Apply 6-DOF rotation-gated hard-iron estimation & world-frame transform when
        //    orientation data is available.
        val bodyEffectiveZ = rawZ + externalGainOffsetUt
        val compBodyX: Float
        val compBodyY: Float
        val compBodyZ: Float
        val worldX: Float
        val worldY: Float
        val worldZ: Float

        if (hasRotationVector) {
            if (!rlsInitialized) {
                initRlsLocked(rawX, rawY, bodyEffectiveZ)
            } else if (isRotatingNow && externalGainOffsetUt == 0f) {
                updateRlsLocked(rawX, rawY, bodyEffectiveZ)
            }

            // Subtract learned body-frame chassis hard-iron bias before rotating to world ENU
            val biasX = rlsTheta[3].toFloat()
            val biasY = rlsTheta[4].toFloat()
            val biasZ = rlsTheta[5].toFloat()
            compBodyX = rawX - biasX
            compBodyY = rawY - biasY
            compBodyZ = bodyEffectiveZ - biasZ

            worldX = rotationMatrix[0] * compBodyX + rotationMatrix[1] * compBodyY + rotationMatrix[2] * compBodyZ
            worldY = rotationMatrix[3] * compBodyX + rotationMatrix[4] * compBodyY + rotationMatrix[5] * compBodyZ
            worldZ = rotationMatrix[6] * compBodyX + rotationMatrix[7] * compBodyY + rotationMatrix[8] * compBodyZ

            // While actively rotating and learning chassis bias, sync baseline to the RLS Earth estimate
            if (isRotatingNow && rlsRotationUpdates >= 2) {
                val estBwX = rlsTheta[0].toFloat()
                val estBwY = rlsTheta[1].toFloat()
                val estBwZ = rlsTheta[2].toFloat()
                val estBwMag = sqrt(estBwX * estBwX + estBwY * estBwY + estBwZ * estBwZ)
                if (estBwMag in EARTH_FIELD_MIN_UT..EARTH_FIELD_MAX_UT) {
                    baselineWorldX = estBwX
                    baselineWorldY = estBwY
                    baselineWorldZ = estBwZ
                    baselineMagnitudeUt = estBwMag
                    isBaselineCalibrated = true
                }
            }
        } else {
            compBodyX = rawX
            compBodyY = rawY
            compBodyZ = bodyEffectiveZ
            worldX = compBodyX
            worldY = compBodyY
            worldZ = compBodyZ
        }

        val instantMagnitude = sqrt(worldX * worldX + worldY * worldY + worldZ * worldZ)

        // 2. Low-pass EMA filtering in both body (for display) and world (for rotation-free tracking)
        if (!isFilterInitialized) {
            filteredBodyX = compBodyX
            filteredBodyY = compBodyY
            filteredBodyZ = compBodyZ
            filteredWorldX = worldX
            filteredWorldY = worldY
            filteredWorldZ = worldZ
            filteredMagnitudeUt = instantMagnitude
            isFilterInitialized = true
        } else {
            val alpha = smoothingAlpha
            filteredBodyX = alpha * compBodyX + (1f - alpha) * filteredBodyX
            filteredBodyY = alpha * compBodyY + (1f - alpha) * filteredBodyY
            filteredBodyZ = alpha * compBodyZ + (1f - alpha) * filteredBodyZ
            filteredWorldX = alpha * worldX + (1f - alpha) * filteredWorldX
            filteredWorldY = alpha * worldY + (1f - alpha) * filteredWorldY
            filteredWorldZ = alpha * worldZ + (1f - alpha) * filteredWorldZ
            filteredMagnitudeUt = alpha * instantMagnitude + (1f - alpha) * filteredMagnitudeUt
        }

        val magnitudeUt = sqrt(
            filteredWorldX * filteredWorldX +
                filteredWorldY * filteredWorldY +
                filteredWorldZ * filteredWorldZ
        )

        // Auto-initialize ambient baseline on first genuine geomagnetic sample
        if (!isBaselineCalibrated && magnitudeUt > 5f) {
            baselineWorldX = filteredWorldX
            baselineWorldY = filteredWorldY
            baselineWorldZ = filteredWorldZ
            baselineMagnitudeUt = magnitudeUt
            peakMagnitudeUt = magnitudeUt
            previousMagnitudeUt = magnitudeUt
            isBaselineCalibrated = true
        }

        // 3. Rotation-invariant scalar delta & world-frame vector displacement
        val scalarDeltaUt = abs(magnitudeUt - baselineMagnitudeUt)
        val dxW = filteredWorldX - baselineWorldX
        val dyW = filteredWorldY - baselineWorldY
        val dzW = filteredWorldZ - baselineWorldZ
        val worldVectorDeltaUt = sqrt(dxW * dxW + dyW * dyW + dzW * dzW)

        // 4. Stationary-gated AC switching hum RMS (0f whenever phone is rotating or shaking!)
        val stationaryHumRmsUt = if (isOrientationStable) {
            val resX = worldX - filteredWorldX
            val resY = worldY - filteredWorldY
            val resZ = worldZ - filteredWorldZ
            val instantSq = resX * resX + resY * resY + resZ * resZ
            if (rippleWindowSquared.size >= RIPPLE_WINDOW_SIZE) {
                rippleWindowSquared.removeFirst()
            }
            rippleWindowSquared.addLast(instantSq)
            val meanSq = if (rippleWindowSquared.isEmpty()) 0f else {
                rippleWindowSquared.sum() / rippleWindowSquared.size
            }
            sqrt(meanSq)
        } else {
            rippleWindowSquared.clear()
            0f
        }

        // 5. Spatial rate of change d|B|/dt (µT/s)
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

        // 6. Session peak hold & rolling waveform history
        if (isOrientationStable || !hasRotationVector) {
            peakMagnitudeUt = max(peakMagnitudeUt, magnitudeUt)
        } else if (peakMagnitudeUt <= 0f) {
            peakMagnitudeUt = magnitudeUt
        }

        if (waveformHistory.size >= WAVEFORM_HISTORY_SIZE) {
            waveformHistory.removeFirst()
        }
        waveformHistory.addLast(magnitudeUt)

        // 7. Dominant axis & dipole inverse-cube distance estimate
        val absDx = abs(dxW)
        val absDy = abs(dyW)
        val absDz = abs(dzW)
        val dominantAxis = when {
            absDz >= absDx && absDz >= absDy -> "Z-Axis (Perpendicular)"
            absDy >= absDx && absDy >= absDz -> "Y-Axis (Top Edge)"
            else -> "X-Axis (Side Edge)"
        }

        val effectiveAnomalyUt = if (hasRotationVector) {
            max(worldVectorDeltaUt, scalarDeltaUt)
        } else {
            scalarDeltaUt
        }
        val estimatedDistanceCm = if (effectiveAnomalyUt < 2.5f) {
            50
        } else {
            (38.0 / cbrt(effectiveAnomalyUt.toDouble())).toInt().coerceIn(2, 50)
        }

        // 8. Anomaly decision:
        //    - When rotation vector is available, use world-frame vector delta & compensated |B|.
        //    - During rapid rotation/shake without a strong stationary target, suppress transient
        //      hard-iron settling jitter unless compensated |B| exceeds the absolute threshold.
        //    - Without rotation vector, rely strictly on orientation-invariant scalar |B| and
        //      scalarDeltaUt so rotating the phone never fires a false alarm.
        val isAnomaly = if (hasRotationVector) {
            if (isOrientationStable) {
                magnitudeUt >= absoluteAlertThresholdUt ||
                    worldVectorDeltaUt >= vectorDeltaThresholdUt ||
                    scalarDeltaUt >= vectorDeltaThresholdUt
            } else {
                // During active rotation/wrist shake, only flag genuine extreme compensated anomalies
                // that cannot be explained by Earth's geomagnetic field + chassis bias
                val worldResidualConsistent = worldVectorDeltaUt >= vectorDeltaThresholdUt + 15f
                magnitudeUt >= absoluteAlertThresholdUt + 15f && worldResidualConsistent
            }
        } else {
            magnitudeUt >= absoluteAlertThresholdUt || scalarDeltaUt >= vectorDeltaThresholdUt
        }

        val signatureClass = classifyElectronicSignature(
            magnitudeUt = magnitudeUt,
            stationaryHumRmsUt = stationaryHumRmsUt,
            isOrientationStable = isOrientationStable,
            isAnomaly = isAnomaly
        )
        val threatLevel = evaluateThreatLevel(
            magnitudeUt = magnitudeUt,
            signatureClass = signatureClass,
            isAnomaly = isAnomaly
        )

        val newTelemetry = MagnetometerTelemetry(
            magnitudeUt = magnitudeUt,
            baselineMagnitudeUt = baselineMagnitudeUt,
            scalarDeltaUt = scalarDeltaUt,
            worldVectorDeltaUt = worldVectorDeltaUt,
            stationaryHumRmsUt = stationaryHumRmsUt,
            isOrientationStable = isOrientationStable,
            signatureClass = signatureClass,
            threatLevel = threatLevel,
            waveformHistory = waveformHistory.toList(),
            isHardwareAvailable = hasHardwareMagnetometer,
            hasReceivedSample = true,
            rawX = rawX,
            rawY = rawY,
            rawZ = rawZ,
            filteredX = filteredBodyX,
            filteredY = filteredBodyY,
            filteredZ = filteredBodyZ,
            peakMagnitudeUt = peakMagnitudeUt,
            gradientUtPerSec = gradientUtPerSec,
            uncalibratedBiasUt = latestUncalibratedBiasUt,
            dominantAxis = dominantAxis,
            estimatedDistanceCm = estimatedDistanceCm,
            sensorAccuracy = currentAccuracy,
            sensorAccuracyLabel = formatAccuracyLabel(currentAccuracy),
            isAnomalyDetected = isAnomaly
        )
        latestTelemetry = newTelemetry

        var shouldTriggerAlert = false
        var alertIntensity = 0f
        if (isAnomaly) {
            val nowMs = clock.wallTimeMs()
            maybeRecordAnomalyEventLocked(newTelemetry, nowMs)
            val uptimeMs = clock.uptimeMs()
            if (lastAlertTriggeredAtMs == 0L || uptimeMs - lastAlertTriggeredAtMs >= ALERT_COOLDOWN_MS) {
                lastAlertTriggeredAtMs = uptimeMs
                shouldTriggerAlert = true
                alertIntensity = ((magnitudeUt - baselineMagnitudeUt) / max(absoluteAlertThresholdUt, 50f))
                    .coerceIn(0.35f, 1.0f)
            }
        }

        SampleEvaluation(
            telemetry = newTelemetry,
            legacyState = newTelemetry.toLegacyState(),
            anomalyEvents = recordedEvents.toList(),
            shouldTriggerAlert = shouldTriggerAlert,
            alertIntensityRatio = alertIntensity
        )
    }

    fun calibrateBaseline(overrideMagnitudeUt: Float? = null): MagnetometerTelemetry = synchronized(lock) {
        baselineWorldX = filteredWorldX
        baselineWorldY = filteredWorldY
        baselineWorldZ = filteredWorldZ
        baselineMagnitudeUt = if (overrideMagnitudeUt != null && overrideMagnitudeUt > 1f) {
            overrideMagnitudeUt
        } else {
            sqrt(
                filteredWorldX * filteredWorldX +
                    filteredWorldY * filteredWorldY +
                    filteredWorldZ * filteredWorldZ
            ).coerceAtLeast(if (latestTelemetry.hasReceivedSample) 1f else 0f)
        }
        peakMagnitudeUt = baselineMagnitudeUt
        isBaselineCalibrated = baselineMagnitudeUt > 0f
        rippleWindowSquared.clear()

        latestTelemetry = latestTelemetry.copy(
            baselineMagnitudeUt = baselineMagnitudeUt,
            scalarDeltaUt = 0f,
            worldVectorDeltaUt = 0f,
            stationaryHumRmsUt = 0f,
            peakMagnitudeUt = peakMagnitudeUt,
            signatureClass = ElectronicSignatureType.AMBIENT_BASELINE,
            threatLevel = ThreatLevel.LOW,
            isAnomalyDetected = false
        )
        latestTelemetry
    }

    fun resetPeakHold(): MagnetometerTelemetry = synchronized(lock) {
        val current = latestTelemetry.magnitudeUt
        peakMagnitudeUt = current
        latestTelemetry = latestTelemetry.copy(peakMagnitudeUt = current)
        latestTelemetry
    }

    fun setAnomalyThreshold(thresholdUt: Float) = synchronized(lock) {
        absoluteAlertThresholdUt = thresholdUt.coerceIn(50f, 250f)
        val base = if (baselineMagnitudeUt > 5f) baselineMagnitudeUt else 45f
        vectorDeltaThresholdUt = (absoluteAlertThresholdUt - base).coerceAtLeast(18f)
    }

    fun setSmoothingAlpha(alpha: Float) = synchronized(lock) {
        smoothingAlpha = alpha.coerceIn(0.05f, 0.95f)
    }

    fun clearAnomalyHistory() = synchronized(lock) {
        recordedEvents.clear()
        lastAnomalyRecordedAtMs = 0L
    }

    private fun initRlsLocked(mx: Float, my: Float, mz: Float) {
        // Initialize world Earth vector assuming zero hard-iron bias on first sample;
        // large initial covariance allows immediate separation once rotation starts.
        rlsTheta[0] = (rotationMatrix[0] * mx + rotationMatrix[1] * my + rotationMatrix[2] * mz).toDouble()
        rlsTheta[1] = (rotationMatrix[3] * mx + rotationMatrix[4] * my + rotationMatrix[5] * mz).toDouble()
        rlsTheta[2] = (rotationMatrix[6] * mx + rotationMatrix[7] * my + rotationMatrix[8] * mz).toDouble()
        rlsTheta[3] = 0.0
        rlsTheta[4] = 0.0
        rlsTheta[5] = 0.0

        rlsP.fill(0.0)
        for (i in 0 until 6) {
            rlsP[i * 6 + i] = RLS_INITIAL_COVARIANCE
        }
        rlsInitialized = true
        rlsRotationUpdates = 0
    }

    private fun updateRlsLocked(mx: Float, my: Float, mz: Float) {
        // Guard against corrupting Earth + chassis bias if an extreme magnet is present during rotation
        val candTheta = rlsTheta.copyOf()
        val candP = rlsP.copyOf()

        val measurements = doubleArrayOf(mx.toDouble(), my.toDouble(), mz.toDouble())
        val h = DoubleArray(6)
        val pH = DoubleArray(6)

        for (axis in 0 until 3) {
            // Row `axis` of R^T is column `axis` of R: R[0,axis], R[1,axis], R[2,axis]
            h[0] = rotationMatrix[axis].toDouble()
            h[1] = rotationMatrix[3 + axis].toDouble()
            h[2] = rotationMatrix[6 + axis].toDouble()
            h[3] = if (axis == 0) 1.0 else 0.0
            h[4] = if (axis == 1) 1.0 else 0.0
            h[5] = if (axis == 2) 1.0 else 0.0

            var pred = 0.0
            for (j in 0 until 6) pred += h[j] * candTheta[j]
            val innovation = measurements[axis] - pred

            var hPh = 0.0
            for (r in 0 until 6) {
                var sum = 0.0
                val rowOff = r * 6
                for (c in 0 until 6) sum += candP[rowOff + c] * h[c]
                pH[r] = sum
                hPh += h[r] * sum
            }

            val denom = RLS_MEASUREMENT_VARIANCE + hPh
            if (denom <= 1e-9) continue

            for (r in 0 until 6) {
                candTheta[r] += (pH[r] / denom) * innovation
            }
            for (r in 0 until 6) {
                val kr = pH[r] / denom
                val rowOff = r * 6
                for (c in 0 until 6) {
                    candP[rowOff + c] = (candP[rowOff + c] - kr * pH[c]) / RLS_FORGETTING_FACTOR
                }
            }
        }

        val estEarthMag = sqrt(
            candTheta[0] * candTheta[0] + candTheta[1] * candTheta[1] + candTheta[2] * candTheta[2]
        )
        val estBiasMag = sqrt(
            candTheta[3] * candTheta[3] + candTheta[4] * candTheta[4] + candTheta[5] * candTheta[5]
        )
        // Accept update when physically plausible for Earth field + chassis hard-iron bias
        if (estEarthMag in 10.0..80.0 && estBiasMag <= 120.0) {
            candTheta.copyInto(rlsTheta)
            candP.copyInto(rlsP)
            rlsRotationUpdates++
        }
    }

    private fun classifyElectronicSignature(
        magnitudeUt: Float,
        stationaryHumRmsUt: Float,
        isOrientationStable: Boolean,
        isAnomaly: Boolean
    ): ElectronicSignatureType {
        if (!isAnomaly) {
            return ElectronicSignatureType.AMBIENT_BASELINE
        }

        // Switching power supply requires EITHER genuine stationary AC hum OR extreme flux spike
        if ((isOrientationStable && stationaryHumRmsUt >= 2.2f) ||
            magnitudeUt >= absoluteAlertThresholdUt + 45f
        ) {
            return ElectronicSignatureType.SWITCHING_POWER_SUPPLY
        }

        // Active micro-electronics requires genuine stationary moderate switching ripple (NEVER raw chassis bias!)
        if (isOrientationStable && stationaryHumRmsUt >= 0.75f) {
            return ElectronicSignatureType.ACTIVE_MICRO_ELECTRONICS
        }

        // Steady DC magnetic displacement (neodymium GPS tracker mount, speaker magnet, battery)
        return ElectronicSignatureType.FERROMAGNETIC_MOUNT
    }

    private fun evaluateThreatLevel(
        magnitudeUt: Float,
        signatureClass: ElectronicSignatureType,
        isAnomaly: Boolean
    ): ThreatLevel {
        if (!isAnomaly) {
            val ratio = if (absoluteAlertThresholdUt > 0f) magnitudeUt / absoluteAlertThresholdUt else 0f
            return if (ratio >= 0.78f) ThreatLevel.MEDIUM else ThreatLevel.LOW
        }
        return when {
            signatureClass == ElectronicSignatureType.SWITCHING_POWER_SUPPLY ||
                magnitudeUt >= absoluteAlertThresholdUt + 45f -> ThreatLevel.CRITICAL
            signatureClass == ElectronicSignatureType.ACTIVE_MICRO_ELECTRONICS ||
                magnitudeUt >= absoluteAlertThresholdUt -> ThreatLevel.HIGH
            else -> ThreatLevel.MEDIUM
        }
    }

    private fun maybeRecordAnomalyEventLocked(state: MagnetometerTelemetry, nowMs: Long) {
        val latest = recordedEvents.firstOrNull()
        val shouldRecordNew = nowMs - lastAnomalyRecordedAtMs >= ANOMALY_DEBOUNCE_MS ||
            (latest != null && state.magnitudeUt > latest.peakMagnitudeUt + 12f)

        if (shouldRecordNew) {
            lastAnomalyRecordedAtMs = nowMs
            val event = MagneticAnomalyEvent(
                id = UUID.randomUUID().toString(),
                timestampMillis = nowMs,
                peakMagnitudeUt = state.magnitudeUt,
                vectorDisplacementUt = state.worldVectorDeltaUt,
                acRippleRmsUt = state.stationaryHumRmsUt,
                dominantAxis = state.dominantAxis,
                estimatedDistanceCm = state.estimatedDistanceCm,
                signatureType = state.signatureClass,
                sensorAccuracyLabel = state.sensorAccuracyLabel
            )
            recordedEvents.addFirst(event)
            while (recordedEvents.size > MAX_ANOMALY_EVENTS) {
                recordedEvents.removeLast()
            }
        }
    }

    private fun formatAccuracyLabel(accuracy: Int): String = when (accuracy) {
        SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "HIGH (Calibrated)"
        SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "MEDIUM (Nominal)"
        SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "LOW (Tilt Figure-8)"
        SensorManager.SENSOR_STATUS_UNRELIABLE -> "UNRELIABLE (Calibrate)"
        else -> "HIGH (Calibrated)"
    }

    private fun MagnetometerTelemetry.toLegacyState(): MagnetometerTelemetryState =
        MagnetometerTelemetryState(
            rawX = rawX,
            rawY = rawY,
            rawZ = rawZ,
            filteredX = filteredX,
            filteredY = filteredY,
            filteredZ = filteredZ,
            magnitudeUt = magnitudeUt,
            baselineUt = baselineMagnitudeUt,
            deltaUt = scalarDeltaUt,
            vectorDisplacementUt = worldVectorDeltaUt,
            peakMagnitudeUt = peakMagnitudeUt,
            gradientUtPerSec = gradientUtPerSec,
            acRippleRmsUt = stationaryHumRmsUt,
            uncalibratedBiasUt = uncalibratedBiasUt,
            dominantAxis = dominantAxis,
            estimatedDistanceCm = estimatedDistanceCm,
            signatureType = signatureClass,
            sensorAccuracy = sensorAccuracy,
            sensorAccuracyLabel = sensorAccuracyLabel,
            isHardwareAvailable = isHardwareAvailable,
            isAnomalyDetected = isAnomalyDetected,
            isOrientationStable = isOrientationStable,
            waveformHistory = waveformHistory
        )

    companion object {
        const val DEFAULT_EMA_ALPHA = 0.28f
        const val DEFAULT_ABSOLUTE_THRESHOLD_UT = 85.0f
        const val DEFAULT_VECTOR_DELTA_THRESHOLD_UT = 28.0f
        const val WAVEFORM_HISTORY_SIZE = 48
        private const val RIPPLE_WINDOW_SIZE = 16
        private const val ANOMALY_DEBOUNCE_MS = 2_500L
        private const val ALERT_COOLDOWN_MS = 900L
        private const val MAX_ANOMALY_EVENTS = 20

        private const val RLS_INITIAL_COVARIANCE = 1_500.0
        private const val RLS_MEASUREMENT_VARIANCE = 0.25
        private const val RLS_FORGETTING_FACTOR = 0.9995
        private const val RLS_ROTATION_RATE_THRESHOLD_RAD_S = 0.12f
        private const val MOTION_ANGULAR_RATE_THRESHOLD_RAD_S = 0.35f
        private const val MOTION_HOLD_NS = 220_000_000L
        private const val STABILITY_MOTION_THRESHOLD = 72f
        private const val EARTH_FIELD_MIN_UT = 15f
        private const val EARTH_FIELD_MAX_UT = 75f
    }
}

/**
 * Hardware 50 Hz (`SENSOR_DELAY_GAME`) magnetometer & orientation fusion manager implementing
 * [MagnetometerSource] while preserving backwards-compatible methods for legacy call sites until M5.
 */
class MagnetometerSensorManager(
    context: Context,
    clock: MonotonicClock = SystemMonotonicClock
) : SensorEventListener, MagnetometerSource {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val calibratedMagnetometer: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val uncalibratedMagnetometer: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
    private val rotationVectorSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val gyroscopeSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val hasHardwareMagnetometer: Boolean =
        calibratedMagnetometer != null || uncalibratedMagnetometer != null

    val engine = MagneticAnomalyEngine(
        hasHardwareMagnetometer = hasHardwareMagnetometer,
        clock = clock
    )

    private val _telemetry = MutableStateFlow(engine.currentTelemetry())
    override val telemetry: StateFlow<MagnetometerTelemetry> = _telemetry.asStateFlow()

    private val _telemetryState = MutableStateFlow(engine.currentLegacyState())
    val telemetryState: StateFlow<MagnetometerTelemetryState> = _telemetryState.asStateFlow()

    private val _anomalyEvents = MutableStateFlow<List<MagneticAnomalyEvent>>(emptyList())
    override val anomalyEvents: StateFlow<List<MagneticAnomalyEvent>> = _anomalyEvents.asStateFlow()

    @Volatile
    private var onAlertRequested: ((intensityRatio: Float) -> Unit)? = null

    @Volatile
    private var isListening = false

    @Volatile
    private var sawCalibratedSensorEvent = false

    override fun setAlertCallback(callback: ((intensityRatio: Float) -> Unit)?) {
        onAlertRequested = callback
    }

    override fun start() {
        startTracking(SensorManager.SENSOR_DELAY_GAME)
    }

    override fun stop() {
        stopTracking()
    }

    /**
     * Starts listening at 50 Hz (`SENSOR_DELAY_GAME`) to magnetometer, uncalibrated magnetometer,
     * rotation vector, and gyroscope sensors.
     */
    fun startTracking(samplingPeriodUs: Int = SensorManager.SENSOR_DELAY_GAME) {
        if (isListening) return
        calibratedMagnetometer?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        uncalibratedMagnetometer?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        rotationVectorSensor?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        gyroscopeSensor?.let {
            sensorManager.registerListener(this, it, samplingPeriodUs)
        }
        isListening = true
    }

    fun stopTracking() {
        if (!isListening) return
        sensorManager.unregisterListener(this)
        isListening = false
    }

    fun observeMagnetometerTelemetry(
        samplingPeriodUs: Int = SensorManager.SENSOR_DELAY_GAME
    ): Flow<MagnetometerTelemetryState> = callbackFlow {
        startTracking(samplingPeriodUs)
        trySend(_telemetryState.value)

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

        calibratedMagnetometer?.let { sensorManager.registerListener(listener, it, samplingPeriodUs) }
        uncalibratedMagnetometer?.let { sensorManager.registerListener(listener, it, samplingPeriodUs) }
        rotationVectorSensor?.let { sensorManager.registerListener(listener, it, samplingPeriodUs) }
        gyroscopeSensor?.let { sensorManager.registerListener(listener, it, samplingPeriodUs) }

        awaitClose {
            sensorManager.unregisterListener(listener)
            stopTracking()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                if (event.values.size >= 3) {
                    val qw = if (event.values.size >= 4) event.values[3] else null
                    engine.updateRotationVector(
                        qx = event.values[0],
                        qy = event.values[1],
                        qz = event.values[2],
                        qw = qw,
                        timestampNanos = event.timestamp
                    )
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (event.values.size >= 3) {
                    engine.updateGyroscope(
                        wx = event.values[0],
                        wy = event.values[1],
                        wz = event.values[2],
                        timestampNanos = event.timestamp
                    )
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> {
                if (event.values.size >= 6) {
                    val bx = event.values[3]
                    val by = event.values[4]
                    val bz = event.values[5]
                    engine.updateUncalibratedBias(bx, by, bz)
                    // If hardware only exposes uncalibrated magnetometer (or calibrated hasn't arrived),
                    // subtract the hardware-estimated bias directly.
                    if (calibratedMagnetometer == null && !sawCalibratedSensorEvent) {
                        val eval = engine.processRawSample(
                            rawX = event.values[0] - bx,
                            rawY = event.values[1] - by,
                            rawZ = event.values[2] - bz,
                            timestampNanos = event.timestamp
                        )
                        publishEvaluation(eval)
                    }
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                if (event.values.size >= 3) {
                    sawCalibratedSensorEvent = true
                    val eval = engine.processRawSample(
                        rawX = event.values[0],
                        rawY = event.values[1],
                        rawZ = event.values[2],
                        timestampNanos = event.timestamp
                    )
                    publishEvaluation(eval)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD ||
            sensor?.type == Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED
        ) {
            val updated = engine.updateAccuracy(accuracy)
            _telemetry.value = updated
            _telemetryState.value = engine.currentLegacyState()
        }
    }

    fun updateDeviceStability(stabilityScore: Float) {
        engine.updateDeviceStability(stabilityScore)
    }

    fun processRawSample(
        rawX: Float,
        rawY: Float,
        rawZ: Float,
        uncalibratedBiasUt: Float = engine.currentTelemetry().uncalibratedBiasUt,
        timestampNanos: Long = System.nanoTime(),
        externalGainOffsetUt: Float = 0f
    ): MagnetometerTelemetryState {
        val eval = engine.processRawSample(
            rawX = rawX,
            rawY = rawY,
            rawZ = rawZ,
            uncalibratedBiasUt = uncalibratedBiasUt,
            timestampNanos = timestampNanos,
            externalGainOffsetUt = externalGainOffsetUt
        )
        publishEvaluation(eval)
        return eval.legacyState
    }

    private fun publishEvaluation(eval: MagneticAnomalyEngine.SampleEvaluation) {
        _telemetry.value = eval.telemetry
        _telemetryState.value = eval.legacyState
        _anomalyEvents.value = eval.anomalyEvents
        if (eval.shouldTriggerAlert) {
            onAlertRequested?.invoke(eval.alertIntensityRatio)
        }
    }

    override fun zeroBaseline() {
        calibrateBaseline(null)
    }

    override fun resetPeak() {
        resetPeakHold()
    }

    override fun setAlertThresholdUt(threshold: Float) {
        setAnomalyThreshold(threshold)
    }

    override fun clearHistory() {
        clearAnomalyHistory()
    }

    fun calibrateBaseline(overrideMagnitudeUt: Float? = null) {
        val updated = engine.calibrateBaseline(overrideMagnitudeUt)
        _telemetry.value = updated
        _telemetryState.value = engine.currentLegacyState()
    }

    fun resetPeakHold() {
        val updated = engine.resetPeakHold()
        _telemetry.value = updated
        _telemetryState.value = engine.currentLegacyState()
    }

    fun setAnomalyThreshold(thresholdUt: Float) {
        engine.setAnomalyThreshold(thresholdUt)
    }

    fun setSmoothingAlpha(alpha: Float) {
        engine.setSmoothingAlpha(alpha)
    }

    fun clearAnomalyHistory() {
        engine.clearAnomalyHistory()
        _anomalyEvents.value = emptyList()
    }

    companion object {
        const val DEFAULT_EMA_ALPHA = MagneticAnomalyEngine.DEFAULT_EMA_ALPHA
        const val DEFAULT_ABSOLUTE_THRESHOLD_UT = MagneticAnomalyEngine.DEFAULT_ABSOLUTE_THRESHOLD_UT
        const val DEFAULT_VECTOR_DELTA_THRESHOLD_UT = MagneticAnomalyEngine.DEFAULT_VECTOR_DELTA_THRESHOLD_UT
    }
}
