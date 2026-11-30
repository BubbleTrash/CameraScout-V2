package com.example.data.sensors

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.wifi.WifiManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.data.model.SensorSnapshot
import com.example.data.model.WirelessSignalItem
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.math.abs
import kotlin.math.sqrt

class DeviceTelemetryManager(private val context: Context) {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    val magnetometerSensorManager = MagnetometerSensorManager(context)
    val proximityLightSensorManager = ProximityLightSensorManager(context)

    private val magnetometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val uncalMagnetometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val lightSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

    val magneticAnomalyEvents = magnetometerSensorManager.anomalyEvents
    val proximityDetectionState = proximityLightSensorManager.detectionState
    val proximityAnomalyEvents = proximityLightSensorManager.anomalyEvents

    private val _wirelessSignals = MutableStateFlow<List<WirelessSignalItem>>(emptyList())
    val wirelessSignals: StateFlow<List<WirelessSignalItem>> = _wirelessSignals.asStateFlow()

    private val _isScanningNetworks = MutableStateFlow(false)
    val isScanningNetworks: StateFlow<Boolean> = _isScanningNetworks.asStateFlow()

    private var toneGenerator: ToneGenerator? = null

    fun calibrateBaseline(currentUt: Float) {
        magnetometerSensorManager.calibrateBaseline(currentUt)
    }

    fun resetPeakHold() {
        magnetometerSensorManager.resetPeakHold()
    }

    fun clearMagneticAnomalyHistory() {
        magnetometerSensorManager.clearAnomalyHistory()
    }

    fun setMagneticAlertThreshold(thresholdUt: Float) {
        magnetometerSensorManager.setAnomalyThreshold(thresholdUt)
    }

    fun observeSensorTelemetry(): Flow<SensorSnapshot> = callbackFlow {
        var rawX = 18.2f
        var rawY = -24.5f
        var rawZ = 31.8f
        var uncalBias = 3.4f
        var lux = 140f
        var stability = 98f

        val hasMag = magnetometerSensorManager.hasHardwareMagnetometer
        val hasLight = lightSensor != null

        fun buildSnapshot(magState: MagnetometerTelemetryState): SensorSnapshot {
            return SensorSnapshot(
                magneticX = magState.filteredX,
                magneticY = magState.filteredY,
                magneticZ = magState.filteredZ,
                rawMagneticX = magState.rawX,
                rawMagneticY = magState.rawY,
                rawMagneticZ = magState.rawZ,
                magnitudeUt = magState.magnitudeUt,
                baselineUt = magState.baselineUt,
                deltaUt = magState.deltaUt,
                vectorDisplacementUt = magState.vectorDisplacementUt,
                peakMagnitudeUt = magState.peakMagnitudeUt,
                gradientUtPerSec = magState.gradientUtPerSec,
                acRippleRmsUt = magState.acRippleRmsUt,
                dominantAxis = magState.dominantAxis,
                estimatedDistanceCm = magState.estimatedDistanceCm,
                signatureType = magState.signatureType,
                sensorAccuracyLabel = magState.sensorAccuracyLabel,
                uncalibratedBiasMagnitude = magState.uncalibratedBiasUt,
                ambientLux = lux,
                deviceStability = stability,
                hasHardwareMagnetometer = hasMag,
                hasLightSensor = hasLight
            )
        }

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_MAGNETIC_FIELD -> {
                        rawX = event.values[0]
                        rawY = event.values[1]
                        rawZ = event.values[2]
                        magnetometerSensorManager.onSensorChanged(event)
                    }
                    Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> {
                        if (event.values.size >= 6) {
                            val bx = event.values[3]
                            val by = event.values[4]
                            val bz = event.values[5]
                            uncalBias = sqrt(bx * bx + by * by + bz * bz)
                        }
                        magnetometerSensorManager.onSensorChanged(event)
                    }
                    Sensor.TYPE_LIGHT -> {
                        lux = event.values[0]
                    }
                    Sensor.TYPE_ACCELEROMETER -> {
                        val ax = event.values[0]
                        val ay = event.values[1]
                        val az = event.values[2]
                        val totalG = sqrt(ax * ax + ay * ay + az * az)
                        val motionDelta = abs(totalG - SensorManager.GRAVITY_EARTH)
                        stability = (100f - (motionDelta * 12f)).coerceIn(10f, 100f)
                        proximityLightSensorManager.updateDeviceStability(stability)
                    }
                }

