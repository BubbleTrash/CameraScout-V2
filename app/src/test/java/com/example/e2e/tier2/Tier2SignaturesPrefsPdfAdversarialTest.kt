package com.example.e2e.tier2

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.local.SignatureIdNormalizer
import com.example.data.local.SyncStatus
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
import com.example.data.model.SensorSnapshot
import com.example.data.model.ThreatLevel
import com.example.data.network.NetworkReconnectMonitor
import com.example.data.network.NetworkReconnectSource
import com.example.data.pdf.PdfGenerationService
import com.example.data.pdf.PdfPassphrasePolicy
import com.example.data.preferences.DebouncedPreferenceWriter
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.repository.CustomDeviceSignatureCloudRepository
import com.example.data.repository.CustomSignatureCloudSyncPort
import com.example.data.repository.SignatureCloudSyncState
import com.example.data.repository.SignatureSyncCoordinator
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.E2ePdfOracle
import com.example.e2e.harness.FakeMonotonicClock
import com.example.ui.signatures.SignatureVaultViewModel
import com.example.util.DeviceSignatureMatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.security.Security
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tier 2 Adversarial E2E Suite — Features F06, F07, F08, F09 (28 tests).
 *
 * Exercises failure modes, resilience, isolation, cryptographic enforcement, and locale safety
 * across the Room signature catalog & migration (F06), multi-tenant signature cloud sync &
 * tombstone durability (F07), DataStore preferences corruption/clamping/locale recovery (F08),
 * and ISO-32000 AES-256 PDF audit export & FileProvider hygiene (F09).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier2SignaturesPrefsPdfAdversarialTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val migrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        CameraScoutSignatureDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    private lateinit var context: Context

    @Before
    fun setUp() {
        E2eHardwareShadows.resetFileProviderCache()
        context = ApplicationProvider.getApplicationContext()
        File(context.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR).deleteRecursively()
    }

    private fun withE2eRule(
        rule: CameraScoutE2eRule,
        block: (CameraScoutE2eRule) -> Unit
    ) {
        rule.apply(
            object : Statement() {
                override fun evaluate() {
                    block(rule)
                }
            },
            Description.createTestDescription(javaClass, "e2e")
        ).evaluate()
    }

    private fun customSignature(
        id: String,
        name: String = "Custom Pinhole Sensor",
        category: String = DeviceSignatureCategory.HIDDEN_CAMERA.code,
        ownerUserId: String = SessionState.LOCAL_GUEST_OWNER_ID,
        isActive: Boolean = true,
        syncState: String = SyncStatus.SYNCED
    ): DeviceSignatureEntity = DeviceSignatureEntity(
        id = id,
        name = name,
        category = category,
        threatLevel = ThreatLevel.HIGH.name,
        cameraAppearance = "Recessed 2mm pinhole aperture behind matte bezel",
        irCameraLook = "Dim 940nm pinpoint emitter glow",
        glintCameraLook = "Tight specular retro-reflection pinpoint",
        shapeGeometry = "COMPACT_RECT_BLOCK",
        aspectRatioMin = 0.6f,
        aspectRatioMax = 1.6f,
        hasDarkApertureCore = true,
        emitsNearIr = true,
        hasRetroReflectiveGlint = true,
        expectedMagneticMinUt = 60f,
        expectedMagneticMaxUt = 180f,
        acRippleExpected = true,
        wirelessSignatureHint = "ESP32-CAM hidden AP",
        commonConcealmentHosts = "Wall charger, smoke detector",
        inspectionChecklist = "Inspect pinhole seam and measure localized flux",
        isActiveInDetector = isActive,
        isCustomUserEntry = true,
        ownerUserId = ownerUserId,
        syncState = syncState,
        updatedAtEpochMs = 1_735_689_600_000L
    )

    private fun createIsolatedPrefs(fileName: String): Pair<androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>, PreferencesRepository> {
        val file = File(tempFolder.root, fileName)
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { file }
        )
        return dataStore to PreferencesRepository(dataStore)
    }

    // ============================================================================================
    // F06 — Room Signature Database, Legacy Deduplication, ID Normalization & Migration (7 tests)
    // ============================================================================================

    @Test
    fun e2e_t2_f06_01_legacyDuplicateRowPurgedAndCatalogContains32UniqueProfiles() = runBlocking {
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val dao = db.deviceSignatureDao()
            val repo = DeviceSignatureRepository(dao)

            // Inject superseded v1 duplicate plus a user-muted built-in row
            dao.upsertSignature(
                DeviceSignatureCatalog.defaultSignatures.first().copy(
                    id = "elec_indoor_security_cam",
                    ownerUserId = DeviceSignatureEntity.BUILT_IN_OWNER_ID,
                    isCustomUserEntry = false
                )
            )
            repo.ensureSeeded()
            repo.setSignatureActive("cam_usb_wall_charger", false)

            // Re-seed idempotently: duplicate remains purged and mute state must be preserved
            repo.ensureSeeded()

            val all = repo.observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            assertEquals("Built-in catalog must have exactly 32 unique profiles", 32, all.size)
            assertEquals("All built-in IDs must be unique", 32, all.map { it.id }.toSet().size)
            assertNull(
                "Legacy duplicate elec_indoor_security_cam must be removed",
                all.firstOrNull { it.id == "elec_indoor_security_cam" }
            )
            assertNotNull(
                "Replacement smart sensor profile must exist",
                all.firstOrNull { it.id == "elec_smart_door_window_sensor" }
            )
            assertFalse(
                "Re-seeding must not overwrite user mute toggle",
                all.first { it.id == "cam_usb_wall_charger" }.isActiveInDetector
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f06_02_hostilePathTraversalBlankAndOversizedIdsCanonicalizeWithoutCollisions() = runBlocking {
        val validRegex = Regex("^[a-zA-Z0-9_\\-]{1,128}$")
        val hostileInputs = listOf(
            "",
            "    ",
            "../users/bob/custom_device_signatures/steal",
            "a/b/c?token=1#frag",
            "a b c",
            "$$$",
            "###",
            "z".repeat(250)
        )

        val normalizedIds = hostileInputs.map { SignatureIdNormalizer.canonicalId(it, prefix = "custom") }
        normalizedIds.forEachIndexed { idx, id ->
            assertTrue(
                "Normalized ID for input[$idx]='${hostileInputs[idx]}' failed Firestore regex: '$id'",
                validRegex.matches(id)
            )
        }
        assertEquals(
            "Distinct hostile inputs must never collide onto a single constant ID",
            hostileInputs.size,
            normalizedIds.toSet().size
        )

        // Verify persistence through DeviceSignatureRepository enforces canonical IDs end-to-end
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            val savedA = repo.addCustomSignature(customSignature(id = "../evil/path"))
            val savedB = repo.addCustomSignature(customSignature(id = "???"))
            assertTrue(validRegex.matches(savedA.id))
            assertTrue(validRegex.matches(savedB.id))
            assertNotEquals(savedA.id, savedB.id)
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f06_03_mutedBuiltInAndCustomSignaturesExcludedFromActiveFlowAndMatcher() = runBlocking {
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            repo.ensureSeeded()

            val custom = repo.addCustomSignature(
                customSignature(
                    id = "custom_muted_charger",
                    name = "Muted Custom Charger Cam",
                    isActive = false
                )
            )
            repo.setSignatureActive("cam_usb_wall_charger", false)

            val all = repo.observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            val active = repo.observeActiveForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()

            assertTrue(all.any { it.id == "cam_usb_wall_charger" })
            assertTrue(all.any { it.id == custom.id })
            assertFalse("Muted built-in must be excluded from active flow", active.any { it.id == "cam_usb_wall_charger" })
            assertFalse("Muted custom must be excluded from active flow", active.any { it.id == custom.id })

            // Even if caller passes muted entities directly, matcher and hydrator MUST refuse them
            val mutedOnly = all.filter { it.id == "cam_usb_wall_charger" || it.id == custom.id }
            val tracked = AiRecognizedDevice(
                objectName = "USB Wall Charger Pinhole Camera",
                concealmentHost = "Wall outlet",
                threatLevel = "CRITICAL",
                confidence = 92,
                explanation = "Pinhole lens detected",
                mitigationStep = "Unplug and inspect",
                boxXMin = 0.35f,
                boxYMin = 0.35f,
                boxXMax = 0.65f,
                boxYMax = 0.65f,
                shapeProfile = "Compact Rect Block",
                hasDarkApertureCore = true
            )
            val irSpot = OpticalAnomalyPoint(
                normalizedX = 0.5f,
                normalizedY = 0.5f,
                intensity = 0.92f,
                isSpecularGlint = false,
                signatureKind = "IR_SIGNAL"
            )
            val elevatedMag = SensorSnapshot(magnitudeUt = 135f, deltaUt = 85f, acRippleRmsUt = 4.5f)

            assertNull(
                "Muted signatures must never match in DeviceSignatureMatcher.matchTrackedObject",
                DeviceSignatureMatcher.matchTrackedObject(tracked, irSpot, elevatedMag, emptyList(), mutedOnly)
            )
            val hydrated = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(tracked, mutedOnly)
            assertNull(
                "Muted signatures must never hydrate AI detections",
                hydrated.matchedSignatureId
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f06_04_signatureVaultViewModelRejectsBlankAndWhitespaceCustomName() {
        val rule = CameraScoutE2eRule(grantAllPermissionsOnStart = true)
        withE2eRule(rule) { e2e ->
            runBlocking {
                e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
                val vm = SignatureVaultViewModel(e2e.container)

                vm.saveCustomSignature(
                    name = "   \t\n  ",
                    category = DeviceSignatureCategory.HIDDEN_CAMERA,
                    threatLevel = ThreatLevel.CRITICAL,
                    cameraAppearance = "Pinhole",
                    wirelessHint = "ESP",
                    concealmentHosts = "Clock"
                )

                val customRows = e2e.database.deviceSignatureDao()
                    .getCustomForOwnerOnce(SessionState.LOCAL_GUEST_OWNER_ID)
                assertTrue("Blank custom signature name must never persist to Room", customRows.isEmpty())
                assertEquals(
                    "Signature name is required.",
                    e2e.container.statusMessage.value
                )
            }
        }
    }

    @Test
    fun e2e_t2_f06_05_builtInSignaturesProtectedFromCustomDeletePaths() {
        val rule = CameraScoutE2eRule(grantAllPermissionsOnStart = true)
        withE2eRule(rule) { e2e ->
            runBlocking {
                e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
                val repo = DeviceSignatureRepository(e2e.database.deviceSignatureDao())
                val builtIn = repo.observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID)
                    .first()
                    .first { !it.isCustomUserEntry }

                val vm = SignatureVaultViewModel(e2e.container)
                vm.requestDeleteCustom(builtIn)
                assertNull(
                    "Built-in signature must never enter pendingDeleteSignature dialog state",
                    vm.uiState.value.pendingDeleteSignature
                )

                // Direct repository/store deletion attempts must also leave built-in rows untouched
                repo.deleteCustomSignature(builtIn.id)
                repo.hardDeleteCustomForOwner(SessionState.LOCAL_GUEST_OWNER_ID, builtIn.id)
                e2e.deviceSignatureStore.deleteCustom(SessionState.LOCAL_GUEST_OWNER_ID, builtIn.id)

                val remaining = repo.observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
                assertTrue(
                    "Built-in signature '${builtIn.id}' must survive custom delete calls",
                    remaining.any { it.id == builtIn.id && !it.isCustomUserEntry }
                )
            }
        }
    }

    @Test
    fun e2e_t2_f06_06_unknownCategoryFallsBackSafelyWhileNetworkAndSmartHomeRoundTrip() = runBlocking {
        assertEquals(
            DeviceSignatureCategory.CONSUMER_ELECTRONICS,
            DeviceSignatureCategory.fromCode("UNKNOWN_FUTURE_CATEGORY")
        )
        assertEquals(
            DeviceSignatureCategory.NETWORK_INFRASTRUCTURE,
            DeviceSignatureCategory.fromCode("network_infrastructure")
        )
        assertEquals(
            DeviceSignatureCategory.SMART_HOME_SENSOR,
            DeviceSignatureCategory.fromCode("SMART_HOME_SENSOR")
        )

        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            repo.addCustomSignature(
                customSignature(
                    id = "custom_net_ap",
                    name = "Rogue PoE Injector",
                    category = DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.code
                )
            )
            repo.addCustomSignature(
                customSignature(
                    id = "custom_smart_pir",
                    name = "Zigbee PIR Motion Hub",
                    category = DeviceSignatureCategory.SMART_HOME_SENSOR.code
                )
            )
            val rows = repo.getLocalCustomSignaturesForOwner(SessionState.LOCAL_GUEST_OWNER_ID)
            assertEquals(
                DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.code,
                rows.first { it.id == "custom_net_ap" }.category
            )
            assertEquals(
                DeviceSignatureCategory.SMART_HOME_SENSOR.code,
                rows.first { it.id == "custom_smart_pir" }.category
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f06_07_roomMigration1To2PreservesMuteAndIsolatesMigratedCustomRowToLocalGuest() = runBlocking {
        val dbName = "tier2_f06_migration_v1_v2.db"
        migrationTestHelper.createDatabase(dbName, 1).apply {
            execSQL(
                """
                INSERT INTO device_signatures (
                    id, name, category, threatLevel, cameraAppearance, irCameraLook, glintCameraLook,
                    shapeGeometry, aspectRatioMin, aspectRatioMax, hasDarkApertureCore, emitsNearIr,
                    hasRetroReflectiveGlint, expectedMagneticMinUt, expectedMagneticMaxUt,
                    acRippleExpected, wirelessSignatureHint, commonConcealmentHosts,
                    inspectionChecklist, isActiveInDetector, isCustomUserEntry
                ) VALUES (
                    'cam_smoke_detector_covert', 'Smoke Detector Camera', 'HIDDEN_CAMERA', 'CRITICAL',
                    'Ceiling smoke detector housing', '940nm glow', 'Sharp glint', 'CIRCULAR_APERTURE_DOME',
                    0.8, 1.2, 1, 1, 1, 60.0, 175.0, 1, 'Hidden AP', 'Ceiling', 'Check louver',
                    0, 0
                )
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO device_signatures (
                    id, name, category, threatLevel, cameraAppearance, irCameraLook, glintCameraLook,
                    shapeGeometry, aspectRatioMin, aspectRatioMax, hasDarkApertureCore, emitsNearIr,
                    hasRetroReflectiveGlint, expectedMagneticMinUt, expectedMagneticMaxUt,
                    acRippleExpected, wirelessSignatureHint, commonConcealmentHosts,
                    inspectionChecklist, isActiveInDetector, isCustomUserEntry
                ) VALUES (
                    'elec_indoor_security_cam', 'Legacy Duplicate Indoor Cam', 'CONSUMER_ELECTRONICS', 'MEDIUM',
                    'Legacy duplicate', 'IR', 'Glint', 'COMPACT_RECT_BLOCK',
                    0.7, 1.3, 1, 1, 1, 50.0, 140.0, 1, 'WiFi', 'Shelf', 'Check',
                    1, 0
                )
                """.trimIndent()
            )
            execSQL(
                """
                INSERT INTO device_signatures (
                    id, name, category, threatLevel, cameraAppearance, irCameraLook, glintCameraLook,
                    shapeGeometry, aspectRatioMin, aspectRatioMax, hasDarkApertureCore, emitsNearIr,
                    hasRetroReflectiveGlint, expectedMagneticMinUt, expectedMagneticMaxUt,
                    acRippleExpected, wirelessSignatureHint, commonConcealmentHosts,
                    inspectionChecklist, isActiveInDetector, isCustomUserEntry
                ) VALUES (
                    'custom_v1_mirror_bug', 'Legacy Mirror Cavity Bug', 'HIDDEN_CAMERA', 'HIGH',
                    'Two-way mirror gap', 'Faint IR', 'Sharp lens', 'COMPACT_RECT_BLOCK',
                    0.7, 1.4, 1, 1, 1, 65.0, 190.0, 1, 'BLE', 'Bathroom mirror', 'Fingernail test',
                    1, 1
                )
                """.trimIndent()
            )
            close()
        }

        val migrated = migrationTestHelper.runMigrationsAndValidate(
            dbName,
            2,
            true,
            CameraScoutSignatureDatabase.MIGRATION_1_2
        )
        migrated.close()

        val roomDb = Room.databaseBuilder(context, CameraScoutSignatureDatabase::class.java, dbName)
            .addMigrations(
                CameraScoutSignatureDatabase.MIGRATION_1_2,
                CameraScoutSignatureDatabase.MIGRATION_2_3
            )
            .allowMainThreadQueries()
            .build()
        try {
            val repo = DeviceSignatureRepository(roomDb.deviceSignatureDao())
            repo.ensureSeeded()

            val guestRows = repo.observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            val aliceRows = repo.observeAllForOwner("alice_123").first()

            assertNull(
                "ensureSeeded after migration must remove legacy duplicate row",
                guestRows.firstOrNull { it.id == "elec_indoor_security_cam" }
            )
            assertFalse(
                "Built-in mute state must survive v1->v2 migration + re-seed",
                guestRows.first { it.id == "cam_smoke_detector_covert" }.isActiveInDetector
            )
            assertNotNull(
                "V1 custom row must survive migration under local_guest",
                guestRows.firstOrNull { it.id == "custom_v1_mirror_bug" }
            )
            assertNull(
                "Authenticated user Alice must NEVER inherit local_guest migrated custom row",
                aliceRows.firstOrNull { it.id == "custom_v1_mirror_bug" }
            )
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    // ============================================================================================
    // F07 — Multi-Tenant Signature Sync, Tombstone Durability & Reconnect Debounce (7 tests)
    // ============================================================================================

    @Test
    fun e2e_t2_f07_01_aliceCustomSignaturesNeverLeakToBobVaultOrCloudPath() = runBlocking {
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            repo.ensureSeeded()
            val cloudPort = CameraScoutE2eRule.FakeSignatureCloudPort()
            val clock = FakeMonotonicClock()

            // Alice creates and syncs a private custom signature
            val aliceCoord = SignatureSyncCoordinator(
                localRepository = repo,
                cloudPort = cloudPort,
                currentUserId = "alice_123",
                ioDispatcher = UnconfinedTestDispatcher(),
                clock = clock
            )
            aliceCoord.saveCustomSignature(
                customSignature(
                    id = "alice_secret_profile",
                    name = "Alice Executive Suite Bug",
                    ownerUserId = "alice_123"
                )
            )
            aliceCoord.stop()

            // Bob signs in on the same device and receives an empty cloud snapshot
            val bobCoord = SignatureSyncCoordinator(
                localRepository = repo,
                cloudPort = cloudPort,
                currentUserId = "bob_456",
                ioDispatcher = UnconfinedTestDispatcher(),
                clock = clock
            )
            bobCoord.handleCloudSnapshot(emptyList())
            bobCoord.retryPendingCloudUploads()
            bobCoord.stop()

            val bobVisible = repo.observeAllForOwner("bob_456").first()
            assertFalse(
                "Alice's custom signature must NEVER appear in Bob's vault",
                bobVisible.any { it.id == "alice_secret_profile" }
            )
            assertTrue(
                "Alice's custom signature must NEVER be uploaded to Bob's Firestore path",
                cloudPort.uploadedByUser["bob_456"].orEmpty().isEmpty()
            )
            assertTrue(
                "Alice's own data remains preserved for Alice",
                repo.observeAllForOwner("alice_123").first().any { it.id == "alice_secret_profile" }
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f07_02_deletedCustomSignatureTombstoneSurvivesProcessRestartAndBlocksCloudResurrection() {
        val alice = SessionState.Authenticated("alice_123", "alice@test.local", "Alice")
        val rule = CameraScoutE2eRule(
            initialSession = alice,
            cloudAvailable = true,
            usePersistentDbFile = true
        )
        withE2eRule(rule) { e2e ->
            runBlocking {
                val repo1 = DeviceSignatureRepository(e2e.database.deviceSignatureDao())
                repo1.ensureSeeded()

                val sig = customSignature(
                    id = "sig_tombstone_restart",
                    name = "Deleted Hotel Clock Cam",
                    ownerUserId = alice.uid
                )
                val coordBeforeRestart = SignatureSyncCoordinator(
                    localRepository = repo1,
                    cloudPort = e2e.signatureCloudPort,
                    currentUserId = alice.uid,
                    ioDispatcher = UnconfinedTestDispatcher(),
                    clock = e2e.clock
                )
                coordBeforeRestart.saveCustomSignature(sig)

                // Drop network and delete while offline -> persists durable PENDING_DELETE tombstone
                e2e.signatureCloudPort.failWrites = true
                coordBeforeRestart.deleteCustomSignature(sig.id)
                assertTrue(
                    "Deleted item must be hidden from visible Room flow immediately",
                    repo1.observeAllForOwner(alice.uid).first().none { it.id == sig.id }
                )
                assertEquals(
                    1,
                    repo1.getPendingDeletesForOwner(alice.uid).size
                )

                // Simulate full cold process restart on persistent SQLite DB
                e2e.simulateProcessRestart()

                val repo2 = DeviceSignatureRepository(e2e.database.deviceSignatureDao())
                assertEquals(
                    "PENDING_DELETE tombstone must survive process restart on disk",
                    1,
                    repo2.getPendingDeletesForOwner(alice.uid).size
                )

                // Stale cloud snapshot still contains sig while writes remain offline
                e2e.signatureCloudPort.failWrites = true
                val coordAfterRestart = SignatureSyncCoordinator(
                    localRepository = repo2,
                    cloudPort = e2e.signatureCloudPort,
                    currentUserId = alice.uid,
                    ioDispatcher = UnconfinedTestDispatcher(),
                    clock = e2e.clock
                )
                coordAfterRestart.handleCloudSnapshot(listOf(sig))

                assertTrue(
                    "Stale cloud snapshot MUST NOT resurrect tombstoned signature after restart",
                    repo2.observeAllForOwner(alice.uid).first().none { it.id == sig.id }
                )

                // Network returns -> retry flushes delete to cloud and hard-deletes tombstone
                e2e.signatureCloudPort.failWrites = false
                val retryRes = coordAfterRestart.retryPendingCloudUploads()
                assertTrue(retryRes.isSuccess)
                assertTrue(
                    "Cloud port must receive delete for tombstoned ID",
                    e2e.signatureCloudPort.deletedIds.contains(sig.id)
                )
                assertTrue(
                    "Tombstone must be purged after cloud confirmation",
                    repo2.getPendingDeletesForOwner(alice.uid).isEmpty()
                )
            }
        }
    }

    @Test
    fun e2e_t2_f07_03_noisyReconnectBurstDebouncesIntoSingleCoalescedCloudFlush() = runTest {
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        val dispatcher = StandardTestDispatcher(testScheduler)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            val reconnectFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
            val reconnectSource = object : NetworkReconnectSource {
                override fun observeNetworkReconnects(): Flow<Unit> = reconnectFlow
            }
            val upsertAttempts = AtomicInteger(0)
            var failWrites = true

            val countingCloud = object : CustomSignatureCloudSyncPort {
                override fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>> = flow {
                    // Keep stream open without emitting so reconnect debounce alone drives flush
                    kotlinx.coroutines.awaitCancellation()
                }

                override suspend fun upsertCustomSignature(signature: DeviceSignatureEntity): Result<Unit> {
                    upsertAttempts.incrementAndGet()
                    return if (failWrites) {
                        Result.failure(IllegalStateException("Offline"))
                    } else {
                        Result.success(Unit)
                    }
                }

                override suspend fun updateCustomSignatureActiveState(signatureId: String, isActive: Boolean) =
                    Result.success(Unit)

                override suspend fun deleteCustomSignature(signatureId: String) = Result.success(Unit)
            }

            val coordinator = SignatureSyncCoordinator(
                localRepository = repo,
                cloudPort = countingCloud,
                currentUserId = "alice_debounce",
                networkReconnectSource = reconnectSource,
                reconnectDebounceMs = 1_500L,
                ioDispatcher = dispatcher,
                clock = FakeMonotonicClock()
            )
            coordinator.start(this)
            runCurrent()

            // Save offline item -> 1 initial failed attempt leaves it PENDING_UPSERT
            coordinator.saveCustomSignature(customSignature(id = "sig_burst", ownerUserId = "alice_debounce"))
            assertEquals(1, upsertAttempts.get())

            // Re-enable cloud and fire 20 noisy reconnect pulses 60ms apart (< 1500ms debounce)
            failWrites = false
            repeat(20) {
                reconnectFlow.tryEmit(Unit)
                advanceTimeBy(60L)
                runCurrent()
            }
            assertEquals(
                "No flush may fire while noisy reconnect burst is still arriving within debounce window",
                1,
                upsertAttempts.get()
            )

            // Wait past the 1.5s debounce window -> strictly ONE coalesced flush occurs
            advanceTimeBy(1_600L)
            runCurrent()
            assertEquals(
                "20 noisy reconnects must coalesce into exactly 1 retry flush (total 2 attempts)",
                2,
                upsertAttempts.get()
            )
            assertTrue(coordinator.syncState.value is SignatureCloudSyncState.Synced)

            coordinator.stop()
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f07_04_networkReconnectMonitorSuppressesRedundantCapabilityTicksAndReEmitsAfterLoss() = runTest {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = shadowOf(cm)
        val monitor = NetworkReconnectMonitor(context)

        val emissions = mutableListOf<Unit>()
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            monitor.observeNetworkReconnects().take(2).collect { emissions.add(it) }
        }

        assertEquals(1, shadowCm.networkCallbacks.size)
        val callback = shadowCm.networkCallbacks.single()
        val network: Network = cm.activeNetwork ?: ShadowNetwork.newInstance(7)

        val unvalidatedCaps = ShadowNetworkCapabilities.newInstance().also { caps ->
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val validatedCaps = ShadowNetworkCapabilities.newInstance().also { caps ->
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        // Unvalidated captive portal ticks must emit 0 reconnect events
        repeat(5) { callback.onCapabilitiesChanged(network, unvalidatedCaps) }
        assertEquals(0, emissions.size)

        // 15 rapid validated capability ticks while already connected -> strictly 1 emission
        repeat(15) { callback.onCapabilitiesChanged(network, validatedCaps) }
        assertEquals(1, emissions.size)

        // Loss followed by re-validation emits the 2nd reconnect signal and closes flow cleanly
        callback.onLost(network)
        callback.onCapabilitiesChanged(network, validatedCaps)
        assertEquals(2, emissions.size)

        collectJob.join()
        assertTrue(
            "NetworkCallback must be unregistered when observer finishes",
            shadowCm.networkCallbacks.isEmpty()
        )
    }

    @Test
    fun e2e_t2_f07_05_staleCloudSnapshotNeverOverwritesPendingLocalUpsert() = runBlocking {
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            val cloudPort = CameraScoutE2eRule.FakeSignatureCloudPort(failWrites = true)
            val coordinator = SignatureSyncCoordinator(
                localRepository = repo,
                cloudPort = cloudPort,
                currentUserId = "alice_pending",
                ioDispatcher = UnconfinedTestDispatcher(),
                clock = FakeMonotonicClock()
            )

            // User saves edit while offline -> PENDING_UPSERT in Room
            coordinator.saveCustomSignature(
                customSignature(
                    id = "sig_conflict_1",
                    name = "Updated Offline Title",
                    ownerUserId = "alice_pending"
                )
            )

            // Initial AND subsequent stale cloud snapshots arrive carrying old title
            val staleCloudVersion = customSignature(
                id = "sig_conflict_1",
                name = "Stale Cloud Title",
                ownerUserId = "alice_pending"
            )
            coordinator.handleCloudSnapshot(listOf(staleCloudVersion))
            coordinator.handleCloudSnapshot(listOf(staleCloudVersion))

            val stored = repo.getByIdForOwner("sig_conflict_1", "alice_pending")
            assertNotNull(stored)
            assertEquals(
                "Stale cloud snapshot must never overwrite local PENDING_UPSERT edits",
                "Updated Offline Title",
                stored!!.name
            )
            assertEquals(SyncStatus.PENDING_UPSERT, stored.syncState)
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f07_06_localGuestSessionNeverUploadsOrSubscribesToCloudPort() = runTest {
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            val cloudPort = CameraScoutE2eRule.FakeSignatureCloudPort()

            val coordinator = SignatureSyncCoordinator(
                localRepository = repo,
                cloudPort = cloudPort,
                currentUserId = SessionState.LOCAL_GUEST_OWNER_ID,
                ioDispatcher = dispatcher,
                clock = FakeMonotonicClock()
            )
            coordinator.start(this)
            val saved = coordinator.saveCustomSignature(customSignature(id = "guest_only_sig"))
            val retryResult = coordinator.retryPendingCloudUploads()
            coordinator.deleteCustomSignature(saved.id)
            coordinator.stop()

            assertEquals(SignatureCloudSyncState.LocalOnly, coordinator.syncState.value)
            assertEquals(0, cloudPort.activeSubscriptions.get())
            assertTrue("LocalGuest must never upload custom signatures", cloudPort.uploadedByUser.isEmpty())
            assertTrue("LocalGuest must never issue cloud deletes", cloudPort.deletedIds.isEmpty())
            assertEquals(0, retryResult.getOrNull())
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f07_07_cloudObserverErrorAndNullFirestoreDegradeGracefullyToOffline() = runTest {
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            val failingCloud = object : CustomSignatureCloudSyncPort {
                override fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>> = flow {
                    throw IllegalStateException("Firestore UNAVAILABLE: simulated network outage")
                }

                override suspend fun upsertCustomSignature(signature: DeviceSignatureEntity) =
                    Result.failure<Unit>(IllegalStateException("Offline"))

                override suspend fun updateCustomSignatureActiveState(signatureId: String, isActive: Boolean) =
                    Result.failure<Unit>(IllegalStateException("Offline"))

                override suspend fun deleteCustomSignature(signatureId: String) =
                    Result.failure<Unit>(IllegalStateException("Offline"))
            }

            val coordinator = SignatureSyncCoordinator(
                localRepository = repo,
                cloudPort = failingCloud,
                currentUserId = "alice_offline",
                ioDispatcher = dispatcher,
                clock = FakeMonotonicClock()
            )
            coordinator.start(this)
            assertTrue(
                "Cloud observer failure must transition cleanly to Offline state, got ${coordinator.syncState.value}",
                coordinator.syncState.value is SignatureCloudSyncState.Offline
            )
            coordinator.stop()

            // Direct null-Firestore cloud repository must also degrade cleanly without throwing
            val nullRepo = CustomDeviceSignatureCloudRepository(db = null, auth = null)
            assertTrue(nullRepo.observeCustomSignatures("alice_offline").first().isEmpty())
            assertTrue(nullRepo.upsertCustomSignature(customSignature("sig_null_db")).isFailure)
            assertTrue(nullRepo.updateCustomSignatureActiveState("sig_null_db", false).isFailure)
            assertTrue(nullRepo.deleteCustomSignature("sig_null_db").isFailure)
        } finally {
            db.close()
        }
    }

    // ============================================================================================
    // F08 — DataStore Preferences Corruption, NaN/Inf Clamping, Room & Locale Safety (7 tests)
    // ============================================================================================

    @Test
    fun e2e_t2_f08_01_corrupted256ByteProtobufRecoversToDefaultsAndAcceptsSubsequentWrites() {
        val rule = CameraScoutE2eRule(corruptPrefsBeforeLaunch = true)
        withE2eRule(rule) { e2e ->
            runBlocking {
                val recoveredUser = e2e.preferencesRepository.preferencesFlow.first()
                val recoveredAi = e2e.preferencesRepository.aiDetectorSettingsFlow.first()

                assertEquals(ThemeMode.TACTICAL_DARK, recoveredUser.themeMode)
                assertEquals(85.0f, recoveredUser.magneticAlertThresholdUt, 0.01f)
                assertEquals(PreferencesRepository.DEFAULT_ROOM_NAME, recoveredUser.defaultRoomName)
                assertEquals(PreferencesRepository.DEFAULT_COVERT_BRIGHTNESS, recoveredUser.covertBrightness, 0.001f)
                assertEquals(AiDetectorSettings(), recoveredAi)

                // Subsequent writes must succeed cleanly after corruption recovery
                assertTrue(e2e.preferencesRepository.setDefaultRoomName("Recovered Penthouse"))
                e2e.preferencesRepository.setMagneticThreshold(130f)
                val updated = e2e.preferencesRepository.preferencesFlow.first()
                assertEquals("Recovered Penthouse", updated.defaultRoomName)
                assertEquals(130f, updated.magneticAlertThresholdUt, 0.01f)
            }
        }
    }

    @Test
    fun e2e_t2_f08_02_nanInfinityAndOutOfBoundsSlidersClampSafelyAcrossUserAndAiPrefs() = runBlocking {
        val (_, repo) = createIsolatedPrefs("t2_f08_nan_clamp.preferences_pb")

        // NaN and +/-Infinity must fall back to safe defaults (never persisting NaN/Inf!)
        for (nonFinite in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            repo.setIrSensitivity(nonFinite)
            repo.setGlintThreshold(nonFinite)
            repo.setMagneticThreshold(nonFinite)
            repo.setProximitySensitivity(nonFinite)
            repo.setCovertBrightness(nonFinite)
            val p = repo.preferencesFlow.first()
            assertEquals(0.30f, p.irSensitivity, 0.001f)
            assertEquals(0.30f, p.glintThreshold, 0.001f)
            assertEquals(85.0f, p.magneticAlertThresholdUt, 0.01f)
            assertEquals(0.60f, p.proximitySensitivity, 0.001f)
            assertEquals(PreferencesRepository.DEFAULT_COVERT_BRIGHTNESS, p.covertBrightness, 0.001f)
        }

        // Extreme low values clamp to lower bounds
        repo.setIrSensitivity(-50f)
        repo.setGlintThreshold(-50f)
        repo.setMagneticThreshold(-100f)
        repo.setProximitySensitivity(-10f)
        repo.setCovertBrightness(-1f)
        val low = repo.preferencesFlow.first()
        assertEquals(0.0f, low.irSensitivity, 0.001f)
        assertEquals(0.0f, low.glintThreshold, 0.001f)
        assertEquals(50.0f, low.magneticAlertThresholdUt, 0.01f)
        assertEquals(0.15f, low.proximitySensitivity, 0.001f)
        assertEquals(PreferencesRepository.MIN_COVERT_BRIGHTNESS, low.covertBrightness, 0.001f)

        // Extreme high values clamp to upper bounds
        repo.setIrSensitivity(99f)
        repo.setGlintThreshold(99f)
        repo.setMagneticThreshold(9999f)
        repo.setProximitySensitivity(99f)
        repo.setCovertBrightness(1.0f)
        val high = repo.preferencesFlow.first()
        assertEquals(1.0f, high.irSensitivity, 0.001f)
        assertEquals(1.0f, high.glintThreshold, 0.001f)
        assertEquals(300.0f, high.magneticAlertThresholdUt, 0.01f)
        assertEquals(1.0f, high.proximitySensitivity, 0.001f)
        assertEquals(PreferencesRepository.MAX_COVERT_BRIGHTNESS, high.covertBrightness, 0.001f)

        // Out-of-bounds and NaN AI settings
        repo.saveAiDetectorSettings(
            AiDetectorSettings(
                minConfidencePercent = -15,
                maxLabelsOnScreen = 0,
                detectionWindowDurationSec = Float.NaN,
                boxFillOpacity = Float.POSITIVE_INFINITY
            )
        )
        val aiSanitized = repo.aiDetectorSettingsFlow.first()
        assertEquals(30, aiSanitized.minConfidencePercent)
        assertEquals(3, aiSanitized.maxLabelsOnScreen)
        assertEquals(8.0f, aiSanitized.detectionWindowDurationSec, 0.01f)
        assertEquals(0.12f, aiSanitized.boxFillOpacity, 0.001f)

        repo.saveAiDetectorSettings(
            AiDetectorSettings(
                minConfidencePercent = 500,
                maxLabelsOnScreen = 99,
                detectionWindowDurationSec = 999f,
                boxFillOpacity = 4.5f
            )
        )
        val aiHigh = repo.aiDetectorSettingsFlow.first()
        assertEquals(90, aiHigh.minConfidencePercent)
        assertEquals(10, aiHigh.maxLabelsOnScreen)
        assertEquals(30.0f, aiHigh.detectionWindowDurationSec, 0.01f)
        assertEquals(0.35f, aiHigh.boxFillOpacity, 0.001f)
    }

    @Test
    fun e2e_t2_f08_03_blankWhitespaceRoomRejectedAndOversizedRoomTruncatedTo80Chars() = runBlocking {
        val (_, repo) = createIsolatedPrefs("t2_f08_room.preferences_pb")

        assertTrue(repo.setDefaultRoomName("  Suite 404 — Annex  "))
        assertEquals("Suite 404 — Annex", repo.preferencesFlow.first().defaultRoomName)

        assertFalse(repo.setDefaultRoomName(""))
        assertFalse(repo.setDefaultRoomName("     "))
        assertFalse(repo.setDefaultRoomName("\t\n\r "))
        assertEquals(
            "Rejected blank room names must retain previously saved value",
            "Suite 404 — Annex",
            repo.preferencesFlow.first().defaultRoomName
        )

        val oversized = "  " + "R".repeat(120) + "  "
        assertTrue(repo.setDefaultRoomName(oversized))
        val stored = repo.preferencesFlow.first().defaultRoomName
        assertEquals(80, stored.length)
        assertEquals("R".repeat(80), stored)
    }

    @Test
    fun e2e_t2_f08_04_turkishAndAzerbaijaniLocaleLowercaseAndLegacyEnumParsing() = runBlocking {
        val (dataStore, repo) = createIsolatedPrefs("t2_f08_turkish_enums.preferences_pb")
        val originalLocale = Locale.getDefault()
        try {
            for (tag in listOf("tr-TR", "az-AZ")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                dataStore.edit {
                    // Lowercase strings with 'i' trigger dotted 'İ' bugs if Locale.US isn't enforced!
                    it[stringPreferencesKey("theme_mode")] = "daylight_audit"
                    it[stringPreferencesKey("ai_cadence_mode_v2")] = "turbo_realtime"
                    it[stringPreferencesKey("ai_target_filter_v2")] = "high_threat_only"
                    it[stringPreferencesKey("ai_model_mode_v2")] = "gemini_lite_turbo"
                    it[stringPreferencesKey("ai_box_style")] = "minimal_reticle"
                    it[stringPreferencesKey("ai_label_density")] = "forensic_full"
                }

                assertEquals(
                    "ThemeMode failed under locale $tag",
                    ThemeMode.DAYLIGHT_AUDIT,
                    repo.preferencesFlow.first().themeMode
                )
                val ai = repo.aiDetectorSettingsFlow.first()
                assertEquals("Legacy cadence failed under locale $tag", AiScanCadenceMode.RAPID_SWEEP, ai.cadenceMode)
                assertEquals("Target filter failed under locale $tag", AiDetectionTargetFilter.HIGH_THREAT_ONLY, ai.targetFilter)
                assertEquals("Model mode failed under locale $tag", AiModelPrecisionMode.GEMINI_LITE_TURBO, ai.aiModelMode)
                assertEquals("Box style failed under locale $tag", AiBoundingBoxStyle.MINIMAL_RETICLE, ai.boxStyle)
                assertEquals("Label density failed under locale $tag", AiLabelDensity.FORENSIC_FULL, ai.labelDensity)

                // Also test legacy deep_inspection and manual_only codes
                dataStore.edit { it[stringPreferencesKey("ai_cadence_mode_v2")] = "deep_inspection" }
                assertEquals(AiScanCadenceMode.ECO_BATTERY, repo.aiDetectorSettingsFlow.first().cadenceMode)
                dataStore.edit { it[stringPreferencesKey("ai_cadence_mode_v2")] = "manual_only" }
                assertEquals(AiScanCadenceMode.MANUAL_DEEP, repo.aiDetectorSettingsFlow.first().cadenceMode)
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun e2e_t2_f08_05_corruptUnknownEnumStringsFallBackToSafeDefaults() = runBlocking {
        val (dataStore, repo) = createIsolatedPrefs("t2_f08_unknown_enums.preferences_pb")
        dataStore.edit {
            it[stringPreferencesKey("theme_mode")] = "NEON_CYBERPUNK_9000"
            it[stringPreferencesKey("ai_cadence_mode_v2")] = "WARP_SPEED"
            it[stringPreferencesKey("ai_target_filter_v2")] = "ALIENS_ONLY"
            it[stringPreferencesKey("ai_model_mode_v2")] = "QUANTUM_MODEL"
            it[stringPreferencesKey("ai_box_style")] = "HEXAGON_HOLOGRAM"
            it[stringPreferencesKey("ai_label_density")] = "VERBOSE_MAX"
            it[stringPreferencesKey("default_room")] = "    "
        }

        val user = repo.preferencesFlow.first()
        val ai = repo.aiDetectorSettingsFlow.first()
        val defaults = AiDetectorSettings()

        assertEquals(ThemeMode.TACTICAL_DARK, user.themeMode)
        assertEquals(PreferencesRepository.DEFAULT_ROOM_NAME, user.defaultRoomName)
        assertEquals(defaults.cadenceMode, ai.cadenceMode)
        assertEquals(defaults.targetFilter, ai.targetFilter)
        assertEquals(defaults.aiModelMode, ai.aiModelMode)
        assertEquals(defaults.boxStyle, ai.boxStyle)
        assertEquals(defaults.labelDensity, ai.labelDensity)
    }

    @Test
    fun e2e_t2_f08_06_preferencesPersistAcrossSimulatedColdProcessRestart() {
        val rule = CameraScoutE2eRule(usePersistentDbFile = true)
        withE2eRule(rule) { e2e ->
            runBlocking {
                e2e.preferencesRepository.setThemeMode(ThemeMode.DAYLIGHT_AUDIT)
                e2e.preferencesRepository.setMagneticThreshold(142.5f)
                e2e.preferencesRepository.setCovertBrightness(0.05f)
                e2e.preferencesRepository.setDefaultRoomName("Boardroom East")
                e2e.preferencesRepository.setHasCompletedOnboarding(true)

                e2e.simulateProcessRestart()

                val restored = e2e.preferencesRepository.preferencesFlow.first()
                assertEquals(ThemeMode.DAYLIGHT_AUDIT, restored.themeMode)
                assertEquals(142.5f, restored.magneticAlertThresholdUt, 0.01f)
                assertEquals(0.05f, restored.covertBrightness, 0.001f)
                assertEquals("Boardroom East", restored.defaultRoomName)
                assertTrue(restored.hasCompletedOnboarding)
            }
        }
    }

    @Test
    fun e2e_t2_f08_07_debouncedPreferenceWriterCoalescesBurstsAndHonorsCancelAll() = runTest {
        val irWrites = mutableListOf<Float>()
        val magWrites = mutableListOf<Float>()
        val writer = DebouncedPreferenceWriter(scope = this, debounceMs = 200L)

        // Rapid burst cancelled before debounce completes -> zero writes
        repeat(8) { idx ->
            writer.submit("ir") { irWrites.add(idx * 0.1f) }
            writer.submit("mag") { magWrites.add(60f + idx * 5f) }
            advanceTimeBy(40L)
        }
        writer.cancelAll()
        advanceTimeBy(500L)
        runCurrent()
        assertTrue("cancelAll() must prevent pending debounced writes from executing", irWrites.isEmpty())
        assertTrue("cancelAll() must cancel all keyed jobs", magWrites.isEmpty())

        // Subsequent rapid burst settles into exactly one write with the final slider value
        val finalValues = listOf(0.2f, 0.4f, 0.6f, 0.85f)
        finalValues.forEach { v ->
            writer.submit("ir") { irWrites.add(v) }
            advanceTimeBy(50L)
        }
        assertTrue(irWrites.isEmpty())
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(listOf(0.85f), irWrites)
    }

    // ============================================================================================
    // F09 — AES-256 PDF Export, JCA Guard, No Passphrase Oracle, Locale & Cache Hygiene (7 tests)
    // ============================================================================================

    @Test
    fun e2e_t2_f09_01_blankAndWhitespacePassphrasesRejectedNeverSilentlyFallbackToHardcodedPassword() = runBlocking {
        val service = PdfGenerationService(context)
        val sampleLogs = listOf(
            ScanLog.create(
                id = "log_blank_pw",
                title = "850nm Smoke Detector IR",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Bedroom 2",
                createdAtEpochMs = 1_735_689_600_000L
            )
        )

        val emptyRes = service.exportAuditPdf(
            logs = sampleLogs,
            roomName = "Bedroom 2",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted(""),
            auditorLabel = "Auditor"
        )
        val whitespaceRes = service.exportAuditPdf(
            logs = sampleLogs,
            roomName = "Bedroom 2",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("   \t\n  "),
            auditorLabel = "Auditor"
        )
        val legacyWrapperRes = service.generateEncryptedPdfDocument(
            logs = sampleLogs,
            passphrase = "   ",
            inspectorEmail = "auditor@test.local",
            facilityName = "Bedroom 2"
        )

        assertTrue("Empty passphrase must fail", emptyRes.isFailure)
        assertTrue(emptyRes.exceptionOrNull() is IllegalArgumentException)
        assertTrue("Whitespace passphrase must fail", whitespaceRes.isFailure)
        assertTrue(whitespaceRes.exceptionOrNull() is IllegalArgumentException)
        assertTrue("Legacy wrapper must also reject blank passphrases", legacyWrapperRes.isFailure)

        val dir = File(context.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR)
        val createdFiles = dir.listFiles()?.toList().orEmpty()
        assertTrue("Rejected exports must not leave stray PDF files in cache", createdFiles.isEmpty())
    }

    @Test
    fun e2e_t2_f09_02_encryptedPdfRejectsAllLegacyHardcodedAndWrongPasswordsAndOpensWithExactPassphrase() = runBlocking {
        val service = PdfGenerationService(context)
        val passphrase = "Audit#Pass!2026-Strong"
        val logs = listOf(
            ScanLog.create(
                id = "log_enc_1",
                title = "Covert Wall-Charger Pinhole",
                detectionType = DetectionType.LENS_GLINT,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Executive Suite 12",
                sensorSummary = "Differential strobe pinpoint locked at 0.52,0.48",
                createdAtEpochMs = 1_735_689_600_000L
            )
        )

        val result = service.exportAuditPdf(
            logs = logs,
            roomName = "Executive Suite 12",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
            auditorLabel = "Alice Auditor"
        ).getOrThrow()

        assertTrue(result.isEncrypted)
        assertTrue(result.pdfFile.exists())
        assertNotNull("Encrypted export must write companion AES-256-GCM envelope", result.encryptedEnvelopeFile)
        assertTrue(result.encryptedEnvelopeFile!!.exists())

        // Cryptographic proof: null, empty, wrong, and ALL legacy hardcoded passwords are rejected
        E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(result.pdfFile)

        // Exact user passphrase decrypts and exposes the real report content
        val extracted = E2ePdfOracle.extractPdfText(result.pdfFile, passphrase).replace(Regex("\\s+"), " ")
        assertTrue("Expected title in PDF: $extracted", extracted.contains("Covert Wall-Charger Pinhole"))
        assertTrue("Expected facility in PDF: $extracted", extracted.contains("Executive Suite 12"))
        assertEquals(1, service.verifyEncryptedPdfPageCount(result.pdfFile, passphrase))
    }

    @Test
    fun e2e_t2_f09_03_jcaSlot1ProviderNeverHijackedByBouncyCastleBeforeOrAfterExport() = runBlocking {
        E2ePdfOracle.assertJcaPriority1NotHijacked()
        val firstProviderBefore = Security.getProviders()[0].name

        val service = PdfGenerationService(context)
        val encrypted = service.exportAuditPdf(
            logs = emptyList(),
            roomName = "JCA Guard Room",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("JcaSafe!Pass9"),
            auditorLabel = "Inspector"
        ).getOrThrow()
        assertEquals(1, service.verifyEncryptedPdfPageCount(encrypted.pdfFile, "JcaSafe!Pass9"))

        service.exportAuditPdf(
            logs = emptyList(),
            roomName = "JCA Guard Room",
            passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
            auditorLabel = "Inspector"
        ).getOrThrow()

        E2ePdfOracle.assertJcaPriority1NotHijacked()
        assertEquals(
            "Priority-1 JCA provider must remain untouched after repeated PDF exports",
            firstProviderBefore,
            Security.getProviders()[0].name
        )
    }

    @Test
    fun e2e_t2_f09_04_sha256AttestationIsPassphraseInvariantAndDetectsPayloadTampering() = runBlocking {
        val service = PdfGenerationService(context)
        val baseLog = ScanLog.create(
            id = "log_sha_1",
            title = "Magnetic Dipole Behind Mirror",
            detectionType = DetectionType.MAGNETIC_EMF,
            threatLevel = ThreatLevel.HIGH,
            roomLocation = "Bath Annex",
            peakMagnitudeUt = 148.5,
            notes = "Measured behind bevel edge",
            createdAtEpochMs = 1_735_689_600_000L
        )

        val expA = service.exportAuditPdf(
            logs = listOf(baseLog),
            roomName = "Bath Annex",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("FirstSecret#111"),
            auditorLabel = "Auditor A"
        ).getOrThrow()
        val expB = service.exportAuditPdf(
            logs = listOf(baseLog),
            roomName = "Bath Annex",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("CompletelyDifferent#999"),
            auditorLabel = "Auditor A"
        ).getOrThrow()
        val expPlain = service.exportAuditPdf(
            logs = listOf(baseLog),
            roomName = "Bath Annex",
            passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
            auditorLabel = "Auditor A"
        ).getOrThrow()

        assertEquals(64, expA.sha256Fingerprint.length)
        assertTrue(Regex("^[0-9A-Fa-f]{64}$").matches(expA.sha256Fingerprint))
        assertEquals(
            "SHA-256 attestation must be strictly passphrase-invariant (zero offline passphrase oracle)",
            expA.sha256Fingerprint,
            expB.sha256Fingerprint
        )
        assertEquals(
            "Encrypted and UnencryptedExplicit exports of identical payload must share SHA-256 digest",
            expA.sha256Fingerprint,
            expPlain.sha256Fingerprint
        )
        assertNull("UnencryptedExplicit must not write an encrypted envelope", expPlain.encryptedEnvelopeFile)

        // Mutating a single character in the payload MUST change the SHA-256 digest
        val tamperedLog = baseLog.copy(notes = "Measured behind bevel edge!")
        val expTampered = service.exportAuditPdf(
            logs = listOf(tamperedLog),
            roomName = "Bath Annex",
            passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
            auditorLabel = "Auditor A"
        ).getOrThrow()
        assertNotEquals(
            "Any payload tamper must produce a different SHA-256 attestation digest",
            expA.sha256Fingerprint,
            expTampered.sha256Fingerprint
        )
    }

    @Test
    fun e2e_t2_f09_05_unicodeGermanLocalePdfUsesDotDecimalsAndZeroFabricatedTelemetry() = runBlocking {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val service = PdfGenerationService(context)
            val opticalOnly = ScanLog.create(
                id = "log_opt_de",
                title = "Infrarot-Linse — ÄÖÜß",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Zürich Prüfsuite",
                sensorSummary = "850nm IR pinpoint",
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null,
                createdAtEpochMs = 1_735_689_600_000L
            )
            val magOnly = ScanLog.create(
                id = "log_mag_de",
                title = "Magnet-Anomalie München",
                detectionType = DetectionType.MAGNETIC_EMF,
                threatLevel = ThreatLevel.MEDIUM,
                roomLocation = "München Büro",
                peakMagnitudeUt = 112.45,
                signalStrengthDbm = null,
                macOrBssid = null,
                createdAtEpochMs = 1_735_689_600_000L
            )

            val exported = service.exportAuditPdf(
                logs = listOf(opticalOnly, magOnly),
                roomName = "Zürich — Prüfsuite München",
                passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
                auditorLabel = "Jürgen Prüfer"
            ).getOrThrow()

            val text = E2ePdfOracle.extractPdfText(exported.pdfFile, passphrase = null)
            E2ePdfOracle.assertNoFabricatedTelemetry(text)
            assertFalse("Unmeasured optical log must never fabricate 0.0 µT", text.contains("0.0 µT"))
            assertFalse("Unmeasured RF fields must not render RF Signal label", text.contains("RF Signal:"))
            assertFalse("Unmeasured MAC fields must not render MAC/ID label", text.contains("MAC/ID:"))
            assertTrue(
                "Magnetic reading under de-DE must still use dot-decimal '112.5 µT', not comma decimal",
                text.contains("112.5 µT")
            )
            assertFalse(
                "Comma decimal '112,5' must not leak into forensic PDF telemetry",
                text.contains("112,5")
            )
            assertTrue("Unicode facility/title characters must render in PDF", text.contains("Zürich"))
            assertTrue("Unicode German umlauts must render in PDF", text.contains("München"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun e2e_t2_f09_06_shareIntentUsesStrictFileProviderContentUriAndClipDataNeverFileScheme() = runBlocking {
        val service = PdfGenerationService(context)
        val exported = service.exportAuditPdf(
            logs = emptyList(),
            roomName = "FileProvider Audit",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("ShareSafe!42"),
            auditorLabel = "Inspector"
        ).getOrThrow()

        assertEquals("content", exported.pdfUri.scheme)
        assertNotEquals("file", exported.pdfUri.scheme)

        val chooser = service.createShareIntent(exported)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertNotNull("Chooser itself must propagate ClipData URI grant", chooser.clipData)

        @Suppress("DEPRECATION")
        val innerSend = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull("Chooser must wrap an ACTION_SEND intent", innerSend)
        E2ePdfOracle.assertSafeFileProviderShareIntent(innerSend!!, expectedPackagePrefix = context.packageName)
    }

    @Test
    fun e2e_t2_f09_07_repeatedExportsPruneCacheDirectoryToMaxLimit() = runBlocking {
        val service = PdfGenerationService(context)
        val reportsDir = File(context.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR)

        var latestFile: File? = null
        repeat(15) { idx ->
            val exported = service.exportAuditPdf(
                logs = emptyList(),
                roomName = "Prune Room #$idx",
                passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
                auditorLabel = "Auditor"
            ).getOrThrow()
            // Ensure distinct monotonic mtimes so pruning keeps strictly the newest exports
            exported.pdfFile.setLastModified(1_735_689_600_000L + idx * 1_000L)
            latestFile = exported.pdfFile
        }

        val remainingFiles = reportsDir.listFiles()?.filter { it.isFile }.orEmpty()
        assertTrue(
            "Cache directory must prune to <= ${PdfGenerationService.MAX_CACHED_REPORT_FILES} files, found ${remainingFiles.size}",
            remainingFiles.size <= PdfGenerationService.MAX_CACHED_REPORT_FILES
        )
        assertNotNull(latestFile)
        assertTrue("Most recent export must remain intact after pruning", latestFile!!.exists())
        val latestText = E2ePdfOracle.extractPdfText(latestFile!!, passphrase = null)
        assertTrue(latestText.contains("Prune Room #14"))
    }
}
