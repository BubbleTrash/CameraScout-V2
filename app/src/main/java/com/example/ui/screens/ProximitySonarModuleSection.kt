package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CompassCalibration
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.UltrasonicSonarMode
import com.example.ui.theme.ColorCodedThresholdComparisonText
import com.example.ui.theme.DetectionColorCoding
import com.example.util.ProximityFluctuationEngine
import com.example.util.formatUs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProximitySonarModuleSection(
    state: ProximityDetectionState,
    anomalyEvents: List<ProximityAnomalyEvent>,
    defaultRoomName: String,
    onModuleActiveChanged: (Boolean) -> Unit,
    onSelectSonarMode: (UltrasonicSonarMode) -> Unit,
    onCalibrateBaseline: () -> Unit,
    onSensitivityChanged: (Float) -> Unit,
    onClearAnomalyHistory: () -> Unit,
    onLogProximityAnomaly: (
        title: String,
        detectionType: String,
        threatLevel: String,
        sensorSummary: String,
        peakUt: Double,
        rssiDbm: Long,
        macOrBssid: String,
        notes: String
    ) -> Unit
) {
    val context = LocalContext.current
    var pendingSonarMode by remember { mutableStateOf<UltrasonicSonarMode?>(null) }
    var micPermissionDeniedHint by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onModuleActiveChanged(true)
        onDispose {
            onModuleActiveChanged(false)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val requested = pendingSonarMode
        pendingSonarMode = null
        if (granted && requested != null) {
            micPermissionDeniedHint = false
            onSelectSonarMode(requested)
        } else {
            micPermissionDeniedHint = true
            onSelectSonarMode(UltrasonicSonarMode.STANDBY)
        }
    }

    fun requestSonarMode(mode: UltrasonicSonarMode) {
        if (mode == UltrasonicSonarMode.STANDBY) {
            micPermissionDeniedHint = false
            onSelectSonarMode(UltrasonicSonarMode.STANDBY)
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            micPermissionDeniedHint = false
            onSelectSonarMode(mode)
        } else {
            pendingSonarMode = mode
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val (scoreColor, scoreStatusText) = DetectionColorCoding.evaluateProximityFluctuation(
        state.fluctuationScore
    )
    val signatureColor = DetectionColorCoding.colorForProximitySignature(state.signature)
    val primaryDistanceText = when {
        state.effectiveDistanceCm != null -> "${state.effectiveDistanceCm.formatUs(1)} cm"
        state.isProximityNear -> "NEAR (< ${state.proximityMaxRangeCm.formatUs(0)} cm)"
        else -> "CLEAR"
    }

    // 1. Primary Proximity & Ultrasonic Fluctuation Telemetry Card
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.5.dp,
                color = scoreColor.copy(alpha = 0.75f),
                shape = RoundedCornerShape(18.dp)
            )
            .testTag("proximity_sonar_primary_card")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "LIGHT + ULTRASONIC PROXIMITY DETECTOR",
                        style = MaterialTheme.typography.labelMedium,
                        color = DetectionColorCoding.ModalityProximitySonarBlue
                    )
                    Text(
                        text = primaryDistanceText,
                        style = MaterialTheme.typography.displayLarge,
                        color = scoreColor,
                        modifier = Modifier.testTag("proximity_live_distance_text")
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(scoreColor.copy(alpha = 0.18f))
                        .border(1.dp, scoreColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "FLUX ${state.fluctuationScore}/100",
                            style = MaterialTheme.typography.labelLarge,
                            color = scoreColor,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = state.signature.threatSeverity,
                            style = MaterialTheme.typography.labelSmall,
                            color = scoreColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            ColorCodedThresholdComparisonText(
                currentLabel = "Fluctuation Index",
                currentValueText = "${state.fluctuationScore}/100",
                currentColor = scoreColor,
                thresholdLabel = "Alert Gate",
                thresholdValueText = "${ProximityFluctuationEngine.ANOMALY_SCORE_THRESHOLD}/100",
                statusText = scoreStatusText
            )

            AnimatedVisibility(visible = state.isMotionDamped) {
                Box(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(DetectionColorCoding.ThresholdCautionAmber.copy(alpha = 0.14f))
                        .border(
                            1.dp,
                            DetectionColorCoding.ThresholdCautionAmber.copy(alpha = 0.5f),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "HOLD STEADY • Motion damping active (${state.deviceStability.toInt()}% stability) to prevent false distance jitter",
                        style = MaterialTheme.typography.labelSmall,
                        color = DetectionColorCoding.ThresholdCautionAmber
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Sensor Hardware Availability Pills
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HardwareStatusChip(
                    label = if (state.hasLightSensor) "Light: ${state.ambientLux.toInt()} lx" else "No Light Sensor",
                    isActive = state.hasLightSensor,
                    accent = DetectionColorCoding.ThresholdCautionAmber
                )
                HardwareStatusChip(
                    label = when {
                        !state.hasProximitySensor -> "No Prox Sensor"
                        state.isBinaryProximitySensor -> "Prox: ${if (state.isProximityNear) "NEAR" else "FAR"} (IR)"
                        else -> "Prox: ${state.proximityDistanceCm.formatUs(1)} cm"
                    },
                    isActive = state.hasProximitySensor,
                    accent = DetectionColorCoding.ModalityProximitySonarBlue
                )
                HardwareStatusChip(
                    label = when {
                        state.sonarMode == UltrasonicSonarMode.ACTIVE_CHIRP && state.hasUltrasonicEchoLock ->
                            "Sonar: LOCKED (${state.ultrasonicEchoSnrDb.formatUs(1)} dB)"
                        state.sonarMode == UltrasonicSonarMode.ACTIVE_CHIRP ->
                            "Sonar: 19.8 kHz Sweeping"
                        state.sonarMode == UltrasonicSonarMode.PASSIVE_LISTEN ->
                            "Passive US: ${state.ultrasonicBandEnergyDb.formatUs(0)} dBFS"
                        else -> "Ultrasonic: Standby"
                    },
                    isActive = state.isSonarRunning,
                    accent = DetectionColorCoding.ModalityNetworkMint
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Classified Proximity & Optical Signature Banner
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(signatureColor.copy(alpha = 0.12f))
                    .border(1.dp, signatureColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(12.dp)
                    .testTag("proximity_signature_banner")
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "SIGNATURE: ${state.signature.label.uppercase(Locale.US)}",
                            style = MaterialTheme.typography.labelLarge,
                            color = signatureColor,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.signature.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Dual-Trace Live Distance & Light Fluctuation Oscilloscope
            DualTraceProximityOscilloscope(
                distanceHistoryCm = state.distanceHistoryCm,
                luxFluctuationHistory = state.luxFluctuationHistory,
                distanceTraceColor = DetectionColorCoding.ModalityProximitySonarBlue,
                lightTraceColor = DetectionColorCoding.ThresholdCautionAmber
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Live 1D Sonar Echogram (A-Scan Matched-Filter Reflection Profile: 5.5–150 cm)
            UltrasonicEchogramBarChart(
                echogramBins = state.echogramBins,
                thresholdNormalized = state.echogramThresholdNormalized,
                lockedDistanceCm = if (state.hasUltrasonicEchoLock) state.ultrasonicDistanceCm else null,
                isActiveSonar = state.sonarMode == UltrasonicSonarMode.ACTIVE_CHIRP && state.isSonarRunning
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Row 1 Telemetry Metrics
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ProximityMetricPill(
                    label = "Dist RMS (σ)",
                    value = "${state.distanceFluctuationRmsCm.formatUs(2)} cm",
                    valueColor = if (state.distanceFluctuationRmsCm >= 1.5f) {
                        DetectionColorCoding.ThresholdHighOrange
                    } else {
                        DetectionColorCoding.ModalityProximitySonarBlue
                    }
                )
                ProximityMetricPill(
                    label = "Peak Swing",
                    value = "${state.distancePeakSwingCm.formatUs(1)} cm",
                    valueColor = MaterialTheme.colorScheme.onSurface
                )
                ProximityMetricPill(
                    label = "Echo SNR",
                    value = "${state.ultrasonicEchoSnrDb.formatUs(1)} dB",
                    valueColor = if (state.hasUltrasonicEchoLock) {
                        DetectionColorCoding.ThresholdSafeEmerald
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                ProximityMetricPill(
                    label = "US Band",
                    value = "${state.ultrasonicBandEnergyDb.formatUs(0)} dB",
                    valueColor = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Row 2 Telemetry Metrics
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                ProximityMetricPill(
                    label = "Ambient Lux",
                    value = "${state.ambientLux.toInt()} lx",
                    valueColor = MaterialTheme.colorScheme.onSurface
                )
                ProximityMetricPill(
                    label = "Lux Δ",
                    value = "${if (state.luxDeltaPercent >= 0f) "+" else ""}${state.luxDeltaPercent.formatUs(0)}%",
                    valueColor = if (kotlin.math.abs(state.luxDeltaPercent) >= 22f) {
                        DetectionColorCoding.ThresholdCautionAmber
                    } else {
                        DetectionColorCoding.ThresholdSafeEmerald
                    }
                )
                ProximityMetricPill(
                    label = "Light Flux",
                    value = "${state.lightFluctuationIndex.toInt()}%",
                    valueColor = if (state.lightFluctuationIndex >= 35f) {
                        DetectionColorCoding.ThresholdHighOrange
                    } else {
                        DetectionColorCoding.ThresholdSafeEmerald
                    }
                )
                ProximityMetricPill(
                    label = "Prox Shifts",
                    value = "${state.proximityTransitionsInWindow}/6s",
                    valueColor = if (state.proximityTransitionsInWindow >= 2) {
                        DetectionColorCoding.ThresholdHighOrange
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCalibrateBaseline,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("calibrate_proximity_baseline_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.CompassCalibration,
                        contentDescription = "Zero Proximity & Light Baseline",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Zero Baseline")
                }

                Button(
                    onClick = {
                        val distLabel = state.effectiveDistanceCm?.let { "${it.formatUs(1)} cm" } ?: "Near/Variable"
                        onLogProximityAnomaly(
                            "${state.signature.label} ($distLabel)",
                            "PROXIMITY_SONAR",
                            state.signature.threatSeverity,
                            "Score: ${state.fluctuationScore}/100 | Dist RMS: ${state.distanceFluctuationRmsCm.formatUs(2)} cm | Lux: ${state.ambientLux.toInt()} lx (Flux ${state.lightFluctuationIndex.toInt()}%) | US: ${state.ultrasonicBandEnergyDb.formatUs(0)} dBFS",
                            0.0,
                            state.ultrasonicBandEnergyDb.toInt().coerceIn(-150, 0).toLong(),
                            "PROX-LIGHT-SONAR",
                            "Mode: ${state.sonarMode.label} | ${state.signature.description} Room: $defaultRoomName."
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("log_proximity_anomaly_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.BookmarkAdd,
                        contentDescription = "Log Proximity Anomaly",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Log Finding")
                }
            }
        }
    }

    // 2. Ultrasonic Acoustic Sonar Mode Control Card
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = "Ultrasonic Acoustic Sonar",
                    tint = DetectionColorCoding.ModalityProximitySonarBlue,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "ULTRASONIC ACOUSTIC RANGING MODE",
                    style = MaterialTheme.typography.labelLarge,
                    color = DetectionColorCoding.ModalityProximitySonarBlue
                )
            }

            Text(
                text = state.sonarStatusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = state.sonarMode == UltrasonicSonarMode.STANDBY,
                    onClick = { requestSonarMode(UltrasonicSonarMode.STANDBY) },
                    label = {
                        Text(
                            text = "Standby",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.MicOff,
                            contentDescription = "Ultrasonic Standby",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sonar_mode_standby")
                )
                FilterChip(
                    selected = state.sonarMode == UltrasonicSonarMode.ACTIVE_CHIRP,
                    onClick = { requestSonarMode(UltrasonicSonarMode.ACTIVE_CHIRP) },
                    label = {
                        Text(
                            text = "Sonar",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Sensors,
                            contentDescription = "Active Ultrasonic Chirp Sonar",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sonar_mode_active")
                )
                FilterChip(
                    selected = state.sonarMode == UltrasonicSonarMode.PASSIVE_LISTEN,
                    onClick = { requestSonarMode(UltrasonicSonarMode.PASSIVE_LISTEN) },
                    label = {
                        Text(
                            text = "Passive",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Hearing,
                            contentDescription = "Passive Ultrasonic Monitor",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sonar_mode_passive")
                )
            }

            AnimatedVisibility(visible = micPermissionDeniedHint) {
                Text(
                    text = "Microphone permission was declined. Hardware Proximity & Ambient Light fluctuation detection remains active without microphone access.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Text(
                text = "Active Sonar emits low-power 18.0–21.5 kHz Hanning chirps with Direct-Path CLEAN subtraction to measure echo distance fluctuations from 5.5–150 cm. Passive mode listens silently for ultrasonic coil whine or hidden beacons.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // 3. Detection Sensitivity & Sweep Protocol Card
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.LightMode,
                        contentDescription = "Sensitivity Calibration",
                        tint = DetectionColorCoding.ThresholdCautionAmber,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Fluctuation Sensitivity",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Text(
                    text = "${(state.sensitivity * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = scoreColor,
                    fontWeight = FontWeight.Bold
                )
            }
            Slider(
                value = state.sensitivity,
                onValueChange = onSensitivityChanged,
                valueRange = 0.15f..1.0f,
                modifier = Modifier.testTag("proximity_sensitivity_slider")
            )
            Text(
                text = "Sweep slowly (5–40 cm) across mirrors, smoke detectors, picture frames, and vents. Tap 'Zero Baseline' against a clean wall first so recessed apertures and hollow enclosures stand out sharply.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // 4. Session Proximity & Ultrasonic Anomaly History Card
    if (anomalyEvents.isNotEmpty()) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("proximity_anomaly_history_card")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PROXIMITY & SONAR ANOMALY LOG (${anomalyEvents.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = DetectionColorCoding.ModalityProximitySonarBlue
                    )
                    OutlinedButton(
                        onClick = onClearAnomalyHistory,
                        modifier = Modifier.testTag("clear_proximity_history_button")
                    ) {
                        Text("Clear", style = MaterialTheme.typography.labelSmall)
                    }
                }

                val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                anomalyEvents.take(5).forEach { event ->
                    val evtColor = DetectionColorCoding.colorForProximitySignature(event.signature)
                    val distStr = event.estimatedDistanceCm?.let { "~${it.formatUs(1)} cm" } ?: "Near"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(evtColor.copy(alpha = 0.1f))
                            .border(1.dp, evtColor.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${event.signature.label} • ${event.fluctuationScore}/100",
                                style = MaterialTheme.typography.labelLarge,
                                color = evtColor,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "$distStr | σ=${event.distanceFluctuationRmsCm.formatUs(2)}cm | Lux Flux ${event.lightFluctuationIndex.toInt()}% (${timeFormatter.format(Date(event.timestampMillis))})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = {
                                onLogProximityAnomaly(
                                    "${event.signature.label} ($distStr)",
                                    "PROXIMITY_SONAR",
                                    event.signature.threatSeverity,
                                    "Score: ${event.fluctuationScore}/100 | Dist RMS: ${event.distanceFluctuationRmsCm.formatUs(2)} cm | Lux: ${event.lightLux.toInt()} lx (Flux ${event.lightFluctuationIndex.toInt()}%)",
                                    0.0,
                                    event.ultrasonicBandEnergyDb.toInt().coerceIn(-150, 0).toLong(),
                                    "PROX-SONAR-EVENT",
                                    "Captured by Light + Ultrasonic Proximity Detector in $defaultRoomName."
                                )
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = evtColor)
                        ) {
                            Text("Save", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DualTraceProximityOscilloscope(
    distanceHistoryCm: List<Float>,
    luxFluctuationHistory: List<Float>,
    distanceTraceColor: Color,
    lightTraceColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF060A12))
                .testTag("proximity_fluctuation_waveform")
        ) {
            val w = size.width
            val h = size.height

            // Subtle horizontal reference grid
            listOf(0.25f, 0.5f, 0.75f).forEach { ratio ->
                drawLine(
                    color = Color.White.copy(alpha = 0.08f),
                    start = Offset(0f, h * ratio),
                    end = Offset(w, h * ratio),
                    strokeWidth = 1f
                )
            }

            // Light fluctuation trace (0..100 scale)
            if (luxFluctuationHistory.size >= 2) {
                val luxPath = Path()
                val stepX = w / (luxFluctuationHistory.size - 1).coerceAtLeast(1)
                luxFluctuationHistory.forEachIndexed { idx, value ->
                    val x = idx * stepX
                    val norm = (value / 100f).coerceIn(0.05f, 0.95f)
                    val y = h - norm * h
                    if (idx == 0) luxPath.moveTo(x, y) else luxPath.lineTo(x, y)
                }
                drawPath(
                    path = luxPath,
                    color = lightTraceColor.copy(alpha = 0.85f),
                    style = Stroke(width = 2.2.dp.toPx())
                )
            }

            // Distance fluctuation trace (auto-ranged cleanly to highlight micro-fluctuations)
            if (distanceHistoryCm.size >= 2) {
                val maxDist = max(10f, distanceHistoryCm.maxOrNull() ?: 10f)
                val distPath = Path()
                val stepX = w / (distanceHistoryCm.size - 1).coerceAtLeast(1)
                distanceHistoryCm.forEachIndexed { idx, cm ->
                    val x = idx * stepX
                    val norm = (cm / maxDist).coerceIn(0.06f, 0.94f)
                    val y = h - norm * h
                    if (idx == 0) distPath.moveTo(x, y) else distPath.lineTo(x, y)
                }
                drawPath(
                    path = distPath,
                    color = distanceTraceColor,
                    style = Stroke(width = 2.8.dp.toPx())
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TraceLegendDot(label = "Distance / Sonar Trace (cm)", color = distanceTraceColor)
            TraceLegendDot(label = "Light Fluctuation Trace (%)", color = lightTraceColor)
        }
    }
}

@Composable
private fun TraceLegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HardwareStatusChip(
    label: String,
    isActive: Boolean,
    accent: Color
) {
    val chipColor = if (isActive) accent else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(chipColor.copy(alpha = 0.14f))
            .border(1.dp, chipColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(chipColor)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = chipColor,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ProximityMetricPill(
    label: String,
    value: String,
    valueColor: Color
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = valueColor,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun UltrasonicEchogramBarChart(
    echogramBins: List<Float>,
    thresholdNormalized: Float,
    lockedDistanceCm: Float?,
    isActiveSonar: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF060A12))
            .border(
                width = 1.dp,
                color = DetectionColorCoding.ModalityProximitySonarBlue.copy(alpha = 0.28f),
                shape = RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("ultrasonic_ascan_echogram"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "1D SONAR A-SCAN ECHOGRAM (CLEAN 5.5–150 CM)",
                style = MaterialTheme.typography.labelSmall,
                color = DetectionColorCoding.ModalityProximitySonarBlue,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = when {
                    lockedDistanceCm != null -> "PEAK ${lockedDistanceCm.formatUs(1)} cm"
                    isActiveSonar -> "SWEEPING..."
                    else -> "STANDBY"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (lockedDistanceCm != null) {
                    DetectionColorCoding.ThresholdSafeEmerald
                } else {
                    Color(0xFF94A3B8)
                },
                fontWeight = FontWeight.SemiBold
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
        ) {
            val w = size.width
            val h = size.height
            val binCount = if (echogramBins.isNotEmpty()) echogramBins.size else 36
            val gap = 2.dp.toPx()
            val barWidth = ((w - gap * (binCount - 1)) / binCount).coerceAtLeast(2f)

            // SNR lock threshold line (dashed amber)
            val threshY = h - (thresholdNormalized.coerceIn(0.1f, 0.9f) * h)
            drawLine(
                color = DetectionColorCoding.ThresholdCautionAmber.copy(alpha = 0.75f),
                start = Offset(0f, threshY),
                end = Offset(w, threshY),
                strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
            )

            // Draw matched-filter reflection bins
            val peakIdx = if (echogramBins.isNotEmpty()) {
                echogramBins.indices.maxByOrNull { echogramBins[it] } ?: -1
            } else {
                -1
            }
            for (i in 0 until binCount) {
                val amp = if (echogramBins.isNotEmpty()) {
                    echogramBins[i].coerceIn(0.03f, 1f)
                } else {
                    0.06f
                }
                val barH = (amp * h).coerceAtLeast(3f)
                val x = i * (barWidth + gap)
                val y = h - barH
                val isPeakAboveGate = lockedDistanceCm != null && i == peakIdx && amp >= thresholdNormalized
                val barColor = when {
                    !isActiveSonar -> Color(0xFF334155)
                    isPeakAboveGate -> DetectionColorCoding.ThresholdSafeEmerald
                    amp >= thresholdNormalized -> DetectionColorCoding.ThresholdHighOrange
                    else -> DetectionColorCoding.ModalityProximitySonarBlue.copy(alpha = 0.75f)
                }
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barH),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("5.5 cm", style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B))
            Text("50 cm", style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B))
            Text("100 cm", style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B))
            Text("150 cm", style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B))
        }
    }
}
