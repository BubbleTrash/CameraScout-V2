package com.example.e2e.tier4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.MainActivity
import com.example.data.ai.OnDeviceVisionFallback
import com.example.data.ai.VisionTelemetryContext
import com.example.data.auth.SessionState
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScannerFilterMode
import com.example.data.model.ThreatLevel
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.ui.UiTestTags
import com.example.util.OpticalFilterConfigs
import com.example.util.OpticalHotspotTracker
import com.example.util.RealTimeVisionAnalyzer
import com.example.util.StrobeFrameOutcome
import com.example.util.StrobeSessionController
import com.example.util.TorchCommandController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.hypot

/**
 * **E2E-T4-05 (Scenario E):** Airbnb Hidden IR & Strobe Glint Inspection (Offline-First).
 *
 * Exercises F2, F4, F10, F11, F12, F13, F14, F18 end-to-end: dark `1280×720` YUV -> `IR_THERMAL`
 * non-identity chroma `ColorMatrix` & positive EV -> detect clipped `Y=255` 850 nm LED via
 * unsaturated 2–4 px magenta halo + dim `Y=108` 940 nm LED while rejecting `40×40` white ceiling
 * lamp -> `LENS_REFLECTION` negative EV + Rear Strobe under HAL 2-frame lag & `±2 px` jitter ->
 * `160×120` max-pool locks `2×2` pinpoint, persists `>= 1200 ms`, triggers alert -> zoom `1x -> 4x`
 * zero `1.6f * zoomRatio` fake range -> `OnDeviceVisionFallback` corroborates offline -> Room log
 * saved with `signalStrengthDbm == null`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioEAirbnbIrStrobeOfflineTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        cloudAvailable = false
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioE_airbnbHiddenIrAndStrobeGlintOfflineInspection() {
        val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID
        assertEquals(SessionState.LocalGuest, e2eRule.authRepo.sessionState.value)
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()

        // 1. Select IR_THERMAL in UI & verify authentic non-identity ColorMatrix + positive EV delta
        composeRule.onNodeWithTag(UiTestTags.scannerMode(ScannerFilterMode.IR_THERMAL.name))
            .performScrollTo()
            .performClick()
        val irConfig = OpticalFilterConfigs.forMode(ScannerFilterMode.IR_THERMAL)
        assertFalse("IR_THERMAL must use a non-identity chroma ColorMatrix", irConfig.isIdentityMatrix)
        assertTrue("IR_THERMAL must target positive exposure compensation (+EV)", irConfig.exposureCompensationEvDelta > 0f)
        assertTrue(
            "Camera2 exposure index for IR_THERMAL must be strictly positive",
            OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.IR_THERMAL, -12, 12, 0.5f) > 0
        )

        // 2. Dark 1280x720 YUV scene: clipped Y=255 850nm LED (magenta halo) + dim Y=108 940nm LED + 40x40 ceiling lamp
        val irFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 18)
        SyntheticOpticalFrameBuilder.addClipped850nmIrLed(irFrame, centerX = 320, centerY = 240)
        SyntheticOpticalFrameBuilder.addDim940nmIrLed(irFrame, centerX = 880, centerY = 460, luma = 108)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(irFrame, centerX = 640, centerY = 180, halfSize = 20)

        val irDetections1x = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = irFrame,
            irSensitivity = 0.65f,
            glintThreshold = 0.30f,
            isReflectionMode = false,
            cameraZoomRatio = 1.0f
        )
        val irSignals = irDetections1x.filter { it.signatureKind == "IR_SIGNAL" }
        assertTrue(
            "Expected clipped 850nm LED near (0.25, 0.333) to be detected via unsaturated magenta halo; got $irSignals",
            irSignals.any { hypot(it.normalizedX - 0.25f, it.normalizedY - (240f / 720f)) < 0.04f }
        )
        assertTrue(
            "Expected dim Y=108 940nm LED near (0.6875, 0.639) to be detected in dark room; got $irSignals",
            irSignals.any { hypot(it.normalizedX - (880f / 1280f), it.normalizedY - (460f / 720f)) < 0.04f }
        )
        assertTrue(
            "40x40 white ceiling lamp at (0.50, 0.25) MUST be rejected with 0 false positives; got $irDetections1x",
            irDetections1x.none { hypot(it.normalizedX - 0.50f, it.normalizedY - 0.25f) < 0.08f }
        )

        // 3. Zoom 1x -> 4x: verify zero fabricated 1.6f * zoomRatio range
        composeRule.onNodeWithTag(UiTestTags.scannerZoom("4x"))
            .performScrollTo()
            .performClick()
        val irDetections4x = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = irFrame,
            irSensitivity = 0.65f,
            glintThreshold = 0.30f,
            isReflectionMode = false,
            cameraZoomRatio = 4.0f
        )
        assertTrue(irDetections4x.isNotEmpty())
        (irDetections1x + irDetections4x).forEach { pt ->
            assertEquals(
                "Monocular range must be honest 0f (never fabricated 1.6f * zoomRatio)",
                0f,
                pt.estimatedRangeMeters,
                0.0001f
            )
        }

        // 4. Switch to LENS_REFLECTION (negative EV) + Rear Strobe under HAL 2-frame lag & +-2 px hand jitter
        composeRule.onNodeWithTag(UiTestTags.scannerMode(ScannerFilterMode.LENS_REFLECTION.name))
            .performScrollTo()
            .performClick()
        val glintConfig = OpticalFilterConfigs.forMode(ScannerFilterMode.LENS_REFLECTION)
        assertFalse("LENS_REFLECTION must use non-identity ColorMatrix", glintConfig.isIdentityMatrix)
        assertTrue("LENS_REFLECTION must apply negative exposure compensation (EV < 0)", glintConfig.exposureCompensationEvDelta < 0f)
        assertTrue(
            "Camera2 exposure index for LENS_REFLECTION must be strictly negative",
            OpticalFilterConfigs.computeTargetExposureIndex(ScannerFilterMode.LENS_REFLECTION, -12, 12, 0.5f) < 0
        )

        val torchCommands = mutableListOf<Boolean>()
        val strobeController = StrobeSessionController(
            torchController = TorchCommandController { enabled ->
                torchCommands.add(enabled)
                true
            },
            clock = e2eRule.clock,
            settleFramesToDiscard = 2
        )

        val strobeGlintPoints = runBlocking {
            assertTrue("Rear strobe must arm cleanly", strobeController.start(isFrontCamera = false))

            // 2 HAL-lag OFF settle frames discarded
            repeat(2) {
                e2eRule.clock.advanceByMs(33L)
                val lagged = SyntheticOpticalFrameBuilder.blankFrame(baseY = 26, timestampNs = e2eRule.clock.nanoTime())
                assertEquals(StrobeFrameOutcome.Discarded, strobeController.onFrame(lagged, sensitivity = 0.65f))
            }

            // Settled OFF baseline frame (dark room, -2 px hand jitter, no retro-glint)
            e2eRule.clock.advanceByMs(33L)
            val settledOff = SyntheticOpticalFrameBuilder.blankFrame(baseY = 22, torchActive = false, timestampNs = e2eRule.clock.nanoTime())
            assertEquals(StrobeFrameOutcome.BaselineCaptured, strobeController.onFrame(settledOff, sensitivity = 0.65f))
            assertTrue("Strobe controller must command rear torch ON after OFF baseline", strobeController.state.value.torchCommandedOn)

            // 2 HAL-lag ON settle frames discarded (torch ramping up)
            repeat(2) {
                e2eRule.clock.advanceByMs(33L)
                val ramping = SyntheticOpticalFrameBuilder.blankFrame(baseY = 24, timestampNs = e2eRule.clock.nanoTime())
                assertEquals(StrobeFrameOutcome.Discarded, strobeController.onFrame(ramping, sensitivity = 0.65f))
            }

            // Settled ON frame with +8 global room bounce + 2x2 retro-reflective pinhole lens glint shifted by +2 px
            e2eRule.clock.advanceByMs(33L)
            val settledOn = SyntheticOpticalFrameBuilder.blankFrame(baseY = 30, torchActive = true, timestampNs = e2eRule.clock.nanoTime())
            SyntheticOpticalFrameBuilder.addPinpointLensGlint(settledOn, x = 514, y = 361, luma = 252)

            val outcome = strobeController.onFrame(settledOn, sensitivity = 0.65f)
            assertTrue("Expected PairEvaluated outcome, got $outcome", outcome is StrobeFrameOutcome.PairEvaluated)
            strobeController.stop()
            (outcome as StrobeFrameOutcome.PairEvaluated).points
        }

        assertTrue("160x120 max-pool differential strobe must lock 2x2 pinpoint lens glint", strobeGlintPoints.isNotEmpty())
        val lockedGlint = strobeGlintPoints.first()
        assertEquals("CAMERA_GLINT", lockedGlint.signatureKind)
        assertTrue(lockedGlint.isSpecularGlint)
        assertEquals(0f, lockedGlint.estimatedRangeMeters, 0.0001f)
        assertTrue(
            "Strobe lock coordinates must track (514/1280=0.40, 361/720=0.50); got (${lockedGlint.normalizedX}, ${lockedGlint.normalizedY})",
            hypot(lockedGlint.normalizedX - (514f / 1280f), lockedGlint.normalizedY - (361f / 720f)) < 0.05f
        )

        // 5. Verify OpticalHotspotTracker strobe persistence >= 1200 ms and alert trigger
        val tracker = OpticalHotspotTracker()
        val tLock = e2eRule.clock.uptimeMs()
        val lockResult = tracker.processFrame(
            points = strobeGlintPoints,
            sensitivity = 0.65f,
            nowUptimeMs = tLock,
            isStrobeMode = true
        )
        assertTrue("Strobe lock must confirm immediately on settled differential pair", lockResult.confirmedPoints.isNotEmpty())
        assertTrue("Strobe lock must trigger calibrated alert", lockResult.shouldTriggerAlert)

        // Hold across 1200 ms inter-pulse gap without dropping the strobe reticle
        val holdResult = tracker.processFrame(
            points = emptyList(),
            sensitivity = 0.65f,
            nowUptimeMs = tLock + 1_200L,
            isStrobeMode = true
        )
        assertTrue("Confirmed strobe lock must persist >= 1200 ms between pulse pairs", holdResult.confirmedPoints.isNotEmpty())

        // 6. OnDeviceVisionFallback corroborates offline against active Room catalog
        val activeCatalog = runBlocking {
            e2eRule.deviceSignatureStore.observeActive(guestOwner).first { it.isNotEmpty() }
        }
        val fallbackResult = OnDeviceVisionFallback().analyze(
            roomLocation = "Airbnb Master Bedroom",
            telemetryContext = VisionTelemetryContext(
                filterModeName = ScannerFilterMode.LENS_REFLECTION.name,
                opticalHotspots = irSignals + strobeGlintPoints,
                currentMagneticUt = 45.0f,
                magneticDeltaUt = 1.5f,
                acRippleRmsUt = 0.1f,
                cameraZoomRatio = 4.0f
            ),
            activeSignatures = activeCatalog,
            nowUptimeMs = e2eRule.clock.uptimeMs()
        )
        assertTrue("Fallback result must flag fromOfflineFallback == true", fallbackResult.fromOfflineFallback)
        assertTrue("Offline fallback must corroborate optical IR + strobe locks", fallbackResult.devices.isNotEmpty())
        fallbackResult.devices.forEach { dev ->
            assertEquals("Offline corroborated device must never fabricate range", 0f, dev.estimatedRangeMeters, 0.0001f)
        }

        // 7. Save corroborated offline Room log and verify signalStrengthDbm == null
        val topCorroborated = fallbackResult.devices.first()
        val savedLog = runBlocking {
            e2eRule.scanLogStore.createLog(
                ownerUserId = guestOwner,
                log = ScanLog.create(
                    userId = guestOwner,
                    title = topCorroborated.objectName,
                    detectionType = DetectionType.LENS_GLINT,
                    threatLevel = ThreatLevel.fromCode(topCorroborated.threatLevel),
                    roomLocation = "Airbnb Master Bedroom",
                    sensorSummary = "850nm/940nm IR + 160x120 Strobe Retro-Glint Lock",
                    aiAnalysis = topCorroborated.explanation,
                    confidenceScore = topCorroborated.confidence,
                    peakMagnitudeUt = null,
                    signalStrengthDbm = null,
                    macOrBssid = null,
                    notes = "Corroborated fully offline",
                    createdAtEpochMs = e2eRule.clock.wallTimeMs()
                )
            ).getOrThrow()
        }
        // Also exercise UI Scanner Log button to ensure UI-saved optical logs keep signalStrengthDbm == null
        composeRule.onNodeWithTag(UiTestTags.SCANNER_SAVE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner).size >= 2 }
        }
        val persisted = runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner) }
        assertTrue(persisted.any { it.id == savedLog.id })
        persisted.forEach { log ->
            assertNull("Optical/IR Room log must keep measuredSignalStrengthDbm == null", log.measuredSignalStrengthDbm)
            assertNull("Optical/IR Room log must keep resolvedSignalStrengthDbm == null", log.resolvedSignalStrengthDbm)
        }
    }
}
