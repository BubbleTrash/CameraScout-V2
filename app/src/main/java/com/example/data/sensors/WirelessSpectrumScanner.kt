package com.example.data.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult as BleScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.ScanResult as WifiScanResult
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.dispatchers.DispatcherProvider
import com.example.data.model.ThreatLevel
import com.example.data.model.WirelessSignalItem
import com.example.util.uppercaseUs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe, bounded Wi-Fi & BLE RF spectrum scanner and tracker detector implementing
 * [WirelessScannerPort].
 *
 * Guarantees (M3):
 * 1. Bounded timed sweep (`durationMs`, default `8_000L`) keeping `isScanning == true` for the
 *    active window, then unconditionally calling `BluetoothLeScanner.stopScan(...)` and
 *    `Context.unregisterReceiver(...)` (`leakedReceivers == 0`).
 * 2. Registers Wi-Fi `BroadcastReceiver` via `ContextCompat.registerReceiver(..., RECEIVER_EXPORTED)`
 *    so Android 14–16 (API 34–36) never throws `SecurityException`.
 * 3. Uses [ConcurrentHashMap] across BroadcastReceiver, BLE ScanCallback, and coroutine timer threads.
 * 4. Independent API 24–36 Wi-Fi and BLE permission evaluation.
 * 5. Reads API 33+ `ScanResult.wifiSsid` cleanly and exposes honest `wifiThrottled` + `lastScanTimestampMs`.
 * 6. Integrates [BleTrackerParser] (AirTag/FindMy `0x004C`, Tile `0xFEED`, SmartTag `0xFD5A`,
 *    Google FMDN `0xFEAA`) and [OuiVendorDatabase] (Hikvision, Dahua, Espressif, Wyze, etc.).
 */
