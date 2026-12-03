package com.example.util

import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityAnomalySignature
import com.example.data.model.ProximityDetectionState
import com.example.data.model.UltrasonicSonarMode
import java.util.UUID
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class ProximityEvaluationResult(
    val state: ProximityDetectionState,
    val newAnomalyEvent: ProximityAnomalyEvent? = null,
    val shouldTriggerAlert: Boolean = false
)

/**
 * Pure-Kotlin sensor fusion engine combining:
 * 1. Hardware Proximity (`Sensor.TYPE_PROXIMITY`, binary or continuous cm)
 * 2. Ambient Light (`Sensor.TYPE_LIGHT` via scale-invariant log-luminance variance with slow-EMA
 *    adaptive baseline so walking from a lit room into a shadow never causes persistent false alarms)
 * 3. Ultrasonic Acoustic Sonar (`UltrasonicEchoDsp` active echo ranging + passive 18.8–21.2 kHz energy)
 * 4. Accelerometer motion stability damping
 *
 * Strict M3 Modality Invariants:
 * - Slow-EMA adaptive log-lux baseline tracks monotonic room-lighting / shadow transitions cleanly
 *   (e.g., walking 500 -> 80 lux produces 0 shadow false alarms) while preserving rapid localized
 *   aperture flicker detection.
 * - Strict `STANDBY` vs `ACTIVE` separation: binary proximity wall touches while ultrasonic sonar
 *   is in `STANDBY` NEVER fabricate `ULTRASONIC_DISTANCE_JITTER`.
 */
