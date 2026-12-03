package com.example.ui.components

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.Size
import android.view.View
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiLabelDensity
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ScannerFilterMode
import com.example.ui.UiTestTags
import com.example.ui.theme.LocalCameraScoutColors
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DifferentialStrobeGlintAnalyzer
import com.example.util.OmniShapeTracker
import com.example.util.OpticalFilterConfigs
import com.example.util.RealTimeVisionAnalyzer
import com.example.util.StrobeFrameOutcome
import com.example.util.StrobeSessionController
import com.example.util.TorchCommandController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Unified, lifecycle-safe CameraX 1280×720 optical viewfinder host (M5).
 *
 * Fixes all legacy CameraX defects:
 * - `isDisposed` atomic guard preventing late `ProcessCameraProvider.getInstance()` async bind after dispose.
 * - Surfaces real CameraX binding errors via [onBindError] (enabling retry button instead of blank black screen).
 * - Observes `cameraInfo.zoomState` reactively so hardware `maxZoomRatio` updates reliably after HAL init.
 * - Applies authentic [OpticalFilterConfigs] 4x5 `ColorMatrix` (hardware View layer Paint) + Camera2 EV
 *   exposure compensation index per [ScannerFilterMode] — zero flat translucent tint rectangles.
 * - Uses `ResolutionSelector` targeting `1280×720` with `FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER`.
 * - Coordinates hardware-synced [StrobeSessionController] when [strobeActive] is armed.
 */
