package com.vuelty.travel

import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.Locale

internal enum class CalendarDisplay { DAY, FOUR_DAYS, WEEK, MONTH }

internal fun tripAgendaWeek(start: LocalDate, end: LocalDate, day: LocalDate, locale: Locale): List<LocalDate> {
    require(start <= end)
    val selected = day.coerceIn(start, end)
    val firstWeekday = WeekFields.of(locale).firstDayOfWeek.value
    val daysSinceStart = (selected.dayOfWeek.value - firstWeekday + 7) % 7
    val weekStart = selected.minusDays(daysSinceStart.toLong())
    return (0L..6L).map(weekStart::plusDays).filter { it in start..end }
}

internal fun stepCalendarWeek(start: LocalDate, end: LocalDate, day: LocalDate, locale: Locale, delta: Long): LocalDate {
    val selected = day.coerceIn(start, end)
    val window = tripAgendaWeek(start, end, selected, locale)
    return when {
        delta < 0 && window.first() > start -> selected.minusWeeks(1).coerceAtLeast(start)
        delta > 0 && window.last() < end -> selected.plusWeeks(1).coerceAtMost(end)
        else -> selected
    }
}
