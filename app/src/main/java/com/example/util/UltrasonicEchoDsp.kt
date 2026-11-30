package com.example.util

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class UltrasonicChirpTemplate(
    val sampleRateHz: Int,
    val startFreqHz: Float,
    val endFreqHz: Float,
    val inPhaseRef: FloatArray,
    val quadratureRef: FloatArray,
    val txPcm: ShortArray,
    val normFactor: Float,
    val refEnergySq: Float,
    // Precomputed 4-quadrant self-correlation tables (length = 2*N - 1, zero-lag at index N - 1)
    // enabling exact phase-invariant Direct-Path CLEAN subtraction down to ~5.5 cm.
    val rII: FloatArray,
    val rQQ: FloatArray,
    val rIQ: FloatArray,
    val rQI: FloatArray
)

data class UltrasonicEchoMeasurement(
    val hasEchoLock: Boolean = false,
    val distanceCm: Float? = null,
    val echoSnrDb: Float = 0f,
    val ultrasonicBandEnergyDb: Float = -96f,
    val directPathIndex: Int = -1,
    val echoPeakIndex: Int = -1,
    val echogramBins: List<Float> = emptyList(),
    val echogramThresholdNormalized: Float = 0.35f
) {
    companion object {
        val NO_LOCK = UltrasonicEchoMeasurement()
    }
}

/**
 * Pure-Kotlin ultrasonic acoustic DSP for active chirp-echo ranging and passive
 * high-frequency (18.0–21.5 kHz) ultrasonic energy monitoring.
 *
 * Uses a Hanning-windowed linear FM chirp with phase-invariant I/Q quadrature
 * matched-filter correlation, exact Direct-Path CLEAN subtraction (reducing usable
 * minimum range down to 5.5 cm), and a 36-bin A-Scan echogram generator.
 */
object UltrasonicEchoDsp {

    const val DEFAULT_SAMPLE_RATE_HZ = 48_000
    const val DEFAULT_START_FREQ_HZ = 18_000f
    const val DEFAULT_END_FREQ_HZ = 21_500f
    const val DEFAULT_CHIRP_DURATION_MS = 3.0f
    const val DEFAULT_TX_AMPLITUDE = 0.35f
    const val SPEED_OF_SOUND_CM_PER_SEC = 34_300.0f
    const val DEFAULT_MIN_RANGE_CM = 5.5f
    const val DEFAULT_MAX_RANGE_CM = 150.0f
    const val DEFAULT_MIN_SNR_DB = 6.0f
    const val ECHOGRAM_BIN_COUNT = 36

    private val PASSIVE_ULTRASONIC_BINS_HZ = floatArrayOf(
        18_800f,
        19_600f,
        20_400f,
        21_200f
    )

    fun cmPerSampleRoundTrip(sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ): Float {
        return SPEED_OF_SOUND_CM_PER_SEC / (2.0f * sampleRateHz.coerceAtLeast(8_000))
    }

