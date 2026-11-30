package com.example.util

import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.SensorSnapshot
import com.example.data.model.WirelessSignalItem
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin authoritative multi-modal fusion engine.
 *
 * ANTI-FALSE-POSITIVE ARCHITECTURE:
 * - Gemini AI Vision (`geminiRawList`) is the sole authoritative source for semantic object
 *   detections (visible working security cameras, hidden cameras, listening devices, electronics).
 * - Unverified 30 FPS luminance-gradient contours (`mlKitList`) are NEVER emitted standalone as
 *   phantom devices on the HUD.
 * - When `enableOnDeviceMotionTracking` is enabled and a 30 FPS contour genuinely overlaps an
 *   active Gemini box (`IoU >= 0.25` and center distance `<= 0.18`), it gently anchors/smooths
 *   the Gemini box (`70% Gemini + 30% tracked`) without distorting Gemini's localization.
 * - Confirmed optical IR/glint crosshairs and elevated EM/RF telemetry annotate overlapping AI
 *   detections with live sensor lock badges.
 */
object LiveObjectFusionEngine {

    fun fuse(
        geminiRawList: List<AiRecognizedDevice>,
        mlKitList: List<AiRecognizedDevice>,
        hotspots: List<OpticalAnomalyPoint>,
        magSnap: SensorSnapshot,
        wirelessSignals: List<WirelessSignalItem>,
        settings: AiDetectorSettings,
        activeSignatures: List<DeviceSignatureEntity>,
        nowUptimeMs: Long
    ): List<AiRecognizedDevice> {
        val geminiList = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
            devices = geminiRawList,
            settings = settings,
            nowUptimeMs = nowUptimeMs
        )
        if (geminiList.isEmpty()) return emptyList()

