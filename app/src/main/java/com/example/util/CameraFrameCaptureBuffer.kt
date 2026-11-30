package com.example.util

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Thread-safe, zero-idle-allocation on-demand CameraX frame capture helper.
 *
 * Instead of relying on `PreviewView.bitmap` (which can return `null` on `SurfaceView` or during
 * surface transitions and previously fell back to fake drawn placeholder bitmaps), this buffer
 * captures the very next real camera `ImageProxy` inside `ImageAnalysis`, rotates it to match
 * screen orientation, mirrors front-camera feeds, center-crops it to the exact `PreviewView`
 * `FILL_CENTER` aspect ratio, and verifies the image is not blank before returning it to Gemini Vision.
 */
class CameraFrameCaptureBuffer {

    private data class PendingCapture(
        val viewportAspectRatio: Float,
        val useFrontCamera: Boolean,
        val deferred: CompletableDeferred<Bitmap?>
    )

    private val pendingCapture = AtomicReference<PendingCapture?>(null)

    /**
     * Called inside CameraX `ImageAnalysis` analyzer. Performs zero bitmap allocation unless a
     * capture was explicitly requested via [captureNextFrame].
     */
    fun onAnalyzerFrame(proxy: ImageProxy) {
        val request = pendingCapture.getAndSet(null) ?: return
        var rawBitmap: Bitmap? = null
        var orientedBitmap: Bitmap? = null
        try {
            rawBitmap = proxy.toBitmap()
            val rotation = ((proxy.imageInfo.rotationDegrees % 360) + 360) % 360
            orientedBitmap = applyRotationAndMirror(
                source = rawBitmap,
                rotationDegrees = rotation,
                mirrorHorizontally = request.useFrontCamera
            )
            if (orientedBitmap !== rawBitmap && !rawBitmap.isRecycled) {
                rawBitmap.recycle()
            }
            rawBitmap = null

            val cropped = cropToFillCenterAspect(
                source = orientedBitmap,
                viewportAspectRatio = request.viewportAspectRatio
            )
            if (cropped !== orientedBitmap && !orientedBitmap.isRecycled) {
                orientedBitmap.recycle()
            }
            orientedBitmap = null

            if (isUsableCameraFrame(cropped)) {
                if (!request.deferred.complete(cropped)) {
                    if (!cropped.isRecycled) cropped.recycle()
                }
            } else {
                if (!cropped.isRecycled) cropped.recycle()
                request.deferred.complete(null)
            }
        } catch (_: Exception) {
            if (rawBitmap != null && !rawBitmap.isRecycled) rawBitmap.recycle()
            if (orientedBitmap != null && !orientedBitmap.isRecycled) orientedBitmap.recycle()
            request.deferred.complete(null)
        }
    }

    /**
     * Suspends until the next real CameraX `ImageAnalysis` frame is captured, rotated, and
     * center-cropped to [viewportAspectRatio] (width / height of the visible `PreviewView`).
     * Returns `null` if no valid camera frame arrives within [timeoutMs].
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun captureNextFrame(
        viewportAspectRatio: Float,
        useFrontCamera: Boolean,
        timeoutMs: Long = 1_500L
    ): Bitmap? {
        val deferred = CompletableDeferred<Bitmap?>()
        val req = PendingCapture(
            viewportAspectRatio = viewportAspectRatio,
            useFrontCamera = useFrontCamera,
            deferred = deferred
        )
        pendingCapture.getAndSet(req)?.deferred?.cancel()
        val result = withTimeoutOrNull(timeoutMs) {
            deferred.await()
        }
        if (result == null) {
            pendingCapture.compareAndSet(req, null)
            deferred.cancel()
            // Handle the microsecond race where onAnalyzerFrame completed just as timeout fired
            if (deferred.isCompleted && !deferred.isCancelled) {
                val lateBitmap = deferred.getCompleted()
                if (lateBitmap != null && !lateBitmap.isRecycled) {
                    return lateBitmap
                }
            }
        }
        return result
    }

    /**
     * Cancels any waiting capture request (for example when the camera screen is disposed).
     */
    fun cancelPending() {
        pendingCapture.getAndSet(null)?.deferred?.cancel()
    }

