package com.example.e2e.tier2

import android.Manifest
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import com.example.MainActivity
import com.example.core.covert.CovertModePolicy
import com.example.data.model.UltrasonicSonarMode
import com.example.data.preferences.ThemeMode
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eComposeAssertions
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.SyntheticMagneticTrajectoryBuilder
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.e2e.harness.WcagContrastOracle
import com.example.ui.UiTestTags
import com.example.ui.scanner.ScannerViewModel
import com.example.ui.theme.CovertPitchBlack
import com.example.ui.theme.CovertStealthSemanticColors
import com.example.ui.theme.DaylightAuditSemanticColors
import com.example.ui.theme.DaylightPrimary
import com.example.ui.theme.DaylightSurface
import com.example.ui.theme.DaylightSurfaceVariant
import com.example.ui.theme.TextPrimaryLight
import com.example.ui.theme.TextSecondaryLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tier 2 Failure, Resilience & Adversarial E2E tests for Features F18–F21 (28 tests total).
 *
 * Covers:
 * - F18 (`e2e_t2_f18_01..07`): Denied camera gate, bind errors, front lens torch lockout, rapid tab/mode switches
 * - F19 (`e2e_t2_f19_01..07`): Zero audio on covert anomaly, torch blocked without override, blackout veil suppresses override & single taps, ON_PAUSE/exit restore
 * - F20 (`e2e_t2_f20_01..07`): Daylight WCAG AA contrast, Covert OLED zero non-crimson glare, compact 360dp clipping/overlap, zero San Francisco default
 * - F21 (`e2e_t2_f21_01..07`): Turkish/Azerbaijani UiTestTags safety, zero duplicates, deterministic seeds, zero legacy screen files
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
class Tier2UiCovertContrastHarnessAdversarialTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        useFakeSonarPort = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    // =========================================================================
    // F18: Unified Scanner UI Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f18_01_revokingCameraPermissionMidSessionShowsPermissionGateWithoutCrash() {
        E2eHardwareShadows.denyPermissions(e2eRule.app, Manifest.permission.CAMERA)
        E2eHardwareShadows.dispatchPauseAndResume(composeRule.activityRule.scenario)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_PERMISSION_GATE).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.SCANNER_GRANT_PERMISSION_BTN).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_OPEN_SETTINGS_BTN).assertIsDisplayed()
    }

    @Test
    fun e2e_t2_f18_02_frontCameraRefusesStrobeAndTorchActivation() {
        val vm = ScannerViewModel(e2eRule.container)
        vm.toggleCameraLens()
        assertTrue(vm.uiState.value.useFrontCamera)
        vm.requestToggleTorch()
        vm.requestToggleStrobe()
        assertFalse("Front camera must never enable rear torch", vm.uiState.value.flashlightTorchEnabled)
        assertFalse("Front camera must never enable rear strobe", vm.uiState.value.strobeActive)
    }

    @Test
    fun e2e_t2_f18_03_cameraBindErrorRemainsRecoverableAcrossRepeatedRetries() {
        val vm = ScannerViewModel(e2eRule.container)
        repeat(3) { idx ->
            vm.setCameraBindError("HAL Error #$idx")
            assertEquals("HAL Error #$idx", vm.uiState.value.cameraBindError)
            vm.retryCameraBind()
            assertEquals(null, vm.uiState.value.cameraBindError)
        }
    }

    @Test
    fun e2e_t2_f18_04_nanAndOutOfRangeZoomInputsClampSafelyWithoutCrash() {
        val vm = ScannerViewModel(e2eRule.container)
        vm.updateHardwareMaxZoomRatio(Float.NaN)
        assertTrue(vm.uiState.value.maxSupportedZoomRatio >= 1.0f)
        vm.setCameraZoomRatio(-99f)
        assertEquals(1.0f, vm.uiState.value.cameraZoomRatio, 0.001f)
        vm.setCameraZoomRatio(999f)
        assertTrue(vm.uiState.value.cameraZoomRatio <= vm.uiState.value.maxSupportedZoomRatio + 0.001f)
    }

    @Test
    fun e2e_t2_f18_05_rapidTabCyclingAcrossAll4TabsNeverCrashesOrLosesViewport() {
        val tabs = listOf(
            UiTestTags.NAV_TAB_SENSORS,
            UiTestTags.NAV_TAB_REPORTS,
            UiTestTags.NAV_TAB_SIGNATURES,
            UiTestTags.NAV_TAB_SCAN
        )
        repeat(2) {
            tabs.forEach { tag ->
                composeRule.onNodeWithTag(tag).performClick()
                composeRule.waitForIdle()
            }
        }
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
    }

    @Test
    fun e2e_t2_f18_06_clearButtonClearsRetainedTargetsSafelyWhenEmpty() {
        composeRule.onNodeWithTag(UiTestTags.SCANNER_CLEAR_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
    }

    @Test
    fun e2e_t2_f18_07_pauseLiveAiToggleFlipsStateWithoutBlockingCameraControls() {
        composeRule.onNodeWithTag(UiTestTags.SCANNER_PAUSE_LIVE_TOGGLE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_PAUSE_LIVE_TOGGLE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_IDENTIFY_BTN).assertIsDisplayed()
    }

    // =========================================================================
    // F19: Covert Stealth Mode Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f19_01_covertModeEmitsZeroAudioAndFiresHapticOnMagneticSpike() {
        e2eRule.alertFeedback.resetCounters()
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        val policy = e2eRule.container.covertRuntimeState.value.policy
        assertTrue(policy.isCovertActive)
        assertFalse(policy.audioAllowed)

        // Simulate sustained 50Hz high-flux magnetic spike triggering alert callback
        e2eRule.magnetometer.setAnomalyThreshold(85f)
        e2eRule.magnetometer.processRawSample(18f, -24f, 32f, timestampNanos = 1_000_000_000L)
        for (i in 1..15) {
            e2eRule.clock.advanceByMs(20L)
            e2eRule.magnetometer.processRawSample(35f, -45f, 145f, timestampNanos = 1_000_000_000L + i * 20_000_000L)
        }

        assertEquals("Covert mode must NEVER emit audio tones", 0, e2eRule.alertFeedback.audioEmitCount)
        assertTrue("Covert mode should preserve silent haptic feedback", e2eRule.alertFeedback.hapticEmitCount >= 1)
    }

    @Test
    fun e2e_t2_f19_02_blackoutVeilSuppressesTorchEvenAfterUserConfirmedTorchOverride() {
        val policy = CovertModePolicy.evaluate(
            themeMode = ThemeMode.COVERT_STEALTH,
            userAudioEnabled = true,
            userTorchOverrideConfirmed = true,
            blackoutVeilActive = true
        )
        assertFalse("Blackout veil must suppress torch even when override was confirmed", policy.torchAndStrobeAllowed)
        assertEquals(CovertModePolicy.BLACKOUT_VEIL_BRIGHTNESS, policy.targetScreenBrightness)
    }

    @Test
    fun e2e_t2_f19_03_singleTapOnCovertBlackoutVeilNeverWakesOrPassesThrough() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_COVERT_VEIL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()

        repeat(3) {
            composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { click() }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()
        assertTrue(e2eRule.container.covertRuntimeState.value.policy.blackoutVeilActive)

        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { doubleClick() }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun e2e_t2_f19_04_strobeTapInCovertModeIsBlockedBehindConfirmDialog() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_STROBE_TOGGLE).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        assertFalse(e2eRule.container.covertRuntimeState.value.policy.torchAndStrobeAllowed)
    }

    @Test
    fun e2e_t2_f19_05_exitingCovertModeClearsTorchOverrideAndRestoresPreCovertBrightness() {
        E2eHardwareShadows.setWindowBrightness(composeRule.activityRule.scenario, 0.72f)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        e2eRule.container.setTorchOverrideConfirmed(true)
        assertTrue(e2eRule.container.covertRuntimeState.value.userTorchOverrideConfirmed)

        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        assertFalse(e2eRule.container.covertRuntimeState.value.userTorchOverrideConfirmed)
        assertEquals(0.72f, E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario), 0.02f)
    }

    @Test
    fun e2e_t2_f19_06_rapidCovertToggleSpamNeverCorruptsSavedOriginalBrightness() {
        E2eHardwareShadows.setWindowBrightness(composeRule.activityRule.scenario, 0.65f)
        repeat(3) {
            composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
            composeRule.waitForIdle()
            assertTrue(E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario) <= 0.15f)
            composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
            composeRule.waitForIdle()
            assertEquals(0.65f, E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario), 0.02f)
        }
    }

    @Test
    fun e2e_t2_f19_07_attemptingActiveSonarWhileCovertRemainsDowngradedToPassive() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        val policy = e2eRule.container.covertRuntimeState.value.policy
        assertEquals(UltrasonicSonarMode.PASSIVE_LISTEN, policy.effectiveSonarMode(UltrasonicSonarMode.ACTIVE_CHIRP))
        assertEquals(UltrasonicSonarMode.STANDBY, policy.effectiveSonarMode(UltrasonicSonarMode.STANDBY))
    }

    // =========================================================================
    // F20: Adaptive Tactical Design System, Contrast & Compact Layout Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f20_01_daylightAuditHasZeroWhiteOnWhiteOrSub4_5ContrastRegressions() {
        WcagContrastOracle.assertWcagAaText("Primary on white", DaylightPrimary, DaylightSurface)
        WcagContrastOracle.assertWcagAaText("Secondary text on white", TextSecondaryLight, DaylightSurface)
        WcagContrastOracle.assertWcagAaText("Secondary text on variant", TextSecondaryLight, DaylightSurfaceVariant)
        WcagContrastOracle.assertWcagAaText("Primary text on variant", TextPrimaryLight, DaylightSurfaceVariant)
        WcagContrastOracle.assertWcagAaText(
            "Scanner HUD fg/scrim",
            DaylightAuditSemanticColors.hudForeground,
            DaylightAuditSemanticColors.hudScrim.copy(alpha = 1f)
        )
    }

    @Test
    fun e2e_t2_f20_02_covertStealthHasZeroCyanBlueGreenOrWhiteGlareTokens() {
        assertEquals(Color.Black, CovertPitchBlack)
        listOf(
            CovertStealthSemanticColors.safe,
            CovertStealthSemanticColors.caution,
            CovertStealthSemanticColors.high,
            CovertStealthSemanticColors.critical,
            CovertStealthSemanticColors.modalityIr,
            CovertStealthSemanticColors.modalityGlint,
            CovertStealthSemanticColors.modalityAi,
            CovertStealthSemanticColors.modalityMagnetic,
            CovertStealthSemanticColors.modalityWireless,
            CovertStealthSemanticColors.modalitySonar
        ).forEachIndexed { idx, color ->
            WcagContrastOracle.assertCrimsonDominantNoGlare("covert_token_$idx", color)
        }
    }

    @Test
    fun e2e_t2_f20_03_compact360dpTopBarAndBottomNavHaveZeroClippingOrOverlap() {
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.TOP_BAR_ROOM_PILL)
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.TOP_BAR_GUIDE)
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.TOP_BAR_COVERT_TOGGLE)
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.TOP_BAR_SETTINGS)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.TOP_BAR_GUIDE, UiTestTags.TOP_BAR_COVERT_TOGGLE)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.TOP_BAR_COVERT_TOGGLE, UiTestTags.TOP_BAR_SETTINGS)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.NAV_TAB_SCAN, UiTestTags.NAV_TAB_SENSORS)
    }

    @Test
    fun e2e_t2_f20_04_reportsSafetyLocatorNeverHardcodesSanFranciscoDefault() {
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.REPORTS_LOCATOR_INPUT))
        val cfg = composeRule.onNodeWithTag(UiTestTags.REPORTS_LOCATOR_INPUT).fetchSemanticsNode().config.toString()
        assertFalse("Safety Locator must never default to San Francisco", cfg.contains("San Francisco", ignoreCase = true))
    }

    @Test
    fun e2e_t2_f20_05_daylightAuditSetsLightStatusBarAppearanceOnWindow() {
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
        composeRule.onNodeWithTag(UiTestTags.settingsTheme(ThemeMode.DAYLIGHT_AUDIT.name)).performClick()
        composeRule.waitForIdle()
        assertTrue(E2eHardwareShadows.isLightStatusBars(composeRule.activityRule.scenario))

        composeRule.onNodeWithTag(UiTestTags.settingsTheme(ThemeMode.TACTICAL_DARK.name)).performClick()
        composeRule.waitForIdle()
        assertFalse(E2eHardwareShadows.isLightStatusBars(composeRule.activityRule.scenario))
    }

    @Test
    fun e2e_t2_f20_06_legacyBloatedJpegHeroAndLauncherAssetsArePermanentlyDeleted() {
        val resDrawableDir = File("src/main/res/drawable")
        assertFalse(File(resDrawableDir, "img_hero_radar_banner_1793993783509.jpg").exists())
        assertFalse(File(resDrawableDir, "img_launcher_foreground_1793993782333.jpg").exists())
    }

    @Test
    fun e2e_t2_f20_07_legacyMonolithicViewModelAndSupersededScreensAreDeleted() {
        assertFalse(File("src/main/java/com/example/ui/viewmodel/CameraScoutViewModel.kt").exists())
        assertFalse(File("src/main/java/com/example/ui/screens/AuthScreen.kt").exists())
        assertFalse(File("src/main/java/com/example/ui/screens/AiObjectDetectionCameraScreen.kt").exists())
        assertFalse(File("src/main/java/com/example/ui/screens/OpticalScannerScreen.kt").exists())
    }

    // =========================================================================
    // F21: Testing Contracts & Harness Adversarial (7)
    // =========================================================================

    @Test
    fun e2e_t2_f21_01_uiTestTagsParameterizedBuildersResistTurkishDottedICorruption() {
        E2eHardwareShadows.withDefaultLocale("tr-TR") {
            assertEquals("scanner_mode_ir_thermal", UiTestTags.scannerMode("IR_THERMAL"))
            assertEquals("reports_editor_type_optical_ir", UiTestTags.reportsEditorType("OPTICAL_IR"))
            assertEquals("sig_cat_hidden_camera", UiTestTags.sigCategory("HIDDEN_CAMERA"))
            assertEquals("settings_theme_daylight_audit", UiTestTags.settingsTheme("DAYLIGHT_AUDIT"))
        }
    }

    @Test
    fun e2e_t2_f21_02_uiTestTagsParameterizedBuildersResistAzerbaijaniLocaleDrift() {
        E2eHardwareShadows.withDefaultLocale("az-AZ") {
            assertEquals("scanner_mode_ir_thermal", UiTestTags.scannerMode("IR_THERMAL"))
            assertEquals("reports_editor_threat_high", UiTestTags.reportsEditorThreat("HIGH"))
            assertEquals("sig_editor_cat_listening_device", UiTestTags.sigEditorCategory("LISTENING_DEVICE"))
        }
    }

    @Test
    fun e2e_t2_f21_03_allStaticUiTestTagsStrictlyConformToLowercaseSnakeCaseRegex() {
        val regex = Regex("^[a-z][a-z0-9_]*$")
        UiTestTags.allStaticTags.forEach { tag ->
            assertTrue("Invalid tag format '$tag'", regex.matches(tag))
        }
    }

    @Test
    fun e2e_t2_f21_04_wcagContrastOracleRejectsInvisibleWhiteOnWhiteRegression() {
        val ratio = WcagContrastOracle.contrastRatio(Color.White, Color.White)
        assertEquals(1.0, ratio, 0.001)
        assertTrue(ratio < 4.5)
    }

    @Test
    fun e2e_t2_f21_05_wcagContrastOracleFlagsCyanGlarePixelInsideCovertMode() {
        var threw = false
        try {
            WcagContrastOracle.assertCrimsonDominantNoGlare("illegal_cyan", Color(0xFF00E5FF))
        } catch (_: AssertionError) {
            threw = true
        }
        assertTrue("Oracle must reject cyan glare color in Covert Stealth", threw)
    }

    @Test
    fun e2e_t2_f21_06_syntheticBuildersDifferDeterministicallyAcrossDistinctSeeds() {
        val a = SyntheticOpticalFrameBuilder.blankFrame(width = 64, height = 64, noiseSeed = 1L, noiseAmplitude = 12)
        val b = SyntheticOpticalFrameBuilder.blankFrame(width = 64, height = 64, noiseSeed = 2L, noiseAmplitude = 12)
        assertFalse(a.yPlane.contentEquals(b.yPlane))

        val m1 = SyntheticMagneticTrajectoryBuilder.buildWristShake4Hz(samples = 20, seed = 1L)
        val m2 = SyntheticMagneticTrajectoryBuilder.buildWristShake4Hz(samples = 20, seed = 2L)
        assertFalse(m1 == m2)
    }

    @Test
    fun e2e_t2_f21_07_fileProviderCacheResetClearsStaticCacheMapCleanly() {
        E2eHardwareShadows.resetFileProviderCache()
        val cacheField = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        cacheField.isAccessible = true
        val map = cacheField.get(null) as? Map<*, *>
        assertTrue("FileProvider.sCache must be empty after reset", map == null || map.isEmpty())
    }
}
