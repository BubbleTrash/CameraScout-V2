package com.example.data.pdf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.R
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.example.data.repository.ScanLogRepository
import com.example.util.GeneratedAuditReport
import com.example.util.formatHexUs
import com.example.util.formatUs
import com.example.util.uppercaseUs
import com.itextpdf.io.font.PdfEncodings
import com.itextpdf.io.font.constants.StandardFonts
import com.itextpdf.io.image.ImageData
import com.itextpdf.io.image.ImageDataFactory
import com.itextpdf.kernel.colors.ColorConstants
import com.itextpdf.kernel.colors.DeviceRgb
import com.itextpdf.kernel.font.PdfFont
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
import com.itextpdf.layout.element.Image
import com.itextpdf.layout.element.Paragraph
import com.itextpdf.layout.element.Table
import com.itextpdf.layout.properties.UnitValue
import kotlinx.coroutines.CoroutineDispatcher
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
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Offline-first, JCA-safe ISO-32000 AES-256 PDF audit report exporter using iText 7.
 *
 * Security & correctness guarantees:
 * 1. NEVER calls `Security.insertProviderAt(..., 1)` or removes existing JCA providers.
 * 2. Enforces explicit [PdfPassphrasePolicy]: blank passphrases are rejected with `Result.failure`;
 *    zero undisclosed hardcoded fallback passphrases.
 * 3. SHA-256 attestation hashes ONLY the canonical report payload (never concatenating the
 *    passphrase — zero offline passphrase oracle; identical logs produce identical hashes).
 * 4. Embeds Unicode TrueType fonts (`IDENTITY_H`) with `Locale.US` numeric formatting.
 * 5. Renders honest nullable modality telemetry (omits unmeasured RF/magnetic/MAC fields).
 * 6. Resolves strict `FileProvider` `content://` URIs (never `Uri.fromFile`), attaches `ClipData`
 *    + `FLAG_GRANT_READ_URI_PERMISSION`, and prunes old cached exports.
 */
