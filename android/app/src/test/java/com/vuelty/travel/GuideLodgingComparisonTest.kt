package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideLodgingComparisonTest {
    @Test fun preciseDifferenceFromTwoUserQuotes() {
        assertEquals("12.15", manualLodgingDifference("103.20", "91,05", "eur")?.toPlainString())
    }

    @Test fun absentInvalidOrUncomparableInputsStayUnknown() {
        for (input in listOf("", "-1", "1,000.70", "1E2")) {
            assertNull(manualLodgingDifference(input, "10", "EUR"))
        }
        assertNull(manualLodgingDifference("10", "20", ""))
        assertNull(manualLodgingDifference("10", "20", "XXX"))
    }
}
