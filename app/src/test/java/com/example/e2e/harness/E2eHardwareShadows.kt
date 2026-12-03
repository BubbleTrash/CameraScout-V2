package com.example.e2e.harness

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import android.media.AudioManager
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import java.util.Locale

/**
 * Robolectric OS & hardware shadow helpers for opaque-box E2E verification without touching
 * private production internals.
 */
object E2eHardwareShadows {

    val ALL_RUNTIME_PERMISSIONS: Array<String> = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT
    )

    fun resetFileProviderCache() {
        runCatching {
            val cacheField = FileProvider::class.java.getDeclaredField("sCache")
            cacheField.isAccessible = true
            (cacheField.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    fun grantAllRuntimePermissions(app: Application) {
        shadowOf(app).grantPermissions(*ALL_RUNTIME_PERMISSIONS)
    }

    fun denyAllRuntimePermissions(app: Application) {
        shadowOf(app).denyPermissions(*ALL_RUNTIME_PERMISSIONS)
    }

    fun grantPermissions(app: Application, vararg permissions: String) {
        shadowOf(app).grantPermissions(*permissions)
    }

    fun denyPermissions(app: Application, vararg permissions: String) {
        shadowOf(app).denyPermissions(*permissions)
    }

    fun registerShadowHardwareSensors(
        context: Context,
        includeMagnetometer: Boolean = true,
        includeRotationVector: Boolean = true,
        includeProximity: Boolean = true,
        includeLight: Boolean = true
    ): Map<Int, Sensor> {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val shadowSm = shadowOf(sensorManager)
        val created = mutableMapOf<Int, Sensor>()
        if (includeMagnetometer) {
            val mag = ShadowSensor.newInstance(Sensor.TYPE_MAGNETIC_FIELD)
            shadowSm.addSensor(mag)
            created[Sensor.TYPE_MAGNETIC_FIELD] = mag
        }
        if (includeRotationVector) {
            val rot = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
            shadowSm.addSensor(rot)
            created[Sensor.TYPE_ROTATION_VECTOR] = rot
        }
        if (includeProximity) {
            val prox = ShadowSensor.newInstance(Sensor.TYPE_PROXIMITY)
            shadowSm.addSensor(prox)
            created[Sensor.TYPE_PROXIMITY] = prox
        }
        if (includeLight) {
            val light = ShadowSensor.newInstance(Sensor.TYPE_LIGHT)
            shadowSm.addSensor(light)
            created[Sensor.TYPE_LIGHT] = light
        }
        return created
    }

    fun buildSensorEvent(sensor: Sensor, values: FloatArray, timestampNs: Long): SensorEvent =
        SensorEventBuilder.newBuilder()
            .setSensor(sensor)
            .setValues(values)
            .setTimestamp(timestampNs)
            .build()

    @Suppress("DEPRECATION")
    fun setWiredHeadsetConnected(context: Context, connected: Boolean) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isWiredHeadsetOn = connected
    }

    fun setMediaVolume(context: Context, volume: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
    }

    fun getWindowBrightness(scenario: ActivityScenario<out Activity>): Float {
        var b = Float.NaN
        scenario.onActivity { act -> b = act.window.attributes.screenBrightness }
        return b
    }

    fun setWindowBrightness(scenario: ActivityScenario<out Activity>, brightness: Float) {
        scenario.onActivity { act ->
            val lp = act.window.attributes
            lp.screenBrightness = brightness
            act.window.attributes = lp
        }
    }

    fun isLightStatusBars(scenario: ActivityScenario<out Activity>): Boolean {
        var light = false
        scenario.onActivity { act ->
            val ctrl = WindowCompat.getInsetsController(act.window, act.window.decorView)
            light = ctrl.isAppearanceLightStatusBars
        }
        return light
    }

    fun captureDecorViewImageBitmap(scenario: ActivityScenario<out Activity>): ImageBitmap {
        lateinit var captured: ImageBitmap
        scenario.onActivity { act ->
            val decor = act.window.decorView
            val width = decor.width.coerceAtLeast(1)
            val height = decor.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            decor.draw(canvas)
            captured = bitmap.asImageBitmap()
        }
        return captured
    }

    fun captureNodeBoundsImageBitmap(
        scenario: ActivityScenario<out Activity>,
        boundsInRoot: androidx.compose.ui.geometry.Rect
    ): ImageBitmap {
        lateinit var captured: ImageBitmap
        scenario.onActivity { act ->
            val decor = act.window.decorView
            val width = decor.width.coerceAtLeast(1)
            val height = decor.height.coerceAtLeast(1)
            val fullBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(fullBitmap)
            decor.draw(canvas)

            val left = boundsInRoot.left.toInt().coerceIn(0, (width - 1).coerceAtLeast(0))
            val top = boundsInRoot.top.toInt().coerceIn(0, (height - 1).coerceAtLeast(0))
            val cropW = (boundsInRoot.width.toInt().coerceAtLeast(1)).coerceAtMost(width - left)
            val cropH = (boundsInRoot.height.toInt().coerceAtLeast(1)).coerceAtMost(height - top)
            captured = Bitmap.createBitmap(fullBitmap, left, top, cropW, cropH).asImageBitmap()
        }
        return captured
    }

    fun dispatchPauseAndResume(scenario: ActivityScenario<out Activity>) {
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    fun dispatchStopAndStart(scenario: ActivityScenario<out Activity>) {
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
    }

    fun getVibrator(context: Context): Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    inline fun <T> withDefaultLocale(localeTag: String, block: () -> T): T {
        val previous = Locale.getDefault()
        return try {
            Locale.setDefault(Locale.forLanguageTag(localeTag))
            block()
        } finally {
            Locale.setDefault(previous)
        }
    }
}
