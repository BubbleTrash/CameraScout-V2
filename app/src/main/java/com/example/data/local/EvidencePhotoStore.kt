package com.example.data.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Private on-device JPEG evidence snapshot store scoped strictly under
 * `filesDir/evidence_snapshots`.
 *
 * Security & resource guarantees:
 * - Never exposes or writes files outside `filesDir/evidence_snapshots` (strict canonical-path
 *   containment prevents `../` and symlink traversal).
 * - Scales captured frames down to at most [MAX_IMAGE_EDGE_PX] (640 px) before annotating and
 *   encoding to JPEG quality [JPEG_QUALITY] (82), keeping storage and PDF payloads compact.
 * - Never recycles the caller's [sourceBitmap], and deterministically recycles all temporary
 *   bitmaps in `finally` blocks.
 */
class EvidencePhotoStore(context: Context) {

    private val appContext: Context = context.applicationContext ?: context

    private fun evidenceDir(): File = File(appContext.filesDir, EVIDENCE_DIR)

    private fun requiredCanonicalPrefix(dir: File = evidenceDir()): String {
        val canonical = dir.canonicalPath
        return if (canonical.endsWith(File.separator)) canonical else canonical + File.separator
    }

    /**
     * Scales [sourceBitmap] to fit within [MAX_IMAGE_EDGE_PX], draws an optional normalized
     * bounding box (`0f..1f`) and subtle bottom caption banner, compresses as JPEG (quality 82)
     * into private app storage, and returns the canonical absolute file path or `null` on failure.
     */
    fun saveAnnotatedSnapshot(
        logId: String,
        sourceBitmap: Bitmap,
        boxXMin: Float? = null,
        boxYMin: Float? = null,
        boxXMax: Float? = null,
        boxYMax: Float? = null,
        labelText: String? = null,
        boxColorInt: Int = 0xFFFF5252.toInt()
    ): String? {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
            return null
        }

