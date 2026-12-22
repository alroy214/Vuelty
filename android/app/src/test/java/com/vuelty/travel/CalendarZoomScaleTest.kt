package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarZoomScaleTest {
    @Test fun tapStepsShareTheExistingPinchLimits() {
        var zoom = CALENDAR_ZOOM_DEFAULT
        repeat(4) { zoom = scaleCalendarZoom(zoom, CALENDAR_ZOOM_STEP) }
        assertEquals(CALENDAR_ZOOM_MAX, zoom, 0f)
        repeat(6) { zoom = scaleCalendarZoom(zoom, 1f / CALENDAR_ZOOM_STEP) }
        assertEquals(CALENDAR_ZOOM_MIN, zoom, 0f)
    }

    @Test fun clockAnchorKeepsTheSameTimeAtTheTopWhenZoomChanges() {
        val halfPastNine = 570 / 60f
        assertEquals(855, calendarZoomAnchorOffset(halfPastNine, 90f))
        assertEquals(381, calendarZoomAnchorOffset(halfPastNine, 40.05f))
    }

    @Test fun pinchKeepsTheClockTimeUnderItsFocusInsteadOfAtTheTop() {
        val anchor = CalendarZoomAnchor.capture(480, 120f, 60f)
        assertEquals(10f, anchor.hour, 0f)
        assertEquals(780, anchor.offsetAt(90f))
        assertEquals(280, anchor.offsetAt(40f))
        assertEquals(0, CalendarZoomAnchor.capture(0, 500f, 60f).offsetAt(45f))
    }

    @Test fun malformedPinchDoesNotChangeAValidZoom() {
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -1f)) {
            assertEquals(1.2f, scaleCalendarZoom(1.2f, value), 0f)
        }
        assertEquals(CALENDAR_ZOOM_DEFAULT, scaleCalendarZoom(Float.NaN, 1f), 0f)
    }
}
