package com.example.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class UltrasonicEchoDspTest {

    private fun generateWhitePlusPinkNoise(length: Int, seed: Long, rmsScale: Double = 0.08): ShortArray {
        val rng = Random(seed)
        // Voss-McCartney / 3-pole Paul Kellet pink noise filter mixed with white room noise
        var b0 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        return ShortArray(length) {
            val white = rng.nextDouble(-1.0, 1.0)
            b0 = 0.99765 * b0 + white * 0.0990460
            b1 = 0.96300 * b1 + white * 0.2965164
            b2 = 0.57000 * b2 + white * 1.0526913
            val pink = (b0 + b1 + b2 + white * 0.1848) * 0.25
            val mixed = (0.55 * white + 0.45 * pink) * rmsScale
            (mixed * Short.MAX_VALUE)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    @Test
    fun cfarThresholdKeepsFalseLockRateUnder1PercentAcross200PureNoiseAndChirpPlusNoiseSweeps() {
        val template = UltrasonicEchoDsp.createChirpTemplate()

        // A. 200 pure conference-room white + 1/f pink noise sweeps (no direct chirp, no echo)
        var pureNoiseFalseLocks = 0
        for (i in 0 until 200) {
            val buf = generateWhitePlusPinkNoise(length = 3_600, seed = 10_000L + i, rmsScale = 0.12)
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(
                recordedPcm = buf,
                template = template,
                includeEchoRanging = true
            )
            if (m.hasEchoLock) pureNoiseFalseLocks++
        }
        assertTrue(
            "Pure white+pink noise false-lock rate must be <= 1/200 (<1%), got $pureNoiseFalseLocks/200",
            pureNoiseFalseLocks <= 1
        )

        // B. 200 active chirp + conference-room white+pink noise sweeps with NO physical target echo
        var activeNoTargetFalseLocks = 0
        for (i in 0 until 200) {
            val buf = generateWhitePlusPinkNoise(length = 3_600, seed = 20_000L + i, rmsScale = 0.04)
            val directOffset = 120
            for (k in template.txPcm.indices) {
                val mixed = buf[directOffset + k].toInt() + (template.txPcm[k] * 0.85f).roundToInt()
                buf[directOffset + k] = mixed
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(
                recordedPcm = buf,
                template = template,
                includeEchoRanging = true
            )
            if (m.hasEchoLock) activeNoTargetFalseLocks++
        }
        assertTrue(
            "Active chirp in empty noisy room false-lock rate must be <= 1/200 (<1%), got $activeNoTargetFalseLocks/200",
            activeNoTargetFalseLocks <= 1
        )
    }

    @Test
    fun twoTapCleanRecoversCloseRangeAnd32CmOscillatingCavityWithoutActiveChirpGoertzelPollution() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        val cmPerSample = UltrasonicEchoDsp.cmPerSampleRoundTrip(template.sampleRateHz)

        // 32 cm real cavity echo + secondary chassis bounce at 2.5 cm (inside blanking zone) + mild room noise
        val expectedDistances = listOf(32.0f, 34.5f, 29.5f, 33.0f, 30.5f)
        for ((idx, expectedCm) in expectedDistances.withIndex()) {
            val buf = generateWhitePlusPinkNoise(length = 3_600, seed = 30_000L + idx, rmsScale = 0.015)
            val directOffset = 96
            val bounceOffset = directOffset + 6 // secondary case coupling inside blanking zone
            val echoOffset = directOffset + (expectedCm / cmPerSample).roundToInt()

            for (k in template.txPcm.indices) {
                val dVal = buf[directOffset + k].toInt() + (template.txPcm[k] * 0.85f).roundToInt()
                buf[directOffset + k] = dVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

                val bVal = buf[bounceOffset + k].toInt() + (template.txPcm[k] * 0.28f).roundToInt()
                buf[bounceOffset + k] = bVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

                val eVal = buf[echoOffset + k].toInt() + (template.txPcm[k] * 0.16f).roundToInt()
                buf[echoOffset + k] = eVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            val m = UltrasonicEchoDsp.analyzeEchoBuffer(
                recordedPcm = buf,
                template = template,
                includeEchoRanging = true
            )
            assertTrue("Expected lock for $expectedCm cm (snr=${m.echoSnrDb})", m.hasEchoLock)
            assertNotNull(m.distanceCm)
            assertEquals(expectedCm, m.distanceCm!!, 2.0f)
            assertTrue("Echo SNR must exceed 13 dB CA-CFAR threshold", m.echoSnrDb >= UltrasonicEchoDsp.DEFAULT_MIN_SNR_DB)
            // Active chirp MUST NOT self-pollute passive ultrasonic leakage band energy (quiet tail only!)
            assertTrue(
                "Active chirp must not self-pollute passive band energy (was ${m.ultrasonicBandEnergyDb} dBFS)",
                m.ultrasonicBandEnergyDb < -38f
            )
        }
    }

    @Test
    fun passiveListenModeDetects19_6kHzBeaconWithoutEchoLock() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        val sr = template.sampleRateHz
        val cwBuffer = ShortArray(1_024) { idx ->
            val phase = 2.0 * PI * 19_600.0 * idx / sr
            (sin(phase) * 0.25 * Short.MAX_VALUE).roundToInt().toShort()
        }

        val m = UltrasonicEchoDsp.analyzeEchoBuffer(
            recordedPcm = cwBuffer,
            template = template,
            includeEchoRanging = false
        )
        assertFalse(m.hasEchoLock)
        assertTrue("Expected strong 19.6 kHz passive beacon detection (was ${m.ultrasonicBandEnergyDb})", m.ultrasonicBandEnergyDb > -20f)
    }
}
