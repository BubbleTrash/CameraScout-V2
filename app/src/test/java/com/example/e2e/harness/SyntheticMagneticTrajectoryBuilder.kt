package com.example.e2e.harness

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Deterministic 50 Hz 3-axis ENU world->body quaternion magnetometer trajectory builder
 * modelling `35 µT` chassis hard-iron bias, `360°` yaw/pitch/roll sweeps, `1/r³` neodymium
 * dipoles, stationary AC switching-power hum, and brisk `4 Hz` handheld wrist shakes.
 */
object SyntheticMagneticTrajectoryBuilder {

    data class MagFrame(
        val qx: Float,
        val qy: Float,
        val qz: Float,
        val qw: Float,
        val rawX: Float,
        val rawY: Float,
        val rawZ: Float,
        val uncalibratedBiasUt: Float,
        val timestampNs: Long
    )

    fun eulerToQuaternion(roll: Double, pitch: Double, yaw: Double): FloatArray {
        val cy = cos(yaw * 0.5)
        val sy = sin(yaw * 0.5)
        val cp = cos(pitch * 0.5)
        val sp = sin(pitch * 0.5)
        val cr = cos(roll * 0.5)
        val sr = sin(roll * 0.5)
        val qw = (cr * cp * cy + sr * sp * sy).toFloat()
        val qx = (sr * cp * cy - cr * sp * sy).toFloat()
        val qy = (cr * sp * cy + sr * cp * sy).toFloat()
        val qz = (cr * cp * sy - sr * sp * cy).toFloat()
        return floatArrayOf(qx, qy, qz, qw)
    }

    fun quaternionToMatrix(q: FloatArray): FloatArray {
        val x = q[0]; val y = q[1]; val z = q[2]; val w = q[3]
        return floatArrayOf(
            1f - 2f * (y * y + z * z), 2f * (x * y - z * w), 2f * (x * z + y * w),
            2f * (x * y + z * w), 1f - 2f * (x * x + z * z), 2f * (y * z - x * w),
            2f * (x * z - y * w), 2f * (y * z + x * w), 1f - 2f * (x * x + y * y)
        )
    }

    private fun projectWorldToBody(worldField: FloatArray, rotMat: FloatArray, biasBody: FloatArray): FloatArray {
        val mx = rotMat[0] * worldField[0] + rotMat[3] * worldField[1] + rotMat[6] * worldField[2] + biasBody[0]
        val my = rotMat[1] * worldField[0] + rotMat[4] * worldField[1] + rotMat[7] * worldField[2] + biasBody[1]
        val mz = rotMat[2] * worldField[0] + rotMat[5] * worldField[1] + rotMat[8] * worldField[2] + biasBody[2]
        return floatArrayOf(mx, my, mz)
    }

    /** Generates 600 samples at 50 Hz covering 360° yaw, 360° pitch, and 360° roll with 35 µT chassis bias. */
    fun buildFull360RotationWith35UtBias(
        earthWorld: FloatArray = floatArrayOf(12f, 22f, -42f),
        hardIronBiasBody: FloatArray = floatArrayOf(20f, -15f, 24.5f),
        startTimestampNs: Long = 1_000_000_000L
    ): List<MagFrame> {
        val out = ArrayList<MagFrame>(600)
        var tNs = startTimestampNs
        val dtNs = 20_000_000L
        val biasNorm = sqrt(
            hardIronBiasBody[0] * hardIronBiasBody[0] +
                hardIronBiasBody[1] * hardIronBiasBody[1] +
                hardIronBiasBody[2] * hardIronBiasBody[2]
        )
        for (i in 0 until 600) {
            val yaw = if (i < 200) (2.0 * PI * i / 200.0) else 0.0
            val pitch = if (i in 200 until 400) (2.0 * PI * (i - 200) / 200.0) else 0.0
            val roll = if (i >= 400) (2.0 * PI * (i - 400) / 200.0) else 0.0
            val q = eulerToQuaternion(roll, pitch, yaw)
            val m = projectWorldToBody(earthWorld, quaternionToMatrix(q), hardIronBiasBody)
            out.add(MagFrame(q[0], q[1], q[2], q[3], m[0], m[1], m[2], biasNorm, tNs))
            tNs += dtNs
        }
        return out
    }

