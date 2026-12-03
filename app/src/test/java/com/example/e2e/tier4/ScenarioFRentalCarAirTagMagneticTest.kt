package com.example.e2e.tier4

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult as BleScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.MainActivity
import com.example.data.auth.SessionState
import com.example.data.model.DetectionType
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.example.data.sensors.BleTrackerKind
import com.example.data.sensors.BleTrackerParser
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.e2e.harness.TestDispatcherProvider
import com.example.ui.UiTestTags
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * **E2E-T4-06 (Scenario F):** Rental Car AirTag/BLE Tracker & Magnetic Sweep.
 *
 * Exercises F4, F15, F16 end-to-end on API 36: verify manifest declares `BLUETOOTH_SCAN` WITHOUT
 * `neverForLocation` -> run bounded 8 s RF sweep discovering Apple AirTag (`0x004C`, `-48 dBm`) +
 * Hikvision IP camera (`C0:56:E3`, API 33+ `wifiSsid`) concurrently -> stops after `8000 ms` with
 * `0` leaked BroadcastReceivers & `0` active BLE callbacks -> switch to Magnetometer, execute
 * rotation with `35 µT` hard-iron bias (`0` false alarms), sweep over `+52 µT` neodymium tracker ->
 * classifies `FERROMAGNETIC_MOUNT`, fires real Geiger/haptic alerts, and saves honest Room logs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioFRentalCarAirTagMagneticTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        registerShadowSensors = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioF_rentalCarAirTagTrackerAndMagneticSweep() {
        val app = e2eRule.app
        val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID

        // 1. Verify API 36 manifest requests BLUETOOTH_SCAN WITHOUT neverForLocation flag
        val pkgInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val permissions = pkgInfo.requestedPermissions.orEmpty()
        val btScanIndex = permissions.indexOf(Manifest.permission.BLUETOOTH_SCAN)
        assertTrue("Manifest must declare BLUETOOTH_SCAN permission", btScanIndex >= 0)
        val btScanFlags = pkgInfo.requestedPermissionsFlags?.getOrNull(btScanIndex) ?: 0
        assertEquals(
            "BLUETOOTH_SCAN must NEVER set neverForLocation (would suppress AirTag/Tile/SmartTag discovery)",
            0,
            btScanFlags and PackageInfo.REQUESTED_PERMISSION_NEVER_FOR_LOCATION
        )

        // 2. Bounded 8 s RF sweep discovering Apple AirTag (0x004C, -48 dBm) + Hikvision (C0:56:E3, API 33+ wifiSsid)
        var discoveredAirTag: com.example.data.model.WirelessSignalItem? = null
        var discoveredHikvision: com.example.data.model.WirelessSignalItem? = null

        runTest {
            val shadowApp = shadowOf(app)
            val wifiManager = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            shadowOf(wifiManager).setScanResults(listOf(SyntheticWirelessScanBuilder.hikvisionWifiScan(rssiDbm = -46)))

            val btManager = app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val btAdapter = btManager.adapter
            shadowOf(btAdapter).setEnabled(true)
            val bleScanner = btAdapter.bluetoothLeScanner
            assertNotNull("Expected BluetoothLeScanner when adapter is enabled", bleScanner)
            val shadowBleScanner = shadowOf(bleScanner!!)

            val rfClock = FakeMonotonicClock(initialWallTimeMs = 1_735_700_000_000L)
            val rfDispatchers = TestDispatcherProvider(testScheduler)
            val scanner = WirelessSpectrumScanner(
                context = app,
                clock = rfClock,
                dispatchers = rfDispatchers,
                externalScope = backgroundScope
            )

            val initialReceivers = shadowApp.registeredReceivers.size
            scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
            assertTrue("isScanning must be true during 8s bounded sweep", scanner.isScanning.value)
            assertTrue("Wi-Fi receiver must be registered during sweep", shadowApp.registeredReceivers.size > initialReceivers)
            assertTrue("BLE scan callback must be registered during sweep", shadowBleScanner.scanCallbacks.isNotEmpty())

            // Inject real Apple AirTag 0x004C (-48 dBm) BLE advertisement into active ScanCallback
            val airTagBytes = SyntheticWirelessScanBuilder.appleAirTagFindMyAdBytes()
            val parsedAirTag = BleTrackerParser.parseAdvertisementBytes(airTagBytes, rssiDbm = -48)
            assertNotNull(parsedAirTag)
            assertEquals(BleTrackerKind.APPLE_AIRTAG_FINDMY, parsedAirTag!!.trackerKind)
            assertEquals(ThreatLevel.CRITICAL, parsedAirTag.threatLevel)

            val airTagDevice = btAdapter.getRemoteDevice("AA:BB:CC:11:22:33")
            val airTagRecord = ReflectionHelpers.callStaticMethod<ScanRecord>(
                ScanRecord::class.java,
                "parseFromBytes",
                ReflectionHelpers.ClassParameter.from(ByteArray::class.java, airTagBytes)
            )
            @Suppress("DEPRECATION")
            val bleScanResult = BleScanResult(airTagDevice, airTagRecord, -48, 1_000_000L)
            shadowBleScanner.scanCallbacks.forEach { cb ->
                cb.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, bleScanResult)
            }

            // Assert concurrent discovery of BOTH AirTag 0x004C (-48 dBm) AND Hikvision (C0:56:E3, API 33+ wifiSsid)
            val signals = scanner.wirelessSignals.value
            discoveredAirTag = signals.firstOrNull { it.protocol == "BLE Tracker" && it.rssiDbm == -48 }
            discoveredHikvision = signals.firstOrNull { it.bssidOrMac == "C0:56:E3:AA:BB:CC" }

            assertNotNull("Expected Apple AirTag 0x004C (-48 dBm) in concurrent RF sweep: $signals", discoveredAirTag)
            assertTrue(discoveredAirTag!!.vendorHint.contains("0x004C"))
            assertEquals("CRITICAL", discoveredAirTag!!.threatLevel)

            assertNotNull("Expected Hikvision C0:56:E3 IP camera in concurrent RF sweep: $signals", discoveredHikvision)
            assertEquals("HikCam_Hallway", discoveredHikvision!!.nameOrSsid)
            assertTrue(discoveredHikvision!!.vendorHint.contains("Hikvision"))
            assertEquals("CRITICAL", discoveredHikvision!!.threatLevel)

            // Advance past bounded 8,000 ms window -> stopScan() & unregisterReceiver() with 0 leaks
            rfClock.advanceByMs(8_050L)
            advanceTimeBy(8_050L)
            runCurrent()

            assertFalse("isScanning must return false after 8000 ms bounded window", scanner.isScanning.value)
            assertNotNull("lastScanTimestampMs must be stamped when sweep stops", scanner.lastScanTimestampMs.value)
            assertTrue("BluetoothLeScanner.stopScan() must remove all callbacks", shadowBleScanner.scanCallbacks.isEmpty())
            assertEquals(
                "Zero BroadcastReceivers may leak after bounded RF sweep finishes",
                initialReceivers,
                shadowApp.registeredReceivers.size
            )
            scanner.release()
        }

        // 3. Switch to Sensors -> Magnetometer tab and run rotation (including 90 deg turn) with 35 uT hard-iron bias
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).performClick()
        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_MAGNETIC).performClick()
        composeRule.onNodeWithTag(UiTestTags.MAG_LIVE_VALUE).assertIsDisplayed()

        val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)!!
        val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)!!

        e2eRule.alertFeedback.resetCounters()
        val rotationFrames = SyntheticMagneticTrajectoryBuilder.buildFull360RotationWith35UtBias()
        var rotationFalseAlarms = 0
        for (frame in rotationFrames) {
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    rotSensor,
                    floatArrayOf(frame.qx, frame.qy, frame.qz, frame.qw),
                    frame.timestampNs
                )
            )
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    magSensor,
                    floatArrayOf(frame.rawX, frame.rawY, frame.rawZ),
                    frame.timestampNs
                )
            )
            if (e2eRule.magnetometer.telemetry.value.isAnomalyDetected) {
                rotationFalseAlarms++
            }
            e2eRule.clock.advanceByMs(20L)
        }
        assertEquals("90°/360° phone rotation with 35 µT hard-iron bias must yield 0 false alarms", 0, rotationFalseAlarms)
        assertEquals(0, e2eRule.alertFeedback.audioEmitCount)
        assertEquals(0, e2eRule.alertFeedback.hapticEmitCount)

        // 4. Sweep linearly over +52 µT neodymium GPS tracker (~101 µT > 85 µT) -> FERROMAGNETIC_MOUNT + real alert
        val approachFrames = SyntheticMagneticTrajectoryBuilder.buildStationaryDipoleApproach(
            dipolePeakDeltaUt = 52f,
            settleSamples = 20,
            approachSamples = 25,
            startTimestampNs = 15_000_000_000L
        )
        for (frame in approachFrames) {
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    rotSensor,
                    floatArrayOf(frame.qx, frame.qy, frame.qz, frame.qw),
                    frame.timestampNs
                )
            )
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    magSensor,
                    floatArrayOf(frame.rawX, frame.rawY, frame.rawZ),
                    frame.timestampNs
                )
            )
            e2eRule.clock.advanceByMs(20L)
        }

        val magState = e2eRule.magnetometer.telemetry.value
        assertTrue("Neodymium GPS tracker must trigger magnetic anomaly (mag=${magState.magnitudeUt})", magState.isAnomalyDetected)
        assertTrue("Compensated magnetic flux must exceed 85 µT (was ${magState.magnitudeUt})", magState.magnitudeUt > 85f)
        assertEquals(ElectronicSignatureType.FERROMAGNETIC_MOUNT, magState.signatureClass)
        assertTrue("Real audio Geiger alert must fire on magnetic tracker hit", e2eRule.alertFeedback.audioEmitCount >= 1)
        assertTrue("Real haptic alert must fire on magnetic tracker hit", e2eRule.alertFeedback.hapticEmitCount >= 1)

        // 5. Save honest Room logs (Magnetometer via UI button + AirTag & Hikvision RF discoveries)
        composeRule.onNodeWithTag(UiTestTags.MAG_LOG_BTN).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner).isNotEmpty() }
        }

        val airTagItem = discoveredAirTag!!
        val hikItem = discoveredHikvision!!
        runBlocking {
            assertTrue(
                e2eRule.scanLogStore.createLog(
                    guestOwner,
                    ScanLog.create(
                        userId = guestOwner,
                        title = "${airTagItem.protocol}: ${airTagItem.nameOrSsid}",
                        detectionType = DetectionType.RF_WIRELESS,
                        threatLevel = ThreatLevel.fromCode(airTagItem.threatLevel),
                        roomLocation = "Rental Car Wheel Well",
                        sensorSummary = "${airTagItem.vendorHint} • ${airTagItem.rssiDbm} dBm",
                        peakMagnitudeUt = null,
                        signalStrengthDbm = airTagItem.rssiDbm,
                        macOrBssid = airTagItem.bssidOrMac,
                        createdAtEpochMs = e2eRule.clock.wallTimeMs()
                    )
                ).isSuccess
            )
            assertTrue(
                e2eRule.scanLogStore.createLog(
                    guestOwner,
                    ScanLog.create(
                        userId = guestOwner,
                        title = "${hikItem.protocol}: ${hikItem.nameOrSsid}",
                        detectionType = DetectionType.RF_WIRELESS,
                        threatLevel = ThreatLevel.fromCode(hikItem.threatLevel),
                        roomLocation = "Rental Car Cabin",
                        sensorSummary = "${hikItem.vendorHint} • ${hikItem.rssiDbm} dBm",
                        peakMagnitudeUt = null,
                        signalStrengthDbm = hikItem.rssiDbm,
                        macOrBssid = hikItem.bssidOrMac,
                        createdAtEpochMs = e2eRule.clock.wallTimeMs() + 100L
                    )
                ).isSuccess
            )
        }

        val logs = runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner) }
        val magLog = logs.first { it.detectionTypeEnum == DetectionType.MAGNETIC_EMF }
        assertTrue("Magnetic log must persist measured peakMagnitudeUt > 85 µT", (magLog.resolvedPeakMagnitudeUt ?: 0.0) > 85.0)
        assertNull("Magnetic log must NOT fabricate signalStrengthDbm", magLog.resolvedSignalStrengthDbm)
        assertNull("Magnetic log must NOT fabricate macOrBssid", magLog.resolvedMacOrBssid)

        val airTagLog = logs.first { it.resolvedMacOrBssid == "AA:BB:CC:11:22:33" }
        assertEquals(-48, airTagLog.resolvedSignalStrengthDbm)
        assertNull("RF tracker log must NOT fabricate peakMagnitudeUt", airTagLog.resolvedPeakMagnitudeUt)
    }
}
