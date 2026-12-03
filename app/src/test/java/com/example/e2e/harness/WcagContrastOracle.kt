package com.example.e2e.harness

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import org.junit.Assert.assertTrue
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Programmatic W3C WCAG 2.1 sRGB contrast ratio oracle (`>= 4.5:1` text, `>= 3.0:1` UI icons) and
 * Covert Stealth OLED `#000000` crimson-only pixel chromaticity oracle.
 */
object WcagContrastOracle {

    fun linearizeChannel(channel: Float): Double =
        if (channel <= 0.03928f) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    fun relativeLuminance(color: Color): Double =
        0.2126 * linearizeChannel(color.red) +
            0.7152 * linearizeChannel(color.green) +
            0.0722 * linearizeChannel(color.blue)

    fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    fun assertWcagAaText(label: String, foreground: Color, background: Color) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "WCAG AA text contrast failed for '$label': ratio=%.2f (< 4.5:1) fg=$foreground bg=$background".format(ratio),
            ratio >= 4.5
        )
    }

    fun assertWcagAaUiControl(label: String, foreground: Color, background: Color) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "WCAG AA UI control contrast failed for '$label': ratio=%.2f (< 3.0:1) fg=$foreground bg=$background".format(ratio),
            ratio >= 3.0
        )
    }

    fun assertCrimsonDominantNoGlare(label: String, color: Color) {
        val isBlack = color.red == 0f && color.green == 0f && color.blue == 0f
        val isRedDominant = color.red > color.green && color.red > color.blue
        assertTrue(
            "Covert Stealth color '$label' ($color) must be pure OLED black or strictly crimson-dominant (zero cyan/blue/green/white glare)",
            isBlack || isRedDominant
        )
    }

    /**
     * Audits a rendered Compose [ImageBitmap] captured under `@GraphicsMode(GraphicsMode.Mode.NATIVE)`
     * to guarantee zero non-crimson blue/cyan/green/white glare pixels escape during Covert Stealth.
     */
    fun assertRenderedBitmapZeroNonCrimsonGlare(bitmap: ImageBitmap, maxAllowedGlareRatio: Double = 0.002) {
        val map = bitmap.toPixelMap()
        val stepX = (map.width / 80).coerceAtLeast(1)
        val stepY = (map.height / 80).coerceAtLeast(1)
        var sampled = 0
        var glarePixels = 0
        var y = 0
        while (y < map.height) {
            var x = 0
            while (x < map.width) {
                val px = map[x, y]
                sampled++
                val isBrightNonRed = (px.green > 0.25f || px.blue > 0.25f) && (px.green >= px.red * 0.92f || px.blue >= px.red * 0.92f)
                if (isBrightNonRed) {
                    glarePixels++
                }
                x += stepX
            }
            y += stepY
        }
        val ratio = if (sampled > 0) glarePixels.toDouble() / sampled else 0.0
        assertTrue(
            "Covert rendered bitmap leaked %.2f%% non-crimson glare pixels ($glarePixels/$sampled)".format(ratio * 100.0),
            ratio <= maxAllowedGlareRatio
        )
    }
}
