package com.example.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ProximityAnomalySignature

/**
 * High-contrast semantic color palette for detection modalities, electronic signatures,
 * and multi-sensor threshold tiers.
 */
object DetectionColorCoding {

    // Threshold & Threat Severity Colors
    val ThresholdSafeEmerald = Color(0xFF00E676)
    val ThresholdCautionAmber = Color(0xFFFFB300)
    val ThresholdHighOrange = Color(0xFFFF6D00)
    val ThresholdCriticalCrimson = Color(0xFFFF1744)

    // Detection Modality Colors
    val ModalityOpticalIrPink = Color(0xFFFF4081)
    val ModalityLensGlintCyan = Color(0xFF00E5FF)
    val ModalityAiVisionViolet = Color(0xFFB388FF)
    val ModalityMagneticGold = Color(0xFFFFD740)
    val ModalityNetworkMint = Color(0xFF1DE9B6)
    val ModalityProximitySonarBlue = Color(0xFF38BDF8)

    fun colorForThreatLevel(threatLevel: String): Color = when (threatLevel.uppercase()) {
        "CRITICAL" -> ThresholdCriticalCrimson
        "HIGH" -> ThresholdHighOrange
        "MEDIUM", "ELEVATED", "CAUTION" -> ThresholdCautionAmber
        else -> ThresholdSafeEmerald
    }

    fun labelForThreatLevel(threatLevel: String): String = when (threatLevel.uppercase()) {
        "CRITICAL" -> "CRITICAL THREAT"
        "HIGH" -> "HIGH ALERT"
        "MEDIUM" -> "MODERATE CAUTION"
        else -> "NOMINAL / SAFE"
    }

    fun colorForDetectionType(detectionType: String): Color = when (detectionType.uppercase()) {
        "OPTICAL_IR" -> ModalityOpticalIrPink
        "LENS_REFLECTION" -> ModalityLensGlintCyan
        "AI_OBJECT" -> ModalityAiVisionViolet
        "MAGNETIC_RF" -> ModalityMagneticGold
        "NETWORK_SIGNAL" -> ModalityNetworkMint
        "PROXIMITY_SONAR" -> ModalityProximitySonarBlue
        else -> ModalityLensGlintCyan
    }

    fun displayNameForDetectionType(detectionType: String): String = when (detectionType.uppercase()) {
        "OPTICAL_IR" -> "INFRARED (850/940nm)"
        "LENS_REFLECTION" -> "SPECULAR LENS GLINT"
        "AI_OBJECT" -> "AI VISION RECOGNITION"
        "MAGNETIC_RF" -> "MAGNETIC / POWER FLUX"
        "NETWORK_SIGNAL" -> "WI-FI / BLE SPECTRUM"
        "PROXIMITY_SONAR" -> "PROXIMITY / SONAR"
        else -> detectionType
    }

    fun colorForElectronicSignature(signature: ElectronicSignatureType): Color = when (signature) {
        ElectronicSignatureType.AMBIENT_BASELINE -> ThresholdSafeEmerald
        ElectronicSignatureType.FERROMAGNETIC_MOUNT -> ThresholdCautionAmber
        ElectronicSignatureType.ACTIVE_MICRO_ELECTRONICS -> ThresholdHighOrange
        ElectronicSignatureType.SWITCHING_POWER_SUPPLY -> ThresholdCriticalCrimson
    }

    fun colorForProximitySignature(signature: ProximityAnomalySignature): Color = when (signature) {
        ProximityAnomalySignature.AMBIENT_STABLE -> ThresholdSafeEmerald
        ProximityAnomalySignature.OPTICAL_CAVITY_DROP -> ThresholdCautionAmber
        ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER -> ThresholdHighOrange
        ProximityAnomalySignature.COVERT_HARDWARE_PROXIMITY -> ThresholdCriticalCrimson
    }

    fun evaluateProximityFluctuation(score: Int): Pair<Color, String> = when {
        score >= 76 -> ThresholdCriticalCrimson to "CRITICAL CORRELATED ANOMALY ($score/100)"
        score >= 58 -> ThresholdHighOrange to "HIGH DISTANCE / LUX FLUCTUATION ($score/100)"
        score >= 40 -> ThresholdCautionAmber to "MODERATE CAVITY / LIGHT SHIFT ($score/100)"
        else -> ThresholdSafeEmerald to "STABLE AMBIENT BASELINE ($score/100)"
    }

    /**
     * Evaluates a live magnetic flux reading (`currentUt`) against the user's configured
     * `thresholdUt` and returns a color-coded status pair `(Color, StatusLabel)`.
     */
    fun evaluateMagneticThreshold(currentUt: Float, thresholdUt: Float): Pair<Color, String> {
        val ratio = if (thresholdUt > 0f) currentUt / thresholdUt else 0f
        return when {
            currentUt >= thresholdUt + 45f || ratio >= 1.35f ->
                ThresholdCriticalCrimson to "CRITICAL THRESHOLD BREACH (> ${(thresholdUt + 45f).toInt()} µT)"
            currentUt >= thresholdUt ->
                ThresholdHighOrange to "ALERT THRESHOLD EXCEEDED (≥ ${thresholdUt.toInt()} µT)"
            ratio >= 0.78f ->
                ThresholdCautionAmber to "APPROACHING THRESHOLD (${(ratio * 100).toInt()}% of ${thresholdUt.toInt()} µT)"
            else ->
                ThresholdSafeEmerald to "BELOW THRESHOLD (< ${thresholdUt.toInt()} µT SAFE)"
        }
    }

