package com.example.util

import com.example.data.model.ScannerFilterMode
import kotlin.math.roundToInt

/**
 * Authentic optical enhancement parameters for each [ScannerFilterMode], pairing a genuine 4x5
 * RGBA `ColorMatrix` with a Camera2 exposure-compensation (`EV`) target delta instead of flat
 * translucent screen tint rectangles.
 */
data class OpticalFilterConfig(
    val mode: ScannerFilterMode,
    val colorMatrixValues: FloatArray,
    val exposureCompensationEvDelta: Float,
    val isIdentityMatrix: Boolean,
    val preservesOnlyRedChannel: Boolean,
    val description: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OpticalFilterConfig) return false
        return mode == other.mode &&
            colorMatrixValues.contentEquals(other.colorMatrixValues) &&
            exposureCompensationEvDelta == other.exposureCompensationEvDelta &&
            isIdentityMatrix == other.isIdentityMatrix &&
            preservesOnlyRedChannel == other.preservesOnlyRedChannel &&
            description == other.description
    }

    override fun hashCode(): Int {
        var result = mode.hashCode()
        result = 31 * result + colorMatrixValues.contentHashCode()
        result = 31 * result + exposureCompensationEvDelta.hashCode()
        result = 31 * result + isIdentityMatrix.hashCode()
        result = 31 * result + preservesOnlyRedChannel.hashCode()
        result = 31 * result + description.hashCode()
        return result
    }
}

object OpticalFilterConfigs {

    private val IDENTITY_MATRIX = floatArrayOf(
        1.0f, 0.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 1.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 1.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    )

    // Amplifies violet/magenta Bayer near-IR bleed (+R, +B, attenuated mid-G) with higher shadow gain
    private val IR_THERMAL_MATRIX = floatArrayOf(
        1.38f, -0.18f, 0.14f, 0.0f, 8.0f,
        -0.12f, 0.78f, -0.10f, 0.0f, -6.0f,
        0.16f, -0.18f, 1.44f, 0.0f, 10.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    )

    // Crushes diffuse ambient walls while keeping high-luma retro-reflective pinpoints sharp
    private val LENS_REFLECTION_MATRIX = floatArrayOf(
        1.55f, 0.0f, 0.0f, 0.0f, -52.0f,
        0.0f, 1.55f, 0.0f, 0.0f, -52.0f,
        0.0f, 0.0f, 1.55f, 0.0f, -52.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    )

    // Strict zero-glare night-ops red channel preservation: G' = 0, B' = 0
    private val NIGHT_COVERT_MATRIX = floatArrayOf(
        0.58f, 0.30f, 0.12f, 0.0f, -12.0f,
        0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    )

    // Subtle micro-contrast clarity boost for multi-signature omni inspections
    private val OMNI_ELECTRONICS_MATRIX = floatArrayOf(
        1.14f, -0.04f, -0.02f, 0.0f, -6.0f,
        -0.02f, 1.12f, -0.02f, 0.0f, -6.0f,
        -0.02f, -0.04f, 1.16f, 0.0f, -6.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    )

    // Crisp neutral contrast for AI object inspection without hue distortion
    private val AI_OBJECT_DETECTOR_MATRIX = floatArrayOf(
        1.08f, 0.0f, 0.0f, 0.0f, -4.0f,
        0.0f, 1.08f, 0.0f, 0.0f, -4.0f,
        0.0f, 0.0f, 1.08f, 0.0f, -4.0f,
        0.0f, 0.0f, 0.0f, 1.0f, 0.0f
    )

