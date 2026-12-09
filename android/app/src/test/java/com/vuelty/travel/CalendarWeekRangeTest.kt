package com.vuelty.travel

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarWeekRangeTest {
    private val wednesday = LocalDate.of(2026, 12, 9)
    private val tripStart = wednesday.minusDays(5)
    private val tripEnd = wednesday.plusDays(8)

    @Test fun usesLocaleWeekBoundaries() {
        assertEquals((0L..6L).map(wednesday.minusDays(2)::plusDays),
            tripWeekDays(wednesday, tripStart, tripEnd, Locale.UK))
        assertEquals((0L..6L).map(wednesday.minusDays(3)::plusDays),
            tripWeekDays(wednesday, tripStart, tripEnd, Locale.US))
    }

    @Test fun clipsBothEdgesOfTrip() {
        assertEquals(listOf(tripStart, tripStart.plusDays(1), tripStart.plusDays(2)),
            tripWeekDays(tripStart, tripStart, tripEnd, Locale.UK))
        assertEquals((0L..3L).map(tripEnd.minusDays(3)::plusDays),
            tripWeekDays(tripEnd, tripStart, tripEnd, Locale.UK))
    }

    @Test fun includesOnlyTripDayInSingleDayTrip() {
        assertEquals(listOf(wednesday),
            tripWeekDays(wednesday, wednesday, wednesday, Locale.UK))
    }
}
