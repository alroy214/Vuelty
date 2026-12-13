package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParisWalkBudgetTest {
    @Test
    fun usesSameRoundedMinutesAsTheCalendar() {
        assertEquals(55, ParisWalkBudget.SIXTY.estimateMinutes(3276.6))
        assertFalse(ParisWalkBudget.FORTY_FIVE.permits(3276.6))
        assertTrue(ParisWalkBudget.SIXTY.permits(3276.6))
        assertTrue(ParisWalkBudget.SIXTY.permits(3600.0))
        assertFalse(ParisWalkBudget.SIXTY.permits(3600.01))
        assertEquals(61, ParisWalkBudget.SIXTY.estimateMinutes(3600.01))
    }

    @Test
    fun noLimitStillRejectsUnknownOrOutOfBoundsEstimates() {
        assertTrue(ParisWalkBudget.NO_LIMIT.permits(4500.0))
        listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 4500.01).forEach {
            assertFalse(ParisWalkBudget.NO_LIMIT.permits(it))
        }
    }
}
