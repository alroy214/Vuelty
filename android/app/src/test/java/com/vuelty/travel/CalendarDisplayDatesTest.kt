package com.vuelty.travel

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarDisplayDatesTest {
    private val december = LocalDate.of(2026, 12, 31)
    private val january = LocalDate.of(2027, 1, 3)

    @Test
    fun crossYearRangesKeepBothYearsInDifferentLocales() {
        val english = CalendarDisplayDates(Locale.US, "MMM d", "MMM d, y", "EEE, MMM d", "EEEE, MMMM d")
        val french = CalendarDisplayDates(Locale.FRANCE, "d MMM", "d MMM y", "EEE d MMM", "EEEE d MMMM")
        assertEquals("Dec 31, 2026 – Jan 3, 2027", english.range(december, january))
        assertEquals("31 déc. 2026 – 3 janv. 2027", french.range(december, january))
        assertEquals("Thu, Dec 31", english.shortDay(december))
        assertEquals("jeudi 31 décembre", french.longDay(december))
    }

    @Test
    fun sameYearLeavesRoomAndSingleDayNeverRepeatsTheDate() {
        val label = CalendarDisplayDates(Locale.US, "MMM d", "MMM d, y", "EEE, MMM d", "EEEE, MMMM d")
        assertEquals("Jan 1 – Jan 3", label.range(january.minusDays(2), january))
        assertEquals("Jan 1 – Jan 3, 2027", label.range(january.minusDays(2), january, showYear = true))
        assertEquals("Jan 3, 2027", label.range(january, january, showYear = true))
        assertEquals("Jan 3", label.range(january, january))
    }
}
