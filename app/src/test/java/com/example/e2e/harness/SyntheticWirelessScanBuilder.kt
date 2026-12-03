package com.example.e2e.harness

import android.net.wifi.ScanResult
import android.net.wifi.WifiSsid
import android.os.Build
import com.example.data.model.WirelessSignalItem
import org.robolectric.util.ReflectionHelpers

/**
 * Deterministic BLE raw advertisement byte builders (AirTag `0x004C`, Tile `0xFEED`,
 * SmartTag `0xFD5A`, Google FMDN `0xFEAA`, malformed frames) and API 24–36 Wi-Fi `ScanResult`
 * builders for OUI camera vendor and tracker E2E tests.
 */
object SyntheticWirelessScanBuilder {

    fun appleAirTagFindMyAdBytes(): ByteArray = byteArrayOf(
        0x02, 0x01, 0x1A,
        0x1E, 0xFF.toByte(), 0x4C, 0x00, 0x12, 0x19, 0x10,
        0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
        0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10,
        0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18
    )

    fun tileTrackerAdBytes(): ByteArray = byteArrayOf(
        0x03, 0x03, 0xED.toByte(), 0xFE.toByte()
    )

    fun samsungSmartTagAdBytes(): ByteArray = byteArrayOf(
        0x05, 0x16, 0x5A, 0xFD.toByte(), 0x10, 0x01
    )

    fun googleFmdnAdBytes(): ByteArray = byteArrayOf(
        0x06, 0x16, 0xAA.toByte(), 0xFE.toByte(), 0x40, 0x11, 0x22
    )

    fun malformedAdFrames(): List<ByteArray?> = listOf(
        null,
        byteArrayOf(),
        byteArrayOf(0x00),
        byteArrayOf(0xFF.toByte(), 0xFF.toByte()),
        byteArrayOf(0x01, 0xFF.toByte()),
        byteArrayOf(0x02, 0xFF.toByte(), 0x4C),
        byteArrayOf(0x03, 0xFF.toByte(), 0x4C, 0x00),
        byteArrayOf(0x02, 0x16, 0xED.toByte())
    )

    fun buildWifiScanResult(
        ssid: String,
        bssid: String,
        rssiDbm: Int = -48,
        frequencyMhz: Int = 2437,
        useApi33WifiSsidOnly: Boolean = false
    ): ScanResult = ScanResult().apply {
        BSSID = bssid
        @Suppress("DEPRECATION")
        SSID = if (useApi33WifiSsidOnly) "" else ssid
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ssid.isNotEmpty()) {
            ReflectionHelpers.callInstanceMethod<Any>(
                this,
                "setWifiSsid",
                ReflectionHelpers.ClassParameter.from(
                    WifiSsid::class.java,
                    WifiSsid.fromBytes(ssid.toByteArray(Charsets.UTF_8))
                )
            )
        }
        level = rssiDbm
        frequency = frequencyMhz
    }

    fun hikvisionWifiScan(rssiDbm: Int = -46): ScanResult = buildWifiScanResult(
        ssid = "HikCam_Hallway",
        bssid = "C0:56:E3:AA:BB:CC",
        rssiDbm = rssiDbm,
        useApi33WifiSsidOnly = true
    )

    fun benignHome5gWifiScan(rssiDbm: Int = -54): ScanResult = buildWifiScanResult(
        ssid = "Home_5G",
        bssid = "02:AA:BB:CC:DD:EE",
        rssiDbm = rssiDbm,
        frequencyMhz = 5180
    )

    fun airTagSignalItem(rssiDbm: Int = -48): WirelessSignalItem = WirelessSignalItem(
        id = "ble_airtag_01",
        nameOrSsid = "Apple AirTag / Find My Tracker",
        bssidOrMac = "AA:BB:CC:11:22:33",
        rssiDbm = rssiDbm,
        frequencyMhz = 2402,
        protocol = "BLE",
        isHiddenSsid = false,
        threatLevel = if (rssiDbm >= -60) "CRITICAL" else "HIGH",
        vendorHint = "Apple Find My (0x004C)",
        riskReason = "Offline Finding BLE tracker beacon detected"
    )

    fun benignBleSpeakerItem(rssiDbm: Int = -62): WirelessSignalItem = WirelessSignalItem(
        id = "ble_speaker_01",
        nameOrSsid = "BLE_Speaker",
        bssidOrMac = "02:11:22:33:44:55",
        rssiDbm = rssiDbm,
        frequencyMhz = 2402,
        protocol = "BLE",
        isHiddenSsid = false,
        threatLevel = "LOW",
        vendorHint = "Generic Audio",
        riskReason = "Consumer audio peripheral"
    )
}
