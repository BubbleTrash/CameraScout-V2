package com.example.data.preferences

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiLabelDensity
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiScanCadenceMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PreferencesRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createIsolatedRepo(fileName: String = "test_prefs.preferences_pb"): Pair<File, PreferencesRepository> {
        val file = File(tempFolder.root, fileName)
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { file }
        )
        return file to PreferencesRepository(dataStore)
    }

    @Test
    fun roundTripsAllAiDetectorSettingsThroughDataStore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = PreferencesRepository(context)

        val custom = AiDetectorSettings(
            isContinuousLiveEnabled = false,
            minConfidencePercent = 72,
            targetFilter = AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY,
            cadenceMode = AiScanCadenceMode.MANUAL_DEEP,
            maxLabelsOnScreen = 10,
            detectionWindowDurationSec = 18f,
            keepWindowsUntilCleared = true,
            aiModelMode = AiModelPrecisionMode.GEMINI_FLASH_DEEP,
            boxStyle = AiBoundingBoxStyle.MINIMAL_RETICLE,
            boxFillOpacity = 0.25f,
            labelDensity = AiLabelDensity.FORENSIC_FULL,
            enableSignatureDbMatching = false,
            showDatabaseMatchOnLabel = false,
            showIrAndGlintMarkers = false,
            showWindowCountdownTimer = false,
            alertOnCovertDeviceLock = false,
            showBoundingBoxes = false,
            showConfidencePercentage = false,
            showThreatBadges = false,
            showInspectionAdviceOnScreen = false,
            enableOnDeviceMotionTracking = false,
            autoLogCriticalThreats = true
        )

        repo.saveAiDetectorSettings(custom)
        val loaded = repo.aiDetectorSettingsFlow.first()
        assertEquals(custom, loaded)
    }

    @Test
    fun clampsOutOfRangeAiDetectorNumericSettings() = runBlocking {
        val (_, repo) = createIsolatedRepo("clamp_ai.preferences_pb")

        val extreme = AiDetectorSettings(
            minConfidencePercent = 999,
            maxLabelsOnScreen = 50,
            detectionWindowDurationSec = 120f,
            boxFillOpacity = 0.95f
        )

        repo.saveAiDetectorSettings(extreme)
        val loaded = repo.aiDetectorSettingsFlow.first()

        assertEquals(90, loaded.minConfidencePercent)
        assertEquals(10, loaded.maxLabelsOnScreen)
        assertEquals(30f, loaded.detectionWindowDurationSec, 0.01f)
        assertEquals(0.35f, loaded.boxFillOpacity, 0.001f)
    }

    @Test
    fun roundTripsAndClampsProximitySensitivityAndCovertBrightnessThroughDataStore() = runBlocking {
        val (_, repo) = createIsolatedRepo("clamp_sens.preferences_pb")

        repo.setProximitySensitivity(0.82f)
        assertEquals(0.82f, repo.preferencesFlow.first().proximitySensitivity, 0.001f)

        repo.setProximitySensitivity(0.01f)
        assertEquals(0.15f, repo.preferencesFlow.first().proximitySensitivity, 0.001f)

        repo.setProximitySensitivity(2.5f)
        assertEquals(1.0f, repo.preferencesFlow.first().proximitySensitivity, 0.001f)

        repo.setCovertBrightness(0.001f)
        assertEquals(PreferencesRepository.MIN_COVERT_BRIGHTNESS, repo.preferencesFlow.first().covertBrightness, 0.001f)

        repo.setCovertBrightness(0.95f)
        assertEquals(PreferencesRepository.MAX_COVERT_BRIGHTNESS, repo.preferencesFlow.first().covertBrightness, 0.001f)
    }

    @Test
    fun recoversGracefullyFromCorruptedProtobufBytesWithoutCrashing() = runBlocking {
        val corruptedFile = File(tempFolder.root, "corrupted_prefs.preferences_pb")
        corruptedFile.writeBytes(ByteArray(256) { idx -> ((idx * 37) xor 0xA5).toByte() })

        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { corruptedFile }
        )
        val repo = PreferencesRepository(dataStore)

        val recovered = repo.preferencesFlow.first()
        assertEquals(ThemeMode.TACTICAL_DARK, recovered.themeMode)
        assertEquals(85.0f, recovered.magneticAlertThresholdUt, 0.01f)
        assertEquals(PreferencesRepository.DEFAULT_ROOM_NAME, recovered.defaultRoomName)

        // Subsequent writes persist cleanly after recovery
        assertTrue(repo.setDefaultRoomName("VIP Suite 901"))
        repo.setMagneticThreshold(115.0f)
        val updated = repo.preferencesFlow.first()
        assertEquals("VIP Suite 901", updated.defaultRoomName)
        assertEquals(115.0f, updated.magneticAlertThresholdUt, 0.01f)
    }

    @Test
    fun rejectsBlankDefaultRoomNamesAndMigratesLegacyCadenceUnderTurkishLocale() = runBlocking {
        val file = File(tempFolder.root, "locale_prefs.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { file }
        )
        val repo = PreferencesRepository(dataStore)

        assertTrue(repo.setDefaultRoomName("  Conference Room B  "))
        assertEquals("Conference Room B", repo.preferencesFlow.first().defaultRoomName)

        // Blank and whitespace-only names are rejected and retain existing room name
        assertFalse(repo.setDefaultRoomName(""))
        assertFalse(repo.setDefaultRoomName("    \t  "))
        assertEquals("Conference Room B", repo.preferencesFlow.first().defaultRoomName)

        // Legacy cadence enum value persisted by older installs resolves cleanly under tr-TR
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            dataStore.edit {
                it[stringPreferencesKey("ai_cadence_mode_v2")] = "turbo_realtime"
                it[stringPreferencesKey("theme_mode")] = "covert_stealth"
            }
            assertEquals(AiScanCadenceMode.RAPID_SWEEP, repo.aiDetectorSettingsFlow.first().cadenceMode)
            assertEquals(ThemeMode.COVERT_STEALTH, repo.preferencesFlow.first().themeMode)
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun debouncedPreferenceWriterCoalescesRapidSliderChanges() = runTest {
        var writes = 0
        var lastValue = 0f
        val writer = DebouncedPreferenceWriter(scope = this, debounceMs = 200L)

        listOf(60f, 75f, 90f, 115f).forEach { value ->
            writer.submit("mag") {
                writes++
                lastValue = value
            }
            advanceTimeBy(50L)
        }
        assertEquals(0, writes)

        advanceTimeBy(250L)
        runCurrent()
        assertEquals(1, writes)
        assertEquals(115f, lastValue, 0.01f)
    }
}