                val magState = magnetometerSensorManager.telemetryState.value
                trySend(buildSnapshot(magState))
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
                magnetometerSensorManager.onAccuracyChanged(sensor, accuracy)
                trySend(buildSnapshot(magnetometerSensorManager.telemetryState.value))
            }
        }

        magnetometer?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }
        uncalMagnetometer?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }
        lightSensor?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }
        accelerometer?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }
        proximityLightSensorManager.startHardwareSensors()

        // Emit initial snapshot immediately so UI never blanks even if emulator sensors are idle
        val initMagState = magnetometerSensorManager.processRawSample(
            rawX = rawX,
            rawY = rawY,
            rawZ = rawZ,
            uncalibratedBiasUt = uncalBias
        )
        trySend(buildSnapshot(initMagState))

        awaitClose {
            sensorManager.unregisterListener(listener)
            magnetometerSensorManager.stopTracking()
            proximityLightSensorManager.stopHardwareSensors()
        }
    }

    @SuppressLint("MissingPermission")
    fun startNetworkAndBleSweep(hasLocationAndBlePerm: Boolean) {
        _isScanningNetworks.value = true
        val discovered = mutableMapOf<String, WirelessSignalItem>()

        if (hasLocationAndBlePerm) {
            try {
                // 1. Read cached + fresh Wi-Fi scan results
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, intent: Intent?) {
                        parseWifiResults(discovered)
                        try {
                            context.applicationContext.unregisterReceiver(this)
                        } catch (_: Exception) {}
                    }
                }
                context.applicationContext.registerReceiver(
                    receiver,
                    IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                )
                @Suppress("DEPRECATION")
                wifiManager?.startScan()
                parseWifiResults(discovered)
            } catch (_: Exception) {
                // Fallback if Wi-Fi service restricted
            }

            // 2. Scan BLE advertisements briefly
            try {
                val scanner = bluetoothManager?.adapter?.bluetoothLeScanner
                if (scanner != null) {
                    val bleCallback = object : ScanCallback() {
                        override fun onScanResult(callbackType: Int, result: ScanResult) {
                            val device = result.device ?: return
                            val mac = device.address ?: return
                            val name = try {
                                device.name?.takeIf { it.isNotBlank() } ?: result.scanRecord?.deviceName ?: "Unnamed BLE Transmitter"
                            } catch (_: Exception) {
                                "Unnamed BLE Transmitter"
                            }
                            val rssi = result.rssi
                            val assessment = classifyWirelessRisk(
                                ssidOrName = name,
                                bssidOrMac = mac,
                                rssi = rssi,
                                isHidden = name == "Unnamed BLE Transmitter",
                                isBle = true
                            )
                            discovered[mac] = WirelessSignalItem(
                                id = mac,
                                nameOrSsid = name,
                                bssidOrMac = mac,
                                rssiDbm = rssi,
                                frequencyMhz = 2402,
                                protocol = "BLE 5.0",
                                vendorHint = assessment.first,
                                isHiddenSsid = name == "Unnamed BLE Transmitter",
                                threatLevel = assessment.second,
                                riskReason = assessment.third
                            )
                            _wirelessSignals.value = discovered.values.sortedByDescending { it.rssiDbm }
                        }
                    }
                    scanner.startScan(bleCallback)
                }
            } catch (_: Exception) {}
        }

        _wirelessSignals.value = discovered.values.sortedByDescending { it.rssiDbm }
        _isScanningNetworks.value = false
    }

    @SuppressLint("MissingPermission")
    private fun parseWifiResults(discovered: MutableMap<String, WirelessSignalItem>) {
        val results = try {
            wifiManager?.scanResults.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        for (scan in results) {
            val bssid = scan.BSSID ?: continue
            @Suppress("DEPRECATION")
            val rawSsid = scan.SSID ?: ""
            val isHidden = rawSsid.isBlank()
            val displaySsid = if (isHidden) "<Hidden Broadcast SSID>" else rawSsid
            val rssi = scan.level
            val freq = scan.frequency
            val protocol = if (freq >= 5000) "Wi-Fi 5GHz" else "Wi-Fi 2.4GHz"
            val assessment = classifyWirelessRisk(displaySsid, bssid, rssi, isHidden, isBle = false)
            discovered[bssid] = WirelessSignalItem(
                id = bssid,
                nameOrSsid = displaySsid,
                bssidOrMac = bssid.uppercase(),
                rssiDbm = rssi,
                frequencyMhz = freq,
                protocol = protocol,
                vendorHint = assessment.first,
                isHiddenSsid = isHidden,
                threatLevel = assessment.second,
                riskReason = assessment.third
            )
        }
        _wirelessSignals.value = discovered.values.sortedByDescending { it.rssiDbm }
    }

    private fun classifyWirelessRisk(
        ssidOrName: String,
        bssidOrMac: String,
        rssi: Int,
        isHidden: Boolean,
        isBle: Boolean
    ): Triple<String, String, String> {
        val upperSsid = ssidOrName.uppercase()
        val oui = bssidOrMac.uppercase().take(8)

        val isCameraSsidPattern = listOf(
            "IPC", "CAM", "V380", "HDWIFI", "YOOSEE", "TENVIS", "HIK", "DAHUA",
            "ESP_", "AI-THINKER", "WIFICAM", "P2P", "MINI", "SPY", "NV_", "XM_"
        ).any { upperSsid.contains(it) }

        val vendorHint = when {
            oui.startsWith("24:0A:C4") || oui.startsWith("30:AE:A4") || oui.startsWith("A4:CF:12") -> "Espressif IoT / ESP32-CAM"
            oui.startsWith("B0:C5:54") || oui.startsWith("C8:3A:35") -> "Shenzhen IP Camera SoC"
            oui.startsWith("00:12:17") || oui.startsWith("44:19:B6") -> "Embedded RTSP Video Module"
            isBle -> "BLE Peripheral Beacon"
            else -> "Standard IEEE 802.11 Transceiver"
        }

        return when {
            isCameraSsidPattern && rssi > -55 -> Triple(
                vendorHint,
                "CRITICAL",
                "High-proximity ad-hoc camera/IoT stream pattern (${rssi} dBm)"
            )
            isCameraSsidPattern -> Triple(
                vendorHint,
                "HIGH",
                "Matches known P2P / IP camera SSID signature"
            )
            isHidden && rssi > -48 -> Triple(
                vendorHint,
                "HIGH",
                "Unusually strong cloaked transmitter inside room (${rssi} dBm)"
            )
            isHidden -> Triple(
                vendorHint,
                "MEDIUM",
                "Cloaked / unnamed wireless transmitter detected nearby"
            )
            rssi > -40 -> Triple(
                vendorHint,
                "MEDIUM",
                "Very close RF signal source (< 1.5m estimated range)"
            )
            else -> Triple(
                vendorHint,
                "LOW",
                "Normal ambient wireless infrastructure"
            )
        }
    }

    fun triggerAlertFeedback(
        enableAudio: Boolean,
        enableHaptic: Boolean,
        intensityRatio: Float
    ) {
        if (enableHaptic) {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val amp = (intensityRatio * 255).toInt().coerceIn(40, 255)
                    vibrator?.vibrate(VibrationEffect.createOneShot(45L, amp))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(45L)
                }
            } catch (_: Exception) {}
        }

        if (enableAudio) {
            try {
                if (toneGenerator == null) {
                    toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
                }
                val tone = if (intensityRatio > 0.75f) {
                    ToneGenerator.TONE_PROP_BEEP2
                } else {
                    ToneGenerator.TONE_PROP_BEEP
                }
                toneGenerator?.startTone(tone, 35)
            } catch (_: Exception) {}
        }
    }

    fun release() {
        proximityLightSensorManager.release()
        try {
            toneGenerator?.release()
            toneGenerator = null
        } catch (_: Exception) {}
    }
}
