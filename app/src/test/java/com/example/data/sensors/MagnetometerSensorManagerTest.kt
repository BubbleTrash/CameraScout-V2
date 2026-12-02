package com.example.data.sensors

import androidx.test.core.app.ApplicationProvider
import com.example.core.clock.FakeMonotonicClock
import com.example.data.model.ElectronicSignatureType
import com.example.ui.theme.DetectionColorCoding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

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
    fun `starts with honest neutral zero state and no fake startup magnetic seed`() {
        val initial = manager.telemetry.value
        assertFalse(initial.hasReceivedSample)
        assertEquals(0f, initial.magnitudeUt, 0.001f)
        assertEquals(0f, initial.baselineMagnitudeUt, 0.001f)
        assertTrue(initial.waveformHistory.isEmpty())
        assertFalse(initial.isAnomalyDetected)
        assertEquals(ElectronicSignatureType.AMBIENT_BASELINE, initial.signatureClass)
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
        assertEquals(1, manager.telemetry.value.waveformHistory.size)
    }

    @Test
    fun `steady ferromagnetic spike classifies as FERROMAGNETIC_MOUNT and records anomaly event`() {
        var alertCalls = 0
        manager.setAlertCallback { alertCalls++ }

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
        assertTrue("Expected real Geiger/haptic alert callback to fire", alertCalls >= 1)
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
    fun `full 360 degree yaw pitch roll sweep with 35 uT hard-iron bias yields 0 of 600 false alarms and still detects neodymium tracker`() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)

        // True world ENU Earth field (~49 uT) + 35 uT body-frame hard-iron chassis bias
        val earthW = floatArrayOf(12f, 22f, -42f) // |B_earth| = 48.91 uT
        val biasB = floatArrayOf(20f, -15f, 24.5f) // |b_bias| = 35.0 uT

        var falseAlarms = 0
        var tNs = 1_000_000_000L
        val dtNs = 20_000_000L // 50 Hz

        // 600 samples executing full 360 deg yaw, 360 deg pitch, and 360 deg roll with 35 uT uncompensated bias!
        for (i in 0 until 600) {
            val phase = i.toDouble() / 200.0
            val yaw = if (i < 200) (2.0 * PI * i / 200.0) else 0.0
            val pitch = if (i in 200 until 400) (2.0 * PI * (i - 200) / 200.0) else 0.0
            val roll = if (i >= 400) (2.0 * PI * (i - 400) / 200.0) else 0.0
            val q = eulerToQuaternion(roll, pitch, yaw)
            val rotMat = quaternionToMatrix(q)

            // Body measurement m_B = R^T * B_earth + b_hard_iron
            val mx = rotMat[0] * earthW[0] + rotMat[3] * earthW[1] + rotMat[6] * earthW[2] + biasB[0]
            val my = rotMat[1] * earthW[0] + rotMat[4] * earthW[1] + rotMat[7] * earthW[2] + biasB[1]
            val mz = rotMat[2] * earthW[0] + rotMat[5] * earthW[1] + rotMat[8] * earthW[2] + biasB[2]

            engine.updateRotationVector(q[0], q[1], q[2], q[3], timestampNanos = tNs)
            val eval = engine.processRawSample(
                rawX = mx,
                rawY = my,
                rawZ = mz,
                uncalibratedBiasUt = 35f,
                timestampNanos = tNs
            )
            if (eval.telemetry.isAnomalyDetected) {
                falseAlarms++
            }
            clock.advanceByMs(20L)
            tNs += dtNs
            @Suppress("UNUSED_EXPRESSION")
            phase
        }

        assertEquals("360 deg rotation with 35 uT hard-iron bias must yield 0/600 false alarms", 0, falseAlarms)

        // Hold phone stationary (allow motion-hold 220 ms to settle), then sweep over +52 uT neodymium GPS tracker
        val qSteady = eulerToQuaternion(0.0, 0.0, 0.0)
        val rotSteady = quaternionToMatrix(qSteady)
        for (k in 0 until 20) {
            engine.updateRotationVector(qSteady[0], qSteady[1], qSteady[2], qSteady[3], timestampNanos = tNs)
            engine.processRawSample(
                rawX = rotSteady[0] * earthW[0] + rotSteady[3] * earthW[1] + rotSteady[6] * earthW[2] + biasB[0],
                rawY = rotSteady[1] * earthW[0] + rotSteady[4] * earthW[1] + rotSteady[7] * earthW[2] + biasB[1],
                rawZ = rotSteady[2] * earthW[0] + rotSteady[5] * earthW[1] + rotSteady[8] * earthW[2] + biasB[2],
                uncalibratedBiasUt = 35f,
                timestampNanos = tNs
            )
            clock.advanceByMs(20L)
            tNs += dtNs
        }

        // Sweep linearly over +52 uT neodymium magnet aligned with earthW -> ~101 uT > 85 uT
        val earthNorm = sqrt(earthW[0] * earthW[0] + earthW[1] * earthW[1] + earthW[2] * earthW[2])
        val trackerW = floatArrayOf(
            earthW[0] * (1f + 52f / earthNorm),
            earthW[1] * (1f + 52f / earthNorm),
            earthW[2] * (1f + 52f / earthNorm)
        )
        var trackerEval: MagneticAnomalyEngine.SampleEvaluation? = null
        var alertFired = false
        for (k in 0 until 25) {
            engine.updateRotationVector(qSteady[0], qSteady[1], qSteady[2], qSteady[3], timestampNanos = tNs)
            val eval = engine.processRawSample(
                rawX = rotSteady[0] * trackerW[0] + rotSteady[3] * trackerW[1] + rotSteady[6] * trackerW[2] + biasB[0],
                rawY = rotSteady[1] * trackerW[0] + rotSteady[4] * trackerW[1] + rotSteady[7] * trackerW[2] + biasB[1],
                rawZ = rotSteady[2] * trackerW[0] + rotSteady[5] * trackerW[1] + rotSteady[8] * trackerW[2] + biasB[2],
                uncalibratedBiasUt = 35f,
                timestampNanos = tNs
            )
            if (eval.shouldTriggerAlert) alertFired = true
            trackerEval = eval
            clock.advanceByMs(20L)
            tNs += dtNs
        }

        val finalState = trackerEval!!.telemetry
        assertTrue("Expected neodymium tracker detection (mag=${finalState.magnitudeUt})", finalState.isAnomalyDetected)
        assertTrue("Expected compensated magnitude > 95 uT (was ${finalState.magnitudeUt})", finalState.magnitudeUt > 95f)
        assertEquals(ElectronicSignatureType.FERROMAGNETIC_MOUNT, finalState.signatureClass)
        assertTrue("Expected real Geiger/haptic alert to fire on neodymium tracker", alertFired)
        assertTrue(finalState.waveformHistory.size == MagneticAnomalyEngine.WAVEFORM_HISTORY_SIZE)
    }

    @Test
    fun `brisk 4 Hz wrist shake produces 0 false alarms and 0 SWITCHING_POWER_SUPPLY misclassifications`() {
        val clock = FakeMonotonicClock()
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)

        val earthW = floatArrayOf(14f, 24f, -39f)
        var tNs = 1_000_000_000L
        val dtNs = 20_000_000L // 50 Hz

        // Settle initial baseline
        val q0 = eulerToQuaternion(0.0, 0.0, 0.0)
        engine.updateRotationVector(q0[0], q0[1], q0[2], q0[3], timestampNanos = tNs)
        engine.processRawSample(earthW[0], earthW[1], earthW[2], timestampNanos = tNs)
        tNs += dtNs

        // 4 seconds (200 samples) of brisk 4 Hz ±25 deg wrist shake
        var falseAlarms = 0
        var switchingFalseAlarms = 0
        for (i in 0 until 200) {
            val tSec = i * 0.02
            val rollAngle = 0.45 * sin(2.0 * PI * 4.0 * tSec) // ±26 deg @ 4 Hz -> peak ~11 rad/s
            val yawAngle = 0.25 * cos(2.0 * PI * 4.0 * tSec)
            val q = eulerToQuaternion(rollAngle, 0.0, yawAngle)
            val rotMat = quaternionToMatrix(q)

            val mx = rotMat[0] * earthW[0] + rotMat[3] * earthW[1] + rotMat[6] * earthW[2]
            val my = rotMat[1] * earthW[0] + rotMat[4] * earthW[1] + rotMat[7] * earthW[2]
            val mz = rotMat[2] * earthW[0] + rotMat[5] * earthW[1] + rotMat[8] * earthW[2]

            engine.updateRotationVector(q[0], q[1], q[2], q[3], timestampNanos = tNs)
            val eval = engine.processRawSample(mx, my, mz, uncalibratedBiasUt = 35f, timestampNanos = tNs)
            if (eval.telemetry.isAnomalyDetected) falseAlarms++
            if (eval.telemetry.signatureClass == ElectronicSignatureType.SWITCHING_POWER_SUPPLY) {
                switchingFalseAlarms++
            }
            if (i >= 3) {
                assertEquals(
                    "Stationary hum RMS must be gated to 0 during 4 Hz wrist shake",
                    0f,
                    eval.telemetry.stationaryHumRmsUt,
                    0.001f
                )
            }
            clock.advanceByMs(20L)
            tNs += dtNs
        }

        assertEquals(0, falseAlarms)
        assertEquals(0, switchingFalseAlarms)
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

    private fun eulerToQuaternion(roll: Double, pitch: Double, yaw: Double): FloatArray {
        val cr = cos(roll * 0.5)
        val sr = sin(roll * 0.5)
        val cp = cos(pitch * 0.5)
        val sp = sin(pitch * 0.5)
        val cy = cos(yaw * 0.5)
        val sy = sin(yaw * 0.5)

        val qw = (cr * cp * cy + sr * sp * sy).toFloat()
        val qx = (sr * cp * cy - cr * sp * sy).toFloat()
        val qy = (cr * sp * cy + sr * cp * sy).toFloat()
        val qz = (cr * cp * sy - sr * sp * cy).toFloat()
        return floatArrayOf(qx, qy, qz, qw)
    }

    private fun quaternionToMatrix(q: FloatArray): FloatArray {
        val (qx, qy, qz, qw) = q
        val xx = qx * qx
        val yy = qy * qy
        val zz = qz * qz
        val xy = qx * qy
        val xz = qx * qz
        val yz = qy * qz
        val xw = qx * qw
        val yw = qy * qw
        val zw = qz * qw
        return floatArrayOf(
            1f - 2f * (yy + zz), 2f * (xy - zw), 2f * (xz + yw),
            2f * (xy + zw), 1f - 2f * (xx + zz), 2f * (yz - xw),
            2f * (xz - yw), 2f * (yz + xw), 1f - 2f * (xx + yy)
        )
    }
}
