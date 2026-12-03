package com.example.util

import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.SensorSnapshot
import com.example.data.model.WirelessSignalItem
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure-Kotlin signature matching engine that hydrates AI-verified detections and matches
 * strictly corroborated multi-sensor anomalies against the Room [DeviceSignatureEntity] catalog.
 *
 * ANTI-FALSE-POSITIVE INVARIANTS (M4):
 * 1. A bare geometric rectangle with NO active optical (IR/glint) or EM/RF corroboration NEVER
 *    receives free negative-evidence points and ALWAYS returns `null` from [matchTrackedObject].
 * 2. Expanded `Locale.US` [rfStopwords] and token-boundary matching guarantee generic home Wi-Fi
 *    / BLE strings (`"Home_5G"`, `"BLE_Speaker"`, `"5GHz"`, `"2.4GHz"`) NEVER false-match catalog
 *    surveillance signatures.
 * 3. [hydrateAiDetectionWithCatalog] strictly honors `isActiveInDetector == true` so muted
 *    signatures never hydrate AI detections.
 */
object DeviceSignatureMatcher {

    data class SignatureMatchResult(
        val signature: DeviceSignatureEntity,
        val matchScore: Int,
        val matchedCues: List<String>
    )

    /**
     * Evaluates a tracked object + live multi-modal telemetry against all active signatures in the
     * Room database. Requires at least one active physical corroboration cue (IR lock, lens glint
     * lock, elevated EM + AC ripple, or discriminative RF vendor token match) so ordinary walls,
     * furniture, or benign `"Home_5G"` / `"BLE_Speaker"` traffic never produce false matches.
     */
    fun matchTrackedObject(
        tracked: AiRecognizedDevice,
        nearbySpot: OpticalAnomalyPoint?,
        sensorSnapshot: SensorSnapshot,
        wirelessSignals: List<WirelessSignalItem>,
        activeSignatures: List<DeviceSignatureEntity>,
        minMatchScore: Int = 58
    ): SignatureMatchResult? {
        if (activeSignatures.isEmpty()) return null

        val boxW = (tracked.boxXMax - tracked.boxXMin).coerceAtLeast(0.04f)
        val boxH = (tracked.boxYMax - tracked.boxYMin).coerceAtLeast(0.04f)
        val aspect = boxW / boxH

        val inferredGeometry = inferGeometryCode(tracked.shapeProfile, aspect)
        val hasDarkCore = tracked.hasDarkApertureCore ||
            tracked.shapeProfile.contains("Circular Lens", ignoreCase = true) ||
            tracked.shapeProfile.contains("Pinhole", ignoreCase = true) ||
            tracked.shapeProfile.contains("Aperture", ignoreCase = true)

        val hasIrLock = nearbySpot?.signatureKind == "IR_SIGNAL" ||
            tracked.irSignalStatus.contains("850", ignoreCase = true) ||
            tracked.irSignalStatus.contains("IR Locked", ignoreCase = true)

        val hasGlintLock = nearbySpot?.signatureKind == "CAMERA_GLINT" ||
            tracked.glintSignature.contains("Glint Locked", ignoreCase = true) ||
            tracked.glintSignature.contains("Retro-Reflection", ignoreCase = true)

        val elevatedMag = sensorSnapshot.deltaUt >= 18f || sensorSnapshot.magnitudeUt >= 72f
        val hasAcRipple = sensorSnapshot.acRippleRmsUt >= 1.6f
        val observedWirelessTokens = tokenizeWirelessSignals(wirelessSignals)

        // Hard gate: require at least one active optical, EM+ripple, or discriminative RF signal
        val hasAnyActiveSensorSignal =
            hasIrLock || hasGlintLock || (elevatedMag && hasAcRipple) || observedWirelessTokens.isNotEmpty()
        if (!hasAnyActiveSensorSignal) return null

        var best: SignatureMatchResult? = null

        for (sig in activeSignatures) {
            if (!sig.isActiveInDetector) continue

            var score = 0f
            var corroboratedCueCount = 0
            val cues = mutableListOf<String>()

            // 1. Geometric silhouette & aspect ratio compatibility (0..26 pts — insufficient alone!)
            val geometryExact = sig.shapeGeometry.equals(inferredGeometry, ignoreCase = true)
            if (geometryExact) {
                score += 18f
                cues.add("Shape:${sig.shapeGeometry.lowercaseUs().replace('_', ' ')}")
            } else if (isAdjacentGeometry(sig.shapeGeometry, inferredGeometry)) {
                score += 8f
            }

            if (aspect in sig.aspectRatioMin..sig.aspectRatioMax) {
                score += 8f
            } else {
                val dist = if (aspect < sig.aspectRatioMin) {
                    sig.aspectRatioMin - aspect
                } else {
                    aspect - sig.aspectRatioMax
                }
                if (dist <= 0.30f) score += 3f
            }

            // 2. Dark aperture / pinhole / circular lens core cue (0..14 pts — NO free points for absence!)
            if (sig.hasDarkApertureCore && hasDarkCore) {
                score += 14f
                cues.add("Dark Lens/Aperture")
            }

            // 3. Active 850nm/940nm Near-IR camera appearance match (0..24 pts)
            if (hasIrLock) {
                if (sig.emitsNearIr) {
                    score += 24f
                    corroboratedCueCount++
                    cues.add("850/940nm IR Glow")
                } else {
                    score -= 10f
                }
            }

            // 4. Flashlight retro-reflective camera lens glint match (0..24 pts)
            if (hasGlintLock) {
                if (sig.hasRetroReflectiveGlint) {
                    score += 24f
                    corroboratedCueCount++
                    cues.add("Lens Glint")
                } else {
                    score -= 8f
                }
            }

            // 5. Magnetometer (µT + AC switching ripple) correlation (0..26 pts)
            if (elevatedMag) {
                if (sensorSnapshot.magnitudeUt in sig.expectedMagneticMinUt..sig.expectedMagneticMaxUt) {
                    score += 14f
                    cues.add("EM ${sensorSnapshot.magnitudeUt.formatUs(0)}µT")
                    if (hasAcRipple && sig.acRippleExpected) {
                        score += 12f
                        corroboratedCueCount++
                        cues.add("AC Ripple")
                    }
                } else if (sensorSnapshot.magnitudeUt >= sig.expectedMagneticMinUt * 0.85f) {
                    score += 7f
                    if (hasAcRipple && sig.acRippleExpected) {
                        score += 10f
                        corroboratedCueCount++
                        cues.add("AC Ripple")
                    }
                }
            }

            // 6. Discriminative wireless SSID / BLE vendor token correlation (0..14 pts)
            if (observedWirelessTokens.isNotEmpty() && matchesWirelessHint(sig.wirelessSignatureHint, observedWirelessTokens)) {
                score += 14f
                corroboratedCueCount++
                cues.add("RF Match")
            }

            // Reject any candidate that has zero real corroborated sensor/optical cues
            if (corroboratedCueCount == 0) continue

            val isCameraOrBug = sig.category in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE")
            if (isCameraOrBug && (hasIrLock || hasGlintLock || (elevatedMag && hasAcRipple))) {
                score += 4f
            }

            val intScore = score.roundToInt().coerceIn(0, 98)
            if (intScore >= minMatchScore && (best == null || intScore > best.matchScore)) {
                best = SignatureMatchResult(
                    signature = sig,
                    matchScore = intScore,
                    matchedCues = cues
                )
            }
        }

        return best
    }

