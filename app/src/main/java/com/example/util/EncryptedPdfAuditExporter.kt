package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.data.model.ScanLog
import com.example.data.pdf.PdfGenerationService
import com.example.data.repository.ScanLogRepository
import java.io.File

data class GeneratedAuditReport(
    val pdfFile: File,
    val pdfUri: Uri,
    val encryptedEnvelopeFile: File,
    val sha256Fingerprint: String,
    val cipherSpec: String,
    val logCount: Int
)

object EncryptedPdfAuditExporter {

    suspend fun generateEncryptedAuditPdf(
        context: Context,
        logs: List<ScanLog>,
        passphrase: String,
        inspectorEmail: String,
        facilityName: String,
        repository: ScanLogRepository? = null,
        userId: String = ""
    ): Result<GeneratedAuditReport> {
        val service = PdfGenerationService(context, repository)
        return if (repository != null && userId.isNotBlank()) {
            service.generateEncryptedPdfFromFirestore(
                userId = userId,
                passphrase = passphrase,
                inspectorEmail = inspectorEmail,
                facilityName = facilityName,
                cachedLogs = logs
            )
        } else {
            service.generateEncryptedPdfDocument(
                logs = logs,
                passphrase = passphrase,
                inspectorEmail = inspectorEmail,
                facilityName = facilityName
            )
        }
    }

    fun shareAuditReportPdf(context: Context, report: GeneratedAuditReport) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, report.pdfUri)
            putExtra(
                Intent.EXTRA_SUBJECT,
                "CameraScout Encrypted Security Audit Report (${report.logCount} Detections)"
            )
            putExtra(
                Intent.EXTRA_TEXT,
                "Attached is the CameraScout Counter-Surveillance PDF Audit Report.\n" +
                    "Cipher Suite: ${report.cipherSpec}\n" +
                    "SHA-256 Integrity Seal: ${report.sha256Fingerprint}"
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Export Encrypted Audit PDF").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
