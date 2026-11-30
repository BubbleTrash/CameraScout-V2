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
}