    /**
     * Enriches a corroborated tracked detection using the Room device signature database.
     */
    fun enrichTrackedDevice(
        tracked: AiRecognizedDevice,
        hotspots: List<OpticalAnomalyPoint>,
        sensorSnapshot: SensorSnapshot,
        wirelessSignals: List<WirelessSignalItem>,
        activeSignatures: List<DeviceSignatureEntity>,
        nowUptimeMs: Long
    ): AiRecognizedDevice {
        val nearbySpot = hotspots.minByOrNull {
            hypot(it.normalizedX - tracked.boxCenterX, it.normalizedY - tracked.boxCenterY)
        }?.takeIf {
            hypot(it.normalizedX - tracked.boxCenterX, it.normalizedY - tracked.boxCenterY) <= 0.22f
        }

        val match = matchTrackedObject(
            tracked = tracked,
            nearbySpot = nearbySpot,
            sensorSnapshot = sensorSnapshot,
            wirelessSignals = wirelessSignals,
            activeSignatures = activeSignatures
        )

        val irStatus = if (nearbySpot?.signatureKind == "IR_SIGNAL") {
            "Active 850/940nm IR Locked"
        } else {
            tracked.irSignalStatus
        }
        val glintStatus = if (nearbySpot?.signatureKind == "CAMERA_GLINT") {
            "Pinpoint Lens Glint Locked"
        } else {
            tracked.glintSignature
        }

        if (match == null) {
            return tracked.copy(
                irSignalStatus = irStatus,
                glintSignature = glintStatus,
                detectedAtUptimeMs = if (tracked.detectedAtUptimeMs > 0L) tracked.detectedAtUptimeMs else nowUptimeMs
            )
        }

        val sig = match.signature
        val fusedConfidence = ((tracked.confidence * 0.40f) + (match.matchScore * 0.60f))
            .roundToInt()
            .coerceIn(55, 96)

        val elevatedThreat = when {
            nearbySpot != null && sig.category in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE") ->
                if (sig.threatLevel == "CRITICAL") "CRITICAL" else "HIGH"
            sensorSnapshot.deltaUt >= 28f && sig.threatLevel == "MEDIUM" -> "HIGH"
            else -> sig.threatLevel
        }

        val cueSummary = if (match.matchedCues.isNotEmpty()) {
            match.matchedCues.joinToString(" • ")
        } else {
            tracked.shapeProfile
        }

        return tracked.copy(
            objectName = sig.name,
            concealmentHost = sig.commonConcealmentHosts.substringBefore(",").trim().ifBlank { tracked.concealmentHost },
            threatLevel = elevatedThreat,
            confidence = fusedConfidence,
            explanation = "DB Match ($cueSummary): ${sig.cameraAppearance}",
            mitigationStep = sig.inspectionChecklist,
            electronicSignature = if (sensorSnapshot.deltaUt >= 18f) {
                "${sensorSnapshot.signatureType.label} (${sensorSnapshot.magnitudeUt.formatUs(0)} µT)"
            } else {
                sig.wirelessSignatureHint
            },
            irSignalStatus = if (nearbySpot?.signatureKind == "IR_SIGNAL") "Active 850/940nm IR Locked" else sig.irCameraLook.take(56),
            glintSignature = if (nearbySpot?.signatureKind == "CAMERA_GLINT") "Pinpoint Lens Glint Locked" else sig.glintCameraLook.take(56),
            matchedSignatureId = sig.id,
            deviceCategory = sig.category,
            cameraVisualCues = sig.cameraAppearance,
            detectedAtUptimeMs = if (tracked.detectedAtUptimeMs > 0L) tracked.detectedAtUptimeMs else nowUptimeMs
        )
    }

