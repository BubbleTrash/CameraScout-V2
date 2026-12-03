package com.example.e2e.tier4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.MainActivity
import com.example.data.auth.SessionState
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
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
 * **E2E-T4-02 (Scenario B):** Multi-Account Privacy Isolation & Sign-Out Cleanup.
 *
 * Exercises F3, F4, F5, F6, F7, F20 end-to-end: LocalGuest baseline -> User A (`alice_123`) sign-in
 * + private logs/custom signatures + active cloud listeners & sensors -> Sign-Out Cancel retains
 * session -> Sign-Out Confirm returns to `LocalGuest`, cancels all Alice cloud listeners (`0`),
 * pauses sensors/sonar, clears ViewModels -> User B (`bob_456`) sign-in + full sync -> verifies
 * **0** Alice logs/signatures are visible to Bob or uploaded to Bob's cloud collections.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioBMultiAccountIsolationTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        cloudAvailable = true,
        useFakeSonarPort = true,
        registerShadowSensors = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioB_multiAccountPrivacyIsolationAndSignOutCleanup() {
        val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID
        val aliceUid = "alice_123"
        val bobUid = "bob_456"

        // 1. Create LocalGuest baseline log and confirm zero cloud sync for guest records
        val guestLog = ScanLog.create(
            id = "guest_baseline_01",
            userId = guestOwner,
            title = "Guest Baseline Room Sweep",
            detectionType = DetectionType.MANUAL_INSPECTION,
            threatLevel = ThreatLevel.LOW,
            roomLocation = "Lobby Desk",
            notes = "Baseline offline guest record",
            createdAtEpochMs = e2eRule.clock.wallTimeMs()
        )
        runBlocking {
            assertTrue(e2eRule.scanLogStore.createLog(guestOwner, guestLog).isSuccess)
        }

        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.reportsLogCard(guestLog.id)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "LocalGuest data must NEVER sync to cloud",
            e2eRule.scanLogCloudPort.upsertedByUser.isEmpty()
        )

        // 2. Sign in as Alice (alice_123) via Settings UI
        e2eRule.authRepo.nextSignInUser = SessionState.Authenticated(
            uid = aliceUid,
            email = "alice@camerascout.test",
            displayName = "Alice Auditor"
        )
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.authRepo.sessionState.value is SessionState.Authenticated &&
                (e2eRule.authRepo.sessionState.value as SessionState.Authenticated).uid == aliceUid &&
                e2eRule.scanLogCloudPort.activeSubscriptions.get() >= 1 &&
                e2eRule.signatureCloudPort.activeSubscriptions.get() >= 1
        }
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).performScrollTo().assertIsDisplayed()

        // 3. Create Alice's private scan log & custom signature, plus arm sensors/sonar/wireless
        val aliceLog = ScanLog.create(
            id = "alice_private_log_01",
            userId = aliceUid,
            title = "Alice Confidential Bedroom Pinpoint",
            detectionType = DetectionType.OPTICAL_IR,
            threatLevel = ThreatLevel.CRITICAL,
            roomLocation = "Alice Suite 12B",
            notes = "Private evidence belonging strictly to Alice",
            createdAtEpochMs = e2eRule.clock.wallTimeMs() + 500L
        )
        val aliceSig = DeviceSignatureEntity(
            id = "custom_alice_sig_01",
            name = "Alice Custom Concealed Bug",
            category = DeviceSignatureCategory.HIDDEN_CAMERA.name,
            threatLevel = ThreatLevel.CRITICAL.name,
            cameraAppearance = "Recessed matte lens behind mirror frame",
            irCameraLook = "940nm dim glow",
            glintCameraLook = "Circular retro-glint",
            shapeGeometry = "CIRCULAR_APERTURE_DOME",
            aspectRatioMin = 0.7f,
            aspectRatioMax = 1.3f,
            hasDarkApertureCore = true,
            emitsNearIr = true,
            hasRetroReflectiveGlint = true,
            expectedMagneticMinUt = 60f,
            expectedMagneticMaxUt = 160f,
            acRippleExpected = true,
            wirelessSignatureHint = "AlicePrivateOUI",
            commonConcealmentHosts = "Mirror Trim",
            inspectionChecklist = "Inspect trim bezel",
            isActiveInDetector = true,
            isCustomUserEntry = true,
            ownerUserId = aliceUid
        )
        runBlocking {
            assertTrue(e2eRule.scanLogStore.createLog(aliceUid, aliceLog).isSuccess)
            assertTrue(e2eRule.deviceSignatureStore.upsertCustom(aliceUid, aliceSig).isSuccess)
        }
        e2eRule.container.setFocusedScanSignature(aliceSig)

        // Verify Alice's records are visible in Alice's cloud ports and NOT mixing with guest
        assertTrue(
            "Alice log should upload under alice_123",
            e2eRule.scanLogCloudPort.upsertedByUser[aliceUid].orEmpty().any { it.id == aliceLog.id }
        )
        assertTrue(
            "Alice custom signature should upload under alice_123",
            e2eRule.signatureCloudPort.uploadedByUser[aliceUid].orEmpty().any { it.id == aliceSig.id }
        )

        // Arm active sonar and bounded wireless sweep before testing sign-out cleanup
        val fakeSonar = e2eRule.fakeSonar!!
        fakeSonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
        e2eRule.wirelessScanner.startBoundedSweep(durationMs = 8_000L, includeWifi = true, includeBle = false)
        assertEquals(UltrasonicSonarMode.ACTIVE_CHIRP, fakeSonar.sonarMode.value)
        assertTrue(e2eRule.wirelessScanner.isScanning.value)
        val pauseCountBeforeSignOut = fakeSonar.pauseOrStopCalls

        // 4. Test Sign-Out Cancel -> remains signed in as Alice with active cloud listeners
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.CONFIRM_DIALOG).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(aliceUid, (e2eRule.authRepo.sessionState.value as? SessionState.Authenticated)?.uid)
        assertTrue("Alice scan-log listener must remain active after Cancel", e2eRule.scanLogCloudPort.activeSubscriptions.get() >= 1)
        assertTrue("Alice signature listener must remain active after Cancel", e2eRule.signatureCloudPort.activeSubscriptions.get() >= 1)

        // 5. Confirm Sign-Out -> atomic return to LocalGuest, 0 active cloud listeners, hardware paused, state cleared
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_OUT_BTN).performScrollTo().performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_ACCEPT).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.authRepo.sessionState.value == SessionState.LocalGuest &&
                e2eRule.scanLogCloudPort.activeSubscriptions.get() == 0 &&
                e2eRule.signatureCloudPort.activeSubscriptions.get() == 0
        }
        assertEquals("Sign-out must cancel all scan-log cloud listeners", 0, e2eRule.scanLogCloudPort.activeSubscriptions.get())
        assertEquals("Sign-out must cancel all signature cloud listeners", 0, e2eRule.signatureCloudPort.activeSubscriptions.get())
        assertEquals("Sign-out must drop sonar to STANDBY", UltrasonicSonarMode.STANDBY, fakeSonar.sonarMode.value)
        assertTrue("Sign-out must invoke sonar onPauseOrStop()", fakeSonar.pauseOrStopCalls > pauseCountBeforeSignOut)
        assertFalse("Sign-out must stop bounded wireless sweep", e2eRule.wirelessScanner.isScanning.value)
        assertNull("Sign-out must clear focused scan signature", e2eRule.container.focusedScanSignature.value)

        // Return to Reports tab -> ViewModels were cleared & rebound to LocalGuest (Alice log invisible)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.reportsLogCard(guestLog.id)).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag(UiTestTags.reportsLogCard(aliceLog.id)).fetchSemanticsNodes().isEmpty()
        }

        // 6. Sign in as Bob (bob_456) online + run full bidirectional sync
        e2eRule.authRepo.nextSignInUser = SessionState.Authenticated(
            uid = bobUid,
            email = "bob@camerascout.test",
            displayName = "Bob Auditor"
        )
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).performScrollTo().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            (e2eRule.authRepo.sessionState.value as? SessionState.Authenticated)?.uid == bobUid &&
                e2eRule.scanLogCloudPort.activeSubscriptions.get() >= 1 &&
                e2eRule.signatureCloudPort.activeSubscriptions.get() >= 1
        }

        // Emit clean empty cloud snapshots for Bob and trigger full outbox sync
        e2eRule.scanLogCloudPort.snapshotFlowFor(bobUid).value = emptyList()
        e2eRule.signatureCloudPort.snapshotFlowFor(bobUid).value = emptyList()
        runBlocking {
            assertTrue(e2eRule.scanLogStore.syncPending(bobUid).isSuccess)
            e2eRule.deviceSignatureStore.retrySync(bobUid)
        }

        // 7. Verify strict zero cross-account leakage to Bob (local Room, UI, AND Bob's cloud collections)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK).performClick()
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "Bob's Reports UI must NOT display Alice's scan log",
            composeRule.onAllNodesWithTag(UiTestTags.reportsLogCard(aliceLog.id)).fetchSemanticsNodes().isEmpty()
        )

        val bobVisibleLogs = runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(bobUid) }
        assertTrue(
            "0 Alice logs may be visible to Bob locally (found ${bobVisibleLogs.map { it.id }})",
            bobVisibleLogs.none { it.id == aliceLog.id || it.userId == aliceUid || it.title.contains("Alice") }
        )
        assertTrue(
            "0 Alice logs may ever be uploaded to Bob's cloud collection",
            e2eRule.scanLogCloudPort.upsertedByUser[bobUid].orEmpty()
                .none { it.id == aliceLog.id || it.userId == aliceUid || it.title.contains("Alice") }
        )

        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).performClick()
        val bobVisibleSigs = runBlocking { e2eRule.deviceSignatureStore.observeAll(bobUid).first() }
        assertTrue(
            "0 Alice custom signatures may be visible to Bob locally",
            bobVisibleSigs.none { it.id == aliceSig.id || it.ownerUserId == aliceUid || it.name.contains("Alice") }
        )
        assertTrue(
            "0 Alice custom signatures may ever be uploaded to Bob's cloud collection",
            e2eRule.signatureCloudPort.uploadedByUser[bobUid].orEmpty()
                .none { it.id == aliceSig.id || it.ownerUserId == aliceUid || it.name.contains("Alice") }
        )
    }
}
