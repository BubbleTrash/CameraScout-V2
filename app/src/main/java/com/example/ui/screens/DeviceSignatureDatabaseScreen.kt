package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.repository.SignatureCloudSyncState
import com.example.ui.theme.DetectionColorCoding
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceSignatureDatabaseScreen(
    allSignatures: List<DeviceSignatureEntity>,
    isDbMatchingEnabled: Boolean,
    cloudSyncState: SignatureCloudSyncState = SignatureCloudSyncState.LocalOnly,
    onRetryCloudSync: () -> Unit = {},
    onToggleDbMatchingEnabled: (Boolean) -> Unit,
    onToggleSignatureActive: (String, Boolean) -> Unit,
    onSetCategoryActive: (String, Boolean) -> Unit = { _, _ -> },
    onAddCustomSignature: (DeviceSignatureEntity) -> Unit,
    onDeleteCustomSignature: (String) -> Unit,
    onScanForSignature: (DeviceSignatureEntity) -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf(DeviceSignatureCategory.ALL) }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingSignature by remember { mutableStateOf<DeviceSignatureEntity?>(null) }

    val activeCount = remember(allSignatures) { allSignatures.count { it.isActiveInDetector } }
    val cameraCount = remember(allSignatures) {
        allSignatures.count { it.category == "SECURITY_CAMERA" || it.category == "HIDDEN_CAMERA" }
    }
    val bugCount = remember(allSignatures) { allSignatures.count { it.category == "LISTENING_DEVICE" || it.category == "TRACKER_RF_BUG" } }

    val filteredSignatures = remember(allSignatures, searchQuery, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        allSignatures.filter { sig ->
            val catMatch = selectedCategory == DeviceSignatureCategory.ALL || sig.category == selectedCategory.code
            val textMatch = q.isEmpty() ||
                sig.name.lowercase().contains(q) ||
                sig.cameraAppearance.lowercase().contains(q) ||
                sig.commonConcealmentHosts.lowercase().contains(q) ||
                sig.wirelessSignatureHint.lowercase().contains(q) ||
                sig.category.lowercase().contains(q)
            catMatch && textMatch
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
            .testTag("device_signature_database_screen"),
        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header + Add Custom Signature button
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Visual Signature Database",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "How hidden cameras, listening bugs & electronics look to your camera",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { showAddDialog = true },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("add_custom_signature_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add Custom Device", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add", maxLines = 1, softWrap = false)
                }
            }
        }

        // Live Detection Integration Summary Banner
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = if (isDbMatchingEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(16.dp)
                    )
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Active in Live Camera & AI Detection",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isDbMatchingEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "$activeCount of ${allSignatures.size} profiles active • $cameraCount Cameras • $bugCount Listening/RF Bugs",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isDbMatchingEnabled,
                            onCheckedChange = onToggleDbMatchingEnabled,
                            modifier = Modifier.testTag("toggle_db_matching_master_switch")
                        )
                    }
                    Text(
                        text = "Every active profile feeds both our 30 FPS on-device shape/glint/IR/EM matcher and Gemini AI Vision prompts so your phone camera directly recognizes covert lenses, microphone ports, and electronic housings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SignatureCloudSyncPill(
                        syncState = cloudSyncState,
                        onRetryClick = onRetryCloudSync
                    )
                }
            }
        }

        // Search Bar
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search smoke detector, audio bug, pinhole, router...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search Signatures") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("device_db_search_input")
            )
        }

        // Category Filter Chips
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(DeviceSignatureCategory.entries) { cat ->
                    val count = if (cat == DeviceSignatureCategory.ALL) allSignatures.size
                    else allSignatures.count { it.category == cat.code }
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = {
                            Text(
                                text = "${cat.label} ($count)",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.testTag("db_category_chip_${cat.code.lowercase()}")
                    )
                }
            }
        }

        // One-Tap Category Bulk Control (Enable All / Mute Category)
        if (selectedCategory != DeviceSignatureCategory.ALL) {
            item {
                val categoryItems = remember(allSignatures, selectedCategory) {
                    allSignatures.filter { it.category == selectedCategory.code }
                }
                val activeInCategory = categoryItems.count { it.isActiveInDetector }
                val allActiveInCategory = categoryItems.isNotEmpty() && activeInCategory == categoryItems.size

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedCategory.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "$activeInCategory of ${categoryItems.size} active in live scanner",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { onSetCategoryActive(selectedCategory.code, !allActiveInCategory) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("bulk_toggle_category_${selectedCategory.code.lowercase()}")
                        ) {
                            Text(
                                text = if (allActiveInCategory) "Mute Category" else "Enable All",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        // Device Signature Profile Cards
        items(filteredSignatures, key = { it.id }) { signature ->
            val isExpanded = expandedId == signature.id
            DeviceSignatureCard(
                signature = signature,
                isExpanded = isExpanded,
                onToggleExpand = { expandedId = if (isExpanded) null else signature.id },
                onToggleActive = { active -> onToggleSignatureActive(signature.id, active) },
                onScanForThis = { onScanForSignature(signature) },
                onEditCustom = if (signature.isCustomUserEntry) {
                    { editingSignature = signature }
                } else null,
                onDeleteCustom = if (signature.isCustomUserEntry) {
                    { onDeleteCustomSignature(signature.id) }
                } else null
            )
        }

        if (filteredSignatures.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No matching device signatures found. Tap '+ Add' to create a custom camera profile.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showAddDialog || editingSignature != null) {
        AddCustomDeviceSignatureDialog(
            existing = editingSignature,
            onDismiss = {
                showAddDialog = false
                editingSignature = null
            },
            onSave = { customEntity ->
                onAddCustomSignature(customEntity)
                showAddDialog = false
                editingSignature = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceSignatureCard(
    signature: DeviceSignatureEntity,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleActive: (Boolean) -> Unit,
    onScanForThis: () -> Unit,
    onEditCustom: (() -> Unit)? = null,
    onDeleteCustom: (() -> Unit)?
) {
    val threatColor = DetectionColorCoding.colorForThreatLevel(signature.threatLevel)
    val categoryIcon: ImageVector = when (signature.category) {
        "SECURITY_CAMERA", "HIDDEN_CAMERA" -> Icons.Default.Videocam
        "LISTENING_DEVICE" -> Icons.Default.Hearing
        "TRACKER_RF_BUG" -> Icons.Default.Radar
        "NETWORK_INFRASTRUCTURE" -> Icons.Default.Router
        "SMART_HOME_SENSOR" -> Icons.Default.Sensors
        else -> Icons.Default.Memory
    }
    val categoryLabel = DeviceSignatureCategory.fromCode(signature.category).label

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (signature.isActiveInDetector) threatColor.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                shape = RoundedCornerShape(16.dp)
            )
            .clickable { onToggleExpand() }
            .testTag("device_signature_card_${signature.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(threatColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = categoryIcon,
                        contentDescription = categoryLabel,
                        tint = threatColor,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = signature.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(threatColor)
                        )
                        Text(
                            text = "$categoryLabel • ${signature.threatLevel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = threatColor,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (isExpanded) "Collapse Details" else "Expand Details",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Always show quick visual camera look preview
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = "Phone Camera Appearance",
                        tint = DetectionColorCoding.ModalityLensGlintCyan,
                        modifier = Modifier
                            .size(16.dp)
                            .padding(top = 2.dp)
                    )
                    Text(
                        text = signature.cameraAppearance,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = if (isExpanded) 10 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Signature Cue Chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (signature.hasDarkApertureCore) {
                    CueBadge("Dark Pinhole / Port", DetectionColorCoding.ModalityAiVisionViolet)
                }
                if (signature.emitsNearIr) {
                    CueBadge("850/940nm IR", DetectionColorCoding.ModalityOpticalIrPink)
                }
                if (signature.hasRetroReflectiveGlint) {
                    CueBadge("Lens Glint", DetectionColorCoding.ModalityLensGlintCyan)
                }
                if (signature.acRippleExpected) {
                    CueBadge("AC EM Ripple", DetectionColorCoding.ModalityMagneticGold)
                }
                CueBadge(
                    "${signature.expectedMagneticMinUt.toInt()}–${signature.expectedMagneticMaxUt.toInt()} µT",
                    MaterialTheme.colorScheme.secondary
                )
            }

            // Expanded Forensic Details & Controls
            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DetailRow(
                        icon = Icons.Default.Flare,
                        label = "Under Flashlight Glint Strobe:",
                        body = signature.glintCameraLook,
                        tint = DetectionColorCoding.ModalityLensGlintCyan
                    )
                    DetailRow(
                        icon = Icons.Default.Sensors,
                        label = "Under Near-IR Camera View:",
                        body = signature.irCameraLook,
                        tint = DetectionColorCoding.ModalityOpticalIrPink
                    )
                    DetailRow(
                        icon = Icons.Default.Router,
                        label = "Wireless & RF Signature:",
                        body = signature.wirelessSignatureHint,
                        tint = DetectionColorCoding.ModalityMagneticGold
                    )
                    DetailRow(
                        icon = Icons.Default.CenterFocusStrong,
                        label = "Common Concealment Locations:",
                        body = signature.commonConcealmentHosts,
                        tint = DetectionColorCoding.ModalityAiVisionViolet
                    )
                    DetailRow(
                        icon = Icons.Default.CheckCircle,
                        label = "Field Verification Checklist:",
                        body = signature.inspectionChecklist,
                        tint = DetectionColorCoding.ThresholdSafeEmerald
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = signature.isActiveInDetector,
                                onCheckedChange = onToggleActive,
                                modifier = Modifier.testTag("toggle_signature_active_${signature.id}")
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (signature.isActiveInDetector) "Active in Detector" else "Disabled",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (onEditCustom != null) {
                                IconButton(
                                    onClick = onEditCustom,
                                    modifier = Modifier.testTag("edit_custom_sig_${signature.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Edit Custom Signature",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (onDeleteCustom != null) {
                                IconButton(
                                    onClick = onDeleteCustom,
                                    modifier = Modifier.testTag("delete_custom_sig_${signature.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete Custom Signature",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = onScanForThis,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("scan_for_sig_${signature.id}")
                            ) {
                                Text("Scan For This", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CueBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun DetailRow(
    icon: ImageVector,
    label: String,
    body: String,
    tint: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier
                .size(16.dp)
                .padding(top = 2.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddCustomDeviceSignatureDialog(
    existing: DeviceSignatureEntity? = null,
    onDismiss: () -> Unit,
    onSave: (DeviceSignatureEntity) -> Unit
) {
    var name by remember(existing?.id) { mutableStateOf(existing?.name ?: "") }
    var category by remember(existing?.id) { mutableStateOf(existing?.category ?: "HIDDEN_CAMERA") }
    var threatLevel by remember(existing?.id) { mutableStateOf(existing?.threatLevel ?: "HIGH") }
    var cameraAppearance by remember(existing?.id) { mutableStateOf(existing?.cameraAppearance ?: "") }
    val irLook = existing?.irCameraLook ?: "May emit faint 850nm/940nm violet dot in low light"
    val glintLook = existing?.glintCameraLook ?: "Sharp pinpoint specular reflection under strobe sweep"
    var wirelessHint by remember(existing?.id) {
        mutableStateOf(existing?.wirelessSignatureHint ?: "Custom RF / Wi-Fi / BLE / Cellular electronic profile")
    }
    var concealmentHosts by remember(existing?.id) {
        mutableStateOf(existing?.commonConcealmentHosts ?: "Shelf, wall outlet, ceiling fixture")
    }
    val checklist = existing?.inspectionChecklist
        ?: "Zoom in 3.5x–5x, sweep with flashlight strobe, and verify EM spike close-up."
    var emitsNearIr by remember(existing?.id) { mutableStateOf(existing?.emitsNearIr ?: true) }
    var hasGlint by remember(existing?.id) { mutableStateOf(existing?.hasRetroReflectiveGlint ?: true) }
    var hasDarkAperture by remember(existing?.id) { mutableStateOf(existing?.hasDarkApertureCore ?: true) }

    val categories = listOf(
        "SECURITY_CAMERA" to "Security Camera",
        "HIDDEN_CAMERA" to "Hidden Camera",
        "LISTENING_DEVICE" to "Listening Device",
        "TRACKER_RF_BUG" to "RF / Tracker",
        "CONSUMER_ELECTRONICS" to "Electronics"
    )
    val threatLevels = listOf("LOW", "MEDIUM", "HIGH", "CRITICAL")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (existing == null) "Add Custom Camera Signature" else "Edit Custom Signature")
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Device Name (e.g., Custom Lamp Bug)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("custom_sig_name_input")
                )
                Text(
                    text = "Device Category",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    categories.forEach { (code, label) ->
                        FilterChip(
                            selected = category == code,
                            onClick = { category = code },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Text(
                    text = "Threat Level",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    threatLevels.forEach { level ->
                        val levelColor = DetectionColorCoding.colorForThreatLevel(level)
                        FilterChip(
                            selected = threatLevel == level,
                            onClick = { threatLevel = level },
                            label = {
                                Text(
                                    text = level,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = levelColor.copy(alpha = 0.22f),
                                selectedLabelColor = levelColor
                            ),
                            modifier = Modifier.testTag("custom_sig_threat_${level.lowercase()}")
                        )
                    }
                }
                OutlinedTextField(
                    value = cameraAppearance,
                    onValueChange = { cameraAppearance = it },
                    label = { Text("What It Looks Like To Phone Camera") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = concealmentHosts,
                    onValueChange = { concealmentHosts = it },
                    label = { Text("Common Hiding Spots") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = wirelessHint,
                    onValueChange = { wirelessHint = it },
                    label = { Text("RF / Wi-Fi / BLE Keywords (for live RF boost)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Dark Pinhole / Lens Aperture", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = hasDarkAperture, onCheckedChange = { hasDarkAperture = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Emits Near-IR Glow", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = emitsNearIr, onCheckedChange = { emitsNearIr = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Has Specular Lens Glint", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = hasGlint, onCheckedChange = { hasGlint = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedName = name.trim()
                    if (trimmedName.isNotEmpty()) {
                        onSave(
                            DeviceSignatureEntity(
                                id = existing?.id ?: "custom_${UUID.randomUUID().toString().take(8)}",
                                name = trimmedName,
                                category = category,
                                threatLevel = threatLevel,
                                cameraAppearance = cameraAppearance.trim().ifBlank {
                                    "Custom electronic or covert surveillance profile added by inspector."
                                },
                                irCameraLook = irLook,
                                glintCameraLook = glintLook,
                                shapeGeometry = existing?.shapeGeometry
                                    ?: if (category == "HIDDEN_CAMERA") "CIRCULAR_APERTURE_DOME" else "COMPACT_RECT_BLOCK",
                                aspectRatioMin = existing?.aspectRatioMin ?: 0.6f,
                                aspectRatioMax = existing?.aspectRatioMax ?: 1.6f,
                                hasDarkApertureCore = hasDarkAperture,
                                emitsNearIr = emitsNearIr,
                                hasRetroReflectiveGlint = hasGlint,
                                expectedMagneticMinUt = existing?.expectedMagneticMinUt ?: 55f,
                                expectedMagneticMaxUt = existing?.expectedMagneticMaxUt ?: 160f,
                                acRippleExpected = existing?.acRippleExpected ?: true,
                                wirelessSignatureHint = wirelessHint.trim().ifBlank {
                                    "Custom RF / Wi-Fi / BLE / Cellular electronic profile"
                                },
                                commonConcealmentHosts = concealmentHosts.trim(),
                                inspectionChecklist = checklist.trim(),
                                isActiveInDetector = existing?.isActiveInDetector ?: true,
                                isCustomUserEntry = true
                            )
                        )
                    }
                },
                enabled = name.trim().isNotEmpty(),
                modifier = Modifier.testTag("save_custom_signature_button")
            ) {
                Text(if (existing == null) "Save Profile" else "Update Profile")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun SignatureCloudSyncPill(
    syncState: SignatureCloudSyncState,
    onRetryClick: () -> Unit
) {
    val isOffline = syncState is SignatureCloudSyncState.Offline
    val (icon, label, tint, containerColor) = when (syncState) {
        is SignatureCloudSyncState.Synced -> Quadruple(
            Icons.Default.CloudDone,
            if (syncState.syncedCustomCount > 0) {
                "Cloud Synced • ${syncState.syncedCustomCount} custom ${if (syncState.syncedCustomCount == 1) "profile" else "profiles"}"
            } else {
                "Cloud Sync Active • Multi-device ready"
            },
            MaterialTheme.colorScheme.secondary,
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        )
        is SignatureCloudSyncState.Syncing -> Quadruple(
            Icons.Default.CloudSync,
            "Syncing custom profiles with cloud...",
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        )
        is SignatureCloudSyncState.Offline -> Quadruple(
            Icons.Default.CloudOff,
            if (syncState.pendingCount > 0) {
                "Offline (${syncState.pendingCount} pending) • Tap to retry"
            } else {
                "Offline Cache • Tap to retry"
            },
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        )
        is SignatureCloudSyncState.LocalOnly -> Quadruple(
            Icons.Default.CloudOff,
            "On-Device Database Only",
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceVariant
        )
    }

    if (isOffline) {
        Surface(
            onClick = onRetryClick,
            shape = RoundedCornerShape(999.dp),
            color = containerColor,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("retry_signature_cloud_sync_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Retry Cloud Sync",
                    tint = tint,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = containerColor,
            modifier = Modifier.testTag("signature_cloud_sync_badge")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
