package com.example.data.model

import com.example.util.uppercaseUs
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.Exclude
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class DetectionType(
    val displayLabel: String,
    val legacyCode: String
) {
    OPTICAL_IR("Infrared (850/940nm)", "OPTICAL_IR"),
    LENS_GLINT("Specular Lens Glint", "LENS_REFLECTION"),
    MAGNETIC_EMF("Magnetic / EMF Flux", "MAGNETIC_RF"),
    RF_WIRELESS("Wi-Fi / BLE Spectrum", "NETWORK_SIGNAL"),
    AI_VISION("AI Vision Recognition", "AI_OBJECT"),
    PROXIMITY_SONAR("Proximity / Ultrasonic Sonar", "PROXIMITY_SONAR"),
    MANUAL_INSPECTION("Manual Physical Inspection", "MANUAL_INSPECTION");

    companion object {
        fun fromCodeOrNull(raw: String?): DetectionType? = when (raw?.trim()?.uppercaseUs()) {
            "OPTICAL_IR" -> OPTICAL_IR
            "LENS_GLINT", "LENS_REFLECTION" -> LENS_GLINT
            "MAGNETIC_EMF", "MAGNETIC_RF" -> MAGNETIC_EMF
            "RF_WIRELESS", "NETWORK_SIGNAL" -> RF_WIRELESS
            "AI_VISION", "AI_OBJECT" -> AI_VISION
            "PROXIMITY_SONAR" -> PROXIMITY_SONAR
            "MANUAL_INSPECTION" -> MANUAL_INSPECTION
            else -> null
        }

        fun fromCode(raw: String?, default: DetectionType = MANUAL_INSPECTION): DetectionType =
            fromCodeOrNull(raw) ?: default
    }
}

enum class ThreatLevel(
    val displayLabel: String,
    val severityRank: Int
) {
    LOW("Low", 0),
    MEDIUM("Medium", 1),
    HIGH("High", 2),
    CRITICAL("Critical", 3);

    companion object {
        fun fromCodeOrNull(raw: String?): ThreatLevel? = when (raw?.trim()?.uppercaseUs()) {
            "LOW" -> LOW
            "MEDIUM" -> MEDIUM
            "HIGH" -> HIGH
            "CRITICAL" -> CRITICAL
            else -> null
        }

        fun fromCode(raw: String?, default: ThreatLevel = MEDIUM): ThreatLevel =
            fromCodeOrNull(raw) ?: default
    }
}

enum class ScanLogStatus(val displayLabel: String) {
    ACTIVE("Active"),
    RESOLVED("Resolved"),
    FALSE_POSITIVE("False Positive");

    companion object {
        fun fromCodeOrNull(raw: String?): ScanLogStatus? = when (raw?.trim()?.uppercaseUs()) {
            "ACTIVE" -> ACTIVE
            "RESOLVED" -> RESOLVED
            "FALSE_POSITIVE" -> FALSE_POSITIVE
            else -> null
        }

        fun fromCode(raw: String?, default: ScanLogStatus = ACTIVE): ScanLogStatus =
            fromCodeOrNull(raw) ?: default
    }
}

