package com.example.data.sensors

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.WifiSsid
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.core.clock.FakeMonotonicClock
import com.example.core.dispatchers.TestDispatcherProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WirelessSpectrumScannerTest {

    @Test
    fun boundedSweepDiscoversHikvisionWifiWithApi33SsidAndUnregistersReceiverAfterDuration() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        shadowApp.grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )

        val wifiManager = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val shadowWifi = shadowOf(wifiManager)
        val hikScan = ScanResult().apply {
            BSSID = "C0:56:E3:AA:BB:CC"
            @Suppress("DEPRECATION")
            SSID = ""
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(
                    this,
                    "setWifiSsid",
                    org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                        WifiSsid::class.java,
                        WifiSsid.fromBytes("HikCam_Hallway".toByteArray(Charsets.UTF_8))
                    )
                )
            }
            level = -46
            frequency = 2437
        }
        shadowWifi.setScanResults(listOf(hikScan))

        val clock = FakeMonotonicClock(currentWallTimeMs = 1_700_000_000_000L)
        val dispatchers = TestDispatcherProvider(testScheduler)
        val scanner = WirelessSpectrumScanner(
            context = app,
            clock = clock,
            dispatchers = dispatchers,
            externalScope = backgroundScope
        )

        val initialReceivers = shadowApp.registeredReceivers.size

        scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertTrue("isScanning must be true during active bounded sweep window", scanner.isScanning.value)
        assertTrue(
            "Expected Wi-Fi receiver registered during sweep",
            shadowApp.registeredReceivers.size > initialReceivers
        )

        // Verify Hikvision IP camera discovered with API 33+ wifiSsid and CRITICAL threat
        val discovered = scanner.wirelessSignals.value
        assertEquals(1, discovered.size)
        val item = discovered.first()
        assertEquals("HikCam_Hallway", item.nameOrSsid)
        assertEquals("C0:56:E3:AA:BB:CC", item.bssidOrMac)
        assertTrue(item.vendorHint.contains("Hikvision"))
        assertEquals("CRITICAL", item.threatLevel)

        // Drain ShadowWifiManager's initial startScan() broadcast before injecting explicit throttle broadcasts
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // Simulate throttled Wi-Fi scan broadcast (EXTRA_RESULTS_UPDATED = false)
        app.sendBroadcast(
            Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("wifiThrottled should reflect EXTRA_RESULTS_UPDATED=false", scanner.wifiThrottled.value)

        // Subsequent fresh hardware scan broadcast (EXTRA_RESULTS_UPDATED = true) clears throttle flag
        app.sendBroadcast(
            Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true)
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("wifiThrottled should clear on EXTRA_RESULTS_UPDATED=true", scanner.wifiThrottled.value)

        // Advance past bounded 8,000 ms window -> scanner stops and leaks 0 receivers
        clock.advanceByMs(8_050L)
        advanceTimeBy(8_050L)
        runCurrent()

        assertFalse("isScanning must return to false after 8s bounded window", scanner.isScanning.value)
        assertNotNull("lastScanTimestampMs must be recorded after sweep", scanner.lastScanTimestampMs.value)
        assertEquals(
            "Zero BroadcastReceivers may remain registered after bounded sweep finishes",
            initialReceivers,
            shadowApp.registeredReceivers.size
        )

        scanner.release()
    }

    @Test
    fun deniedPermissionsDoNotCrashAndKeepScannerIdle() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        shadowApp.denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )

        val scanner = WirelessSpectrumScanner(
            context = app,
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        val initialReceivers = shadowApp.registeredReceivers.size

        assertFalse(scanner.hasWifiScanPermission())
        assertFalse(scanner.hasBleScanPermission())

        scanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertFalse(scanner.isScanning.value)
        assertEquals(initialReceivers, shadowApp.registeredReceivers.size)

        scanner.release()
    }

    @Test
    @Config(sdk = [24])
    fun api24RequiresLocationOnlyForBleAndWifiWithoutAndroid12BluetoothScan() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowApp = shadowOf(app)
        shadowApp.grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val scanner = WirelessSpectrumScanner(
            context = app,
            dispatchers = TestDispatcherProvider(testScheduler),
            externalScope = backgroundScope
        )
        assertTrue(scanner.hasWifiScanPermission())
        assertTrue(scanner.hasBleScanPermission())
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), scanner.requiredPermissionsForCurrentApi())
        scanner.release()
    }
}
