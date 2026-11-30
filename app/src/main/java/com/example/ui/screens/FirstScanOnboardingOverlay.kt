package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CameraEnhance
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.ScannerFilterMode
import com.example.data.preferences.ThemeMode

private data class OnboardingGuideStep(
    val stepNumber: String,
    val badge: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val accuracyTips: List<Pair<String, String>>,
    val proCalibrationNote: String,
    val actionButtonLabel: String
)

@Composable
fun FirstScanOnboardingOverlay(
    onDismissAndComplete: () -> Unit,
    onApplyStepPreset: (stepIndex: Int, filterMode: ScannerFilterMode?, themeMode: ThemeMode?, navigateToRadar: Boolean) -> Unit
) {
    val steps = remember {
        listOf(
            OnboardingGuideStep(
                stepNumber = "01 / 04",
                badge = "INFRARED (IR) NIGHT SWEEP",
                title = "Detect Invisible 850nm & 940nm IR Emitters",
                subtitle = "Hidden night-vision cameras project infrared beams that are invisible to the naked eye but register as bright white/purple or emerald hotspots on your camera sensor.",
                icon = Icons.Default.NightlightRound,
                accuracyTips = listOf(
                    "Dim All Room Lights First" to "Close curtains and turn off overhead lights. Ambient daylight or lamps wash out faint 940nm infrared LEDs and cause false reflections.",
                    "Use the Front Camera for Stronger IR" to "Most rear smartphone cameras have an IR-cut filter, whereas front-facing selfie cameras often allow more near-infrared light through.",
                    "Pan Slowly (15–20 cm/sec)" to "Sweep across smoke detectors, air vents, wall clocks, and outlets at a 1–2 meter distance while watching for steady pinpoint dots."
                ),
                proCalibrationNote = "ACCURACY BOOST: Set IR Luminance Sensitivity between 75%–85% in complete darkness, and activate Covert Night Ops mode to prevent your screen glow from illuminating the room.",
                actionButtonLabel = "Activate IR Night Filter"
            ),
            OnboardingGuideStep(
                stepNumber = "02 / 04",
                badge = "OPTICAL LENS GLINT & AI VISION",
                title = "Catch Specular Reflections on Reflective Surfaces",
                subtitle = "Even powered-off or wired pinhole cameras have a curved glass lens element that reflects a sharp point of light back toward its source.",
                icon = Icons.Default.Flare,
                accuracyTips = listOf(
                    "Hold Phone Near Eye Level" to "Keep the camera flash/strobe aligned with the lens axis so retro-reflected light bounces straight back into the viewfinder.",
                    "Sweep Mirrors & Vents at 30°–45° Angles" to "Change your viewing angle slightly when inspecting two-way mirrors, picture frames, or glossy plastics to separate stationary lens glints from broad surface glare.",
                    "Run Real-Time AI Object Scan" to "When you spot a suspicious glint, hold steady and tap 'AI Object Scan' to inspect the fixture housing with Gemini vision."
                ),
                proCalibrationNote = "ACCURACY BOOST: Enable the Lens Glint Strobe button while in 'Lens Glint Finder' mode—pinhole lenses will blink rhythmically in sync with the pulse.",
                actionButtonLabel = "Enable Lens Glint Finder"
            ),
            OnboardingGuideStep(
                stepNumber = "03 / 04",
                badge = "MAGNETIC & RF SIGNAL DETECTION",
                title = "Pinpoint Hidden Bugs & Rogue Transmitters",
                subtitle = "Combine your phone's 3-axis magnetometer with Wi-Fi & Bluetooth spectrum analysis to uncover non-optical audio bugs and streaming spy cameras.",
                icon = Icons.Default.Radar,
                accuracyTips = listOf(
                    "Zero Your Baseline in Open Air" to "Before touching any wall or fixture, hold your phone in the center of the room away from metal and tap 'Zero Baseline' (~40–50 µT).",
                    "Scan Within 2–8 cm of Target Fixtures" to "Magnetic field strength drops rapidly with distance (inverse-square law). Pass the back of your phone right over alarm clocks, power strips, and vents.",
                    "Audit Cloaked SSIDs & RSSI > -48 dBm" to "Run 'Sweep RF' to flag unnamed/hidden Wi-Fi networks, ESP32/IPC camera MAC OUI prefixes, and unusually strong in-room signals."
                ),
                proCalibrationNote = "ACCURACY BOOST: Use the Google Search Grounding lookup inside the Wireless tab to cross-reference unknown MAC OUI vendors or suspicious SSID names in real time.",
                actionButtonLabel = "Open Multi-Sensor Radar"
            ),
            OnboardingGuideStep(
                stepNumber = "04 / 04",
                badge = "CLOUD AUDIT & ENCRYPTED DOSSIER",
                title = "Document Evidence & Verify Local Safety",
                subtitle = "Every optical glint, AI recognition, and RF anomaly can be logged to your zero-trust cloud dossier and exported as an AES-256-GCM sealed PDF report.",
                icon = Icons.Default.Shield,
                accuracyTips = listOf(
                    "Log Findings Immediately with Room Labels" to "Tag each detection with its exact fixture location (e.g., 'Master Suite Smoke Detector') and confidence score.",
                    "Generate AES-256-GCM Encrypted PDFs" to "Export tamper-evident A4 safety audit reports protected with PBKDF2-HMAC-SHA256 key derivation for property managers or legal documentation.",
                    "Locate Verified Safety Support via Google Maps" to "If a critical covert device is confirmed, use the Google Maps Grounded Safety Locator in the Dashboard to find nearby police precincts or safe lodging."
                ),
                proCalibrationNote = "READY FOR FIRST SCAN: You can reopen this tactical field guide anytime from the '?' guide button in the top bar.",
                actionButtonLabel = "Start First Scan Now"
            )
        )
    }

    var currentStepIndex by remember { mutableIntStateOf(0) }
    val step = steps[currentStepIndex]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE6050811))
            .padding(16.dp)
            .testTag("first_scan_onboarding_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .border(
                    width = 1.5.dp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(24.dp)
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                // Header Row: Step Indicator + Skip Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "FIELD GUIDE ${step.stepNumber}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = step.badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }

                    IconButton(
                        onClick = onDismissAndComplete,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("onboarding_skip_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Onboarding Guide",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Interactive Visual Telemetry Diagram for current step
                OnboardingDiagramBanner(stepIndex = currentStepIndex, icon = step.icon)

                Spacer(modifier = Modifier.height(14.dp))

                AnimatedContent(
                    targetState = step,
                    label = "onboarding_step_content"
                ) { activeStep ->
                    Column {
                        Text(
                            text = activeStep.title,
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = activeStep.subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        // Accuracy & Technique Bullets
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            activeStep.accuracyTips.forEachIndexed { idx, (heading, detail) ->
                                Card(
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "${idx + 1}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = heading,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = detail,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Pro Calibration Callout Box
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .padding(12.dp)
                        ) {
                            Text(
                                text = activeStep.proCalibrationNote,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Quick Preset Try-It Button for current step
                OutlinedButton(
                    onClick = {
                        when (currentStepIndex) {
                            0 -> onApplyStepPreset(0, ScannerFilterMode.IR_THERMAL, ThemeMode.COVERT_STEALTH, false)
                            1 -> onApplyStepPreset(1, ScannerFilterMode.LENS_REFLECTION, null, false)
                            2 -> onApplyStepPreset(2, null, null, true)
                            3 -> onDismissAndComplete()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_apply_preset_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = step.actionButtonLabel,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = step.actionButtonLabel,
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Step Progress Dots & Navigation Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (currentStepIndex > 0) {
                        TextButton(
                            onClick = { currentStepIndex-- },
                            modifier = Modifier.testTag("onboarding_prev_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Previous Step",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Back")
                        }
                    } else {
                        TextButton(
                            onClick = onDismissAndComplete,
                            modifier = Modifier.testTag("onboarding_skip_text_button")
                        ) {
                            Text("Skip Guide")
                        }
                    }

                    // Progress indicator pills
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        steps.indices.forEach { idx ->
                            Box(
                                modifier = Modifier
                                    .height(6.dp)
                                    .width(if (idx == currentStepIndex) 24.dp else 8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (idx == currentStepIndex) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outline
                                    )
                            )
                        }
                    }

                    Button(
                        onClick = {
                            if (currentStepIndex < steps.lastIndex) {
                                currentStepIndex++
                            } else {
                                onDismissAndComplete()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("onboarding_next_button")
                    ) {
                        Text(
                            text = if (currentStepIndex < steps.lastIndex) "Next" else "Start Scan",
                            style = MaterialTheme.typography.labelLarge
                        )
                        if (currentStepIndex < steps.lastIndex) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = "Next Step",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingDiagramBanner(
    stepIndex: Int,
    icon: ImageVector
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val errorColor = MaterialTheme.colorScheme.error

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF070C16))
            .border(
                width = 1.dp,
                color = primaryColor.copy(alpha = 0.4f),
                shape = RoundedCornerShape(16.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Subtle radar grid lines
            drawLine(primaryColor.copy(alpha = 0.15f), Offset(0f, h / 2f), Offset(w, h / 2f), strokeWidth = 1f)
            drawLine(primaryColor.copy(alpha = 0.15f), Offset(w / 2f, 0f), Offset(w / 2f, h), strokeWidth = 1f)

            when (stepIndex) {
                0 -> {
                    // Infrared hotspot target rings
                    val cx = w * 0.75f
                    val cy = h * 0.5f
                    drawCircle(errorColor.copy(alpha = 0.25f), radius = 28.dp.toPx(), center = Offset(cx, cy))
                    drawCircle(errorColor, radius = 12.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 2.dp.toPx()))
                    drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(cx, cy))
                }
                1 -> {
                    // Specular 45-degree reflection ray
                    val path = Path().apply {
                        moveTo(w * 0.2f, h * 0.75f)
                        lineTo(w * 0.55f, h * 0.25f)
                        lineTo(w * 0.85f, h * 0.75f)
                    }
                    drawPath(path, color = primaryColor, style = Stroke(width = 2.5.dp.toPx()))
                    drawCircle(primaryColor, radius = 10.dp.toPx(), center = Offset(w * 0.55f, h * 0.25f))
                }
                2 -> {
                    // Magnetic / RF sine spike waveform
                    val path = Path()
                    val points = listOf(0.5f, 0.5f, 0.48f, 0.52f, 0.2f, 0.85f, 0.15f, 0.75f, 0.48f, 0.5f, 0.5f)
                    val stepX = w / (points.size - 1)
                    points.forEachIndexed { i, py ->
                        val x = i * stepX
                        val y = py * h
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color = secondaryColor, style = Stroke(width = 2.5.dp.toPx()))
                }
                else -> {
                    // Shield verification rings
                    drawCircle(
                        color = secondaryColor.copy(alpha = 0.3f),
                        radius = 32.dp.toPx(),
                        center = Offset(w / 2f, h / 2f),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(primaryColor.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = primaryColor,
                    modifier = Modifier.size(28.dp)
                )
            }
            Column {
                Text(
                    text = when (stepIndex) {
                        0 -> "850nm / 940nm IR SPECTRUM CALIBRATION"
                        1 -> "RETRO-REFLECTIVE LENS GLINT ISOLATION"
                        2 -> "3-AXIS FLUX + WI-FI / BLE SPECTRUM"
                        else -> "ZERO-TRUST CLOUD & AES-256 PDF SEAL"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = primaryColor
                )
                Text(
                    text = when (stepIndex) {
                        0 -> "Optimal Range: 0.5m – 2.0m • Low Ambient Lux (< 15 lx)"
                        1 -> "Optimal Angle: 30° – 45° Sweep • Strobe Active"
                        2 -> "Coil Proximity: 2cm – 8cm • RSSI Alert > -48 dBm"
                        else -> "Real-time Firestore Sync • Google Search & Maps Grounded"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFCBD5E1)
                )
            }
        }
    }
}