    fun forMode(mode: ScannerFilterMode): OpticalFilterConfig = when (mode) {
        ScannerFilterMode.NATURAL -> OpticalFilterConfig(
            mode = mode,
            colorMatrixValues = IDENTITY_MATRIX.copyOf(),
            exposureCompensationEvDelta = 0.0f,
            isIdentityMatrix = true,
            preservesOnlyRedChannel = false,
            description = "Unmodified natural RGB optical pass-through (0.0 EV)"
        )
        ScannerFilterMode.IR_THERMAL -> OpticalFilterConfig(
            mode = mode,
            colorMatrixValues = IR_THERMAL_MATRIX.copyOf(),
            exposureCompensationEvDelta = 1.0f,
            isIdentityMatrix = false,
            preservesOnlyRedChannel = false,
            description = "Near-IR 850/940nm violet/magenta chroma gain (+1.0 EV)"
        )
        ScannerFilterMode.LENS_REFLECTION -> OpticalFilterConfig(
            mode = mode,
            colorMatrixValues = LENS_REFLECTION_MATRIX.copyOf(),
            exposureCompensationEvDelta = -1.5f,
            isIdentityMatrix = false,
            preservesOnlyRedChannel = false,
            description = "Specular lens glint isolation with diffuse clutter suppression (-1.5 EV)"
        )
        ScannerFilterMode.NIGHT_COVERT -> OpticalFilterConfig(
            mode = mode,
            colorMatrixValues = NIGHT_COVERT_MATRIX.copyOf(),
            exposureCompensationEvDelta = -0.5f,
            isIdentityMatrix = false,
            preservesOnlyRedChannel = true,
            description = "Red-channel scotopic preservation with zero green/blue glare (-0.5 EV)"
        )
        ScannerFilterMode.OMNI_ELECTRONICS -> OpticalFilterConfig(
            mode = mode,
            colorMatrixValues = OMNI_ELECTRONICS_MATRIX.copyOf(),
            exposureCompensationEvDelta = 0.0f,
            isIdentityMatrix = false,
            preservesOnlyRedChannel = false,
            description = "Tactical micro-contrast multi-signature enhancement (0.0 EV)"
        )
        ScannerFilterMode.AI_OBJECT_DETECTOR -> OpticalFilterConfig(
            mode = mode,
            colorMatrixValues = AI_OBJECT_DETECTOR_MATRIX.copyOf(),
            exposureCompensationEvDelta = 0.0f,
            isIdentityMatrix = false,
            preservesOnlyRedChannel = false,
            description = "Clarity-enhanced neutral RGB for AI vision framing (0.0 EV)"
        )
    }

    /**
     * Converts [mode]'s target EV delta into a clamped Camera2 `ExposureState` integer index.
     */
    fun computeTargetExposureIndex(
        mode: ScannerFilterMode,
        minIndex: Int,
        maxIndex: Int,
        stepEv: Float
    ): Int {
        if (minIndex >= maxIndex || stepEv <= 0f || stepEv.isNaN() || stepEv.isInfinite()) {
            return 0.coerceIn(minOf(minIndex, maxIndex), maxOf(minIndex, maxIndex))
        }
        val evDelta = forMode(mode).exposureCompensationEvDelta
        val rawIdx = (evDelta / stepEv).roundToInt()
        return rawIdx.coerceIn(minIndex, maxIndex)
    }

    /**
     * Applies a 4x5 [colorMatrixValues] to an RGB triple `(r, g, b)` in `0..255` for deterministic
     * verification and software preview parity.
     */
    fun applyColorMatrixRgb(
        colorMatrixValues: FloatArray,
        r: Int,
        g: Int,
        b: Int
    ): Triple<Int, Int, Int> {
        require(colorMatrixValues.size == 20) { "ColorMatrix must have 20 elements" }
        val outR = (colorMatrixValues[0] * r + colorMatrixValues[1] * g + colorMatrixValues[2] * b + colorMatrixValues[4])
            .roundToInt().coerceIn(0, 255)
        val outG = (colorMatrixValues[5] * r + colorMatrixValues[6] * g + colorMatrixValues[7] * b + colorMatrixValues[9])
            .roundToInt().coerceIn(0, 255)
        val outB = (colorMatrixValues[10] * r + colorMatrixValues[11] * g + colorMatrixValues[12] * b + colorMatrixValues[14])
            .roundToInt().coerceIn(0, 255)
        return Triple(outR, outG, outB)
    }
}
