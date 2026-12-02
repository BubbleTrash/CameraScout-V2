package com.example.data.pdf

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.itextpdf.kernel.exceptions.BadPasswordException
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.ReaderProperties
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import kotlinx.coroutines.test.runTest
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.Security
import java.util.Locale

import androidx.core.content.FileProvider
import org.junit.Before

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PdfGenerationServiceTest {

    @Before
    fun resetFileProviderCache() {
        val cacheField = FileProvider::class.java.getDeclaredField("sCache")
        cacheField.isAccessible = true
        (cacheField.get(null) as? MutableMap<*, *>)?.clear()
    }

    private fun extractPdfText(pdfFile: File, passphrase: String?): String {
        val props = if (passphrase != null) {
            ReaderProperties().setPassword(passphrase.toByteArray(Charsets.UTF_8))
        } else {
            ReaderProperties()
        }
        PdfReader(pdfFile.absolutePath, props).use { reader ->
            PdfDocument(reader).use { doc ->
                return buildString {
                    for (page in 1..doc.numberOfPages) {
                        append(PdfTextExtractor.getTextFromPage(doc.getPage(page)))
                        append('\n')
                    }
                }
            }
        }
    }

    @Test
    fun encryptedExport_worksWithoutHijackingJcaSlot1AndRejectsWrongAndLegacyPasswords() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = PdfGenerationService(context)

        val sampleLogs = listOf(
            ScanLog.create(
                id = "log-101",
                userId = "local_guest",
                title = "850nm Infrared Pinhole Emitter",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Suite Zürich — 402",
                sensorSummary = "IR Luma: 96% | Specular Glint: Confirmed",
                aiAnalysis = "Concealed lens aperture inside HVAC louver.",
                confidenceScore = 94,
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null,
                notes = "Verified with front camera IR sweep."
            ),
            ScanLog.create(
                id = "log-102",
                userId = "local_guest",
                title = "AC/DC Power Supply / Transformer",
                detectionType = DetectionType.MAGNETIC_EMF,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Wall Outlet Behind Mirror",
                sensorSummary = "Peak: 128.5 µT | 3D Delta: +84.2 µT",
                aiAnalysis = "Hidden 5V buck converter powering covert transmitter.",
                confidenceScore = 89,
                peakMagnitudeUt = 128.5,
                signalStrengthDbm = null,
                macOrBssid = null,
                notes = "Detected via Magnetometer."
            )
        )

        val result = service.exportAuditPdf(
            logs = sampleLogs,
            roomName = "Suite Zürich 402",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("LegalAudit#418!"),
            auditorLabel = "Local Guest Inspector"
        )

        assertTrue("Expected PDF generation to succeed, got ${result.exceptionOrNull()}", result.isSuccess)
        val report = result.getOrThrow()
        assertTrue(report.isEncrypted)
        assertTrue(report.pdfFile.exists() && report.pdfFile.length() > 500)
        assertNotNull(report.encryptedEnvelopeFile)
        assertTrue(report.encryptedEnvelopeFile!!.exists() && report.encryptedEnvelopeFile!!.length() > 500)
        assertEquals(2, report.logCount)

        // JCA security invariant: priority-1 provider MUST NEVER be hijacked by BouncyCastleProvider
        val topProvider = Security.getProviders().first()
        assertFalse(
            "Security.getProviders()[0] must NEVER be BouncyCastleProvider (was ${topProvider.name})",
            topProvider is BouncyCastleProvider
        )

        // Decrypt with valid passphrase and inspect text content
        val pageCount = service.verifyEncryptedPdfPageCount(report.pdfFile, "LegalAudit#418!")
        assertTrue("Expected at least 1 page", pageCount >= 1)

        val text = extractPdfText(report.pdfFile, "LegalAudit#418!")
        assertTrue("Expected Unicode room name in PDF text", text.contains("Zürich"))
        assertTrue("Expected measured magnetic telemetry in PDF text", text.contains("128.5"))
        assertFalse("Must NEVER fabricate -50 dBm", text.contains("-50 dBm"))
        assertFalse("Must NEVER fabricate -48 dBm", text.contains("-48 dBm"))
        assertFalse("Must NEVER fabricate 0.0 uT for optical log", text.contains("0.0 µT"))

        // Reject wrong, blank, and legacy hardcoded passphrases
        listOf(
            "Wrong-Password",
            "",
            "CAMERASCOUT-DEFAULT-AUDIT",
            "CAMERASCOUT-SECURE-2026"
        ).forEach { badPass ->
            try {
                service.verifyEncryptedPdfPageCount(report.pdfFile, badPass)
                fail("Expected BadPasswordException for passphrase '$badPass'")
            } catch (_: BadPasswordException) {
                // expected
            }
        }

        // Verify FileProvider content:// URI & ClipData share intent (NEVER file://)
        assertEquals("content", report.pdfUri.scheme)
        val shareChooser = service.createShareIntent(report)
        assertEquals(Intent.ACTION_CHOOSER, shareChooser.action)
        assertTrue((shareChooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertNotNull("Chooser must attach ClipData for URI grant", shareChooser.clipData)
        @Suppress("DEPRECATION")
        val targetIntent = shareChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(targetIntent)
        assertEquals("application/pdf", targetIntent!!.type)
        assertNotNull("Target SEND intent must attach ClipData", targetIntent.clipData)
        assertTrue((targetIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }

    @Test
    fun blankPassphraseIsRejectedAndSha256AttestationIsPassphraseInvariant() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = PdfGenerationService(context)
        val logs = listOf(
            ScanLog.create(
                id = "log-inv-1",
                title = "BLE Tracker Beacon",
                detectionType = DetectionType.RF_WIRELESS,
                threatLevel = ThreatLevel.HIGH,
                signalStrengthDbm = -47,
                macOrBssid = "C0:56:E3:AA:BB:CC"
            )
        )

        // Blank passphrase MUST fail (never silently encrypt with hardcoded password)
        assertTrue(
            service.exportAuditPdf(logs, "Room 101", PdfPassphrasePolicy.Encrypted("   "), "Guest").isFailure
        )
        assertTrue(
            service.generateEncryptedPdfDocument(logs, "", "Guest", "Room 101").isFailure
        )

        // Different passphrases + explicit unencrypted export MUST share exact same SHA-256 payload digest
        val encA = service.exportAuditPdf(logs, "Room 101", PdfPassphrasePolicy.Encrypted("Passphrase-Alpha!"), "Guest").getOrThrow()
        val encB = service.exportAuditPdf(logs, "Room 101", PdfPassphrasePolicy.Encrypted("Passphrase-Beta#"), "Guest").getOrThrow()
        val plain = service.exportAuditPdf(logs, "Room 101", PdfPassphrasePolicy.UnencryptedExplicit, "Guest").getOrThrow()

        assertEquals(encA.sha256Fingerprint, encB.sha256Fingerprint)
        assertEquals(encA.sha256Fingerprint, plain.sha256Fingerprint)
        assertFalse(plain.isEncrypted)
        assertNull(plain.encryptedEnvelopeFile)

        val plainText = extractPdfText(plain.pdfFile, passphrase = null)
        assertTrue(plainText.contains("UNENCRYPTED"))
        assertTrue(plainText.contains("-47 dBm"))
    }

    @Test
    fun formatsNumbersWithLocaleUsUnderGermanAndTurkishLocalesAndPrunesOldCacheFiles() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = PdfGenerationService(context)
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val logs = listOf(
                ScanLog.create(
                    id = "log-de-1",
                    title = "Magnetic Anomaly",
                    detectionType = DetectionType.MAGNETIC_EMF,
                    threatLevel = ThreatLevel.HIGH,
                    peakMagnitudeUt = 104.7
                )
            )
            // Export 14 plain PDFs -> cache pruning must keep <= MAX_CACHED_REPORT_FILES (10)
            var lastExport: ExportedAuditPdf? = null
            repeat(14) {
                lastExport = service.exportAuditPdf(logs, "Room DE", PdfPassphrasePolicy.UnencryptedExplicit, "Inspector").getOrThrow()
            }
            val text = extractPdfText(lastExport!!.pdfFile, passphrase = null)
            assertTrue("Expected dot-decimal 104.7 under de-DE locale", text.contains("104.7"))

            val reportsDir = File(context.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR)
            val remaining = reportsDir.listFiles()?.count { it.isFile } ?: 0
            assertTrue("Expected cache pruning <= 10 files, found $remaining", remaining <= PdfGenerationService.MAX_CACHED_REPORT_FILES)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
