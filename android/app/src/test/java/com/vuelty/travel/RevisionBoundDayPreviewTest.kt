package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class RevisionBoundDayPreviewTest {
    private val day = LocalDate.parse("2026-10-25")
    private val context = DayPreviewContext("trip-a", 7, day, ZoneId.of("Europe/Paris"))
    private val start = Instant.parse("2026-10-25T00:30:00Z")
    private val end = Instant.parse("2026-10-25T01:30:00Z")
    private val window = ItineraryTimeWindow(start, end)
    private val activity = ProposalActivity(
        "occurrence-1", "venue-3", window, "https://www.paris.fr/evenements/test-3",
        CandidateOpeningHours.Known(listOf(window)), listOf(window)
    )
    private val route = ProposalRouteEvidence(
        "home-1", "venue-3", Duration.ofSeconds(11), window, "verified-route:1"
    )
    private val proposal = FeasibleDayProposal.Proposed(listOf(activity), listOf(route))

    @Test
    fun preservesSourceAndExactTimesAcrossTheRepeatedLocalHour() {
        val ready = RevisionBoundDayPreview.create(context, proposal).read(context) as DayPreviewState.Ready
        val shown = ready.activities.single()
        assertEquals(context, ready.context)
        assertEquals(activity.occurrenceId, shown.occurrenceId)
        assertEquals(activity.placeId, shown.placeId)
        assertEquals(activity.sourceRef, shown.sourceRef)
        assertEquals(shown.startsAt.toLocalDateTime(), shown.endsAt.toLocalDateTime())
        assertEquals(ZoneOffset.ofHours(2), shown.startsAt.offset)
        assertEquals(ZoneOffset.ofHours(1), shown.endsAt.offset)
        assertEquals(start, shown.startsAt.toInstant())
        assertEquals(end, shown.endsAt.toInstant())
        assertEquals(listOf(route), ready.connections)
    }

    @Test
    fun snapshotMismatchNeverShowsPreviewContents() {
        val preview = RevisionBoundDayPreview.create(context, proposal)
        assertEquals(DayPreviewState.WrongTrip, preview.read(context.copy(tripId = "trip-b")))
        assertEquals(DayPreviewState.StaleRevision, preview.read(context.copy(revision = 6)))
        assertEquals(DayPreviewState.StaleRevision, preview.read(context.copy(revision = 8)))
        assertEquals(DayPreviewState.ScopeChanged, preview.read(context.copy(date = day.plusDays(1))))
        assertEquals(DayPreviewState.ScopeChanged, preview.read(context.copy(zone = ZoneOffset.UTC)))
        assertEquals(DayPreviewState.TripSnapshotMissing, preview.read(null))
    }

    @Test
    fun unknownAbsentAndInvalidAreNotReportedAsAFirmNegative() {
        assertEquals(DayPreviewState.PlannerInformationMissing, state(null))
        assertEquals(DayPreviewState.TransferUnknown, state(FeasibleDayProposal.UnverifiedConnection))
        assertEquals(DayPreviewState.InvalidContext, state(FeasibleDayProposal.InvalidContext))
        assertEquals(DayPreviewState.NoVerifiedActivities, state(FeasibleDayProposal.NoFeasibleActivities))
    }

    @Test
    fun missingSourceOrEvidenceDoesNotCreateAReadyPreview() {
        assertEquals(DayPreviewState.PlannerInformationMissing, state(proposal.copy(activities = emptyList())))
        assertEquals(DayPreviewState.PlannerInformationMissing, state(proposal.copy(connections = emptyList())))
        assertEquals(DayPreviewState.PlannerInformationMissing,
            state(proposal.copy(activities = listOf(activity.copy(sourceRef = " ")))))
        assertEquals(DayPreviewState.PlannerInformationMissing,
            state(proposal.copy(connections = listOf(route.copy(sourceRef = "")))))
    }

    @Test
    fun refusesContentOnADifferentDateInsteadOfRetimingIt() {
        val tomorrow = context.copy(date = day.plusDays(1))
        assertEquals(DayPreviewState.InvalidContext, RevisionBoundDayPreview.create(tomorrow, proposal).read(tomorrow))
    }

    @Test
    fun laterInputMutationCannotChangeTheCapturedPreview() {
        val sourceActivities = mutableListOf(activity)
        val sourceConnections = mutableListOf(route)
        val preview = RevisionBoundDayPreview.create(
            context, FeasibleDayProposal.Proposed(sourceActivities, sourceConnections)
        )
        sourceActivities.clear()
        sourceConnections.clear()
        val ready = preview.read(context) as DayPreviewState.Ready
        assertEquals(listOf(activity.occurrenceId), ready.activities.map { it.occurrenceId })
        assertEquals(listOf(route), ready.connections)
    }

    private fun state(result: FeasibleDayProposal?) = RevisionBoundDayPreview.create(context, result).read(context)
}