    /** Generates a stationary settle window followed by a steady neodymium dipole approach (+deltaUt). */
    fun buildStationaryDipoleApproach(
        earthWorld: FloatArray = floatArrayOf(12f, 22f, -42f),
        hardIronBiasBody: FloatArray = floatArrayOf(20f, -15f, 24.5f),
        dipolePeakDeltaUt: Float = 52f,
        settleSamples: Int = 20,
        approachSamples: Int = 25,
        startTimestampNs: Long = 15_000_000_000L
    ): List<MagFrame> {
        val out = ArrayList<MagFrame>(settleSamples + approachSamples)
        val q = eulerToQuaternion(0.0, 0.0, 0.0)
        val rot = quaternionToMatrix(q)
        val earthNorm = sqrt(earthWorld[0] * earthWorld[0] + earthWorld[1] * earthWorld[1] + earthWorld[2] * earthWorld[2])
        val biasNorm = sqrt(
            hardIronBiasBody[0] * hardIronBiasBody[0] +
                hardIronBiasBody[1] * hardIronBiasBody[1] +
                hardIronBiasBody[2] * hardIronBiasBody[2]
        )
        var tNs = startTimestampNs
        val dtNs = 20_000_000L
        repeat(settleSamples) {
            val m = projectWorldToBody(earthWorld, rot, hardIronBiasBody)
            out.add(MagFrame(q[0], q[1], q[2], q[3], m[0], m[1], m[2], biasNorm, tNs))
            tNs += dtNs
        }
        val boostedWorld = floatArrayOf(
            earthWorld[0] * (1f + dipolePeakDeltaUt / earthNorm),
            earthWorld[1] * (1f + dipolePeakDeltaUt / earthNorm),
            earthWorld[2] * (1f + dipolePeakDeltaUt / earthNorm)
        )
        repeat(approachSamples) {
            val m = projectWorldToBody(boostedWorld, rot, hardIronBiasBody)
            out.add(MagFrame(q[0], q[1], q[2], q[3], m[0], m[1], m[2], biasNorm, tNs))
            tNs += dtNs
        }
        return out
    }

    /** Generates a brisk 4 Hz handheld wrist-shake angular trajectory (zero hidden electronics). */
    fun buildWristShake4Hz(
        earthWorld: FloatArray = floatArrayOf(14f, 24f, -39f),
        samples: Int = 150,
        seed: Long = 42L,
        startTimestampNs: Long = 1_000_000_000L
    ): List<MagFrame> {
        val rng = Random(seed)
        val zeroBias = floatArrayOf(0f, 0f, 0f)
        val out = ArrayList<MagFrame>(samples)
        var tNs = startTimestampNs
        val dtNs = 20_000_000L
        for (i in 0 until samples) {
            val tSec = i * 0.02
            val roll = 0.65 * sin(2.0 * PI * 4.0 * tSec)
            val pitch = 0.35 * cos(2.0 * PI * 4.0 * tSec)
            val yaw = 0.25 * sin(2.0 * PI * 2.0 * tSec)
            val q = eulerToQuaternion(roll, pitch, yaw)
            val m = projectWorldToBody(earthWorld, quaternionToMatrix(q), zeroBias)
            val jitter = (rng.nextFloat() - 0.5f) * 0.3f
            out.add(MagFrame(q[0], q[1], q[2], q[3], m[0] + jitter, m[1] + jitter, m[2] + jitter, 0f, tNs))
            tNs += dtNs
        }
        return out
    }

    /** Generates stationary AC switching power supply hum (high ripple + elevated DC bias). */
    fun buildStationaryAcPowerSupplyHum(
        earthWorld: FloatArray = floatArrayOf(18f, -24f, 32f),
        samples: Int = 40,
        startTimestampNs: Long = 2_000_000_000L
    ): List<MagFrame> {
        val q = eulerToQuaternion(0.0, 0.0, 0.0)
        val out = ArrayList<MagFrame>(samples)
        var tNs = startTimestampNs
        val dtNs = 20_000_000L
        for (i in 0 until samples) {
            val acRipple = (14.0 * sin(2.0 * PI * 10.0 * (i * 0.02))).toFloat()
            out.add(
                MagFrame(
                    qx = q[0], qy = q[1], qz = q[2], qw = q[3],
                    rawX = earthWorld[0] + 22f + acRipple,
                    rawY = earthWorld[1] - 21f - acRipple * 0.5f,
                    rawZ = earthWorld[2] + 95f + acRipple,
                    uncalibratedBiasUt = 20f,
                    timestampNs = tNs
                )
            )
            tNs += dtNs
        }
        return out
    }
}
