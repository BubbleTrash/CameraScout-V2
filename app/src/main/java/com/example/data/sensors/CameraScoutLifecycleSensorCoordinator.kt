package com.example.data.sensors

import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process/Activity lifecycle observer implementing [LifecycleSensorCoordinator].
 *
 * Guarantees zero hardware leaks:
 * - On `ON_STOP`: immediately stops active/passive ultrasonic sonar (`AudioRecord` + `AudioTrack`
 *   released immediately), stops any running bounded Wi-Fi/BLE sweep (`stopScan()` +
 *   `unregisterReceiver()`), and unregisters high-rate magnetometer & proximity/light listeners.
 * - On `ON_START`: resumes passive hardware listeners (`MagnetometerSource` & proximity/light)
 *   only if an active sensor surface is currently visible; never auto-restarts active ultrasonic
 *   chirps or RF sweeps unexpectedly in the background.
 * - On `ON_DESTROY`: tears down all hardware cleanly.
 */
class CameraScoutLifecycleSensorCoordinator(
    private val magnetometerSource: MagnetometerSource,
    private val wirelessScanner: WirelessScannerPort,
    private val acousticSonar: AcousticSonarPort,
    private val onResumeHardwareSensors: (() -> Unit)? = null,
    private val onPauseExtraHardware: (() -> Unit)? = null
) : LifecycleSensorCoordinator {

    private val sensorSurfaceActive = AtomicBoolean(false)
    private val isStarted = AtomicBoolean(false)

    override fun setActiveSensorSurface(active: Boolean) {
        sensorSurfaceActive.set(active)
        if (active && isStarted.get()) {
            magnetometerSource.start()
            onResumeHardwareSensors?.invoke()
        } else if (!active) {
            pauseAllHardware()
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        isStarted.set(true)
        if (sensorSurfaceActive.get()) {
            magnetometerSource.start()
            onResumeHardwareSensors?.invoke()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        isStarted.set(false)
        pauseAllHardware()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        isStarted.set(false)
        pauseAllHardware()
    }

    override fun pauseAllHardware() {
        runCatching { acousticSonar.onPauseOrStop() }
        runCatching { wirelessScanner.stopSweep() }
        runCatching { magnetometerSource.stop() }
        runCatching { onPauseExtraHardware?.invoke() }
    }

    override fun releaseAll() {
        sensorSurfaceActive.set(false)
        isStarted.set(false)
        runCatching { acousticSonar.release() }
        runCatching { wirelessScanner.release() }
        runCatching { magnetometerSource.stop() }
        runCatching { onPauseExtraHardware?.invoke() }
    }
}
