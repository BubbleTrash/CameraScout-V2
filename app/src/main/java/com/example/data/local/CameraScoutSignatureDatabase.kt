package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DeviceSignatureEntity::class, ScanLogEntity::class],
    version = 3,
    exportSchema = true
)
abstract class CameraScoutSignatureDatabase : RoomDatabase() {

    abstract fun deviceSignatureDao(): DeviceSignatureDao
    abstract fun scanLogDao(): ScanLogDao

    companion object {
        const val DATABASE_NAME: String = "camerascout_device_signatures.db"

        /**
         * Explicit non-destructive migration from Room v1 -> v2:
         * 1. Upgrades `device_signatures` to composite PK `(id, ownerUserId)` with durable
         *    `syncState` and `updatedAtEpochMs`, preserving all user active toggles and scoping
         *    pre-existing v1 custom signatures safely to `'local_guest'` while keeping bundled
         *    built-in signatures shared under `''`.
         * 2. Creates offline-first `scan_logs` table with nullable telemetry and durable syncState.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `device_signatures_v2` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `threatLevel` TEXT NOT NULL,
                        `cameraAppearance` TEXT NOT NULL,
                        `irCameraLook` TEXT NOT NULL,
                        `glintCameraLook` TEXT NOT NULL,
                        `shapeGeometry` TEXT NOT NULL,
                        `aspectRatioMin` REAL NOT NULL,
                        `aspectRatioMax` REAL NOT NULL,
                        `hasDarkApertureCore` INTEGER NOT NULL,
                        `emitsNearIr` INTEGER NOT NULL,
                        `hasRetroReflectiveGlint` INTEGER NOT NULL,
                        `expectedMagneticMinUt` REAL NOT NULL,
                        `expectedMagneticMaxUt` REAL NOT NULL,
                        `acRippleExpected` INTEGER NOT NULL,
                        `wirelessSignatureHint` TEXT NOT NULL,
                        `commonConcealmentHosts` TEXT NOT NULL,
                        `inspectionChecklist` TEXT NOT NULL,
                        `isActiveInDetector` INTEGER NOT NULL,
                        `isCustomUserEntry` INTEGER NOT NULL,
                        `ownerUserId` TEXT NOT NULL,
                        `syncState` TEXT NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`, `ownerUserId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `device_signatures_v2` (
                        `id`, `name`, `category`, `threatLevel`, `cameraAppearance`,
                        `irCameraLook`, `glintCameraLook`, `shapeGeometry`,
                        `aspectRatioMin`, `aspectRatioMax`, `hasDarkApertureCore`,
                        `emitsNearIr`, `hasRetroReflectiveGlint`, `expectedMagneticMinUt`,
                        `expectedMagneticMaxUt`, `acRippleExpected`, `wirelessSignatureHint`,
                        `commonConcealmentHosts`, `inspectionChecklist`, `isActiveInDetector`,
                        `isCustomUserEntry`, `ownerUserId`, `syncState`, `updatedAtEpochMs`
                    )
                    SELECT
                        `id`, `name`, `category`, `threatLevel`, `cameraAppearance`,
                        `irCameraLook`, `glintCameraLook`, `shapeGeometry`,
                        `aspectRatioMin`, `aspectRatioMax`, `hasDarkApertureCore`,
                        `emitsNearIr`, `hasRetroReflectiveGlint`, `expectedMagneticMinUt`,
                        `expectedMagneticMaxUt`, `acRippleExpected`, `wirelessSignatureHint`,
                        `commonConcealmentHosts`, `inspectionChecklist`, `isActiveInDetector`,
                        `isCustomUserEntry`,
                        CASE WHEN `isCustomUserEntry` = 1 THEN 'local_guest' ELSE '' END,
                        'SYNCED',
                        0
                    FROM `device_signatures`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `device_signatures`")
                db.execSQL("ALTER TABLE `device_signatures_v2` RENAME TO `device_signatures`")
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_device_signatures_ownerUserId_isCustomUserEntry_syncState`
                    ON `device_signatures` (`ownerUserId`, `isCustomUserEntry`, `syncState`)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scan_logs` (
                        `id` TEXT NOT NULL,
                        `ownerUserId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `detectionType` TEXT NOT NULL,
                        `threatLevel` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `roomLocation` TEXT NOT NULL,
                        `sensorSummary` TEXT NOT NULL,
                        `aiAnalysis` TEXT NOT NULL,
                        `confidenceScore` INTEGER NOT NULL,
                        `peakMagnitudeUt` REAL,
                        `signalStrengthDbm` INTEGER,
                        `macOrBssid` TEXT,
                        `notes` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        `syncState` TEXT NOT NULL,
                        PRIMARY KEY(`id`, `ownerUserId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS `index_scan_logs_ownerUserId_syncState_createdAtEpochMs`
                    ON `scan_logs` (`ownerUserId`, `syncState`, `createdAtEpochMs`)
                    """.trimIndent()
                )
            }
        }

        /**
         * Explicit non-destructive migration from Room v2 -> v3:
         * Adds nullable local-only `evidenceImagePath` column to `scan_logs` for on-device
         * annotated photo evidence snapshots without disturbing existing rows or indexes.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scan_logs ADD COLUMN evidenceImagePath TEXT DEFAULT NULL")
            }
        }

        @Volatile
        private var INSTANCE: CameraScoutSignatureDatabase? = null

        fun getInstance(context: Context): CameraScoutSignatureDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CameraScoutSignatureDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        fun buildInMemory(context: Context): CameraScoutSignatureDatabase =
            Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                CameraScoutSignatureDatabase::class.java
            )
                .allowMainThreadQueries()
                .setQueryExecutor { command -> command.run() }
                .setTransactionExecutor { command -> command.run() }
                .build()
    }
}
