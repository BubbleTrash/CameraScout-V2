package com.example.e2e.tier4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.example.MainActivity
import com.example.data.ai.OnDeviceVisionFallback
import com.example.data.ai.VisionTelemetryContext
import com.example.data.auth.SessionState
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ProximityAnomalySignature
import com.example.data.model.SensorSnapshot
import com.example.data.model.UltrasonicSonarMode
import com.example.data.sensors.MagneticAnomalyEngine
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.ui.UiTestTags
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.DeviceSignatureMatcher
import com.example.util.ProximityFluctuationEngine
import com.example.util.RealTimeVisionAnalyzer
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

/**
 * **E2E-T4-08 (Scenario H):** High-Rotation Phone Handling Zero-False-Alarm Verification.
 *
 * Exercises F10, F14, F15, F16, F17 end-to-end in a clean room with zero hidden devices:
 * `maxZoomRatio = 2.8f` zoom presets crash-free -> `40×40` white ceiling lamp & flat magenta poster
 * yield `0` optical false alarms -> full `360°` yaw/pitch/roll + `35 µT` hard-iron bias yields
 * `0 / 600` magnetic false alarms -> brisk `4 Hz` wrist shake yields `0` false alarms & `0`
 * `SWITCHING_POWER_SUPPLY` -> `500 -> 80 lux` shadow + 3 binary proximity wall touches in `STANDBY`
 * yield `0` alarms & `0` `ULTRASONIC_DISTANCE_JITTER` -> benign `"Home_5G"` & `"BLE_Speaker"` yield
 * `0` `rfStopwords` / signature catalog false matches.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioHHighRotationZeroFalseAlarmTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        registerShadowSensors = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioH_highRotationPhoneHandlingZeroFalseAlarmVerification() {
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()

        // 1. Hardware zoom presets crash-free on maxZoomRatio = 2.8f (inside legacy [2.6f, 3.0f) crash range)
        val presets28 = DetectionWindowRetentionEngine.buildHardwareZoomPresets(2.8f)
        assertEquals(listOf(1.0f to "1x", 2.0f to "2x", 2.8f to "2.8x"), presets28)
        for (edgeZoom in listOf(2.6f, 2.75f, 2.99f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val edgePresets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(edgeZoom)
            assertTrue("Presets for maxZoom=$edgeZoom must be non-empty", edgePresets.isNotEmpty())
            assertTrue(
                "Presets for maxZoom=$edgeZoom must be strictly ascending",
                edgePresets.zipWithNext().all { (a, b) -> b.first > a.first }
            )
        }

        // 2. Optical sweep of clean room containing 40x40 white ceiling lamp & large flat magenta poster -> 0 false alarms
        val cleanClutterFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 1280, height = 720, baseY = 92)
        SyntheticOpticalFrameBuilder.addWhiteCeilingLamp(cleanClutterFrame, centerX = 300, centerY = 210, halfSize = 20)
        SyntheticOpticalFrameBuilder.addFlatMagentaPoster(cleanClutterFrame, xRange = 540..920, yRange = 160..520)

        val irModeDetections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = cleanClutterFrame,
            irSensitivity = 0.70f,
            glintThreshold = 0.70f,
            isReflectionMode = false
        )
        assertTrue("Ceiling lamp + flat magenta poster must yield 0 IR/glint false alarms, got $irModeDetections", irModeDetections.isEmpty())

        val glintModeDetections = RealTimeVisionAnalyzer.analyzeOpticalFrame(
            frame = cleanClutterFrame,
            irSensitivity = 0.70f,
            glintThreshold = 0.70f,
            isReflectionMode = true
        )
        assertTrue("Ceiling lamp + flat magenta poster must yield 0 reflection-mode false alarms, got $glintModeDetections", glintModeDetections.isEmpty())

        // 3. Full 360 deg yaw/pitch/roll rotation with 35 uT hard-iron chassis bias -> 0 / 600 false alarms
        val rotationEngine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = e2eRule.clock)
        rotationEngine.setAnomalyThreshold(85f)
        val full360Frames = SyntheticMagneticTrajectoryBuilder.buildFull360RotationWith35UtBias()
        assertEquals(600, full360Frames.size)
        var rotationFalseAlarms = 0
        for (frame in full360Frames) {
            rotationEngine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, frame.timestampNs)
            val eval = rotationEngine.processRawSample(
                rawX = frame.rawX,
                rawY = frame.rawY,
                rawZ = frame.rawZ,
                uncalibratedBiasUt = frame.uncalibratedBiasUt,
                timestampNanos = frame.timestampNs
            )
            if (eval.telemetry.isAnomalyDetected) rotationFalseAlarms++
            e2eRule.clock.advanceByMs(20L)
        }
        assertEquals("Full 360° yaw/pitch/roll + 35 µT hard-iron bias MUST produce 0/600 false alarms", 0, rotationFalseAlarms)

        // 4. Brisk 4 Hz handheld wrist shake -> 0 false alarms & 0 SWITCHING_POWER_SUPPLY misclassifications
        val shakeEngine = MagneticAnomalyEngine(hasHardwareMagnetometer = true, clock = e2eRule.clock)
        shakeEngine.setAnomalyThreshold(85f)
        val earth = floatArrayOf(14f, 24f, -39f)
        val q0 = SyntheticMagneticTrajectoryBuilder.eulerToQuaternion(0.0, 0.0, 0.0)
        shakeEngine.updateRotationVector(q0[0], q0[1], q0[2], q0[3], timestampNanos = 980_000_000L)
        shakeEngine.processRawSample(earth[0], earth[1], earth[2], timestampNanos = 980_000_000L)

        val shakeFrames = SyntheticMagneticTrajectoryBuilder.buildWristShake4Hz(earthWorld = earth, samples = 150)
        var shakeFalseAlarms = 0
        var switchingFalseAlarms = 0
        shakeFrames.forEachIndexed { idx, frame ->
            shakeEngine.updateRotationVector(frame.qx, frame.qy, frame.qz, frame.qw, frame.timestampNs)
            val eval = shakeEngine.processRawSample(
                rawX = frame.rawX,
                rawY = frame.rawY,
                rawZ = frame.rawZ,
                uncalibratedBiasUt = 35f,
                timestampNanos = frame.timestampNs
            )
            if (eval.telemetry.isAnomalyDetected) shakeFalseAlarms++
            if (eval.telemetry.signatureClass == ElectronicSignatureType.SWITCHING_POWER_SUPPLY) {
                switchingFalseAlarms++
            }
            if (idx >= 3) {
                assertEquals(
                    "Stationary AC hum RMS must gate to 0 during 4 Hz wrist shake",
                    0f,
                    eval.telemetry.stationaryHumRmsUt,
                    0.001f
                )
            }
            e2eRule.clock.advanceByMs(20L)
        }
        assertEquals("4 Hz wrist shake must produce 0 magnetic false alarms", 0, shakeFalseAlarms)
        assertEquals("4 Hz wrist shake must produce 0 SWITCHING_POWER_SUPPLY misclassifications", 0, switchingFalseAlarms)

        // 5. Walk 500 -> 80 lux room shadow + 3 binary proximity wall touches in STANDBY -> 0 alarms & 0 ULTRASONIC_DISTANCE_JITTER
        val proxEngine = ProximityFluctuationEngine(
            hasProximitySensor = true,
            hasLightSensor = true,
            proximityMaxRangeCm = 5.0f
        )
        var tMs = 1_000L
        // Monotonic walk from 500 lux to 80 lux + steady settle in shadow
        for (step in 0..20) {
            val lux = 500f - (420f * (step / 20f))
            val res = proxEngine.onLightSample(lux = lux, nowMs = tMs)
            assertFalse("Monotonic 500->80 lux shadow must NOT false-alarm (step=$step, score=${res.state.fluctuationScore})", res.state.isAnomalyDetected)
            assertTrue(res.state.signature != ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER)
            tMs += 200L
        }
        repeat(8) {
            val res = proxEngine.onLightSample(lux = 80f, nowMs = tMs)
            assertFalse("Steady 80 lux shadow must NOT false-alarm", res.state.isAnomalyDetected)
            tMs += 200L
        }
        // 3 binary proximity wall touches (0 cm / 5 cm) while ultrasonic sonar is in STANDBY
        assertEquals(UltrasonicSonarMode.STANDBY, proxEngine.currentState().sonarMode)
        for (touch in 0 until 3) {
            val nearRes = proxEngine.onProximitySample(distanceCm = 0.0f, nowMs = tMs)
            assertFalse("Binary near wall touch #$touch in STANDBY must not false-alarm (score=${nearRes.state.fluctuationScore})", nearRes.state.isAnomalyDetected)
            assertTrue("STANDBY binary touch must NEVER emit ULTRASONIC_DISTANCE_JITTER", nearRes.state.signature != ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER)
            tMs += 450L

            val farRes = proxEngine.onProximitySample(distanceCm = 5.0f, nowMs = tMs)
            assertFalse("Binary far release #$touch in STANDBY must not false-alarm", farRes.state.isAnomalyDetected)
            assertTrue("STANDBY binary release must NEVER emit ULTRASONIC_DISTANCE_JITTER", farRes.state.signature != ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER)
            tMs += 450L
        }

        // 6. Benign "Home_5G" Wi-Fi & "BLE_Speaker" -> 0 rfStopwords / catalog false matches
        val activeCatalog = runBlocking {
            e2eRule.deviceSignatureStore.observeActive(SessionState.LOCAL_GUEST_OWNER_ID).first { it.isNotEmpty() }
        }
        val homeWifiItem = WirelessSpectrumScanner.mapWifiScanResult(
            SyntheticWirelessScanBuilder.benignHome5gWifiScan(rssiDbm = -54)
        )!!
        val bleSpeakerItem = SyntheticWirelessScanBuilder.benignBleSpeakerItem(rssiDbm = -62)
        val benignRf = listOf(homeWifiItem, bleSpeakerItem)

        val bareContour = AiRecognizedDevice(
            objectName = "Wall Switch Contour",
            concealmentHost = "Living Room Wall",
            threatLevel = "LOW",
            confidence = 60,
            explanation = "Benign geometric wall switch",
            mitigationStep = "None",
            boxCenterX = 0.5f,
            boxCenterY = 0.5f,
            shapeProfile = "Compact Rect Contour",
            hasDarkApertureCore = false
        )
        val benignSensorSnap = SensorSnapshot(
            magnitudeUt = 46f,
            baselineUt = 46f,
            deltaUt = 0f,
            acRippleRmsUt = 0.1f,
            signatureType = ElectronicSignatureType.AMBIENT_BASELINE
        )
        val catalogMatch = DeviceSignatureMatcher.matchTrackedObject(
            tracked = bareContour,
            nearbySpot = null,
            sensorSnapshot = benignSensorSnap,
            wirelessSignals = benignRf,
            activeSignatures = activeCatalog
        )
        assertNull(
            "Benign 'Home_5G' and 'BLE_Speaker' MUST yield 0 rfStopwords signature matches (got ${catalogMatch?.signature?.name})",
            catalogMatch
        )

        val fallback = OnDeviceVisionFallback().analyze(
            roomLocation = "Clean Living Room",
            telemetryContext = VisionTelemetryContext(
                filterModeName = "OMNI_ELECTRONICS",
                opticalHotspots = emptyList(),
                currentMagneticUt = 46f,
                magneticDeltaUt = 0f,
                acRippleRmsUt = 0.1f,
                wirelessSignals = benignRf
            ),
            activeSignatures = activeCatalog,
            nowUptimeMs = e2eRule.clock.uptimeMs()
        )
        assertTrue("Clean room with benign Wi-Fi/BLE must yield 0 offline fallback detections", fallback.devices.isEmpty())
    }
}
