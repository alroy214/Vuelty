package com.vuelty.travel

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripDayProposalTest {
    private val day = LocalDate.parse("2026-12-10")
    private val zone = ZoneId.of("Europe/Paris")
    private val trip = Trip(
        id = "test-trip",
        title = "Test trip",
        destinations = "Paris",
        start = day.minusDays(2),
        end = day.plusDays(4)
    )
    private val context = DayPreviewContext(trip.id, 3, day, zone)
    private val bounds = window(8, 20)
    private val visit = ProposalActivity(
        "visit", "museum", window(14, 15), "fixture:visit",
        CandidateOpeningHours.Known(listOf(bounds)), listOf(bounds),
        ProposalAdmission.WALK_IN_NOT_GUARANTEED
    )
    private val inputs = ScopedDayInputs(
        context, ProposalAnchor("start", instant(9)), ProposalAnchor("end", instant(18)),
        emptyMap(), listOf(visit), listOf(route("start", "museum"), route("museum", "end"))
    )

    @Test fun suppliesReadOnlyPreviewAndRetainsAdmissionCaveat() {
        val preview = (build() as TripDayProposal.Preview).preview
        val ready = preview.read(context) as DayPreviewState.Ready
        assertEquals(ProposalAdmission.WALK_IN_NOT_GUARANTEED, ready.activities.single().admission)
        assertEquals("fixture:visit", ready.activities.single().sourceRef)
        assertEquals(instant(14), ready.activities.single().startsAt.toInstant())
        assertEquals(DayPreviewState.StaleRevision, preview.read(context.copy(revision = 4)))
    }

    @Test fun rejectsMissingDemoWrongTripRevisionDayAndZone() {
        assertEquals(TripDayProposal.MissingSnapshot, previewTripDay(null, day, zone, inputs))
        assertEquals(TripDayProposal.UnsupportedDay, build(trip = trip.copy(demo = true)))
        assertEquals(TripDayProposal.ChangedScope, build(trip = trip.copy(id = "other")))
        assertEquals(TripDayProposal.ChangedScope, previewTripDay(TripTimelineSnapshot(trip, 4, emptyList()), day, zone, inputs))
        assertEquals(TripDayProposal.ChangedScope, previewTripDay(TripTimelineSnapshot(trip, 3, emptyList()), day.plusDays(1), zone, inputs))
        assertEquals(TripDayProposal.ChangedScope, previewTripDay(TripTimelineSnapshot(trip, 3, emptyList()), day, ZoneId.of("UTC"), inputs))
    }

    @Test fun doesNotGuessZoneOrIgnoreUnverifiedEvents() {
        assertEquals(
            TripDayProposal.ExistingTimingUnverified(listOf("bad", "legacy")),
            build(entries = listOf(
                TripTimelineEntry(event("legacy", day.minusDays(1)), TravelIntervalStorage.Read.Legacy),
                TripTimelineEntry(event("bad"), TravelIntervalStorage.Read.Invalid),
                TripTimelineEntry(event("distant", day.plusDays(3)), TravelIntervalStorage.Read.Legacy)
            ))
        )
    }

    @Test fun requiresConfirmedPlacesAndChecksBothEndsOfATravelBooking() {
        val entries = listOf(resolved("train", 11, 13))
        assertEquals(TripDayProposal.ExistingPlacesUnverified(listOf("train")), build(entries = entries))
        val places = mapOf("train" to ScheduledPlaceIds("station-a", "station-b"))
        val connections = listOf(route("start", "station-a"), route("station-b", "museum"), route("museum", "end"))
        val ready = (build(entries = entries, supplied = inputs.copy(existingPlaces = places, routes = connections))
            as TripDayProposal.Preview).preview.read(context) as DayPreviewState.Ready
        assertEquals(connections, ready.connections)
        val wrongEndpoint = connections.toMutableList().apply { this[1] = route("station-a", "museum") }
        val rejected = (build(entries = entries, supplied = inputs.copy(existingPlaces = places, routes = wrongEndpoint))
            as TripDayProposal.Preview).preview.read(context)
        assertEquals(DayPreviewState.TransferUnknown, rejected)
    }

    @Test fun retainsOrdinaryEventsAndRejectsOverlap() {
        val entries = listOf(resolved("lunch", 13, 15, locked = false))
        val places = mapOf("lunch" to ScheduledPlaceIds("cafe"))
        val connections = inputs.routes + listOf(route("start", "cafe"), route("cafe", "end"))
        val result = (build(entries = entries, supplied = inputs.copy(existingPlaces = places, routes = connections))
            as TripDayProposal.Preview).preview.read(context)
        assertEquals(DayPreviewState.NoVerifiedActivities, result)
        assertTrue(entries.none { it.event.locked })
    }

    private fun build(
        trip: Trip = this.trip,
        entries: List<TripTimelineEntry> = emptyList(),
        supplied: ScopedDayInputs = inputs
    ) = previewTripDay(TripTimelineSnapshot(trip, 3, entries), day, zone, supplied)

    private fun event(id: String, date: LocalDate = day) =
        Event(id, id, date, LocalTime.of(11, 0), LocalTime.of(13, 0), Category.TRANSIT, locked = true)

    private fun resolved(id: String, start: Int, end: Int, locked: Boolean = true): TripTimelineEntry {
        fun endpoint(hour: Int) = TravelEndpoint.resolve(LocalDateTime.of(day, LocalTime.of(hour, 0)), zone)
        val event = event(id).copy(start = LocalTime.of(start, 0), end = LocalTime.of(end, 0), locked = locked)
        return TripTimelineEntry(event, TravelIntervalStorage.Read.Resolved(TravelInterval(endpoint(start), endpoint(end))))
    }

    private fun instant(hour: Int) = day.atTime(hour, 0).atZone(zone).toInstant()
    private fun window(start: Int, end: Int) = ItineraryTimeWindow(instant(start), instant(end))
    private fun route(from: String, to: String) =
        ProposalRouteEvidence(from, to, Duration.ofMinutes(20), bounds, "fixture:$from-$to")
}
