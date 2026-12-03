package com.example.e2e.tier3

import android.Manifest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.example.MainActivity
import com.example.core.firebase.FirebaseBootstrap
import com.example.data.auth.SessionState
import com.example.data.local.DeviceSignatureCategory
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.example.data.pdf.PdfGenerationService
import com.example.data.preferences.ThemeMode
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eComposeAssertions
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.E2ePdfOracle
import com.example.e2e.harness.WcagContrastOracle
import com.example.ui.UiTestTags
import com.example.ui.theme.DaylightAuditSemanticColors
import com.example.ui.theme.DaylightPrimary
import com.example.ui.theme.DaylightSurface
import com.example.ui.theme.DaylightSurfaceVariant
import com.example.ui.theme.TextPrimaryLight
import com.example.ui.theme.TextSecondaryLight
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tier 3 Pairwise Cross-Feature E2E Suite — Unified UI, Covert Mode, Design System, Accessibility
 * & Offline Flows (`E2E-T3-29` .. `E2E-T3-37`).
 *
 * Covers 9 strictly unique cross-feature combinations defined in `TEST_INFRA.md § Tier 3 Canonical Pairwise Index`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
class Tier3UiCovertCrossFeaturePairwiseTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = false,
        cloudAvailable = false
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    /**
     * E2E-T3-29 (`F18×F19`): Unified Scanner + Covert Mode (brightness dim, torch/strobe confirm
     * dialog, Blackout Veil single-tap block & double-tap wake, exit restore).
     */
    @Test
    fun e2e_t3_29() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()

        // Establish pre-covert window brightness of 0.75f
        E2eHardwareShadows.setWindowBrightness(composeRule.activityRule.scenario, 0.75f)

        // Engage Covert Stealth via top bar moon toggle
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        val covertBrightness = E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario)
        assertTrue(
            "Expected Covert Stealth brightness in 0.01f..0.15f (was $covertBrightness)",
            covertBrightness in 0.01f..0.15f
        )
        assertTrue(e2eRule.container.covertRuntimeState.value.policy.isCovertActive)
        assertFalse(e2eRule.container.covertRuntimeState.value.policy.torchAndStrobeAllowed)

        // Torch tap triggers Covert Emission Interlock confirmation dialog; Cancel keeps emission blocked
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TORCH_TOGGLE).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_TITLE)
            .assertTextContains("Covert Emission Interlock", substring = true)
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty()
        }
        assertFalse(e2eRule.container.covertRuntimeState.value.userTorchOverrideConfirmed)

        // Strobe tap triggers interlock dialog; Accept explicitly confirms override
        composeRule.onNodeWithTag(UiTestTags.SCANNER_STROBE_TOGGLE).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_ACCEPT).performClick()
        composeRule.waitForIdle()
        assertTrue(e2eRule.container.covertRuntimeState.value.userTorchOverrideConfirmed)

        // Engage Blackout Veil: resets torch override, blocks single tap, wakes ONLY on double tap
        composeRule.onNodeWithTag(UiTestTags.SCANNER_COVERT_VEIL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()
        assertFalse(e2eRule.container.covertRuntimeState.value.userTorchOverrideConfirmed)
        val veilBrightness = E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario)
        assertTrue("Blackout Veil brightness must dim <= 0.02f (was $veilBrightness)", veilBrightness <= 0.02f)

        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { click() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()

        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { doubleClick() }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).fetchSemanticsNodes().isEmpty()
        }

        // Exit Covert Mode -> restores pre-covert 0.75f window brightness
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        val restoredBrightness = E2eHardwareShadows.getWindowBrightness(composeRule.activityRule.scenario)
        assertEquals("Expected window brightness restored to 0.75f", 0.75f, restoredBrightness, 0.02f)
    }

    /**
     * E2E-T3-30 (`F18×F20`): Unified Scanner on compact `w360dp` Daylight Audit theme
     * (WCAG AA contrast + zero clipping + 48dp touch targets + light system bars).
     */
    @Test
    fun e2e_t3_30() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)

        // Switch to Daylight Audit theme via Settings and return to Unified Scanner
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
        composeRule.onNodeWithTag(UiTestTags.settingsTheme("DAYLIGHT_AUDIT")).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.container.covertRuntimeState.value.themeMode == ThemeMode.DAYLIGHT_AUDIT
        }
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
        assertTrue(
            "Daylight Audit theme must configure light status bars",
            E2eHardwareShadows.isLightStatusBars(composeRule.activityRule.scenario)
        )
        E2eComposeAssertions.assertBottomNavigationBar(composeRule)

        // Zero clipping across primary Scanner HUD & shell controls on compact w360dp width
        val zeroClipTags = listOf(
            UiTestTags.SCANNER_IDENTIFY_BTN,
            UiTestTags.SCANNER_SAVE_BTN,
            UiTestTags.SCANNER_CLEAR_BTN,
            UiTestTags.SCANNER_TUNING_BTN,
            UiTestTags.SCANNER_LENS_TOGGLE,
            UiTestTags.SCANNER_TORCH_TOGGLE,
            UiTestTags.SCANNER_STROBE_TOGGLE,
            UiTestTags.TOP_BAR_COVERT_TOGGLE,
            UiTestTags.TOP_BAR_SETTINGS,
            UiTestTags.TOP_BAR_GUIDE,
            UiTestTags.NAV_TAB_SCAN,
            UiTestTags.NAV_TAB_SENSORS,
            UiTestTags.NAV_TAB_REPORTS,
            UiTestTags.NAV_TAB_SIGNATURES
        )
        zeroClipTags.forEach { tag ->
            E2eComposeAssertions.assertZeroClippingInRoot(composeRule, tag)
            E2eComposeAssertions.assertHasRoleOrDescription(composeRule, tag)
        }

        // Non-overlapping primary action buttons
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_IDENTIFY_BTN, UiTestTags.SCANNER_SAVE_BTN)
        E2eComposeAssertions.assertNonOverlapping(composeRule, UiTestTags.SCANNER_CLEAR_BTN, UiTestTags.SCANNER_TUNING_BTN)

        // Minimum 48dp touch targets
        E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(UiTestTags.SCANNER_IDENTIFY_BTN))
        E2eComposeAssertions.assertMinTouchHeight48dp(composeRule.onNodeWithTag(UiTestTags.SCANNER_SAVE_BTN))
        listOf(
            UiTestTags.SCANNER_LENS_TOGGLE,
            UiTestTags.SCANNER_TORCH_TOGGLE,
            UiTestTags.SCANNER_STROBE_TOGGLE,
            UiTestTags.SCANNER_CLEAR_BTN,
            UiTestTags.SCANNER_TUNING_BTN,
            UiTestTags.TOP_BAR_COVERT_TOGGLE,
            UiTestTags.TOP_BAR_SETTINGS
        ).forEach { iconTag ->
            E2eComposeAssertions.assertMinTouchTarget48dp(composeRule.onNodeWithTag(iconTag))
        }

        // Programmatic W3C WCAG AA contrast audit on Daylight Audit foreground tokens & scanner HUD
        val daylightTokens = mapOf(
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
        daylightTokens.forEach { (name, fg) ->
            WcagContrastOracle.assertWcagAaText("$name on DaylightSurface", fg, DaylightSurface)
            WcagContrastOracle.assertWcagAaText("$name on DaylightSurfaceVariant", fg, DaylightSurfaceVariant)
            WcagContrastOracle.assertWcagAaUiControl("$name UI control", fg, DaylightSurface)
        }
        WcagContrastOracle.assertWcagAaText(
            "Daylight HUD foreground on scrim",
            DaylightAuditSemanticColors.hudForeground,
            DaylightAuditSemanticColors.hudScrim.copy(alpha = 1f)
        )
    }

    /**
     * E2E-T3-31 (`F20×F4`): Reports screen Manual/Edit Log `FlowRow` picker dialog + delete
     * `ConfirmDialog` Cancel vs Accept + live Privacy Posture calculation.
     */
    @Test
    fun e2e_t3_31() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()

        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("100/100", substring = true)
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EMPTY_STATE).assertIsDisplayed()

        // 1. Add manual finding using FlowRow modality/threat/status pickers
        composeRule.onNodeWithTag(UiTestTags.REPORTS_ADD_MANUAL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_TITLE_INPUT).performTextInput("Smoke Alarm Pinhole")
        composeRule.onNodeWithTag(UiTestTags.reportsEditorType("OPTICAL_IR")).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.reportsEditorThreat("HIGH")).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.reportsEditorStatus("ACTIVE")).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_NOTES_INPUT)
            .performScrollTo()
            .performTextInput("850nm pinpoint verified behind ceiling louver")
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_SAVE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isEmpty()
        }
        // HIGH ACTIVE -> 100 - 18 = 82/100
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("82/100", substring = true)

        val logId = runBlocking {
            e2eRule.scanLogStore.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).single().id
        }

        // 2. Edit finding -> escalate HIGH to CRITICAL -> Privacy Posture drops to 72/100
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.reportsLogEdit(logId)))
        composeRule.onNodeWithTag(UiTestTags.reportsLogEdit(logId)).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.reportsEditorThreat("CRITICAL")).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_SAVE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE)
                    .assertTextContains("72/100", substring = true)
                true
            }.getOrDefault(false)
        }

        // 3. Resolve finding -> Privacy Posture rebounds to 100/100
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.reportsLogResolve(logId)))
        composeRule.onNodeWithTag(UiTestTags.reportsLogResolve(logId)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE)
                    .assertTextContains("100/100", substring = true)
                true
            }.getOrDefault(false)
        }

        // 4. Delete ConfirmDialog: Cancel retains log, Accept permanently deletes from Room
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.reportsLogDelete(logId)))
        composeRule.onNodeWithTag(UiTestTags.reportsLogDelete(logId)).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(
            "Cancel on Delete ConfirmDialog must retain scan log in Room",
            1,
            runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).size }
        )

        composeRule.onNodeWithTag(UiTestTags.reportsLogDelete(logId)).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_ACCEPT).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).isEmpty() })
    }

    /**
     * E2E-T3-32 (`F20×F6`): Signatures screen 7-category Custom Signature dialog + Search/Clear +
     * bulk category toggle + `"Scan For This"` deep-link to Unified Scanner.
     */
    @Test
    fun e2e_t3_32() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                e2eRule.deviceSignatureStore.observeAll(SessionState.LOCAL_GUEST_OWNER_ID).first().size >= 32
            }
        }

        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_ADD_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_EDITOR_DIALOG).assertIsDisplayed()

        // Verify ALL 7 assignable categories are selectable inside CustomSignatureEditorDialog
        assertEquals(7, DeviceSignatureCategory.assignableCategories.size)
        DeviceSignatureCategory.assignableCategories.forEach { cat ->
            composeRule.onNodeWithTag(UiTestTags.sigEditorCategory(cat.name))
                .performScrollTo()
                .assertIsDisplayed()
        }

        // Create custom signature in NETWORK_INFRASTRUCTURE
        composeRule.onNodeWithTag(UiTestTags.SIG_NAME_INPUT).performScrollTo().performTextInput("Rogue PoE Tap")
        composeRule.onNodeWithTag(UiTestTags.sigEditorCategory("NETWORK_INFRASTRUCTURE")).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.sigEditorThreat("CRITICAL")).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_WIRELESS_INPUT).performScrollTo().performTextInput("RoguePoE_Beacon")
        composeRule.onNodeWithTag(UiTestTags.SIG_SAVE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SIG_EDITOR_DIALOG).fetchSemanticsNodes().isEmpty() &&
                runBlocking {
                    e2eRule.deviceSignatureStore.observeAll(SessionState.LOCAL_GUEST_OWNER_ID).first()
                        .any { it.name == "Rogue PoE Tap" }
                }
        }
        val customId = runBlocking {
            e2eRule.deviceSignatureStore.observeAll(SessionState.LOCAL_GUEST_OWNER_ID).first()
                .first { it.name == "Rogue PoE Tap" }.id
        }

        // Search + Clear verification
        composeRule.onNodeWithTag(UiTestTags.SIG_LIST).performScrollToIndex(0)
        composeRule.onNodeWithTag(UiTestTags.SIG_SEARCH_INPUT).performTextInput("Rogue PoE Tap")
        composeRule.onNodeWithTag(UiTestTags.SIG_SEARCH_CLEAR).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SIG_LIST).performScrollToNode(hasTestTag(UiTestTags.sigCard(customId)))
        composeRule.onNodeWithTag(UiTestTags.sigCard(customId)).assertIsDisplayed()

        composeRule.onNodeWithTag(UiTestTags.SIG_LIST).performScrollToIndex(0)
        composeRule.onNodeWithTag(UiTestTags.SIG_SEARCH_CLEAR).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SIG_SEARCH_CLEAR).fetchSemanticsNodes().isEmpty()
        }

        // Filter by NETWORK_INFRASTRUCTURE & verify bulk category Mute -> Enable toggle
        composeRule.onNodeWithTag(UiTestTags.SIG_LIST).performScrollToIndex(1)
        composeRule.onNodeWithTag(UiTestTags.sigCategory("NETWORK_INFRASTRUCTURE")).performScrollTo().performClick()

        composeRule.onNodeWithTag(UiTestTags.SIG_LIST).performScrollToIndex(0)
        composeRule.onNodeWithTag(UiTestTags.SIG_BULK_TOGGLE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                e2eRule.deviceSignatureStore.observeAll(SessionState.LOCAL_GUEST_OWNER_ID).first()
                    .first { it.id == customId }.isActiveInDetector == false
            }
        }
        composeRule.onNodeWithTag(UiTestTags.SIG_BULK_TOGGLE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                e2eRule.deviceSignatureStore.observeAll(SessionState.LOCAL_GUEST_OWNER_ID).first()
                    .first { it.id == customId }.isActiveInDetector == true
            }
        }

        // Deep-link "Scan For This" -> switches to Unified Scanner with Target Focus banner
        composeRule.onNodeWithTag(UiTestTags.SIG_LIST).performScrollToNode(hasTestTag(UiTestTags.sigScanFor(customId)))
        composeRule.onNodeWithTag(UiTestTags.sigScanFor(customId)).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_VIEWPORT).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(customId, e2eRule.container.focusedScanSignature.value?.id)
        composeRule.onNodeWithText("Target Focus: Rogue PoE Tap", substring = true).assertIsDisplayed()
    }

    /**
     * E2E-T3-33 (`F20×F8`): Settings screen Theme switch + blank room validation + valid room
     * updates `top_bar_room_pill` and scanner HUD room pill.
     */
    @Test
    fun e2e_t3_33() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_ROOM_PILL).assertTextContains("Master Suite", substring = true)

        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()

        // Switch theme to Daylight Audit
        composeRule.onNodeWithTag(UiTestTags.settingsTheme("DAYLIGHT_AUDIT")).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.container.covertRuntimeState.value.themeMode == ThemeMode.DAYLIGHT_AUDIT
        }
        composeRule.waitForIdle()
        assertTrue(E2eHardwareShadows.isLightStatusBars(composeRule.activityRule.scenario))

        // Blank room rejection retains persisted room and shows validation error
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_ROOM_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_ROOM_INPUT).performTextInput("   ")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Room name cannot be blank", substring = true).assertIsDisplayed()
        assertEquals(
            "Master Suite",
            runBlocking { e2eRule.preferencesRepository.preferencesFlow.first().defaultRoomName }
        )

        // Valid room name persists to DataStore and propagates to top_bar_room_pill
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_ROOM_INPUT).performTextClearance()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_ROOM_INPUT).performTextInput("VIP Suite 901")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                e2eRule.preferencesRepository.preferencesFlow.first().defaultRoomName == "VIP Suite 901"
            }
        }

        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.TOP_BAR_ROOM_PILL).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_ROOM_PILL).assertTextContains("VIP Suite 901", substring = true)
        assertTrue(
            "Expected updated room name in both top bar and scanner HUD pill",
            composeRule.onAllNodesWithText("VIP Suite 901", substring = true).fetchSemanticsNodes().size >= 2
        )
    }

    /**
     * E2E-T3-34 (`F18×F13`): Scanner Tuning bottom sheet AI Live switch, cadence, confidence,
     * max labels, and Reset Defaults persist cleanly to DataStore.
     */
    @Test
    fun e2e_t3_34() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)

        val initial = runBlocking { e2eRule.preferencesRepository.aiDetectorSettingsFlow.first() }
        assertTrue(initial.isContinuousLiveEnabled)
        assertEquals(AiScanCadenceMode.BALANCED_LIVE, initial.cadenceMode)
        assertEquals(65, initial.minConfidencePercent)
        assertEquals(5, initial.maxLabelsOnScreen)

        // Open consolidated Optical & AI Tuning bottom sheet
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TUNING_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_TUNING_SHEET).fetchSemanticsNodes().isNotEmpty()
        }

        // 1. Toggle Continuous Live AI switch OFF
        composeRule.onNodeWithTag(UiTestTags.SCANNER_AI_LIVE_SWITCH).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { !e2eRule.preferencesRepository.aiDetectorSettingsFlow.first().isContinuousLiveEnabled }
        }

        // 2. Select RAPID_SWEEP scan cadence
        composeRule.onNodeWithTag(UiTestTags.scannerAiCadence("RAPID_SWEEP")).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                e2eRule.preferencesRepository.aiDetectorSettingsFlow.first().cadenceMode == AiScanCadenceMode.RAPID_SWEEP
            }
        }

        // 3. Adjust Min Confidence slider to 80% via SetProgress semantics action
        composeRule.onNodeWithTag(UiTestTags.SCANNER_AI_CONFIDENCE_SLIDER)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> setProgress(80f) }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { e2eRule.preferencesRepository.aiDetectorSettingsFlow.first().minConfidencePercent == 80 }
        }

        // 4. Select Max On-Screen Labels = 8
        composeRule.onNodeWithTag(UiTestTags.scannerAiMaxLabels(8)).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { e2eRule.preferencesRepository.aiDetectorSettingsFlow.first().maxLabelsOnScreen == 8 }
        }

        // 5. Reset Defaults restores every AI tuning setting cleanly in DataStore
        composeRule.onNodeWithTag(UiTestTags.SCANNER_AI_RESET_DEFAULTS_BTN).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            val reset = runBlocking { e2eRule.preferencesRepository.aiDetectorSettingsFlow.first() }
            reset.isContinuousLiveEnabled &&
                reset.cadenceMode == AiScanCadenceMode.BALANCED_LIVE &&
                reset.minConfidencePercent == 65 &&
                reset.maxLabelsOnScreen == 5
        }
    }

    /**
     * E2E-T3-35 (`F18×F2`): Offline LocalGuest cold launch sequences 3-step `FieldGuideSheet`
     * BEFORE camera permission prompt (Step 1 preset stays in tour; permission gate activates after).
     */
    @Test
    fun e2e_t3_35() {
        // Fresh offline LocalGuest launch opens FieldGuideSheet first
        assertFalse(FirebaseBootstrap.isConfigured(e2eRule.app))
        assertEquals(SessionState.LocalGuest, e2eRule.authRepo.sessionState.value)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("onboarding_scrim").assertIsDisplayed()

        // Revoke CAMERA permission while onboarding is active -> permission gate stays suppressed behind FieldGuideSheet
        E2eHardwareShadows.denyPermissions(e2eRule.app, Manifest.permission.CAMERA)
        E2eHardwareShadows.dispatchPauseAndResume(composeRule.activityRule.scenario)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3", substring = true)
        composeRule.onNodeWithText("Finish the brief Field Guide first", substring = true).assertExists()

        // Step 1 "Try-It" IR preset applies WITHOUT prematurely abandoning Steps 2 & 3
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_PRESET_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_PRESET_BTN)
            .assertTextContains("IR Preset Armed", substring = true)

        // Complete Steps 1 -> 2 -> 3 -> Start Inspecting
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 2 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 3 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_DONE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(runBlocking { e2eRule.preferencesRepository.preferencesFlow.first().hasCompletedOnboarding })

        // Camera permission gate now surfaces cleanly AFTER onboarding finishes and recovers on ON_RESUME
        composeRule.onNodeWithTag(UiTestTags.SCANNER_PERMISSION_GATE).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_GRANT_PERMISSION_BTN).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_OPEN_SETTINGS_BTN).assertIsDisplayed()
        composeRule.onNodeWithText("Grant camera permission", substring = true).assertIsDisplayed()

        E2eHardwareShadows.grantPermissions(e2eRule.app, Manifest.permission.CAMERA)
        E2eHardwareShadows.dispatchPauseAndResume(composeRule.activityRule.scenario)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_PERMISSION_GATE).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
    }

    /**
     * E2E-T3-36 (`F20×F9`): Reports screen PDF Export Dialog rejects blank passphrase
     * (`PDF_EXPORT_ERROR`) then generates AES-256 encrypted PDF (`PDF_EXPORT_READY`) verified
     * by real iText7 decryption.
     */
    @Test
    fun e2e_t3_36() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)

        val reportsDir = File(e2eRule.app.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR)
        reportsDir.listFiles()?.forEach { it.delete() }

        runBlocking {
            e2eRule.scanLogStore.createLog(
                SessionState.LOCAL_GUEST_OWNER_ID,
                ScanLog.create(
                    id = "ui_pdf_log_36",
                    userId = SessionState.LOCAL_GUEST_OWNER_ID,
                    title = "Hallway Smoke Alarm IR",
                    detectionType = DetectionType.OPTICAL_IR,
                    threatLevel = ThreatLevel.HIGH,
                    roomLocation = "Hallway",
                    peakMagnitudeUt = null,
                    signalStrengthDbm = null,
                    macOrBssid = null
                )
            ).getOrThrow()
        }

        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isEmpty()
        }

        // Open PDF Export dialog and submit blank passphrase -> MUST reject with PDF_EXPORT_ERROR
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EXPORT_PDF_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.PDF_CONFIRM_BTN).performClick()

        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_ERROR).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag(UiTestTags.PDF_EXPORT_READY).fetchSemanticsNodes().isEmpty())

        // Enter explicit AES-256 passphrase and retry -> transitions to PDF_EXPORT_READY
        composeRule.onNodeWithTag(UiTestTags.PDF_PASSPHRASE_INPUT).performTextInput("PairwiseUi#36!")
        composeRule.onNodeWithTag(UiTestTags.PDF_RETRY_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.PDF_EXPORT_READY).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_READY).assertIsDisplayed()
        composeRule.onNodeWithText("AES-256 Encrypted PDF Ready", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.PDF_SHARE_BTN).assertIsDisplayed()

        // Cryptographic verification of the exported file via real iText7 PdfReader
        val exportedPdf = reportsDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("pdf", ignoreCase = true) }
            ?.maxByOrNull { it.lastModified() }
        assertNotNull("Expected generated AES-256 PDF in audit_reports cache directory", exportedPdf)
        E2ePdfOracle.assertJcaPriority1NotHijacked()
        E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(exportedPdf!!)
        val pdfText = E2ePdfOracle.extractPdfText(exportedPdf, "PairwiseUi#36!")
        assertTrue("Exported PDF must contain Room finding title", pdfText.contains("Hallway Smoke Alarm IR"))
        E2ePdfOracle.assertNoFabricatedTelemetry(pdfText)
    }

    /**
     * E2E-T3-37 (`F20×F3`): Settings Account Card displays LocalGuest offline status and
     * authenticated Sign-Out `ConfirmDialog` Cancel vs Accept.
     */
    @Test
    fun e2e_t3_37() {
        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()

        // 1. Offline LocalGuest status on Settings Account Card
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_ACCOUNT_CARD).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_CLOUD_STATUS_TEXT)
            .performScrollTo()
            .assertTextContains("Local Guest Mode", substring = true)
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_CLOUD_STATUS_TEXT)
            .assertTextContains("Offline-Only", substring = true)
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).performScrollTo().assertIsDisplayed()

        // 2. Sign in as authenticated user Alice via Account Card button
        e2eRule.authRepo.cloudAvailable = true
        e2eRule.authRepo.nextSignInUser = SessionState.Authenticated(
            uid = "alice_123",
            email = "alice@camerascout.test",
            displayName = "Alice Auditor"
        )
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_CLOUD_STATUS_TEXT)
            .performScrollTo()
            .assertTextContains("alice@camerascout.test", substring = true)

        // 3. Sign-Out ConfirmDialog: Cancel keeps user signed in
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_TITLE)
            .assertTextContains("Sign Out", substring = true)
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(e2eRule.authRepo.sessionState.value is SessionState.Authenticated)
        assertEquals(0, e2eRule.authRepo.signOutInvocations)

        // 4. Sign-Out ConfirmDialog: Accept cleanly switches back to LocalGuest
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_ACCEPT).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(SessionState.LocalGuest, e2eRule.authRepo.sessionState.value)
        assertEquals(1, e2eRule.authRepo.signOutInvocations)
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_CLOUD_STATUS_TEXT)
            .performScrollTo()
            .assertTextContains("Local Guest Mode", substring = true)
    }
}
