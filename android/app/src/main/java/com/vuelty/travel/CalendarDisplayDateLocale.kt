package com.vuelty.travel

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale

@Composable
internal fun rememberCalendarDisplayDates(): CalendarDisplayDates {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    return remember(locale) {
        CalendarDisplayDates(
            locale,
            shortDatePattern = DateFormat.getBestDateTimePattern(locale, "MMMd"),
            yearDatePattern = DateFormat.getBestDateTimePattern(locale, "yMMMd"),
            shortDayPattern = DateFormat.getBestDateTimePattern(locale, "EEEMMMd"),
            longDayPattern = DateFormat.getBestDateTimePattern(locale, "EEEEMMMMd"),
        )
    }
}
