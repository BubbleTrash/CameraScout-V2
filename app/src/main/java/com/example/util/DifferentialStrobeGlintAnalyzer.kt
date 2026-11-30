package com.example.util

import androidx.camera.core.ImageProxy
import com.example.data.model.OpticalAnomalyPoint
import kotlin.math.max
import kotlin.math.min

/**
 * Differential Torch-Strobe Retro-Reflective Glint Analyzer.
 *
 * When the phone's flashlight strobe alternates ON and OFF:
 * - Static ambient lights (lamps, windows, white walls) remain constant across OFF and ON frames.
 * - Broad flashlight reflections on nearby flat surfaces raise an entire neighborhood uniformly.
 * - True camera lenses act as on-axis retro-reflectors: they spike sharply at a single pinpoint
 *   on the torch-ON frame relative to the immediately preceding torch-OFF frame.
 *
 * Uses two pre-allocated `96 x 96` viewport-aligned luminance grids (zero per-frame bitmap
 * allocations), global auto-exposure (AE) delta compensation, and a 3x3 hand-jitter tolerance
 * neighborhood before verifying 8-direction pinpoint isolation on the residual difference map.
 */
class DifferentialStrobeGlintAnalyzer(
    private val gridWidth: Int = 96,
    private val gridHeight: Int = 96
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
     * Ingests a live CameraX YUV_420_888 [proxy] during active strobe operation.
     *
     * - On torch-OFF frames (`isTorchOn == false`), updates the reference dark baseline grid and
     *   returns `null` (caller may keep/decay existing tracks without firing false static glints).
     * - On torch-ON frames (`isTorchOn == true`) with a fresh OFF baseline (`<= 900ms` old),
     *   computes AE-compensated differential retro-reflective glints and returns them.
     * - Returns `null` if no fresh OFF baseline is available yet (allowing graceful fallback).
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
        if (sensitivity <= 0.05f) return emptyList()
        if (lastOffFrontCamera != useFrontCamera) {
            reset()
            lastOffFrontCamera = useFrontCamera
        }

        val targetGrid = if (isTorchOn) scratchOnGrid else scratchOffGrid
        val sampled = sampleViewportAlignedLumaGrid(
            proxy = proxy,
            useFrontCamera = useFrontCamera,
            viewportAspectRatio = viewportAspectRatio,
            outGrid = targetGrid,
            gridW = gridWidth,
            gridH = gridHeight
        )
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
        private const val MAX_PAIR_AGE_MS = 900L

        /**
         * Pure, deterministic differential strobe comparison on two `gridW x gridH` luminance grids
         * (`0..255`). Compensates for global AE shift and 1-cell hand jitter, then enforces
         * 8-direction outer-ring isolation on the differential spike map so only pinpoint
         * retro-reflective camera lenses pass.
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

            // 2. Build jitter-tolerant local differential map:
            // Compare ON pixel against the 3x3 max of the OFF frame so slight hand shake along
            // high-contrast walls/doorframes cannot produce phantom positive spikes.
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
                    val compensatedDiff = (onVal - localOffMax - globalDelta).coerceAtLeast(0)
                    diffMap[idx] = compensatedDiff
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
                    val strength = (0.86f + (isolationContrast / 180f).coerceIn(0f, 0.14f)).coerceIn(0.86f, 1.0f)
                    val estRange = (1.8f * cameraZoomRatio.coerceAtLeast(1f)).coerceIn(0.4f, 12.0f)

                    candidates.add(
                        OpticalAnomalyPoint(
                            normalizedX = normX,
                            normalizedY = normY,
                            intensity = strength,
                            isSpecularGlint = true,
                            signatureKind = "CAMERA_GLINT",
                            label = "Strobe Retro-Glint",
                            estimatedRangeMeters = estRange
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

        private fun sampleViewportAlignedLumaGrid(
            proxy: ImageProxy,
            useFrontCamera: Boolean,
            viewportAspectRatio: Float,
            outGrid: IntArray,
            gridW: Int,
            gridH: Int
        ): Boolean {
            return try {
                val yPlane = proxy.planes.firstOrNull() ?: return false
                val buffer = yPlane.buffer
                val width = proxy.width
                val height = proxy.height
                if (width < 64 || height < 64) return false

                val rowStride = yPlane.rowStride
                val pixelStride = yPlane.pixelStride
                val limit = buffer.limit()
                val rot = ((proxy.imageInfo.rotationDegrees % 360) + 360) % 360
                val rotated90 = rot == 90 || rot == 270
                val orientedW = if (rotated90) height else width
                val orientedH = if (rotated90) width else height

                val cropRect = CameraFrameCaptureBuffer.computeFillCenterCropRect(
                    sourceWidth = orientedW,
                    sourceHeight = orientedH,
                    viewportAspectRatio = viewportAspectRatio
                )
                val cropL = cropRect.left.toFloat()
                val cropT = cropRect.top.toFloat()
                val cropW = max(1, cropRect.width()).toFloat()
                val cropH = max(1, cropRect.height()).toFloat()

                for (gy in 0 until gridH) {
                    val vNormY = (gy + 0.5f) / gridH.toFloat()
                    val orientedY = (cropT + vNormY * cropH) / orientedH.toFloat()
                    val rowBase = gy * gridW
                    for (gx in 0 until gridW) {
                        val vNormX = (gx + 0.5f) / gridW.toFloat()
                        val mirroredOrientedX = (cropL + vNormX * cropW) / orientedW.toFloat()
                        val rx = if (useFrontCamera) 1f - mirroredOrientedX else mirroredOrientedX
                        val ry = orientedY

                        // Inverse rotation back to raw sensor buffer normalized coords
                        val (ux, uy) = when (rot) {
                            90 -> ry to (1f - rx)
                            180 -> (1f - rx) to (1f - ry)
                            270 -> (1f - ry) to rx
                            else -> rx to ry
                        }
                        val sx = (ux * (width - 1)).toInt().coerceIn(0, width - 1)
                        val sy = (uy * (height - 1)).toInt().coerceIn(0, height - 1)
                        val idx = sy * rowStride + sx * pixelStride
                        outGrid[rowBase + gx] = if (idx in 0 until limit) buffer.get(idx).toInt() and 0xFF else 0
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