    fun createChirpTemplate(
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
        startFreqHz: Float = DEFAULT_START_FREQ_HZ,
        endFreqHz: Float = DEFAULT_END_FREQ_HZ,
        durationMs: Float = DEFAULT_CHIRP_DURATION_MS,
        txAmplitude: Float = DEFAULT_TX_AMPLITUDE
    ): UltrasonicChirpTemplate {
        val n = max(32, (sampleRateHz * (durationMs / 1000.0f)).roundToInt())
        val durationSec = n.toDouble() / sampleRateHz.toDouble()
        val sweepRate = (endFreqHz - startFreqHz).toDouble() / durationSec
        val safeAmp = txAmplitude.coerceIn(0.05f, 0.85f)

        val iRef = FloatArray(n)
        val qRef = FloatArray(n)
        val pcm = ShortArray(n)
        var energySum = 0.0

        val taperLen = max(4, (n * 0.175f).roundToInt())
        for (k in 0 until n) {
            val t = k.toDouble() / sampleRateHz.toDouble()
            // Smooth Tukey (alpha = 0.35) cosine taper: eliminates audible edge clicks while
            // tightening matched-filter main-lobe resolution to ~6 cm for CLEAN short-range locks.
            val window = when {
                k < taperLen -> 0.5 * (1.0 - cos(PI * k / taperLen.toDouble()))
                k > n - 1 - taperLen -> 0.5 * (1.0 - cos(PI * (n - 1 - k) / taperLen.toDouble()))
                else -> 1.0
            }
            val phase = 2.0 * PI * (startFreqHz.toDouble() * t + 0.5 * sweepRate * t * t)
            val iVal = (window * cos(phase)).toFloat()
            val qVal = (window * sin(phase)).toFloat()
            iRef[k] = iVal
            qRef[k] = qVal
            energySum += (iVal * iVal).toDouble()
            pcm[k] = (iVal * safeAmp * Short.MAX_VALUE)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }

        val refEnergySq = energySum.toFloat().coerceAtLeast(1e-5f)
        val norm = sqrt(refEnergySq)

        // Precompute exact 4-quadrant self-correlations for lags delta in [-(n-1) .. +(n-1)]
        val tableLen = 2 * n - 1
        val center = n - 1
        val rII = FloatArray(tableLen)
        val rQQ = FloatArray(tableLen)
        val rIQ = FloatArray(tableLen)
        val rQI = FloatArray(tableLen)

        for (delta in -(n - 1)..(n - 1)) {
            var sII = 0.0f
            var sQQ = 0.0f
            var sIQ = 0.0f
            var sQI = 0.0f
            val kStart = max(0, -delta)
            val kEnd = min(n - 1, n - 1 - delta)
            for (k in kStart..kEnd) {
                val shifted = k + delta
                sII += iRef[shifted] * iRef[k]
                sQQ += qRef[shifted] * qRef[k]
                sIQ += iRef[shifted] * qRef[k]
                sQI += qRef[shifted] * iRef[k]
            }
            val idx = center + delta
            rII[idx] = sII
            rQQ[idx] = sQQ
            rIQ[idx] = sIQ
            rQI[idx] = sQI
        }

        return UltrasonicChirpTemplate(
            sampleRateHz = sampleRateHz,
            startFreqHz = startFreqHz,
            endFreqHz = endFreqHz,
            inPhaseRef = iRef,
            quadratureRef = qRef,
            txPcm = pcm,
            normFactor = norm,
            refEnergySq = refEnergySq,
            rII = rII,
            rQQ = rQQ,
            rIQ = rIQ,
            rQI = rQI
        )
    }

    /**
     * Computes the maximum ultrasonic narrowband energy across 18.8–21.2 kHz in dBFS
     * using the Goertzel algorithm. Works identically for passive ultrasonic listening
     * and active chirp monitoring.
     */
    fun measureUltrasonicBandEnergyDb(
        pcm: ShortArray,
        validLength: Int = pcm.size,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ
    ): Float {
        val len = min(validLength, pcm.size)
        if (len < 64) return -96f

        val windowLen = min(len, 1024)
        val startOffset = len - windowLen
        var maxNormalizedPower = 1e-10

        for (freq in PASSIVE_ULTRASONIC_BINS_HZ) {
            val power = goertzelNormalizedPower(
                pcm = pcm,
                offset = startOffset,
                length = windowLen,
                targetFreqHz = freq,
                sampleRateHz = sampleRateHz
            )
            if (power > maxNormalizedPower) {
                maxNormalizedPower = power
            }
        }

        return (10.0 * log10(maxNormalizedPower)).toFloat().coerceIn(-96f, 0f)
    }

