package com.example.ui.components

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import com.example.ui.theme.DetectionColorCoding
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DifferentialStrobeGlintAnalyzer
import com.example.util.OmniShapeTracker
import com.example.util.RealTimeVisionAnalyzer
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Shared suspend helper that captures a real, oriented, `FILL_CENTER`-cropped camera frame via
 * [CameraFrameCaptureBuffer], falling back to a validated [PreviewView.getBitmap] only if needed
 * and never synthesizing fake placeholder bitmaps.
 */
suspend fun captureLiveCameraFrame(
    frameCaptureBuffer: CameraFrameCaptureBuffer,
    previewView: PreviewView?,
    viewportAspectRatio: Float,
    useFrontCamera: Boolean,
    timeoutMs: Long = 1_500L
): Bitmap? {
    return frameCaptureBuffer.captureNextFrame(
        viewportAspectRatio = viewportAspectRatio,
        useFrontCamera = useFrontCamera,
        timeoutMs = timeoutMs
    ) ?: previewView?.bitmap?.takeIf { CameraFrameCaptureBuffer.isUsableCameraFrame(it) }
}

/**
 * Shared CameraX Live Preview + 30 FPS Real-Time Vision Analyzer composable used by both
 * `OpticalScannerScreen` and `AiObjectDetectionCameraScreen`.
 *
 * Integrates:
 * - On-demand zero-idle-allocation [CameraFrameCaptureBuffer] capture for Gemini Vision.
 * - Paired torch-ON / torch-OFF [DifferentialStrobeGlintAnalyzer] during active Strobe mode.
 * - Fine-stride YUV Near-IR & dark lens-pocket pinpoint detection via [RealTimeVisionAnalyzer].
 * - Lightweight 30 FPS spatial motion anchor ([OmniShapeTracker]) for smoothing verified AI boxes.
 */