@IgnoreExtraProperties
data class ScanLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val detectionType: String = DetectionType.OPTICAL_IR.name,
    val threatLevel: String = ThreatLevel.MEDIUM.name,
    val status: String = ScanLogStatus.ACTIVE.name,
    val roomLocation: String = "Bedroom Inspection",
    val sensorSummary: String = "",
    val aiAnalysis: String = "",
    val confidenceScore: Long = 80L,
    // Legacy non-null fields retained for M1-M4 compile compatibility with untouched legacy
    // callers (ScanLogRepository, PdfGenerationService, PrivacyDashboardScreen, CameraScoutViewModel).
    // Defaults are neutral (0.0 / 0L / "") — NEVER fabricating -50 dBm or "N/A".
    val peakMagnitudeUt: Double = 0.0,
    val signalStrengthDbm: Long = 0L,
    val macOrBssid: String = "",
    val notes: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    // Canonical nullable modality-specific telemetry (null = not measured by this modality)
    val measuredPeakMagnitudeUt: Double? = null,
    val measuredSignalStrengthDbm: Int? = null,
    val measuredMacOrBssid: String? = null,
    // Offline-first Room timestamps (epoch millis)
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    // Local-only on-device annotated photo evidence path (excluded from Firestore writes)
    @get:Exclude
    val evidenceImagePath: String? = null
) {
    @get:Exclude
    val detectionTypeEnum: DetectionType
        get() = DetectionType.fromCode(detectionType)

    @get:Exclude
    val threatLevelEnum: ThreatLevel
        get() = ThreatLevel.fromCode(threatLevel)

    @get:Exclude
    val statusEnum: ScanLogStatus
        get() = ScanLogStatus.fromCode(status)

    @get:Exclude
    val resolvedPeakMagnitudeUt: Double?
        get() = measuredPeakMagnitudeUt ?: peakMagnitudeUt.takeIf { it > 0.0 }

    @get:Exclude
    val resolvedSignalStrengthDbm: Int?
        get() = measuredSignalStrengthDbm ?: signalStrengthDbm.takeIf { it < 0L }?.toInt()

    @get:Exclude
    val resolvedMacOrBssid: String?
        get() = measuredMacOrBssid?.takeIf { it.isNotBlank() }
            ?: macOrBssid.takeIf {
                it.isNotBlank() &&
                    !it.equals("N/A", ignoreCase = true) &&
                    !it.equals("OPTICAL-AI-FRAME", ignoreCase = true)
            }

    companion object {
        fun create(
            id: String = "",
            userId: String = "",
            title: String,
            detectionType: DetectionType,
            threatLevel: ThreatLevel = ThreatLevel.MEDIUM,
            status: ScanLogStatus = ScanLogStatus.ACTIVE,
            roomLocation: String = "General Area",
            sensorSummary: String = "",
            aiAnalysis: String = "",
            confidenceScore: Int = 80,
            peakMagnitudeUt: Double? = null,
            signalStrengthDbm: Int? = null,
            macOrBssid: String? = null,
            notes: String = "",
            createdAtEpochMs: Long = 0L,
            updatedAtEpochMs: Long = createdAtEpochMs,
            evidenceImagePath: String? = null
        ): ScanLog {
            val cleanMac = macOrBssid?.trim()?.takeIf { it.isNotEmpty() }
            val cleanEvidencePath = evidenceImagePath?.trim()?.takeIf { it.isNotEmpty() }
            return ScanLog(
                id = id,
                userId = userId,
                title = title,
                detectionType = detectionType.name,
                threatLevel = threatLevel.name,
                status = status.name,
                roomLocation = roomLocation,
                sensorSummary = sensorSummary,
                aiAnalysis = aiAnalysis,
                confidenceScore = confidenceScore.toLong().coerceIn(0L, 100L),
                peakMagnitudeUt = peakMagnitudeUt ?: 0.0,
                signalStrengthDbm = signalStrengthDbm?.toLong() ?: 0L,
                macOrBssid = cleanMac.orEmpty(),
                notes = notes,
                createdAt = null,
                updatedAt = null,
                measuredPeakMagnitudeUt = peakMagnitudeUt,
                measuredSignalStrengthDbm = signalStrengthDbm,
                measuredMacOrBssid = cleanMac,
                createdAtEpochMs = createdAtEpochMs,
                updatedAtEpochMs = updatedAtEpochMs,
                evidenceImagePath = cleanEvidencePath
            )
        }
    }
}

enum class ScannerFilterMode(val label: String, val subtitle: String) {
    OMNI_ELECTRONICS("Omni-Detector (All)", "Simultaneous Electronic Signatures, Camera Glint, IR & Shape Profiles"),
    IR_THERMAL("Infrared / Night", "Amplifies near-IR 850nm/940nm LED emitters"),
    LENS_REFLECTION("Lens Glint Finder", "High-contrast specular highlight isolator for reflective surfaces"),
    AI_OBJECT_DETECTOR("Full-Screen AI HUD", "Opens dedicated full-screen AI object detection camera window"),
    NIGHT_COVERT("Covert Red", "Zero-glare stealth red filter for dark rooms"),
    NATURAL("Standard RGB", "Full spectrum optical preview")
}

data class OpticalAnomalyPoint(
    val normalizedX: Float,
    val normalizedY: Float,
    val intensity: Float,
    val isSpecularGlint: Boolean,
    val signatureKind: String = if (isSpecularGlint) "CAMERA_GLINT" else "IR_SIGNAL", // "CAMERA_GLINT", "IR_SIGNAL", "SHAPE_PROFILE"
    val label: String = if (isSpecularGlint) "Lens Glint" else "IR Emitter",
    val estimatedRangeMeters: Float = 1.5f
)

