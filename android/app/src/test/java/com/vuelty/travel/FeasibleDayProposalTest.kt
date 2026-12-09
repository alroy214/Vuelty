package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class FeasibleDayProposalTest {
    private val day = LocalDate.parse("2026-12-28")
    private val zero = Instant.parse("2026-12-28T00:00:00Z")
    private val travelProof = window(8, 21)
    private val baseline = listOf(route("home", "hotel"))
    private val morning = activity("a", "museum", 10, 11)
    private val afternoon = activity("b", "park", 14, 15)

    @Test
    fun suggestsExactWindowsDeterministicallyThroughAProtectedBooking() {
        val tie = morning.copy(occurrenceId = "z")
        val fixed = listOf(fixed("fixed", "cafe", 12, 13))
        val routes = listOf(route("home", "museum"), route("museum", "cafe"),
            route("cafe", "park"), route("park", "hotel"))
        val candidates = listOf(afternoon, tie, morning)
        val output = FeasibleDayProposal.Proposed(listOf(morning, afternoon), routes)
        assertEquals(output, propose(candidates, routes, fixed))
        assertEquals(output, propose(candidates.reversed(), routes.reversed(), fixed))
    }

    @Test
    fun skipsAnyCandidateWithoutConfirmedOpeningAndAvailability() {
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(
            morning.copy(openingHours = CandidateOpeningHours.Unknown),
            morning.copy(occurrenceId = "b", availableWindows = null),
            morning.copy(occurrenceId = "c", availableWindows = emptyList()),
            morning.copy(occurrenceId = "d", availableWindows = listOf(window(9, 10))),
            morning.copy(occurrenceId = "e", openingHours = CandidateOpeningHours.Known(emptyList()))
        ), baseline + routesForMuseum()))
    }

    @Test
    fun missingReversedExpiredOrTooSlowRouteDoesNotBecomeAnEstimate() {
        val back = route("museum", "hotel")
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(morning), baseline + back))
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(morning),
            baseline + listOf(back, route("museum", "home"))))
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(morning),
            baseline + listOf(back, route("home", "museum", validity = window(8, 9)))))
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(morning),
            baseline + listOf(back, route("home", "museum", minutes = 61))))
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(morning),
            baseline + listOf(back, route("home", "museum", minutes = 0))))
        val withExactInbound = baseline + listOf(back, route("home", "museum", minutes = 60))
        assertEquals(listOf(morning), (propose(listOf(morning), withExactInbound)
            as FeasibleDayProposal.Proposed).activities)
    }

    @Test
    fun fixedOverlapMakesAnActivityIneligibleAndMissingFixedTransferFailsClosed() {
        val occupied = listOf(fixed("fixed", "cafe", 10, 12))
        val routes = baseline + routesForMuseum() + listOf(route("home", "cafe"), route("cafe", "hotel"))
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(morning), routes, occupied))
        assertEquals(FeasibleDayProposal.UnverifiedConnection, propose(listOf(afternoon), baseline, occupied))
    }

    @Test
    fun cannotSilentlyIgnoreCrossBoundaryOrOverlappingProtectedBookings() {
        assertEquals(FeasibleDayProposal.InvalidContext, propose(listOf(morning), baseline,
            listOf(fixed("spans-start", "cafe", 8, 10))))
        assertEquals(FeasibleDayProposal.InvalidContext, propose(listOf(morning), baseline,
            listOf(fixed("one", "cafe", 12, 14), fixed("two", "park", 13, 15))))
    }

    @Test
    fun enforcesCalendarDayAndTripBoundsAndNeverMovesCandidates() {
        val endsNextDay = ProposalAnchor("hotel", zero.plusSeconds(25 * 3600L))
        assertEquals(FeasibleDayProposal.InvalidContext, propose(listOf(morning), baseline, end = endsNextDay))
        assertEquals(FeasibleDayProposal.InvalidContext, propose(listOf(morning), baseline, trip = window(10, 21)))
        assertEquals(FeasibleDayProposal.NoFeasibleActivities, propose(listOf(activity("late", "museum", 19, 21)),
            baseline + routesForMuseum()))
    }

    private fun propose(
        candidates: List<ProposalActivity>,
        routes: List<ProposalRouteEvidence>,
        bookings: List<ProposalFixedBooking> = emptyList(),
        end: ProposalAnchor = ProposalAnchor("hotel", instant(20)),
        trip: ItineraryTimeWindow = window(8, 28)
    ) = proposeFeasibleDay(day, ZoneOffset.UTC, trip, ProposalAnchor("home", instant(9)), end,
        bookings, candidates, routes)

    private fun routesForMuseum() = listOf(route("home", "museum"), route("museum", "hotel"))

    private fun fixed(id: String, place: String, start: Int, end: Int) =
        ProposalFixedBooking(FixedBookingWindow(id, window(start, end)), place)

    private fun activity(id: String, place: String, start: Int, end: Int) =
        ProposalActivity(id, place, window(start, end), "provider:$id",
            CandidateOpeningHours.Known(listOf(travelProof)), listOf(travelProof))

    private fun route(from: String, to: String, minutes: Long = 20, validity: ItineraryTimeWindow = travelProof) =
        ProposalRouteEvidence(from, to, Duration.ofMinutes(minutes), validity, "provider:$from-$to")

    private fun window(from: Int, to: Int) = ItineraryTimeWindow(instant(from), instant(to))
    private fun instant(hour: Int) = zero.plusSeconds(hour * 3600L)
}
