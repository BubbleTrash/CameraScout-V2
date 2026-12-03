package com.example.util

import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class DetectionWindowRetentionEngineTest {

    private fun sampleDevice(trackId: Int, detectedAtMs: Long = 0L): AiRecognizedDevice =
        AiRecognizedDevice(
            objectName = "Tracked Electronic #$trackId",
            concealmentHost = "Shelf",
            threatLevel = "HIGH",
            confidence = 85,
            explanation = "30 FPS track",
            mitigationStep = "Inspect",
            trackingId = trackId,
            isLiveTracked = true,
            detectedAtUptimeMs = detectedAtMs
        )

    @Test
    fun countdownTicksAccuratelyAndExpiresAtConfiguredWindowDuration() {
        val settings = AiDetectorSettings(
            detectionWindowDurationSec = 6f,
            keepWindowsUntilCleared = false
        )
        val device = sampleDevice(trackId = 1, detectedAtMs = 10_000L)

        // At t = 10,000ms (0ms elapsed) -> 6s remaining
        val atStart = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
            devices = listOf(device),
            settings = settings,
            nowUptimeMs = 10_000L
        )
        assertEquals(1, atStart.size)
        assertEquals(6, atStart.first().remainingWindowSec)

        // At t = 13,200ms (3.2s elapsed, 2.8s remaining) -> ceil(2.8) = 3s remaining
        val midWay = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
            devices = listOf(device),
            settings = settings,
            nowUptimeMs = 13_200L
        )
        assertEquals(1, midWay.size)
        assertEquals(3, midWay.first().remainingWindowSec)

        // At t = 15,999ms (1ms remaining) -> 1s remaining
        val lastMs = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
            devices = listOf(device),
            settings = settings,
            nowUptimeMs = 15_999L
        )
        assertEquals(1, lastMs.size)
        assertEquals(1, lastMs.first().remainingWindowSec)

        // At t = 16,000ms (elapsed == durationMs) -> expired & removed
        val expired = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
            devices = listOf(device),
            settings = settings,
            nowUptimeMs = 16_000L
        )
        assertTrue(expired.isEmpty())
    }

    @Test
    fun stickyModeRetainsWindowsIndefinitelyWithNullCountdownUntilCleared() {
        val engine = DetectionWindowRetentionEngine()
        val stickySettings = AiDetectorSettings(
            detectionWindowDurationSec = 3f,
            keepWindowsUntilCleared = true,
            enableOnDeviceMotionTracking = true
        )

        engine.updateTrackedObjects(listOf(sampleDevice(trackId = 7)), stickySettings, nowUptimeMs = 1_000L)

        // Even 10 minutes later with no new frames, sticky window stays alive
        val retainedLater = engine.updateTrackedObjects(emptyList(), stickySettings, nowUptimeMs = 601_000L)
        assertEquals(1, retainedLater.size)

        val evaluated = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
            devices = retainedLater,
            settings = stickySettings,
            nowUptimeMs = 601_000L
        )
        assertEquals(1, evaluated.size)
        assertNull(evaluated.first().remainingWindowSec)

        // Explicit Clear wipes retained windows immediately
        engine.clear()
        assertTrue(engine.snapshot().isEmpty())
    }

    @Test
    fun enforcesMaxRetainedWindowCapAndMotionTrackingToggle() {
        val engine = DetectionWindowRetentionEngine(maxRetainedTrackedWindows = 6)
        val settings = AiDetectorSettings(
            detectionWindowDurationSec = 10f,
            keepWindowsUntilCleared = false,
            enableOnDeviceMotionTracking = true
        )

        for (i in 1..9) {
            engine.updateTrackedObjects(
                tracked = listOf(sampleDevice(trackId = i)),
                settings = settings,
                nowUptimeMs = 1_000L + i * 100L
            )
        }
        val retained = engine.snapshot()
        assertEquals(6, retained.size)
        // Oldest tracks (1, 2, 3) were evicted; 4..9 remain
        assertEquals(setOf(4, 5, 6, 7, 8, 9), retained.mapNotNull { it.trackingId }.toSet())

        // Disabling motion tracking clears retained tracks immediately
        val disabledOut = engine.updateTrackedObjects(
            tracked = listOf(sampleDevice(trackId = 10)),
            settings = settings.copy(enableOnDeviceMotionTracking = false),
            nowUptimeMs = 2_500L
        )
        assertTrue(disabledOut.isEmpty())
        assertTrue(engine.snapshot().isEmpty())
    }

    @Test
    fun concurrentBackgroundUpdatesAndUiClearsNeverThrow() {
        val engine = DetectionWindowRetentionEngine()
        val settings = AiDetectorSettings(detectionWindowDurationSec = 6f, enableOnDeviceMotionTracking = true)
        val errorRef = AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(2)
        val pool = Executors.newFixedThreadPool(2)

        try {
            pool.execute {
                try {
                    for (i in 1..400) {
                        engine.updateTrackedObjects(
                            tracked = listOf(sampleDevice(trackId = i % 10), sampleDevice(trackId = (i + 1) % 10)),
                            settings = settings,
                            nowUptimeMs = 10_000L + i * 25L
                        )
                    }
                } catch (t: Throwable) {
                    errorRef.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
            pool.execute {
                try {
                    for (i in 1..400) {
                        if (i % 4 == 0) engine.clear() else engine.snapshot()
                    }
                } catch (t: Throwable) {
                    errorRef.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }

            assertTrue("Concurrent stress test timed out", latch.await(10, TimeUnit.SECONDS))
            assertNull("Unexpected concurrency error: ${errorRef.get()}", errorRef.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun hardwareZoomPresetsAdaptToFrontStandardAndTelephotoLenses() {
        val frontFixed = DetectionWindowRetentionEngine.buildHardwareZoomPresets(1.0f)
        assertEquals(listOf(1.0f to "1x"), frontFixed)

        val standard5x = DetectionWindowRetentionEngine.buildHardwareZoomPresets(5.0f)
        assertEquals(listOf("1x", "2x", "3.5x", "5x"), standard5x.map { it.second })

        val telephoto10x = DetectionWindowRetentionEngine.buildHardwareZoomPresets(10.0f)
        assertEquals(listOf("1x", "2x", "5x", "10x"), telephoto10x.map { it.second })

        val clampedExtreme = DetectionWindowRetentionEngine.buildHardwareZoomPresets(30.0f)
        assertEquals(10.0f, clampedExtreme.last().first, 0.01f)
    }

    @Test
    fun hardwareZoomPresetsRemainLocaleSafeUnderCommaDecimalLocales() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val standard5x = DetectionWindowRetentionEngine.buildHardwareZoomPresets(5.0f)
            assertEquals(listOf("1x", "2x", "3.5x", "5x"), standard5x.map { it.second })

            val mid24x = DetectionWindowRetentionEngine.buildHardwareZoomPresets(2.4f)
            assertEquals(listOf("1x", "2.4x"), mid24x.map { it.second })
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun hardwareZoomPresetsNeverCrashOnMidRange2_6To3_0OrNonFiniteInputs() {
        val edgeValues = listOf(2.6f, 2.75f, 2.8f, 2.95f, 2.99f, 3.0f, 3.19f, 3.2f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -4f, 0f)
        for (maxZ in edgeValues) {
            val presets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(maxZ)
            assertTrue("Expected at least 1 preset for $maxZ", presets.isNotEmpty())
            assertEquals("First preset must always be 1x for $maxZ", 1.0f, presets.first().first, 0.001f)
            for (i in 1 until presets.size) {
                assertTrue(
                    "Presets for $maxZ must be strictly ascending: $presets",
                    presets[i].first > presets[i - 1].first
                )
            }
        }
        val p28 = DetectionWindowRetentionEngine.buildHardwareZoomPresets(2.8f)
        assertEquals(listOf("1x", "2x", "2.8x"), p28.map { it.second })
    }
}