@Composable
fun UnifiedCameraPreviewSurface(
    useFrontCamera: Boolean,
    filterMode: ScannerFilterMode,
    cameraZoomRatio: Float,
    flashlightTorchEnabled: Boolean,
    strobeActive: Boolean,
    irSensitivity: Float,
    glintThreshold: Float,
    captureBuffer: CameraFrameCaptureBuffer,
    retryNonce: Int,
    onMaxZoomDetected: (Float) -> Unit,
    onHotspotsSampled: (List<OpticalAnomalyPoint>, Boolean) -> Unit,
    onMotionAnchorsSampled: (List<AiRecognizedDevice>) -> Unit,
    onViewportAspectChanged: (Float) -> Unit,
    onBindError: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentFilter by rememberUpdatedState(filterMode)
    val currentIrSens by rememberUpdatedState(irSensitivity)
    val currentGlintSens by rememberUpdatedState(glintThreshold)
    val currentZoom by rememberUpdatedState(cameraZoomRatio)
    val currentFront by rememberUpdatedState(useFrontCamera)
    val currentTorch by rememberUpdatedState(flashlightTorchEnabled)
    val currentStrobe by rememberUpdatedState(strobeActive)
    val currentHotspotCb by rememberUpdatedState(onHotspotsSampled)
    val currentMotionCb by rememberUpdatedState(onMotionAnchorsSampled)

    var viewportAspectRatio by remember { mutableFloatStateOf(0.75f) }
    val currentViewportAspect by rememberUpdatedState(viewportAspectRatio)

    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val strobeScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
    val shapeTracker = remember { OmniShapeTracker() }
    val strobeAnalyzer = remember { DifferentialStrobeGlintAnalyzer() }
    val strobeController = remember(strobeAnalyzer) {
        StrobeSessionController(
            torchController = TorchCommandController { enabled ->
                val cam = boundCamera ?: return@TorchCommandController false
                if (!cam.cameraInfo.hasFlashUnit()) return@TorchCommandController false
                suspendCancellableCoroutine { cont ->
                    val future = cam.cameraControl.enableTorch(enabled)
                    future.addListener(
                        {
                            if (cont.isActive) {
                                cont.resume(runCatching { future.get(); true }.getOrDefault(false))
                            }
                        },
                        ContextCompat.getMainExecutor(context)
                    )
                }
            },
            analyzer = strobeAnalyzer
        )
    }

    // Apply authentic 4x5 ColorMatrix hardware paint filter to PreviewView
    LaunchedEffect(previewViewRef, filterMode) {
        val pv = previewViewRef ?: return@LaunchedEffect
        val config = OpticalFilterConfigs.forMode(filterMode)
        runCatching {
            if (config.isIdentityMatrix) {
                pv.setLayerType(View.LAYER_TYPE_NONE, null)
            } else {
                val paint = Paint().apply {
                    colorFilter = ColorMatrixColorFilter(ColorMatrix(config.colorMatrixValues))
                }
                pv.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
            }
        }
    }

    // Apply Camera2 EV exposure compensation per OpticalFilterConfigs
    LaunchedEffect(boundCamera, filterMode) {
        val cam = boundCamera ?: return@LaunchedEffect
        runCatching {
            val expState = cam.cameraInfo.exposureState
            if (expState.isExposureCompensationSupported) {
                val range = expState.exposureCompensationRange
                val step = expState.exposureCompensationStep.toFloat()
                val idx = OpticalFilterConfigs.computeTargetExposureIndex(
                    mode = filterMode,
                    minIndex = range.lower,
                    maxIndex = range.upper,
                    stepEv = step
                )
                cam.cameraControl.setExposureCompensationIndex(idx)
            }
        }
    }

    // Apply live camera zoom ratio
    LaunchedEffect(boundCamera, cameraZoomRatio) {
        val cam = boundCamera ?: return@LaunchedEffect
        runCatching {
            val zState = cam.cameraInfo.zoomState.value
            val minZ = zState?.minZoomRatio ?: 1.0f
            val maxZ = zState?.maxZoomRatio ?: 4.0f
            cam.cameraControl.setZoomRatio(cameraZoomRatio.coerceIn(minZ, maxZ))
        }
    }

    // Coordinate manual torch vs hardware-synced StrobeSessionController
    LaunchedEffect(boundCamera, flashlightTorchEnabled, strobeActive, useFrontCamera) {
        val cam = boundCamera ?: return@LaunchedEffect
        if (useFrontCamera || !cam.cameraInfo.hasFlashUnit()) {
            strobeController.stop()
            runCatching { cam.cameraControl.enableTorch(false) }
            return@LaunchedEffect
        }
        if (strobeActive) {
            strobeController.start(isFrontCamera = false)
        } else {
            strobeController.stop()
            runCatching { cam.cameraControl.enableTorch(flashlightTorchEnabled) }
        }
    }

    // Observe hardware zoomState reactively (handles delayed HAL zoom ratio population)
    DisposableEffect(boundCamera) {
        val cam = boundCamera
        val liveData = cam?.cameraInfo?.zoomState
        val observer = Observer<androidx.camera.core.ZoomState> { zState ->
            onMaxZoomDetected(zState.maxZoomRatio)
        }
        liveData?.observe(lifecycleOwner, observer)
        onDispose {
            liveData?.removeObserver(observer)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            strobeScope.launch { strobeController.stop() }
            strobeScope.cancel()
            analyzerExecutor.shutdown()
            captureBuffer.cancelPending()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                if (size.width > 0 && size.height > 0) {
                    val ratio = size.width.toFloat() / size.height.toFloat()
                    viewportAspectRatio = ratio
                    onViewportAspectChanged(ratio)
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    previewViewRef = this
                }
            }
        )

        DisposableEffect(previewViewRef, useFrontCamera, lifecycleOwner, retryNonce) {
            val previewView = previewViewRef ?: return@DisposableEffect onDispose {}
            val isDisposed = AtomicBoolean(false)
            var providerRef: ProcessCameraProvider? = null

            val providerFuture = runCatching { ProcessCameraProvider.getInstance(context) }.getOrElse { err ->
                onBindError(err.localizedMessage ?: "Camera service unavailable on this device.")
                return@DisposableEffect onDispose {}
            }

            providerFuture.addListener(
                {
                    if (isDisposed.get()) return@addListener
                    try {
                        val provider = providerFuture.get()
                        if (isDisposed.get()) return@addListener
                        providerRef = provider

                        val resolutionSelector = ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(1280, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                )
                            )
                            .build()

                        val preview = Preview.Builder()
                            .setResolutionSelector(resolutionSelector)
                            .build()
                            .also { it.surfaceProvider = previewView.surfaceProvider }

                        val imageAnalysis = ImageAnalysis.Builder()
                            .setResolutionSelector(resolutionSelector)
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()

                        var frameCounter = 0
                        imageAnalysis.setAnalyzer(analyzerExecutor) { proxy ->
                            try {
                                captureBuffer.onAnalyzerFrame(proxy)
                                frameCounter++

                                if (currentStrobe && !currentFront) {
                                    val optFrame = CameraFrameCaptureBuffer.extractOpticalFrame(
                                        proxy = proxy,
                                        useFrontCamera = false,
                                        torchActive = strobeController.state.value.torchCommandedOn
                                    )
                                    if (optFrame != null) {
                                        strobeScope.launch {
                                            val outcome = strobeController.onFrame(
                                                frame = optFrame,
                                                sensitivity = currentGlintSens,
                                                viewportAspectRatio = currentViewportAspect
                                            )
                                            if (outcome is StrobeFrameOutcome.PairEvaluated) {
                                                currentHotspotCb(outcome.points, true)
                                            }
                                        }
                                    }
                                } else {
                                    // Retro-reflective lens glint physics requires co-axial rear torch
                                    // or differential strobe illumination; gate passive glints when torch is off
                                    // to eliminate ambient ceiling-light reflections on glossy surfaces.
                                    val effectivePassiveGlint = if (currentTorch && !currentFront) {
                                        currentGlintSens
                                    } else {
                                        0f
                                    }
                                    val points = RealTimeVisionAnalyzer.analyzeIrAndGlintPinpoints(
                                        proxy = proxy,
                                        irSensitivity = currentIrSens,
                                        glintThreshold = effectivePassiveGlint,
                                        isReflectionMode = currentFilter == ScannerFilterMode.LENS_REFLECTION,
                                        useFrontCamera = currentFront,
                                        cameraZoomRatio = currentZoom,
                                        viewportAspectRatio = currentViewportAspect
                                    )
                                    currentHotspotCb(points, false)
                                }

                                if (frameCounter % 2 == 0) {
                                    val anchors = shapeTracker.processFrame(
                                        proxy = proxy,
                                        useFrontCamera = currentFront,
                                        roomName = "",
                                        cameraZoomRatio = currentZoom,
                                        viewportAspectRatio = currentViewportAspect
                                    )
                                    currentMotionCb(anchors)
                                }
                            } finally {
                                proxy.close()
                            }
                        }

                        val selector = if (useFrontCamera) {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        } else {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        }

                        provider.unbindAll()
                        val camera = provider.bindToLifecycle(
                            lifecycleOwner,
                            selector,
                            preview,
                            imageAnalysis
                        )
                        boundCamera = camera
                        onBindError(null)
                    } catch (e: Exception) {
                        boundCamera = null
                        onBindError(e.localizedMessage ?: "Unable to initialize camera sensor.")
                    }
                },
                ContextCompat.getMainExecutor(context)
            )

            onDispose {
                isDisposed.set(true)
                boundCamera = null
                runCatching { providerRef?.unbindAll() }
            }
        }
    }
}

