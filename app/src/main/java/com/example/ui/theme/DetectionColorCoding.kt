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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.DetectionType
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ProximityAnomalySignature
import com.example.util.uppercaseUs

/**
 * Semantic threshold and modality color helper. Static members retain backwards compatibility for
 * non-Compose unit tests, while Composable badges and theme-aware overloads adapt strictly to
 * [LocalCameraScoutColors] (WCAG AA Daylight Audit + OLED crimson-only Covert Stealth).
 */
object DetectionColorCoding {

    val ThresholdSafeEmerald = Color(0xFF00E676)
    val ThresholdCautionAmber = Color(0xFFFFB300)
    val ThresholdHighOrange = Color(0xFFFF6D00)
    val ThresholdCriticalCrimson = Color(0xFFFF1744)

    val ModalityOpticalIrPink = Color(0xFFFF4081)
    val ModalityLensGlintCyan = Color(0xFF00E5FF)
    val ModalityAiVisionViolet = Color(0xFFB388FF)
    val ModalityMagneticGold = Color(0xFFFFD740)
    val ModalityNetworkMint = Color(0xFF1DE9B6)
    val ModalityProximitySonarBlue = Color(0xFF38BDF8)

    fun colorForThreatLevel(threatLevel: String): Color = when (threatLevel.uppercaseUs()) {
        "CRITICAL" -> ThresholdCriticalCrimson
        "HIGH" -> ThresholdHighOrange
        "MEDIUM", "ELEVATED", "CAUTION" -> ThresholdCautionAmber
        else -> ThresholdSafeEmerald
    }

    fun labelForThreatLevel(threatLevel: String): String = when (threatLevel.uppercaseUs()) {
        "CRITICAL" -> "CRITICAL THREAT"
        "HIGH" -> "HIGH ALERT"
        "MEDIUM" -> "MODERATE CAUTION"
        else -> "NOMINAL / SAFE"
    }

    fun colorForDetectionType(detectionType: String): Color = when (DetectionType.fromCode(detectionType)) {
        DetectionType.OPTICAL_IR -> ModalityOpticalIrPink
        DetectionType.LENS_GLINT -> ModalityLensGlintCyan
        DetectionType.AI_VISION -> ModalityAiVisionViolet
        DetectionType.MAGNETIC_EMF -> ModalityMagneticGold
        DetectionType.RF_WIRELESS -> ModalityNetworkMint
        DetectionType.PROXIMITY_SONAR -> ModalityProximitySonarBlue
        DetectionType.MANUAL_INSPECTION -> ModalityLensGlintCyan
    }

    fun displayNameForDetectionType(detectionType: String): String =
        DetectionType.fromCode(detectionType).displayLabel.uppercaseUs()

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

    fun evaluateMagneticThreshold(
        currentUt: Float,
        thresholdUt: Float,
        semantic: CameraScoutSemanticColors? = null
    ): Pair<Color, String> {
        val ratio = if (thresholdUt > 0f) currentUt / thresholdUt else 0f
        val critical = semantic?.critical ?: ThresholdCriticalCrimson
        val high = semantic?.high ?: ThresholdHighOrange
        val caution = semantic?.caution ?: ThresholdCautionAmber
        val safe = semantic?.safe ?: ThresholdSafeEmerald
        return when {
            currentUt >= thresholdUt + 45f || ratio >= 1.35f ->
                critical to "CRITICAL THRESHOLD BREACH (> ${(thresholdUt + 45f).toInt()} µT)"
            currentUt >= thresholdUt ->
                high to "ALERT THRESHOLD EXCEEDED (≥ ${thresholdUt.toInt()} µT)"
            ratio >= 0.78f ->
                caution to "APPROACHING THRESHOLD (${(ratio * 100).toInt()}% of ${thresholdUt.toInt()} µT)"
            else ->
                safe to "BELOW THRESHOLD (< ${thresholdUt.toInt()} µT SAFE)"
        }
    }

    fun evaluateRssiThreshold(
        rssiDbm: Int,
        semantic: CameraScoutSemanticColors? = null
    ): Pair<Color, String> {
        val critical = semantic?.critical ?: ThresholdCriticalCrimson
        val high = semantic?.high ?: ThresholdHighOrange
        val caution = semantic?.caution ?: ThresholdCautionAmber
        val safe = semantic?.safe ?: ThresholdSafeEmerald
        return when {
            rssiDbm >= -45 -> critical to "CRITICAL PROXIMITY (≥ -45 dBm | < 1.5m)"
            rssiDbm >= -60 -> high to "HIGH ROOM SIGNAL (-46 to -60 dBm | 1.5–4m)"
            rssiDbm >= -75 -> caution to "MODERATE SIGNAL (-61 to -75 dBm | 4–10m)"
            else -> safe to "DISTANT PERIMETER (< -75 dBm | > 10m)"
        }
    }
}

@Composable
fun ColorCodedDetectionBadge(
    detectionType: String,
    threatLevel: String,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCameraScoutColors.current
    val typeColor = semantic.colorForDetectionType(detectionType)
    val threatColor = semantic.colorForThreat(threatLevel)
    val typeLabel = DetectionColorCoding.displayNameForDetectionType(detectionType)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(typeColor.copy(alpha = if (semantic.isDaylight) 0.12f else 0.16f))
                .border(1.dp, typeColor.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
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
                .background(threatColor.copy(alpha = if (semantic.isDaylight) 0.12f else 0.16f))
                .border(1.dp, threatColor.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = threatLevel.uppercaseUs(),
                style = MaterialTheme.typography.labelSmall,
                color = threatColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetectionThresholdLegendStrip(
    modifier: Modifier = Modifier
) {
    val semantic = LocalCameraScoutColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (semantic.isCovert) 0.85f else 0.55f))
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("detection_threshold_color_legend")
    ) {
        Text(
            text = "DETECTION & THRESHOLD KEY",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LegendPill("Safe", semantic.safe)
            LegendPill("Caution", semantic.caution)
            LegendPill("High", semantic.high)
            LegendPill("Critical", semantic.critical)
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
