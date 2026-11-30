package com.example.data.sensors

import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ElectronicSignatureType
import com.example.ui.theme.DetectionColorCoding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MagnetometerSensorManagerTest {

    private lateinit var manager: MagnetometerSensorManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        manager = MagnetometerSensorManager(context)
        manager.setSmoothingAlpha(0.95f) // High alpha for deterministic single-step test verification
        manager.setAnomalyThreshold(85f)
    }

    @Test
    fun `initial ambient geomagnetic sample initializes baseline and reports AMBIENT_BASELINE`() {
        val state = manager.processRawSample(
            rawX = 18.0f,
            rawY = -24.0f,
            rawZ = 32.0f,
            uncalibratedBiasUt = 2.0f,
            timestampNanos = 1_000_000_000L
        )

        assertFalse(state.isAnomalyDetected)
        assertEquals(ElectronicSignatureType.AMBIENT_BASELINE, state.signatureType)
        assertEquals(0f, state.deltaUt, 0.5f)
    }

    @Test
    fun `steady ferromagnetic spike classifies as FERROMAGNETIC_MOUNT and records anomaly event`() {
        // Initialize room baseline (~44 uT)
        manager.processRawSample(18f, -24f, 32f, uncalibratedBiasUt = 2f, timestampNanos = 1_000_000_000L)
        manager.calibrateBaseline()

        // Feed steady DC ferromagnetic spike so ripple settles near zero
        var latest = manager.telemetryState.value
        for (i in 1..20) {
            latest = manager.processRawSample(
                rawX = 18f,
                rawY = -24f,
                rawZ = 92f,
                uncalibratedBiasUt = 3.0f,
                timestampNanos = (1_000_000_000L + i * 50_000_000L)
            )
        }

        assertTrue(latest.isAnomalyDetected)
        assertTrue(latest.vectorDisplacementUt >= 50f)
        assertEquals(ElectronicSignatureType.FERROMAGNETIC_MOUNT, latest.signatureType)
        assertTrue(manager.anomalyEvents.value.isNotEmpty())
    }

    @Test
    fun `high AC ripple or extreme flux spike classifies as SWITCHING_POWER_SUPPLY`() {
        manager.processRawSample(18f, -24f, 32f, uncalibratedBiasUt = 2f, timestampNanos = 1_000_000_000L)
        manager.calibrateBaseline()

        // Simulate high-flux AC/DC power supply spike (> threshold + 45 uT)
        val state = manager.processRawSample(
            rawX = 40f,
            rawY = -45f,
            rawZ = 135f,
            uncalibratedBiasUt = 22f,
            timestampNanos = 2_000_000_000L
        )

        assertTrue(state.isAnomalyDetected)
        assertEquals(ElectronicSignatureType.SWITCHING_POWER_SUPPLY, state.signatureType)
        assertTrue(state.estimatedDistanceCm < 25)
    }

    @Test
    fun `detection color coding maps magnetic and RSSI thresholds to distinct semantic colors`() {
        val (safeColor, _) = DetectionColorCoding.evaluateMagneticThreshold(45f, 85f)
        val (cautionColor, _) = DetectionColorCoding.evaluateMagneticThreshold(72f, 85f)
        val (highColor, _) = DetectionColorCoding.evaluateMagneticThreshold(95f, 85f)
        val (critColor, _) = DetectionColorCoding.evaluateMagneticThreshold(140f, 85f)

        assertEquals(DetectionColorCoding.ThresholdSafeEmerald, safeColor)
        assertEquals(DetectionColorCoding.ThresholdCautionAmber, cautionColor)
        assertEquals(DetectionColorCoding.ThresholdHighOrange, highColor)
        assertEquals(DetectionColorCoding.ThresholdCriticalCrimson, critColor)
    }
}
