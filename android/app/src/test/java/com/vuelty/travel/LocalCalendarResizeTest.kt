package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class LocalCalendarResizeTest {
    private val event = Event("resize", "Fixture", LocalDate.of(2026, 12, 11),
        LocalTime.of(12, 30), LocalTime.of(13, 30), Category.OTHER)

    @Test fun endSnapsWithoutRewritingTheStartOrCrossingMidnight() {
        assertEquals(LocalTime.of(14, 0), snappedCalendarResizeEnd(event, 28f))
        assertEquals(LocalTime.of(12, 45), snappedCalendarResizeEnd(event, -999f))
        assertEquals(LocalTime.of(23, 45), snappedCalendarResizeEnd(event, 999f))
        assertNull(snappedCalendarResizeEnd(event, 3f))
        assertNull(snappedCalendarResizeEnd(event, Float.NaN))
        assertFalse(isValidLocalResizeEnd(event.start, LocalTime.of(12, 30)))
        assertFalse(isValidLocalResizeEnd(event.start, LocalTime.of(13, 5)))
    }

    @Test fun protectedReviewedUntimedAndZonedEntriesAreExcluded() {
        assertFalse(canResizeLocalCalendarEvent(event, true))
        assertFalse(canResizeLocalCalendarEvent(event.copy(locked = true), false))
        assertFalse(canResizeLocalCalendarEvent(event.copy(id = reviewedGardenEventId(event.date)), false))
        assertFalse(canResizeLocalCalendarEvent(event.copy(end = null), false))
    }
}
