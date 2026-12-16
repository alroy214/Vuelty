package com.vuelty.travel

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.WeekFields
import java.util.Locale

/** Null cells preserve weekday alignment and never navigate outside the current trip. */
internal fun tripMonthRows(
    start: LocalDate,
    end: LocalDate,
    day: LocalDate,
    locale: Locale,
): List<List<LocalDate?>> {
    require(start <= end)
    val month = YearMonth.from(day.coerceIn(start, end))
    val first = month.atDay(1)
    val offset = (first.dayOfWeek.value - WeekFields.of(locale).firstDayOfWeek.value + 7) % 7
    val days = (1..month.lengthOfMonth()).map { index ->
        month.atDay(index).takeIf { it in start..end }
    }
    val padding = (7 - (offset + days.size) % 7) % 7
    return (List<LocalDate?>(offset) { null } + days + List<LocalDate?>(padding) { null }).chunked(7).filter { week -> week.any { it != null } }
}

internal fun stepCalendarMonth(start: LocalDate, end: LocalDate, day: LocalDate, delta: Long): LocalDate {
    require(start <= end)
    val selected = day.coerceIn(start, end)
    val month = YearMonth.from(selected)
    val target = when {
        delta < 0 && month > YearMonth.from(start) -> selected.minusMonths(1)
        delta > 0 && month < YearMonth.from(end) -> selected.plusMonths(1)
        else -> selected
    }
    return target.coerceIn(start, end)
}
