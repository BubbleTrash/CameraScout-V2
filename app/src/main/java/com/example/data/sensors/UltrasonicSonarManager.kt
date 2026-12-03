package com.example.data.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.dispatchers.DispatcherProvider
import com.example.data.model.UltrasonicSonarMode
import com.example.util.UltrasonicEchoDsp
import com.example.util.UltrasonicEchoMeasurement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

/**
 * Abstraction over low-level PCM16 audio capture/playback so production uses real Android
 * `AudioRecord`/`AudioTrack` while JVM/Robolectric tests can stream deterministic synthetic
 * conference-room noise, echoes, and CW beacons with exact overflow and release tracking.
 */
interface SonarAudioInput {
    fun startRecording()
    fun read(buffer: ShortArray, offset: Int, count: Int): Int
    fun stopAndRelease()
}

interface SonarAudioOutput {
    fun play()
    fun write(buffer: ShortArray, offset: Int, count: Int): Int
    fun stopAndRelease()
}

interface SonarAudioBackend {
    fun openInput(sampleRateHz: Int, bufferBytes: Int): SonarAudioInput?
    fun openOutput(sampleRateHz: Int, bufferBytes: Int): SonarAudioOutput?
}

/**
 * Real Android `AudioRecord` / `AudioTrack` backend with active-instance tracking for lifecycle
 * leak auditing (`activeInputCount == 0 && activeOutputCount == 0` after `stop()` / `ON_STOP`).
 */
object AndroidSonarAudioBackend : SonarAudioBackend {
    private val _activeInputs = AtomicInteger(0)
    private val _activeOutputs = AtomicInteger(0)

    val activeInputCount: Int get() = _activeInputs.get()
    val activeOutputCount: Int get() = _activeOutputs.get()

    @SuppressLint("MissingPermission")
    override fun openInput(sampleRateHz: Int, bufferBytes: Int): SonarAudioInput? {
        val minRecBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRecBufBytes <= 0) return null
        val safeBufBytes = maxOf(minRecBufBytes * 2, bufferBytes)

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
                    sampleRateHz,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    safeBufBytes
                )
            }.getOrNull()

            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                _activeInputs.incrementAndGet()
                return object : SonarAudioInput {
                    @Volatile
                    private var released = false

                    override fun startRecording() {
                        candidate.startRecording()
                    }

                    override fun read(buffer: ShortArray, offset: Int, count: Int): Int {
                        return candidate.read(buffer, offset, count)
                    }

                    override fun stopAndRelease() {
                        if (released) return
                        released = true
                        runCatching {
                            if (candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                                candidate.stop()
                            }
                        }
                        runCatching { candidate.release() }
                        _activeInputs.decrementAndGet().coerceAtLeast(0)
                    }
                }
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    override fun openOutput(sampleRateHz: Int, bufferBytes: Int): SonarAudioOutput? {
        val minTrackBytes = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minTrackBytes <= 0) return null
        val trackBufBytes = maxOf(minTrackBytes, bufferBytes)

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRateHz)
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
            _activeOutputs.incrementAndGet()
            return object : SonarAudioOutput {
                @Volatile
                private var released = false

                override fun play() {
                    track.play()
                }

                override fun write(buffer: ShortArray, offset: Int, count: Int): Int {
                    return track.write(buffer, offset, count)
                }

                override fun stopAndRelease() {
                    if (released) return
                    released = true
                    runCatching {
                        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            track.stop()
                        }
                    }
                    runCatching { track.release() }
                    _activeOutputs.decrementAndGet().coerceAtLeast(0)
                }
            }
        }
        runCatching { track?.release() }
        return null
    }
}

/**
 * Full-duplex continuous-streaming ultrasonic sonar manager (M3).
 *
 * Key upgrades over legacy implementation:
 * 1. **Zero `delay(110L)` ring-buffer overflows**: drains `AudioRecord` continuously on every cycle
 *    and emits periodic active chirps followed by explicit silent TX frames so speaker-to-mic timing
 *    and capture buffers stay synchronized without dropping hardware FIFO frames.
 * 2. **Strict `PASSIVE_LISTEN` silence guarantee**: never opens or writes to `AudioTrack` (`0` TX
 *    writes) while listening for external 18.8–21.2 kHz ultrasonic beacons.
 * 3. **Audio routing & mute inspection**: checks `AudioManager` for connected wired/Bluetooth/USB
 *    headsets or muted media stream and surfaces an actionable [routingWarning].
 * 4. **Guaranteed hardware teardown**: releases both input & output deterministically in `finally`
 *    and synchronously on `stop()` / `ON_STOP`.
 */