    /**
     * Analyzes a recorded PCM buffer for passive ultrasonic band energy, Direct-Path CLEAN
     * subtracted chirp-echo time-of-flight ranging (5.5–150 cm), and a 36-bin A-Scan echogram.
     */
    fun analyzeEchoBuffer(
        recordedPcm: ShortArray,
        validLength: Int = recordedPcm.size,
        template: UltrasonicChirpTemplate,
        includeEchoRanging: Boolean = true,
        minRangeCm: Float = DEFAULT_MIN_RANGE_CM,
        maxRangeCm: Float = DEFAULT_MAX_RANGE_CM,
        minSnrDb: Float = DEFAULT_MIN_SNR_DB
    ): UltrasonicEchoMeasurement {
        val len = min(validLength, recordedPcm.size)
        if (len < 64) return UltrasonicEchoMeasurement.NO_LOCK

        val bandEnergyDb = measureUltrasonicBandEnergyDb(
            pcm = recordedPcm,
            validLength = len,
            sampleRateHz = template.sampleRateHz
        )

        if (!includeEchoRanging) {
            return UltrasonicEchoMeasurement(
                hasEchoLock = false,
                distanceCm = null,
                echoSnrDb = 0f,
                ultrasonicBandEnergyDb = bandEnergyDb
            )
        }

        val chirpLen = template.inPhaseRef.size
        val cmPerSample = cmPerSampleRoundTrip(template.sampleRateHz)
        val minLagSamples = max(12, ceil(minRangeCm / cmPerSample).toInt())
        val maxLagSamples = max(minLagSamples + 8, floor(maxRangeCm / cmPerSample).toInt())

        val envelopeLen = len - chirpLen
        if (envelopeLen <= minLagSamples + 8) {
            return UltrasonicEchoMeasurement(
                hasEchoLock = false,
                distanceCm = null,
                echoSnrDb = 0f,
                ultrasonicBandEnergyDb = bandEnergyDb
            )
        }

        // Compute raw complex I/Q matched-filter correlations
        val samples = FloatArray(len) { idx -> recordedPcm[idx] / 32768.0f }
        val iRef = template.inPhaseRef
        val qRef = template.quadratureRef
        val invNorm = 1.0f / template.normFactor

        val corrI = FloatArray(envelopeLen)
        val corrQ = FloatArray(envelopeLen)
        val rawEnvelope = FloatArray(envelopeLen)
        for (n in 0 until envelopeLen) {
            var sumI = 0.0f
            var sumQ = 0.0f
            for (k in 0 until chirpLen) {
                val s = samples[n + k]
                sumI += s * iRef[k]
                sumQ += s * qRef[k]
            }
            corrI[n] = sumI
            corrQ[n] = sumQ
            rawEnvelope[n] = sqrt(sumI * sumI + sumQ * sumQ) * invNorm
        }

        // Direct speaker-to-microphone coupling peak
        val directSearchEnd = (envelopeLen - minLagSamples - 1).coerceAtLeast(0)
        var directIdx = 0
        var directPeak = 0.0f
        for (i in 0..directSearchEnd) {
            val v = rawEnvelope[i]
            if (v > directPeak) {
                directPeak = v
                directIdx = i
            }
        }

        if (directPeak < 0.002f) {
            return UltrasonicEchoMeasurement(
                hasEchoLock = false,
                distanceCm = null,
                echoSnrDb = 0f,
                ultrasonicBandEnergyDb = bandEnergyDb,
                directPathIndex = directIdx
            )
        }

        val echoStart = directIdx + minLagSamples
        val echoEnd = min(directIdx + maxLagSamples, envelopeLen - 1)
        if (echoStart > echoEnd) {
            return UltrasonicEchoMeasurement(
                hasEchoLock = false,
                distanceCm = null,
                echoSnrDb = 0f,
                ultrasonicBandEnergyDb = bandEnergyDb,
                directPathIndex = directIdx
            )
        }

        // Direct-Path CLEAN subtraction: remove the exact complex direct-path response
        // (main lobe + sidelobes) so close-range reflections down to 5.5 cm stand out cleanly.
        val alpha = corrI[directIdx] / template.refEnergySq
        val beta = corrQ[directIdx] / template.refEnergySq
        val center = chirpLen - 1
        val cleanEnvelope = rawEnvelope.copyOf()

        val cleanStart = max(0, directIdx - center)
        val cleanEnd = min(envelopeLen - 1, directIdx + center)
        for (n in cleanStart..cleanEnd) {
            val delta = n - directIdx
            val tblIdx = center + delta
            val subI = corrI[n] - (alpha * template.rII[tblIdx] + beta * template.rQI[tblIdx])
            val subQ = corrQ[n] - (alpha * template.rIQ[tblIdx] + beta * template.rQQ[tblIdx])
            cleanEnvelope[n] = sqrt(subI * subI + subQ * subQ) * invNorm
        }

        // Search strictly for true local maxima on the CLEAN-subtracted residual envelope
        var echoIdx = -1
        var echoPeak = 0.0f
        val peakSearchStart = max(echoStart, 1)
        val peakSearchEnd = min(echoEnd, envelopeLen - 2)
        for (i in peakSearchStart..peakSearchEnd) {
            val v = cleanEnvelope[i]
            if (v >= cleanEnvelope[i - 1] && v > cleanEnvelope[i + 1] && v > echoPeak) {
                echoPeak = v
                echoIdx = i
            }
        }

        // Noise floor across echo search window excluding ±16 samples around echo peak
        var noiseSum = 0.0
        var noiseCount = 0
        for (i in echoStart..echoEnd) {
            if (echoIdx < 0 || abs(i - echoIdx) > 16) {
                noiseSum += cleanEnvelope[i]
                noiseCount++
            }
        }
        val noiseFloor = if (noiseCount > 0) {
            (noiseSum / noiseCount).toFloat().coerceAtLeast(1e-5f)
        } else {
            1e-5f
        }

        val (echogramBins, thresholdNorm) = buildEchogramProfile(
            envelope = cleanEnvelope,
            echoStart = echoStart,
            echoEnd = echoEnd,
            noiseFloor = noiseFloor,
            minSnrDb = minSnrDb
        )

        if (echoIdx < 0) {
            return UltrasonicEchoMeasurement(
                hasEchoLock = false,
                distanceCm = null,
                echoSnrDb = 0f,
                ultrasonicBandEnergyDb = bandEnergyDb,
                directPathIndex = directIdx,
                echogramBins = echogramBins,
                echogramThresholdNormalized = thresholdNorm
            )
        }

        val snrDb = (20.0 * log10((echoPeak.coerceAtLeast(1e-5f) / noiseFloor).toDouble()))
            .toFloat()
            .coerceIn(0f, 60f)

        val hasLock = snrDb >= minSnrDb && echoPeak >= max(0.0012f, directPeak * 0.015f)
        if (!hasLock) {
            return UltrasonicEchoMeasurement(
                hasEchoLock = false,
                distanceCm = null,
                echoSnrDb = snrDb,
                ultrasonicBandEnergyDb = bandEnergyDb,
                directPathIndex = directIdx,
                echoPeakIndex = echoIdx,
                echogramBins = echogramBins,
                echogramThresholdNormalized = thresholdNorm
            )
        }

        // 3-point parabolic refinement for sub-sample precision
        val refinedEchoIdx = if (echoIdx in (echoStart + 1) until echoEnd) {
            val yPrev = cleanEnvelope[echoIdx - 1]
            val yCurr = cleanEnvelope[echoIdx]
            val yNext = cleanEnvelope[echoIdx + 1]
            val denom = (yPrev - 2.0f * yCurr + yNext)
            if (abs(denom) > 1e-6f) {
                val delta = (0.5f * (yPrev - yNext) / denom).coerceIn(-0.5f, 0.5f)
                echoIdx + delta
            } else {
                echoIdx.toFloat()
            }
        } else {
            echoIdx.toFloat()
        }

        val lagSamples = (refinedEchoIdx - directIdx.toFloat()).coerceAtLeast(minLagSamples.toFloat())
        val distanceCm = (lagSamples * cmPerSample).coerceIn(minRangeCm, maxRangeCm)

        return UltrasonicEchoMeasurement(
            hasEchoLock = true,
            distanceCm = distanceCm,
            echoSnrDb = snrDb,
            ultrasonicBandEnergyDb = bandEnergyDb,
            directPathIndex = directIdx,
            echoPeakIndex = echoIdx,
            echogramBins = echogramBins,
            echogramThresholdNormalized = thresholdNorm
        )
    }

