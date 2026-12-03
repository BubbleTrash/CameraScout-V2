package com.example.e2e.tier4

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.MainActivity
import com.example.data.auth.SessionState
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.example.data.pdf.PdfGenerationService
import com.example.data.pdf.PdfPassphrasePolicy
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2ePdfOracle
import com.example.ui.UiTestTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * **E2E-T4-01 (Scenario A):** Offline Zero-Signal Encrypted Legal Dossier Export.
 *
 * Exercises F2, F4, F8, F9 end-to-end: cold launch in offline `LocalGuest` mode -> record 4
 * multi-modality findings -> reject blank PDF passphrase -> export AES-256 PDF with
 * `"LegalAudit#418!"` -> decrypt via real iText7 `PdfReader` -> verify 4 wrong/legacy hardcoded
 * passphrases throw `BadPasswordException` -> verify zero `-50 dBm`/`-48 dBm` telemetry fabrication ->
 * verify SHA-256 payload attestation is passphrase-invariant -> verify `FileProvider` `content://`
 * URI + `ClipData` share intent -> verify JVM JCA priority-1 slot is never hijacked by BouncyCastle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioAOfflineLegalDossierTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        cloudAvailable = false
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioA_offlineZeroSignalEncryptedLegalDossierExport() {
        // 1. Cold launch offline without google-services.json lands directly in LocalGuest (zero auth gate)
        assertEquals(SessionState.LocalGuest, e2eRule.authRepo.sessionState.value)
        assertFalse("Offline zero-signal run must not require cloud availability", e2eRule.authRepo.isCloudAvailable)
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()

        // 2. Record 4 multi-modality scan logs (OPTICAL_IR, MAGNETIC_EMF, RF_WIRELESS, PROXIMITY_SONAR)
        //    with strictly honest nullable telemetry (zero fabricated -50 dBm / -48 dBm / 0.0 uT)
        val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID
        val fourLogs = listOf(
            ScanLog.create(
                id = "scenario_a_ir",
                userId = guestOwner,
                title = "850nm Smoke Alarm IR Emitter",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Suite Zürich — 402",
                sensorSummary = "850nm clipped core with unsaturated magenta halo",
                aiAnalysis = "Hidden lens aperture behind ceiling smoke alarm vent.",
                confidenceScore = 95,
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null,
                notes = "Confirmed optically offline.",
                createdAtEpochMs = e2eRule.clock.wallTimeMs()
            ),
            ScanLog.create(
                id = "scenario_a_mag",
                userId = guestOwner,
                title = "Neodymium Chassis Mount",
                detectionType = DetectionType.MAGNETIC_EMF,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Suite Zürich — 402",
                sensorSummary = "Steady DC dipole +64.2 µT over baseline",
                aiAnalysis = "Concealed magnetic mount inside nightstand backplate.",
                confidenceScore = 88,
                peakMagnitudeUt = 112.4,
                signalStrengthDbm = null,
                macOrBssid = null,
                notes = "Rotation-compensated magnetometer hit.",
                createdAtEpochMs = e2eRule.clock.wallTimeMs() + 1_000L
            ),
            ScanLog.create(
                id = "scenario_a_rf",
                userId = guestOwner,
                title = "Hikvision Hidden Wi-Fi Camera",
                detectionType = DetectionType.RF_WIRELESS,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Suite Zürich — 402",
                sensorSummary = "Hikvision OUI C0:56:E3 • 2437 MHz",
                aiAnalysis = "Close-range IP camera AP active in room.",
                confidenceScore = 93,
                peakMagnitudeUt = null,
                signalStrengthDbm = -46,
                macOrBssid = "C0:56:E3:AA:BB:CC",
                notes = "Discovered during bounded 8s RF sweep.",
                createdAtEpochMs = e2eRule.clock.wallTimeMs() + 2_000L
            ),
            ScanLog.create(
                id = "scenario_a_sonar",
                userId = guestOwner,
                title = "19.6 kHz Ultrasonic Beacon",
                detectionType = DetectionType.PROXIMITY_SONAR,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Suite Zürich — 402",
                sensorSummary = "Passive 19.6 kHz CW energy -14.2 dBFS",
                aiAnalysis = "External ultrasonic telemetry emitter inside wall cavity.",
                confidenceScore = 86,
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null,
                notes = "Detected in silent PASSIVE_LISTEN mode.",
                createdAtEpochMs = e2eRule.clock.wallTimeMs() + 3_000L
            )
        )
        runBlocking {
            fourLogs.forEach { log ->
                assertTrue(e2eRule.scanLogStore.createLog(guestOwner, log).isSuccess)
            }
        }

        // 3. Navigate to Reports tab and verify all 4 logs + Privacy Posture index (100 - 28*2 - 18*2 = 8)
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag(UiTestTags.reportsLogCard("scenario_a_sonar")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("8/100", substring = true)
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(androidx.compose.ui.test.hasTestTag(UiTestTags.reportsLogCard("scenario_a_ir")))
        composeRule.onNodeWithTag(UiTestTags.reportsLogCard("scenario_a_ir")).assertIsDisplayed()

        // 4. Open PDF Export dialog and verify blank passphrase is rejected (zero silent hardcoded fallback)
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(androidx.compose.ui.test.hasTestTag(UiTestTags.REPORTS_EXPORT_PDF_BTN))
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EXPORT_PDF_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.PDF_CONFIRM_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_ERROR).assertIsDisplayed()

        // 5. Enter explicit AES-256 passphrase "LegalAudit#418!" and export via UI -> transitions to Ready
        composeRule.onNodeWithTag(UiTestTags.PDF_PASSPHRASE_INPUT).performTextInput("LegalAudit#418!")
        composeRule.onNodeWithTag(UiTestTags.PDF_RETRY_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.PDF_EXPORT_READY).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_READY).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.PDF_SHARE_BTN).assertIsDisplayed()

        // 6. Locate the exported encrypted PDF written by the UI workflow and verify with real iText7 PdfReader
        val reportsDir = File(e2eRule.app.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR)
        val uiExportedPdf = reportsDir.listFiles { f -> f.isFile && f.extension == "pdf" }
            ?.maxByOrNull { it.lastModified() }
        assertNotNull("Expected exported AES-256 PDF file in cacheDir/audit_reports", uiExportedPdf)
        assertTrue("Exported PDF must be non-empty", uiExportedPdf!!.length() > 500L)

        // Decrypt with real iText7 PdfReader using "LegalAudit#418!"
        val decryptedText = E2ePdfOracle.extractPdfText(uiExportedPdf, "LegalAudit#418!")
        assertTrue("Decrypted PDF must contain OPTICAL_IR finding", decryptedText.contains("850nm Smoke Alarm IR Emitter"))
        assertTrue("Decrypted PDF must contain MAGNETIC_EMF finding", decryptedText.contains("Neodymium Chassis Mount"))
        assertTrue("Decrypted PDF must contain RF_WIRELESS finding", decryptedText.contains("Hikvision Hidden Wi-Fi Camera"))
        assertTrue("Decrypted PDF must contain PROXIMITY_SONAR finding", decryptedText.contains("19.6 kHz Ultrasonic Beacon"))
        assertTrue("Decrypted PDF must preserve Unicode facility name", decryptedText.contains("Zürich"))
        assertTrue("Decrypted PDF must contain measured magnetic flux", decryptedText.contains("112.4"))
        assertTrue("Decrypted PDF must contain measured RF RSSI", decryptedText.contains("-46 dBm"))
        assertTrue("Decrypted PDF must contain measured MAC OUI", decryptedText.contains("C0:56:E3:AA:BB:CC"))

        // Zero fabricated telemetry anywhere in the legal dossier
        E2ePdfOracle.assertNoFabricatedTelemetry(decryptedText)
        assertFalse("PDF must NEVER fabricate '0.0 µT' for non-magnetic logs", decryptedText.contains("0.0 µT"))

        // 7. Verify all 4 wrong / blank / legacy hardcoded passphrases throw BadPasswordException
        E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(uiExportedPdf)

        // 8. Verify SHA-256 attestation digest is strictly passphrase-invariant (zero offline password oracle)
        val persistedLogs = runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(guestOwner) }
        val exportPrimary = runBlocking {
            e2eRule.container.pdfExporter.exportAuditPdf(
                logs = persistedLogs,
                roomName = "Suite Zürich — 402",
                passphrasePolicy = PdfPassphrasePolicy.Encrypted("LegalAudit#418!"),
                auditorLabel = "Local Guest Inspector"
            ).getOrThrow()
        }
        val exportAltPass = runBlocking {
            e2eRule.container.pdfExporter.exportAuditPdf(
                logs = persistedLogs,
                roomName = "Suite Zürich — 402",
                passphrasePolicy = PdfPassphrasePolicy.Encrypted("SecondDossierKey#902!"),
                auditorLabel = "Local Guest Inspector"
            ).getOrThrow()
        }
        val exportPlain = runBlocking {
            e2eRule.container.pdfExporter.exportAuditPdf(
                logs = persistedLogs,
                roomName = "Suite Zürich — 402",
                passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
                auditorLabel = "Local Guest Inspector"
            ).getOrThrow()
        }
        assertEquals(
            "SHA-256 attestation must be identical across different AES-256 passphrases",
            exportPrimary.sha256Fingerprint,
            exportAltPass.sha256Fingerprint
        )
        assertEquals(
            "SHA-256 attestation must be identical between encrypted and unencrypted exports",
            exportPrimary.sha256Fingerprint,
            exportPlain.sha256Fingerprint
        )

        // 9. Verify FileProvider content:// URI + ClipData + FLAG_GRANT_READ_URI_PERMISSION on share intent
        assertEquals("content", exportPrimary.pdfUri.scheme)
        val shareChooser = e2eRule.container.pdfExporter.createShareIntent(exportPrimary)
        assertEquals(Intent.ACTION_CHOOSER, shareChooser.action)
        assertTrue((shareChooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertNotNull("Chooser intent must attach ClipData", shareChooser.clipData)
        @Suppress("DEPRECATION")
        val targetSendIntent = shareChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull("Chooser must wrap ACTION_SEND intent", targetSendIntent)
        E2ePdfOracle.assertSafeFileProviderShareIntent(targetSendIntent!!, e2eRule.app.packageName)

        // Click UI Share button and verify activity launch dispatches chooser cleanly
        shadowOf(e2eRule.app).clearNextStartedActivities()
        composeRule.onNodeWithTag(UiTestTags.PDF_SHARE_BTN).performClick()
        val launchedShare = shadowOf(e2eRule.app).nextStartedActivity
        assertNotNull("Tapping Share PDF must launch Android share chooser", launchedShare)
        assertEquals(Intent.ACTION_CHOOSER, launchedShare.action)

        // 10. Verify JCA priority-1 slot 0 was NEVER hijacked by BouncyCastleProvider
        E2ePdfOracle.assertJcaPriority1NotHijacked()
    }
}
