package com.example.ui.screens

import com.example.util.formatUs

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CompassCalibration
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.data.model.GroundingSourceLink
import com.example.data.model.MagneticAnomalyEvent
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.SensorSnapshot
import com.example.data.model.UltrasonicSonarMode
import com.example.data.model.WirelessSignalItem
import com.example.ui.theme.ColorCodedDetectionBadge
import com.example.ui.theme.ColorCodedThresholdComparisonText
import com.example.ui.theme.DetectionColorCoding
import com.example.ui.theme.DetectionThresholdLegendStrip
import com.example.ui.viewmodel.GroundedLookupUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MultiSensorRadarScreen(
    sensorSnapshot: SensorSnapshot,
    probeOffsetUt: Float,
    magneticThresholdUt: Float,
    wirelessSignals: List<WirelessSignalItem>,
    isScanningNetworks: Boolean,
    searchGroundingState: GroundedLookupUiState,
    defaultRoomName: String,
    magneticAnomalyEvents: List<MagneticAnomalyEvent> = emptyList(),
    proximityDetectionState: ProximityDetectionState = ProximityDetectionState(),
    proximityAnomalyEvents: List<ProximityAnomalyEvent> = emptyList(),
    selectedTab: Int = 0,
    onSelectTab: (Int) -> Unit = {},
    onProbeOffsetChanged: (Float) -> Unit,
    onCalibrateBaseline: () -> Unit,
    onResetPeakHold: () -> Unit = {},
    onClearAnomalyHistory: () -> Unit = {},
    onProximityModuleActiveChanged: (Boolean) -> Unit = {},
    onSelectUltrasonicSonarMode: (UltrasonicSonarMode) -> Unit = {},
    onCalibrateProximityBaseline: () -> Unit = {},
    onProximitySensitivityChanged: (Float) -> Unit = {},
    onClearProximityAnomalyHistory: () -> Unit = {},
    onRunWirelessSweep: (Boolean) -> Unit,
    onRunGoogleSearchLookup: (String) -> Unit,
    onClearSearchGrounding: () -> Unit,
    onLogSensorAnomaly: (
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
    var searchQueryText by remember { mutableStateOf("ESP32-CAM AI-Thinker OUI 24:0A:C4 hidden camera") }

    val totalMagnitudeUt = sensorSnapshot.magnitudeUt
    val waveformHistory = remember { mutableStateListOf<Float>() }

    LaunchedEffect(totalMagnitudeUt) {
        waveformHistory.add(totalMagnitudeUt)
        if (waveformHistory.size > 48) {
            waveformHistory.removeAt(0)
        }
    }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { resultMap ->
        val granted = resultMap.values.any { it }
        onRunWirelessSweep(granted)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "MULTI-SENSOR BUG & SIGNAL INTERFERENCE SWEEPER",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Hardware Sensor & RF Spectrum Analyzer",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clip(RoundedCornerShape(12.dp))
        ) {
            Tab(
                selected = selectedTab == 0,
                onClick = { onSelectTab(0) },
                text = { Text("Magnetometer", style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                icon = { Icon(Icons.Default.Sensors, contentDescription = "Magnetic & Sensor Sweep") },
                modifier = Modifier.testTag("tab_magnetic_sensors")
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { onSelectTab(1) },
                text = { Text("Prox / Sonar", style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                icon = { Icon(Icons.Default.GraphicEq, contentDescription = "Light & Ultrasonic Proximity") },
                modifier = Modifier.testTag("tab_proximity_sonar")
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { onSelectTab(2) },
                text = { Text("Wi-Fi / BLE", style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                icon = { Icon(Icons.Default.WifiFind, contentDescription = "Wireless Hotspots") },
                modifier = Modifier.testTag("tab_wireless_signals")
            )
        }

        DetectionThresholdLegendStrip()

        when (selectedTab) {
            0 -> {
            val (thresholdColor, thresholdStatusText) = DetectionColorCoding.evaluateMagneticThreshold(
                currentUt = totalMagnitudeUt,
                thresholdUt = magneticThresholdUt
            )
            val signatureColor = DetectionColorCoding.colorForElectronicSignature(sensorSnapshot.signatureType)
            val isAlert = totalMagnitudeUt >= magneticThresholdUt
            val isCritical = totalMagnitudeUt >= magneticThresholdUt + 45f

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.5.dp,
                        color = thresholdColor.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(18.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "3-AXIS MAGNETIC & POWER SUPPLY FLUX",
                                style = MaterialTheme.typography.labelMedium,
                                color = DetectionColorCoding.ModalityMagneticGold
                            )
                            Text(
                                text = "${totalMagnitudeUt.formatUs(1)} µT",
                                style = MaterialTheme.typography.displayLarge,
                                color = thresholdColor,
                                modifier = Modifier.testTag("magnetometer_live_reading_text")
                            )
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(thresholdColor.copy(alpha = 0.18f))
                                .border(1.dp, thresholdColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = when {
                                    isCritical -> "CRITICAL POWER/COIL SPIKE"
                                    isAlert -> "HIGH ANOMALY (≥ THRESHOLD)"
                                    totalMagnitudeUt >= magneticThresholdUt * 0.78f -> "ELEVATED CAUTION"
                                    else -> "NOMINAL BASELINE"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = thresholdColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    ColorCodedThresholdComparisonText(
                        currentLabel = "Live Flux",
                        currentValueText = "${totalMagnitudeUt.formatUs(1)} µT",
                        currentColor = thresholdColor,
                        thresholdLabel = "Alert Threshold",
                        thresholdValueText = "${magneticThresholdUt.toInt()} µT",
                        statusText = thresholdStatusText
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // Electronic & Power Supply Signature Classification Card (from MagnetometerSensorManager)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(signatureColor.copy(alpha = 0.12f))
                            .border(1.dp, signatureColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                            .testTag("electronic_signature_banner")
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "SIGNATURE: ${sensorSnapshot.signatureType.label.uppercase()}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = signatureColor,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Est. Range: ~${sensorSnapshot.estimatedDistanceCm} cm",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = signatureColor,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = sensorSnapshot.signatureType.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Dominant Vector: ${sensorSnapshot.dominantAxis}  •  Sensor Accuracy: ${sensorSnapshot.sensorAccuracyLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(130.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF060A12))
                    ) {
                        val w = size.width
                        val h = size.height

                        val maxScale = 260f
                        val threshY = h - (magneticThresholdUt / maxScale).coerceIn(0.1f, 0.9f) * h
                        drawLine(
                            color = DetectionColorCoding.ThresholdCautionAmber.copy(alpha = 0.7f),
                            start = Offset(0f, threshY),
                            end = Offset(w, threshY),
                            strokeWidth = 2.5f
                        )

                        if (waveformHistory.size >= 2) {
                            val path = Path()
                            val stepX = w / (waveformHistory.size - 1).coerceAtLeast(1)
                            waveformHistory.forEachIndexed { idx, value ->
                                val x = idx * stepX
                                val normalized = (value / maxScale).coerceIn(0.05f, 0.96f)
                                val y = h - normalized * h
                                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            drawPath(
                                path = path,
                                color = thresholdColor,
                                style = Stroke(width = 3.dp.toPx())
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TelemetryStatPill(
                            label = "X-Axis",
                            value = "${sensorSnapshot.magneticX.formatUs(1)} µT",
                            valueColor = MaterialTheme.colorScheme.onSurface
                        )
                        TelemetryStatPill(
                            label = "Y-Axis",
                            value = "${sensorSnapshot.magneticY.formatUs(1)} µT",
                            valueColor = MaterialTheme.colorScheme.onSurface
                        )
                        TelemetryStatPill(
                            label = "Z-Axis",
                            value = "${sensorSnapshot.magneticZ.formatUs(1)} µT",
                            valueColor = thresholdColor
                        )
                        TelemetryStatPill(
                            label = "3D Vector Δ",
                            value = "+${sensorSnapshot.vectorDisplacementUt.formatUs(1)} µT",
                            valueColor = if (sensorSnapshot.vectorDisplacementUt >= 28f) {
                                DetectionColorCoding.ThresholdHighOrange
                            } else {
                                DetectionColorCoding.ThresholdSafeEmerald
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TelemetryStatPill(
                            label = "AC/DC Ripple",
                            value = "${sensorSnapshot.acRippleRmsUt.formatUs(2)} µT",
                            valueColor = when {
                                sensorSnapshot.acRippleRmsUt >= 2.2f -> DetectionColorCoding.ThresholdCriticalCrimson
                                sensorSnapshot.acRippleRmsUt >= 0.75f -> DetectionColorCoding.ThresholdCautionAmber
                                else -> DetectionColorCoding.ThresholdSafeEmerald
                            }
                        )
                        TelemetryStatPill(
                            label = "Peak Hold",
                            value = "${sensorSnapshot.peakMagnitudeUt.formatUs(1)} µT",
                            valueColor = DetectionColorCoding.evaluateMagneticThreshold(
                                sensorSnapshot.peakMagnitudeUt,
                                magneticThresholdUt
                            ).first
                        )
                        TelemetryStatPill(
                            label = "Gradient",
                            value = "${sensorSnapshot.gradientUtPerSec.formatUs(1)} µT/s",
                            valueColor = MaterialTheme.colorScheme.primary
                        )
                        TelemetryStatPill(
                            label = "Lux / Mirror",
                            value = "${sensorSnapshot.ambientLux.toInt()} lx",
                            valueColor = MaterialTheme.colorScheme.onSurface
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
                                .testTag("calibrate_magnetometer_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.CompassCalibration,
                                contentDescription = "Zero Baseline",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Zero Baseline")
                        }

                        OutlinedButton(
                            onClick = onResetPeakHold,
                            modifier = Modifier.testTag("reset_peak_hold_button")
                        ) {
                            Text("Reset Peak")
                        }

                        Button(
                            onClick = {
                                onLogSensorAnomaly(
                                    "${sensorSnapshot.signatureType.label} (${totalMagnitudeUt.formatUs(1)} µT)",
                                    "MAGNETIC_RF",
                                    sensorSnapshot.signatureType.threatSeverity,
                                    "Peak: ${sensorSnapshot.peakMagnitudeUt.formatUs(1)} µT | 3D Δ: +${sensorSnapshot.vectorDisplacementUt.formatUs(1)} µT | AC Ripple: ${sensorSnapshot.acRippleRmsUt.formatUs(2)} µT",
                                    totalMagnitudeUt.toDouble(),
                                    -50L,
                                    "MAG-SENSOR-3AXIS",
                                    "Signature: ${sensorSnapshot.signatureType.label} (${sensorSnapshot.dominantAxis}, ~${sensorSnapshot.estimatedDistanceCm}cm) in $defaultRoomName."
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("log_magnetic_anomaly_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.BookmarkAdd,
                                contentDescription = "Log Magnetic Anomaly",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Log Spike")
                        }
                    }
                }
            }

            // Proximity Probe Calibration / Interactive Test Slider
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Close-Proximity Coil Gain / Test Probe",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "+${probeOffsetUt.toInt()} µT",
                            style = MaterialTheme.typography.labelLarge,
                            color = thresholdColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = probeOffsetUt,
                        onValueChange = onProbeOffsetChanged,
                        valueRange = 0f..180f,
                        modifier = Modifier.testTag("proximity_probe_slider")
                    )
                    Text(
                        text = "Move your phone's magnetometer within 2–8 cm of suspicious wall adapters, outlets, or vents—or slide the gain probe to test electronic & power supply anomaly classification.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Session Local Magnetic Anomaly History (from MagnetometerSensorManager)
            if (magneticAnomalyEvents.isNotEmpty()) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("magnetic_anomaly_history_card")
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
                                text = "LOCAL MAGNETIC ANOMALY LOG (${magneticAnomalyEvents.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = DetectionColorCoding.ModalityMagneticGold
                            )
                            OutlinedButton(
                                onClick = onClearAnomalyHistory,
                                modifier = Modifier.testTag("clear_anomaly_history_button")
                            ) {
                                Text("Clear", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                        magneticAnomalyEvents.take(5).forEach { event ->
                            val evtColor = DetectionColorCoding.colorForElectronicSignature(event.signatureType)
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
                                        text = "${event.signatureType.label} • ${event.peakMagnitudeUt.formatUs(1)} µT",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = evtColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "3D Δ: +${event.vectorDisplacementUt.formatUs(1)} µT | Ripple: ${event.acRippleRmsUt.formatUs(2)} µT | ~${event.estimatedDistanceCm}cm (${timeFormatter.format(Date(event.timestampMillis))})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = {
                                        onLogSensorAnomaly(
                                            "${event.signatureType.label} (${event.peakMagnitudeUt.formatUs(1)} µT)",
                                            "MAGNETIC_RF",
                                            event.signatureType.threatSeverity,
                                            "Peak: ${event.peakMagnitudeUt.formatUs(1)} µT | 3D Δ: +${event.vectorDisplacementUt.formatUs(1)} µT | Ripple: ${event.acRippleRmsUt.formatUs(2)} µT",
                                            event.peakMagnitudeUt.toDouble(),
                                            -50L,
                                            "MAG-ANOMALY-EVENT",
                                            "Captured by MagnetometerSensorManager along ${event.dominantAxis} (~${event.estimatedDistanceCm}cm)."
                                        )
                                    }
                                ) {
                                    Text("Save", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
            }
            1 -> {
                ProximitySonarModuleSection(
                    state = proximityDetectionState,
                    anomalyEvents = proximityAnomalyEvents,
                    defaultRoomName = defaultRoomName,
                    onModuleActiveChanged = onProximityModuleActiveChanged,
                    onSelectSonarMode = onSelectUltrasonicSonarMode,
                    onCalibrateBaseline = onCalibrateProximityBaseline,
                    onSensitivityChanged = onProximitySensitivityChanged,
                    onClearAnomalyHistory = onClearProximityAnomalyHistory,
                    onLogProximityAnomaly = onLogSensorAnomaly
                )
            }
            else -> {
            // 3. Wireless Signal Interference & Unusual Wi-Fi / BLE Hotspots Tab
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "NEARBY WI-FI & BLE TRANSMITTER AUDIT",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${wirelessSignals.size} Transmitters Analyzed",
                                style = MaterialTheme.typography.titleLarge
                            )
                        }

                        Button(
                            onClick = {
                                val hasPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.ACCESS_FINE_LOCATION
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasPerm) {
                                    onRunWirelessSweep(true)
                                } else {
                                    permissionLauncher.launch(requiredPermissions)
                                }
                            },
                            modifier = Modifier.testTag("scan_wireless_hotspots_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.NetworkCheck,
                                contentDescription = "Scan Spectrum",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isScanningNetworks) "Scanning..." else "Sweep RF")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Detects hidden/cloaked SSIDs, ad-hoc P2P spy camera hotspots (IPC, V380, ESP32-CAM), and unusually strong BLE beacons inside the room.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Live Google Search Grounded Device & OUI Threat Intelligence Card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(18.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Language,
                            contentDescription = "Google Search Grounded Intelligence",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "LIVE DEVICE & MAC OUI INTEL (GOOGLE SEARCH GROUNDED)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Search up-to-date hidden camera SSIDs, MAC OUI prefixes, or IoT transmitter signatures grounded with Google Search.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = searchQueryText,
                        onValueChange = { searchQueryText = it },
                        label = { Text("SSID, MAC OUI, or Device Model") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("google_search_threat_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onRunGoogleSearchLookup(searchQueryText) },
                        enabled = searchGroundingState !is GroundedLookupUiState.Loading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("google_search_threat_button")
                    ) {
                        if (searchGroundingState is GroundedLookupUiState.Loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Searching Google Grounded Intel...")
                        } else {
                            Icon(Icons.Default.Search, contentDescription = "Verify with Google Search", modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Verify Signature with Google Search")
                        }
                    }

                    AnimatedVisibility(visible = searchGroundingState !is GroundedLookupUiState.Idle) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            when (searchGroundingState) {
                                is GroundedLookupUiState.Error -> {
                                    Text(
                                        text = searchGroundingState.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                is GroundedLookupUiState.Success -> {
                                    val intel = searchGroundingState.result
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "GROUNDED THREAT ADVISORY",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                        IconButton(onClick = onClearSearchGrounding, modifier = Modifier.size(26.dp)) {
                                            Icon(Icons.Default.Close, contentDescription = "Close Search Result")
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = intel.answerText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )

                                    // Required: Display Google Search suggestions widget (renderedContent) if present
                                    if (!intel.searchSuggestionsHtml.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        AndroidView(
                                            factory = { ctx ->
                                                WebView(ctx).apply {
                                                    settings.javaScriptEnabled = false
                                                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                                }
                                            },
                                            update = { webView ->
                                                webView.loadDataWithBaseURL(
                                                    "https://www.google.com",
                                                    intel.searchSuggestionsHtml,
                                                    "text/html",
                                                    "UTF-8",
                                                    null
                                                )
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(56.dp)
                                        )
                                    }

                                    // Required: Display grounded web sources
                                    if (intel.sources.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Text(
                                            text = "Google Search Grounded Sources:",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        intel.sources.forEach { src ->
                                            GroundingSourceRow(source = src)
                                        }
                                    }
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }

            if (wirelessSignals.isEmpty()) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.Radar,
                            contentDescription = "No Wireless Sweeps Yet",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(42.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Tap 'Sweep RF' to inspect nearby Wi-Fi & Bluetooth transmitters",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Grant location/Bluetooth permissions when prompted so Android can inspect live BSSIDs, RSSI signal dBm, and hidden SSID broadcasts.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                wirelessSignals.forEach { sig ->
                    WirelessSignalCard(
                        item = sig,
                        onInvestigateWithSearch = {
                            searchQueryText = "${sig.nameOrSsid} ${sig.bssidOrMac.take(8)} ${sig.vendorHint} hidden camera"
                            onRunGoogleSearchLookup(searchQueryText)
                        },
                        onLogSignal = {
                            onLogSensorAnomaly(
                                "Wireless Transmitter: ${sig.nameOrSsid}",
                                "NETWORK_SIGNAL",
                                sig.threatLevel,
                                "${sig.protocol} (${sig.frequencyMhz} MHz) | RSSI: ${sig.rssiDbm} dBm | ${sig.vendorHint}",
                                totalMagnitudeUt.toDouble(),
                                sig.rssiDbm.toLong(),
                                sig.bssidOrMac,
                                sig.riskReason
                            )
                        }
                    )
                }
            }
            }
        }
    }
}

@Composable
fun GroundingSourceRow(source: GroundingSourceLink) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .clickable {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(source.uri))
                    context.startActivity(intent)
                } catch (_: Exception) {}
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = source.title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = "Open Source Link",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(14.dp)
        )
    }
}

@Composable
private fun TelemetryStatPill(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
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
private fun WirelessSignalCard(
    item: WirelessSignalItem,
    onInvestigateWithSearch: () -> Unit,
    onLogSignal: () -> Unit
) {
    val threatColor = DetectionColorCoding.colorForThreatLevel(item.threatLevel)
    val (rssiColor, rssiThresholdLabel) = DetectionColorCoding.evaluateRssiThreshold(item.rssiDbm)

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = threatColor.copy(alpha = 0.65f),
                shape = RoundedCornerShape(14.dp)
            )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(threatColor)
                    )
                    Text(
                        text = item.nameOrSsid,
                        style = MaterialTheme.typography.titleMedium,
                        color = threatColor,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "${item.rssiDbm} dBm",
                    style = MaterialTheme.typography.labelLarge,
                    color = rssiColor,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            ColorCodedDetectionBadge(
                detectionType = "NETWORK_SIGNAL",
                threatLevel = item.threatLevel
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Threshold Tier: $rssiThresholdLabel",
                style = MaterialTheme.typography.labelSmall,
                color = rssiColor,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "BSSID/MAC: ${item.bssidOrMac}  •  ${item.protocol}  •  ${item.vendorHint}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = item.riskReason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = onInvestigateWithSearch) {
                    Text("Search Intel", style = MaterialTheme.typography.labelSmall)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(onClick = onLogSignal) {
                    Text("Log Signal", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
