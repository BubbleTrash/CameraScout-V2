package com.example.ui

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.ui.theme.CovertPitchBlack
import com.example.ui.theme.CovertStealthSemanticColors
import com.example.ui.theme.DaylightAuditSemanticColors
import com.example.ui.theme.DaylightPrimary
import com.example.ui.theme.DaylightSurface
import com.example.ui.theme.DaylightSurfaceVariant
import com.example.ui.theme.TextPrimaryLight
import com.example.ui.theme.TextSecondaryLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeContrastAndVectorAssetTest {

    private fun srgbChannel(c: Float): Double =
        if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun relativeLuminance(color: Color): Double =
        0.2126 * srgbChannel(color.red) + 0.7152 * srgbChannel(color.green) + 0.0722 * srgbChannel(color.blue)

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun daylightAuditPalettePassesWcagAaContrastOnWhiteAndSurfaceVariant() {
        val foregroundTokens = mapOf(
            "primary" to DaylightPrimary,
            "safe" to DaylightAuditSemanticColors.safe,
            "caution" to DaylightAuditSemanticColors.caution,
            "high" to DaylightAuditSemanticColors.high,
            "critical" to DaylightAuditSemanticColors.critical,
            "modalityIr" to DaylightAuditSemanticColors.modalityIr,
            "modalityGlint" to DaylightAuditSemanticColors.modalityGlint,
            "modalityAi" to DaylightAuditSemanticColors.modalityAi,
            "modalityMagnetic" to DaylightAuditSemanticColors.modalityMagnetic,
            "modalityWireless" to DaylightAuditSemanticColors.modalityWireless,
            "modalitySonar" to DaylightAuditSemanticColors.modalitySonar,
            "textPrimary" to TextPrimaryLight,
            "textSecondary" to TextSecondaryLight
        )

        for ((name, fg) in foregroundTokens) {
            val onWhite = contrastRatio(fg, DaylightSurface)
            val onVariant = contrastRatio(fg, DaylightSurfaceVariant)
            assertTrue("Daylight token '$name' failed WCAG AA on white ($onWhite < 4.5)", onWhite >= 4.5)
            assertTrue("Daylight token '$name' failed WCAG AA on surfaceVariant ($onVariant < 4.5)", onVariant >= 4.5)
        }
        val hudContrast = contrastRatio(DaylightAuditSemanticColors.hudForeground, DaylightAuditSemanticColors.hudScrim.copy(alpha = 1f))
        assertTrue("Scanner HUD foreground/scrim must exceed 4.5:1 ($hudContrast)", hudContrast >= 4.5)
    }

    @Test
    fun covertStealthPaletteIsStrictlyOledBlackAndCrimsonOnly() {
        assertEquals(Color(0xFF000000), CovertPitchBlack)
        val covertTokens = listOf(
            CovertStealthSemanticColors.safe,
            CovertStealthSemanticColors.caution,
            CovertStealthSemanticColors.high,
            CovertStealthSemanticColors.critical,
            CovertStealthSemanticColors.modalityIr,
            CovertStealthSemanticColors.modalityGlint,
            CovertStealthSemanticColors.modalityAi,
            CovertStealthSemanticColors.modalityMagnetic,
            CovertStealthSemanticColors.modalityWireless,
            CovertStealthSemanticColors.modalitySonar,
            CovertStealthSemanticColors.hudForeground
        )
        for (color in covertTokens) {
            assertTrue(
                "Covert Stealth color $color must be strictly red-dominant (zero cyan/blue/green/violet glare)",
                color.red > color.green && color.red > color.blue
            )
            val ratio = contrastRatio(color, CovertPitchBlack)
            assertTrue("Covert token $color must remain legible on OLED black ($ratio >= 4.5)", ratio >= 4.5)
        }
    }

    @Test
    fun crispXmlVectorLauncherAndMonochromeDrawablesLoadCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_background))
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_foreground))
        assertNotNull(ContextCompat.getDrawable(app, R.drawable.ic_launcher_monochrome))
    }
}