class UltrasonicSonarManager(
    private val context: Context,
    private val audioBackend: SonarAudioBackend = AndroidSonarAudioBackend,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider
) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val chirpTemplate = UltrasonicEchoDsp.createChirpTemplate(
        sampleRateHz = UltrasonicEchoDsp.DEFAULT_SAMPLE_RATE_HZ,
        startFreqHz = UltrasonicEchoDsp.DEFAULT_START_FREQ_HZ,
        endFreqHz = UltrasonicEchoDsp.DEFAULT_END_FREQ_HZ,
        durationMs = UltrasonicEchoDsp.DEFAULT_CHIRP_DURATION_MS,
        txAmplitude = UltrasonicEchoDsp.DEFAULT_TX_AMPLITUDE
    )

    // Pre-allocated continuous full-duplex frame: 2 ms lead silence + 3 ms Tukey chirp + tail silence
    // Total = ACTIVE_CAPTURE_SAMPLES (3,600 samples = 75 ms @ 48 kHz) allowing full 150 cm echo +
    // isolated quiet Goertzel tail with ZERO sleeping gap!
    private val txSweepFrameBuffer: ShortArray = buildTxSweepFrameBuffer(chirpTemplate.txPcm)

    private val lock = Any()
    private var sonarJob: Job? = null
    private var activeInput: SonarAudioInput? = null
    private var activeOutput: SonarAudioOutput? = null

    @Volatile
    private var activeMode: UltrasonicSonarMode = UltrasonicSonarMode.STANDBY

    val currentMode: UltrasonicSonarMode get() = activeMode

    fun hasMicrophonePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Checks whether active ultrasonic sonar output is compromised by an external headset
     * (wired, Bluetooth A2DP/SCO/BLE, USB) or muted media volume.
     *
     * Returns `null` when routing is clear (or when [mode] is not [UltrasonicSonarMode.ACTIVE_CHIRP]).
     */
    fun evaluateAudioRoutingWarning(mode: UltrasonicSonarMode): String? {
        if (mode != UltrasonicSonarMode.ACTIVE_CHIRP) return null
        val am = audioManager ?: return null

        val hasExternalHeadset = runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { device ->
                when (device.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_HEARING_AID -> true
                    else -> false
                }
            }
        }.getOrDefault(false) || runCatching {
            @Suppress("DEPRECATION")
            am.isWiredHeadsetOn || am.isBluetoothA2dpOn || am.isBluetoothScoOn
        }.getOrDefault(false)

        if (hasExternalHeadset) {
            return "Headset or Bluetooth audio connected — disconnect external audio for accurate active ultrasonic sonar."
        }

        val mediaVolume = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(1)
        val isMuted = runCatching { am.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        if (mediaVolume <= 0 || isMuted) {
            return "Media volume is muted — raise volume slightly to emit ultrasonic ranging chirps."
        }
        return null
    }

    fun start(
        scope: CoroutineScope,
        mode: UltrasonicSonarMode,
        onRoutingWarning: ((String?) -> Unit)? = null,
        onMeasurement: (
            measurement: UltrasonicEchoMeasurement,
            mode: UltrasonicSonarMode,
            isRunning: Boolean,
            statusMessage: String
        ) -> Unit
    ) {
        stop(notifyCallback = null, onRoutingWarning = onRoutingWarning)

        if (mode == UltrasonicSonarMode.STANDBY) {
            activeMode = UltrasonicSonarMode.STANDBY
            onRoutingWarning?.invoke(null)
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
            onRoutingWarning?.invoke(null)
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "Microphone permission required for ultrasonic sonar — light & proximity remain active"
            )
            return
        }

        val routingWarning = evaluateAudioRoutingWarning(mode)
        onRoutingWarning?.invoke(routingWarning)

        activeMode = mode
        synchronized(lock) {
            sonarJob = scope.launch(dispatchers.io) {
                runContinuousSonarLoop(mode, onRoutingWarning, onMeasurement)
            }
        }
    }

    fun stop(
        notifyCallback: ((
            measurement: UltrasonicEchoMeasurement,
            mode: UltrasonicSonarMode,
            isRunning: Boolean,
            statusMessage: String
        ) -> Unit)? = null,
        onRoutingWarning: ((String?) -> Unit)? = null
    ) {
        val jobToCancel: Job?
        val inputToRelease: SonarAudioInput?
        val outputToRelease: SonarAudioOutput?
        synchronized(lock) {
            jobToCancel = sonarJob
            sonarJob = null
            inputToRelease = activeInput
            activeInput = null
            outputToRelease = activeOutput
            activeOutput = null
        }
        jobToCancel?.cancel()
        runCatching { outputToRelease?.stopAndRelease() }
        runCatching { inputToRelease?.stopAndRelease() }
        activeMode = UltrasonicSonarMode.STANDBY
        onRoutingWarning?.invoke(null)
        notifyCallback?.invoke(
            UltrasonicEchoMeasurement.NO_LOCK,
            UltrasonicSonarMode.STANDBY,
            false,
            "Ultrasonic sonar stopped • Hardware light & proximity remain active"
        )
    }

    private suspend fun runContinuousSonarLoop(
        mode: UltrasonicSonarMode,
        onRoutingWarning: ((String?) -> Unit)?,
        onMeasurement: (
            measurement: UltrasonicEchoMeasurement,
            mode: UltrasonicSonarMode,
            isRunning: Boolean,
            statusMessage: String
        ) -> Unit
    ) {
        val sampleRate = UltrasonicEchoDsp.DEFAULT_SAMPLE_RATE_HZ
        val captureSamples = if (mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            ACTIVE_CAPTURE_SAMPLES
        } else {
            PASSIVE_CAPTURE_SAMPLES
        }
        val recBufferBytes = captureSamples * 2 * 4 // 4x ring headroom for continuous full-duplex reads

        val input = audioBackend.openInput(sampleRate, recBufferBytes)
        if (input == null) {
            activeMode = UltrasonicSonarMode.STANDBY
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "48 kHz ultrasonic audio capture unavailable on this device"
            )
            return
        }

        // Strict PASSIVE_LISTEN guarantee: NEVER open or write to AudioTrack in passive mode!
        val output: SonarAudioOutput? = if (mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            audioBackend.openOutput(sampleRate, txSweepFrameBuffer.size * 2 * 2)
        } else {
            null
        }

        if (mode == UltrasonicSonarMode.ACTIVE_CHIRP && output == null) {
            runCatching { input.stopAndRelease() }
            activeMode = UltrasonicSonarMode.STANDBY
            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                UltrasonicSonarMode.STANDBY,
                false,
                "Unable to initialize speaker for ultrasonic chirp emission"
            )
            return
        }

        synchronized(lock) {
            activeInput = input
            activeOutput = output
        }

        val pcmBuffer = ShortArray(captureSamples)
        val runningBanner = if (mode == UltrasonicSonarMode.ACTIVE_CHIRP) {
            "Active 18.0–21.5 kHz CLEAN full-duplex ultrasonic sonar running"
        } else {
            "Passive 18.8–21.2 kHz ultrasonic leakage monitor running (silent)"
        }

        try {
            input.startRecording()
            output?.play()

            onMeasurement(
                UltrasonicEchoMeasurement.NO_LOCK,
                mode,
                true,
                runningBanner
            )

            while (coroutineContext.isActive) {
                // Re-check audio routing dynamically (e.g., headset plugged/unplugged mid-sweep)
                onRoutingWarning?.invoke(evaluateAudioRoutingWarning(mode))

                if (mode == UltrasonicSonarMode.ACTIVE_CHIRP && output != null) {
                    // Write complete full-duplex frame (lead silence + chirp + quiet tail) directly
                    // so the hardware stream stays continuously paced with zero sleeping gaps.
                    val written = output.write(txSweepFrameBuffer, 0, txSweepFrameBuffer.size)
                    if (written < 0) break
                }

                // Continuously drain exact capture window with ZERO delay() sleep gaps
                var totalRead = 0
                while (totalRead < captureSamples && coroutineContext.isActive) {
                    val readCount = input.read(
                        pcmBuffer,
                        totalRead,
                        captureSamples - totalRead
                    )
                    if (readCount <= 0) break
                    totalRead += readCount
                }

                if (totalRead <= 0) break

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
                            "CLEAN ultrasonic echo lock acquired • CA-CFAR SNR active"
                        else ->
                            "Active CLEAN sonar sweeping • Hold 5.5–150 cm from target surface"
                    }
                    onMeasurement(measurement, mode, true, statusMsg)
                }

                // Cooperative cancellation checkpoint without sleeping/overflowing AudioRecord FIFO
                yield()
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
            synchronized(lock) {
                if (activeInput === input) activeInput = null
                if (activeOutput === output) activeOutput = null
            }
            runCatching { output?.stopAndRelease() }
            runCatching { input.stopAndRelease() }
        }
    }

    private fun buildTxSweepFrameBuffer(chirp: ShortArray): ShortArray {
        val leadSilence = 96 // 2 ms @ 48 kHz
        val frame = ShortArray(ACTIVE_CAPTURE_SAMPLES)
        val copyLen = minOf(chirp.size, frame.size - leadSilence)
        chirp.copyInto(frame, destinationOffset = leadSilence, startIndex = 0, endIndex = copyLen)
        return frame
    }

    companion object {
        private const val TAG = "UltrasonicSonarMgr"
        // 75 ms @ 48 kHz: 2 ms lead + 3 ms chirp + ~10 ms 150 cm max echo + ~60 ms quiet tail
        // Eliminates both ring-buffer overflow AND active-chirp Goertzel self-pollution.
        const val ACTIVE_CAPTURE_SAMPLES = 3_600
        const val PASSIVE_CAPTURE_SAMPLES = 1_024
    }
}