    companion object {
        /**
         * Pure geometric helper computing the exact pixel crop [Rect] that matches CameraX
         * `PreviewView.ScaleType.FILL_CENTER` when projecting a [sourceWidth]x[sourceHeight]
         * oriented frame onto a viewport with aspect ratio [viewportAspectRatio] (width / height).
         */
        fun computeFillCenterCropRect(
            sourceWidth: Int,
            sourceHeight: Int,
            viewportAspectRatio: Float
        ): Rect {
            if (sourceWidth <= 0 || sourceHeight <= 0) return Rect(0, 0, 0, 0)
            if (viewportAspectRatio <= 0.05f || viewportAspectRatio.isNaN() || viewportAspectRatio.isInfinite()) {
                return Rect(0, 0, sourceWidth, sourceHeight)
            }
            val srcAspect = sourceWidth.toFloat() / sourceHeight.toFloat()
            if (abs(srcAspect - viewportAspectRatio) < 0.015f) {
                return Rect(0, 0, sourceWidth, sourceHeight)
            }
            return if (srcAspect > viewportAspectRatio) {
                // Source is wider than viewport: keep full height, crop left & right symmetrically
                val cropW = (sourceHeight * viewportAspectRatio).roundToInt().coerceIn(1, sourceWidth)
                val left = ((sourceWidth - cropW) / 2).coerceIn(0, sourceWidth - cropW)
                Rect(left, 0, left + cropW, sourceHeight)
            } else {
                // Source is taller than viewport: keep full width, crop top & bottom symmetrically
                val cropH = (sourceWidth / viewportAspectRatio).roundToInt().coerceIn(1, sourceHeight)
                val top = ((sourceHeight - cropH) / 2).coerceIn(0, sourceHeight - cropH)
                Rect(0, top, sourceWidth, top + cropH)
            }
        }

        /**
         * Projects a normalized coordinate `(normX, normY)` in full oriented sensor space `[0..1]`
         * into `PreviewView.ScaleType.FILL_CENTER` viewport space `[0..1]`.
         * Returns `null` if the point lies outside the visible cropped viewport.
         */
        fun projectNormalizedToFillCenterViewport(
            normX: Float,
            normY: Float,
            orientedWidth: Int,
            orientedHeight: Int,
            viewportAspectRatio: Float
        ): Pair<Float, Float>? {
            if (orientedWidth <= 0 || orientedHeight <= 0 || viewportAspectRatio <= 0.05f) {
                return normX.coerceIn(0f, 1f) to normY.coerceIn(0f, 1f)
            }
            val srcAspect = orientedWidth.toFloat() / orientedHeight.toFloat()
            if (abs(srcAspect - viewportAspectRatio) < 0.015f) {
                return normX.coerceIn(0f, 1f) to normY.coerceIn(0f, 1f)
            }
            val (vx, vy) = if (srcAspect > viewportAspectRatio) {
                val visibleFraction = (viewportAspectRatio / srcAspect).coerceIn(0.05f, 1f)
                val cropMargin = (1f - visibleFraction) * 0.5f
                ((normX - cropMargin) / visibleFraction) to normY
            } else {
                val visibleFraction = (srcAspect / viewportAspectRatio).coerceIn(0.05f, 1f)
                val cropMargin = (1f - visibleFraction) * 0.5f
                normX to ((normY - cropMargin) / visibleFraction)
            }
            if (vx < 0f || vx > 1f || vy < 0f || vy > 1f) return null
            return vx to vy
        }

        /**
         * Validates that a captured camera [bitmap] contains genuine visual content rather than an
         * uninitialized solid-black/blank GPU buffer.
         */
        fun isUsableCameraFrame(bitmap: Bitmap): Boolean {
            if (bitmap.isRecycled || bitmap.width < 32 || bitmap.height < 32) return false
            val stepX = (bitmap.width / 8).coerceAtLeast(1)
            val stepY = (bitmap.height / 8).coerceAtLeast(1)
            var minLuma = 255
            var maxLuma = 0
            var sumLuma = 0L
            var samples = 0
            var y = stepY / 2
            while (y < bitmap.height) {
                var x = stepX / 2
                while (x < bitmap.width) {
                    val px = bitmap.getPixel(x, y)
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    val luma = (r * 30 + g * 59 + b * 11) / 100
                    if (luma < minLuma) minLuma = luma
                    if (luma > maxLuma) maxLuma = luma
                    sumLuma += luma
                    samples++
                    x += stepX
                }
                y += stepY
            }
            if (samples == 0) return false
            val meanLuma = sumLuma.toFloat() / samples.toFloat()
            val dynamicRange = maxLuma - minLuma
            // Accept dark night-vision scenes as long as they aren't a completely dead 0-value buffer
            return meanLuma >= 2.5f || dynamicRange >= 6
        }

        private fun applyRotationAndMirror(
            source: Bitmap,
            rotationDegrees: Int,
            mirrorHorizontally: Boolean
        ): Bitmap {
            if (rotationDegrees == 0 && !mirrorHorizontally) return source
            val matrix = Matrix().apply {
                if (rotationDegrees != 0) {
                    postRotate(rotationDegrees.toFloat())
                }
                if (mirrorHorizontally) {
                    postScale(-1f, 1f)
                }
            }
            return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }

        private fun cropToFillCenterAspect(
            source: Bitmap,
            viewportAspectRatio: Float
        ): Bitmap {
            val rect = computeFillCenterCropRect(source.width, source.height, viewportAspectRatio)
            if (rect.left == 0 && rect.top == 0 && rect.width() == source.width && rect.height() == source.height) {
                return source
            }
            return Bitmap.createBitmap(source, rect.left, rect.top, rect.width(), rect.height())
        }
    }
}
