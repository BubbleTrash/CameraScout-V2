package com.example.ui.reports

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.ui.UiTestTags
import com.example.ui.components.CameraScoutConfirmDialog
import com.example.ui.theme.ColorCodedDetectionBadge
import com.example.ui.theme.LocalCameraScoutColors
import com.example.ui.theme.TelemetryReadoutLarge
import com.example.util.formatUs
import java.io.File

private val REPORT_FILTER_CHIPS = listOf(
    "all" to "All",
    "active" to "Active",
    "resolved" to "Resolved",
    "critical" to "Critical",
    "high" to "High",
    "optical_ir" to "IR",
    "magnetic_emf" to "Magnetic",
    "rf_wireless" to "Wireless",
    "proximity_sonar" to "Sonar"
)

/**
 * Offline-first Privacy Posture & Audit Reports screen with full CRUD dialogs, explicit AES-256
 * PDF export state machine, and neutral Safety Locator (zero hardcoded location defaults).
 */
@Composable
fun ReportsScreen(
    viewModel: ReportsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val semantic = LocalCameraScoutColors.current

    val scoreColor = when {
        state.privacyPostureScore >= 85 -> semantic.safe
        state.privacyPostureScore >= 60 -> semantic.caution
        state.privacyPostureScore >= 35 -> semantic.high
        else -> semantic.critical
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(UiTestTags.REPORTS_LOG_LIST),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Privacy Posture Summary + Primary Actions
        item(key = "privacy_posture_header") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, scoreColor.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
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
                        Column {
                            Text(
                                text = "PRIVACY POSTURE INDEX",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${state.privacyPostureScore}/100",
                                style = TelemetryReadoutLarge,
                                color = scoreColor,
                                modifier = Modifier.testTag(UiTestTags.REPORTS_PRIVACY_SCORE)
                            )
                        }
                        Text(
                            text = "${state.allLogs.size} total • ${state.allLogs.count { it.statusEnum == ScanLogStatus.ACTIVE }} active",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = viewModel::openPdfDialog,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.REPORTS_EXPORT_PDF_BTN)
                        ) {
                            Text("Export PDF", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = viewModel::openAddManualDialog,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.REPORTS_ADD_MANUAL_BTN)
                        ) {
                            Text("Add Log", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // Filter Chips
        item(key = "report_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                REPORT_FILTER_CHIPS.forEach { (key, label) ->
                    FilterChip(
                        selected = state.activeFilter == key,
                        onClick = { viewModel.selectFilter(key) },
                        label = { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag(UiTestTags.reportsFilter(key))
                    )
                }
            }
        }

        // Scan Logs List or Empty State
        if (state.filteredLogs.isEmpty()) {
            item(key = "reports_empty") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                        .testTag(UiTestTags.REPORTS_EMPTY_STATE)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("No Audit Findings in View", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Log anomalies from Optical Scanner, Magnetometer, Sonar, Wireless RF, or tap Add Log to document a physical inspection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(state.filteredLogs, key = { it.id }) { log ->
                ScanLogCard(
                    log = log,
                    onToggleResolve = { viewModel.toggleResolveLog(log) },
                    onEdit = { viewModel.openEditDialog(log) },
                    onDelete = { viewModel.requestDeleteLog(log) }
                )
            }
        }

        // Neutral Safety & TSCM Resource Locator (NO hardcoded default city!)
        item(key = "safety_locator_card") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Local Safety & TSCM Assistance Locator", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = state.locatorQuery,
                        onValueChange = viewModel::onLocatorQueryChanged,
                        label = { Text("Enter city, neighborhood, or address") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.REPORTS_LOCATOR_INPUT)
                    )
                    Button(
                        onClick = viewModel::searchSafetyLocator,
                        enabled = !state.isSearchingLocator,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.REPORTS_LOCATOR_SEARCH_BTN)
                    ) {
                        Text(
                            text = if (state.isSearchingLocator) "Searching..." else "Find Local Safety Resources",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    state.locatorError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    state.locatorResult?.let { res ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(UiTestTags.REPORTS_LOCATOR_RESULT)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = res.answerText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                res.sources.take(5).forEach { src ->
                                    Text(
                                        text = "• ${src.title}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (res.hasMapsAttribution || res.sources.any { it.isMapsPlace }) {
                                    Text(
                                        text = "Powered by Google Maps",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.testTag("reports_maps_attribution")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Manual / Edit Log Dialog
    if (state.showEditorDialog) {
        ScanLogEditorDialog(
            initialLog = state.editingLog,
            defaultRoom = state.defaultRoomName,
            onSave = viewModel::saveLogFromEditor,
            onDismiss = viewModel::dismissEditorDialog
        )
    }

    // Destructive Delete Confirmation Dialog
    state.pendingDeleteLog?.let { pending ->
        CameraScoutConfirmDialog(
            title = "Delete Audit Finding?",
            message = "Permanently remove \"${pending.title}\" from your audit report?",
            confirmLabel = "Delete",
            cancelLabel = "Keep",
            isDestructive = true,
            onConfirm = viewModel::confirmDeleteLog,
            onCancel = viewModel::cancelDeleteLog
        )
    }

    // Explicit AES-256 PDF Export Dialog
    if (state.showPdfDialog) {
        PdfExportDialog(
            defaultFacility = state.defaultRoomName,
            exportState = state.pdfExportState,
            onConfirmExport = viewModel::exportPdf,
            onShare = { intent ->
                runCatching {
                    context.startActivity(Intent.createChooser(intent, "Share Audit PDF Report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
            onDismiss = viewModel::dismissPdfDialog
        )
    }
}

@Composable
private fun ScanLogCard(
    log: ScanLog,
    onToggleResolve: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val semantic = LocalCameraScoutColors.current
    val threatColor = semantic.colorForThreat(log.threatLevel)
    val evidenceThumb = remember(log.evidenceImagePath) {
        decodeEvidenceThumbnail(log.evidenceImagePath)
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, threatColor.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .testTag(UiTestTags.reportsLogCard(log.id))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ColorCodedDetectionBadge(detectionType = log.detectionType, threatLevel = log.threatLevel)
            if (evidenceThumb != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = log.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${log.roomLocation} • Status: ${log.statusEnum.displayLabel}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Image(
                        bitmap = evidenceThumb,
                        contentDescription = "Captured evidence snapshot for ${log.title}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, threatColor.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    )
                }
            } else {
                Text(
                    text = log.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${log.roomLocation} • Status: ${log.statusEnum.displayLabel}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Display ONLY genuinely measured nullable telemetry (zero fabricated -50 dBm or 0.0 uT)
            val measuredParts = buildList {
                log.resolvedPeakMagnitudeUt?.let { add("Peak: ${it.formatUs(1)} µT") }
                log.resolvedSignalStrengthDbm?.let { add("RSSI: $it dBm") }
                log.resolvedMacOrBssid?.let { add("MAC: $it") }
            }
            if (measuredParts.isNotEmpty()) {
                Text(
                    text = measuredParts.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (log.sensorSummary.isNotBlank()) {
                Text(
                    text = log.sensorSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (log.notes.isNotBlank()) {
                Text(
                    text = log.notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onToggleResolve,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.reportsLogResolve(log.id))
                ) {
                    Text(
                        text = if (log.statusEnum == ScanLogStatus.RESOLVED) "Reopen" else "Resolve",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                OutlinedButton(
                    onClick = onEdit,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.reportsLogEdit(log.id))
                ) {
                    Text("Edit", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.reportsLogDelete(log.id))
                ) {
                    Text(
                        "Delete",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScanLogEditorDialog(
    initialLog: ScanLog?,
    defaultRoom: String,
    onSave: (String, String, DetectionType, ThreatLevel, ScanLogStatus, String) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember(initialLog) { mutableStateOf(initialLog?.title.orEmpty()) }
    var room by remember(initialLog) { mutableStateOf(initialLog?.roomLocation ?: defaultRoom) }
    var notes by remember(initialLog) { mutableStateOf(initialLog?.notes.orEmpty()) }
    var detType by remember(initialLog) { mutableStateOf(initialLog?.detectionTypeEnum ?: DetectionType.MANUAL_INSPECTION) }
    var threat by remember(initialLog) { mutableStateOf(initialLog?.threatLevelEnum ?: ThreatLevel.MEDIUM) }
    var status by remember(initialLog) { mutableStateOf(initialLog?.statusEnum ?: ScanLogStatus.ACTIVE) }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
                .testTag(UiTestTags.REPORTS_EDITOR_DIALOG)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (initialLog == null) "Add Manual Audit Log" else "Edit Audit Log",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Finding Title") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.REPORTS_EDITOR_TITLE_INPUT)
                    )
                    OutlinedTextField(
                        value = room,
                        onValueChange = { room = it },
                        label = { Text("Room / Location") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.REPORTS_EDITOR_ROOM_INPUT)
                    )

                    Text("Detection Modality", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        DetectionType.entries.forEach { t ->
                            FilterChip(
                                selected = detType == t,
                                onClick = { detType = t },
                                label = { Text(t.displayLabel, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag(UiTestTags.reportsEditorType(t.name))
                            )
                        }
                    }

                    Text("Threat Level", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ThreatLevel.entries.forEach { lvl ->
                            FilterChip(
                                selected = threat == lvl,
                                onClick = { threat = lvl },
                                label = { Text(lvl.displayLabel, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag(UiTestTags.reportsEditorThreat(lvl.name))
                            )
                        }
                    }

                    Text("Status", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ScanLogStatus.entries.forEach { st ->
                            FilterChip(
                                selected = status == st,
                                onClick = { status = st },
                                label = { Text(st.displayLabel, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag(UiTestTags.reportsEditorStatus(st.name))
                            )
                        }
                    }

                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("Inspector Notes") },
                        minLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.REPORTS_EDITOR_NOTES_INPUT)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.REPORTS_EDITOR_CANCEL_BTN)
                    ) {
                        Text("Cancel", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = { onSave(title, room, detType, threat, status, notes) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.REPORTS_EDITOR_SAVE_BTN)
                    ) {
                        Text("Save", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfExportDialog(
    defaultFacility: String,
    exportState: PdfExportUiState,
    onConfirmExport: (String, String, Boolean) -> Unit,
    onShare: (Intent) -> Unit,
    onDismiss: () -> Unit
) {
    var facility by remember { mutableStateOf(defaultFacility) }
    var passphrase by remember { mutableStateOf("") }
    var unencryptedExplicit by remember { mutableStateOf(false) }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
                .testTag(UiTestTags.PDF_EXPORT_DIALOG)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Export Forensic Audit PDF",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (exportState) {
                        PdfExportUiState.Idle -> {
                            OutlinedTextField(
                                value = facility,
                                onValueChange = { facility = it },
                                label = { Text("Facility / Room Name") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(UiTestTags.PDF_FACILITY_INPUT)
                            )
                            OutlinedTextField(
                                value = passphrase,
                                onValueChange = { passphrase = it },
                                label = { Text("AES-256 Passphrase (Required unless unencrypted)") },
                                enabled = !unencryptedExplicit,
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(UiTestTags.PDF_PASSPHRASE_INPUT)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Explicitly export unencrypted PDF",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = unencryptedExplicit,
                                    onCheckedChange = { unencryptedExplicit = it },
                                    modifier = Modifier.testTag(UiTestTags.PDF_UNENCRYPTED_SWITCH)
                                )
                            }
                        }

                        PdfExportUiState.Exporting -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp)
                                    .testTag(UiTestTags.PDF_EXPORT_LOADING),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                Text("Generating forensic audit dossier...", style = MaterialTheme.typography.bodyMedium)
                            }
                        }

                        is PdfExportUiState.Ready -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(UiTestTags.PDF_EXPORT_READY),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = if (exportState.report.isEncrypted) {
                                        "AES-256 Encrypted PDF Ready"
                                    } else {
                                        "Unencrypted Audit PDF Ready"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Cipher: ${exportState.report.cipherSpec} • Findings: ${exportState.report.logCount}",
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Text(
                                    text = "SHA-256: ${exportState.report.sha256Fingerprint.take(24)}…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        is PdfExportUiState.Error -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(UiTestTags.PDF_EXPORT_ERROR),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = exportState.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                OutlinedTextField(
                                    value = passphrase,
                                    onValueChange = { passphrase = it },
                                    label = { Text("AES-256 Passphrase") },
                                    enabled = !unencryptedExplicit,
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag(UiTestTags.PDF_PASSPHRASE_INPUT)
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(
                                if (exportState is PdfExportUiState.Idle) UiTestTags.PDF_CANCEL_BTN
                                else UiTestTags.PDF_DISMISS_BTN
                            )
                    ) {
                        Text(
                            text = if (exportState is PdfExportUiState.Idle) "Cancel" else "Close",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    when (exportState) {
                        PdfExportUiState.Idle -> {
                            Button(
                                onClick = { onConfirmExport(facility, passphrase, unencryptedExplicit) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { role = Role.Button }
                                    .testTag(UiTestTags.PDF_CONFIRM_BTN)
                            ) {
                                Text("Generate PDF", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        is PdfExportUiState.Ready -> {
                            Button(
                                onClick = { onShare(exportState.shareIntent) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { role = Role.Button }
                                    .testTag(UiTestTags.PDF_SHARE_BTN)
                            ) {
                                Text("Share PDF", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        is PdfExportUiState.Error -> {
                            Button(
                                onClick = { onConfirmExport(facility, passphrase, unencryptedExplicit) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { role = Role.Button }
                                    .testTag(UiTestTags.PDF_RETRY_BTN)
                            ) {
                                Text("Retry", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        PdfExportUiState.Exporting -> {}
                    }
                }
            }
        }
    }
}

private const val MAX_EVIDENCE_THUMB_EDGE_PX: Int = 256
private const val MAX_EVIDENCE_THUMB_FILE_BYTES: Long = 2_000_000L

private fun decodeEvidenceThumbnail(
    path: String?,
    maxEdgePx: Int = MAX_EVIDENCE_THUMB_EDGE_PX
): ImageBitmap? {
    val trimmed = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching {
        val file = File(trimmed)
        if (!file.isFile || !file.canRead() || file.length() !in 1L..MAX_EVIDENCE_THUMB_FILE_BYTES) {
            return@runCatching null
        }
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val outW = boundsOpts.outWidth
        val outH = boundsOpts.outHeight
        if (outW <= 0 || outH <= 0) {
            return@runCatching null
        }
        var sampleSize = 1
        while (sampleSize < 1024 && ((outW / sampleSize) > maxEdgePx || (outH / sampleSize) > maxEdgePx)) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            ?.takeIf { it.width > 0 && it.height > 0 }
            ?: return@runCatching null
        decoded.asImageBitmap()
    }.getOrNull()
}
