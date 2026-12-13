package com.example.ui.sensors

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.SweepEnvironmentPreset
import com.example.data.model.UltrasonicSonarMode
import com.example.data.model.WirelessSignalItem
import com.example.data.sensors.LanCameraFinding
import com.example.ui.UiTestTags
import com.example.ui.theme.DetectionColorCoding
import com.example.ui.theme.DetectionThresholdLegendStrip
import com.example.ui.theme.LocalCameraScoutColors
import com.example.ui.theme.TelemetryReadoutLarge
import com.example.util.ProximityTrend
import com.example.util.formatUs

/**
 * Modular 3-modality physical sensor inspection screen (Magnetometer EMF, Proximity & Ultrasonic
 * Sonar, and Bounded Wi-Fi/BLE RF & Tracker Spectrum).
 *
 * - Zero fake magnetometer probe slider.
 * - Independent API 24–36 RF permission checks with `ON_RESUME` recovery.
 * - `RECORD_AUDIO` gate and headset/mute routing warning banner for ultrasonic sonar.
 * - Fully theme-adaptive (WCAG AA Daylight Audit + OLED `#000000` Crimson Covert Stealth).
 */
@Composable
fun SensorsScreen(
    viewModel: SensorRadarViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun checkMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun checkRfPermissions(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val bleScan = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            fine || bleScan
        } else {
            fine
        }
    }

    var hasMicPermission by remember { mutableStateOf(checkMicPermission()) }
    var hasRfPermission by remember { mutableStateOf(checkRfPermissions()) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
    }

    val rfPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        hasRfPermission = checkRfPermissions()
    }

    // Activate sensors while on this screen & re-check permissions on ON_RESUME
    DisposableEffect(lifecycleOwner, context) {
        viewModel.setSensorsSurfaceActive(true)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = checkMicPermission()
                hasRfPermission = checkRfPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setSensorsSurfaceActive(false)
        }
    }

    val openAppSettings: () -> Unit = {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TabRow(
            selectedTabIndex = state.selectedTab.ordinal,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            SensorSubTab.entries.forEach { tab ->
                val tag = when (tab) {
                    SensorSubTab.MAGNETIC -> UiTestTags.SENSORS_TAB_MAGNETIC
                    SensorSubTab.PROXIMITY -> UiTestTags.SENSORS_TAB_PROXIMITY
                    SensorSubTab.WIRELESS -> UiTestTags.SENSORS_TAB_WIRELESS
                }
                Tab(
                    selected = state.selectedTab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(tag),
                    text = {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }

        when (state.selectedTab) {
            SensorSubTab.MAGNETIC -> MagnetometerTabContent(
                state = state,
                onZeroBaseline = viewModel::zeroMagnetometerBaseline,
                onResetPeak = viewModel::resetMagnetometerPeak,
                onLogReading = viewModel::logMagneticAnomaly,
                onClearHistory = viewModel::clearMagnetometerHistory,
                onSelectSweepPreset = viewModel::selectSweepPreset,
                onToggleSweepCheckpoint = viewModel::toggleSweepCheckpoint,
                onResetGuidedSweep = viewModel::resetGuidedSweep
            )

            SensorSubTab.PROXIMITY -> ProximitySonarTabContent(
                state = state,
                hasMicPermission = hasMicPermission,
                onRequestMicPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onOpenAppSettings = openAppSettings,
                onSelectMode = viewModel::selectSonarMode,
                onSensitivityChanged = viewModel::setProximitySensitivity,
                onZeroBaseline = viewModel::zeroProximityBaseline,
                onLogReading = viewModel::logProximitySonarAnomaly,
                onClearHistory = viewModel::clearProximityHistory
            )

            SensorSubTab.WIRELESS -> WirelessSpectrumTabContent(
                state = state,
                hasRfPermission = hasRfPermission,
                onRequestRfPermissions = {
                    val perms = buildList {
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            add(Manifest.permission.BLUETOOTH_SCAN)
                            add(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                    }.toTypedArray()
                    rfPermissionLauncher.launch(perms)
                },
                onOpenAppSettings = openAppSettings,
                onToggleSweep = viewModel::toggleWirelessSweep,
                onLogSignal = viewModel::logWirelessSignal,
                onIntelQueryChanged = viewModel::onIntelQueryChanged,
                onRunIntelSearch = viewModel::runThreatIntelLookup,
                onStartLanSweep = viewModel::startLanCameraSweep,
                onStopLanSweep = viewModel::stopLanCameraSweep,
                onLogLanFinding = viewModel::logLanCameraFinding
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MagnetometerTabContent(
    state: SensorRadarUiState,
    onZeroBaseline: () -> Unit,
    onResetPeak: () -> Unit,
    onLogReading: () -> Unit,
    onClearHistory: () -> Unit,
    onSelectSweepPreset: (SweepEnvironmentPreset) -> Unit,
    onToggleSweepCheckpoint: (String) -> Unit,
    onResetGuidedSweep: () -> Unit
) {
    val semantic = LocalCameraScoutColors.current
    val mag = state.magTelemetry
    val sigColor = semantic.colorForElectronicSignature(mag.signatureClass)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!mag.isHardwareAvailable) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, semantic.caution, RoundedCornerShape(12.dp))
                    .testTag(UiTestTags.MAG_UNAVAILABLE_BANNER)
            ) {
                Text(
                    text = "Hardware 3-axis magnetometer is unavailable on this device. Optical, Wireless, and Sonar tools remain operational.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, sigColor.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (mag.hasReceivedSample) "${mag.magnitudeUt.formatUs(1)} µT" else "0.0 µT",
                    style = TelemetryReadoutLarge,
                    color = sigColor,
                    modifier = Modifier.testTag(UiTestTags.MAG_LIVE_VALUE)
                )
                Text(
                    text = "Δ ${mag.scalarDeltaUt.formatUs(1)} µT • Peak ${mag.peakMagnitudeUt.formatUs(1)} µT • Hum ${mag.stationaryHumRmsUt.formatUs(2)} µT • Threshold ${state.magneticAlertThresholdUt.toInt()} µT",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(UiTestTags.MAG_DELTA_VALUE)
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = sigColor.copy(alpha = if (semantic.isDaylight) 0.10f else 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(UiTestTags.MAG_SIGNATURE_BANNER)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = mag.signatureClass.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = sigColor
                        )
                        Text(
                            text = "${mag.sensorAccuracyLabel} • ${if (mag.isOrientationStable) "Stationary Lock" else "Rotating — Rotation Compensated"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Compact Hot / Cold Proximity Trend Badge + 32dp Sparkline
                val trendSnapshot = state.magTrendSnapshot
                val trendColor = when (trendSnapshot.trend) {
                    ProximityTrend.GETTING_CLOSER -> semantic.high
                    ProximityTrend.MOVING_AWAY -> semantic.safe
                    ProximityTrend.STEADY -> semantic.modalityMagnetic
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = trendColor.copy(alpha = if (semantic.isDaylight) 0.10f else 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, trendColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .testTag(UiTestTags.MAG_TREND_BADGE)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = trendSnapshot.trend.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = trendColor,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (trendSnapshot.history.isEmpty()) {
                                    "Hot / Cold Homing"
                                } else {
                                    "Peak Δ ${trendSnapshot.peakValue.formatUs(1)} µT"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Canvas(
                            modifier = Modifier
                                .width(96.dp)
                                .height(32.dp)
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    RoundedCornerShape(6.dp)
                                )
                                .semantics {
                                    contentDescription = "Magnetometer proximity trend sparkline: ${trendSnapshot.trend.label}"
                                }
                        ) {
                            val midY = size.height * 0.5f
                            drawLine(
                                color = semantic.chartGrid,
                                start = Offset(0f, midY),
                                end = Offset(size.width, midY),
                                strokeWidth = 1f
                            )
                            val spark = trendSnapshot.normalizedSparkline
                            if (spark.size >= 2) {
                                val stepX = size.width / (spark.size - 1).coerceAtLeast(1)
                                val path = Path()
                                spark.forEachIndexed { idx, norm ->
                                    val x = idx * stepX
                                    val y = size.height - (norm.coerceIn(0f, 1f) * (size.height - 8f)) - 4f
                                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                }
                                drawPath(
                                    path = path,
                                    color = trendColor,
                                    style = Stroke(width = 2.5f, cap = StrokeCap.Round)
                                )
                            } else if (spark.size == 1) {
                                val y = size.height - (spark[0].coerceIn(0f, 1f) * (size.height - 8f)) - 4f
                                drawCircle(
                                    color = trendColor,
                                    radius = 3.5f,
                                    center = Offset(size.width * 0.5f, y)
                                )
                            }
                        }
                    }
                }

                // Persistent Waveform Canvas
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .semantics { contentDescription = "Live magnetometer flux waveform graph" }
                        .testTag(UiTestTags.MAG_WAVEFORM_CANVAS)
                ) {
                    val midY = size.height * 0.5f
                    drawLine(semantic.chartGrid, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1f)
                    val pts = mag.waveformHistory
                    if (pts.size >= 2) {
                        val maxVal = maxOf(state.magneticAlertThresholdUt * 1.4f, pts.maxOrNull() ?: 120f, 120f)
                        val stepX = size.width / (pts.size - 1).coerceAtLeast(1)
                        val path = Path()
                        pts.forEachIndexed { idx, v ->
                            val x = idx * stepX
                            val y = size.height - ((v / maxVal).coerceIn(0f, 1f) * (size.height - 12f)) - 6f
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, color = sigColor, style = Stroke(width = 3f))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onZeroBaseline,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.MAG_ZERO_BTN)
                    ) {
                        Text("Zero", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onResetPeak,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.MAG_RESET_PEAK_BTN)
                    ) {
                        Text("Reset Peak", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = onLogReading,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.MAG_LOG_BTN)
                    ) {
                        Text("Log EMF", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        DetectionThresholdLegendStrip()

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                .testTag(UiTestTags.MAG_HISTORY_CARD)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Magnetic Anomaly Events (${state.magAnomalyEvents.size})",
                        style = MaterialTheme.typography.titleSmall
                    )
                    OutlinedButton(
                        onClick = onClearHistory,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.MAG_CLEAR_HISTORY_BTN)
                    ) {
                        Text("Clear", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (state.magAnomalyEvents.isEmpty()) {
                    Text(
                        text = "No magnetic threshold breaches recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.magAnomalyEvents.take(6).forEach { ev ->
                        Text(
                            text = "${ev.signatureType.label} • ${ev.peakMagnitudeUt.formatUs(1)} µT • Δ ${ev.vectorDisplacementUt.formatUs(1)} µT",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        // Guided Room Sweep Checklist Card
        val sweep = state.guidedSweepState
        val checkpoints = sweep.activeCheckpoints()
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                .testTag(UiTestTags.SWEEP_GUIDE_CARD)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Guided Room Sweep",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${sweep.clearedCount}/${sweep.totalCount} Cleared",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (sweep.isPresetComplete) semantic.safe else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = onResetGuidedSweep,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SWEEP_GUIDE_RESET_BTN)
                    ) {
                        Text(
                            text = "Reset",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                LinearProgressIndicator(
                    progress = { sweep.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = if (sweep.isPresetComplete) semantic.safe else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SweepEnvironmentPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = sweep.selectedPreset == preset,
                            onClick = { onSelectSweepPreset(preset) },
                            label = {
                                Text(
                                    text = preset.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }

                checkpoints.forEach { checkpoint ->
                    val toolColor = when {
                        checkpoint.recommendedTool.contains("EMF", ignoreCase = true) -> semantic.modalityMagnetic
                        checkpoint.recommendedTool.contains("Optical", ignoreCase = true) ||
                            checkpoint.recommendedTool.contains("IR", ignoreCase = true) -> semantic.modalityIr
                        checkpoint.recommendedTool.contains("Sonar", ignoreCase = true) ||
                            checkpoint.recommendedTool.contains("Proximity", ignoreCase = true) -> semantic.modalitySonar
                        checkpoint.recommendedTool.contains("AI", ignoreCase = true) -> semantic.modalityAi
                        else -> semantic.modalityWireless
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                1.dp,
                                if (checkpoint.isCleared) semantic.safe.copy(alpha = 0.6f)
                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                RoundedCornerShape(10.dp)
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .toggleable(
                                    value = checkpoint.isCleared,
                                    role = Role.Checkbox,
                                    onValueChange = { onToggleSweepCheckpoint(checkpoint.id) }
                                )
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Checkbox(
                                checked = checkpoint.isCleared,
                                onCheckedChange = null
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = checkpoint.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (checkpoint.isCleared) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    textDecoration = if (checkpoint.isCleared) {
                                        TextDecoration.LineThrough
                                    } else {
                                        TextDecoration.None
                                    }
                                )
                                Text(
                                    text = checkpoint.targetHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (semantic.isDaylight) {
                                        MaterialTheme.colorScheme.surface
                                    } else {
                                        toolColor.copy(alpha = 0.16f)
                                    },
                                    modifier = Modifier.border(
                                        1.dp,
                                        toolColor.copy(alpha = 0.55f),
                                        RoundedCornerShape(6.dp)
                                    )
                                ) {
                                    Text(
                                        text = checkpoint.recommendedTool,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = toolColor,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProximitySonarTabContent(
    state: SensorRadarUiState,
    hasMicPermission: Boolean,
    onRequestMicPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onSelectMode: (UltrasonicSonarMode) -> Unit,
    onSensitivityChanged: (Float) -> Unit,
    onZeroBaseline: () -> Unit,
    onLogReading: () -> Unit,
    onClearHistory: () -> Unit
) {
    val semantic = LocalCameraScoutColors.current
    val prox = state.proximityState
    val sigColor = semantic.colorForProximitySignature(prox.signature)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!hasMicPermission) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, semantic.caution, RoundedCornerShape(14.dp))
                    .testTag(UiTestTags.SONAR_PERMISSION_GATE)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Microphone Permission Needed for Ultrasonic Sonar",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Hardware proximity and ambient light continue working without microphone access. Grant RECORD_AUDIO for active chirp ranging or silent passive ultrasonic listening.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onRequestMicPermission,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Grant Mic", style = MaterialTheme.typography.labelLarge)
                        }
                        OutlinedButton(
                            onClick = onOpenAppSettings,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("App Settings", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        state.sonarRoutingWarning?.let { warning ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = semantic.caution.copy(alpha = if (semantic.isDaylight) 0.10f else 0.18f),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, semantic.caution, RoundedCornerShape(12.dp))
                    .testTag(UiTestTags.SONAR_ROUTING_WARNING)
            ) {
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.caution,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, sigColor.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                .testTag(UiTestTags.SONAR_PRIMARY_CARD)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val distLabel = prox.effectiveDistanceCm?.let { "${it.formatUs(1)} cm" } ?: "— cm"
                Text(
                    text = distLabel,
                    style = TelemetryReadoutLarge,
                    color = sigColor,
                    modifier = Modifier.testTag(UiTestTags.SONAR_LIVE_DISTANCE)
                )
                Text(
                    text = "Band: ${prox.ultrasonicBandEnergyDb.formatUs(1)} dBFS • SNR: ${prox.ultrasonicEchoSnrDb.formatUs(1)} dB • Lux: ${prox.ambientLux.formatUs(0)} lx",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = sigColor.copy(alpha = if (semantic.isDaylight) 0.10f else 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(UiTestTags.SONAR_SIGNATURE_BANNER)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(prox.signature.label, style = MaterialTheme.typography.labelLarge, color = sigColor)
                        Text(prox.sonarStatusMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                // Mode selector
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    UltrasonicSonarMode.entries.forEach { mode ->
                        val modeTag = when (mode) {
                            UltrasonicSonarMode.STANDBY -> UiTestTags.SONAR_MODE_STANDBY
                            UltrasonicSonarMode.ACTIVE_CHIRP -> UiTestTags.SONAR_MODE_ACTIVE_CHIRP
                            UltrasonicSonarMode.PASSIVE_LISTEN -> UiTestTags.SONAR_MODE_PASSIVE_LISTEN
                        }
                        FilterChip(
                            selected = state.sonarMode == mode,
                            onClick = { onSelectMode(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(modeTag)
                        )
                    }
                }

                // Waveform & Echogram canvases
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .semantics { contentDescription = "Ultrasonic distance and light fluctuation trace" }
                        .testTag(UiTestTags.SONAR_WAVEFORM_CANVAS)
                ) {
                    val hist = prox.distanceHistoryCm
                    if (hist.size >= 2) {
                        val maxCm = maxOf(hist.maxOrNull() ?: 60f, 30f)
                        val stepX = size.width / (hist.size - 1)
                        val path = Path()
                        hist.forEachIndexed { idx, cm ->
                            val x = idx * stepX
                            val y = size.height - ((cm / maxCm).coerceIn(0f, 1f) * (size.height - 8f)) - 4f
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, color = semantic.modalitySonar, style = Stroke(width = 3f))
                    }
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .semantics { contentDescription = "Ultrasonic echogram profile" }
                        .testTag(UiTestTags.SONAR_ECHOGRAM_CANVAS)
                ) {
                    val bins = prox.echogramBins
                    if (bins.isNotEmpty()) {
                        val barW = (size.width / bins.size).coerceAtLeast(2f)
                        bins.forEachIndexed { i, amp ->
                            val h = (amp.coerceIn(0f, 1f) * size.height)
                            drawRect(
                                color = if (amp >= prox.echogramThresholdNormalized) semantic.high else semantic.modalitySonar,
                                topLeft = Offset(i * barW, size.height - h),
                                size = androidx.compose.ui.geometry.Size((barW - 1f).coerceAtLeast(1f), h)
                            )
                        }
                    }
                }

                Text(
                    text = "Sonar Sensitivity: ${(prox.sensitivity * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = prox.sensitivity,
                    onValueChange = onSensitivityChanged,
                    valueRange = 0.15f..1.0f,
                    modifier = Modifier.testTag(UiTestTags.SONAR_SENSITIVITY_SLIDER)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onZeroBaseline,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SONAR_ZERO_BTN)
                    ) {
                        Text("Calibrate", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = onLogReading,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SONAR_LOG_BTN)
                    ) {
                        Text("Log Sonar", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                .testTag(UiTestTags.SONAR_HISTORY_CARD)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Sonar Events (${state.proximityAnomalyEvents.size})", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(
                        onClick = onClearHistory,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SONAR_CLEAR_HISTORY_BTN)
                    ) {
                        Text("Clear", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (state.proximityAnomalyEvents.isEmpty()) {
                    Text(
                        text = "No acoustic or cavity anomalies recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.proximityAnomalyEvents.take(6).forEach { ev ->
                        Text(
                            text = "${ev.signature.label} • Score ${ev.fluctuationScore}/100 • ${ev.ultrasonicBandEnergyDb.formatUs(1)} dBFS",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WirelessSpectrumTabContent(
    state: SensorRadarUiState,
    hasRfPermission: Boolean,
    onRequestRfPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onToggleSweep: () -> Unit,
    onLogSignal: (WirelessSignalItem) -> Unit,
    onIntelQueryChanged: (String) -> Unit,
    onRunIntelSearch: () -> Unit,
    onStartLanSweep: () -> Unit,
    onStopLanSweep: () -> Unit,
    onLogLanFinding: (LanCameraFinding) -> Unit
) {
    val semantic = LocalCameraScoutColors.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(UiTestTags.RF_SIGNAL_LIST),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!hasRfPermission) {
            item(key = "rf_perm_gate") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, semantic.caution, RoundedCornerShape(14.dp))
                        .testTag(UiTestTags.RF_PERMISSION_GATE)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Location / Bluetooth Permission Required", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Grant Location and Nearby Bluetooth scan permission to discover hidden Wi-Fi cameras and BLE trackers (AirTag, Tile, SmartTag, FMDN).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onRequestRfPermissions,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("Grant RF Access", style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                onClick = onOpenAppSettings,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("App Settings", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }

        if (state.wifiThrottled) {
            item(key = "rf_throttle") {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = semantic.caution.copy(alpha = if (semantic.isDaylight) 0.10f else 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, semantic.caution, RoundedCornerShape(12.dp))
                        .testTag(UiTestTags.RF_THROTTLE_BANNER)
                ) {
                    Text(
                        text = "Android Wi-Fi scan throttling active — displaying cached Wi-Fi results alongside live BLE tracker sweep.",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.caution,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        item(key = "rf_sweep_controls") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onToggleSweep,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.RF_SWEEP_BTN)
                ) {
                    Text(
                        text = if (state.isScanningWireless) "Stop Bounded Sweep" else "Start 8s RF & Tracker Sweep",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                if (state.isScanningWireless) {
                    CircularProgressIndicator(
                        strokeWidth = 2.5.dp,
                        modifier = Modifier
                            .size(28.dp)
                            .testTag(UiTestTags.RF_SCANNING_INDICATOR)
                    )
                }
            }
        }

        // OUI / Threat Intel Lookup Card
        item(key = "rf_intel_card") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("OUI / Device Threat Intelligence Lookup", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = state.intelQuery,
                        onValueChange = onIntelQueryChanged,
                        label = { Text("MAC OUI, SSID, or Camera Model") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.RF_INTEL_INPUT)
                    )
                    Button(
                        onClick = onRunIntelSearch,
                        enabled = !state.isSearchingIntel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.RF_INTEL_SEARCH_BTN)
                    ) {
                        Text(
                            text = if (state.isSearchingIntel) "Investigating..." else "Investigate Hardware",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    state.intelError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    state.intelResult?.let { res ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(UiTestTags.RF_INTEL_RESULT_CARD)
                        ) {
                            Text(
                                text = res.answerText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
        }

        // LAN IP Camera Discovery (RTSP / ONVIF / mDNS) Card
        item(key = "lan_camera_sweep_card") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                    .testTag(UiTestTags.LAN_SWEEP_CARD)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Local Wi-Fi Camera Sweep (RTSP / ONVIF)",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = state.lanStatusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.isScanningLan) {
                        LinearProgressIndicator(
                            progress = { state.lanScanProgress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp),
                            color = semantic.modalityWireless,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    }
                    Button(
                        onClick = {
                            if (state.isScanningLan) onStopLanSweep() else onStartLanSweep()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.LAN_SWEEP_BTN)
                    ) {
                        Text(
                            text = if (state.isScanningLan) "Stop LAN Camera Sweep" else "Scan Local Wi-Fi Subnet",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    state.lanFindings.forEach { finding ->
                        val threatColor = semantic.colorForThreat(finding.threatLevel)
                        val portsText = if (finding.openPorts.isEmpty()) {
                            "mDNS"
                        } else {
                            finding.openPorts.joinToString(", ")
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, threatColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = finding.vendorHint,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${finding.ipAddress} • Ports: $portsText",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (semantic.isDaylight) {
                                            MaterialTheme.colorScheme.surface
                                        } else {
                                            threatColor.copy(alpha = 0.18f)
                                        },
                                        modifier = Modifier.border(
                                            1.dp,
                                            threatColor.copy(alpha = 0.55f),
                                            RoundedCornerShape(6.dp)
                                        )
                                    ) {
                                        Text(
                                            text = finding.threatLevel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = threatColor,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "${finding.protocolSummary} • ${finding.riskReason}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    OutlinedButton(
                                        onClick = { onLogLanFinding(finding) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
                                            .semantics { role = Role.Button }
                                    ) {
                                        Text(
                                            text = "Log",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.wirelessSignals.isEmpty()) {
            item(key = "rf_empty") {
                Text(
                    text = "Run a bounded 8-second sweep to inspect nearby Wi-Fi APs, IP cameras, and BLE trackers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        } else {
            items(state.wirelessSignals, key = { it.id }) { item ->
                val threatColor = semantic.colorForThreat(item.threatLevel)
                val (rssiColor, rssiLabel) = DetectionColorCoding.evaluateRssiThreshold(item.rssiDbm, semantic)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, threatColor.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .testTag(UiTestTags.rfSignalCard(item.id))
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.nameOrSsid,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${item.rssiDbm} dBm",
                                style = MaterialTheme.typography.labelLarge,
                                color = rssiColor
                            )
                        }
                        Text(
                            text = "${item.protocol} • ${item.vendorHint} • ${item.bssidOrMac}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${item.riskReason} ($rssiLabel)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        OutlinedButton(
                            onClick = { onLogSignal(item) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.rfSignalLog(item.id))
                        ) {
                            Text("Log Signal", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}
