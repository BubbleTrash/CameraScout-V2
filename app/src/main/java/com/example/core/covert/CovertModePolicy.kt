package com.example.core.covert

import com.example.data.model.UltrasonicSonarMode
import com.example.data.preferences.ThemeMode

/**
 * Operational covert-mode policy snapshot governing screen dimming, audio emissions, rear
 * torch/strobe interlock, ultrasonic chirp suppression, and Blackout Veil state.
 */
data class CovertEffectivePolicy(
    val isCovertActive: Boolean,
    val targetScreenBrightness: Float?,
    val audioAllowed: Boolean,
    val torchAndStrobeAllowed: Boolean,
    val activeUltrasonicAllowed: Boolean,
    val blackoutVeilActive: Boolean
) {
    /**
     * Enforces the covert emission interlock on sonar mode selection: active ultrasonic chirps
     * drop to passive listen whenever [activeUltrasonicAllowed] is `false`.
     */
    fun effectiveSonarMode(requested: UltrasonicSonarMode): UltrasonicSonarMode =
        if (!activeUltrasonicAllowed && requested == UltrasonicSonarMode.ACTIVE_CHIRP) {
            UltrasonicSonarMode.PASSIVE_LISTEN
        } else {
            requested
        }
}

object CovertModePolicy {
    const val COVERT_DIM_BRIGHTNESS: Float = 0.08f
    const val BLACKOUT_VEIL_BRIGHTNESS: Float = 0.01f

    fun evaluate(
        themeMode: ThemeMode,
        userAudioEnabled: Boolean,
        userTorchOverrideConfirmed: Boolean = false,
        blackoutVeilActive: Boolean = false
    ): CovertEffectivePolicy {
        val isCovert = themeMode == ThemeMode.COVERT_STEALTH
        if (!isCovert) {
            return CovertEffectivePolicy(
                isCovertActive = false,
                targetScreenBrightness = null,
                audioAllowed = userAudioEnabled,
                torchAndStrobeAllowed = true,
                activeUltrasonicAllowed = true,
                blackoutVeilActive = false
            )
        }

        val effectiveBlackout = blackoutVeilActive
        val brightness = if (effectiveBlackout) {
            BLACKOUT_VEIL_BRIGHTNESS
        } else {
            COVERT_DIM_BRIGHTNESS
        }
        val torchAllowed = !effectiveBlackout && userTorchOverrideConfirmed

        return CovertEffectivePolicy(
            isCovertActive = true,
            targetScreenBrightness = brightness,
            audioAllowed = false,
            torchAndStrobeAllowed = torchAllowed,
            activeUltrasonicAllowed = false,
            blackoutVeilActive = effectiveBlackout
        )
    }
}
