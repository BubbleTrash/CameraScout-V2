package com.example.e2e.tier5

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.example.MainActivity
import com.example.core.covert.CovertModePolicy
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.OpticalFrame
import com.example.data.auth.SessionState
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.local.SyncStatus
import com.example.data.local.toEntity
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiLabelDensity
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.DetectionType
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.SensorSnapshot
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.model.WirelessSignalItem
import com.example.data.pdf.PdfGenerationService
import com.example.data.pdf.PdfPassphrasePolicy
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.repository.PrivacyPostureCalculator
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.E2ePdfOracle
import com.example.e2e.harness.SyntheticOpticalFrameBuilder
import com.example.ui.UiTestTags
import com.example.util.CameraFrameCaptureBuffer
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.DeviceSignatureMatcher
import com.example.util.DifferentialStrobeGlintAnalyzer
import com.example.util.MultiModalFusionEngine
import com.example.util.RealTimeVisionAnalyzer
import com.example.util.UltrasonicEchoDsp
import com.example.util.formatHexUs
import com.example.util.formatUs
import com.example.util.lowercaseUs
import com.example.util.uppercaseUs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.Security
import kotlin.math.abs

/**
 * Milestone M6 — Tier 5 Adversarial Hardening E2E Test Suite (12 deterministic tests).
 *
 * Stress-tests multi-tenant concurrency races, hostile Unicode/SQL-injection/oversized payloads,
 * international locale invariants (`tr-TR`, `de-DE`, `ar-SA`), Covert Mode window brightness
 * restoration across rapid lifecycle + veil interleaving, malformed/extreme acoustic/sensor/optical
 * inputs, legacy Room enum degradation, concurrent AES-256 PDF exports with Unicode passphrases,
 * hostile AI Vision responses, rapid account-switch storms, bulk signature category toggles,
 * extreme-volume privacy posture + covert audio suppression, and CameraFrameCaptureBuffer safety.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
class Tier5AdversarialHardeningTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private fun withE2eRule(rule: CameraScoutE2eRule, block: (CameraScoutE2eRule) -> Unit) {
        rule.apply(
            object : Statement() {
                override fun evaluate() {
                    block(rule)
                }
            },
            Description.createTestDescription(javaClass, "e2e")
        ).evaluate()
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            Thread.yield()
        }
        return condition()
    }

    private fun cleanAuditReportsDir(context: Context) {
        File(context.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR).deleteRecursively()
    }

    // =========================================================================
    // 1. Concurrent Multi-Owner Room + Cloud Sync Races
    // =========================================================================

    @Test
    fun e2e_t5_01_concurrentMultiOwnerRoomAndCloudSyncRacesPreserveStrictIsolation() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = true)) { e2e ->
            val alice = "alice_race_01"
            val bob = "bob_race_02"
            val guest = SessionState.LOCAL_GUEST_OWNER_ID
            val baseTime = e2e.clock.wallTimeMs()

            runBlocking {
                // Seed initial synced records for Alice, Bob, and LocalGuest before inducing offline races
                val aliceSeedUpd = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "alice_upd_$i",
                        userId = alice,
                        title = "Alice Baseline Update #$i",
                        detectionType = DetectionType.OPTICAL_IR,
                        threatLevel = ThreatLevel.HIGH,
                        status = ScanLogStatus.ACTIVE,
                        roomLocation = "Alice Room $i",
                        createdAtEpochMs = baseTime + i
                    )
                }
                val aliceSeedTomb = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "alice_tomb_$i",
                        userId = alice,
                        title = "Alice Tombstone Target #$i",
                        detectionType = DetectionType.LENS_GLINT,
                        threatLevel = ThreatLevel.CRITICAL,
                        status = ScanLogStatus.ACTIVE,
                        roomLocation = "Alice Vault $i",
                        createdAtEpochMs = baseTime + 100 + i
                    )
                }
                val bobSeedUpd = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "bob_upd_$i",
                        userId = bob,
                        title = "Bob Baseline Update #$i",
                        detectionType = DetectionType.RF_WIRELESS,
                        threatLevel = ThreatLevel.MEDIUM,
                        status = ScanLogStatus.ACTIVE,
                        roomLocation = "Bob Office $i",
                        signalStrengthDbm = -52 - i,
                        createdAtEpochMs = baseTime + 200 + i
                    )
                }
                val bobSeedTomb = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "bob_tomb_$i",
                        userId = bob,
                        title = "Bob Tombstone Target #$i",
                        detectionType = DetectionType.MAGNETIC_EMF,
                        threatLevel = ThreatLevel.HIGH,
                        status = ScanLogStatus.ACTIVE,
                        roomLocation = "Bob Lab $i",
                        peakMagnitudeUt = 104.0 + i,
                        createdAtEpochMs = baseTime + 300 + i
                    )
                }
                val guestSeedUpd = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "guest_upd_$i",
                        userId = guest,
                        title = "Guest Baseline Update #$i",
                        detectionType = DetectionType.MANUAL_INSPECTION,
                        threatLevel = ThreatLevel.LOW,
                        status = ScanLogStatus.ACTIVE,
                        roomLocation = "Guest Lobby $i",
                        createdAtEpochMs = baseTime + 400 + i
                    )
                }
                val guestSeedDel = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "guest_del_$i",
                        userId = guest,
                        title = "Guest Delete Target #$i",
                        detectionType = DetectionType.PROXIMITY_SONAR,
                        threatLevel = ThreatLevel.MEDIUM,
                        status = ScanLogStatus.ACTIVE,
                        roomLocation = "Guest Hall $i",
                        createdAtEpochMs = baseTime + 500 + i
                    )
                }

                (aliceSeedUpd + aliceSeedTomb).forEach { e2e.scanLogStore.createLog(alice, it).getOrThrow() }
                (bobSeedUpd + bobSeedTomb).forEach { e2e.scanLogStore.createLog(bob, it).getOrThrow() }
                (guestSeedUpd + guestSeedDel).forEach { e2e.scanLogStore.createLog(guest, it).getOrThrow() }

                val aliceCloudLive = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "alice_cloud_$i",
                        userId = alice,
                        title = "Alice Live Cloud #$i",
                        detectionType = DetectionType.AI_VISION,
                        threatLevel = ThreatLevel.HIGH,
                        roomLocation = "Alice Cloud Room $i",
                        createdAtEpochMs = baseTime + 600 + i
                    )
                }
                val bobCloudLive = (0 until 4).map { i ->
                    ScanLog.create(
                        id = "bob_cloud_$i",
                        userId = bob,
                        title = "Bob Live Cloud #$i",
                        detectionType = DetectionType.OPTICAL_IR,
                        threatLevel = ThreatLevel.CRITICAL,
                        roomLocation = "Bob Cloud Room $i",
                        createdAtEpochMs = baseTime + 700 + i
                    )
                }

                // Force offline cloud write failures so offline upserts stay PENDING_UPSERT and deletes stay PENDING_DELETE
                e2e.scanLogCloudPort.failWrites = true

                coroutineScope {
                    val jobs = listOf(
                        async(Dispatchers.IO) {
                            for (i in 0 until 8) {
                                e2e.scanLogStore.createLog(
                                    alice,
                                    ScanLog.create(
                                        id = "alice_pending_$i",
                                        userId = alice,
                                        title = "Alice Offline Pending #$i",
                                        detectionType = DetectionType.OPTICAL_IR,
                                        threatLevel = ThreatLevel.HIGH,
                                        roomLocation = "Alice Suite $i",
                                        createdAtEpochMs = baseTime + 1_000 + i
                                    )
                                ).getOrThrow()
                            }
                            for (i in 0 until 4) {
                                e2e.scanLogStore.updateLog(
                                    ownerUserId = alice,
                                    logId = "alice_upd_$i",
                                    status = ScanLogStatus.RESOLVED,
                                    threatLevel = ThreatLevel.LOW,
                                    roomLocation = "Alice Verified $i",
                                    notes = "Alice local offline edit #$i"
                                ).getOrThrow()
                                e2e.scanLogStore.deleteLog(alice, "alice_tomb_$i").getOrThrow()
                            }
                        },
                        async(Dispatchers.IO) {
                            // Repeatedly race stale + live cloud snapshots against Alice's Room writes
                            val snapshot = aliceCloudLive + aliceSeedTomb + aliceSeedUpd
                            repeat(10) {
                                e2e.scanLogStore.handleCloudSnapshot(alice, snapshot)
                                yield()
                            }
                        },
                        async(Dispatchers.IO) {
                            for (i in 0 until 8) {
                                e2e.scanLogStore.createLog(
                                    bob,
                                    ScanLog.create(
                                        id = "bob_pending_$i",
                                        userId = bob,
                                        title = "Bob Offline Pending #$i",
                                        detectionType = DetectionType.RF_WIRELESS,
                                        threatLevel = ThreatLevel.CRITICAL,
                                        roomLocation = "Bob Wing $i",
                                        signalStrengthDbm = -44 - i,
                                        createdAtEpochMs = baseTime + 2_000 + i
                                    )
                                ).getOrThrow()
                            }
                            for (i in 0 until 4) {
                                e2e.scanLogStore.updateLog(
                                    ownerUserId = bob,
                                    logId = "bob_upd_$i",
                                    status = ScanLogStatus.FALSE_POSITIVE,
                                    threatLevel = ThreatLevel.LOW,
                                    roomLocation = "Bob Verified $i",
                                    notes = "Bob local offline edit #$i"
                                ).getOrThrow()
                                e2e.scanLogStore.deleteLog(bob, "bob_tomb_$i").getOrThrow()
                            }
                        },
                        async(Dispatchers.IO) {
                            // Repeatedly race stale + live cloud snapshots against Bob's Room writes
                            val snapshot = bobCloudLive + bobSeedTomb + bobSeedUpd
                            repeat(10) {
                                e2e.scanLogStore.handleCloudSnapshot(bob, snapshot)
                                yield()
                            }
                        },
                        async(Dispatchers.IO) {
                            for (i in 0 until 8) {
                                e2e.scanLogStore.createLog(
                                    guest,
                                    ScanLog.create(
                                        id = "guest_pending_$i",
                                        userId = guest,
                                        title = "Guest Local Record #$i",
                                        detectionType = DetectionType.MANUAL_INSPECTION,
                                        threatLevel = ThreatLevel.MEDIUM,
                                        roomLocation = "Guest Room $i",
                                        createdAtEpochMs = baseTime + 3_000 + i
                                    )
                                ).getOrThrow()
                            }
                            for (i in 0 until 4) {
                                e2e.scanLogStore.updateLog(
                                    ownerUserId = guest,
                                    logId = "guest_upd_$i",
                                    status = ScanLogStatus.RESOLVED,
                                    threatLevel = ThreatLevel.LOW,
                                    roomLocation = "Guest Cleared $i",
                                    notes = "Guest verified #$i"
                                ).getOrThrow()
                                e2e.scanLogStore.deleteLog(guest, "guest_del_$i").getOrThrow()
                            }
                            // Cloud snapshot aimed at local_guest must be a strict no-op
                            e2e.scanLogStore.handleCloudSnapshot(guest, emptyList())
                        },
                        async(Dispatchers.IO) {
                            // Cross-tenant hostile overwrite attempts MUST fail
                            val bobTamper = e2e.scanLogStore.updateLog(
                                ownerUserId = bob,
                                logId = "alice_upd_0",
                                status = ScanLogStatus.FALSE_POSITIVE,
                                threatLevel = ThreatLevel.LOW,
                                notes = "Cross-tenant attack"
                            )
                            assertTrue("Bob must never mutate Alice's log", bobTamper.isFailure)
                            val aliceTamper = e2e.scanLogStore.updateLog(
                                ownerUserId = alice,
                                logId = "bob_upd_0",
                                status = ScanLogStatus.FALSE_POSITIVE,
                                threatLevel = ThreatLevel.LOW,
                                notes = "Cross-tenant attack"
                            )
                            assertTrue("Alice must never mutate Bob's log", aliceTamper.isFailure)
                        }
                    )
                    jobs.awaitAll()
                }

                // Final stale cloud snapshot push after all concurrent mutations settle
                e2e.scanLogStore.handleCloudSnapshot(alice, aliceCloudLive + aliceSeedTomb + aliceSeedUpd)
                e2e.scanLogStore.handleCloudSnapshot(bob, bobCloudLive + bobSeedTomb + bobSeedUpd)

                val aliceVisible = e2e.scanLogStore.getVisibleLogsOnce(alice)
                val bobVisible = e2e.scanLogStore.getVisibleLogsOnce(bob)
                val guestVisible = e2e.scanLogStore.getVisibleLogsOnce(guest)

                val aliceIds = aliceVisible.map { it.id }.toSet()
                val bobIds = bobVisible.map { it.id }.toSet()
                val guestIds = guestVisible.map { it.id }.toSet()

                // 1. Strict owner isolation (zero cross-owner leakage)
                assertTrue("Alice must only see Alice logs", aliceIds.all { it.startsWith("alice_") })
                assertTrue("Bob must only see Bob logs", bobIds.all { it.startsWith("bob_") })
                assertTrue("LocalGuest must only see Guest logs", guestIds.all { it.startsWith("guest_") })
                assertTrue(aliceVisible.all { it.userId == alice })
                assertTrue(bobVisible.all { it.userId == bob })
                assertTrue(guestVisible.all { it.userId == guest })

                // 2. Zero lost pending upserts and zero overwritten local edits
                for (i in 0 until 8) {
                    assertTrue("Missing Alice pending upsert #$i", "alice_pending_$i" in aliceIds)
                    assertTrue("Missing Bob pending upsert #$i", "bob_pending_$i" in bobIds)
                    assertTrue("Missing Guest local record #$i", "guest_pending_$i" in guestIds)
                }
                for (i in 0 until 4) {
                    assertTrue("Missing Alice live cloud #$i", "alice_cloud_$i" in aliceIds)
                    assertTrue("Missing Bob live cloud #$i", "bob_cloud_$i" in bobIds)
                    val aUpd = aliceVisible.single { it.id == "alice_upd_$i" }
                    assertEquals(ScanLogStatus.RESOLVED, aUpd.statusEnum)
                    assertEquals("Alice local offline edit #$i", aUpd.notes)
                    val bUpd = bobVisible.single { it.id == "bob_upd_$i" }
                    assertEquals(ScanLogStatus.FALSE_POSITIVE, bUpd.statusEnum)
                    assertEquals("Bob local offline edit #$i", bUpd.notes)
                    val gUpd = guestVisible.single { it.id == "guest_upd_$i" }
                    assertEquals(ScanLogStatus.RESOLVED, gUpd.statusEnum)
                }

                // 3. Zero resurrected tombstones
                for (i in 0 until 4) {
                    assertFalse("Alice tombstone #$i must NEVER resurrect", "alice_tomb_$i" in aliceIds)
                    assertFalse("Bob tombstone #$i must NEVER resurrect", "bob_tomb_$i" in bobIds)
                    assertFalse("Guest deleted row #$i must stay deleted", "guest_del_$i" in guestIds)
                }
                assertEquals(4, e2e.database.scanLogDao().getPendingDeletes(alice).size)
                assertEquals(4, e2e.database.scanLogDao().getPendingDeletes(bob).size)
                assertEquals(12, e2e.database.scanLogDao().getPendingUpserts(alice).size)
                assertEquals(12, e2e.database.scanLogDao().getPendingUpserts(bob).size)
                assertEquals(16, aliceVisible.size)
                assertEquals(16, bobVisible.size)
                assertEquals(12, guestVisible.size)

                // 4. Reconnect flush syncs strictly per-owner and never uploads LocalGuest
                e2e.scanLogCloudPort.failWrites = false
                assertEquals(16, e2e.scanLogStore.syncPending(alice).getOrThrow())
                assertEquals(16, e2e.scanLogStore.syncPending(bob).getOrThrow())
                assertEquals(0, e2e.scanLogStore.syncPending(guest).getOrThrow())
                assertTrue(
                    "LocalGuest logs must NEVER sync to cloud",
                    e2e.scanLogCloudPort.upsertedByUser[guest].isNullOrEmpty()
                )
            }
        }
    }

    // =========================================================================
    // 2. Hostile Unicode, SQL Injection & Oversized Payloads -> Room + AES PDF
    // =========================================================================

    @Test
    fun e2e_t5_02_hostileUnicodeSqlInjectionAndOversizedPayloadsSurviveRoomAndAesPdf() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            cleanAuditReportsDir(e2e.app)
            val owner = SessionState.LOCAL_GUEST_OWNER_ID
            val sqlInjection = "'; DROP TABLE scan_logs; --"
            val rtlArabic = "جناح المراقبة ٤٠٢"
            val cjkAndEmoji = "監視カメラ東京 📷🚨"
            val controlChars = "Ctrl\u0007\u0008\t\n\u001BSafePayload"
            val nulControlProbe = "NulProbe\u0000Tail"
            val oversizedNote = "OVERSIZED_START_" + "X".repeat(10_000)

            runBlocking {
                val sqlLog = ScanLog.create(
                    id = "hostile_sql",
                    title = sqlInjection,
                    detectionType = DetectionType.MANUAL_INSPECTION,
                    threatLevel = ThreatLevel.CRITICAL,
                    roomLocation = sqlInjection,
                    notes = "SQL payload: $sqlInjection",
                    createdAtEpochMs = e2e.clock.wallTimeMs()
                )
                val rtlLog = ScanLog.create(
                    id = "hostile_rtl",
                    title = "RTL-SUITE-402 $rtlArabic",
                    detectionType = DetectionType.OPTICAL_IR,
                    threatLevel = ThreatLevel.HIGH,
                    roomLocation = rtlArabic,
                    notes = "RTL marker $rtlArabic",
                    createdAtEpochMs = e2e.clock.wallTimeMs() + 10L
                )
                val cjkCtrlLog = ScanLog.create(
                    id = "hostile_cjk_ctrl",
                    title = "CJK-TOKYO-CAM $cjkAndEmoji",
                    detectionType = DetectionType.AI_VISION,
                    threatLevel = ThreatLevel.MEDIUM,
                    roomLocation = "Suite Zürich",
                    aiAnalysis = nulControlProbe,
                    notes = "$cjkAndEmoji | $controlChars",
                    createdAtEpochMs = e2e.clock.wallTimeMs() + 20L
                )
                val oversizedLog = ScanLog.create(
                    id = "hostile_oversized",
                    title = "Oversized 10k Note Audit",
                    detectionType = DetectionType.MAGNETIC_EMF,
                    threatLevel = ThreatLevel.HIGH,
                    roomLocation = "Vault Alpha",
                    peakMagnitudeUt = 132.4,
                    notes = oversizedNote,
                    createdAtEpochMs = e2e.clock.wallTimeMs() + 30L
                )
                val canaryLog = ScanLog.create(
                    id = "canary_intact",
                    title = "Canary Table Intact Verification",
                    detectionType = DetectionType.LENS_GLINT,
                    threatLevel = ThreatLevel.LOW,
                    roomLocation = "Canary Bay",
                    createdAtEpochMs = e2e.clock.wallTimeMs() + 40L
                )

                listOf(sqlLog, rtlLog, cjkCtrlLog, oversizedLog, canaryLog).forEach { log ->
                    assertTrue(e2e.scanLogStore.createLog(owner, log).isSuccess)
                }

                // Verify scan_logs table survived SQL injection intact and all payloads persisted safely
                val stored = e2e.scanLogStore.getVisibleLogsOnce(owner)
                assertEquals("All 5 logs must remain queryable in scan_logs table", 5, stored.size)

                val byId = stored.associateBy { it.id }
                assertEquals(sqlInjection, byId.getValue("hostile_sql").title)
                assertEquals(sqlInjection, byId.getValue("hostile_sql").roomLocation)
                assertEquals(rtlArabic, byId.getValue("hostile_rtl").roomLocation)
                assertTrue(byId.getValue("hostile_rtl").title.contains(rtlArabic))
                assertTrue(byId.getValue("hostile_cjk_ctrl").title.contains(cjkAndEmoji))
                assertTrue(byId.getValue("hostile_cjk_ctrl").notes.contains(controlChars))
                assertTrue(byId.getValue("hostile_cjk_ctrl").aiAnalysis.startsWith("NulProbe"))

                val storedOversizedNotes = byId.getValue("hostile_oversized").notes
                assertTrue("Oversized 10k note must be bounded cleanly to <= 2000 chars", storedOversizedNotes.length <= 2_000)
                assertTrue("Oversized note prefix must survive truncation", storedOversizedNotes.startsWith("OVERSIZED_START_"))
                assertNotNull("Canary row confirms scan_logs table was never dropped", byId["canary_intact"])

                // Export hostile payloads into AES-256 encrypted PDF and decrypt cleanly
                val passphrase = "Hostile#Audit!2026"
                val exported = e2e.container.pdfExporter.exportAuditPdf(
                    logs = stored,
                    roomName = "Audit $sqlInjection",
                    passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
                    auditorLabel = "Inspector $rtlArabic"
                ).getOrThrow()

                assertTrue(exported.isEncrypted)
                assertTrue(exported.pdfFile.exists())
                assertEquals(5, exported.logCount)
                E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(exported.pdfFile)
                E2ePdfOracle.assertJcaPriority1NotHijacked()

                val extracted = E2ePdfOracle.extractPdfText(exported.pdfFile, passphrase)
                assertTrue("SQL injection payload must survive PDF round-trip safely: $extracted", extracted.contains(sqlInjection))
                assertTrue("RTL log identifier must survive PDF export: $extracted", extracted.contains("RTL-SUITE-402"))
                assertTrue("CJK/control-char log identifier must survive PDF export: $extracted", extracted.contains("CJK-TOKYO-CAM"))
                assertTrue("Oversized note marker must survive PDF export: $extracted", extracted.contains("OVERSIZED_START_"))
                assertTrue("Canary log must survive PDF export: $extracted", extracted.contains("Canary Table Intact Verification"))
                assertTrue("Magnetic metric must render cleanly: $extracted", extracted.contains("132.4"))
                E2ePdfOracle.assertNoFabricatedTelemetry(extracted)
            }
        }
    }

    // =========================================================================
    // 3. Turkish, German & Arabic Locales -> Formatting, Enums & AES PDF
    // =========================================================================

    @Test
    fun e2e_t5_03_turkishGermanArabicLocalesPreserveNumericPrecisionEnumParsingAndPdfFormatting() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            cleanAuditReportsDir(e2e.app)
            val locales = listOf("tr-TR", "de-DE", "ar-SA")
            val shaByLocale = mutableMapOf<String, String>()
            val arabicIndicDigitRegex = Regex("[\u0660-\u0669\u066B]")

            for ((idx, localeTag) in locales.withIndex()) {
                E2eHardwareShadows.withDefaultLocale(localeTag) {
                    // 1. LocaleFormatters & Turkish dotted-I trap verification
                    assertEquals("IR_THERMAL", "ir_thermal".uppercaseUs())
                    assertEquals("HIGH", "high".uppercaseUs())
                    assertEquals("ir_thermal", "IR_THERMAL".lowercaseUs())
                    assertEquals("high", "HIGH".lowercaseUs())
                    assertFalse("uppercaseUs must never emit Turkish dotted-I", "ir_thermal".uppercaseUs().contains('\u0130'))
                    assertFalse("lowercaseUs must never emit Turkish dotless-i", "HIGH".lowercaseUs().contains('\u0131'))
                    assertEquals("114.6", 114.6.formatUs(1))
                    assertEquals("85.25", 85.25f.formatUs(2))
                    assertEquals("AF", 0xAF.toByte().formatHexUs())

                    assertEquals(DetectionType.OPTICAL_IR, DetectionType.fromCode("optical_ir"))
                    assertEquals(ThreatLevel.HIGH, ThreatLevel.fromCode("high"))
                    assertEquals(ThreatLevel.CRITICAL, ThreatLevel.fromCode("critical"))
                    assertEquals(ScanLogStatus.ACTIVE, ScanLogStatus.fromCode("active"))

                    // 2. buildHardwareZoomPresets dot-decimal invariance
                    val presets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(3.5f)
                    assertEquals(listOf("1x", "2x", "2.5x", "3.5x"), presets.map { it.second })
                    presets.forEach { (_, label) ->
                        assertFalse("Zoom preset under $localeTag must not use comma decimals: $label", label.contains(','))
                        assertFalse("Zoom preset under $localeTag must not use Arabic-Indic numerals: $label", arabicIndicDigitRegex.containsMatchIn(label))
                    }

                    // 3. PreferencesRepository enum parsing under hostile locale (keys with lowercase 'i')
                    val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    try {
                        val dsFile = File(e2e.tempDir, "locale_prefs_$idx.preferences_pb")
                        val dataStore = PreferenceDataStoreFactory.create(
                            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                            scope = dsScope,
                            produceFile = { dsFile }
                        )
                        runBlocking {
                            dataStore.edit { prefs ->
                                prefs[stringPreferencesKey("theme_mode")] = "covert_stealth"
                                prefs[stringPreferencesKey("ai_target_filter_v2")] = "high_threat_only"
                                prefs[stringPreferencesKey("ai_cadence_mode_v2")] = "rapid_sweep"
                                prefs[stringPreferencesKey("ai_model_mode_v2")] = "gemini_lite_turbo"
                                prefs[stringPreferencesKey("ai_box_style")] = "minimal_reticle"
                                prefs[stringPreferencesKey("ai_label_density")] = "forensic_full"
                            }
                            val repo = PreferencesRepository(dataStore)
                            val userPrefs = repo.preferencesFlow.first()
                            val aiPrefs = repo.aiDetectorSettingsFlow.first()
                            assertEquals("ThemeMode parse failed under $localeTag", ThemeMode.COVERT_STEALTH, userPrefs.themeMode)
                            assertEquals("Target filter parse failed under $localeTag", AiDetectionTargetFilter.HIGH_THREAT_ONLY, aiPrefs.targetFilter)
                            assertEquals("Cadence mode parse failed under $localeTag", AiScanCadenceMode.RAPID_SWEEP, aiPrefs.cadenceMode)
                            assertEquals("Model precision parse failed under $localeTag", AiModelPrecisionMode.GEMINI_LITE_TURBO, aiPrefs.aiModelMode)
                            assertEquals("Box style parse failed under $localeTag", AiBoundingBoxStyle.MINIMAL_RETICLE, aiPrefs.boxStyle)
                            assertEquals("Label density parse failed under $localeTag", AiLabelDensity.FORENSIC_FULL, aiPrefs.labelDensity)
                        }
                    } finally {
                        dsScope.cancel()
                    }

                    // 4. PdfGenerationService encrypted export produces dot-decimal output and valid AES-256 PDF
                    val log = ScanLog.create(
                        id = "locale_mag_log",
                        title = "Magnetic Coil Audit",
                        detectionType = DetectionType.MAGNETIC_EMF,
                        threatLevel = ThreatLevel.HIGH,
                        roomLocation = "Suite 402",
                        peakMagnitudeUt = 114.6,
                        confidenceScore = 88,
                        createdAtEpochMs = 1_735_689_600_000L
                    )
                    val passphrase = "LocalePass#$localeTag!9"
                    val pdfService = PdfGenerationService(e2e.app)
                    val exported = runBlocking {
                        pdfService.exportAuditPdf(
                            logs = listOf(log),
                            roomName = "Suite 402",
                            passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
                            auditorLabel = "Locale Auditor"
                        ).getOrThrow()
                    }

                    assertTrue(exported.isEncrypted)
                    assertTrue(exported.pdfFile.exists())
                    E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(exported.pdfFile)
                    val extracted = E2ePdfOracle.extractPdfText(exported.pdfFile, passphrase)
                    assertTrue("Expected dot-decimal '114.6' in PDF under $localeTag: $extracted", extracted.contains("114.6"))
                    assertFalse("Must never emit comma-decimal '114,6' under $localeTag: $extracted", extracted.contains("114,6"))
                    assertFalse(
                        "Forensic PDF must never emit Arabic-Indic digits under $localeTag: $extracted",
                        arabicIndicDigitRegex.containsMatchIn(extracted)
                    )
                    E2ePdfOracle.assertNoFabricatedTelemetry(extracted)
                    shaByLocale[localeTag] = exported.sha256Fingerprint
                }
            }

            assertEquals(
                "SHA-256 payload attestation must be identical across tr-TR, de-DE, and ar-SA",
                1,
                shaByLocale.values.toSet().size
            )
            E2ePdfOracle.assertJcaPriority1NotHijacked()
        }
    }

    // =========================================================================
    // 4. Covert Mode Rapid Lifecycle + Blackout Veil Brightness Restoration
    // =========================================================================

    @Test
    fun e2e_t5_04_covertModeRapidLifecyclePauseResumeStopVeilInterleavingRestoresExactBrightness() {
        withE2eRule(
            CameraScoutE2eRule(
                grantAllPermissionsOnStart = true,
                completeOnboardingOnStart = true,
                useFakeSonarPort = true
            )
        ) { e2e ->
            val preCovertBrightness = 0.68f
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag(UiTestTags.SCANNER_VIEWPORT).fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.waitForIdle()

                E2eHardwareShadows.setWindowBrightness(scenario, preCovertBrightness)
                assertEquals(preCovertBrightness, E2eHardwareShadows.getWindowBrightness(scenario), 0.01f)

                repeat(3) { cycle ->
                    // Enter Covert Stealth and allow DataStore theme persistence to settle before lifecycle transitions
                    e2e.container.setThemeModeImmediate(ThemeMode.COVERT_STEALTH)
                    composeRule.waitUntil(timeoutMillis = 5_000L) {
                        e2e.container.covertRuntimeState.value.themeMode == ThemeMode.COVERT_STEALTH &&
                            runBlocking { e2e.preferencesRepository.preferencesFlow.first().themeMode == ThemeMode.COVERT_STEALTH } &&
                            E2eHardwareShadows.getWindowBrightness(scenario) <= 0.15f
                    }
                    composeRule.waitForIdle()
                    assertTrue(
                        "Cycle $cycle: Covert Stealth must dim brightness <= 0.15f",
                        E2eHardwareShadows.getWindowBrightness(scenario) in 0.01f..0.15f
                    )

                    // Engage Blackout Veil -> dims to 0.01f
                    e2e.container.setBlackoutVeilActive(true)
                    composeRule.waitUntil(timeoutMillis = 5_000L) {
                        e2e.container.covertRuntimeState.value.blackoutVeilActive &&
                            composeRule.onAllNodesWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).fetchSemanticsNodes().isNotEmpty()
                    }
                    composeRule.waitForIdle()
                    assertEquals(
                        CovertModePolicy.BLACKOUT_VEIL_BRIGHTNESS,
                        E2eHardwareShadows.getWindowBrightness(scenario),
                        0.02f
                    )

                    // Interleave ON_PAUSE -> restores 0.68f while backgrounded, then ON_RESUME -> re-dims
                    scenario.moveToState(Lifecycle.State.STARTED)
                    composeRule.waitForIdle()
                    assertEquals(
                        "Cycle $cycle: ON_PAUSE must restore pre-covert brightness",
                        preCovertBrightness,
                        E2eHardwareShadows.getWindowBrightness(scenario),
                        0.02f
                    )

                    scenario.moveToState(Lifecycle.State.RESUMED)
                    composeRule.waitForIdle()
                    assertTrue(
                        "Cycle $cycle: ON_RESUME must re-apply covert dim",
                        E2eHardwareShadows.getWindowBrightness(scenario) <= 0.15f
                    )

                    // Toggle Veil off, then interleave ON_STOP -> ON_START -> ON_RESUME
                    e2e.container.setBlackoutVeilActive(false)
                    composeRule.waitForIdle()
                    assertFalse(e2e.container.covertRuntimeState.value.blackoutVeilActive)

                    scenario.moveToState(Lifecycle.State.CREATED)
                    composeRule.waitForIdle()
                    assertEquals(
                        "Cycle $cycle: ON_STOP must preserve restored pre-covert brightness",
                        preCovertBrightness,
                        E2eHardwareShadows.getWindowBrightness(scenario),
                        0.02f
                    )

                    scenario.moveToState(Lifecycle.State.STARTED)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    composeRule.waitForIdle()
                    assertTrue(
                        "Cycle $cycle: ON_START/ON_RESUME must re-apply covert dim",
                        E2eHardwareShadows.getWindowBrightness(scenario) <= 0.15f
                    )

                    // Re-engage Blackout Veil before exiting Covert Stealth to confirm atomic veil clearing
                    e2e.container.setBlackoutVeilActive(true)
                    composeRule.waitForIdle()
                    assertTrue(e2e.container.covertRuntimeState.value.blackoutVeilActive)

                    // Exit Covert Stealth -> must restore exact 0.68f and clear veil atomically
                    e2e.container.setThemeModeImmediate(ThemeMode.TACTICAL_DARK)
                    composeRule.waitUntil(timeoutMillis = 5_000L) {
                        e2e.container.covertRuntimeState.value.themeMode == ThemeMode.TACTICAL_DARK &&
                            !e2e.container.covertRuntimeState.value.blackoutVeilActive &&
                            abs(E2eHardwareShadows.getWindowBrightness(scenario) - preCovertBrightness) <= 0.02f
                    }
                    composeRule.waitForIdle()

                    val restored = E2eHardwareShadows.getWindowBrightness(scenario)
                    assertEquals("Cycle $cycle: Brightness must restore to 0.68f", preCovertBrightness, restored, 0.02f)
                    assertTrue("Cycle $cycle: Must not remain stuck at dim 0.08f (was $restored)", abs(restored - 0.08f) > 0.1f)
                    assertFalse(e2e.container.covertRuntimeState.value.blackoutVeilActive)
                    assertFalse(e2e.container.covertRuntimeState.value.policy.blackoutVeilActive)
                    assertTrue(
                        "Blackout veil composable must be removed on Covert exit",
                        composeRule.onAllNodesWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).fetchSemanticsNodes().isEmpty()
                    )
                }
            }
        }
    }

    // =========================================================================
    // 5. Malformed, Zero-Byte & Extreme Sensor/Acoustic/Optical Inputs
    // =========================================================================

    @Test
    fun e2e_t5_05_malformedZeroByteAndExtremeSensorAcousticOpticalInputsNeverThrowOrFalseAlert() {
        withE2eRule(CameraScoutE2eRule(registerShadowSensors = true)) { e2e ->
            // 1. UltrasonicEchoDsp: empty, 1-sample, all-Short.MIN_VALUE, all-Short.MAX_VALUE
            val template = UltrasonicEchoDsp.createChirpTemplate()
            val hostilePcmBuffers = listOf(
                ShortArray(0),
                ShortArray(1) { 0 },
                ShortArray(4_096) { Short.MIN_VALUE },
                ShortArray(4_096) { Short.MAX_VALUE }
            )
            for (pcm in hostilePcmBuffers) {
                val activeResult = UltrasonicEchoDsp.analyzeEchoBuffer(
                    recordedPcm = pcm,
                    template = template,
                    includeEchoRanging = true
                )
                assertFalse("Malformed/saturated PCM must NEVER produce a false echo lock", activeResult.hasEchoLock)
                assertNull("Malformed/saturated PCM must report null distanceCm", activeResult.distanceCm)
                assertTrue(activeResult.echoSnrDb.isFinite())
                assertTrue(activeResult.ultrasonicBandEnergyDb.isFinite())

                val passiveResult = UltrasonicEchoDsp.analyzeEchoBuffer(
                    recordedPcm = pcm,
                    template = template,
                    includeEchoRanging = false
                )
                assertFalse(passiveResult.hasEchoLock)
                assertNull(passiveResult.distanceCm)
                assertTrue(passiveResult.ultrasonicBandEnergyDb.isFinite())

                val bandEnergy = UltrasonicEchoDsp.measureUltrasonicBandEnergyDb(pcm)
                assertTrue(bandEnergy.isFinite() && bandEnergy in -96f..0f)
            }

            // 2. MagnetometerSensorManager: NaN, Infinity, -999, 99999 & malformed events
            val sensorManager = e2e.app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val magSensor = requireNotNull(sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD))
            val rotSensor = requireNotNull(sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR))

            var alertCount = 0
            e2e.magnetometer.setAlertCallback { alertCount++ }
            e2e.magnetometer.setAnomalyThreshold(85f)
            e2e.magnetometer.processRawSample(0f, 20f, 40f, timestampNanos = 1_000_000_000L)

            // Truncated < 3-axis SensorEvents (Robolectric SensorEventBuilder requires length >= 1)
            e2e.magnetometer.onSensorChanged(E2eHardwareShadows.buildSensorEvent(magSensor, floatArrayOf(12f), 2_000_000_000L))
            e2e.magnetometer.onSensorChanged(E2eHardwareShadows.buildSensorEvent(magSensor, floatArrayOf(12f, 24f), 2_500_000_000L))
            e2e.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    magSensor,
                    floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
                    3_000_000_000L
                )
            )
            e2e.magnetometer.onSensorChanged(
                E2eHardwareShadows.buildSensorEvent(
                    rotSensor,
                    floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, -999f, 99999f),
                    4_000_000_000L
                )
            )
            e2e.magnetometer.processRawSample(Float.NaN, -999f, 99999f, timestampNanos = 5_000_000_000L)
            e2e.magnetometer.processRawSample(Float.POSITIVE_INFINITY, 0f, 0f, timestampNanos = 6_000_000_000L)
            e2e.magnetometer.processRawSample(0f, Float.NEGATIVE_INFINITY, 0f, timestampNanos = 7_000_000_000L)
            e2e.magnetometer.engine.updateGyroscope(Float.NaN, Float.POSITIVE_INFINITY, -999f, 8_000_000_000L)
            e2e.magnetometer.engine.updateUncalibratedBias(Float.NaN, Float.POSITIVE_INFINITY, -999f)
            e2e.magnetometer.engine.updateUncalibratedBias(99999f, -999f, 0f)
            e2e.magnetometer.updateDeviceStability(-999f)
            e2e.magnetometer.updateDeviceStability(99999f)
            e2e.magnetometer.setSmoothingAlpha(-999f)
            e2e.magnetometer.setSmoothingAlpha(99999f)
            e2e.magnetometer.setAnomalyThreshold(-999f)
            e2e.magnetometer.setAnomalyThreshold(99999f)
            e2e.magnetometer.setAnomalyThreshold(85f)
            e2e.magnetometer.processRawSample(0f, 20f, 40f, timestampNanos = 9_000_000_000L)

            assertEquals("Malformed magnetometer inputs must trigger 0 false alerts", 0, alertCount)
            assertFalse("Malformed magnetometer inputs must never flag anomaly", e2e.magnetometer.telemetry.value.isAnomalyDetected)
            assertTrue("Magnetometer magnitude must stay finite", e2e.magnetometer.telemetry.value.magnitudeUt.isFinite())

            // 3. RealTimeVisionAnalyzer: degenerate frames + NaN/Infinity/-999/99999 parameters
            val emptyFrame = OpticalFrame(
                width = 0,
                height = 0,
                yPlane = ByteArray(0),
                uPlane = ByteArray(0),
                vPlane = ByteArray(0),
                yRowStride = 0,
                uvRowStride = 0,
                uvPixelStride = 0
            )
            val negativeFrame = emptyFrame.copy(width = -999, height = -999, yRowStride = -999)
            val truncatedFrame = OpticalFrame(
                width = 128,
                height = 128,
                yPlane = ByteArray(8),
                uPlane = ByteArray(0),
                vPlane = ByteArray(0),
                yRowStride = 128,
                uvRowStride = 0,
                uvPixelStride = 0
            )
            val blankFrame = SyntheticOpticalFrameBuilder.blankFrame(width = 128, height = 128, baseY = 20)

            assertTrue(RealTimeVisionAnalyzer.analyzeOpticalFrame(emptyFrame, 0.8f, 0.8f).isEmpty())
            assertTrue(RealTimeVisionAnalyzer.analyzeOpticalFrame(negativeFrame, 0.8f, 0.8f).isEmpty())
            assertTrue(RealTimeVisionAnalyzer.analyzeOpticalFrame(truncatedFrame, 0.8f, 0.8f).isEmpty())
            listOf(
                Float.NaN to Float.NaN,
                Float.POSITIVE_INFINITY to Float.NEGATIVE_INFINITY,
                -999f to 99999f,
                99999f to -999f
            ).forEach { (irSens, glintSens) ->
                val pts = RealTimeVisionAnalyzer.analyzeOpticalFrame(
                    frame = blankFrame,
                    irSensitivity = irSens,
                    glintThreshold = glintSens,
                    cameraZoomRatio = Float.POSITIVE_INFINITY,
                    viewportAspectRatio = -999f
                )
                assertTrue("Extreme vision thresholds on blank frame must produce 0 false alerts", pts.isEmpty())
            }
            val mappedMalformed = RealTimeVisionAnalyzer.mapSensorToNormalizedScreen(
                rawX = Float.NaN,
                rawY = Float.POSITIVE_INFINITY,
                bufferWidth = -999,
                bufferHeight = 0,
                rotationDegrees = 99999,
                useFrontCamera = true
            )
            assertTrue(mappedMalformed.second.isFinite() && mappedMalformed.second in 0.02f..0.98f)

            // 4. DifferentialStrobeGlintAnalyzer: malformed frames, extreme parameters, invalid grids
            val strobe = DifferentialStrobeGlintAnalyzer()
            assertNull(strobe.processOpticalFrame(emptyFrame, isTorchOn = false, sensitivity = 0.8f, timestampMs = 1_000L))
            assertNull(strobe.processOpticalFrame(negativeFrame, isTorchOn = true, sensitivity = 0.8f, timestampMs = 1_050L))
            listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -999f, 99999f).forEachIndexed { i, extreme ->
                strobe.reset()
                val off = strobe.processOpticalFrame(
                    frame = blankFrame,
                    isTorchOn = false,
                    sensitivity = extreme,
                    cameraZoomRatio = extreme,
                    viewportAspectRatio = extreme,
                    timestampMs = 2_000L + i * 500L
                )
                val on = strobe.processOpticalFrame(
                    frame = blankFrame,
                    isTorchOn = true,
                    sensitivity = extreme,
                    cameraZoomRatio = extreme,
                    viewportAspectRatio = extreme,
                    timestampMs = 2_100L + i * 500L
                )
                assertTrue("Blank OFF strobe frame must produce zero alerts", off.isNullOrEmpty())
                assertTrue("Blank ON strobe frame with extreme=$extreme must produce zero false alerts", on.isNullOrEmpty())
            }
            assertTrue(
                DifferentialStrobeGlintAnalyzer.analyzeDifferentialGrids(
                    offGrid = IntArray(0),
                    onGrid = IntArray(0),
                    gridW = -999,
                    gridH = 0,
                    sensitivity = Float.NaN
                ).isEmpty()
            )

            // 5. MultiModalFusionEngine: extreme snapshots/hotspots/malformed detections
            val fusionEngine = MultiModalFusionEngine()
            val extremeSnapshot = SensorSnapshot(
                magnitudeUt = Float.NaN,
                baselineUt = Float.POSITIVE_INFINITY,
                deltaUt = Float.POSITIVE_INFINITY,
                acRippleRmsUt = -999f,
                ambientLux = 99999f,
                deviceStability = -999f
            )
            val extremeSpot = OpticalAnomalyPoint(
                normalizedX = Float.NaN,
                normalizedY = Float.POSITIVE_INFINITY,
                intensity = 99999f,
                isSpecularGlint = false
            )
            val malformedDet = AiRecognizedDevice(
                objectName = "Benign Box",
                concealmentHost = "Wall",
                threatLevel = "LOW",
                confidence = -999,
                explanation = "",
                mitigationStep = "",
                boxCenterX = Float.NaN,
                boxCenterY = Float.POSITIVE_INFINITY,
                boxXMin = Float.NaN,
                boxYMin = Float.NEGATIVE_INFINITY,
                boxXMax = 99999f,
                boxYMax = -999f,
                deviceCategory = "CONSUMER_ELECTRONICS",
                detectedAtUptimeMs = 10_000L
            )
            val fusedEmpty = fusionEngine.fuse(
                aiDetections = emptyList(),
                motionAnchors = listOf(malformedDet),
                opticalHotspots = listOf(extremeSpot),
                sensorSnapshot = extremeSnapshot,
                wirelessSignals = emptyList(),
                settings = AiDetectorSettings(),
                activeSignatures = DeviceSignatureCatalog.defaultSignatures,
                nowUptimeMs = 10_500L
            )
            assertTrue("Fusion with empty AI detections must never fabricate alerts", fusedEmpty.isEmpty())

            val fusedMalformed = fusionEngine.fuse(
                aiDetections = listOf(malformedDet),
                motionAnchors = emptyList(),
                opticalHotspots = listOf(extremeSpot),
                sensorSnapshot = extremeSnapshot,
                wirelessSignals = emptyList(),
                settings = AiDetectorSettings(minConfidencePercent = 65),
                activeSignatures = DeviceSignatureCatalog.defaultSignatures,
                nowUptimeMs = 10_500L
            )
            assertTrue("Malformed negative-confidence detection must be filtered cleanly", fusedMalformed.isEmpty())
        }
    }

    // =========================================================================
    // 6. Legacy Unknown Room Enum Strings Degrade Safely Without Crash
    // =========================================================================

    @Test
    fun e2e_t5_06_legacyUnknownRoomEnumStringsDegradeSafelyWithoutCrash() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            val owner = SessionState.LOCAL_GUEST_OWNER_ID
            val writableDb = e2e.database.openHelper.writableDatabase

            writableDb.execSQL(
                """
                INSERT INTO scan_logs (
                    id, ownerUserId, title, detectionType, threatLevel, status,
                    roomLocation, sensorSummary, aiAnalysis, confidenceScore,
                    peakMagnitudeUt, signalStrengthDbm, macOrBssid, notes,
                    createdAtEpochMs, updatedAtEpochMs, syncState
                ) VALUES (
                    'legacy_scan_01', '$owner', 'Legacy Unknown Enum Finding',
                    'LEGACY_RF', 'SEVERE', 'OPEN',
                    'Legacy Corridor', 'Raw legacy row', '', 77,
                    NULL, -62, 'AA:BB:CC:DD:EE:FF', 'Legacy enum degradation test',
                    1735689600000, 1735689600000, 'SYNCED'
                )
                """.trimIndent()
            )

            writableDb.execSQL(
                """
                INSERT INTO device_signatures (
                    id, name, category, threatLevel, cameraAppearance, irCameraLook, glintCameraLook,
                    shapeGeometry, aspectRatioMin, aspectRatioMax, hasDarkApertureCore, emitsNearIr,
                    hasRetroReflectiveGlint, expectedMagneticMinUt, expectedMagneticMaxUt, acRippleExpected,
                    wirelessSignatureHint, commonConcealmentHosts, inspectionChecklist,
                    isActiveInDetector, isCustomUserEntry, ownerUserId, syncState, updatedAtEpochMs
                ) VALUES (
                    'legacy_sig_01', 'Legacy Unknown Category Profile', 'UNKNOWN_CAT', 'EXTREME',
                    'Legacy matte housing', 'None', 'Weak reflection',
                    'COMPACT_RECT_BLOCK', 0.6, 1.5, 1, 0, 1, 50.0, 150.0, 0,
                    'LegacyVendorOUI', 'Shelf', 'Inspect bezel',
                    1, 1, '$owner', 'SYNCED', 1735689600000
                )
                """.trimIndent()
            )

            runBlocking {
                // Query scan_logs through both DAO and Store
                val rawEntities = e2e.database.scanLogDao().getVisibleLogsOnce(owner)
                assertEquals(1, rawEntities.size)
                assertEquals("LEGACY_RF", rawEntities.single().detectionType)
                assertEquals("SEVERE", rawEntities.single().threatLevel)
                assertEquals("OPEN", rawEntities.single().status)

                val storeLogs = e2e.scanLogStore.getVisibleLogsOnce(owner)
                val observedLogs = e2e.scanLogStore.observeLogs(owner).first()
                assertEquals(1, storeLogs.size)
                assertEquals(1, observedLogs.size)

                val mappedLog = storeLogs.single()
                assertEquals(DetectionType.MANUAL_INSPECTION, mappedLog.detectionTypeEnum)
                assertEquals(ThreatLevel.MEDIUM, mappedLog.threatLevelEnum)
                assertEquals(ScanLogStatus.ACTIVE, mappedLog.statusEnum)
                assertEquals(90, PrivacyPostureCalculator.calculateScore(storeLogs))

                // Query device_signatures through DAO, Repository, and Store
                val sigDaoList = e2e.database.deviceSignatureDao().observeAllForOwner(owner).first()
                val legacySig = sigDaoList.firstOrNull { it.id == "legacy_sig_01" }
                assertNotNull("Legacy signature row must be returned by DAO without throwing", legacySig)
                val sig = requireNotNull(legacySig)
                assertEquals("UNKNOWN_CAT", sig.category)
                assertEquals("EXTREME", sig.threatLevel)
                assertEquals(DeviceSignatureCategory.CONSUMER_ELECTRONICS, DeviceSignatureCategory.fromCode(sig.category))
                assertEquals(ThreatLevel.MEDIUM, ThreatLevel.fromCode(sig.threatLevel))

                val storeSigs = e2e.deviceSignatureStore.observeActive(owner).first()
                assertTrue("Legacy signature must be queryable through DeviceSignatureStore", storeSigs.any { it.id == "legacy_sig_01" })

                val repo = DeviceSignatureRepository(e2e.database.deviceSignatureDao())
                val digest = repo.buildVisionPromptCatalogDigest(listOf(sig))
                assertTrue(digest.contains("legacy_sig_01"))
            }
        }
    }

    // =========================================================================
    // 7. Concurrent AES-256 PDF Exports with Unicode Passphrases & JCA Priority
    // =========================================================================

    @Test
    fun e2e_t5_07_concurrentAes256PdfExportsWithUnicodePassphrasesPreserveKeyIsolationAndJcaPriority() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            cleanAuditReportsDir(e2e.app)
            E2ePdfOracle.assertJcaPriority1NotHijacked()
            val initialPriority1 = Security.getProviders()[0].name

            val passphrases = listOf(
                "P@ss!#€日本語42",
                "A\"B'C\\D#99",
                "Audit_Key_3!",
                "Suite#Zürich402"
            )
            val pdfService = PdfGenerationService(e2e.app)

            runBlocking {
                val exportedList = coroutineScope {
                    passphrases.mapIndexed { idx, passphrase ->
                        async(Dispatchers.IO) {
                            val marker = "Concurrent Export #${idx + 1}"
                            val log = ScanLog.create(
                                id = "conc_pdf_$idx",
                                title = marker,
                                detectionType = DetectionType.LENS_GLINT,
                                threatLevel = ThreatLevel.CRITICAL,
                                roomLocation = "Room #${idx + 1}",
                                notes = "Unique payload for $marker",
                                createdAtEpochMs = e2e.clock.wallTimeMs() + idx * 100L
                            )
                            pdfService.exportAuditPdf(
                                logs = listOf(log),
                                roomName = "Zone #${idx + 1}",
                                passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
                                auditorLabel = "Auditor #${idx + 1}"
                            ).getOrThrow()
                        }
                    }.awaitAll()
                }

                // All 4 must produce distinct existing PDF and companion GCM envelope files
                assertEquals(4, exportedList.size)
                assertEquals(4, exportedList.map { it.pdfFile.absolutePath }.toSet().size)
                val envelopes = exportedList.map { requireNotNull(it.encryptedEnvelopeFile) }
                assertEquals(4, envelopes.map { it.absolutePath }.toSet().size)

                for (i in passphrases.indices) {
                    val report = exportedList[i]
                    assertTrue(report.isEncrypted)
                    assertTrue(report.pdfFile.exists())
                    assertTrue(envelopes[i].exists())

                    // Own passphrase decrypts cleanly and matches exact report content
                    val text = E2ePdfOracle.extractPdfText(report.pdfFile, passphrases[i])
                    assertTrue(
                        "Report #$i must decrypt to its own unique content: $text",
                        text.contains("Concurrent Export #${i + 1}")
                    )
                    assertEquals(1, pdfService.verifyEncryptedPdfPageCount(report.pdfFile, passphrases[i]))

                    // Reject all other 3 passphrases + all legacy hardcoded/empty/null passwords
                    for (j in passphrases.indices) {
                        if (j != i) {
                            E2ePdfOracle.assertPasswordRejected(report.pdfFile, passphrases[j])
                        }
                    }
                    E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(report.pdfFile)
                }
            }

            E2ePdfOracle.assertJcaPriority1NotHijacked()
            assertEquals(
                "JCA Priority-1 provider must remain unchanged after concurrent AES-256 PDF exports",
                initialPriority1,
                Security.getProviders()[0].name
            )
        }
    }

    // =========================================================================
    // 8. AI Vision Service Hostile HTML / Truncated / Malformed JSON Responses
    // =========================================================================

    @Test
    fun e2e_t5_08_aiVisionServiceTruncatedHtmlAndHostileJsonResponsesDegradeGracefully() {
        val room = "Executive Room"

        // 1. HTML 502 error pages, truncated JSON, JSON array roots, empty/blank strings
        val malformedPayloads = listOf(
            "<html><head><title>502 Bad Gateway</title></head><body><h1>502 Bad Gateway</h1></body></html>",
            "<html><style>body{color:red}</style><body>502 Bad Gateway</body></html>",
            """{"overallRisk":"HIGH","detections":[{"objectName":"Hidden Cam","confidence":92,"boxXMin":100""",
            """[{"objectName":"Hidden Cam","confidence":95,"boxXMin":100,"boxYMin":100,"boxXMax":400,"boxYMax":400}]""",
            """[1, 2, 3, "corrupt"]""",
            "",
            "   \n\t  ",
            "```json\n```"
        )
        for (payload in malformedPayloads) {
            val (summary, devices) = AiObjectRecognitionService.parseVisionResponseJson(payload, room)
            assertTrue("Hostile payload must yield empty detections, got ${devices.size} for '$payload'", devices.isEmpty())
            assertTrue("Summary must be non-blank fallback", summary.isNotBlank())
        }

        // 2. Negative, NaN, Infinity, inverted & out-of-bounds normalized coordinates + null literals
        val hostileCoordsJson = """
            {
              "sceneSummary": "Hostile coordinate test",
              "detections": [
                {
                  "objectName": "Pinhole Charger Camera",
                  "deviceCategory": "HIDDEN_CAMERA",
                  "threatLevel": "CRITICAL",
                  "confidence": 999,
                  "matchedSignatureId": null,
                  "estimatedRangeMeters": -42.5,
                  "boxXMin": -500,
                  "boxYMin": -100,
                  "boxXMax": 5000,
                  "boxYMax": 9999
                },
                {
                  "objectName": "Dome Security Camera",
                  "deviceCategory": "SECURITY_CAMERA",
                  "threatLevel": "HIGH",
                  "confidence": 88,
                  "matchedSignatureId": "null",
                  "estimatedRangeMeters": 99999.0,
                  "boxXMin": "NaN",
                  "boxYMin": null,
                  "boxXMax": "Infinity",
                  "boxYMax": "-Infinity"
                },
                {
                  "objectName": "Inverted Coords Camera",
                  "deviceCategory": "SECURITY_CAMERA",
                  "threatLevel": "HIGH",
                  "confidence": 86,
                  "boxXMin": 0.85,
                  "boxYMin": 0.80,
                  "boxXMax": 0.15,
                  "boxYMax": 0.20
                },
                {
                  "objectName": "Negative Confidence Ghost",
                  "deviceCategory": "HIDDEN_CAMERA",
                  "confidence": -50,
                  "boxXMin": 100,
                  "boxYMin": 100,
                  "boxXMax": 300,
                  "boxYMax": 300
                }
              ]
            }
        """.trimIndent()

        val (_, sanitizedDevices) = AiObjectRecognitionService.parseVisionResponseJson(hostileCoordsJson, room)
        assertEquals("Negative-confidence ghost must be dropped; 3 valid devices must survive", 3, sanitizedDevices.size)
        for (dev in sanitizedDevices) {
            assertTrue("Confidence must clamp to 0..100", dev.confidence in 45..100)
            assertTrue("boxXMin must be finite & in 0.01..0.99", dev.boxXMin.isFinite() && dev.boxXMin in 0.01f..0.99f)
            assertTrue("boxYMin must be finite & in 0.01..0.99", dev.boxYMin.isFinite() && dev.boxYMin in 0.01f..0.99f)
            assertTrue("boxXMax must be finite & in 0.01..0.99", dev.boxXMax.isFinite() && dev.boxXMax in 0.01f..0.99f)
            assertTrue("boxYMax must be finite & in 0.01..0.99", dev.boxYMax.isFinite() && dev.boxYMax in 0.01f..0.99f)
            assertTrue("boxXMax must strictly exceed boxXMin", dev.boxXMax > dev.boxXMin)
            assertTrue("boxYMax must strictly exceed boxYMin", dev.boxYMax > dev.boxYMin)
            assertTrue("estimatedRangeMeters must clamp to 0..15m", dev.estimatedRangeMeters in 0f..15.0f)
            assertNull("JSON null / 'null' matchedSignatureId must never become literal 'null'", dev.matchedSignatureId)
        }

        // 3. 150 hallucinated objects (placeholders, sub-threshold, full-frame hallucinations) -> 100% filtered
        val placeholders = listOf("wall", "ceiling", "floor", "shadow", "none", "null", "empty room", "no camera", "nothing detected", "")
        val hallucinated150 = buildString {
            append("""{"sceneSummary":"Flood","detections":[""")
            for (i in 0 until 150) {
                if (i > 0) append(',')
                when {
                    i < 50 -> {
                        val name = placeholders[i % placeholders.size]
                        append("""{"objectName":"$name","confidence":95,"boxXMin":200,"boxYMin":200,"boxXMax":400,"boxYMax":400}""")
                    }
                    i < 100 -> {
                        append("""{"objectName":"LowConf Camera #$i","confidence":${i % 44},"boxXMin":200,"boxYMin":200,"boxXMax":400,"boxYMax":400}""")
                    }
                    else -> {
                        // Full-frame bounding box with confidence < 85 -> rejected by anti-hallucination area gate
                        append("""{"objectName":"FullFrame Hallucination #$i","confidence":72,"boxXMin":0,"boxYMin":0,"boxXMax":1000,"boxYMax":1000}""")
                    }
                }
            }
            append("]}")
        }
        val (_, filtered150) = AiObjectRecognitionService.parseVisionResponseJson(hallucinated150, room)
        assertTrue(
            "All 150 hallucinated placeholder/low-conf/full-frame objects must be filtered out (got ${filtered150.size})",
            filtered150.isEmpty()
        )

        // 4. 150 high-confidence objects piped into MultiModalFusionEngine stay bounded to maxLabelsOnScreen
        val flood150Valid = buildString {
            append("""{"sceneSummary":"Dense Flood","detections":[""")
            for (i in 0 until 150) {
                if (i > 0) append(',')
                append(
                    """{"objectName":"Camera Candidate #$i","deviceCategory":"SECURITY_CAMERA","threatLevel":"HIGH","confidence":${85 + (i % 15)},"boxXMin":100,"boxYMin":100,"boxXMax":250,"boxYMax":250}"""
                )
            }
            append("]}")
        }
        val (_, parsed150) = AiObjectRecognitionService.parseVisionResponseJson(flood150Valid, room)
        assertEquals(150, parsed150.size)
        val settings = AiDetectorSettings(maxLabelsOnScreen = 5)
        val boundedHud = MultiModalFusionEngine().fuse(
            aiDetections = parsed150.map { it.copy(detectedAtUptimeMs = 10_000L) },
            motionAnchors = emptyList(),
            opticalHotspots = emptyList(),
            sensorSnapshot = SensorSnapshot(),
            wirelessSignals = emptyList(),
            settings = settings,
            activeSignatures = emptyList(),
            nowUptimeMs = 10_500L
        )
        assertEquals("Fusion HUD must strictly cap 150 detections to maxLabelsOnScreen", 5, boundedHud.size)
    }

    // =========================================================================
    // 9. Rapid Account-Switch Storm -> Zero Leaked Listeners & Zero Leakage
    // =========================================================================

    @Test
    fun e2e_t5_09_rapidAccountSwitchStormLeavesZeroLeakedListenersAndZeroCrossUserState() {
        withE2eRule(
            CameraScoutE2eRule(
                cloudAvailable = true,
                useFakeSonarPort = true
            )
        ) { e2e ->
            val alice = SessionState.Authenticated("alice_storm", "alice@camerascout.test", "Alice")
            val bob = SessionState.Authenticated("bob_storm", "bob@camerascout.test", "Bob")
            val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID
            val fakeSonar = requireNotNull(e2e.fakeSonar)

            val aliceLog = ScanLog.create(
                id = "alice_storm_log",
                userId = alice.uid,
                title = "Alice Private IR Discovery",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Alice Suite",
                createdAtEpochMs = e2e.clock.wallTimeMs()
            )
            val bobLog = ScanLog.create(
                id = "bob_storm_log",
                userId = bob.uid,
                title = "Bob Private RF Discovery",
                detectionType = DetectionType.RF_WIRELESS,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Bob Office",
                signalStrengthDbm = -49,
                createdAtEpochMs = e2e.clock.wallTimeMs() + 50L
            )
            val aliceSig = DeviceSignatureEntity(
                id = "custom_alice_storm_sig",
                name = "Alice Custom Concealed Lens",
                category = DeviceSignatureCategory.HIDDEN_CAMERA.code,
                threatLevel = ThreatLevel.CRITICAL.name,
                cameraAppearance = "Pinhole behind smoke baffle",
                irCameraLook = "940nm glow",
                glintCameraLook = "Retro pinpoint",
                shapeGeometry = "CIRCULAR_APERTURE_DOME",
                aspectRatioMin = 0.7f,
                aspectRatioMax = 1.3f,
                hasDarkApertureCore = true,
                emitsNearIr = true,
                hasRetroReflectiveGlint = true,
                expectedMagneticMinUt = 70f,
                expectedMagneticMaxUt = 160f,
                acRippleExpected = true,
                wirelessSignatureHint = "AliceStormOUI",
                commonConcealmentHosts = "Ceiling Baffle",
                inspectionChecklist = "Inspect baffle",
                isActiveInDetector = true,
                isCustomUserEntry = true,
                ownerUserId = alice.uid
            )
            val bobSig = aliceSig.copy(
                id = "custom_bob_storm_sig",
                name = "Bob Custom Tracker Profile",
                category = DeviceSignatureCategory.TRACKER_RF_BUG.code,
                wirelessSignatureHint = "BobStormOUI",
                ownerUserId = bob.uid
            )

            runBlocking {
                e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
                e2e.scanLogStore.createLog(alice.uid, aliceLog).getOrThrow()
                e2e.scanLogStore.createLog(bob.uid, bobLog).getOrThrow()
                e2e.deviceSignatureStore.upsertCustom(alice.uid, aliceSig).getOrThrow()
                e2e.deviceSignatureStore.upsertCustom(bob.uid, bobSig).getOrThrow()
            }

            // Populate matching owner-scoped cloud snapshot flows so reconciliation never wipes seeded records
            e2e.scanLogCloudPort.snapshotFlowFor(alice.uid).value = listOf(aliceLog)
            e2e.scanLogCloudPort.snapshotFlowFor(bob.uid).value = listOf(bobLog)
            e2e.signatureCloudPort.snapshotFlowFor(alice.uid).value = listOf(aliceSig)
            e2e.signatureCloudPort.snapshotFlowFor(bob.uid).value = listOf(bobSig)

            val cycleSequence = listOf(
                SessionState.LocalGuest,
                alice,
                SessionState.LocalGuest,
                bob,
                alice,
                SessionState.LocalGuest
            )

            // Execute 5 full cycles of LocalGuest -> Alice -> LocalGuest -> Bob -> Alice -> LocalGuest
            repeat(5) { round ->
                for ((stepIdx, targetSession) in cycleSequence.withIndex()) {
                    e2e.authRepo.setSession(targetSession)
                    if (targetSession is SessionState.Authenticated) {
                        // Ensure subscriptions genuinely spin up on early rounds & the final authenticated hop
                        val isFinalAuthHop = round == 4 && stepIdx == cycleSequence.lastIndex - 1
                        if (round < 2 || isFinalAuthHop) {
                            assertTrue(
                                "Cloud subscriptions must attach for ${targetSession.uid}",
                                awaitCondition {
                                    e2e.scanLogCloudPort.activeSubscriptions.get() >= 1 &&
                                        e2e.signatureCloudPort.activeSubscriptions.get() >= 1
                                }
                            )
                        }
                        fakeSonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
                        e2e.container.setFocusedScanSignature(DeviceSignatureCatalog.defaultSignatures.first())
                    } else if (round == 4 && stepIdx == 2) {
                        assertTrue(
                            "Intermediate LocalGuest step must drop prior listeners cleanly",
                            awaitCondition {
                                e2e.scanLogCloudPort.activeSubscriptions.get() == 0 &&
                                    e2e.signatureCloudPort.activeSubscriptions.get() == 0
                            }
                        )
                    } else {
                        Thread.yield()
                    }
                }
            }

            // Wait for final LocalGuest cleanup to finish cleanly
            val settled = awaitCondition(timeoutMs = 5_000L) {
                e2e.authRepo.sessionState.value == SessionState.LocalGuest &&
                    e2e.scanLogCloudPort.activeSubscriptions.get() == 0 &&
                    e2e.signatureCloudPort.activeSubscriptions.get() == 0 &&
                    fakeSonar.sonarMode.value == UltrasonicSonarMode.STANDBY &&
                    e2e.container.focusedScanSignature.value == null
            }
            assertTrue("Final LocalGuest teardown must settle without leaked listeners", settled)
            assertEquals("Zero scan-log cloud listeners may survive storm", 0, e2e.scanLogCloudPort.activeSubscriptions.get())
            assertEquals("Zero signature cloud listeners may survive storm", 0, e2e.signatureCloudPort.activeSubscriptions.get())
            assertEquals(UltrasonicSonarMode.STANDBY, fakeSonar.sonarMode.value)
            assertTrue("Active sonar must have been paused during sign-out cleanup", fakeSonar.pauseOrStopCalls >= 1)
            assertNull("focusedScanSignature must be cleared to null", e2e.container.focusedScanSignature.value)

            // Strict zero cross-user leakage after the storm
            runBlocking {
                val bobVisibleLogs = e2e.scanLogStore.getVisibleLogsOnce(bob.uid)
                assertTrue("Bob must still see his own log", bobVisibleLogs.any { it.id == bobLog.id })
                assertTrue("Bob must NEVER see Alice's logs", bobVisibleLogs.none { it.id == aliceLog.id || it.userId == alice.uid })

                val bobVisibleSigs = e2e.deviceSignatureStore.observeAll(bob.uid).first()
                assertTrue("Bob must still see his own custom signature", bobVisibleSigs.any { it.id == bobSig.id })
                assertTrue("Bob must NEVER see Alice's custom signatures", bobVisibleSigs.none { it.id == aliceSig.id || it.ownerUserId == alice.uid })

                val guestVisibleLogs = e2e.scanLogStore.getVisibleLogsOnce(guestOwner)
                assertTrue("LocalGuest must never see Alice or Bob logs", guestVisibleLogs.isEmpty())
            }
            assertTrue(
                "Zero Alice logs may ever upload under Bob's cloud key",
                e2e.scanLogCloudPort.upsertedByUser[bob.uid].orEmpty().none { it.id == aliceLog.id }
            )
            assertTrue(
                "Zero Alice signatures may ever upload under Bob's cloud key",
                e2e.signatureCloudPort.uploadedByUser[bob.uid].orEmpty().none { it.id == aliceSig.id }
            )
        }
    }

    // =========================================================================
    // 10. Device Signature Bulk Category Toggle & Custom Matcher Integrity
    // =========================================================================

    @Test
    fun e2e_t5_10_deviceSignatureBulkCategoryToggleAndCustomMatcherIntegrity() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            val owner = SessionState.LOCAL_GUEST_OWNER_ID
            val customSig = DeviceSignatureEntity(
                id = "custom_adversarial_cam_10",
                name = "Custom Vent Micro-Camera X10",
                category = DeviceSignatureCategory.HIDDEN_CAMERA.code,
                threatLevel = ThreatLevel.CRITICAL.name,
                cameraAppearance = "Recessed 1mm pinhole glass lens behind aluminum vent louver",
                irCameraLook = "940nm dim violet emitter",
                glintCameraLook = "Crisp circular retro-glint",
                shapeGeometry = "CIRCULAR_APERTURE_DOME",
                aspectRatioMin = 0.70f,
                aspectRatioMax = 1.30f,
                hasDarkApertureCore = true,
                emitsNearIr = true,
                hasRetroReflectiveGlint = true,
                expectedMagneticMinUt = 85f,
                expectedMagneticMaxUt = 165f,
                acRippleExpected = true,
                wirelessSignatureHint = "QuantumCamUniqueOUI99",
                commonConcealmentHosts = "HVAC Vent Louver",
                inspectionChecklist = "Remove louver grille and inspect wiring cavity",
                isActiveInDetector = true,
                isCustomUserEntry = true,
                ownerUserId = owner
            )

            val trackedCandidate = AiRecognizedDevice(
                objectName = "Unknown Vent Fixture",
                concealmentHost = "Ceiling Vent",
                threatLevel = "MEDIUM",
                confidence = 70,
                explanation = "Tracked spatial anchor",
                mitigationStep = "Inspect",
                boxCenterX = 0.50f,
                boxCenterY = 0.50f,
                boxXMin = 0.30f,
                boxYMin = 0.30f,
                boxXMax = 0.70f,
                boxYMax = 0.70f,
                shapeProfile = "Circular Lens / Dome Profile",
                hasDarkApertureCore = true
            )
            val irSpot = OpticalAnomalyPoint(
                normalizedX = 0.50f,
                normalizedY = 0.50f,
                intensity = 0.95f,
                isSpecularGlint = false,
                signatureKind = "IR_SIGNAL"
            )
            val magSnap = SensorSnapshot(
                magnitudeUt = 115f,
                baselineUt = 45f,
                deltaUt = 70f,
                acRippleRmsUt = 3.2f
            )
            val uniqueRf = listOf(
                WirelessSignalItem(
                    id = "rf_custom_10",
                    nameOrSsid = "QuantumCamUniqueOUI99",
                    bssidOrMac = "AA:BB:CC:11:22:33",
                    rssiDbm = -42,
                    frequencyMhz = 2437,
                    protocol = "Wi-Fi 2.4GHz",
                    vendorHint = "QuantumCamUniqueOUI99",
                    isHiddenSsid = false,
                    threatLevel = "CRITICAL",
                    riskReason = "Custom vendor OUI match"
                )
            )
            val aiDetectionForHydration = AiRecognizedDevice(
                objectName = customSig.name,
                concealmentHost = "Vent",
                threatLevel = "HIGH",
                confidence = 88,
                explanation = "AI detection",
                mitigationStep = "",
                deviceCategory = "CONSUMER_ELECTRONICS",
                cameraVisualCues = ""
            )

            runBlocking {
                e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
                e2e.deviceSignatureStore.upsertCustom(owner, customSig).getOrThrow()

                val initialAll = e2e.deviceSignatureStore.observeAll(owner).first()
                assertTrue("Default catalog + custom entry must be seeded", initialAll.size > DeviceSignatureCatalog.defaultSignatures.size)
                assertTrue(initialAll.any { it.id == customSig.id && it.isActiveInDetector })

                // 1. Bulk-disable HIDDEN_CAMERA ONLY -> verify zero spillover into other categories
                e2e.deviceSignatureStore.bulkSetCategoryActive(
                    ownerUserId = owner,
                    category = DeviceSignatureCategory.HIDDEN_CAMERA,
                    isActive = false
                ).getOrThrow()

                val allAfterDisable = e2e.deviceSignatureStore.observeAll(owner).first()
                val activeAfterDisable = e2e.deviceSignatureStore.observeActive(owner).first()
                val hiddenEntries = allAfterDisable.filter { it.category == DeviceSignatureCategory.HIDDEN_CAMERA.code }
                val otherEntries = allAfterDisable.filter { it.category != DeviceSignatureCategory.HIDDEN_CAMERA.code }

                assertTrue("Expected built-in + custom HIDDEN_CAMERA rows", hiddenEntries.size >= 2)
                assertTrue("All HIDDEN_CAMERA profiles (including custom) must be disabled", hiddenEntries.all { !it.isActiveInDetector })
                assertTrue("All other categories must remain enabled", otherEntries.isNotEmpty() && otherEntries.all { it.isActiveInDetector })
                assertTrue(
                    "Active catalog query must exclude all disabled HIDDEN_CAMERA rows",
                    activeAfterDisable.none { it.category == DeviceSignatureCategory.HIDDEN_CAMERA.code }
                )

                // Matcher & catalog hydration MUST immediately exclude disabled HIDDEN_CAMERA profiles
                val disabledMatch = DeviceSignatureMatcher.matchTrackedObject(
                    tracked = trackedCandidate,
                    nearbySpot = irSpot,
                    sensorSnapshot = magSnap,
                    wirelessSignals = uniqueRf,
                    activeSignatures = allAfterDisable
                )
                if (disabledMatch != null) {
                    assertNotEquals(
                        "Disabled HIDDEN_CAMERA category must never match",
                        DeviceSignatureCategory.HIDDEN_CAMERA.code,
                        disabledMatch.signature.category
                    )
                    assertNotEquals(customSig.id, disabledMatch.signature.id)
                }
                assertNull(
                    "Disabled custom signature alone must yield null match",
                    DeviceSignatureMatcher.matchTrackedObject(
                        tracked = trackedCandidate,
                        nearbySpot = irSpot,
                        sensorSnapshot = magSnap,
                        wirelessSignals = uniqueRf,
                        activeSignatures = listOf(allAfterDisable.single { it.id == customSig.id })
                    )
                )
                val unhydrated = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(aiDetectionForHydration, allAfterDisable)
                assertNull("Disabled custom signature must NOT hydrate AI detections", unhydrated.matchedSignatureId)
                assertEquals("", unhydrated.cameraVisualCues)

                // 2. Toggle HIDDEN_CAMERA back ON -> cleanly re-enabled & custom signature immediately matches
                e2e.deviceSignatureStore.bulkSetCategoryActive(
                    ownerUserId = owner,
                    category = DeviceSignatureCategory.HIDDEN_CAMERA,
                    isActive = true
                ).getOrThrow()

                val allAfterReEnable = e2e.deviceSignatureStore.observeAll(owner).first()
                val activeAfterReEnable = e2e.deviceSignatureStore.observeActive(owner).first()
                assertTrue(
                    "Re-enabling HIDDEN_CAMERA must reactivate all rows including custom",
                    allAfterReEnable.filter { it.category == DeviceSignatureCategory.HIDDEN_CAMERA.code }.all { it.isActiveInDetector }
                )
                assertTrue(activeAfterReEnable.any { it.id == customSig.id })

                val reEnabledMatch = requireNotNull(
                    DeviceSignatureMatcher.matchTrackedObject(
                        tracked = trackedCandidate,
                        nearbySpot = irSpot,
                        sensorSnapshot = magSnap,
                        wirelessSignals = uniqueRf,
                        activeSignatures = activeAfterReEnable
                    )
                )
                assertEquals(
                    "Re-enabled custom signature must immediately win multi-modal match",
                    customSig.id,
                    reEnabledMatch.signature.id
                )
                assertTrue("Expected high multi-modal match score >= 90", reEnabledMatch.matchScore >= 90)

                val hydrated = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(aiDetectionForHydration, activeAfterReEnable)
                assertEquals(customSig.id, hydrated.matchedSignatureId)
                assertEquals(DeviceSignatureCategory.HIDDEN_CAMERA.code, hydrated.deviceCategory)
                assertEquals(customSig.cameraAppearance, hydrated.cameraVisualCues)
                assertEquals(customSig.inspectionChecklist, hydrated.mitigationStep)
            }
        }
    }

    // =========================================================================
    // 11. Privacy Posture Score & Covert Alert Feedback Under Extreme Volume
    // =========================================================================

    @Test
    fun e2e_t5_11_privacyPostureScoreAndCovertAlertFeedbackBoundsUnderExtremeVolume() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            val owner = SessionState.LOCAL_GUEST_OWNER_ID
            val baseTime = e2e.clock.wallTimeMs()

            runBlocking {
                val mixed250 = (0 until 250).map { i ->
                    val status = if (i < 180) ScanLogStatus.ACTIVE else ScanLogStatus.RESOLVED
                    val threat = when {
                        i < 80 -> ThreatLevel.CRITICAL
                        i < 140 -> ThreatLevel.HIGH
                        i < 180 -> ThreatLevel.LOW
                        i % 3 == 0 -> ThreatLevel.CRITICAL
                        i % 3 == 1 -> ThreatLevel.HIGH
                        else -> ThreatLevel.LOW
                    }
                    ScanLog.create(
                        id = "vol_log_$i",
                        userId = owner,
                        title = "Volume Threat #$i",
                        detectionType = DetectionType.entries[i % DetectionType.entries.size],
                        threatLevel = threat,
                        status = status,
                        roomLocation = "Sector ${i % 10}",
                        createdAtEpochMs = baseTime + i
                    )
                }

                e2e.database.scanLogDao().upsertAll(
                    mixed250.map { it.toEntity(ownerUserId = owner, syncState = SyncStatus.SYNCED, nowEpochMs = baseTime) }
                )

                val persistedMixed = e2e.scanLogStore.getVisibleLogsOnce(owner)
                assertEquals(250, persistedMixed.size)

                val overwhelmedScore = PrivacyPostureCalculator.calculateScore(persistedMixed)
                assertTrue("Score must clamp strictly in 0..100", overwhelmedScore in 0..100)
                assertEquals("Overwhelming active critical volume must clamp cleanly to 0", 0, overwhelmedScore)

                // Verify intermediate subset scores also clamp strictly within 0..100
                assertEquals(100, PrivacyPostureCalculator.calculateScore(emptyList()))
                assertEquals(72, PrivacyPostureCalculator.calculateScore(listOf(mixed250[0]))) // 1 ACTIVE CRITICAL (-28)
                assertEquals(82, PrivacyPostureCalculator.calculateScore(listOf(mixed250[80]))) // 1 ACTIVE HIGH (-18)
                assertEquals(96, PrivacyPostureCalculator.calculateScore(listOf(mixed250[140]))) // 1 ACTIVE LOW (-4)

                // Resolve all 250 logs -> score must recover cleanly to 100
                val allResolvedEntities = mixed250.map {
                    it.copy(status = ScanLogStatus.RESOLVED.name)
                        .toEntity(ownerUserId = owner, syncState = SyncStatus.SYNCED, nowEpochMs = baseTime + 500L)
                }
                e2e.database.scanLogDao().upsertAll(allResolvedEntities)

                val persistedResolved = e2e.scanLogStore.getVisibleLogsOnce(owner)
                assertEquals(250, persistedResolved.size)
                assertEquals(
                    "Resolving all 250 logs must restore Privacy Posture Index to 100",
                    100,
                    PrivacyPostureCalculator.calculateScore(persistedResolved)
                )
            }

            // AlertFeedbackController: 50 rapid alerts with audioAllowed = false -> strictly 0 audio calls
            val feedback = e2e.alertFeedback
            feedback.resetCounters()
            val intensities = floatArrayOf(-1.0f, 0.0f, 0.25f, 0.65f, 0.95f, 2.5f)
            repeat(50) { idx ->
                feedback.triggerAlert(
                    intensityRatio = intensities[idx % intensities.size],
                    audioAllowed = false,
                    hapticEnabled = true
                )
            }
            assertEquals("Covert audioAllowed=false must yield strictly 0 audio calls across 50 alerts", 0, feedback.audioEmitCount)
            assertEquals("Silent haptic feedback must still fire for all 50 alerts", 50, feedback.hapticEmitCount)

            // Both audio and haptic suppressed -> counters stay frozen
            repeat(20) {
                feedback.triggerAlert(intensityRatio = 1.0f, audioAllowed = false, hapticEnabled = false)
            }
            assertEquals(0, feedback.audioEmitCount)
            assertEquals(50, feedback.hapticEmitCount)

            // Re-enabling audio outside covert mode restores normal tone counting
            feedback.triggerAlert(intensityRatio = 0.85f, audioAllowed = true, hapticEnabled = true)
            assertEquals(1, feedback.audioEmitCount)
            assertEquals(51, feedback.hapticEmitCount)
        }
    }

    // =========================================================================
    // 12. CameraFrameCaptureBuffer Recycled Bitmap & Concurrent Cancel Safety
    // =========================================================================

    @Test
    fun e2e_t5_12_cameraFrameCaptureBufferRecycledBitmapAndConcurrentCancelSafety() {
        // 1. Recycled bitmap -> safe empty ByteArray & unusable frame check
        val recycled = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        recycled.recycle()
        assertTrue(recycled.isRecycled)
        assertEquals(0, CameraFrameCaptureBuffer.encodeBitmapToJpeg(recycled).size)
        assertFalse(CameraFrameCaptureBuffer.isUsableCameraFrame(recycled))

        // 2. Large landscape & portrait bitmaps downscale cleanly under maxDimension without recycling caller bitmap
        val largeLandscape = Bitmap.createBitmap(2_400, 1_200, Bitmap.Config.ARGB_8888)
        try {
            largeLandscape.eraseColor(Color.rgb(64, 128, 192))
            val landscapeBytes = CameraFrameCaptureBuffer.encodeBitmapToJpeg(
                bitmap = largeLandscape,
                maxDimension = 512,
                quality = 85
            )
            assertFalse("Caller's source bitmap must remain unrecycled", largeLandscape.isRecycled)
            assertTrue("Encoded landscape JPEG must be non-empty", landscapeBytes.isNotEmpty())
            val decodedLandscape = requireNotNull(BitmapFactory.decodeByteArray(landscapeBytes, 0, landscapeBytes.size))
            try {
                assertTrue("Downscaled width must be <= 512 (was ${decodedLandscape.width})", decodedLandscape.width <= 512)
                assertTrue("Downscaled height must be <= 512 (was ${decodedLandscape.height})", decodedLandscape.height <= 512)
                assertEquals(512, decodedLandscape.width)
                assertEquals(256, decodedLandscape.height)
            } finally {
                decodedLandscape.recycle()
            }
        } finally {
            largeLandscape.recycle()
        }

        val largePortrait = Bitmap.createBitmap(1_000, 2_000, Bitmap.Config.ARGB_8888)
        try {
            largePortrait.eraseColor(Color.rgb(180, 90, 45))
            val portraitBytes = CameraFrameCaptureBuffer.encodeBitmapToJpeg(
                bitmap = largePortrait,
                maxDimension = 400,
                quality = 80
            )
            assertFalse("Caller's portrait bitmap must remain unrecycled", largePortrait.isRecycled)
            assertTrue("Encoded portrait JPEG must be non-empty", portraitBytes.isNotEmpty())
            val decodedPortrait = requireNotNull(BitmapFactory.decodeByteArray(portraitBytes, 0, portraitBytes.size))
            try {
                assertTrue("Downscaled portrait width must be <= 400", decodedPortrait.width <= 400)
                assertTrue("Downscaled portrait height must be <= 400", decodedPortrait.height <= 400)
                assertEquals(200, decodedPortrait.width)
                assertEquals(400, decodedPortrait.height)
            } finally {
                decodedPortrait.recycle()
            }
        } finally {
            largePortrait.recycle()
        }

        // 3. Concurrent captureNextFrame + cancelPending() returns null cleanly with zero JobCancellationException
        runBlocking {
            val buffer = CameraFrameCaptureBuffer()
            repeat(8) {
                coroutineScope {
                    val captureJob = async(Dispatchers.Default) {
                        buffer.captureNextFrame(
                            viewportAspectRatio = 0.75f,
                            useFrontCamera = false,
                            timeoutMs = 5_000L
                        )
                    }
                    val cancellerJob = launch(Dispatchers.Default) {
                        while (!captureJob.isCompleted) {
                            buffer.cancelPending()
                            yield()
                        }
                    }
                    val captured = captureJob.await()
                    cancellerJob.join()
                    assertNull("Concurrent cancelPending() must resolve captureNextFrame cleanly to null", captured)
                }
            }

            // Superseding one captureNextFrame with another + cancelPending() also returns null for both
            coroutineScope {
                val firstCapture = async(Dispatchers.Default) {
                    buffer.captureNextFrame(viewportAspectRatio = 0.75f, useFrontCamera = false, timeoutMs = 5_000L)
                }
                val secondCapture = async(Dispatchers.Default) {
                    yield()
                    buffer.captureNextFrame(viewportAspectRatio = 1.33f, useFrontCamera = true, timeoutMs = 5_000L)
                }
                val canceller = launch(Dispatchers.Default) {
                    while (!firstCapture.isCompleted || !secondCapture.isCompleted) {
                        buffer.cancelPending()
                        yield()
                    }
                }
                assertNull("First superseded capture must return null without throwing", firstCapture.await())
                assertNull("Second cancelled capture must return null without throwing", secondCapture.await())
                canceller.join()
            }
        }
    }
}
