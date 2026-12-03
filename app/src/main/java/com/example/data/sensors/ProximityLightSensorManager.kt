package com.example.data.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.dispatchers.DispatcherProvider
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.UltrasonicSonarMode
import com.example.util.ProximityEvaluationResult
import com.example.util.ProximityFluctuationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware coordinator for CameraScout's Proximity & Ultrasonic Detection Module implementing
 * [AcousticSonarPort].
 *
 * Streams live readings from `Sensor.TYPE_PROXIMITY` and `Sensor.TYPE_LIGHT` (zero permissions)
 * alongside full-duplex active/passive ultrasonic sonar via [UltrasonicSonarManager], delegating
 * all distance fluctuation, slow-EMA adaptive lux, and modality-isolated analytics to
 * [ProximityFluctuationEngine].
 */
class ProximityLightSensorManager(
    context: Context,
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    audioBackend: SonarAudioBackend = AndroidSonarAudioBackend,
    externalScope: CoroutineScope? = null
) : SensorEventListener, AcousticSonarPort {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val proximitySensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val lightSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

    val hasProximitySensor: Boolean = proximitySensor != null
    val hasLightSensor: Boolean = lightSensor != null
    val proximityMaxRangeCm: Float = (proximitySensor?.maximumRange ?: 5.0f).coerceAtLeast(1.0f)

    private val ownsScope = externalScope == null
    private val internalScope: CoroutineScope =
        externalScope ?: CoroutineScope(SupervisorJob() + dispatchers.default)

    val sonarManager = UltrasonicSonarManager(
        context = appContext,
        audioBackend = audioBackend,
        dispatchers = dispatchers
    )
    private val engine = ProximityFluctuationEngine(
        hasProximitySensor = hasProximitySensor,
        hasLightSensor = hasLightSensor,
        proximityMaxRangeCm = proximityMaxRangeCm
    )

    private val _detectionState = MutableStateFlow(engine.currentState())
    val detectionState: StateFlow<ProximityDetectionState> = _detectionState.asStateFlow()
    override val proximityState: StateFlow<ProximityDetectionState> = detectionState

    private val _anomalyEvents = MutableStateFlow<List<ProximityAnomalyEvent>>(emptyList())
    override val anomalyEvents: StateFlow<List<ProximityAnomalyEvent>> = _anomalyEvents.asStateFlow()

    private val _sonarMode = MutableStateFlow(UltrasonicSonarMode.STANDBY)
    override val sonarMode: StateFlow<UltrasonicSonarMode> = _sonarMode.asStateFlow()

    private val _routingWarning = MutableStateFlow<String?>(null)
    override val routingWarning: StateFlow<String?> = _routingWarning.asStateFlow()

    @Volatile
    private var onAlertRequested: ((intensityRatio: Float) -> Unit)? = null

    @Volatile
    private var isHardwareListening: Boolean = false

    fun setAlertCallback(callback: ((intensityRatio: Float) -> Unit)?) {
        onAlertRequested = callback
    }

    fun startHardwareSensors() {
        if (isHardwareListening) return
        proximitySensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        lightSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        isHardwareListening = true
    }

    fun stopHardwareSensors() {
        if (!isHardwareListening) return
        sensorManager.unregisterListener(this)
        isHardwareListening = false
    }

    override fun setMode(mode: UltrasonicSonarMode) {
        setSonarMode(internalScope, mode)
    }

    fun setSonarMode(scope: CoroutineScope, mode: UltrasonicSonarMode) {
        sonarManager.start(
            scope = scope,
            mode = mode,
            onRoutingWarning = { warning -> _routingWarning.value = warning }
        ) { measurement, activeMode, isRunning, statusMsg ->
            _sonarMode.value = activeMode
            val result = engine.onUltrasonicSample(
                measurement = measurement,
                mode = activeMode,
                isRunning = isRunning,
                statusMessage = statusMsg,
                nowMs = clock.wallTimeMs()
            )
            publishResult(result)
        }
    }

    fun stopSonar() {
        sonarManager.stop(
            notifyCallback = { measurement, activeMode, isRunning, statusMsg ->
                _sonarMode.value = activeMode
                val result = engine.onUltrasonicSample(
                    measurement = measurement,
                    mode = activeMode,
                    isRunning = isRunning,
                    statusMessage = statusMsg,
                    nowMs = clock.wallTimeMs()
                )
                publishResult(result)
            },
            onRoutingWarning = { warning -> _routingWarning.value = warning }
        )
    }

    fun refreshRoutingWarning(): String? {
        val warning = sonarManager.evaluateAudioRoutingWarning(_sonarMode.value)
        _routingWarning.value = warning
        return warning
    }

    fun updateDeviceStability(stability: Float) {
        engine.onDeviceStabilityUpdated(stability)
    }

    override fun setSensitivity(value: Float) {
        _detectionState.value = engine.setSensitivity(value, clock.wallTimeMs())
    }

    override fun zeroBaseline() {
        calibrateBaseline()
    }

    fun calibrateBaseline() {
        _detectionState.value = engine.calibrateBaseline(clock.wallTimeMs())
    }

    override fun clearHistory() {
        clearAnomalyHistory()
    }

    fun clearAnomalyHistory() {
        engine.clearAnomalyHistory()
        _anomalyEvents.value = emptyList()
    }

    fun hasMicrophonePermission(): Boolean = sonarManager.hasMicrophonePermission()

    override fun onPauseOrStop() {
        stopSonar()
        stopHardwareSensors()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val nowMs = clock.wallTimeMs()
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

    private fun publishResult(result: ProximityEvaluationResult) {
        _detectionState.value = result.state
        if (result.newAnomalyEvent != null) {
            _anomalyEvents.value = engine.currentAnomalyEvents()
        }
        if (result.shouldTriggerAlert) {
            val intensity = (result.state.fluctuationScore / 100f).coerceIn(0.35f, 1.0f)
            onAlertRequested?.invoke(intensity)
        }
    }

    override fun release() {
        stopSonar()
        stopHardwareSensors()
        onAlertRequested = null
        if (ownsScope) {
            internalScope.cancel()
        }
    }
}
