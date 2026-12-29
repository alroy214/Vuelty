package com.vuelty.travel

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarHorizontalPagerTest {
    private val start: LocalDate = LocalDate.of(2027, 1, 10)
    private val end: LocalDate = LocalDate.of(2027, 3, 20)

    @Test
    fun windowPagesAreTripAnchored() {
        assertEquals(18, calendarPagerPageCount(CalendarPagerKind.WINDOW, start, end, 4))
        assertEquals(0, calendarPagerCurrentPage(CalendarPagerKind.WINDOW, start, start, end, 4))
        assertEquals(1, calendarPagerCurrentPage(
            CalendarPagerKind.WINDOW, start.plusDays(5), start, end, 4,
        ))
        assertEquals(
            start.plusDays(8),
            calendarPagerDayForPage(CalendarPagerKind.WINDOW, 2, start, start, end, 4),
        )
    }

    @Test
    fun dayPagesCoverEveryTripDay() {
        assertEquals(70, calendarPagerPageCount(CalendarPagerKind.DAY, start, end, 1))
        assertEquals(
            end,
            calendarPagerDayForPage(CalendarPagerKind.DAY, 69, start, start, end, 1),
        )
    }

    @Test
    fun monthPagesPreserveDayOfMonthClampedToTrip() {
        assertEquals(3, calendarPagerPageCount(CalendarPagerKind.MONTH, start, end, 28))
        assertEquals(1, calendarPagerCurrentPage(
            CalendarPagerKind.MONTH, LocalDate.of(2027, 2, 15), start, end, 28,
        ))
        assertEquals(
            LocalDate.of(2027, 2, 28),
            calendarPagerDayForPage(
                CalendarPagerKind.MONTH, 1, LocalDate.of(2027, 1, 31), start, end, 28,
            ),
        )
        assertEquals(
            end,
            calendarPagerDayForPage(
                CalendarPagerKind.MONTH, 2, LocalDate.of(2027, 1, 31), start, end, 28,
            ),
        )
    }
}