        var softwareSource: Bitmap? = null
        var workingBitmap: Bitmap? = null
        try {
            val drawSource = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                sourceBitmap.config == Bitmap.Config.HARDWARE
            ) {
                sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)?.also { softwareSource = it }
                    ?: return null
            } else {
                sourceBitmap
            }

            val srcW = drawSource.width
            val srcH = drawSource.height
            if (srcW <= 0 || srcH <= 0) return null

            val maxEdge = maxOf(srcW, srcH)
            val (targetW, targetH) = if (maxEdge <= MAX_IMAGE_EDGE_PX) {
                srcW to srcH
            } else {
                val scale = MAX_IMAGE_EDGE_PX.toFloat() / maxEdge.toFloat()
                (srcW * scale).roundToInt().coerceIn(1, MAX_IMAGE_EDGE_PX) to
                    (srcH * scale).roundToInt().coerceIn(1, MAX_IMAGE_EDGE_PX)
            }

            val mutableBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            workingBitmap = mutableBitmap

            val canvas = Canvas(mutableBitmap)
            val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            canvas.drawBitmap(drawSource, null, Rect(0, 0, targetW, targetH), bitmapPaint)

            drawBoundingBoxIfValid(
                canvas = canvas,
                width = targetW,
                height = targetH,
                boxXMin = boxXMin,
                boxYMin = boxYMin,
                boxXMax = boxXMax,
                boxYMax = boxYMax,
                boxColorInt = boxColorInt
            )

            drawCaptionBannerIfPresent(
                canvas = canvas,
                width = targetW,
                height = targetH,
                labelText = labelText,
                accentColorInt = boxColorInt
            )

            val dir = evidenceDir()
            if (!dir.exists() && !dir.mkdirs()) {
                return null
            }
            val safeId = SignatureIdNormalizer.canonicalId(
                rawId = logId.takeIf { it.isNotBlank() },
                prefix = "evidence"
            )
            val targetFile = File(dir, "$safeId.jpg")
            val prefix = requiredCanonicalPrefix(dir)
            val targetCanonical = targetFile.canonicalPath
            if (!targetCanonical.startsWith(prefix)) {
                return null
            }

            val tempFile = File(dir, "$safeId.jpg.tmp")
            val compressed = try {
                FileOutputStream(tempFile).use { fos ->
                    mutableBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                }
            } catch (e: Exception) {
                runCatching { tempFile.delete() }
                throw e
            }
            if (!compressed || !tempFile.isFile || tempFile.length() !in 1L..MAX_EVIDENCE_BYTES) {
                runCatching { tempFile.delete() }
                return null
            }

            val renamed = tempFile.renameTo(targetFile) || run {
                if (targetFile.exists()) {
                    runCatching { targetFile.delete() }
                }
                tempFile.renameTo(targetFile)
            }
            if (!renamed) {
                runCatching { tempFile.delete() }
                return null
            }

            val verified = resolveSafeEvidenceFile(targetFile.canonicalPath) ?: return null
            return verified.canonicalPath
        } catch (_: Exception) {
            return null
        } finally {
            if (workingBitmap != null && !workingBitmap.isRecycled) {
                workingBitmap.recycle()
            }
            if (softwareSource != null && !softwareSource.isRecycled) {
                softwareSource.recycle()
            }
        }
    }

    /**
     * Resolves [path] strictly inside `filesDir/evidence_snapshots`.
     * Returns `null` if [path] is blank, traverses outside [EVIDENCE_DIR], does not exist,
     * is not a regular file, or is empty.
     */
    fun resolveSafeEvidenceFile(path: String?): File? {
        val candidate = resolveSafeCandidateFile(path) ?: return null
        return candidate.takeIf { it.length() > 0L }
    }

    /**
     * Safely reads raw JPEG bytes for [path], enforcing strict [EVIDENCE_DIR] containment and the
     * [MAX_EVIDENCE_BYTES] (2 MB) cap.
     */
    fun readEvidenceBytes(path: String?): ByteArray? {
        val file = resolveSafeEvidenceFile(path) ?: return null
        if (file.length() > MAX_EVIDENCE_BYTES) return null
        return try {
            val bytes = file.readBytes()
            bytes.takeIf { it.isNotEmpty() && it.size.toLong() <= MAX_EVIDENCE_BYTES }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Deletes the evidence file at [path] ONLY if its canonical path resides strictly within
     * `filesDir/evidence_snapshots`.
     */
    fun deleteEvidence(path: String?) {
        val file = resolveSafeCandidateFile(path) ?: return
        runCatching { file.delete() }
    }

    /**
     * Removes stale snapshot files in `filesDir/evidence_snapshots` that are not referenced by
     * any active Room log path in [activePaths].
     */
    fun pruneOrphans(activePaths: Set<String>) {
        val dir = evidenceDir()
        if (!dir.exists() || !dir.isDirectory) return
        val prefix = try {
            requiredCanonicalPrefix(dir)
        } catch (_: Exception) {
            return
        }
        val activeCanonicalPaths = activePaths.mapNotNull { raw ->
            raw.trim().takeIf { it.isNotEmpty() }?.let { trimmed ->
                runCatching { File(trimmed).canonicalPath }.getOrNull()
            }
        }.toSet()

        val files = dir.listFiles() ?: return
        for (file in files) {
            val canonical = runCatching { file.canonicalPath }.getOrNull() ?: continue
            if (!canonical.startsWith(prefix)) continue
            if (!file.isFile) continue
            if (canonical !in activeCanonicalPaths) {
                runCatching { file.delete() }
            }
        }
    }

    private fun resolveSafeCandidateFile(path: String?): File? {
        val raw = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            val dir = evidenceDir()
            val prefix = requiredCanonicalPrefix(dir)
            val candidateCanonical = File(raw).canonicalPath
            if (!candidateCanonical.startsWith(prefix)) {
                return null
            }
            val canonicalFile = File(candidateCanonical)
            if (!canonicalFile.exists() || !canonicalFile.isFile) {
                return null
            }
            canonicalFile
        } catch (_: Exception) {
            null
        }
    }

    private fun drawBoundingBoxIfValid(
        canvas: Canvas,
        width: Int,
        height: Int,
        boxXMin: Float?,
        boxYMin: Float?,
        boxXMax: Float?,
        boxYMax: Float?,
        boxColorInt: Int
    ) {
        if (boxXMin == null || boxYMin == null || boxXMax == null || boxYMax == null) return
        if (!boxXMin.isFinite() || !boxYMin.isFinite() || !boxXMax.isFinite() || !boxYMax.isFinite()) return

        val nxMin = boxXMin.coerceIn(0f, 1f)
        val nyMin = boxYMin.coerceIn(0f, 1f)
        val nxMax = boxXMax.coerceIn(0f, 1f)
        val nyMax = boxYMax.coerceIn(0f, 1f)
        if (nxMax <= nxMin + 0.005f || nyMax <= nyMin + 0.005f) return

        val rect = RectF(
            nxMin * width,
            nyMin * height,
            nxMax * width,
            nyMax * height
        )

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(
                32,
                Color.red(boxColorInt),
                Color.green(boxColorInt),
                Color.blue(boxColorInt)
            )
        }
        canvas.drawRect(rect, fillPaint)

        val baseStroke = (minOf(width, height) * 0.0075f).coerceIn(2.2f, 5.0f)
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(200, 0, 0, 0)
            strokeWidth = baseStroke + 2.2f
        }
        canvas.drawRect(rect, shadowPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = boxColorInt
            strokeWidth = baseStroke
        }
        canvas.drawRect(rect, strokePaint)
    }

    private fun drawCaptionBannerIfPresent(
        canvas: Canvas,
        width: Int,
        height: Int,
        labelText: String?,
        accentColorInt: Int
    ) {
        val cleaned = labelText?.trim()?.replace('\n', ' ')?.take(96)?.takeIf { it.isNotEmpty() }
            ?: return
        if (width < 24 || height < 24) return

        val textSizePx = (minOf(width, height) * 0.042f).coerceIn(11f, 20f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = textSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val horizontalPad = (width * 0.025f).coerceIn(6f, 16f)
        val maxTextWidth = (width - horizontalPad * 2f).coerceAtLeast(16f)
        val displayLabel = ellipsizeToWidth(cleaned, textPaint, maxTextWidth)

        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val verticalPad = (textSizePx * 0.45f).coerceIn(4f, 10f)
        val bannerHeight = (textHeight + verticalPad * 2f).coerceAtMost(height * 0.35f)
        val bannerTop = (height - bannerHeight).coerceAtLeast(0f)

        val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(192, 12, 18, 30)
        }
        canvas.drawRect(0f, bannerTop, width.toFloat(), height.toFloat(), bannerPaint)

        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = accentColorInt
        }
        canvas.drawRect(0f, bannerTop, width.toFloat(), bannerTop + 2f, accentPaint)

        val textBaseline = bannerTop + (bannerHeight - textHeight) * 0.5f - fm.ascent
        canvas.drawText(displayLabel, horizontalPad, textBaseline, textPaint)
    }

    private fun ellipsizeToWidth(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "..."
        val ellipsisWidth = paint.measureText(ellipsis)
        if (ellipsisWidth >= maxWidth) return ""
        var end = text.length
        while (end > 1 && paint.measureText(text, 0, end) + ellipsisWidth > maxWidth) {
            end--
        }
        return text.substring(0, end).trimEnd() + ellipsis
    }

    companion object {
        const val EVIDENCE_DIR: String = "evidence_snapshots"
        const val MAX_IMAGE_EDGE_PX: Int = 640
        const val JPEG_QUALITY: Int = 82
        const val MAX_EVIDENCE_BYTES: Long = 2_000_000L
    }
}