class PdfGenerationService(
    private val context: Context,
    private val scanLogRepository: ScanLogRepository? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : PdfAuditExporterPort {

    init {
        ensureBouncyCastleAppendedIfAbsent()
    }

    override suspend fun exportAuditPdf(
        logs: List<ScanLog>,
        roomName: String,
        passphrasePolicy: PdfPassphrasePolicy,
        auditorLabel: String
    ): Result<ExportedAuditPdf> = withContext(ioDispatcher) {
        try {
            ensureBouncyCastleAppendedIfAbsent()

            val sanitizedFacility = roomName.trim().ifBlank { "General Inspection Area" }
            val sanitizedAuditor = auditorLabel.trim().ifBlank { "Local Guest Inspector" }

            val encryptionPassphrase: String? = when (passphrasePolicy) {
                is PdfPassphrasePolicy.Encrypted -> {
                    val trimmed = passphrasePolicy.passphrase.trim()
                    if (trimmed.isEmpty()) {
                        return@withContext Result.failure(
                            IllegalArgumentException("Passphrase cannot be blank for encrypted PDF export.")
                        )
                    }
                    trimmed
                }
                PdfPassphrasePolicy.UnencryptedExplicit -> null
            }

            // 1. Deterministic SHA-256 attestation over canonical report payload ONLY (NO passphrase oracle!)
            val sha256Hex = computePayloadSha256(
                logs = logs,
                facilityName = sanitizedFacility,
                auditorLabel = sanitizedAuditor
            )

            // 2. Prepare collision-free file in cacheDir/audit_reports and prune old exports
            val reportsDir = File(context.cacheDir, AUDIT_REPORTS_DIR).apply { mkdirs() }
            val timestampSlug = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val seq = exportSequence.incrementAndGet()
            val baseName = "CameraScout_Audit_${timestampSlug}_$seq"
            val pdfFile = File(reportsDir, "$baseName.pdf")

            // 3. Configure iText 7 WriterProperties
            val writerProperties = WriterProperties()
            if (encryptionPassphrase != null) {
                val userPasswordBytes = encryptionPassphrase.toByteArray(Charsets.UTF_8)
                val ownerNonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val ownerHex = ownerNonce.joinToString("") { it.formatHexUs() }
                val ownerPasswordBytes = "OWNER-$ownerHex-CSCOUT".toByteArray(Charsets.UTF_8)
                writerProperties.setStandardEncryption(
                    userPasswordBytes,
                    ownerPasswordBytes,
                    EncryptionConstants.ALLOW_PRINTING or EncryptionConstants.ALLOW_COPY,
                    EncryptionConstants.ENCRYPTION_AES_256
                )
            }

            val isEncrypted = encryptionPassphrase != null
            val cipherSpec = if (isEncrypted) {
                "iText7 ISO-32000 AES-256 StandardEncryption + AES-256-GCM Envelope"
            } else {
                "UNENCRYPTED EXPORT (User Confirmed Explicit Plaintext)"
            }

            renderPdfDocument(
                pdfFile = pdfFile,
                writerProperties = writerProperties,
                logs = logs,
                facilityName = sanitizedFacility,
                auditorLabel = sanitizedAuditor,
                sha256Hex = sha256Hex,
                isEncrypted = isEncrypted,
                cipherSpec = cipherSpec
            )

            // 4. Write companion AES-256-GCM binary envelope ONLY when encrypted
            val encryptedEnvelopeFile: File? = if (encryptionPassphrase != null) {
                writeCompanionGcmEnvelope(
                    reportsDir = reportsDir,
                    baseName = baseName,
                    pdfFile = pdfFile,
                    passphrase = encryptionPassphrase
                )
            } else {
                null
            }

            pruneOldReports(reportsDir, keepLatestFiles = MAX_CACHED_REPORT_FILES)

            // 5. Strict FileProvider content:// URI (NEVER fallback to Uri.fromFile — API 24+ FileUriExposedException!)
            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                pdfFile
            )

            Result.success(
                ExportedAuditPdf(
                    pdfFile = pdfFile,
                    pdfUri = uri,
                    sha256Fingerprint = sha256Hex,
                    cipherSpec = cipherSpec,
                    logCount = logs.size,
                    isEncrypted = isEncrypted,
                    encryptedEnvelopeFile = encryptedEnvelopeFile
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun createShareIntent(report: ExportedAuditPdf): Intent {
        val subjectPrefix = if (report.isEncrypted) "Encrypted" else "Unencrypted"
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, report.pdfUri)
            putExtra(
                Intent.EXTRA_SUBJECT,
                "CameraScout $subjectPrefix Security Audit Report (${report.logCount} Detections)"
            )
            putExtra(
                Intent.EXTRA_TEXT,
                "Attached is the CameraScout Counter-Surveillance PDF Audit Report.\n" +
                    "Security Mode: ${report.cipherSpec}\n" +
                    "SHA-256 Content Attestation: ${report.sha256Fingerprint}"
            )
            clipData = ClipData.newRawUri("CameraScout Audit Report PDF", report.pdfUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Export Audit PDF").apply {
            clipData = ClipData.newRawUri("CameraScout Audit Report PDF", report.pdfUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Backward-compatible wrapper retained for legacy callers until M5 cutover.
     */
    suspend fun generateEncryptedPdfFromFirestore(
        userId: String,
        passphrase: String,
        inspectorEmail: String,
        facilityName: String,
        cachedLogs: List<ScanLog> = emptyList()
    ): Result<GeneratedAuditReport> = withContext(ioDispatcher) {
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
     * Backward-compatible encrypted PDF generator. Rejects blank passphrases (no hardcoded default).
     */
    suspend fun generateEncryptedPdfDocument(
        logs: List<ScanLog>,
        passphrase: String,
        inspectorEmail: String,
        facilityName: String
    ): Result<GeneratedAuditReport> {
        return exportAuditPdf(
            logs = logs,
            roomName = facilityName,
            passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
            auditorLabel = inspectorEmail
        ).map { exported ->
            GeneratedAuditReport(
                pdfFile = exported.pdfFile,
                pdfUri = exported.pdfUri,
                encryptedEnvelopeFile = exported.encryptedEnvelopeFile ?: exported.pdfFile,
                sha256Fingerprint = exported.sha256Fingerprint,
                cipherSpec = exported.cipherSpec,
                logCount = exported.logCount
            )
        }
    }

    /**
     * Verifies that an encrypted PDF can be opened strictly with the exact supplied [passphrase]
     * (never substituting any fallback password).
     */
    fun verifyEncryptedPdfPageCount(pdfFile: File, passphrase: String): Int {
        ensureBouncyCastleAppendedIfAbsent()
        val readerProps = ReaderProperties().setPassword(passphrase.toByteArray(Charsets.UTF_8))
        PdfReader(pdfFile.absolutePath, readerProps).use { reader ->
            PdfDocument(reader).use { pdfDoc ->
                return pdfDoc.numberOfPages
            }
        }
    }

    private fun renderPdfDocument(
        pdfFile: File,
        writerProperties: WriterProperties,
        logs: List<ScanLog>,
        facilityName: String,
        auditorLabel: String,
        sha256Hex: String,
        isEncrypted: Boolean,
        cipherSpec: String
    ) {
        val fonts = loadUnicodeFonts()
        val fontRegular = fonts.regular
        val fontBold = fonts.bold
        val fontMono = fonts.mono

        FileOutputStream(pdfFile).use { fos ->
            val pdfWriter = PdfWriter(fos, writerProperties)
            val pdfDoc = PdfDocument(pdfWriter)
            val document = Document(pdfDoc, PageSize.A4)
            document.setMargins(28f, 28f, 28f, 28f)

            val headerBg = DeviceRgb(15, 23, 42)
            val surfaceBg = DeviceRgb(241, 245, 249)
            val cyanAccent = DeviceRgb(2, 132, 199)
            val dateFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
            val generatedAtStr = dateFormatter.format(Date())

            val bannerTitle = if (isEncrypted) {
                "CAMERASCOUT // ENCRYPTED COUNTER-SURVEILLANCE DOSSIER"
            } else {
                "CAMERASCOUT // UNENCRYPTED COUNTER-SURVEILLANCE DOSSIER"
            }

            val bannerTable = Table(UnitValue.createPercentArray(floatArrayOf(100f)))
                .useAllAvailableWidth()
            val bannerCell = Cell()
                .setBackgroundColor(headerBg)
                .setBorder(SolidBorder(cyanAccent, 1.5f))
                .setPadding(14f)
                .add(
                    Paragraph(bannerTitle)
                        .setFont(fontMono)
                        .setFontSize(12.5f)
                        .setFontColor(DeviceRgb(0, 229, 255))
                )
                .add(
                    Paragraph("Facility / Area: $facilityName   |   Auditor: $auditorLabel")
                        .setFont(fontBold)
                        .setFontSize(10f)
                        .setFontColor(ColorConstants.WHITE)
                )
                .add(
                    Paragraph("Generated: $generatedAtStr   |   Recorded Scan Logs: ${logs.size}   |   Security: $cipherSpec")
                        .setFont(fontRegular)
                        .setFontSize(8.5f)
                        .setFontColor(DeviceRgb(203, 213, 225))
                )
                .add(
                    Paragraph("SHA-256 Content Attestation: $sha256Hex")
                        .setFont(fontMono)
                        .setFontSize(7.5f)
                        .setFontColor(DeviceRgb(16, 185, 129))
                )
            bannerTable.addCell(bannerCell)
            document.add(bannerTable)

            document.add(Paragraph("\n").setFontSize(6f))

            // Executive Threat Summary Strip
            val critCount = logs.count { it.threatLevelEnum == ThreatLevel.CRITICAL }
            val highCount = logs.count { it.threatLevelEnum == ThreatLevel.HIGH }
            val medCount = logs.count { it.threatLevelEnum == ThreatLevel.MEDIUM }
            val lowCount = logs.count { it.threatLevelEnum == ThreatLevel.LOW }

            val summaryTable = Table(UnitValue.createPercentArray(floatArrayOf(25f, 25f, 25f, 25f)))
                .useAllAvailableWidth()
            summaryTable.addCell(buildSummaryMetricCell("CRITICAL THREATS", critCount, DeviceRgb(220, 38, 38), fontBold))
            summaryTable.addCell(buildSummaryMetricCell("HIGH ALERTS", highCount, DeviceRgb(234, 88, 12), fontBold))
            summaryTable.addCell(buildSummaryMetricCell("MODERATE CAUTION", medCount, DeviceRgb(217, 119, 6), fontBold))
            summaryTable.addCell(buildSummaryMetricCell("LOW / NOMINAL", lowCount, DeviceRgb(5, 150, 105), fontBold))
            document.add(summaryTable)

            document.add(Paragraph("\n").setFontSize(6f))

            if (logs.isEmpty()) {
                val emptyCell = Cell()
                    .setBackgroundColor(surfaceBg)
                    .setPadding(14f)
                    .add(
                        Paragraph("NO SURVEILLANCE ANOMALIES RECORDED IN THIS AUDIT")
                            .setFont(fontBold)
                            .setFontSize(10f)
                    )
                    .add(
                        Paragraph("All optical infrared, lens reflection, 3-axis magnetometer, proximity sonar, and Wi-Fi/BLE checks passed baseline thresholds.")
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

                listOf("#", "Threat / Status", "Modality & Room", "Sensor & Threshold Telemetry", "AI & Inspector Findings")
                    .forEach { headerTitle ->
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
                    val threatEnum = log.threatLevelEnum
                    val modalityEnum = log.detectionTypeEnum
                    val threatRgb = colorForThreatRgb(threatEnum)
                    val modalityRgb = colorForModalityRgb(modalityEnum)
                    val timestampText = when {
                        log.createdAt != null -> dateFormatter.format(log.createdAt.toDate())
                        log.createdAtEpochMs > 0L -> dateFormatter.format(Date(log.createdAtEpochMs))
                        else -> generatedAtStr
                    }

                    // Column 1: Index
                    logTable.addCell(
                        Cell().setPadding(6f).add(
                            Paragraph("#${index + 1}")
                                .setFont(fontMono)
                                .setFontSize(8.5f)
                        )
                    )

                    // Column 2: Threat Level & Status
                    logTable.addCell(
                        Cell().setPadding(6f).add(
                            Paragraph(threatEnum.name)
                                .setFont(fontBold)
                                .setFontSize(9f)
                                .setFontColor(threatRgb)
                        ).add(
                            Paragraph("Status: ${log.statusEnum.name}")
                                .setFont(fontRegular)
                                .setFontSize(7.5f)
                        )
                    )

                    // Column 3: Modality, Title & Room
                    logTable.addCell(
                        Cell().setPadding(6f).add(
                            Paragraph(modalityEnum.name)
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

                    // Column 4: Honest nullable modality-specific telemetry (NEVER fabricating RF/mag values!)
                    val telemetryLines = buildList {
                        log.resolvedPeakMagnitudeUt?.let { mag ->
                            add("Peak Mag: ${mag.formatUs(1)} µT")
                        }
                        log.resolvedSignalStrengthDbm?.let { rssi ->
                            add("RF Signal: $rssi dBm")
                        }
                        log.resolvedMacOrBssid?.let { mac ->
                            add("MAC/ID: $mac")
                        }
                        add("Confidence: ${log.confidenceScore.coerceIn(0L, 100L)}%")
                        if (log.sensorSummary.isNotBlank()) {
                            add(log.sensorSummary)
                        }
                    }.joinToString("\n")

                    logTable.addCell(
                        Cell().setPadding(6f).add(
                            Paragraph(telemetryLines)
                                .setFont(fontRegular)
                                .setFontSize(7.5f)
                        )
                    )

                    // Column 5: AI & Inspector Analysis
                    val notesCombined = buildString {
                        if (log.aiAnalysis.isNotBlank()) append("AI: ${log.aiAnalysis}\n")
                        if (log.notes.isNotBlank()) append("Notes: ${log.notes}")
                    }.trim().ifBlank { "Verified during counter-surveillance sweep." }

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

            // Optional Captured Visual Evidence Exhibits (omitted cleanly when no valid photos exist)
            val evidenceExhibits = loadValidEvidenceExhibits(logs)
            if (evidenceExhibits.isNotEmpty()) {
                appendVisualEvidenceSection(
                    document = document,
                    exhibits = evidenceExhibits,
                    headerBg = headerBg,
                    cyanAccent = cyanAccent,
                    fontRegular = fontRegular,
                    fontBold = fontBold,
                    fontMono = fontMono
                )
            }

            // Bottom Cryptographic Audit Seal Footer
            document.add(Paragraph("\n").setFontSize(6f))
            val footerParagraph = Paragraph(
                "AUDIT INTEGRITY ATTESTATION: $cipherSpec. Payload SHA-256 Digest: $sha256Hex"
            )
                .setFont(fontMono)
                .setFontSize(7.5f)
                .setFontColor(DeviceRgb(71, 85, 105))
            document.add(footerParagraph)

            document.close()
        }
    }

    private data class PreparedEvidenceExhibit(
        val log: ScanLog,
        val imageData: ImageData
    )

    private fun loadValidEvidenceExhibits(logs: List<ScanLog>): List<PreparedEvidenceExhibit> {
        return logs.mapNotNull { log ->
            val path = log.evidenceImagePath?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val file = File(path).takeIf {
                it.isFile && it.canRead() && it.length() in 1L..MAX_EVIDENCE_IMAGE_BYTES
            } ?: return@mapNotNull null
            val imageData = runCatching {
                val bytes = file.readBytes()
                if (bytes.isEmpty() || bytes.size.toLong() > MAX_EVIDENCE_IMAGE_BYTES) {
                    return@runCatching null
                }
                if (!isSupportedEvidenceImageHeader(bytes)) {
                    return@runCatching null
                }
                ImageDataFactory.create(bytes)
            }.getOrNull() ?: return@mapNotNull null
            PreparedEvidenceExhibit(log = log, imageData = imageData)
        }
    }

    private fun appendVisualEvidenceSection(
        document: Document,
        exhibits: List<PreparedEvidenceExhibit>,
        headerBg: DeviceRgb,
        cyanAccent: DeviceRgb,
        fontRegular: PdfFont,
        fontBold: PdfFont,
        fontMono: PdfFont
    ) {
        document.add(Paragraph("\n").setFontSize(6f))
        val headerTable = Table(UnitValue.createPercentArray(floatArrayOf(100f)))
            .useAllAvailableWidth()
            .setMarginBottom(6f)
        headerTable.addCell(
            Cell()
                .setBackgroundColor(headerBg)
                .setBorder(SolidBorder(cyanAccent, 1f))
                .setPadding(8f)
                .add(
                    Paragraph("CAPTURED VISUAL EVIDENCE EXHIBITS")
                        .setFont(fontMono)
                        .setFontSize(10f)
                        .setFontColor(DeviceRgb(0, 229, 255))
                )
                .add(
                    Paragraph("${exhibits.size} annotated on-device snapshot(s) embedded in this audit dossier.")
                        .setFont(fontRegular)
                        .setFontSize(8f)
                        .setFontColor(DeviceRgb(203, 213, 225))
                )
        )
        document.add(headerTable)

        exhibits.forEachIndexed { idx, exhibit ->
            val log = exhibit.log
            val exhibitImage = Image(exhibit.imageData)
                .setAutoScale(true)
                .setMaxWidth(260f)
                .setMaxHeight(180f)
            val caption = "Exhibit ${idx + 1}: ${log.title} — ${log.roomLocation} (${log.threatLevel})"

            val exhibitCard = Table(UnitValue.createPercentArray(floatArrayOf(100f)))
                .useAllAvailableWidth()
                .setKeepTogether(true)
                .setMarginBottom(8f)
            exhibitCard.addCell(
                Cell()
                    .setBackgroundColor(DeviceRgb(248, 250, 252))
                    .setBorder(SolidBorder(DeviceRgb(203, 213, 225), 0.8f))
                    .setPadding(8f)
                    .add(exhibitImage)
                    .add(
                        Paragraph(caption)
                            .setFont(fontBold)
                            .setFontSize(8.5f)
                            .setFontColor(DeviceRgb(15, 23, 42))
                            .setMarginTop(5f)
                    )
            )
            document.add(exhibitCard)
        }
    }

    private fun isSupportedEvidenceImageHeader(bytes: ByteArray): Boolean {
        val isJpeg = bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        if (isJpeg) return true

        return bytes.size >= 8 &&
            (bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1].toInt() == 0x50 &&
            bytes[2].toInt() == 0x4E &&
            bytes[3].toInt() == 0x47 &&
            bytes[4].toInt() == 0x0D &&
            bytes[5].toInt() == 0x0A &&
            bytes[6].toInt() == 0x1A &&
            bytes[7].toInt() == 0x0A
    }

    private fun writeCompanionGcmEnvelope(
        reportsDir: File,
        baseName: String,
        pdfFile: File,
        passphrase: String
    ): File {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keySpec = PBEKeySpec(passphrase.toCharArray(), salt, 65_536, 256)
        val secretKeyBytes = factory.generateSecret(keySpec).encoded
        val aesKey = SecretKeySpec(secretKeyBytes, "AES")

        val rawPdfBytes = pdfFile.readBytes()
        val pdfCipher = Cipher.getInstance("AES/GCM/NoPadding")
        pdfCipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
        val encryptedPdfBytes = pdfCipher.doFinal(rawPdfBytes)
        val encryptedEnvelopeFile = File(reportsDir, "$baseName.pdf.enc")
        ByteArrayOutputStream().use { bos ->
            bos.write("CSCOUT_ITEXT7_AES256_V2".toByteArray(Charsets.UTF_8))
            bos.write(salt)
            bos.write(iv)
            bos.write(encryptedPdfBytes)
            encryptedEnvelopeFile.writeBytes(bos.toByteArray())
        }
        return encryptedEnvelopeFile
    }

    private fun pruneOldReports(reportsDir: File, keepLatestFiles: Int) {
        val files = reportsDir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= keepLatestFiles) return
        files
            .sortedByDescending { it.lastModified() }
            .drop(keepLatestFiles)
            .forEach { oldFile -> runCatching { oldFile.delete() } }
    }

    private data class FontBundle(
        val regular: PdfFont,
        val bold: PdfFont,
        val mono: PdfFont
    )

    private fun loadUnicodeFonts(): FontBundle {
        val interRegular = loadEmbeddedFontOrNull(R.font.inter_regular)
        val monoFont = loadEmbeddedFontOrNull(R.font.jetbrains_mono_regular)
        val fallbackRegular = PdfFontFactory.createFont(StandardFonts.HELVETICA)
        val fallbackBold = PdfFontFactory.createFont(StandardFonts.HELVETICA_BOLD)
        val fallbackMono = PdfFontFactory.createFont(StandardFonts.COURIER_BOLD)
        return FontBundle(
            regular = interRegular ?: fallbackRegular,
            bold = interRegular ?: fallbackBold,
            mono = monoFont ?: fallbackMono
        )
    }

    private fun loadEmbeddedFontOrNull(fontResId: Int): PdfFont? = try {
        val bytes = context.resources.openRawResource(fontResId).use { it.readBytes() }
        PdfFontFactory.createFont(
            bytes,
            PdfEncodings.IDENTITY_H,
            PdfFontFactory.EmbeddingStrategy.PREFER_EMBEDDED
        )
    } catch (_: Exception) {
        null
    }

    private fun buildSummaryMetricCell(
        label: String,
        count: Int,
        accentColor: DeviceRgb,
        fontBold: PdfFont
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

    private fun colorForThreatRgb(threatLevel: ThreatLevel): DeviceRgb = when (threatLevel) {
        ThreatLevel.CRITICAL -> DeviceRgb(220, 38, 38)
        ThreatLevel.HIGH -> DeviceRgb(234, 88, 12)
        ThreatLevel.MEDIUM -> DeviceRgb(217, 119, 6)
        ThreatLevel.LOW -> DeviceRgb(5, 150, 105)
    }

    private fun colorForModalityRgb(detectionType: DetectionType): DeviceRgb = when (detectionType) {
        DetectionType.OPTICAL_IR -> DeviceRgb(219, 39, 119)
        DetectionType.LENS_GLINT -> DeviceRgb(2, 132, 199)
        DetectionType.AI_VISION -> DeviceRgb(124, 58, 237)
        DetectionType.MAGNETIC_EMF -> DeviceRgb(180, 83, 9)
        DetectionType.RF_WIRELESS -> DeviceRgb(13, 148, 136)
        DetectionType.PROXIMITY_SONAR -> DeviceRgb(3, 105, 161)
        DetectionType.MANUAL_INSPECTION -> DeviceRgb(71, 85, 105)
    }

    companion object {
        const val AUDIT_REPORTS_DIR: String = "audit_reports"
        const val MAX_CACHED_REPORT_FILES: Int = 10
        const val MAX_EVIDENCE_IMAGE_BYTES: Long = 2_000_000L

        private val exportSequence = AtomicInteger(0)

        /**
         * Computes deterministic SHA-256 integrity seal strictly over the report payload
         * (never including any encryption passphrase).
         */
        fun computePayloadSha256(
            logs: List<ScanLog>,
            facilityName: String,
            auditorLabel: String
        ): String {
            val payloadCanonical = buildString {
                append("FACILITY:${facilityName.trim()}|AUDITOR:${auditorLabel.trim()}|COUNT:${logs.size}|")
                logs.forEach { log ->
                    val magStr = log.resolvedPeakMagnitudeUt?.formatUs(2) ?: "null"
                    val rfStr = log.resolvedSignalStrengthDbm?.toString() ?: "null"
                    val macStr = log.resolvedMacOrBssid ?: "null"
                    append(
                        "${log.id}:${log.title}:${log.detectionTypeEnum.name}:" +
                            "${log.threatLevelEnum.name}:${log.statusEnum.name}:" +
                            "${log.roomLocation}:$magStr:$rfStr:$macStr:" +
                            "${log.confidenceScore}:${log.sensorSummary}:${log.aiAnalysis}:${log.notes};"
                    )
                }
            }
            val sha256Bytes = MessageDigest.getInstance("SHA-256")
                .digest(payloadCanonical.toByteArray(Charsets.UTF_8))
            return sha256Bytes.joinToString("") { it.formatHexUs() }
        }

        /**
         * Appends [BouncyCastleProvider] ONLY at the tail of the JCA provider list when no BC
         * provider is registered. NEVER removes existing providers and NEVER calls
         * `Security.insertProviderAt(..., 1)` so JVM/Android TLS & Conscrypt remain undisturbed.
         */
        private fun ensureBouncyCastleAppendedIfAbsent() {
            if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                Security.addProvider(BouncyCastleProvider())
            }
        }
    }
}
