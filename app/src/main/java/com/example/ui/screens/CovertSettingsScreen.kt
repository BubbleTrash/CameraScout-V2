package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiScanCadenceMode
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.UserPreferences
import com.example.ui.theme.DetectionColorCoding
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CovertSettingsScreen(
    preferences: UserPreferences,
    aiDetectorSettings: AiDetectorSettings = AiDetectorSettings(),
    userEmail: String,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onMagneticThresholdChanged: (Float) -> Unit,
    onAudioGeigerChanged: (Boolean) -> Unit,
    onHapticChanged: (Boolean) -> Unit,
    onDefaultRoomChanged: (String) -> Unit,
    onUpdateAiSettings: ((AiDetectorSettings) -> AiDetectorSettings) -> Unit = {},
    onResetAiSettings: () -> Unit = {},
    onSignOut: () -> Unit
) {
    var roomText by remember(preferences.defaultRoomName) {
        mutableStateOf(preferences.defaultRoomName)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "NIGHTTIME INSPECTION & CALIBRATION",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Covert Stealth & Sensor Settings",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        // 1. Covert Nighttime Mode & Theme Selector Card
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(18.dp)
                )
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "DISPLAY SPECTRUM & COVERT NIGHT MODE",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Switch to 'Covert Night Ops' during nighttime room sweeps to eliminate bright screen backscatter and preserve dark adaptation while hunting for 850nm/940nm infrared LEDs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        val selected = preferences.themeMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectThemeMode(mode) },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (mode) {
                                        ThemeMode.TACTICAL_DARK -> Icons.Default.DarkMode
                                        ThemeMode.COVERT_STEALTH -> Icons.Default.NightlightRound
                                        ThemeMode.DAYLIGHT_AUDIT -> Icons.Default.WbSunny
                                    },
                                    contentDescription = mode.label
                                )
                            },
                            label = {
                                Text(
                                    text = when (mode) {
                                        ThemeMode.TACTICAL_DARK -> "Tactical Dark (Cyan / Emerald HUD)"
                                        ThemeMode.COVERT_STEALTH -> "Covert Night Ops (Stealth Pitch-Black & Crimson)"
                                        ThemeMode.DAYLIGHT_AUDIT -> "Daylight Audit (High-Contrast Light)"
                                    },
                                    style = MaterialTheme.typography.labelLarge
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("theme_mode_${mode.name.lowercase()}")
                        )
                    }
                }
            }
        }

        // 2. Acoustic Geiger & Haptic Stealth Controls
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "ACOUSTIC & TACTILE FEEDBACK",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Geiger Acoustic Chirp",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Audible pulse when IR hotspots or magnetic spikes exceed threshold (disable for silent covert sweeps)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preferences.audioGeigerEnabled,
                        onCheckedChange = onAudioGeigerChanged,
                        modifier = Modifier.testTag("switch_audio_geiger")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Tactile Haptic Pulse",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Silent vibration feedback proportional to magnetic/lens intensity",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = preferences.hapticFeedbackEnabled,
                        onCheckedChange = onHapticChanged,
                        modifier = Modifier.testTag("switch_haptic_feedback")
                    )
                }
            }
        }

        // 3. Sensor Alert Threshold & Default Inspection Room
        val thresholdVal = preferences.magneticAlertThresholdUt
        val (threshTierColor, threshTierDesc) = when {
            thresholdVal <= 75f ->
                com.example.ui.theme.DetectionColorCoding.ThresholdHighOrange to "HAIR-TRIGGER (Detects weak micro-electronics & PCB coils)"
            thresholdVal <= 115f ->
                com.example.ui.theme.DetectionColorCoding.ThresholdCautionAmber to "BALANCED TACTICAL (Standard hidden camera & bug threshold)"
            else ->
                com.example.ui.theme.DetectionColorCoding.ThresholdCriticalCrimson to "HIGH-FLUX ONLY (Filters ambient metal, isolates AC/DC power supplies)"
        }

        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Magnetic Alert Threshold",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "${thresholdVal.toInt()} µT",
                        style = MaterialTheme.typography.labelLarge,
                        color = threshTierColor,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = threshTierDesc,
                    style = MaterialTheme.typography.labelSmall,
                    color = threshTierColor,
                    fontWeight = FontWeight.SemiBold
                )
                Slider(
                    value = preferences.magneticAlertThresholdUt,
                    onValueChange = onMagneticThresholdChanged,
                    valueRange = 55f..220f,
                    modifier = Modifier.testTag("magnetic_threshold_slider")
                )

                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = roomText,
                    onValueChange = {
                        roomText = it
                        onDefaultRoomChanged(it)
                    },
                    label = { Text("Default Room / Zone Label") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("default_room_input")
                )
            }
        }

        // 4. Persisted AI Camera Identifier Defaults Card
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = DetectionColorCoding.ModalityAiVisionViolet.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(18.dp)
                )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "AI CAMERA IDENTIFIER DEFAULTS (AUTO-SAVED)",
                    style = MaterialTheme.typography.labelLarge,
                    color = DetectionColorCoding.ModalityAiVisionViolet
                )
                Text(
                    text = "Synced across the main Scanner, Full-Screen AI HUD, and app restarts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Detection Window Display Time",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (aiDetectorSettings.keepWindowsUntilCleared) "Sticky (∞)"
                        else "${aiDetectorSettings.detectionWindowDurationSec.roundToInt()} sec",
                        style = MaterialTheme.typography.labelLarge,
                        color = DetectionColorCoding.ModalityLensGlintCyan,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = aiDetectorSettings.detectionWindowDurationSec.coerceIn(2f, 30f),
                    onValueChange = { sec ->
                        onUpdateAiSettings {
                            it.copy(
                                detectionWindowDurationSec = sec.roundToInt().toFloat(),
                                keepWindowsUntilCleared = false
                            )
                        }
                    },
                    valueRange = 2f..30f,
                    enabled = !aiDetectorSettings.keepWindowsUntilCleared,
                    modifier = Modifier.testTag("settings_ai_window_duration_slider")
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(3f to "3s", 6f to "6s", 10f to "10s", 20f to "20s").forEach { (sec, label) ->
                        FilterChip(
                            selected = !aiDetectorSettings.keepWindowsUntilCleared &&
                                abs(aiDetectorSettings.detectionWindowDurationSec - sec) < 0.6f,
                            onClick = {
                                onUpdateAiSettings {
                                    it.copy(detectionWindowDurationSec = sec, keepWindowsUntilCleared = false)
                                }
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    FilterChip(
                        selected = aiDetectorSettings.keepWindowsUntilCleared,
                        onClick = {
                            onUpdateAiSettings { it.copy(keepWindowsUntilCleared = !it.keepWindowsUntilCleared) }
                        },
                        label = { Text("Sticky ∞", style = MaterialTheme.typography.labelSmall) }
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

                Text(
                    text = "Detection Target Filter",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AiDetectionTargetFilter.entries.forEach { target ->
                        FilterChip(
                            selected = aiDetectorSettings.targetFilter == target,
                            onClick = { onUpdateAiSettings { it.copy(targetFilter = target) } },
                            label = { Text(target.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Text(
                    text = "Real-Time AI Scan Cadence",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AiScanCadenceMode.entries.forEach { cadence ->
                        FilterChip(
                            selected = aiDetectorSettings.cadenceMode == cadence,
                            onClick = {
                                onUpdateAiSettings {
                                    it.copy(
                                        cadenceMode = cadence,
                                        isContinuousLiveEnabled = cadence != AiScanCadenceMode.MANUAL_ONLY
                                    )
                                }
                            },
                            label = { Text(cadence.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Visual Signature Database Matching",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = aiDetectorSettings.enableSignatureDbMatching,
                        onCheckedChange = { enabled ->
                            onUpdateAiSettings { it.copy(enableSignatureDbMatching = enabled) }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Haptic/Audio Alert on Covert Lock",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = aiDetectorSettings.alertOnCovertDeviceLock,
                        onCheckedChange = { enabled ->
                            onUpdateAiSettings { it.copy(alertOnCovertDeviceLock = enabled) }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Show Remaining Countdown Timer",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = aiDetectorSettings.showWindowCountdownTimer,
                        onCheckedChange = { enabled ->
                            onUpdateAiSettings { it.copy(showWindowCountdownTimer = enabled) }
                        }
                    )
                }

                OutlinedButton(
                    onClick = onResetAiSettings,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_reset_ai_defaults_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = "Reset AI Defaults",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Reset AI Identifier Defaults")
                }
            }
        }

        // 5. Account & Cloud Session Card
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "AUTHENTICATED AUDITOR ACCOUNT",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = userEmail.ifBlank { "Signed in with Google" },
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onSignOut,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sign_out_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = "Sign Out"
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Sign Out of Cloud Dossier")
                }
            }
        }
    }
}
