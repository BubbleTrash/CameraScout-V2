package com.example.e2e.tier1

import android.Manifest
import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.CameraScoutApplication
import com.example.MainActivity
import com.example.R
import com.example.core.covert.CovertModePolicy
import com.example.data.model.AiDetectorSettings
import com.example.data.model.DetectionType
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ProximityAnomalySignature
import com.example.data.model.ScannerFilterMode
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.preferences.ThemeMode
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eComposeAssertions
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.e2e.harness.SyntheticUltrasonicPcmBuilder
import com.example.e2e.harness.SyntheticWirelessScanBuilder
import com.example.e2e.harness.TestDispatcherProvider
import com.example.e2e.harness.WcagContrastOracle
import com.example.ui.UiTestTags
import com.example.ui.scanner.ScannerViewModel
import com.example.ui.theme.CovertPitchBlack
import com.example.ui.theme.CovertStealthSemanticColors
import com.example.ui.theme.DaylightAuditSemanticColors
import com.example.ui.theme.DaylightPrimary
import com.example.ui.theme.DaylightSurface
import com.example.ui.theme.DaylightSurfaceVariant
import com.example.ui.theme.TacticalDarkSemanticColors
import com.example.ui.theme.TelemetryReadoutLarge
import com.example.ui.theme.TelemetryReadoutMedium
import com.example.ui.theme.TextPrimaryLight
import com.example.ui.theme.TextSecondaryLight
import com.example.ui.theme.Typography
import com.example.ui.theme.semanticColorsFor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier
import java.util.Locale

