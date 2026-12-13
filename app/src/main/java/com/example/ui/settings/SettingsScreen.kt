package com.example.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.auth.SessionState
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.ui.UiTestTags
import com.example.ui.components.CameraScoutConfirmDialog
import com.example.ui.theme.LocalCameraScoutColors
import kotlin.math.roundToInt

/**
 * Operational Settings, Covert Stealth dimming/Blackout Veil, Thresholds, Optional Cloud
 * Account, and Direct Gemini Vision AI (BYOK) management screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val semantic = LocalCameraScoutColors.current
    val prefs = state.preferences

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Operational Visual Theme Mode
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Operational Display Theme", style = MaterialTheme.typography.titleMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.themeMode == mode,
                            onClick = { viewModel.selectThemeMode(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelLarge) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(UiTestTags.settingsTheme(mode.name))
                        )
                    }
                }

                Text(
                    text = "Covert Brightness Dim Level: ${(prefs.covertBrightness * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = prefs.covertBrightness,
                    onValueChange = viewModel::setCovertBrightness,
                    valueRange = PreferencesRepository.MIN_COVERT_BRIGHTNESS..PreferencesRepository.MAX_COVERT_BRIGHTNESS,
                    modifier = Modifier.testTag(UiTestTags.SETTINGS_COVERT_DIM_SLIDER)
                )

                Button(
                    onClick = viewModel::engageCovertBlackoutVeil,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .testTag(UiTestTags.SETTINGS_COVERT_VEIL_BTN)
                ) {
                    Text("Engage Covert Blackout Veil", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // 2. Alert Feedback & Thresholds
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Alert Feedback & Thresholds", style = MaterialTheme.typography.titleMedium)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Audio Geiger Clicks", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Automatically muted while Covert Stealth is active.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = prefs.audioGeigerEnabled,
                        onCheckedChange = viewModel::setAudioGeigerEnabled,
                        modifier = Modifier.testTag(UiTestTags.SETTINGS_AUDIO_SWITCH)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tactile Haptic Vibration", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Silent pulse alerts remain available in Covert Mode.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = prefs.hapticFeedbackEnabled,
                        onCheckedChange = viewModel::setHapticFeedbackEnabled,
                        modifier = Modifier.testTag(UiTestTags.SETTINGS_HAPTIC_SWITCH)
                    )
                }

                Text(
                    text = "Magnetic Alert Threshold: ${prefs.magneticAlertThresholdUt.roundToInt()} µT",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = prefs.magneticAlertThresholdUt,
                    onValueChange = viewModel::setMagneticThreshold,
                    valueRange = 50f..300f,
                    modifier = Modifier.testTag(UiTestTags.SETTINGS_MAG_SLIDER)
                )

                OutlinedTextField(
                    value = state.roomNameDraft,
                    onValueChange = viewModel::onRoomNameDraftChanged,
                    label = { Text("Default Inspection Room") },
                    isError = state.roomNameError != null,
                    supportingText = state.roomNameError?.let { err ->
                        { Text(err, color = MaterialTheme.colorScheme.error) }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(UiTestTags.SETTINGS_ROOM_INPUT)
                )
            }
        }

        // 3. Optional Cloud Sync & Account Card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                .testTag(UiTestTags.SETTINGS_ACCOUNT_CARD)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Optional Cloud Sync Account", style = MaterialTheme.typography.titleMedium)

                when (val session = state.sessionState) {
                    SessionState.LocalGuest -> {
                        Text(
                            text = if (state.isCloudAvailable) {
                                "Offline-First Local Guest Mode • Sign in with Google to sync scan logs and custom signatures across devices."
                            } else {
                                "Offline-Only Local Guest Mode • Cloud sync unavailable on this build; all local scanners and AES-256 PDF export work fully offline."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(UiTestTags.SETTINGS_CLOUD_STATUS_TEXT)
                        )
                        Button(
                            onClick = { viewModel.signInWithGoogle(context) },
                            enabled = !state.isAuthBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.SETTINGS_SIGN_IN_BTN)
                        ) {
                            Text(
                                text = if (state.isAuthBusy) "Connecting..." else "Sign In with Google (Optional)",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    is SessionState.Authenticated -> {
                        Text(
                            text = "Signed in as ${session.email ?: session.displayName ?: session.uid} • Owner-scoped cloud sync active.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag(UiTestTags.SETTINGS_CLOUD_STATUS_TEXT)
                        )
                        OutlinedButton(
                            onClick = viewModel::requestSignOut,
                            enabled = !state.isAuthBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.SETTINGS_SIGN_OUT_BTN)
                        ) {
                            Text("Sign Out to Local Guest", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // 4. Direct Gemini Vision AI (BYOK) Card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                .testTag(UiTestTags.SETTINGS_GEMINI_KEY_CARD)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Direct Gemini Vision AI (BYOK)", style = MaterialTheme.typography.titleMedium)

                Text(
                    text = "Active Vision Engine: ${state.activeVisionBackendLabel} • Key: ${state.maskedGeminiKey}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = state.geminiKeyDraft,
                    onValueChange = viewModel::onGeminiKeyDraftChanged,
                    label = { Text("Gemini API Key (AIza...)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    isError = state.geminiKeyIsError,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(UiTestTags.SETTINGS_GEMINI_KEY_INPUT)
                )

                state.geminiKeyFeedback?.let { feedback ->
                    Text(
                        text = feedback,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.geminiKeyIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            semantic.safe
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = viewModel::saveGeminiApiKey,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SETTINGS_GEMINI_KEY_SAVE_BTN)
                    ) {
                        Text(
                            text = "Save Key",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    OutlinedButton(
                        onClick = viewModel::clearGeminiApiKey,
                        enabled = state.hasUserGeminiKey,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.SETTINGS_GEMINI_KEY_CLEAR_BTN)
                    ) {
                        Text(
                            text = "Clear Key",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (state.showSignOutConfirm) {
        CameraScoutConfirmDialog(
            title = "Sign Out of Cloud Sync?",
            message = "Active cloud listeners and hardware sensors will stop immediately and CameraScout will switch to isolated Local Guest mode.",
            confirmLabel = "Sign Out",
            cancelLabel = "Stay Signed In",
            isDestructive = true,
            onConfirm = { viewModel.confirmSignOut(context) },
            onCancel = viewModel::cancelSignOut
        )
    }
}
