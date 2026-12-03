package com.example.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.data.model.ScannerFilterMode
import com.example.ui.UiTestTags

private data class GuideStep(
    val title: String,
    val subtitle: String,
    val details: String
)

private val FIELD_GUIDE_STEPS = listOf(
    GuideStep(
        title = "1. Optical Near-IR & Strobe Glint",
        subtitle = "Spot 850/940nm LEDs and retro-reflective pinhole lenses",
        details = "Dim the room lights and sweep vents, smoke detectors, clocks, and USB chargers. Toggle Infrared mode for night-vision LEDs or Strobe Glint to isolate circular glass lenses."
    ),
    GuideStep(
        title = "2. Magnetic, Wireless & Ultrasonic Radar",
        subtitle = "Cross-check suspicious fixtures with 3 physical sensors",
        details = "Zero the 3-axis magnetometer before approaching electronics, run a bounded 8-second Wi-Fi/BLE tracker sweep, or use silent Passive Ultrasonic to detect hidden acoustic emissions."
    ),
    GuideStep(
        title = "3. Offline-First Evidence & Covert Mode",
        subtitle = "Zero sign-in required • AES-256 audit PDFs on device",
        details = "All findings save locally with optional cloud sync. Tap the moon icon anytime for OLED Covert Stealth — dimming the display and silencing audio, torch, and active sonar emissions."
    )
)

/**
 * Non-flashing, 3-step interactive TSCM Field Guide sequenced BEFORE the system camera permission
 * prompt.
 *
 * - Renders a touch-blocking scrim (`onboarding_scrim`) behind the sheet so background controls
 *   cannot receive stray taps.
 * - Step 1's "Try-It" preset (`onboarding_preset_btn`) applies the IR/Omni preset WITHOUT
 *   prematurely dismissing Steps 2 & 3.
 */
@Composable
fun FieldGuideSheet(
    onApplyPreset: (ScannerFilterMode) -> Unit,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var stepIndex by rememberSaveable { mutableIntStateOf(0) }
    var presetApplied by rememberSaveable { mutableStateOf(false) }
    val step = FIELD_GUIDE_STEPS[stepIndex.coerceIn(0, FIELD_GUIDE_STEPS.lastIndex)]

    Box(modifier = modifier.fillMaxSize()) {
        // Touch-blocking scrim behind the dialog card
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.72f))
                .pointerInput(Unit) {
                    detectTapGestures { /* Intentionally consume taps so underlying scanner controls are blocked */ }
                }
                .semantics { contentDescription = "Field guide backdrop" }
                .testTag("onboarding_scrim")
        )

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
                .testTag(UiTestTags.ONBOARDING_SHEET)
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Step ${stepIndex + 1} of ${FIELD_GUIDE_STEPS.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag(UiTestTags.ONBOARDING_STEP_INDICATOR)
                    )
                    TextButton(
                        onClick = onComplete,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.ONBOARDING_SKIP_BTN)
                    ) {
                        Text("Skip", style = MaterialTheme.typography.labelLarge)
                    }
                }

                Text(
                    text = step.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = step.subtitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = step.details,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (stepIndex == 0) {
                    OutlinedButton(
                        onClick = {
                            onApplyPreset(ScannerFilterMode.IR_THERMAL)
                            presetApplied = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .testTag(UiTestTags.ONBOARDING_PRESET_BTN)
                    ) {
                        Text(
                            text = if (presetApplied) "IR Preset Armed — Continue Tour" else "Try Infrared Preset Now",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (stepIndex > 0) {
                        OutlinedButton(
                            onClick = { stepIndex = (stepIndex - 1).coerceAtLeast(0) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.ONBOARDING_PREV_BTN)
                        ) {
                            Text("Back", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    if (stepIndex < FIELD_GUIDE_STEPS.lastIndex) {
                        Button(
                            onClick = { stepIndex = (stepIndex + 1).coerceAtMost(FIELD_GUIDE_STEPS.lastIndex) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.ONBOARDING_NEXT_BTN)
                        ) {
                            Text("Next", style = MaterialTheme.typography.labelLarge)
                        }
                    } else {
                        Button(
                            onClick = onComplete,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics { role = Role.Button }
                                .testTag(UiTestTags.ONBOARDING_DONE_BTN)
                        ) {
                            Text("Start Inspecting", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
    }
}