    /**
     * Hydrates a Gemini Vision detection with matching **active** Room database metadata
     * (`isActiveInDetector == true`). Muted/disabled signatures are strictly excluded.
     */
    fun hydrateAiDetectionWithCatalog(
        detection: AiRecognizedDevice,
        catalog: List<DeviceSignatureEntity>
    ): AiRecognizedDevice {
        val activeCatalog = catalog.filter { it.isActiveInDetector }
        if (activeCatalog.isEmpty()) return detection

        val byId = detection.matchedSignatureId?.let { id ->
            activeCatalog.firstOrNull { it.id.equals(id, ignoreCase = true) }
        }
        val matchedSig = byId ?: activeCatalog.firstOrNull { sig ->
            detection.objectName.contains(sig.name, ignoreCase = true) ||
                sig.name.contains(detection.objectName, ignoreCase = true)
        } ?: return detection

        return detection.copy(
            matchedSignatureId = matchedSig.id,
            deviceCategory = if (detection.deviceCategory == "CONSUMER_ELECTRONICS" || detection.deviceCategory.isBlank()) {
                matchedSig.category
            } else {
                detection.deviceCategory
            },
            cameraVisualCues = detection.cameraVisualCues.ifBlank { matchedSig.cameraAppearance },
            mitigationStep = detection.mitigationStep.ifBlank { matchedSig.inspectionChecklist }
        )
    }

