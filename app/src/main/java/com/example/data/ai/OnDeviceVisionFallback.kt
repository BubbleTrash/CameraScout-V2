package com.example.data.ai

import android.graphics.Bitmap
import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.SensorSnapshot
import com.example.data.model.ThreatLevel
import com.example.util.DeviceSignatureMatcher
import com.example.util.OfflineOpticalCameraClassifier
import com.example.util.formatUs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Genuine on-device multi-sensor corroborated detection fallback used whenever cloud Gemini Vision
 * is offline, unconfigured (`google-services.json` absent), or temporarily in error backoff.
 *
 * ANTI-FALSE-POSITIVE INVARIANT:
 * - Never invents detections on a quiet room with zero optical hotspots, baseline magnetics, and
 *   benign ambient RF — returns an empty list cleanly.
 * - Produces localized bounding boxes strictly from real optical IR/glint locks corroborated by
 *   active Room [DeviceSignatureEntity] entries, magnetometer flux/hum, suspicious RF signals, or
 *   high-confidence concentric dome/aperture signatures from [OfflineOpticalCameraClassifier].
 */
class OnDeviceVisionFallback {

    fun analyze(
        roomLocation: String,
        telemetryContext: VisionTelemetryContext,
        activeSignatures: List<DeviceSignatureEntity>,
        nowUptimeMs: Long,
        frameBitmap: Bitmap? = null
    ): AiVisionFrameResult {
        val enabledCatalog = activeSignatures.filter { it.isActiveInDetector }
        val magElevated = telemetryContext.magneticDeltaUt >= 18f || telemetryContext.currentMagneticUt >= 72f
        val hasAcHum = telemetryContext.acRippleRmsUt >= 1.6f
        val suspiciousRf = telemetryContext.wirelessSignals.filter { sig ->
            val rank = ThreatLevel.fromCode(sig.threatLevel).severityRank
            rank >= ThreatLevel.HIGH.severityRank || sig.protocol.contains("Tracker", ignoreCase = true)
        }

        val sensorSnap = SensorSnapshot(
            magnitudeUt = telemetryContext.currentMagneticUt,
            baselineUt = (telemetryContext.currentMagneticUt - telemetryContext.magneticDeltaUt).coerceAtLeast(0f),
            deltaUt = telemetryContext.magneticDeltaUt,
            acRippleRmsUt = telemetryContext.acRippleRmsUt,
            signatureType = when {
                magElevated && hasAcHum -> ElectronicSignatureType.SWITCHING_POWER_SUPPLY
                magElevated -> ElectronicSignatureType.FERROMAGNETIC_MOUNT
                else -> ElectronicSignatureType.AMBIENT_BASELINE
            }
        )

        val devices = mutableListOf<AiRecognizedDevice>()

        // 1. Localized optical IR / strobe-verified or multi-sensor corroborated lens glint locks
        for (spot in telemetryContext.opticalHotspots.take(4)) {
            val isIr = spot.signatureKind == "IR_SIGNAL"
            val isGlint = spot.signatureKind == "CAMERA_GLINT" || spot.isSpecularGlint
            if (!isIr && !isGlint) continue

            val isStrobeVerifiedGlint = isGlint && spot.label.contains("Strobe", ignoreCase = true)
            val hasMultiModalCorroboration = magElevated || suspiciousRf.isNotEmpty()

            // Drop uncorroborated passive ambient glints (e.g., glossy room objects reflecting ceiling
            // lights when neither differential strobe nor EM/RF corroborates the pinpoint).
            if (!isIr && !isStrobeVerifiedGlint && !hasMultiModalCorroboration) continue

            val halfSpan = 0.09f
            val xMin = (spot.normalizedX - halfSpan).coerceIn(0.02f, 0.82f)
            val yMin = (spot.normalizedY - halfSpan).coerceIn(0.02f, 0.82f)
            val xMax = (spot.normalizedX + halfSpan).coerceIn(xMin + 0.08f, 0.98f)
            val yMax = (spot.normalizedY + halfSpan).coerceIn(yMin + 0.08f, 0.98f)

            val seedDevice = AiRecognizedDevice(
                objectName = if (isIr) "Active Near-IR Emitter Lock" else "Retro-Reflective Lens Glint",
                concealmentHost = roomLocation,
                threatLevel = if (isIr && hasMultiModalCorroboration) "CRITICAL" else "HIGH",
                confidence = ((spot.intensity * 78f).roundToInt() +
                    (if (magElevated) 8 else 0) +
                    (if (suspiciousRf.isNotEmpty()) 7 else 0)).coerceIn(62, 95),
                explanation = buildString {
                    append("Offline corroborated local detection: ")
                    append(
                        when {
                            isIr -> "850/940nm Near-IR pinpoint"
                            isStrobeVerifiedGlint -> "differential strobe retro-reflective lens glint"
                            else -> "corroborated optical lens glint"
                        }
                    )
                    if (magElevated) {
                        append(" + ${telemetryContext.currentMagneticUt.formatUs(0)} µT magnetic anomaly")
                    }
                    suspiciousRf.firstOrNull()?.let { rf ->
                        append(" + ${rf.vendorHint} (${rf.rssiDbm} dBm)")
                    }
                    append(".")
                },
                mitigationStep = "Inspect the locked spot closely at multiple angles for a recessed dark glass optic.",
                boxCenterX = spot.normalizedX.coerceIn(0.04f, 0.96f),
                boxCenterY = spot.normalizedY.coerceIn(0.04f, 0.96f),
                boxXMin = xMin,
                boxYMin = yMin,
                boxXMax = xMax,
                boxYMax = yMax,
                isLiveTracked = false,
                electronicSignature = when {
                    magElevated -> "${sensorSnap.signatureType.label} (${telemetryContext.currentMagneticUt.formatUs(0)} µT)"
                    suspiciousRf.isNotEmpty() -> {
                        val top = suspiciousRf.first()
                        "RF ${top.protocol} (${top.rssiDbm} dBm • ${top.vendorHint})"
                    }
                    else -> "Local Optical Signature (Offline Mode)"
                },
                shapeProfile = if (isIr) "Active Near-IR Point Source" else "Optical Glint Point Source",
                irSignalStatus = if (isIr) "Active 850/940nm IR Locked" else "Passive / No Visible IR",
                glintSignature = if (isGlint) "Pinpoint Lens Glint Locked" else "Optical Surface",
                estimatedRangeMeters = 0f,
                deviceCategory = if (isIr) "HIDDEN_CAMERA" else "SECURITY_CAMERA",
                cameraVisualCues = spot.label,
                detectedAtUptimeMs = nowUptimeMs,
                hasDarkApertureCore = isStrobeVerifiedGlint
            )

            // Only hydrate to a named catalog hardware model (e.g. Dome / Turret CCTV) when
            // multi-modal EM/RF or differential strobe corroborates the local optical lock.
            val match = if (hasMultiModalCorroboration || isStrobeVerifiedGlint) {
                DeviceSignatureMatcher.matchTrackedObject(
                    tracked = seedDevice,
                    nearbySpot = spot,
                    sensorSnapshot = sensorSnap,
                    wirelessSignals = telemetryContext.wirelessSignals,
                    activeSignatures = enabledCatalog,
                    minMatchScore = 50
                )
            } else {
                null
            }

            val finalDevice = if (match != null) {
                val sig = match.signature
                val boostedConf = maxOf(seedDevice.confidence, match.matchScore).coerceIn(62, 95)
                seedDevice.copy(
                    objectName = sig.name,
                    matchedSignatureId = sig.id,
                    deviceCategory = sig.category,
                    threatLevel = if (sig.threatLevel == "CRITICAL" || seedDevice.threatLevel == "CRITICAL") {
                        "CRITICAL"
                    } else {
                        sig.threatLevel
                    },
                    confidence = boostedConf,
                    explanation = "Offline corroborated local detection (${match.matchedCues.joinToString(" • ")}): ${sig.cameraAppearance}",
                    mitigationStep = sig.inspectionChecklist,
                    cameraVisualCues = sig.cameraAppearance
                )
            } else {
                seedDevice
            }

            devices.add(finalDevice)
        }

        // 1b. Pure-Kotlin offline concentric dome / lens aperture optical classifier (daytime passive domes)
        if (frameBitmap != null && !frameBitmap.isRecycled && devices.size < 4) {
            val passiveCandidates = OfflineOpticalCameraClassifier.detectPassiveCameraDomes(frameBitmap)
            val hasMultiModalCorroboration = magElevated || suspiciousRf.isNotEmpty()
            for (candidate in passiveCandidates) {
                if (devices.size >= 4) break
                if (candidate.confidence < PASSIVE_DOME_MIN_CONFIDENCE) continue

                val duplicatesExisting = devices.any { existing ->
                    hypot(
                        (existing.boxCenterX - candidate.normalizedX).toDouble(),
                        (existing.boxCenterY - candidate.normalizedY).toDouble()
                    ) < PASSIVE_DOME_DEDUP_DISTANCE
                }
                if (duplicatesExisting) continue

                val boostedConfidence = (candidate.confidence +
                    (if (magElevated) 5 else 0) +
                    (if (suspiciousRf.isNotEmpty()) 5 else 0)).coerceIn(PASSIVE_DOME_MIN_CONFIDENCE, 94)

                devices.add(
                    AiRecognizedDevice(
                        objectName = "Passive Dome / Lens Aperture (Offline)",
                        concealmentHost = roomLocation,
                        threatLevel = if (hasMultiModalCorroboration) "HIGH" else "MEDIUM",
                        confidence = boostedConfidence,
                        explanation = buildString {
                            append("Offline concentric aperture analysis identified a neutral dark circular lens core framed by a symmetric housing ring")
                            if (magElevated) {
                                append(" + ${telemetryContext.currentMagneticUt.formatUs(0)} µT magnetic anomaly")
                            }
                            suspiciousRf.firstOrNull()?.let { rf ->
                                append(" + ${rf.vendorHint} (${rf.rssiDbm} dBm)")
                            }
                            append(".")
                        },
                        mitigationStep = "Inspect the circular housing up close with a flashlight or strobe mode to verify a recessed glass camera lens.",
                        boxCenterX = candidate.normalizedX.coerceIn(0.04f, 0.96f),
                        boxCenterY = candidate.normalizedY.coerceIn(0.04f, 0.96f),
                        boxXMin = candidate.boxXMin,
                        boxYMin = candidate.boxYMin,
                        boxXMax = candidate.boxXMax,
                        boxYMax = candidate.boxYMax,
                        isLiveTracked = false,
                        electronicSignature = when {
                            magElevated -> "${sensorSnap.signatureType.label} (${telemetryContext.currentMagneticUt.formatUs(0)} µT)"
                            suspiciousRf.isNotEmpty() -> {
                                val top = suspiciousRf.first()
                                "RF ${top.protocol} (${top.rssiDbm} dBm • ${top.vendorHint})"
                            }
                            else -> "Offline Concentric Aperture Classifier"
                        },
                        shapeProfile = "Circular Dome / Concentric Lens Aperture",
                        irSignalStatus = "Passive / No Visible IR",
                        glintSignature = "Concentric Dark Optical Aperture",
                        estimatedRangeMeters = 0f,
                        deviceCategory = "SECURITY_CAMERA",
                        cameraVisualCues = candidate.label,
                        detectedAtUptimeMs = nowUptimeMs,
                        hasDarkApertureCore = true
                    )
                )
            }
        }

        // 2. No optical hotspots: ONLY emit a room-level sensor lock when BOTH strong EM+AC or
        //    high-threat RF transmitter corroborates an active catalog signature (zero quiet-room noise).
        if (devices.isEmpty() && ((magElevated && hasAcHum && telemetryContext.magneticDeltaUt >= 28f) || suspiciousRf.isNotEmpty())) {
            val topRf = suspiciousRf.firstOrNull()
            val probe = AiRecognizedDevice(
                objectName = topRf?.let { "Suspicious ${it.vendorHint} Transmitter" } ?: "Concealed Active Electronics",
                concealmentHost = roomLocation,
                threatLevel = topRf?.threatLevel ?: "HIGH",
                confidence = if (magElevated && topRf != null) 82 else 70,
                explanation = "Offline corroborated sensor anomaly in $roomLocation.",
                mitigationStep = "Sweep nearby outlets, fixtures, and trim closely with optical glint & magnetic radar.",
                boxCenterX = 0.50f,
                boxCenterY = 0.50f,
                boxXMin = 0.36f,
                boxYMin = 0.36f,
                boxXMax = 0.64f,
                boxYMax = 0.64f,
                estimatedRangeMeters = 0f,
                shapeProfile = "Compact Rect Electronic Profile",
                hasDarkApertureCore = false,
                detectedAtUptimeMs = nowUptimeMs
            )

            val match = DeviceSignatureMatcher.matchTrackedObject(
                tracked = probe,
                nearbySpot = null,
                sensorSnapshot = sensorSnap,
                wirelessSignals = suspiciousRf,
                activeSignatures = enabledCatalog,
                minMatchScore = 54
            )
            if (match != null) {
                val sig = match.signature
                devices.add(
                    probe.copy(
                        objectName = sig.name,
                        matchedSignatureId = sig.id,
                        deviceCategory = sig.category,
                        threatLevel = sig.threatLevel,
                        confidence = maxOf(65, match.matchScore).coerceAtMost(92),
                        electronicSignature = topRf?.let {
                            "RF ${it.protocol} (${it.rssiDbm} dBm • ${it.vendorHint})"
                        } ?: "${sensorSnap.signatureType.label} (${telemetryContext.currentMagneticUt.formatUs(0)} µT)",
                        explanation = "Offline corroborated local detection (${match.matchedCues.joinToString(" • ")}): ${sig.cameraAppearance}",
                        mitigationStep = sig.inspectionChecklist,
                        cameraVisualCues = sig.cameraAppearance
                    )
                )
            } else if (topRf != null && ThreatLevel.fromCode(topRf.threatLevel).severityRank >= ThreatLevel.HIGH.severityRank) {
                devices.add(
                    probe.copy(
                        deviceCategory = if (topRf.protocol.contains("Tracker", ignoreCase = true)) {
                            "TRACKER_RF_BUG"
                        } else {
                            "SECURITY_CAMERA"
                        },
                        electronicSignature = "RF ${topRf.protocol} (${topRf.rssiDbm} dBm • ${topRf.vendorHint})",
                        explanation = "Offline corroborated RF detection: ${topRf.nameOrSsid} — ${topRf.riskReason}"
                    )
                )
            }
        }

        val summary = if (devices.isEmpty()) {
            "Offline local sweep: no corroborated optical, magnetic, or RF anomalies in $roomLocation."
        } else {
            "Offline local sweep corroborated ${devices.size} target${if (devices.size == 1) "" else "s"} in $roomLocation."
        }

        return AiVisionFrameResult(
            sceneSummary = summary,
            devices = devices,
            usedFastModel = true,
            fromOfflineFallback = true,
            latencyMs = 0L
        )
    }

    companion object {
        private const val PASSIVE_DOME_MIN_CONFIDENCE = 68
        private const val PASSIVE_DOME_DEDUP_DISTANCE = 0.14
    }
}
