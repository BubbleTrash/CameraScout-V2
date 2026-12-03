package com.example.data.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.dispatchers.DispatcherProvider
import com.example.data.model.SensorSnapshot
import com.example.data.model.WirelessSignalItem
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Unified hardware sensor coordinator wrapping M3's physics-correct [MagnetometerSensorManager],
 * bounded [WirelessSpectrumScanner], and full-duplex [ProximityLightSensorManager].
 *
 * Preserves legacy method signatures for M1–M4 compile compatibility while eliminating all
 * legacy hardware bugs (fake startup magnetic seed, unstopped BLE scans, leaked receivers,
 * and low-rate UI sensor sampling).
 */
class DeviceTelemetryManager(
    private val context: Context,
    clock: MonotonicClock = SystemMonotonicClock,
    dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    sonarAudioBackend: SonarAudioBackend = AndroidSonarAudioBackend
) {
    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    val magnetometerSensorManager = MagnetometerSensorManager(appContext, clock = clock)
    val proximityLightSensorManager = ProximityLightSensorManager(
        context = appContext,
        clock = clock,
        dispatchers = dispatchers,
        audioBackend = sonarAudioBackend
    )
    val wirelessSpectrumScanner = WirelessSpectrumScanner(
        context = appContext,
        clock = clock,
        dispatchers = dispatchers
    )

    val lifecycleCoordinator: LifecycleSensorCoordinator = CameraScoutLifecycleSensorCoordinator(
        magnetometerSource = magnetometerSensorManager,
        wirelessScanner = wirelessSpectrumScanner,
        acousticSonar = proximityLightSensorManager,
        onResumeHardwareSensors = { proximityLightSensorManager.startHardwareSensors() }
    )

    private val magnetometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val uncalMagnetometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
    private val rotationVector: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val lightSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

    val magneticAnomalyEvents = magnetometerSensorManager.anomalyEvents
    val proximityDetectionState = proximityLightSensorManager.detectionState
    val proximityAnomalyEvents = proximityLightSensorManager.anomalyEvents

    val wirelessSignals: StateFlow<List<WirelessSignalItem>> = wirelessSpectrumScanner.wirelessSignals
    val isScanningNetworks: StateFlow<Boolean> = wirelessSpectrumScanner.isScanning
    val lastWirelessScanTimestampMs: StateFlow<Long?> = wirelessSpectrumScanner.lastScanTimestampMs
    val wifiThrottled: StateFlow<Boolean> = wirelessSpectrumScanner.wifiThrottled

    private var toneGenerator: ToneGenerator? = null

    fun calibrateBaseline(currentUt: Float? = null) {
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

    fun setMagnetometerAlertCallback(callback: ((intensityRatio: Float) -> Unit)?) {
        magnetometerSensorManager.setAlertCallback(callback)
    }

    fun observeSensorTelemetry(): Flow<SensorSnapshot> = callbackFlow {
        var lux = 0f
        var stability = 100f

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
                    Sensor.TYPE_MAGNETIC_FIELD,
                    Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED,
                    Sensor.TYPE_ROTATION_VECTOR,
                    Sensor.TYPE_GAME_ROTATION_VECTOR,
                    Sensor.TYPE_GYROSCOPE -> {
                        magnetometerSensorManager.onSensorChanged(event)
                    }
                    Sensor.TYPE_LIGHT -> {
                        if (event.values.isNotEmpty()) {
                            lux = event.values[0]
                        }
                    }
                    Sensor.TYPE_ACCELEROMETER -> {
                        if (event.values.size >= 3) {
                            val ax = event.values[0]
                            val ay = event.values[1]
                            val az = event.values[2]
                            val totalG = sqrt(ax * ax + ay * ay + az * az)
                            val motionDelta = abs(totalG - SensorManager.GRAVITY_EARTH)
                            stability = (100f - (motionDelta * 12f)).coerceIn(10f, 100f)
                            magnetometerSensorManager.updateDeviceStability(stability)
                            proximityLightSensorManager.updateDeviceStability(stability)
                        }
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
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        uncalMagnetometer?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        rotationVector?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        gyroscope?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        lightSensor?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        accelerometer?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        proximityLightSensorManager.startHardwareSensors()

        // Emit honest neutral initial snapshot (zero fabricated startup magnetic reading!)
        trySend(buildSnapshot(magnetometerSensorManager.telemetryState.value))

        awaitClose {
            sensorManager.unregisterListener(listener)
            magnetometerSensorManager.stopTracking()
            proximityLightSensorManager.stopHardwareSensors()
        }
    }

    /**
     * Starts a bounded Wi-Fi & BLE RF sweep (`8_000L` ms default) with guaranteed `stopScan()` and
     * `unregisterReceiver()` cleanup. Legacy boolean parameter is honored alongside independent
     * per-API runtime permission checks inside [WirelessSpectrumScanner].
     */
    fun startNetworkAndBleSweep(hasLocationAndBlePerm: Boolean) {
        if (!hasLocationAndBlePerm) {
            wirelessSpectrumScanner.stopSweep()
            return
        }
        wirelessSpectrumScanner.startBoundedSweep(
            durationMs = WirelessScannerPort.DEFAULT_SWEEP_DURATION_MS,
            includeWifi = true,
            includeBle = true
        )
    }

    fun triggerAlertFeedback(
        enableAudio: Boolean,
        enableHaptic: Boolean,
        intensityRatio: Float
    ) {
        if (enableHaptic) {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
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
        lifecycleCoordinator.releaseAll()
        try {
            toneGenerator?.release()
            toneGenerator = null
        } catch (_: Exception) {}
    }
}
