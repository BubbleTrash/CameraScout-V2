package com.example.data.pdf

import android.content.Intent
import android.net.Uri
import com.example.data.model.ScanLog
import java.io.File

/**
 * Explicit passphrase policy for audit PDF generation.
 *
 * Never substitutes an undisclosed hardcoded default passphrase: callers must either provide a
 * non-blank passphrase via [Encrypted] or opt in explicitly via [UnencryptedExplicit].
 */
sealed interface PdfPassphrasePolicy {
    data class Encrypted(val passphrase: String) : PdfPassphrasePolicy
    data object UnencryptedExplicit : PdfPassphrasePolicy
}

data class ExportedAuditPdf(
    val pdfFile: File,
    val pdfUri: Uri,
    val sha256Fingerprint: String,
    val cipherSpec: String,
    val logCount: Int,
    val isEncrypted: Boolean,
    val encryptedEnvelopeFile: File? = null
)

interface PdfAuditExporterPort {
    suspend fun exportAuditPdf(
        logs: List<ScanLog>,
        roomName: String,
        passphrasePolicy: PdfPassphrasePolicy,
        auditorLabel: String
    ): Result<ExportedAuditPdf>

    fun createShareIntent(report: ExportedAuditPdf): Intent
}
