package com.example.data.preferences

import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiLabelDensity
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiScanCadenceMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PreferencesRepositoryTest {

    @Test
    fun roundTripsAllAiDetectorSettingsThroughDataStore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = PreferencesRepository(context)

        val custom = AiDetectorSettings(
            isContinuousLiveEnabled = false,
            minConfidencePercent = 72,
            targetFilter = AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY,
            cadenceMode = AiScanCadenceMode.MANUAL_ONLY,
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
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = PreferencesRepository(context)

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
    fun roundTripsAndClampsProximitySensitivityThroughDataStore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = PreferencesRepository(context)

        repo.setProximitySensitivity(0.82f)
        assertEquals(0.82f, repo.preferencesFlow.first().proximitySensitivity, 0.001f)

        repo.setProximitySensitivity(0.01f)
        assertEquals(0.15f, repo.preferencesFlow.first().proximitySensitivity, 0.001f)

        repo.setProximitySensitivity(2.5f)
        assertEquals(1.0f, repo.preferencesFlow.first().proximitySensitivity, 0.001f)
    }
}
