package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarSwipeMotionTest {
    @Test
    fun pageFollowsTheFingerOneToOne() {
        assertEquals(-180f, calendarSwipeOffset(-180f, 1080f), 0.001f)
        assertEquals(240f, calendarSwipeOffset(240f, 1080f), 0.001f)
        assertEquals(0f, calendarSwipeOffset(0f, 1080f), 0.001f)
    }

    @Test
    fun pageNeverTravelsPastItsOwnWidth() {
        assertEquals(-1080f, calendarSwipeOffset(-2400f, 1080f), 0.001f)
        assertEquals(1080f, calendarSwipeOffset(2400f, 1080f), 0.001f)
    }

    @Test
    fun pagingSwipeExitsTowardsTheFinger() {
        assertEquals(-1080f, calendarSwipeExitOffset(-300f, 1080f, 1L), 0.001f)
        assertEquals(1080f, calendarSwipeExitOffset(300f, 1080f, -1L), 0.001f)
    }

    @Test
    fun shortSwipeSpringsBackInsteadOfExiting() {
        assertEquals(0f, calendarSwipeExitOffset(-80f, 1080f, 0L), 0.001f)
        assertEquals(0f, calendarSwipeExitOffset(80f, 1080f, 0L), 0.001f)
    }
}
