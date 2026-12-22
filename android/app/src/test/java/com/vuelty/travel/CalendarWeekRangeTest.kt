package com.vuelty.travel

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarWeekRangeTest {
    private val friday = LocalDate.of(2026, 12, 11)
    private val last = friday.plusDays(5)

    @Test fun localeChoosesDifferentFirstFullDayOfWeek() {
        val wednesday = friday.minusDays(2)
        val start = friday.minusDays(10)
        val end = friday.plusDays(10)
        assertEquals((0L..6L).map(wednesday.minusDays(2)::plusDays), tripAgendaWeek(start, end, wednesday, Locale.UK))
        assertEquals((0L..6L).map(wednesday.minusDays(3)::plusDays), tripAgendaWeek(start, end, wednesday, Locale.US))
    }

    @Test fun clipsBothEndsAndClampsAdjacentPagingWithinTheTrip() {
        assertEquals((0L..2L).map(friday::plusDays), tripAgendaWeek(friday, last, friday, Locale.UK))
        assertEquals((3L..5L).map(friday::plusDays), tripAgendaWeek(friday, last, last, Locale.UK))
        assertEquals(friday, stepCalendarWeek(friday, last, friday, Locale.UK, -1))
        assertEquals(last, stepCalendarWeek(friday, last, friday, Locale.UK, 1))
        assertEquals(last, stepCalendarWeek(friday, last, last, Locale.UK, 1))
        assertEquals(friday, stepCalendarWeek(friday, last, last, Locale.UK, -1))
    }

    @Test fun singleDayWeekDoesNotPageOrExposeOutsideDates() {
        assertEquals(listOf(friday), tripAgendaWeek(friday, friday, friday.plusDays(2), Locale.US))
        assertEquals(friday, stepCalendarWeek(friday, friday, friday, Locale.US, 1))
    }
}
