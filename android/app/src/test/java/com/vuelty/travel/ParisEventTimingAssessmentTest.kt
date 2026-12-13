package com.vuelty.travel

import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ParisEventTimingAssessmentTest {
    private val fetched = Instant.parse("2026-12-09T14:00:00Z")
    private val start = OffsetDateTime.parse("2026-12-28T20:45:00+01:00")
    private val end = start.plusMinutes(75)
    private val window = ItineraryTimeWindow(start.toInstant(), end.toInstant())
    private val trip = ItineraryTimeWindow(window.start.minusSeconds(3600), window.endExclusive.plusSeconds(3600))
    private val candidate = ParisEventOccurrence(
        "36806", "Concert", URI("https://www.paris.fr/evenements/concert-36806"),
        48.8701055, 2.3236819, start, end, ParisEventTiming.Confirmed(window)
    )

    @Test
    fun confirmedOccurrencePreservesProvenanceAndUnknownHoursWhileCheckingBookings() {
        val booking = FixedBookingWindow("existing", window)
        val result = assess(candidate, bookings = listOf(booking))
        val assessment = (result.assessment as ParisEventTimingAssessment.Checked).timing
        assertEquals(candidate, result.occurrence)
        assertEquals(fetched, result.retrievedAt)
        assertEquals(ParisEventFeed.attribution, result.attribution)
        assertFalse(assessment.outsideTrip)
        assertEquals(listOf("existing"), assessment.conflictingBookingIds)
        assertEquals(OpeningHoursFit.UNKNOWN, assessment.openingHours)
        assertFalse(assessment.passesTimingChecks)
    }

    @Test
    fun outsideTripAndAdjacentBookingsUseExistingHalfOpenRules() {
        val adjacent = FixedBookingWindow(
            "adjacent", ItineraryTimeWindow(window.endExclusive, window.endExclusive.plusSeconds(60))
        )
        val outside = ItineraryTimeWindow(window.start.minusSeconds(60), window.start)
        val result = assess(candidate, trip = outside, bookings = listOf(adjacent))
        assertEquals(
            ItineraryTimingAssessment(true, emptyList(), OpeningHoursFit.UNKNOWN),
            (result.assessment as ParisEventTimingAssessment.Checked).timing
        )
    }

    @Test
    fun offsetAnomalyDoesNotGetAFeasibilityVerdictEvenWhenMarkedConfirmed() {
        val badStart = OffsetDateTime.parse("2026-12-28T20:45:00+02:00")
        val badEnd = badStart.plusMinutes(75)
        val bad = candidate.copy(rawStart = badStart, rawEnd = badEnd)
        assertEquals(
            ParisEventTimingAssessment.NeedsReview,
            assess(bad.copy(timing = ParisEventTiming.NeedsReview(badStart, badEnd))).assessment
        )
        assertEquals(
            ParisEventTimingAssessment.InvalidMetadata,
            assess(bad.copy(timing = ParisEventTiming.Confirmed(
                ItineraryTimeWindow(badStart.toInstant(), badEnd.toInstant())
            ))).assessment
        )
    }

    @Test
    fun unusableMetadataOrAlreadyStartedOccurrenceCannotPass() {
        assertEquals(ParisEventTimingAssessment.InvalidMetadata, assess(candidate.copy(latitude = Double.NaN)).assessment)
        assertEquals(ParisEventTimingAssessment.InvalidMetadata, assess(candidate.copy(link = URI("https://example.org/event"))).assessment)
        assertEquals(ParisEventTimingAssessment.AlreadyStarted, assess(candidate, at = window.start.plusSeconds(1)).assessment)
    }

    private fun assess(
        input: ParisEventOccurrence,
        trip: ItineraryTimeWindow = this.trip,
        bookings: List<FixedBookingWindow> = emptyList(),
        at: Instant = fetched
    ) = assessParisEventPage(ParisEventPage(1, 1, fetched, listOf(input)), trip, bookings, at).single()
}
