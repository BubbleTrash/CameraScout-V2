package com.example.util

import androidx.camera.core.ImageProxy
import com.example.data.ai.OpticalFrame
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared pure-Kotlin real-time computer vision engine operating on YUV_420_888 frames (both
 * CameraX [ImageProxy] and pure-Kotlin [OpticalFrame]) with accurate sensor-rotation +
 * `PreviewView.ScaleType.FILL_CENTER` viewport coordinate mapping.
 *
 * M4 physics upgrades:
 * 1. **Independent IR vs Glint sensitivity channels**: `irSensitivity` exclusively controls
 *    Near-IR (`IR_SIGNAL`) thresholds and suppression; `glintThreshold` exclusively controls
 *    specular dark-pocket lens glint (`CAMERA_GLINT`) thresholds and suppression.
 * 2. **Peak-first + unsaturated 2–4 px halo UV chroma sampling**: Refines to the exact local luma
 *    peak first, then inspects unsaturated surrounding `2..4 px` halo pixels so clipped `Y = 255`
 *    850 nm IR LEDs (whose core saturates to neutral white `U = V = 128`) are reliably identified
 *    by their Bayer violet/magenta optical halo while flat magenta posters and `40×40` white lamps
 *    are rejected.
 * 3. **Adaptive dark-scene 940 nm IR path**: Detects dim `Y ≈ 108` 940 nm LEDs in dark rooms
 *    (`sceneMeanLuma <= 55`) with strict pinpoint isolation.
 * 4. **Honest unknown monocular distance**: Never fabricates `1.6f * cameraZoomRatio` ranges
 *    (`estimatedRangeMeters = 0f`).
 */
object RealTimeVisionAnalyzer {

