package com.example.util

import android.graphics.Bitmap
import android.os.Build
import com.example.data.ai.OpticalFrame
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Localized passive dome/turret/pinhole camera candidate detected offline from concentric
 * optical luma + chroma geometry.
 */
data class PassiveCameraCandidate(
    val normalizedX: Float,
    val normalizedY: Float,
    val boxXMin: Float,
    val boxYMin: Float,
    val boxXMax: Float,
    val boxYMax: Float,
    val confidence: Int,
    val label: String
)

/**
 * 100% offline, pure-Kotlin, zero-JNI visual passive dome/turret/pinhole camera detector
 * operating on downsampled `160x120` luma (Y) + U/V chroma grids.
 *
 * Physics & anti-false-positive model:
 * 1. **Achromatic dark circular lens core**: core mean luma `<= 58`, core max luma `<= 95`,
 *    core dark-pixel ratio `>= 0.65`, and neutral chroma `mean(|U - 128| + |V - 128|) <= 16`
 *    (rejects bright fixtures and saturated colorful objects such as purple/teal/red kettlebells).
 * 2. **High-contrast radially symmetric neutral housing ring**: across 8 radial sectors
 *    (4 cardinal + 4 diagonal) at `ringR = coreR * 2.1`, at least 7/8 sectors satisfy
 *    `sectorLuma - coreMean >= 55`, all 8 sectors are distinctly brighter than the core, ring
 *    mean chroma is neutral (`<= 18`), and radial uniformity is tight (`sectorMax - sectorMin <= 65`)
 *    (matches circular white/silver/gray camera domes while rejecting door edges, mullions, and clutter).
 * 3. **Distinct compact housing boundary**: inspects `bgR = coreR * 3.2` to reject repeating
 *    high-contrast vents/grilles/text while rewarding distinct circular dome housings.
 */
object OfflineOpticalCameraClassifier {

    const val GRID_WIDTH = 160
    const val GRID_HEIGHT = 120

    private val CORE_RADII = intArrayOf(3, 5, 7)
    private const val RING_RADIUS_MULTIPLIER = 2.1f
    private const val BG_RADIUS_MULTIPLIER = 3.2f

    private const val MAX_CORE_MEAN_LUMA = 58f
    private const val MAX_CORE_PIXEL_LUMA = 95
    private const val MAX_CORE_CHROMA = 16f
    private const val CORE_DARK_PIXEL_LIMIT = 70
    private const val MIN_CORE_DARK_RATIO = 0.65f

    private const val MIN_RING_CONTRAST_STRONG = 55f
    private const val MIN_RING_CONTRAST_ALL_DIRECTIONS = 35f
    private const val MIN_STRONG_SECTORS = 7
    private const val MAX_RING_CHROMA = 18f
    private const val MAX_RING_UNIFORMITY_SPREAD = 65f

    private const val MIN_CANDIDATE_CONFIDENCE = 62
    private const val NMS_MIN_DISTANCE = 0.12f
    private const val MAX_CANDIDATES = 2

    private const val SECTOR_COUNT = 8
    private const val SUB_SAMPLES_PER_SECTOR = 3
    private val SECTOR_COS = FloatArray(SECTOR_COUNT) { idx ->
        cos(idx * (PI / 4.0)).toFloat()
    }
    private val SECTOR_SIN = FloatArray(SECTOR_COUNT) { idx ->
        sin(idx * (PI / 4.0)).toFloat()
    }
    private val RING_SUB_COS = FloatArray(SECTOR_COUNT * SUB_SAMPLES_PER_SECTOR) { idx ->
        val sector = idx / SUB_SAMPLES_PER_SECTOR
        val sub = (idx % SUB_SAMPLES_PER_SECTOR) - 1
        val angle = sector * (PI / 4.0) + sub * (11.0 * PI / 180.0)
        cos(angle).toFloat()
    }
    private val RING_SUB_SIN = FloatArray(SECTOR_COUNT * SUB_SAMPLES_PER_SECTOR) { idx ->
        val sector = idx / SUB_SAMPLES_PER_SECTOR
        val sub = (idx % SUB_SAMPLES_PER_SECTOR) - 1
        val angle = sector * (PI / 4.0) + sub * (11.0 * PI / 180.0)
        sin(angle).toFloat()
    }

    private class YuvGrid(
        val width: Int,
        val height: Int,
        val y: IntArray,
        val u: IntArray,
        val v: IntArray
    )

