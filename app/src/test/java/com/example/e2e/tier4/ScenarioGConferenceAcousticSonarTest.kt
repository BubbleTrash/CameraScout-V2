package com.example.e2e.tier4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.example.MainActivity
import com.example.data.model.UltrasonicSonarMode
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.MagnetometerSensorManager
import com.example.data.sensors.ProximityLightSensorManager
import com.example.data.sensors.UltrasonicSonarManager
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.SyntheticUltrasonicPcmBuilder
import com.example.e2e.harness.TestDispatcherProvider
import com.example.ui.UiTestTags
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * **E2E-T4-07 (Scenario G):** Conference Room Acoustic/Ultrasonic Bug Sweep & `ON_STOP` Teardown.
 *
 * Exercises F17 end-to-end: wired headset connected -> non-null `routingWarning` (both audio manager
 * and UI `sonar_routing_warning`) -> clears on disconnect -> 200 conference-room white + `1/f` pink
 * noise sweeps (`<= 1/200` false locks) -> real `32 cm` oscillating cavity echo locks accurately at
 * `32 ± 3 cm` with zero active-chirp Goertzel self-pollution -> `PASSIVE_LISTEN` (`0` TX writes)
 * detects `19.6 kHz` CW beacon -> `ON_STOP` releases `AudioRecord` + `AudioTrack` immediately to
 * `0` active instances.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioGConferenceAcousticSonarTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        useFakeSonarPort = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioG_conferenceRoomAcousticSonarSweepAndOnStopTeardown() {
        val app = e2eRule.app

        // 1. Wired headset connected -> non-null routingWarning surfaced & clears cleanly on disconnect
        E2eHardwareShadows.setMediaVolume(app, 8)
        E2eHardwareShadows.setWiredHeadsetConnected(app, true)
        val sonarManager = UltrasonicSonarManager(app)
        val headsetWarning = sonarManager.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP)
        assertNotNull("Wired headset connected MUST raise active sonar routingWarning", headsetWarning)
        assertNull("Passive mode must not raise active speaker routingWarning", sonarManager.evaluateAudioRoutingWarning(UltrasonicSonarMode.PASSIVE_LISTEN))

        // Verify UI Surfaces SONAR_ROUTING_WARNING cleanly and clears it upon disconnect
        e2eRule.fakeSonar!!.routingWarning.value = headsetWarning
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).performClick()
        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_PROXIMITY).performClick()
        composeRule.onNodeWithTag(UiTestTags.SONAR_ROUTING_WARNING).assertIsDisplayed()

        E2eHardwareShadows.setWiredHeadsetConnected(app, false)
        assertNull(
            "routingWarning must clear immediately after headset disconnects",
            sonarManager.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP)
        )
        e2eRule.fakeSonar!!.routingWarning.value = null
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SONAR_ROUTING_WARNING).fetchSemanticsNodes().isEmpty()
        }

        // 2. 200 conference-room white + 1/f pink noise sweeps -> false-lock rate < 1% (<= 1 / 200)
        val template = UltrasonicEchoDsp.createChirpTemplate()
        var pureNoiseFalseLocks = 0
        for (i in 0 until 200) {
            val noiseBuf = SyntheticUltrasonicPcmBuilder.generateWhitePlusPinkNoise(
                length = UltrasonicSonarManager.ACTIVE_CAPTURE_SAMPLES,
                seed = 10_000L + i,
                rmsScale = 0.12
            )
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(
                recordedPcm = noiseBuf,
                template = template,
                includeEchoRanging = true
            )
            if (m.hasEchoLock) pureNoiseFalseLocks++
        }
        assertTrue(
            "200 pure white+pink room noise sweeps must yield <= 1/200 false locks (got $pureNoiseFalseLocks)",
            pureNoiseFalseLocks <= 1
        )

        var activeEmptyRoomFalseLocks = 0
        for (i in 0 until 200) {
            val noEchoBuf = SyntheticUltrasonicPcmBuilder.generateActiveChirpNoEcho(
                length = UltrasonicSonarManager.ACTIVE_CAPTURE_SAMPLES,
                seed = 20_000L + i,
                noiseScale = 0.04
            )
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(
                recordedPcm = noEchoBuf,
                template = template,
                includeEchoRanging = true
            )
            if (m.hasEchoLock) activeEmptyRoomFalseLocks++
        }
        assertTrue(
            "200 active-chirp noisy empty-room sweeps must yield <= 1/200 false locks (got $activeEmptyRoomFalseLocks)",
            activeEmptyRoomFalseLocks <= 1
        )

        // 3. Real 32 cm oscillating cavity echo -> accurate 32 +/- 3 cm lock & zero active-chirp Goertzel self-pollution
        val oscillatingDistances = listOf(32.0f, 34.0f, 30.0f, 33.5f, 30.5f)
        val cavityFrames = oscillatingDistances.mapIndexed { idx, cm ->
            val buf = SyntheticUltrasonicPcmBuilder.generateActiveChirpWithEcho(
                distanceCm = cm,
                length = UltrasonicSonarManager.ACTIVE_CAPTURE_SAMPLES,
                seed = 30_000L + idx,
                noiseScale = 0.015
            )
            val measurement = UltrasonicEchoDsp.analyzeEchoBuffer(
                recordedPcm = buf,
                template = template,
                includeEchoRanging = true
            )
            assertTrue("Expected echo lock for $cm cm cavity (snr=${measurement.echoSnrDb})", measurement.hasEchoLock)
            assertNotNull(measurement.distanceCm)
            assertEquals("Echo distance must lock within +/- 3 cm", cm, measurement.distanceCm!!, 3.0f)
            assertTrue("CA-CFAR SNR must exceed 13 dB", measurement.echoSnrDb >= UltrasonicEchoDsp.DEFAULT_MIN_SNR_DB)
            assertTrue(
                "Active chirp must NOT self-pollute quiet-tail Goertzel band energy (was ${measurement.ultrasonicBandEnergyDb} dBFS)",
                measurement.ultrasonicBandEnergyDb < -38f
            )
            buf
        }

        // 4. PASSIVE_LISTEN with 0 TX writes detects 19.6 kHz CW ultrasonic beacon
        runTest {
            val cwFrame = SyntheticUltrasonicPcmBuilder.generateCwUltrasonicBeacon(
                frequencyHz = 19_600.0,
                amplitude = 0.25,
                length = UltrasonicSonarManager.PASSIVE_CAPTURE_SAMPLES
            )
            val passiveBackend = SyntheticUltrasonicPcmBuilder.FakeSonarAudioBackend(
                framesToDeliver = listOf(cwFrame, cwFrame),
                repeatIndefinitely = false
            )
            val testDispatchers = TestDispatcherProvider(testScheduler)
            val passiveSonar = ProximityLightSensorManager(
                context = app,
                clock = FakeMonotonicClock(),
                dispatchers = testDispatchers,
                audioBackend = passiveBackend,
                externalScope = backgroundScope
            )

            passiveSonar.setMode(UltrasonicSonarMode.PASSIVE_LISTEN)
            runCurrent()

            assertEquals("PASSIVE_LISTEN must open AudioRecord", 1, passiveBackend.totalInputsOpened.get())
            assertEquals("PASSIVE_LISTEN must NEVER open AudioTrack", 0, passiveBackend.totalOutputsOpened.get())
            assertEquals("PASSIVE_LISTEN must execute 0 TX writes", 0, passiveBackend.totalOutputWrites.get())
            assertFalse("PASSIVE_LISTEN must not fabricate active echo lock", passiveSonar.proximityState.value.hasUltrasonicEchoLock)
            assertTrue(
                "PASSIVE_LISTEN must detect 19.6 kHz CW beacon (> -20 dBFS, got ${passiveSonar.proximityState.value.ultrasonicBandEnergyDb})",
                passiveSonar.proximityState.value.ultrasonicBandEnergyDb > -20f
            )
            assertEquals("AudioRecord must release cleanly after capture ends", 0, passiveBackend.activeInputs.get())
            passiveSonar.release()
        }

        // 5. Full-duplex Active Chirp streaming 32 cm cavity echo + ON_STOP immediate hardware release (0 active)
        runTest {
            val activeBackend = SyntheticUltrasonicPcmBuilder.FakeSonarAudioBackend(
                framesToDeliver = cavityFrames,
                repeatIndefinitely = true
            )
            val testDispatchers = TestDispatcherProvider(testScheduler)
            val clock = FakeMonotonicClock()
            val magSource = MagnetometerSensorManager(app, clock = clock)
            val rfScanner = WirelessSpectrumScanner(app, clock = clock, dispatchers = testDispatchers, externalScope = backgroundScope)
            val activeSonar = ProximityLightSensorManager(
                context = app,
                clock = clock,
                dispatchers = testDispatchers,
                audioBackend = activeBackend,
                externalScope = backgroundScope
            )
            val coordinator = CameraScoutLifecycleSensorCoordinator(
                magnetometerSource = magSource,
                wirelessScanner = rfScanner,
                acousticSonar = activeSonar
            )
            val owner = object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle get() = registry
            }
            owner.lifecycle.addObserver(coordinator)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            coordinator.setActiveSensorSurface(true)

            val verifiedMidStream = CompletableDeferred<Unit>()
            val observer = launch {
                val locked = activeSonar.proximityState.first { it.hasUltrasonicEchoLock }
                assertEquals("AudioRecord must be active mid-stream", 1, activeBackend.activeInputs.get())
                assertEquals("AudioTrack must be active mid-stream", 1, activeBackend.activeOutputs.get())
                assertTrue("Full-duplex active chirp must write TX frames", activeBackend.totalOutputWrites.get() >= 1)
                assertEquals("Locked active sonar cavity distance must be 32 +/- 3 cm", 32.0f, locked.ultrasonicDistanceCm!!, 3.0f)

                // Dispatch ON_STOP mid-stream -> immediate teardown of AudioRecord + AudioTrack
                owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                verifiedMidStream.complete(Unit)
            }

            activeSonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
            runCurrent()
            verifiedMidStream.await()
            observer.join()
            advanceUntilIdle()

            assertEquals("Sonar must drop to STANDBY on ON_STOP", UltrasonicSonarMode.STANDBY, activeSonar.sonarMode.value)
            assertEquals("0 AudioRecord instances may remain active after ON_STOP", 0, activeBackend.activeInputs.get())
            assertEquals("0 AudioTrack instances may remain active after ON_STOP", 0, activeBackend.activeOutputs.get())
            coordinator.releaseAll()
        }
    }
}
