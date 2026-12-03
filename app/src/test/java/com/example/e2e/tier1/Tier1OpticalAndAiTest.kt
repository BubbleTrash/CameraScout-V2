package com.example.e2e.tier1

import android.graphics.Bitmap
import android.graphics.Color
import com.example.core.covert.CovertModePolicy
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.OnDeviceVisionFallback
import com.example.data.ai.VisionTelemetryContext
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ScannerFilterMode
import com.example.data.model.SensorSnapshot
import com.example.data.model.WirelessSignalItem
import com.example.data.preferences.ThemeMode
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.e2e.harness.TestDispatcherProvider
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.DeviceSignatureMatcher
import com.example.util.DifferentialStrobeGlintAnalyzer
import com.example.util.FrameMotionGate
import com.example.util.LiveObjectFusionEngine
import com.example.util.OpticalFilterConfigs
import com.example.util.OpticalHotspotTracker
import com.example.util.RealTimeVisionAnalyzer
import com.example.util.StrobeFrameOutcome
import com.example.util.StrobePhase
import com.example.util.StrobeRejectionReason
import com.example.util.StrobeSessionController
import com.example.util.TemporalDetectionConfirmer
import com.example.util.TorchCommandController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.hypot

/**
 * Tier 1 Functional & Boundary (Category-Partitioning + BVA) E2E Suite:
 * - F10: Real-Time Optical Near-IR Emitter Detection (850nm/940nm) (`e2e_t1_f10_01`..`07`)
 * - F11: Specular Lens Glint & Hardware-Synced Differential Torch-Strobe (`e2e_t1_f11_01`..`07`)
 * - F12: Authentic Optical Enhancement Visual Modes (`ColorMatrix` + EV) (`e2e_t1_f12_01`..`07`)
 * - F13: Low-Latency AI Object Recognition, Pass-2 Crops & Offline Fallback (`e2e_t1_f13_01`..`07`)
 * - F14: Multi-Modal Fusion, Signature Corroboration & Zoom Presets (`e2e_t1_f14_01`..`07`)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier1OpticalAndAiTest {

    // =========================================================================
    // F10: Real-Time Optical Near-IR Emitter Detection (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f10_01_detectsClipped850nmIrLedViaUnsaturatedMagentaHaloOn1280x720Frame() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 25)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(frame, centerX = 640, centerY = 360)

        val points = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.50f,
            glintThreshold = 0.30f,
            isReflectionMode = false,
            cameraZoomRatio = 4.0f
        )

        val ir = points.firstOrNull { it.signatureKind == "IR_SIGNAL" }
        assertNotNull("Clipped Y=255 850nm IR LED must be detected via 2-4px magenta halo", ir)
        assertEquals(0.50f, ir!!.normalizedX, 0.03f)
        assertEquals(0.50f, ir.normalizedY, 0.03f)
        assertTrue("Expected high IR intensity >= 0.84", ir.intensity >= 0.84f)
        assertFalse(ir.isSpecularGlint)
        assertEquals("Monocular optical range must be honest 0f (never fake 1.6f*zoom)", 0f, ir.estimatedRangeMeters, 0.001f)
    }

    @Test
    fun e2e_t1_f10_02_detectsDim940nmIrLedViaDarkSceneContrastPath() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 18)
        SyntheticOpticalFrameBuilder.addDim940nmIrLed(frame, centerX = 480, centerY = 300, luma = 108)

        val points = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.50f,
            glintThreshold = 0.30f,
            isReflectionMode = false
        )

        val ir = points.firstOrNull { it.signatureKind == "IR_SIGNAL" }
        assertNotNull("Dim Y=108 940nm LED must be detected on dark-scene contrast path", ir)
        assertEquals(480f / 1280f, ir!!.normalizedX, 0.03f)
        assertEquals(300f / 720f, ir.normalizedY, 0.03f)
    }

    @Test
    fun e2e_t1_f10_03_rejects40x40WhiteCeilingLampAndFlatMagentaPosterWithZeroFalsePositives() {
        val lampFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 30)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(lampFrame, centerX = 640, centerY = 360, halfSize = 20)
        val lampDetections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = lampFrame,
            irSensitivity = 0.80f,
            glintThreshold = 0.80f
        )
        assertTrue("40x40 white ceiling lamp must produce 0 detections (got $lampDetections)", lampDetections.isEmpty())

        val posterFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 40)
        SyntheticOpticalFrameBuilder.addFlatMagentaPoster(posterFrame, xRange = 400..700, yRange = 180..480)
        val posterDetections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = posterFrame,
            irSensitivity = 0.80f,
            glintThreshold = 0.80f
        )
        assertTrue("Flat magenta poster must produce 0 IR detections (got $posterDetections)", posterDetections.isEmpty())
    }

    @Test
    fun e2e_t1_f10_04_independentIrAndGlintSensitivityChannelsGateSeparatelyAt005Boundary() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 75)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(frame, centerX = 880, centerY = 360)
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(frame, x = 320, y = 240, luma = 252)

        // IR off (<= 0.05), Glint high -> ONLY CAMERA_GLINT fires
        val glintOnly = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.05f,
            glintThreshold = 0.80f
        )
        assertTrue("IR must be disabled at irSensitivity=0.05", glintOnly.none { it.signatureKind == "IR_SIGNAL" })
        assertTrue("Glint channel must still fire independently", glintOnly.any { it.signatureKind == "CAMERA_GLINT" })

        // IR high, Glint off (<= 0.05) -> ONLY IR_SIGNAL fires
        val irOnly = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.65f,
            glintThreshold = 0.05f
        )
        assertTrue("IR channel must fire independently", irOnly.any { it.signatureKind == "IR_SIGNAL" })
        assertTrue("Glint must be disabled at glintThreshold=0.05", irOnly.none { it.signatureKind == "CAMERA_GLINT" })
    }

    @Test
    fun e2e_t1_f10_05_sensorRotation0_90_180_270FrontMirrorAndFillCenterViewportProjection() {
        val p0 = RealTimeVisionAnalyzer.mapSensorToNormalizedScreen(100f, 50f, 1000, 500, 0, false)
        assertEquals(0.10f, p0.first, 0.005f)
        assertEquals(0.10f, p0.second, 0.005f)

        val p90 = RealTimeVisionAnalyzer.mapSensorToNormalizedScreen(100f, 50f, 1000, 500, 90, false)
        assertEquals(0.90f, p90.first, 0.005f)
        assertEquals(0.10f, p90.second, 0.005f)

        val p180 = RealTimeVisionAnalyzer.mapSensorToNormalizedScreen(100f, 50f, 1000, 500, 180, false)
        assertEquals(0.90f, p180.first, 0.005f)
        assertEquals(0.90f, p180.second, 0.005f)

        val p270 = RealTimeVisionAnalyzer.mapSensorToNormalizedScreen(100f, 50f, 1000, 500, 270, false)
        assertEquals(0.10f, p270.first, 0.005f)
        assertEquals(0.90f, p270.second, 0.005f)

        val mirrored = RealTimeVisionAnalyzer.mapSensorToNormalizedScreen(100f, 50f, 1000, 500, 0, true)
        assertEquals(0.90f, mirrored.first, 0.005f)

        // Point far left on wide 16:9 frame cropped by narrow 1:2 portrait viewport returns null
        val croppedOut = RealTimeVisionAnalyzer.mapSensorToNormalizedViewport(
            rawX = 20f,
            rawY = 360f,
            bufferWidth = 1280,
            bufferHeight = 720,
            rotationDegrees = 0,
            useFrontCamera = false,
            viewportAspectRatio = 0.5f
        )
        assertNull("Point outside FILL_CENTER horizontal crop must return null", croppedOut)
    }

    @Test
    fun e2e_t1_f10_06_whiteoutSceneAndSubMinimumResolutionBoundariesReturnEmpty() {
        val whiteout = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 248)
        assertTrue(
            RealTimeVisionAnalyzer.analyzeOpticalFrame(whiteout, irSensitivity = 1f, glintThreshold = 1f).isEmpty()
        )

        val tiny = SyntheticOpticalFrameBuilder.blankFrame(width = 48, height = 48, baseY = 20)
        assertTrue(
            RealTimeVisionAnalyzer.analyzeOpticalFrame(tiny, irSensitivity = 1f, glintThreshold = 1f).isEmpty()
        )
    }

    @Test
    fun e2e_t1_f10_07_spatialNmsCapsToMax4DistinctIrEmittersAndSuppressesCloseDuplicates() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 22)
        val centers = listOf(
            200 to 180,
            220 to 180, // close duplicate within 0.08 normalized radius -> suppressed by NMS
            500 to 180,
            800 to 180,
            1100 to 180,
            350 to 520,
            950 to 520
        )
        centers.forEach { (cx, cy) -> SyntheticOpticalFrameBuilder.addClipped850nmIrLed(frame, cx, cy) }

        val detected = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.65f,
            glintThreshold = 0.20f
        )
        assertEquals("NMS must cap output strictly at 4 hotspots", 4, detected.size)
        for (i in detected.indices) {
            for (j in i + 1 until detected.size) {
                val dist = hypot(
                    detected[i].normalizedX - detected[j].normalizedX,
                    detected[i].normalizedY - detected[j].normalizedY
                )
                assertTrue("All surviving hotspots must be separated by >= 0.08 (got $dist)", dist >= 0.08f)
            }
        }
    }

    // =========================================================================
    // F11: Specular Lens Glint & Hardware-Synced Differential Strobe (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f11_01_maxPool160x120DifferentialStrobePreserves2x2PinpointLensGlintOn1280x720() {
        val analyzer = DifferentialStrobeGlintAnalyzer()
        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 30, torchActive = false)
        val onFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 45, torchActive = true)
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(onFrame, x = 641, y = 361, luma = 252)

        assertNull(analyzer.processOpticalFrame(offFrame, isTorchOn = false, sensitivity = 0.60f, cameraZoomRatio = 4.0f, timestampMs = 1_000L))
        val hits = analyzer.processOpticalFrame(onFrame, isTorchOn = true, sensitivity = 0.60f, cameraZoomRatio = 4.0f, timestampMs = 1_300L)

        assertNotNull(hits)
        assertEquals("160x120 max-pool must detect 2x2 lens pinpoint", 1, hits!!.size)
        val pt = hits.first()
        assertEquals("CAMERA_GLINT", pt.signatureKind)
        assertTrue(pt.isSpecularGlint)
        assertEquals(0.50f, pt.normalizedX, 0.03f)
        assertEquals(0.50f, pt.normalizedY, 0.03f)
        assertEquals("Zoom ratio must never fabricate monocular range", 0f, pt.estimatedRangeMeters, 0.001f)
    }

    @Test
    fun e2e_t1_f11_02_differentialStrobeRejectsBroadWallFlashBounceAndStaticCeilingLamps() {
        val analyzer = DifferentialStrobeGlintAnalyzer()
        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 30)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(offFrame, centerX = 640, centerY = 360)

        val onFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 95) // +65 uniform wall bounce
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(onFrame, centerX = 640, centerY = 360)

        analyzer.processOpticalFrame(offFrame, isTorchOn = false, sensitivity = 0.80f, timestampMs = 1_000L)
        val hits = analyzer.processOpticalFrame(onFrame, isTorchOn = true, sensitivity = 0.80f, timestampMs = 1_250L)

        assertNotNull(hits)
        assertTrue("Broad flash bounce and static lamp must yield 0 glint detections", hits!!.isEmpty())
    }

    @Test
    fun e2e_t1_f11_03_strobeSessionControllerAwaitsTorchAndDiscardsSettleFramesBeforePairing() = runTest {
        val clock = FakeMonotonicClock(initialUptimeMs = 5_000L)
        val torchCommands = mutableListOf<Boolean>()
        val controller = StrobeSessionController(
            torchController = TorchCommandController { on ->
                torchCommands.add(on)
                true
            },
            clock = clock,
            settleFramesToDiscard = 2
        )

        assertTrue(controller.start(isFrontCamera = false))
        assertEquals(StrobePhase.DISCARDING_OFF_SETTLE, controller.state.value.phase)
        assertEquals(listOf(false), torchCommands)

        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(1280, 720, baseY = 28)
        val onFrame = SyntheticOpticalFrameBuilder.blankFrame(1280, 720, baseY = 42, torchActive = true)
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(onFrame, x = 500, y = 300, luma = 252)

        // 2 OFF settle frames discarded
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(offFrame, sensitivity = 0.65f))
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(offFrame, sensitivity = 0.65f))
        assertEquals(StrobePhase.CAPTURING_OFF, controller.state.value.phase)

        // Settled OFF baseline captured -> torch commanded ON
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.BaselineCaptured, controller.onFrame(offFrame, sensitivity = 0.65f))
        assertEquals(StrobePhase.DISCARDING_ON_SETTLE, controller.state.value.phase)
        assertTrue(controller.state.value.torchCommandedOn)
        assertEquals(listOf(false, true), torchCommands)

        // 2 ON settle frames discarded
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(onFrame, sensitivity = 0.65f))
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(onFrame, sensitivity = 0.65f))
        assertEquals(StrobePhase.CAPTURING_ON, controller.state.value.phase)

        // Settled ON comparison evaluated -> pinpoint detected, torch toggled OFF, pairsCount == 1
        clock.advanceByMs(33L)
        val outcome = controller.onFrame(onFrame, sensitivity = 0.65f)
        assertTrue(outcome is StrobeFrameOutcome.PairEvaluated)
        val points = (outcome as StrobeFrameOutcome.PairEvaluated).points
        assertEquals(1, points.size)
        assertEquals(1, controller.state.value.settledPairsEvaluated)
        assertFalse(controller.state.value.torchCommandedOn)
        assertEquals(listOf(false, true, false), torchCommands)

        controller.stop()
        assertEquals(StrobePhase.IDLE, controller.state.value.phase)
    }

    @Test
    fun e2e_t1_f11_04_strobeSessionControllerEnforcesFrontCameraAndCovertInterlockGuards() = runTest {
        val torchCommands = mutableListOf<Boolean>()
        val controller = StrobeSessionController(
            torchController = TorchCommandController { on ->
                torchCommands.add(on)
                true
            }
        )

        // Front camera rejected
        assertFalse(controller.start(isFrontCamera = true))
        assertEquals(StrobeRejectionReason.FRONT_CAMERA_UNSUPPORTED, controller.state.value.lastRejectionReason)
        assertTrue(torchCommands.none { it })

        // Covert mode without override rejected
        val covertLocked = CovertModePolicy.evaluate(ThemeMode.COVERT_STEALTH, userAudioEnabled = true, userTorchOverrideConfirmed = false)
        assertFalse(controller.start(isFrontCamera = false, covertPolicy = covertLocked))
        assertEquals(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED, controller.state.value.lastRejectionReason)

        // Start cleanly in Tactical Dark, then enforce mid-session covert switch -> disarms immediately
        val normalPolicy = CovertModePolicy.evaluate(ThemeMode.TACTICAL_DARK, userAudioEnabled = true)
        assertTrue(controller.start(isFrontCamera = false, covertPolicy = normalPolicy))
        assertTrue(controller.state.value.isActive)
        controller.enforcePolicy(isFrontCamera = false, covertPolicy = covertLocked)
        assertFalse(controller.state.value.isActive)
        assertEquals(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED, controller.state.value.lastRejectionReason)
    }

    @Test
    fun e2e_t1_f11_05_opticalHotspotTrackerStrobeAwareExpiryRetainsAcross1200msAndTriggersAlert() {
        val tracker = OpticalHotspotTracker()
        val glint = OpticalAnomalyPoint(
            normalizedX = 0.50f,
            normalizedY = 0.50f,
            intensity = 0.89f,
            isSpecularGlint = true,
            signatureKind = "CAMERA_GLINT",
            label = "Strobe Retro-Glint",
            estimatedRangeMeters = 0f
        )

        val initial = tracker.processFrame(listOf(glint), sensitivity = 0.50f, nowUptimeMs = 1_000L, isStrobeMode = true)
        assertEquals(1, initial.confirmedPoints.size)
        assertTrue("Calibrated strobe alert threshold (0.88f) must be reachable at 0.89f", initial.shouldTriggerAlert)

        // 1,250 ms later (within strobe freshness 1,300 ms & expiry 1,400 ms): track persists cleanly
        val midGap = tracker.processFrame(emptyList(), sensitivity = 0.50f, nowUptimeMs = 2_250L, isStrobeMode = true)
        assertEquals("Strobe track must persist across >=1200ms pulse gap", 1, midGap.confirmedPoints.size)

        // 1,500 ms later (> 1,400 ms expiry): track pruned
        val expired = tracker.processFrame(emptyList(), sensitivity = 0.50f, nowUptimeMs = 2_500L, isStrobeMode = true)
        assertTrue(expired.confirmedPoints.isEmpty())
    }

    @Test
    fun e2e_t1_f11_06_differentialStrobePairAgeBoundaryAccepts1200msAndRejects1201ms() {
        val analyzer = DifferentialStrobeGlintAnalyzer()
        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(1280, 720, baseY = 25)
        val onFrame = SyntheticOpticalFrameBuilder.blankFrame(1280, 720, baseY = 35, torchActive = true)
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(onFrame, 640, 360, luma = 250)

        // Exact boundary 1,200 ms accepted
        analyzer.processOpticalFrame(offFrame, isTorchOn = false, sensitivity = 0.60f, timestampMs = 1_000L)
        val atBoundary = analyzer.processOpticalFrame(onFrame, isTorchOn = true, sensitivity = 0.60f, timestampMs = 2_200L)
        assertNotNull("Pair age == 1200ms must evaluate", atBoundary)
        assertEquals(1, atBoundary!!.size)

        // Off-by-one 1,201 ms rejected
        analyzer.processOpticalFrame(offFrame, isTorchOn = false, sensitivity = 0.60f, timestampMs = 5_000L)
        val stale = analyzer.processOpticalFrame(onFrame, isTorchOn = true, sensitivity = 0.60f, timestampMs = 6_201L)
        assertNull("Pair age 1201ms (> 1200ms) must return null", stale)
    }

    @Test
    fun e2e_t1_f11_07_opticalHotspotTrackerContinuousPersistenceFramesAnd3sAlertCooldown() {
        val tracker = OpticalHotspotTracker()
        val spot = OpticalAnomalyPoint(0.4f, 0.4f, 0.98f, false, "IR_SIGNAL", "850nm IR", 0f)

        // At sensitivity = 0.50f (non-strobe), requires 3 consecutive frames
        assertTrue(tracker.processFrame(listOf(spot), 0.50f, 1_000L, false).confirmedPoints.isEmpty())
        assertTrue(tracker.processFrame(listOf(spot), 0.50f, 1_050L, false).confirmedPoints.isEmpty())
        val third = tracker.processFrame(listOf(spot), 0.50f, 1_100L, false)
        assertEquals(1, third.confirmedPoints.size)
        assertTrue("Alert must fire on first confirmed >= 0.96 intensity", third.shouldTriggerAlert)

        // Within 3,000 ms cooldown -> no duplicate alert
        val withinCooldown = tracker.processFrame(listOf(spot), 0.50f, 1_200L, false)
        assertFalse(withinCooldown.shouldTriggerAlert)

        // Sensitivity <= 0.05 clears all tracks
        val disabled = tracker.processFrame(listOf(spot), 0.05f, 1_250L, false)
        assertTrue(disabled.confirmedPoints.isEmpty())
    }

    // =========================================================================
    // F12: Authentic Optical Enhancement Visual Modes (ColorMatrix + EV) (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f12_01_naturalModeUsesExactIdentityColorMatrixAndZeroEvDelta() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.NATURAL)
        assertTrue(cfg.isIdentityMatrix)
        assertFalse(cfg.preservesOnlyRedChannel)
        assertEquals(0.0f, cfg.exposureCompensationEvDelta, 0.001f)

        listOf(Triple(0, 0, 0), Triple(128, 64, 192), Triple(255, 255, 255)).forEach { rgb ->
            assertEquals(rgb, OpticalFilterConfigs.applyColorMatrixRgb(cfg.colorMatrixValues, rgb.first, rgb.second, rgb.third))
        }
    }

    @Test
    fun e2e_t1_f12_02_irThermalModeAmplifiesVioletMagentaChromaWithPositiveEvDelta() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.IR_THERMAL)
        assertFalse(cfg.isIdentityMatrix)
        assertTrue("IR_THERMAL must target positive EV delta (+1.0 EV)", cfg.exposureCompensationEvDelta > 0f)

        val (outR, outG, outB) = OpticalFilterConfigs.applyColorMatrixRgb(cfg.colorMatrixValues, 150, 120, 155)
        assertTrue("Red channel must boost for near-IR violet/magenta (was $outR)", outR > 150)
        assertTrue("Blue channel must boost for near-IR violet/magenta (was $outB)", outB > 155)
        assertTrue("Mid-green channel must attenuate to accentuate IR chroma (was $outG)", outG < 120)
    }

    @Test
    fun e2e_t1_f12_03_lensReflectionModeSuppressesDiffuseMidtonesWithNegativeEvDelta() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.LENS_REFLECTION)
        assertFalse(cfg.isIdentityMatrix)
        assertTrue("LENS_REFLECTION must target negative EV (-1.5 EV) for clutter suppression", cfg.exposureCompensationEvDelta < 0f)

        val (midR, midG, midB) = OpticalFilterConfigs.applyColorMatrixRgb(cfg.colorMatrixValues, 70, 70, 70)
        assertTrue("Diffuse midtone clutter must be crushed below 70 (was $midR)", midR < 70 && midG < 70 && midB < 70)

        val (glintR, glintG, glintB) = OpticalFilterConfigs.applyColorMatrixRgb(cfg.colorMatrixValues, 240, 240, 240)
        assertEquals(Triple(255, 255, 255), Triple(glintR, glintG, glintB))
    }

    @Test
    fun e2e_t1_f12_04_nightCovertModeStrictlyZeroesGreenAndBlueChannelsAcrossRgbSpace() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.NIGHT_COVERT)
        assertTrue(cfg.preservesOnlyRedChannel)
        assertTrue(cfg.exposureCompensationEvDelta < 0f)

        val samples = listOf(
            Triple(0, 255, 255),
            Triple(255, 255, 255),
            Triple(0, 200, 0),
            Triple(0, 0, 200),
            Triple(180, 120, 90)
        )
        for ((r, g, b) in samples) {
            val (_, outG, outB) = OpticalFilterConfigs.applyColorMatrixRgb(cfg.colorMatrixValues, r, g, b)
            assertEquals("NIGHT_COVERT must emit 0 green for ($r,$g,$b)", 0, outG)
            assertEquals("NIGHT_COVERT must emit 0 blue for ($r,$g,$b)", 0, outB)
        }
    }

    @Test
    fun e2e_t1_f12_05_computeTargetExposureIndexClampsHardwareBoundsAndDegenerateStepEv() {
        assertEquals(4, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, -12, 12, 0.25f))
        assertEquals(-6, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.LENS_REFLECTION, -12, 12, 0.25f))
        assertEquals(2, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, -2, 2, 0.25f))
        assertEquals(-2, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.LENS_REFLECTION, -2, 2, 0.25f))
        assertEquals(0, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, -6, 6, 0f))
        assertEquals(0, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, -6, 6, Float.NaN))
        assertEquals(0, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, 0, 0, 0.5f))
    }

    @Test
    fun e2e_t1_f12_06_allSixFilterModesReturn20ElementFiniteDefensiveCopies() {
        for (mode in ScannerFilterMode.entries) {
            val first = OpticalFilterConfigs.forMode(mode)
            assertEquals(20, first.colorMatrixValues.size)
            assertTrue(first.colorMatrixValues.all { it.isFinite() })
            assertTrue(first.description.isNotBlank())

            // Mutating returned array must not corrupt subsequent lookups
            first.colorMatrixValues[0] = 999f
            val second = OpticalFilterConfigs.forMode(mode)
            assertFalse("ColorMatrix must be defensively copied", second.colorMatrixValues[0] == 999f)
        }
    }

    @Test
    fun e2e_t1_f12_07_cameraFrameCaptureBufferFillCenterCropAndUsableFrameBoundaries() {
        val wideCrop = CameraFrameCaptureBuffer.computeFillCenterCropRect(1280, 720, viewportAspectRatio = 0.75f)
        assertEquals(540, wideCrop.width())
        assertEquals(720, wideCrop.height())
        assertEquals(370, wideCrop.left)

        val sameCrop = CameraFrameCaptureBuffer.computeFillCenterCropRect(1280, 720, viewportAspectRatio = 1280f / 720f)
        assertEquals(1280, sameCrop.width())
        assertEquals(0, sameCrop.left)

        val blackBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        blackBmp.eraseColor(Color.BLACK)
        assertFalse("Solid black GPU buffer must fail usability check", CameraFrameCaptureBuffer.isUsableCameraFrame(blackBmp))
        blackBmp.recycle()

        val litBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        litBmp.eraseColor(Color.rgb(90, 95, 100))
        assertTrue("Lit 64x64 frame must pass usability check", CameraFrameCaptureBuffer.isUsableCameraFrame(litBmp))
        val jpeg = CameraFrameCaptureBuffer.encodeBitmapToJpeg(litBmp, maxDimension = 64, quality = 80)
        assertTrue("JPEG encoding must produce non-empty payload", jpeg.isNotEmpty())
        litBmp.recycle()

        val tooSmall = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        tooSmall.eraseColor(Color.WHITE)
        assertFalse("< 32px bitmap must fail usability check", CameraFrameCaptureBuffer.isUsableCameraFrame(tooSmall))
        tooSmall.recycle()
    }

    // =========================================================================
    // F13: AI Recognition, Cadence, Pass-2 Crops & Offline Fallback (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f13_01_aiScanCadenceModeIntervalsFastModelFlagsAndLegacyCodeMigration() {
        assertEquals(6_000L, AiScanCadenceMode.ECO_BATTERY.intervalMs)
        assertTrue(AiScanCadenceMode.ECO_BATTERY.useFastModel)
        assertEquals(3_500L, AiScanCadenceMode.BALANCED_LIVE.intervalMs)
        assertTrue(AiScanCadenceMode.BALANCED_LIVE.useFastModel)
        assertEquals(2_000L, AiScanCadenceMode.RAPID_SWEEP.intervalMs)
        assertTrue(AiScanCadenceMode.RAPID_SWEEP.useFastModel)
        assertEquals(0L, AiScanCadenceMode.MANUAL_DEEP.intervalMs)
        assertFalse(AiScanCadenceMode.MANUAL_DEEP.useFastModel)

        assertEquals(AiScanCadenceMode.RAPID_SWEEP, AiScanCadenceMode.fromCodeOrDefault("TURBO_REALTIME"))
        assertEquals(AiScanCadenceMode.ECO_BATTERY, AiScanCadenceMode.fromCodeOrDefault("DEEP_INSPECTION"))
        assertEquals(AiScanCadenceMode.MANUAL_DEEP, AiScanCadenceMode.fromCodeOrDefault("MANUAL_ONLY"))
        assertEquals(AiScanCadenceMode.BALANCED_LIVE, AiScanCadenceMode.fromCodeOrDefault("unknown_mode"))
    }

    @Test
    fun e2e_t1_f13_02_autoHybridModelRoutingSelectsFastLiteLiveAndDeepFlashManual() {
        assertEquals("gemini-3.8-flash", AiObjectRecognitionService.MODEL_FLASH_DEEP)
        assertEquals("gemini-3.5-flash-lite", AiObjectRecognitionService.MODEL_FLASH_LITE)

        assertTrue(AiObjectRecognitionService.resolveUseFastModel(AiModelPrecisionMode.AUTO_HYBRID, AiScanCadenceMode.BALANCED_LIVE, isContinuousBackground = true))
        assertFalse(AiObjectRecognitionService.resolveUseFastModel(AiModelPrecisionMode.AUTO_HYBRID, AiScanCadenceMode.BALANCED_LIVE, isContinuousBackground = false))
        assertFalse(AiObjectRecognitionService.resolveUseFastModel(AiModelPrecisionMode.AUTO_HYBRID, AiScanCadenceMode.MANUAL_DEEP, isContinuousBackground = true))
        assertFalse(AiObjectRecognitionService.resolveUseFastModel(AiModelPrecisionMode.GEMINI_FLASH_DEEP, AiScanCadenceMode.RAPID_SWEEP, isContinuousBackground = true))
        assertTrue(AiObjectRecognitionService.resolveUseFastModel(AiModelPrecisionMode.GEMINI_LITE_TURBO, AiScanCadenceMode.MANUAL_DEEP, isContinuousBackground = false))
    }

    @Test
    fun e2e_t1_f13_03_fenceTolerantJsonParserHandlesCoordinatesNullsNaNAndPlaceholders() {
        val raw = """
            ```json
            {
              "overallRisk": "CRITICAL",
              "sceneSummary": null,
              "detections": [
                {
                  "objectName": "wall",
                  "confidence": 90,
                  "boxXMin": 100, "boxYMin": 100, "boxXMax": 400, "boxYMax": 400
                },
                {
                  "objectName": "Low Conf Noise",
                  "confidence": 44,
                  "boxXMin": 100, "boxYMin": 100, "boxXMax": 300, "boxYMax": 300
                },
                {
                  "objectName": "Dome CCTV Security Camera",
                  "matchedSignatureId": null,
                  "deviceCategory": "SECURITY_CAMERA",
                  "threatLevel": "HIGH",
                  "confidence": 88,
                  "estimatedRangeMeters": "NaN",
                  "mitigationStep": null,
                  "boxXMin": 600, "boxYMin": 500, "boxXMax": 200, "boxYMax": 200
                }
              ]
            }
            ```
        """.trimIndent()

        val (summary, detections) = AiObjectRecognitionService.parseVisionResponseJson(raw, "Suite 101")
        assertFalse("Summary must never be literal 'null'", summary.equals("null", ignoreCase = true))
        assertEquals("Placeholder 'wall' and confidence <45 must be filtered out", 1, detections.size)
        val d = detections.first()
        assertEquals("Dome CCTV Security Camera", d.objectName)
        assertNull(d.matchedSignatureId)
        assertFalse(d.mitigationStep.equals("null", ignoreCase = true))
        assertEquals(0f, d.estimatedRangeMeters, 0.001f)
        assertEquals("Inverted X coordinates must be swapped cleanly", 0.20f, d.boxXMin, 0.005f)
        assertEquals(0.60f, d.boxXMax, 0.005f)
        assertEquals(0.20f, d.boxYMin, 0.005f)
        assertEquals(0.50f, d.boxYMax, 0.005f)
    }

    @Test
    fun e2e_t1_f13_04_pass2CropEligibilityRectExpansionAndParallelOffMainExecution() = runTest {
        val smallCam = AiRecognizedDevice(
            objectName = "Small Ceiling Dome Camera",
            concealmentHost = "Ceiling",
            threatLevel = "HIGH",
            confidence = 85,
            explanation = "Small fixture",
            mitigationStep = "Inspect",
            boxXMin = 0.01f, boxYMin = 0.01f, boxXMax = 0.11f, boxYMax = 0.11f, // area 0.01 < 0.045
            deviceCategory = "SECURITY_CAMERA"
        )
        val largeHighConfCam = smallCam.copy(
            objectName = "Large Close Camera",
            confidence = 92,
            boxXMin = 0.10f, boxYMin = 0.10f, boxXMax = 0.70f, boxYMax = 0.70f // area 0.36 >= 0.045
        )
        val benignTv = smallCam.copy(objectName = "Smart TV", deviceCategory = "CONSUMER_ELECTRONICS")

        assertTrue(AiObjectRecognitionService.needsCropReVerification(smallCam))
        assertFalse(AiObjectRecognitionService.needsCropReVerification(largeHighConfCam))
        assertFalse(AiObjectRecognitionService.needsCropReVerification(benignTv))

        val rect = AiObjectRecognitionService.computeExpandedCropRect(1280, 720, smallCam, minCropPx = 160)
        assertTrue(rect.left >= 0 && rect.top >= 0 && rect.right <= 1280 && rect.bottom <= 720)
        assertTrue(rect.width() >= 160 && rect.height() >= 160)

        val service = AiObjectRecognitionService(dispatchers = TestDispatcherProvider(testScheduler))
        val candB = smallCam.copy(objectName = "Rejected Wall Screw", boxXMin = 0.80f, boxXMax = 0.90f)
        val t0 = currentTime
        val verified = service.verifyCandidatesInParallel(listOf(smallCam, candB), maxCandidatesToVerify = 2) { c ->
            delay(400L)
            if (c.objectName.contains("Rejected")) Result.success(null) else Result.success(c.copy(confidence = 95))
        }
        assertEquals("Parallel verification of 2 crops must finish in 400ms (not 800ms)", 400L, currentTime - t0)
        assertEquals(listOf("Small Ceiling Dome Camera"), verified.map { it.objectName })
        assertEquals(95, verified.first().confidence)
    }

    @Test
    fun e2e_t1_f13_05_frameMotionGateAndTemporalDetectionConfirmerBoundaries() {
        val gate = FrameMotionGate()
        val flatA = IntArray(256) { 60 }
        val flatB = IntArray(256) { 61 }
        val moved = IntArray(256) { 140 }

        assertEquals(FrameMotionGate.GateReason.INITIAL_SCAN, gate.evaluateFingerprint(flatA, true, false, 1_000L).reason)
        assertEquals(FrameMotionGate.GateReason.STATIC_SCENE_SKIPPED, gate.evaluateFingerprint(flatB, true, false, 2_000L).reason)
        assertEquals(FrameMotionGate.GateReason.PENDING_CONFIRMATION, gate.evaluateFingerprint(flatB, true, true, 3_000L).reason)
        assertEquals(FrameMotionGate.GateReason.MOTION_DETECTED, gate.evaluateFingerprint(moved, true, false, 4_000L).reason)
        assertEquals(FrameMotionGate.GateReason.HEARTBEAT_REFRESH, gate.evaluateFingerprint(moved, true, false, 22_500L).reason)
        assertEquals(FrameMotionGate.GateReason.MANUAL_SCAN, gate.evaluateFingerprint(moved, false, false, 23_000L).reason)

        val confirmer = TemporalDetectionConfirmer(immediateConfirmConfidence = 80, iouMatchThreshold = 0.30f)
        val borderline = AiRecognizedDevice(
            objectName = "Borderline Dome", concealmentHost = "Ceiling", threatLevel = "HIGH",
            confidence = 79, explanation = "Inspect", mitigationStep = "Check",
            boxXMin = 0.3f, boxYMin = 0.3f, boxXMax = 0.5f, boxYMax = 0.5f, deviceCategory = "SECURITY_CAMERA"
        )
        // Frame 1 at confidence=79 -> pending (0 confirmed alerts)
        val f1 = confirmer.evaluateScan(listOf(borderline), isContinuousBackground = true, nowUptimeMs = 1_000L)
        assertTrue(f1.confirmedAlertDevices.isEmpty())
        assertTrue(f1.hasPendingCandidates)

        // Frame 2 matching IoU >= 0.30 -> 2-frame confirmed!
        val f2 = confirmer.evaluateScan(listOf(borderline), isContinuousBackground = true, nowUptimeMs = 4_000L)
        assertEquals(1, f2.confirmedAlertDevices.size)
        assertFalse(f2.hasPendingCandidates)

        // Empty scan resets history; high confidence == 80 confirms immediately
        confirmer.evaluateScan(emptyList(), isContinuousBackground = true, nowUptimeMs = 6_000L)
        val immediate = confirmer.evaluateScan(listOf(borderline.copy(confidence = 80)), isContinuousBackground = true, nowUptimeMs = 8_000L)
        assertEquals(1, immediate.confirmedAlertDevices.size)
    }

    @Test
    fun e2e_t1_f13_06_exponentialErrorBackoffScales5sTo60sCapAndTriggersOfflineFallback() = runTest {
        val clock = FakeMonotonicClock(initialUptimeMs = 2_000L)
        val service = AiObjectRecognitionService(
            appContext = null,
            clock = clock,
            dispatchers = TestDispatcherProvider(testScheduler)
        )

        assertFalse(service.isInErrorBackoff())
        assertEquals(5_000L, service.recordCloudFailure())
        assertTrue(service.isInErrorBackoff())
        assertEquals(5_000L, service.remainingBackoffMs())
        assertEquals(10_000L, service.recordCloudFailure())
        assertEquals(20_000L, service.recordCloudFailure())
        assertEquals(40_000L, service.recordCloudFailure())
        assertEquals(60_000L, service.recordCloudFailure())
        assertEquals(60_000L, service.recordCloudFailure())

        val fallback = service.analyzeFrame(
            frameJpeg = byteArrayOf(1, 2, 3),
            width = 1280,
            height = 720,
            roomLocation = "Room 5",
            telemetryContext = VisionTelemetryContext(),
            activeCatalogDigest = "",
            useFastModel = true
        ).getOrThrow()
        assertTrue(fallback.fromOfflineFallback)

        service.resetBackoff()
        assertFalse(service.isInErrorBackoff())
        assertEquals(0L, service.remainingBackoffMs())
    }

    @Test
    fun e2e_t1_f13_07_onDeviceVisionFallbackQuietRoomZeroFalsePositivesAndOfflineIntelLookup() = runTest {
        val fallback = OnDeviceVisionFallback()
        val quiet = fallback.analyze(
            roomLocation = "Quiet Bedroom",
            telemetryContext = VisionTelemetryContext(currentMagneticUt = 45f, magneticDeltaUt = 2f, acRippleRmsUt = 0.1f),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 1_000L
        )
        assertTrue(quiet.fromOfflineFallback)
        assertTrue("Quiet room must yield 0 fallback detections", quiet.devices.isEmpty())

        val irSpot = OpticalAnomalyPoint(0.55f, 0.42f, 0.93f, false, "IR_SIGNAL", "850nm IR Emitter", 0f)
        val corroborated = fallback.analyze(
            roomLocation = "Guest Suite",
            telemetryContext = VisionTelemetryContext(
                opticalHotspots = listOf(irSpot),
                currentMagneticUt = 95f,
                magneticDeltaUt = 45f,
                acRippleRmsUt = 2.5f
            ),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 2_000L
        )
        assertEquals(1, corroborated.devices.size)
        assertNotNull(corroborated.devices.first().matchedSignatureId)
        assertEquals(0.55f, corroborated.devices.first().boxCenterX, 0.02f)

        val aiService = AiObjectRecognitionService(appContext = null, dispatchers = TestDispatcherProvider(testScheduler))
        val ouiIntel = aiService.lookupThreatIntel("C0:56:E3:AA:BB:CC").getOrThrow()
        assertTrue(ouiIntel.isOfflineFallback)
        assertTrue(ouiIntel.answerText.contains("Hikvision", ignoreCase = true))

        val safety = aiService.locateSafetyResources("Denver, CO").getOrThrow()
        assertTrue(safety.isOfflineFallback)
        assertTrue(safety.answerText.contains("Denver, CO"))
        assertFalse("Safety Locator must never hardcode San Francisco", safety.answerText.contains("San Francisco", ignoreCase = true))
    }

    // =========================================================================
    // F14: Multi-Modal Fusion, Signature Corroboration & Zoom Presets (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f14_01_buildHardwareZoomPresetsCoversFullRangeIncludingLegacyCrashBand26To30() {
        val testMaxZooms = listOf(
            0.5f, 1.0f, 1.24f, 1.25f, 2.0f, 2.59f,
            2.6f, 2.75f, 2.8f, 2.99f, 3.0f, 3.19f, 3.2f,
            4.5f, 5.99f, 6.0f, 8.0f, 15.0f, Float.NaN, Float.POSITIVE_INFINITY
        )
        for (maxZ in testMaxZooms) {
            val presets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(maxZ)
            assertTrue("Presets must be non-empty for maxZoom=$maxZ", presets.isNotEmpty())
            assertEquals("First preset must be 1x for maxZoom=$maxZ", 1.0f to "1x", presets.first())
            for (i in 1 until presets.size) {
                assertTrue(
                    "Presets must be strictly ascending for maxZoom=$maxZ: $presets",
                    presets[i].first > presets[i - 1].first
                )
            }
            assertTrue("No preset may contain comma decimal: $presets", presets.none { it.second.contains(',') })
        }
        // Explicitly verify legacy crash value 2.8f produces clean 3-chip layout
        assertEquals(listOf(1.0f to "1x", 2.0f to "2x", 2.8f to "2.8x"), DetectionWindowRetentionEngine.buildHardwareZoomPresets(2.8f))
    }

    @Test
    fun e2e_t1_f14_02_liveObjectFusionEngineRfCorroborationWorksAtBaselineMagnetics() {
        val cam = AiRecognizedDevice(
            objectName = "IP Security Camera",
            concealmentHost = "Hallway",
            threatLevel = "HIGH",
            confidence = 80,
            explanation = "Visible lens",
            mitigationStep = "Inspect",
            deviceCategory = "SECURITY_CAMERA",
            detectedAtUptimeMs = 10_000L
        )
        val hikWifi = WirelessSignalItem(
            id = "WIFI:C0:56:E3:AA:BB:CC",
            nameOrSsid = "HikCam_Hallway",
            bssidOrMac = "C0:56:E3:AA:BB:CC",
            rssiDbm = -46,
            frequencyMhz = 2437,
            protocol = "Wi-Fi 2.4GHz",
            vendorHint = "Hikvision IP Camera",
            isHiddenSsid = false,
            threatLevel = "CRITICAL",
            riskReason = "High-proximity IP camera"
        )

        val fused = LiveObjectFusionEngine.fuse(
            geminiRawList = listOf(cam),
            mlKitList = emptyList(),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(magnitudeUt = 44f, baselineUt = 44f, deltaUt = 0f),
            wirelessSignals = listOf(hikWifi),
            settings = AiDetectorSettings(minConfidencePercent = 65),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 10_500L
        )

        assertEquals(1, fused.size)
        assertTrue(
            "RF corroboration must annotate electronicSignature even at baseline magnetics (got '${fused.first().electronicSignature}')",
            fused.first().electronicSignature.contains("RF") && fused.first().electronicSignature.contains("Hikvision")
        )
        assertEquals("RF corroboration must boost confidence by +3", 83, fused.first().confidence)
    }

    @Test
    fun e2e_t1_f14_03_liveObjectFusionEngineConcealmentHostsFilterExcludesBenignHouseholdItems() {
        val smokeHost = AiRecognizedDevice(
            objectName = "Ceiling Smoke Detector", concealmentHost = "Bedroom Ceiling", threatLevel = "MEDIUM",
            confidence = 78, explanation = "Inspect louvers", mitigationStep = "Check",
            deviceCategory = "SMART_HOME_SENSOR", detectedAtUptimeMs = 10_000L
        )
        val benignMug = AiRecognizedDevice(
            objectName = "Ceramic Coffee Mug", concealmentHost = "Living Room Table", threatLevel = "LOW",
            confidence = 90, explanation = "Benign mug", mitigationStep = "None",
            deviceCategory = "CONSUMER_ELECTRONICS", detectedAtUptimeMs = 10_000L
        )
        val hiddenCam = AiRecognizedDevice(
            objectName = "Pinhole Camera", concealmentHost = "Wall", threatLevel = "CRITICAL",
            confidence = 85, explanation = "Lens found", mitigationStep = "Unplug",
            deviceCategory = "HIDDEN_CAMERA", detectedAtUptimeMs = 10_000L
        )

        val fusedHosts = LiveObjectFusionEngine.fuse(
            geminiRawList = listOf(smokeHost, benignMug, hiddenCam),
            mlKitList = emptyList(),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(targetFilter = AiDetectionTargetFilter.CONCEALMENT_HOSTS, minConfidencePercent = 65),
            activeSignatures = emptyList(),
            nowUptimeMs = 10_500L
        )
        assertEquals(setOf("Pinhole Camera", "Ceiling Smoke Detector"), fusedHosts.map { it.objectName }.toSet())
        assertFalse("Benign Coffee Mug must be filtered out under CONCEALMENT_HOSTS", fusedHosts.any { it.objectName.contains("Mug") })

        val fusedHighThreat = LiveObjectFusionEngine.fuse(
            geminiRawList = listOf(smokeHost, benignMug, hiddenCam),
            mlKitList = emptyList(),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(targetFilter = AiDetectionTargetFilter.HIGH_THREAT_ONLY, minConfidencePercent = 65),
            activeSignatures = emptyList(),
            nowUptimeMs = 10_500L
        )
        assertEquals(listOf("Pinhole Camera"), fusedHighThreat.map { it.objectName })
    }

    @Test
    fun e2e_t1_f14_04_deviceSignatureMatcherRequiresActiveCorroborationAndRejectsBareGeometry() {
        val bareShape = AiRecognizedDevice(
            objectName = "Unknown Circle",
            concealmentHost = "Ceiling",
            threatLevel = "LOW",
            confidence = 60,
            explanation = "Contour only",
            mitigationStep = "None",
            boxXMin = 0.40f, boxYMin = 0.40f, boxXMax = 0.60f, boxYMax = 0.60f,
            shapeProfile = "Circular Lens / Dome Profile",
            hasDarkApertureCore = true
        )

        val uncorroborated = DeviceSignatureMatcher.matchTrackedObject(
            tracked = bareShape,
            nearbySpot = null,
            sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, deltaUt = 1f, acRippleRmsUt = 0.1f),
            wirelessSignals = emptyList(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures
        )
        assertNull("Bare geometry without optical/EM/RF corroboration must ALWAYS return null", uncorroborated)

        val irSpot = OpticalAnomalyPoint(0.50f, 0.50f, 0.94f, false, "IR_SIGNAL", "850nm IR", 0f)
        val corroborated = DeviceSignatureMatcher.matchTrackedObject(
            tracked = bareShape,
            nearbySpot = irSpot,
            sensorSnapshot = SensorSnapshot(magnitudeUt = 95f, deltaUt = 48f, acRippleRmsUt = 2.6f),
            wirelessSignals = emptyList(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures
        )
        assertNotNull("Corroborated optical + EM + AC ripple must match catalog signature", corroborated)
        assertTrue(corroborated!!.matchScore >= 58)
        assertTrue(corroborated.matchedCues.any { it.contains("IR") })
    }

    @Test
    fun e2e_t1_f14_05_rfStopwordsRejectBenignHome5gAndBleSpeakerWhileMatchingCameraVendorTokens() {
        val probe = AiRecognizedDevice(
            objectName = "Fixture", concealmentHost = "Wall", threatLevel = "LOW",
            confidence = 60, explanation = "", mitigationStep = "",
            boxXMin = 0.40f, boxYMin = 0.40f, boxXMax = 0.60f, boxYMax = 0.60f,
            shapeProfile = "Circular Lens / Dome Profile",
            hasDarkApertureCore = true
        )

        val home5gItem = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.benignHome5gWifiScan())!!
        val bleSpeakerItem = SyntheticWirelessScanBuilder.benignBleSpeakerItem()

        assertNull(
            "Benign Home_5G and BLE_Speaker must NEVER false-match catalog signatures via stopwords",
            DeviceSignatureMatcher.matchTrackedObject(
                tracked = probe,
                nearbySpot = null,
                sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, deltaUt = 0f, acRippleRmsUt = 0f),
                wirelessSignals = listOf(home5gItem, bleSpeakerItem),
                activeSignatures = DeviceSignatureCatalog.defaultSignatures,
                minMatchScore = 50
            )
        )

        val hikItem = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.hikvisionWifiScan())!!
        val hikMatch = DeviceSignatureMatcher.matchTrackedObject(
            tracked = probe,
            nearbySpot = null,
            sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, deltaUt = 0f, acRippleRmsUt = 0f),
            wirelessSignals = listOf(hikItem),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            minMatchScore = 50
        )
        assertNotNull("Discriminative Hikvision RF vendor token must match catalog", hikMatch)
        assertTrue(hikMatch!!.matchedCues.contains("RF Match"))
    }

    @Test
    fun e2e_t1_f14_06_activeOnlyCatalogHydrationExcludesMutedSignatures() {
        val domeSig = DeviceSignatureCatalog.defaultSignatures.first { it.id == "cam_cctv_dome_security" }
        val mutedCatalog = listOf(domeSig.copy(isActiveInDetector = false))
        val activeCatalog = listOf(domeSig.copy(isActiveInDetector = true))

        val detection = AiRecognizedDevice(
            objectName = domeSig.name,
            concealmentHost = "Ceiling",
            threatLevel = "HIGH",
            confidence = 85,
            explanation = "Dome lens",
            mitigationStep = "",
            matchedSignatureId = null,
            deviceCategory = "SECURITY_CAMERA",
            detectedAtUptimeMs = 10_000L
        )

        val withMuted = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(detection, mutedCatalog)
        assertNull("Muted signature must never hydrate detection", withMuted.matchedSignatureId)

        val withActive = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(detection, activeCatalog)
        assertEquals("Active signature must hydrate matchedSignatureId", domeSig.id, withActive.matchedSignatureId)
        assertTrue(withActive.cameraVisualCues.isNotBlank())
    }

    @Test
    fun e2e_t1_f14_07_detectionWindowRetentionEngineExpiryCountdownStickyModeAnd6TrackCap() {
        val dev = AiRecognizedDevice(
            objectName = "Tracked Cam", concealmentHost = "Shelf", threatLevel = "HIGH",
            confidence = 85, explanation = "", mitigationStep = "",
            detectedAtUptimeMs = 10_000L
        )
        val settings = AiDetectorSettings(detectionWindowDurationSec = 8.0f, keepWindowsUntilCleared = false)

        val at0 = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(listOf(dev), settings, 10_000L)
        assertEquals(8, at0.first().remainingWindowSec)

        val at7999 = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(listOf(dev), settings, 17_999L)
        assertEquals(1, at7999.first().remainingWindowSec)

        val at8000 = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(listOf(dev), settings, 18_000L)
        assertTrue("Exact expiry boundary 8,000 ms must drop detection", at8000.isEmpty())

        val sticky = DetectionWindowRetentionEngine.applyWindowExpiryAndCountdown(
            listOf(dev),
            settings.copy(keepWindowsUntilCleared = true),
            610_000L
        )
        assertEquals(1, sticky.size)
        assertNull("Sticky mode must report null countdown (∞)", sticky.first().remainingWindowSec)

        // Cap at maxRetainedTrackedWindows = 6
        val engine = DetectionWindowRetentionEngine(maxRetainedTrackedWindows = 6)
        val tracks = (1..9).map { id -> dev.copy(trackingId = id, objectName = "Track $id") }
        val retained = engine.updateTrackedObjects(tracks, settings, nowUptimeMs = 20_000L)
        assertEquals(6, retained.size)
        engine.clear()
        assertTrue(engine.snapshot().isEmpty())
    }
}
