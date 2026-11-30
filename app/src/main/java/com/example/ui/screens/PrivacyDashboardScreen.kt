package com.example.ui.screens

import com.example.util.formatUs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddAlert
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.ScanLog
import com.example.ui.theme.ColorCodedDetectionBadge
import com.example.ui.theme.DetectionColorCoding
import com.example.ui.viewmodel.GroundedLookupUiState
import com.example.ui.viewmodel.LogsUiState
import com.example.ui.viewmodel.PdfExportUiState
import com.example.util.EncryptedPdfAuditExporter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrivacyDashboardScreen(
    logsState: LogsUiState,
    pdfExportState: PdfExportUiState,
    mapsGroundingState: GroundedLookupUiState,
    userEmail: String,
    defaultRoomName: String,
    onAddManualAuditLog: (
        title: String,
        detectionType: String,
        threatLevel: String,
        roomLocation: String,
        sensorSummary: String,
        notes: String
    ) -> Unit,
    onUpdateLog: (logId: String, status: String, threatLevel: String, roomLocation: String, notes: String) -> Unit,
    onDeleteLog: (logId: String) -> Unit,
    onExportEncryptedPdf: (passphrase: String, facilityName: String) -> Unit,
    onResetPdfExportState: () -> Unit,
    onRunGoogleMapsLookup: (String) -> Unit,
    onClearMapsGrounding: () -> Unit
) {
    val context = LocalContext.current

    var selectedFilter by remember { mutableStateOf("ALL") }
    var showExportDialog by remember { mutableStateOf(false) }
    var showManualLogDialog by remember { mutableStateOf(false) }
    var editingLog by remember { mutableStateOf<ScanLog?>(null) }
    var mapsQueryText by remember { mutableStateOf("Police department or 24-hour safe hotel in San Francisco") }

    val allLogs = (logsState as? LogsUiState.Success)?.logs.orEmpty()
    val filteredLogs = remember(allLogs, selectedFilter) {
        if (selectedFilter == "ALL") allLogs
        else allLogs.filter { it.detectionType == selectedFilter || it.status == selectedFilter }
    }

    val activeHighCount = allLogs.count { it.status == "ACTIVE" && (it.threatLevel == "HIGH" || it.threatLevel == "CRITICAL") }
    val activeMedCount = allLogs.count { it.status == "ACTIVE" && it.threatLevel == "MEDIUM" }
    val privacyScore = (100 - (activeHighCount * 22) - (activeMedCount * 10)).coerceIn(12, 100)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "PRIVACY & THREAT AUDIT DASHBOARD",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Cloud Detection Dossier",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }

                Button(
                    onClick = { showExportDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("open_pdf_export_dialog_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.PictureAsPdf,
                        contentDescription = "Export Encrypted PDF",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export PDF", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // Privacy Posture Score & Summary Card
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = when {
                            privacyScore >= 85 -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
                            privacyScore >= 60 -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)
                            else -> MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                        },
                        shape = RoundedCornerShape(18.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "ENVIRONMENT PRIVACY INDEX",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "$privacyScore / 100",
                                style = MaterialTheme.typography.displayLarge,
                                color = when {
                                    privacyScore >= 85 -> MaterialTheme.colorScheme.secondary
                                    privacyScore >= 60 -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.error
                                }
                            )
                            Text(
                                text = when {
                                    activeHighCount > 0 -> "$activeHighCount high-priority detections require physical verification"
                                    activeMedCount > 0 -> "$activeMedCount moderate anomalies under review"
                                    else -> "Zero active high-risk surveillance threats detected"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        privacyScore >= 85 -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
                                        privacyScore >= 60 -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
                                        else -> MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (privacyScore >= 85) Icons.Default.Shield else Icons.Default.WarningAmber,
                                contentDescription = "Privacy Status",
                                tint = when {
                                    privacyScore >= 85 -> MaterialTheme.colorScheme.secondary
                                    privacyScore >= 60 -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.error
                                },
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            DashboardMetricChip(
                                label = "Optical / IR",
                                count = allLogs.count { it.detectionType == "OPTICAL_IR" || it.detectionType == "LENS_REFLECTION" },
                                accentColor = DetectionColorCoding.ModalityOpticalIrPink
                            )
                        }
                        item {
                            DashboardMetricChip(
                                label = "AI Vision",
                                count = allLogs.count { it.detectionType == "AI_OBJECT" },
                                accentColor = DetectionColorCoding.ModalityAiVisionViolet
                            )
                        }
                        item {
                            DashboardMetricChip(
                                label = "Mag / Bugs",
                                count = allLogs.count { it.detectionType == "MAGNETIC_RF" },
                                accentColor = DetectionColorCoding.ModalityMagneticGold
                            )
                        }
                        item {
                            DashboardMetricChip(
                                label = "Prox / Sonar",
                                count = allLogs.count { it.detectionType == "PROXIMITY_SONAR" },
                                accentColor = DetectionColorCoding.ModalityProximitySonarBlue
                            )
                        }
                        item {
                            DashboardMetricChip(
                                label = "Wi-Fi / BLE",
                                count = allLogs.count { it.detectionType == "NETWORK_SIGNAL" },
                                accentColor = DetectionColorCoding.ModalityNetworkMint
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { showManualLogDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_manual_audit_log_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AddAlert,
                            contentDescription = "Add Manual Audit Entry",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Record Physical Inspection Finding")
                    }
                }
            }
        }

        // Google Maps Grounded Safety & Counter-Surveillance Support Locator Card
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(18.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Place,
                            contentDescription = "Google Maps Safety Locator",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "VERIFIED SAFETY & TSCM LOCATOR",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "If a hidden camera or bug is discovered, locate nearby police precincts, security specialists, or safe lodging grounded with Google Maps.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = mapsQueryText,
                        onValueChange = { mapsQueryText = it },
                        label = { Text("City, Neighborhood, or Safety Need") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("google_maps_safety_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onRunGoogleMapsLookup(mapsQueryText) },
                        enabled = mapsGroundingState !is GroundedLookupUiState.Loading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("google_maps_safety_button")
                    ) {
                        if (mapsGroundingState is GroundedLookupUiState.Loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Querying Google Maps...")
                        } else {
                            Icon(Icons.Default.Place, contentDescription = "Locate on Google Maps", modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Find Verified Locations on Google Maps")
                        }
                    }

                    AnimatedVisibility(visible = mapsGroundingState !is GroundedLookupUiState.Idle) {
                        Column(modifier = Modifier.padding(top = 12.dp)) {
                            when (mapsGroundingState) {
                                is GroundedLookupUiState.Error -> {
                                    Text(
                                        text = mapsGroundingState.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                is GroundedLookupUiState.Success -> {
                                    val intel = mapsGroundingState.result
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        // Compliant Google Maps text attribution (exact casing, Sans-Serif 13sp, normal weight, white/gray contrast)
                                        Text(
                                            text = "Google Maps",
                                            style = TextStyle(
                                                fontFamily = FontFamily.SansSerif,
                                                fontStyle = FontStyle.Normal,
                                                fontWeight = FontWeight.Normal,
                                                fontSize = 13.sp,
                                                color = Color.White
                                            )
                                        )
                                        IconButton(onClick = onClearMapsGrounding, modifier = Modifier.size(26.dp)) {
                                            Icon(Icons.Default.Close, contentDescription = "Dismiss Maps Result")
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = intel.answerText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )

                                    if (intel.sources.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Text(
                                            text = "Sources from Google Maps:",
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
        }

        // Encrypted PDF Export Ready Banner (when generated)
        if (pdfExportState is PdfExportUiState.Ready) {
            item {
                val report = pdfExportState.report
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.EnhancedEncryption,
                                contentDescription = "AES-256 Encrypted PDF Ready",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "AES-256-GCM ENCRYPTED AUDIT PDF SEALED",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Cipher: ${report.cipherSpec}\nSHA-256 Seal: ${report.sha256Fingerprint.take(36)}...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    EncryptedPdfAuditExporter.shareAuditReportPdf(context, report)
                                },
                                modifier = Modifier.testTag("share_encrypted_pdf_button")
                            ) {
                                Icon(Icons.Default.Share, contentDescription = "Share PDF", modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share / Save PDF")
                            }
                            TextButton(onClick = onResetPdfExportState) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
        }

        // Filter Chips
        item {
            val filters = listOf(
                "ALL" to "All Detections (${allLogs.size})",
                "ACTIVE" to "Active Threats",
                "RESOLVED" to "Resolved",
                "OPTICAL_IR" to "Infrared",
                "LENS_REFLECTION" to "Lens Glint",
                "AI_OBJECT" to "AI Vision",
                "MAGNETIC_RF" to "Magnetic/RF",
                "PROXIMITY_SONAR" to "Proximity/Sonar",
                "NETWORK_SIGNAL" to "Wi-Fi/BLE"
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filters) { (key, label) ->
                    FilterChip(
                        selected = selectedFilter == key,
                        onClick = { selectedFilter = key },
                        label = { Text(label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }
        }

        // Cloud Log List Content
        when (logsState) {
            is LogsUiState.Loading -> {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }
            is LogsUiState.Error -> {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.15f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = logsState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
            is LogsUiState.Success -> {
                if (filteredLogs.isEmpty()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "No detections",
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(44.dp)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "No Detections Logged in This Filter",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Use the Optical Scanner, AI Object Scan, or Multi-Sensor Radar to record findings into your cloud audit log.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(filteredLogs, key = { it.id }) { log ->
                        ScanLogAuditCard(
                            log = log,
                            onEdit = { editingLog = log },
                            onQuickResolve = {
                                val nextStatus = if (log.status == "ACTIVE") "RESOLVED" else "ACTIVE"
                                onUpdateLog(log.id, nextStatus, log.threatLevel, log.roomLocation, log.notes)
                            },
                            onDelete = { onDeleteLog(log.id) }
                        )
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    // Encrypted PDF Export Dialog
    if (showExportDialog) {
        var passphrase by remember { mutableStateOf("") }
        var facilityName by remember { mutableStateOf(defaultRoomName) }

        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = {
                Text("Export Encrypted Audit PDF", style = MaterialTheme.typography.titleLarge)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Generates an A4 safety & counter-surveillance audit PDF along with an AES-256-GCM cryptographically sealed envelope derived from your passphrase.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = facilityName,
                        onValueChange = { facilityName = it },
                        label = { Text("Facility / Room Inspected") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pdf_facility_input")
                    )
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text("Audit Encryption Passphrase") },
                        placeholder = { Text("Enter passphrase for PBKDF2-SHA256 seal") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pdf_passphrase_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showExportDialog = false
                        onExportEncryptedPdf(
                            passphrase.ifBlank { "CAMERASCOUT-SECURE-2026" },
                            facilityName.ifBlank { defaultRoomName }
                        )
                    },
                    modifier = Modifier.testTag("confirm_export_pdf_button")
                ) {
                    Text("Generate & Seal PDF")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Manual Finding Entry Dialog
    if (showManualLogDialog) {
        var title by remember { mutableStateOf("") }
        var room by remember { mutableStateOf(defaultRoomName) }
        var threat by remember { mutableStateOf("HIGH") }
        var type by remember { mutableStateOf("OPTICAL_IR") }
        var notes by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showManualLogDialog = false },
            title = { Text("Record Inspection Finding", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Finding / Device Title") },
                        placeholder = { Text("e.g., Suspicious Mirror Glint / Vent Wire") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_log_title_input")
                    )
                    OutlinedTextField(
                        value = room,
                        onValueChange = { room = it },
                        label = { Text("Room / Fixture Location") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("LOW", "MEDIUM", "HIGH", "CRITICAL").forEach { lvl ->
                            FilterChip(
                                selected = threat == lvl,
                                onClick = { threat = lvl },
                                label = { Text(lvl, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("Audit Notes & Evidence") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showManualLogDialog = false
                        onAddManualAuditLog(
                            title.ifBlank { "Manual Counter-Surveillance Finding" },
                            type,
                            threat,
                            room.ifBlank { defaultRoomName },
                            "Physical & Optical Audit Entry",
                            notes
                        )
                    },
                    modifier = Modifier.testTag("save_manual_log_button")
                ) {
                    Text("Save to Cloud")
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualLogDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Edit Log Status / Notes Dialog
    editingLog?.let { target ->
        var status by remember(target) { mutableStateOf(target.status) }
        var threat by remember(target) { mutableStateOf(target.threatLevel) }
        var room by remember(target) { mutableStateOf(target.roomLocation) }
        var notes by remember(target) { mutableStateOf(target.notes) }

        AlertDialog(
            onDismissRequest = { editingLog = null },
            title = { Text("Update Detection Dossier", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(target.title, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ACTIVE", "RESOLVED", "FALSE_POSITIVE").forEach { st ->
                            FilterChip(
                                selected = status == st,
                                onClick = { status = st },
                                label = { Text(st, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = room,
                        onValueChange = { room = it },
                        label = { Text("Room / Location") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("Resolution & Audit Notes") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateLog(target.id, status, threat, room, notes)
                        editingLog = null
                    }
                ) {
                    Text("Update Cloud Log")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingLog = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DashboardMetricChip(
    label: String,
    count: Int,
    accentColor: Color = MaterialTheme.colorScheme.primary
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(accentColor.copy(alpha = 0.12f))
            .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.titleLarge,
            color = accentColor,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = accentColor,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ScanLogAuditCard(
    log: ScanLog,
    onEdit: () -> Unit,
    onQuickResolve: () -> Unit,
    onDelete: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US) }
    val timeStr = log.createdAt?.toDate()?.let { dateFormat.format(it) } ?: dateFormat.format(Date())
    val threatColor = DetectionColorCoding.colorForThreatLevel(log.threatLevel)
    val modalityColor = DetectionColorCoding.colorForDetectionType(log.detectionType)

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = threatColor.copy(alpha = 0.65f),
                shape = RoundedCornerShape(16.dp)
            )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = log.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = threatColor,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = log.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (log.status == "RESOLVED") {
                        DetectionColorCoding.ThresholdSafeEmerald
                    } else {
                        threatColor
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            ColorCodedDetectionBadge(
                detectionType = log.detectionType,
                threatLevel = log.threatLevel
            )

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "${log.roomLocation}  •  Peak Flux: ${log.peakMagnitudeUt.formatUs(1)} µT  •  $timeStr",
                style = MaterialTheme.typography.labelSmall,
                color = modalityColor,
                fontWeight = FontWeight.Medium
            )

            if (log.sensorSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = log.sensorSummary,
                    style = MaterialTheme.typography.labelMedium,
                    color = modalityColor
                )
            }

            if (log.aiAnalysis.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = log.aiAnalysis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (log.notes.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Notes: ${log.notes}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onQuickResolve) {
                    Text(
                        text = if (log.status == "ACTIVE") "Mark Resolved" else "Reopen",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = Icons.Default.EditNote,
                        contentDescription = "Edit Log Notes",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Delete Log",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
