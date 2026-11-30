package com.example.data.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.model.UltrasonicSonarMode
import com.example.util.UltrasonicEchoDsp
import com.example.util.UltrasonicEchoMeasurement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * Hardware manager for active ultrasonic chirp-echo ranging (18.8–20.8 kHz via AudioTrack +
 * AudioRecord) and passive ultrasonic acoustic leakage monitoring (listen-only 18.8–21.2 kHz).
 *
 * All audio resources are strictly scoped to the active coroutine job and released in `finally`.
 */
class UltrasonicSonarManager(private val context: Context) {

    private val chirpTemplate = UltrasonicEchoDsp.createChirpTemplate(
        sampleRateHz = UltrasonicEchoDsp.DEFAULT_SAMPLE_RATE_HZ,
        startFreqHz = UltrasonicEchoDsp.DEFAULT_START_FREQ_HZ,
        endFreqHz = UltrasonicEchoDsp.DEFAULT_END_FREQ_HZ,
        durationMs = UltrasonicEchoDsp.DEFAULT_CHIRP_DURATION_MS,
        txAmplitude = UltrasonicEchoDsp.DEFAULT_TX_AMPLITUDE
    )

    // Pre-allocated transmit frame: 2ms lead silence + 4ms Hanning chirp + 14ms tail silence
    private val txBurstBuffer: ShortArray = buildTxBurstBuffer(chirpTemplate.txPcm)

    private var sonarJob: Job? = null
    private var activeMode: UltrasonicSonarMode = UltrasonicSonarMode.STANDBY

    fun hasMicrophonePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun start(
        scope: CoroutineScope,
        mode: UltrasonicSonarMode,
        onMeasurement: (
            measurement: UltrasonicEchoMeasurement,
            mode: UltrasonicSonarMode,
            isRunning: Boolean,
            statusMessage: String
        ) -> Unit
    ) {
        stop(notifyCallback = null)

        if (mode == UltrasonicSonarMode.STANDBY) {
            activeMode = UltrasonicSonarMode.STANDBY
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "Hardware light & proximity active • Enable ultrasonic sonar for acoustic ranging"
            )
            return
        }

