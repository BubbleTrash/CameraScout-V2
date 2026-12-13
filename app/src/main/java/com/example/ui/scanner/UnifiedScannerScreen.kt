package com.example.ui.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiLabelDensity
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.ScannerFilterMode
import com.example.ui.UiTestTags
import com.example.ui.components.CameraScoutConfirmDialog
import com.example.ui.components.TacticalScannerHudOverlay
import com.example.ui.components.UnifiedCameraPreviewSurface
import com.example.ui.theme.LocalCameraScoutColors
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.formatUs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val DISPLAYED_FILTER_MODES = listOf(
    ScannerFilterMode.OMNI_ELECTRONICS,
    ScannerFilterMode.IR_THERMAL,
    ScannerFilterMode.LENS_REFLECTION,
    ScannerFilterMode.NIGHT_COVERT,
    ScannerFilterMode.NATURAL
)

/**
 * Single unified edge-to-edge CameraX optical/IR/strobe/AI scanner replacing the legacy duplicated
 * `OpticalScannerScreen` and `AiObjectDetectionCameraScreen`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UnifiedScannerScreen(
    viewModel: ScannerViewModel,
    suppressPermissionPrompts: Boolean,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val semantic = LocalCameraScoutColors.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    // Re-check CAMERA permission every ON_RESUME so users returning from App Settings recover seamlessly
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasCameraPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val captureBuffer = remember { CameraFrameCaptureBuffer() }
    var viewportAspectRatio by remember { mutableFloatStateOf(0.75f) }

    // Continuous live AI cadence loop (respects pause toggle, cadence mode, and onboarding suppression)
    LaunchedEffect(
        hasCameraPermission,
        state.aiDetectorSettings.isContinuousLiveEnabled,
        state.aiDetectorSettings.cadenceMode,
        state.isLiveAiPaused,
        suppressPermissionPrompts
    ) {
        val intervalMs = state.aiDetectorSettings.cadenceMode.intervalMs
        if (!hasCameraPermission ||
            suppressPermissionPrompts ||
            !state.aiDetectorSettings.isContinuousLiveEnabled ||
            state.isLiveAiPaused ||
            intervalMs <= 0L
        ) {
            return@LaunchedEffect
        }
        while (isActive) {
            delay(intervalMs)
            val bmp = captureBuffer.captureNextFrame(
                viewportAspectRatio = viewportAspectRatio,
                useFrontCamera = state.useFrontCamera,
                timeoutMs = 1_200L
            )
            try {
                viewModel.analyzeFrameNow(bitmap = bmp, isContinuousBackground = true)
            } finally {
                if (bmp != null && !bmp.isRecycled) bmp.recycle()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag(UiTestTags.SCANNER_VIEWPORT)
    ) {
        if (!hasCameraPermission) {
            CameraPermissionGate(
                suppressAutoPrompt = suppressPermissionPrompts,
                onRequestPermission = {
                    if (!suppressPermissionPrompts) {
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                onOpenAppSettings = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.align(Alignment.Center)
            )
        } else {
            UnifiedCameraPreviewSurface(
                useFrontCamera = state.useFrontCamera,
                filterMode = state.filterMode,
                cameraZoomRatio = state.cameraZoomRatio,
                flashlightTorchEnabled = state.flashlightTorchEnabled,
                strobeActive = state.strobeActive,
                irSensitivity = state.irSensitivity,
                glintThreshold = state.glintThreshold,
                captureBuffer = captureBuffer,
                retryNonce = state.cameraBindRetryNonce,
                onMaxZoomDetected = viewModel::updateHardwareMaxZoomRatio,
                onHotspotsSampled = viewModel::onOpticalHotspotsSampled,
                onMotionAnchorsSampled = viewModel::onMotionAnchorsUpdated,
                onViewportAspectChanged = { viewportAspectRatio = it },
                onBindError = viewModel::setCameraBindError,
                modifier = Modifier.fillMaxSize()
            )

            TacticalScannerHudOverlay(
                hotspots = state.opticalHotspots,
                liveObjects = state.liveObjects,
                settings = state.aiDetectorSettings,
                onSelectTarget = viewModel::selectTarget,
                modifier = Modifier.fillMaxSize()
            )

            if (state.cameraBindError != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(20.dp)
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.error, RoundedCornerShape(16.dp))
                        .testTag(UiTestTags.SCANNER_ERROR_CARD)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Camera Sensor Unavailable",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = state.cameraBindError ?: "Could not bind camera preview.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = viewModel::retryCameraBind,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 120.dp, minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.SCANNER_RETRY_BTN)
                        ) {
                            Text("Retry Camera", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // =====================================================================
        // Top Floating Control Strip (Always accessible, compact-360dp safe)
        // =====================================================================
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Room + Live Telemetry Pill
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = semantic.hudScrim,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .border(1.dp, semantic.hudBorder, RoundedCornerShape(12.dp))
                        .testTag(UiTestTags.SCANNER_ROOM_PILL)
                ) {
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag(UiTestTags.SCANNER_HUD_TELEMETRY_STRIP)
                    ) {
                        Text(
                            text = state.defaultRoomName,
                            style = MaterialTheme.typography.labelLarge,
                            color = semantic.hudForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val magText = if (state.hasMagnetometerSample) "${state.magnetometerUt.formatUs(0)} µT" else "— µT"
                        Text(
                            text = "${state.filterMode.label} • $magText • RF:${state.rfSignalsCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.modalityGlint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Quick Optical Hardware Controls (>= 48dp touch targets)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HudIconButton(
                        icon = Icons.Default.Cameraswitch,
                        contentDesc = if (state.useFrontCamera) "Switch to rear camera" else "Switch to front camera",
                        active = state.useFrontCamera,
                        tag = UiTestTags.SCANNER_LENS_TOGGLE,
                        onClick = viewModel::toggleCameraLens
                    )
                    HudIconButton(
                        icon = Icons.Default.FlashOn,
                        contentDesc = if (state.flashlightTorchEnabled) "Turn off rear torch" else "Turn on rear torch",
                        active = state.flashlightTorchEnabled,
                        tag = UiTestTags.SCANNER_TORCH_TOGGLE,
                        onClick = viewModel::requestToggleTorch
                    )
                    HudIconButton(
                        icon = Icons.Default.Flare,
                        contentDesc = if (state.strobeActive) "Stop differential strobe glint" else "Start differential strobe glint",
                        active = state.strobeActive,
                        tag = UiTestTags.SCANNER_STROBE_TOGGLE,
                        onClick = viewModel::requestToggleStrobe
                    )
                    HudIconButton(
                        icon = if (state.isLiveAiPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDesc = if (state.isLiveAiPaused) "Resume live scanning" else "Pause live scanning",
                        active = state.isLiveAiPaused,
                        tag = UiTestTags.SCANNER_PAUSE_LIVE_TOGGLE,
                        onClick = viewModel::togglePauseLiveAi
                    )
                    if (state.covertPolicy.isCovertActive) {
                        HudIconButton(
                            icon = Icons.Default.VisibilityOff,
                            contentDesc = "Engage Covert Blackout Veil",
                            active = state.covertPolicy.blackoutVeilActive,
                            tag = UiTestTags.SCANNER_COVERT_VEIL_BTN,
                            onClick = viewModel::engageBlackoutVeil
                        )
                    }
                }
            }

            // Focused signature deep-link banner ("Scan For This")
            state.focusedSignature?.let { sig ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = semantic.hudScrim,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, semantic.modalityIr, RoundedCornerShape(10.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Target Focus: ${sig.name}",
                            style = MaterialTheme.typography.labelMedium,
                            color = semantic.hudForeground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = viewModel::clearFocusedSignature,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear target focus",
                                tint = semantic.hudForeground
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // Bottom Floating Glint Hint + Compact Control Dock
        // =====================================================================
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            if (state.filterMode == ScannerFilterMode.LENS_REFLECTION &&
                !state.strobeActive &&
                !state.flashlightTorchEnabled &&
                !state.useFrontCamera
            ) {
                val hintAccent = if (semantic.isDaylight) semantic.hudForeground else semantic.modalityGlint
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = viewModel::requestToggleStrobe,
                        shape = RoundedCornerShape(24.dp),
                        color = semantic.hudScrim,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (semantic.isDaylight) {
                                semantic.hudForeground.copy(alpha = 0.75f)
                            } else {
                                semantic.modalityGlint
                            }
                        ),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SCANNER_GLINT_STROBE_HINT)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Flare,
                                contentDescription = null,
                                tint = hintAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Glint needs light • Tap to Arm Strobe",
                                style = MaterialTheme.typography.labelMedium,
                                color = semantic.hudForeground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(semantic.hudScrim)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Scene summary line + live Vision AI backend pill
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.aiSceneSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.hudForeground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    val isCloudBackend = state.visionBackendLabel != "Offline Vision"
                    val backendPillBorder = when {
                        !isCloudBackend -> semantic.hudBorder
                        semantic.isDaylight -> semantic.hudForeground.copy(alpha = 0.7f)
                        else -> semantic.modalityAi
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = semantic.hudScrim,
                        border = BorderStroke(1.dp, backendPillBorder),
                        modifier = Modifier.testTag(UiTestTags.SCANNER_VISION_BACKEND_PILL)
                    ) {
                        Text(
                            text = state.visionBackendLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.hudForeground,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    if (state.isAnalyzingFrame) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = semantic.modalityGlint,
                            modifier = Modifier
                                .size(18.dp)
                                .testTag(UiTestTags.SCANNER_CAPTURE_LOADING)
                        )
                    }
                }

                // Filter modes + hardware zoom presets
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DISPLAYED_FILTER_MODES.forEach { mode ->
                        val selected = state.filterMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.selectFilterMode(mode) },
                            label = {
                                Text(
                                    text = when (mode) {
                                        ScannerFilterMode.OMNI_ELECTRONICS -> "Omni"
                                        ScannerFilterMode.IR_THERMAL -> "IR"
                                        ScannerFilterMode.LENS_REFLECTION -> "Glint"
                                        ScannerFilterMode.NIGHT_COVERT -> "Covert"
                                        ScannerFilterMode.NATURAL -> "RGB"
                                        ScannerFilterMode.AI_OBJECT_DETECTOR -> "AI"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(UiTestTags.scannerMode(mode.name))
                        )
                    }

                    val zoomPresets = remember(state.maxSupportedZoomRatio) {
                        DetectionWindowRetentionEngine.buildHardwareZoomPresets(state.maxSupportedZoomRatio)
                    }
                    zoomPresets.forEach { (ratio, label) ->
                        val selected = kotlin.math.abs(state.cameraZoomRatio - ratio) < 0.15f
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setCameraZoomRatio(ratio) },
                            label = {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(UiTestTags.scannerZoom(label))
                        )
                    }
                }

                // Primary Action Row (Identify, Save, Clear, Tuning — all >= 48dp, zero clipping at 360dp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                val bmp = if (hasCameraPermission) {
                                    captureBuffer.captureNextFrame(
                                        viewportAspectRatio = viewportAspectRatio,
                                        useFrontCamera = state.useFrontCamera,
                                        timeoutMs = 800L
                                    )
                                } else {
                                    null
                                }
                                try {
                                    viewModel.analyzeFrameNow(bitmap = bmp, isContinuousBackground = false)
                                } finally {
                                    if (bmp != null && !bmp.isRecycled) bmp.recycle()
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1.3f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SCANNER_IDENTIFY_BTN)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Scan", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                    }

                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val bmp = if (hasCameraPermission && state.cameraBindError == null) {
                                    captureBuffer.captureNextFrame(
                                        viewportAspectRatio = viewportAspectRatio,
                                        useFrontCamera = state.useFrontCamera,
                                        timeoutMs = 600L
                                    )
                                } else {
                                    null
                                }
                                viewModel.saveManualSnapshotFinding(
                                    snapshotBitmap = bmp,
                                    recycleSnapshotAfterSave = true
                                )
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SCANNER_SAVE_BTN)
                    ) {
                        Icon(
                            Icons.Default.BookmarkAdd,
                            contentDescription = "Save finding",
                            tint = semantic.hudForeground,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(
                            "Log",
                            style = MaterialTheme.typography.labelLarge,
                            color = semantic.hudForeground,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    HudIconButton(
                        icon = Icons.Default.ClearAll,
                        contentDesc = "Clear active scanner overlays",
                        active = false,
                        tag = UiTestTags.SCANNER_CLEAR_BTN,
                        onClick = viewModel::clearActiveDetections
                    )

                    HudIconButton(
                        icon = Icons.Default.Tune,
                        contentDesc = "Open optical and AI tuning sheet",
                        active = state.showTuningSheet,
                        tag = UiTestTags.SCANNER_TUNING_BTN,
                        onClick = viewModel::openTuningSheet
                    )
                }
            }
        }
    }

    // =========================================================================
    // Single Consolidated Tuning Bottom Sheet
    // =========================================================================
    if (state.showTuningSheet) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = viewModel::closeTuningSheet,
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f))
                    .clickable(onClick = viewModel::closeTuningSheet),
                contentAlignment = Alignment.BottomCenter
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .clickable(enabled = false, onClick = {})
                        .testTag(UiTestTags.SCANNER_TUNING_SHEET)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 10.dp, bottom = 4.dp)
                                .size(width = 36.dp, height = 4.dp)
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    RoundedCornerShape(2.dp)
                                )
                        )
                        ScannerTuningSheetContent(
                            state = state,
                            onIrSensitivityChanged = viewModel::setIrSensitivity,
                            onGlintThresholdChanged = viewModel::setGlintThreshold,
                            onUpdateAiSettings = viewModel::updateAiSettings,
                            onResetDefaults = viewModel::resetAiSettingsToDefaults
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // Target Detail Sheet
    // =========================================================================
    state.selectedTarget?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { viewModel.selectTarget(null) },
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.testTag(UiTestTags.SCANNER_TARGET_SHEET)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = target.objectName,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${target.threatLevel} • ${target.confidence}% • ${target.deviceCategory}",
                    style = MaterialTheme.typography.labelLarge,
                    color = semantic.colorForThreat(target.threatLevel)
                )
                Text(
                    text = target.explanation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Next Step: ${target.mitigationStep}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {
                        scope.launch {
                            val bmp = if (hasCameraPermission && state.cameraBindError == null) {
                                captureBuffer.captureNextFrame(
                                    viewportAspectRatio = viewportAspectRatio,
                                    useFrontCamera = state.useFrontCamera,
                                    timeoutMs = 600L
                                )
                            } else {
                                null
                            }
                            viewModel.saveCurrentFinding(
                                target,
                                snapshotBitmap = bmp,
                                recycleSnapshotAfterSave = true
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.SCANNER_TARGET_SAVE_BTN)
                ) {
                    Text("Save Finding to Audit Report", style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // =========================================================================
    // Covert Torch / Strobe Override Confirmation Dialog
    // =========================================================================
    if (state.showTorchOverrideConfirm) {
        CameraScoutConfirmDialog(
            title = "Covert Emission Interlock",
            message = "Covert Stealth Mode blocks rear flashlight and strobe emissions to prevent revealing your inspection. Override and enable light emission?",
            confirmLabel = "Enable Light",
            cancelLabel = "Stay Dark",
            isDestructive = true,
            onConfirm = viewModel::confirmCovertTorchOverride,
            onCancel = viewModel::dismissCovertTorchOverride
        )
    }
}

@Composable
private fun HudIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    active: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    val semantic = LocalCameraScoutColors.current
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (active) MaterialTheme.colorScheme.primary else semantic.hudScrim)
            .border(
                width = 1.dp,
                color = if (active) MaterialTheme.colorScheme.primary else semantic.hudBorder,
                shape = CircleShape
            )
            .semantics {
                role = Role.Button
                contentDescription = contentDesc
            }
            .testTag(tag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = if (active) MaterialTheme.colorScheme.onPrimary else semantic.hudForeground
        )
    }
}

@Composable
private fun CameraPermissionGate(
    suppressAutoPrompt: Boolean,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .padding(20.dp)
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            .testTag(UiTestTags.SCANNER_PERMISSION_GATE)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Camera Access Needed for Optical Sweep",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = if (suppressAutoPrompt) {
                    "Finish the brief Field Guide first, then grant camera permission to activate IR, Strobe Glint, and AI Vision inspection."
                } else {
                    "Grant camera permission to detect 850/940nm infrared LEDs and retro-reflective pinhole lenses. Magnetometer, RF, and Reports remain available offline."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.SCANNER_GRANT_PERMISSION_BTN)
                ) {
                    Text("Grant Camera", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onOpenAppSettings,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.SCANNER_OPEN_SETTINGS_BTN)
                ) {
                    Text("App Settings", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScannerTuningSheetContent(
    state: ScannerUiState,
    onIrSensitivityChanged: (Float) -> Unit,
    onGlintThresholdChanged: (Float) -> Unit,
    onUpdateAiSettings: ((com.example.data.model.AiDetectorSettings) -> com.example.data.model.AiDetectorSettings) -> Unit,
    onResetDefaults: () -> Unit
) {
    val ai = state.aiDetectorSettings
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Optical & AI Scanner Tuning", style = MaterialTheme.typography.titleLarge)

        Text(
            text = "Near-IR Sensitivity: ${(state.irSensitivity * 100).toInt()}%",
            style = MaterialTheme.typography.labelLarge
        )
        Slider(
            value = state.irSensitivity,
            onValueChange = onIrSensitivityChanged,
            valueRange = 0f..1f,
            modifier = Modifier.testTag(UiTestTags.SCANNER_IR_SLIDER)
        )

        Text(
            text = "Lens Glint / Strobe Sensitivity: ${(state.glintThreshold * 100).toInt()}%",
            style = MaterialTheme.typography.labelLarge
        )
        Slider(
            value = state.glintThreshold,
            onValueChange = onGlintThresholdChanged,
            valueRange = 0f..1f,
            modifier = Modifier.testTag(UiTestTags.SCANNER_GLINT_SLIDER)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Continuous Live AI Sweep", style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = ai.isContinuousLiveEnabled,
                onCheckedChange = { enabled -> onUpdateAiSettings { it.copy(isContinuousLiveEnabled = enabled) } },
                modifier = Modifier.testTag(UiTestTags.SCANNER_AI_LIVE_SWITCH)
            )
        }

        Text("Min Confidence: ${ai.minConfidencePercent}%", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = ai.minConfidencePercent.toFloat(),
            onValueChange = { v -> onUpdateAiSettings { it.copy(minConfidencePercent = v.toInt()) } },
            valueRange = 30f..90f,
            modifier = Modifier.testTag(UiTestTags.SCANNER_AI_CONFIDENCE_SLIDER)
        )

        Text("Detection Window: ${ai.detectionWindowDurationSec.formatUs(0)}s", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = ai.detectionWindowDurationSec,
            onValueChange = { v -> onUpdateAiSettings { it.copy(detectionWindowDurationSec = v) } },
            valueRange = 2f..30f,
            modifier = Modifier.testTag(UiTestTags.SCANNER_AI_WINDOW_SLIDER)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Keep Windows Until Cleared", style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = ai.keepWindowsUntilCleared,
                onCheckedChange = { checked -> onUpdateAiSettings { it.copy(keepWindowsUntilCleared = checked) } },
                modifier = Modifier.testTag(UiTestTags.SCANNER_AI_STICKY_SWITCH)
            )
        }

        Text("Box Fill Opacity: ${(ai.boxFillOpacity * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = ai.boxFillOpacity,
            onValueChange = { v -> onUpdateAiSettings { it.copy(boxFillOpacity = v) } },
            valueRange = 0f..0.35f,
            modifier = Modifier.testTag(UiTestTags.SCANNER_AI_BOX_OPACITY_SLIDER)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Match Against Signature DB (${state.activeSignaturesCount})", style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = ai.enableSignatureDbMatching,
                onCheckedChange = { checked -> onUpdateAiSettings { it.copy(enableSignatureDbMatching = checked) } },
                modifier = Modifier.testTag(UiTestTags.SCANNER_AI_DB_MATCH_SWITCH)
            )
        }

        Text("Target Focus", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiDetectionTargetFilter.entries.forEach { f ->
                FilterChip(
                    selected = ai.targetFilter == f,
                    onClick = { onUpdateAiSettings { it.copy(targetFilter = f) } },
                    label = { Text(f.label, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(UiTestTags.scannerAiTargetFilter(f.name))
                )
            }
        }

        Text("Scan Cadence", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiScanCadenceMode.entries.forEach { c ->
                FilterChip(
                    selected = ai.cadenceMode == c,
                    onClick = { onUpdateAiSettings { it.copy(cadenceMode = c) } },
                    label = { Text(c.label, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(UiTestTags.scannerAiCadence(c.name))
                )
            }
        }

        Text("Model Precision", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiModelPrecisionMode.entries.forEach { m ->
                FilterChip(
                    selected = ai.aiModelMode == m,
                    onClick = { onUpdateAiSettings { it.copy(aiModelMode = m) } },
                    label = { Text(m.label, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(UiTestTags.scannerAiModel(m.name))
                )
            }
        }

        Text("Bounding Box Style", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiBoundingBoxStyle.entries.forEach { s ->
                FilterChip(
                    selected = ai.boxStyle == s,
                    onClick = { onUpdateAiSettings { it.copy(boxStyle = s) } },
                    label = { Text(s.label, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(UiTestTags.scannerAiBoxStyle(s.name))
                )
            }
        }

        Text("Label Density", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiLabelDensity.entries.forEach { d ->
                FilterChip(
                    selected = ai.labelDensity == d,
                    onClick = { onUpdateAiSettings { it.copy(labelDensity = d) } },
                    label = { Text(d.label, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(UiTestTags.scannerAiLabelDensity(d.name))
                )
            }
        }

        Text("Max On-Screen Labels", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(3, 5, 8, 10).forEach { count ->
                FilterChip(
                    selected = ai.maxLabelsOnScreen == count,
                    onClick = { onUpdateAiSettings { it.copy(maxLabelsOnScreen = count) } },
                    label = { Text("$count", style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(UiTestTags.scannerAiMaxLabels(count))
                )
            }
        }

        OutlinedButton(
            onClick = onResetDefaults,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics { role = Role.Button }
                .testTag(UiTestTags.SCANNER_AI_RESET_DEFAULTS_BTN)
        ) {
            Text("Reset AI Tuning to Defaults", style = MaterialTheme.typography.labelLarge)
        }

        Spacer(Modifier.height(20.dp))
    }
}
