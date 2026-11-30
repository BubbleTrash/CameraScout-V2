package com.example.util

import com.example.data.model.OpticalAnomalyPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpticalHotspotTrackerTest {

    private fun sampleHotspot(
        x: Float = 0.50f,
        y: Float = 0.50f,
        intensity: Float = 0.90f,
        kind: String = "IR_SIGNAL"
    ) = OpticalAnomalyPoint(
        normalizedX = x,
        normalizedY = y,
        intensity = intensity,
        isSpecularGlint = kind == "CAMERA_GLINT",
        signatureKind = kind,
        label = "Test Spot",
        estimatedRangeMeters = 2.0f
    )

    @Test
    fun requiresAdaptiveConsecutiveFramesBasedOnSensitivityAndSmoothsCoordinates() {
        val tracker = OpticalHotspotTracker()

        // Medium sensitivity (0.50f) requires 3 consecutive frames
        val r1 = tracker.processFrame(listOf(sampleHotspot(x = 0.50f, y = 0.50f)), sensitivity = 0.50f, nowUptimeMs = 1_000L)
        assertTrue(r1.confirmedPoints.isEmpty())

        val r2 = tracker.processFrame(listOf(sampleHotspot(x = 0.52f, y = 0.50f)), sensitivity = 0.50f, nowUptimeMs = 1_040L)
        assertTrue(r2.confirmedPoints.isEmpty())

        val r3 = tracker.processFrame(listOf(sampleHotspot(x = 0.54f, y = 0.50f)), sensitivity = 0.50f, nowUptimeMs = 1_080L)
        assertEquals(1, r3.confirmedPoints.size)
        // EMA smoothing (0.65 / 0.35) keeps X smoothly between 0.50 and 0.54
        val smoothedX = r3.confirmedPoints.first().normalizedX
        assertTrue("Expected smoothed X in (0.50, 0.54), got $smoothedX", smoothedX in 0.505f..0.535f)
    }

    @Test
    fun enforcesAlertCooldownAndClearsImmediatelyAtZeroSensitivity() {
        val tracker = OpticalHotspotTracker()

        // High sensitivity (0.85f) requires 2 consecutive frames; intensity 0.98 triggers alert
        val f1 = tracker.processFrame(listOf(sampleHotspot(intensity = 0.98f)), sensitivity = 0.85f, nowUptimeMs = 10_000L)
        assertFalse(f1.shouldTriggerAlert)

        val f2 = tracker.processFrame(listOf(sampleHotspot(intensity = 0.98f)), sensitivity = 0.85f, nowUptimeMs = 10_050L)
        assertEquals(1, f2.confirmedPoints.size)
        assertTrue(f2.shouldTriggerAlert)

        // Within 3,000ms cooldown -> confirmed track does not re-trigger alert
        tracker.processFrame(listOf(sampleHotspot(intensity = 0.99f)), sensitivity = 0.85f, nowUptimeMs = 11_000L)
        val f3 = tracker.processFrame(listOf(sampleHotspot(intensity = 0.99f)), sensitivity = 0.85f, nowUptimeMs = 11_040L)
        assertEquals(1, f3.confirmedPoints.size)
        assertFalse(f3.shouldTriggerAlert)

        // After 3,000ms cooldown -> confirmed track fires alert again
        tracker.processFrame(listOf(sampleHotspot(intensity = 0.99f)), sensitivity = 0.85f, nowUptimeMs = 13_100L)
        val f4 = tracker.processFrame(listOf(sampleHotspot(intensity = 0.99f)), sensitivity = 0.85f, nowUptimeMs = 13_140L)
        assertEquals(1, f4.confirmedPoints.size)
        assertTrue(f4.shouldTriggerAlert)

        // Sensitivity <= 0.05f immediately clears all tracks
        val cleared = tracker.processFrame(listOf(sampleHotspot(intensity = 0.99f)), sensitivity = 0.04f, nowUptimeMs = 13_180L)
        assertTrue(cleared.confirmedPoints.isEmpty())
        assertFalse(cleared.shouldTriggerAlert)
    }

    @Test
    fun expiresStaleTracksAfter260MsInactivity() {
        val tracker = OpticalHotspotTracker()
        tracker.processFrame(listOf(sampleHotspot()), sensitivity = 0.90f, nowUptimeMs = 5_000L)
        val confirmed = tracker.processFrame(listOf(sampleHotspot()), sensitivity = 0.90f, nowUptimeMs = 5_050L)
        assertEquals(1, confirmed.confirmedPoints.size)

        // 350ms later with no candidates -> expired and removed
        val expired = tracker.processFrame(emptyList(), sensitivity = 0.90f, nowUptimeMs = 5_400L)
        assertTrue(expired.confirmedPoints.isEmpty())
    }
}
