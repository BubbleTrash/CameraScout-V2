package com.example.e2e.tier4

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.MainActivity
import com.example.data.preferences.ThemeMode
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eComposeAssertions
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.WcagContrastOracle
import com.example.ui.UiTestTags
import com.example.ui.theme.DaylightAuditSemanticColors
import com.example.ui.theme.DaylightPrimary
import com.example.ui.theme.DaylightSurface
import com.example.ui.theme.DaylightSurfaceVariant
import com.example.ui.theme.TelemetryReadoutLarge
import com.example.ui.theme.TelemetryReadoutMedium
import com.example.ui.theme.TextPrimaryLight
import com.example.ui.theme.TextSecondaryLight
import com.example.ui.theme.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * **E2E-T4-10 (Scenario J):** Compact `w360dp-h640dp-xxhdpi` Daylight Audit Accessibility & Contrast Sweep.
 *
 * Exercises F4, F6, F8, F9, F18, F20 under `@GraphicsMode(GraphicsMode.Mode.NATIVE)`: switch to
 * `DAYLIGHT_AUDIT` -> verify light system bars & compact bottom `NavigationBar` -> traverse all 4
 * tabs + Settings + Manual Log + Custom Signature + PDF Export dialogs -> assert zero clipped or
 * overlapping primary buttons, programmatic WCAG AA contrast (`>= 4.5:1` text & `>= 3.0:1` icons),
 * legible `reports_maps_attribution` contrast (both programmatic and rendered pixels), tabular
 * numerals (`tnum`), `>= 48dp` touch targets, and accessibility roles/descriptions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScenarioJCompactDaylightAccessibilityTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        registerShadowSensors = true,
        customVisionAiPort = CameraScoutE2eRule.StubVisionAiPort()
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioJ_compact360dpDaylightAuditAccessibilityAndContrastSweep() {
        // 1. Switch to DAYLIGHT_AUDIT via Settings and verify light system bars
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
        composeRule.onNodeWithTag(UiTestTags.settingsTheme(ThemeMode.DAYLIGHT_AUDIT.name)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.container.covertRuntimeState.value.themeMode == ThemeMode.DAYLIGHT_AUDIT
        }
        composeRule.waitForIdle()

        assertTrue(
            "DAYLIGHT_AUDIT must set light status bars (dark system icons)",
            E2eHardwareShadows.isLightStatusBars(composeRule.activityRule.scenario)
        )

        // Audit Settings screen controls at 360dp
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.SETTINGS_COVERT_VEIL_BTN)
        E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(UiTestTags.SETTINGS_COVERT_VEIL_BTN))
        E2eComposeAssertions.assertHasRoleOrDescription(composeRule, UiTestTags.SETTINGS_COVERT_VEIL_BTN)
        E2eComposeAssertions.assertMinTouchTarget48dp(composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK))
        E2eComposeAssertions.assertHasRoleOrDescription(composeRule, UiTestTags.TOP_BAR_BACK)

        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK).performClick()
        composeRule.waitForIdle()

        // 2. Verify compact 360dp renders bottom NavigationBar & accessible TopAppBar actions
        E2eComposeAssertions.assertBottomNavigationBar(composeRule)
        listOf(
            UiTestTags.TOP_BAR_GUIDE,
            UiTestTags.TOP_BAR_COVERT_TOGGLE,
            UiTestTags.TOP_BAR_SETTINGS
        ).forEach { tag ->
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
            E2eComposeAssertions.assertMinTouchTarget48dp(composeRule.onNodeWithTag(tag))
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, tag)
        }
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.TOP_BAR_GUIDE, UiTestTags.TOP_BAR_COVERT_TOGGLE)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.TOP_BAR_COVERT_TOGGLE, UiTestTags.TOP_BAR_SETTINGS)

        // 3. Tab 1 — Unified Scanner: verify 0 clipped/overlapping buttons, >= 48dp touch targets & roles
        listOf(
            UiTestTags.SCANNER_LENS_TOGGLE,
            UiTestTags.SCANNER_TORCH_TOGGLE,
            UiTestTags.SCANNER_STROBE_TOGGLE,
            UiTestTags.SCANNER_PAUSE_LIVE_TOGGLE
        ).forEach { tag ->
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
            E2eComposeAssertions.assertMinTouchTarget48dp(composeRule.onNodeWithTag(tag))
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, tag)
        }
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_LENS_TOGGLE, UiTestTags.SCANNER_TORCH_TOGGLE)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_TORCH_TOGGLE, UiTestTags.SCANNER_STROBE_TOGGLE)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_STROBE_TOGGLE, UiTestTags.SCANNER_PAUSE_LIVE_TOGGLE)

        listOf(
            UiTestTags.SCANNER_IDENTIFY_BTN,
            UiTestTags.SCANNER_SAVE_BTN,
            UiTestTags.SCANNER_CLEAR_BTN,
            UiTestTags.SCANNER_TUNING_BTN
        ).forEach { tag ->
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
            E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(tag))
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, tag)
        }
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_IDENTIFY_BTN, UiTestTags.SCANNER_SAVE_BTN)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_SAVE_BTN, UiTestTags.SCANNER_CLEAR_BTN)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_CLEAR_BTN, UiTestTags.SCANNER_TUNING_BTN)

        // 4. Tab 2 — Sensors (Magnetic, Sonar FlowRow chips, Wireless)
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).performClick()
        listOf(UiTestTags.MAG_ZERO_BTN, UiTestTags.MAG_RESET_PEAK_BTN, UiTestTags.MAG_LOG_BTN).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo()
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
            E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(tag))
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, tag)
        }
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.MAG_ZERO_BTN, UiTestTags.MAG_RESET_PEAK_BTN)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.MAG_RESET_PEAK_BTN, UiTestTags.MAG_LOG_BTN)

        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_PROXIMITY).performClick()
        listOf(
            UiTestTags.SONAR_MODE_STANDBY,
            UiTestTags.SONAR_MODE_ACTIVE_CHIRP,
            UiTestTags.SONAR_MODE_PASSIVE_LISTEN
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo()
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
            E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(tag))
        }

        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_WIRELESS).performClick()
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.RF_SWEEP_BTN)
        E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(UiTestTags.RF_SWEEP_BTN))
        E2eComposeAssertions.assertHasRoleOrDescription(composeRule, UiTestTags.RF_SWEEP_BTN)

        // 5. Tab 3 — Reports + Manual Log Dialog + PDF Export Dialog + reports_maps_attribution contrast
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.REPORTS_EXPORT_PDF_BTN)
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, UiTestTags.REPORTS_ADD_MANUAL_BTN)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.REPORTS_EXPORT_PDF_BTN, UiTestTags.REPORTS_ADD_MANUAL_BTN)
        E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(UiTestTags.REPORTS_EXPORT_PDF_BTN))
        E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(UiTestTags.REPORTS_ADD_MANUAL_BTN))
        E2eComposeAssertions.assertHasRoleOrDescription(composeRule, UiTestTags.REPORTS_EXPORT_PDF_BTN)
        E2eComposeAssertions.assertHasRoleOrDescription(composeRule, UiTestTags.REPORTS_ADD_MANUAL_BTN)

        // Manual Log Dialog layout audit (compare inside dialog bounds; avoids multi-root onRoot ambiguity)
        composeRule.onNodeWithTag(UiTestTags.REPORTS_ADD_MANUAL_BTN).performClick()
        assertDialogButtonsClean(
            dialogTag = UiTestTags.REPORTS_EDITOR_DIALOG,
            cancelTag = UiTestTags.REPORTS_EDITOR_CANCEL_BTN,
            confirmTag = UiTestTags.REPORTS_EDITOR_SAVE_BTN
        )
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_CANCEL_BTN).performClick()

        // PDF Export Dialog layout audit
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EXPORT_PDF_BTN).performClick()
        assertDialogButtonsClean(
            dialogTag = UiTestTags.PDF_EXPORT_DIALOG,
            cancelTag = UiTestTags.PDF_CANCEL_BTN,
            confirmTag = UiTestTags.PDF_CONFIRM_BTN
        )
        composeRule.onNodeWithTag(UiTestTags.PDF_CANCEL_BTN).performClick()

        // Safety Locator -> render reports_maps_attribution and verify visible dark ink in Daylight Audit
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.REPORTS_LOCATOR_INPUT))
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOCATOR_INPUT).performTextInput("Seattle, WA")
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.REPORTS_LOCATOR_SEARCH_BTN))
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOCATOR_SEARCH_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("reports_maps_attribution").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag("reports_maps_attribution"))
        composeRule.onNodeWithTag("reports_maps_attribution").assertIsDisplayed()
        E2eComposeAssertions.assertZeroClippingInRoot(composeRule, "reports_maps_attribution")

        // Pixel audit on rendered reports_maps_attribution under @GraphicsMode(NATIVE): must have dark legible glyphs (NOT white-on-white!)
        composeRule.waitForIdle()
        val attrBounds = composeRule.onNodeWithTag("reports_maps_attribution").fetchSemanticsNode().boundsInRoot
        val attributionPixels = E2eHardwareShadows.captureNodeBoundsImageBitmap(
            composeRule.activityRule.scenario,
            attrBounds
        ).toPixelMap()
        var minLuminance = 1.0
        for (y in 0 until attributionPixels.height step 1) {
            for (x in 0 until attributionPixels.width step 1) {
                val lum = WcagContrastOracle.relativeLuminance(attributionPixels[x, y])
                if (lum < minLuminance) minLuminance = lum
            }
        }
        assertTrue(
            "reports_maps_attribution must render dark legible pixels in DAYLIGHT_AUDIT (minLuminance=$minLuminance >= 0.45 would indicate invisible white text)",
            minLuminance < 0.45
        )
        WcagContrastOracle.assertWcagAaText("reports_maps_attribution", TextSecondaryLight, DaylightSurfaceVariant)

        // 6. Tab 4 — Signatures Vault + Custom Signature Dialog
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).performClick()
        listOf(UiTestTags.SIG_ADD_BTN, UiTestTags.SIG_BULK_TOGGLE_BTN, UiTestTags.SIG_SYNC_RETRY_BTN).forEach { tag ->
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
            E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(tag))
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, tag)
        }
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SIG_ADD_BTN, UiTestTags.SIG_BULK_TOGGLE_BTN)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SIG_BULK_TOGGLE_BTN, UiTestTags.SIG_SYNC_RETRY_BTN)

        composeRule.onNodeWithTag(UiTestTags.SIG_ADD_BTN).performClick()
        assertDialogButtonsClean(
            dialogTag = UiTestTags.SIG_EDITOR_DIALOG,
            cancelTag = UiTestTags.SIG_CANCEL_BTN,
            confirmTag = UiTestTags.SIG_SAVE_BTN
        )
        composeRule.onNodeWithTag(UiTestTags.SIG_CANCEL_BTN).performClick()

        // 7. Programmatic WCAG AA Contrast Audit (>= 4.5:1 text & >= 3.0:1 UI controls/icons)
        val daylightTextTokens = mapOf(
            "primary" to DaylightPrimary,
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
            "textPrimary" to TextPrimaryLight,
            "textSecondary" to TextSecondaryLight
        )
        daylightTextTokens.forEach { (name, fg) ->
            WcagContrastOracle.assertWcagAaText("$name on DaylightSurface", fg, DaylightSurface)
            WcagContrastOracle.assertWcagAaText("$name on DaylightSurfaceVariant", fg, DaylightSurfaceVariant)
        }
        WcagContrastOracle.assertWcagAaUiControl(
            "Scanner toolbar HUD icons on HUD scrim",
            DaylightAuditSemanticColors.hudForeground,
            DaylightAuditSemanticColors.hudScrim.copy(alpha = 1f)
        )

        // 8. Tabular numeral (`tnum`) typography audit for numeric readouts & labels
        listOf(
            "TelemetryReadoutLarge" to TelemetryReadoutLarge,
            "TelemetryReadoutMedium" to TelemetryReadoutMedium,
            "Typography.displayLarge" to Typography.displayLarge,
            "Typography.headlineLarge" to Typography.headlineLarge,
            "Typography.labelLarge" to Typography.labelLarge,
            "Typography.labelMedium" to Typography.labelMedium,
            "Typography.labelSmall" to Typography.labelSmall
        ).forEach { (name, style) ->
            assertEquals("Expected tabular numerals ('tnum') on $name", "tnum", style.fontFeatureSettings)
        }
    }

    private fun assertDialogButtonsClean(dialogTag: String, cancelTag: String, confirmTag: String) {
        val dialogBounds = composeRule.onNodeWithTag(dialogTag).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Dialog '$dialogTag' width must fit inside 360dp viewport", dialogBounds.right - dialogBounds.left <= 362.dp)
        listOf(cancelTag, confirmTag).forEach { btnTag ->
            val bounds = composeRule.onNodeWithTag(btnTag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Button '$btnTag' clipped on left inside '$dialogTag'", bounds.left >= dialogBounds.left - 2.dp)
            assertTrue("Button '$btnTag' clipped on right inside '$dialogTag'", bounds.right <= dialogBounds.right + 2.dp)
            E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(btnTag))
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, btnTag)
        }
        E2eComposeAssertions.assertNonOverlapping(composeRule, cancelTag, confirmTag)
    }
}
