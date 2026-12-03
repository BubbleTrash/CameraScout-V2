package com.example.util

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import androidx.camera.core.ImageProxy
import com.example.data.ai.OpticalFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Thread-safe, zero-idle-allocation on-demand CameraX frame capture helper.
 *
 * Captures the very next real camera `ImageProxy` inside `ImageAnalysis`, rotates it to match
 * screen orientation, mirrors front-camera feeds, center-crops it to the exact `PreviewView`
 * `FILL_CENTER` aspect ratio, verifies the image is not blank, and recycles any orphaned bitmap
 * deterministically on timeout or coroutine cancellation.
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
     * Returns `null` if no valid camera frame arrives within [timeoutMs] and recycles any late
     * bitmap on cancellation to guarantee zero bitmap leaks.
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
        cancelAndRecycle(pendingCapture.getAndSet(req))
        try {
            val result = withTimeoutOrNull(timeoutMs) {
                deferred.await()
            }
            if (result == null) {
                pendingCapture.compareAndSet(req, null)
                deferred.cancel()
                if (deferred.isCompleted && !deferred.isCancelled) {
                    val lateBitmap = runCatching { deferred.getCompleted() }.getOrNull()
                    if (lateBitmap != null && !lateBitmap.isRecycled) {
                        return lateBitmap
                    }
                }
            }
            return result
        } catch (ce: CancellationException) {
            pendingCapture.compareAndSet(req, null)
            cancelAndRecycle(req)
            throw ce
        }
    }

    /**
     * Cancels any waiting capture request (for example when the camera screen is disposed) and
     * recycles any bitmap that completed concurrently.
     */
    fun cancelPending() {
        cancelAndRecycle(pendingCapture.getAndSet(null))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun cancelAndRecycle(pending: PendingCapture?) {
        if (pending == null) return
        if (pending.deferred.isCompleted && !pending.deferred.isCancelled) {
            val bmp = runCatching { pending.deferred.getCompleted() }.getOrNull()
            if (bmp != null && !bmp.isRecycled) {
                bmp.recycle()
            }
        } else {
            pending.deferred.complete(null)
        }
    }

    companion object {
        /**
         * Encodes [bitmap] to compressed JPEG bytes under [maxDimension], recycling any temporary
         * scaled bitmap cleanly.
         */
        fun encodeBitmapToJpeg(
            bitmap: Bitmap,
            maxDimension: Int = 1024,
            quality: Int = 85
        ): ByteArray {
            if (bitmap.isRecycled) return ByteArray(0)
            val width = bitmap.width
            val height = bitmap.height
            val target = if (width <= maxDimension && height <= maxDimension) {
                bitmap
            } else {
                val ratio = width.toFloat() / height.coerceAtLeast(1).toFloat()
                val (tw, th) = if (width > height) {
                    maxDimension to (maxDimension / ratio).toInt().coerceAtLeast(1)
                } else {
                    (maxDimension * ratio).toInt().coerceAtLeast(1) to maxDimension
                }
                Bitmap.createScaledBitmap(bitmap, tw, th, true)
            }
            return try {
                val baos = ByteArrayOutputStream()
                target.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 100), baos)
                baos.toByteArray()
            } finally {
                if (target !== bitmap && !target.isRecycled) {
                    target.recycle()
                }
            }
        }

        /**
         * Copies a CameraX YUV_420_888 [ImageProxy] into a detached pure-Kotlin [OpticalFrame]
         * snapshot for hardware-synced strobe or vision processing.
         */
        fun extractOpticalFrame(
            proxy: ImageProxy,
            useFrontCamera: Boolean,
            torchActive: Boolean
        ): OpticalFrame? {
            return try {
                val yPlane = proxy.planes.firstOrNull() ?: return null
                val uPlane = proxy.planes.getOrNull(1)
                val vPlane = proxy.planes.getOrNull(2)

                val yBuf = yPlane.buffer.duplicate().apply { rewind() }
                val yBytes = ByteArray(yBuf.remaining()).also { yBuf.get(it) }

                val uBytes = uPlane?.buffer?.duplicate()?.apply { rewind() }?.let { buf ->
                    ByteArray(buf.remaining()).also { buf.get(it) }
                } ?: ByteArray(0)

                val vBytes = vPlane?.buffer?.duplicate()?.apply { rewind() }?.let { buf ->
                    ByteArray(buf.remaining()).also { buf.get(it) }
                } ?: ByteArray(0)

                OpticalFrame(
                    width = proxy.width,
                    height = proxy.height,
                    yPlane = yBytes,
                    uPlane = uBytes,
                    vPlane = vBytes,
                    yRowStride = yPlane.rowStride,
                    uvRowStride = uPlane?.rowStride ?: 0,
                    uvPixelStride = uPlane?.pixelStride ?: 1,
                    rotationDegrees = proxy.imageInfo.rotationDegrees,
                    isFrontCamera = useFrontCamera,
                    timestampNs = proxy.imageInfo.timestamp,
                    torchActive = torchActive
                )
            } catch (_: Exception) {
                null
            }
        }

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
                val cropW = (sourceHeight * viewportAspectRatio).roundToInt().coerceIn(1, sourceWidth)
                val left = ((sourceWidth - cropW) / 2).coerceIn(0, sourceWidth - cropW)
                Rect(left, 0, left + cropW, sourceHeight)
            } else {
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
