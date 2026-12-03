package com.example.e2e.harness

import android.content.Intent
import com.itextpdf.kernel.exceptions.BadPasswordException
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.ReaderProperties
import com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.File
import java.security.Security

/**
 * Cryptographic & Android share-intent oracle for real iText7 AES-256 PDF audit verification.
 */
object E2ePdfOracle {

    val LEGACY_HARDCODED_PASSWORDS: List<String> = listOf(
        "CAMERASCOUT-SECURE-2026",
        "CAMERASCOUT-DEFAULT-AUDIT",
        "",
        "wrong-passphrase-123"
    )

    fun extractPdfText(pdfFile: File, passphrase: String?): String {
        val props = if (passphrase != null) {
            ReaderProperties().setPassword(passphrase.toByteArray(Charsets.UTF_8))
        } else {
            ReaderProperties()
        }
        PdfReader(pdfFile.absolutePath, props).use { reader ->
            PdfDocument(reader).use { doc ->
                return buildString {
                    for (page in 1..doc.numberOfPages) {
                        append(
                            PdfTextExtractor.getTextFromPage(
                                doc.getPage(page),
                                com.itextpdf.kernel.pdf.canvas.parser.listener.SimpleTextExtractionStrategy()
                            )
                        )
                        append('\n')
                    }
                }
                    .replace(Regex("-\\r?\\n\\s*"), "-")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }
        }
    }

    fun assertPasswordRejected(pdfFile: File, wrongPassphrase: String?) {
        try {
            extractPdfText(pdfFile, wrongPassphrase)
            fail("Expected BadPasswordException for passphrase='${wrongPassphrase ?: "<null>"}'")
        } catch (_: BadPasswordException) {
            // Expected cryptographic rejection
        }
    }

    fun assertAllLegacyAndWrongPasswordsRejected(pdfFile: File) {
        assertPasswordRejected(pdfFile, null)
        for (pw in LEGACY_HARDCODED_PASSWORDS) {
            assertPasswordRejected(pdfFile, pw)
        }
    }

    fun assertJcaPriority1NotHijacked() {
        val providers = Security.getProviders()
        assertTrue("Expected at least one JVM JCA provider", providers.isNotEmpty())
        assertFalse(
            "Security.getProviders()[0] must NEVER be BouncyCastleProvider (was ${providers[0].name})",
            providers[0] is BouncyCastleProvider
        )
    }

    fun assertSafeFileProviderShareIntent(intent: Intent, expectedPackagePrefix: String? = null) {
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("application/pdf", intent.type)
        assertTrue(
            "Share intent must grant FLAG_GRANT_READ_URI_PERMISSION",
            (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
        )
        @Suppress("DEPRECATION")
        val streamUri = intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
        assertNotNull("Share intent must attach EXTRA_STREAM URI", streamUri)
        assertEquals("Share URI must use content:// FileProvider scheme (never file://)", "content", streamUri!!.scheme)
        if (expectedPackagePrefix != null) {
            assertTrue(
                "Expected FileProvider authority starting with $expectedPackagePrefix, got ${streamUri.authority}",
                streamUri.authority?.startsWith(expectedPackagePrefix) == true
            )
        }
        val clip = intent.clipData
        assertNotNull("Share intent must attach ClipData for Android 10+ URI grant propagation", clip)
        assertTrue("ClipData must contain at least 1 URI item", clip!!.itemCount >= 1)
        assertEquals(streamUri, clip.getItemAt(0).uri)
    }

    fun assertNoFabricatedTelemetry(pdfText: String) {
        assertFalse("PDF must NEVER fabricate '-50 dBm' telemetry", pdfText.contains("-50 dBm"))
        assertFalse("PDF must NEVER fabricate '-48 dBm' telemetry", pdfText.contains("-48 dBm"))
        assertFalse("PDF must NEVER emit placeholder 'OPTICAL-AI-FRAME'", pdfText.contains("OPTICAL-AI-FRAME"))
    }
}
