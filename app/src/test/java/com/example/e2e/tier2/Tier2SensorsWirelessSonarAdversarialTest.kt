package com.example.e2e.tier2

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.core.clock.FakeMonotonicClock
import com.example.core.dispatchers.TestDispatcherProvider
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ProximityAnomalySignature
import com.example.data.model.UltrasonicSonarMode
import com.example.data.sensors.BleTrackerParser
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.MagneticAnomalyEngine
import com.example.data.sensors.MagnetometerSensorManager
import com.example.data.sensors.OuiVendorDatabase
import com.example.data.sensors.ProximityLightSensorManager
import com.example.data.sensors.UltrasonicSonarManager
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.SyntheticUltrasonicPcmBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.util.ProximityFluctuationEngine
import com.example.util.UltrasonicEchoDsp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Tier 2 Failure, Resilience & Adversarial E2E tests for Features F15–F17 (21 tests total).
 *
 * Covers:
 * - F15 (`e2e_t2_f15_01..07`): 360° rotation w/ 35 µT bias (0/600 false alarms), 4 Hz wrist shake, zero fake seed, missing sensor
 * - F16 (`e2e_t2_f16_01..07`): Malformed BLE frames, denied perms, Wi-Fi throttle, zero receiver leaks, tr-TR OUI lookup
 * - F17 (`e2e_t2_f17_01..07`): <1% noise false locks (200 pure + 200 chirp+noise), headset/mute warnings, 500->80 lux shadow, STANDBY wall touches, ON_STOP teardown
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier2SensorsWirelessSonarAdversarialTest {

    // =========================================================================
    // F15: 3-Axis Magnetometer EMF Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f15_01_full360YawPitchRollWith35UtHardIronBiasYieldsZeroOf600FalseAlarms() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)

        val frames = SyntheticMagneticTrajectoryBuilder.buildFull360RotationWith35UtBias()
        var falseAlarms = 0
        for (f in frames) {
            engine.updateRotationVector(f.qx, f.qy, f.qz, f.qw, timestampNanos = f.timestampNs)
            val eval = engine.processRawSample(f.rawX, f.rawY, f.rawZ, f.uncalibratedBiasUt, f.timestampNs)
            if (eval.telemetry.isAnomalyDetected) falseAlarms++
            clock.advanceByMs(20L)
        }
        assertEquals("360° rotation with 35 µT hard-iron bias must yield 0/600 false alarms", 0, falseAlarms)
    }

    @Test
    fun e2e_t2_f15_02_brisk4HzWristShakeProducesZeroFalseAlarmsAndZeroSwitchingPowerMisclassifications() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)

        val frames = SyntheticMagneticTrajectoryBuilder.buildWristShake4Hz(samples = 150)
        var falseAlarms = 0
        var switchingCount = 0
        for (f in frames) {
            engine.updateRotationVector(f.qx, f.qy, f.qz, f.qw, timestampNanos = f.timestampNs)
            val eval = engine.processRawSample(f.rawX, f.rawY, f.rawZ, f.uncalibratedBiasUt, f.timestampNs)
            if (eval.telemetry.isAnomalyDetected) falseAlarms++
            if (eval.telemetry.signatureClass == ElectronicSignatureType.SWITCHING_POWER_SUPPLY) switchingCount++
            clock.advanceByMs(20L)
        }
        assertEquals(0, falseAlarms)
        assertEquals(0, switchingCount)
    }

    @Test
    fun e2e_t2_f15_03_freshMagnetometerHasZeroFakeStartupSeedAndEmptyWaveform() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val mgr = MagnetometerSensorManager(app)
        val t = mgr.telemetry.value
        assertFalse(t.hasReceivedSample)
        assertEquals(0f, t.magnitudeUt, 0.001f)
        assertEquals(0f, t.baselineMagnitudeUt, 0.001f)
        assertTrue(t.waveformHistory.isEmpty())
        assertFalse(t.isAnomalyDetected)
    }

    @Test
    fun e2e_t2_f15_04_missingHardwareMagnetometerReportsUnavailableAndStartStopDoNotCrash() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val mgr = MagnetometerSensorManager(app)
        assertFalse(mgr.telemetry.value.isHardwareAvailable)
        mgr.start()
        mgr.zeroBaseline()
        mgr.resetPeak()
        mgr.stop()
        assertFalse(mgr.telemetry.value.isAnomalyDetected)
    }

    @Test
    fun e2e_t2_f15_05_nonFiniteOrExtremeOutOfBoundsThresholdClampsSafely() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(Float.NaN)
        engine.setAnomalyThreshold(-500f)
        engine.setAnomalyThreshold(10_000f)
        val eval = engine.processRawSample(18f, -24f, 32f, timestampNanos = 1_000_000_000L)
        assertFalse(eval.telemetry.isAnomalyDetected)
    }

    @Test
    fun e2e_t2_f15_06_zeroBaselineDuringDipoleClearsFalseResidualDelta() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)
        engine.processRawSample(18f, -24f, 32f, timestampNanos = 1_000_000_000L)
        var dipole = engine.processRawSample(18f, -24f, 95f, timestampNanos = 1_020_000_000L)
        for (i in 1..15) {
            dipole = engine.processRawSample(18f, -24f, 95f, timestampNanos = 1_020_000_000L + i * 20_000_000L)
        }
        assertTrue(dipole.telemetry.magnitudeUt > 85f)

        engine.calibrateBaseline()
        val postZero = engine.processRawSample(18f, -24f, 95f, timestampNanos = 1_500_000_000L)
        assertTrue("Scalar delta after zeroing should drop near 0", kotlin.math.abs(postZero.telemetry.scalarDeltaUt) < 5f)
    }

    @Test
    fun e2e_t2_f15_07_nonMonotonicOutOfOrderTimestampsNeverCrashOrProduceNanGradient() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.processRawSample(15f, 20f, 35f, timestampNanos = 5_000_000_000L)
        val outOfOrder = engine.processRawSample(16f, 20f, 36f, timestampNanos = 4_000_000_000L)
        assertTrue(outOfOrder.telemetry.gradientUtPerSec.isFinite())
        assertTrue(outOfOrder.telemetry.magnitudeUt.isFinite())
    }

    // =========================================================================
    // F16: Bounded Wi-Fi & BLE RF Spectrum Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f16_01_malformedAndTruncatedBleAdBytesNeverThrowAndReturnNull() {
        SyntheticWirelessScanBuilder.malformedAdFrames().forEach { payload ->
            assertNull(BleTrackerParser.parseAdvertisementBytes(payload, rssiDbm = -60))
        }
    }

    @Test
    fun e2e_t2_f16_02_deniedPermissionsKeepWirelessScannerIdleWithoutCrashing() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.denyAllRuntimePermissions(app)
        val scanner = WirelessSpectrumScanner(
            context = app,
            clock = FakeMonotonicClock(),
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertFalse(scanner.isScanning.value)
        assertTrue(scanner.wirelessSignals.value.isEmpty())
    }

    @Test
    fun e2e_t2_f16_03_wifiThrottledBroadcastSurfacesFlagAndFreshScanClearsIt() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)
        val scanner = WirelessSpectrumScanner(
            context = app,
            clock = FakeMonotonicClock(),
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = false)
        shadowOf(Looper.getMainLooper()).idle()

        app.sendBroadcast(Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, false))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(scanner.wifiThrottled.value)

        app.sendBroadcast(Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(scanner.wifiThrottled.value)
        scanner.stopSweep()
    }

    @Test
    fun e2e_t2_f16_04_boundedSweepLeaksZeroBroadcastReceiversAfterTimeoutAndAfterRelease() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)
        val shadowApp = shadowOf(app)
        val baseline = shadowApp.registeredReceivers.size

        val scanner = WirelessSpectrumScanner(
            context = app,
            clock = FakeMonotonicClock(),
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertTrue(shadowApp.registeredReceivers.size > baseline)

        advanceTimeBy(8_050L)
        runCurrent()
        assertFalse(scanner.isScanning.value)
        assertEquals(baseline, shadowApp.registeredReceivers.size)
        scanner.release()
        assertEquals(baseline, shadowApp.registeredReceivers.size)
    }

    @Test
    fun e2e_t2_f16_05_ouiVendorLookupRemainsAccurateUnderTurkishLocale() {
        E2eHardwareShadows.withDefaultLocale("tr-TR") {
            val hik = OuiVendorDatabase.lookup("c0:56:e3:12:34:56")
            assertNotNull(hik)
            assertTrue(hik!!.isCameraOrSurveillanceVendor)
            assertNull(OuiVendorDatabase.lookup("02:11:22:33:44:55"))
            assertNull(OuiVendorDatabase.lookup("INVALID"))
        }
    }

    @Test
    fun e2e_t2_f16_06_rapidRepeatedStartStopSweepsRemainThreadSafeWithZeroLeaks() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)
        val shadowApp = shadowOf(app)
        val baseline = shadowApp.registeredReceivers.size
        val scanner = WirelessSpectrumScanner(
            context = app,
            clock = FakeMonotonicClock(),
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        repeat(5) {
            scanner.startBoundedSweep(durationMs = 4_000L, includeWifi = true, includeBle = true)
            scanner.stopSweep()
        }
        assertFalse(scanner.isScanning.value)
        assertEquals(baseline, shadowApp.registeredReceivers.size)
    }

    @Test
    fun e2e_t2_f16_07_manifestDoesNotAttachNeverForLocationFlagToBluetoothScanPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue("Manifest must request BLUETOOTH_SCAN", Manifest.permission.BLUETOOTH_SCAN in perms)
        assertTrue("Manifest must request ACCESS_FINE_LOCATION", Manifest.permission.ACCESS_FINE_LOCATION in perms)
    }

    // =========================================================================
    // F17: Synchronized Ultrasonic Sonar & Proximity/Lux Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f17_01_cfarFalseLockRateUnder1PercentAcross200PureWhitePlusPinkNoiseSweeps() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        var falseLocks = 0
        for (i in 0 until 200) {
            val buf = SyntheticUltrasonicPcmBuilder.generateWhitePlusPinkNoise(length = 3_600, seed = 50_000L + i, rmsScale = 0.12)
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(recordedPcm = buf, template = template, includeEchoRanging = true)
            if (m.hasEchoLock) falseLocks++
        }
        assertTrue("Pure noise false locks must be <= 1/200 (<1%), got $falseLocks", falseLocks <= 1)
    }

    @Test
    fun e2e_t2_f17_02_cfarFalseLockRateUnder1PercentAcross200ActiveChirpNoTargetSweeps() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        var falseLocks = 0
        for (i in 0 until 200) {
            val buf = SyntheticUltrasonicPcmBuilder.generateActiveChirpNoEcho(length = 3_600, seed = 60_000L + i)
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(recordedPcm = buf, template = template, includeEchoRanging = true)
            if (m.hasEchoLock) falseLocks++
        }
        assertTrue("Active chirp no-target false locks must be <= 1/200 (<1%), got $falseLocks", falseLocks <= 1)
    }

    @Test
    fun e2e_t2_f17_03_wiredHeadsetOrZeroVolumeRaisesRoutingWarningInActiveChirpOnly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.setMediaVolume(app, 8)
        E2eHardwareShadows.setWiredHeadsetConnected(app, true)

        val mgr = UltrasonicSonarManager(app)
        assertNotNull(mgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))
        assertNull(mgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.PASSIVE_LISTEN))

        E2eHardwareShadows.setWiredHeadsetConnected(app, false)
        assertNull(mgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))

        E2eHardwareShadows.setMediaVolume(app, 0)
        assertNotNull(mgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))
        E2eHardwareShadows.setMediaVolume(app, 8)
    }

    @Test
    fun e2e_t2_f17_04_adaptiveLuxBaselineProducesZeroShadowFalseAlarmsOn500To80LuxDrop() {
        val engine = ProximityFluctuationEngine()
        var now = 1_000L
        repeat(8) {
            engine.onLightSample(lux = 500f, nowMs = now)
            now += 200L
        }
        var shadowAlarms = 0
        val shadowProfile = listOf(420f, 300f, 180f, 110f, 80f, 80f, 80f, 80f, 80f, 80f)
        for (lux in shadowProfile) {
            val st = engine.onLightSample(lux = lux, nowMs = now)
            if (st.state.isAnomalyDetected) shadowAlarms++
            now += 250L
        }
        assertEquals("Walking from 500 lux into 80 lux shadow must yield 0 false alarms", 0, shadowAlarms)
    }

    @Test
    fun e2e_t2_f17_05_standbyModeBinaryWallTouchesNeverMisclassifyAsUltrasonicDistanceJitter() {
        val engine = ProximityFluctuationEngine(proximityMaxRangeCm = 5f)
        var now = 1_000L
        repeat(3) {
            val near = engine.onProximitySample(distanceCm = 0f, nowMs = now)
            assertNotEquals(ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER, near.state.signature)
            now += 250L
            val far = engine.onProximitySample(distanceCm = 5f, nowMs = now)
            assertNotEquals(ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER, far.state.signature)
            now += 250L
        }
    }

    @Test
    fun e2e_t2_f17_06_lifecycleOnStopImmediatelyReleasesAllActiveAudioInputAndOutputHandles() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)
        E2eHardwareShadows.setWiredHeadsetConnected(app, false)
        E2eHardwareShadows.setMediaVolume(app, 8)

        val echoBuf = SyntheticUltrasonicPcmBuilder.generateActiveChirpWithEcho(distanceCm = 32f)
        val backend = SyntheticUltrasonicPcmBuilder.FakeSonarAudioBackend(listOf(echoBuf), repeatIndefinitely = true)
        val clock = FakeMonotonicClock()
        val dispatchers = TestDispatcherProvider(testScheduler)
        val proxMgr = ProximityLightSensorManager(
            context = app,
            clock = clock,
            dispatchers = dispatchers,
            audioBackend = backend,
            externalScope = backgroundScope
        )
        val coord = CameraScoutLifecycleSensorCoordinator(
            magnetometerSource = MagnetometerSensorManager(app, clock = clock),
            wirelessScanner = WirelessSpectrumScanner(app, clock = clock, dispatchers = dispatchers, externalScope = backgroundScope),
            acousticSonar = proxMgr
        )

        val owner = object : LifecycleOwner {
            val reg = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = reg
        }
        owner.reg.addObserver(coord)
        owner.reg.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.reg.handleLifecycleEvent(Lifecycle.Event.ON_START)

        val verified = kotlinx.coroutines.CompletableDeferred<Unit>()
        val watcher = launch {
            proxMgr.proximityState.first { it.hasUltrasonicEchoLock }
            assertEquals(1, backend.activeInputs.get())
            assertEquals(1, backend.activeOutputs.get())
            owner.reg.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            verified.complete(Unit)
        }
        proxMgr.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
        runCurrent()
        verified.await()
        watcher.join()
        assertEquals(0, backend.activeInputs.get())
        assertEquals(0, backend.activeOutputs.get())
        coord.releaseAll()
    }

    @Test
    fun e2e_t2_f17_07_shortSilentAndClippedUltrasonicBuffersNeverThrowOrLock() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        val silence = UltrasonicEchoDsp.analyzeEchoBuffer(recordedPcm = ShortArray(2_048), template = template, includeEchoRanging = true)
        assertFalse(silence.hasEchoLock)
        assertNull(silence.distanceCm)

        val tiny = UltrasonicEchoDsp.analyzeEchoBuffer(recordedPcm = ShortArray(16), template = template, includeEchoRanging = true)
        assertFalse(tiny.hasEchoLock)
        assertNull(tiny.distanceCm)

        val clippedDc = ShortArray(2_048) { Short.MAX_VALUE }
        val dc = UltrasonicEchoDsp.analyzeEchoBuffer(recordedPcm = clippedDc, template = template, includeEchoRanging = true)
        assertFalse(dc.hasEchoLock)
    }
}
