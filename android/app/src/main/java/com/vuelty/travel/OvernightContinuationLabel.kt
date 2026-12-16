package com.vuelty.travel

import java.util.Locale

internal fun overnightContinuationLabel(locale: Locale): Int =
    when (locale.language) {
        "he", "iw" -> R.string.calendar_overnight_continuation_hebrew
        "es" -> R.string.calendar_overnight_continuation_spanish
        else -> R.string.calendar_overnight_continuation
    }
