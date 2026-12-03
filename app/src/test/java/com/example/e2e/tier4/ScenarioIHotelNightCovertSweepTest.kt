package com.example.e2e.tier4

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.example.MainActivity
import com.example.data.auth.SessionState
import com.example.data.model.UltrasonicSonarMode
import com.example.data.preferences.ThemeMode
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.WcagContrastOracle
import com.example.ui.UiTestTags
import com.example.ui.theme.CovertPitchBlack
import com.example.ui.theme.CovertStealthSemanticColors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * **E2E-T4-09 (Scenario I):** Hotel Room Night Covert Sweep (Interlock + Dimming + Blackout Veil).
 *
 * Exercises F2, F4, F8, F11, F15, F17, F18, F19, F20 end-to-end: cold launch offline
 * (`hasCompletedOnboarding = false`, `brightness = 0.75f`, `audioGeiger = true`) -> finish 3-step
 * `FieldGuideSheet` -> arm rear torch & active sonar -> engage `COVERT_STEALTH` -> verify atomic
 * 4-way kill (brightness `<= 0.15f`, torch OFF, sonar dropped to `PASSIVE_LISTEN`, OLED `#000000`
 * crimson-only) -> torch blocked without confirm -> `covert_blackout_veil` blocks single-tap ->
 * 180° rotation yields `0` false alarms -> `+115 µT` magnetic spike fires silent haptic (`>= 1`)
 * with `audioEmitCount == 0` -> double-tap wake -> log finding -> exit Covert restores `0.75f`
 * brightness and preserves saved `audioGeiger = true` preference.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScenarioIHotelNightCovertSweepTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = false,
        cloudAvailable = false,
        useFakeSonarPort = true,
        registerShadowSensors = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioI_hotelRoomNightCovertSweepInterlockDimmingAndBlackoutVeil() {
        val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID

        // 1. Cold launch offline with hasCompletedOnboarding = false, brightness = 0.75f, audioGeiger = true
        assertEquals(SessionState.LocalGuest, e2eRule.authRepo.sessionState.value)
        val initialPrefs = runBlocking { e2eRule.preferencesRepository.preferencesFlow.first() }
        assertFalse(initialPrefs.hasCompletedOnboarding)
        assertTrue("Precondition: audioGeiger preference starts enabled", initialPrefs.audioGeigerEnabled)
        E2eHardwareShadows.setWindowBrightness(composeRule.activityRule.scenario, 0.75f)

        // Finish all 3 steps of FieldGuideSheet
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 2 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 3 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_DONE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isEmpty()
        }

        // 2. Arm rear torch & active ultrasonic chirp sonar before engaging Covert Mode
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TORCH_TOGGLE).performClick()
        val fakeSonar = e2eRule.fakeSonar!!
        fakeSonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
        assertEquals(UltrasonicSonarMode.ACTIVE_CHIRP, fakeSonar.sonarMode.value)

        // Ensure pre-covert brightness is 0.75f right before covert toggle
        E2eHardwareShadows.setWindowBrightness(composeRule.activityRule.scenario, 0.75f)

        // 3. Engage Covert Stealth via TOP_BAR_COVERT_TOGGLE -> verify atomic 4-way kill
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.container.covertRuntimeState.value.themeMode == ThemeMode.COVERT_STEALTH &&
                composeRule.onAllNodesWithTag(UiTestTags.SCANNER_COVERT_VEIL_BTN).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // Kill 1: Window brightness dimmed <= 0.15f
        val covertBrightness = E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario)
        assertTrue(
            "Covert Stealth must dim window screenBrightness to <= 0.15f (was $covertBrightness)",
            covertBrightness in 0.01f..0.15f
        )

        // Kill 2: Torch/Strobe emission interlock forced OFF & requires explicit confirmation
        assertFalse(
            "Covert policy must block torch & strobe emissions by default",
            e2eRule.container.covertRuntimeState.value.policy.torchAndStrobeAllowed
        )
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TORCH_TOGGLE).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty()
        }

        // Kill 3: Active ultrasonic chirp automatically dropped to silent PASSIVE_LISTEN
        assertEquals(
            "Covert interlock must atomically drop active sonar to PASSIVE_LISTEN",
            UltrasonicSonarMode.PASSIVE_LISTEN,
            fakeSonar.sonarMode.value
        )

        // Kill 4: OLED #000000 crimson-only palette & rendered bitmap zero non-crimson glare audit
        assertEquals(Color(0xFF000000), CovertPitchBlack)
        listOf(
            "safe" to CovertStealthSemanticColors.safe,
            "caution" to CovertStealthSemanticColors.caution,
            "high" to CovertStealthSemanticColors.high,
            "critical" to CovertStealthSemanticColors.critical,
            "modalityIr" to CovertStealthSemanticColors.modalityIr,
            "modalityGlint" to CovertStealthSemanticColors.modalityGlint,
            "modalityMagnetic" to CovertStealthSemanticColors.modalityMagnetic,
            "modalitySonar" to CovertStealthSemanticColors.modalitySonar,
            "hudForeground" to CovertStealthSemanticColors.hudForeground
        ).forEach { (label, color) ->
            WcagContrastOracle.assertCrimsonDominantNoGlare(label, color)
        }
        composeRule.waitForIdle()
        WcagContrastOracle.assertRenderedBitmapZeroNonCrimsonGlare(
            E2eHardwareShadows.captureDecorViewImageBitmap(composeRule.activityRule.scenario)
        )

        // 4. Engage Covert Blackout Veil -> single tap blocked (stays veiled)
        composeRule.onNodeWithTag(UiTestTags.SCANNER_COVERT_VEIL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()
        composeRule.waitForIdle()
        WcagContrastOracle.assertRenderedBitmapZeroNonCrimsonGlare(
            E2eHardwareShadows.captureDecorViewImageBitmap(composeRule.activityRule.scenario)
        )
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { click() }
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()

        // 5. While veiled in Covert Stealth: 180 deg rotation -> 0 false alarms; +115 uT spike -> haptic >= 1, audio == 0!
        val sensorManager = e2eRule.app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)!!
        val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)!!

        e2eRule.alertFeedback.resetCounters()
        val halfRotationFrames = SyntheticMagneticTrajectoryBuilder.buildFull360RotationWith35UtBias().take(100)
        var rotationFalseAlarms = 0
        for (frame in halfRotationFrames) {
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    rotSensor,
                    floatArrayOf(frame.qx, frame.qy, frame.qz, frame.qw),
                    frame.timestampNs
                )
            )
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    magSensor,
                    floatArrayOf(frame.rawX, frame.rawY, frame.rawZ),
                    frame.timestampNs
                )
            )
            if (e2eRule.magnetometer.telemetry.value.isAnomalyDetected) rotationFalseAlarms++
            e2eRule.clock.advanceByMs(20L)
        }
        assertEquals("180° covert rotation must yield 0 false alarms", 0, rotationFalseAlarms)
        assertEquals("Zero audio leaks during rotation", 0, e2eRule.alertFeedback.audioEmitCount)

        // Inject +115 µT magnetic spike -> silent haptic fires (>= 1) while audioEmitCount remains strictly 0!
        val spikeFrames = SyntheticMagneticTrajectoryBuilder.buildStationaryDipoleApproach(
            dipolePeakDeltaUt = 115f,
            settleSamples = 20,
            approachSamples = 25,
            startTimestampNs = 15_000_000_000L
        )
        for (frame in spikeFrames) {
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    rotSensor,
                    floatArrayOf(frame.qx, frame.qy, frame.qz, frame.qw),
                    frame.timestampNs
                )
            )
            e2eRule.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    magSensor,
                    floatArrayOf(frame.rawX, frame.rawY, frame.rawZ),
                    frame.timestampNs
                )
            )
            e2eRule.clock.advanceByMs(20L)
        }

        assertTrue(
            "Expected +115 µT spike to trigger magnetic anomaly detection",
            e2eRule.magnetometer.telemetry.value.isAnomalyDetected
        )
        assertTrue(
            "Covert stealth anomaly must alert silently via haptic vibration (count=${e2eRule.alertFeedback.hapticEmitCount})",
            e2eRule.alertFeedback.hapticEmitCount >= 1
        )
        assertEquals(
            "Covert stealth MUST suppress 100% of audio Geiger tones (zero audio leaks!)",
            0,
            e2eRule.alertFeedback.audioEmitCount
        )

        // 6. Double-tap to wake from Blackout Veil and log magnetic finding
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { doubleClick() }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).performClick()
        composeRule.onNodeWithTag(UiTestTags.MAG_LOG_BTN).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner).isNotEmpty() }
        }

        // 7. Exit Covert Stealth -> restores exact pre-covert 0.75f brightness & preserves saved audioGeiger = true!
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.container.covertRuntimeState.value.themeMode != ThemeMode.COVERT_STEALTH
        }
        composeRule.waitForIdle()

        val restoredBrightness = E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario)
        assertEquals("Exiting Covert Stealth must restore original 0.75f brightness", 0.75f, restoredBrightness, 0.02f)

        val finalPrefs = runBlocking { e2eRule.preferencesRepository.preferencesFlow.first() }
        assertTrue("Saved audioGeiger preference must remain true after exiting Covert Mode", finalPrefs.audioGeigerEnabled)
        assertTrue(
            "Audio alerts must be allowed again once Covert Stealth is exited",
            e2eRule.container.covertRuntimeState.value.policy.audioAllowed
        )
    }
}