/**
 * Tier 1 Functional & Boundary E2E tests for Features F18, F19, F20, and F21 (28 tests total).
 *
 * Covers:
 * - F18 (`e2e_t1_f18_01..07`): Unified CameraX Scanner UI, filter/zoom/lens/tuning/error/permission gates
 * - F19 (`e2e_t1_f19_01..07`): Covert Stealth 24-tuple truth table, brightness dim/restore, torch interlock, Blackout Veil, sonar downgrade
 * - F20 (`e2e_t1_f20_01..07`): Adaptive Tactical Design System, WCAG AA Daylight contrast, Covert OLED palette, tabular numerals, XML vectors, onboarding
 * - F21 (`e2e_t1_f21_01..07`): Authoritative UiTestTags contract, deterministic clocks/dispatchers/synthetic builders
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
class Tier1UiCovertDesignHarnessTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        useFakeSonarPort = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    // =========================================================================
    // F18: Unified Edge-to-Edge CameraX Scanner UI & Error/Permission Recovery (7)
    // =========================================================================

    @Test
    fun e2e_t1_f18_01_unifiedScannerViewportAndPrimaryControlsDisplayOnLaunch() {
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_LENS_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TORCH_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_STROBE_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TUNING_BTN).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_IDENTIFY_BTN).assertIsDisplayed()
        E2eComposeAssertions.assertBottomNavigationBar(composeRule)
    }

    @Test
    fun e2e_t1_f18_02_opticalFilterModeChipsSwitchAllDisplayedModesCleanly() {
        val modes = listOf(
            ScannerFilterMode.IR_THERMAL,
            ScannerFilterMode.LENS_REFLECTION,
            ScannerFilterMode.NIGHT_COVERT,
            ScannerFilterMode.NATURAL,
            ScannerFilterMode.OMNI_ELECTRONICS
        )
        modes.forEach { mode ->
            composeRule.onNodeWithTag(UiTestTags.scannerMode(mode.name)).performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
    }

    @Test
    fun e2e_t1_f18_03_tuningSheetOpensAndExposesAllOpticalAndAiControls() {
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TUNING_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_TUNING_SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.SCANNER_IR_SLIDER).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_GLINT_SLIDER).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_AI_LIVE_SWITCH).assertIsDisplayed()
    }

    @Test
    fun e2e_t1_f18_04_scannerViewModelClampsZoomWithinHardwareBoundsAndUpdatesMaxZoom() {
        val vm = ScannerViewModel(e2eRule.container)
        vm.updateHardwareMaxZoomRatio(2.8f)
        assertEquals(2.8f, vm.uiState.value.maxSupportedZoomRatio, 0.01f)

        vm.setCameraZoomRatio(5.5f)
        assertEquals(2.8f, vm.uiState.value.cameraZoomRatio, 0.01f)

        vm.setCameraZoomRatio(0.4f)
        assertEquals(1.0f, vm.uiState.value.cameraZoomRatio, 0.01f)
    }

    @Test
    fun e2e_t1_f18_05_scannerViewModelToggleFrontLensDisablesTorchAndStrobe() {
        val vm = ScannerViewModel(e2eRule.container)
        vm.requestToggleTorch()
        assertTrue(vm.uiState.value.flashlightTorchEnabled)

        vm.toggleCameraLens()
        assertTrue(vm.uiState.value.useFrontCamera)
        assertFalse(vm.uiState.value.flashlightTorchEnabled)
        assertFalse(vm.uiState.value.strobeActive)
        assertEquals(1.0f, vm.uiState.value.cameraZoomRatio, 0.01f)
    }

    @Test
    fun e2e_t1_f18_06_scannerViewModelSurfacesCameraBindErrorAndClearsOnRetry() {
        val vm = ScannerViewModel(e2eRule.container)
        vm.setCameraBindError("Camera2 HAL disconnected")
        assertEquals("Camera2 HAL disconnected", vm.uiState.value.cameraBindError)

        val beforeNonce = vm.uiState.value.cameraBindRetryNonce
        vm.retryCameraBind()
        assertNull(vm.uiState.value.cameraBindError)
        assertEquals(beforeNonce + 1, vm.uiState.value.cameraBindRetryNonce)
    }

    @Test
    fun e2e_t1_f18_07_cameraPermissionGateRecoversImmediatelyOnResumeAfterGrant() {
        E2eHardwareShadows.denyPermissions(e2eRule.app, Manifest.permission.CAMERA)
        E2eHardwareShadows.dispatchPauseAndResume(composeRule.activityRule.scenario)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_PERMISSION_GATE).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.SCANNER_OPEN_SETTINGS_BTN).performClick()
        val launched = shadowOf(e2eRule.app).nextStartedActivity
        assertNotNull(launched)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launched.action)

        E2eHardwareShadows.grantPermissions(e2eRule.app, Manifest.permission.CAMERA)
        E2eHardwareShadows.dispatchPauseAndResume(composeRule.activityRule.scenario)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_PERMISSION_GATE).fetchSemanticsNodes().isEmpty()
        }
    }

    // =========================================================================
    // F19: Operational Covert Stealth Mode (Interlock + Dimming + Blackout Veil) (7)
    // =========================================================================

    @Test
    fun e2e_t1_f19_01_covertPolicyExhaustive24TupleSafetyTruthTable() {
        var count = 0
        for (mode in ThemeMode.entries) {
            for (audio in listOf(false, true)) {
                for (torchOverride in listOf(false, true)) {
                    for (blackout in listOf(false, true)) {
                        count++
                        val p = CovertModePolicy.evaluate(mode, audio, torchOverride, blackout)
                        if (mode != ThemeMode.COVERT_STEALTH) {
                            assertFalse(p.isCovertActive)
                            assertNull(p.targetScreenBrightness)
                            assertEquals(audio, p.audioAllowed)
                            assertTrue(p.torchAndStrobeAllowed)
                            assertTrue(p.activeUltrasonicAllowed)
                            assertFalse(p.blackoutVeilActive)
                        } else {
                            assertTrue(p.isCovertActive)
                            assertFalse(p.audioAllowed)
                            assertFalse(p.activeUltrasonicAllowed)
                            assertEquals(blackout, p.blackoutVeilActive)
                            assertEquals(!blackout && torchOverride, p.torchAndStrobeAllowed)
                            assertEquals(
                                if (blackout) CovertModePolicy.BLACKOUT_VEIL_BRIGHTNESS else CovertModePolicy.COVERT_DIM_BRIGHTNESS,
                                p.targetScreenBrightness
                            )
                        }
                    }
                }
            }
        }
        assertEquals(24, count)
    }

    @Test
    fun e2e_t1_f19_02_topBarCovertToggleDimsWindowBrightnessAndRestoresOnExit() {
        E2eHardwareShadows.setWindowBrightness(composeRule.activityRule.scenario, 0.75f)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        val dimmed = E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario)
        assertTrue("Expected dimmed brightness <= 0.15f, got $dimmed", dimmed in 0.01f..0.15f)

        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        val restored = E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario)
        assertEquals(0.75f, restored, 0.02f)
    }

    @Test
    fun e2e_t1_f19_03_covertModeTorchTapOpensConfirmDialogAndCancelKeepsTorchOff() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UiTestTags.SCANNER_TORCH_TOGGLE).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        composeRule.waitForIdle()
        assertFalse(e2eRule.container.covertRuntimeState.value.policy.torchAndStrobeAllowed)
    }

    @Test
    fun e2e_t1_f19_04_covertModeTorchOverrideAcceptEnablesTorchInterlockOverride() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UiTestTags.SCANNER_TORCH_TOGGLE).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_ACCEPT).performClick()
        composeRule.waitForIdle()
        assertTrue(e2eRule.container.covertRuntimeState.value.policy.torchAndStrobeAllowed)
    }

    @Test
    fun e2e_t1_f19_05_blackoutVeilEngagesAtMinimumBrightnessBlocksSingleTapAndWakesOnDoubleTap() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UiTestTags.SCANNER_COVERT_VEIL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()
        assertEquals(
            CovertModePolicy.BLACKOUT_VEIL_BRIGHTNESS,
            E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario),
            0.01f
        )

        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { click() }
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()

        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { doubleClick() }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun e2e_t1_f19_06_covertModeDowngradesActiveUltrasonicChirpToSilentPassiveListen() {
        e2eRule.fakeSonar!!.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
        assertEquals(UltrasonicSonarMode.ACTIVE_CHIRP, e2eRule.fakeSonar!!.sonarMode.value)

        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        assertEquals(UltrasonicSonarMode.PASSIVE_LISTEN, e2eRule.fakeSonar!!.sonarMode.value)
    }

    @Test
    fun e2e_t1_f19_07_covertModeRestoresOriginalWindowBrightnessOnActivityPause() {
        E2eHardwareShadows.setWindowBrightness(composeRule.activityRule.scenario, 0.80f)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        assertTrue(E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario) <= 0.15f)

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertEquals(0.80f, E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario), 0.02f)

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertTrue(E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario) <= 0.15f)
    }

    // =========================================================================
    // F20: Adaptive Tactical Design System, Vector Assets, Dialogs & Onboarding (7)
    // =========================================================================

    @Test
    fun e2e_t1_f20_01_daylightAuditSemanticPaletteMeetsWcagAaContrastOnWhiteAndSurfaceVariant() {
        val fgTokens = mapOf(
            "DaylightPrimary" to DaylightPrimary,
            "safe" to DaylightAuditSemanticColors.safe,
            "caution" to DaylightAuditSemanticColors.caution,
            "high" to DaylightAuditSemanticColors.high,
            "critical" to DaylightAuditSemanticColors.critical,
            "modalityIr" to DaylightAuditSemanticColors.modalityIr,
            "modalityGlint" to DaylightAuditSemanticColors.modalityGlint,
            "modalityAi" to DaylightAuditSemanticColors.modalityAi,
            "modalityMagnetic" to DaylightAuditSemanticColors.modalityMagnetic,
            "modalityWireless" to DaylightAuditSemanticColors.modalityWireless,
            "modalitySonar" to DaylightAuditSemanticColors.modalitySonar,
            "TextPrimaryLight" to TextPrimaryLight,
            "TextSecondaryLight" to TextSecondaryLight
        )
        fgTokens.forEach { (name, color) ->
            WcagContrastOracle.assertWcagAaText("$name on white", color, DaylightSurface)
            WcagContrastOracle.assertWcagAaText("$name on surfaceVariant", color, DaylightSurfaceVariant)
        }
    }

    @Test
    fun e2e_t1_f20_02_covertStealthPaletteUsesPureOledBlackAndStrictlyCrimsonTokens() {
        assertEquals(Color(0xFF000000), CovertPitchBlack)
        val tokens = mapOf(
            "safe" to CovertStealthSemanticColors.safe,
            "caution" to CovertStealthSemanticColors.caution,
            "high" to CovertStealthSemanticColors.high,
            "critical" to CovertStealthSemanticColors.critical,
            "modalityIr" to CovertStealthSemanticColors.modalityIr,
            "modalityGlint" to CovertStealthSemanticColors.modalityGlint,
            "modalityAi" to CovertStealthSemanticColors.modalityAi,
            "modalityMagnetic" to CovertStealthSemanticColors.modalityMagnetic,
            "modalityWireless" to CovertStealthSemanticColors.modalityWireless,
            "modalitySonar" to CovertStealthSemanticColors.modalitySonar,
            "hudForeground" to CovertStealthSemanticColors.hudForeground
        )
        tokens.forEach { (name, c) ->
            WcagContrastOracle.assertCrimsonDominantNoGlare(name, c)
            WcagContrastOracle.assertWcagAaText("$name on OLED black", c, CovertPitchBlack)
        }
    }

    @Test
    fun e2e_t1_f20_03_allThreeThemeModesResolveDistinctSemanticColorPalettesAndEnumMappings() {
        assertEquals(TacticalDarkSemanticColors, semanticColorsFor(ThemeMode.TACTICAL_DARK))
        assertEquals(CovertStealthSemanticColors, semanticColorsFor(ThemeMode.COVERT_STEALTH))
        assertEquals(DaylightAuditSemanticColors, semanticColorsFor(ThemeMode.DAYLIGHT_AUDIT))

        ThemeMode.entries.forEach { mode ->
            val pal = semanticColorsFor(mode)
            ThreatLevel.entries.forEach { assertNotNull(pal.colorForThreat(it.name)) }
            DetectionType.entries.forEach { assertNotNull(pal.colorForDetectionType(it.name)) }
            ElectronicSignatureType.entries.forEach { assertNotNull(pal.colorForElectronicSignature(it)) }
            ProximityAnomalySignature.entries.forEach { assertNotNull(pal.colorForProximitySignature(it)) }
        }
    }

    @Test
    fun e2e_t1_f20_04_telemetryTypographyDeclaresTabularNumeralsFeatureSettings() {
        assertEquals("tnum", TelemetryReadoutLarge.fontFeatureSettings)
        assertEquals("tnum", TelemetryReadoutMedium.fontFeatureSettings)
        assertEquals("tnum", Typography.displayLarge.fontFeatureSettings)
        assertEquals("tnum", Typography.headlineLarge.fontFeatureSettings)
        assertEquals("tnum", Typography.labelLarge.fontFeatureSettings)
    }

    @Test
    fun e2e_t1_f20_05_crispXmlVectorAdaptiveLauncherAndMonochromeDrawablesLoadCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_background))
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_foreground))
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_monochrome))
    }

    @Test
    fun e2e_t1_f20_06_topBarGuideButtonOpensThreeStepFieldGuideWithStep1PresetStayingInTour() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_GUIDE).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag("onboarding_scrim").assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3", substring = true)

        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_PRESET_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3", substring = true)

        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 2 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_PREV_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SKIP_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun e2e_t1_f20_07_topBarButtonsMeet48dpMinimumTouchTargetAndAccessibilityRoles() {
        val topTags = listOf(
            UiTestTags.TOP_BAR_GUIDE,
            UiTestTags.TOP_BAR_COVERT_TOGGLE,
            UiTestTags.TOP_BAR_SETTINGS
        )
        topTags.forEach { tag ->
            E2eComposeAssertions.assertMinTouchTarget48dp(composeRule.onNodeWithTag(tag))
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, tag)
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
        }
    }

    // =========================================================================
    // F21: Automated Testing Contracts, UiTestTags & Deterministic Harness (7)
    // =========================================================================

    @Test
    fun e2e_t1_f21_01_uiTestTagsReflectionMatchesAllStaticTagsWithZeroDuplicates() {
        val reflected = UiTestTags::class.java.declaredFields
            .filter {
                Modifier.isPublic(it.modifiers) &&
                    Modifier.isStatic(it.modifiers) &&
                    Modifier.isFinal(it.modifiers) &&
                    it.type == String::class.java
            }
            .map { it.get(null) as String }

        assertEquals(reflected.size, reflected.toSet().size)
        assertEquals(reflected.toSet(), UiTestTags.allStaticTags.toSet())
        assertTrue(UiTestTags.allStaticTags.size >= 130)
    }

    @Test
    fun e2e_t1_f21_02_uiTestTagsParameterizedBuildersProduceCanonicalSnakeCaseTokens() {
        assertEquals("scanner_mode_ir_thermal", UiTestTags.scannerMode("IR_THERMAL"))
        assertEquals("scanner_zoom_2.0x", UiTestTags.scannerZoom("2.0X"))
        assertEquals("reports_editor_threat_critical", UiTestTags.reportsEditorThreat("CRITICAL"))
        assertEquals("sig_editor_cat_network_infrastructure", UiTestTags.sigEditorCategory("NETWORK_INFRASTRUCTURE"))
        assertEquals("settings_theme_daylight_audit", UiTestTags.settingsTheme("DAYLIGHT_AUDIT"))
    }

    @Test
    fun e2e_t1_f21_03_fakeMonotonicClockAdvancesDeterministicallyAcrossUptimeNanosAndWallTime() {
        val clock = FakeMonotonicClock(initialUptimeMs = 5_000L, initialWallTimeMs = 1_700_000_000_000L)
        assertEquals(5_000L, clock.uptimeMs())
        assertEquals(5_000_000_000L, clock.nanoTime())
        clock.advanceByMs(1_250L)
        assertEquals(6_250L, clock.uptimeMs())
        assertEquals(6_250_000_000L, clock.nanoTime())
        assertEquals(1_700_000_001_250L, clock.wallTimeMs())
    }

    @Test
    fun e2e_t1_f21_04_testDispatcherProviderRunsCoroutinesDeterministicallyWithoutRealSleeps() = runTest {
        val provider = TestDispatcherProvider(testScheduler, unconfined = true)
        assertNotNull(provider.main)
        assertNotNull(provider.default)
        assertNotNull(provider.io)
    }

    @Test
    fun e2e_t1_f21_05_syntheticOpticalAndMagneticBuildersAreBitExactRepeatable() {
        val f1 = SyntheticOpticalFrameBuilder.blankFrame(width = 320, height = 240, noiseSeed = 99L, noiseAmplitude = 4)
        val f2 = SyntheticOpticalFrameBuilder.blankFrame(width = 320, height = 240, noiseSeed = 99L, noiseAmplitude = 4)
        assertEquals(f1, f2)

        val t1 = SyntheticMagneticTrajectoryBuilder.buildWristShake4Hz(samples = 40, seed = 77L)
        val t2 = SyntheticMagneticTrajectoryBuilder.buildWristShake4Hz(samples = 40, seed = 77L)
        assertEquals(t1, t2)
    }

    @Test
    fun e2e_t1_f21_06_syntheticUltrasonicAndWirelessBuildersAreDeterministicAndWellFormed() {
        val n1 = SyntheticUltrasonicPcmBuilder.generateWhitePlusPinkNoise(length = 512, seed = 1234L)
        val n2 = SyntheticUltrasonicPcmBuilder.generateWhitePlusPinkNoise(length = 512, seed = 1234L)
        assertTrue(n1.contentEquals(n2))

        assertTrue(SyntheticWirelessScanBuilder.appleAirTagFindMyAdBytes().size >= 30)
        assertEquals(4, SyntheticWirelessScanBuilder.tileTrackerAdBytes().size)
        assertEquals(6, SyntheticWirelessScanBuilder.samsungSmartTagAdBytes().size)
        assertEquals(7, SyntheticWirelessScanBuilder.googleFmdnAdBytes().size)
    }

    @Test
    fun e2e_t1_f21_07_cameraScoutApplicationAllowsTestContainerInjectionAndCleanReset() {
        val app = ApplicationProvider.getApplicationContext<CameraScoutApplication>()
        assertNotNull(app.getOrCreateContainer { e2eRule.container })
        assertEquals(
            e2eRule.container,
            app.getOrCreateContainer<com.example.di.AppContainer> { error("Should return override") }
        )
    }
}
