package com.example.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.auth.SessionState
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CameraScoutDatabaseMigrationTest {

    @get:Rule
    val migrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        CameraScoutSignatureDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migration1To2_preservesBuiltInAndCustomSignaturesAndCreatesScanLogsTable() = runBlocking {
        val dbName = "migration_test_v1_v2.db"
        migrationTestHelper.createDatabase(dbName, 1).apply {
            // Insert one built-in row (muted by user) and one custom row in v1 schema
            execSQL(
                """
                INSERT INTO device_signatures (
                    id, name, category, threatLevel, cameraAppearance, irCameraLook, glintCameraLook,
                    shapeGeometry, aspectRatioMin, aspectRatioMax, hasDarkApertureCore, emitsNearIr,
                    hasRetroReflectiveGlint, expectedMagneticMinUt, expectedMagneticMaxUt,
                    acRippleExpected, wirelessSignatureHint, commonConcealmentHosts,
                    inspectionChecklist, isActiveInDetector, isCustomUserEntry
                ) VALUES (
                    'cam_usb_wall_charger', 'USB Wall Charger Pinhole Camera', 'HIDDEN_CAMERA', 'CRITICAL',
                    'Compact cube with pinhole', '940nm dots', 'Cyan glint', 'COMPACT_RECT_BLOCK',
                    0.6, 1.45, 1, 1, 1, 68.0, 220.0, 1, 'ESP AP', 'Wall outlet', 'Unplug and inspect',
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
                    'custom_v1_lamp', 'Legacy V1 Custom Lamp Bug', 'HIDDEN_CAMERA', 'HIGH',
                    'Lamp socket pinhole', 'Faint IR', 'Sharp glint', 'CIRCULAR_APERTURE_DOME',
                    0.7, 1.3, 1, 1, 1, 55.0, 140.0, 1, 'LampCam', 'Bedside lamp', 'Check seam',
                    1, 1
                )
                """.trimIndent()
            )
            close()
        }

        // Run real Room MIGRATION_1_2 with schema validation against exported 2.json
        val migratedSqlite = migrationTestHelper.runMigrationsAndValidate(
            dbName,
            2,
            true,
            CameraScoutSignatureDatabase.MIGRATION_1_2
        )
        migratedSqlite.close()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val roomDb = Room.databaseBuilder(
            context,
            CameraScoutSignatureDatabase::class.java,
            dbName
        )
            .addMigrations(
                CameraScoutSignatureDatabase.MIGRATION_1_2,
                CameraScoutSignatureDatabase.MIGRATION_2_3
            )
            .allowMainThreadQueries()
            .build()

        try {
            val sigDao = roomDb.deviceSignatureDao()
            val guestSigs = sigDao.observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            val builtIn = guestSigs.firstOrNull { it.id == "cam_usb_wall_charger" }
            val migratedCustom = guestSigs.firstOrNull { it.id == "custom_v1_lamp" }

            assertNotNull("Built-in row must survive v1->v2 migration", builtIn)
            assertEquals("User mute toggle on built-in must be preserved", false, builtIn!!.isActiveInDetector)
            assertEquals(DeviceSignatureEntity.BUILT_IN_OWNER_ID, builtIn.ownerUserId)

            assertNotNull("V1 custom row must survive migration under local_guest", migratedCustom)
            assertEquals(SessionState.LOCAL_GUEST_OWNER_ID, migratedCustom!!.ownerUserId)
            assertTrue(migratedCustom.isCustomUserEntry)

            // Verify another authenticated user does NOT inherit local_guest's migrated custom row
            val aliceSigs = sigDao.observeAllForOwner("alice_123").first()
            assertNull("Alice must not see local_guest's custom signature", aliceSigs.firstOrNull { it.id == "custom_v1_lamp" })
            assertNotNull("Alice still sees shared built-in signatures", aliceSigs.firstOrNull { it.id == "cam_usb_wall_charger" })

            // Verify newly created scan_logs table accepts nullable telemetry
            val scanLogDao = roomDb.scanLogDao()
            val opticalEntity = ScanLog.create(
                id = "log_optical_1",
                title = "850nm IR Emitter",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.HIGH,
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null,
                createdAtEpochMs = 1_700_000_000_000L
            ).toEntity(ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID, syncState = SyncStatus.SYNCED)
            scanLogDao.upsert(opticalEntity)

            val stored = scanLogDao.getById(SessionState.LOCAL_GUEST_OWNER_ID, "log_optical_1")
            assertNotNull(stored)
            assertNull(stored!!.peakMagnitudeUt)
            assertNull(stored.signalStrengthDbm)
            assertNull(stored.macOrBssid)
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun builtInCatalogSeeding_removesLegacyDuplicateAndHas32UniqueProfiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = DeviceSignatureRepository(db.deviceSignatureDao())
            // Seed a legacy v1 duplicate row first
            db.deviceSignatureDao().upsertSignature(
                DeviceSignatureCatalog.defaultSignatures.first().copy(
                    id = "elec_indoor_security_cam",
                    ownerUserId = DeviceSignatureEntity.BUILT_IN_OWNER_ID,
                    isCustomUserEntry = false
                )
            )
            repo.ensureSeeded()

            val all = repo.observeAllForOwner(SessionState.LOCAL_GUEST_OWNER_ID).first()
            assertEquals(32, all.size)
            assertNull(all.firstOrNull { it.id == "elec_indoor_security_cam" })
            assertNotNull(all.firstOrNull { it.id == "elec_smart_door_window_sensor" })
            assertEquals(all.size, all.map { it.id }.toSet().size)
        } finally {
            db.close()
        }
    }
}
