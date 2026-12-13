package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarDragProposalTest {
    private val first = LocalDate.of(2027, 5, 1)
    private val days = listOf(first, first.plusDays(1), first.plusDays(2))
    private val original = Event(id = "kept", title = "Museum", date = first, start = LocalTime.of(10, 0),
        end = LocalTime.of(11, 30), category = Category.SIGHTSEEING)

    @Test fun snapsDestinationColumnAndTimeWhilePreservingIdentityAndDuration() {
        assertEquals(original.copy(date = days[1], start = LocalTime.of(10, 30), end = LocalTime.NOON),
            snappedCalendarDrag(original, days, 0, 98f, 28f, 100f, 60f))
        assertEquals(original, snappedCalendarDrag(original, days, 0, 12f, -3f, 100f, 60f))
    }

    @Test fun clampsToVisibleTripAndNeverWrapsPastMidnight() {
        assertEquals(original.copy(date = days.last(), start = LocalTime.of(22, 29), end = LocalTime.of(23, 59)),
            snappedCalendarDrag(original, days, 0, Float.MAX_VALUE, 2000f, 100f, 60f))
        val point = original.copy(end = null)
        assertEquals(point.copy(start = LocalTime.MIDNIGHT), snappedCalendarDrag(point, days, 0, 0f, -2000f, 100f, 60f))
    }

    @Test fun rejectsProtectedOrInvalidGestureWithoutAPreview() {
        assertNull(snappedCalendarDrag(original.copy(locked = true), days, 0, 20f, 30f, 100f, 60f))
        assertNull(snappedCalendarDrag(original, days, 1, 20f, 30f, 100f, 60f))
        assertNull(snappedCalendarDrag(original, days, 0, 20f, Float.NaN, 100f, 60f))
        assertNull(snappedCalendarDrag(original.copy(end = LocalTime.of(9, 0)), days, 0, 20f, 30f, 100f, 60f))
    }
}