        val activeTrackedList = if (settings.enableOnDeviceMotionTracking) {
            DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
                devices = mlKitList,
                settings = settings,
                nowUptimeMs = nowUptimeMs
            )
        } else {
            emptyList()
        }

        val topWifi = wirelessSignals.firstOrNull()
        val liveEmSignature = when {
            magSnap.deltaUt >= 18f ->
                "${magSnap.signatureType.label} (${String.format(Locale.US, "%.0f", magSnap.magnitudeUt)} µT)"
            topWifi != null ->
                "RF ${topWifi.protocol} (${topWifi.rssiDbm} dBm • ${topWifi.vendorHint})"
            else -> null
        }

        val usedTrackIndices = mutableSetOf<Int>()
        val merged = mutableListOf<AiRecognizedDevice>()

        for (gem in geminiList) {
            val hydratedGem = if (settings.enableSignatureDbMatching && activeSignatures.isNotEmpty() && gem.matchedSignatureId == null) {
                DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(gem, activeSignatures)
            } else {
                gem
            }

            // Find best overlapping 30 FPS motion anchor strictly for smooth box stabilization
            var bestTrackIdx = -1
            var bestOverlap = 0.25f
            if (activeTrackedList.isNotEmpty()) {
                for (tIdx in activeTrackedList.indices) {
                    if (tIdx in usedTrackIndices) continue
                    val tr = activeTrackedList[tIdx]
                    val centerDist = hypot(tr.boxCenterX - hydratedGem.boxCenterX, tr.boxCenterY - hydratedGem.boxCenterY)
                    val iou = computeBoxIoU(hydratedGem, tr)
                    if (iou >= bestOverlap && centerDist <= 0.18f) {
                        bestOverlap = iou
                        bestTrackIdx = tIdx
                    }
                }
            }

            val stabilized = if (bestTrackIdx >= 0) {
                usedTrackIndices.add(bestTrackIdx)
                val tr = activeTrackedList[bestTrackIdx]
                // Blend 70% authoritative Gemini box + 30% live motion anchor to prevent coarse grid drift
                val bxMin = (hydratedGem.boxXMin * 0.70f + tr.boxXMin * 0.30f).coerceIn(0.01f, 0.90f)
                val byMin = (hydratedGem.boxYMin * 0.70f + tr.boxYMin * 0.30f).coerceIn(0.01f, 0.90f)
                val bxMax = (hydratedGem.boxXMax * 0.70f + tr.boxXMax * 0.30f).coerceIn(bxMin + 0.05f, 0.99f)
                val byMax = (hydratedGem.boxYMax * 0.70f + tr.boxYMax * 0.30f).coerceIn(byMin + 0.05f, 0.99f)
                hydratedGem.copy(
                    boxCenterX = ((bxMin + bxMax) * 0.5f).coerceIn(0.04f, 0.96f),
                    boxCenterY = ((byMin + byMax) * 0.5f).coerceIn(0.04f, 0.96f),
                    boxXMin = bxMin,
                    boxYMin = byMin,
                    boxXMax = bxMax,
                    boxYMax = byMax,
                    trackingId = tr.trackingId,
                    isLiveTracked = true
                )
            } else {
                hydratedGem
            }

            val nearbySpot = hotspots.minByOrNull {
                hypot(it.normalizedX - stabilized.boxCenterX, it.normalizedY - stabilized.boxCenterY)
            }?.takeIf {
                hypot(it.normalizedX - stabilized.boxCenterX, it.normalizedY - stabilized.boxCenterY) <= 0.22f
            }

            val boostedConfidence = if (nearbySpot != null) {
                (stabilized.confidence + 4).coerceAtMost(99)
            } else {
                stabilized.confidence
            }

            merged.add(
                stabilized.copy(
                    confidence = boostedConfidence,
                    electronicSignature = if (magSnap.deltaUt >= 18f && liveEmSignature != null) liveEmSignature else stabilized.electronicSignature,
                    irSignalStatus = if (nearbySpot?.signatureKind == "IR_SIGNAL") "Active 850/940nm IR Locked" else stabilized.irSignalStatus,
                    glintSignature = if (nearbySpot?.signatureKind == "CAMERA_GLINT") "Pinpoint Lens Glint Locked" else stabilized.glintSignature
                )
            )
        }

        return merged
            .filter { dev ->
                dev.confidence >= settings.minConfidencePercent &&
                    matchesTargetFilter(dev, settings.targetFilter)
            }
            .sortedWith(
                compareByDescending<AiRecognizedDevice> { categoryPriority(it.deviceCategory) }
                    .thenByDescending { it.confidence }
            )
            .take(settings.maxLabelsOnScreen)
    }

    private fun categoryPriority(category: String): Int = when (category.uppercase(Locale.US)) {
        "HIDDEN_CAMERA" -> 4
        "SECURITY_CAMERA" -> 3
        "LISTENING_DEVICE", "TRACKER_RF_BUG" -> 2
        else -> 1
    }

    private fun computeBoxIoU(a: AiRecognizedDevice, b: AiRecognizedDevice): Float {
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

    private fun matchesTargetFilter(
        dev: AiRecognizedDevice,
        filter: AiDetectionTargetFilter
    ): Boolean = when (filter) {
        AiDetectionTargetFilter.ALL_FIXTURES -> true
        AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY ->
            dev.deviceCategory.uppercase(Locale.US) in setOf(
                "SECURITY_CAMERA",
                "HIDDEN_CAMERA",
                "LISTENING_DEVICE",
                "TRACKER_RF_BUG"
            ) ||
                dev.objectName.contains("cam", ignoreCase = true) ||
                dev.objectName.contains("cctv", ignoreCase = true) ||
                dev.objectName.contains("doorbell", ignoreCase = true) ||
                dev.objectName.contains("bug", ignoreCase = true) ||
                dev.objectName.contains("mic", ignoreCase = true) ||
                dev.objectName.contains("listen", ignoreCase = true) ||
                dev.objectName.contains("pinhole", ignoreCase = true) ||
                dev.objectName.contains("record", ignoreCase = true) ||
                dev.threatLevel.uppercase(Locale.US) in setOf("HIGH", "CRITICAL")
        AiDetectionTargetFilter.CONCEALMENT_HOSTS ->
            dev.deviceCategory.uppercase(Locale.US) in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE") ||
                dev.threatLevel.uppercase(Locale.US) in setOf("MEDIUM", "HIGH", "CRITICAL") ||
                dev.concealmentHost.isNotBlank()
        AiDetectionTargetFilter.HIGH_THREAT_ONLY ->
            dev.deviceCategory.uppercase(Locale.US) in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA") ||
                dev.threatLevel.uppercase(Locale.US) in setOf("HIGH", "CRITICAL")
    }
}