data class AiRecognizedDevice(
    val objectName: String,
    val concealmentHost: String,
    val threatLevel: String,
    val confidence: Int,
    val explanation: String,
    val mitigationStep: String,
    val boxCenterX: Float = 0.5f,
    val boxCenterY: Float = 0.5f,
    val boxXMin: Float = (boxCenterX - 0.14f).coerceIn(0.02f, 0.85f),
    val boxYMin: Float = (boxCenterY - 0.14f).coerceIn(0.02f, 0.85f),
    val boxXMax: Float = (boxCenterX + 0.14f).coerceIn(0.15f, 0.98f),
    val boxYMax: Float = (boxCenterY + 0.14f).coerceIn(0.15f, 0.98f),
    val trackingId: Int? = null,
    val isLiveTracked: Boolean = false,
    val electronicSignature: String = "Active Electronic Circuitry",
    val shapeProfile: String = "Electronic Fixture Profile",
    val irSignalStatus: String = "Passive / No IR",
    val glintSignature: String = "Optical Surface",
    val estimatedRangeMeters: Float = 1.8f,
    val matchedSignatureId: String? = null,
    val deviceCategory: String = "CONSUMER_ELECTRONICS",
    val cameraVisualCues: String = "",
    val detectedAtUptimeMs: Long = 0L,
    val remainingWindowSec: Int? = null,
    val hasDarkApertureCore: Boolean = false
)

enum class AiDetectionTargetFilter(val label: String, val description: String) {
    CAMERAS_AND_BUGS_ONLY("Cameras & Bugs", "Detect visible security cameras (CCTV, dome, bullet, IP, webcam), hidden cameras, listening devices, and RF trackers"),
    ALL_FIXTURES("All Electronics", "Detect all cameras, bugs, plus everyday electronics like routers, TVs, speakers, and appliances"),
    CONCEALMENT_HOSTS("Concealment Hosts", "Focus on vents, smoke detectors, chargers, clocks, mirrors, and outlets that may hide lenses"),
    HIGH_THREAT_ONLY("High/Critical Threats", "Only display HIGH or CRITICAL camera, hidden lens, or surveillance device locks")
}

enum class AiScanCadenceMode(val label: String, val intervalMs: Long, val useFastModel: Boolean) {
    ECO_BATTERY("Eco Battery (6.0s)", 6000L, true),
    BALANCED_LIVE("Balanced Live (3.5s)", 3500L, true),
    RAPID_SWEEP("Rapid Sweep (2.0s)", 2000L, true),
    MANUAL_DEEP("Manual Deep", 0L, false);

    companion object {
        @Deprecated("Use RAPID_SWEEP", ReplaceWith("RAPID_SWEEP"))
        val TURBO_REALTIME: AiScanCadenceMode = RAPID_SWEEP

        @Deprecated("Use ECO_BATTERY", ReplaceWith("ECO_BATTERY"))
        val DEEP_INSPECTION: AiScanCadenceMode = ECO_BATTERY

        @Deprecated("Use MANUAL_DEEP", ReplaceWith("MANUAL_DEEP"))
        val MANUAL_ONLY: AiScanCadenceMode = MANUAL_DEEP

        fun fromCodeOrDefault(
            raw: String?,
            default: AiScanCadenceMode = BALANCED_LIVE
        ): AiScanCadenceMode = when (raw?.trim()?.uppercaseUs()) {
            "ECO_BATTERY", "DEEP_INSPECTION" -> ECO_BATTERY
            "BALANCED_LIVE" -> BALANCED_LIVE
            "RAPID_SWEEP", "TURBO_REALTIME" -> RAPID_SWEEP
            "MANUAL_DEEP", "MANUAL_ONLY" -> MANUAL_DEEP
            else -> default
        }
    }
}

enum class AiModelPrecisionMode(val label: String, val subtitle: String) {
    GEMINI_FLASH_DEEP("High Precision (Flash 3.8)", "Best camera & lens recognition accuracy with lowest false positives"),
    AUTO_HYBRID("Auto Hybrid", "Fast Lite for continuous live sweeps; high-precision Flash 3.8 for manual deep scans"),
    GEMINI_LITE_TURBO("Fast Lite (3.5 Lite)", "Lowest latency quick sweeps on slower connections")
}

enum class AiBoundingBoxStyle(val label: String) {
    CORNER_BRACKETS("Corner Brackets"),
    FULL_FRAME("Full Tactical Box"),
    MINIMAL_RETICLE("Center Reticle")
}

enum class AiLabelDensity(val label: String) {
    COMPACT("Compact"),
    STANDARD("Standard"),
    FORENSIC_FULL("Forensic Full")
}

