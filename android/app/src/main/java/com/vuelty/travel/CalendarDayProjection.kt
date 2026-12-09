package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The part of an interval visible on one date in the calendar's chosen display zone.
 * Offsets are elapsed time, not clock minutes: DST days need not have 24 hours.
 */
internal data class CalendarDaySlice(
    val date: LocalDate,
    val displayZone: ZoneId,
    val start: Instant,
    val endExclusive: Instant,
    private val dayStart: Instant,
    private val dayEndExclusive: Instant
) {
    val startOffset: Duration get() = Duration.between(dayStart, start)
    val endOffset: Duration get() = Duration.between(dayStart, endExclusive)
    val dayDuration: Duration get() = Duration.between(dayStart, dayEndExclusive)
}

/**
 * Clips to the half-open local day. In particular, an event ending at midnight does not
 * appear on the next date, and a civil date skipped by a zone transition has no slice.
 */
internal fun TravelInterval.sliceOn(date: LocalDate, displayZone: ZoneId): CalendarDaySlice? {
    val dayStart = date.atStartOfDay(displayZone).toInstant()
    val dayEnd = date.plusDays(1).atStartOfDay(displayZone).toInstant()
    val visibleStart = maxOf(start.instant, dayStart)
    val visibleEnd = minOf(end.instant, dayEnd)
    if (visibleStart >= visibleEnd) return null
    return CalendarDaySlice(date, displayZone, visibleStart, visibleEnd, dayStart, dayEnd)
}