class ProximityFluctuationEngine(
    private val hasProximitySensor: Boolean = true,
    private val hasLightSensor: Boolean = true,
    private val proximityMaxRangeCm: Float = 5.0f
) {
    private val lock = Any()

    // Hardware proximity state
    private var currentProximityCm: Float = proximityMaxRangeCm.coerceAtLeast(1.0f)
    private var isProximityNear: Boolean = false
    private var sawIntermediateProximityValue: Boolean = false
    private val proximityTransitionTimestamps = ArrayDeque<Long>()

    // Ambient light (log-luminance with slow-EMA adaptive baseline)
    private var currentLux: Float = 0f
    private var baselineLux: Float = 0f
    private var baselineLogLux: Float = 0f
    private var isLightBaselineInitialized: Boolean = false
    private var previousLogLux: Float = 0f
    private var lastLightSampleMs: Long = 0L
    private var consecutiveMonotonicSteps: Int = 0
    private var lastStepSign: Int = 0
    private var lightSignReversalsInWindow: Int = 0
    private val logLuxWindow = ArrayDeque<Float>(FLUCTUATION_WINDOW_SIZE)
    private val luxFluctuationHistory = ArrayDeque<Float>(WAVEFORM_HISTORY_SIZE)

    // Ultrasonic sonar & fused distance state
    private var sonarMode: UltrasonicSonarMode = UltrasonicSonarMode.STANDBY
    private var isSonarRunning: Boolean = false
    private var sonarStatusMessage: String =
        "Hardware light & proximity active • Enable ultrasonic sonar for acoustic ranging"
    private var emaUltrasonicDistanceCm: Float? = null
    private var lastUltrasonicSnrDb: Float = 0f
    private var lastUltrasonicBandEnergyDb: Float = -96f
    private var hasUltrasonicEchoLock: Boolean = false
    private var latestEchogramBins: List<Float> = emptyList()
    private var latestEchogramThresholdNorm: Float = 0.35f
    private var baselineUltrasonicBandEnergyDb: Float = -78f
    private var isUltrasonicNoiseCalibrated: Boolean = false

    private val distanceWindowCm = ArrayDeque<Float>(FLUCTUATION_WINDOW_SIZE)
    private val distanceHistoryCm = ArrayDeque<Float>(WAVEFORM_HISTORY_SIZE)

    // Motion & configuration
    private var deviceStability: Float = 98f
    private var sensitivity: Float = 0.60f
    private var lastAnomalyRecordedAtMs: Long = 0L
    private var lastAlertTriggeredAtMs: Long = 0L
    private val anomalyEvents = ArrayDeque<ProximityAnomalyEvent>(MAX_ANOMALY_EVENTS)

    fun currentState(): ProximityDetectionState = synchronized(lock) {
        evaluateLocked(nowMs = 0L, recordEvents = false).state
    }

    fun currentAnomalyEvents(): List<ProximityAnomalyEvent> = synchronized(lock) {
        anomalyEvents.toList()
    }

    fun onProximitySample(
        distanceCm: Float,
        nowMs: Long
    ): ProximityEvaluationResult = synchronized(lock) {
        val safeMax = proximityMaxRangeCm.coerceAtLeast(1.0f)
        val clamped = distanceCm.coerceIn(0f, safeMax)
        val nearThreshold = min(safeMax * 0.7f, 4.0f)
        val nextIsNear = clamped < nearThreshold

        // Detect continuous vs binary sensor behavior dynamically
        if (clamped > 0.25f && clamped < safeMax - 0.25f) {
            sawIntermediateProximityValue = true
        }

        if (nextIsNear != isProximityNear) {
            proximityTransitionTimestamps.addLast(nowMs)
            pruneOldTransitionsLocked(nowMs)
        }

        currentProximityCm = clamped
        isProximityNear = nextIsNear

        // Only push continuous hardware proximity distance into distance fluctuation buffer when
        // ultrasonic echo ranging is not actively locked (and avoid contaminating with binary toggles).
        if (!hasUltrasonicEchoLock && sawIntermediateProximityValue) {
            pushDistanceSampleLocked(clamped)
        }

        evaluateLocked(nowMs = nowMs, recordEvents = true)
    }

    fun onLightSample(
        lux: Float,
        nowMs: Long
    ): ProximityEvaluationResult = synchronized(lock) {
        val safeLux = lux.coerceAtLeast(0f)
        currentLux = safeLux
        val logLux = ln(1.0 + safeLux.toDouble()).toFloat()

        if (!isLightBaselineInitialized) {
            baselineLux = safeLux.coerceAtLeast(1f)
            baselineLogLux = logLux
            previousLogLux = logLux
            lastLightSampleMs = nowMs
            isLightBaselineInitialized = true
            logLuxWindow.clear()
            logLuxWindow.addLast(logLux)
            luxFluctuationHistory.addLast(0f)
            return@synchronized evaluateLocked(nowMs = nowMs, recordEvents = false)
        }

        val signedStep = logLux - previousLogLux
        val instantStep = abs(signedStep)
        val stepSign = when {
            signedStep > 0.04f -> 1
            signedStep < -0.04f -> -1
            else -> 0
        }
        if (stepSign != 0) {
            if (lastStepSign != 0 && stepSign != lastStepSign) {
                lightSignReversalsInWindow = (lightSignReversalsInWindow + 1).coerceAtMost(8)
                consecutiveMonotonicSteps = 0
            } else {
                consecutiveMonotonicSteps++
            }
            lastStepSign = stepSign
        } else {
            // Steady illumination decays oscillation memory so a steady shadow settles smoothly
            if (lightSignReversalsInWindow > 0) lightSignReversalsInWindow--
        }

        // Slow-EMA adaptive log-lux baseline:
        // Adapts toward steady or monotonic shadow transitions (e.g., walking 500 -> 80 lux)
        // while remaining slower during rapid oscillatory aperture sweeps.
        val dtMs = if (lastLightSampleMs > 0L && nowMs > lastLightSampleMs) {
            (nowMs - lastLightSampleMs).coerceIn(20L, 5_000L)
        } else {
            150L
        }
        lastLightSampleMs = nowMs
        val tauMs = if (lightSignReversalsInWindow >= 2) {
            BASELINE_EMA_TAU_OSCILLATING_MS
        } else {
            BASELINE_EMA_TAU_STEADY_MS
        }
        val adaptAlpha = (1.0 - exp(-dtMs.toDouble() / tauMs)).toFloat().coerceIn(0.02f, 0.45f)
        baselineLogLux = adaptAlpha * logLux + (1f - adaptAlpha) * baselineLogLux
        baselineLux = (exp(baselineLogLux.toDouble()) - 1.0).toFloat().coerceAtLeast(1f)

        if (logLuxWindow.size >= FLUCTUATION_WINDOW_SIZE) {
            logLuxWindow.removeFirst()
        }
        logLuxWindow.addLast(logLux)
        previousLogLux = logLux

        val lightIndex = computeLightFluctuationIndexLocked(instantStep)
        if (luxFluctuationHistory.size >= WAVEFORM_HISTORY_SIZE) {
            luxFluctuationHistory.removeFirst()
        }
        luxFluctuationHistory.addLast(lightIndex)

        evaluateLocked(nowMs = nowMs, recordEvents = true)
    }

    fun onUltrasonicSample(
        measurement: UltrasonicEchoMeasurement,
        mode: UltrasonicSonarMode,
        isRunning: Boolean,
        statusMessage: String,
        nowMs: Long
    ): ProximityEvaluationResult = synchronized(lock) {
        val switchingToActiveLock = measurement.hasEchoLock && !hasUltrasonicEchoLock
        sonarMode = mode
        isSonarRunning = isRunning
        sonarStatusMessage = statusMessage
        lastUltrasonicSnrDb = measurement.echoSnrDb
        lastUltrasonicBandEnergyDb = measurement.ultrasonicBandEnergyDb
        hasUltrasonicEchoLock = measurement.hasEchoLock

        if (isRunning && !isUltrasonicNoiseCalibrated && measurement.ultrasonicBandEnergyDb > -95f) {
            baselineUltrasonicBandEnergyDb = measurement.ultrasonicBandEnergyDb
            isUltrasonicNoiseCalibrated = true
        }

        val rawDist = measurement.distanceCm
        if (isRunning && mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            latestEchogramBins = measurement.echogramBins
            latestEchogramThresholdNorm = measurement.echogramThresholdNormalized
        } else {
            latestEchogramBins = emptyList()
            latestEchogramThresholdNorm = 0.35f
        }

        if (measurement.hasEchoLock && rawDist != null && isRunning && mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            if (switchingToActiveLock) {
                distanceWindowCm.clear()
                emaUltrasonicDistanceCm = rawDist
            } else {
                val prev = emaUltrasonicDistanceCm ?: rawDist
                emaUltrasonicDistanceCm = ULTRASONIC_EMA_ALPHA * rawDist + (1f - ULTRASONIC_EMA_ALPHA) * prev
            }
            pushDistanceSampleLocked(rawDist)
        } else if (!isRunning || mode != UltrasonicSonarMode.ACTIVE_CHIRP) {
            emaUltrasonicDistanceCm = null
            hasUltrasonicEchoLock = false
        }

        evaluateLocked(nowMs = nowMs, recordEvents = true)
    }

    fun onDeviceStabilityUpdated(stability: Float) = synchronized(lock) {
        deviceStability = stability.coerceIn(0f, 100f)
    }

    fun setSensitivity(newSensitivity: Float, nowMs: Long = 0L): ProximityDetectionState = synchronized(lock) {
        sensitivity = newSensitivity.coerceIn(0.15f, 1.0f)
        evaluateLocked(nowMs = nowMs, recordEvents = false).state
    }

    fun calibrateBaseline(nowMs: Long = 0L): ProximityDetectionState = synchronized(lock) {
        baselineLux = currentLux.coerceAtLeast(1f)
        baselineLogLux = ln(1.0 + currentLux.toDouble()).toFloat()
        isLightBaselineInitialized = true
        previousLogLux = baselineLogLux
        lastLightSampleMs = nowMs
        consecutiveMonotonicSteps = 0
        lastStepSign = 0
        lightSignReversalsInWindow = 0
        logLuxWindow.clear()
        logLuxWindow.addLast(previousLogLux)
        if (luxFluctuationHistory.size >= WAVEFORM_HISTORY_SIZE) {
            luxFluctuationHistory.removeFirst()
        }
        luxFluctuationHistory.addLast(0f)
        distanceWindowCm.clear()
        proximityTransitionTimestamps.clear()
        if (isSonarRunning && lastUltrasonicBandEnergyDb > -95f) {
            baselineUltrasonicBandEnergyDb = lastUltrasonicBandEnergyDb
            isUltrasonicNoiseCalibrated = true
        }
        evaluateLocked(nowMs = nowMs, recordEvents = false).state
    }

    fun clearAnomalyHistory() = synchronized(lock) {
        anomalyEvents.clear()
        lastAnomalyRecordedAtMs = 0L
    }

    private fun pushDistanceSampleLocked(distanceCm: Float) {
        if (distanceWindowCm.size >= FLUCTUATION_WINDOW_SIZE) {
            distanceWindowCm.removeFirst()
        }
        distanceWindowCm.addLast(distanceCm)
        if (distanceHistoryCm.size >= WAVEFORM_HISTORY_SIZE) {
            distanceHistoryCm.removeFirst()
        }
        distanceHistoryCm.addLast(distanceCm)
    }

    private fun pruneOldTransitionsLocked(nowMs: Long) {
        while (proximityTransitionTimestamps.isNotEmpty() &&
            nowMs - proximityTransitionTimestamps.first() > TRANSITION_WINDOW_MS
        ) {
            proximityTransitionTimestamps.removeFirst()
        }
    }

    /**
     * Computes localized optical aperture fluctuation (0..100).
     *
     * A monotonic lighting change (walking from a bright room 500 lux into an 80 lux shadow with
     * zero oscillation and no near-proximity aperture) is heavily damped so slow room shadows
     * never produce false alarms, whereas rapid oscillatory dips across a dark pinhole/bezel
     * register strongly.
     */
    private fun computeLightFluctuationIndexLocked(instantStep: Float): Float {
        if (logLuxWindow.size < 2) return 0f
        val mean = logLuxWindow.sum() / logLuxWindow.size
        var varianceSum = 0.0
        for (v in logLuxWindow) {
            val d = v - mean
            varianceSum += (d * d).toDouble()
        }
        val stdDev = sqrt(varianceSum / logLuxWindow.size).toFloat()
        val driftFromBaseline = abs(logLuxWindow.last() - baselineLogLux)

        // Oscillatory sweeps (repeated sign reversals across a recessed pinhole/lens bezel)
        // or proximity-coupled sharp dips earn full sensitivity; monotonic ambient shadows are damped.
        val isOscillatory = lightSignReversalsInWindow >= 1
        val rawIndex = if (isOscillatory || isProximityNear) {
            (stdDev * 115f) + (instantStep * 70f) + (driftFromBaseline * 24f)
        } else {
            // Pure monotonic room-shadow transition without proximity contact: damp strongly
            (stdDev * 32f) + (instantStep * 18f) + (driftFromBaseline * 8f)
        }
        return rawIndex.coerceIn(0f, 100f)
    }

    private fun evaluateLocked(
        nowMs: Long,
        recordEvents: Boolean
    ): ProximityEvaluationResult {
        if (nowMs > 0L) {
            pruneOldTransitionsLocked(nowMs)
        }

        val transitions = proximityTransitionTimestamps.size
        val isBinary = hasProximitySensor && !sawIntermediateProximityValue && proximityMaxRangeCm <= 10.0f
        val isSonarModeActive = isSonarRunning && sonarMode != UltrasonicSonarMode.STANDBY

        // 1. Distance fluctuation metrics (RMS + Peak-to-Peak swing)
        val (rmsCm, peakSwingCm) = if (distanceWindowCm.size >= 2) {
            val mean = distanceWindowCm.sum() / distanceWindowCm.size
            var sqSum = 0.0
            var minV = Float.MAX_VALUE
            var maxV = Float.MIN_VALUE
            for (d in distanceWindowCm) {
                val diff = d - mean
                sqSum += (diff * diff).toDouble()
                if (d < minV) minV = d
                if (d > maxV) maxV = d
            }
            sqrt(sqSum / distanceWindowCm.size).toFloat() to (maxV - minV).coerceAtLeast(0f)
        } else {
            0f to 0f
        }

        // 2. Light fluctuation metrics
        val lightIndex = luxFluctuationHistory.lastOrNull() ?: computeLightFluctuationIndexLocked(0f)
        val luxDeltaPercent = if (baselineLux > 0.5f) {
            ((currentLux - baselineLux) / baselineLux) * 100f
        } else {
            0f
        }

        // 3. Individual modality scores (0..100)
        val ultrasonicDistanceScore = if (isSonarRunning && sonarMode == UltrasonicSonarMode.ACTIVE_CHIRP && hasUltrasonicEchoLock) {
            ((rmsCm * 14f) + (peakSwingCm * 4.5f)).coerceIn(0f, 100f)
        } else {
            0f
        }

        val ultrasonicPassiveEnergyDelta = if (isSonarModeActive && lastUltrasonicBandEnergyDb > -95f) {
            (lastUltrasonicBandEnergyDb - baselineUltrasonicBandEnergyDb).coerceAtLeast(0f)
        } else {
            0f
        }
        val ultrasonicEnergyScore = if (isSonarModeActive && lastUltrasonicBandEnergyDb > -95f) {
            val absFloorBonus = ((lastUltrasonicBandEnergyDb + 48f) * 2.2f).coerceIn(0f, 65f)
            max(absFloorBonus, (ultrasonicPassiveEnergyDelta * 4.5f).coerceIn(0f, 100f))
        } else {
            0f
        }

        val hardwareProximityScore = when {
            !hasProximitySensor -> 0f
            isBinary -> {
                // Binary proximity sensors (0 cm vs 5 cm) only measure near/far contact.
                // In STANDBY without active ultrasonic sonar or optical cavity corroboration,
                // cap benign wall-touch score below ANOMALY_SCORE_THRESHOLD unless correlated with light.
                val nearBase = if (isProximityNear) 22f else 0f
                val toggleScore = (transitions * 10f).coerceIn(0f, 36f)
                (nearBase + toggleScore).coerceIn(0f, if (isSonarModeActive) 80f else 52f)
            }
            else -> {
                val nearBonus = if (isProximityNear) 26f else 0f
                val continuousScore = (rmsCm * 24f + transitions * 14f).coerceIn(0f, 80f)
                (nearBonus + continuousScore).coerceIn(0f, 100f)
            }
        }

        val distanceModalityScore = max(
            max(ultrasonicDistanceScore, ultrasonicEnergyScore),
            hardwareProximityScore
        )

        val lightModalityScore = if (hasLightSensor) lightIndex else 0f

        // 4. Cross-modal fusion + sensitivity + motion stability damping
        val sensitivityGain = 0.55f + (sensitivity * 0.90f) // 0.68x at 0.15 -> 1.45x at 1.0
        val hasStrongUltrasonicCue = max(ultrasonicDistanceScore, ultrasonicEnergyScore) * sensitivityGain >= 38f
        val hasStrongDistanceCue = distanceModalityScore * sensitivityGain >= 38f
        val hasStrongLightCue = lightModalityScore * sensitivityGain >= 34f

        val baseFused = if (hasStrongDistanceCue && hasStrongLightCue) {
            ((distanceModalityScore * 0.58f) + (lightModalityScore * 0.42f)) * 1.25f
        } else if (!isSonarModeActive && isBinary && !hasStrongLightCue) {
            // Strict STANDBY isolation: binary proximity wall touches alone without light/sonar
            // stay strictly below ANOMALY_SCORE_THRESHOLD so benign wall touches don't false alarm.
            min(distanceModalityScore * 0.55f, 32f)
        } else {
            max(distanceModalityScore * 0.85f, lightModalityScore * 0.72f) +
                (min(distanceModalityScore, lightModalityScore) * 0.25f)
        }

        val isMotionDamped = deviceStability < MOTION_STABILITY_DAMP_THRESHOLD
        val stabilityFactor = if (isMotionDamped) 0.55f else 1.0f
        val fluctuationScore = (baseFused * sensitivityGain * stabilityFactor)
            .roundToInt()
            .coerceIn(0, 100)

        val isAnomaly = fluctuationScore >= ANOMALY_SCORE_THRESHOLD

        // 5. Strict STANDBY vs ACTIVE signature classification:
        //    ULTRASONIC_DISTANCE_JITTER may ONLY be emitted when ultrasonic sonar is actually active!
        val signature = when {
            !isAnomaly -> ProximityAnomalySignature.AMBIENT_STABLE
            hasStrongDistanceCue && hasStrongLightCue && fluctuationScore >= 65 && (isSonarModeActive || !isBinary) ->
                ProximityAnomalySignature.COVERT_HARDWARE_PROXIMITY
            isSonarModeActive &&
                (ultrasonicDistanceScore >= 32f || ultrasonicEnergyScore >= 42f) &&
                distanceModalityScore >= lightModalityScore ->
                ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER
            hasStrongLightCue && (isProximityNear || transitions >= 1 || abs(luxDeltaPercent) >= 18f) ->
                ProximityAnomalySignature.OPTICAL_CAVITY_DROP
            isSonarModeActive && hasStrongUltrasonicCue ->
                ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER
            else -> ProximityAnomalySignature.OPTICAL_CAVITY_DROP
        }

        val effectiveDistanceCm = when {
            isSonarRunning && sonarMode == UltrasonicSonarMode.ACTIVE_CHIRP &&
                hasUltrasonicEchoLock && emaUltrasonicDistanceCm != null -> emaUltrasonicDistanceCm
            hasProximitySensor && isProximityNear -> currentProximityCm
            hasProximitySensor && !isBinary -> currentProximityCm
            else -> null
        }

        val state = ProximityDetectionState(
            sonarMode = sonarMode,
            isSonarRunning = isSonarRunning,
            sonarStatusMessage = sonarStatusMessage,
            hasProximitySensor = hasProximitySensor,
            hasLightSensor = hasLightSensor,
            isBinaryProximitySensor = isBinary,
            proximityMaxRangeCm = proximityMaxRangeCm,
            proximityDistanceCm = currentProximityCm,
            isProximityNear = isProximityNear,
            proximityTransitionsInWindow = transitions,
            ambientLux = currentLux,
            baselineLux = baselineLux,
            luxDeltaPercent = luxDeltaPercent,
            lightFluctuationIndex = lightIndex,
            ultrasonicDistanceCm = emaUltrasonicDistanceCm,
            ultrasonicEchoSnrDb = lastUltrasonicSnrDb,
            ultrasonicBandEnergyDb = lastUltrasonicBandEnergyDb,
            hasUltrasonicEchoLock = hasUltrasonicEchoLock,
            effectiveDistanceCm = effectiveDistanceCm,
            distanceFluctuationRmsCm = rmsCm,
            distancePeakSwingCm = peakSwingCm,
            fluctuationScore = fluctuationScore,
            sensitivity = sensitivity,
            deviceStability = deviceStability,
            isMotionDamped = isMotionDamped,
            signature = signature,
            isAnomalyDetected = isAnomaly,
            distanceHistoryCm = distanceHistoryCm.toList(),
            luxFluctuationHistory = luxFluctuationHistory.toList(),
            echogramBins = latestEchogramBins,
            echogramThresholdNormalized = latestEchogramThresholdNorm
        )

        var createdEvent: ProximityAnomalyEvent? = null
        var shouldAlert = false

        if (recordEvents && isAnomaly && nowMs > 0L) {
            val latest = anomalyEvents.firstOrNull()
            val shouldRecord = (nowMs - lastAnomalyRecordedAtMs >= ANOMALY_DEBOUNCE_MS) ||
                (latest != null && fluctuationScore >= latest.fluctuationScore + 15)

            if (shouldRecord) {
                lastAnomalyRecordedAtMs = nowMs
                val event = ProximityAnomalyEvent(
                    id = UUID.randomUUID().toString(),
                    timestampMillis = nowMs,
                    estimatedDistanceCm = effectiveDistanceCm,
                    distanceFluctuationRmsCm = rmsCm,
                    lightLux = currentLux,
                    lightFluctuationIndex = lightIndex,
                    ultrasonicBandEnergyDb = lastUltrasonicBandEnergyDb,
                    fluctuationScore = fluctuationScore,
                    signature = signature
                )
                anomalyEvents.addFirst(event)
                while (anomalyEvents.size > MAX_ANOMALY_EVENTS) {
                    anomalyEvents.removeLast()
                }
                createdEvent = event
            }

            if (fluctuationScore >= ALERT_FEEDBACK_SCORE_THRESHOLD &&
                nowMs - lastAlertTriggeredAtMs >= ALERT_COOLDOWN_MS
            ) {
                lastAlertTriggeredAtMs = nowMs
                shouldAlert = true
            }
        }

        return ProximityEvaluationResult(
            state = state,
            newAnomalyEvent = createdEvent,
            shouldTriggerAlert = shouldAlert
        )
    }

    companion object {
        const val ANOMALY_SCORE_THRESHOLD = 46
        const val ALERT_FEEDBACK_SCORE_THRESHOLD = 62
        const val MOTION_STABILITY_DAMP_THRESHOLD = 65f
        private const val ULTRASONIC_EMA_ALPHA = 0.35f
        private const val FLUCTUATION_WINDOW_SIZE = 16
        private const val WAVEFORM_HISTORY_SIZE = 44
        private const val TRANSITION_WINDOW_MS = 6_000L
        private const val ANOMALY_DEBOUNCE_MS = 2_500L
        private const val ALERT_COOLDOWN_MS = 2_800L
        private const val MAX_ANOMALY_EVENTS = 20
        private const val BASELINE_EMA_TAU_STEADY_MS = 1_200.0
        private const val BASELINE_EMA_TAU_OSCILLATING_MS = 6_500.0
    }
}
