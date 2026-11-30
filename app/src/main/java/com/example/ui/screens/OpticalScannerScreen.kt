package com.example.ui.screens

import com.example.util.formatUs

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.LensBlur
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.PathEffect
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
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ProximityDetectionState
import com.example.data.model.ScannerFilterMode
import com.example.ui.components.CameraXLivePreview
import com.example.ui.components.captureLiveCameraFrame
import com.example.ui.components.drawCameraDetectionHud
import com.example.ui.theme.ColorCodedDetectionBadge
import com.example.ui.theme.DetectionColorCoding
import com.example.ui.viewmodel.AiScanUiState
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DetectionWindowRetentionEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OpticalScannerScreen(
    useFrontCamera: Boolean,
    filterMode: ScannerFilterMode,
    cameraZoomRatio: Float = 1.0f,
    maxZoomRatio: Float = 5.0f,
    flashlightTorchEnabled: Boolean,
    strobeReflectionPulse: Boolean,
    irSensitivity: Float,
    glintThreshold: Float,
    opticalHotspots: List<OpticalAnomalyPoint>,
    liveOmniObjects: List<AiRecognizedDevice> = emptyList(),
    aiDetectorSettings: AiDetectorSettings = AiDetectorSettings(),
    activeSignaturesCount: Int = 32,
    aiScanState: AiScanUiState,
    isStaticScenePaused: Boolean = false,
    defaultRoomName: String,
    currentMagneticUt: Float,
    electronicSignatureSummary: String = "Baseline EM",
    activeRfSignalsCount: Int = 0,
    proximityState: ProximityDetectionState = ProximityDetectionState(),
    onToggleCameraLens: () -> Unit,
    onSetCameraZoomRatio: (Float) -> Unit = {},
    onMaxZoomRatioDetected: (Float) -> Unit = {},
    onSelectFilterMode: (ScannerFilterMode) -> Unit,
    onOpenAiCameraWindow: () -> Unit,
    onOpenDeviceDatabase: () -> Unit = {},
    onOpenSensorRadar: () -> Unit = {},
    onOpenProximitySonar: () -> Unit = {},
    onChangeRoomName: (String) -> Unit = {},
    onToggleTorch: () -> Unit,
    onToggleStrobePulse: () -> Unit,
    onIrSensitivityChanged: (Float) -> Unit,
    onGlintThresholdChanged: (Float) -> Unit,
    onUpdateAiSettings: ((AiDetectorSettings) -> AiDetectorSettings) -> Unit = {},
    onHotspotsDetected: (List<OpticalAnomalyPoint>) -> Unit,
    onUpdateShapeProfileTracks: (List<AiRecognizedDevice>) -> Unit = {},
    onRunAiRecognition: (Bitmap, String, Boolean) -> Unit,
    onClearAiState: () -> Unit,
    onLogOpticalDetection: (title: String, detectionType: String, threatLevel: String, summary: String, notes: String) -> Unit
) {
    val context = LocalContext.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var activeCamera by remember { mutableStateOf<Camera?>(null) }
    var strobePhaseOn by remember { mutableStateOf(false) }
    var showCalibrationDrawer by rememberSaveable { mutableStateOf(false) }
    var showRoomPickerDialog by remember { mutableStateOf(false) }
    var selectedTarget by remember { mutableStateOf<AiRecognizedDevice?>(null) }
    var viewportAspectRatio by remember { mutableFloatStateOf(0.8f) }
    val frameCaptureBuffer = remember { CameraFrameCaptureBuffer() }
    val coroutineScope = rememberCoroutineScope()

    val isLiveScanRunning = aiDetectorSettings.isContinuousLiveEnabled &&
        aiDetectorSettings.cadenceMode != AiScanCadenceMode.MANUAL_ONLY

    // Latest state refs for long-lived coroutines, gesture handlers, and CameraX analyzers
    val currentAiScanState by rememberUpdatedState(aiScanState)
    val currentFilterMode by rememberUpdatedState(filterMode)
    val currentUseFrontCamera by rememberUpdatedState(useFrontCamera)
    val currentViewportAspect by rememberUpdatedState(viewportAspectRatio)
    val currentOnRunAiRecognition by rememberUpdatedState(onRunAiRecognition)
    val currentZoomRatio by rememberUpdatedState(cameraZoomRatio)
    val currentMaxZoomRatio by rememberUpdatedState(maxZoomRatio)
    val currentOnSetZoomRatio by rememberUpdatedState(onSetCameraZoomRatio)
    val currentOnMaxZoomRatioDetected by rememberUpdatedState(onMaxZoomRatioDetected)

    // Apply Rear-Camera Long-Range Optical/Digital Zoom Ratio clamped to active hardware capability
    LaunchedEffect(cameraZoomRatio, maxZoomRatio, activeCamera) {
        val safeMax = maxZoomRatio.coerceIn(1.0f, 10.0f)
        val clampedZoom = cameraZoomRatio.coerceIn(1.0f, safeMax)
        try {
            activeCamera?.cameraControl?.setZoomRatio(clampedZoom)
        } catch (_: Exception) {
            try {
                val denom = (safeMax - 1.0f).coerceAtLeast(0.01f)
                val linear = ((clampedZoom - 1.0f) / denom).coerceIn(0f, 1f)
                activeCamera?.cameraControl?.setLinearZoom(linear)
            } catch (_: Exception) {}
        }
    }

    // Continuous Real-Time Multi-Signature AI Vision Loop using shared real-frame capture
    LaunchedEffect(isLiveScanRunning, aiDetectorSettings.cadenceMode, hasCameraPermission, defaultRoomName) {
        if (!isLiveScanRunning || !hasCameraPermission) return@LaunchedEffect
        delay(800L)
        while (isLiveScanRunning) {
            if (currentAiScanState !is AiScanUiState.Analyzing) {
                val captured = captureLiveCameraFrame(
                    frameCaptureBuffer = frameCaptureBuffer,
                    previewView = previewViewRef,
                    viewportAspectRatio = currentViewportAspect,
                    useFrontCamera = currentUseFrontCamera
                )
                if (captured != null) {
                    currentOnRunAiRecognition(captured, defaultRoomName, true)
                }
            }
            delay(aiDetectorSettings.cadenceMode.intervalMs.coerceAtLeast(2500L))
        }
    }

    // Strobe pulse effect for catching retro-reflective pinhole camera lenses at range
    LaunchedEffect(strobeReflectionPulse, flashlightTorchEnabled, useFrontCamera, activeCamera) {
        if (strobeReflectionPulse) {
            while (true) {
                strobePhaseOn = !strobePhaseOn
                if (!useFrontCamera) {
                    try {
                        activeCamera?.cameraControl?.enableTorch(strobePhaseOn)
                    } catch (_: Exception) {}
                }
                delay(220L)
            }
        } else {
            strobePhaseOn = false
            try {
                activeCamera?.cameraControl?.enableTorch(flashlightTorchEnabled && !useFrontCamera)
            } catch (_: Exception) {}
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "hud_sweep")
    val radarSweepY by infiniteTransition.animateFloat(
        initialValue = 0.05f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "radar_line"
    )

    // Respect ViewModel's window-duration-filtered liveOmniObjects directly so expired windows clear cleanly
    val displayedDevices = liveOmniObjects

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Clean Two-Row Top Header (No Crushed/Truncated Text on Narrow Phones!)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (useFrontCamera) "Front Camera Scanner" else "Rear Live Detector",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier
                            .clickable { showRoomPickerDialog = true }
                            .testTag("quick_room_selector_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Place,
                                contentDescription = "Change Inspection Room",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = defaultRoomName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 115.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = DetectionColorCoding.ModalityAiVisionViolet.copy(alpha = 0.2f),
                        modifier = Modifier
                            .clickable { onOpenDeviceDatabase() }
                            .testTag("open_db_header_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = "Open Visual Signature Database",
                                tint = DetectionColorCoding.ModalityAiVisionViolet,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "DB ($activeSignaturesCount)",
                                style = MaterialTheme.typography.labelSmall,
                                color = DetectionColorCoding.ModalityAiVisionViolet,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // Dedicated Full-Width Quick Camera Controls Row (48dp touch targets, never squeezes title)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        onUpdateAiSettings { current ->
                            val currentlyRunning = current.isContinuousLiveEnabled &&
                                current.cadenceMode != AiScanCadenceMode.MANUAL_ONLY
                            if (currentlyRunning) {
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
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isLiveScanRunning) DetectionColorCoding.ThresholdSafeEmerald.copy(alpha = 0.18f)
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .testTag("toggle_auto_omni_scan_button")
                ) {
                    Icon(
                        imageVector = if (isLiveScanRunning) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isLiveScanRunning) "Pause Live AI Detection" else "Resume Live AI Detection",
                        tint = if (isLiveScanRunning) DetectionColorCoding.ThresholdSafeEmerald
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = onToggleCameraLens,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .testTag("switch_camera_lens_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Cameraswitch,
                        contentDescription = "Switch Front/Back Camera",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                IconButton(
                    onClick = onToggleTorch,
                    enabled = !useFrontCamera,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (flashlightTorchEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .testTag("toggle_torch_button")
                ) {
                    Icon(
                        imageVector = if (flashlightTorchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        contentDescription = "Toggle Flashlight",
                        tint = if (flashlightTorchEnabled) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = onToggleStrobePulse,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (strobeReflectionPulse) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .testTag("toggle_lens_strobe_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Flare,
                        contentDescription = "Toggle Lens Glint Strobe",
                        tint = if (strobeReflectionPulse) MaterialTheme.colorScheme.onTertiary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = { showCalibrationDrawer = !showCalibrationDrawer },
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (showCalibrationDrawer) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .testTag("toggle_sensor_calibration_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Tune Sensor & AI Window Settings",
                        tint = if (showCalibrationDrawer) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 2. Spacious Live Viewfinder with Pinch-to-Zoom & Accurate Multi-Signature Reticles
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(450.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(ComposeColor(0xFF05080F))
                .border(
                    width = 1.5.dp,
                    color = when (filterMode) {
                        ScannerFilterMode.OMNI_ELECTRONICS -> DetectionColorCoding.ModalityLensGlintCyan
                        ScannerFilterMode.IR_THERMAL -> ComposeColor(0xFF10B981)
                        ScannerFilterMode.LENS_REFLECTION -> ComposeColor(0xFF00E5FF)
                        ScannerFilterMode.NIGHT_COVERT -> ComposeColor(0xFFFF2E54)
                        ScannerFilterMode.AI_OBJECT_DETECTOR -> DetectionColorCoding.ModalityAiVisionViolet
                        ScannerFilterMode.NATURAL -> MaterialTheme.colorScheme.outline
                    },
                    shape = RoundedCornerShape(20.dp)
                )
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoomChange, _ ->
                        if (abs(zoomChange - 1f) > 0.01f) {
                            currentOnSetZoomRatio(
                                (currentZoomRatio * zoomChange).coerceIn(1.0f, currentMaxZoomRatio.coerceIn(1.0f, 10.0f))
                            )
                        }
                    }
                }
        ) {
            val density = LocalDensity.current
            val viewWidthPx = with(density) { maxWidth.toPx() }
            val viewHeightPx = with(density) { maxHeight.toPx() }
            val computedAspect = (viewWidthPx / viewHeightPx.coerceAtLeast(1f)).coerceIn(0.3f, 3.0f)
            LaunchedEffect(computedAspect) {
                viewportAspectRatio = computedAspect
            }

            if (hasCameraPermission) {
                CameraXLivePreview(
                    useFrontCamera = useFrontCamera,
                    flashlightTorchEnabled = flashlightTorchEnabled,
                    strobeReflectionPulse = strobeReflectionPulse,
                    strobePhaseOn = strobePhaseOn,
                    isReflectionMode = filterMode == ScannerFilterMode.LENS_REFLECTION,
                    irSensitivity = irSensitivity,
                    glintThreshold = glintThreshold,
                    roomName = defaultRoomName,
                    cameraZoomRatio = cameraZoomRatio,
                    viewportAspectRatio = viewportAspectRatio,
                    enableMotionTracking = aiDetectorSettings.enableOnDeviceMotionTracking,
                    frameCaptureBuffer = frameCaptureBuffer,
                    onPreviewViewReady = { previewViewRef = it },
                    onCameraBound = { activeCamera = it },
                    onMaxZoomRatioDetected = onMaxZoomRatioDetected,
                    onHotspotsDetected = onHotspotsDetected,
                    onMotionTracksDetected = onUpdateShapeProfileTracks
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Visibility,
                        contentDescription = "Camera Access Needed",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Allow Camera Access to Scan Room Devices",
                        style = MaterialTheme.typography.titleMedium,
                        color = ComposeColor.White
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier.testTag("grant_camera_permission_button")
                    ) {
                        Text("Enable Camera")
                    }
                }
            }

            // Canvas Overlay: Optical Filter Tint, Grid, Pinpoint Glint/IR Reticles & Shape Bounding Boxes
            ComposeCanvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                when (filterMode) {
                    ScannerFilterMode.IR_THERMAL -> drawRect(color = ComposeColor(0x3400FF88))
                    ScannerFilterMode.LENS_REFLECTION -> {
                        drawRect(color = ComposeColor(0x3B001A33))
                        if (strobePhaseOn) {
                            drawRect(
                                color = ComposeColor.White.copy(alpha = 0.85f),
                                style = Stroke(width = 16.dp.toPx())
                            )
                        }
                    }
                    ScannerFilterMode.NIGHT_COVERT -> drawRect(color = ComposeColor(0x52FF002B))
                    ScannerFilterMode.OMNI_ELECTRONICS -> {
                        if (strobePhaseOn) {
                            drawRect(
                                color = ComposeColor(0xFF00E5FF).copy(alpha = 0.72f),
                                style = Stroke(width = 12.dp.toPx())
                            )
                        }
                    }
                    ScannerFilterMode.AI_OBJECT_DETECTOR,
                    ScannerFilterMode.NATURAL -> Unit
                }

                val gridColor = when (filterMode) {
                    ScannerFilterMode.NIGHT_COVERT -> ComposeColor(0xFFFF2E54).copy(alpha = 0.24f)
                    ScannerFilterMode.IR_THERMAL -> ComposeColor(0xFF10B981).copy(alpha = 0.24f)
                    else -> ComposeColor(0xFF00E5FF).copy(alpha = 0.22f)
                }

                val thirdW = w / 3f
                val thirdH = h / 3f
                for (i in 1..2) {
                    drawLine(gridColor, Offset(thirdW * i, 0f), Offset(thirdW * i, h), strokeWidth = 1f)
                    drawLine(gridColor, Offset(0f, thirdH * i), Offset(w, thirdH * i), strokeWidth = 1f)
                }

                val scanY = h * radarSweepY
                drawLine(
                    color = gridColor.copy(alpha = 0.65f),
                    start = Offset(0f, scanY),
                    end = Offset(w, scanY),
                    strokeWidth = 1.5f
                )

                drawCircle(
                    color = gridColor.copy(alpha = 0.55f),
                    radius = min(w, h) * 0.13f,
                    center = Offset(w / 2f, h / 2f),
                    style = Stroke(
                        width = 1.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    )
                )

                drawCameraDetectionHud(
                    opticalHotspots = opticalHotspots,
                    detectedDevices = displayedDevices,
                    settings = aiDetectorSettings,
                    topSafePx = 44f,
                    bottomSafePx = 105f
                )
            }

            // Crisp, Tap-to-Inspect On-Screen Floating Labels with Anti-Collision Vertical Stagger & Window Timer
            val placedLabelYs = mutableListOf<Int>()
            displayedDevices.take(4).forEachIndexed { idx, dev ->
                val badgeColor = DetectionColorCoding.colorForThreatLevel(dev.threatLevel)
                val xPx = (dev.boxXMin * viewWidthPx).roundToInt()
                    .coerceIn(12, (viewWidthPx - 205f).roundToInt().coerceAtLeast(12))
                var yPx = (dev.boxYMin * viewHeightPx).roundToInt()
                    .coerceIn(46, (viewHeightPx - 165f).roundToInt().coerceAtLeast(46))
                for (prevY in placedLabelYs) {
                    if (abs(yPx - prevY) < 62) {
                        yPx = (prevY + 66).coerceAtMost((viewHeightPx - 155f).roundToInt().coerceAtLeast(46))
                    }
                }
                placedLabelYs.add(yPx)

                Column(
                    modifier = Modifier
                        .offset { IntOffset(xPx, yPx) }
                        .widthIn(max = 220.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ComposeColor(0xE0070D19))
                        .border(1.2.dp, badgeColor, RoundedCornerShape(10.dp))
                        .clickable { selectedTarget = dev }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                        .testTag("omni_viewfinder_label_$idx")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(badgeColor)
                        )
                        Text(
                            text = buildString {
                                append(dev.objectName)
                                if (aiDetectorSettings.showConfidencePercentage) append(" • ${dev.confidence}%")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = ComposeColor.White,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (aiDetectorSettings.showWindowCountdownTimer) {
                            val timerLabel = if (aiDetectorSettings.keepWindowsUntilCleared) "∞"
                            else "${dev.remainingWindowSec ?: aiDetectorSettings.detectionWindowDurationSec.toInt()}s"
                            Text(
                                text = timerLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = DetectionColorCoding.ModalityLensGlintCyan,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Text(
                        text = buildString {
                            when (dev.deviceCategory) {
                                "SECURITY_CAMERA" -> append("SECURITY CAM • ")
                                "HIDDEN_CAMERA" -> append("HIDDEN CAM • ")
                                "LISTENING_DEVICE" -> append("AUDIO BUG • ")
                            }
                            if (aiDetectorSettings.showDatabaseMatchOnLabel && dev.matchedSignatureId != null) {
                                append("DB • ")
                            }
                            append("~${dev.estimatedRangeMeters.formatUs(1)}m")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Top Viewfinder Status Pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(ComposeColor.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    aiScanState is AiScanUiState.Error -> MaterialTheme.colorScheme.error
                                    aiScanState is AiScanUiState.Analyzing -> DetectionColorCoding.ModalityAiVisionViolet
                                    isLiveScanRunning -> DetectionColorCoding.ThresholdSafeEmerald
                                    else -> DetectionColorCoding.ThresholdCautionAmber
                                }
                            )
                    )
                    Text(
                        text = when {
                            aiScanState is AiScanUiState.Analyzing -> "AI Analyzing..."
                            aiScanState is AiScanUiState.Error -> "AI Scan Error"
                            isLiveScanRunning && isStaticScenePaused -> "Static • Move to Scan"
                            isLiveScanRunning && strobeReflectionPulse -> "Strobe Diff • ${cameraZoomRatio.formatUs(1)}x"
                            isLiveScanRunning -> "Live AI • ${cameraZoomRatio.formatUs(1)}x"
                            aiDetectorSettings.cadenceMode == AiScanCadenceMode.MANUAL_ONLY -> "Manual • ${cameraZoomRatio.formatUs(1)}x"
                            else -> "Paused • ${cameraZoomRatio.formatUs(1)}x"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (aiScanState is AiScanUiState.Error) MaterialTheme.colorScheme.error else ComposeColor.White,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(ComposeColor.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    val (statusText, statusColor) = when {
                        displayedDevices.isNotEmpty() -> {
                            val n = displayedDevices.size
                            "$n Target${if (n == 1) "" else "s"} Locked" to DetectionColorCoding.colorForThreatLevel(displayedDevices.first().threatLevel)
                        }
                        opticalHotspots.isNotEmpty() -> {
                            val n = opticalHotspots.size
                            "$n Optical Cue${if (n == 1) "" else "s"}" to DetectionColorCoding.ModalityLensGlintCyan
                        }
                        aiScanState is AiScanUiState.Error -> "AI Offline / Retry" to MaterialTheme.colorScheme.error
                        aiScanState is AiScanUiState.Success -> "Clear • No Cameras" to DetectionColorCoding.ThresholdSafeEmerald
                        else -> "Scanning room..." to ComposeColor(0xFFCBD5E1)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Stacked Bottom Viewfinder Controls (Zoom Bar + Single-Line Action Bar — Zero Overlap, Zero Vertical Text Wrapping!)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Long-Range Zoom Bar (Pinch or Tap 1x / 2x / 3.5x / 5x)
                Row(
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(ComposeColor.Black.copy(alpha = 0.78f))
                        .border(1.dp, ComposeColor(0xFF334155), RoundedCornerShape(20.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.ZoomIn,
                        contentDescription = "Range Zoom",
                        tint = ComposeColor(0xFF00E5FF),
                        modifier = Modifier.size(16.dp)
                    )
                    val zoomPresets = remember(maxZoomRatio) {
                        DetectionWindowRetentionEngine.buildHardwareZoomPresets(maxZoomRatio)
                    }
                    zoomPresets.forEach { (zoomVal, zoomLabel) ->
                        val isSelected = abs(cameraZoomRatio - zoomVal) < 0.25f
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) ComposeColor(0xFF00E5FF) else ComposeColor.Transparent)
                                .clickable { onSetCameraZoomRatio(zoomVal) }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .testTag("camera_zoom_${zoomVal}x")
                        ) {
                            Text(
                                text = zoomLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) ComposeColor.Black else ComposeColor.White,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // Clean Bottom Viewfinder Action Bar — Proportional Weights & Compact Padding Prevent Wrapping
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ComposeColor.Black.copy(alpha = 0.84f))
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                val captured = captureLiveCameraFrame(
                                    frameCaptureBuffer = frameCaptureBuffer,
                                    previewView = previewViewRef,
                                    viewportAspectRatio = currentViewportAspect,
                                    useFrontCamera = currentUseFrontCamera
                                )
                                if (captured != null) {
                                    onRunAiRecognition(captured, defaultRoomName, false)
                                }
                            }
                        },
                        enabled = aiScanState !is AiScanUiState.Analyzing && hasCameraPermission,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1.22f)
                            .heightIn(min = 44.dp)
                            .testTag("instant_omni_scan_button")
                    ) {
                        if (aiScanState is AiScanUiState.Analyzing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Scanning...",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = "Identify Devices Now",
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Identify",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Button(
                        onClick = onOpenAiCameraWindow,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DetectionColorCoding.ModalityAiVisionViolet,
                            contentColor = ComposeColor.Black
                        ),
                        modifier = Modifier
                            .weight(1.05f)
                            .heightIn(min = 44.dp)
                            .testTag("ai_object_recognition_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Fullscreen,
                            contentDescription = "Open Full-Screen HUD",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Full HUD",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val isReflect = filterMode == ScannerFilterMode.LENS_REFLECTION
                            val detType = if (isReflect) "LENS_REFLECTION" else "OPTICAL_IR"
                            val title = if (displayedDevices.isNotEmpty()) {
                                "Detected: ${displayedDevices.first().objectName}"
                            } else if (isReflect) {
                                "Lens Glint (${cameraZoomRatio.formatUs(1)}x)"
                            } else {
                                "IR / Electronic Anomaly (${cameraZoomRatio.formatUs(1)}x)"
                            }
                            onLogOpticalDetection(
                                title,
                                detType,
                                if (opticalHotspots.size >= 2 || displayedDevices.any { it.threatLevel == "HIGH" || it.threatLevel == "CRITICAL" }) "HIGH" else "MEDIUM",
                                "Mode: ${filterMode.label} | Zoom: ${cameraZoomRatio.formatUs(1)}x | Locks: ${displayedDevices.size + opticalHotspots.size}",
                                "Recorded during live rear-camera sweep in $defaultRoomName."
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(0.85f)
                            .heightIn(min = 44.dp)
                            .testTag("log_optical_anomaly_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.BookmarkAdd,
                            contentDescription = "Save Finding",
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Save",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 3. Tap-to-Inspect Quick Detail Card (appears when user taps a floating label)
        AnimatedVisibility(visible = selectedTarget != null) {
            selectedTarget?.let { target ->
                AiDeviceResultCard(
                    device = target,
                    onDismiss = { selectedTarget = null },
                    onSaveToDossier = {
                        onLogOpticalDetection(
                            "Detected: ${target.objectName}",
                            "AI_OBJECT",
                            target.threatLevel,
                            "EM: ${target.electronicSignature} | Shape: ${target.shapeProfile} | ~${target.estimatedRangeMeters.formatUs(1)}m",
                            "IR: ${target.irSignalStatus} | Glint: ${target.glintSignature}. ${target.explanation} Verify: ${target.mitigationStep}"
                        )
                        selectedTarget = null
                    }
                )
            }
        }

        // 4. Compact 2x2 Live 4-Pillar Signature Tiles (tappable!)
        val glintCount = opticalHotspots.count { it.signatureKind == "CAMERA_GLINT" }
        val irCount = opticalHotspots.count { it.signatureKind == "IR_SIGNAL" }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SignatureTile(
                title = "Electronics & RF",
                value = "${currentMagneticUt.formatUs(1)} µT • $activeRfSignalsCount RF",
                isActive = currentMagneticUt >= 68f || activeRfSignalsCount > 0,
                accentColor = DetectionColorCoding.ModalityMagneticGold,
                onClick = onOpenSensorRadar,
                modifier = Modifier.weight(1f)
            )
            SignatureTile(
                title = "Lens Glint",
                value = if (glintCount > 0) "$glintCount Specular Lock${if (glintCount > 1) "s" else ""}" else "Clear",
                isActive = glintCount > 0,
                accentColor = DetectionColorCoding.ModalityLensGlintCyan,
                onClick = { onSelectFilterMode(ScannerFilterMode.LENS_REFLECTION) },
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SignatureTile(
                title = "Infrared (IR)",
                value = if (irCount > 0) "$irCount Emitter${if (irCount > 1) "s" else ""} Locked" else "No IR",
                isActive = irCount > 0,
                accentColor = DetectionColorCoding.ModalityOpticalIrPink,
                onClick = { onSelectFilterMode(ScannerFilterMode.IR_THERMAL) },
                modifier = Modifier.weight(1f)
            )
            SignatureTile(
                title = "AI Vision",
                value = when {
                    displayedDevices.isNotEmpty() -> "${displayedDevices.size} Camera/Target${if (displayedDevices.size > 1) "s" else ""}"
                    aiScanState is AiScanUiState.Error -> "AI Error — Tap HUD"
                    aiScanState is AiScanUiState.Analyzing -> "Analyzing Frame..."
                    aiScanState is AiScanUiState.Success -> "Clear (0 detected)"
                    else -> "Ready to Scan"
                },
                isActive = displayedDevices.isNotEmpty(),
                accentColor = if (aiScanState is AiScanUiState.Error) MaterialTheme.colorScheme.error else DetectionColorCoding.ModalityAiVisionViolet,
                onClick = { onOpenAiCameraWindow() },
                modifier = Modifier.weight(1f)
            )
        }
        val proxValueText = when {
            proximityState.isAnomalyDetected ->
                "ALERT ${proximityState.fluctuationScore}/100 • ${proximityState.ambientLux.toInt()} lx • Tap for Sonar"
            proximityState.isProximityNear ->
                "NEAR • ${proximityState.ambientLux.toInt()} lx • Flux ${proximityState.fluctuationScore}/100"
            else ->
                "${proximityState.ambientLux.toInt()} lx • Flux ${proximityState.fluctuationScore}/100 • Tap for Sonar"
        }
        SignatureTile(
            title = "Light & Ultrasonic Proximity",
            value = proxValueText,
            isActive = proximityState.isAnomalyDetected || proximityState.isProximityNear,
            accentColor = if (proximityState.isAnomalyDetected) {
                DetectionColorCoding.colorForProximitySignature(proximityState.signature)
            } else {
                DetectionColorCoding.ModalityProximitySonarBlue
            },
            onClick = onOpenProximitySonar,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("optical_proximity_quick_jump_tile")
        )

        // 5. Simple Filter Mode Chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(ScannerFilterMode.entries) { mode ->
                val selected = mode == filterMode
                val isAiMode = mode == ScannerFilterMode.AI_OBJECT_DETECTOR
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (isAiMode) onOpenAiCameraWindow() else onSelectFilterMode(mode)
                    },
                    label = {
                        Text(
                            text = when (mode) {
                                ScannerFilterMode.OMNI_ELECTRONICS -> "All-in-One"
                                ScannerFilterMode.IR_THERMAL -> "IR Night"
                                ScannerFilterMode.LENS_REFLECTION -> "Lens Glint"
                                ScannerFilterMode.AI_OBJECT_DETECTOR -> "Full HUD"
                                ScannerFilterMode.NIGHT_COVERT -> "Stealth Red"
                                ScannerFilterMode.NATURAL -> "Natural"
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isAiMode) Icons.Default.AutoAwesome else Icons.Default.LensBlur,
                            contentDescription = mode.label,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = if (isAiMode) DetectionColorCoding.ModalityAiVisionViolet else MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = if (isAiMode) ComposeColor.Black else MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    modifier = Modifier.testTag("filter_mode_${mode.name.lowercase()}")
                )
            }
        }

        // 6. Collapsible Calibration & Sensor Tuning Card (Hidden by default for clean UI)
        val (irTierColor, irTierLabel) = DetectionColorCoding.evaluateOpticalThreshold(irSensitivity, isGlintMode = false)
        val (glintTierColor, glintTierLabel) = DetectionColorCoding.evaluateOpticalThreshold(glintThreshold, isGlintMode = true)

        AnimatedVisibility(visible = showCalibrationDrawer) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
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
                            text = "Optical & AI Identifier Tuning",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        IconButton(
                            onClick = { showCalibrationDrawer = false },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close Tuning")
                        }
                    }

                    // On-Screen Detection Window Duration Control right in Quick Tuning Drawer!
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Detection Window Duration", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (aiDetectorSettings.keepWindowsUntilCleared) "Sticky (∞)"
                            else "${aiDetectorSettings.detectionWindowDurationSec.roundToInt()} sec",
                            style = MaterialTheme.typography.labelMedium,
                            color = DetectionColorCoding.ModalityLensGlintCyan,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Slider(
                        value = aiDetectorSettings.detectionWindowDurationSec.coerceIn(2f, 30f),
                        onValueChange = { sec ->
                            onUpdateAiSettings {
                                it.copy(
                                    detectionWindowDurationSec = sec.roundToInt().toFloat(),
                                    keepWindowsUntilCleared = false
                                )
                            }
                        },
                        valueRange = 2f..30f,
                        enabled = !aiDetectorSettings.keepWindowsUntilCleared,
                        modifier = Modifier.testTag("quick_window_duration_slider")
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(3f to "3s", 6f to "6s", 10f to "10s", 20f to "20s").forEach { (sec, label) ->
                            FilterChip(
                                selected = !aiDetectorSettings.keepWindowsUntilCleared && abs(aiDetectorSettings.detectionWindowDurationSec - sec) < 0.6f,
                                onClick = {
                                    onUpdateAiSettings {
                                        it.copy(detectionWindowDurationSec = sec, keepWindowsUntilCleared = false)
                                    }
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                        FilterChip(
                            selected = aiDetectorSettings.keepWindowsUntilCleared,
                            onClick = {
                                onUpdateAiSettings { it.copy(keepWindowsUntilCleared = !it.keepWindowsUntilCleared) }
                            },
                            label = { Text("Sticky ∞", style = MaterialTheme.typography.labelSmall) }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Use Visual Signature DB ($activeSignaturesCount)", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = aiDetectorSettings.enableSignatureDbMatching,
                            onCheckedChange = { enabled ->
                                onUpdateAiSettings { it.copy(enableSignatureDbMatching = enabled) }
                            }
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AiDetectionTargetFilter.entries.forEach { target ->
                            FilterChip(
                                selected = aiDetectorSettings.targetFilter == target,
                                onClick = { onUpdateAiSettings { it.copy(targetFilter = target) } },
                                label = { Text(target.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("IR Signal Sensitivity", style = MaterialTheme.typography.bodyMedium)
                        Text(irTierLabel, style = MaterialTheme.typography.labelSmall, color = irTierColor, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = irSensitivity.coerceIn(0f, 1f),
                        onValueChange = onIrSensitivityChanged,
                        valueRange = 0.0f..1.0f,
                        modifier = Modifier.testTag("ir_sensitivity_slider")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Lens Glint Sensitivity", style = MaterialTheme.typography.bodyMedium)
                        Text(glintTierLabel, style = MaterialTheme.typography.labelSmall, color = glintTierColor, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = glintThreshold.coerceIn(0f, 1f),
                        onValueChange = onGlintThresholdChanged,
                        valueRange = 0.0f..1.0f,
                        modifier = Modifier.testTag("glint_threshold_slider")
                    )

                    TextButton(
                        onClick = onOpenAiCameraWindow,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Open Full AI Identifier Settings →")
                    }
                }
            }
        }

        // 7. Live Detected Devices Summary Drawer
        AnimatedVisibility(visible = displayedDevices.isNotEmpty() || aiScanState is AiScanUiState.Error) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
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
                            text = "Detected Objects (${displayedDevices.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        IconButton(
                            onClick = onClearAiState,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Clear Detections")
                        }
                    }

                    if (aiScanState is AiScanUiState.Error) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = aiScanState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (aiScanState is AiScanUiState.Success && aiScanState.summary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = aiScanState.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (displayedDevices.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        displayedDevices.forEach { device ->
                            AiDeviceResultCard(
                                device = device,
                                onDismiss = null,
                                onSaveToDossier = {
                                    onLogOpticalDetection(
                                        "Detected: ${device.objectName}",
                                        "AI_OBJECT",
                                        device.threatLevel,
                                        "EM: ${device.electronicSignature} | Shape: ${device.shapeProfile} | ~${device.estimatedRangeMeters.formatUs(1)}m",
                                        "IR: ${device.irSignalStatus} | Glint: ${device.glintSignature}. ${device.explanation} Verify: ${device.mitigationStep}"
                                    )
                                }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
    }

    if (showRoomPickerDialog) {
        QuickRoomPickerDialog(
            currentRoom = defaultRoomName,
            onDismiss = { showRoomPickerDialog = false },
            onSelectRoom = { chosen ->
                onChangeRoomName(chosen)
                showRoomPickerDialog = false
            }
        )
    }
}

@Composable
private fun SignatureTile(
    title: String,
    value: String,
    isActive: Boolean,
    accentColor: ComposeColor,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isActive) accentColor.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.surface
            )
            .border(
                width = 1.dp,
                color = if (isActive) accentColor.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f))
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiDeviceResultCard(
    device: AiRecognizedDevice,
    onDismiss: (() -> Unit)?,
    onSaveToDossier: () -> Unit
) {
    val threatColor = DetectionColorCoding.colorForThreatLevel(device.threatLevel)
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, threatColor.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = device.objectName,
                    style = MaterialTheme.typography.titleMedium,
                    color = threatColor,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${device.threatLevel} • ${device.confidence}% • ~${device.estimatedRangeMeters.formatUs(1)}m",
                    style = MaterialTheme.typography.labelSmall,
                    color = threatColor,
                    fontWeight = FontWeight.Bold
                )
                if (onDismiss != null) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close Details", modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            ColorCodedDetectionBadge(
                detectionType = "AI_OBJECT",
                threatLevel = device.threatLevel
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SignatureDetailPill("EM: ${device.electronicSignature}", DetectionColorCoding.ModalityMagneticGold)
                SignatureDetailPill("Shape: ${device.shapeProfile}", DetectionColorCoding.ModalityAiVisionViolet)
                SignatureDetailPill("Glint: ${device.glintSignature}", DetectionColorCoding.ModalityLensGlintCyan)
                SignatureDetailPill("IR: ${device.irSignalStatus}", DetectionColorCoding.ModalityOpticalIrPink)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = device.explanation,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Next Step: ${device.mitigationStep}",
                style = MaterialTheme.typography.bodySmall,
                color = DetectionColorCoding.ThresholdSafeEmerald
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onSaveToDossier,
                modifier = Modifier.align(Alignment.End)
            ) {
                Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Save to Report", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun SignatureDetailPill(text: String, color: ComposeColor) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickRoomPickerDialog(
    currentRoom: String,
    onDismiss: () -> Unit,
    onSelectRoom: (String) -> Unit
) {
    var customRoom by remember { mutableStateOf(currentRoom) }
    val presets = listOf(
        "Bedroom Inspection",
        "Bathroom / Mirror",
        "Hotel Desk & Outlets",
        "Living Room",
        "Conference Room",
        "Office Entryway"
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Inspection Room") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presets.forEach { preset ->
                        FilterChip(
                            selected = customRoom == preset,
                            onClick = { onSelectRoom(preset) },
                            label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                OutlinedTextField(
                    value = customRoom,
                    onValueChange = { customRoom = it },
                    label = { Text("Custom Room Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = customRoom.trim()
                    if (trimmed.isNotEmpty()) onSelectRoom(trimmed) else onDismiss()
                }
            ) {
                Text("Set Room")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
