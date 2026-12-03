package com.example.util

import com.example.data.ai.OpticalFrame
import com.example.data.model.ScannerFilterMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RealTimeVisionAnalyzerTest {

    private fun createYuvFrame(
        width: Int = 1280,
        height: Int = 720,
        baseY: Int = 24,
        baseU: Int = 128,
        baseV: Int = 128
    ): OpticalFrame {
        val yPlane = ByteArray(width * height) { baseY.toByte() }
        val uvW = width / 2
        val uvH = height / 2
        val uPlane = ByteArray(uvW * uvH) { baseU.toByte() }
        val vPlane = ByteArray(uvW * uvH) { baseV.toByte() }
        return OpticalFrame(
            width = width,
            height = height,
            yPlane = yPlane,
            uPlane = uPlane,
            vPlane = vPlane,
            yRowStride = width,
            uvRowStride = uvW,
            uvPixelStride = 1,
            rotationDegrees = 0,
            isFrontCamera = false
        )
    }

    private fun setPixelYuv(frame: OpticalFrame, x: Int, y: Int, yVal: Int, uVal: Int, vVal: Int) {
        if (x !in 0 until frame.width || y !in 0 until frame.height) return
        frame.yPlane[y * frame.yRowStride + x] = yVal.coerceIn(0, 255).toByte()
        val uvIdx = (y / 2) * frame.uvRowStride + (x / 2) * frame.uvPixelStride
        if (uvIdx in frame.uPlane.indices && uvIdx in frame.vPlane.indices) {
            frame.uPlane[uvIdx] = uVal.coerceIn(0, 255).toByte()
            frame.vPlane[uvIdx] = vVal.coerceIn(0, 255).toByte()
        }
    }

    @Test
    fun detectsClipped850nmIrLedViaUnsaturatedHaloAndDim940nmLedWhileRejecting40x40Lamp() {
        val frame = createYuvFrame(width = 1280, height = 720, baseY = 18, baseU = 128, baseV = 128)

        // 1. Clipped 850nm IR LED at (320, 240):
        //    Unsaturated 2..4px violet/magenta optical halo around a saturated Y=255 neutral-white core!
        val ir850X = 320
        val ir850Y = 240
        for (dy in -4..4) {
            for (dx in -4..4) {
                val distSq = dx * dx + dy * dy
                when {
                    distSq <= 4 -> setPixelYuv(frame, ir850X + dx, ir850Y + dy, 255, 128, 128) // Clipped ISP core
                    distSq <= 16 -> setPixelYuv(frame, ir850X + dx, ir850Y + dy, 175, 152, 168) // Unsaturated magenta halo
                }
            }
        }

        // 2. Dim 940nm IR LED at (880, 480): Y = 108 in dark room
        val ir940X = 880
        val ir940Y = 480
        for (dy in -2..2) {
            for (dx in -2..2) {
                setPixelYuv(frame, ir940X + dx, ir940Y + dy, 108, 134, 138)
            }
        }

        // 3. Large 40x40 bright white ceiling lamp at (640, 200) -> MUST be rejected (0 false positives)
        for (dy in -20..20) {
            for (dx in -20..20) {
                setPixelYuv(frame, 640 + dx, 200 + dy, 255, 128, 128)
            }
        }

        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.65f,
            glintThreshold = 0.50f,
            isReflectionMode = false,
            cameraZoomRatio = 4.0f
        )

        assertEquals("Expected exactly 2 IR detections (850nm + 940nm) and 0 lamp false positives", 2, detections.size)
        assertTrue(detections.all { it.signatureKind == "IR_SIGNAL" })
        assertTrue(
            "Must never fabricate 1.6f * zoomRatio range; expected 0f",
            detections.all { it.estimatedRangeMeters == 0f }
        )

        val near850 = detections.any { kotlin.math.abs(it.normalizedX - 320f / 1280f) < 0.03f && kotlin.math.abs(it.normalizedY - 240f / 720f) < 0.03f }
        val near940 = detections.any { kotlin.math.abs(it.normalizedX - 880f / 1280f) < 0.03f && kotlin.math.abs(it.normalizedY - 480f / 720f) < 0.03f }
        val nearLamp = detections.any { kotlin.math.abs(it.normalizedX - 640f / 1280f) < 0.06f && kotlin.math.abs(it.normalizedY - 200f / 720f) < 0.06f }

        assertTrue("Expected clipped 850nm LED lock via halo", near850)
        assertTrue("Expected dim Y=108 940nm LED lock in dark scene", near940)
        assertFalse("40x40 white ceiling lamp must NEVER trigger a detection", nearLamp)
    }

    @Test
    fun rejectsFlatMagentaPosterWithZeroFalsePositives() {
        val frame = createYuvFrame(width = 1280, height = 720, baseY = 90, baseU = 128, baseV = 128)
        // Bright flat magenta poster covering 300x300 px
        for (y in 180..480) {
            for (x in 400..700) {
                setPixelYuv(frame, x, y, 225, 165, 180)
            }
        }
        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.85f,
            glintThreshold = 0.85f,
            isReflectionMode = false
        )
        assertTrue("Flat magenta poster must yield 0 false positives, got $detections", detections.isEmpty())
    }

    @Test
    fun irSensitivityAndGlintThresholdOperateIndependently() {
        val frame = createYuvFrame(width = 640, height = 480, baseY = 75, baseU = 128, baseV = 128)

        // Pure neutral white lens glint inside dark lens pocket at (200, 240)
        for (dy in -20..20) {
            for (dx in -20..20) {
                setPixelYuv(frame, 200 + dx, 240 + dy, 32, 128, 128)
            }
        }
        for (dy in -1..1) {
            for (dx in -1..1) {
                setPixelYuv(frame, 200 + dx, 240 + dy, 250, 128, 128)
            }
        }

        // Pure 850nm magenta IR LED at (440, 240) on lit wall (not a dark pocket)
        for (dy in -3..3) {
            for (dx in -3..3) {
                val d2 = dx * dx + dy * dy
                if (d2 <= 2) setPixelYuv(frame, 440 + dx, 240 + dy, 242, 155, 170)
                else if (d2 <= 9) setPixelYuv(frame, 440 + dx, 240 + dy, 175, 152, 166)
            }
        }

        // IR disabled (0f), glint enabled (0.8f) -> ONLY CAMERA_GLINT, 0 IR_SIGNAL
        val glintOnly = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.0f,
            glintThreshold = 0.80f,
            isReflectionMode = false
        )
        assertEquals(1, glintOnly.size)
        assertEquals("CAMERA_GLINT", glintOnly.first().signatureKind)

        // IR enabled (0.8f), glint disabled (0f) -> ONLY IR_SIGNAL, 0 CAMERA_GLINT
        val irOnly = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.80f,
            glintThreshold = 0.0f,
            isReflectionMode = false
        )
        assertEquals(1, irOnly.size)
        assertEquals("IR_SIGNAL", irOnly.first().signatureKind)
    }

    @Test
    fun opticalFilterConfigsProvideDistinctColorMatricesAndEvCompensation() {
        val natural = OpticalFilterConfigs.forMode(ScannerFilterMode.NATURAL)
        val ir = OpticalFilterConfigs.forMode(ScannerFilterMode.IR_THERMAL)
        val glint = OpticalFilterConfigs.forMode(ScannerFilterMode.LENS_REFLECTION)
        val covert = OpticalFilterConfigs.forMode(ScannerFilterMode.NIGHT_COVERT)

        assertTrue(natural.isIdentityMatrix)
        assertEquals(0.0f, natural.exposureCompensationEvDelta, 0.001f)
        assertEquals(Triple(120, 180, 60), OpticalFilterConfigs.applyColorMatrixRgb(natural.colorMatrixValues, 120, 180, 60))

        assertFalse(ir.isIdentityMatrix)
        assertTrue("IR_THERMAL should request positive EV compensation", ir.exposureCompensationEvDelta > 0f)
        assertTrue(OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, -12, 12, 0.5f) > 0)

        assertFalse(glint.isIdentityMatrix)
        assertTrue("LENS_REFLECTION should request negative EV clutter suppression", glint.exposureCompensationEvDelta < 0f)
        assertTrue(OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.LENS_REFLECTION, -12, 12, 0.5f) < 0)

        assertTrue(covert.preservesOnlyRedChannel)
        assertTrue("NIGHT_COVERT EV must be <= 0", covert.exposureCompensationEvDelta <= 0f)
        val (r, g, b) = OpticalFilterConfigs.applyColorMatrixRgb(covert.colorMatrixValues, 120, 240, 255)
        assertTrue("NIGHT_COVERT preserves red luminance", r > 0)
        assertEquals("NIGHT_COVERT must emit zero green glare", 0, g)
        assertEquals("NIGHT_COVERT must emit zero blue glare", 0, b)
    }

    @Test
    fun rejectsGlossyPurpleVinylReflectionWithZeroIrFalsePositives() {
        val w = 160
        val h = 120
        val luma = ByteArray(w * h) { 125.toByte() }
        val uPlane = ByteArray((w / 2) * (h / 2)) { 128.toByte() }
        val vPlane = ByteArray((w / 2) * (h / 2)) { 128.toByte() }

        // Draw a glossy purple/magenta vinyl kettlebell (radius 24px) with darker shadowed rim
        // and a bright specular overhead-light reflection + saturated magenta edge at center (80, 60).
        val cx = 80
        val cy = 60
        for (y in (cy - 24)..(cy + 24)) {
            for (x in (cx - 24)..(cx + 24)) {
                val distSq = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                if (distSq <= 24 * 24) {
                    val uvIdx = (y / 2) * (w / 2) + (x / 2)
                    when {
                        distSq <= 2 -> {
                            luma[y * w + x] = 250.toByte()
                            uPlane[uvIdx] = 148.toByte()
                            vPlane[uvIdx] = 162.toByte()
                        }
                        distSq <= 16 -> {
                            luma[y * w + x] = 195.toByte()
                            uPlane[uvIdx] = 152.toByte()
                            vPlane[uvIdx] = 168.toByte()
                        }
                        else -> {
                            // Outer purple vinyl body (lower luma & chroma than specular halo, but still purple!)
                            luma[y * w + x] = 68.toByte()
                            uPlane[uvIdx] = 138.toByte()
                            vPlane[uvIdx] = 145.toByte()
                        }
                    }
                }
            }
        }

        val frame = com.example.data.ai.OpticalFrame(
            width = w,
            height = h,
            rotationDegrees = 0,
            timestampNs = 5_000_000_000L,
            torchActive = false,
            yPlane = luma,
            uPlane = uPlane,
            vPlane = vPlane,
            yRowStride = w,
            uvRowStride = w / 2,
            uvPixelStride = 1
        )

        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.85f,
            glintThreshold = 0.0f, // torch off -> passive glints gated off
            isReflectionMode = false
        )

        assertTrue(
            "Glossy purple vinyl reflection must NEVER trigger IR_SIGNAL false positives (got $detections)",
            detections.none { it.signatureKind == "IR_SIGNAL" }
        )
    }
}
