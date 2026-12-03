package com.example.util

import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.SensorSnapshot
import com.example.data.model.ThreatLevel
import com.example.data.model.WirelessSignalItem
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin authoritative multi-modal fusion engine (M4).
 *
 * Combines semantic AI Vision (or corroborated [OnDeviceVisionFallback]) detections, 30 FPS spatial
 * motion anchors, optical IR/glint locks, 3-axis magnetometer anomalies, suspicious RF spectrum
 * signals, and active Room [DeviceSignatureEntity] entries.
 *
 * M4 Fixes:
 * 1. **Working RF corroboration branch**: Suspicious/high-threat wireless signals actively annotate
 *    `electronicSignature` and boost confidence even when magnetometer readings are at baseline.
 * 2. **Strict `CONCEALMENT_HOSTS` filter**: Filters genuinely to cameras, bugs, high/critical
 *    threats, or known concealment host fixtures (smoke detectors, chargers, outlets, clocks,
 *    vents, mirrors, PIR sensors) instead of passing every object with a non-blank room name.
 * 3. **Active-only catalog hydration**: Muted signatures never hydrate fused detections.
 */
object LiveObjectFusionEngine {

    private val CONCEALMENT_HOST_KEYWORDS = listOf(
        "smoke", "detector", "charger", "usb", "outlet", "socket", "clock", "vent",
        "grille", "mirror", "pir", "motion", "thermostat", "hook", "screw", "alarm",
        "diffuser", "bulb", "power strip", "adapter", "bezel", "sprinkler", "peephole",
        "sensor", "picture frame", "tissue box", "air freshener"
    )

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

        val enabledSignatures = activeSignatures.filter { it.isActiveInDetector }
        val magCorroborated = magSnap.deltaUt >= 18f
        val corroboratedRf = wirelessSignals
            .sortedWith(
                compareByDescending<WirelessSignalItem> { ThreatLevel.fromCode(it.threatLevel).severityRank }
                    .thenByDescending { it.rssiDbm }
            )
            .firstOrNull { sig ->
                ThreatLevel.fromCode(sig.threatLevel).severityRank >= ThreatLevel.HIGH.severityRank ||
                    sig.protocol.contains("Tracker", ignoreCase = true) ||
                    (sig.isHiddenSsid && sig.rssiDbm >= -55)
            }

        val magSignatureLabel = if (magCorroborated) {
            "${magSnap.signatureType.label} (${magSnap.magnitudeUt.formatUs(0)} µT)"
        } else {
            null
        }
        val rfSignatureLabel = corroboratedRf?.let { rf ->
            "RF ${rf.protocol} (${rf.rssiDbm} dBm • ${rf.vendorHint})"
        }

        val usedTrackIndices = mutableSetOf<Int>()
        val merged = mutableListOf<AiRecognizedDevice>()

        for (gem in geminiList) {
            val hydratedGem = if (settings.enableSignatureDbMatching && enabledSignatures.isNotEmpty() && gem.matchedSignatureId == null) {
                DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(gem, enabledSignatures)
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

            val isSurveillanceCandidate = stabilized.deviceCategory.uppercaseUs() in setOf(
                "SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE", "TRACKER_RF_BUG"
            )
            val rfBoost = if (corroboratedRf != null && isSurveillanceCandidate) 3 else 0
            val opticalBoost = if (nearbySpot != null) 4 else 0
            val boostedConfidence = (stabilized.confidence + opticalBoost + rfBoost).coerceAtMost(99)

            val resolvedElectronicSignature = when {
                magSignatureLabel != null && rfSignatureLabel != null && isSurveillanceCandidate ->
                    "$magSignatureLabel • $rfSignatureLabel"
                magSignatureLabel != null -> magSignatureLabel
                rfSignatureLabel != null && isSurveillanceCandidate -> rfSignatureLabel
                else -> stabilized.electronicSignature
            }

            merged.add(
                stabilized.copy(
                    confidence = boostedConfidence,
                    electronicSignature = resolvedElectronicSignature,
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

    private fun categoryPriority(category: String): Int = when (category.uppercaseUs()) {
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

    internal fun matchesTargetFilter(
        dev: AiRecognizedDevice,
        filter: AiDetectionTargetFilter
    ): Boolean = when (filter) {
        AiDetectionTargetFilter.ALL_FIXTURES -> true
        AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY ->
            dev.deviceCategory.uppercaseUs() in setOf(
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
                dev.threatLevel.uppercaseUs() in setOf("HIGH", "CRITICAL")
        AiDetectionTargetFilter.CONCEALMENT_HOSTS -> {
            val cat = dev.deviceCategory.uppercaseUs()
            val threat = dev.threatLevel.uppercaseUs()
            val combinedText = "${dev.objectName} ${dev.concealmentHost}".lowercaseUs()
            cat in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE", "TRACKER_RF_BUG") ||
                threat in setOf("HIGH", "CRITICAL") ||
                CONCEALMENT_HOST_KEYWORDS.any { kw -> combinedText.contains(kw) }
        }
        AiDetectionTargetFilter.HIGH_THREAT_ONLY ->
            dev.deviceCategory.uppercaseUs() in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA") ||
                dev.threatLevel.uppercaseUs() in setOf("HIGH", "CRITICAL")
    }
}

/**
 * Instantiable M4 contract wrapper for dependency injection in `AppContainer` and ViewModels,
 * delegating directly to [LiveObjectFusionEngine].
 */
class MultiModalFusionEngine {
    fun fuse(
        aiDetections: List<AiRecognizedDevice>,
        motionAnchors: List<AiRecognizedDevice>,
        opticalHotspots: List<OpticalAnomalyPoint>,
        sensorSnapshot: SensorSnapshot,
        wirelessSignals: List<WirelessSignalItem>,
        settings: AiDetectorSettings,
        activeSignatures: List<DeviceSignatureEntity>,
        nowUptimeMs: Long
    ): List<AiRecognizedDevice> = LiveObjectFusionEngine.fuse(
        geminiRawList = aiDetections,
        mlKitList = motionAnchors,
        hotspots = opticalHotspots,
        magSnap = sensorSnapshot,
        wirelessSignals = wirelessSignals,
        settings = settings,
        activeSignatures = activeSignatures,
        nowUptimeMs = nowUptimeMs
    )
}