    /**
     * Maps raw sensor buffer coordinates `(rawX, rawY)` in `[0..width, 0..height]` to normalized
     * display coordinates `(normX, normY)` in `[0..1, 0..1]` accounting for CameraX sensor
     * rotation (`0`, `90`, `180`, `270`), front-camera mirroring, and optional `FILL_CENTER`
     * viewport aspect-ratio crop (`viewportAspectRatio = previewWidth / previewHeight`).
     *
     * Returns `null` when [viewportAspectRatio] > 0 and the point falls outside the cropped
     * `PreviewView` viewport.
     */
    fun mapSensorToNormalizedViewport(
        rawX: Float,
        rawY: Float,
        bufferWidth: Int,
        bufferHeight: Int,
        rotationDegrees: Int,
        useFrontCamera: Boolean,
        viewportAspectRatio: Float = 0f
    ): Pair<Float, Float>? {
        val ux = (rawX / bufferWidth.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val uy = (rawY / bufferHeight.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

        val normRot = ((rotationDegrees % 360) + 360) % 360
        val (rx, ry) = when (normRot) {
            90 -> (1f - uy) to ux
            180 -> (1f - ux) to (1f - uy)
            270 -> uy to (1f - ux)
            else -> ux to uy
        }

        val mirroredX = if (useFrontCamera) (1f - rx) else rx
        if (viewportAspectRatio <= 0.05f) {
            return mirroredX.coerceIn(0.02f, 0.98f) to ry.coerceIn(0.02f, 0.98f)
        }

        val rotated90 = normRot == 90 || normRot == 270
        val orientedW = if (rotated90) bufferHeight else bufferWidth
        val orientedH = if (rotated90) bufferWidth else bufferHeight
        return CameraFrameCaptureBuffer.projectNormalizedToFillCenterViewport(
            normX = mirroredX,
            normY = ry,
            orientedWidth = orientedW,
            orientedHeight = orientedH,
            viewportAspectRatio = viewportAspectRatio
        )
    }

    /**
     * Backwards-compatible non-null mapping to full oriented frame `[0..1, 0..1]`.
     */
    fun mapSensorToNormalizedScreen(
        rawX: Float,
        rawY: Float,
        bufferWidth: Int,
        bufferHeight: Int,
        rotationDegrees: Int,
        useFrontCamera: Boolean
    ): Pair<Float, Float> {
        return mapSensorToNormalizedViewport(
            rawX = rawX,
            rawY = rawY,
            bufferWidth = bufferWidth,
            bufferHeight = bufferHeight,
            rotationDegrees = rotationDegrees,
            useFrontCamera = useFrontCamera,
            viewportAspectRatio = 0f
        ) ?: (0.5f to 0.5f)
    }

    /**
     * Pure-Kotlin Near-IR (850nm/940nm) and specular dark-pocket lens glint analyzer operating on
     * a detached [OpticalFrame].
     */
    fun analyzeOpticalFrame(
        frame: OpticalFrame,
        irSensitivity: Float,
        glintThreshold: Float,
        isReflectionMode: Boolean = false,
        cameraZoomRatio: Float = 1.0f,
        viewportAspectRatio: Float = 0f
    ): List<OpticalAnomalyPoint> {
        val width = frame.width
        val height = frame.height
        if (width < 64 || height < 64 || frame.yPlane.isEmpty()) return emptyList()

        val yPlane = frame.yPlane
        val uPlane = frame.uPlane
        val vPlane = frame.vPlane
        val yRowStride = frame.yRowStride
        val uvRowStride = frame.uvRowStride
        val uvPixelStride = frame.uvPixelStride.coerceAtLeast(1)
        val hasUv = uPlane.isNotEmpty() && vPlane.isNotEmpty() && uvRowStride > 0

        return analyzePlanesInternal(
            width = width,
            height = height,
            rotationDegrees = frame.rotationDegrees,
            useFrontCamera = frame.isFrontCamera,
            irSensitivity = irSensitivity,
            glintThreshold = glintThreshold,
            isReflectionMode = isReflectionMode,
            viewportAspectRatio = viewportAspectRatio,
            hasUvPlanes = hasUv,
            sampleLuma = { px, py ->
                val cx = px.coerceIn(0, width - 1)
                val cy = py.coerceIn(0, height - 1)
                val idx = cy * yRowStride + cx
                if (idx in yPlane.indices) yPlane[idx].toInt() and 0xFF else 0
            },
            sampleU = { px, py ->
                val uvX = px.coerceIn(0, width - 1) / 2
                val uvY = py.coerceIn(0, height - 1) / 2
                val idx = uvY * uvRowStride + uvX * uvPixelStride
                if (idx in uPlane.indices) uPlane[idx].toInt() and 0xFF else 128
            },
            sampleV = { px, py ->
                val uvX = px.coerceIn(0, width - 1) / 2
                val uvY = py.coerceIn(0, height - 1) / 2
                val idx = uvY * uvRowStride + uvX * uvPixelStride
                if (idx in vPlane.indices) vPlane[idx].toInt() and 0xFF else 128
            }
        )
    }

    /**
     * Analyzes all 3 YUV_420_888 planes of a live CameraX [ImageProxy] using the unified M4
     * peak-first + unsaturated halo UV + dark-scene 940 nm pipeline.
     */
    fun analyzeIrAndGlintPinpoints(
        proxy: ImageProxy,
        irSensitivity: Float,
        glintThreshold: Float,
        isReflectionMode: Boolean,
        useFrontCamera: Boolean = false,
        cameraZoomRatio: Float = 1.0f,
        viewportAspectRatio: Float = 0f
    ): List<OpticalAnomalyPoint> {
        return try {
            val yPlane = proxy.planes.firstOrNull() ?: return emptyList()
            val uPlane = proxy.planes.getOrNull(1)
            val vPlane = proxy.planes.getOrNull(2)

            val yBuffer = yPlane.buffer
            val width = proxy.width
            val height = proxy.height
            if (width < 64 || height < 64) return emptyList()

            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride
            val yLimit = yBuffer.limit()

            val uBuffer = uPlane?.buffer
            val vBuffer = vPlane?.buffer
            val uRowStride = uPlane?.rowStride ?: 0
            val uPixelStride = uPlane?.pixelStride ?: 1
            val vRowStride = vPlane?.rowStride ?: 0
            val vPixelStride = vPlane?.pixelStride ?: 1
            val uLimit = uBuffer?.limit() ?: 0
            val vLimit = vBuffer?.limit() ?: 0
            val hasUv = uBuffer != null && vBuffer != null && uLimit > 0 && vLimit > 0

            analyzePlanesInternal(
                width = width,
                height = height,
                rotationDegrees = proxy.imageInfo.rotationDegrees,
                useFrontCamera = useFrontCamera,
                irSensitivity = irSensitivity,
                glintThreshold = glintThreshold,
                isReflectionMode = isReflectionMode,
                viewportAspectRatio = viewportAspectRatio,
                hasUvPlanes = hasUv,
                sampleLuma = { px, py ->
                    val cx = px.coerceIn(0, width - 1)
                    val cy = py.coerceIn(0, height - 1)
                    val idx = cy * yRowStride + cx * yPixelStride
                    if (idx in 0 until yLimit) yBuffer.get(idx).toInt() and 0xFF else 0
                },
                sampleU = { px, py ->
                    if (uBuffer == null) 128
                    else {
                        val uvX = px.coerceIn(0, width - 1) / 2
                        val uvY = py.coerceIn(0, height - 1) / 2
                        val idx = uvY * uRowStride + uvX * uPixelStride
                        if (idx in 0 until uLimit) uBuffer.get(idx).toInt() and 0xFF else 128
                    }
                },
                sampleV = { px, py ->
                    if (vBuffer == null) 128
                    else {
                        val uvX = px.coerceIn(0, width - 1) / 2
                        val uvY = py.coerceIn(0, height - 1) / 2
                        val idx = uvY * vRowStride + uvX * vPixelStride
                        if (idx in 0 until vLimit) vBuffer.get(idx).toInt() and 0xFF else 128
                    }
                }
            )
        } catch (_: Exception) {
            emptyList()
        }
    }

    private inline fun analyzePlanesInternal(
        width: Int,
        height: Int,
        rotationDegrees: Int,
        useFrontCamera: Boolean,
        irSensitivity: Float,
        glintThreshold: Float,
        isReflectionMode: Boolean,
        viewportAspectRatio: Float,
        hasUvPlanes: Boolean,
        sampleLuma: (Int, Int) -> Int,
        sampleU: (Int, Int) -> Int,
        sampleV: (Int, Int) -> Int
    ): List<OpticalAnomalyPoint> {
        val irSens = irSensitivity.coerceIn(0f, 1f)
        val glintSens = glintThreshold.coerceIn(0f, 1f)
        val irEnabled = !isReflectionMode && irSens > 0.05f
        val glintEnabled = glintSens > 0.05f
        if (!irEnabled && !glintEnabled) return emptyList()

        // 1. Coarse global scene brightness & whiteout check
        var globalSum = 0L
        var globalCount = 0
        var clippedCount = 0
        val coarseStepX = (width / 16).coerceAtLeast(8)
        val coarseStepY = (height / 16).coerceAtLeast(8)
        var cy = coarseStepY
        while (cy < height - coarseStepY) {
            var cx = coarseStepX
            while (cx < width - coarseStepX) {
                val l = sampleLuma(cx, cy)
                globalSum += l
                globalCount++
                if (l >= 242) clippedCount++
                cx += coarseStepX
            }
            cy += coarseStepY
        }
        val sceneMeanLuma = if (globalCount > 0) (globalSum / globalCount).toInt() else 120
        val clippedRatio = if (globalCount > 0) clippedCount.toFloat() / globalCount.toFloat() else 0f
        if (clippedRatio > 0.65f || sceneMeanLuma > 232) {
            return emptyList()
        }

        val isDarkScene = sceneMeanLuma <= 55

        // 2. Independent IR vs Glint thresholds
        val irMinCoreLuma = (242f - irSens * 28f).toInt().coerceIn(210, 244)
        val irMinRingContrast = (82f - irSens * 30f).toInt().coerceIn(48, 84)
        val irMinDirectionalDrop = (58f - irSens * 22f).toInt().coerceIn(34, 60)

        // Adaptive dark-scene path for attenuated 940nm night-vision IR LEDs (Y ≈ 95..140)
        val darkIrMinCoreLuma = (114f - irSens * 34f).toInt().coerceIn(76, 114)
        val darkIrMinContrast = (54f - irSens * 18f).toInt().coerceIn(34, 56)
        val darkIrMinDrop = (40f - irSens * 14f).toInt().coerceIn(24, 42)

        val glintMinCoreLuma = (248f - glintSens * 24f).toInt().coerceIn(220, 248)
        val glintMinRingContrast = (88f - glintSens * 30f).toInt().coerceIn(56, 88)
        val glintMinDirectionalDrop = (64f - glintSens * 22f).toInt().coerceIn(40, 64)

        val preFilterLuma = min(
            if (irEnabled) {
                if (isDarkScene) darkIrMinCoreLuma - 12 else irMinCoreLuma - 22
            } else {
                256
            },
            if (glintEnabled) glintMinCoreLuma - 12 else 256
        ).coerceAtLeast(60)

        val minDim = min(width, height)
        val radiusOuter = (minDim * 0.032f).toInt().coerceIn(7, 22)
        val radiusMid = min((radiusOuter / 2).coerceAtLeast(3), 8)
        val diagOuter = (radiusOuter * 0.707f).toInt().coerceAtLeast(5)

        // Fine stride (2–3 px) so 3–6 px IR LEDs and 2–4 px lens glints are never skipped
        val step = (minDim / 240).coerceIn(2, 3)
        val marginX = (width * 0.04f).toInt().coerceAtLeast(radiusOuter + 3)
        val marginY = (height * 0.04f).toInt().coerceAtLeast(radiusOuter + 3)

        val dirOffsets = arrayOf(
            0 to -radiusOuter,
            0 to radiusOuter,
            -radiusOuter to 0,
            radiusOuter to 0,
            -diagOuter to -diagOuter,
            diagOuter to -diagOuter,
            -diagOuter to diagOuter,
            diagOuter to diagOuter
        )

        val haloOffsets = arrayOf(
            2 to 0, -2 to 0, 0 to 2, 0 to -2,
            3 to 0, -3 to 0, 0 to 3, 0 to -3,
            2 to 2, -2 to 2, 2 to -2, -2 to -2,
            4 to 0, -4 to 0, 0 to 4, 0 to -4,
            3 to 3, -3 to 3, 3 to -3, -3 to -3
        )

        val rawCandidates = mutableListOf<OpticalAnomalyPoint>()

        var y = marginY
        while (y < height - marginY) {
            var x = marginX
            while (x < width - marginX) {
                val rawLuma = sampleLuma(x, y)
                if (rawLuma < preFilterLuma) {
                    x += step
                    continue
                }

                // Step 1: Peak-first refinement within fine neighborhood BEFORE chroma sampling
                var bestX = x
                var bestY = y
                var bestLuma = rawLuma
                val searchRadius = step
                for (dy in -searchRadius..searchRadius) {
                    for (dx in -searchRadius..searchRadius) {
                        if (dx == 0 && dy == 0) continue
                        val nl = sampleLuma(x + dx, y + dy)
                        if (nl > bestLuma) {
                            bestLuma = nl
                            bestX = x + dx
                            bestY = y + dy
                        }
                    }
                }

                if (bestX < marginX || bestX >= width - marginX || bestY < marginY || bestY >= height - marginY) {
                    x += step
                    continue
                }

                // Measure outer 8-direction ring luma and chroma background
                var outerSum = 0
                var outerMax = 0
                var outerMin = 255
                var outerChromaSum = 0
                var outerMagentaCount = 0
                for ((dx, dy) in dirOffsets) {
                    val ox = bestX + dx
                    val oy = bestY + dy
                    val ol = sampleLuma(ox, oy)
                    outerSum += ol
                    if (ol > outerMax) outerMax = ol
                    if (ol < outerMin) outerMin = ol
                    if (hasUvPlanes) {
                        val ou = (sampleU(ox, oy) - 128).coerceAtLeast(0)
                        val ov = (sampleV(ox, oy) - 128).coerceAtLeast(0)
                        outerChromaSum += ou + ov
                        if (ou >= 5 && ov >= 7) {
                            outerMagentaCount++
                        }
                    }
                }
                val outerMean = outerSum / 8
                val outerMeanChroma = outerChromaSum / 8

                // Reject wide lamps, windows, and broad specular strips via mid-ring sharpness
                var midBrightCount = 0
                val midThresh = (bestLuma - max(14, (bestLuma - outerMean) / 4)).coerceAtLeast(outerMean + 20)
                if (sampleLuma(bestX, bestY - radiusMid) >= midThresh) midBrightCount++
                if (sampleLuma(bestX, bestY + radiusMid) >= midThresh) midBrightCount++
                if (sampleLuma(bestX - radiusMid, bestY) >= midThresh) midBrightCount++
                if (sampleLuma(bestX + radiusMid, bestY) >= midThresh) midBrightCount++
                if (midBrightCount >= 2) {
                    x += step
                    continue
                }

                // Step 2: Evaluate Near-IR UV chroma BOTH at peak AND across unsaturated 2..4 px halo
                // Always evaluated when UV planes exist so magenta Near-IR LEDs are never misclassified
                // as neutral-white specular lens glints when irSensitivity is zero.
                var isNearIrMagenta = false
                var irChromaBoost = 0
                if (hasUvPlanes) {
                    val cuDelta = sampleU(bestX, bestY) - 128
                    val cvDelta = sampleV(bestX, bestY) - 128
                    val centerChroma = cuDelta.coerceAtLeast(0) + cvDelta.coerceAtLeast(0)
                    val centerIsMagenta = cvDelta >= 7 && cuDelta >= 4 && centerChroma >= 14

                    var haloMagentaHits = 0
                    var bestHaloChroma = if (centerIsMagenta) centerChroma else 0
                    for ((hxOff, hyOff) in haloOffsets) {
                        val hx = bestX + hxOff
                        val hy = bestY + hyOff
                        val hl = sampleLuma(hx, hy)
                        // Unsaturated halo ring around clipped Y=255 850nm LEDs preserves Bayer magenta
                        if (hl in (outerMean + 12)..246) {
                            val hu = sampleU(hx, hy) - 128
                            val hv = sampleV(hx, hy) - 128
                            val hChroma = hu.coerceAtLeast(0) + hv.coerceAtLeast(0)
                            if (hv >= 7 && hu >= 4 && hChroma >= 14) {
                                haloMagentaHits++
                                if (hChroma > bestHaloChroma) bestHaloChroma = hChroma
                            }
                        }
                    }

                    // Require localized chroma contrast over a neutral outer ring (rejects flat magenta posters
                    // AND glossy purple/magenta colored objects such as vinyl gym weights reflecting room lights).
                    val chromaContrast = bestHaloChroma - outerMeanChroma
                    val neutralOuterSurface = outerMagentaCount <= 2 && outerMeanChroma <= 12
                    if (neutralOuterSurface && (centerIsMagenta || haloMagentaHits >= 2) && chromaContrast >= 10) {
                        isNearIrMagenta = true
                        irChromaBoost = (chromaContrast / 2).coerceIn(6, 22)
                    }
                }

                // Step 3: Evaluate independent IR vs Glint classification
                var matchedKind: String? = null
                var matchedLabel = ""
                var matchedStrength = 0f

                if (irEnabled) {
                    val effectiveIrLuma = (bestLuma + irChromaBoost).coerceAtMost(255)
                    val irContrast = effectiveIrLuma - outerMean
                    var irSteepDrops = 0
                    var darkSteepDrops = 0
                    for ((dx, dy) in dirOffsets) {
                        val ol = sampleLuma(bestX + dx, bestY + dy)
                        if (effectiveIrLuma - ol >= irMinDirectionalDrop) irSteepDrops++
                        if (effectiveIrLuma - ol >= darkIrMinDrop) darkSteepDrops++
                    }

                    val brightIrPass = isNearIrMagenta &&
                        effectiveIrLuma >= irMinCoreLuma &&
                        irContrast >= irMinRingContrast &&
                        irSteepDrops >= 7 &&
                        outerMax <= (irMinCoreLuma - irMinDirectionalDrop).coerceIn(120, 200)

                    val dark940nmIrPass = isDarkScene &&
                        effectiveIrLuma >= darkIrMinCoreLuma &&
                        irContrast >= darkIrMinContrast &&
                        darkSteepDrops >= 7 &&
                        outerMean <= 42 &&
                        outerMax <= 68 &&
                        (isNearIrMagenta || (bestLuma >= outerMean * 2 + 35 && bestLuma - outerMax >= 35))

                    if (brightIrPass || dark940nmIrPass) {
                        matchedKind = "IR_SIGNAL"
                        matchedLabel = if (isNearIrMagenta) "850nm IR Emitter" else "940nm Dark-IR Emitter"
                        val lumaFactor = if (brightIrPass) effectiveIrLuma / 255f else (effectiveIrLuma / 140f).coerceIn(0.65f, 0.96f)
                        matchedStrength = (lumaFactor * 0.56f +
                            (irContrast / 140f).coerceIn(0f, 1f) * 0.34f +
                            (if (isNearIrMagenta) 0.10f else 0.06f)).coerceIn(0.84f, 1.0f)
                    }
                }

                if (matchedKind == null && glintEnabled && !isNearIrMagenta) {
                    val glintContrast = bestLuma - outerMean
                    var glintSteepDrops = 0
                    for ((dx, dy) in dirOffsets) {
                        val ol = sampleLuma(bestX + dx, bestY + dy)
                        if (bestLuma - ol >= glintMinDirectionalDrop) glintSteepDrops++
                    }
                    val maxAllowedGlintOuter = (glintMinCoreLuma - glintMinDirectionalDrop).coerceIn(115, 195)
                    val hasDarkLensPocket = outerMin <= 84 &&
                        outerMean <= 128 &&
                        glintContrast >= max(glintMinRingContrast, 72)

                    if (bestLuma >= glintMinCoreLuma &&
                        glintSteepDrops >= 7 &&
                        outerMax <= maxAllowedGlintOuter &&
                        hasDarkLensPocket
                    ) {
                        matchedKind = "CAMERA_GLINT"
                        matchedLabel = "Lens Glint"
                        matchedStrength = ((bestLuma / 255f) * 0.58f +
                            (glintContrast / 150f).coerceIn(0f, 1f) * 0.36f +
                            0.04f).coerceIn(0.84f, 1.0f)
                    }
                }

                if (matchedKind != null) {
                    val mapped = mapSensorToNormalizedViewport(
                        rawX = bestX.toFloat(),
                        rawY = bestY.toFloat(),
                        bufferWidth = width,
                        bufferHeight = height,
                        rotationDegrees = rotationDegrees,
                        useFrontCamera = useFrontCamera,
                        viewportAspectRatio = viewportAspectRatio
                    )
                    if (mapped != null) {
                        val (normX, normY) = mapped
                        rawCandidates.add(
                            OpticalAnomalyPoint(
                                normalizedX = normX,
                                normalizedY = normY,
                                intensity = matchedStrength,
                                isSpecularGlint = matchedKind == "CAMERA_GLINT",
                                signatureKind = matchedKind,
                                label = matchedLabel,
                                estimatedRangeMeters = 0f // Honest unknown monocular range
                            )
                        )
                    }
                }
                x += step
            }
            y += step
        }

        // Spatial Non-Maximum Suppression (NMS)
        val sorted = rawCandidates.sortedByDescending { it.intensity }
        val suppressed = mutableListOf<OpticalAnomalyPoint>()
        for (pt in sorted) {
            val tooClose = suppressed.any { existing ->
                val dx = existing.normalizedX - pt.normalizedX
                val dy = existing.normalizedY - pt.normalizedY
                (dx * dx + dy * dy) < (0.08f * 0.08f)
            }
            if (!tooClose) {
                suppressed.add(pt)
                if (suppressed.size >= 4) break
            }
        }
        return suppressed
    }
}

/**
 * Lightweight 30 FPS spatial motion anchor operating on CameraX YUV frames.
 *
 * IMPORTANT: Tracks produced here are strictly low-level spatial contours used by
 * [LiveObjectFusionEngine] to stabilize and smooth already-verified Gemini AI Vision bounding
 * boxes during gentle camera pan/tilt — they are NEVER displayed standalone as device detections.
 */
class OmniShapeTracker {

    private data class ActiveTrack(
        val id: Int,
        var xMin: Float,
        var yMin: Float,
        var xMax: Float,
        var yMax: Float,
        var shapeProfile: String,
        var confidence: Int,
        var hasDarkCore: Boolean,
        var framesSeen: Int,
        var missedFrames: Int
    ) {
        val cx: Float get() = (xMin + xMax) * 0.5f
        val cy: Float get() = (yMin + yMax) * 0.5f
    }

    private var nextTrackId = 1
    private val activeTracks = mutableListOf<ActiveTrack>()

    @Synchronized
    fun processFrame(
        proxy: ImageProxy,
        useFrontCamera: Boolean,
        roomName: String,
        cameraZoomRatio: Float = 1.0f,
        viewportAspectRatio: Float = 0f
    ): List<AiRecognizedDevice> {
        return try {
            val plane = proxy.planes.firstOrNull() ?: return emptyList()
            val buffer = plane.buffer
            val width = proxy.width
            val height = proxy.height
            if (width < 64 || height < 64) return emptyList()

            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val limit = buffer.limit()
            val rotation = proxy.imageInfo.rotationDegrees

            fun sampleY(px: Int, py: Int): Int {
                val x = px.coerceIn(0, width - 1)
                val y = py.coerceIn(0, height - 1)
                val idx = y * rowStride + x * pixelStride
                return if (idx in 0 until limit) buffer.get(idx).toInt() and 0xFF else 0
            }

            val gridN = 12
            val active = Array(gridN) { BooleanArray(gridN) }
            val cellGx = Array(gridN) { IntArray(gridN) }
            val cellGy = Array(gridN) { IntArray(gridN) }
            val cellRange = Array(gridN) { IntArray(gridN) }
            val cellDarkCore = Array(gridN) { BooleanArray(gridN) }

            val sensorCols = 12
            val sensorRows = 12
            val cW = width / sensorCols
            val cH = height / sensorRows
            val step = (min(cW, cH) / 3).coerceAtLeast(3)

            for (sr in 1 until sensorRows - 1) {
                for (sc in 1 until sensorCols - 1) {
                    var sumGx = 0
                    var sumGy = 0
                    var count = 0
                    var minL = 255
                    var maxL = 0
                    val sx0 = sc * cW
                    val sy0 = sr * cH
                    for (y in sy0 until (sy0 + cH) step step) {
                        for (x in sx0 until (sx0 + cW) step step) {
                            val v = sampleY(x, y)
                            if (v < minL) minL = v
                            if (v > maxL) maxL = v
                            sumGx += abs(sampleY(x + step, y) - v)
                            sumGy += abs(sampleY(x, y + step) - v)
                            count++
                        }
                    }
                    if (count == 0) continue
                    val gx = sumGx / count
                    val gy = sumGy / count
                    val dyn = maxL - minL
                    val centerL = sampleY(sx0 + cW / 2, sy0 + cH / 2)
                    val hasDarkAperture = centerL <= 48 && maxL >= 145

                    if ((gx + gy) >= 38 && dyn >= 70) {
                        val mapped = RealTimeVisionAnalyzer.mapSensorToNormalizedViewport(
                            rawX = (sx0 + cW * 0.5f),
                            rawY = (sy0 + cH * 0.5f),
                            bufferWidth = width,
                            bufferHeight = height,
                            rotationDegrees = rotation,
                            useFrontCamera = useFrontCamera,
                            viewportAspectRatio = viewportAspectRatio
                        ) ?: continue
                        val (nx, ny) = mapped
                        val gc = (nx * gridN).toInt().coerceIn(0, gridN - 1)
                        val gr = (ny * gridN).toInt().coerceIn(0, gridN - 1)
                        active[gr][gc] = true
                        val rotated90 = ((rotation % 180) + 180) % 180 == 90
                        cellGx[gr][gc] = max(cellGx[gr][gc], if (rotated90) gy else gx)
                        cellGy[gr][gc] = max(cellGy[gr][gc], if (rotated90) gx else gy)
                        cellRange[gr][gc] = max(cellRange[gr][gc], dyn)
                        if (hasDarkAperture) cellDarkCore[gr][gc] = true
                    }
                }
            }

            val visited = Array(gridN) { BooleanArray(gridN) }
            data class ClusterBox(
                val xMin: Float,
                val yMin: Float,
                val xMax: Float,
                val yMax: Float,
                val score: Int,
                val hasDarkCore: Boolean,
                val avgGradX: Int,
                val avgGradY: Int
            )

            val clusters = mutableListOf<ClusterBox>()
            val queue = ArrayDeque<Pair<Int, Int>>()

            for (r in 0 until gridN) {
                for (c in 0 until gridN) {
                    if (!active[r][c] || visited[r][c]) continue
                    var minC = c
                    var maxC = c
                    var minR = r
                    var maxR = r
                    var totalEnergy = 0
                    var cellCount = 0
                    var sumGx = 0
                    var sumGy = 0
                    var anyDarkCore = false

                    visited[r][c] = true
                    queue.addLast(r to c)

                    while (queue.isNotEmpty()) {
                        val (cr, cc) = queue.removeFirst()
                        if (cc < minC) minC = cc
                        if (cc > maxC) maxC = cc
                        if (cr < minR) minR = cr
                        if (cr > maxR) maxR = cr
                        val e = cellGx[cr][cc] + cellGy[cr][cc] + (cellRange[cr][cc] / 3)
                        totalEnergy += e
                        sumGx += cellGx[cr][cc]
                        sumGy += cellGy[cr][cc]
                        if (cellDarkCore[cr][cc]) anyDarkCore = true
                        cellCount++

                        for (dr in -1..1) {
                            for (dc in -1..1) {
                                if (dr == 0 && dc == 0) continue
                                val nr = cr + dr
                                val nc = cc + dc
                                if (nr in 0 until gridN && nc in 0 until gridN &&
                                    active[nr][nc] && !visited[nr][nc]
                                ) {
                                    visited[nr][nc] = true
                                    queue.addLast(nr to nc)
                                }
                            }
                        }
                    }

                    if (cellCount > 32) continue

                    val pad = 0.015f
                    val xMin = ((minC.toFloat() / gridN) - pad).coerceIn(0.03f, 0.86f)
                    val yMin = ((minR.toFloat() / gridN) - pad).coerceIn(0.05f, 0.84f)
                    val xMax = (((maxC + 1).toFloat() / gridN) + pad).coerceIn(xMin + 0.08f, 0.97f)
                    val yMax = (((maxR + 1).toFloat() / gridN) + pad).coerceIn(yMin + 0.08f, 0.95f)
                    val avgScore = (totalEnergy / cellCount.coerceAtLeast(1)) + if (anyDarkCore) 14 else 0

                    clusters.add(
                        ClusterBox(
                            xMin = xMin,
                            yMin = yMin,
                            xMax = xMax,
                            yMax = yMax,
                            score = avgScore,
                            hasDarkCore = anyDarkCore,
                            avgGradX = sumGx / cellCount.coerceAtLeast(1),
                            avgGradY = sumGy / cellCount.coerceAtLeast(1)
                        )
                    )
                }
            }

            val topClusters = clusters.sortedByDescending { it.score }.take(3)
            val updated = mutableListOf<ActiveTrack>()
            val matchedTrackIds = mutableSetOf<Int>()

            for (cl in topClusters) {
                val cx = (cl.xMin + cl.xMax) * 0.5f
                val cy = (cl.yMin + cl.yMax) * 0.5f
                val boxW = (cl.xMax - cl.xMin).coerceAtLeast(0.05f)
                val boxH = (cl.yMax - cl.yMin).coerceAtLeast(0.05f)
                val aspect = boxW / boxH

                val shapeLabel = when {
                    cl.hasDarkCore && aspect in 0.72f..1.35f -> "Circular Lens / Dome Profile"
                    aspect >= 1.42f || cl.avgGradX > cl.avgGradY * 1.45f -> "Wide Grille / Housing Profile"
                    aspect <= 0.72f -> "Vertical Module Profile"
                    else -> "Compact Rect Contour"
                }
                val conf = (45 + (cl.score / 4)).coerceIn(45, 78)

                val match = activeTracks
                    .filter { it.id !in matchedTrackIds }
                    .minByOrNull { hypot(it.cx - cx, it.cy - cy) }
                    ?.takeIf { hypot(it.cx - cx, it.cy - cy) <= 0.20f }

                if (match != null) {
                    matchedTrackIds.add(match.id)
                    match.xMin = match.xMin * 0.72f + cl.xMin * 0.28f
                    match.yMin = match.yMin * 0.72f + cl.yMin * 0.28f
                    match.xMax = match.xMax * 0.72f + cl.xMax * 0.28f
                    match.yMax = match.yMax * 0.72f + cl.yMax * 0.28f
                    match.shapeProfile = shapeLabel
                    match.confidence = (match.confidence * 0.7f + conf * 0.3f).roundToInt()
                    match.hasDarkCore = cl.hasDarkCore
                    match.framesSeen = (match.framesSeen + 1).coerceAtMost(120)
                    match.missedFrames = 0
                    updated.add(match)
                } else {
                    val created = ActiveTrack(
                        id = nextTrackId++,
                        xMin = cl.xMin,
                        yMin = cl.yMin,
                        xMax = cl.xMax,
                        yMax = cl.yMax,
                        shapeProfile = shapeLabel,
                        confidence = conf,
                        hasDarkCore = cl.hasDarkCore,
                        framesSeen = 1,
                        missedFrames = 0
                    )
                    matchedTrackIds.add(created.id)
                    updated.add(created)
                }
            }

            for (old in activeTracks) {
                if (old.id !in matchedTrackIds && old.framesSeen >= 3 && old.missedFrames < 2) {
                    old.missedFrames += 1
                    updated.add(old)
                }
            }

            activeTracks.clear()
            activeTracks.addAll(updated)

            activeTracks.filter { it.framesSeen >= 4 }.map { tr ->
                AiRecognizedDevice(
                    objectName = "Motion Anchor #${tr.id}",
                    concealmentHost = roomName,
                    threatLevel = "LOW",
                    confidence = tr.confidence,
                    explanation = "30 FPS spatial motion anchor for verified AI boxes.",
                    mitigationStep = "Hold steady for AI Vision confirmation.",
                    boxCenterX = tr.cx.coerceIn(0.05f, 0.95f),
                    boxCenterY = tr.cy.coerceIn(0.05f, 0.95f),
                    boxXMin = tr.xMin,
                    boxYMin = tr.yMin,
                    boxXMax = tr.xMax,
                    boxYMax = tr.yMax,
                    trackingId = tr.id,
                    isLiveTracked = true,
                    shapeProfile = tr.shapeProfile,
                    estimatedRangeMeters = 0f,
                    hasDarkApertureCore = tr.hasDarkCore
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
