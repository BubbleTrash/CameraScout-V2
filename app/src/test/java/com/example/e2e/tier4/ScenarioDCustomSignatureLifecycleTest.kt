package com.example.e2e.tier4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.MainActivity
import com.example.data.auth.SessionState
import com.example.data.local.DeviceSignatureCategory
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.e2e.harness.CameraScoutE2eRule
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
import org.robolectric.annotation.Config

/**
 * **E2E-T4-04 (Scenario D):** Custom Signature Creation -> "Scan For This" -> Evidence Resolution Lifecycle.
 *
 * Exercises F4, F6, F18, F20 end-to-end: Signatures Vault -> create custom `NETWORK_INFRASTRUCTURE`
 * & `SMART_HOME_SENSOR` entries -> search `"Rogue PoE"` + reset via `sig_search_clear` -> category
 * bulk Mute/Enable -> `"Scan For This"` deep-link to `nav_tab_scan` -> log anomaly with
 * `signalStrengthDbm = null` -> Reports escalate `HIGH -> CRITICAL` -> mark `RESOLVED` (Privacy
 * Posture returns to `100/100`) -> delete Cancel (retained) -> delete Confirm (removed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioDCustomSignatureLifecycleTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        cloudAvailable = false
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioD_customSignatureCreationScanForThisAndEvidenceResolutionLifecycle() {
        val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID

        // 1. Open Signatures Vault and ensure built-in catalog is seeded
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).performClick()
        runBlocking {
            e2eRule.deviceSignatureStore.observeAll(guestOwner).first { it.isNotEmpty() }
        }

        // 2. Create custom NETWORK_INFRASTRUCTURE signature via UI editor dialog
        composeRule.onNodeWithTag(UiTestTags.SIG_ADD_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SIG_NAME_INPUT).performTextInput("Rogue PoE Injector Tap")
        composeRule.onNodeWithTag(UiTestTags.sigEditorCategory(DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.name))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.sigEditorThreat(ThreatLevel.HIGH.name))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_APPEARANCE_INPUT)
            .performScrollTo()
            .performTextInput("Inline Ethernet PoE splitter tap")
        composeRule.onNodeWithTag(UiTestTags.SIG_WIRELESS_INPUT)
            .performScrollTo()
            .performTextInput("RoguePoE OUI 00:1A:2B")
        composeRule.onNodeWithTag(UiTestTags.SIG_SAVE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SIG_EDITOR_DIALOG).fetchSemanticsNodes().isEmpty()
        }

        // 3. Create custom SMART_HOME_SENSOR signature via UI editor dialog
        composeRule.onNodeWithTag(UiTestTags.SIG_ADD_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SIG_NAME_INPUT).performTextInput("Covert PIR Wall Sensor")
        composeRule.onNodeWithTag(UiTestTags.sigEditorCategory(DeviceSignatureCategory.SMART_HOME_SENSOR.name))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_SAVE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SIG_EDITOR_DIALOG).fetchSemanticsNodes().isEmpty()
        }

        // Read actual generated IDs dynamically from Room (never hardcoding random UUIDs)
        val allSigs = runBlocking {
            e2eRule.deviceSignatureStore.observeAll(guestOwner).first { list ->
                list.any { it.name == "Rogue PoE Injector Tap" } &&
                    list.any { it.name == "Covert PIR Wall Sensor" }
            }
        }
        val poeSig = allSigs.first { it.name == "Rogue PoE Injector Tap" }
        val pirSig = allSigs.first { it.name == "Covert PIR Wall Sensor" }
        assertEquals(DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.name, poeSig.category)
        assertEquals(DeviceSignatureCategory.SMART_HOME_SENSOR.name, pirSig.category)
        assertTrue(poeSig.isCustomUserEntry && pirSig.isCustomUserEntry)

        // 4. Search "Rogue PoE" and reset cleanly via SIG_SEARCH_CLEAR
        composeRule.onNodeWithTag(UiTestTags.SIG_SEARCH_INPUT).performTextInput("Rogue PoE")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.sigCard(poeSig.id)).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag(UiTestTags.sigCard(pirSig.id)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.SIG_SEARCH_CLEAR).assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SIG_SEARCH_CLEAR).fetchSemanticsNodes().isEmpty()
        }

        // 5. Filter NETWORK_INFRASTRUCTURE and exercise category bulk Mute -> Enable
        composeRule.onNodeWithTag(UiTestTags.sigCategory(DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.name))
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.sigCard(poeSig.id)).fetchSemanticsNodes().isNotEmpty()
        }

        // Bulk Mute all NETWORK_INFRASTRUCTURE signatures
        composeRule.onNodeWithTag(UiTestTags.SIG_BULK_TOGGLE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                val netSigs = e2eRule.deviceSignatureStore.observeAll(guestOwner).first()
                    .filter { it.category == DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.name }
                netSigs.isNotEmpty() && netSigs.all { !it.isActiveInDetector }
            }
        }

        // Bulk Re-Enable all NETWORK_INFRASTRUCTURE signatures
        composeRule.onNodeWithTag(UiTestTags.SIG_BULK_TOGGLE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                val netSigs = e2eRule.deviceSignatureStore.observeAll(guestOwner).first()
                    .filter { it.category == DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.name }
                netSigs.isNotEmpty() && netSigs.all { it.isActiveInDetector }
            }
        }

        // 6. Tap "Scan For This" on custom PoE signature -> deep-links to Scanner with target focus
        composeRule.onNodeWithTag(UiTestTags.SIG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.sigCard(poeSig.id)))
        composeRule.onNodeWithTag(UiTestTags.sigScanFor(poeSig.id)).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_VIEWPORT).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            "Deep-link must focus scanner on chosen custom signature",
            poeSig.id,
            e2eRule.container.focusedScanSignature.value?.id
        )

        // 7. Log anomaly from Scanner and verify strictly honest null RF telemetry (signalStrengthDbm == null)
        composeRule.onNodeWithTag(UiTestTags.SCANNER_SAVE_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner).isNotEmpty() }
        }
        val loggedFinding = runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner).first() }
        assertNull("Optical/scanner log must never fabricate signalStrengthDbm", loggedFinding.measuredSignalStrengthDbm)
        assertNull("Resolved signalStrengthDbm must be null", loggedFinding.resolvedSignalStrengthDbm)

        // Set initial severity to HIGH (representing confirmed anomaly prior to escalation)
        runBlocking {
            assertTrue(
                e2eRule.scanLogStore.updateLog(
                    ownerUserId = guestOwner,
                    logId = loggedFinding.id,
                    status = ScanLogStatus.ACTIVE,
                    threatLevel = ThreatLevel.HIGH,
                    roomLocation = loggedFinding.roomLocation,
                    notes = "Initial HIGH anomaly on Rogue PoE tap"
                ).isSuccess
            )
        }

        // 8. Open Reports tab -> verify HIGH score (82/100), escalate HIGH -> CRITICAL (72/100)
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.reportsLogCard(loggedFinding.id)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("82/100", substring = true)

        composeRule.onNodeWithTag(UiTestTags.reportsLogEdit(loggedFinding.id)).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.reportsEditorThreat(ThreatLevel.CRITICAL.name))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_SAVE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner)
                    .firstOrNull { it.id == loggedFinding.id }?.threatLevelEnum == ThreatLevel.CRITICAL
            }
        }
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("72/100", substring = true)

        // 9. Mark RESOLVED -> verify Privacy Posture returns to 100/100
        composeRule.onNodeWithTag(UiTestTags.reportsLogResolve(loggedFinding.id)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner)
                    .firstOrNull { it.id == loggedFinding.id }?.statusEnum == ScanLogStatus.RESOLVED
            }
        }
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("100/100", substring = true)

        // 10. Delete Cancel -> log retained; Delete Confirm -> log permanently removed
        composeRule.onNodeWithTag(UiTestTags.reportsLogDelete(loggedFinding.id)).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty()
        }
        assertFalse(
            "Canceling delete must retain the audit finding in Room",
            runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner) }.none { it.id == loggedFinding.id }
        )

        composeRule.onNodeWithTag(UiTestTags.reportsLogDelete(loggedFinding.id)).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_ACCEPT).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "Confirming delete must remove the audit finding from Room",
            runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner) }.isEmpty()
        )
    }
}