    private fun inferGeometryCode(shapeProfile: String, aspect: Float): String {
        return when {
            shapeProfile.contains("Circular", ignoreCase = true) ||
                shapeProfile.contains("Dome", ignoreCase = true) -> "CIRCULAR_APERTURE_DOME"
            shapeProfile.contains("Wide", ignoreCase = true) ||
                shapeProfile.contains("Grille", ignoreCase = true) ||
                aspect >= 1.42f -> "WIDE_GRILLE_HOUSING"
            shapeProfile.contains("Vertical", ignoreCase = true) ||
                shapeProfile.contains("Outlet", ignoreCase = true) ||
                aspect <= 0.72f -> "VERTICAL_WALL_PLATE"
            else -> "COMPACT_RECT_BLOCK"
        }
    }

    private fun isAdjacentGeometry(sigGeo: String, inferredGeo: String): Boolean {
        return (sigGeo == "CIRCULAR_APERTURE_DOME" && inferredGeo == "COMPACT_RECT_BLOCK") ||
            (sigGeo == "COMPACT_RECT_BLOCK" && inferredGeo == "VERTICAL_WALL_PLATE") ||
            (sigGeo == "COMPACT_RECT_BLOCK" && inferredGeo == "WIDE_GRILLE_HOUSING")
    }

    private val tokenSplitRegex = Regex("[^a-z0-9]+")

    /**
     * Expanded `Locale.US` stopword list stripping generic frequency bands (`4ghz`, `5ghz`, `2ghz`,
     * `6ghz`), generic protocols (`ble`, `bluetooth`, `wifi`), and everyday home device nouns
     * (`home`, `speaker`, `network`, `router`, etc.) so benign Wi-Fi/BLE beacons never false-match.
     */
    internal val rfStopwords = setOf(
        "the", "and", "for", "with", "from", "into", "near", "only", "none", "low", "high",
        "passive", "active", "device", "signal", "signals", "wireless", "radio", "band",
        "ghz", "mhz", "wifi", "custom", "profile", "hidden", "ssid", "often", "local", "room",
        "during", "may", "can", "use", "uses", "using", "based", "link", "data", "audio", "video",
        "4ghz", "5ghz", "2ghz", "6ghz", "ble", "bluetooth", "home", "speaker", "speakers",
        "standard", "ieee", "802", "transceiver", "peripheral", "beacon", "unnamed", "broadcast",
        "dual", "client", "access", "point", "smart", "module", "stream", "camera", "wired",
        "open", "strong", "nearby", "periodic", "always", "powered", "normal", "remote", "pairing",
        "optional", "generic", "bridge", "direct", "detectable", "rssi", "dbm", "advertisement",
        "magnetic", "magnet", "mount", "battery", "ripple", "switching", "continuous", "network",
        "router", "sensor", "power", "bus", "bars", "mains", "cord", "wire", "behind", "frame",
        "wall", "table", "ceiling", "corner", "box", "slot", "rear", "bottom", "short", "range",
        "prefix", "inside", "dummy", "security", "housing", "chipset", "streaming", "bedside",
        "recorder", "recording", "zero", "emission", "while", "inspect", "physically", "voice",
        "activated", "flash", "sync", "ferromagnetic", "signature", "analog", "carrier", "trailing",
        "thin", "antenna", "key", "visual", "cue", "burst", "positioning", "extreme", "spike",
        "mounting", "magnets", "acting", "covert", "primary", "lid", "closure", "along", "screen",
        "bezel", "emits", "transformer", "flux", "hvac", "controller", "door", "window", "close",
        "reed", "cable", "stb", "lab"
    )

    private fun tokenizeWirelessSignals(wirelessSignals: List<WirelessSignalItem>): Set<String> {
        if (wirelessSignals.isEmpty()) return emptySet()
        val tokens = HashSet<String>()
        for (sig in wirelessSignals.take(8)) {
            val raw = "${sig.nameOrSsid} ${sig.vendorHint} ${sig.protocol}".lowercaseUs()
            for (tok in raw.split(tokenSplitRegex)) {
                if (tok.length >= 3 && tok !in rfStopwords) {
                    tokens.add(tok)
                }
            }
        }
        return tokens
    }

    internal fun matchesWirelessHint(signatureHint: String, observedWirelessTokens: Set<String>): Boolean {
        if (signatureHint.isBlank() || observedWirelessTokens.isEmpty()) return false
        val dynamicTokens = signatureHint.lowercaseUs()
            .split(tokenSplitRegex)
            .filter { it.length >= 3 && it !in rfStopwords }
            .distinct()
        return dynamicTokens.any { token -> token in observedWirelessTokens }
    }
}