        if (!hasMicrophonePermission()) {
            activeMode = UltrasonicSonarMode.STANDBY
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "Microphone permission required for ultrasonic sonar — light & proximity remain active"
            )
            return
        }

        activeMode = mode
        sonarJob = scope.launch(Dispatchers.IO) {
            runSonarLoop(mode, onMeasurement)
        }
    }

    fun stop(
        notifyCallback: ((
            measurement: UltrasonicEchoMeasurement,
            mode: UltrasonicSonarMode,
            isRunning: Boolean,
            statusMessage: String
        ) -> Unit)? = null
    ) {
        sonarJob?.cancel()
        sonarJob = null
        activeMode = UltrasonicSonarMode.STANDBY
        notifyCallback?.invoke(
            UltrasonicEchoMeasurement.NO_LOCK,
            UltrasonicSonarMode.STANDBY,
            false,
            "Ultrasonic sonar stopped • Hardware light & proximity remain active"
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun runSonarLoop(
        mode: UltrasonicSonarMode,
        onMeasurement: (
            measurement: UltrasonicEchoMeasurement,
            mode: UltrasonicSonarMode,
            isRunning: Boolean,
            statusMessage: String
        ) -> Unit
    ) {
        val sampleRate = UltrasonicEchoDsp.DEFAULT_SAMPLE_RATE_HZ
        val minRecBufBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRecBufBytes <= 0) {
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "48 kHz ultrasonic audio capture unavailable on this device"
            )
            return
        }

        val captureSamples = if (mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            ACTIVE_CAPTURE_SAMPLES
        } else {
            PASSIVE_CAPTURE_SAMPLES
        }
        val recBufferBytes = maxOf(minRecBufBytes * 2, captureSamples * 2 * 2)

        val audioRecord = createBestAudioRecord(sampleRate, recBufferBytes)
        if (audioRecord == null) {
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "Unable to initialize microphone for ultrasonic capture"
            )
            return
        }

        val audioTrack = if (mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            createChirpAudioTrack(sampleRate)
        } else {
            null
        }

        if (mode == UltrasonicSonarMode.ACTIVE_CHIRP && audioTrack == null) {
            runCatching { audioRecord.release() }
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "Unable to initialize speaker for ultrasonic chirp emission"
            )
            return
        }

        val pcmBuffer = ShortArray(captureSamples)
        val runningBanner = if (mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            "Active 18.0–21.5 kHz CLEAN ultrasonic chirp-echo sonar running"
        } else {
            "Passive 18.8–21.2 kHz ultrasonic leakage monitor running (silent)"
        }

        try {
            audioRecord.startRecording()
            audioTrack?.play()

            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                mode,
                true,
                runningBanner
            )

            while (coroutineContext.isActive) {
                if (mode == UltrasonicSonarMode.ACTIVE_CHIRP && audioTrack != null) {
                    // Emit short Hanning-windowed ultrasonic chirp burst
                    audioTrack.write(txBurstBuffer, 0, txBurstBuffer.size)
                }

                // Fill capture window cleanly (handles partial reads across AudioRecord buffers)
                var totalRead = 0
                while (totalRead < captureSamples && coroutineContext.isActive) {
                    val readCount = audioRecord.read(
                        pcmBuffer,
                        totalRead,
                        captureSamples - totalRead
                    )
                    if (readCount <= 0) break
                    totalRead += readCount
                }

                if (totalRead >= 256) {
                    val measurement = UltrasonicEchoDsp.analyzeEchoBuffer(
                        recordedPcm = pcmBuffer,
                        validLength = totalRead,
                        template = chirpTemplate,
                        includeEchoRanging = mode == UltrasonicSonarMode.ACTIVE_CHIRP
                    )
                    val statusMsg = when {
                        mode == UltrasonicSonarMode.PASSIVE_LISTEN ->
                            "Passive ultrasonic monitor active (18.8–21.2 kHz • silent)"
                        measurement.hasEchoLock && measurement.distanceCm != null ->
                            "CLEAN ultrasonic echo lock acquired • Matched-filter SNR active"
                        else ->
                            "Active CLEAN sonar sweeping • Hold 5.5–150 cm from target surface"
                    }
                    onMeasurement(measurement, mode, true, statusMsg)
                }

                delay(SWEEP_CADENCE_MS)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Ultrasonic sonar loop terminated: ${e.message}") }
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "Ultrasonic sonar interrupted: ${e.localizedMessage ?: "Audio hardware busy"}"
            )
        } finally {
            runCatching {
                if (audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    audioTrack.stop()
                }
            }
            runCatching { audioTrack?.release() }
            runCatching {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            }
            runCatching { audioRecord.release() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(sampleRate: Int, bufferBytes: Int): AudioRecord? {
        val sources = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                add(MediaRecorder.AudioSource.UNPROCESSED)
            }
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            add(MediaRecorder.AudioSource.MIC)
        }

        for (src in sources) {
            val candidate = runCatching {
                AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
            }.getOrNull()

            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun createChirpAudioTrack(sampleRate: Int): AudioTrack? {
        val minTrackBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minTrackBytes <= 0) return null

        val trackBufBytes = maxOf(minTrackBytes, txBurstBuffer.size * 2 * 2)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(trackBufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()

        if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
            return track
        }
        runCatching { track?.release() }
        return null
    }

    private fun buildTxBurstBuffer(chirp: ShortArray): ShortArray {
        val leadSilence = 96 // 2ms @ 48 kHz
        val tailSilence = 672 // 14ms @ 48 kHz
        val burst = ShortArray(leadSilence + chirp.size + tailSilence)
        chirp.copyInto(burst, destinationOffset = leadSilence)
        return burst
    }

    private companion object {
        const val TAG = "UltrasonicSonarMgr"
        const val ACTIVE_CAPTURE_SAMPLES = 2_400 // 50 ms @ 48 kHz
        const val PASSIVE_CAPTURE_SAMPLES = 1_024 // 21.3 ms @ 48 kHz
        const val SWEEP_CADENCE_MS = 110L
    }
}
