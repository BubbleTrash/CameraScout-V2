package com.example.util

import com.example.data.model.ProximityAnomalySignature
import com.example.data.model.UltrasonicSonarMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class ProximityFluctuationEngineTest {

    @Test
    fun ultrasonicDsp_recoversExactSyntheticEchoDistanceRelativeToDirectPath() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        val sampleRate = template.sampleRateHz
        val cmPerSample = UltrasonicEchoDsp.cmPerSampleRoundTrip(sampleRate)

        val directOffset = 180
        val expectedDistanceCm = 32.0f
        val echoLagSamples = (expectedDistanceCm / cmPerSample).roundToInt()
        val echoOffset = directOffset + echoLagSamples

        val buffer = ShortArray(2400)
        for (k in template.txPcm.indices) {
            buffer[directOffset + k] = (template.txPcm[k] * 0.9f).roundToInt().toShort()
        }
        for (k in template.txPcm.indices) {
            val existing = buffer[echoOffset + k].toInt()
            val echoSample = (template.txPcm[k] * 0.18f).roundToInt()
            buffer[echoOffset + k] = (existing + echoSample)
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }

        val measurement = UltrasonicEchoDsp.analyzeEchoBuffer(
            recordedPcm = buffer,
            template = template,
            includeEchoRanging = true
        )

        assertTrue("Should acquire ultrasonic echo lock", measurement.hasEchoLock)
        assertNotNull(measurement.distanceCm)
        assertEquals(expectedDistanceCm, measurement.distanceCm!!, 1.5f)
        assertTrue("Echo SNR should exceed 13 dB on clean synthetic reflection", measurement.echoSnrDb > 13f)
        assertEquals(UltrasonicEchoDsp.ECHOGRAM_BIN_COUNT, measurement.echogramBins.size)
        assertTrue("Echogram should contain a strong peak above threshold", measurement.echogramBins.max() >= measurement.echogramThresholdNormalized)
    }

    @Test
    fun ultrasonicDsp_cleanDirectPathSubtractionRecoversCloseRange7_5CmEcho() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        val sampleRate = template.sampleRateHz
        val cmPerSample = UltrasonicEchoDsp.cmPerSampleRoundTrip(sampleRate)

        val directOffset = 180
        val closeDistanceCm = 7.5f
        val echoLagSamples = (closeDistanceCm / cmPerSample).roundToInt()
        val echoOffset = directOffset + echoLagSamples

        val buffer = ShortArray(2400)
        for (k in template.txPcm.indices) {
            buffer[directOffset + k] = (template.txPcm[k] * 0.9f).roundToInt().toShort()
        }
        for (k in template.txPcm.indices) {
            val existing = buffer[echoOffset + k].toInt()
            val echoSample = (template.txPcm[k] * 0.22f).roundToInt()
            buffer[echoOffset + k] = (existing + echoSample)
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }

        val measurement = UltrasonicEchoDsp.analyzeEchoBuffer(
            recordedPcm = buffer,
            template = template,
            includeEchoRanging = true
        )

        assertTrue("CLEAN subtraction should unlock close-range 7.5 cm echo", measurement.hasEchoLock)
        assertNotNull(measurement.distanceCm)
        assertEquals(closeDistanceCm, measurement.distanceCm!!, 1.2f)
        assertEquals(UltrasonicEchoDsp.ECHOGRAM_BIN_COUNT, measurement.echogramBins.size)
    }

    @Test
    fun ultrasonicDsp_handlesSilenceAndShortBuffersSafelyWithoutLock() {
        val template = UltrasonicEchoDsp.createChirpTemplate()

        val silence = UltrasonicEchoDsp.analyzeEchoBuffer(
            recordedPcm = ShortArray(2048),
            template = template,
            includeEchoRanging = true
        )
        assertFalse(silence.hasEchoLock)
        assertNull(silence.distanceCm)

        val tooShort = UltrasonicEchoDsp.analyzeEchoBuffer(
            recordedPcm = ShortArray(40),
            template = template,
            includeEchoRanging = true
        )
        assertFalse(tooShort.hasEchoLock)
        assertNull(tooShort.distanceCm)
    }

    @Test
    fun ultrasonicDsp_passiveGoertzelDetects19600HzUltrasonicTone() {
        val sampleRate = UltrasonicEchoDsp.DEFAULT_SAMPLE_RATE_HZ
        val toneBuffer = ShortArray(1024) { idx ->
            val phase = 2.0 * PI * 19_600.0 * idx / sampleRate
            (sin(phase) * 0.25 * Short.MAX_VALUE).roundToInt().toShort()
        }
        val quietBuffer = ShortArray(1024)

        val toneDb = UltrasonicEchoDsp.measureUltrasonicBandEnergyDb(toneBuffer, sampleRateHz = sampleRate)
        val quietDb = UltrasonicEchoDsp.measureUltrasonicBandEnergyDb(quietBuffer, sampleRateHz = sampleRate)

        assertTrue("19.6 kHz tone should register strongly above -20 dBFS (was $toneDb)", toneDb > -20f)
        assertTrue("Silent buffer should stay near noise floor (was $quietDb)", quietDb < -85f)
    }

    @Test
    fun fluctuationEngine_detectsCorrelatedLightAndUltrasonicAnomaly() {
        val engine = ProximityFluctuationEngine(
            hasProximitySensor = true,
            hasLightSensor = true,
            proximityMaxRangeCm = 5.0f
        )

        var t = 1_000L
        repeat(4) {
            engine.onLightSample(200f, t)
            engine.onUltrasonicSample(
                measurement = UltrasonicEchoMeasurement(
                    hasEchoLock = true,
                    distanceCm = 28.0f,
                    echoSnrDb = 16f,
                    ultrasonicBandEnergyDb = -52f
                ),
                mode = UltrasonicSonarMode.ACTIVE_CHIRP,
                isRunning = true,
                statusMessage = "Active",
                nowMs = t
            )
            t += 150L
        }
        val baselineState = engine.currentState()
        assertFalse("Steady baseline must not trigger anomaly", baselineState.isAnomalyDetected)
        assertEquals(ProximityAnomalySignature.AMBIENT_STABLE, baselineState.signature)

        val sweepDistances = listOf(28f, 21f, 34f, 19f, 36f, 22f)
        val sweepLux = listOf(200f, 95f, 215f, 62f, 190f, 70f)
        var latestResult = engine.onLightSample(200f, t)
        for (i in sweepDistances.indices) {
            t += 150L
            engine.onLightSample(sweepLux[i], t)
            latestResult = engine.onUltrasonicSample(
                measurement = UltrasonicEchoMeasurement(
                    hasEchoLock = true,
                    distanceCm = sweepDistances[i],
                    echoSnrDb = 18f,
                    ultrasonicBandEnergyDb = -36f
                ),
                mode = UltrasonicSonarMode.ACTIVE_CHIRP,
                isRunning = true,
                statusMessage = "Active",
                nowMs = t
            )
        }

        assertTrue("Correlated distance + light sweep must trigger anomaly", latestResult.state.isAnomalyDetected)
        assertEquals(
            ProximityAnomalySignature.COVERT_HARDWARE_PROXIMITY,
            latestResult.state.signature
        )
        assertTrue("Distance RMS should reflect fluctuation", latestResult.state.distanceFluctuationRmsCm > 4f)
        assertTrue("Fluctuation score should exceed critical band", latestResult.state.fluctuationScore >= 65)
        assertTrue("Anomaly event history should record the event", engine.currentAnomalyEvents().isNotEmpty())
    }

    @Test
    fun fluctuationEngine_dampsScoreWhenDeviceIsShakingAndResetsOnCalibrate() {
        val engine = ProximityFluctuationEngine()
        engine.onLightSample(180f, 1_000L)
        engine.onProximitySample(0f, 1_100L)
        engine.onLightSample(45f, 1_200L)
        engine.onProximitySample(5f, 1_300L)
        engine.onProximitySample(0f, 1_400L)
        val steadyScore = engine.currentState().fluctuationScore

        engine.onDeviceStabilityUpdated(35f) // Rapid phone shake
        val dampedState = engine.onLightSample(45f, 1_500L).state

        assertTrue("Motion damping flag should be true under low stability", dampedState.isMotionDamped)
        assertTrue(
            "Shaking score (${dampedState.fluctuationScore}) should be lower than steady score ($steadyScore)",
            dampedState.fluctuationScore < steadyScore
        )

        engine.onDeviceStabilityUpdated(98f)
        val calibrated = engine.calibrateBaseline(2_000L)
        assertEquals(0, calibrated.proximityTransitionsInWindow)
        assertEquals(0f, calibrated.distanceFluctuationRmsCm, 0.01f)
        assertEquals(ProximityAnomalySignature.AMBIENT_STABLE, calibrated.signature)
    }

    @Test
    fun adaptiveLuxBaselineProducesZeroShadowFalseAlarmsOn500To80LuxTransition() {
        val engine = ProximityFluctuationEngine(
            hasProximitySensor = true,
            hasLightSensor = true,
            proximityMaxRangeCm = 5.0f
        )

        var t = 1_000L
        var shadowFalseAlarms = 0
        // Establish bright lit room at 500 lux
        repeat(6) {
            val res = engine.onLightSample(500f, t)
            if (res.state.isAnomalyDetected) shadowFalseAlarms++
            t += 200L
        }

        // Walk monotonically into 80 lux room shadow and stay at 80 lux
        val shadowProfile = listOf(420f, 300f, 180f, 110f, 80f, 80f, 80f, 80f, 80f, 80f)
        for (lux in shadowProfile) {
            val res = engine.onLightSample(lux, t)
            if (res.state.isAnomalyDetected) shadowFalseAlarms++
            t += 250L
        }

        assertEquals("Walking from 500 lux into an 80 lux shadow must produce 0 false alarms", 0, shadowFalseAlarms)
        assertTrue(
            "Adaptive baselineLux should converge toward 80 lux (was ${engine.currentState().baselineLux})",
            engine.currentState().baselineLux < 200f
        )
    }

    @Test
    fun standbyModeBinaryWallTouchesNeverMisclassifyAsUltrasonicDistanceJitter() {
        val engine = ProximityFluctuationEngine(
            hasProximitySensor = true,
            hasLightSensor = true,
            proximityMaxRangeCm = 5.0f
        )

        var t = 1_000L
        engine.onLightSample(220f, t)

        // 3 binary wall touches (near 0 cm -> far 5 cm) while sonar is strictly in STANDBY
        repeat(3) {
            t += 200L
            val nearRes = engine.onProximitySample(0f, t)
            assertNotEquals(
                "STANDBY mode must NEVER emit ULTRASONIC_DISTANCE_JITTER",
                ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER,
                nearRes.state.signature
            )
            assertFalse("Benign binary wall touch in STANDBY should not false-alarm", nearRes.state.isAnomalyDetected)

            t += 200L
            val farRes = engine.onProximitySample(5f, t)
            assertNotEquals(
                "STANDBY mode must NEVER emit ULTRASONIC_DISTANCE_JITTER",
                ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER,
                farRes.state.signature
            )
            assertFalse("Benign binary wall release in STANDBY should not false-alarm", farRes.state.isAnomalyDetected)
        }
    }
}
