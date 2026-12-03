package com.example.e2e.tier2

import com.example.core.clock.FakeMonotonicClock
import com.example.core.covert.CovertModePolicy
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.OnDeviceVisionFallback
import com.example.data.ai.VisionTelemetryContext
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ScannerFilterMode
import com.example.data.model.SensorSnapshot
import com.example.data.model.WirelessSignalItem
import com.example.data.preferences.ThemeMode
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.DeviceSignatureMatcher
import com.example.util.DifferentialStrobeGlintAnalyzer
import com.example.util.LiveObjectFusionEngine
import com.example.util.OpticalFilterConfigs
import com.example.util.OpticalHotspotTracker
import com.example.util.RealTimeVisionAnalyzer
import com.example.util.StrobeFrameOutcome
import com.example.util.StrobeSessionController
import kotlinx.coroutines.async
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
import kotlin.math.abs

/**
 * Tier 2 Failure, Resilience & Adversarial E2E tests for Features F10–F14 (35 tests total).
 *
 * Covers:
 * - F10 (`e2e_t2_f10_01..07`): Ceiling lamp & magenta poster rejection, zero sensitivity, zero fake range, corrupt dimensions
 * - F11 (`e2e_t2_f11_01..07`): Front-camera & Covert strobe lockouts, HAL lag discard, ±2px jitter, stale pair rejection, torch failure
 * - F12 (`e2e_t2_f12_01..07`): NIGHT_COVERT red-only zero green/blue bleed, non-identity verification, array immutability
 * - F13 (`e2e_t2_f13_01..07`): Malformed/fenced/null/NaN JSON, exponential backoff, quiet-room zero false positives, capture cancellation
 * - F14 (`e2e_t2_f14_01..07`): Crash-free zoom presets `[2.6f, 3.0f)`/NaN/Inf/neg, benign RF stopwords, edge-blob rejection, CONCEALMENT_HOSTS
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier2OpticalAiFusionAdversarialTest {

    // =========================================================================
    // F10: Real-Time Optical Near-IR Emitter Detection Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f10_01_rejects40x40BrightWhiteCeilingLampWithZeroFalsePositives() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 22)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(frame, centerX = 640, centerY = 300, halfSize = 20)
        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.85f,
            glintThreshold = 0.85f,
            isReflectionMode = false
        )
        assertTrue("40x40 ceiling lamp must produce 0 detections, got ${detections.size}", detections.isEmpty())
    }

    @Test
    fun e2e_t2_f10_02_rejectsLargeFlatMagentaPosterWithZeroIrFalsePositives() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 90)
        SyntheticOpticalFrameBuilder.addFlatMagentaPoster(frame)
        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.90f,
            glintThreshold = 0.90f,
            isReflectionMode = false
        )
        assertTrue("Flat magenta poster must produce 0 detections, got ${detections.size}", detections.isEmpty())
    }

    @Test
    fun e2e_t2_f10_03_zeroIrSensitivitySuppressesNearIrMagentaEmitterCompletely() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 18)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(frame, centerX = 320, centerY = 240)
        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.0f,
            glintThreshold = 0.80f,
            isReflectionMode = false
        )
        assertTrue(
            "irSensitivity=0 must suppress Near-IR magenta emitters without misclassifying as glint",
            detections.isEmpty()
        )
    }

    @Test
    fun e2e_t2_f10_04_neverFabricatesZoomProportionalDistanceRange() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 18)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(frame, centerX = 320, centerY = 240)
        SyntheticOpticalFrameBuilder.addDim940nmIrLed(frame, centerX = 880, centerY = 480)
        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.70f,
            glintThreshold = 0.50f,
            isReflectionMode = false,
            cameraZoomRatio = 8.0f
        )
        assertEquals(2, detections.size)
        assertTrue(detections.all { it.estimatedRangeMeters == 0f })
    }

    @Test
    fun e2e_t2_f10_05_zeroDimensionsOrEmptyYuvPlanesReturnEmptyWithoutThrowing() {
        val tiny = SyntheticOpticalFrameBuilder.blankFrame(width = 0, height = 0)
        assertTrue(RealTimeVisionAnalyzer.analyzeOpticalFrame(tiny, irSensitivity = 0.8f, glintThreshold = 0.8f).isEmpty())

        val emptyPlanes = SyntheticOpticalFrameBuilder.blankFrame(width = 16, height = 16).copy(
            yPlane = ByteArray(0),
            uPlane = ByteArray(0),
            vPlane = ByteArray(0)
        )
        assertTrue(RealTimeVisionAnalyzer.analyzeOpticalFrame(emptyPlanes, irSensitivity = 0.8f, glintThreshold = 0.8f).isEmpty())
    }

    @Test
    fun e2e_t2_f10_06_uniformBrightOverexposedWallYieldsZeroFalsePositives() {
        val overexposed = SyntheticOpticalFrameBuilder.blankFrame(baseY = 245)
        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = overexposed,
            irSensitivity = 0.90f,
            glintThreshold = 0.90f,
            isReflectionMode = true
        )
        assertTrue(detections.isEmpty())
    }

    @Test
    fun e2e_t2_f10_07_zeroSensitivityClearsOpticalHotspotTrackerImmediately() {
        val tracker = OpticalHotspotTracker()
        val spot = OpticalAnomalyPoint(0.5f, 0.5f, 0.95f, isSpecularGlint = false, signatureKind = "IR_SIGNAL")
        tracker.processFrame(listOf(spot), sensitivity = 0.80f, nowUptimeMs = 1_000L)
        tracker.processFrame(listOf(spot), sensitivity = 0.80f, nowUptimeMs = 1_050L)
        val cleared = tracker.processFrame(listOf(spot), sensitivity = 0.0f, nowUptimeMs = 1_100L)
        assertTrue(cleared.confirmedPoints.isEmpty())
        assertFalse(cleared.shouldTriggerAlert)
    }

    // =========================================================================
    // F11: Specular Lens Glint & Differential Torch-Strobe Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f11_01_frontCameraStrobeRefusesToStartAndReturnsEmpty() = runTest {
        val torchOps = mutableListOf<Boolean>()
        val ctrl = StrobeSessionController(
            torchController = { on -> torchOps.add(on); true },
            clock = FakeMonotonicClock()
        )
        assertFalse(ctrl.start(isFrontCamera = true))
        val analyzer = DifferentialStrobeGlintAnalyzer()
        val frontFrame = SyntheticOpticalFrameBuilder.blankFrame(isFrontCamera = true, torchActive = true)
        val res = analyzer.processOpticalFrame(frontFrame, isTorchOn = true, sensitivity = 0.8f, timestampMs = 1_000L)
        assertTrue(res != null && res.isEmpty())
    }

    @Test
    fun e2e_t2_f11_02_covertStealthInterlockBlocksStrobeWithoutExplicitOverride() = runTest {
        val policy = CovertModePolicy.evaluate(ThemeMode.COVERT_STEALTH, userAudioEnabled = true, userTorchOverrideConfirmed = false)
        assertFalse(policy.torchAndStrobeAllowed)
        val torchOps = mutableListOf<Boolean>()
        val ctrl = StrobeSessionController(
            torchController = { on -> torchOps.add(on); true },
            clock = FakeMonotonicClock()
        )
        assertFalse(ctrl.start(isFrontCamera = false, covertPolicy = policy))
        assertTrue(torchOps.all { !it })
    }

    @Test
    fun e2e_t2_f11_03_torchHardwareFailureAbortsStrobeGracefullyWithoutCrash() = runTest {
        val ctrl = StrobeSessionController(
            torchController = { false },
            clock = FakeMonotonicClock()
        )
        assertFalse(ctrl.start(isFrontCamera = false))
    }

    @Test
    fun e2e_t2_f11_04_halLagSettleFramesAreDiscardedBeforePairing() = runTest {
        val clock = FakeMonotonicClock(10_000L)
        val ctrl = StrobeSessionController(torchController = { true }, clock = clock, settleFramesToDiscard = 2)
        assertTrue(ctrl.start(isFrontCamera = false))

        val stale = SyntheticOpticalFrameBuilder.blankFrame(baseY = 90, torchActive = true)
        assertEquals(StrobeFrameOutcome.Discarded, ctrl.onFrame(stale, sensitivity = 0.7f))
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, ctrl.onFrame(stale, sensitivity = 0.7f))
        clock.advanceByMs(33L)

        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 40, torchActive = false)
        assertEquals(StrobeFrameOutcome.BaselineCaptured, ctrl.onFrame(offFrame, sensitivity = 0.7f))
    }

    @Test
    fun e2e_t2_f11_05_differentialStrobeRejectsStatic40x40LampUnderGlobalFlashLiftAnd2PxJitter() = runTest {
        val clock = FakeMonotonicClock(20_000L)
        val ctrl = StrobeSessionController(torchController = { true }, clock = clock, settleFramesToDiscard = 2)
        assertTrue(ctrl.start(isFrontCamera = false))

        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 40, torchActive = false)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(offFrame, 220, 180)
        repeat(2) {
            ctrl.onFrame(offFrame, sensitivity = 0.7f)
            clock.advanceByMs(33L)
        }
        assertEquals(StrobeFrameOutcome.BaselineCaptured, ctrl.onFrame(offFrame, sensitivity = 0.7f))
        clock.advanceByMs(33L)

        val onFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 62, torchActive = true)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(onFrame, 222, 182) // +2px jitter
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(onFrame, 642, 362)
        repeat(2) {
            ctrl.onFrame(offFrame, sensitivity = 0.7f)
            clock.advanceByMs(33L)
        }
        val outcome = ctrl.onFrame(onFrame, sensitivity = 0.7f)
        assertTrue(outcome is StrobeFrameOutcome.PairEvaluated)
        val pts = (outcome as StrobeFrameOutcome.PairEvaluated).points
        assertEquals(1, pts.size)
        assertTrue(abs(pts.first().normalizedX - 0.50f) < 0.04f)
    }

    @Test
    fun e2e_t2_f11_06_staleStrobeOffOnPairExceedingMaxAgeReturnsNull() {
        val analyzer = DifferentialStrobeGlintAnalyzer()
        val off = SyntheticOpticalFrameBuilder.blankFrame(baseY = 40, torchActive = false)
        val on = SyntheticOpticalFrameBuilder.blankFrame(baseY = 60, torchActive = true)
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(on, 640, 360)

        assertNull(analyzer.processOpticalFrame(off, isTorchOn = false, sensitivity = 0.7f, timestampMs = 1_000L))
        // Exceed MAX_PAIR_AGE_MS (e.g. +5 seconds later)
        assertNull(analyzer.processOpticalFrame(on, isTorchOn = true, sensitivity = 0.7f, timestampMs = 6_500L))
    }

    @Test
    fun e2e_t2_f11_07_strobeHotspotExpiresAfter1400MsWindow() {
        val tracker = OpticalHotspotTracker()
        val pt = OpticalAnomalyPoint(0.5f, 0.5f, 0.92f, isSpecularGlint = true, signatureKind = "CAMERA_GLINT")
        val lock = tracker.processFrame(listOf(pt), sensitivity = 0.7f, nowUptimeMs = 5_000L, isStrobeMode = true)
        assertEquals(1, lock.confirmedPoints.size)

        val stillAlive = tracker.processFrame(emptyList(), sensitivity = 0.7f, nowUptimeMs = 6_250L, isStrobeMode = true)
        assertEquals(1, stillAlive.confirmedPoints.size)

        val expired = tracker.processFrame(emptyList(), sensitivity = 0.7f, nowUptimeMs = 6_600L, isStrobeMode = true)
        assertTrue(expired.confirmedPoints.isEmpty())
    }

    // =========================================================================
    // F12: Authentic Optical Enhancement Visual Modes Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f12_01_nightCovertMatrixZerosAllGreenAndBlueOutputChannels() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.NIGHT_COVERT)
        val m = cfg.colorMatrixValues
        assertEquals(20, m.size)
        // Row 1 (Green): indices 5..9 must all be 0f
        for (i in 5..9) assertEquals(0f, m[i], 0.0001f)
        // Row 2 (Blue): indices 10..14 must all be 0f
        for (i in 10..14) assertEquals(0f, m[i], 0.0001f)
        assertTrue(cfg.preservesOnlyRedChannel)
    }

    @Test
    fun e2e_t2_f12_02_irThermalMatrixIsNonIdentityWithPositiveEvCompensation() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.IR_THERMAL)
        assertFalse(cfg.isIdentityMatrix)
        assertTrue("IR_THERMAL must use positive EV boost", cfg.exposureCompensationEvDelta > 0f)
    }

    @Test
    fun e2e_t2_f12_03_lensReflectionModeUsesNegativeEvToSuppressDiffuseClutter() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.LENS_REFLECTION)
        assertFalse(cfg.isIdentityMatrix)
        assertTrue("LENS_REFLECTION must use negative EV", cfg.exposureCompensationEvDelta < 0f)
    }

    @Test
    fun e2e_t2_f12_04_mutatingReturnedColorMatrixDoesNotCorruptSubsequentCalls() {
        val first = OpticalFilterConfigs.forMode(ScannerFilterMode.IR_THERMAL)
        val original0 = first.colorMatrixValues[0]
        first.colorMatrixValues[0] = -999f
        val second = OpticalFilterConfigs.forMode(ScannerFilterMode.IR_THERMAL)
        assertEquals(original0, second.colorMatrixValues[0], 0.0001f)
    }

    @Test
    fun e2e_t2_f12_05_everyFilterModeProducesFinite20ElementColorMatrix() {
        ScannerFilterMode.entries.forEach { mode ->
            val cfg = OpticalFilterConfigs.forMode(mode)
            assertEquals(20, cfg.colorMatrixValues.size)
            assertTrue(cfg.colorMatrixValues.all { it.isFinite() })
            assertTrue(cfg.exposureCompensationEvDelta.isFinite())
        }
    }

    @Test
    fun e2e_t2_f12_06_naturalModeIsStrictIdentityWithZeroEvDelta() {
        val cfg = OpticalFilterConfigs.forMode(ScannerFilterMode.NATURAL)
        assertTrue(cfg.isIdentityMatrix)
        assertEquals(0f, cfg.exposureCompensationEvDelta, 0.0001f)
        assertEquals(1f, cfg.colorMatrixValues[0], 0.0001f)
        assertEquals(1f, cfg.colorMatrixValues[6], 0.0001f)
        assertEquals(1f, cfg.colorMatrixValues[12], 0.0001f)
        assertEquals(1f, cfg.colorMatrixValues[18], 0.0001f)
    }

    @Test
    fun e2e_t2_f12_07_opticalModesHaveDistinctMatricesBetweenIrReflectionCovertAndNatural() {
        val matrices = listOf(
            ScannerFilterMode.NATURAL,
            ScannerFilterMode.IR_THERMAL,
            ScannerFilterMode.LENS_REFLECTION,
            ScannerFilterMode.NIGHT_COVERT
        ).map { OpticalFilterConfigs.forMode(it).colorMatrixValues.toList() }
        assertEquals(4, matrices.toSet().size)
    }

    // =========================================================================
    // F13: Low-Latency AI Recognition, Pass-2 Crops & Offline Fallback Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f13_01_malformedNonJsonResponseReturnsSafeEmptyResultWithoutCrash() {
        val (_, devices) = AiObjectRecognitionService.parseVisionResponseJson(
            jsonString = "<<<CORRUPTED NON-JSON GARBAGE>>>",
            roomLocation = "Bedroom",
            cameraZoomRatio = 2.0f
        )
        assertTrue(devices.isEmpty())
    }

    @Test
    fun e2e_t2_f13_02_fencedJsonWithLiteralNullsAndNanRangeParsesSafely() {
        val fenced = """
            ```json
            {
              "sceneSummary": null,
              "detections": [
                {
                  "objectName": "Clock Pinhole",
                  "matchedSignatureId": null,
                  "deviceCategory": "HIDDEN_CAMERA",
                  "cameraVisualCues": null,
                  "concealmentHost": "Desk",
                  "threatLevel": "HIGH",
                  "confidence": 85,
                  "estimatedRangeMeters": "NaN",
                  "explanation": "Small dark lens",
                  "mitigationStep": null,
                  "boxYMin": 100, "boxXMin": 100, "boxYMax": 300, "boxXMax": 300
                }
              ]
            }
            ```
        """.trimIndent()
        val (summary, devices) = AiObjectRecognitionService.parseVisionResponseJson(fenced, "Desk", 2.0f)
        assertFalse(summary.equals("null", ignoreCase = true))
        assertEquals(1, devices.size)
        assertNull(devices.first().matchedSignatureId)
        assertEquals(0f, devices.first().estimatedRangeMeters, 0.001f)
    }

    @Test
    fun e2e_t2_f13_03_offlineFallbackProducesZeroFalsePositivesOnQuietRoom() {
        val result = OnDeviceVisionFallback().analyze(
            roomLocation = "Quiet Hotel Room",
            telemetryContext = VisionTelemetryContext(
                opticalHotspots = emptyList(),
                currentMagneticUt = 44.0f,
                magneticDeltaUt = 1.2f,
                acRippleRmsUt = 0.2f,
                wirelessSignals = listOf(SyntheticWirelessScanBuilder.benignBleSpeakerItem())
            ),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 10_000L
        )
        assertTrue("Quiet room fallback must return 0 false detections", result.devices.isEmpty())
    }

    @Test
    fun e2e_t2_f13_04_offlineFallbackCorroboratesRealIrPlusMagneticSpike() {
        val result = OnDeviceVisionFallback().analyze(
            roomLocation = "Suite 402",
            telemetryContext = VisionTelemetryContext(
                opticalHotspots = listOf(
                    OpticalAnomalyPoint(0.45f, 0.35f, 0.94f, isSpecularGlint = false, signatureKind = "IR_SIGNAL")
                ),
                currentMagneticUt = 112f,
                magneticDeltaUt = 64f,
                acRippleRmsUt = 3.1f
            ),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 20_000L
        )
        assertTrue(result.fromOfflineFallback)
        assertTrue(result.devices.isNotEmpty())
    }

    @Test
    fun e2e_t2_f13_05_rejectedPass2CropDropsFalsePositiveDetection() {
        val candidate = AiRecognizedDevice(
            objectName = "Wall Outlet Reflection",
            concealmentHost = "Wall",
            threatLevel = "MEDIUM",
            confidence = 62,
            explanation = "Candidate",
            mitigationStep = "Check"
        )
        val rejected = AiObjectRecognitionService.parseCropVerificationJson(
            """{"confirmed": false, "refinedConfidence": 18, "visualEvidence": "Plain plastic screw"}""",
            candidate
        )
        assertNull(rejected)
    }

    @Test
    fun e2e_t2_f13_06_cameraFrameCaptureBufferCancelsCleanlyOnPendingReset() = runTest {
        val buffer = CameraFrameCaptureBuffer()
        val deferred = async {
            buffer.captureNextFrame(viewportAspectRatio = 0.75f, useFrontCamera = false, timeoutMs = 5_000L)
        }
        kotlinx.coroutines.yield()
        buffer.cancelPending()
        assertNull(deferred.await())
    }

    @Test
    fun e2e_t2_f13_07_unconfiguredAiServiceFallsBackOfflineWithoutThrowing() = runTest {
        val svc = AiObjectRecognitionService(appContext = null, clock = FakeMonotonicClock())
        assertFalse(svc.isCloudConfigured)
        val res = svc.analyzeFrame(
            frameJpeg = ByteArray(16),
            width = 160,
            height = 120,
            roomLocation = "Bedroom",
            telemetryContext = VisionTelemetryContext(),
            activeCatalogDigest = "",
            useFastModel = true
        )
        assertTrue(res.isSuccess)
        assertTrue(res.getOrThrow().fromOfflineFallback)
    }

    // =========================================================================
    // F14: Multi-Modal Fusion, Signature Corroboration & Zoom Presets Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f14_01_zoomPresetsNeverCrashInsideLegacyDangerRange2_6To3_0() {
        listOf(2.6f, 2.75f, 2.8f, 2.95f, 2.999f).forEach { maxZ ->
            val presets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(maxZ)
            assertTrue("Expected non-empty presets for maxZ=$maxZ", presets.isNotEmpty())
            assertTrue(presets.all { it.first >= 1.0f && it.first <= maxZ + 0.001f })
        }
    }

    @Test
    fun e2e_t2_f14_02_zoomPresetsHandleNanInfinityZeroAndNegativeSafely() {
        listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -2.5f).forEach { bad ->
            val presets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(bad)
            assertTrue("Expected safe fallback presets for $bad", presets.isNotEmpty())
            assertEquals(1.0f, presets.first().first, 0.001f)
        }
    }

    @Test
    fun e2e_t2_f14_03_zoomPresetLabelsRemainPeriodFormattedUnderGermanCommaLocale() {
        E2eHardwareShadows.withDefaultLocale("de-DE") {
            val presets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(4.0f)
            assertTrue(presets.none { it.second.contains(',') })
        }
    }

    @Test
    fun e2e_t2_f14_04_rfStopwordsPreventBenignHome5gAndBleSpeakerFalseMatches() {
        val benignSignals = listOf(
            WirelessSignalItem(
                id = "w1", nameOrSsid = "Home_5G", bssidOrMac = "02:00:00:00:00:01",
                rssiDbm = -52, frequencyMhz = 5180, protocol = "Wi-Fi",
                isHiddenSsid = false, threatLevel = "LOW", vendorHint = "Generic", riskReason = "Normal"
            ),
            SyntheticWirelessScanBuilder.benignBleSpeakerItem()
        )
        val tracked = AiRecognizedDevice(
            objectName = "Wall Frame",
            concealmentHost = "Wall",
            threatLevel = "LOW",
            confidence = 65,
            explanation = "Anchor",
            mitigationStep = "None",
            isLiveTracked = true
        )
        val match = DeviceSignatureMatcher.matchTrackedObject(
            tracked = tracked,
            nearbySpot = null,
            sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, baselineUt = 44f, deltaUt = 0f),
            wirelessSignals = benignSignals,
            activeSignatures = DeviceSignatureCatalog.defaultSignatures
        )
        assertNull("Benign Home_5G and BLE_Speaker must not falsely match covert signature", match)
    }

    @Test
    fun e2e_t2_f14_05_uncorroboratedWallEdgeBlobsNeverEmitStandaloneFalseDetections() {
        val blob = AiRecognizedDevice(
            objectName = "Motion Anchor #9",
            concealmentHost = "Wall",
            deviceCategory = "CONSUMER_ELECTRONICS",
            threatLevel = "LOW",
            confidence = 75,
            explanation = "Edge",
            mitigationStep = "None",
            trackingId = 9,
            isLiveTracked = true,
            detectedAtUptimeMs = 5_000L
        )
        val fused = LiveObjectFusionEngine.fuse(
            geminiRawList = emptyList(),
            mlKitList = listOf(blob),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(magnitudeUt = 44f, baselineUt = 44f, deltaUt = 0f),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 5_000L
        )
        assertTrue(fused.isEmpty())
    }

    @Test
    fun e2e_t2_f14_06_concealmentHostsFilterExcludesNonConcealmentConsumerAppliances() {
        val smokeCam = AiRecognizedDevice(
            objectName = "Smoke Detector Fixture",
            concealmentHost = "Ceiling Smoke Detector",
            deviceCategory = "HIDDEN_CAMERA",
            threatLevel = "HIGH",
            confidence = 84,
            explanation = "Vent aperture",
            mitigationStep = "Inspect",
            detectedAtUptimeMs = 10_000L
        )
        val tv = AiRecognizedDevice(
            objectName = "Flat Screen Television",
            concealmentHost = "Stand",
            deviceCategory = "CONSUMER_ELECTRONICS",
            threatLevel = "LOW",
            confidence = 88,
            explanation = "Living room TV",
            mitigationStep = "None",
            detectedAtUptimeMs = 10_000L
        )
        val fused = LiveObjectFusionEngine.fuse(
            geminiRawList = listOf(smokeCam, tv),
            mlKitList = emptyList(),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(targetFilter = AiDetectionTargetFilter.CONCEALMENT_HOSTS),
            activeSignatures = emptyList(),
            nowUptimeMs = 10_000L
        )
        assertEquals(1, fused.size)
        assertEquals("Smoke Detector Fixture", fused.first().objectName)
    }

    @Test
    fun e2e_t2_f14_07_mutedCatalogSignaturesAreExcludedFromHydration() {
        val mutedAll = DeviceSignatureCatalog.defaultSignatures.map { it.copy(isActiveInDetector = false) }
        val dev = AiRecognizedDevice(
            objectName = "Smoke Detector Camera",
            concealmentHost = "Ceiling",
            deviceCategory = "HIDDEN_CAMERA",
            threatLevel = "CRITICAL",
            confidence = 90,
            explanation = "Pinhole",
            mitigationStep = "Inspect",
            matchedSignatureId = null
        )
        val hydrated = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(dev, mutedAll)
        assertNull("Muted catalog signatures must not hydrate detections", hydrated.matchedSignatureId)
    }
}