@Composable
fun CameraXLivePreview(
    useFrontCamera: Boolean,
    flashlightTorchEnabled: Boolean,
    strobeReflectionPulse: Boolean = false,
    strobePhaseOn: Boolean = false,
    isReflectionMode: Boolean = false,
    irSensitivity: Float,
    glintThreshold: Float,
    roomName: String,
    cameraZoomRatio: Float,
    viewportAspectRatio: Float,
    enableMotionTracking: Boolean,
    frameCaptureBuffer: CameraFrameCaptureBuffer,
    onPreviewViewReady: (PreviewView) -> Unit,
    onCameraBound: (Camera) -> Unit,
    onMaxZoomRatioDetected: (Float) -> Unit,
    onHotspotsDetected: (List<OpticalAnomalyPoint>) -> Unit,
    onMotionTracksDetected: (List<AiRecognizedDevice>) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var localPreviewView by remember { mutableStateOf<PreviewView?>(null) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val shapeTracker = remember { OmniShapeTracker() }
    val strobeGlintAnalyzer = remember { DifferentialStrobeGlintAnalyzer() }

    val currentIrSensitivity by rememberUpdatedState(irSensitivity)
    val currentGlintThreshold by rememberUpdatedState(glintThreshold)
    val currentRoomName by rememberUpdatedState(roomName)
    val currentFlashlightEnabled by rememberUpdatedState(flashlightTorchEnabled)
    val currentStrobeActive by rememberUpdatedState(strobeReflectionPulse)
    val currentStrobePhaseOn by rememberUpdatedState(strobePhaseOn)
    val currentIsReflectionMode by rememberUpdatedState(isReflectionMode)
    val currentUseFrontCamera by rememberUpdatedState(useFrontCamera)
    val currentZoomRatio by rememberUpdatedState(cameraZoomRatio)
    val currentViewportAspect by rememberUpdatedState(viewportAspectRatio)
    val currentEnableMotionTracking by rememberUpdatedState(enableMotionTracking)
    val currentOnMaxZoomRatioDetected by rememberUpdatedState(onMaxZoomRatioDetected)
    val currentOnHotspotsDetected by rememberUpdatedState(onHotspotsDetected)
    val currentOnMotionTracksDetected by rememberUpdatedState(onMotionTracksDetected)
    val currentOnCameraBound by rememberUpdatedState(onCameraBound)

    LaunchedEffect(strobeReflectionPulse, useFrontCamera) {
        if (!strobeReflectionPulse || useFrontCamera) {
            strobeGlintAnalyzer.reset()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            frameCaptureBuffer.cancelPending()
            strobeGlintAnalyzer.reset()
            cameraExecutor.shutdown()
        }
    }

    // Bind CameraX strictly on lens & PreviewView attachment so slider/zoom drags never restart camera
    DisposableEffect(useFrontCamera, localPreviewView) {
        val targetPreviewView = localPreviewView ?: return@DisposableEffect onDispose {}
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
            try {
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also { prev ->
                    prev.setSurfaceProvider(targetPreviewView.surfaceProvider)
                }
                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(cameraExecutor) { proxy ->
                            try {
                                frameCaptureBuffer.onAnalyzerFrame(proxy)

                                val isDifferentialStrobe = currentStrobeActive && !currentUseFrontCamera
                                if (isDifferentialStrobe) {
                                    val activeSens = maxOf(currentGlintThreshold, currentIrSensitivity)
                                    val diffGlints = strobeGlintAnalyzer.processStrobeFrame(
                                        proxy = proxy,
                                        isTorchOn = currentStrobePhaseOn,
                                        sensitivity = activeSens,
                                        useFrontCamera = false,
                                        cameraZoomRatio = currentZoomRatio,
                                        viewportAspectRatio = currentViewportAspect,
                                        timestampMs = SystemClock.uptimeMillis()
                                    )
                                    if (diffGlints != null) {
                                        // On torch-ON differential pair, also keep any true Near-IR emitters
                                        val irOnly = RealTimeVisionAnalyzer.analyzeIrAndGlintPinpoints(
                                            proxy = proxy,
                                            irSensitivity = currentIrSensitivity,
                                            glintThreshold = currentGlintThreshold,
                                            isReflectionMode = false,
                                            useFrontCamera = false,
                                            cameraZoomRatio = currentZoomRatio,
                                            viewportAspectRatio = currentViewportAspect
                                        ).filter { it.signatureKind == "IR_SIGNAL" }
                                        currentOnHotspotsDetected((diffGlints + irOnly).take(4))
                                    }
                                } else {
                                    val points = RealTimeVisionAnalyzer.analyzeIrAndGlintPinpoints(
                                        proxy = proxy,
                                        irSensitivity = currentIrSensitivity,
                                        glintThreshold = currentGlintThreshold,
                                        isReflectionMode = currentIsReflectionMode,
                                        useFrontCamera = currentUseFrontCamera,
                                        cameraZoomRatio = currentZoomRatio,
                                        viewportAspectRatio = currentViewportAspect
                                    )
                                    currentOnHotspotsDetected(points)
                                }

                                if (!currentEnableMotionTracking) {
                                    currentOnMotionTracksDetected(emptyList())
                                } else {
                                    val tracked = shapeTracker.processFrame(
                                        proxy = proxy,
                                        useFrontCamera = currentUseFrontCamera,
                                        roomName = currentRoomName,
                                        cameraZoomRatio = currentZoomRatio,
                                        viewportAspectRatio = currentViewportAspect
                                    )
                                    currentOnMotionTracksDetected(tracked)
                                }
                            } finally {
                                proxy.close()
                            }
                        }
                    }

                val selector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                cameraProvider.unbindAll()
                val cam = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageAnalysis
                )
                currentOnCameraBound(cam)
                val hwMaxZoom = cam.cameraInfo.zoomState.value?.maxZoomRatio?.coerceIn(1.0f, 10.0f) ?: 5.0f
                currentOnMaxZoomRatioDetected(hwMaxZoom)
                if (!useFrontCamera) {
                    cam.cameraControl.enableTorch(currentFlashlightEnabled)
                }
                try {
                    cam.cameraControl.setZoomRatio(currentZoomRatio.coerceIn(1.0f, hwMaxZoom))
                } catch (_: Exception) {}
            } catch (_: Exception) {}
        }
        cameraProviderFuture.addListener(listener, ContextCompat.getMainExecutor(context))
        onDispose {
            try {
                if (cameraProviderFuture.isDone) {
                    cameraProviderFuture.get().unbindAll()
                }
            } catch (_: Exception) {}
        }
    }

    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                localPreviewView = this
                onPreviewViewReady(this)
            }
        },
        modifier = modifier.fillMaxSize()
    )
}

/**
 * Unified HUD renderer for optical IR / lens glint / differential strobe retro-glint crosshairs
 * and Gemini-verified bounding boxes across both camera screens.
 */
