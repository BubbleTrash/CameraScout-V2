package com.example.util

import androidx.camera.core.ImageProxy
import com.example.data.ai.OpticalFrame
import com.example.data.model.OpticalAnomalyPoint
import kotlin.math.max
import kotlin.math.min

/**
 * Differential Torch-Strobe Retro-Reflective Glint Analyzer (M4).
 *
 * Key upgrades:
 * 1. **`160 × 120` block max-pooling**: Every cell takes the maximum luminance across its mapped
 *    source block (e.g., `8 × 6 px` on `1280 × 720`), deterministically preserving `2 × 2` camera
 *    lens pinpoints that center-pixel point sampling previously missed.
 * 2. **Front-camera guard**: Refuses differential strobe pairing on front cameras (no rear LED).
 * 3. **Pure-Kotlin [OpticalFrame] overload**: Shares exact DSP math across CameraX and tests.
 * 4. **Honest unknown monocular distance**: Removes fake `1.8f * cameraZoomRatio` range (`0f`).
 */
class DifferentialStrobeGlintAnalyzer(
    private val gridWidth: Int = DEFAULT_GRID_WIDTH,
    private val gridHeight: Int = DEFAULT_GRID_HEIGHT
) {

    private var lastOffGrid: IntArray? = null
    private var lastOffTimestampMs: Long = 0L
    private var lastOffFrontCamera: Boolean = false
    private val scratchOnGrid = IntArray(gridWidth * gridHeight)
    private val scratchOffGrid = IntArray(gridWidth * gridHeight)

    @Synchronized
    fun reset() {
        lastOffGrid = null
        lastOffTimestampMs = 0L
    }

    /**
     * Pure-Kotlin [OpticalFrame] entry point used by [StrobeSessionController] and synthetic tests.
     */
    @Synchronized
    fun processOpticalFrame(
        frame: OpticalFrame,
        isTorchOn: Boolean,
        sensitivity: Float,
        cameraZoomRatio: Float = 1.0f,
        viewportAspectRatio: Float = 0f,
        timestampMs: Long
    ): List<OpticalAnomalyPoint>? {
        if (frame.isFrontCamera) {
            reset()
            return emptyList()
        }
        if (sensitivity <= 0.05f) return emptyList()
        if (lastOffFrontCamera != frame.isFrontCamera) {
            reset()
            lastOffFrontCamera = frame.isFrontCamera
        }

        val targetGrid = if (isTorchOn) scratchOnGrid else scratchOffGrid
        val sampled = sampleViewportAlignedMaxPoolGrid(
            width = frame.width,
            height = frame.height,
            rotationDegrees = frame.rotationDegrees,
            useFrontCamera = frame.isFrontCamera,
            viewportAspectRatio = viewportAspectRatio,
            outGrid = targetGrid,
            gridW = gridWidth,
            gridH = gridHeight
        ) { sx, sy ->
            val idx = sy * frame.yRowStride + sx
            if (idx in frame.yPlane.indices) frame.yPlane[idx].toInt() and 0xFF else 0
        }
        if (!sampled) return null

        if (!isTorchOn) {
            lastOffGrid = scratchOffGrid
            lastOffTimestampMs = timestampMs
            return null
        }

        val offGrid = lastOffGrid ?: return null
        if (timestampMs - lastOffTimestampMs > MAX_PAIR_AGE_MS || timestampMs < lastOffTimestampMs) {
            return null
        }

        return analyzeDifferentialGrids(
            offGrid = offGrid,
            onGrid = scratchOnGrid,
            gridW = gridWidth,
            gridH = gridHeight,
            sensitivity = sensitivity,
            cameraZoomRatio = cameraZoomRatio
        )
    }

    /**
     * Ingests a live CameraX YUV_420_888 [proxy] during active strobe operation using `160 × 120`
     * block max-pooling.
     */
    @Synchronized
    fun processStrobeFrame(
        proxy: ImageProxy,
        isTorchOn: Boolean,
        sensitivity: Float,
        useFrontCamera: Boolean,
        cameraZoomRatio: Float,
        viewportAspectRatio: Float,
        timestampMs: Long
    ): List<OpticalAnomalyPoint>? {
        if (useFrontCamera) {
            reset()
            return emptyList()
        }
        if (sensitivity <= 0.05f) return emptyList()
        if (lastOffFrontCamera != useFrontCamera) {
            reset()
            lastOffFrontCamera = useFrontCamera
        }

        val yPlane = proxy.planes.firstOrNull() ?: return null
        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        val limit = buffer.limit()

        val targetGrid = if (isTorchOn) scratchOnGrid else scratchOffGrid
        val sampled = sampleViewportAlignedMaxPoolGrid(
            width = proxy.width,
            height = proxy.height,
            rotationDegrees = proxy.imageInfo.rotationDegrees,
            useFrontCamera = useFrontCamera,
            viewportAspectRatio = viewportAspectRatio,
            outGrid = targetGrid,
            gridW = gridWidth,
            gridH = gridHeight
        ) { sx, sy ->
            val idx = sy * rowStride + sx * pixelStride
            if (idx in 0 until limit) buffer.get(idx).toInt() and 0xFF else 0
        }
        if (!sampled) return null

        if (!isTorchOn) {
            lastOffGrid = scratchOffGrid
            lastOffTimestampMs = timestampMs
            return null
        }

        val offGrid = lastOffGrid ?: return null
        if (timestampMs - lastOffTimestampMs > MAX_PAIR_AGE_MS || timestampMs < lastOffTimestampMs) {
            return null
        }

        return analyzeDifferentialGrids(
            offGrid = offGrid,
            onGrid = scratchOnGrid,
            gridW = gridWidth,
            gridH = gridHeight,
            sensitivity = sensitivity,
            cameraZoomRatio = cameraZoomRatio
        )
    }

    companion object {
        const val DEFAULT_GRID_WIDTH = 160
        const val DEFAULT_GRID_HEIGHT = 120
        private const val MAX_PAIR_AGE_MS = 1_200L

        /**
         * Pure, deterministic differential strobe comparison on two `gridW x gridH` luminance grids
         * (`0..255`). Compensates for global AE shift and 1-cell hand jitter (`±2..4 px` on 720p),
         * then enforces 8-direction outer-ring isolation on the differential spike map so only
         * pinpoint retro-reflective camera lenses pass.
         */
        fun analyzeDifferentialGrids(
            offGrid: IntArray,
            onGrid: IntArray,
            gridW: Int,
            gridH: Int,
            sensitivity: Float,
            cameraZoomRatio: Float = 1.0f
        ): List<OpticalAnomalyPoint> {
            val expectedSize = gridW * gridH
            if (gridW < 16 || gridH < 16 || offGrid.size < expectedSize || onGrid.size < expectedSize) {
                return emptyList()
            }
            val sens = sensitivity.coerceIn(0f, 1f)
            if (sens <= 0.05f) return emptyList()

            // 1. Compute global scene brightness delta to neutralize camera AE / ambient flash bounce
            var offSum = 0L
            var onSum = 0L
            for (i in 0 until expectedSize) {
                offSum += offGrid[i]
                onSum += onGrid[i]
            }
            val globalDelta = ((onSum - offSum) / expectedSize).toInt().coerceAtLeast(0)

            // 2. Build jitter-tolerant local differential map (3x3 OFF max neighborhood)
            val diffMap = IntArray(expectedSize)
            for (y in 1 until gridH - 1) {
                val rowOff = y * gridW
                for (x in 1 until gridW - 1) {
                    val idx = rowOff + x
                    val onVal = onGrid[idx]
                    var localOffMax = 0
                    for (dy in -1..1) {
                        val r = (y + dy) * gridW
                        for (dx in -1..1) {
                            val v = offGrid[r + x + dx]
                            if (v > localOffMax) localOffMax = v
                        }
                    }
                    diffMap[idx] = (onVal - localOffMax - globalDelta).coerceAtLeast(0)
                }
            }

            // 3. Pinpoint isolation filter on the differential spike map
            val minOnLuma = (210f - sens * 35f).toInt().coerceIn(170, 220)
            val minCoreDiff = (68f - sens * 26f).toInt().coerceIn(40, 72)
            val minRingIsolation = (46f - sens * 16f).toInt().coerceIn(28, 52)

            val outerRadius = (min(gridW, gridH) * 0.05f).toInt().coerceIn(3, 6)
            val diagRadius = (outerRadius * 0.707f).toInt().coerceAtLeast(2)
            val margin = outerRadius + 2

            val ringOffsets = arrayOf(
                0 to -outerRadius,
                0 to outerRadius,
                -outerRadius to 0,
                outerRadius to 0,
                -diagRadius to -diagRadius,
                diagRadius to -diagRadius,
                -diagRadius to diagRadius,
                diagRadius to diagRadius
            )

            val candidates = mutableListOf<OpticalAnomalyPoint>()

            for (y in margin until gridH - margin) {
                val rowOff = y * gridW
                for (x in margin until gridW - margin) {
                    val idx = rowOff + x
                    val centerDiff = diffMap[idx]
                    if (centerDiff < minCoreDiff) continue
                    val onVal = onGrid[idx]
                    if (onVal < minOnLuma) continue

                    // Local 3x3 peak check to keep only exact pinpoint apex
                    var isPeak = true
                    peakLoop@ for (dy in -1..1) {
                        val r = (y + dy) * gridW
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            if (diffMap[r + x + dx] > centerDiff) {
                                isPeak = false
                                break@peakLoop
                            }
                        }
                    }
                    if (!isPeak) continue

                    // Verify 8 outer-ring neighbors did NOT spike (rejects broad flash bounce on walls)
                    var outerDiffSum = 0
                    var outerDiffMax = 0
                    var isolatedDirs = 0
                    for ((dx, dy) in ringOffsets) {
                        val od = diffMap[(y + dy) * gridW + (x + dx)]
                        outerDiffSum += od
                        if (od > outerDiffMax) outerDiffMax = od
                        if (centerDiff - od >= minRingIsolation) {
                            isolatedDirs++
                        }
                    }
                    val outerDiffMean = outerDiffSum / 8
                    val isolationContrast = centerDiff - outerDiffMean
                    if (isolatedDirs < 7 || isolationContrast < minRingIsolation || outerDiffMax > centerDiff / 2) {
                        continue
                    }

                    val normX = ((x + 0.5f) / gridW.toFloat()).coerceIn(0.02f, 0.98f)
                    val normY = ((y + 0.5f) / gridH.toFloat()).coerceIn(0.02f, 0.98f)
                    val strength = (0.88f + (isolationContrast / 160f).coerceIn(0f, 0.12f)).coerceIn(0.88f, 1.0f)

                    candidates.add(
                        OpticalAnomalyPoint(
                            normalizedX = normX,
                            normalizedY = normY,
                            intensity = strength,
                            isSpecularGlint = true,
                            signatureKind = "CAMERA_GLINT",
                            label = "Strobe Retro-Glint",
                            estimatedRangeMeters = 0f // Honest unknown monocular range
                        )
                    )
                }
            }

            // Spatial Non-Maximum Suppression (NMS)
            val sorted = candidates.sortedByDescending { it.intensity }
            val suppressed = mutableListOf<OpticalAnomalyPoint>()
            for (pt in sorted) {
                val tooClose = suppressed.any { existing ->
                    val dx = existing.normalizedX - pt.normalizedX
                    val dy = existing.normalizedY - pt.normalizedY
                    (dx * dx + dy * dy) < (0.09f * 0.09f)
                }
                if (!tooClose) {
                    suppressed.add(pt)
                    if (suppressed.size >= 4) break
                }
            }
            return suppressed
        }

        /**
         * Downsamples an oriented viewport-cropped luma plane into `gridW × gridH` using **block
         * max-pooling** so even `2 × 2` pixel camera lens pinpoints on `1280 × 720` frames are
         * preserved with 100% fidelity.
         */
        private inline fun sampleViewportAlignedMaxPoolGrid(
            width: Int,
            height: Int,
            rotationDegrees: Int,
            useFrontCamera: Boolean,
            viewportAspectRatio: Float,
            outGrid: IntArray,
            gridW: Int,
            gridH: Int,
            sampleLuma: (Int, Int) -> Int
        ): Boolean {
            return try {
                if (width < 64 || height < 64) return false

                val rot = ((rotationDegrees % 360) + 360) % 360
                val rotated90 = rot == 90 || rot == 270
                val orientedW = if (rotated90) height else width
                val orientedH = if (rotated90) width else height

                val cropL: Float
                val cropT: Float
                val cropW: Float
                val cropH: Float
                if (viewportAspectRatio <= 0.05f || viewportAspectRatio.isNaN() || viewportAspectRatio.isInfinite()) {
                    cropL = 0f
                    cropT = 0f
                    cropW = orientedW.toFloat()
                    cropH = orientedH.toFloat()
                } else {
                    val srcAspect = orientedW.toFloat() / orientedH.toFloat()
                    if (kotlin.math.abs(srcAspect - viewportAspectRatio) < 0.015f) {
                        cropL = 0f
                        cropT = 0f
                        cropW = orientedW.toFloat()
                        cropH = orientedH.toFloat()
                    } else if (srcAspect > viewportAspectRatio) {
                        val cw = (orientedH * viewportAspectRatio).coerceIn(1f, orientedW.toFloat())
                        cropL = ((orientedW - cw) * 0.5f).coerceAtLeast(0f)
                        cropT = 0f
                        cropW = cw
                        cropH = orientedH.toFloat()
                    } else {
                        val ch = (orientedW / viewportAspectRatio).coerceIn(1f, orientedH.toFloat())
                        cropL = 0f
                        cropT = ((orientedH - ch) * 0.5f).coerceAtLeast(0f)
                        cropW = orientedW.toFloat()
                        cropH = ch
                    }
                }

                // Fast path for unrotated rear-camera full-frame / viewport crop (covers 1280x720 direct pooling)
                val cellSrcW = cropW / gridW.toFloat()
                val cellSrcH = cropH / gridH.toFloat()
                val subStepsX = cellSrcW.toInt().coerceIn(1, 8)
                val subStepsY = cellSrcH.toInt().coerceIn(1, 8)
                val invOrientedW = 1f / orientedW.toFloat()
                val invOrientedH = 1f / orientedH.toFloat()
                val maxW = width - 1
                val maxH = height - 1

                for (gy in 0 until gridH) {
                    val yStart = cropT + gy * cellSrcH
                    val rowBase = gy * gridW
                    for (gx in 0 until gridW) {
                        val xStart = cropL + gx * cellSrcW
                        var blockMax = 0
                        var syIdx = 0
                        while (syIdx < subStepsY) {
                            val oy = (yStart + (syIdx + 0.5f) * (cellSrcH / subStepsY)) * invOrientedH
                            var sxIdx = 0
                            while (sxIdx < subStepsX) {
                                val mirroredOx = (xStart + (sxIdx + 0.5f) * (cellSrcW / subStepsX)) * invOrientedW
                                val rx = if (useFrontCamera) 1f - mirroredOx else mirroredOx
                                val ux: Float
                                val uy: Float
                                when (rot) {
                                    90 -> {
                                        ux = oy
                                        uy = 1f - rx
                                    }
                                    180 -> {
                                        ux = 1f - rx
                                        uy = 1f - oy
                                    }
                                    270 -> {
                                        ux = 1f - oy
                                        uy = rx
                                    }
                                    else -> {
                                        ux = rx
                                        uy = oy
                                    }
                                }
                                val sx = (ux * maxW).toInt().coerceIn(0, maxW)
                                val sy = (uy * maxH).toInt().coerceIn(0, maxH)
                                val l = sampleLuma(sx, sy)
                                if (l > blockMax) {
                                    blockMax = l
                                    if (blockMax == 255) break
                                }
                                sxIdx++
                            }
                            if (blockMax == 255) break
                            syIdx++
                        }
                        outGrid[rowBase + gx] = blockMax
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
