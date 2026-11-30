package com.example.data.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.UltrasonicSonarMode
import com.example.util.ProximityFluctuationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware coordinator for CameraScout's Proximity & Ultrasonic Detection Module.
 *
 * Streams live readings from `Sensor.TYPE_PROXIMITY` and `Sensor.TYPE_LIGHT` (zero permissions)
 * alongside optional active/passive ultrasonic sonar via [UltrasonicSonarManager], delegating
 * all distance fluctuation and cross-modal signature analytics to [ProximityFluctuationEngine].
 */
class ProximityLightSensorManager(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val proximitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val lightSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

    val hasProximitySensor: Boolean = proximitySensor != null
    val hasLightSensor: Boolean = lightSensor != null
    val proximityMaxRangeCm: Float = (proximitySensor?.maximumRange ?: 5.0f).coerceAtLeast(1.0f)

    private val sonarManager = UltrasonicSonarManager(context.applicationContext)
    private val engine = ProximityFluctuationEngine(
        hasProximitySensor = hasProximitySensor,
        hasLightSensor = hasLightSensor,
        proximityMaxRangeCm = proximityMaxRangeCm
    )

    private val _detectionState = MutableStateFlow(engine.currentState())
    val detectionState: StateFlow<ProximityDetectionState> = _detectionState.asStateFlow()

    private val _anomalyEvents = MutableStateFlow<List<ProximityAnomalyEvent>>(emptyList())
    val anomalyEvents: StateFlow<List<ProximityAnomalyEvent>> = _anomalyEvents.asStateFlow()

    private var onAlertRequested: ((intensityRatio: Float) -> Unit)? = null
    private var isHardwareListening: Boolean = false

    fun setAlertCallback(callback: ((intensityRatio: Float) -> Unit)?) {
        onAlertRequested = callback
    }

    fun startHardwareSensors() {
        if (isHardwareListening) return
        proximitySensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        lightSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        isHardwareListening = true
    }

    fun stopHardwareSensors() {
        if (!isHardwareListening) return
        sensorManager.unregisterListener(this)
        isHardwareListening = false
    }

    fun setSonarMode(scope: CoroutineScope, mode: UltrasonicSonarMode) {
        sonarManager.start(scope, mode) { measurement, activeMode, isRunning, statusMsg ->
            val result = engine.onUltrasonicSample(
                measurement = measurement,
                mode = activeMode,
                isRunning = isRunning,
                statusMessage = statusMsg,
                nowMs = System.currentTimeMillis()
            )
            publishResult(result)
        }
    }

    fun stopSonar() {
        sonarManager.stop { measurement, activeMode, isRunning, statusMsg ->
            val result = engine.onUltrasonicSample(
                measurement = measurement,
                mode = activeMode,
                isRunning = isRunning,
                statusMessage = statusMsg,
                nowMs = System.currentTimeMillis()
            )
            publishResult(result)
        }
    }

    fun updateDeviceStability(stability: Float) {
        engine.onDeviceStabilityUpdated(stability)
    }

    fun setSensitivity(sensitivity: Float) {
        _detectionState.value = engine.setSensitivity(sensitivity, System.currentTimeMillis())
    }

    fun calibrateBaseline() {
        _detectionState.value = engine.calibrateBaseline(System.currentTimeMillis())
    }

    fun clearAnomalyHistory() {
        engine.clearAnomalyHistory()
        _anomalyEvents.value = emptyList()
    }

    fun hasMicrophonePermission(): Boolean = sonarManager.hasMicrophonePermission()

    override fun onSensorChanged(event: SensorEvent) {
        val nowMs = System.currentTimeMillis()
        when (event.sensor.type) {
            Sensor.TYPE_PROXIMITY -> {
                if (event.values.isNotEmpty()) {
                    val result = engine.onProximitySample(
                        distanceCm = event.values[0],
                        nowMs = nowMs
                    )
                    publishResult(result)
                }
            }
            Sensor.TYPE_LIGHT -> {
                if (event.values.isNotEmpty()) {
                    val result = engine.onLightSample(
                        lux = event.values[0],
                        nowMs = nowMs
                    )
                    publishResult(result)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Accuracy changes on light/proximity sensors do not alter calibration scale
    }

    private fun publishResult(result: com.example.util.ProximityEvaluationResult) {
        _detectionState.value = result.state
        if (result.newAnomalyEvent != null) {
            _anomalyEvents.value = engine.currentAnomalyEvents()
        }
        if (result.shouldTriggerAlert) {
            val intensity = (result.state.fluctuationScore / 100f).coerceIn(0.35f, 1.0f)
            onAlertRequested?.invoke(intensity)
        }
    }

    fun release() {
        stopSonar()
        stopHardwareSensors()
        onAlertRequested = null
    }
}
