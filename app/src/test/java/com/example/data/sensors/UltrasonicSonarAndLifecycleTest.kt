package com.example.data.sensors

import android.Manifest
import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.core.clock.FakeMonotonicClock
import com.example.core.dispatchers.TestDispatcherProvider
import com.example.data.model.UltrasonicSonarMode
import com.example.util.UltrasonicEchoDsp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UltrasonicSonarAndLifecycleTest {

    private class FakeSonarAudioBackend(
        private val framesToDeliver: List<ShortArray>,
        private val repeatIndefinitely: Boolean = false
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

    @Test
    fun headsetOrMuteRaisesRoutingWarningAndClearsWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 8, 0)
        @Suppress("DEPRECATION")
        audioManager.isWiredHeadsetOn = true

        val sonarMgr = UltrasonicSonarManager(app)
        val headsetWarn = sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP)
        assertNotNull("Expected routingWarning when headset is connected", headsetWarn)
        assertNull("Passive mode must not raise active speaker routing warning", sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.PASSIVE_LISTEN))

        @Suppress("DEPRECATION")
        audioManager.isWiredHeadsetOn = false
        assertNull("Routing warning must clear after headset disconnects", sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))

        // Muted media stream also warns
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        assertNotNull("Expected routingWarning when media volume is 0", sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))
    }

    @Test
    fun passiveListenExecutesZeroTxWritesAndDetects19_6kHzBeacon() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

        val sr = UltrasonicEchoDsp.DEFAULT_SAMPLE_RATE_HZ
        val cwFrame = ShortArray(UltrasonicSonarManager.PASSIVE_CAPTURE_SAMPLES) { idx ->
            (sin(2.0 * PI * 19_600.0 * idx / sr) * 0.28 * Short.MAX_VALUE).roundToInt().toShort()
        }
        val backend = FakeSonarAudioBackend(listOf(cwFrame, cwFrame))
        val dispatchers = TestDispatcherProvider(testScheduler)
        val manager = ProximityLightSensorManager(
            context = app,
            clock = FakeMonotonicClock(),
            dispatchers = dispatchers,
            audioBackend = backend,
            externalScope = backgroundScope
        )

        manager.setMode(UltrasonicSonarMode.PASSIVE_LISTEN)
        runCurrent()

        assertEquals("PASSIVE_LISTEN must open AudioRecord", 1, backend.totalInputsOpened.get())
        assertEquals("PASSIVE_LISTEN must NEVER open AudioTrack", 0, backend.totalOutputsOpened.get())
        assertEquals("PASSIVE_LISTEN must execute 0 TX writes", 0, backend.totalOutputWrites.get())
        assertTrue(
            "Expected 19.6 kHz beacon energy > -20 dBFS (was ${manager.proximityState.value.ultrasonicBandEnergyDb})",
            manager.proximityState.value.ultrasonicBandEnergyDb > -20f
        )
        assertEquals("Input must be released cleanly when loop finishes", 0, backend.activeInputs.get())

        manager.release()
    }

    @Test
    fun activeChirpStreamsFullDuplexEchoAndLifecycleOnStopReleasesAllHardwareImmediately() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN
        )
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 8, 0)

        val template = UltrasonicEchoDsp.createChirpTemplate()
        val cmPerSample = UltrasonicEchoDsp.cmPerSampleRoundTrip(template.sampleRateHz)
        val echoFrame = ShortArray(UltrasonicSonarManager.ACTIVE_CAPTURE_SAMPLES)
        val directOffset = 96
        val echoOffset = directOffset + (32.0f / cmPerSample).roundToInt()
        for (k in template.txPcm.indices) {
            echoFrame[directOffset + k] = (template.txPcm[k] * 0.85f).roundToInt().toShort()
            echoFrame[echoOffset + k] = (template.txPcm[k] * 0.20f).roundToInt().toShort()
        }

        // Stream continuously until Lifecycle ON_STOP interrupts hardware mid-session
        val backend = FakeSonarAudioBackend(listOf(echoFrame), repeatIndefinitely = true)
        val dispatchers = TestDispatcherProvider(testScheduler)
        val clock = FakeMonotonicClock()

        val magSource = MagnetometerSensorManager(app, clock = clock)
        val rfScanner = WirelessSpectrumScanner(app, clock = clock, dispatchers = dispatchers, externalScope = backgroundScope)
        val sonar = ProximityLightSensorManager(
            context = app,
            clock = clock,
            dispatchers = dispatchers,
            audioBackend = backend,
            externalScope = backgroundScope
        )
        val coordinator = CameraScoutLifecycleSensorCoordinator(
            magnetometerSource = magSource,
            wirelessScanner = rfScanner,
            acousticSonar = sonar
        )

        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.lifecycle.addObserver(coordinator)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        coordinator.setActiveSensorSurface(true)

        // Start bounded RF sweep & Active Chirp sonar
        rfScanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertTrue(rfScanner.isScanning.value)

        val midStreamVerified = CompletableDeferred<Unit>()
        val watcher = launch {
            val lockedState = sonar.proximityState.first { it.hasUltrasonicEchoLock }
            assertEquals("AudioRecord must be actively open mid-stream", 1, backend.activeInputs.get())
            assertEquals("AudioTrack must be actively open mid-stream", 1, backend.activeOutputs.get())
            assertTrue("Active chirp must write TX frames", backend.totalOutputWrites.get() >= 1)
            assertEquals(32.0f, lockedState.ultrasonicDistanceCm!!, 3.0f)

            // Dispatch ON_STOP mid-stream -> immediate hardware teardown!
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            midStreamVerified.complete(Unit)
        }

        sonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
        runCurrent()
        midStreamVerified.await()
        watcher.join()
        advanceUntilIdle()

        assertFalse("RF sweep must stop on ON_STOP", rfScanner.isScanning.value)
        assertEquals("Sonar must drop to STANDBY on ON_STOP", UltrasonicSonarMode.STANDBY, sonar.sonarMode.value)
        assertEquals("0 AudioRecord instances may remain active after ON_STOP", 0, backend.activeInputs.get())
        assertEquals("0 AudioTrack instances may remain active after ON_STOP", 0, backend.activeOutputs.get())

        coordinator.releaseAll()
    }
}
