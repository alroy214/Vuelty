package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideLodgingComparisonTest {
    @Test fun preciseDifferenceFromTwoUserQuotes() {
        assertEquals("12.15", manualLodgingDifference("103.20", "91,05", "eur")?.toPlainString())
    }

    @Test fun currencyControlsAllowedQuotePrecisionWithoutRounding() {
        assertEquals("100", manualLodgingDifference("1200", "1100", "JPY")?.toPlainString())
        assertNull(manualLodgingDifference("1200.5", "1100", "JPY"))
        assertEquals("0.001", manualLodgingDifference("12,345", "12.344", "KWD")?.toPlainString())
        assertNull(manualLodgingDifference("12.345", "12.34", "EUR"))
    }

    @Test fun absentInvalidOrUncomparableInputsStayUnknown() {
        for (input in listOf("", "-1", "1,000.70", "1E2")) {
            assertNull(manualLodgingDifference(input, "10", "EUR"))
        }
        assertNull(manualLodgingDifference("10", "20", ""))
        assertNull(manualLodgingDifference("10", "20", "XXX"))
    }
}
