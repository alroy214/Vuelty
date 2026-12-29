package com.vuelty.travel

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarHorizontalPagerTest {
    private val start: LocalDate = LocalDate.of(2027, 1, 10)
    private val end: LocalDate = LocalDate.of(2027, 3, 20)

    @Test
    fun windowPagesAreTripAnchored() {
        assertEquals(18, calendarPagerPageCount(CalendarPagerKind.WINDOW, start, end, 4))
        assertEquals(0, calendarPagerCurrentPage(CalendarPagerKind.WINDOW, start, start, end, 4))
        assertEquals(
            1,
            calendarPagerCurrentPage(
                CalendarPagerKind.WINDOW, start.plusDays(5), start, end, 4,
            ),
        )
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
        assertEquals(
            1,
            calendarPagerCurrentPage(
                CalendarPagerKind.MONTH, LocalDate.of(2027, 2, 15), start, end, 28,
            ),
        )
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

    @Test
    fun settledPagePublishesOnlyWhenPageChangesOnEverySurface() {
        // Default four-day window: a day inside the window is not reset to
        // the window start, but swiping to the next/previous window publishes.
        assertNull(
            calendarPagerSettledDayOrNull(
                CalendarPagerKind.WINDOW, 0, start.plusDays(2), start, end, 4,
            ),
        )
        assertEquals(
            start.plusDays(4),
            calendarPagerSettledDayOrNull(
                CalendarPagerKind.WINDOW, 1, start.plusDays(2), start, end, 4,
            ),
        )
        assertEquals(
            start,
            calendarPagerSettledDayOrNull(
                CalendarPagerKind.WINDOW, 0, start.plusDays(4), start, end, 4,
            ),
        )
        // Day detail and month surfaces follow the same settled-page rule.
        assertNull(
            calendarPagerSettledDayOrNull(
                CalendarPagerKind.DAY, 3, start.plusDays(3), start, end, 1,
            ),
        )
        assertEquals(
            start.plusDays(4),
            calendarPagerSettledDayOrNull(
                CalendarPagerKind.DAY, 4, start.plusDays(3), start, end, 1,
            ),
        )
        assertEquals(
            LocalDate.of(2027, 2, 15),
            calendarPagerSettledDayOrNull(
                CalendarPagerKind.MONTH, 1, LocalDate.of(2027, 1, 15), start, end, 28,
            ),
        )
    }
}
