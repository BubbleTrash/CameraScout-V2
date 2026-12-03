package com.example.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.auth.AuthSignInCancelledException
import com.example.data.auth.SessionState
import com.example.data.preferences.DebouncedPreferenceWriter
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.UserPreferences
import com.example.di.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val preferences: UserPreferences = UserPreferences(),
    val roomNameDraft: String = PreferencesRepository.DEFAULT_ROOM_NAME,
    val roomNameError: String? = null,
    val sessionState: SessionState = SessionState.LocalGuest,
    val isCloudAvailable: Boolean = false,
    val isAuthBusy: Boolean = false,
    val showSignOutConfirm: Boolean = false
)

class SettingsViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SettingsUiState(isCloudAvailable = container.authSessionRepository.isCloudAvailable)
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val prefWriter = DebouncedPreferenceWriter(
        scope = viewModelScope,
        debounceMs = 150L,
        context = container.dispatchers.io
    )

    init {
        viewModelScope.launch {
            container.preferencesRepository.preferencesFlow.collectLatest { prefs ->
                _uiState.update { state ->
                    val syncDraft = state.roomNameError == null &&
                        (state.roomNameDraft == state.preferences.defaultRoomName || state.roomNameDraft.isBlank())
                    state.copy(
                        preferences = prefs,
                        roomNameDraft = if (syncDraft) prefs.defaultRoomName else state.roomNameDraft
                    )
                }
            }
        }

        viewModelScope.launch {
            container.authSessionRepository.sessionState.collectLatest { session ->
                _uiState.update {
                    it.copy(
                        sessionState = session,
                        isCloudAvailable = container.authSessionRepository.isCloudAvailable
                    )
                }
            }
        }
    }

    fun selectThemeMode(mode: ThemeMode) {
        container.setThemeModeImmediate(mode)
    }

    fun setAudioGeigerEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.preferencesRepository.setAudioGeigerEnabled(enabled)
        }
    }

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.preferencesRepository.setHapticFeedbackEnabled(enabled)
        }
    }

    fun setMagneticThreshold(value: Float) {
        val clamped = value.coerceIn(50f, 300f)
        _uiState.update { it.copy(preferences = it.preferences.copy(magneticAlertThresholdUt = clamped)) }
        container.magnetometerSource.setAlertThresholdUt(clamped)
        prefWriter.submit("mag_threshold") {
            container.preferencesRepository.setMagneticThreshold(clamped)
        }
    }

    fun setCovertBrightness(value: Float) {
        val clamped = value.coerceIn(
            PreferencesRepository.MIN_COVERT_BRIGHTNESS,
            PreferencesRepository.MAX_COVERT_BRIGHTNESS
        )
        _uiState.update { it.copy(preferences = it.preferences.copy(covertBrightness = clamped)) }
        prefWriter.submit("covert_brightness") {
            container.preferencesRepository.setCovertBrightness(clamped)
        }
    }

    fun onRoomNameDraftChanged(draft: String) {
        val trimmed = draft.trim()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(
                    roomNameDraft = draft,
                    roomNameError = "Room name cannot be blank — previous room name retained."
                )
            }
            return
        }
        val bounded = trimmed.take(80)
        _uiState.update {
            it.copy(
                roomNameDraft = draft.take(80),
                roomNameError = null
            )
        }
        prefWriter.submit("room_name") {
            container.preferencesRepository.setDefaultRoomName(bounded)
        }
    }

    fun engageCovertBlackoutVeil() {
        if (_uiState.value.preferences.themeMode != ThemeMode.COVERT_STEALTH) {
            container.setThemeModeImmediate(ThemeMode.COVERT_STEALTH)
        }
        container.setBlackoutVeilActive(true)
    }

    fun signInWithGoogle(activityContext: Context) {
        if (_uiState.value.isAuthBusy) return
        _uiState.update { it.copy(isAuthBusy = true) }
        viewModelScope.launch {
            container.authSessionRepository.signInWithGoogle(activityContext).fold(
                onSuccess = { auth ->
                    _uiState.update { it.copy(isAuthBusy = false) }
                    container.postStatusMessage("Signed in as ${auth.email ?: auth.displayName ?: auth.uid}.")
                },
                onFailure = { err ->
                    _uiState.update { it.copy(isAuthBusy = false) }
                    if (err !is AuthSignInCancelledException) {
                        container.postStatusMessage(err.localizedMessage ?: "Cloud sign-in unavailable.")
                    }
                }
            )
        }
    }

    fun requestSignOut() {
        _uiState.update { it.copy(showSignOutConfirm = true) }
    }

    fun cancelSignOut() {
        _uiState.update { it.copy(showSignOutConfirm = false) }
    }

    fun confirmSignOut(activityContext: Context) {
        _uiState.update { it.copy(showSignOutConfirm = false, isAuthBusy = true) }
        viewModelScope.launch {
            container.onSessionSignedOutCleanup()
            container.authSessionRepository.signOut(activityContext)
            _uiState.update { it.copy(isAuthBusy = false) }
            container.postStatusMessage("Signed out — switched to offline Local Guest mode.")
        }
    }

    override fun onCleared() {
        prefWriter.cancelAll()
        super.onCleared()
    }
}
