package com.example.e2e.tier1

import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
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
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScannerFilterMode
import com.example.data.model.ThreatLevel
import com.example.data.pdf.PdfGenerationService
import com.example.data.pdf.PdfPassphrasePolicy
import com.example.data.preferences.DebouncedPreferenceWriter
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.UserPreferences
import com.example.data.repository.SignatureCloudSyncState
import com.example.data.repository.SignatureSyncCoordinator
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.E2ePdfOracle
import com.example.ui.reports.PdfExportUiState
import com.example.ui.reports.ReportsViewModel
import com.example.ui.scanner.ScannerViewModel
import com.example.ui.signatures.SignatureVaultViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.Security

/**
 * Tier 1 Functional & Boundary (Category-Partitioning + BVA) E2E Suite:
 * - F06: Local Device Signature Catalog & 7-Category Vault (`e2e_t1_f06_01`..`07`)
 * - F07: Multi-Tenant-Safe Bidirectional Signature Cloud Sync (`e2e_t1_f07_01`..`07`)
 * - F08: Robust Preferences & Covert Settings Persistence (`e2e_t1_f08_01`..`07`)
 * - F09: Safe AES-256 Encrypted PDF Audit Export & Sharing (`e2e_t1_f09_01`..`07`)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier1SignaturesSyncPrefsPdfTest {

    @get:Rule
    val e2e = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        cloudAvailable = true,
        usePersistentDbFile = true
    )

    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        CameraScoutSignatureDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10L)
            }
        }
    }

    private fun sampleCustomSig(
        id: String,
        name: String,
        category: String = DeviceSignatureCategory.HIDDEN_CAMERA.code,
        ownerUserId: String = SessionState.LOCAL_GUEST_OWNER_ID,
        threatLevel: String = "HIGH"
    ) = DeviceSignatureEntity(
        id = id,
        name = name,
        category = category,
        threatLevel = threatLevel,
        cameraAppearance = "Compact fixture with dark recessed optic",
        irCameraLook = "Faint 940nm dot in low light",
        glintCameraLook = "Pinpoint cyan-white circular lens glint",
        shapeGeometry = "COMPACT_RECT_BLOCK",
        aspectRatioMin = 0.6f,
        aspectRatioMax = 1.8f,
        hasDarkApertureCore = true,
        emitsNearIr = true,
        hasRetroReflectiveGlint = true,
        expectedMagneticMinUt = 55f,
        expectedMagneticMaxUt = 175f,
        acRippleExpected = true,
        wirelessSignatureHint = "Custom PoE / 2.4GHz telemetry node",
        commonConcealmentHosts = "Wall trim, outlet bezel",
        inspectionChecklist = "Inspect physically at close range with torch strobe",
        isActiveInDetector = true,
        isCustomUserEntry = true,
        ownerUserId = ownerUserId
    )

    // =========================================================================
    // F06: Local Device Signature Catalog & 7-Category Vault (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f06_01_builtInCatalogSeedingYields32UniqueDeduplicatedProfilesAndPreservesMutes() = runBlocking {
        val owner = SessionState.LOCAL_GUEST_OWNER_ID
        // Inject legacy v1 duplicate row to confirm ensureSeeded purges it cleanly
        e2e.database.deviceSignatureDao().upsertSignature(
            DeviceSignatureCatalog.defaultSignatures.first().copy(
                id = "elec_indoor_security_cam",
                ownerUserId = DeviceSignatureEntity.BUILT_IN_OWNER_ID,
                isCustomUserEntry = false
            )
        )
        e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()

        val all = e2e.deviceSignatureStore.observeAll(owner).first()
        assertEquals(32, all.size)
        assertEquals("Built-in IDs must be strictly unique", all.size, all.map { it.id }.toSet().size)
        assertNull("Superseded legacy duplicate must be removed", all.firstOrNull { it.id == "elec_indoor_security_cam" })

        // Mute one built-in and re-run seeding: user mute toggle must be preserved
        val targetId = all.first().id
        e2e.deviceSignatureStore.toggleActive(owner, targetId, false).getOrThrow()
        e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
        val afterReseed = e2e.deviceSignatureStore.observeAll(owner).first().first { it.id == targetId }
        assertFalse("Idempotent re-seeding must not overwrite user mute toggle", afterReseed.isActiveInDetector)
    }

    @Test
    fun e2e_t1_f06_02_roomMigration1To2PreservesMutedBuiltInsAndScopesV1CustomsToLocalGuest() = runBlocking {
        val dbName = "e2e_tier1_migration_1_2_${System.nanoTime()}.db"
        migrationHelper.createDatabase(dbName, 1).apply {
            execSQL(
                """
                INSERT INTO device_signatures (
                    id, name, category, threatLevel, cameraAppearance, irCameraLook, glintCameraLook,
                    shapeGeometry, aspectRatioMin, aspectRatioMax, hasDarkApertureCore, emitsNearIr,
                    hasRetroReflectiveGlint, expectedMagneticMinUt, expectedMagneticMaxUt,
                    acRippleExpected, wirelessSignatureHint, commonConcealmentHosts,
                    inspectionChecklist, isActiveInDetector, isCustomUserEntry
                ) VALUES (
                    'cam_smoke_detector', 'Smoke Detector Camera', 'HIDDEN_CAMERA', 'CRITICAL',
                    'Ceiling dome', 'Ring of IR LEDs', 'Sharp glint', 'CIRCULAR_APERTURE_DOME',
                    0.72, 1.35, 1, 1, 1, 58.0, 165.0, 1, '2.4GHz AP', 'Ceiling', 'Inspect louvers',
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
                    'custom_v1_clock', 'V1 Custom Clock Bug', 'HIDDEN_CAMERA', 'HIGH',
                    'Clock lens', '940nm LED', 'Glint', 'WIDE_GRILLE_HOUSING',
                    1.3, 2.5, 1, 1, 1, 65.0, 190.0, 1, 'ClockAP', 'Nightstand', 'Check acrylic',
                    1, 1
                )
                """.trimIndent()
            )
            close()
        }

        migrationHelper.runMigrationsAndValidate(
            dbName,
            2,
            true,
            CameraScoutSignatureDatabase.MIGRATION_1_2
        ).close()

        val migratedDb = Room.databaseBuilder(e2e.app, CameraScoutSignatureDatabase::class.java, dbName)
            .addMigrations(
                CameraScoutSignatureDatabase.MIGRATION_1_2,
                CameraScoutSignatureDatabase.MIGRATION_2_3
            )
            .allowMainThreadQueries()
            .build()
        try {
            val guestRows = migratedDb.deviceSignatureDao().observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            val builtIn = guestRows.first { it.id == "cam_smoke_detector" }
            val v1Custom = guestRows.first { it.id == "custom_v1_clock" }

            assertFalse("Muted built-in state must survive migration", builtIn.isActiveInDetector)
            assertEquals(DeviceSignatureEntity.BUILT_IN_OWNER_ID, builtIn.ownerUserId)
            assertEquals(SessionState.LOCAL_GUEST_OWNER_ID, v1Custom.ownerUserId)
            assertTrue(v1Custom.isCustomUserEntry)

            val aliceRows = migratedDb.deviceSignatureDao().observeAllForOwner("alice_123").first()
            assertNull("V1 custom signature must not leak to authenticated accounts", aliceRows.firstOrNull { it.id == "custom_v1_clock" })
            assertNotNull("Shared built-in must remain visible to all accounts", aliceRows.firstOrNull { it.id == "cam_smoke_detector" })
        } finally {
            migratedDb.close()
            e2e.app.deleteDatabase(dbName)
        }
    }

    @Test
    fun e2e_t1_f06_03_customSignatureCrudSupportsAll7AssignableCategories() = runBlocking {
        val owner = SessionState.LOCAL_GUEST_OWNER_ID
        val categories = DeviceSignatureCategory.assignableCategories
        assertEquals("Must support exactly 7 assignable device signature categories", 7, categories.size)

        categories.forEachIndexed { idx, cat ->
            val entity = sampleCustomSig(
                id = "custom_cat_$idx",
                name = "Custom ${cat.label}",
                category = cat.code,
                ownerUserId = owner
            )
            assertTrue("Upsert failed for category ${cat.code}", e2e.deviceSignatureStore.upsertCustom(owner, entity).isSuccess)
        }

        val all = e2e.deviceSignatureStore.observeAll(owner).first()
        categories.forEachIndexed { idx, cat ->
            val stored = all.firstOrNull { it.id == "custom_cat_$idx" }
            assertNotNull("Missing custom entry for category ${cat.code}", stored)
            assertEquals(cat.code, stored!!.category)
            assertTrue(stored.isCustomUserEntry)
        }

        // Delete one custom entry and verify removal
        e2e.deviceSignatureStore.deleteCustom(owner, "custom_cat_0").getOrThrow()
        assertNull(e2e.deviceSignatureStore.observeAll(owner).first().firstOrNull { it.id == "custom_cat_0" })
    }

    @Test
    fun e2e_t1_f06_04_signatureActiveToggleAndCategoryBulkMuteEnableSemantics() = runBlocking {
        val owner = SessionState.LOCAL_GUEST_OWNER_ID
        e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()

        val initialActive = e2e.deviceSignatureStore.observeActive(owner).first()
        val sampleId = initialActive.first { it.category == DeviceSignatureCategory.SECURITY_CAMERA.code }.id

        // Individual mute removes from observeActive but retains in observeAll
        e2e.deviceSignatureStore.toggleActive(owner, sampleId, false).getOrThrow()
        assertFalse(e2e.deviceSignatureStore.observeActive(owner).first().any { it.id == sampleId })
        assertTrue(e2e.deviceSignatureStore.observeAll(owner).first().any { it.id == sampleId })

        // Category bulk mute disables all HIDDEN_CAMERA entries while preserving other categories
        e2e.deviceSignatureStore.bulkSetCategoryActive(owner, DeviceSignatureCategory.HIDDEN_CAMERA, false).getOrThrow()
        val afterBulkMute = e2e.deviceSignatureStore.observeActive(owner).first()
        assertEquals(0, afterBulkMute.count { it.category == DeviceSignatureCategory.HIDDEN_CAMERA.code })
        assertTrue(afterBulkMute.any { it.category == DeviceSignatureCategory.LISTENING_DEVICE.code })

        // Category bulk re-enable restores all HIDDEN_CAMERA entries
        e2e.deviceSignatureStore.bulkSetCategoryActive(owner, DeviceSignatureCategory.HIDDEN_CAMERA, true).getOrThrow()
        val afterBulkEnable = e2e.deviceSignatureStore.observeActive(owner).first()
        assertTrue(afterBulkEnable.count { it.category == DeviceSignatureCategory.HIDDEN_CAMERA.code } >= 10)
    }

    @Test
    fun e2e_t1_f06_05_vaultViewModelSearchQueryCategoryFilterAndClearReset() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try {
            e2e.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
            val vm = SignatureVaultViewModel(e2e.container)
            awaitUntil { vm.uiState.value.allSignatures.size >= 32 }

            vm.saveCustomSignature(
                name = "Rogue PoE Injector Tap",
                category = DeviceSignatureCategory.NETWORK_INFRASTRUCTURE,
                threatLevel = ThreatLevel.HIGH,
                cameraAppearance = "Unlabelled PoE coupler with micro lens",
                wirelessHint = "Hidden 2.4GHz management SSID",
                concealmentHosts = "Desk cable tray"
            )
            awaitUntil { vm.uiState.value.allSignatures.any { it.name == "Rogue PoE Injector Tap" } }

            vm.selectCategory(DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.code)
            vm.onSearchQueryChanged("Rogue PoE")
            assertEquals(1, vm.uiState.value.filteredSignatures.size)
            assertEquals("Rogue PoE Injector Tap", vm.uiState.value.filteredSignatures.first().name)

            vm.clearSearch()
            assertEquals("", vm.uiState.value.searchQuery)
            vm.selectCategory("ALL")
            assertTrue(vm.uiState.value.filteredSignatures.size >= 33)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun e2e_t1_f06_06_scanForThisDeepLinkFocusesScannerAndSelectsOptimalFilterMode() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val vaultVm = SignatureVaultViewModel(e2e.container)
            val scannerVm = ScannerViewModel(e2e.container)

            val irProfile = DeviceSignatureCatalog.defaultSignatures.first { it.emitsNearIr }
            vaultVm.focusScannerOnSignature(irProfile)
            awaitUntil { scannerVm.uiState.value.focusedSignature?.id == irProfile.id }
            assertEquals(ScannerFilterMode.IR_THERMAL, scannerVm.uiState.value.filterMode)

            val glintOnlyProfile = DeviceSignatureCatalog.defaultSignatures.first {
                !it.emitsNearIr && it.hasRetroReflectiveGlint
            }
            vaultVm.focusScannerOnSignature(glintOnlyProfile)
            awaitUntil { scannerVm.uiState.value.focusedSignature?.id == glintOnlyProfile.id }
            assertEquals(ScannerFilterMode.LENS_REFLECTION, scannerVm.uiState.value.filterMode)

            scannerVm.clearFocusedSignature()
            awaitUntil { scannerVm.uiState.value.focusedSignature == null }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun e2e_t1_f06_07_buildVisionPromptCatalogDigestRespectsFilterFocusAndMaxProfilesBoundary() {
        val repo = DeviceSignatureRepository(e2e.database.deviceSignatureDao())
        val allBuiltIns = DeviceSignatureCatalog.defaultSignatures

        val camerasDigest = repo.buildVisionPromptCatalogDigest(
            activeProfiles = allBuiltIns,
            targetFilterFocus = "CAMERAS_AND_BUGS_ONLY",
            maxProfiles = 5
        )
        val lines = camerasDigest.lines().filter { it.isNotBlank() }
        assertEquals("Digest must cap cleanly at maxProfiles=5", 5, lines.size)
        assertTrue(lines.all { it.startsWith("- [") && it.contains("[Cues:") })

        // Empty active list gracefully falls back to bundled catalog
        val fallbackDigest = repo.buildVisionPromptCatalogDigest(
            activeProfiles = emptyList(),
            targetFilterFocus = "CONCEALMENT_HOSTS",
            maxProfiles = 3
        )
        assertEquals(3, fallbackDigest.lines().filter { it.isNotBlank() }.size)
    }

    // =========================================================================
    // F07: Multi-Tenant-Safe Bidirectional Signature Cloud Sync (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f07_01_multiTenantIsolationPreventsCrossAccountSignatureLeaksLocallyAndInCloud() = runBlocking {
        e2e.signatureCloudPort.failWrites = false
        val aliceSig = sampleCustomSig("alice_sig_1", "Alice Private Smoke Cam", ownerUserId = "alice_123")
        val bobSig = sampleCustomSig("bob_sig_1", "Bob Private Clock Cam", ownerUserId = "bob_456")

        e2e.deviceSignatureStore.upsertCustom("alice_123", aliceSig).getOrThrow()
        e2e.deviceSignatureStore.upsertCustom("bob_456", bobSig).getOrThrow()

        val aliceVisible = e2e.deviceSignatureStore.observeAll("alice_123").first()
        val bobVisible = e2e.deviceSignatureStore.observeAll("bob_456").first()

        assertTrue(aliceVisible.any { it.id == "alice_sig_1" })
        assertFalse("Bob's signature must never appear in Alice's vault", aliceVisible.any { it.id == "bob_sig_1" })
        assertTrue(bobVisible.any { it.id == "bob_sig_1" })
        assertFalse("Alice's signature must never appear in Bob's vault", bobVisible.any { it.id == "alice_sig_1" })

        assertTrue(e2e.signatureCloudPort.uploadedByUser["alice_123"].orEmpty().all { it.ownerUserId == "alice_123" })
        assertTrue(e2e.signatureCloudPort.uploadedByUser["bob_456"].orEmpty().all { it.ownerUserId == "bob_456" })
    }

    @Test
    fun e2e_t1_f07_02_offlineCustomSaveQueuesPendingUpsertAndRetrySyncFlushesToSynced() = runBlocking {
        val uid = "alice_123"
        e2e.signatureCloudPort.failWrites = true

        val sig = sampleCustomSig("offline_up_1", "Offline Ceiling Bug", ownerUserId = uid)
        e2e.deviceSignatureStore.upsertCustom(uid, sig).getOrThrow()

        val pending = e2e.database.deviceSignatureDao().getPendingUpsertsForOwner(uid)
        assertEquals(listOf("offline_up_1"), pending.map { it.id })

        // Restore connectivity and retry sync
        e2e.signatureCloudPort.failWrites = false
        e2e.deviceSignatureStore.retrySync(uid)

        assertTrue(e2e.database.deviceSignatureDao().getPendingUpsertsForOwner(uid).isEmpty())
        assertEquals(SyncStatus.SYNCED, e2e.database.deviceSignatureDao().getByIdForOwner("offline_up_1", uid)?.syncState)
        assertTrue(e2e.deviceSignatureStore.syncState.value is SignatureCloudSyncState.Synced)
        assertTrue(e2e.signatureCloudPort.uploadedByUser[uid].orEmpty().any { it.id == "offline_up_1" })
    }

    @Test
    fun e2e_t1_f07_03_offlineDeleteTombstoneSurvivesProcessRestartAndBlocksStaleCloudResurrection() = runBlocking {
        val uid = "alice_123"
        e2e.signatureCloudPort.failWrites = false
        val sig = sampleCustomSig("tombstone_sig_1", "Deleted Mirror Cam", ownerUserId = uid)
        e2e.deviceSignatureStore.upsertCustom(uid, sig).getOrThrow()

        // Go offline and delete -> durable PENDING_DELETE tombstone written to persistent SQLite DB
        e2e.signatureCloudPort.failWrites = true
        e2e.deviceSignatureStore.deleteCustom(uid, "tombstone_sig_1").getOrThrow()
        assertFalse(e2e.deviceSignatureStore.observeAll(uid).first().any { it.id == "tombstone_sig_1" })
        assertEquals(listOf("tombstone_sig_1"), e2e.database.deviceSignatureDao().getPendingDeletesForOwner(uid).map { it.id })

        // Simulate full cold process restart reusing the exact on-disk SQLite DB
        e2e.simulateProcessRestart()

        // Reconcile a stale cloud snapshot still containing the deleted entry
        e2e.database.deviceSignatureDao().reconcileCloudCustomSignaturesForOwner(
            ownerUserId = uid,
            cloudSignatures = listOf(sig)
        )

        val visibleAfterRestart = e2e.deviceSignatureStore.observeAll(uid).first()
        assertFalse(
            "Persisted tombstone must prevent stale cloud resurrection across process restarts",
            visibleAfterRestart.any { it.id == "tombstone_sig_1" }
        )
        assertEquals(
            SyncStatus.PENDING_DELETE,
            e2e.database.deviceSignatureDao().getByIdForOwner("tombstone_sig_1", uid)?.syncState
        )
    }

    @Test
    fun e2e_t1_f07_04_signatureIdNormalizerProducesFirestoreSafeUniqueIdsAcrossBoundaryInputs() {
        val validRegex = Regex("^[a-zA-Z0-9_\\-]{1,128}$")

        assertEquals("custom_valid-01", SignatureIdNormalizer.canonicalId("custom_valid-01"))
        val blankGenerated = SignatureIdNormalizer.canonicalId("   ", prefix = "sig")
        assertTrue(blankGenerated.startsWith("sig_"))
        assertTrue(validRegex.matches(blankGenerated))

        val illegalA = SignatureIdNormalizer.canonicalId("bad/path/cam?1")
        val illegalB = SignatureIdNormalizer.canonicalId("bad/path/cam!2")
        val overlong = SignatureIdNormalizer.canonicalId("x".repeat(200) + "/bad")

        listOf(illegalA, illegalB, overlong).forEach { id ->
            assertTrue("Normalized ID '$id' must satisfy Firestore isValidId regex", validRegex.matches(id))
            assertTrue("Normalized ID length must be <= 128", id.length <= 128)
        }
        assertNotEquals("Distinct illegal inputs must not collide onto a single constant", illegalA, illegalB)
    }

    @Test
    fun e2e_t1_f07_05_atomicReconciliationPrunesCloudDeletedRowsWhilePreservingPendingUpserts() = runBlocking {
        val uid = "alice_123"
        val dao = e2e.database.deviceSignatureDao()

        dao.upsertSignatures(
            listOf(
                sampleCustomSig("cloud_removed", "Removed On Tablet", ownerUserId = uid).copy(syncState = SyncStatus.SYNCED),
                sampleCustomSig("cloud_kept", "Kept On Cloud", ownerUserId = uid).copy(syncState = SyncStatus.SYNCED),
                sampleCustomSig("local_pending", "Offline Created", ownerUserId = uid).copy(syncState = SyncStatus.PENDING_UPSERT)
            )
        )

        dao.reconcileCloudCustomSignaturesForOwner(
            ownerUserId = uid,
            cloudSignatures = listOf(
                sampleCustomSig("cloud_kept", "Kept On Cloud", ownerUserId = uid),
                sampleCustomSig("cloud_new", "Added On Tablet", ownerUserId = uid)
            )
        )

        val customIds = dao.getCustomForOwnerOnce(uid).map { it.id }.toSet()
        assertEquals(setOf("cloud_kept", "cloud_new", "local_pending"), customIds)
        assertNull("Multi-device cloud deletion must prune cloud_removed", dao.getByIdForOwner("cloud_removed", uid))
    }

    @Test
    fun e2e_t1_f07_06_debouncedNetworkReconnectAutoFlushesPendingOutboxOnceUnderEventBurst() = runTest {
        val inMemoryDb = CameraScoutSignatureDatabase.buildInMemory(e2e.app)
        try {
            val localRepo = DeviceSignatureRepository(inMemoryDb.deviceSignatureDao())
            val cloudPort = CameraScoutE2eRule.FakeSignatureCloudPort(failWrites = true)
            val reconnect = CameraScoutE2eRule.ControllableNetworkReconnectSource()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = SignatureSyncCoordinator(
                localRepository = localRepo,
                cloudPort = cloudPort,
                currentUserId = "alice_123",
                networkReconnectSource = reconnect,
                reconnectDebounceMs = 500L,
                ioDispatcher = dispatcher,
                clock = e2e.clock
            )

            coordinator.start(backgroundScope)
            runCurrent()

            coordinator.saveCustomSignature(sampleCustomSig("burst_sig_1", "Burst Pending Sig", ownerUserId = "alice_123"))
            assertTrue(coordinator.syncState.value is SignatureCloudSyncState.Offline)
            assertEquals(0, cloudPort.uploadedByUser["alice_123"].orEmpty().size)

            // Network comes back with 10 rapid noisy capabilities ticks spaced 20ms apart
            cloudPort.failWrites = false
            repeat(10) {
                reconnect.emitReconnect()
                advanceTimeBy(20L)
                runCurrent()
            }
            // Before 500ms debounce settles, nothing should have flushed yet
            assertEquals(0, cloudPort.uploadedByUser["alice_123"].orEmpty().size)

            // Advance past debounce window -> single consolidated flush uploads exactly once
            advanceTimeBy(600L)
            advanceUntilIdle()

            assertEquals(1, cloudPort.uploadedByUser["alice_123"].orEmpty().size)
            assertTrue(coordinator.syncState.value is SignatureCloudSyncState.Synced)
            coordinator.stop()
        } finally {
            inMemoryDb.close()
        }
    }

    @Test
    fun e2e_t1_f07_07_localGuestCustomSignaturesStayLocalOnlyAndNeverTouchCloudPort() = runBlocking {
        val guest = SessionState.LOCAL_GUEST_OWNER_ID
        val sig = sampleCustomSig("guest_sig_1", "Guest Custom Bug", ownerUserId = guest)

        e2e.deviceSignatureStore.upsertCustom(guest, sig).getOrThrow()
        e2e.deviceSignatureStore.toggleActive(guest, "guest_sig_1", false).getOrThrow()
        e2e.deviceSignatureStore.retrySync(guest)

        assertEquals(SignatureCloudSyncState.LocalOnly, e2e.deviceSignatureStore.syncState.value)
        assertTrue(e2e.signatureCloudPort.uploadedByUser[guest].isNullOrEmpty())
        assertFalse(e2e.deviceSignatureStore.observeAll(guest).first().first { it.id == "guest_sig_1" }.isActiveInDetector)
    }

    // =========================================================================
    // F08: Robust Preferences & Covert Settings Persistence (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f08_01_userPreferencesDefaultsAndRoundTripPersistenceAcrossRestart() = runBlocking {
        val defaults = e2e.preferencesRepository.preferencesFlow.first()
        assertEquals(ThemeMode.TACTICAL_DARK, defaults.themeMode)
        assertEquals(0.30f, defaults.irSensitivity, 0.001f)
        assertEquals(0.30f, defaults.glintThreshold, 0.001f)
        assertEquals(85.0f, defaults.magneticAlertThresholdUt, 0.01f)
        assertEquals(0.60f, defaults.proximitySensitivity, 0.001f)
        assertTrue(defaults.audioGeigerEnabled)
        assertTrue(defaults.hapticFeedbackEnabled)
        assertEquals(PreferencesRepository.DEFAULT_ROOM_NAME, defaults.defaultRoomName)
        assertEquals(PreferencesRepository.DEFAULT_COVERT_BRIGHTNESS, defaults.covertBrightness, 0.001f)

        e2e.preferencesRepository.setThemeMode(ThemeMode.COVERT_STEALTH)
        e2e.preferencesRepository.setIrSensitivity(0.75f)
        e2e.preferencesRepository.setGlintThreshold(0.65f)
        e2e.preferencesRepository.setMagneticThreshold(115.0f)
        e2e.preferencesRepository.setProximitySensitivity(0.85f)
        e2e.preferencesRepository.setAudioGeigerEnabled(false)
        e2e.preferencesRepository.setHapticFeedbackEnabled(false)
        assertTrue(e2e.preferencesRepository.setDefaultRoomName("VIP Suite 901"))
        e2e.preferencesRepository.setCovertBrightness(0.05f)

        e2e.simulateProcessRestart()

        val restored = e2e.preferencesRepository.preferencesFlow.first()
        assertEquals(ThemeMode.COVERT_STEALTH, restored.themeMode)
        assertEquals(0.75f, restored.irSensitivity, 0.001f)
        assertEquals(0.65f, restored.glintThreshold, 0.001f)
        assertEquals(115.0f, restored.magneticAlertThresholdUt, 0.01f)
        assertEquals(0.85f, restored.proximitySensitivity, 0.001f)
        assertFalse(restored.audioGeigerEnabled)
        assertFalse(restored.hapticFeedbackEnabled)
        assertEquals("VIP Suite 901", restored.defaultRoomName)
        assertEquals(0.05f, restored.covertBrightness, 0.001f)
    }

    @Test
    fun e2e_t1_f08_02_boundaryClampingAndNaNInfinityGuardsAcrossAllNumericPreferences() = runBlocking {
        val repo = e2e.preferencesRepository

        // Lower bounds
        repo.setIrSensitivity(-5f)
        repo.setGlintThreshold(-0.1f)
        repo.setMagneticThreshold(10f)
        repo.setProximitySensitivity(0.0f)
        repo.setCovertBrightness(0.0f)
        val low = repo.preferencesFlow.first()
        assertEquals(0.0f, low.irSensitivity, 0.001f)
        assertEquals(0.0f, low.glintThreshold, 0.001f)
        assertEquals(50.0f, low.magneticAlertThresholdUt, 0.01f)
        assertEquals(0.15f, low.proximitySensitivity, 0.001f)
        assertEquals(PreferencesRepository.MIN_COVERT_BRIGHTNESS, low.covertBrightness, 0.001f)

        // Upper bounds
        repo.setIrSensitivity(2.5f)
        repo.setGlintThreshold(99f)
        repo.setMagneticThreshold(999f)
        repo.setProximitySensitivity(5.0f)
        repo.setCovertBrightness(1.0f)
        val high = repo.preferencesFlow.first()
        assertEquals(1.0f, high.irSensitivity, 0.001f)
        assertEquals(1.0f, high.glintThreshold, 0.001f)
        assertEquals(300.0f, high.magneticAlertThresholdUt, 0.01f)
        assertEquals(1.0f, high.proximitySensitivity, 0.001f)
        assertEquals(PreferencesRepository.MAX_COVERT_BRIGHTNESS, high.covertBrightness, 0.001f)

        // Non-finite NaN / Infinity safely fall back to defaults
        repo.setIrSensitivity(Float.NaN)
        repo.setGlintThreshold(Float.POSITIVE_INFINITY)
        repo.setMagneticThreshold(Float.NEGATIVE_INFINITY)
        repo.setProximitySensitivity(Float.NaN)
        repo.setCovertBrightness(Float.POSITIVE_INFINITY)
        val finite = repo.preferencesFlow.first()
        assertEquals(0.30f, finite.irSensitivity, 0.001f)
        assertEquals(0.30f, finite.glintThreshold, 0.001f)
        assertEquals(85.0f, finite.magneticAlertThresholdUt, 0.01f)
        assertEquals(0.60f, finite.proximitySensitivity, 0.001f)
        assertEquals(PreferencesRepository.DEFAULT_COVERT_BRIGHTNESS, finite.covertBrightness, 0.001f)
    }

    @Test
    fun e2e_t1_f08_03_defaultRoomNameValidationRejectsBlankAndBoundsTo80Chars() = runBlocking {
        val repo = e2e.preferencesRepository

        assertTrue(repo.setDefaultRoomName("  Executive Suite 4B  "))
        assertEquals("Executive Suite 4B", repo.preferencesFlow.first().defaultRoomName)

        assertFalse("Empty room name must be rejected", repo.setDefaultRoomName(""))
        assertFalse("Whitespace-only room name must be rejected", repo.setDefaultRoomName("   \t\n  "))
        assertEquals("Existing valid room name must be retained", "Executive Suite 4B", repo.preferencesFlow.first().defaultRoomName)

        val longRoom = "Suite_" + "A".repeat(120)
        assertTrue(repo.setDefaultRoomName(longRoom))
        assertEquals(80, repo.preferencesFlow.first().defaultRoomName.length)
    }

    @Test
    fun e2e_t1_f08_04_aiDetectorSettingsSingleSourceOfTruthClampingRoundTripAndReset() = runBlocking {
        val repo = e2e.preferencesRepository
        val modified = AiDetectorSettings(
            isContinuousLiveEnabled = false,
            minConfidencePercent = 12, // clamped to 30
            targetFilter = AiDetectionTargetFilter.CONCEALMENT_HOSTS,
            cadenceMode = AiScanCadenceMode.RAPID_SWEEP,
            maxLabelsOnScreen = 42, // clamped to 10
            detectionWindowDurationSec = 0.5f, // clamped to 2.0f
            keepWindowsUntilCleared = true,
            aiModelMode = AiModelPrecisionMode.GEMINI_FLASH_DEEP,
            boxStyle = AiBoundingBoxStyle.FULL_FRAME,
            boxFillOpacity = 0.90f, // clamped to 0.35f
            labelDensity = AiLabelDensity.FORENSIC_FULL,
            enableSignatureDbMatching = false,
            autoLogCriticalThreats = true
        )
        repo.saveAiDetectorSettings(modified)
        val loaded = repo.aiDetectorSettingsFlow.first()

        assertFalse(loaded.isContinuousLiveEnabled)
        assertEquals(30, loaded.minConfidencePercent)
        assertEquals(AiDetectionTargetFilter.CONCEALMENT_HOSTS, loaded.targetFilter)
        assertEquals(AiScanCadenceMode.RAPID_SWEEP, loaded.cadenceMode)
        assertEquals(10, loaded.maxLabelsOnScreen)
        assertEquals(2.0f, loaded.detectionWindowDurationSec, 0.01f)
        assertTrue(loaded.keepWindowsUntilCleared)
        assertEquals(AiModelPrecisionMode.GEMINI_FLASH_DEEP, loaded.aiModelMode)
        assertEquals(AiBoundingBoxStyle.FULL_FRAME, loaded.boxStyle)
        assertEquals(0.35f, loaded.boxFillOpacity, 0.001f)
        assertEquals(AiLabelDensity.FORENSIC_FULL, loaded.labelDensity)
        assertFalse(loaded.enableSignatureDbMatching)
        assertTrue(loaded.autoLogCriticalThreats)

        repo.resetAiDetectorSettings()
        assertEquals(AiDetectorSettings(), repo.aiDetectorSettingsFlow.first())
    }

    @Test
    fun e2e_t1_f08_05_corruptedDataStoreProtobufFileRecoversGracefullyToDefaults() = runBlocking {
        val corruptedFile = File(e2e.tempDir, "corrupt_tier1.preferences_pb")
        corruptedFile.writeBytes(ByteArray(256) { ((it * 97 + 13) and 0xFF).toByte() })

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val ds = PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
                produceFile = { corruptedFile }
            )
            val repo = PreferencesRepository(ds)
            val recovered = repo.preferencesFlow.first()
            assertEquals(UserPreferences(), recovered)
            assertEquals(AiDetectorSettings(), repo.aiDetectorSettingsFlow.first())

            assertTrue(repo.setDefaultRoomName("Recovered Room"))
            assertEquals("Recovered Room", repo.preferencesFlow.first().defaultRoomName)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun e2e_t1_f08_06_ioExceptionInDataStoreFlowRecoversCleanlyToDefaultPreferences() = runBlocking {
        val failingDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow { throw IOException("Simulated flash read I/O failure") }
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                throw IOException("Simulated flash write I/O failure")
        }
        val repo = PreferencesRepository(failingDataStore)
        assertEquals(UserPreferences(), repo.preferencesFlow.first())
        assertEquals(AiDetectorSettings(), repo.aiDetectorSettingsFlow.first())
    }

    @Test
    fun e2e_t1_f08_07_debouncedPreferenceWriterCoalescesRapidSliderDragsAndSupportsCancelAll() = runTest {
        var writeCount = 0
        var lastWritten = 0f
        val writer = DebouncedPreferenceWriter(scope = this, debounceMs = 200L)

        for (step in 1..20) {
            val value = 50f + step * 10f
            writer.submit("mag_threshold") {
                writeCount++
                lastWritten = value
            }
            advanceTimeBy(15L)
        }
        assertEquals("Rapid drags within debounce window must not commit prematurely", 0, writeCount)

        advanceTimeBy(250L)
        runCurrent()
        assertEquals("Rapid drags must coalesce into exactly 1 write", 1, writeCount)
        assertEquals(250f, lastWritten, 0.01f)

        // Cancel pending write before debounce fires
        writer.submit("mag_threshold") { writeCount++ }
        advanceTimeBy(100L)
        writer.cancelAll()
        advanceTimeBy(300L)
        runCurrent()
        assertEquals("cancelAll() must abort pending debounced write", 1, writeCount)
    }

    // =========================================================================
    // F09: Safe AES-256 Encrypted PDF Audit Export & Sharing (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f09_01_aes256EncryptedExportDecryptsWithValidPassphraseAndRejectsWrongOrLegacyPasswords() = runBlocking {
        val service = PdfGenerationService(e2e.app)
        val logs = listOf(
            ScanLog.create(
                id = "pdf_ir_1",
                title = "850nm Smoke Detector LED",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Bedroom 402",
                sensorSummary = "850nm IR core locked",
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null
            ),
            ScanLog.create(
                id = "pdf_mag_1",
                title = "Hidden Buck Converter",
                detectionType = DetectionType.MAGNETIC_EMF,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Bedside Outlet",
                peakMagnitudeUt = 132.4,
                signalStrengthDbm = null,
                macOrBssid = null
            )
        )

        val report = service.exportAuditPdf(
            logs = logs,
            roomName = "Hotel Suite 402",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("LegalAudit#418!"),
            auditorLabel = "Local Guest Inspector"
        ).getOrThrow()

        assertTrue(report.isEncrypted)
        assertEquals(2, report.logCount)
        assertTrue(report.pdfFile.exists() && report.pdfFile.length() > 500L)
        assertNotNull(report.encryptedEnvelopeFile)
        assertTrue(report.encryptedEnvelopeFile!!.exists() && report.encryptedEnvelopeFile!!.length() > 500L)

        val decrypted = E2ePdfOracle.extractPdfText(report.pdfFile, "LegalAudit#418!")
        val normalizedText = decrypted.replace(Regex("\\s+"), " ")
        assertTrue("Expected title in decrypted PDF: $normalizedText", normalizedText.contains("850nm Smoke Detector LED"))
        assertTrue("Expected measured 132.4 uT in decrypted PDF", normalizedText.contains("132.4"))
        E2ePdfOracle.assertNoFabricatedTelemetry(normalizedText)
        E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(report.pdfFile)
    }

    @Test
    fun e2e_t1_f09_02_jcaProviderPriority1IsNeverHijackedByBouncyCastleAfterExport() = runBlocking {
        val initialTopProviderName = Security.getProviders().first().name
        val service = PdfGenerationService(e2e.app)
        val report = service.exportAuditPdf(
            logs = emptyList(),
            roomName = "JCA Guard Room",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("JcaSafety#99"),
            auditorLabel = "Auditor"
        ).getOrThrow()

        assertTrue(report.pdfFile.exists())
        E2ePdfOracle.assertJcaPriority1NotHijacked()
        assertEquals(
            "Priority-1 JCA provider must remain completely undisturbed after PDF export",
            initialTopProviderName,
            Security.getProviders().first().name
        )
    }

    @Test
    fun e2e_t1_f09_03_explicitPassphrasePolicyRejectsBlankAndSupportsExplicitUnencryptedExport() = runBlocking {
        val service = PdfGenerationService(e2e.app)
        val sampleLogs = listOf(
            ScanLog.create(
                id = "pol_1",
                title = "BLE Tracker Beacon",
                detectionType = DetectionType.RF_WIRELESS,
                threatLevel = ThreatLevel.HIGH,
                signalStrengthDbm = -46,
                macOrBssid = "AA:BB:CC:11:22:33"
            )
        )

        assertTrue(
            "Blank passphrase must return Result.failure (zero silent hardcoded fallback)",
            service.exportAuditPdf(sampleLogs, "Room 101", PdfPassphrasePolicy.Encrypted(""), "Guest").isFailure
        )
        assertTrue(
            "Whitespace passphrase must return Result.failure",
            service.exportAuditPdf(sampleLogs, "Room 101", PdfPassphrasePolicy.Encrypted("   \t  "), "Guest").isFailure
        )

        val plain = service.exportAuditPdf(
            logs = sampleLogs,
            roomName = "Room 101",
            passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
            auditorLabel = "Guest"
        ).getOrThrow()

        assertFalse(plain.isEncrypted)
        assertNull("Unencrypted export must not create companion GCM envelope", plain.encryptedEnvelopeFile)
        val plainText = E2ePdfOracle.extractPdfText(plain.pdfFile, passphrase = null)
        assertTrue(plainText.contains("UNENCRYPTED"))
        assertTrue(plainText.contains("-46 dBm"))
        assertTrue(plainText.contains("AA:BB:CC:11:22:33"))
    }

    @Test
    fun e2e_t1_f09_04_sha256PayloadAttestationIsPassphraseInvariantAndContentSensitive() = runBlocking {
        val service = PdfGenerationService(e2e.app)
        val logs = listOf(
            ScanLog.create(
                id = "att_1",
                title = "Clock Lens Glint",
                detectionType = DetectionType.LENS_GLINT,
                threatLevel = ThreatLevel.CRITICAL,
                notes = "Original evidence note"
            )
        )

        val encAlpha = service.exportAuditPdf(logs, "Suite A", PdfPassphrasePolicy.Encrypted("Alpha#111"), "Inspector").getOrThrow()
        val encBeta = service.exportAuditPdf(logs, "Suite A", PdfPassphrasePolicy.Encrypted("Beta#222"), "Inspector").getOrThrow()
        val plain = service.exportAuditPdf(logs, "Suite A", PdfPassphrasePolicy.UnencryptedExplicit, "Inspector").getOrThrow()

        assertEquals(64, encAlpha.sha256Fingerprint.length)
        assertEquals("SHA-256 attestation must not depend on passphrase (no offline passphrase oracle)", encAlpha.sha256Fingerprint, encBeta.sha256Fingerprint)
        assertEquals(encAlpha.sha256Fingerprint, plain.sha256Fingerprint)

        val modifiedLogs = listOf(logs.first().copy(notes = "Tampered evidence note"))
        val modified = service.exportAuditPdf(modifiedLogs, "Suite A", PdfPassphrasePolicy.Encrypted("Alpha#111"), "Inspector").getOrThrow()
        assertNotEquals("Altered report payload must produce a distinct SHA-256 digest", encAlpha.sha256Fingerprint, modified.sha256Fingerprint)
    }

    @Test
    fun e2e_t1_f09_05_unicodeRoomNamesLocaleUsFormattingAndEmptyAuditReportBoundary() = runBlocking {
        val service = PdfGenerationService(e2e.app)
        E2eHardwareShadows.withDefaultLocale("de-DE") {
            val emptyExport = service.exportAuditPdf(
                logs = emptyList(),
                roomName = "Suite Zürich — 402",
                passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
                auditorLabel = "Prüfer Müller"
            ).getOrThrow()
            val emptyText = E2ePdfOracle.extractPdfText(emptyExport.pdfFile, passphrase = null)
            assertTrue("Empty report must render clean audit notice", emptyText.contains("NO SURVEILLANCE ANOMALIES RECORDED"))
            assertTrue("Unicode facility name must survive PDF embedding", emptyText.contains("Zürich"))

            val magExport = service.exportAuditPdf(
                logs = listOf(
                    ScanLog.create(
                        id = "de_mag_1",
                        title = "Magnetic Spike",
                        detectionType = DetectionType.MAGNETIC_EMF,
                        threatLevel = ThreatLevel.HIGH,
                        peakMagnitudeUt = 104.7
                    )
                ),
                roomName = "Suite Zürich",
                passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
                auditorLabel = "Inspector"
            ).getOrThrow()
            val magText = E2ePdfOracle.extractPdfText(magExport.pdfFile, passphrase = null)
            assertTrue("Numeric telemetry must use Locale.US dot decimal under de-DE", magText.contains("104.7"))
            assertFalse("Numeric telemetry must not emit German comma decimal 104,7", magText.contains("104,7"))
        }
    }

    @Test
    fun e2e_t1_f09_06_fileProviderContentUriShareIntentWithClipDataAndCachePruningLimit() = runBlocking {
        val service = PdfGenerationService(e2e.app)
        var latestReport = service.exportAuditPdf(
            logs = emptyList(),
            roomName = "Prune Room",
            passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
            auditorLabel = "Guest"
        ).getOrThrow()

        // Verify FileProvider content:// chooser + inner ACTION_SEND with ClipData & read grant
        assertEquals("content", latestReport.pdfUri.scheme)
        val chooser = service.createShareIntent(latestReport)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertNotNull(chooser.clipData)
        assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        @Suppress("DEPRECATION")
        val targetIntent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(targetIntent)
        E2ePdfOracle.assertSafeFileProviderShareIntent(targetIntent!!, e2e.app.packageName)

        // Export 13 more files -> cache pruning must bound directory to <= MAX_CACHED_REPORT_FILES (10)
        repeat(13) {
            latestReport = service.exportAuditPdf(
                logs = emptyList(),
                roomName = "Prune Room",
                passphrasePolicy = PdfPassphrasePolicy.UnencryptedExplicit,
                auditorLabel = "Guest"
            ).getOrThrow()
        }
        val reportsDir = File(e2e.app.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR)
        val remainingFiles = reportsDir.listFiles()?.count { it.isFile } ?: 0
        assertTrue(
            "Cache pruning must cap files at <= ${PdfGenerationService.MAX_CACHED_REPORT_FILES} (found $remainingFiles)",
            remainingFiles <= PdfGenerationService.MAX_CACHED_REPORT_FILES
        )
    }

    @Test
    fun e2e_t1_f09_07_reportsViewModelPdfExportTransitionsIdleErrorReadyAndDismiss() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val vm = ReportsViewModel(e2e.container)
            vm.openPdfDialog()
            assertTrue(vm.uiState.value.showPdfDialog)
            assertEquals(PdfExportUiState.Idle, vm.uiState.value.pdfExportState)

            // Blank passphrase -> Error state immediately
            vm.exportPdf(facilityName = "Room 9B", passphrase = "   ", unencryptedExplicit = false)
            assertTrue(
                "Blank passphrase must transition to PdfExportUiState.Error",
                vm.uiState.value.pdfExportState is PdfExportUiState.Error
            )

            // Valid passphrase -> Ready with encrypted PDF & share intent
            vm.exportPdf(facilityName = "Room 9B", passphrase = "VaultPass#2026", unencryptedExplicit = false)
            awaitUntil(timeoutMs = 10_000L) { vm.uiState.value.pdfExportState is PdfExportUiState.Ready }
            val ready = vm.uiState.value.pdfExportState as PdfExportUiState.Ready
            assertTrue(ready.report.isEncrypted)
            assertEquals(Intent.ACTION_CHOOSER, ready.shareIntent.action)

            vm.dismissPdfDialog()
            assertFalse(vm.uiState.value.showPdfDialog)
            assertEquals(PdfExportUiState.Idle, vm.uiState.value.pdfExportState)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