fun DrawScope.drawCameraDetectionHud(
    opticalHotspots: List<OpticalAnomalyPoint>,
    detectedDevices: List<AiRecognizedDevice>,
    settings: AiDetectorSettings,
    topSafePx: Float,
    bottomSafePx: Float,
    accentLowTrackedWithViolet: Boolean = false
) {
    val w = size.width
    val h = size.height

    // 1. Pinpoint Camera Glint (Cyan), Strobe Retro-Glint (Double-Ring Cyan), & Near-IR Emitter (Red)
    if (settings.showIrAndGlintMarkers) {
        for (spot in opticalHotspots) {
            val sx = spot.normalizedX * w
            val sy = spot.normalizedY * h
            val isStrobeRetro = spot.label.contains("Strobe", ignoreCase = true)
            val markerColor = if (spot.signatureKind == "CAMERA_GLINT") {
                Color(0xFF00E5FF)
            } else {
                Color(0xFFFF2E54)
            }
            drawCircle(
                color = markerColor.copy(alpha = if (isStrobeRetro) 0.30f else 0.22f),
                radius = 22.dp.toPx(),
                center = Offset(sx, sy)
            )
            drawCircle(
                color = markerColor,
                radius = 11.dp.toPx(),
                center = Offset(sx, sy),
                style = Stroke(width = 2.5.dp.toPx())
            )
            if (isStrobeRetro) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.9f),
                    radius = 16.dp.toPx(),
                    center = Offset(sx, sy),
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
            drawLine(markerColor, Offset(sx - 16.dp.toPx(), sy), Offset(sx + 16.dp.toPx(), sy), 1.5.dp.toPx())
            drawLine(markerColor, Offset(sx, sy - 16.dp.toPx()), Offset(sx, sy + 16.dp.toPx()), 1.5.dp.toPx())
        }
    }

    // 2. Authoritative AI Bounding Boxes honoring boxStyle & fillOpacity
    if (settings.showBoundingBoxes) {
        val maxTop = (h - bottomSafePx - 48f).coerceAtLeast(topSafePx)
        val maxBottom = (h - bottomSafePx).coerceAtLeast(topSafePx + 48f)

        for (item in detectedDevices) {
            val boxColor = if (accentLowTrackedWithViolet && item.isLiveTracked && item.threatLevel == "LOW") {
                DetectionColorCoding.ModalityAiVisionViolet
            } else {
                DetectionColorCoding.colorForThreatLevel(item.threatLevel)
            }
            val left = (item.boxXMin * w).coerceIn(12f, (w - 60f).coerceAtLeast(12f))
            val top = (item.boxYMin * h).coerceIn(topSafePx, maxTop)
            val right = (item.boxXMax * w).coerceIn(left + 44f, (w - 12f).coerceAtLeast(left + 44f))
            val bottom = (item.boxYMax * h).coerceIn(top + 44f, maxBottom)
            val bw = right - left
            val bh = bottom - top

            if (settings.boxFillOpacity > 0.01f && settings.boxStyle != AiBoundingBoxStyle.MINIMAL_RETICLE) {
                drawRect(
                    color = boxColor.copy(alpha = settings.boxFillOpacity.coerceIn(0f, 0.35f)),
                    topLeft = Offset(left, top),
                    size = Size(bw, bh)
                )
            }

            when (settings.boxStyle) {
                AiBoundingBoxStyle.FULL_FRAME -> {
                    drawRect(
                        color = boxColor.copy(alpha = 0.88f),
                        topLeft = Offset(left, top),
                        size = Size(bw, bh),
                        style = Stroke(width = 2.4.dp.toPx())
                    )
                }
                AiBoundingBoxStyle.CORNER_BRACKETS -> {
                    drawRect(
                        color = boxColor.copy(alpha = 0.55f),
                        topLeft = Offset(left, top),
                        size = Size(bw, bh),
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                    val corner = (min(bw, bh) * 0.25f).coerceIn(12f, 26f)
                    val strokePx = 3.6.dp.toPx()
                    drawLine(boxColor, Offset(left, top), Offset(left + corner, top), strokePx)
                    drawLine(boxColor, Offset(left, top), Offset(left, top + corner), strokePx)
                    drawLine(boxColor, Offset(right, top), Offset(right - corner, top), strokePx)
                    drawLine(boxColor, Offset(right, top), Offset(right, top + corner), strokePx)
                    drawLine(boxColor, Offset(left, bottom), Offset(left + corner, bottom), strokePx)
                    drawLine(boxColor, Offset(left, bottom), Offset(left, bottom - corner), strokePx)
                    drawLine(boxColor, Offset(right, bottom), Offset(right - corner, bottom), strokePx)
                    drawLine(boxColor, Offset(right, bottom), Offset(right, bottom - corner), strokePx)
                }
                AiBoundingBoxStyle.MINIMAL_RETICLE -> {
                    val cx = left + bw * 0.5f
                    val cy = top + bh * 0.5f
                    drawCircle(boxColor, radius = 17.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 2.2.dp.toPx()))
                    drawLine(boxColor, Offset(cx - 24.dp.toPx(), cy), Offset(cx + 24.dp.toPx(), cy), 1.6.dp.toPx())
                    drawLine(boxColor, Offset(cx, cy - 24.dp.toPx()), Offset(cx, cy + 24.dp.toPx()), 1.6.dp.toPx())
                }
            }
        }
    }
}
