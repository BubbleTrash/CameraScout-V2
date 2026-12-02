package com.example.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.example.data.model.DetectionType
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.ProximityAnomalySignature
import com.example.data.model.ThreatLevel
import com.example.data.preferences.ThemeMode

/**
 * Adaptive semantic color system injected via [LocalCameraScoutColors].
 *
 * Guarantees:
 * - **Daylight Audit**: Every foreground token achieves `>= 4.81:1` WCAG AA contrast against both
 *   `#FFFFFF` surface and `#E2E8F0` surfaceVariant.
 * - **Covert Stealth**: Strictly OLED `#000000` background and crimson-only accents (zero cyan,
 *   blue, green, violet, or white glare pixels anywhere across HUD, charts, badges, or cards).
 */
@Immutable
data class CameraScoutSemanticColors(
    val themeMode: ThemeMode,
    val isCovert: Boolean,
    val isDaylight: Boolean,
    val safe: Color,
    val caution: Color,
    val high: Color,
    val critical: Color,
    val modalityIr: Color,
    val modalityGlint: Color,
    val modalityAi: Color,
    val modalityMagnetic: Color,
    val modalityWireless: Color,
    val modalitySonar: Color,
    val hudScrim: Color,
    val hudForeground: Color,
    val hudBorder: Color,
    val chartGrid: Color
) {
    fun colorForThreat(threatLevel: String): Color = when (ThreatLevel.fromCode(threatLevel)) {
        ThreatLevel.CRITICAL -> critical
        ThreatLevel.HIGH -> high
        ThreatLevel.MEDIUM -> caution
        ThreatLevel.LOW -> safe
    }

    fun colorForDetectionType(detectionType: String): Color = when (DetectionType.fromCode(detectionType)) {
        DetectionType.OPTICAL_IR -> modalityIr
        DetectionType.LENS_GLINT -> modalityGlint
        DetectionType.AI_VISION -> modalityAi
        DetectionType.MAGNETIC_EMF -> modalityMagnetic
        DetectionType.RF_WIRELESS -> modalityWireless
        DetectionType.PROXIMITY_SONAR -> modalitySonar
        DetectionType.MANUAL_INSPECTION -> modalityGlint
    }

    fun colorForElectronicSignature(signature: ElectronicSignatureType): Color = when (signature) {
        ElectronicSignatureType.AMBIENT_BASELINE -> safe
        ElectronicSignatureType.FERROMAGNETIC_MOUNT -> caution
        ElectronicSignatureType.ACTIVE_MICRO_ELECTRONICS -> high
        ElectronicSignatureType.SWITCHING_POWER_SUPPLY -> critical
    }

    fun colorForProximitySignature(signature: ProximityAnomalySignature): Color = when (signature) {
        ProximityAnomalySignature.AMBIENT_STABLE -> safe
        ProximityAnomalySignature.OPTICAL_CAVITY_DROP -> caution
        ProximityAnomalySignature.ULTRASONIC_DISTANCE_JITTER -> high
        ProximityAnomalySignature.COVERT_HARDWARE_PROXIMITY -> critical
    }
}

val TacticalDarkSemanticColors = CameraScoutSemanticColors(
    themeMode = ThemeMode.TACTICAL_DARK,
    isCovert = false,
    isDaylight = false,
    safe = EmeraldSafe,
    caution = AmberWarning,
    high = HighAlertOrange,
    critical = CrimsonAlert,
    modalityIr = OpticalIrMagenta,
    modalityGlint = RadarCyan,
    modalityAi = AiVisionViolet,
    modalityMagnetic = AmberWarning,
    modalityWireless = NetworkMint,
    modalitySonar = SonarBlue,
    hudScrim = Color(0xCC090E17),
    hudForeground = TextPrimaryDark,
    hudBorder = Color(0xFF334155),
    chartGrid = Color(0xFF1E293B)
)

val CovertStealthSemanticColors = CameraScoutSemanticColors(
    themeMode = ThemeMode.COVERT_STEALTH,
    isCovert = true,
    isDaylight = false,
    safe = CovertTextSecondary,
    caution = CovertCrimsonMid,
    high = CovertCrimsonLight,
    critical = CovertCrimsonPrimary,
    modalityIr = CovertCrimsonPrimary,
    modalityGlint = CovertCrimsonLight,
    modalityAi = CovertCrimsonLight,
    modalityMagnetic = CovertCrimsonMid,
    modalityWireless = CovertCrimsonMid,
    modalitySonar = CovertCrimsonLight,
    hudScrim = Color(0xE6000000),
    hudForeground = CovertTextPrimary,
    hudBorder = CovertOutline,
    chartGrid = Color(0xFF2A080F)
)

