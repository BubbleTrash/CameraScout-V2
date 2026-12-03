package com.example.e2e.harness

import com.example.data.sensors.SonarAudioBackend
import com.example.data.sensors.SonarAudioInput
import com.example.data.sensors.SonarAudioOutput
import com.example.util.UltrasonicEchoDsp
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Deterministic 48 kHz mono PCM16 synthetic ultrasonic builder for conference-room white + `1/f`
 * pink noise sweeps, multi-tap direct coupling + real cavity echoes, `19.6 kHz` CW beacons, and
 * full-duplex [FakeSonarAudioBackend].
 */
object SyntheticUltrasonicPcmBuilder {

    fun generateWhitePlusPinkNoise(
        length: Int = 3_600,
        seed: Long = 10_000L,
        rmsScale: Double = 0.10
    ): ShortArray {
        val rng = Random(seed)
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

    fun generateActiveChirpWithEcho(
        distanceCm: Float,
        length: Int = 3_600,
        seed: Long = 30_000L,
        noiseScale: Double = 0.015,
        directOffset: Int = 96,
        secondaryBounceLag: Int? = 6,
        echoAmplitude: Float = 0.18f
    ): ShortArray {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        val cmPerSample = UltrasonicEchoDsp.cmPerSampleRoundTrip(template.sampleRateHz)
        val buf = generateWhitePlusPinkNoise(length = length, seed = seed, rmsScale = noiseScale)
        val echoOffset = directOffset + (distanceCm / cmPerSample).roundToInt()

        for (k in template.txPcm.indices) {
            if (directOffset + k in buf.indices) {
                val d = buf[directOffset + k].toInt() + (template.txPcm[k] * 0.85f).roundToInt()
                buf[directOffset + k] = d.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            if (secondaryBounceLag != null && directOffset + secondaryBounceLag + k in buf.indices) {
                val b = buf[directOffset + secondaryBounceLag + k].toInt() + (template.txPcm[k] * 0.26f).roundToInt()
                buf[directOffset + secondaryBounceLag + k] = b.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            if (echoOffset + k in buf.indices) {
                val e = buf[echoOffset + k].toInt() + (template.txPcm[k] * echoAmplitude).roundToInt()
                buf[echoOffset + k] = e.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return buf
    }

    fun generateActiveChirpNoEcho(
        length: Int = 3_600,
        seed: Long = 20_000L,
        noiseScale: Double = 0.04,
        directOffset: Int = 120
    ): ShortArray {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        val buf = generateWhitePlusPinkNoise(length = length, seed = seed, rmsScale = noiseScale)
        for (k in template.txPcm.indices) {
            if (directOffset + k in buf.indices) {
                val mixed = buf[directOffset + k].toInt() + (template.txPcm[k] * 0.85f).roundToInt()
                buf[directOffset + k] = mixed.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return buf
    }

    fun generateCwUltrasonicBeacon(
        frequencyHz: Double = 19_600.0,
        amplitude: Double = 0.25,
        length: Int = 2_048,
        sampleRateHz: Int = UltrasonicEchoDsp.DEFAULT_SAMPLE_RATE_HZ
    ): ShortArray = ShortArray(length) { idx ->
        val phase = 2.0 * PI * frequencyHz * idx / sampleRateHz
        (sin(phase) * amplitude * Short.MAX_VALUE)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }

    class FakeSonarAudioBackend(
        private val framesToDeliver: List<ShortArray>,
        private val repeatIndefinitely: Boolean = true
    ) : SonarAudioBackend {
        val activeInputs = AtomicInteger(0)
        val activeOutputs = AtomicInteger(0)
        val totalOutputWrites = AtomicInteger(0)
        val totalInputsOpened = AtomicInteger(0)
        val totalOutputsOpened = AtomicInteger(0)
        private val frameIdx = AtomicInteger(0)

        override fun openInput(sampleRateHz: Int, bufferBytes: Int): SonarAudioInput {
            activeInputs.incrementAndGet()
            totalInputsOpened.incrementAndGet()
            return object : SonarAudioInput {
                private var released = false
                override fun startRecording() {}
                override fun read(buffer: ShortArray, offset: Int, count: Int): Int {
                    if (released || framesToDeliver.isEmpty()) return 0
                    val i = frameIdx.getAndIncrement()
                    val src = if (repeatIndefinitely) {
                        framesToDeliver[i % framesToDeliver.size]
                    } else {
                        if (i >= framesToDeliver.size) return 0
                        framesToDeliver[i]
                    }
                    val n = minOf(count, src.size)
                    src.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = n)
                    return n
                }

                override fun stopAndRelease() {
                    if (!released) {
                        released = true
                        activeInputs.decrementAndGet()
                    }
                }
            }
        }

        override fun openOutput(sampleRateHz: Int, bufferBytes: Int): SonarAudioOutput {
            activeOutputs.incrementAndGet()
            totalOutputsOpened.incrementAndGet()
            return object : SonarAudioOutput {
                private var released = false
                override fun play() {}
                override fun write(buffer: ShortArray, offset: Int, count: Int): Int {
                    if (released) return -1
                    totalOutputWrites.incrementAndGet()
                    return count
                }

                override fun stopAndRelease() {
                    if (!released) {
                        released = true
                        activeOutputs.decrementAndGet()
                    }
                }
            }
        }
    }
}
