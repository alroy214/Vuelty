package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideLodgingComparisonTest {
    @Test fun preferenceConflictCopyUsesComparisonLocale() {
        val id = R.string.guide_lodging_preferences_conflict
        assertEquals(id, lodgingResource(id, null))
        assertEquals(id, lodgingResource(id, "en"))
        assertEquals(R.string.guide_lodging_preferences_conflict_he, lodgingResource(id, "he"))
        assertEquals(R.string.guide_lodging_preferences_conflict_he, lodgingResource(id, "iw"))
        assertEquals(R.string.guide_lodging_preferences_conflict_es, lodgingResource(id, "es"))
    }

    @Test fun reportsOnlyExplicitOpposingStayPreferences() {
        val yes = EntranceAccess.StepFree
        val no = EntranceAccess.NotStepFree
        val free = QuoteCancellation.Refundable
        val fixed = QuoteCancellation.NonRefundable
        assertEquals(true, conflictingStayPreferences(free, fixed, no, yes))
        assertEquals(true, conflictingStayPreferences(fixed, free, yes, no))
        assertEquals(false, conflictingStayPreferences(free, fixed, yes, no))
        assertEquals(false, conflictingStayPreferences(free, free, no, yes))
        assertEquals(false, conflictingStayPreferences(free, QuoteCancellation.Unknown, no, yes))
        assertEquals(false, conflictingStayPreferences(free, fixed, EntranceAccess.Unknown, yes))
    }

    @Test fun stepFreeEntrancePreferenceUsesOnlyTwoExplicitAnswers() {
        val unknown = EntranceAccess.Unknown
        val yes = EntranceAccess.StepFree
        val no = EntranceAccess.NotStepFree
        for (value in EntranceAccess.entries) {
            assertEquals(EntranceMatch.Unconfirmed, compareEntranceAccess(unknown, value))
            assertEquals(EntranceMatch.Unconfirmed, compareEntranceAccess(value, unknown))
        }
        assertEquals(EntranceMatch.First, compareEntranceAccess(yes, no))
        assertEquals(EntranceMatch.Second, compareEntranceAccess(no, yes))
        assertEquals(EntranceMatch.NoPreference, compareEntranceAccess(yes, yes))
        assertEquals(EntranceMatch.NoPreference, compareEntranceAccess(no, no))
    }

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
