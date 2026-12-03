package com.example.util

import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import java.util.Locale
import kotlin.math.ceil

/**
 * Thread-safe, pure-Kotlin retention & countdown engine for on-screen object detection windows.
 * Decouples 30 FPS background CameraX writer calls from main-thread UI Clear/Clock reads using
 * a dedicated internal lock so concurrent frames and user taps never race or throw.
 */
class DetectionWindowRetentionEngine(
    private val maxRetainedTrackedWindows: Int = 6
) {
    private val lock = Any()
    private val retainedTrackedWindows = LinkedHashMap<Int, AiRecognizedDevice>()

    /**
     * Merges a fresh batch of 30 FPS tracked objects into the retained window map, pruning
     * expired entries based on [settings.detectionWindowDurationSec] (unless sticky mode is on)
     * and capping total retained tracks to [maxRetainedTrackedWindows].
     */
    fun updateTrackedObjects(
        tracked: List<AiRecognizedDevice>,
        settings: AiDetectorSettings,
        nowUptimeMs: Long
    ): List<AiRecognizedDevice> = synchronized(lock) {
        if (!settings.enableOnDeviceMotionTracking) {
            retainedTrackedWindows.clear()
            return emptyList()
        }

        val retentionMs = if (settings.keepWindowsUntilCleared) {
            Long.MAX_VALUE
        } else {
            (settings.detectionWindowDurationSec * 1000f).toLong().coerceIn(2_000L, 30_000L)
        }

        for (item in tracked) {
            val id = item.trackingId ?: continue
            retainedTrackedWindows[id] = item.copy(detectedAtUptimeMs = nowUptimeMs)
        }

        if (!settings.keepWindowsUntilCleared) {
            val iter = retainedTrackedWindows.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (nowUptimeMs - entry.value.detectedAtUptimeMs >= retentionMs) {
                    iter.remove()
                }
            }
        }

        while (retainedTrackedWindows.size > maxRetainedTrackedWindows) {
            val oldestKey = retainedTrackedWindows.entries.minByOrNull { it.value.detectedAtUptimeMs }?.key
            if (oldestKey != null) {
                retainedTrackedWindows.remove(oldestKey)
            } else {
                break
            }
        }

        retainedTrackedWindows.values.toList()
    }

    /**
     * Immediately clears all retained 30 FPS tracked detection windows in a thread-safe manner.
     */
    fun clear() = synchronized(lock) {
        retainedTrackedWindows.clear()
    }

    /**
     * Returns an immutable snapshot of currently retained windows for diagnostics/testing.
     */
    fun snapshot(): List<AiRecognizedDevice> = synchronized(lock) {
        retainedTrackedWindows.values.toList()
    }

    companion object {
        /**
         * Filters active detection windows against [settings.detectionWindowDurationSec] and stamps
         * the live integer remaining countdown seconds (`1..30`, or `null` when Sticky ∞ is enabled).
         */
        fun applyWindowExpiryAndCountdown(
            devices: List<AiRecognizedDevice>,
            settings: AiDetectorSettings,
            nowUptimeMs: Long
        ): List<AiRecognizedDevice> {
            val durationMs = (settings.detectionWindowDurationSec * 1000f).toLong().coerceIn(2_000L, 30_000L)
            return devices.mapNotNull { dev ->
                if (settings.keepWindowsUntilCleared) {
                    dev.copy(remainingWindowSec = null)
                } else {
                    val stamped = if (dev.detectedAtUptimeMs > 0L) dev.detectedAtUptimeMs else nowUptimeMs
                    val elapsed = (nowUptimeMs - stamped).coerceAtLeast(0L)
                    if (elapsed >= durationMs) {
                        null
                    } else {
                        val remSec = ceil((durationMs - elapsed) / 1000.0).toInt().coerceAtLeast(1)
                        dev.copy(remainingWindowSec = remSec)
                    }
                }
            }
        }

        /**
         * Generates clean, strictly ascending zoom preset chips tailored to the active camera
         * hardware's actual [maxZoomRatio] without ever throwing on `[2.6f, 3.0f)`, `NaN`, or
         * extreme values.
         */
        fun buildHardwareZoomPresets(maxZoomRatio: Float): List<Pair<Float, String>> {
            val finiteMax = if (maxZoomRatio.isNaN() || maxZoomRatio.isInfinite()) 1.0f else maxZoomRatio
            val maxZ = finiteMax.coerceIn(1.0f, 10.0f)
            if (maxZ < 1.25f) return listOf(1.0f to "1x")
            if (maxZ < 2.6f) {
                val topLabel = formatZoomLabel(maxZ)
                return listOf(1.0f to "1x", maxZ to topLabel)
            }
            if (maxZ < 3.2f) {
                val topLabel = formatZoomLabel(maxZ)
                return listOf(1.0f to "1x", 2.0f to "2x", maxZ to topLabel)
            }
            if (maxZ < 6.0f) {
                val mid = ((maxZ * 0.7f) * 2f).toInt() / 2f
                val upperBound = (maxZ - 0.5f).coerceAtLeast(2.5f)
                val midClamped = mid.coerceIn(2.5f, upperBound)
                val midLabel = formatZoomLabel(midClamped)
                val topLabel = formatZoomLabel(maxZ)
                return listOf(1.0f to "1x", 2.0f to "2x", midClamped to midLabel, maxZ to topLabel)
            }
            val topWhole = maxZ.toInt().toFloat().coerceAtLeast(6.0f)
            return listOf(1.0f to "1x", 2.0f to "2x", 5.0f to "5x", topWhole to "${topWhole.toInt()}x")
        }

        private fun formatZoomLabel(zoom: Float): String {
            return if (zoom % 1f < 0.05f) {
                "${zoom.toInt()}x"
            } else {
                "${String.format(Locale.US, "%.1f", zoom)}x"
            }
        }
    }
}
