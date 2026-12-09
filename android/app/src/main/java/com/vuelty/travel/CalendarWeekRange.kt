package com.vuelty.travel

import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.Locale

/** The locale's seven calendar days, clipped to the inclusive trip dates. */
internal fun tripWeekDays(
    selectedDay: LocalDate,
    tripStart: LocalDate,
    tripEnd: LocalDate,
    locale: Locale,
): List<LocalDate> {
    val selected = selectedDay.coerceIn(tripStart, tripEnd)
    val firstWeekday = WeekFields.of(locale).firstDayOfWeek.value
    val offset = (selected.dayOfWeek.value - firstWeekday + 7) % 7
    val firstDay = selected.minusDays(offset.toLong())
    return (0L..6L).map(firstDay::plusDays).filter { it in tripStart..tripEnd }
}