    private class RawCandidate(
        val normalizedX: Float,
        val normalizedY: Float,
        val boxXMin: Float,
        val boxYMin: Float,
        val boxXMax: Float,
        val boxYMax: Float,
        val rawScore: Float,
        val confidence: Int,
        val label: String
    )

    /**
     * Detects passive ceiling/wall dome & turret camera optical signatures on an oriented [Bitmap].
     */
    fun detectPassiveCameraDomes(bitmap: Bitmap): List<PassiveCameraCandidate> {
        if (bitmap.isRecycled || bitmap.width < 32 || bitmap.height < 32) return emptyList()

        var softwareCopy: Bitmap? = null
        val readableBitmap = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) {
                softwareCopy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                softwareCopy ?: return emptyList()
            } else {
                bitmap
            }
        } catch (_: Exception) {
            return emptyList()
        }

        return try {
            val grid = downsampleBitmapToYuvGrid(readableBitmap) ?: return emptyList()
            detectOnGrid(
                grid = grid,
                coordMapper = { gx, gy, halfExtentPx ->
                    val normX = ((gx + 0.5f) / grid.width.toFloat()).coerceIn(0.03f, 0.97f)
                    val normY = ((gy + 0.5f) / grid.height.toFloat()).coerceIn(0.03f, 0.97f)
                    val halfW = (halfExtentPx / grid.width.toFloat()).coerceIn(0.04f, 0.28f)
                    val halfH = (halfExtentPx / grid.height.toFloat()).coerceIn(0.04f, 0.28f)
                    val xMin = (normX - halfW).coerceIn(0.01f, 0.90f)
                    val yMin = (normY - halfH).coerceIn(0.01f, 0.90f)
                    val xMax = (normX + halfW).coerceIn(xMin + 0.06f, 0.99f)
                    val yMax = (normY + halfH).coerceIn(yMin + 0.06f, 0.99f)
                    MappedBox(normX, normY, xMin, yMin, xMax, yMax)
                }
            )
        } catch (_: Exception) {
            emptyList()
        } finally {
            if (softwareCopy != null && !softwareCopy.isRecycled) {
                softwareCopy.recycle()
            }
        }
    }

    /**
     * Detects passive ceiling/wall dome & turret camera optical signatures directly on a raw
     * YUV_420_888 [OpticalFrame], mapping normalized coordinates through sensor rotation,
     * front-camera mirroring, and optional `FILL_CENTER` [viewportAspectRatio].
     */
    fun detectPassiveCameraDomes(
        frame: OpticalFrame,
        viewportAspectRatio: Float = 0f
    ): List<PassiveCameraCandidate> {
        if (frame.width < 32 || frame.height < 32 || frame.yPlane.isEmpty()) return emptyList()

        val grid = downsampleOpticalFrameToYuvGrid(frame) ?: return emptyList()
        return detectOnGrid(
            grid = grid,
            coordMapper = { gx, gy, halfExtentPx ->
                val rawX = ((gx + 0.5f) / grid.width.toFloat()) * frame.width.toFloat()
                val rawY = ((gy + 0.5f) / grid.height.toFloat()) * frame.height.toFloat()
                val center = RealTimeVisionAnalyzer.mapSensorToNormalizedViewport(
                    rawX = rawX,
                    rawY = rawY,
                    bufferWidth = frame.width,
                    bufferHeight = frame.height,
                    rotationDegrees = frame.rotationDegrees,
                    useFrontCamera = frame.isFrontCamera,
                    viewportAspectRatio = viewportAspectRatio
                )
                if (center == null) {
                    null
                } else {
                    val rawHalfW = (halfExtentPx / grid.width.toFloat()) * frame.width.toFloat()
                    val rawHalfH = (halfExtentPx / grid.height.toFloat()) * frame.height.toFloat()
                    val cornerA = RealTimeVisionAnalyzer.mapSensorToNormalizedViewport(
                        rawX = (rawX - rawHalfW).coerceIn(0f, frame.width.toFloat()),
                        rawY = (rawY - rawHalfH).coerceIn(0f, frame.height.toFloat()),
                        bufferWidth = frame.width,
                        bufferHeight = frame.height,
                        rotationDegrees = frame.rotationDegrees,
                        useFrontCamera = frame.isFrontCamera,
                        viewportAspectRatio = viewportAspectRatio
                    )
                    val cornerB = RealTimeVisionAnalyzer.mapSensorToNormalizedViewport(
                        rawX = (rawX + rawHalfW).coerceIn(0f, frame.width.toFloat()),
                        rawY = (rawY + rawHalfH).coerceIn(0f, frame.height.toFloat()),
                        bufferWidth = frame.width,
                        bufferHeight = frame.height,
                        rotationDegrees = frame.rotationDegrees,
                        useFrontCamera = frame.isFrontCamera,
                        viewportAspectRatio = viewportAspectRatio
                    )

                    val fallbackHalfW = (halfExtentPx / grid.width.toFloat()).coerceIn(0.05f, 0.25f)
                    val fallbackHalfH = (halfExtentPx / grid.height.toFloat()).coerceIn(0.05f, 0.25f)
                    val rawXMin = if (cornerA != null && cornerB != null) minOf(cornerA.first, cornerB.first) else center.first - fallbackHalfW
                    val rawXMax = if (cornerA != null && cornerB != null) maxOf(cornerA.first, cornerB.first) else center.first + fallbackHalfW
                    val rawYMin = if (cornerA != null && cornerB != null) minOf(cornerA.second, cornerB.second) else center.second - fallbackHalfH
                    val rawYMax = if (cornerA != null && cornerB != null) maxOf(cornerA.second, cornerB.second) else center.second + fallbackHalfH

                    val xMin = rawXMin.coerceIn(0.01f, 0.90f)
                    val yMin = rawYMin.coerceIn(0.01f, 0.90f)
                    val xMax = rawXMax.coerceIn(xMin + 0.06f, 0.99f)
                    val yMax = rawYMax.coerceIn(yMin + 0.06f, 0.99f)
                    MappedBox(center.first, center.second, xMin, yMin, xMax, yMax)
                }
            }
        )
    }

    private data class MappedBox(
        val normX: Float,
        val normY: Float,
        val xMin: Float,
        val yMin: Float,
        val xMax: Float,
        val yMax: Float
    )

    private fun downsampleBitmapToYuvGrid(bitmap: Bitmap): YuvGrid? {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < 32 || srcH < 32) return null

        val gridW = if (srcW >= srcH) GRID_WIDTH else GRID_HEIGHT
        val gridH = if (srcW >= srcH) GRID_HEIGHT else GRID_WIDTH
        val total = gridW * gridH
        val yOut = IntArray(total)
        val uOut = IntArray(total)
        val vOut = IntArray(total)

        val useArea2x2 = srcW >= gridW * 2 && srcH >= gridH * 2
        val rowA = IntArray(srcW)
        val rowB = if (useArea2x2) IntArray(srcW) else rowA

        for (gy in 0 until gridH) {
            val yStart = (gy * srcH) / gridH
            val yEnd = (((gy + 1) * srcH) / gridH).coerceAtLeast(yStart + 1)
            val srcY0 = ((yStart + yEnd) / 2).coerceIn(0, srcH - 1)
            if (useArea2x2) {
                val sampleY0 = (yStart + (yEnd - yStart) / 4).coerceIn(0, srcH - 1)
                val sampleY1 = (yStart + ((yEnd - yStart) * 3) / 4).coerceIn(0, srcH - 1)
                bitmap.getPixels(rowA, 0, srcW, 0, sampleY0, srcW, 1)
                bitmap.getPixels(rowB, 0, srcW, 0, sampleY1, srcW, 1)
            } else {
                bitmap.getPixels(rowA, 0, srcW, 0, srcY0, srcW, 1)
            }

            val rowOffset = gy * gridW
            for (gx in 0 until gridW) {
                val xStart = (gx * srcW) / gridW
                val xEnd = (((gx + 1) * srcW) / gridW).coerceAtLeast(xStart + 1)
                val r: Int
                val g: Int
                val b: Int
                if (useArea2x2) {
                    val sx0 = (xStart + (xEnd - xStart) / 4).coerceIn(0, srcW - 1)
                    val sx1 = (xStart + ((xEnd - xStart) * 3) / 4).coerceIn(0, srcW - 1)
                    val p0 = rowA[sx0]
                    val p1 = rowA[sx1]
                    val p2 = rowB[sx0]
                    val p3 = rowB[sx1]
                    r = (((p0 ushr 16) and 0xFF) + ((p1 ushr 16) and 0xFF) + ((p2 ushr 16) and 0xFF) + ((p3 ushr 16) and 0xFF)) ushr 2
                    g = (((p0 ushr 8) and 0xFF) + ((p1 ushr 8) and 0xFF) + ((p2 ushr 8) and 0xFF) + ((p3 ushr 8) and 0xFF)) ushr 2
                    b = ((p0 and 0xFF) + (p1 and 0xFF) + (p2 and 0xFF) + (p3 and 0xFF)) ushr 2
                } else {
                    val sx = ((xStart + xEnd) / 2).coerceIn(0, srcW - 1)
                    val p = rowA[sx]
                    r = (p ushr 16) and 0xFF
                    g = (p ushr 8) and 0xFF
                    b = p and 0xFF
                }

                val idx = rowOffset + gx
                yOut[idx] = ((77 * r + 150 * g + 29 * b + 128) shr 8).coerceIn(0, 255)
                uOut[idx] = (((-43 * r - 85 * g + 128 * b + 128) shr 8) + 128).coerceIn(0, 255)
                vOut[idx] = (((128 * r - 107 * g - 21 * b + 128) shr 8) + 128).coerceIn(0, 255)
            }
        }
        return YuvGrid(gridW, gridH, yOut, uOut, vOut)
    }

    private fun downsampleOpticalFrameToYuvGrid(frame: OpticalFrame): YuvGrid? {
        val srcW = frame.width
        val srcH = frame.height
        if (srcW < 32 || srcH < 32 || frame.yPlane.isEmpty()) return null

        val gridW = if (srcW >= srcH) GRID_WIDTH else GRID_HEIGHT
        val gridH = if (srcW >= srcH) GRID_HEIGHT else GRID_WIDTH
        val total = gridW * gridH
        val yOut = IntArray(total)
        val uOut = IntArray(total)
        val vOut = IntArray(total)

        val yPlane = frame.yPlane
        val uPlane = frame.uPlane
        val vPlane = frame.vPlane
        val yRowStride = frame.yRowStride
        val uvRowStride = frame.uvRowStride
        val uvPixelStride = frame.uvPixelStride.coerceAtLeast(1)
        val hasUv = uPlane.isNotEmpty() && vPlane.isNotEmpty() && uvRowStride > 0

        for (gy in 0 until gridH) {
            val srcY = (((gy + 0.5f) * srcH) / gridH).toInt().coerceIn(0, srcH - 1)
            val yRowBase = srcY * yRowStride
            val uvRowBase = (srcY / 2) * uvRowStride
            val outRow = gy * gridW
            for (gx in 0 until gridW) {
                val srcX = (((gx + 0.5f) * srcW) / gridW).toInt().coerceIn(0, srcW - 1)
                val yIdx = yRowBase + srcX
                val yVal = if (yIdx in yPlane.indices) yPlane[yIdx].toInt() and 0xFF else 0
                val uVal: Int
                val vVal: Int
                if (hasUv) {
                    val uvIdx = uvRowBase + (srcX / 2) * uvPixelStride
                    uVal = if (uvIdx in uPlane.indices) uPlane[uvIdx].toInt() and 0xFF else 128
                    vVal = if (uvIdx in vPlane.indices) vPlane[uvIdx].toInt() and 0xFF else 128
                } else {
                    uVal = 128
                    vVal = 128
                }
                val outIdx = outRow + gx
                yOut[outIdx] = yVal
                uOut[outIdx] = uVal
                vOut[outIdx] = vVal
            }
        }
        return YuvGrid(gridW, gridH, yOut, uOut, vOut)
    }

    private inline fun detectOnGrid(
        grid: YuvGrid,
        coordMapper: (gx: Int, gy: Int, halfExtentPx: Float) -> MappedBox?
    ): List<PassiveCameraCandidate> {
        val w = grid.width
        val h = grid.height
        val yArr = grid.y
        val uArr = grid.u
        val vArr = grid.v

        // Fast global flatness check — uniform rooms/walls exit in <0.2ms with zero candidates.
        var globalMin = 255
        var globalMax = 0
        for (idx in yArr.indices) {
            val v = yArr[idx]
            if (v < globalMin) globalMin = v
            if (v > globalMax) globalMax = v
        }
        if (globalMax - globalMin < 55 || globalMin > 65) return emptyList()

        val rawCandidates = mutableListOf<RawCandidate>()

        for (coreR in CORE_RADII) {
            val ringR = coreR * RING_RADIUS_MULTIPLIER
            val bgR = coreR * BG_RADIUS_MULTIPLIER
            val ringInt = ringR.roundToInt()
            val margin = ceil(ringR).toInt() + 1
            if (margin * 2 >= w || margin * 2 >= h) continue

            val coreSampleR = coreR - 0.5f
            val coreSampleRSq = coreSampleR * coreSampleR
            val coreBound = coreR

            for (cy in margin until (h - margin)) {
                val rowBase = cy * w
                for (cx in margin until (w - margin)) {
                    val centerIdx = rowBase + cx
                    val centerY = yArr[centerIdx]
                    if (centerY > 65) continue

                    // Fast chroma gate at center pixel
                    val centerChroma = abs(uArr[centerIdx] - 128) + abs(vArr[centerIdx] - 128)
                    if (centerChroma > 30) continue

                    // Fast 4-cardinal ring pre-check (rejects 99%+ of flat dark areas/edges immediately)
                    if (yArr[rowBase + cx + ringInt] - centerY < 25 ||
                        yArr[rowBase + cx - ringInt] - centerY < 25 ||
                        yArr[(cy + ringInt) * w + cx] - centerY < 25 ||
                        yArr[(cy - ringInt) * w + cx] - centerY < 25
                    ) {
                        continue
                    }

                    // 1. Achromatic dark circular lens core check
                    var coreSumY = 0
                    var coreSumChroma = 0
                    var coreDarkCount = 0
                    var corePixelCount = 0
                    var coreRejected = false

                    for (dy in -coreBound..coreBound) {
                        val dySq = dy * dy
                        val sampleRow = (cy + dy) * w
                        for (dx in -coreBound..coreBound) {
                            if ((dx * dx + dySq).toFloat() > coreSampleRSq) continue
                            val idx = sampleRow + (cx + dx)
                            val py = yArr[idx]
                            if (py > MAX_CORE_PIXEL_LUMA) {
                                coreRejected = true
                                break
                            }
                            coreSumY += py
                            if (py <= CORE_DARK_PIXEL_LIMIT) coreDarkCount++
                            coreSumChroma += abs(uArr[idx] - 128) + abs(vArr[idx] - 128)
                            corePixelCount++
                        }
                        if (coreRejected) break
                    }

                    if (coreRejected || corePixelCount == 0) continue

                    val coreMean = coreSumY.toFloat() / corePixelCount.toFloat()
                    if (coreMean > MAX_CORE_MEAN_LUMA) continue

                    val coreDarkRatio = coreDarkCount.toFloat() / corePixelCount.toFloat()
                    if (coreDarkRatio < MIN_CORE_DARK_RATIO) continue

                    val coreMeanChroma = coreSumChroma.toFloat() / corePixelCount.toFloat()
                    if (coreMeanChroma > MAX_CORE_CHROMA) continue

                    // 2. High-contrast radially symmetric neutral housing ring (8 sectors at ringR)
                    var ringSumChroma = 0f
                    var strongSectors = 0
                    var allDirectionsBrighter = true
                    var sectorMin = 255f
                    var sectorMax = 0f
                    var sectorSum = 0f

                    for (s in 0 until SECTOR_COUNT) {
                        val baseIdx = s * SUB_SAMPLES_PER_SECTOR
                        var secY = 0
                        for (sub in 0 until SUB_SAMPLES_PER_SECTOR) {
                            val dirIdx = baseIdx + sub
                            val sx = (cx + RING_SUB_COS[dirIdx] * ringR).roundToInt().coerceIn(0, w - 1)
                            val sy = (cy + RING_SUB_SIN[dirIdx] * ringR).roundToInt().coerceIn(0, h - 1)
                            val idx = sy * w + sx
                            secY += yArr[idx]
                            ringSumChroma += (abs(uArr[idx] - 128) + abs(vArr[idx] - 128)).toFloat()
                        }
                        val secMean = secY.toFloat() / SUB_SAMPLES_PER_SECTOR.toFloat()
                        sectorSum += secMean
                        if (secMean < sectorMin) sectorMin = secMean
                        if (secMean > sectorMax) sectorMax = secMean

                        val delta = secMean - coreMean
                        if (delta >= MIN_RING_CONTRAST_STRONG) {
                            strongSectors++
                        }
                        if (delta < MIN_RING_CONTRAST_ALL_DIRECTIONS) {
                            allDirectionsBrighter = false
                        }
                    }

                    if (strongSectors < MIN_STRONG_SECTORS || !allDirectionsBrighter) continue

                    val ringUniformitySpread = sectorMax - sectorMin
                    if (ringUniformitySpread > MAX_RING_UNIFORMITY_SPREAD) continue

                    val ringMeanChroma = ringSumChroma / (SECTOR_COUNT * SUB_SAMPLES_PER_SECTOR).toFloat()
                    if (ringMeanChroma > MAX_RING_CHROMA) continue

                    val ringMeanLuma = sectorSum / SECTOR_COUNT.toFloat()

                    // 3. Outer background check at bgR = coreR * 3.2 (reject grilles/text clutter, reward distinct domes)
                    var bgMin = 255f
                    var bgMax = 0f
                    var bgSum = 0f
                    var bgDarkSectors = 0
                    for (s in 0 until SECTOR_COUNT) {
                        val bx = (cx + SECTOR_COS[s] * bgR).roundToInt().coerceIn(0, w - 1)
                        val by = (cy + SECTOR_SIN[s] * bgR).roundToInt().coerceIn(0, h - 1)
                        val bLuma = yArr[by * w + bx].toFloat()
                        bgSum += bLuma
                        if (bLuma < bgMin) bgMin = bLuma
                        if (bLuma > bgMax) bgMax = bLuma
                        if (bLuma <= 65f) bgDarkSectors++
                    }
                    val bgMean = bgSum / SECTOR_COUNT.toFloat()
                    val bgSpread = bgMax - bgMin

                    // Reject repeating periodic high-contrast slats/vents/text blocks
                    if (bgSpread > 135f && bgDarkSectors >= 3) continue

                    val contrast = (ringMeanLuma - coreMean).coerceAtLeast(0f)
                    val contrastScore = ((contrast - MIN_RING_CONTRAST_STRONG) / 145f).coerceIn(0f, 1f) * 18f
                    val uniformityScore = ((MAX_RING_UNIFORMITY_SPREAD - ringUniformitySpread) / MAX_RING_UNIFORMITY_SPREAD)
                        .coerceIn(0f, 1f) * 10f
                    val neutralityScore = ((MAX_CORE_CHROMA - coreMeanChroma) / MAX_CORE_CHROMA).coerceIn(0f, 1f) * 5f +
                        ((MAX_RING_CHROMA - ringMeanChroma) / MAX_RING_CHROMA).coerceIn(0f, 1f) * 5f
                    val darkCoreScore = ((coreDarkRatio - MIN_CORE_DARK_RATIO) / (1f - MIN_CORE_DARK_RATIO))
                        .coerceIn(0f, 1f) * 6f
                    val sectorBonus = if (strongSectors == SECTOR_COUNT) 4f else 0f
                    val housingStepBonus = when {
                        ringMeanLuma - bgMean >= 15f -> 6f
                        abs(ringMeanLuma - bgMean) >= 15f -> 3f
                        else -> 0f
                    }

                    val rawScore = 46f + contrastScore + uniformityScore + neutralityScore +
                        darkCoreScore + sectorBonus + housingStepBonus
                    val confidence = rawScore.roundToInt().coerceIn(55, 94)
                    if (confidence < MIN_CANDIDATE_CONFIDENCE) continue

                    val halfExtentPx = (ringR * 1.45f).coerceAtLeast(8f)
                    val mapped = coordMapper(cx, cy, halfExtentPx) ?: continue

                    rawCandidates.add(
                        RawCandidate(
                            normalizedX = mapped.normX,
                            normalizedY = mapped.normY,
                            boxXMin = mapped.xMin,
                            boxYMin = mapped.yMin,
                            boxXMax = mapped.xMax,
                            boxYMax = mapped.yMax,
                            rawScore = rawScore,
                            confidence = confidence,
                            label = "Passive Dome / Lens Aperture"
                        )
                    )
                }
            }
        }

        if (rawCandidates.isEmpty()) return emptyList()

        // Spatial NMS (min normalized distance 0.12f) capped to top 2 highest-confidence domes.
        rawCandidates.sortByDescending { it.rawScore }
        val kept = mutableListOf<PassiveCameraCandidate>()
        for (cand in rawCandidates) {
            if (kept.size >= MAX_CANDIDATES) break
            val overlaps = kept.any { existing ->
                hypot(
                    (existing.normalizedX - cand.normalizedX).toDouble(),
                    (existing.normalizedY - cand.normalizedY).toDouble()
                ) < NMS_MIN_DISTANCE.toDouble()
            }
            if (!overlaps) {
                kept.add(
                    PassiveCameraCandidate(
                        normalizedX = cand.normalizedX,
                        normalizedY = cand.normalizedY,
                        boxXMin = cand.boxXMin,
                        boxYMin = cand.boxYMin,
                        boxXMax = cand.boxXMax,
                        boxYMax = cand.boxYMax,
                        confidence = cand.confidence,
                        label = cand.label
                    )
                )
            }
        }
        return kept
    }
}
