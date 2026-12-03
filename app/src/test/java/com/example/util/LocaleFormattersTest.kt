package com.example.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LocaleFormattersTest {

    @Test
    fun formatsFloatsDoublesAndHexConsistentlyUnderCommaDecimalLocales() {
        val original = Locale.getDefault()
        try {
            listOf(Locale.GERMANY, Locale.FRANCE, Locale.US).forEach { locale ->
                Locale.setDefault(locale)

                assertEquals("3.5", 3.5f.formatUs(1))
                assertEquals("48", 48.4f.formatUs(0))
                assertEquals("1.25", 1.25f.formatUs(2))
                assertEquals("-12.4", (-12.4f).formatUs(1))

                assertEquals("87.6", 87.64.formatUs(1))
                assertEquals("0.05", 0.05.formatUs(2))

                assertEquals("00", 0x00.toByte().formatHexUs())
                assertEquals("0A", 0x0A.toByte().formatHexUs())
                assertEquals("FF", 0xFF.toByte().formatHexUs())
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun uppercaseUsLowercaseUsAndNumericFormatters_areInvariantUnderTurkishAndAzerbaijaniLocales() {
        val original = Locale.getDefault()
        try {
            listOf(
                Locale.forLanguageTag("tr-TR"),
                Locale.forLanguageTag("az-AZ"),
                Locale.GERMANY,
                Locale.US
            ).forEach { locale ->
                Locale.setDefault(locale)

                assertEquals("I", "i".uppercaseUs())
                assertEquals("i", "I".lowercaseUs())
                assertEquals("OPTICAL_IR", "optical_ir".uppercaseUs())
                assertEquals("CRITICAL", "critical".uppercaseUs())
                assertEquals("HIGH", "high".uppercaseUs())
                assertEquals("WIFI_BSSID", "wifi_bssid".uppercaseUs())

                assertEquals("ir_thermal", "IR_THERMAL".lowercaseUs())
                assertEquals("critical", "CRITICAL".lowercaseUs())
                assertEquals("hidden_camera", "HIDDEN_CAMERA".lowercaseUs())
                assertEquals("active_ir", "ACTIVE_IR".lowercaseUs())

                assertEquals("12.5", 12.5f.formatUs(1))
                assertEquals("0.75", 0.75.formatUs(2))
                assertEquals("A5", 0xA5.toByte().formatHexUs())
            }
        } finally {
            Locale.setDefault(original)
        }
    }
}
