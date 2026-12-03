package com.example.ui.signatures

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.ThreatLevel
import com.example.data.repository.SignatureCloudSyncState
import com.example.ui.UiTestTags
import com.example.ui.components.CameraScoutConfirmDialog
import com.example.ui.theme.LocalCameraScoutColors

/**
 * Local & Multi-Tenant Cloud Device Signature Vault screen supporting all 7 device categories,
 * search + clear, master switch, category bulk mute/enable, sync retry, custom CRUD, and
 * "Scan For This" deep-linking back to [UnifiedScannerScreen].
 */
@Composable
fun SignatureDatabaseScreen(
    viewModel: SignatureVaultViewModel,
    onNavigateToScanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val semantic = LocalCameraScoutColors.current

    val syncBadgeLabel = when (val s = state.syncState) {
        SignatureCloudSyncState.LocalOnly -> "Offline Local Vault"
        SignatureCloudSyncState.Syncing -> "Syncing custom signatures..."
        is SignatureCloudSyncState.Synced -> "Cloud Synced (${s.syncedCustomCount})"
        is SignatureCloudSyncState.Offline -> if (s.pendingCount > 0) {
            "Offline (${s.pendingCount} pending)"
        } else {
            "Offline (${s.reason})"
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(UiTestTags.SIG_LIST),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header Controls: Master Matching Switch + Sync Status + Add Custom
        item(key = "sig_header_controls") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Detector Signature Matching", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = syncBadgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag(UiTestTags.SIG_SYNC_BADGE)
                            )
                        }
                        Switch(
                            checked = state.masterMatchingEnabled,
                            onCheckedChange = viewModel::setMasterMatchingEnabled,
                            modifier = Modifier.testTag(UiTestTags.SIG_MASTER_SWITCH)
                        )
                    }

                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = viewModel::onSearchQueryChanged,
                        label = { Text("Search cameras, chips, OUIs, hosts") },
                        singleLine = true,
                        trailingIcon = {
                            if (state.searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = viewModel::clearSearch,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .semantics {
                                            role = Role.Button
                                            contentDescription = "Clear signature search"
                                        }
                                        .testTag(UiTestTags.SIG_SEARCH_CLEAR)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.SIG_SEARCH_INPUT)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = viewModel::openAddEditor,
                            modifier = Modifier
                                .weight(1.2f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.SIG_ADD_BTN)
                        ) {
                            Text("Add Custom", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = viewModel::bulkToggleCurrentCategory,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.SIG_BULK_TOGGLE_BTN)
                        ) {
                            val anyActive = state.filteredSignatures.any { it.isActiveInDetector }
                            Text(
                                text = if (anyActive) "Mute All" else "Enable All",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        OutlinedButton(
                            onClick = viewModel::retryCloudSync,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.SIG_SYNC_RETRY_BTN)
                        ) {
                            Text("Sync", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // All 7 Categories + ALL Filter Row
        item(key = "sig_category_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = state.selectedCategory == "ALL",
                    onClick = { viewModel.selectCategory("ALL") },
                    label = { Text("All (${state.allSignatures.size})", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(UiTestTags.sigCategory("all"))
                )
                DeviceSignatureCategory.assignableCategories.forEach { cat ->
                    FilterChip(
                        selected = state.selectedCategory == cat.name,
                        onClick = { viewModel.selectCategory(cat.name) },
                        label = { Text(cat.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag(UiTestTags.sigCategory(cat.name))
                    )
                }
            }
        }

        // Signature Cards
        items(state.filteredSignatures, key = { it.id }) { sig ->
            val threatColor = semantic.colorForThreat(sig.threatLevel)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = if (sig.isActiveInDetector) threatColor.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(14.dp)
                    )
                    .testTag(UiTestTags.sigCard(sig.id))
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sig.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${sig.category} • ${sig.threatLevel}${if (sig.isCustomUserEntry) " • CUSTOM" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = threatColor
                            )
                        }
                        Switch(
                            checked = sig.isActiveInDetector,
                            onCheckedChange = { viewModel.toggleSignatureActive(sig) },
                            modifier = Modifier.testTag(UiTestTags.sigToggle(sig.id))
                        )
                    }

                    Text(
                        text = sig.cameraAppearance,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "RF: ${sig.wirelessSignatureHint} • Hosts: ${sig.commonConcealmentHosts}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = {
                                viewModel.focusScannerOnSignature(sig)
                                onNavigateToScanner()
                            },
                            modifier = Modifier
                                .weight(1.2f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.sigScanFor(sig.id))
                        ) {
                            Text("Scan For This", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                        if (sig.isCustomUserEntry) {
                            OutlinedButton(
                                onClick = { viewModel.openEditEditor(sig) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { role = Role.Button }
                                    .testTag(UiTestTags.sigEdit(sig.id))
                            ) {
                                Text("Edit", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = { viewModel.requestDeleteCustom(sig) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics { role = Role.Button }
                                    .testTag(UiTestTags.sigDelete(sig.id))
                            ) {
                                Text(
                                    "Delete",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Custom Signature Editor Dialog (All 7 Categories Supported!)
    if (state.showEditorDialog) {
        CustomSignatureEditorDialog(
            initial = state.editingSignature,
            onSave = viewModel::saveCustomSignature,
            onDismiss = viewModel::dismissEditor
        )
    }

    // Delete Confirmation Dialog
    state.pendingDeleteSignature?.let { pending ->
        CameraScoutConfirmDialog(
            title = "Delete Custom Signature?",
            message = "Remove \"${pending.name}\" from your vault and cloud sync?",
            confirmLabel = "Delete",
            cancelLabel = "Cancel",
            isDestructive = true,
            onConfirm = viewModel::confirmDeleteCustom,
            onCancel = viewModel::cancelDeleteCustom
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomSignatureEditorDialog(
    initial: DeviceSignatureEntity?,
    onSave: (String, DeviceSignatureCategory, ThreatLevel, String, String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var appearance by remember(initial) { mutableStateOf(initial?.cameraAppearance.orEmpty()) }
    var wireless by remember(initial) { mutableStateOf(initial?.wirelessSignatureHint.orEmpty()) }
    var hosts by remember(initial) { mutableStateOf(initial?.commonConcealmentHosts.orEmpty()) }
    var category by remember(initial) {
        mutableStateOf(
            DeviceSignatureCategory.entries.firstOrNull { it.name == initial?.category }
                ?: DeviceSignatureCategory.HIDDEN_CAMERA
        )
    }
    var threat by remember(initial) {
        mutableStateOf(
            initial?.threatLevel?.let { ThreatLevel.fromCode(it) } ?: ThreatLevel.HIGH
        )
    }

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
                .testTag(UiTestTags.SIG_EDITOR_DIALOG)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (initial == null) "New Custom Device Signature" else "Edit Custom Signature",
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
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Device Signature Name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.SIG_NAME_INPUT)
                    )

                    Text("Category (All 7 Supported)", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        DeviceSignatureCategory.assignableCategories.forEach { cat ->
                            FilterChip(
                                selected = category == cat,
                                onClick = { category = cat },
                                label = { Text(cat.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag(UiTestTags.sigEditorCategory(cat.name))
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
                                    .testTag(UiTestTags.sigEditorThreat(lvl.name))
                            )
                        }
                    }

                    OutlinedTextField(
                        value = appearance,
                        onValueChange = { appearance = it },
                        label = { Text("Optical / Lens Appearance") },
                        minLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.SIG_APPEARANCE_INPUT)
                    )
                    OutlinedTextField(
                        value = wireless,
                        onValueChange = { wireless = it },
                        label = { Text("Wireless / OUI / BLE Hint") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.SIG_WIRELESS_INPUT)
                    )
                    OutlinedTextField(
                        value = hosts,
                        onValueChange = { hosts = it },
                        label = { Text("Common Concealment Hosts") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(UiTestTags.SIG_HOSTS_INPUT)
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
                            .testTag(UiTestTags.SIG_CANCEL_BTN)
                    ) {
                        Text("Cancel", style = MaterialTheme.typography.labelLarge)
                    }
                    Button(
                        onClick = { onSave(name, category, threat, appearance, wireless, hosts) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SIG_SAVE_BTN)
                    ) {
                        Text("Save", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