    private fun buildEchogramProfile(
        envelope: FloatArray,
        echoStart: Int,
        echoEnd: Int,
        noiseFloor: Float,
        minSnrDb: Float
    ): Pair<List<Float>, Float> {
        val span = (echoEnd - echoStart + 1).coerceAtLeast(1)
        val rawBins = FloatArray(ECHOGRAM_BIN_COUNT)
        var maxBin = 0f

        for (bin in 0 until ECHOGRAM_BIN_COUNT) {
            val startIdx = echoStart + (bin * span) / ECHOGRAM_BIN_COUNT
            val endIdx = min(echoEnd, echoStart + ((bin + 1) * span) / ECHOGRAM_BIN_COUNT)
            var peak = 0f
            for (i in startIdx..endIdx) {
                if (envelope[i] > peak) peak = envelope[i]
            }
            rawBins[bin] = peak
            if (peak > maxBin) maxBin = peak
        }

        val snrLinearThreshold = noiseFloor * 10.0.pow(minSnrDb / 20.0).toFloat()
        val scaleMax = max(maxBin, snrLinearThreshold * 1.35f).coerceAtLeast(1e-4f)
        val normalizedBins = rawBins.map { (it / scaleMax).coerceIn(0f, 1f) }
        val normalizedThreshold = (snrLinearThreshold / scaleMax).coerceIn(0.10f, 0.90f)
        return normalizedBins to normalizedThreshold
    }

    private fun goertzelNormalizedPower(
        pcm: ShortArray,
        offset: Int,
        length: Int,
        targetFreqHz: Float,
        sampleRateHz: Int
    ): Double {
        val omega = 2.0 * PI * targetFreqHz.toDouble() / sampleRateHz.toDouble()
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0

        for (i in 0 until length) {
            val sample = pcm[offset + i] / 32768.0
            val s = sample + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }

        val power = sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2
        val normDenom = (length * 0.5) * (length * 0.5)
        return (power / normDenom.coerceAtLeast(1.0)).coerceAtLeast(1e-10)
    }
}