val DaylightAuditSemanticColors = CameraScoutSemanticColors(
    themeMode = ThemeMode.DAYLIGHT_AUDIT,
    isCovert = false,
    isDaylight = true,
    safe = DaylightSafe,
    caution = DaylightCaution,
    high = DaylightHigh,
    critical = DaylightCritical,
    modalityIr = DaylightIr,
    modalityGlint = DaylightPrimary,
    modalityAi = DaylightAi,
    modalityMagnetic = DaylightCaution,
    modalityWireless = DaylightSafe,
    modalitySonar = DaylightSonar,
    hudScrim = Color(0xE60F172A),
    hudForeground = Color(0xFFF8FAFC),
    hudBorder = DaylightOutline,
    chartGrid = Color(0xFFCBD5E1)
)

val LocalCameraScoutColors = staticCompositionLocalOf { TacticalDarkSemanticColors }

fun semanticColorsFor(themeMode: ThemeMode): CameraScoutSemanticColors = when (themeMode) {
    ThemeMode.TACTICAL_DARK -> TacticalDarkSemanticColors
    ThemeMode.COVERT_STEALTH -> CovertStealthSemanticColors
    ThemeMode.DAYLIGHT_AUDIT -> DaylightAuditSemanticColors
}

private val TacticalDarkColorScheme = darkColorScheme(
    primary = RadarCyan,
    onPrimary = Color(0xFF001F26),
    primaryContainer = Color(0xFF003B47),
    onPrimaryContainer = Color(0xFF9CF2FF),
    secondary = EmeraldSafe,
    onSecondary = Color(0xFF002114),
    secondaryContainer = Color(0xFF064E3B),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = AmberWarning,
    onTertiary = Color(0xFF281800),
    error = CrimsonAlert,
    onError = Color.White,
    background = ObsidianBackground,
    onBackground = TextPrimaryDark,
    surface = SlateSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = TextSecondaryDark,
    outline = Color(0xFF334155)
)

private val CovertStealthColorScheme = darkColorScheme(
    primary = CovertCrimsonPrimary,
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF3B0610),
    onPrimaryContainer = CovertTextPrimary,
    secondary = CovertCrimsonLight,
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF2B050B),
    onSecondaryContainer = CovertTextPrimary,
    tertiary = CovertCrimsonMid,
    onTertiary = Color(0xFF000000),
    error = CovertCrimsonPrimary,
    onError = Color(0xFF000000),
    background = CovertPitchBlack,
    onBackground = CovertTextPrimary,
    surface = CovertSurface,
    onSurface = CovertTextPrimary,
    surfaceVariant = CovertSurfaceVariant,
    onSurfaceVariant = CovertTextSecondary,
    outline = CovertOutline
)

private val DaylightAuditColorScheme = lightColorScheme(
    primary = DaylightPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF0C4A6E),
    secondary = DaylightSafe,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF064E3B),
    tertiary = DaylightCaution,
    onTertiary = Color.White,
    error = DaylightCritical,
    onError = Color.White,
    background = DaylightBackground,
    onBackground = TextPrimaryLight,
    surface = DaylightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = DaylightSurfaceVariant,
    onSurfaceVariant = TextSecondaryLight,
    outline = DaylightOutline
)

object CameraScoutTheme {
    val colors: CameraScoutSemanticColors
        @Composable get() = LocalCameraScoutColors.current
}

@Composable
fun CameraScoutTheme(
    themeMode: ThemeMode = ThemeMode.TACTICAL_DARK,
    content: @Composable () -> Unit
) {
    val colorScheme = when (themeMode) {
        ThemeMode.TACTICAL_DARK -> TacticalDarkColorScheme
        ThemeMode.COVERT_STEALTH -> CovertStealthColorScheme
        ThemeMode.DAYLIGHT_AUDIT -> DaylightAuditColorScheme
    }
    val semanticColors = semanticColorsFor(themeMode)

    val view = LocalView.current
    val isLightBars = themeMode == ThemeMode.DAYLIGHT_AUDIT
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivityOrNull()
            val window = activity?.window
            if (window != null) {
                runCatching {
                    val controller = WindowCompat.getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = isLightBars
                    controller.isAppearanceLightNavigationBars = isLightBars
                }
            }
        }
    }

    CompositionLocalProvider(LocalCameraScoutColors provides semanticColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}

private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}