/**
 * DP-correct, theme-adaptive tactical HUD overlay rendering optical IR/glint crosshairs and
 * AI/fused target bounding boxes without mixing pixel and DP coordinate spaces.
 */
@Composable
fun TacticalScannerHudOverlay(
    hotspots: List<OpticalAnomalyPoint>,
    liveObjects: List<AiRecognizedDevice>,
    settings: AiDetectorSettings,
    onSelectTarget: (AiRecognizedDevice) -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCameraScoutColors.current
    val density = LocalDensity.current

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val heightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val reticleStrokePx = with(density) { 2.dp.toPx() }
        val bracketStrokePx = with(density) { 2.5.dp.toPx() }
        val hotspotRadiusPx = with(density) { 14.dp.toPx() }
        val centerCrossHalfPx = with(density) { 16.dp.toPx() }

        Canvas(modifier = Modifier.fillMaxSize()) {
            // Subtle precision center calibration reticle
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val reticleColor = semantic.hudForeground.copy(alpha = if (semantic.isCovert) 0.45f else 0.35f)
            drawLine(
                color = reticleColor,
                start = Offset(cx - centerCrossHalfPx, cy),
                end = Offset(cx - centerCrossHalfPx * 0.35f, cy),
                strokeWidth = reticleStrokePx
            )
            drawLine(
                color = reticleColor,
                start = Offset(cx + centerCrossHalfPx * 0.35f, cy),
                end = Offset(cx + centerCrossHalfPx, cy),
                strokeWidth = reticleStrokePx
            )
            drawLine(
                color = reticleColor,
                start = Offset(cx, cy - centerCrossHalfPx),
                end = Offset(cx, cy - centerCrossHalfPx * 0.35f),
                strokeWidth = reticleStrokePx
            )
            drawLine(
                color = reticleColor,
                start = Offset(cx, cy + centerCrossHalfPx * 0.35f),
                end = Offset(cx, cy + centerCrossHalfPx),
                strokeWidth = reticleStrokePx
            )

            // Confirmed IR / Glint / Strobe hotspots
            if (settings.showIrAndGlintMarkers) {
                hotspots.forEach { spot ->
                    val px = spot.normalizedX.coerceIn(0.02f, 0.98f) * size.width
                    val py = spot.normalizedY.coerceIn(0.02f, 0.98f) * size.height
                    val spotColor = if (spot.signatureKind == "IR_SIGNAL") semantic.modalityIr else semantic.modalityGlint
                    drawCircle(
                        color = spotColor.copy(alpha = 0.22f),
                        radius = hotspotRadiusPx * 1.35f,
                        center = Offset(px, py)
                    )
                    drawCircle(
                        color = spotColor,
                        radius = hotspotRadiusPx,
                        center = Offset(px, py),
                        style = Stroke(width = reticleStrokePx)
                    )
                }
            }

            // Verified AI / corroborated bounding boxes
            if (settings.showBoundingBoxes) {
                liveObjects.forEach { dev ->
                    val left = dev.boxXMin.coerceIn(0.01f, 0.94f) * size.width
                    val top = dev.boxYMin.coerceIn(0.01f, 0.94f) * size.height
                    val right = dev.boxXMax.coerceIn(dev.boxXMin + 0.05f, 0.99f) * size.width
                    val bottom = dev.boxYMax.coerceIn(dev.boxYMin + 0.05f, 0.99f) * size.height
                    val boxW = (right - left).coerceAtLeast(12f)
                    val boxH = (bottom - top).coerceAtLeast(12f)
                    val boxColor = semantic.colorForThreat(dev.threatLevel)

                    if (settings.boxFillOpacity > 0.01f) {
                        drawRect(
                            color = boxColor.copy(alpha = settings.boxFillOpacity.coerceIn(0f, 0.35f)),
                            topLeft = Offset(left, top),
                            size = androidx.compose.ui.geometry.Size(boxW, boxH)
                        )
                    }

                    when (settings.boxStyle) {
                        AiBoundingBoxStyle.FULL_FRAME -> {
                            drawRect(
                                color = boxColor,
                                topLeft = Offset(left, top),
                                size = androidx.compose.ui.geometry.Size(boxW, boxH),
                                style = Stroke(width = bracketStrokePx)
                            )
                        }
                        AiBoundingBoxStyle.MINIMAL_RETICLE -> {
                            val bx = (left + right) * 0.5f
                            val by = (top + bottom) * 0.5f
                            drawCircle(
                                color = boxColor,
                                radius = minOf(boxW, boxH) * 0.32f,
                                center = Offset(bx, by),
                                style = Stroke(width = bracketStrokePx)
                            )
                        }
                        AiBoundingBoxStyle.CORNER_BRACKETS -> {
                            val seg = minOf(boxW, boxH) * 0.24f
                            // Top-left
                            drawLine(boxColor, Offset(left, top), Offset(left + seg, top), bracketStrokePx)
                            drawLine(boxColor, Offset(left, top), Offset(left, top + seg), bracketStrokePx)
                            // Top-right
                            drawLine(boxColor, Offset(right, top), Offset(right - seg, top), bracketStrokePx)
                            drawLine(boxColor, Offset(right, top), Offset(right, top + seg), bracketStrokePx)
                            // Bottom-left
                            drawLine(boxColor, Offset(left, bottom), Offset(left + seg, bottom), bracketStrokePx)
                            drawLine(boxColor, Offset(left, bottom), Offset(left, bottom - seg), bracketStrokePx)
                            // Bottom-right
                            drawLine(boxColor, Offset(right, bottom), Offset(right - seg, bottom), bracketStrokePx)
                            drawLine(boxColor, Offset(right, bottom), Offset(right, bottom - seg), bracketStrokePx)
                        }
                    }
                }
            }
        }

        // DP-correct clickable target label chips with safe edge clamping & vertical de-overlapping
        val edgePadPx = with(density) { 12.dp.toPx() }.roundToInt()
        val maxChipWidthPx = with(density) { 184.dp.toPx() }.roundToInt()
        val chipHeightPx = with(density) { 54.dp.toPx() }.roundToInt()
        val chipGapPx = with(density) { 6.dp.toPx() }.roundToInt()
        val maxX = (widthPx.roundToInt() - maxChipWidthPx - edgePadPx).coerceAtLeast(edgePadPx)
        val maxY = (heightPx.roundToInt() - chipHeightPx - edgePadPx).coerceAtLeast(edgePadPx)

        val placedChipRects = mutableListOf<Pair<IntRange, IntRange>>()
        liveObjects.forEachIndexed { index, dev ->
            val boxColor = semantic.colorForThreat(dev.threatLevel)
            val desiredX = (dev.boxXMin * widthPx).roundToInt().coerceIn(edgePadPx, maxX)
            var desiredY = (dev.boxYMin * heightPx - chipHeightPx * 0.85f).roundToInt().coerceIn(edgePadPx, maxY)

            val xRange = desiredX..(desiredX + maxChipWidthPx)
            repeat(liveObjects.size) {
                val collider = placedChipRects.firstOrNull { (pxRange, pyRange) ->
                    val xOverlap = xRange.first < pxRange.last && xRange.last > pxRange.first
                    val yOverlap = desiredY < pyRange.last + chipGapPx &&
                        (desiredY + chipHeightPx) > pyRange.first - chipGapPx
                    xOverlap && yOverlap
                } ?: return@repeat
                val belowY = collider.second.last + chipGapPx
                desiredY = if (belowY <= maxY) {
                    belowY
                } else {
                    (collider.second.first - chipHeightPx - chipGapPx).coerceIn(edgePadPx, maxY)
                }
            }
            placedChipRects.add(xRange to (desiredY..(desiredY + chipHeightPx)))

            Box(
                modifier = Modifier
                    .offset { IntOffset(desiredX, desiredY) }
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp, maxWidth = 184.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(semantic.hudScrim)
                    .border(1.dp, boxColor, RoundedCornerShape(10.dp))
                    .clickable { onSelectTarget(dev) }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Detected ${dev.objectName}, ${dev.threatLevel} threat, ${dev.confidence} percent confidence"
                    }
                    .testTag(UiTestTags.scannerTargetLabel(index))
            ) {
                Column {
                    Text(
                        text = dev.objectName,
                        style = MaterialTheme.typography.labelMedium,
                        color = semantic.hudForeground,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (settings.labelDensity != AiLabelDensity.COMPACT) {
                        val meta = buildString {
                            if (settings.showThreatBadges) append(dev.threatLevel)
                            if (settings.showConfidencePercentage) {
                                if (isNotEmpty()) append(" • ")
                                append("${dev.confidence}%")
                            }
                            if (settings.showWindowCountdownTimer && dev.remainingWindowSec != null) {
                                if (isNotEmpty()) append(" • ")
                                append("${dev.remainingWindowSec}s")
                            }
                        }
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = boxColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
