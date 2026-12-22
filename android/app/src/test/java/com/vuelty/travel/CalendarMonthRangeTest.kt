package com.vuelty.travel

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarMonthRangeTest {
    @Test fun localeControlsLeapMonthGridAndDayPlacement() {
        val first = LocalDate.of(2028, 2, 1)
        val last = first.withDayOfMonth(29)
        val us = tripMonthRows(first, last, first, Locale.US)
        val uk = tripMonthRows(first, last, last, Locale.UK)
        assertEquals(first, us.first()[2])
        assertEquals(first, uk.first()[1])
        assertEquals((0L..28L).map(first::plusDays), uk.flatten().filterNotNull())
        assertEquals(true, us.all { it.size == 7 })
    }

    @Test fun partialMonthsKeepOutOfTripDatesBlankAndPreventPagingPastBounds() {
        val start = LocalDate.of(2026, 12, 28)
        val end = LocalDate.of(2027, 1, 4)
        val december = tripMonthRows(start, end, start, Locale.UK)
        val january = tripMonthRows(start, end, end, Locale.UK)
        assertEquals((0L..3L).map(start::plusDays), december.flatten().filterNotNull())
        assertEquals((0L..3L).map(end.minusDays(3)::plusDays), january.flatten().filterNotNull())
        assertEquals(end, stepCalendarMonth(start, end, start, 1))
        assertEquals(start, stepCalendarMonth(start, end, end, -1))
        assertEquals(start, stepCalendarMonth(start, end, start, -1))
        assertEquals(end, stepCalendarMonth(start, end, end, 1))
    }
}
