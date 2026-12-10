package com.vuelty.travel

import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class DayItineraryPresentationTest {
    private val date = LocalDate.of(2026, 10, 25)
    private val zone = ZoneId.of("Europe/Paris")
    private val day = DayPreviewContext("trip-a", 8, date, zone)
    private val firstHour = date.atTime(2, 30).atZone(zone).withEarlierOffsetAtOverlap()
    private val secondHour = firstHour.withLaterOffsetAtOverlap()
    private val slot = ItineraryTimeWindow(firstHour.toInstant(), secondHour.toInstant())
    private val activity = ProposalActivity(
        "occurrence",
        "place",
        slot,
        "test-activity-source",
        CandidateOpeningHours.Known(listOf(slot)),
        listOf(slot),
        ProposalAdmission.WALK_IN_NOT_GUARANTEED,
    )
    private val route = ProposalRouteEvidence("from", "place", Duration.ofMinutes(5), slot, "test-route-source")
    private val proposal = FeasibleDayProposal.Proposed(listOf(activity), listOf(route))

    @Test fun readyKeepsBothOffsetsAndDoesNotTurnWalkInIntoAReservation() {
        val request = completed(TripDayProposal.Preview(RevisionBoundDayPreview.create(day, proposal)))
        val ready = presentDayItinerary(day, request) as ItineraryPresentation.Ready
        val stop = ready.stops.single()
        assertEquals("Test destination", stop.name)
        assertEquals(ProposalAdmission.WALK_IN_NOT_GUARANTEED, stop.activity.admission)
        assertEquals(firstHour, stop.activity.startsAt)
        assertEquals(secondHour, stop.activity.endsAt)
    }

    @Test fun staleRequestDiscardsLoadingAndReadyForAnyDifferentCalendarScope() {
        val ready = completed(TripDayProposal.Preview(RevisionBoundDayPreview.create(day, proposal)))
        val loading = ItineraryPreviewRequest.Loading(day)
        val changed = listOf(day.copy(revision=9), day.copy(tripId="trip-b"),
            day.copy(date=date.plusDays(1)), day.copy(zone=ZoneOffset.UTC))
        for (current in changed) {
            assertEquals(ItineraryPresentation.Stale, presentDayItinerary(current, loading))
            assertEquals(ItineraryPresentation.Stale, presentDayItinerary(current, ready))
        }
        assertEquals(ItineraryPresentation.Loading, presentDayItinerary(day, loading))
    }

    @Test fun requestCannotRelabelAnOlderCompletedProposalAsCurrent() {
        val oldPreview = RevisionBoundDayPreview.create(day.copy(revision=7), proposal)
        assertEquals(ItineraryPresentation.Stale,
            presentDayItinerary(day, completed(TripDayProposal.Preview(oldPreview))))
    }

    @Test fun unknownRoutesAndBookingsStayDistinctFromNoVerifiedActivities() {
        fun render(result: FeasibleDayProposal) = presentDayItinerary(day,
            completed(TripDayProposal.Preview(RevisionBoundDayPreview.create(day, result))))
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.ROUTE_UNKNOWN),
            render(FeasibleDayProposal.UnverifiedConnection))
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.NO_VERIFIED_ACTIVITIES),
            render(FeasibleDayProposal.NoFeasibleActivities))
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.BOOKING_TIME_UNKNOWN),
            presentDayItinerary(day, completed(TripDayProposal.ExistingTimingUnverified(listOf("hidden-id")))))
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.BOOKING_PLACE_UNKNOWN),
            presentDayItinerary(day, completed(TripDayProposal.ExistingPlacesUnverified(listOf("hidden-id")))))
    }

    private fun completed(result: TripDayProposal) =
        ItineraryPreviewRequest.Complete(day, result, mapOf("occurrence" to " Test destination "))
}