class WirelessSpectrumScanner(
    context: Context,
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    externalScope: CoroutineScope? = null
) : WirelessScannerPort {

    private val appContext: Context = context.applicationContext
    private val wifiManager: WifiManager? =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val ownsScope = externalScope == null
    private val scope: CoroutineScope = externalScope ?: CoroutineScope(SupervisorJob() + dispatchers.default)

    private val lock = Any()
    private val discoveredSignals = ConcurrentHashMap<String, WirelessSignalItem>()

    private var activeWifiReceiver: BroadcastReceiver? = null
    private var activeBleScanner: BluetoothLeScanner? = null
    private var activeBleCallback: ScanCallback? = null
    private var sweepTimerJob: Job? = null

    private val _wirelessSignals = MutableStateFlow<List<WirelessSignalItem>>(emptyList())
    override val wirelessSignals: StateFlow<List<WirelessSignalItem>> = _wirelessSignals.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _lastScanTimestampMs = MutableStateFlow<Long?>(null)
    override val lastScanTimestampMs: StateFlow<Long?> = _lastScanTimestampMs.asStateFlow()

    private val _wifiThrottled = MutableStateFlow(false)
    override val wifiThrottled: StateFlow<Boolean> = _wifiThrottled.asStateFlow()

    fun hasWifiScanPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (fine) return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            false
        }
    }

    fun hasBleScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasBleConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /**
     * Returns the exact runtime permissions required on the running Android API level (24–36).
     */
    fun requiredPermissionsForCurrentApi(): List<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    @SuppressLint("MissingPermission")
    override fun startBoundedSweep(
        durationMs: Long,
        includeWifi: Boolean,
        includeBle: Boolean
    ) {
        val safeDurationMs = durationMs.coerceIn(500L, MAX_SWEEP_DURATION_MS)
        stopSweep()

        val canWifi = includeWifi && hasWifiScanPermission()
        val canBle = includeBle && hasBleScanPermission()

        if (!canWifi && !canBle) {
            _isScanning.value = false
            return
        }

        discoveredSignals.clear()
        _wirelessSignals.value = emptyList()
        _isScanning.value = true

        synchronized(lock) {
            if (canWifi) {
                startWifiSweepLocked()
            }
            if (canBle) {
                startBleSweepLocked()
            }
            sweepTimerJob = scope.launch {
                delay(safeDurationMs)
                stopSweep()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startWifiSweepLocked() {
        val manager = wifiManager ?: return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val hasExtra = intent?.hasExtra(WifiManager.EXTRA_RESULTS_UPDATED) == true
                val updated = if (hasExtra) {
                    intent?.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, true) ?: true
                } else {
                    true
                }
                if (!updated) {
                    _wifiThrottled.value = true
                } else if (hasExtra) {
                    _wifiThrottled.value = false
                }
                ingestWifiScanResults(manager)
            }
        }

        try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                ContextCompat.RECEIVER_EXPORTED
            )
            activeWifiReceiver = receiver
        } catch (_: Exception) {
            activeWifiReceiver = null
        }

        try {
            @Suppress("DEPRECATION")
            val accepted = manager.startScan()
            if (!accepted) {
                _wifiThrottled.value = true
            }
        } catch (_: Exception) {
            _wifiThrottled.value = true
        }

        // Immediately surface any already-cached scan results while waiting for fresh hardware update
        ingestWifiScanResults(manager)
    }

    @SuppressLint("MissingPermission")
    private fun startBleSweepLocked() {
        val scanner = try {
            bluetoothManager?.adapter?.bluetoothLeScanner
        } catch (_: Exception) {
            null
        } ?: return

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: BleScanResult) {
                ingestBleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<BleScanResult>) {
                results.forEach { ingestBleScanResult(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                // Keep Wi-Fi portion running if active; stopSweep will clean up gracefully
            }
        }

        try {
            scanner.startScan(callback)
            activeBleScanner = scanner
            activeBleCallback = callback
        } catch (_: Exception) {
            activeBleScanner = null
            activeBleCallback = null
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopSweep() {
        val timerToCancel: Job?
        val receiverToUnregister: BroadcastReceiver?
        val scannerToStop: BluetoothLeScanner?
        val callbackToStop: ScanCallback?

        synchronized(lock) {
            timerToCancel = sweepTimerJob
            sweepTimerJob = null
            receiverToUnregister = activeWifiReceiver
            activeWifiReceiver = null
            scannerToStop = activeBleScanner
            activeBleScanner = null
            callbackToStop = activeBleCallback
            activeBleCallback = null
        }

        timerToCancel?.cancel()

        if (receiverToUnregister != null) {
            runCatching { appContext.unregisterReceiver(receiverToUnregister) }
        }
        if (scannerToStop != null && callbackToStop != null) {
            runCatching { scannerToStop.stopScan(callbackToStop) }
        }

        if (_isScanning.value) {
            _lastScanTimestampMs.value = clock.wallTimeMs()
        }
        _isScanning.value = false
    }

    override fun release() {
        stopSweep()
        if (ownsScope) {
            scope.cancel()
        }
    }

    @SuppressLint("MissingPermission")
    private fun ingestWifiScanResults(manager: WifiManager) {
        val results = try {
            manager.scanResults.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        for (scan in results) {
            val item = mapWifiScanResult(scan) ?: continue
            discoveredSignals[item.id] = item
        }
        publishSnapshot()
    }

    @SuppressLint("MissingPermission")
    private fun ingestBleScanResult(result: BleScanResult) {
        val device = result.device ?: return
        val mac = device.address?.trim()?.uppercaseUs()?.takeIf { it.isNotEmpty() } ?: return
        val recordName = runCatching { result.scanRecord?.deviceName }.getOrNull()?.trim()
        val deviceName = if (hasBleConnectPermission()) {
            runCatching { device.name }.getOrNull()?.trim()
        } else {
            null
        }
        val rawName = deviceName?.takeIf { it.isNotBlank() }
            ?: recordName?.takeIf { it.isNotBlank() }
        val rssi = result.rssi

        val trackerMatch = BleTrackerParser.parseScanRecord(
            scanRecord = result.scanRecord,
            rssiDbm = rssi,
            fallbackDeviceName = rawName
        )

        val item = if (trackerMatch != null) {
            WirelessSignalItem(
                id = "BLE:$mac",
                nameOrSsid = rawName ?: trackerMatch.displayName,
                bssidOrMac = mac,
                rssiDbm = rssi,
                frequencyMhz = 2402,
                protocol = "BLE Tracker",
                vendorHint = trackerMatch.vendorHint,
                isHiddenSsid = rawName == null,
                threatLevel = trackerMatch.threatLevel.name,
                riskReason = trackerMatch.riskReason
            )
        } else {
            val isHidden = rawName.isNullOrBlank()
            val displayName = if (isHidden) "Unnamed BLE Transmitter" else rawName!!
            val assessment = classifyWirelessRisk(
                ssidOrName = displayName,
                bssidOrMac = mac,
                rssi = rssi,
                isHidden = isHidden,
                isBle = true
            )
            WirelessSignalItem(
                id = "BLE:$mac",
                nameOrSsid = displayName,
                bssidOrMac = mac,
                rssiDbm = rssi,
                frequencyMhz = 2402,
                protocol = "BLE 5.0",
                vendorHint = assessment.vendorHint,
                isHiddenSsid = isHidden,
                threatLevel = assessment.threatLevel.name,
                riskReason = assessment.riskReason
            )
        }

        discoveredSignals[item.id] = item
        publishSnapshot()
    }

    private fun publishSnapshot() {
        _wirelessSignals.value = discoveredSignals.values
            .sortedWith(
                compareByDescending<WirelessSignalItem> { ThreatLevel.fromCode(it.threatLevel).severityRank }
                    .thenByDescending { it.rssiDbm }
            )
    }

    companion object {
        private const val MAX_SWEEP_DURATION_MS = 15_000L

        private val CAMERA_SSID_PATTERNS = listOf(
            "IPC", "CAM", "V380", "HDWIFI", "YOOSEE", "TENVIS", "HIK", "DAHUA",
            "ESP_", "ESP32", "AI-THINKER", "WIFICAM", "P2P", "MINI", "SPY", "NV_", "XM_",
            "WYZE", "REOLINK", "TAPO", "BLINK", "ARLO", "RING", "FOSCAM", "AMCREST"
        )

        data class RiskAssessment(
            val vendorHint: String,
            val threatLevel: ThreatLevel,
            val riskReason: String
        )

        /**
         * Reads SSID cleanly across API 24–36, preferring API 33+ `ScanResult.wifiSsid` and
         * stripping enclosing double quotes when present.
         */
        fun extractWifiSsid(scan: WifiScanResult): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val wifiSsid = runCatching { scan.wifiSsid }.getOrNull()
                if (wifiSsid != null) {
                    val bytes = runCatching { wifiSsid.bytes }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) {
                        val decoded = bytes.decodeToString().trim().removeSurrounding("\"")
                        if (decoded.isNotEmpty() && decoded != "<unknown ssid>") {
                            return decoded
                        }
                    }
                    val strVal = wifiSsid.toString().trim().removeSurrounding("\"")
                    if (strVal.isNotEmpty() && strVal != "<unknown ssid>") {
                        return strVal
                    }
                }
            }
            @Suppress("DEPRECATION")
            val legacy = scan.SSID?.trim()?.removeSurrounding("\"").orEmpty()
            return if (legacy == "<unknown ssid>") "" else legacy
        }

        fun mapWifiScanResult(scan: WifiScanResult): WirelessSignalItem? {
            val bssid = scan.BSSID?.trim()?.uppercaseUs()?.takeIf { it.isNotEmpty() } ?: return null
            val rawSsid = extractWifiSsid(scan)
            val isHidden = rawSsid.isBlank()
            val displaySsid = if (isHidden) "<Hidden Broadcast SSID>" else rawSsid
            val rssi = scan.level
            val freq = scan.frequency
            val protocol = when {
                freq >= 5925 -> "Wi-Fi 6GHz"
                freq >= 5000 -> "Wi-Fi 5GHz"
                else -> "Wi-Fi 2.4GHz"
            }
            val assessment = classifyWirelessRisk(
                ssidOrName = displaySsid,
                bssidOrMac = bssid,
                rssi = rssi,
                isHidden = isHidden,
                isBle = false
            )
            return WirelessSignalItem(
                id = "WIFI:$bssid",
                nameOrSsid = displaySsid,
                bssidOrMac = bssid,
                rssiDbm = rssi,
                frequencyMhz = freq,
                protocol = protocol,
                vendorHint = assessment.vendorHint,
                isHiddenSsid = isHidden,
                threatLevel = assessment.threatLevel.name,
                riskReason = assessment.riskReason
            )
        }

        fun classifyWirelessRisk(
            ssidOrName: String,
            bssidOrMac: String,
            rssi: Int,
            isHidden: Boolean,
            isBle: Boolean
        ): RiskAssessment {
            val upperSsid = ssidOrName.uppercaseUs()
            val ouiInfo = OuiVendorDatabase.lookup(bssidOrMac)
            val isCameraOui = ouiInfo?.isCameraOrSurveillanceVendor == true
            val isCameraSsidPattern = CAMERA_SSID_PATTERNS.any { upperSsid.contains(it) }

            val vendorHint = ouiInfo?.vendorName ?: when {
                isBle -> "BLE Peripheral Beacon"
                else -> "Standard IEEE 802.11 Transceiver"
            }

            return when {
                (isCameraOui || isCameraSsidPattern) && rssi >= -55 -> RiskAssessment(
                    vendorHint = vendorHint,
                    threatLevel = ThreatLevel.CRITICAL,
                    riskReason = "High-proximity IP camera / surveillance transmitter ($vendorHint, $rssi dBm)"
                )
                isCameraOui || isCameraSsidPattern -> RiskAssessment(
                    vendorHint = vendorHint,
                    threatLevel = ThreatLevel.HIGH,
                    riskReason = if (isCameraOui) {
                        "MAC OUI matches known camera/surveillance vendor ($vendorHint)"
                    } else {
                        "Matches known P2P / IP camera SSID signature"
                    }
                )
                isHidden && rssi >= -48 -> RiskAssessment(
                    vendorHint = vendorHint,
                    threatLevel = ThreatLevel.HIGH,
                    riskReason = "Unusually strong cloaked transmitter inside room ($rssi dBm)"
                )
                isHidden -> RiskAssessment(
                    vendorHint = vendorHint,
                    threatLevel = ThreatLevel.MEDIUM,
                    riskReason = "Cloaked / unnamed wireless transmitter detected nearby"
                )
                rssi >= -40 -> RiskAssessment(
                    vendorHint = vendorHint,
                    threatLevel = ThreatLevel.MEDIUM,
                    riskReason = "Very close RF signal source (< 1.5m estimated range)"
                )
                else -> RiskAssessment(
                    vendorHint = vendorHint,
                    threatLevel = ThreatLevel.LOW,
                    riskReason = "Normal ambient wireless infrastructure"
                )
            }
        }
    }
}
