package com.example.e2e.tier3

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.core.covert.CovertModePolicy
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.OnDeviceVisionFallback
import com.example.data.ai.VisionTelemetryContext
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.DetectionType
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ScanLog
import com.example.data.model.ScannerFilterMode
import com.example.data.model.SensorSnapshot
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.MagneticAnomalyEngine
import com.example.data.sensors.MagnetometerSensorManager
import com.example.data.sensors.ProximityLightSensorManager
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.e2e.harness.SyntheticUltrasonicPcmBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.e2e.harness.TestDispatcherProvider
import com.example.util.DeviceSignatureMatcher
import com.example.util.DifferentialStrobeGlintAnalyzer
import com.example.util.MultiModalFusionEngine
import com.example.util.OpticalFilterConfigs
import com.example.util.OpticalHotspotTracker
import com.example.util.RealTimeVisionAnalyzer
import com.example.util.StrobeFrameOutcome
import com.example.util.StrobeRejectionReason
import com.example.util.StrobeSessionController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

/**
 * Tier 3 Pairwise Cross-Feature E2E Suite — Vision, AI, Sensors, Sonar & Covert Interlock
 * (`E2E-T3-15` .. `E2E-T3-28`).
 *
 * Covers 14 strictly unique cross-feature combinations defined in `TEST_INFRA.md § Tier 3 Canonical Pairwise Index`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier3SensorsVisionCovertPairwiseTest {

    private fun runWithE2eEnv(
        testName: String,
        grantAllPermissionsOnStart: Boolean = true,
        useFakeSonarPort: Boolean = false,
        registerShadowSensors: Boolean = false,
        block: suspend (CameraScoutE2eRule) -> Unit
    ) {
        val env = CameraScoutE2eRule(
            grantAllPermissionsOnStart = grantAllPermissionsOnStart,
            completeOnboardingOnStart = true,
            cloudAvailable = false,
            useFakeSonarPort = useFakeSonarPort,
            registerShadowSensors = registerShadowSensors
        )
        val statement = env.apply(
            object : Statement() {
                override fun evaluate() {
                    runBlocking {
                        block(env)
                    }
                }
            },
            Description.createTestDescription(Tier3SensorsVisionCovertPairwiseTest::class.java, testName)
        )
        statement.evaluate()
    }

    private suspend fun waitUntilCondition(
        timeoutMs: Long = 5_000L,
        message: String = "Condition timed out",
        condition: suspend () -> Boolean
    ) {
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadlineNs) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            delay(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(message, condition())
    }

    /**
     * E2E-T3-15 (`F10×F11`): Simultaneous 850nm IR detection + differential strobe `2×2` pinpoint
     * glint separation while rejecting a `40×40` bright white ceiling lamp.
     */
    @Test
    fun e2e_t3_15() = runTest {
        val clock = FakeMonotonicClock(initialUptimeMs = 10_000L)

        // Torch-OFF frame: clipped Y=255 850nm IR LED + unsaturated magenta halo at (320, 240)
        // plus static 40x40 bright white ceiling lamp at (960, 200)
        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 22, torchActive = false)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(offFrame, 320, 240)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(offFrame, 960, 200)

        // 1. F10 Near-IR detector locks the 850nm IR emitter and rejects the 40x40 ceiling lamp
        val irPoints = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = offFrame,
            irSensitivity = 0.70f,
            glintThreshold = 0.70f,
            isReflectionMode = false
        )
        assertEquals("Expected exactly 1 IR emitter lock and 0 ceiling-lamp false positives", 1, irPoints.size)
        val irLock = irPoints.first()
        assertEquals("IR_SIGNAL", irLock.signatureKind)
        assertTrue("IR X should map near 0.25 (was ${irLock.normalizedX})", abs(irLock.normalizedX - 0.25f) < 0.03f)
        assertTrue("IR Y should map near 0.33 (was ${irLock.normalizedY})", abs(irLock.normalizedY - 0.333f) < 0.03f)

        // 2. F11 Differential torch-strobe with HAL 2-frame settle discards static IR LED & lamp,
        //    and isolates ONLY the newly revealed 2x2 retro-reflective lens glint under +2px jitter
        val torchLog = mutableListOf<Boolean>()
        val strobe = StrobeSessionController(
            torchController = { enabled ->
                torchLog.add(enabled)
                true
            },
            clock = clock,
            settleFramesToDiscard = 2
        )
        assertTrue(strobe.start(isFrontCamera = false))

        // Discard 2 OFF settle frames
        assertEquals(StrobeFrameOutcome.Discarded, strobe.onFrame(offFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, strobe.onFrame(offFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)

        // Capture settled OFF baseline
        assertEquals(StrobeFrameOutcome.BaselineCaptured, strobe.onFrame(offFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)

        // Discard 2 ON settle frames (HAL lag)
        assertEquals(StrobeFrameOutcome.Discarded, strobe.onFrame(offFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, strobe.onFrame(offFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)

        // Settled ON frame: +22 global flash lift + same static IR LED & lamp + 2x2 lens glint at (642, 362)
        val onFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 44, torchActive = true)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(onFrame, 320, 240)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(onFrame, 960, 200)
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(onFrame, 642, 362, luma = 252)

        val outcome = strobe.onFrame(onFrame, sensitivity = 0.70f)
        assertTrue("Expected PairEvaluated outcome, got $outcome", outcome is StrobeFrameOutcome.PairEvaluated)
        val strobePoints = (outcome as StrobeFrameOutcome.PairEvaluated).points
        assertEquals("Strobe must isolate ONLY the 2x2 lens glint (separating IR LED & lamp)", 1, strobePoints.size)
        val glintLock = strobePoints.first()
        assertEquals("CAMERA_GLINT", glintLock.signatureKind)
        assertTrue(glintLock.isSpecularGlint)
        assertEquals(0f, glintLock.estimatedRangeMeters, 0.001f)
        assertTrue("Glint X should map near 0.50 (was ${glintLock.normalizedX})", abs(glintLock.normalizedX - 0.50f) < 0.03f)
        assertTrue("Glint Y should map near 0.50 (was ${glintLock.normalizedY})", abs(glintLock.normalizedY - 0.50f) < 0.03f)

        strobe.stop()
        assertEquals(false, torchLog.last())
    }

    /**
     * E2E-T3-16 (`F10×F14`): IR hotspot lock fuses with AI/tracked anchor & active signature catalog.
     */
    @Test
    fun e2e_t3_16() {
        val frame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 20)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(frame, 640, 360)

        val rawSpots = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = frame,
            irSensitivity = 0.65f,
            glintThreshold = 0.50f,
            isReflectionMode = false
        )
        assertEquals(1, rawSpots.size)

        // Confirm temporal lock across 3 frames in OpticalHotspotTracker
        val tracker = OpticalHotspotTracker()
        tracker.processFrame(rawSpots, sensitivity = 0.65f, nowUptimeMs = 10_000L)
        tracker.processFrame(rawSpots, sensitivity = 0.65f, nowUptimeMs = 10_033L)
        val confirmed = tracker.processFrame(rawSpots, sensitivity = 0.65f, nowUptimeMs = 10_066L).confirmedPoints
        assertEquals(1, confirmed.size)
        assertEquals("IR_SIGNAL", confirmed.first().signatureKind)

        val aiDetection = AiRecognizedDevice(
            objectName = "Smoke Detector Covert Camera",
            concealmentHost = "Ceiling",
            threatLevel = "CRITICAL",
            confidence = 80,
            explanation = "Recessed circular lens in vent",
            mitigationStep = "",
            boxCenterX = 0.51f,
            boxCenterY = 0.49f,
            boxXMin = 0.38f,
            boxYMin = 0.36f,
            boxXMax = 0.64f,
            boxYMax = 0.62f,
            matchedSignatureId = null,
            deviceCategory = "HIDDEN_CAMERA",
            detectedAtUptimeMs = 10_066L
        )
        val motionAnchor = aiDetection.copy(
            trackingId = 7,
            isLiveTracked = true,
            boxCenterX = 0.53f,
            boxCenterY = 0.51f,
            boxXMin = 0.40f,
            boxYMin = 0.38f,
            boxXMax = 0.66f,
            boxYMax = 0.64f
        )

        val fusionEngine = MultiModalFusionEngine()
        val fused = fusionEngine.fuse(
            aiDetections = listOf(aiDetection),
            motionAnchors = listOf(motionAnchor),
            opticalHotspots = confirmed,
            sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, baselineUt = 44f, deltaUt = 0f),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 10_100L
        )

        assertEquals(1, fused.size)
        val result = fused.first()
        assertTrue("Motion anchor must stabilize fused detection", result.isLiveTracked)
        assertEquals(7, result.trackingId)
        assertEquals("cam_smoke_detector", result.matchedSignatureId)
        assertEquals("Active 850/940nm IR Locked", result.irSignalStatus)
        assertEquals("Optical IR corroboration must boost confidence by +4", 84, result.confidence)

        // Muting cam_smoke_detector in catalog must prevent hydration
        val mutedCatalog = DeviceSignatureCatalog.defaultSignatures.map {
            if (it.id == "cam_smoke_detector") it.copy(isActiveInDetector = false) else it
        }
        val fusedMuted = fusionEngine.fuse(
            aiDetections = listOf(aiDetection),
            motionAnchors = listOf(motionAnchor),
            opticalHotspots = confirmed,
            sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, baselineUt = 44f, deltaUt = 0f),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(),
            activeSignatures = mutedCatalog,
            nowUptimeMs = 10_100L
        )
        assertNull("Muted catalog signature must never hydrate fused detection", fusedMuted.first().matchedSignatureId)
    }

    /**
     * E2E-T3-17 (`F11×F12`): `LENS_REFLECTION` negative-EV `ColorMatrix` paired with differential
     * strobe glint analyzer & strobe-aware hotspot tracker persistence.
     */
    @Test
    fun e2e_t3_17() {
        val config = OpticalFilterConfigs.forMode(ScannerFilterMode.LENS_REFLECTION)
        assertFalse("LENS_REFLECTION must apply a non-identity contrast ColorMatrix", config.isIdentityMatrix)
        assertTrue("LENS_REFLECTION must request strictly negative EV", config.exposureCompensationEvDelta < 0f)
        assertEquals(-1.5f, config.exposureCompensationEvDelta, 0.01f)
        assertEquals(-3, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.LENS_REFLECTION, -12, 12, 0.5f))

        // ColorMatrix suppresses dim diffuse wall clutter while keeping pinpoint glint saturated
        val (wallR, wallG, wallB) = OpticalFilterConfigs.applyColorMatrixRgb(config.colorMatrixValues, 40, 40, 40)
        val (glintR, glintG, glintB) = OpticalFilterConfigs.applyColorMatrixRgb(config.colorMatrixValues, 250, 250, 250)
        assertTrue("Diffuse wall luminance must be crushed ($wallR < 20)", wallR < 20 && wallG < 20 && wallB < 20)
        assertEquals(Triple(255, 255, 255), Triple(glintR, glintG, glintB))

        // Pair with DifferentialStrobeGlintAnalyzer on OFF vs ON frames with 2x2 pinpoint at (700, 400)
        val offFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 30, torchActive = false)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(offFrame, 240, 200)
        val onFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 50, torchActive = true)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(onFrame, 240, 200)
        SyntheticOpticalFrameBuilder.addPinpointLensGlint(onFrame, 700, 400, luma = 252)

        val strobeAnalyzer = DifferentialStrobeGlintAnalyzer()
        assertNull(strobeAnalyzer.processOpticalFrame(offFrame, isTorchOn = false, sensitivity = 0.70f, timestampMs = 1_000L))
        val points = strobeAnalyzer.processOpticalFrame(onFrame, isTorchOn = true, sensitivity = 0.70f, timestampMs = 1_120L).orEmpty()
        assertEquals(1, points.size)
        val lock = points.first()
        assertEquals("CAMERA_GLINT", lock.signatureKind)
        assertEquals(0f, lock.estimatedRangeMeters, 0.001f)
        assertTrue(abs(lock.normalizedX - (700f / 1280f)) < 0.03f)
        assertTrue(abs(lock.normalizedY - (400f / 720f)) < 0.03f)

        // Verify reflection mode suppresses IR channel on single-frame analyzer while strobe tracker persists >= 1,200ms
        val irOnlyFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 20)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(irOnlyFrame, 640, 360)
        val reflectionIr = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = irOnlyFrame,
            irSensitivity = 0.80f,
            glintThreshold = 0.70f,
            isReflectionMode = true
        )
        assertTrue("LENS_REFLECTION mode must not emit IR_SIGNAL classifications", reflectionIr.none { it.signatureKind == "IR_SIGNAL" })

        val tracker = OpticalHotspotTracker()
        val firstRes = tracker.processFrame(points, sensitivity = 0.70f, nowUptimeMs = 20_000L, isStrobeMode = true)
        assertEquals(1, firstRes.confirmedPoints.size)
        assertTrue(firstRes.shouldTriggerAlert)
        val persisted = tracker.processFrame(emptyList(), sensitivity = 0.70f, nowUptimeMs = 21_250L, isStrobeMode = true)
        assertEquals("Strobe glint must persist >= 1,200 ms between flash pulses", 1, persisted.confirmedPoints.size)
    }

    /**
     * E2E-T3-18 (`F13×F14`): Offline `OnDeviceVisionFallback` + `MultiModalFusionEngine` + active
     * signature catalog corroboration (including zero quiet-room false positives and muted catalog exclusion).
     */
    @Test
    fun e2e_t3_18() = runTest {
        val clock = FakeMonotonicClock(initialUptimeMs = 5_000L)
        val dispatchers = TestDispatcherProvider(testScheduler)
        val service = AiObjectRecognitionService(
            appContext = null,
            clock = clock,
            dispatchers = dispatchers,
            activeSignaturesProvider = { DeviceSignatureCatalog.defaultSignatures }
        )
        val fusion = MultiModalFusionEngine()

        // 1. Quiet room offline -> 0 detections from fallback and 0 from fusion
        val quietRes = service.analyzeFrame(
            frameJpeg = byteArrayOf(1, 2, 3),
            width = 1280,
            height = 720,
            roomLocation = "Hotel Room 412",
            telemetryContext = VisionTelemetryContext(
                opticalHotspots = emptyList(),
                currentMagneticUt = 45f,
                magneticDeltaUt = 1f,
                acRippleRmsUt = 0.1f,
                wirelessSignals = emptyList()
            ),
            activeCatalogDigest = "",
            useFastModel = true
        ).getOrThrow()
        assertTrue(quietRes.fromOfflineFallback)
        assertTrue("Quiet room must emit 0 offline fallback detections", quietRes.devices.isEmpty())

        // 2. Corroborated IR hotspot + magnetic anomaly + Hikvision Wi-Fi offline
        val irSpot = OpticalAnomalyPoint(
            normalizedX = 0.52f,
            normalizedY = 0.34f,
            intensity = 0.94f,
            isSpecularGlint = false,
            signatureKind = "IR_SIGNAL",
            label = "850nm IR Emitter",
            estimatedRangeMeters = 0f
        )
        val hikItem = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.hikvisionWifiScan(-44))!!
        val ctx = VisionTelemetryContext(
            opticalHotspots = listOf(irSpot),
            currentMagneticUt = 94f,
            magneticDeltaUt = 46f,
            acRippleRmsUt = 2.6f,
            wirelessSignals = listOf(hikItem)
        )
        val offlineRes = service.analyzeFrame(
            frameJpeg = byteArrayOf(1, 2, 3),
            width = 1280,
            height = 720,
            roomLocation = "Hotel Room 412",
            telemetryContext = ctx,
            activeCatalogDigest = "",
            useFastModel = false
        ).getOrThrow()
        assertTrue(offlineRes.fromOfflineFallback)
        assertEquals(1, offlineRes.devices.size)
        assertNotNull("Offline fallback must corroborate against active signature catalog", offlineRes.devices.first().matchedSignatureId)

        val fused = fusion.fuse(
            aiDetections = offlineRes.devices,
            motionAnchors = emptyList(),
            opticalHotspots = listOf(irSpot),
            sensorSnapshot = SensorSnapshot(
                magnitudeUt = 94f,
                baselineUt = 48f,
                deltaUt = 46f,
                acRippleRmsUt = 2.6f,
                signatureType = ElectronicSignatureType.SWITCHING_POWER_SUPPLY
            ),
            wirelessSignals = listOf(hikItem),
            settings = AiDetectorSettings(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = clock.uptimeMs()
        )
        assertEquals(1, fused.size)
        assertEquals("Active 850/940nm IR Locked", fused.first().irSignalStatus)
        assertNotNull(fused.first().matchedSignatureId)
        assertTrue(fused.first().electronicSignature.contains("Hikvision"))

        // 3. All signatures muted -> fallback never hydrates matchedSignatureId
        val allMuted = DeviceSignatureCatalog.defaultSignatures.map { it.copy(isActiveInDetector = false) }
        val mutedRes = OnDeviceVisionFallback().analyze(
            roomLocation = "Hotel Room 412",
            telemetryContext = ctx,
            activeSignatures = allMuted,
            nowUptimeMs = clock.uptimeMs()
        )
        assertEquals(1, mutedRes.devices.size)
        assertNull("Muted signatures must never match in offline fallback", mutedRes.devices.first().matchedSignatureId)
    }

    /**
     * E2E-T3-19 (`F14×F15`): Magnetometer `SWITCHING_POWER_SUPPLY` anomaly corroborates fused AI detection.
     */
    @Test
    fun e2e_t3_19() {
        val clock = FakeMonotonicClock(initialUptimeMs = 5_000L)
        val engine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = clock)
        engine.setAnomalyThreshold(85f)

        // Establish stationary geomagnetic baseline first
        val qId = SyntheticMagneticTrajectoryBuilder.eulerToQuaternion(0.0, 0.0, 0.0)
        var tNs = 1_000_000_000L
        repeat(15) {
            engine.updateRotationVector(qId[0], qId[1], qId[2], qId[3], timestampNanos = tNs)
            engine.processRawSample(18f, -24f, 32f, uncalibratedBiasUt = 2f, timestampNanos = tNs)
            clock.advanceByMs(20L)
            tNs += 20_000_000L
        }
        engine.calibrateBaseline()

        // Stream stationary AC switching power supply hum
        val humFrames = SyntheticMagneticTrajectoryBuilder.buildStationaryAcPowerSupplyHum(startTimestampNs = tNs)
        var latestEval: MagneticAnomalyEngine.SampleEvaluation? = null
        for (frame in humFrames) {
            engine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, timestampNanos = frame.timestampNs)
            latestEval = engine.processRawSample(
                rawX = frame.rawX,
                rawY = frame.rawY,
                rawZ = frame.rawZ,
                uncalibratedBiasUt = frame.uncalibratedBiasUt,
                timestampNanos = frame.timestampNs
            )
            clock.advanceByMs(20L)
        }

        val mag = latestEval!!.telemetry
        assertTrue("Expected magnetometer anomaly on AC switching hum", mag.isAnomalyDetected)
        assertEquals(ElectronicSignatureType.SWITCHING_POWER_SUPPLY, mag.signatureClass)
        assertTrue("Expected stationary AC ripple >= 2.2 µT (was ${mag.stationaryHumRmsUt})", mag.stationaryHumRmsUt >= 2.2f)

        // Feed live magnetometer telemetry into MultiModalFusionEngine alongside an AI detection
        val snapshot = SensorSnapshot(
            magnitudeUt = mag.magnitudeUt,
            baselineUt = mag.baselineMagnitudeUt,
            deltaUt = mag.scalarDeltaUt,
            acRippleRmsUt = mag.stationaryHumRmsUt,
            signatureType = mag.signatureClass
        )
        val candidate = AiRecognizedDevice(
            objectName = "USB Wall Charger Pinhole Camera",
            concealmentHost = "Wall Outlet",
            threatLevel = "CRITICAL",
            confidence = 84,
            explanation = "1.5mm dark glass aperture next to USB port",
            mitigationStep = "Unplug and inspect front plate",
            deviceCategory = "HIDDEN_CAMERA",
            detectedAtUptimeMs = clock.uptimeMs()
        )
        val fused = MultiModalFusionEngine().fuse(
            aiDetections = listOf(candidate),
            motionAnchors = emptyList(),
            opticalHotspots = emptyList(),
            sensorSnapshot = snapshot,
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = clock.uptimeMs()
        )

        assertEquals(1, fused.size)
        val sigText = fused.first().electronicSignature
        assertTrue(
            "Fused electronicSignature must carry SWITCHING_POWER_SUPPLY label (was '$sigText')",
            sigText.contains(ElectronicSignatureType.SWITCHING_POWER_SUPPLY.label)
        )
        assertTrue("Fused electronicSignature must include measured µT flux", sigText.contains("µT"))
    }

    /**
     * E2E-T3-20 (`F14×F16`): High-threat Hikvision/AirTag RF signal corroborates fused AI detection
     * even at strictly baseline magnetics, while benign `"Home_5G"` yields zero boost.
     */
    @Test
    fun e2e_t3_20() {
        val fusion = MultiModalFusionEngine()
        val baselineMag = SensorSnapshot(
            magnitudeUt = 45f,
            baselineUt = 45f,
            deltaUt = 0f,
            acRippleRmsUt = 0.2f,
            signatureType = ElectronicSignatureType.AMBIENT_BASELINE
        )
        val aiCam = AiRecognizedDevice(
            objectName = "Dome / Turret CCTV Security Camera",
            concealmentHost = "Ceiling Corner",
            threatLevel = "HIGH",
            confidence = 78,
            explanation = "Dark circular lens bezel",
            mitigationStep = "Verify disclosure",
            electronicSignature = "Active Electronic Circuitry",
            deviceCategory = "SECURITY_CAMERA",
            detectedAtUptimeMs = 5_000L
        )

        // 1. Hikvision Wi-Fi CRITICAL signal corroborates at baseline magnetics
        val hikWifi = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.hikvisionWifiScan(-46))!!
        assertEquals("CRITICAL", hikWifi.threatLevel)
        val fusedHik = fusion.fuse(
            aiDetections = listOf(aiCam),
            motionAnchors = emptyList(),
            opticalHotspots = emptyList(),
            sensorSnapshot = baselineMag,
            wirelessSignals = listOf(hikWifi),
            settings = AiDetectorSettings(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 5_100L
        ).single()
        assertEquals("High-threat RF must add +3 corroboration confidence boost", 81, fusedHik.confidence)
        assertTrue("Expected RF Hikvision corroboration in '${fusedHik.electronicSignature}'", fusedHik.electronicSignature.contains("Hikvision"))
        assertTrue("Expected measured -46 dBm in '${fusedHik.electronicSignature}'", fusedHik.electronicSignature.contains("-46 dBm"))

        // 2. Apple AirTag BLE tracker corroborates at baseline magnetics
        val airTag = SyntheticWirelessScanBuilder.airTagSignalItem(-48)
        val fusedAirTag = fusion.fuse(
            aiDetections = listOf(aiCam.copy(deviceCategory = "TRACKER_RF_BUG")),
            motionAnchors = emptyList(),
            opticalHotspots = emptyList(),
            sensorSnapshot = baselineMag,
            wirelessSignals = listOf(airTag),
            settings = AiDetectorSettings(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 5_100L
        ).single()
        assertEquals(81, fusedAirTag.confidence)
        assertTrue(fusedAirTag.electronicSignature.contains("Apple Find My"))

        // 3. Benign Home_5G Wi-Fi produces ZERO RF boost or false corroboration
        val benignWifi = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.benignHome5gWifiScan(-54))!!
        assertEquals("LOW", benignWifi.threatLevel)
        val fusedBenign = fusion.fuse(
            aiDetections = listOf(aiCam),
            motionAnchors = emptyList(),
            opticalHotspots = emptyList(),
            sensorSnapshot = baselineMag,
            wirelessSignals = listOf(benignWifi),
            settings = AiDetectorSettings(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 5_100L
        ).single()
        assertEquals("Benign Home_5G must not boost confidence", 78, fusedBenign.confidence)
        assertEquals("Active Electronic Circuitry", fusedBenign.electronicSignature)
    }

    /**
     * E2E-T3-21 (`F15×F17`): Magnetometer + ultrasonic sonar + lifecycle coordinator pause ALL
     * hardware atomically on `ON_STOP` with zero leaked listeners or audio handles.
     */
    @Test
    fun e2e_t3_21() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)
        E2eHardwareShadows.registerShadowHardwareSensors(app)
        E2eHardwareShadows.setMediaVolume(app, 8)
        E2eHardwareShadows.setWiredHeadsetConnected(app, false)

        val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val shadowSm = shadowOf(sensorManager)

        val echoFrame = SyntheticUltrasonicPcmBuilder.generateActiveChirpWithEcho(distanceCm = 32.0f)
        val backend = SyntheticUltrasonicPcmBuilder.FakeSonarAudioBackend(
            framesToDeliver = listOf(echoFrame),
            repeatIndefinitely = true
        )
        val dispatchers = TestDispatcherProvider(testScheduler)
        val clock = FakeMonotonicClock()

        val magSource = MagnetometerSensorManager(app, clock = clock)
        val rfScanner = WirelessSpectrumScanner(app, clock = clock, dispatchers = dispatchers, externalScope = backgroundScope)
        val sonar = ProximityLightSensorManager(
            context = app,
            clock = clock,
            dispatchers = dispatchers,
            audioBackend = backend,
            externalScope = backgroundScope
        )
        val coordinator = CameraScoutLifecycleSensorCoordinator(
            magnetometerSource = magSource,
            wirelessScanner = rfScanner,
            acousticSonar = sonar
        )

        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.lifecycle.addObserver(coordinator)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        coordinator.setActiveSensorSurface(true)

        rfScanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = true)
        assertTrue("Magnetometer listener must be active after ON_START", shadowSm.hasListener(magSource))
        assertTrue("Wireless sweep must be active", rfScanner.isScanning.value)

        val verifiedMidStream = CompletableDeferred<Unit>()
        val watcher = launch {
            val locked = sonar.proximityState.first { it.hasUltrasonicEchoLock }
            assertEquals(1, backend.activeInputs.get())
            assertEquals(1, backend.activeOutputs.get())
            assertEquals(32.0f, locked.ultrasonicDistanceCm!!, 3.5f)
            assertTrue(shadowSm.hasListener(magSource))

            // Dispatch ON_STOP mid-stream -> atomic pause of magnetometer, sonar, and RF!
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            verifiedMidStream.complete(Unit)
        }

        sonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
        runCurrent()
        verifiedMidStream.await()
        watcher.join()
        advanceUntilIdle()

        assertFalse("Magnetometer listener must unregister on ON_STOP", shadowSm.hasListener(magSource))
        assertFalse("Wireless sweep must stop on ON_STOP", rfScanner.isScanning.value)
        assertEquals(UltrasonicSonarMode.STANDBY, sonar.sonarMode.value)
        assertEquals("0 AudioRecord instances may remain active after ON_STOP", 0, backend.activeInputs.get())
        assertEquals("0 AudioTrack instances may remain active after ON_STOP", 0, backend.activeOutputs.get())

        coordinator.releaseAll()
    }

    /**
     * E2E-T3-22 (`F16×F6`): Custom user RF/BLE signature matches newly discovered wireless scan
     * result dynamically while benign `"Home_5G"` / `"BLE_Speaker"` never false-match.
     */
    @Test
    fun e2e_t3_22() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        E2eHardwareShadows.grantAllRuntimePermissions(app)

        val db = CameraScoutSignatureDatabase.buildInMemory(app)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            repo.ensureSeeded()

            val customRfSig = DeviceSignatureEntity(
                id = "custom_sentinel_x99",
                name = "Stealth SentinelX99 RF Bug",
                category = "TRACKER_RF_BUG",
                threatLevel = "CRITICAL",
                cameraAppearance = "Small matte RF module hidden near trim",
                irCameraLook = "No IR LED",
                glintCameraLook = "No lens glint",
                shapeGeometry = "COMPACT_RECT_BLOCK",
                aspectRatioMin = 0.6f,
                aspectRatioMax = 1.6f,
                hasDarkApertureCore = false,
                emitsNearIr = false,
                hasRetroReflectiveGlint = false,
                expectedMagneticMinUt = 55f,
                expectedMagneticMaxUt = 180f,
                acRippleExpected = true,
                wirelessSignatureHint = "SentinelX99_Tracker",
                commonConcealmentHosts = "Desk drawer, bumper cavity",
                inspectionChecklist = "Trace RSSI gradient and remove RF bug.",
                isActiveInDetector = true,
                isCustomUserEntry = true,
                ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID
            )
            repo.addCustomSignature(customRfSig, ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID)

            val wifiManager = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            shadowOf(wifiManager).setScanResults(
                listOf(
                    SyntheticWirelessScanBuilder.buildWifiScanResult(
                        ssid = "SentinelX99_Tracker_01",
                        bssid = "DE:AD:BE:EF:11:22",
                        rssiDbm = -44,
                        useApi33WifiSsidOnly = true
                    )
                )
            )

            val scanner = WirelessSpectrumScanner(
                context = app,
                clock = FakeMonotonicClock(),
                dispatchers = TestDispatcherProvider(testScheduler),
                externalScope = backgroundScope
            )
            scanner.startBoundedSweep(durationMs = 2_000L, includeWifi = true, includeBle = false)
            val discovered = scanner.wirelessSignals.value
            assertTrue("Expected discovered SentinelX99 wireless signal", discovered.any { it.nameOrSsid == "SentinelX99_Tracker_01" })

            val activeCatalog = repo.observeActiveForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            val trackedProbe = AiRecognizedDevice(
                objectName = "Unknown RF Module",
                concealmentHost = "Under Desk",
                threatLevel = "MEDIUM",
                confidence = 68,
                explanation = "RF proximity spike",
                mitigationStep = "Inspect",
                boxXMin = 0.40f,
                boxYMin = 0.40f,
                boxXMax = 0.60f,
                boxYMax = 0.60f,
                shapeProfile = "Compact Rect Contour"
            )
            val emSnap = SensorSnapshot(magnitudeUt = 82f, baselineUt = 46f, deltaUt = 36f, acRippleRmsUt = 2.0f)

            val matched = DeviceSignatureMatcher.matchTrackedObject(
                tracked = trackedProbe,
                nearbySpot = null,
                sensorSnapshot = emSnap,
                wirelessSignals = discovered,
                activeSignatures = activeCatalog
            )
            assertNotNull("Custom RF signature must match discovered SentinelX99 scan dynamically", matched)
            assertEquals("custom_sentinel_x99", matched!!.signature.id)
            assertTrue("Match cues must include RF Match (${matched.matchedCues})", matched.matchedCues.contains("RF Match"))

            // Negative check: benign Home_5G + BLE_Speaker at baseline magnetics must yield ZERO matches
            val benignSignals = listOf(
                WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.benignHome5gWifiScan(-54))!!,
                SyntheticWirelessScanBuilder.benignBleSpeakerItem(-62)
            )
            val benignMatch = DeviceSignatureMatcher.matchTrackedObject(
                tracked = trackedProbe,
                nearbySpot = null,
                sensorSnapshot = SensorSnapshot(magnitudeUt = 45f, baselineUt = 45f, deltaUt = 0f, acRippleRmsUt = 0.1f),
                wirelessSignals = benignSignals,
                activeSignatures = activeCatalog
            )
            assertNull("Benign Home_5G and BLE_Speaker must never false-match catalog signatures", benignMatch)

            // Muting the custom signature dynamically removes it from active matching
            repo.setSignatureActiveForOwner(SessionState.LOCAL_GUEST_OWNER_ID, "custom_sentinel_x99", isActive = false)
            val afterMuteCatalog = repo.observeActiveForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            val matchAfterMute = DeviceSignatureMatcher.matchTrackedObject(
                tracked = trackedProbe,
                nearbySpot = null,
                sensorSnapshot = emSnap,
                wirelessSignals = discovered,
                activeSignatures = afterMuteCatalog
            )
            assertTrue(
                "Muted custom signature must no longer be matched",
                matchAfterMute?.signature?.id != "custom_sentinel_x99"
            )

            scanner.release()
        } finally {
            db.close()
        }
    }

    /**
     * E2E-T3-23 (`F13×F8`): Persisted `AiDetectorSettings` (cadence/confidence/model precision/
     * max labels/target filter) governs `AiObjectRecognitionService` model routing + fusion filtering.
     */
    @Test
    fun e2e_t3_23() = runBlocking {
        val tempDir = kotlin.io.path.createTempDirectory("t3_23_ai_prefs").toFile()
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ds = PreferenceDataStoreFactory.create(
                scope = dsScope,
                produceFile = { File(tempDir, "ai_settings.preferences_pb") }
            )
            val prefsRepo = PreferencesRepository(ds)

            val customSettings = AiDetectorSettings(
                isContinuousLiveEnabled = true,
                minConfidencePercent = 82,
                targetFilter = AiDetectionTargetFilter.HIGH_THREAT_ONLY,
                cadenceMode = AiScanCadenceMode.RAPID_SWEEP,
                maxLabelsOnScreen = 3,
                aiModelMode = AiModelPrecisionMode.AUTO_HYBRID
            )
            prefsRepo.saveAiDetectorSettings(customSettings)

            val loaded = prefsRepo.aiDetectorSettingsFlow.first()
            assertEquals(82, loaded.minConfidencePercent)
            assertEquals(AiDetectionTargetFilter.HIGH_THREAT_ONLY, loaded.targetFilter)
            assertEquals(AiScanCadenceMode.RAPID_SWEEP, loaded.cadenceMode)
            assertEquals(3, loaded.maxLabelsOnScreen)
            assertEquals(AiModelPrecisionMode.AUTO_HYBRID, loaded.aiModelMode)

            // Verify model routing respects persisted precision & cadence
            assertTrue(
                "AUTO_HYBRID continuous background sweep must use Fast Lite model",
                AiObjectRecognitionService.resolveUseFastModel(loaded.aiModelMode, loaded.cadenceMode, isContinuousBackground = true)
            )
            assertFalse(
                "AUTO_HYBRID manual deep scan must use Flash 3.8 Deep model",
                AiObjectRecognitionService.resolveUseFastModel(loaded.aiModelMode, loaded.cadenceMode, isContinuousBackground = false)
            )

            prefsRepo.saveAiDetectorSettings(loaded.copy(aiModelMode = AiModelPrecisionMode.GEMINI_FLASH_DEEP))
            val deepPrefs = prefsRepo.aiDetectorSettingsFlow.first()
            assertFalse(
                AiObjectRecognitionService.resolveUseFastModel(deepPrefs.aiModelMode, deepPrefs.cadenceMode, isContinuousBackground = true)
            )

            // Verify persisted confidence floor (82%), target filter (HIGH_THREAT_ONLY), and maxLabelsOnScreen (3)
            val candidates = listOf(
                AiRecognizedDevice("Hidden Cam 1", "Clock", "CRITICAL", 94, "e", "m", deviceCategory = "HIDDEN_CAMERA", detectedAtUptimeMs = 1_000L),
                AiRecognizedDevice("Hidden Cam 2", "Charger", "CRITICAL", 91, "e", "m", deviceCategory = "HIDDEN_CAMERA", detectedAtUptimeMs = 1_000L),
                AiRecognizedDevice("Dome Cam 3", "Ceiling", "HIGH", 88, "e", "m", deviceCategory = "SECURITY_CAMERA", detectedAtUptimeMs = 1_000L),
                AiRecognizedDevice("Bullet Cam 4", "Wall", "HIGH", 85, "e", "m", deviceCategory = "SECURITY_CAMERA", detectedAtUptimeMs = 1_000L),
                AiRecognizedDevice("Low Conf Cam 5", "Shelf", "HIGH", 76, "e", "m", deviceCategory = "SECURITY_CAMERA", detectedAtUptimeMs = 1_000L),
                AiRecognizedDevice("Benign Smart TV", "Wall", "LOW", 95, "e", "m", deviceCategory = "CONSUMER_ELECTRONICS", detectedAtUptimeMs = 1_000L)
            )
            val fused = MultiModalFusionEngine().fuse(
                aiDetections = candidates,
                motionAnchors = emptyList(),
                opticalHotspots = emptyList(),
                sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, baselineUt = 44f, deltaUt = 0f),
                wirelessSignals = emptyList(),
                settings = loaded,
                activeSignatures = emptyList(),
                nowUptimeMs = 1_100L
            )
            assertEquals("Output must be capped to persisted maxLabelsOnScreen == 3", 3, fused.size)
            assertTrue("All surviving items must meet persisted minConfidencePercent >= 82", fused.all { it.confidence >= 82 })
            assertTrue("LOW consumer electronics must be filtered by HIGH_THREAT_ONLY", fused.none { it.objectName == "Benign Smart TV" })
            assertTrue("76% candidate below 82% threshold must be dropped", fused.none { it.objectName == "Low Conf Cam 5" })
        } finally {
            dsScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    /**
     * E2E-T3-24 (`F11×F19`): Covert Stealth emission interlock blocks strobe & commands torch OFF
     * unless explicitly overridden, and re-locks immediately when Blackout Veil engages.
     */
    @Test
    fun e2e_t3_24() = runWithE2eEnv(testName = "e2e_t3_24") { env ->
        val torchLog = mutableListOf<Boolean>()
        val strobe = StrobeSessionController(
            torchController = { enabled ->
                torchLog.add(enabled)
                true
            },
            clock = env.clock,
            settleFramesToDiscard = 2
        )

        // 1. Arm strobe in Tactical Dark and advance to active torch-ON phase
        val normalPolicy = env.container.covertRuntimeState.value.policy
        assertTrue(normalPolicy.torchAndStrobeAllowed)
        assertTrue(strobe.start(isFrontCamera = false, covertPolicy = normalPolicy))
        val darkFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 25)
        strobe.onFrame(darkFrame, sensitivity = 0.70f, covertPolicy = normalPolicy) // settle 1
        strobe.onFrame(darkFrame, sensitivity = 0.70f, covertPolicy = normalPolicy) // settle 2
        assertEquals(StrobeFrameOutcome.BaselineCaptured, strobe.onFrame(darkFrame, sensitivity = 0.70f, covertPolicy = normalPolicy))
        assertTrue("Torch should be commanded ON during active strobe capture", strobe.state.value.torchCommandedOn)
        assertEquals(true, torchLog.last())

        // 2. Engage Covert Stealth -> interlock immediately kills strobe & commands torch OFF
        env.container.setThemeModeImmediate(ThemeMode.COVERT_STEALTH)
        val covertPolicy = env.container.covertRuntimeState.value.policy
        assertTrue(covertPolicy.isCovertActive)
        assertFalse(covertPolicy.torchAndStrobeAllowed)

        strobe.enforcePolicy(isFrontCamera = false, covertPolicy = covertPolicy)
        assertFalse("Strobe must disarm under Covert interlock", strobe.state.value.isActive)
        assertFalse("Torch must be commanded OFF under Covert interlock", strobe.state.value.torchCommandedOn)
        assertEquals(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED, strobe.state.value.lastRejectionReason)
        assertEquals(false, torchLog.last())

        // Attempting to restart without explicit override stays blocked
        assertFalse(strobe.start(isFrontCamera = false, covertPolicy = covertPolicy))
        assertEquals(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED, strobe.state.value.lastRejectionReason)

        // 3. Explicit user override permits rear strobe
        env.container.setTorchOverrideConfirmed(true)
        val overridePolicy = env.container.covertRuntimeState.value.policy
        assertTrue(overridePolicy.torchAndStrobeAllowed)
        assertTrue(strobe.start(isFrontCamera = false, covertPolicy = overridePolicy))
        assertTrue(strobe.state.value.isActive)

        // 4. Engaging Blackout Veil revokes torch override and kills strobe + torch immediately
        env.container.setBlackoutVeilActive(true)
        val veilPolicy = env.container.covertRuntimeState.value.policy
        assertFalse(veilPolicy.torchAndStrobeAllowed)
        strobe.enforcePolicy(isFrontCamera = false, covertPolicy = veilPolicy)
        assertFalse(strobe.state.value.isActive)
        assertEquals(false, torchLog.last())
    }

    /**
     * E2E-T3-25 (`F15×F19`): Covert Stealth mutes magnetometer Geiger audio (`audioEmitCount == 0`)
     * while preserving tactile haptic pulse (`hapticEmitCount >= 1`) and user audio pref on exit.
     */
    @Test
    fun e2e_t3_25() = runWithE2eEnv(
        testName = "e2e_t3_25",
        registerShadowSensors = true
    ) { env ->
        waitUntilCondition(message = "AppContainer did not sync initial audio/haptic preferences") {
            env.container.covertRuntimeState.value.userAudioEnabled &&
                env.container.covertRuntimeState.value.userHapticEnabled
        }

        env.magnetometer.setSmoothingAlpha(0.95f)
        env.magnetometer.setAnomalyThreshold(85f)
        env.magnetometer.processRawSample(18f, -24f, 32f, timestampNanos = 1_000_000_000L)
        env.magnetometer.calibrateBaseline()

        // 1. Tactical Dark: ferromagnetic spike triggers BOTH audio Geiger click and haptic vibration
        env.alertFeedback.resetCounters()
        env.clock.advanceByMs(2_000L)
        env.magnetometer.processRawSample(18f, -24f, 120f, timestampNanos = 2_000_000_000L)
        assertTrue("Expected Geiger audio in Tactical Dark", env.alertFeedback.audioEmitCount >= 1)
        assertTrue("Expected haptic vibration in Tactical Dark", env.alertFeedback.hapticEmitCount >= 1)

        // 2. Engage Covert Stealth: audio muted (0 emissions), haptic preserved (>= 1 emission)
        env.alertFeedback.resetCounters()
        env.clock.advanceByMs(2_000L)
        env.container.setThemeModeImmediate(ThemeMode.COVERT_STEALTH)
        val covertRuntime = env.container.covertRuntimeState.value
        assertFalse("Covert policy must mute audio", covertRuntime.policy.audioAllowed)
        assertTrue("Covert mode must not destructively erase saved userAudioEnabled preference", covertRuntime.userAudioEnabled)

        env.magnetometer.processRawSample(18f, -24f, 132f, timestampNanos = 3_000_000_000L)
        assertEquals("Covert Stealth must emit ZERO magnetometer Geiger audio tones", 0, env.alertFeedback.audioEmitCount)
        assertTrue("Covert Stealth must preserve silent haptic pulse alerts", env.alertFeedback.hapticEmitCount >= 1)

        // 3. Exit Covert Stealth -> audio permission restores cleanly
        env.container.setThemeModeImmediate(ThemeMode.TACTICAL_DARK)
        assertTrue(env.container.covertRuntimeState.value.policy.audioAllowed)
    }

    /**
     * E2E-T3-26 (`F17×F19`): Covert Stealth downgrades `ACTIVE_CHIRP` ultrasonic sonar to silent
     * `PASSIVE_LISTEN` (`0` TX writes) while still detecting external 19.6 kHz ultrasonic beacons.
     */
    @Test
    fun e2e_t3_26() {
        // Part 1: Real ProximityLightSensorManager + FakeSonarAudioBackend verifies 0 TX writes under covert downgrade
        runTest {
            val app = ApplicationProvider.getApplicationContext<Application>()
            E2eHardwareShadows.grantAllRuntimePermissions(app)

            val beaconFrame = SyntheticUltrasonicPcmBuilder.generateCwUltrasonicBeacon(
                frequencyHz = 19_600.0,
                amplitude = 0.28,
                length = 1_024
            )
            val backend = SyntheticUltrasonicPcmBuilder.FakeSonarAudioBackend(
                framesToDeliver = listOf(beaconFrame, beaconFrame),
                repeatIndefinitely = false
            )
            val sonar = ProximityLightSensorManager(
                context = app,
                clock = FakeMonotonicClock(),
                dispatchers = TestDispatcherProvider(testScheduler),
                audioBackend = backend,
                externalScope = backgroundScope
            )

            val covertPolicy = CovertModePolicy.evaluate(ThemeMode.COVERT_STEALTH, userAudioEnabled = true)
            assertFalse(covertPolicy.activeUltrasonicAllowed)
            val downgradedMode = covertPolicy.effectiveSonarMode(UltrasonicSonarMode.ACTIVE_CHIRP)
            assertEquals(UltrasonicSonarMode.PASSIVE_LISTEN, downgradedMode)

            sonar.setMode(downgradedMode)
            runCurrent()

            assertEquals(1, backend.totalInputsOpened.get())
            assertEquals("Downgraded passive sonar must NEVER open AudioTrack", 0, backend.totalOutputsOpened.get())
            assertEquals("Downgraded passive sonar must execute 0 TX writes", 0, backend.totalOutputWrites.get())
            assertTrue(
                "Passive listen must still detect 19.6 kHz ultrasonic CW beacon",
                sonar.proximityState.value.ultrasonicBandEnergyDb > -20f
            )
            sonar.release()
        }

        // Part 2: AppContainer runtime interlock automatically downgrades live ACTIVE_CHIRP on Covert engage
        runWithE2eEnv(testName = "e2e_t3_26_runtime", useFakeSonarPort = true) { env ->
            env.acousticSonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
            assertEquals(UltrasonicSonarMode.ACTIVE_CHIRP, env.acousticSonar.sonarMode.value)

            env.container.setThemeModeImmediate(ThemeMode.COVERT_STEALTH)
            assertEquals(
                "AppContainer covert interlock must downgrade ACTIVE_CHIRP to PASSIVE_LISTEN immediately",
                UltrasonicSonarMode.PASSIVE_LISTEN,
                env.acousticSonar.sonarMode.value
            )
        }
    }

    /**
     * E2E-T3-27 (`F10×F12`): `IR_THERMAL` (+1.0 EV violet/magenta gain) vs `NIGHT_COVERT` (red-only)
     * filter configs paired with IR analyzer detecting both 850nm & dim 940nm LEDs while rejecting
     * a flat magenta poster.
     */
    @Test
    fun e2e_t3_27() {
        val irCfg = OpticalFilterConfigs.forMode(ScannerFilterMode.IR_THERMAL)
        assertFalse(irCfg.isIdentityMatrix)
        assertEquals(1.0f, irCfg.exposureCompensationEvDelta, 0.01f)
        assertFalse(irCfg.preservesOnlyRedChannel)
        assertEquals(2, OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, -12, 12, 0.5f))

        // IR_THERMAL amplifies violet/magenta (R & B up, G suppressed)
        val (irR, irG, irB) = OpticalFilterConfigs.applyColorMatrixRgb(irCfg.colorMatrixValues, 190, 120, 185)
        assertTrue("IR_THERMAL must amplify red ($irR > 190)", irR > 190)
        assertTrue("IR_THERMAL must amplify blue ($irB > 185)", irB > 185)
        assertTrue("IR_THERMAL must suppress mid-green ($irG < 120)", irG < 120)

        // NIGHT_COVERT strictly zeroes green and blue channels across bright white/cyan/green/blue samples
        val covertCfg = OpticalFilterConfigs.forMode(ScannerFilterMode.NIGHT_COVERT)
        assertFalse(covertCfg.isIdentityMatrix)
        assertTrue(covertCfg.preservesOnlyRedChannel)
        assertEquals(-0.5f, covertCfg.exposureCompensationEvDelta, 0.01f)
        listOf(
            Triple(255, 255, 255),
            Triple(0, 229, 255),
            Triple(16, 185, 129),
            Triple(50, 120, 255)
        ).forEach { (r, g, b) ->
            val (cr, cg, cb) = OpticalFilterConfigs.applyColorMatrixRgb(covertCfg.colorMatrixValues, r, g, b)
            assertEquals("NIGHT_COVERT must produce zero green glare", 0, cg)
            assertEquals("NIGHT_COVERT must produce zero blue glare", 0, cb)
            assertTrue("NIGHT_COVERT must preserve red luminance on bright inputs", cr > 0)
        }

        // Pair with RealTimeVisionAnalyzer on dark frame containing 850nm LED + dim 940nm LED + flat magenta poster
        val darkScene = SyntheticOpticalFrameBuilder.blankFrame(baseY = 18)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(darkScene, 260, 220)
        SyntheticOpticalFrameBuilder.addDim940nmIrLed(darkScene, 1000, 520, luma = 108)
        SyntheticOpticalFrameBuilder.addFlatMagentaPoster(darkScene, xRange = 450..680, yRange = 200..420)

        val detections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = darkScene,
            irSensitivity = 0.70f,
            glintThreshold = 0.50f,
            isReflectionMode = false
        )
        assertEquals("Expected both 850nm and dim 940nm IR LEDs with 0 flat magenta poster false positives", 2, detections.size)
        assertTrue(detections.all { it.signatureKind == "IR_SIGNAL" })
        assertTrue(
            "Expected 850nm lock near (0.203, 0.306)",
            detections.any { abs(it.normalizedX - (260f / 1280f)) < 0.03f && abs(it.normalizedY - (220f / 720f)) < 0.03f }
        )
        assertTrue(
            "Expected dim 940nm lock near (0.781, 0.722)",
            detections.any { abs(it.normalizedX - (1000f / 1280f)) < 0.03f && abs(it.normalizedY - (520f / 720f)) < 0.03f }
        )
    }

    /**
     * E2E-T3-28 (`F10/F15/F16×F4`): Optical, magnetic, and wireless findings persist to Room with
     * exact nullable telemetry (zero cross-modality fabrication).
     */
    @Test
    fun e2e_t3_28() = runWithE2eEnv(
        testName = "e2e_t3_28",
        registerShadowSensors = true
    ) { env ->
        val owner = SessionState.LOCAL_GUEST_OWNER_ID

        // 1. Optical F10 finding
        val irFrame = SyntheticOpticalFrameBuilder.blankFrame(baseY = 20)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(irFrame, 640, 360)
        val irSpot = RealTimeVisionAnalyzer.analyzeOpticalFrame(irFrame, irSensitivity = 0.70f, glintThreshold = 0.50f).single()
        env.scanLogStore.createLog(
            owner,
            ScanLog.create(
                id = "t3_28_opt",
                userId = owner,
                title = irSpot.label,
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Bedroom",
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null
            )
        ).getOrThrow()

        // 2. Magnetic F15 finding (360° hard-iron calibration sweep + real stationary dipole approach)
        val rotationFrames = SyntheticMagneticTrajectoryBuilder.buildFull360RotationWith35UtBias()
        val dipoleFrames = SyntheticMagneticTrajectoryBuilder.buildStationaryDipoleApproach(dipolePeakDeltaUt = 52f)
        env.magnetometer.setAnomalyThreshold(85f)
        for (f in rotationFrames) {
            env.magnetometer.engine.updateRotationVector(f.qx, f.qy, f.qz, f.qw, timestampNanos = f.timestampNs)
            val rotState = env.magnetometer.processRawSample(
                f.rawX, f.rawY, f.rawZ, f.uncalibratedBiasUt, timestampNanos = f.timestampNs
            )
            assertFalse("360° rotation with 35 µT chassis bias must not trigger false alarm", rotState.isAnomalyDetected)
        }
        for (f in dipoleFrames) {
            env.magnetometer.engine.updateRotationVector(f.qx, f.qy, f.qz, f.qw, timestampNanos = f.timestampNs)
            env.magnetometer.processRawSample(f.rawX, f.rawY, f.rawZ, f.uncalibratedBiasUt, timestampNanos = f.timestampNs)
        }
        val magTelemetry = env.magnetometer.telemetry.value
        assertTrue("Expected magnetic anomaly from dipole approach (mag=${magTelemetry.magnitudeUt})", magTelemetry.isAnomalyDetected)
        env.scanLogStore.createLog(
            owner,
            ScanLog.create(
                id = "t3_28_mag",
                userId = owner,
                title = magTelemetry.signatureClass.label,
                detectionType = DetectionType.MAGNETIC_EMF,
                threatLevel = magTelemetry.threatLevel,
                roomLocation = "Bedroom",
                peakMagnitudeUt = magTelemetry.peakMagnitudeUt.toDouble(),
                signalStrengthDbm = null,
                macOrBssid = null
            )
        ).getOrThrow()

        // 3. Wireless F16 finding (from real Hikvision Wi-Fi scan mapping)
        val rfItem = WirelessSpectrumScanner.mapWifiScanResult(SyntheticWirelessScanBuilder.hikvisionWifiScan(-46))!!
        env.scanLogStore.createLog(
            owner,
            ScanLog.create(
                id = "t3_28_rf",
                userId = owner,
                title = "${rfItem.protocol}: ${rfItem.nameOrSsid}",
                detectionType = DetectionType.RF_WIRELESS,
                threatLevel = ThreatLevel.fromCode(rfItem.threatLevel),
                roomLocation = "Bedroom",
                peakMagnitudeUt = null,
                signalStrengthDbm = rfItem.rssiDbm,
                macOrBssid = rfItem.bssidOrMac
            )
        ).getOrThrow()

        // Inspect BOTH raw Room entities and domain ScanLogs to guarantee zero cross-modality fabrication
        val rawEntities = env.database.scanLogDao().getVisibleLogsOnce(owner).associateBy { it.id }
        val optRow = rawEntities.getValue("t3_28_opt")
        assertNull("Optical Room row must have null peakMagnitudeUt", optRow.peakMagnitudeUt)
        assertNull("Optical Room row must have null signalStrengthDbm", optRow.signalStrengthDbm)
        assertNull("Optical Room row must have null macOrBssid", optRow.macOrBssid)

        val magRow = rawEntities.getValue("t3_28_mag")
        assertNotNull("Magnetic Room row must store measured peakMagnitudeUt", magRow.peakMagnitudeUt)
        assertTrue(magRow.peakMagnitudeUt!! > 85.0)
        assertNull("Magnetic Room row must have null signalStrengthDbm", magRow.signalStrengthDbm)
        assertNull("Magnetic Room row must have null macOrBssid", magRow.macOrBssid)

        val rfRow = rawEntities.getValue("t3_28_rf")
        assertNull("Wireless Room row must have null peakMagnitudeUt", rfRow.peakMagnitudeUt)
        assertEquals(-46, rfRow.signalStrengthDbm)
        assertEquals("C0:56:E3:AA:BB:CC", rfRow.macOrBssid)

        val domainById = env.scanLogStore.observeLogs(owner).first().associateBy { it.id }
        assertNull(domainById.getValue("t3_28_opt").resolvedSignalStrengthDbm)
        assertNull(domainById.getValue("t3_28_mag").resolvedSignalStrengthDbm)
        assertNull(domainById.getValue("t3_28_rf").resolvedPeakMagnitudeUt)
        assertEquals(-46, domainById.getValue("t3_28_rf").resolvedSignalStrengthDbm)
    }
}
