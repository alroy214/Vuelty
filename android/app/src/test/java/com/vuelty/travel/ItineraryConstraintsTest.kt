package com.vuelty.travel

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItineraryConstraintsTest {
    @Test fun touchingBookingEndpointAndTripBoundariesAreAllowed() {
        val candidate = hours(10, 12)
        val result = assessItineraryTiming(
            candidate, candidate, listOf(FixedBookingWindow("old", hours(8, 10))),
            CandidateOpeningHours.Known(listOf(candidate))
        )
        assertTrue(result.passesTimingChecks)
    }

    @Test fun overlappingFixedBookingsAreReportedOnceInStableOrder() {
        val result = assessItineraryTiming(
            hours(10, 12), hours(8, 18), listOf(
                FixedBookingWindow("b", hours(11, 13)), FixedBookingWindow("a", hours(9, 11)),
                FixedBookingWindow("b", hours(11, 12)), FixedBookingWindow("next", hours(12, 13))
            ), CandidateOpeningHours.Known(listOf(hours(8, 18)))
        )
        assertEquals(listOf("a", "b"), result.conflictingBookingIds)
        assertFalse(result.passesTimingChecks)
    }

    @Test fun outsideTripAndUnknownHoursAreReportedIndependently() {
        val result = assessItineraryTiming(
            hours(9, 12), hours(10, 18), emptyList(), CandidateOpeningHours.Unknown
        )
        assertTrue(result.outsideTrip)
        assertEquals(OpeningHoursFit.UNKNOWN, result.openingHours)
        assertFalse(result.passesTimingChecks)
    }

    @Test fun unknownHoursDoNotMakeAnOtherwiseFreeSlotConfirmed() {
        val result = assessItineraryTiming(
            hours(10, 12), hours(8, 18), emptyList(), CandidateOpeningHours.Unknown
        )
        assertFalse(result.outsideTrip)
        assertEquals(OpeningHoursFit.UNKNOWN, result.openingHours)
        assertFalse(result.passesTimingChecks)
    }

    @Test fun knownEmptyHoursAreClosedRatherThanUnknown() {
        val result = assessItineraryTiming(
            hours(10, 11), hours(8, 18), emptyList(), CandidateOpeningHours.Known(emptyList())
        )
        assertEquals(OpeningHoursFit.NOT_OPEN_THROUGHOUT, result.openingHours)
        assertFalse(result.passesTimingChecks)
    }

    @Test fun unavailabilityGapIsNotBridged() {
        val result = assessItineraryTiming(
            hours(10, 14), hours(8, 18), emptyList(),
            CandidateOpeningHours.Known(listOf(hours(13, 18), hours(8, 12)))
        )
        assertEquals(OpeningHoursFit.NOT_OPEN_THROUGHOUT, result.openingHours)
        assertFalse(result.passesTimingChecks)
    }

    @Test fun twoTouchingOpeningWindowsCanCoverAnOvernightSlot() {
        fun range(start: String, end: String) = ItineraryTimeWindow(Instant.parse(start), Instant.parse(end))
        val before = range("2026-12-09T22:00:00Z", "2026-12-10T00:00:00Z")
        val after = range("2026-12-10T00:00:00Z", "2026-12-10T03:00:00Z")
        val result = assessItineraryTiming(
            range("2026-12-09T23:30:00Z", "2026-12-10T01:30:00Z"),
            ItineraryTimeWindow(before.start, after.endExclusive), emptyList(),
            CandidateOpeningHours.Known(listOf(after, before))
        )
        assertTrue(result.passesTimingChecks)
    }

    @Test(expected = IllegalArgumentException::class) fun zeroLengthWindowIsRejected() {
        hours(10, 10)
    }

    private fun hours(start: Long, end: Long): ItineraryTimeWindow {
        val day = Instant.parse("2026-12-09T00:00:00Z")
        return ItineraryTimeWindow(day.plusSeconds(start * 3600), day.plusSeconds(end * 3600))
    }
}
