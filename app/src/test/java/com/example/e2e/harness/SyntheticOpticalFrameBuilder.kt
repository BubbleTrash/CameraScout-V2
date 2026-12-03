package com.example.e2e.harness

import com.example.data.ai.OpticalFrame
import kotlin.random.Random

/**
 * Deterministic `1280×720` YUV_420_888 synthetic optical frame builder for E2E verification of
 * 850 nm clipped-core + halo IR LEDs, dim 940 nm LEDs, `2×2` retro-reflective lens pinpoints,
 * `40×40` white ceiling lamps, flat magenta posters, and Camera2 HAL torch lag + hand jitter.
 */
object SyntheticOpticalFrameBuilder {

    fun blankFrame(
        width: Int = 1280,
        height: Int = 720,
        baseY: Int = 20,
        baseU: Int = 128,
        baseV: Int = 128,
        rotationDegrees: Int = 0,
        isFrontCamera: Boolean = false,
        timestampNs: Long = 1_000_000_000L,
        torchActive: Boolean = false,
        noiseSeed: Long? = null,
        noiseAmplitude: Int = 0
    ): OpticalFrame {
        val rng = noiseSeed?.let { Random(it) }
        val yPlane = ByteArray(width * height) {
            val n = if (rng != null && noiseAmplitude > 0) rng.nextInt(-noiseAmplitude, noiseAmplitude + 1) else 0
            (baseY + n).coerceIn(0, 255).toByte()
        }
        val uvW = width / 2
        val uvH = height / 2
        val uPlane = ByteArray(uvW * uvH) { baseU.coerceIn(0, 255).toByte() }
        val vPlane = ByteArray(uvW * uvH) { baseV.coerceIn(0, 255).toByte() }
        return OpticalFrame(
            width = width,
            height = height,
            yPlane = yPlane,
            uPlane = uPlane,
            vPlane = vPlane,
            yRowStride = width,
            uvRowStride = uvW,
            uvPixelStride = 1,
            rotationDegrees = rotationDegrees,
            isFrontCamera = isFrontCamera,
            timestampNs = timestampNs,
            torchActive = torchActive
        )
    }

    fun setPixelYuv(frame: OpticalFrame, x: Int, y: Int, yVal: Int, uVal: Int, vVal: Int) {
        if (x !in 0 until frame.width || y !in 0 until frame.height) return
        frame.yPlane[y * frame.yRowStride + x] = yVal.coerceIn(0, 255).toByte()
        if (frame.uPlane.isNotEmpty() && frame.vPlane.isNotEmpty()) {
            val uvIdx = (y / 2) * frame.uvRowStride + (x / 2) * frame.uvPixelStride
            if (uvIdx in frame.uPlane.indices && uvIdx in frame.vPlane.indices) {
                frame.uPlane[uvIdx] = uVal.coerceIn(0, 255).toByte()
                frame.vPlane[uvIdx] = vVal.coerceIn(0, 255).toByte()
            }
        }
    }

    /** Paints a saturated Y=255 850 nm IR LED core surrounded by an unsaturated 2–4 px violet/magenta halo. */
    fun addClipped850nmIrLed(frame: OpticalFrame, centerX: Int, centerY: Int): OpticalFrame {
        for (dy in -4..4) {
            for (dx in -4..4) {
                val distSq = dx * dx + dy * dy
                when {
                    distSq <= 4 -> setPixelYuv(frame, centerX + dx, centerY + dy, 255, 128, 128)
                    distSq <= 16 -> setPixelYuv(frame, centerX + dx, centerY + dy, 175, 152, 168)
                }
            }
        }
        return frame
    }

    /** Paints a dim Y=108 940 nm covert IR LED inside a dark room. */
    fun addDim940nmIrLed(frame: OpticalFrame, centerX: Int, centerY: Int, luma: Int = 108): OpticalFrame {
        for (dy in -2..2) {
            for (dx in -2..2) {
                setPixelYuv(frame, centerX + dx, centerY + dy, luma, 134, 138)
            }
        }
        return frame
    }

    /** Paints a 2×2 retro-reflective camera lens pinpoint glare. */
    fun addPinpointLensGlint(frame: OpticalFrame, x: Int, y: Int, luma: Int = 252): OpticalFrame {
        for (dy in 0..1) {
            for (dx in 0..1) {
                setPixelYuv(frame, x + dx, y + dy, luma, 128, 128)
            }
        }
        return frame
    }

    /** Paints a 40×40 bright white ceiling lamp clutter source that MUST be rejected. */
    fun addWhiteCeilingLamp(frame: OpticalFrame, centerX: Int, centerY: Int, halfSize: Int = 20): OpticalFrame {
        for (dy in -halfSize..halfSize) {
            for (dx in -halfSize..halfSize) {
                setPixelYuv(frame, centerX + dx, centerY + dy, 255, 128, 128)
            }
        }
        return frame
    }

    /** Paints a large flat magenta poster that MUST be rejected (zero IR false positives). */
    fun addFlatMagentaPoster(frame: OpticalFrame, xRange: IntRange = 400..700, yRange: IntRange = 180..480): OpticalFrame {
        for (y in yRange) {
            for (x in xRange) {
                setPixelYuv(frame, x, y, 225, 165, 180)
            }
        }
        return frame
    }
}
