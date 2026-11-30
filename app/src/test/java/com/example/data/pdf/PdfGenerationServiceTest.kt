package com.example.data.pdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ScanLog
import com.itextpdf.kernel.exceptions.BadPasswordException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PdfGenerationServiceTest {

    @Test
    fun `generateEncryptedPdfDocument creates iText7 AES-256 encrypted PDF readable only with valid password`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = PdfGenerationService(context)

        val sampleLogs = listOf(
            ScanLog(
                id = "log-101",
                userId = "user-abc",
                title = "850nm Infrared Pinhole Emitter",
                detectionType = "OPTICAL_IR",
                threatLevel = "CRITICAL",
                status = "ACTIVE",
                roomLocation = "Master Bedroom Vent",
                sensorSummary = "IR Luma: 96% | Specular Glint: Confirmed",
                aiAnalysis = "Concealed lens aperture inside HVAC louver.",
                confidenceScore = 94L,
                peakMagnitudeUt = 112.4,
                signalStrengthDbm = -42L,
                macOrBssid = "24:0A:C4:88:11:09",
                notes = "Verified with front camera IR sweep."
            ),
            ScanLog(
                id = "log-102",
                userId = "user-abc",
                title = "AC/DC Power Supply / Transformer",
                detectionType = "MAGNETIC_RF",
                threatLevel = "HIGH",
                status = "ACTIVE",
                roomLocation = "Wall Outlet Behind Mirror",
                sensorSummary = "Peak: 128.5 uT | 3D Delta: +84.2 uT | AC Ripple: 2.85 uT",
                aiAnalysis = "Hidden 5V buck converter powering covert transmitter.",
                confidenceScore = 89L,
                peakMagnitudeUt = 128.5,
                signalStrengthDbm = -55L,
                macOrBssid = "MAG-SENSOR-3AXIS",
                notes = "Detected via MagnetometerSensorManager."
            )
        )

        val result = service.generateEncryptedPdfDocument(
            logs = sampleLogs,
            passphrase = "Vault-Passphrase-2026!",
            inspectorEmail = "auditor@camerascout.io",
            facilityName = "Suite 402 Inspection"
        )

        assertTrue("Expected PDF generation to succeed", result.isSuccess)
        val report = result.getOrThrow()
        assertTrue(report.pdfFile.exists() && report.pdfFile.length() > 500)
        assertTrue(report.encryptedEnvelopeFile.exists() && report.encryptedEnvelopeFile.length() > 500)
        assertEquals(2, report.logCount)

        // Verify iText 7 decrypts the PDF when given the matching user passphrase
        val pageCount = service.verifyEncryptedPdfPageCount(report.pdfFile, "Vault-Passphrase-2026!")
        assertTrue("Expected at least 1 page in encrypted PDF", pageCount >= 1)

        // Verify iText 7 rejects an invalid passphrase with BadPasswordException
        try {
            service.verifyEncryptedPdfPageCount(report.pdfFile, "Wrong-Password")
            fail("Expected BadPasswordException when opening AES-256 encrypted PDF with wrong password")
        } catch (_: BadPasswordException) {
            // Expected
        }
    }
}