data class AiDetectorSettings(
    val isContinuousLiveEnabled: Boolean = true,
    val minConfidencePercent: Int = 65,
    val targetFilter: AiDetectionTargetFilter = AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY,
    val cadenceMode: AiScanCadenceMode = AiScanCadenceMode.BALANCED_LIVE,
    val maxLabelsOnScreen: Int = 5,
    val detectionWindowDurationSec: Float = 8.0f,
    val keepWindowsUntilCleared: Boolean = false,
    val aiModelMode: AiModelPrecisionMode = AiModelPrecisionMode.AUTO_HYBRID,
    val boxStyle: AiBoundingBoxStyle = AiBoundingBoxStyle.CORNER_BRACKETS,
    val boxFillOpacity: Float = 0.12f,
    val labelDensity: AiLabelDensity = AiLabelDensity.STANDARD,
    val enableSignatureDbMatching: Boolean = true,
    val showDatabaseMatchOnLabel: Boolean = true,
    val showIrAndGlintMarkers: Boolean = true,
    val showWindowCountdownTimer: Boolean = true,
    val alertOnCovertDeviceLock: Boolean = true,
    val showBoundingBoxes: Boolean = true,
    val showConfidencePercentage: Boolean = true,
    val showThreatBadges: Boolean = true,
    val showInspectionAdviceOnScreen: Boolean = true,
    val enableOnDeviceMotionTracking: Boolean = true,
    val autoLogCriticalThreats: Boolean = false
)

enum class ElectronicSignatureType(
    val label: String,
    val description: String,
    val threatSeverity: String
) {
    AMBIENT_BASELINE(
        label = "Ambient Geomagnetic Baseline",
        description = "Normal Earth magnetic field with no localized electronic or ferromagnetic distortion.",
        threatSeverity = "LOW"
    ),
    ACTIVE_MICRO_ELECTRONICS(
        label = "Active Hidden Electronics / PCB",
        description = "Localized 3-axis vector shift with moderate high-frequency switching ripple typical of CMOS camera modules or audio bug circuitry.",
        threatSeverity = "HIGH"
    ),
    SWITCHING_POWER_SUPPLY(
        label = "AC/DC Power Supply / Transformer",
        description = "Strong magnetic flux with elevated AC/switching inductor ripple indicating a concealed 5V/12V power adapter or PoE splitter.",
        threatSeverity = "CRITICAL"
    ),
    FERROMAGNETIC_MOUNT(
        label = "Ferromagnetic Mount / Transducer Coil",
        description = "High steady DC magnetic displacement with low AC ripple, characteristic of magnetic hide-boxes, speaker coils, or battery packs.",
        threatSeverity = "MEDIUM"
    )
}

data class MagneticAnomalyEvent(
    val id: String,
    val timestampMillis: Long,
    val peakMagnitudeUt: Float,
    val vectorDisplacementUt: Float,
    val acRippleRmsUt: Float,
    val dominantAxis: String,
    val estimatedDistanceCm: Int,
    val signatureType: ElectronicSignatureType,
    val sensorAccuracyLabel: String
)

data class SensorSnapshot(
    val magneticX: Float = 0f,
    val magneticY: Float = 0f,
    val magneticZ: Float = 0f,
    val rawMagneticX: Float = 0f,
    val rawMagneticY: Float = 0f,
    val rawMagneticZ: Float = 0f,
    val magnitudeUt: Float = 42.0f,
    val baselineUt: Float = 42.0f,
    val deltaUt: Float = 0f,
    val vectorDisplacementUt: Float = 0f,
    val peakMagnitudeUt: Float = 42.0f,
    val gradientUtPerSec: Float = 0f,
    val acRippleRmsUt: Float = 0.2f,
    val dominantAxis: String = "Z-Axis",
    val estimatedDistanceCm: Int = 50,
    val signatureType: ElectronicSignatureType = ElectronicSignatureType.AMBIENT_BASELINE,
    val sensorAccuracyLabel: String = "HIGH (Calibrated)",
    val uncalibratedBiasMagnitude: Float = 0f,
    val ambientLux: Float = 120f,
    val deviceStability: Float = 98f,
    val hasHardwareMagnetometer: Boolean = true,
    val hasLightSensor: Boolean = true,
    val isInteractiveProbeActive: Boolean = false
)

data class WirelessSignalItem(
    val id: String,
    val nameOrSsid: String,
    val bssidOrMac: String,
    val rssiDbm: Int,
    val frequencyMhz: Int,
    val protocol: String, // "Wi-Fi 2.4GHz", "Wi-Fi 5GHz", "BLE"
    val vendorHint: String,
    val isHiddenSsid: Boolean,
    val threatLevel: String, // LOW, MEDIUM, HIGH, CRITICAL
    val riskReason: String
)

