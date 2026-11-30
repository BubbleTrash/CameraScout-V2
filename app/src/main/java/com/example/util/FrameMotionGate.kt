package com.example.util

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Adaptive Frame-Motion Gate for continuous live AI Vision scanning.
 *
 * Computes a fast `16 x 16` grayscale luminance fingerprint (~0.1ms) from each captured camera
 * frame and compares it against the last frame sent to Gemini Vision:
 * - If the phone is motionless on an unchanged scene with no pending temporal confirmations,
 *   redundant cloud API calls are skipped (saving battery, bandwidth, and latency) until the user
 *   pans/moves or the periodic heartbeat expires ([maxIdleBypassMs]).
 * - Always allows: manual scans, first scan after reset/lens flip/zoom/filter change, any frame
 *   when a borderline detection is awaiting 2nd-frame temporal confirmation, and genuine scene
 *   movement (`MAD >= madThreshold` or `changedCellFraction >= changedFractionThreshold`).
 */
class FrameMotionGate(
    private val gridDim: Int = 16,
    private val madThreshold: Float = 6.5f,
    private val cellDiffThreshold: Int = 14,
    private val changedFractionThreshold: Float = 0.14f,
    private val maxIdleBypassMs: Long = 18_000L
) {

    enum class GateReason {
        MANUAL_SCAN,
        INITIAL_SCAN,
        PENDING_CONFIRMATION,
        MOTION_DETECTED,
        HEARTBEAT_REFRESH,
        STATIC_SCENE_SKIPPED
    }

    data class GateDecision(
        val shouldAnalyze: Boolean,
        val reason: GateReason,
        val meanAbsDiff: Float,
        val changedCellFraction: Float
    )

    private val lock = Any()
    private var lastAnalyzedFingerprint: IntArray? = null
    private var lastAnalyzedUptimeMs: Long = 0L

    fun reset() {
        synchronized(lock) {
            lastAnalyzedFingerprint = null
            lastAnalyzedUptimeMs = 0L
        }
    }

    /**
     * Evaluates whether a captured [bitmap] should trigger a Gemini Vision cloud call.
     */
    fun evaluateFrame(
        bitmap: Bitmap,
        isContinuousBackground: Boolean,
        hasPendingTemporalCandidate: Boolean,
        nowUptimeMs: Long
    ): GateDecision {
        val fp = computeLuminanceFingerprint(bitmap, gridDim)
        return evaluateFingerprint(
            fingerprint = fp,
            isContinuousBackground = isContinuousBackground,
            hasPendingTemporalCandidate = hasPendingTemporalCandidate,
            nowUptimeMs = nowUptimeMs
        )
    }

    /**
     * Pure deterministic overload accepting a precomputed `gridDim * gridDim` grayscale fingerprint.
     */
    fun evaluateFingerprint(
        fingerprint: IntArray,
        isContinuousBackground: Boolean,
        hasPendingTemporalCandidate: Boolean,
        nowUptimeMs: Long
    ): GateDecision {
        synchronized(lock) {
            val prev = lastAnalyzedFingerprint
            if (!isContinuousBackground) {
                lastAnalyzedFingerprint = fingerprint
                lastAnalyzedUptimeMs = nowUptimeMs
                return GateDecision(
                    shouldAnalyze = true,
                    reason = GateReason.MANUAL_SCAN,
                    meanAbsDiff = 255f,
                    changedCellFraction = 1f
                )
            }

            if (prev == null || prev.size != fingerprint.size) {
                lastAnalyzedFingerprint = fingerprint
                lastAnalyzedUptimeMs = nowUptimeMs
                return GateDecision(
                    shouldAnalyze = true,
                    reason = GateReason.INITIAL_SCAN,
                    meanAbsDiff = 255f,
                    changedCellFraction = 1f
                )
            }

            var absSum = 0L
            var changedCells = 0
            for (i in fingerprint.indices) {
                val d = abs(fingerprint[i] - prev[i])
                absSum += d
                if (d >= cellDiffThreshold) changedCells++
            }
            val count = fingerprint.size.coerceAtLeast(1)
            val mad = absSum.toFloat() / count.toFloat()
            val changedFrac = changedCells.toFloat() / count.toFloat()

            if (hasPendingTemporalCandidate) {
                lastAnalyzedFingerprint = fingerprint
                lastAnalyzedUptimeMs = nowUptimeMs
                return GateDecision(
                    shouldAnalyze = true,
                    reason = GateReason.PENDING_CONFIRMATION,
                    meanAbsDiff = mad,
                    changedCellFraction = changedFrac
                )
            }

            if (mad >= madThreshold || changedFrac >= changedFractionThreshold) {
                lastAnalyzedFingerprint = fingerprint
                lastAnalyzedUptimeMs = nowUptimeMs
                return GateDecision(
                    shouldAnalyze = true,
                    reason = GateReason.MOTION_DETECTED,
                    meanAbsDiff = mad,
                    changedCellFraction = changedFrac
                )
            }

            if ((nowUptimeMs - lastAnalyzedUptimeMs) >= maxIdleBypassMs) {
                lastAnalyzedFingerprint = fingerprint
                lastAnalyzedUptimeMs = nowUptimeMs
                return GateDecision(
                    shouldAnalyze = true,
                    reason = GateReason.HEARTBEAT_REFRESH,
                    meanAbsDiff = mad,
                    changedCellFraction = changedFrac
                )
            }

            return GateDecision(
                shouldAnalyze = false,
                reason = GateReason.STATIC_SCENE_SKIPPED,
                meanAbsDiff = mad,
                changedCellFraction = changedFrac
            )
        }
    }

    companion object {
        fun computeLuminanceFingerprint(bitmap: Bitmap, gridDim: Int = 16): IntArray {
            val out = IntArray(gridDim * gridDim)
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return out
            val w = bitmap.width
            val h = bitmap.height
            for (gy in 0 until gridDim) {
                val py = (((gy + 0.5f) / gridDim) * h).toInt().coerceIn(0, h - 1)
                val rowOff = gy * gridDim
                for (gx in 0 until gridDim) {
                    val px = (((gx + 0.5f) / gridDim) * w).toInt().coerceIn(0, w - 1)
                    val pixel = bitmap.getPixel(px, py)
                    val r = (pixel shr 16) and 0xFF
                    val g = (pixel shr 8) and 0xFF
                    val b = pixel and 0xFF
                    out[rowOff + gx] = (r * 30 + g * 59 + b * 11) / 100
                }
            }
            return out
        }
    }
}
