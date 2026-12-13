package com.vuelty.travel

import java.time.LocalDate

private const val GRID_DAYS = 4L

/** Grid pages are anchored to trip start; an incomplete final page is still one page. */
internal fun calendarGridDays(start: LocalDate, end: LocalDate, selected: LocalDate): List<LocalDate> {
    val first = gridPageStart(start, end, selected)
    val last = minOf(first + GRID_DAYS - 1, end.toEpochDay())
    return (first..last).map(LocalDate::ofEpochDay)
}

/** Reaching an edge must not silently replace the selected day of the final/first page. */
internal fun stepCalendarGridDate(start: LocalDate, end: LocalDate, date: LocalDate, direction: Long): LocalDate {
    require(direction in -1..1)
    val selected = date.coerceIn(start, end)
    val first = gridPageStart(start, end, selected)
    val endPage = gridPageStart(start, end, end)
    val nextPage = (first + direction * GRID_DAYS).coerceIn(start.toEpochDay(), endPage)
    return if (nextPage == first) selected else LocalDate.ofEpochDay(nextPage)
}

private fun gridPageStart(start: LocalDate, end: LocalDate, selected: LocalDate): Long {
    val first = start.toEpochDay()
    val offset = selected.coerceIn(start, end).toEpochDay() - first
    return first + offset / GRID_DAYS * GRID_DAYS
}