data class GroundingSourceLink(
    val title: String,
    val uri: String,
    val isMapsPlace: Boolean = false,
    val placeId: String? = null
)

data class GroundedIntelResult(
    val answerText: String,
    val searchQueries: List<String> = emptyList(),
    val sources: List<GroundingSourceLink> = emptyList(),
    val searchSuggestionsHtml: String? = null
)

enum class UltrasonicSonarMode(val label: String, val subtitle: String) {
    STANDBY("Standby", "Hardware proximity & ambient light active (no microphone)"),
    ACTIVE_CHIRP("Active Sonar", "18.0–21.5 kHz CLEAN chirp-echo ranging (5.5–150 cm)"),
    PASSIVE_LISTEN("Passive Ultrasonic", "Listen-only 18.8–21.2 kHz ultrasonic leakage monitor")
}

enum class ProximityAnomalySignature(
    val label: String,
    val description: String,
    val threatSeverity: String
) {
    AMBIENT_STABLE(
        label = "Stable Surface & Ambient Baseline",
        description = "Distance and illuminance profiles are steady with no localized cavity, aperture, or acoustic echo jitter.",
        threatSeverity = "LOW"
    ),
    OPTICAL_CAVITY_DROP(
        label = "Localized Optical Aperture / Lux Dip",
        description = "Sharp ambient light fluctuation paired with close proximity — consistent with a dark pinhole aperture, recessed lens bezel, or behind-mirror void.",
        threatSeverity = "MEDIUM"
    ),
    ULTRASONIC_DISTANCE_JITTER(
        label = "Ultrasonic Echo Fluctuation / Hollow Cavity",
        description = "Elevated ultrasonic distance variance or high-frequency acoustic energy typical of perforated camera grilles, hollow concealment housings, or ultrasonic transducers.",
        threatSeverity = "HIGH"
    ),
    COVERT_HARDWARE_PROXIMITY(
        label = "Correlated Light + Ultrasonic Device Signature",
        description = "Simultaneous ultrasonic/proximity distance fluctuation and localized optical lux anomaly — high-confidence hidden electronic enclosure or lens housing.",
        threatSeverity = "CRITICAL"
    )
}

data class ProximityAnomalyEvent(
    val id: String,
    val timestampMillis: Long,
    val estimatedDistanceCm: Float?,
    val distanceFluctuationRmsCm: Float,
    val lightLux: Float,
    val lightFluctuationIndex: Float,
    val ultrasonicBandEnergyDb: Float,
    val fluctuationScore: Int,
    val signature: ProximityAnomalySignature
)

data class ProximityDetectionState(
    val sonarMode: UltrasonicSonarMode = UltrasonicSonarMode.STANDBY,
    val isSonarRunning: Boolean = false,
    val sonarStatusMessage: String = "Hardware light & proximity active • Enable ultrasonic sonar for acoustic ranging",
    val hasProximitySensor: Boolean = true,
    val hasLightSensor: Boolean = true,
    val isBinaryProximitySensor: Boolean = false,
    val proximityMaxRangeCm: Float = 5.0f,
    val proximityDistanceCm: Float = 5.0f,
    val isProximityNear: Boolean = false,
    val proximityTransitionsInWindow: Int = 0,
    val ambientLux: Float = 120f,
    val baselineLux: Float = 120f,
    val luxDeltaPercent: Float = 0f,
    val lightFluctuationIndex: Float = 0f,
    val ultrasonicDistanceCm: Float? = null,
    val ultrasonicEchoSnrDb: Float = 0f,
    val ultrasonicBandEnergyDb: Float = -90f,
    val hasUltrasonicEchoLock: Boolean = false,
    val effectiveDistanceCm: Float? = null,
    val distanceFluctuationRmsCm: Float = 0f,
    val distancePeakSwingCm: Float = 0f,
    val fluctuationScore: Int = 0,
    val sensitivity: Float = 0.60f,
    val deviceStability: Float = 98f,
    val isMotionDamped: Boolean = false,
    val signature: ProximityAnomalySignature = ProximityAnomalySignature.AMBIENT_STABLE,
    val isAnomalyDetected: Boolean = false,
    val distanceHistoryCm: List<Float> = emptyList(),
    val luxFluctuationHistory: List<Float> = emptyList(),
    val echogramBins: List<Float> = emptyList(),
    val echogramThresholdNormalized: Float = 0.35f
)

