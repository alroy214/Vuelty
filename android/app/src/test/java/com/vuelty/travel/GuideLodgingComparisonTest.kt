package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideLodgingComparisonTest {
    @Test fun preciseDifferenceFromTwoUserQuotes() {
        assertEquals("12.15", manualLodgingDelta("103.20", "91,05", "eur")?.toPlainString())
        assertEquals("-12.15", manualLodgingDelta("91,05", "103.20", "eur")?.toPlainString())
        assertEquals(0, manualLodgingDelta("91.05", "91,05", "eur")?.signum())
    }

    @Test fun currencyControlsAllowedQuotePrecisionWithoutRounding() {
        assertEquals("100", manualLodgingDelta("1200", "1100", "JPY")?.toPlainString())
        assertNull(manualLodgingDelta("1200.5", "1100", "JPY"))
        assertEquals("0.001", manualLodgingDelta("12,345", "12.344", "KWD")?.toPlainString())
        assertNull(manualLodgingDelta("12.345", "12.34", "EUR"))
    }

    @Test fun absentInvalidOrUncomparableInputsStayUnknown() {
        for (input in listOf("", "-1", "1,000.70", "1E2")) {
            assertNull(manualLodgingDelta(input, "10", "EUR"))
        }
        assertNull(manualLodgingDelta("10", "20", ""))
        assertNull(manualLodgingDelta("10", "20", "XXX"))
    }
}
