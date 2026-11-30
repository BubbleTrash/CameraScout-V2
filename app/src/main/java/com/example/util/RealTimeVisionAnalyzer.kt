package com.example.util

import androidx.camera.core.ImageProxy
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared pure-Kotlin real-time computer vision engine operating on CameraX YUV_420_888 frames with
 * accurate sensor-rotation + `PreviewView.ScaleType.FILL_CENTER` viewport coordinate mapping.
 *
 * Combines:
 * 1. Fine-stride Multi-Plane (Y + U/V) Specular Camera Lens Glint & 850nm/940nm Near-IR Pinpoint
 *    Detector (works in both lit rooms and dark scenes while rejecting walls and ceiling lamps).
 * 2. Lightweight 30 FPS spatial motion anchor (`OmniShapeTracker`) used strictly by
 *    [LiveObjectFusionEngine] to gently smooth AI-verified bounding boxes (never emitted as
 *    standalone unverified device detections).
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
     * Analyzes all 3 YUV_420_888 planes (Y luminance + U/V chrominance) at fine pixel stride using
     * an 8-direction ring isolation filter + Near-IR violet/magenta Bayer chroma shift detector +
     * dark lens-barrel pocket verification.
     *
     * Fixes two major historical issues:
     * - Works in normally lit rooms (no longer shuts off when pointing at a camera on a white wall).
     * - Scans at fine stride (~3–6px instead of ~25–40px) so 3–8px security-camera IR LED dots and
     *   lens pinpoints are never skipped between grid lines, while rejecting wide ceiling lamps and
     *   plain painted wall glare.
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
            val activeSens = (if (isReflectionMode) glintThreshold else maxOf(irSensitivity, glintThreshold))
                .coerceIn(0f, 1f)
            if (activeSens <= 0.05f) return emptyList()

            val yPlane = proxy.planes.firstOrNull() ?: return emptyList()
            val uPlane = proxy.planes.getOrNull(1)
            val vPlane = proxy.planes.getOrNull(2)

            val yBuffer = yPlane.buffer
            val width = proxy.width
            val height = proxy.height
            if (width < 64 || height < 64) return emptyList()

            val rowStride = yPlane.rowStride
            val pixelStride = yPlane.pixelStride
            val limit = yBuffer.limit()
            val rotation = proxy.imageInfo.rotationDegrees

            fun sampleLuma(px: Int, py: Int): Int {
                val cx = px.coerceIn(0, width - 1)
                val cy = py.coerceIn(0, height - 1)
                val idx = cy * rowStride + cx * pixelStride
                return if (idx in 0 until limit) yBuffer.get(idx).toInt() and 0xFF else 0
            }

            // Near-IR (850nm/940nm) LEDs produce a distinct violet/magenta UV chroma shift
            // (elevated U and V channels) through smartphone Bayer filters vs neutral white lights.
            fun sampleIrChromaSignature(px: Int, py: Int): Pair<Int, Boolean> {
                if (uPlane == null || vPlane == null) return 0 to false
                return try {
                    val uvX = (px.coerceIn(0, width - 1)) / 2
                    val uvY = (py.coerceIn(0, height - 1)) / 2
                    val uIdx = uvY * uPlane.rowStride + uvX * uPlane.pixelStride
                    val vIdx = uvY * vPlane.rowStride + uvX * vPlane.pixelStride
                    val uVal = if (uIdx in 0 until uPlane.buffer.limit()) uPlane.buffer.get(uIdx).toInt() and 0xFF else 128
                    val vVal = if (vIdx in 0 until vPlane.buffer.limit()) vPlane.buffer.get(vIdx).toInt() and 0xFF else 128
                    val uDelta = uVal - 128
                    val vDelta = vVal - 128
                    // True 850nm/940nm Bayer bleed shifts toward magenta/purple (+V and +U)
                    val isNearIrMagenta = vDelta >= 7 && uDelta >= 4 && (uDelta + vDelta) >= 14
                    val boost = if (isNearIrMagenta) ((uDelta + vDelta) / 2).coerceIn(6, 22) else 0
                    boost to isNearIrMagenta
                } catch (_: Exception) {
                    0 to false
                }
            }

            // 1. Only reject completely clipped / blown-out whiteout frames (allow lit rooms & white walls!)
            var globalSum = 0L
            var globalCount = 0
            var clippedCount = 0
            val coarseStepX = (width / 16).coerceAtLeast(8)
            val coarseStepY = (height / 16).coerceAtLeast(8)
            for (y in coarseStepY until height - coarseStepY step coarseStepY) {
                for (x in coarseStepX until width - coarseStepX step coarseStepX) {
                    val l = sampleLuma(x, y)
                    globalSum += l
                    globalCount++
                    if (l >= 242) clippedCount++
                }
            }
            val sceneMeanLuma = if (globalCount > 0) (globalSum / globalCount).toInt() else 120
            val clippedRatio = if (globalCount > 0) clippedCount.toFloat() / globalCount.toFloat() else 0f
            if (clippedRatio > 0.65f || sceneMeanLuma > 232) {
                return emptyList()
            }

            // 2. Fine-stride pinpoint isolation thresholds
            val minCoreLuma = (248f - activeSens * 22f).toInt().coerceIn(224, 248)
            val minRingContrast = (86f - activeSens * 30f).toInt().coerceIn(54, 88)
            val minDirectionalDrop = (62f - activeSens * 22f).toInt().coerceIn(38, 64)
            val maxAllowedOuterLuma = (minCoreLuma - minDirectionalDrop).coerceIn(120, 198)

            val minDim = min(width, height)
            val radiusOuter = (minDim * 0.036f).toInt().coerceIn(7, 22)
            val radiusMid = (radiusOuter / 2).coerceAtLeast(3)
            val diagOuter = (radiusOuter * 0.707f).toInt().coerceAtLeast(5)

            // Fine stride (~3-6 px) so 3-8 px IR LED dots and lens glints are never stepped over
            val step = (minDim / 96).coerceIn(2, 6)
            val marginX = (width * 0.05f).toInt().coerceAtLeast(radiusOuter + 2)
            val marginY = (height * 0.05f).toInt().coerceAtLeast(radiusOuter + 2)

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

            val rawCandidates = mutableListOf<OpticalAnomalyPoint>()

            var y = marginY
            while (y < height - marginY) {
                var x = marginX
                while (x < width - marginX) {
                    val rawLuma = sampleLuma(x, y)
                    if (rawLuma < minCoreLuma - 18) {
                        x += step
                        continue
                    }

                    val (irBoost, isNearIrMagenta) = sampleIrChromaSignature(x, y)
                    val effectiveCenterLuma = (rawLuma + irBoost).coerceAtMost(255)
                    if (effectiveCenterLuma < minCoreLuma) {
                        x += step
                        continue
                    }

                    // Refine to local 3x3 peak within stride neighborhood
                    var bestX = x
                    var bestY = y
                    var bestLuma = rawLuma
                    if (step >= 3) {
                        for (dy in -1..1) {
                            for (dx in -1..1) {
                                if (dx == 0 && dy == 0) continue
                                val nl = sampleLuma(x + dx * 2, y + dy * 2)
                                if (nl > bestLuma) {
                                    bestLuma = nl
                                    bestX = x + dx * 2
                                    bestY = y + dy * 2
                                }
                            }
                        }
                    }

                    var outerSum = 0
                    var outerMax = 0
                    var outerMin = 255
                    var steepDropCount = 0
                    for ((dx, dy) in dirOffsets) {
                        val ol = sampleLuma(bestX + dx, bestY + dy)
                        outerSum += ol
                        if (ol > outerMax) outerMax = ol
                        if (ol < outerMin) outerMin = ol
                        if (effectiveCenterLuma - ol >= minDirectionalDrop) {
                            steepDropCount++
                        }
                    }
                    val outerMean = outerSum / 8
                    val ringContrast = effectiveCenterLuma - outerMean

                    if (ringContrast < minRingContrast || steepDropCount < 7 || outerMax > maxAllowedOuterLuma) {
                        x += step
                        continue
                    }

                    // Reject wide lamps, windows, and chrome strips by verifying mid-ring drops sharply
                    val midBrightCount = listOf(
                        sampleLuma(bestX, bestY - radiusMid),
                        sampleLuma(bestX, bestY + radiusMid),
                        sampleLuma(bestX - radiusMid, bestY),
                        sampleLuma(bestX + radiusMid, bestY)
                    ).count { it >= effectiveCenterLuma - 10 }
                    if (midBrightCount >= 2) {
                        x += step
                        continue
                    }

                    // Strict physical signature gate:
                    // Must either show Near-IR violet/magenta Bayer chroma OR sit inside a dark lens barrel pocket
                    val hasDarkLensPocket = outerMin <= 84 && outerMean <= 128 && ringContrast >= max(minRingContrast, 72)
                    val isIrEmitter = isNearIrMagenta && !isReflectionMode
                    if (!isIrEmitter && !hasDarkLensPocket) {
                        x += step
                        continue
                    }

                    val mapped = mapSensorToNormalizedViewport(
                        rawX = bestX.toFloat(),
                        rawY = bestY.toFloat(),
                        bufferWidth = width,
                        bufferHeight = height,
                        rotationDegrees = rotation,
                        useFrontCamera = useFrontCamera,
                        viewportAspectRatio = viewportAspectRatio
                    )
                    if (mapped == null) {
                        x += step
                        continue
                    }

                    val (normX, normY) = mapped
                    val normalizedStrength = ((effectiveCenterLuma / 255f) * 0.58f +
                        (ringContrast / 150f).coerceIn(0f, 1f) * 0.34f +
                        (if (isIrEmitter) 0.08f else 0.04f)).coerceIn(0.82f, 1.0f)

                    val sigKind = if (isIrEmitter) "IR_SIGNAL" else "CAMERA_GLINT"
                    val estRange = (1.6f * cameraZoomRatio.coerceAtLeast(1f)).coerceIn(0.4f, 12.0f)

                    rawCandidates.add(
                        OpticalAnomalyPoint(
                            normalizedX = normX,
                            normalizedY = normY,
                            intensity = normalizedStrength,
                            isSpecularGlint = sigKind == "CAMERA_GLINT",
                            signatureKind = sigKind,
                            label = if (sigKind == "CAMERA_GLINT") "Lens Glint" else "IR Emitter",
                            estimatedRangeMeters = estRange
                        )
                    )
                    x += step
                }
                y += step
            }

            // Spatial Non-Maximum Suppression (NMS) — keep tighter 0.08f radius so multi-LED IR rings can lock cleanly
            val sorted = rawCandidates.sortedByDescending { it.intensity }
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
            suppressed
        } catch (_: Exception) {
            emptyList()
        }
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

                    // Strict high-contrast gate so only crisp physical silhouettes become motion anchors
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
                val apparentDiag = hypot(tr.xMax - tr.xMin, tr.yMax - tr.yMin).coerceAtLeast(0.12f)
                val estRange = ((0.55f / apparentDiag) * cameraZoomRatio.coerceAtLeast(1f)).coerceIn(0.4f, 11.5f)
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
                    estimatedRangeMeters = estRange,
                    hasDarkApertureCore = tr.hasDarkCore
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
