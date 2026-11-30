package com.example.util

import com.example.data.model.AiRecognizedDevice
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-frame temporal confirmation engine for continuous live AI scanning.
 *
 * Reduces single-frame transient false alarms while keeping high-confidence locks instantaneous:
 * - Manual scans (`isContinuousBackground == false`) confirm immediately.
 * - High-confidence detections (`confidence >= immediateConfirmConfidence`, default 80%) confirm
 *   immediately and are allowed to trigger audio/haptic alerts and cloud auto-logging right away.
 * - Borderline detections (`confidence < 80%`) during continuous background scanning must match
 *   a detection in the immediately preceding AI scan by `IoU >= 0.30` (within [maxHistoryAgeMs])
 *   before triggering audio/haptic alerts or cloud auto-logging.
 * - An empty scan clears pending candidates immediately so unrelated single-frame blips separated
 *   by empty frames can never falsely cross-confirm.
 */
class TemporalDetectionConfirmer(
    private val immediateConfirmConfidence: Int = 80,
    private val iouMatchThreshold: Float = 0.30f,
    private val maxHistoryAgeMs: Long = 12_000L
) {

    data class ConfirmationOutcome(
        val displayDevices: List<AiRecognizedDevice>,
        val confirmedAlertDevices: List<AiRecognizedDevice>,
        val hasPendingCandidates: Boolean
    )

    private data class TrackedCandidate(
        val device: AiRecognizedDevice,
        val consecutiveCount: Int,
        val lastSeenUptimeMs: Long
    )

    private val lock = Any()
    private val previousCandidates = mutableListOf<TrackedCandidate>()

    fun clear() {
        synchronized(lock) {
            previousCandidates.clear()
        }
    }

    fun hasPendingCandidates(nowUptimeMs: Long): Boolean {
        synchronized(lock) {
            pruneExpiredLocked(nowUptimeMs)
            return previousCandidates.any { it.consecutiveCount == 1 && it.device.confidence < immediateConfirmConfidence }
        }
    }

    fun evaluateScan(
        devices: List<AiRecognizedDevice>,
        isContinuousBackground: Boolean,
        nowUptimeMs: Long
    ): ConfirmationOutcome {
        synchronized(lock) {
            pruneExpiredLocked(nowUptimeMs)

            if (devices.isEmpty()) {
                previousCandidates.clear()
                return ConfirmationOutcome(
                    displayDevices = emptyList(),
                    confirmedAlertDevices = emptyList(),
                    hasPendingCandidates = false
                )
            }

            if (!isContinuousBackground) {
                // User-initiated manual scan confirms immediately and seeds history for continuity
                previousCandidates.clear()
                devices.forEach { dev ->
                    previousCandidates.add(
                        TrackedCandidate(
                            device = dev,
                            consecutiveCount = 2,
                            lastSeenUptimeMs = nowUptimeMs
                        )
                    )
                }
                return ConfirmationOutcome(
                    displayDevices = devices,
                    confirmedAlertDevices = devices,
                    hasPendingCandidates = false
                )
            }

            val nextCandidates = mutableListOf<TrackedCandidate>()
            val matchedPrevIndices = mutableSetOf<Int>()
            val displayList = mutableListOf<AiRecognizedDevice>()
            val confirmedAlertList = mutableListOf<AiRecognizedDevice>()

            for (dev in devices) {
                var bestPrevIdx = -1
                var bestIoU = iouMatchThreshold
                for (i in previousCandidates.indices) {
                    if (i in matchedPrevIndices) continue
                    val prev = previousCandidates[i]
                    if (!areCategoriesCompatible(prev.device.deviceCategory, dev.deviceCategory)) continue
                    val iou = computeBoxIoU(prev.device, dev)
                    if (iou >= bestIoU) {
                        bestIoU = iou
                        bestPrevIdx = i
                    }
                }

                val consecutiveCount = if (bestPrevIdx >= 0) {
                    matchedPrevIndices.add(bestPrevIdx)
                    (previousCandidates[bestPrevIdx].consecutiveCount + 1).coerceAtMost(10)
                } else {
                    1
                }

                val isConfirmed = dev.confidence >= immediateConfirmConfidence || consecutiveCount >= 2

                val annotated = if (isConfirmed && consecutiveCount >= 2 && dev.confidence < immediateConfirmConfidence) {
                    val boosted = (dev.confidence + 3).coerceAtMost(95)
                    val note = if (dev.explanation.contains("2-Frame Confirmed", ignoreCase = true)) {
                        dev.explanation
                    } else {
                        "${dev.explanation} • 2-Frame Confirmed"
                    }
                    dev.copy(confidence = boosted, explanation = note)
                } else if (!isConfirmed) {
                    val note = if (dev.explanation.startsWith("Verifying (1/2):")) {
                        dev.explanation
                    } else {
                        "Verifying (1/2): ${dev.explanation}"
                    }
                    dev.copy(explanation = note)
                } else {
                    dev
                }

                nextCandidates.add(
                    TrackedCandidate(
                        device = annotated,
                        consecutiveCount = consecutiveCount,
                        lastSeenUptimeMs = nowUptimeMs
                    )
                )
                displayList.add(annotated)
                if (isConfirmed) {
                    confirmedAlertList.add(annotated)
                }
            }

            previousCandidates.clear()
            previousCandidates.addAll(nextCandidates)

            val hasPending = nextCandidates.any {
                it.consecutiveCount == 1 && it.device.confidence < immediateConfirmConfidence
            }

            return ConfirmationOutcome(
                displayDevices = displayList,
                confirmedAlertDevices = confirmedAlertList,
                hasPendingCandidates = hasPending
            )
        }
    }

    private fun pruneExpiredLocked(nowUptimeMs: Long) {
        previousCandidates.removeAll { (nowUptimeMs - it.lastSeenUptimeMs) > maxHistoryAgeMs }
    }

    companion object {
        private fun areCategoriesCompatible(a: String, b: String): Boolean {
            val ua = a.uppercase(Locale.US)
            val ub = b.uppercase(Locale.US)
            if (ua == ub) return true
            val cameraFamily = setOf("SECURITY_CAMERA", "HIDDEN_CAMERA")
            if (ua in cameraFamily && ub in cameraFamily) return true
            return false
        }

        fun computeBoxIoU(a: AiRecognizedDevice, b: AiRecognizedDevice): Float {
            val interLeft = max(a.boxXMin, b.boxXMin)
            val interTop = max(a.boxYMin, b.boxYMin)
            val interRight = min(a.boxXMax, b.boxXMax)
            val interBottom = min(a.boxYMax, b.boxYMax)
            val interW = (interRight - interLeft).coerceAtLeast(0f)
            val interH = (interBottom - interTop).coerceAtLeast(0f)
            val interArea = interW * interH
            if (interArea <= 0f) return 0f
            val areaA = (a.boxXMax - a.boxXMin).coerceAtLeast(0f) * (a.boxYMax - a.boxYMin).coerceAtLeast(0f)
            val areaB = (b.boxXMax - b.boxXMin).coerceAtLeast(0f) * (b.boxYMax - b.boxYMin).coerceAtLeast(0f)
            val union = (areaA + areaB - interArea).coerceAtLeast(1e-5f)
            return (interArea / union).coerceIn(0f, 1f)
        }
    }
}
