package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.example.data.preferences.ThemeMode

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
    onPrimary = Color(0xFF1A0004),
    primaryContainer = Color(0xFF3B0610),
    onPrimaryContainer = Color(0xFFFFB3BE),
    secondary = CovertAmberSecondary,
    onSecondary = Color(0xFF1F0D00),
    secondaryContainer = Color(0xFF3D1900),
    onSecondaryContainer = Color(0xFFFFCC99),
    tertiary = CrimsonAlert,
    onTertiary = Color.Black,
    error = Color(0xFFFF4D6D),
    onError = Color.Black,
    background = CovertPitchBlack,
    onBackground = CovertTextPrimary,
    surface = CovertSurface,
    onSurface = CovertTextPrimary,
    surfaceVariant = CovertSurfaceVariant,
    onSurfaceVariant = CovertTextSecondary,
    outline = Color(0xFF47121B)
)

private val DaylightAuditColorScheme = lightColorScheme(
    primary = DaylightPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF075985),
    secondary = DaylightSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF065F46),
    tertiary = Color(0xFFD97706),
    onTertiary = Color.White,
    error = Color(0xFFDC2626),
    onError = Color.White,
    background = DaylightBackground,
    onBackground = TextPrimaryLight,
    surface = DaylightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = DaylightSurfaceVariant,
    onSurfaceVariant = TextSecondaryLight,
    outline = Color(0xFFCBD5E1)
)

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

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
