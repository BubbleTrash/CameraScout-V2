package com.example.ui.screens

import com.example.util.formatUs

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiLabelDensity
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.OpticalAnomalyPoint
import com.example.ui.components.CameraXLivePreview
import com.example.ui.components.captureLiveCameraFrame
import com.example.ui.components.drawCameraDetectionHud
import com.example.ui.theme.DetectionColorCoding
import com.example.ui.viewmodel.AiScanUiState
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DetectionWindowRetentionEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Dedicated full-screen Camera Window for Real-Time AI Object Detection with live on-screen
 * bounding boxes, floating object labels, configurable detection window durations, Room visual
 * signature database matching, 30 FPS spatial tracking + Gemini AI vision, and full AI HUD settings.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiObjectDetectionCameraScreen(
    useFrontCamera: Boolean,
    cameraZoomRatio: Float = 1.0f,
    maxZoomRatio: Float = 5.0f,
    flashlightTorchEnabled: Boolean,
    defaultRoomName: String,
    currentMagneticUt: Float,
    irSensitivity: Float = 0.30f,
    glintThreshold: Float = 0.30f,
    opticalHotspots: List<OpticalAnomalyPoint> = emptyList(),
    activeSignaturesCount: Int = 32,
    aiScanState: AiScanUiState,
    isStaticScenePaused: Boolean = false,
    liveObjects: List<AiRecognizedDevice>,
    settings: AiDetectorSettings,
    lastAiLatencyMs: Long,
    completedScansCount: Int,
    onCloseWindow: () -> Unit,
    onToggleCameraLens: () -> Unit,
    onSetCameraZoomRatio: (Float) -> Unit = {},
    onMaxZoomRatioDetected: (Float) -> Unit = {},
    onToggleTorch: () -> Unit,
    onUpdateSettings: ((AiDetectorSettings) -> AiDetectorSettings) -> Unit,
    onResetSettings: () -> Unit = {},
    onClearActiveWindows: () -> Unit = {},
    onHotspotsDetected: (List<OpticalAnomalyPoint>) -> Unit = {},
    onUpdateMlKitTrackedObjects: (List<AiRecognizedDevice>) -> Unit,
    onTriggerAiFrameAnalysis: (Bitmap, String, Boolean) -> Unit,
    onLogDetectedObject: (AiRecognizedDevice) -> Unit
) {
    BackHandler {
        onCloseWindow()
    }

    val context = LocalContext.current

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

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var activeCamera by remember { mutableStateOf<Camera?>(null) }
    var showSettingsPanel by remember { mutableStateOf(false) }
    var selectedObject by remember { mutableStateOf<AiRecognizedDevice?>(null) }
    var viewportAspectRatio by remember { mutableFloatStateOf(0.56f) }
    val frameCaptureBuffer = remember { CameraFrameCaptureBuffer() }
    val coroutineScope = rememberCoroutineScope()

    val isLiveLoopActive = settings.isContinuousLiveEnabled && settings.cadenceMode != AiScanCadenceMode.MANUAL_ONLY

    val currentAiScanState by rememberUpdatedState(aiScanState)
    val currentUseFrontCamera by rememberUpdatedState(useFrontCamera)
    val currentViewportAspect by rememberUpdatedState(viewportAspectRatio)
    val currentOnTriggerAi by rememberUpdatedState(onTriggerAiFrameAnalysis)
    val currentZoomRatio by rememberUpdatedState(cameraZoomRatio)
    val currentMaxZoomRatio by rememberUpdatedState(maxZoomRatio)
    val currentOnSetZoomRatio by rememberUpdatedState(onSetCameraZoomRatio)
    val currentOnMaxZoomRatioDetected by rememberUpdatedState(onMaxZoomRatioDetected)

    // Continuous Real-Time Gemini AI Vision Loop using shared real-frame capture
    LaunchedEffect(
        isLiveLoopActive,
        settings.cadenceMode,
        hasCameraPermission,
        defaultRoomName
    ) {
        if (!isLiveLoopActive || !hasCameraPermission) {
            return@LaunchedEffect
        }
        delay(650L)
        while (isLiveLoopActive) {
            if (currentAiScanState !is AiScanUiState.Analyzing) {
                val frameBmp = captureLiveCameraFrame(
                    frameCaptureBuffer = frameCaptureBuffer,
                    previewView = previewViewRef,
                    viewportAspectRatio = currentViewportAspect,
                    useFrontCamera = currentUseFrontCamera
                )
                if (frameBmp != null) {
                    currentOnTriggerAi(frameBmp, defaultRoomName, true)
                }
            }
            delay(settings.cadenceMode.intervalMs.coerceAtLeast(2500L))
        }
    }

    LaunchedEffect(flashlightTorchEnabled, useFrontCamera, activeCamera) {
        if (!useFrontCamera) {
            try {
                activeCamera?.cameraControl?.enableTorch(flashlightTorchEnabled)
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(cameraZoomRatio, maxZoomRatio, activeCamera) {
        val safeMax = maxZoomRatio.coerceIn(1.0f, 10.0f)
        val clamped = cameraZoomRatio.coerceIn(1.0f, safeMax)
        try {
            activeCamera?.cameraControl?.setZoomRatio(clamped)
        } catch (_: Exception) {
            try {
                val linear = ((clamped - 1.0f) / (safeMax - 1.0f).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                activeCamera?.cameraControl?.setLinearZoom(linear)
            } catch (_: Exception) {}
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ComposeColor(0xFF04070D))
            .pointerInput(Unit) {
                detectTransformGestures { _, _, zoomChange, _ ->
                    if (abs(zoomChange - 1f) > 0.01f) {
                        currentOnSetZoomRatio(
                            (currentZoomRatio * zoomChange).coerceIn(1.0f, currentMaxZoomRatio.coerceIn(1.0f, 10.0f))
                        )
                    }
                }
            }
            .testTag("ai_object_detection_camera_window")
    ) {
        // 1. Live Full-Screen CameraX Feed + Shared 30 FPS Real-Time Vision Engine
        if (hasCameraPermission) {
            CameraXLivePreview(
                useFrontCamera = useFrontCamera,
                flashlightTorchEnabled = flashlightTorchEnabled,
                irSensitivity = irSensitivity,
                glintThreshold = glintThreshold,
                roomName = defaultRoomName,
                cameraZoomRatio = cameraZoomRatio,
                viewportAspectRatio = viewportAspectRatio,
                enableMotionTracking = settings.enableOnDeviceMotionTracking,
                frameCaptureBuffer = frameCaptureBuffer,
                onPreviewViewReady = { previewViewRef = it },
                onCameraBound = { activeCamera = it },
                onMaxZoomRatioDetected = onMaxZoomRatioDetected,
                onHotspotsDetected = onHotspotsDetected,
                onMotionTracksDetected = onUpdateMlKitTrackedObjects
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "Camera Permission Required for Real-Time AI Object Detection",
                    style = MaterialTheme.typography.titleMedium,
                    color = ComposeColor.White
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    modifier = Modifier.testTag("ai_window_grant_camera_button")
                ) {
                    Text("Enable Camera Access")
                }
            }
        }

        // 2. Real-Time Bounding Boxes & Live On-Screen Floating Labels Layer
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val computedAspect = (widthPx / heightPx.coerceAtLeast(1f)).coerceIn(0.3f, 3.0f)
            LaunchedEffect(computedAspect) {
                viewportAspectRatio = computedAspect
            }

            if (settings.showBoundingBoxes || settings.showIrAndGlintMarkers) {
                ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                    drawCameraDetectionHud(
                        opticalHotspots = opticalHotspots,
                        detectedDevices = liveObjects,
                        settings = settings,
                        topSafePx = 90f,
                        bottomSafePx = 120f,
                        accentLowTrackedWithViolet = true
                    )
                }
            }

            // Floating Interactive Labels Directly On Screen with Anti-Collision Stagger & Window Timer
            val placedLabelYs = mutableListOf<Int>()
            liveObjects.forEachIndexed { index, obj ->
                val labelColor = DetectionColorCoding.colorForThreatLevel(obj.threatLevel)
                val xPx = (obj.boxXMin * widthPx).roundToInt().coerceIn(14, (widthPx - 230f).roundToInt().coerceAtLeast(14))
                var yPx = (obj.boxYMin * heightPx - 32f).roundToInt().coerceIn(140, (heightPx - 210f).roundToInt().coerceAtLeast(140))
                val minGapPx = when (settings.labelDensity) {
                    AiLabelDensity.COMPACT -> 58
                    AiLabelDensity.STANDARD -> 92
                    AiLabelDensity.FORENSIC_FULL -> 124
                }
                for (prevY in placedLabelYs) {
                    if (abs(yPx - prevY) < minGapPx) {
                        yPx = (prevY + minGapPx).coerceAtMost((heightPx - 200f).roundToInt().coerceAtLeast(140))
                    }
                }
                placedLabelYs.add(yPx)

                Column(
                    modifier = Modifier
                        .offset { IntOffset(xPx, yPx) }
                        .widthIn(max = 250.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ComposeColor(0xE2070D19))
                        .border(1.5.dp, labelColor, RoundedCornerShape(10.dp))
                        .clickable { selectedObject = obj }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("ai_live_screen_label_$index")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(labelColor)
                        )
                        Text(
                            text = buildString {
                                append(obj.objectName)
                                if (settings.showConfidencePercentage) {
                                    append(" • ${obj.confidence}%")
                                }
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = ComposeColor.White,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (settings.showWindowCountdownTimer) {
                            val timerTxt = if (settings.keepWindowsUntilCleared) "∞"
                            else "${obj.remainingWindowSec ?: settings.detectionWindowDurationSec.roundToInt()}s"
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = DetectionColorCoding.ModalityLensGlintCyan.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = timerTxt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DetectionColorCoding.ModalityLensGlintCyan,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }

                    if (settings.labelDensity != AiLabelDensity.COMPACT && settings.showThreatBadges) {
                        Text(
                            text = buildString {
                                append(obj.threatLevel.uppercase())
                                if (settings.showDatabaseMatchOnLabel && obj.matchedSignatureId != null) {
                                    append(" • DB MATCH")
                                }
                                append(" • ~${obj.estimatedRangeMeters.formatUs(1)}m")
                                if (obj.shapeProfile.isNotBlank()) {
                                    append(" • ${obj.shapeProfile}")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = labelColor,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (settings.labelDensity != AiLabelDensity.COMPACT) {
                        Text(
                            text = "${obj.electronicSignature} | ${obj.glintSignature}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ComposeColor(0xFF93C5FD),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (settings.labelDensity == AiLabelDensity.FORENSIC_FULL && obj.cameraVisualCues.isNotBlank()) {
                        Text(
                            text = "Camera Look: ${obj.cameraVisualCues}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ComposeColor(0xFFFDE68A),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (settings.labelDensity != AiLabelDensity.COMPACT && settings.showInspectionAdviceOnScreen && obj.mitigationStep.isNotBlank()) {
                        Text(
                            text = obj.mitigationStep,
                            style = MaterialTheme.typography.labelSmall,
                            color = ComposeColor(0xFFCBD5E1),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 3. Top Tactical HUD & Controls Bar inside Separate AI Camera Window
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(ComposeColor(0xCC050912))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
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
                    IconButton(
                        onClick = onCloseWindow,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .testTag("close_ai_camera_window_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Close AI Object Detection Window",
                            tint = ComposeColor.White
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isLiveLoopActive) DetectionColorCoding.ThresholdSafeEmerald
                                        else DetectionColorCoding.ThresholdCautionAmber
                                    )
                            )
                            Text(
                                text = "AI OBJECT DETECTOR",
                                style = MaterialTheme.typography.labelMedium,
                                color = DetectionColorCoding.ModalityAiVisionViolet,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val durLabel = if (settings.keepWindowsUntilCleared) "∞" else "${settings.detectionWindowDurationSec.roundToInt()}s"
                        Text(
                            text = "${liveObjects.size} Labels • Win $durLabel • DB($activeSignaturesCount)",
                            style = MaterialTheme.typography.labelSmall,
                            color = ComposeColor(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Pause / Resume Continuous Real-Time AI Loop
                    IconButton(
                        onClick = {
                            onUpdateSettings { current ->
                                val currentlyActive = current.isContinuousLiveEnabled &&
                                    current.cadenceMode != AiScanCadenceMode.MANUAL_ONLY
                                if (currentlyActive) {
                                    current.copy(isContinuousLiveEnabled = false)
                                } else {
                                    current.copy(
                                        isContinuousLiveEnabled = true,
                                        cadenceMode = if (current.cadenceMode == AiScanCadenceMode.MANUAL_ONLY) {
                                            AiScanCadenceMode.TURBO_REALTIME
                                        } else {
                                            current.cadenceMode
                                        }
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isLiveLoopActive) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .testTag("toggle_continuous_ai_scan_button")
                    ) {
                        Icon(
                            imageVector = if (isLiveLoopActive) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Pause or Resume Live AI Object Detection",
                            tint = if (isLiveLoopActive) MaterialTheme.colorScheme.onPrimary else ComposeColor.White
                        )
                    }

                    // Switch Front/Rear Camera
                    IconButton(
                        onClick = onToggleCameraLens,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .testTag("ai_window_switch_camera_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cameraswitch,
                            contentDescription = "Switch Camera Lens",
                            tint = ComposeColor.White
                        )
                    }

                    // Torch Toggle
                    IconButton(
                        onClick = onToggleTorch,
                        enabled = !useFrontCamera,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (flashlightTorchEnabled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .testTag("ai_window_torch_button")
                    ) {
                        Icon(
                            imageVector = if (flashlightTorchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                            contentDescription = "Toggle Flashlight",
                            tint = ComposeColor.White
                        )
                    }

                    // Open / Close AI Detection Settings Panel
                    IconButton(
                        onClick = { showSettingsPanel = !showSettingsPanel },
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (showSettingsPanel) DetectionColorCoding.ModalityAiVisionViolet
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .testTag("ai_detector_settings_toggle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "AI Detector Settings",
                            tint = if (showSettingsPanel) ComposeColor.Black else ComposeColor.White
                        )
                    }
                }
            }

            // Live Status & Telemetry Ribbon
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val statusLabel = when {
                    aiScanState is AiScanUiState.Analyzing -> "AI VISION ANALYZING LIVE FRAME..."
                    aiScanState is AiScanUiState.Error -> "AI Alert: ${aiScanState.message}"
                    isLiveLoopActive && isStaticScenePaused -> "Static scene — move phone to trigger fresh AI sweep"
                    aiScanState is AiScanUiState.Success -> aiScanState.summary
                    else -> "Point camera at fixtures for real-time object labeling"
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (aiScanState is AiScanUiState.Error) MaterialTheme.colorScheme.error else ComposeColor(0xFFE2E8F0),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Frames: $completedScansCount | ${if (lastAiLatencyMs > 0) "${lastAiLatencyMs}ms" else "30 FPS Track"} | ${currentMagneticUt.formatUs(1)} µT",
                    style = MaterialTheme.typography.labelSmall,
                    color = DetectionColorCoding.ModalityLensGlintCyan
                )
            }
        }

        // 4. Collapsible AI Detector Settings Sheet / Drawer Inside Camera Window
        AnimatedVisibility(
            visible = showSettingsPanel,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 16.dp, vertical = 76.dp)
        ) {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = ComposeColor(0xF20B1322)),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, DetectionColorCoding.ModalityAiVisionViolet, RoundedCornerShape(18.dp))
                    .testTag("ai_detector_settings_panel")
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "AI CAMERA IDENTIFIER SETTINGS",
                            style = MaterialTheme.typography.titleMedium,
                            color = DetectionColorCoding.ModalityAiVisionViolet,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showSettingsPanel = false }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close Settings",
                                tint = ComposeColor.White
                            )
                        }
                    }

                    // Setting 1: On-Screen Detection Window Duration (User-requested!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Detection Window Display Time",
                            style = MaterialTheme.typography.labelLarge,
                            color = ComposeColor.White
                        )
                        Text(
                            text = if (settings.keepWindowsUntilCleared) "Sticky (∞)"
                            else "${settings.detectionWindowDurationSec.roundToInt()} sec",
                            style = MaterialTheme.typography.labelLarge,
                            color = DetectionColorCoding.ModalityLensGlintCyan,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = settings.detectionWindowDurationSec.coerceIn(2f, 30f),
                        onValueChange = { sec ->
                            onUpdateSettings {
                                it.copy(
                                    detectionWindowDurationSec = sec.roundToInt().toFloat(),
                                    keepWindowsUntilCleared = false
                                )
                            }
                        },
                        valueRange = 2f..30f,
                        enabled = !settings.keepWindowsUntilCleared,
                        modifier = Modifier.testTag("ai_window_duration_slider")
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(3f to "3s", 6f to "6s", 10f to "10s", 20f to "20s").forEach { (sec, label) ->
                            FilterChip(
                                selected = !settings.keepWindowsUntilCleared && abs(settings.detectionWindowDurationSec - sec) < 0.6f,
                                onClick = {
                                    onUpdateSettings {
                                        it.copy(detectionWindowDurationSec = sec, keepWindowsUntilCleared = false)
                                    }
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("ai_window_preset_${sec.toInt()}s")
                            )
                        }
                        FilterChip(
                            selected = settings.keepWindowsUntilCleared,
                            onClick = {
                                onUpdateSettings { it.copy(keepWindowsUntilCleared = !it.keepWindowsUntilCleared) }
                            },
                            label = { Text("Sticky ∞", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("ai_window_preset_sticky")
                        )
                    }
                    AiSettingToggleRow(
                        label = "Keep Windows On Screen Until Cleared",
                        checked = settings.keepWindowsUntilCleared,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(keepWindowsUntilCleared = v) } }
                    )

                    HorizontalDivider(color = ComposeColor(0xFF1E293B))

                    // Setting 2: AI Vision Model Precision Mode
                    Text(
                        text = "AI Vision Model Precision",
                        style = MaterialTheme.typography.labelLarge,
                        color = ComposeColor.White
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AiModelPrecisionMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.aiModelMode == mode,
                                onClick = { onUpdateSettings { it.copy(aiModelMode = mode) } },
                                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("ai_model_mode_${mode.name.lowercase()}")
                            )
                        }
                    }

                    // Setting 3: Confidence Threshold Slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Minimum Confidence Threshold",
                            style = MaterialTheme.typography.labelLarge,
                            color = ComposeColor.White
                        )
                        Text(
                            text = "${settings.minConfidencePercent}%",
                            style = MaterialTheme.typography.labelLarge,
                            color = DetectionColorCoding.ThresholdSafeEmerald,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = settings.minConfidencePercent.toFloat(),
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(minConfidencePercent = v.roundToInt().coerceIn(30, 90)) }
                        },
                        valueRange = 30f..90f,
                        modifier = Modifier.testTag("ai_confidence_slider")
                    )

                    // Setting 4: Target Object Filter Mode
                    Text(
                        text = "Detection Target Filter",
                        style = MaterialTheme.typography.labelLarge,
                        color = ComposeColor.White
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AiDetectionTargetFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = settings.targetFilter == filter,
                                onClick = { onUpdateSettings { it.copy(targetFilter = filter) } },
                                label = { Text(filter.label, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = DetectionColorCoding.ModalityAiVisionViolet.copy(alpha = 0.25f),
                                    selectedLabelColor = ComposeColor.White
                                ),
                                modifier = Modifier.testTag("ai_target_filter_${filter.name.lowercase()}")
                            )
                        }
                    }

                    // Setting 5: Real-Time Scan Cadence / Speed
                    Text(
                        text = "Real-Time AI Scan Cadence",
                        style = MaterialTheme.typography.labelLarge,
                        color = ComposeColor.White
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AiScanCadenceMode.entries.forEach { cadence ->
                            FilterChip(
                                selected = settings.cadenceMode == cadence,
                                onClick = {
                                    onUpdateSettings {
                                        it.copy(
                                            cadenceMode = cadence,
                                            isContinuousLiveEnabled = cadence != AiScanCadenceMode.MANUAL_ONLY
                                        )
                                    }
                                },
                                label = { Text(cadence.label, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                ),
                                modifier = Modifier.testTag("ai_cadence_${cadence.name.lowercase()}")
                            )
                        }
                    }

                    // Setting 6: Bounding Box Style & Fill Opacity
                    Text(
                        text = "Detection Box Style",
                        style = MaterialTheme.typography.labelLarge,
                        color = ComposeColor.White
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AiBoundingBoxStyle.entries.forEach { style ->
                            FilterChip(
                                selected = settings.boxStyle == style,
                                onClick = { onUpdateSettings { it.copy(boxStyle = style) } },
                                label = { Text(style.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("ai_box_style_${style.name.lowercase()}")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Box Shading Opacity", style = MaterialTheme.typography.labelLarge, color = ComposeColor.White)
                        Text("${(settings.boxFillOpacity * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = DetectionColorCoding.ModalityAiVisionViolet)
                    }
                    Slider(
                        value = settings.boxFillOpacity.coerceIn(0f, 0.35f),
                        onValueChange = { v -> onUpdateSettings { it.copy(boxFillOpacity = v) } },
                        valueRange = 0f..0.35f,
                        modifier = Modifier.testTag("ai_box_opacity_slider")
                    )

                    // Setting 7: Label Detail Density & Max Simultaneous Labels
                    Text(
                        text = "Label Detail Density",
                        style = MaterialTheme.typography.labelLarge,
                        color = ComposeColor.White
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AiLabelDensity.entries.forEach { density ->
                            FilterChip(
                                selected = settings.labelDensity == density,
                                onClick = { onUpdateSettings { it.copy(labelDensity = density) } },
                                label = { Text(density.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("ai_label_density_${density.name.lowercase()}")
                            )
                        }
                    }

                    Text(
                        text = "Max Simultaneous Labels: ${settings.maxLabelsOnScreen}",
                        style = MaterialTheme.typography.labelLarge,
                        color = ComposeColor.White
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(3, 6, 10).forEach { count ->
                            FilterChip(
                                selected = settings.maxLabelsOnScreen == count,
                                onClick = { onUpdateSettings { it.copy(maxLabelsOnScreen = count) } },
                                label = { Text("$count Labels") },
                                modifier = Modifier.testTag("ai_max_labels_$count")
                            )
                        }
                    }

                    HorizontalDivider(color = ComposeColor(0xFF1E293B))

                    // Setting 8: Visual Signature DB & Overlay Toggles
                    AiSettingToggleRow(
                        label = "Match Against Visual Signature DB ($activeSignaturesCount active)",
                        checked = settings.enableSignatureDbMatching,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(enableSignatureDbMatching = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Show DB Match Tag on Detection Windows",
                        checked = settings.showDatabaseMatchOnLabel,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(showDatabaseMatchOnLabel = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Show Remaining Window Countdown (s)",
                        checked = settings.showWindowCountdownTimer,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(showWindowCountdownTimer = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Show IR & Lens Glint Crosshair Markers",
                        checked = settings.showIrAndGlintMarkers,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(showIrAndGlintMarkers = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Haptic/Audio Alert on Covert Camera or Bug Lock",
                        checked = settings.alertOnCovertDeviceLock,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(alertOnCovertDeviceLock = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Show 2D Bounding Boxes & Reticles",
                        checked = settings.showBoundingBoxes,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(showBoundingBoxes = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Show Confidence % on Screen Labels",
                        checked = settings.showConfidencePercentage,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(showConfidencePercentage = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Show Inspection Advice on Labels",
                        checked = settings.showInspectionAdviceOnScreen,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(showInspectionAdviceOnScreen = v) } }
                    )
                    AiSettingToggleRow(
                        label = "30 FPS Shape Profile & Motion Tracking",
                        checked = settings.enableOnDeviceMotionTracking,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(enableOnDeviceMotionTracking = v) } }
                    )
                    AiSettingToggleRow(
                        label = "Auto-Log HIGH/CRITICAL Detections to Cloud",
                        checked = settings.autoLogCriticalThreats,
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoLogCriticalThreats = v) } }
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(
                            onClick = onClearActiveWindows,
                            modifier = Modifier.testTag("ai_clear_windows_button")
                        ) {
                            Text("Clear Windows", color = ComposeColor(0xFFFCA5A5))
                        }
                        TextButton(
                            onClick = onResetSettings,
                            modifier = Modifier.testTag("ai_reset_defaults_button")
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reset Defaults")
                        }
                    }
                }
            }
        }

        // 5. Bottom Live Object Strip + Selected Object Detail & Manual Scan Trigger
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(ComposeColor(0xD9050912))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            selectedObject?.let { sel ->
                val selColor = DetectionColorCoding.colorForThreatLevel(sel.threatLevel)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ComposeColor(0xFF10192B),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, selColor, RoundedCornerShape(12.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${sel.objectName} (${sel.confidence}% • ${sel.threatLevel})",
                                style = MaterialTheme.typography.labelLarge,
                                color = selColor,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${sel.explanation} Action: ${sel.mitigationStep}",
                                style = MaterialTheme.typography.bodySmall,
                                color = ComposeColor.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = {
                                onLogDetectedObject(sel)
                                selectedObject = null
                            },
                            modifier = Modifier.testTag("log_selected_ai_object_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.BookmarkAdd,
                                contentDescription = "Log Object",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            // Long-Range Telephoto Optical/Digital Zoom Bar inside AI Window
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "LONG-RANGE ZOOM (${cameraZoomRatio.formatUs(1)}x):",
                    style = MaterialTheme.typography.labelSmall,
                    color = ComposeColor(0xFF94A3B8),
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val zoomPresets = remember(maxZoomRatio) {
                        DetectionWindowRetentionEngine.buildHardwareZoomPresets(maxZoomRatio)
                    }
                    zoomPresets.forEach { (zoomVal, label) ->
                        val isSelected = abs(cameraZoomRatio - zoomVal) < 0.15f
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) DetectionColorCoding.ModalityLensGlintCyan else ComposeColor(0xFF1E293B),
                            modifier = Modifier
                                .clickable { onSetCameraZoomRatio(zoomVal) }
                                .testTag("ai_window_zoom_${label}")
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) ComposeColor.Black else ComposeColor.White,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        coroutineScope.launch {
                            val bmp = captureLiveCameraFrame(
                                frameCaptureBuffer = frameCaptureBuffer,
                                previewView = previewViewRef,
                                viewportAspectRatio = currentViewportAspect,
                                useFrontCamera = currentUseFrontCamera
                            )
                            if (bmp != null) {
                                onTriggerAiFrameAnalysis(bmp, defaultRoomName, false)
                            }
                        }
                    },
                    enabled = aiScanState !is AiScanUiState.Analyzing && hasCameraPermission,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DetectionColorCoding.ModalityAiVisionViolet,
                        contentColor = ComposeColor.Black
                    ),
                    modifier = Modifier
                        .weight(1.25f)
                        .heightIn(min = 44.dp)
                        .testTag("ai_window_instant_scan_button")
                ) {
                    if (aiScanState is AiScanUiState.Analyzing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = ComposeColor.Black,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Detecting...", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    } else {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "Instant AI Refresh",
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Scan & Label", fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }

                OutlinedButton(
                    onClick = { showSettingsPanel = !showSettingsPanel },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(0.95f)
                        .heightIn(min = 44.dp)
                        .testTag("ai_window_bottom_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Configure AI Settings",
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Settings", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun AiSettingToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = ComposeColor(0xFFE2E8F0),
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
