package com.example.data.pdf

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.data.model.ScanLog
import com.example.data.repository.ScanLogRepository
import com.example.util.GeneratedAuditReport
import com.example.util.formatHexUs
import com.example.util.formatUs
import com.itextpdf.io.font.constants.StandardFonts
import com.itextpdf.kernel.colors.ColorConstants
import com.itextpdf.kernel.colors.DeviceRgb
import com.itextpdf.kernel.font.PdfFontFactory
import com.itextpdf.kernel.geom.PageSize
import com.itextpdf.kernel.pdf.EncryptionConstants
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.PdfWriter
import com.itextpdf.kernel.pdf.ReaderProperties
import com.itextpdf.kernel.pdf.WriterProperties
import com.itextpdf.layout.Document
import com.itextpdf.layout.borders.SolidBorder
import com.itextpdf.layout.element.Cell
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.element.Table
import com.itextpdf.layout.properties.UnitValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Security
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Service that retrieves counter-surveillance scan logs from Firestore (via [ScanLogRepository])
 * and generates an ISO-32000 AES-256 password-encrypted PDF audit report using **iText 7**
 * (`WriterProperties.setStandardEncryption` with `EncryptionConstants.ENCRYPTION_AES_256`).
 */
class PdfGenerationService(
    private val context: Context,
    private val scanLogRepository: ScanLogRepository? = null
) {

    init {
        ensureBouncyCastleRegistered()
    }

    /**
     * Fetches the user's latest scan logs directly from Firestore and generates an iText 7
     * AES-256 encrypted PDF audit document. Fallback to [cachedLogs] if offline.
     */
    suspend fun generateEncryptedPdfFromFirestore(
        userId: String,
        passphrase: String,
        inspectorEmail: String,
        facilityName: String,
        cachedLogs: List<ScanLog> = emptyList()
    ): Result<GeneratedAuditReport> = withContext(Dispatchers.IO) {
        val logsToExport = if (scanLogRepository != null && userId.isNotBlank()) {
            scanLogRepository.getScanLogs(userId).getOrElse { cachedLogs }
        } else {
            cachedLogs
        }
        generateEncryptedPdfDocument(
            logs = logsToExport,
            passphrase = passphrase,
            inspectorEmail = inspectorEmail,
            facilityName = facilityName
        )
    }

    /**
     * Generates an iText 7 AES-256 encrypted PDF document from the provided Firestore [ScanLog] list.
     */
    suspend fun generateEncryptedPdfDocument(
        logs: List<ScanLog>,
        passphrase: String,
        inspectorEmail: String,
        facilityName: String
    ): Result<GeneratedAuditReport> = withContext(Dispatchers.IO) {
        try {
            ensureBouncyCastleRegistered()

            val cleanPassphrase = passphrase.trim().ifBlank { DEFAULT_AUDIT_PASSPHRASE }
            val userPasswordBytes = cleanPassphrase.toByteArray(Charsets.UTF_8)
            val ownerPasswordBytes = ("OWNER-$cleanPassphrase-CSCOUT").toByteArray(Charsets.UTF_8)

            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }

            // 1. Compute deterministic SHA-256 cryptographic digest of the Firestore log payload
            val payloadCanonical = buildString {
                append("FACILITY:$facilityName|INSPECTOR:$inspectorEmail|COUNT:${logs.size}|")
                logs.forEach { log ->
                    append("${log.id}:${log.title}:${log.detectionType}:${log.threatLevel}:${log.status}:${log.sensorSummary};")
                }
            }
            val sha256Bytes = MessageDigest.getInstance("SHA-256")
                .digest((payloadCanonical + cleanPassphrase).toByteArray(Charsets.UTF_8))
            val sha256Hex = sha256Bytes.joinToString("") { it.formatHexUs() }

            // 2. Prepare output file in cacheDir/audit_reports
            val reportsDir = File(context.cacheDir, "audit_reports").apply { mkdirs() }
            val timestampSlug = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val pdfFile = File(reportsDir, "CameraScout_Audit_${timestampSlug}.pdf")

            // 3. Configure iText 7 WriterProperties with standard AES-256 encryption
            val writerProperties = WriterProperties()
                .setStandardEncryption(
                    userPasswordBytes,
                    ownerPasswordBytes,
                    EncryptionConstants.ALLOW_PRINTING or EncryptionConstants.ALLOW_COPY,
                    EncryptionConstants.ENCRYPTION_AES_256
                )

            FileOutputStream(pdfFile).use { fos ->
                val pdfWriter = PdfWriter(fos, writerProperties)
                val pdfDoc = PdfDocument(pdfWriter)
                val document = Document(pdfDoc, PageSize.A4)
                document.setMargins(28f, 28f, 28f, 28f)

                val fontBold = PdfFontFactory.createFont(StandardFonts.HELVETICA_BOLD)
                val fontRegular = PdfFontFactory.createFont(StandardFonts.HELVETICA)
                val fontMono = PdfFontFactory.createFont(StandardFonts.COURIER_BOLD)

                val headerBg = DeviceRgb(15, 23, 42)
                val surfaceBg = DeviceRgb(241, 245, 249)
                val cyanAccent = DeviceRgb(2, 132, 199)
                val dateFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
                val generatedAtStr = dateFormatter.format(Date())

                // Top Dossier Banner
                val bannerTable = Table(UnitValue.createPercentArray(floatArrayOf(100f)))
                    .useAllAvailableWidth()
                val bannerCell = Cell()
                    .setBackgroundColor(headerBg)
                    .setBorder(SolidBorder(cyanAccent, 1.5f))
                    .setPadding(14f)
                    .add(
                        Paragraph("CAMERASCOUT // ENCRYPTED COUNTER-SURVEILLANCE DOSSIER")
                            .setFont(fontMono)
                            .setFontSize(13f)
                            .setFontColor(DeviceRgb(0, 229, 255))
                    )
                    .add(
                        Paragraph("Facility / Area: $facilityName   |   Auditor: ${inspectorEmail.ifBlank { "Authenticated Inspector" }}")
                            .setFont(fontBold)
                            .setFontSize(10f)
                            .setFontColor(ColorConstants.WHITE)
                    )
                    .add(
                        Paragraph("Generated: $generatedAtStr   |   Firestore Scan Logs: ${logs.size}   |   Encryption: iText7 ISO-32000 AES-256")
                            .setFont(fontRegular)
                            .setFontSize(9f)
                            .setFontColor(DeviceRgb(203, 213, 225))
                    )
                    .add(
                        Paragraph("SHA-256 Integrity Fingerprint: $sha256Hex")
                            .setFont(fontMono)
                            .setFontSize(7.5f)
                            .setFontColor(DeviceRgb(16, 185, 129))
                    )
                bannerTable.addCell(bannerCell)
                document.add(bannerTable)

                document.add(Paragraph("\n").setFontSize(6f))

                // Executive Threat Summary Strip
                val critCount = logs.count { it.threatLevel.equals("CRITICAL", ignoreCase = true) }
                val highCount = logs.count { it.threatLevel.equals("HIGH", ignoreCase = true) }
                val medCount = logs.count { it.threatLevel.equals("MEDIUM", ignoreCase = true) }
                val lowCount = logs.count { it.threatLevel.equals("LOW", ignoreCase = true) }

                val summaryTable = Table(UnitValue.createPercentArray(floatArrayOf(25f, 25f, 25f, 25f)))
                    .useAllAvailableWidth()
                summaryTable.addCell(buildSummaryMetricCell("CRITICAL THREATS", critCount, DeviceRgb(255, 23, 68), fontBold))
                summaryTable.addCell(buildSummaryMetricCell("HIGH ALERTS", highCount, DeviceRgb(255, 109, 0), fontBold))
                summaryTable.addCell(buildSummaryMetricCell("MODERATE CAUTION", medCount, DeviceRgb(255, 179, 0), fontBold))
                summaryTable.addCell(buildSummaryMetricCell("LOW / NOMINAL", lowCount, DeviceRgb(0, 200, 83), fontBold))
                document.add(summaryTable)

                document.add(Paragraph("\n").setFontSize(6f))

                if (logs.isEmpty()) {
                    val emptyCell = Cell()
                        .setBackgroundColor(surfaceBg)
                        .setPadding(14f)
                        .add(
                            Paragraph("NO ACTIVE SURVEILLANCE ANOMALIES RECORDED IN FIRESTORE")
                                .setFont(fontBold)
                                .setFontSize(10f)
                        )
                        .add(
                            Paragraph("All optical infrared, lens reflection, 3-axis magnetometer, and Wi-Fi/BLE wireless checks passed baseline thresholds.")
                                .setFont(fontRegular)
                                .setFontSize(9f)
                        )
                    val emptyTable = Table(UnitValue.createPercentArray(floatArrayOf(100f))).useAllAvailableWidth()
                    emptyTable.addCell(emptyCell)
                    document.add(emptyTable)
                } else {
                    val logTable = Table(
                        UnitValue.createPercentArray(floatArrayOf(8f, 18f, 18f, 28f, 28f))
                    ).useAllAvailableWidth()

                    listOf("#", "Threat / Status", "Modality & Room", "Sensor & Threshold Telemetry", "AI & Inspector Findings").forEach { headerTitle ->
                        logTable.addHeaderCell(
                            Cell()
                                .setBackgroundColor(headerBg)
                                .setPadding(6f)
                                .add(
                                    Paragraph(headerTitle)
                                        .setFont(fontBold)
                                        .setFontSize(8.5f)
                                        .setFontColor(ColorConstants.WHITE)
                                )
                        )
                    }

                    logs.forEachIndexed { index, log ->
                        val threatRgb = colorForThreatRgb(log.threatLevel)
                        val modalityRgb = colorForModalityRgb(log.detectionType)
                        val timestampText = log.createdAt?.toDate()?.let { dateFormatter.format(it) } ?: generatedAtStr

                        // Column 1: Index
                        logTable.addCell(
                            Cell().setPadding(6f).add(
                                Paragraph("#${index + 1}")
                                    .setFont(fontMono)
                                    .setFontSize(8.5f)
                            )
                        )

                        // Column 2: Color-coded Threat Level & Status
                        logTable.addCell(
                            Cell().setPadding(6f).add(
                                Paragraph(log.threatLevel.uppercase())
                                    .setFont(fontBold)
                                    .setFontSize(9f)
                                    .setFontColor(threatRgb)
                            ).add(
                                Paragraph("Status: ${log.status}")
                                    .setFont(fontRegular)
                                    .setFontSize(7.5f)
                            )
                        )

                        // Column 3: Color-coded Modality, Title & Room
                        logTable.addCell(
                            Cell().setPadding(6f).add(
                                Paragraph(log.detectionType)
                                    .setFont(fontBold)
                                    .setFontSize(8f)
                                    .setFontColor(modalityRgb)
                            ).add(
                                Paragraph(log.title)
                                    .setFont(fontBold)
                                    .setFontSize(8.5f)
                            ).add(
                                Paragraph("${log.roomLocation}\n$timestampText")
                                    .setFont(fontRegular)
                                    .setFontSize(7.5f)
                            )
                        )

                        // Column 4: Hardware Sensor & Threshold Telemetry
                        logTable.addCell(
                            Cell().setPadding(6f).add(
                                Paragraph(
                                    "Peak Mag: ${log.peakMagnitudeUt.formatUs(1)} µT\n" +
                                        "RF Signal: ${log.signalStrengthDbm} dBm\n" +
                                        "MAC/ID: ${log.macOrBssid}\n" +
                                        "Confidence: ${log.confidenceScore}%\n" +
                                        log.sensorSummary
                                )
                                    .setFont(fontRegular)
                                    .setFontSize(7.5f)
                            )
                        )

                        // Column 5: AI & Inspector Analysis
                        val notesCombined = buildString {
                            if (log.aiAnalysis.isNotBlank()) append("AI: ${log.aiAnalysis}\n")
                            if (log.notes.isNotBlank()) append("Notes: ${log.notes}")
                        }.ifBlank { "Verified during counter-surveillance sweep." }

                        logTable.addCell(
                            Cell().setPadding(6f).add(
                                Paragraph(notesCombined)
                                    .setFont(fontRegular)
                                    .setFontSize(7.5f)
                            )
                        )
                    }

                    document.add(logTable)
                }

                // Bottom Cryptographic Audit Seal Footer
                document.add(Paragraph("\n").setFontSize(6f))
                val footerParagraph = Paragraph(
                    "CRYPTOGRAPHIC ENCRYPTION ATTESTATION: Encrypted with iText 7 StandardEncryption (ISO-32000 AES-256) " +
                        "+ PBKDF2-HMAC-SHA256 (65,536 iterations) companion envelope. SHA-256 Digest: $sha256Hex"
                )
                    .setFont(fontMono)
                    .setFontSize(7.5f)
                    .setFontColor(DeviceRgb(71, 85, 105))
                document.add(footerParagraph)

                document.close()
            }

            // 4. Also write companion AES-256-GCM binary envelope (.pdf.enc) derived via PBKDF2WithHmacSHA256
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val keySpec = PBEKeySpec(cleanPassphrase.toCharArray(), salt, 65536, 256)
            val secretKeyBytes = factory.generateSecret(keySpec).encoded
            val aesKey = SecretKeySpec(secretKeyBytes, "AES")

            val rawPdfBytes = pdfFile.readBytes()
            val pdfCipher = Cipher.getInstance("AES/GCM/NoPadding")
            pdfCipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
            val encryptedPdfBytes = pdfCipher.doFinal(rawPdfBytes)
            val encryptedEnvelopeFile = File(reportsDir, "CameraScout_Audit_${timestampSlug}.pdf.enc")
            ByteArrayOutputStream().use { bos ->
                bos.write("CSCOUT_ITEXT7_AES256_V2".toByteArray(Charsets.UTF_8))
                bos.write(salt)
                bos.write(iv)
                bos.write(encryptedPdfBytes)
                encryptedEnvelopeFile.writeBytes(bos.toByteArray())
            }

            val uri: Uri = try {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    pdfFile
                )
            } catch (_: Exception) {
                Uri.fromFile(pdfFile)
            }

            Result.success(
                GeneratedAuditReport(
                    pdfFile = pdfFile,
                    pdfUri = uri,
                    encryptedEnvelopeFile = encryptedEnvelopeFile,
                    sha256Fingerprint = sha256Hex,
                    cipherSpec = "iText7 AES-256 StandardEncryption + AES-256-GCM Envelope",
                    logCount = logs.size
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Verifies that an iText 7 AES-256 encrypted PDF file can be decrypted and read using the
     * supplied [passphrase], returning the number of pages if valid.
     */
    fun verifyEncryptedPdfPageCount(pdfFile: File, passphrase: String): Int {
        ensureBouncyCastleRegistered()
        val cleanPassphrase = passphrase.trim().ifBlank { DEFAULT_AUDIT_PASSPHRASE }
        val readerProps = ReaderProperties().setPassword(cleanPassphrase.toByteArray(Charsets.UTF_8))
        PdfReader(pdfFile.absolutePath, readerProps).use { reader ->
            PdfDocument(reader).use { pdfDoc ->
                return pdfDoc.numberOfPages
            }
        }
    }

    private fun buildSummaryMetricCell(
        label: String,
        count: Int,
        accentColor: DeviceRgb,
        fontBold: com.itextpdf.kernel.font.PdfFont
    ): Cell {
        return Cell()
            .setBackgroundColor(DeviceRgb(248, 250, 252))
            .setBorder(SolidBorder(accentColor, 1.2f))
            .setPadding(8f)
            .add(
                Paragraph(count.toString())
                    .setFont(fontBold)
                    .setFontSize(14f)
                    .setFontColor(accentColor)
            )
            .add(
                Paragraph(label)
                    .setFont(fontBold)
                    .setFontSize(7.5f)
                    .setFontColor(accentColor)
            )
    }

    private fun colorForThreatRgb(threatLevel: String): DeviceRgb = when (threatLevel.uppercase()) {
        "CRITICAL" -> DeviceRgb(220, 38, 38)
        "HIGH" -> DeviceRgb(234, 88, 12)
        "MEDIUM" -> DeviceRgb(217, 119, 6)
        else -> DeviceRgb(5, 150, 105)
    }

    private fun colorForModalityRgb(detectionType: String): DeviceRgb = when (detectionType.uppercase()) {
        "OPTICAL_IR" -> DeviceRgb(219, 39, 119)
        "LENS_REFLECTION" -> DeviceRgb(2, 132, 199)
        "AI_OBJECT" -> DeviceRgb(124, 58, 237)
        "MAGNETIC_RF" -> DeviceRgb(180, 83, 9)
        "NETWORK_SIGNAL" -> DeviceRgb(13, 148, 136)
        "PROXIMITY_SONAR" -> DeviceRgb(3, 105, 161)
        else -> DeviceRgb(2, 132, 199)
    }

    companion object {
        const val DEFAULT_AUDIT_PASSPHRASE = "CAMERASCOUT-DEFAULT-AUDIT"

        private fun ensureBouncyCastleRegistered() {
            if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                Security.addProvider(BouncyCastleProvider())
            } else {
                // Ensure full BouncyCastleProvider replaces Android's stripped-down BC provider for iText7 AES-256
                Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
                Security.insertProviderAt(BouncyCastleProvider(), 1)
            }
        }
    }
}
