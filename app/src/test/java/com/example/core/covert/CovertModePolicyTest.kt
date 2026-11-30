package com.example.core.covert

import com.example.data.model.UltrasonicSonarMode
import com.example.data.preferences.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CovertModePolicyTest {

    @Test
    fun evaluatesAll24InputCombinationsAgainstSafetyTruthTable() {
        var testedCombinations = 0
        for (theme in ThemeMode.entries) {
            for (userAudio in listOf(false, true)) {
                for (torchOverride in listOf(false, true)) {
                    for (blackout in listOf(false, true)) {
                        testedCombinations += 1
                        val policy = CovertModePolicy.evaluate(
                            themeMode = theme,
                            userAudioEnabled = userAudio,
                            userTorchOverrideConfirmed = torchOverride,
                            blackoutVeilActive = blackout
                        )

                        if (theme != ThemeMode.COVERT_STEALTH) {
                            assertFalse("Non-covert $theme must not activate covert", policy.isCovertActive)
                            assertNull("Non-covert $theme must restore system brightness", policy.targetScreenBrightness)
                            assertEquals("Non-covert $theme respects user audio", userAudio, policy.audioAllowed)
                            assertTrue("Non-covert $theme allows torch/strobe", policy.torchAndStrobeAllowed)
                            assertTrue("Non-covert $theme allows active ultrasonic", policy.activeUltrasonicAllowed)
                            assertFalse("Non-covert $theme clears blackout veil", policy.blackoutVeilActive)
                        } else {
                            assertTrue("COVERT_STEALTH must activate covert", policy.isCovertActive)
                            assertFalse("COVERT_STEALTH unconditionally mutes audio", policy.audioAllowed)
                            assertFalse("COVERT_STEALTH unconditionally blocks active ultrasonic", policy.activeUltrasonicAllowed)
                            assertEquals("COVERT_STEALTH preserves blackout veil flag", blackout, policy.blackoutVeilActive)

                            if (blackout) {
                                assertEquals(
                                    CovertModePolicy.BLACKOUT_VEIL_BRIGHTNESS,
                                    policy.targetScreenBrightness
                                )
                                assertFalse(
                                    "Blackout veil must suppress torch even when override is confirmed",
                                    policy.torchAndStrobeAllowed
                                )
                            } else {
                                assertEquals(
                                    CovertModePolicy.COVERT_DIM_BRIGHTNESS,
                                    policy.targetScreenBrightness
                                )
                                assertEquals(
                                    "Torch allowed in covert mode only with explicit override",
                                    torchOverride,
                                    policy.torchAndStrobeAllowed
                                )
                            }
                        }
                    }
                }
            }
        }
        assertEquals(24, testedCombinations)
    }

    @Test
    fun effectiveSonarMode_downgradesActiveChirpToPassiveListenOnlyWhenInterlocked() {
        val standardPolicy = CovertModePolicy.evaluate(
            themeMode = ThemeMode.TACTICAL_DARK,
            userAudioEnabled = true
        )
        val covertPolicy = CovertModePolicy.evaluate(
            themeMode = ThemeMode.COVERT_STEALTH,
            userAudioEnabled = true,
            userTorchOverrideConfirmed = true
        )

        assertEquals(UltrasonicSonarMode.STANDBY, standardPolicy.effectiveSonarMode(UltrasonicSonarMode.STANDBY))
        assertEquals(UltrasonicSonarMode.ACTIVE_CHIRP, standardPolicy.effectiveSonarMode(UltrasonicSonarMode.ACTIVE_CHIRP))
        assertEquals(UltrasonicSonarMode.PASSIVE_LISTEN, standardPolicy.effectiveSonarMode(UltrasonicSonarMode.PASSIVE_LISTEN))

        assertEquals(UltrasonicSonarMode.STANDBY, covertPolicy.effectiveSonarMode(UltrasonicSonarMode.STANDBY))
        assertEquals(UltrasonicSonarMode.PASSIVE_LISTEN, covertPolicy.effectiveSonarMode(UltrasonicSonarMode.ACTIVE_CHIRP))
        assertEquals(UltrasonicSonarMode.PASSIVE_LISTEN, covertPolicy.effectiveSonarMode(UltrasonicSonarMode.PASSIVE_LISTEN))
    }
}
