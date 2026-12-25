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

internal const val MAX_CALENDAR_RANGE_DAYS = 730

/** Date span and layout are independent; hourly grid never squeezes more than seven dates. */
internal fun automaticCalendarSurface(days: Int): String {
    require(days in 1..MAX_CALENDAR_RANGE_DAYS)
    return when {
        days <= 7 -> "grid"
        days <= 31 -> "compact"
        else -> "long"
    }
}

internal fun calendarPageSpan(days: Int, hourly: Boolean): Int {
    require(days in 1..MAX_CALENDAR_RANGE_DAYS)
    return if (hourly) minOf(7, days) else days
}

/** Padded week rows for an exact displayed range; actual trip edit bounds are separate. */
internal fun calendarRangeRows(start: LocalDate, end: LocalDate, locale: Locale): List<List<LocalDate?>> {
    require(start <= end && end.toEpochDay() - start.toEpochDay() < MAX_CALENDAR_RANGE_DAYS)
    val offset = (start.dayOfWeek.value - WeekFields.of(locale).firstDayOfWeek.value + 7) % 7
    val days = (start.toEpochDay()..end.toEpochDay()).map(LocalDate::ofEpochDay)
    val padding = (7 - (offset + days.size) % 7) % 7
    return (List<LocalDate?>(offset) { null } + days + List<LocalDate?>(padding) { null }).chunked(7)
}

internal fun calendarRangeMonthSections(start: LocalDate, end: LocalDate): List<Pair<LocalDate, LocalDate>> {
    require(start <= end && end.toEpochDay() - start.toEpochDay() < MAX_CALENDAR_RANGE_DAYS)
    return buildList {
        var first = start
        while (first <= end) {
            val last = minOf(YearMonth.from(first).atEndOfMonth(), end)
            add(first to last)
            if (last == end) break
            first = last.plusDays(1)
        }
    }
}
