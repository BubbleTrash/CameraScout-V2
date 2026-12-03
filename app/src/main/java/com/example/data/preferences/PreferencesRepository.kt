package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AiBoundingBoxStyle
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiLabelDensity
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiScanCadenceMode
import com.example.util.uppercaseUs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = PreferencesRepository.DATASTORE_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

enum class ThemeMode(val label: String) {
    TACTICAL_DARK("Tactical Dark"),
    COVERT_STEALTH("Covert Night Ops"),
    DAYLIGHT_AUDIT("Daylight Audit")
}

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.TACTICAL_DARK,
    val irSensitivity: Float = 0.30f,
    val glintThreshold: Float = 0.30f,
    val magneticAlertThresholdUt: Float = 85.0f,
    val proximitySensitivity: Float = 0.60f,
    val audioGeigerEnabled: Boolean = true,
    val hapticFeedbackEnabled: Boolean = true,
    val defaultRoomName: String = PreferencesRepository.DEFAULT_ROOM_NAME,
    val hasCompletedOnboarding: Boolean = false,
    val covertBrightness: Float = PreferencesRepository.DEFAULT_COVERT_BRIGHTNESS
)

class PreferencesRepository(
    private val dataStore: DataStore<Preferences>
) {
    constructor(context: Context) : this(context.applicationContext.dataStore)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val IR_SENSITIVITY = floatPreferencesKey("ir_sensitivity_v2")
        val GLINT_THRESHOLD = floatPreferencesKey("glint_sensitivity_v2")
        val MAG_THRESHOLD = floatPreferencesKey("mag_threshold")
        val PROXIMITY_SENSITIVITY = floatPreferencesKey("proximity_sensitivity")
        val AUDIO_GEIGER = booleanPreferencesKey("audio_geiger")
        val HAPTIC_FEEDBACK = booleanPreferencesKey("haptic_feedback")
        val DEFAULT_ROOM = stringPreferencesKey("default_room")
        val HAS_COMPLETED_ONBOARDING = booleanPreferencesKey("has_completed_onboarding")
        val COVERT_BRIGHTNESS = floatPreferencesKey("covert_brightness")

        // Persisted AI Camera Identifier Settings (v2 keys migrate upgraded installs to high-precision defaults)
        val AI_CONTINUOUS_LIVE = booleanPreferencesKey("ai_continuous_live")
        val AI_MIN_CONFIDENCE = intPreferencesKey("ai_min_confidence_v2")
        val AI_TARGET_FILTER = stringPreferencesKey("ai_target_filter_v2")
        val AI_CADENCE_MODE = stringPreferencesKey("ai_cadence_mode_v2")
        val AI_MAX_LABELS = intPreferencesKey("ai_max_labels")
        val AI_WINDOW_DURATION_SEC = floatPreferencesKey("ai_window_duration_sec")
        val AI_KEEP_UNTIL_CLEARED = booleanPreferencesKey("ai_keep_until_cleared")
        val AI_MODEL_MODE = stringPreferencesKey("ai_model_mode_v2")
        val AI_BOX_STYLE = stringPreferencesKey("ai_box_style")
        val AI_BOX_OPACITY = floatPreferencesKey("ai_box_opacity")
        val AI_LABEL_DENSITY = stringPreferencesKey("ai_label_density")
        val AI_DB_MATCHING = booleanPreferencesKey("ai_db_matching")
        val AI_SHOW_DB_MATCH = booleanPreferencesKey("ai_show_db_match")
        val AI_SHOW_IR_GLINT = booleanPreferencesKey("ai_show_ir_glint")
        val AI_SHOW_COUNTDOWN = booleanPreferencesKey("ai_show_countdown")
        val AI_COVERT_ALERT = booleanPreferencesKey("ai_covert_alert")
        val AI_SHOW_BOXES = booleanPreferencesKey("ai_show_boxes")
        val AI_SHOW_CONFIDENCE = booleanPreferencesKey("ai_show_confidence")
        val AI_SHOW_THREAT_BADGES = booleanPreferencesKey("ai_show_threat_badges")
        val AI_SHOW_ADVICE = booleanPreferencesKey("ai_show_advice")
        val AI_MOTION_TRACKING = booleanPreferencesKey("ai_motion_tracking")
        val AI_AUTO_LOG_CRITICAL = booleanPreferencesKey("ai_auto_log_critical")
    }

    private val safeDataFlow: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) {
            emit(emptyPreferences())
        } else {
            throw error
        }
    }

    val preferencesFlow: Flow<UserPreferences> = safeDataFlow.map { prefs ->
        val themeMode = parseEnumOrDefault(prefs[Keys.THEME_MODE], ThemeMode.TACTICAL_DARK)
        val rawRoom = prefs[Keys.DEFAULT_ROOM]
        val validRoom = sanitizeRoomNameOrNull(rawRoom) ?: DEFAULT_ROOM_NAME
        UserPreferences(
            themeMode = themeMode,
            irSensitivity = (prefs[Keys.IR_SENSITIVITY] ?: 0.30f).coerceFiniteIn(0f, 1f, 0.30f),
            glintThreshold = (prefs[Keys.GLINT_THRESHOLD] ?: 0.30f).coerceFiniteIn(0f, 1f, 0.30f),
            magneticAlertThresholdUt = (prefs[Keys.MAG_THRESHOLD] ?: 85.0f).coerceFiniteIn(50f, 300f, 85.0f),
            proximitySensitivity = (prefs[Keys.PROXIMITY_SENSITIVITY] ?: 0.60f).coerceFiniteIn(0.15f, 1.0f, 0.60f),
            audioGeigerEnabled = prefs[Keys.AUDIO_GEIGER] ?: true,
            hapticFeedbackEnabled = prefs[Keys.HAPTIC_FEEDBACK] ?: true,
            defaultRoomName = validRoom,
            hasCompletedOnboarding = prefs[Keys.HAS_COMPLETED_ONBOARDING] ?: false,
            covertBrightness = (prefs[Keys.COVERT_BRIGHTNESS] ?: DEFAULT_COVERT_BRIGHTNESS)
                .coerceFiniteIn(MIN_COVERT_BRIGHTNESS, MAX_COVERT_BRIGHTNESS, DEFAULT_COVERT_BRIGHTNESS)
        )
    }

    val aiDetectorSettingsFlow: Flow<AiDetectorSettings> = safeDataFlow.map { prefs ->
        val defaults = AiDetectorSettings()
        AiDetectorSettings(
            isContinuousLiveEnabled = prefs[Keys.AI_CONTINUOUS_LIVE] ?: defaults.isContinuousLiveEnabled,
            minConfidencePercent = (prefs[Keys.AI_MIN_CONFIDENCE] ?: defaults.minConfidencePercent).coerceIn(30, 90),
            targetFilter = parseEnumOrDefault(prefs[Keys.AI_TARGET_FILTER], defaults.targetFilter),
            cadenceMode = AiScanCadenceMode.fromCodeOrDefault(prefs[Keys.AI_CADENCE_MODE], defaults.cadenceMode),
            maxLabelsOnScreen = (prefs[Keys.AI_MAX_LABELS] ?: defaults.maxLabelsOnScreen).coerceIn(3, 10),
            detectionWindowDurationSec = (prefs[Keys.AI_WINDOW_DURATION_SEC] ?: defaults.detectionWindowDurationSec)
                .coerceFiniteIn(2f, 30f, defaults.detectionWindowDurationSec),
            keepWindowsUntilCleared = prefs[Keys.AI_KEEP_UNTIL_CLEARED] ?: defaults.keepWindowsUntilCleared,
            aiModelMode = parseEnumOrDefault(prefs[Keys.AI_MODEL_MODE], defaults.aiModelMode),
            boxStyle = parseEnumOrDefault(prefs[Keys.AI_BOX_STYLE], defaults.boxStyle),
            boxFillOpacity = (prefs[Keys.AI_BOX_OPACITY] ?: defaults.boxFillOpacity)
                .coerceFiniteIn(0f, 0.35f, defaults.boxFillOpacity),
            labelDensity = parseEnumOrDefault(prefs[Keys.AI_LABEL_DENSITY], defaults.labelDensity),
            enableSignatureDbMatching = prefs[Keys.AI_DB_MATCHING] ?: defaults.enableSignatureDbMatching,
            showDatabaseMatchOnLabel = prefs[Keys.AI_SHOW_DB_MATCH] ?: defaults.showDatabaseMatchOnLabel,
            showIrAndGlintMarkers = prefs[Keys.AI_SHOW_IR_GLINT] ?: defaults.showIrAndGlintMarkers,
            showWindowCountdownTimer = prefs[Keys.AI_SHOW_COUNTDOWN] ?: defaults.showWindowCountdownTimer,
            alertOnCovertDeviceLock = prefs[Keys.AI_COVERT_ALERT] ?: defaults.alertOnCovertDeviceLock,
            showBoundingBoxes = prefs[Keys.AI_SHOW_BOXES] ?: defaults.showBoundingBoxes,
            showConfidencePercentage = prefs[Keys.AI_SHOW_CONFIDENCE] ?: defaults.showConfidencePercentage,
            showThreatBadges = prefs[Keys.AI_SHOW_THREAT_BADGES] ?: defaults.showThreatBadges,
            showInspectionAdviceOnScreen = prefs[Keys.AI_SHOW_ADVICE] ?: defaults.showInspectionAdviceOnScreen,
            enableOnDeviceMotionTracking = prefs[Keys.AI_MOTION_TRACKING] ?: defaults.enableOnDeviceMotionTracking,
            autoLogCriticalThreats = prefs[Keys.AI_AUTO_LOG_CRITICAL] ?: defaults.autoLogCriticalThreats
        )
    }

    suspend fun saveAiDetectorSettings(settings: AiDetectorSettings) {
        dataStore.edit { prefs ->
            prefs[Keys.AI_CONTINUOUS_LIVE] = settings.isContinuousLiveEnabled
            prefs[Keys.AI_MIN_CONFIDENCE] = settings.minConfidencePercent.coerceIn(30, 90)
            prefs[Keys.AI_TARGET_FILTER] = settings.targetFilter.name
            prefs[Keys.AI_CADENCE_MODE] = settings.cadenceMode.name
            prefs[Keys.AI_MAX_LABELS] = settings.maxLabelsOnScreen.coerceIn(3, 10)
            prefs[Keys.AI_WINDOW_DURATION_SEC] = settings.detectionWindowDurationSec.coerceFiniteIn(2f, 30f, 8.0f)
            prefs[Keys.AI_KEEP_UNTIL_CLEARED] = settings.keepWindowsUntilCleared
            prefs[Keys.AI_MODEL_MODE] = settings.aiModelMode.name
            prefs[Keys.AI_BOX_STYLE] = settings.boxStyle.name
            prefs[Keys.AI_BOX_OPACITY] = settings.boxFillOpacity.coerceFiniteIn(0f, 0.35f, 0.12f)
            prefs[Keys.AI_LABEL_DENSITY] = settings.labelDensity.name
            prefs[Keys.AI_DB_MATCHING] = settings.enableSignatureDbMatching
            prefs[Keys.AI_SHOW_DB_MATCH] = settings.showDatabaseMatchOnLabel
            prefs[Keys.AI_SHOW_IR_GLINT] = settings.showIrAndGlintMarkers
            prefs[Keys.AI_SHOW_COUNTDOWN] = settings.showWindowCountdownTimer
            prefs[Keys.AI_COVERT_ALERT] = settings.alertOnCovertDeviceLock
            prefs[Keys.AI_SHOW_BOXES] = settings.showBoundingBoxes
            prefs[Keys.AI_SHOW_CONFIDENCE] = settings.showConfidencePercentage
            prefs[Keys.AI_SHOW_THREAT_BADGES] = settings.showThreatBadges
            prefs[Keys.AI_SHOW_ADVICE] = settings.showInspectionAdviceOnScreen
            prefs[Keys.AI_MOTION_TRACKING] = settings.enableOnDeviceMotionTracking
            prefs[Keys.AI_AUTO_LOG_CRITICAL] = settings.autoLogCriticalThreats
        }
    }

    suspend fun resetAiDetectorSettings() {
        saveAiDetectorSettings(AiDetectorSettings())
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setIrSensitivity(value: Float) {
        dataStore.edit { it[Keys.IR_SENSITIVITY] = value.coerceFiniteIn(0.0f, 1.0f, 0.30f) }
    }

    suspend fun setGlintThreshold(value: Float) {
        dataStore.edit { it[Keys.GLINT_THRESHOLD] = value.coerceFiniteIn(0.0f, 1.0f, 0.30f) }
    }

    suspend fun setMagneticThreshold(value: Float) {
        dataStore.edit { it[Keys.MAG_THRESHOLD] = value.coerceFiniteIn(50f, 300f, 85.0f) }
    }

    suspend fun setProximitySensitivity(value: Float) {
        dataStore.edit {
            it[Keys.PROXIMITY_SENSITIVITY] = value.coerceFiniteIn(0.15f, 1.0f, 0.60f)
        }
    }

    suspend fun setCovertBrightness(value: Float) {
        dataStore.edit {
            it[Keys.COVERT_BRIGHTNESS] = value.coerceFiniteIn(
                MIN_COVERT_BRIGHTNESS,
                MAX_COVERT_BRIGHTNESS,
                DEFAULT_COVERT_BRIGHTNESS
            )
        }
    }

    suspend fun setAudioGeigerEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.AUDIO_GEIGER] = enabled }
    }

    suspend fun setHapticFeedbackEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.HAPTIC_FEEDBACK] = enabled }
    }

    /**
     * Validates and persists [room]. Blank or whitespace-only room names are rejected (retaining
     * the existing persisted value) and return `false`. Valid names are trimmed and bounded to 80 chars.
     */
    suspend fun setDefaultRoomName(room: String): Boolean {
        val sanitized = sanitizeRoomNameOrNull(room) ?: return false
        dataStore.edit { it[Keys.DEFAULT_ROOM] = sanitized }
        return true
    }

    suspend fun setHasCompletedOnboarding(completed: Boolean) {
        dataStore.edit { it[Keys.HAS_COMPLETED_ONBOARDING] = completed }
    }

    private fun Float.coerceFiniteIn(min: Float, max: Float, fallback: Float): Float {
        return if (isNaN() || isInfinite()) fallback else coerceIn(min, max)
    }

    private inline fun <reified T : Enum<T>> parseEnumOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return try {
            enumValueOf<T>(raw.trim().uppercaseUs())
        } catch (_: Exception) {
            fallback
        }
    }

    companion object {
        const val DATASTORE_NAME: String = "camera_scout_prefs"
        const val DEFAULT_ROOM_NAME: String = "Master Suite"
        const val DEFAULT_COVERT_BRIGHTNESS: Float = 0.08f
        const val MIN_COVERT_BRIGHTNESS: Float = 0.02f
        const val MAX_COVERT_BRIGHTNESS: Float = 0.15f

        fun sanitizeRoomNameOrNull(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            return if (trimmed.isEmpty()) null else trimmed.take(80)
        }
    }
}

/**
 * Coalesces rapid slider/text preference edits so continuous drag gestures write once after settling.
 */
class DebouncedPreferenceWriter(
    private val scope: CoroutineScope,
    private val debounceMs: Long = 200L,
    private val context: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext
) {
    private val lock = Any()
    private val jobs = mutableMapOf<String, Job>()

    fun submit(key: String, block: suspend () -> Unit) {
        synchronized(lock) {
            jobs[key]?.cancel()
            jobs[key] = scope.launch(context) {
                if (debounceMs > 0L) delay(debounceMs)
                block()
            }
        }
    }

    fun cancelAll() {
        synchronized(lock) {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
        }
    }
}
