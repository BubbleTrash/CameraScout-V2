package com.example.e2e.tier4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.example.MainActivity
import com.example.data.auth.SessionState
import com.example.data.model.DetectionType
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eComposeAssertions
import com.example.ui.UiTestTags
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * **E2E-T4-12 (Scenario L):** First-Time User End-to-End Discovery Tour & Adaptive Tablet Audit.
 *
 * Exercises F2, F3, F4, F8, F18, F20 on a `w840dp-h1280dp-xhdpi` tablet fresh install
 * (`hasCompletedOnboarding = false`, `CAMERA` denied): `onboarding_sheet` + `onboarding_scrim`
 * block touch pass-through & suppress premature permission prompts -> Step 1 "Try-It" preset keeps
 * tour on Step 1 -> finish all 3 steps -> `CAMERA` gate sequences cleanly AFTER onboarding ->
 * verify vertical leading `NavigationRail` -> create manual finding with explicit modality/threat/
 * status pickers -> verify Safety Locator has NO `"San Francisco"` default -> test Sign-Out
 * `ConfirmDialog` Cancel vs Accept.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w840dp-h1280dp-xhdpi")
class ScenarioLFirstTimeDiscoveryTabletTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = false,
        completeOnboardingOnStart = false,
        cloudAvailable = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioL_firstTimeUserDiscoveryTourAndAdaptiveTabletAudit() {
        val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID

        // 1. Fresh install on w840dp tablet: FieldGuideSheet + touch-blocking scrim appear first
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("onboarding_scrim").assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR)
            .assertTextContains("Step 1 of 3", substring = true)

        // Verify onboarding_scrim absorbs stray taps (zero touch pass-through, zero premature permission prompt)
        shadowOf(e2eRule.app).clearNextStartedActivities()
        composeRule.onNodeWithTag("onboarding_scrim").performTouchInput { click() }
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR)
            .assertTextContains("Step 1 of 3", substring = true)
        assertNull(
            "No premature permission prompt or external Activity may launch while onboarding_sheet is open",
            shadowOf(e2eRule.app).nextStartedActivity
        )

        // 2. Tap Step 1 "Try-It" preset -> applies preset WITHOUT abandoning Step 1 / Steps 2 & 3!
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_PRESET_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR)
            .assertTextContains("Step 1 of 3", substring = true)

        // 3. Complete all 3 FieldGuideSheet steps cleanly
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR)
            .assertTextContains("Step 2 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR)
            .assertTextContains("Step 3 of 3", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_DONE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(
            "Completing onboarding must persist hasCompletedOnboarding = true",
            runBlocking { e2eRule.preferencesRepository.preferencesFlow.first().hasCompletedOnboarding }
        )

        // 4. CAMERA permission gate sequences cleanly AFTER onboarding + vertical leading NavigationRail on w840dp
        composeRule.onNodeWithTag(UiTestTags.SCANNER_PERMISSION_GATE).assertIsDisplayed()
        E2eComposeAssertions.assertLeadingNavigationRail(composeRule)

        // 5. Traverse NavigationRail to Reports -> create manual finding with explicit modality/threat/status pickers
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE)
            .assertTextContains("100/100", substring = true)

        composeRule.onNodeWithTag(UiTestTags.REPORTS_ADD_MANUAL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_TITLE_INPUT)
            .performTextInput("Clock Radio Lens Cavity")
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_ROOM_INPUT).performTextClearance()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_ROOM_INPUT)
            .performTextInput("Executive Suite 804")
        composeRule.onNodeWithTag(UiTestTags.reportsEditorType(DetectionType.LENS_GLINT.name))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.reportsEditorThreat(ThreatLevel.HIGH.name))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.reportsEditorStatus(ScanLogStatus.ACTIVE.name))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_NOTES_INPUT)
            .performScrollTo()
            .performTextInput("Circular glass optic behind tinted bedside clock faceplate")
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_SAVE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EDITOR_DIALOG).fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE)
            .assertTextContains("82/100", substring = true)

        val persisted = runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner) }
        assertEquals(1, persisted.size)
        val createdLog = persisted.first()
        assertEquals("Clock Radio Lens Cavity", createdLog.title)
        assertEquals("Executive Suite 804", createdLog.roomLocation)
        assertEquals(DetectionType.LENS_GLINT, createdLog.detectionTypeEnum)
        assertEquals(ThreatLevel.HIGH, createdLog.threatLevelEnum)
        assertEquals(ScanLogStatus.ACTIVE, createdLog.statusEnum)
        assertNull("Manual finding must not fabricate signalStrengthDbm", createdLog.resolvedSignalStrengthDbm)

        // 6. Verify Safety Locator has NO hardcoded "San Francisco" default
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.REPORTS_LOCATOR_INPUT))
        val locatorSemantics = composeRule.onNodeWithTag(UiTestTags.REPORTS_LOCATOR_INPUT)
            .fetchSemanticsNode()
            .config
            .toString()
        assertFalse(
            "Safety Locator MUST NOT prefill hardcoded 'San Francisco' default",
            locatorSemantics.contains("San Francisco", ignoreCase = true)
        )

        // 7. Sign in and test Sign-Out ConfirmDialog Cancel vs Accept
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.authRepo.sessionState.value is SessionState.Authenticated &&
                composeRule.onAllNodesWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).fetchSemanticsNodes().isNotEmpty()
        }

        // Cancel Sign-Out -> remains signed in
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(
            "Cancel on Sign-Out ConfirmDialog must preserve authenticated session",
            e2eRule.authRepo.sessionState.value is SessionState.Authenticated
        )

        // Accept Sign-Out -> returns cleanly to LocalGuest
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_ACCEPT).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.authRepo.sessionState.value == SessionState.LocalGuest &&
                composeRule.onAllNodesWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(SessionState.LocalGuest, e2eRule.authRepo.sessionState.value)
    }
}
