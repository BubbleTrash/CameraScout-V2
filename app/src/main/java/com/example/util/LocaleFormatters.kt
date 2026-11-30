package com.example.util

import java.util.Locale

/**
 * Locale-invariant numeric formatting helpers using [Locale.US] so sensor readouts, zoom chips,
 * PDF audit metrics, and AI vision prompts never emit locale-dependent decimal commas.
 */
fun Float.formatUs(decimals: Int = 1): String =
    String.format(Locale.US, "%.${decimals}f", this)

fun Double.formatUs(decimals: Int = 1): String =
    String.format(Locale.US, "%.${decimals}f", this)

fun Byte.formatHexUs(): String =
    String.format(Locale.US, "%02X", this)
