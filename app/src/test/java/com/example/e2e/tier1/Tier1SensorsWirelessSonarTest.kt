package com.example.e2e.tier1

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ProximityAnomalySignature
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.sensors.BleTrackerKind
import com.example.data.sensors.BleTrackerParser
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.MagneticAnomalyEngine
import com.example.data.sensors.MagnetometerSensorManager
import com.example.data.sensors.OuiVendorDatabase
import com.example.data.sensors.ProximityLightSensorManager
import com.example.data.sensors.UltrasonicSonarManager
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.SyntheticUltrasonicPcmBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.e2e.harness.TestDispatcherProvider
import com.example.util.ProximityFluctuationEngine
import com.example.util.UltrasonicEchoDsp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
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

/**
 * Tier 1 Functional & Boundary (Category-Partitioning + BVA) E2E Suite:
 * - F15: Physics-Correct 3-Axis Magnetometer EMF Anomaly Detection (`e2e_t1_f15_01`..`07`)
 * - F16: Bounded Wi-Fi & BLE RF Spectrum Analysis & Tracker Discovery (`e2e_t1_f16_01`..`07`)
 * - F17: Synchronized Ultrasonic Acoustic Sonar, CFAR & Adaptive Lux/Proximity (`e2e_t1_f17_01`..`07`)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier1SensorsWirelessSonarTest {

    // =========================================================================
    // F15: Physics-Correct 3-Axis Magnetometer EMF Anomaly Detection (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f15_01_initialTelemetryStartsNeutralZeroWithNoFabricatedStartupSeed() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = FakeMonotonicClock())
        val initial = engine.currentTelemetry()

        assertFalse("Must not claim sample received before first hardware reading", initial.hasReceivedSample)
        assertEquals(0f, initial.magnitudeUt, 0.001f)
        assertEquals(0f, initial.baselineMagnitudeUt, 0.001f)
        assertEquals(0f, initial.peakMagnitudeUt, 0.001f)
        assertFalse(initial.isAnomalyDetected)
        assertEquals(ElectronicSignatureType.AMBIENT_BASELINE, initial.signatureClass)
        assertEquals(ThreatLevel.LOW, initial.threatLevel)
        assertTrue(initial.waveformHistory.isEmpty())

        val manager = MagnetometerSensorManager(app, clock = FakeMonotonicClock())
        assertFalse(manager.telemetry.value.hasReceivedSample)
        assertEquals(0f, manager.telemetry.value.magnitudeUt, 0.001f)
    }

    @Test
    fun e2e_t1_f15_02_full360YawPitchRollRotationWith35UtHardIronBiasProducesZeroFalseAlarms() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)

        val trajectory = SyntheticMagneticTrajectoryBuilder.buildFull360RotationWith35UtBias()
        assertEquals(600, trajectory.size)

        var falseAlarms = 0
        for (frame in trajectory) {
            engine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, timestampNanos = frame.timestampNs)
            val eval = engine.processRawSample(
                rawX = frame.rawX,
                rawY = frame.rawY,
                rawZ = frame.rawZ,
                uncalibratedBiasUt = frame.uncalibratedBiasUt,
                timestampNanos = frame.timestampNs
            )
            if (eval.telemetry.isAnomalyDetected) falseAlarms++
            clock.advanceByMs(20L)
        }

        assertEquals("360-degree rotation with 35 uT hard-iron bias must trigger 0/600 false alarms", 0, falseAlarms)
        assertTrue(engine.currentAnomalyEvents().isEmpty())
    }

    @Test
    fun e2e_t1_f15_03_stationaryDipoleApproachClassifiesFerromagneticMountAndFiresAlert() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)

        // Learn 35 uT chassis hard-iron bias first via 360° sweep
        for (frame in SyntheticMagneticTrajectoryBuilder.buildFull360RotationWith35UtBias()) {
            engine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, timestampNanos = frame.timestampNs)
            engine.processRawSample(frame.rawX, frame.rawY, frame.rawZ, frame.uncalibratedBiasUt, frame.timestampNs)
            clock.advanceByMs(20L)
        }

        // Approach hidden +52 uT neodymium GPS tracker while stationary
        var alertFired = false
        var lastEval: MagneticAnomalyEngine.SampleEvaluation? = null
        for (frame in SyntheticMagneticTrajectoryBuilder.buildStationaryDipoleApproach(dipolePeakDeltaUt = 52f)) {
            engine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, timestampNanos = frame.timestampNs)
            val eval = engine.processRawSample(frame.rawX, frame.rawY, frame.rawZ, frame.uncalibratedBiasUt, frame.timestampNs)
            if (eval.shouldTriggerAlert) alertFired = true
            lastEval = eval
            clock.advanceByMs(20L)
        }

        val finalTelemetry = lastEval!!.telemetry
        assertTrue("Expected neodymium dipole anomaly detection", finalTelemetry.isAnomalyDetected)
        assertEquals(ElectronicSignatureType.FERROMAGNETIC_MOUNT, finalTelemetry.signatureClass)
        assertTrue("Expected elevated threat level", finalTelemetry.threatLevel.severityRank >= ThreatLevel.HIGH.severityRank)
        assertTrue("Expected dipole distance estimate < 50 cm", finalTelemetry.estimatedDistanceCm < 50)
        assertTrue("Expected real Geiger/haptic alert trigger", alertFired)
        assertTrue(engine.currentAnomalyEvents().isNotEmpty())
    }

    @Test
    fun e2e_t1_f15_04_stationaryAcPowerHumClassifiesSwitchingPowerSupplyWhile4HzWristShakeDoesNot() {
        // Part A: Brisk 4 Hz wrist shake must gate stationaryHumRmsUt to 0 and NEVER trigger SWITCHING_POWER_SUPPLY
        val shakeClock = FakeMonotonicClock()
        val shakeEngine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = shakeClock)
        shakeEngine.setAnomalyThreshold(85f)
        var unstableSawNonZeroHum = false
        var switchingFalsePositives = 0
        for (frame in SyntheticMagneticTrajectoryBuilder.buildWristShake4Hz()) {
            shakeEngine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, timestampNanos = frame.timestampNs)
            val eval = shakeEngine.processRawSample(frame.rawX, frame.rawY, frame.rawZ, frame.uncalibratedBiasUt, frame.timestampNs)
            if (!eval.telemetry.isOrientationStable && eval.telemetry.stationaryHumRmsUt > 0f) {
                unstableSawNonZeroHum = true
            }
            if (eval.telemetry.signatureClass == ElectronicSignatureType.SWITCHING_POWER_SUPPLY) {
                switchingFalsePositives++
            }
            shakeClock.advanceByMs(20L)
        }
        assertFalse("Stationary hum RMS must be strictly gated to 0f when phone is unstable", unstableSawNonZeroHum)
        assertEquals("4 Hz wrist shake must yield 0 SWITCHING_POWER_SUPPLY false alarms", 0, switchingFalsePositives)

        // Part B: Genuine stationary AC switching power supply hum classifies as SWITCHING_POWER_SUPPLY / CRITICAL
        val humClock = FakeMonotonicClock()
        val humEngine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = humClock)
        humEngine.setAnomalyThreshold(85f)
        val qId = SyntheticMagneticTrajectoryBuilder.eulerToQuaternion(0.0, 0.0, 0.0)
        var tNs = 1_000_000_000L
        repeat(20) {
            humEngine.updateRotationVector(qId[0], qId[1], qId[2], qId[3], tNs)
            humEngine.processRawSample(18f, -24f, 32f, 2f, tNs)
            tNs += 20_000_000L
            humClock.advanceByMs(20L)
        }
        humEngine.calibrateBaseline()

        var humEval: MagneticAnomalyEngine.SampleEvaluation? = null
        for (frame in SyntheticMagneticTrajectoryBuilder.buildStationaryAcPowerSupplyHum(startTimestampNs = 2_000_000_000L)) {
            humEngine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, frame.timestampNs)
            humEval = humEngine.processRawSample(frame.rawX, frame.rawY, frame.rawZ, frame.uncalibratedBiasUt, frame.timestampNs)
            humClock.advanceByMs(20L)
        }
        val humTelemetry = humEval!!.telemetry
        assertTrue(humTelemetry.isOrientationStable)
        assertTrue("Expected stationary hum RMS >= 2.2 uT (was ${humTelemetry.stationaryHumRmsUt})", humTelemetry.stationaryHumRmsUt >= 2.2f)
        assertEquals(ElectronicSignatureType.SWITCHING_POWER_SUPPLY, humTelemetry.signatureClass)
        assertEquals(ThreatLevel.CRITICAL, humTelemetry.threatLevel)
    }

    @Test
    fun e2e_t1_f15_05_waveformCap48ThresholdClampingResetPeakAndZeroBaseline() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setSmoothingAlpha(0.95f)

        var tNs = 1_000_000_000L
        repeat(60) {
            engine.processRawSample(18f, -24f, 32f, timestampNanos = tNs)
            tNs += 20_000_000L
            clock.advanceByMs(20L)
        }
        assertEquals("Waveform history must cap cleanly at 48 samples", MagneticAnomalyEngine.WAVEFORM_HISTORY_SIZE, engine.currentTelemetry().waveformHistory.size)

        // Threshold lower clamp (30 -> 50 uT)
        engine.setAnomalyThreshold(30f)
        val at54 = engine.processRawSample(0f, 0f, 54f, timestampNanos = tNs)
        assertTrue("54 uT must trigger when threshold clamped to 50 uT", at54.telemetry.isAnomalyDetected)
        tNs += 20_000_000L

        // Threshold upper clamp (400 -> 250 uT)
        engine.setAnomalyThreshold(400f)
        engine.calibrateBaseline()
        val peakSample = engine.processRawSample(0f, 0f, 120f, timestampNanos = tNs)
        assertFalse("120 uT must remain non-anomaly when threshold clamped at 250 uT", peakSample.telemetry.isAnomalyDetected)
        tNs += 20_000_000L

        engine.processRawSample(0f, 0f, 55f, timestampNanos = tNs)
        assertTrue("Peak hold should retain 120 uT peak", engine.currentTelemetry().peakMagnitudeUt > 100f)

        val reset = engine.resetPeakHold()
        assertEquals(reset.magnitudeUt, reset.peakMagnitudeUt, 0.5f)

        val zeroed = engine.calibrateBaseline()
        assertEquals(0f, zeroed.scalarDeltaUt, 0.001f)
        assertEquals(0f, zeroed.worldVectorDeltaUt, 0.001f)
        assertFalse(zeroed.isAnomalyDetected)
    }

    @Test
    fun e2e_t1_f15_06_noHardwareMagnetometerReportsUnavailableAndNaNInfinitySamplesAreIgnored() {
        val unavailable = MagneticAnomalyEngine(hasHardwareMagnetometer = false)
        assertFalse(unavailable.currentTelemetry().isHardwareAvailable)
        assertEquals("Hardware Unavailable", unavailable.currentTelemetry().sensorAccuracyLabel)

        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true)
        engine.processRawSample(10f, 20f, 35f, timestampNanos = 1_000_000_000L)
        val before = engine.currentTelemetry()

        val nanEval = engine.processRawSample(Float.NaN, 20f, 35f, timestampNanos = 1_020_000_000L)
        val infEval = engine.processRawSample(10f, Float.POSITIVE_INFINITY, 35f, timestampNanos = 1_040_000_000L)

        assertFalse(nanEval.shouldTriggerAlert)
        assertFalse(infEval.shouldTriggerAlert)
        assertEquals(before.magnitudeUt, engine.currentTelemetry().magnitudeUt, 0.001f)
    }

    @Test
    fun e2e_t1_f15_07_magnetometerSensorManagerRegisters50HzHardwareAndUnregistersCleanlyOnStop() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sensors = E2eHardwareShadows.registerShadowHardwareSensors(
            context = app,
            includeMagnetometer = true,
            includeRotationVector = true,
            includeProximity = false,
            includeLight = false
        )
        val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val shadowSm = shadowOf(sensorManager)

        val clock = FakeMonotonicClock()
        val manager = MagnetometerSensorManager(app, clock = clock)
        manager.setSmoothingAlpha(0.95f)
        assertTrue(manager.hasHardwareMagnetometer)

        var alertHits = 0
        manager.setAlertCallback { alertHits++ }
        manager.start()
        assertTrue("Manager must register SensorEventListener on start()", shadowSm.hasListener(manager))

        val magSensor = sensors[Sensor.TYPE_MAGNETIC_FIELD]!!
        manager.onSensorChanged(E2eHardwareShadows.buildSensorEvent(magSensor, floatArrayOf(15f, -20f, 35f), 1_000_000_000L))
        assertTrue(manager.telemetry.value.hasReceivedSample)
        manager.zeroBaseline()

        // Inject strong ferromagnetic spike via SensorEvent
        manager.onSensorChanged(E2eHardwareShadows.buildSensorEvent(magSensor, floatArrayOf(15f, -20f, 130f), 1_020_000_000L))
        assertTrue(manager.telemetry.value.isAnomalyDetected)
        assertTrue("Alert callback must fire on spike", alertHits >= 1)

        manager.stop()
        assertFalse("Manager must unregister SensorEventListener on stop()", shadowSm.hasListener(manager))
    }

    // =========================================================================
    // F16: Bounded Wi-Fi & BLE RF Spectrum Analysis & Tracker Discovery (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f16_01_bleTrackerParserRecognizesAllFourTrackerFamiliesAndRssiSeverityBoundary() {
        val airTagCrit = BleTrackerParser.parseAdvertisementBytes(SyntheticWirelessScanBuilder.appleAirTagFindMyAdBytes(), rssiDbm = -55)
        val airTagHigh = BleTrackerParser.parseAdvertisementBytes(SyntheticWirelessScanBuilder.appleAirTagFindMyAdBytes(), rssiDbm = -56)
        assertNotNull(airTagCrit)
        assertEquals(BleTrackerKind.APPLE_AIRTAG_FINDMY, airTagCrit!!.trackerKind)
        assertEquals("Boundary -55 dBm must be CRITICAL", ThreatLevel.CRITICAL, airTagCrit.threatLevel)
        assertEquals("Boundary -56 dBm must be HIGH", ThreatLevel.HIGH, airTagHigh!!.threatLevel)

        val tile = BleTrackerParser.parseAdvertisementBytes(SyntheticWirelessScanBuilder.tileTrackerAdBytes(), rssiDbm = -50)
        assertEquals(BleTrackerKind.TILE_TRACKER, tile?.trackerKind)
        assertEquals(ThreatLevel.CRITICAL, tile?.threatLevel)

        val smartTag = BleTrackerParser.parseAdvertisementBytes(SyntheticWirelessScanBuilder.samsungSmartTagAdBytes(), rssiDbm = -62)
        assertEquals(BleTrackerKind.SAMSUNG_SMARTTAG, smartTag?.trackerKind)
        assertEquals(ThreatLevel.HIGH, smartTag?.threatLevel)

        val googleFmdn = BleTrackerParser.parseAdvertisementBytes(SyntheticWirelessScanBuilder.googleFmdnAdBytes(), rssiDbm = -48)
        assertEquals(BleTrackerKind.GOOGLE_FMDN_TRACKER, googleFmdn?.trackerKind)
        assertEquals(ThreatLevel.CRITICAL, googleFmdn?.threatLevel)
    }

    @Test
    fun e2e_t1_f16_02_bleTrackerParserHandlesMalformedAndTruncatedAdFramesWithoutThrowing() {
        for (malformed in SyntheticWirelessScanBuilder.malformedAdFrames()) {
            assertNull(
                "Malformed AD bytes must safely return null without throwing",
                BleTrackerParser.parseAdvertisementBytes(malformed, rssiDbm = -60, deviceName = null)
            )
        }

        // Name fallback still works when raw bytes are absent
        assertEquals(BleTrackerKind.APPLE_AIRTAG_FINDMY, BleTrackerParser.parseAdvertisementBytes(null, -52, "Bob's AirTag")?.trackerKind)
        assertEquals(BleTrackerKind.TILE_TRACKER, BleTrackerParser.parseAdvertisementBytes(byteArrayOf(), -60, "Tile Pro")?.trackerKind)
        assertEquals(BleTrackerKind.SAMSUNG_SMARTTAG, BleTrackerParser.parseAdvertisementBytes(null, -60, "Galaxy SmartTag2")?.trackerKind)
    }

    @Test
    fun e2e_t1_f16_03_ouiVendorDatabaseNormalizesFormatsAndIdentifiesSurveillanceCameraVendors() {
        assertEquals("C0:56:E3", OuiVendorDatabase.normalizeOui("c0:56:e3:aa:bb:cc"))
        assertEquals("3C:EF:8C", OuiVendorDatabase.normalizeOui("3C-EF-8C-11-22-33"))
        assertEquals("24:0A:C4", OuiVendorDatabase.normalizeOui("240ac4998877"))
        assertNull(OuiVendorDatabase.normalizeOui("AB:CD"))
        assertNull(OuiVendorDatabase.normalizeOui(""))
        assertNull(OuiVendorDatabase.normalizeOui(null))

        val knownCameraMacs = listOf(
            "C0:56:E3:11:22:33" to "Hikvision",
            "3C:EF:8C:11:22:33" to "Dahua",
            "24:0A:C4:11:22:33" to "Espressif",
            "2C:AA:8E:11:22:33" to "Wyze",
            "EC:71:DB:11:22:33" to "Reolink",
            "00:40:8C:11:22:33" to "Axis",
            "B8:27:EB:11:22:33" to "Raspberry Pi"
        )
        for ((mac, expectedVendor) in knownCameraMacs) {
            val info = OuiVendorDatabase.lookup(mac)
            assertNotNull("Expected OUI match for $mac", info)
            assertTrue(info!!.isCameraOrSurveillanceVendor)
            assertTrue("Expected vendor '$expectedVendor', got '${info.vendorName}'", info.vendorName.contains(expectedVendor, ignoreCase = true))
        }
        assertNull("Locally administered random MAC must not false-match camera OUI", OuiVendorDatabase.lookup("02:AA:BB:CC:DD:EE"))
    }

    @Test
    fun e2e_t1_f16_04_wifiRiskClassifierAndApi33WifiSsidExtractionAcrossFrequencyBands() {
        val hik = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.hikvisionWifiScan(rssiDbm = -46))!!
        assertEquals("API 33+ wifiSsid must be extracted when legacy SSID is empty", "HikCam_Hallway", hik.nameOrSsid)
        assertEquals("Wi-Fi 2.4GHz", hik.protocol)
        assertEquals("CRITICAL", hik.threatLevel)
        assertTrue(hik.vendorHint.contains("Hikvision"))

        val benign5g = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.benignHome5gWifiScan(rssiDbm = -54))!!
        assertEquals("Home_5G", benign5g.nameOrSsid)
        assertEquals("Wi-Fi 5GHz", benign5g.protocol)
        assertEquals("LOW", benign5g.threatLevel)

        val hiddenStrong = WirelessSpectrumScanner.mapWifiScanResult(
            SyntheticWirelessScanBuilder.buildWifiScanResult(ssid = "", bssid = "02:01:02:03:04:05", rssiDbm = -45, frequencyMhz = 5955)
        )!!
        assertTrue(hiddenStrong.isHiddenSsid)
        assertEquals("Wi-Fi 6GHz", hiddenStrong.protocol)
        assertEquals("HIGH", hiddenStrong.threatLevel)
    }

    @Test
    fun e2e_t1_f16_05_bounded8SecondSweepMaintainsScanningStateAndUnregistersReceiverWithZeroLeaks() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)

        val wifiManager = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        shadowOf(wifiManager).setScanResults(
            listOf(
                SyntheticWirelessScanBuilder.hikvisionWifiScan(-46),
                SyntheticWirelessScanBuilder.benignHome5gWifiScan(-58)
            )
        )

        val clock = FakeMonotonicClock()
        val scanner = WirelessSpectrumScanner(
            context = app,
            clock = clock,
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )

        assertEquals(
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            ),
            scanner.requiredPermissionsForCurrentApi()
        )

        val shadowApp = shadowOf(app)
        val initialReceiverCount = shadowApp.registeredReceivers.size

        scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertTrue(scanner.isScanning.value)
        assertEquals("Critical signal must sort ahead of Low signal", "CRITICAL", scanner.wirelessSignals.value.first().threatLevel)

        // Still scanning just before 8,000 ms boundary
        advanceTimeBy(7_950L)
        runCurrent()
        assertTrue("isScanning must remain true until bounded duration elapses", scanner.isScanning.value)

        // Past 8,000 ms -> automatically stops and unregisters receiver cleanly
        clock.advanceByMs(8_050L)
        advanceTimeBy(100L)
        runCurrent()
        assertFalse("isScanning must return to false after bounded 8s window", scanner.isScanning.value)
        assertNotNull(scanner.lastScanTimestampMs.value)
        assertEquals("0 BroadcastReceivers may leak after sweep completion", initialReceiverCount, shadowApp.registeredReceivers.size)

        scanner.release()
    }

    @Test
    fun e2e_t1_f16_06_wifiThrottleFlagTracksExtraResultsUpdatedBroadcasts() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)

        val scanner = WirelessSpectrumScanner(
            context = app,
            clock = FakeMonotonicClock(),
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = false)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        app.sendBroadcast(
            Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("EXTRA_RESULTS_UPDATED=false must surface wifiThrottled=true", scanner.wifiThrottled.value)

        app.sendBroadcast(
            Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true)
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("EXTRA_RESULTS_UPDATED=true must clear wifiThrottled", scanner.wifiThrottled.value)

        scanner.stopSweep()
        scanner.release()
    }

    @Test
    @Config(sdk = [24])
    fun e2e_t1_f16_07_api24RequiresLocationOnlyWithoutAndroid12BluetoothScanOrConnect() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.denyAllRuntimePermissions(app)
        E2eHardwareShadows.grantPermissions(app, Manifest.permission.ACCESS_FINE_LOCATION)

        val scanner = WirelessSpectrumScanner(
            context = app,
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        assertTrue(scanner.hasWifiScanPermission())
        assertTrue(scanner.hasBleScanPermission())
        assertTrue("API 24 does not require BLUETOOTH_CONNECT", scanner.hasBleConnectPermission())
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), scanner.requiredPermissionsForCurrentApi())
        scanner.release()
    }

    // =========================================================================
    // F17: Synchronized Ultrasonic Acoustic Sonar, CFAR & Adaptive Lux/Prox (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f17_01_chirpTemplateAnd2TapCleanEchoLockAccuracyAtCloseMidAndFarRange() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        assertEquals(48_000, template.sampleRateHz)
        assertTrue(template.txPcm.isNotEmpty())

        for (targetCm in listOf(8.0f, 32.0f, 95.0f)) {
            val pcm = SyntheticUltrasonicPcmBuilder.generateActiveChirpWithEcho(
                distanceCm = targetCm,
                secondaryBounceLag = 6,
                echoAmplitude = 0.20f
            )
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(
                recordedPcm = pcm,
                template = template,
                includeEchoRanging = true
            )
            assertTrue("Expected echo lock at $targetCm cm (snr=${m.echoSnrDb})", m.hasEchoLock)
            assertNotNull(m.distanceCm)
            assertEquals("Echo range accuracy within +-3 cm at $targetCm cm", targetCm, m.distanceCm!!, 3.0f)
            assertTrue("CA-CFAR SNR must be >= 13.0 dB", m.echoSnrDb >= UltrasonicEchoDsp.DEFAULT_MIN_SNR_DB)
            assertEquals(UltrasonicEchoDsp.ECHOGRAM_BIN_COUNT, m.echogramBins.size)
        }
    }

    @Test
    fun e2e_t1_f17_02_caCfarRejects200PureConferenceRoomNoiseSweepsUnder1PercentFalseLockRate() {
        val template = UltrasonicEchoDsp.createChirpTemplate()
        var pureNoiseFalseLocks = 0
        for (i in 0 until 200) {
            val noise = SyntheticUltrasonicPcmBuilder.generateWhitePlusPinkNoise(seed = 10_000L + i)
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(noise, template = template, includeEchoRanging = true)
            if (m.hasEchoLock) pureNoiseFalseLocks++
        }
        assertTrue(
            "CFAR false-lock rate on 200 pure conference-room noise sweeps must be < 1% (<= 1/200, got $pureNoiseFalseLocks)",
            pureNoiseFalseLocks <= 1
        )

        var noEchoFalseLocks = 0
        for (i in 0 until 20) {
            val noEcho = SyntheticUltrasonicPcmBuilder.generateActiveChirpNoEcho(seed = 20_000L + i)
            val m = UltrasonicEchoDsp.analyzeEchoBuffer(noEcho, template = template, includeEchoRanging = true)
            if (m.hasEchoLock) noEchoFalseLocks++
        }
        assertEquals("Direct coupling with no target echo must yield 0 false locks", 0, noEchoFalseLocks)
    }

    @Test
    fun e2e_t1_f17_03_activeChirpGoertzelIsolationPreventsSelfPollutionWhilePassiveDetects19600HzBeacon() {
        val template = UltrasonicEchoDsp.createChirpTemplate()

        val activeChirpOnly = SyntheticUltrasonicPcmBuilder.generateActiveChirpNoEcho(noiseScale = 0.005)
        val activeRes = UltrasonicEchoDsp.analyzeEchoBuffer(activeChirpOnly, template = template, includeEchoRanging = true)
        assertTrue(
            "Active chirp TX burst must never self-pollute isolated passive Goertzel band (was ${activeRes.ultrasonicBandEnergyDb} dBFS)",
            activeRes.ultrasonicBandEnergyDb < -35f
        )

        val cwBeacon = SyntheticUltrasonicPcmBuilder.generateCwUltrasonicBeacon(frequencyHz = 19_600.0, amplitude = 0.25)
        val passiveRes = UltrasonicEchoDsp.analyzeEchoBuffer(cwBeacon, template = template, includeEchoRanging = false)
        assertFalse(passiveRes.hasEchoLock)
        assertNull(passiveRes.distanceCm)
        assertTrue(
            "Passive Goertzel must detect 19.6 kHz CW beacon > -20 dBFS (was ${passiveRes.ultrasonicBandEnergyDb})",
            passiveRes.ultrasonicBandEnergyDb > -20f
        )
    }

    @Test
    fun e2e_t1_f17_04_passiveListenModeNeverOpensAudioTrackAndExecutesZeroTxWrites() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantPermissions(app, Manifest.permission.RECORD_AUDIO)

        val cwFrame = SyntheticUltrasonicPcmBuilder.generateCwUltrasonicBeacon(
            frequencyHz = 19_600.0,
            length = UltrasonicSonarManager.PASSIVE_CAPTURE_SAMPLES
        )
        val backend = SyntheticUltrasonicPcmBuilder.FakeSonarAudioBackend(
            framesToDeliver = listOf(cwFrame, cwFrame),
            repeatIndefinitely = false
        )
        val manager = ProximityLightSensorManager(
            context = app,
            clock = FakeMonotonicClock(),
            dispatchers = TestDispatcherProvider(testScheduler),
            audioBackend = backend,
            externalScope = backgroundScope
        )

        manager.setMode(UltrasonicSonarMode.PASSIVE_LISTEN)
        runCurrent()

        assertEquals(1, backend.totalInputsOpened.get())
        assertEquals("PASSIVE_LISTEN must NEVER open AudioTrack", 0, backend.totalOutputsOpened.get())
        assertEquals("PASSIVE_LISTEN must execute strictly 0 TX writes", 0, backend.totalOutputWrites.get())
        assertTrue(manager.proximityState.value.ultrasonicBandEnergyDb > -20f)
        assertEquals("AudioRecord must release cleanly on completion", 0, backend.activeInputs.get())

        manager.release()
    }

    @Test
    fun e2e_t1_f17_05_slowEmaAdaptiveLuxRejects500To80ShadowAndStandbySeparatesBinaryProximity() {
        val engine = ProximityFluctuationEngine(hasProximitySensor = true, hasLightSensor = true, proximityMaxRangeCm = 5.0f)

        // 1. Walk smoothly from lit room (500 lux) into shadow (80 lux) -> 0 false alarms
        var tMs = 1_000L
        for (step in 0..20) {
            val lux = 500f - (420f * step / 20f)
            val res = engine.onLightSample(lux, tMs)
            assertFalse("Monotonic 500->80 lux shadow must not trigger false alarm at step $step", res.state.isAnomalyDetected)
            tMs += 150L
        }

        // 2. Binary wall touches in STANDBY must NEVER fabricate ULTRASONIC_DISTANCE_JITTER
        repeat(3) {
            val nearRes = engine.onProximitySample(0f, tMs)
            tMs += 200L
            val farRes = engine.onProximitySample(5f, tMs)
            tMs += 200L
            assertFalse(nearRes.state.isAnomalyDetected)
            assertFalse(farRes.state.isAnomalyDetected)
            assertTrue(nearRes.state.signature != ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER)
            assertTrue(farRes.state.signature != ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER)
        }

        // 3. Rapid oscillatory pinhole aperture flicker paired with near proximity -> OPTICAL_CAVITY_DROP
        engine.onProximitySample(0f, tMs)
        var detectedAperture = false
        val flickerLux = listOf(260f, 22f, 255f, 18f, 250f, 15f, 248f, 18f)
        for (lux in flickerLux) {
            tMs += 120L
            val res = engine.onLightSample(lux, tMs)
            if (res.state.isAnomalyDetected && res.state.signature == ProximityAnomalySignature.OPTICAL_CAVITY_DROP) {
                detectedAperture = true
            }
        }
        assertTrue("Oscillatory pinhole aperture flicker + near proximity must classify OPTICAL_CAVITY_DROP", detectedAperture)
    }

    @Test
    fun e2e_t1_f17_06_headsetAndMutedVolumeRaiseRoutingWarningStrictlyInActiveChirp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sonarMgr = UltrasonicSonarManager(app)

        E2eHardwareShadows.setMediaVolume(app, 8)
        E2eHardwareShadows.setWiredHeadsetConnected(app, true)
        assertNotNull(sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))
        assertNull(sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.PASSIVE_LISTEN))
        assertNull(sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.STANDBY))

        E2eHardwareShadows.setWiredHeadsetConnected(app, false)
        assertNull("Warning must clear once headset disconnects", sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))

        E2eHardwareShadows.setMediaVolume(app, 0)
        assertNotNull("Muted media stream must warn in ACTIVE_CHIRP", sonarMgr.evaluateAudioRoutingWarning(UltrasonicSonarMode.ACTIVE_CHIRP))
    }

    @Test
    fun e2e_t1_f17_07_lifecycleOnStopImmediatelyReleasesAllSonarAudioAndWirelessHardware() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)
        E2eHardwareShadows.setWiredHeadsetConnected(app, false)
        E2eHardwareShadows.setMediaVolume(app, 8)

        val echoFrame = SyntheticUltrasonicPcmBuilder.generateActiveChirpWithEcho(distanceCm = 32f)
        val backend = SyntheticUltrasonicPcmBuilder.FakeSonarAudioBackend(listOf(echoFrame), repeatIndefinitely = true)
        val clock = FakeMonotonicClock()
        val dispatchers = TestDispatcherProvider(testScheduler)

        val mag = MagnetometerSensorManager(app, clock = clock)
        val rf = WirelessSpectrumScanner(app, clock = clock, dispatchers = dispatchers, externalScope = backgroundScope)
        val sonar = ProximityLightSensorManager(app, clock = clock, dispatchers = dispatchers, audioBackend = backend, externalScope = backgroundScope)
        val coord = CameraScoutLifecycleSensorCoordinator(mag, rf, sonar)

        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.lifecycle.addObserver(coord)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        coord.setActiveSensorSurface(true)

        rf.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertTrue(rf.isScanning.value)

        val verifiedMidStream = CompletableDeferred<Unit>()
        val watcher = launch {
            val locked = sonar.proximityState.first { it.hasUltrasonicEchoLock }
            assertEquals(1, backend.activeInputs.get())
            assertEquals(1, backend.activeOutputs.get())
            assertEquals(32.0f, locked.ultrasonicDistanceCm!!, 3.0f)

            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            verifiedMidStream.complete(Unit)
        }

        sonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
        runCurrent()
        verifiedMidStream.await()
        watcher.join()
        advanceUntilIdle()

        assertFalse("RF sweep must halt on ON_STOP", rf.isScanning.value)
        assertEquals(UltrasonicSonarMode.STANDBY, sonar.sonarMode.value)
        assertEquals("0 AudioRecord instances may remain active after ON_STOP", 0, backend.activeInputs.get())
        assertEquals("0 AudioTrack instances may remain active after ON_STOP", 0, backend.activeOutputs.get())

        coord.releaseAll()
    }
}