    /**
     * Evaluates wireless RSSI (dBm) against proximity thresholds and returns `(Color, ProximityLabel)`.
     */
    fun evaluateRssiThreshold(rssiDbm: Int): Pair<Color, String> = when {
        rssiDbm >= -45 -> ThresholdCriticalCrimson to "CRITICAL PROXIMITY (≥ -45 dBm | < 1.5m)"
        rssiDbm >= -60 -> ThresholdHighOrange to "HIGH ROOM SIGNAL (-46 to -60 dBm | 1.5–4m)"
        rssiDbm >= -75 -> ThresholdCautionAmber to "MODERATE SIGNAL (-61 to -75 dBm | 4–10m)"
        else -> ThresholdSafeEmerald to "DISTANT PERIMETER (< -75 dBm | > 10m)"
    }

    /**
     * Evaluates Optical IR / Specular Glint sensitivity (0.0f = Off, 0.01..0.35f = Strict Pinpoint Only,
     * 0.36..0.70f = Balanced, 0.71..1.0f = High Gain) and returns `(Color, SensitivityTierLabel)`.
     */
    fun evaluateOpticalThreshold(value: Float, isGlintMode: Boolean): Pair<Color, String> {
        val pct = (value * 100).toInt().coerceIn(0, 100)
        return if (isGlintMode) {
            when {
                pct <= 5 -> ThresholdSafeEmerald to "OFF / MANUAL ONLY (0% Glint Gain)"
                pct <= 38 -> ThresholdSafeEmerald to "STRICT PINPOINT ONLY ($pct% Low False-Positive)"
                pct <= 72 -> ModalityLensGlintCyan to "BALANCED SPECULAR GATE ($pct% Sensitivity)"
                else -> ThresholdHighOrange to "HIGH GLINT GAIN ($pct% Sensitivity)"
            }
        } else {
            when {
                pct <= 5 -> ThresholdSafeEmerald to "OFF / MANUAL ONLY (0% IR Gain)"
                pct <= 38 -> ThresholdSafeEmerald to "STRICT PINPOINT IR ($pct% Low False-Positive)"
                pct <= 72 -> ThresholdCautionAmber to "STANDARD 850nm IR ($pct% Sensitivity)"
                else -> ModalityOpticalIrPink to "HIGH 940nm IR GAIN ($pct% Sensitivity)"
            }
        }
    }
}

@Composable
fun ColorCodedDetectionBadge(
    detectionType: String,
    threatLevel: String,
    modifier: Modifier = Modifier
) {
    val typeColor = DetectionColorCoding.colorForDetectionType(detectionType)
    val threatColor = DetectionColorCoding.colorForThreatLevel(threatLevel)
    val typeLabel = DetectionColorCoding.displayNameForDetectionType(detectionType)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(typeColor.copy(alpha = 0.16f))
                .border(1.dp, typeColor.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = typeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = typeColor,
                fontWeight = FontWeight.Bold
            )
        }

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(threatColor.copy(alpha = 0.16f))
                .border(1.dp, threatColor.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = threatLevel.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = threatColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun ColorCodedThresholdComparisonText(
    currentLabel: String,
    currentValueText: String,
    currentColor: Color,
    thresholdLabel: String,
    thresholdValueText: String,
    statusText: String,
    modifier: Modifier = Modifier
) {
    val annotated = buildAnnotatedString {
        withStyle(SpanStyle(color = Color(0xFF94A3B8), fontWeight = FontWeight.Medium)) {
            append("$currentLabel: ")
        }
        withStyle(SpanStyle(color = currentColor, fontWeight = FontWeight.Bold)) {
            append(currentValueText)
        }
        withStyle(SpanStyle(color = Color(0xFF64748B))) {
            append("  •  $thresholdLabel: ")
        }
        withStyle(SpanStyle(color = DetectionColorCoding.ThresholdCautionAmber, fontWeight = FontWeight.SemiBold)) {
            append(thresholdValueText)
        }
        withStyle(SpanStyle(color = Color(0xFF64748B))) {
            append("  →  ")
        }
        withStyle(SpanStyle(color = currentColor, fontWeight = FontWeight.Bold)) {
            append(statusText)
        }
    }

    Text(
        text = annotated,
        style = MaterialTheme.typography.labelMedium,
        modifier = modifier.testTag("color_coded_threshold_status_text")
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetectionThresholdLegendStrip(
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("detection_threshold_color_legend")
    ) {
        Text(
            text = "COLOR-CODED DETECTION & THRESHOLD KEY",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LegendPill("Safe (< Threshold)", DetectionColorCoding.ThresholdSafeEmerald)
            LegendPill("Caution (78–99%)", DetectionColorCoding.ThresholdCautionAmber)
            LegendPill("High (≥ Threshold)", DetectionColorCoding.ThresholdHighOrange)
            LegendPill("Critical Spike", DetectionColorCoding.ThresholdCriticalCrimson)
        }
    }
}

@Composable
private fun LegendPill(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold
        )
    }
}
