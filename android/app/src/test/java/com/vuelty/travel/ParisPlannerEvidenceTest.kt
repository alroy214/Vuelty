package com.vuelty.travel

import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParisPlannerEvidenceTest {
    private val context = DayPreviewContext("trip", 2, LocalDate.parse("2026-12-10"), ZoneId.of("Europe/Paris"))
    private val now = Instant.parse("2026-12-10T08:00:00Z")
    private val collected = Instant.parse("2026-12-09T18:36:47Z")
    private val nelson = ParisAccessAnchor("paris:nelson:au-sauval", IgnRoutePoint(2.342577, 48.862258),
        URI("https://data.geopf.fr/wms-r?BBOX=2.3417,48.8616,2.3445,48.8642"))
    private val tuileries = ParisAccessAnchor("paris:tuileries:rivoli", IgnRoutePoint(2.330183, 48.864231),
        URI("https://data.geopf.fr/wms-r?BBOX=2.3293,48.8637,2.3313,48.8654"))
    private val request = URI("https://data.geopf.fr/navigation/itineraire?resource=bdtopo-osrm" +
        "&start=2.342577,48.862258&end=2.330183,48.864231&profile=pedestrian&optimization=fastest" +
        "&geometryFormat=geojson&getSteps=false&crs=EPSG:4326&distanceUnit=meter&timeUnit=second")
    private val visit = ParisVisitEvidence(context.date, "tuileries:walk-in", tuileries.placeId,
        interval("06:30", "18:30"), interval("06:30", "18:00"),
        URI("https://www.louvre.fr/visiter/horaires-tarifs"), collected)

    @Test
    fun mapsOfficialEntryToWalkInWithoutClaimingReservationOrGeneratingAWindow() {
        val provided = interval("11:00", "12:00")
        val evidence = checkNotNull(visit.plannerVisit(context, provided, now))
        assertEquals(provided, evidence.input.window)
        assertEquals(ProposalAdmission.WALK_IN_NOT_GUARANTEED, evidence.input.admission)
        assertEquals(visit.officialSource.toString(), evidence.input.sourceRef)
        assertEquals(visit, evidence.provenance)
    }

    @Test
    fun refusesUnknownPublicEntryWrongDayExpiredAndAfterClearing() {
        assertNull(visit.copy(walkIn = null).plannerVisit(context, interval("11:00", "12:00"), now))
        assertNull(visit.plannerVisit(context, interval("17:30", "18:15"), now))
        assertNull(visit.plannerVisit(context.copy(date = context.date.plusDays(1)), interval("11:00", "12:00"), now))
        assertNull(visit.copy(checkedAt = now.minusSeconds(86_400)).plannerVisit(context, interval("11:00", "12:00"), now))
        assertNull(visit.copy(checkedAt = now.plusSeconds(1)).plannerVisit(context, interval("11:00", "12:00"), now))
        assertNull(visit.plannerVisit(context.copy(zone = ZoneOffset.UTC), interval("11:00", "12:00"), now))
    }

    @Test
    fun actualIgnAdapterAndEvidenceAdapterKeepDirectionAgeAndProvenance() {
        val leg = recordedWalk()
        val accepted = checkNotNull(leg.plannerWalk(context, now))
        assertEquals(nelson.placeId, accepted.input.from)
        assertEquals(tuileries.placeId, accepted.input.to)
        assertEquals(Duration.ofMillis(1_075_300), accepted.input.travelDuration)
        assertEquals(interval("09:00", "12:00"), accepted.input.validDuring)
        assertEquals(request.toString(), accepted.input.sourceRef)
        assertEquals(leg, accepted.provenance)
        assertNull(leg.copy(from = tuileries, to = nelson).plannerWalk(context, now))
        assertNull(leg.copy(endpointContinuityVerified = false).plannerWalk(context, now))
        assertNull(leg.copy(result = IgnWalkingRouteResult.EndpointGap(32.0, 2.0)).plannerWalk(context, now))
        assertNull(leg.copy(result = IgnWalkingRouteResult.Unavailable).plannerWalk(context, now))
        assertNull(leg.copy(validDuring = interval("08:00", "08:05")).plannerWalk(context, now))
        assertNull(leg.plannerWalk(context, collected.plus(Duration.ofHours(24))))
    }

    @Test
    fun routeValidityIsClippedToTheExplicitEvidenceFreshnessDeadline() {
        val leg = recordedWalk().copy(validDuring = interval("09:00", "20:00"))
        val accepted = checkNotNull(leg.plannerWalk(context, now))
        assertEquals(collected.plus(Duration.ofHours(24)), accepted.input.validDuring.endExclusive)
    }

    @Test
    fun publicEvidenceReachesPresentationButCannotSurviveANewTripRevision() {
        val first = ParisVisitEvidence(context.date, "nelson:walk-in", nelson.placeId,
            interval("08:00", "18:00"), interval("08:00", "18:00"),
            URI("https://www.paris.fr/lieux/jardin-nelson-mandela-1765"), collected)
        val firstActivity = checkNotNull(first.plannerVisit(context, interval("09:00", "10:00"), now))
        val secondActivity = checkNotNull(visit.plannerVisit(context, interval("11:00", "12:00"), now))
        val leg = checkNotNull(recordedWalk().plannerWalk(context, now)).input
        val trip = Trip(context.tripId, "Paris", "Paris", context.date, context.date)
        val snapshot = TripTimelineSnapshot(trip, context.revision, emptyList())
        val sameStart = ProposalRouteEvidence(nelson.placeId, nelson.placeId, Duration.ZERO,
            interval("08:00", "18:00"), first.officialSource.toString())
        val sameEnd = ProposalRouteEvidence(tuileries.placeId, tuileries.placeId, Duration.ZERO,
            interval("08:00", "18:00"), visit.officialSource.toString())
        val supplied = ScopedDayInputs(
            context, ProposalAnchor(nelson.placeId, interval("09:00", "10:00").start),
            ProposalAnchor(tuileries.placeId, interval("12:00", "13:00").start), emptyMap(),
            listOf(firstActivity.input, secondActivity.input), listOf(sameStart, leg, sameEnd)
        )
        val names = mapOf(first.occurrenceId to "Jardin Nelson Mandela", visit.occurrenceId to "Tuileries")
        fun present(inputs: ScopedDayInputs) = ItineraryPreviewRequest.Complete(
            context, previewTripDay(snapshot, context.date, context.zone, inputs), names
        )

        val complete = present(supplied)
        val ready = presentDayItinerary(context, complete) as ItineraryPresentation.Ready
        assertEquals(listOf("Jardin Nelson Mandela", "Tuileries"), ready.stops.map { it.name })
        assertEquals(listOf(first.officialSource.toString(), visit.officialSource.toString()),
            ready.stops.map { it.activity.sourceRef })
        assertEquals(List(2) { ProposalAdmission.WALK_IN_NOT_GUARANTEED },
            ready.stops.map { it.activity.admission })
        assertEquals(ItineraryPresentation.Stale, presentDayItinerary(context.copy(revision = 3), complete))
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.ROUTE_UNKNOWN),
            presentDayItinerary(context, present(supplied.copy(routes = listOf(sameStart, sameEnd)))))
    }

    @Test
    fun callerBatchUsesOnlyReviewedCurrentEvidenceAndNeverInventsAConnection() {
        val (snapshot, batch) = callerFixture()
        fun result(evidence: ReviewedParisEvidenceBatch?) =
            presentDayItinerary(context, reviewParisDayRequest(snapshot, context, evidence, now))
        val ready = result(batch) as ItineraryPresentation.Ready
        assertEquals(listOf("Jardin Nelson Mandela", "Tuileries"), ready.stops.map { it.name })
        assertEquals(List(2) { ProposalAdmission.WALK_IN_NOT_GUARANTEED }, ready.stops.map { it.activity.admission })
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING), result(null))
        val unavailable = result(batch.copy(walks = emptyList())) as ItineraryPresentation.Unavailable
        assertEquals(ItineraryPresentation.Reason.ROUTE_UNKNOWN, unavailable.reason)
        assertEquals(listOf(
            SourcedVisit("Jardin Nelson Mandela", batch.visits.first().evidence.officialSource),
            SourcedVisit("Tuileries", visit.officialSource),
        ), unavailable.sourcedVisits)
        val unreviewedWalk = recordedWalk().copy(endpointContinuityVerified = false)
        assertEquals(unavailable, result(batch.copy(walks = listOf(unreviewedWalk))))
        val blocked = checkNotNull(reviewParisDayRequest(snapshot, context, batch.copy(walks = emptyList()), now))
        assertEquals(ItineraryPresentation.Stale, presentDayItinerary(context.copy(revision = 3), blocked))
    }

    @Test
    fun callerBatchRejectsStaleDaysAndDuplicateVisits() {
        val (snapshot, batch) = callerFixture()
        assertNull(reviewParisDayRequest(snapshot.copy(revision = 3), context, batch, now))
        assertNull(reviewParisDayRequest(snapshot, context.copy(date = context.date.plusDays(1)), batch, now))
        assertNull(reviewParisDayRequest(snapshot, context, batch, now.plusSeconds(86_400)))
        assertNull(reviewParisDayRequest(snapshot, context, batch.copy(visits = batch.visits + batch.visits.first()), now))
    }

    @Test
    fun callerBatchDoesNotDismissAnExistingBookingWithoutResolvedTiming() {
        val (snapshot, batch) = callerFixture()
        val booking = Event(
            id = "fixed-train", title = "Train", date = context.date, start = java.time.LocalTime.of(10, 15),
            end = java.time.LocalTime.of(10, 35), category = Category.TRANSIT, locked = true
        )
        val current = snapshot.copy(entries = listOf(TripTimelineEntry(booking, TravelIntervalStorage.Read.Legacy)))
        val reviewed = checkNotNull(reviewParisDayRequest(current, context, batch, now))
        assertEquals(TripDayProposal.ExistingTimingUnverified(listOf(booking.id)), reviewed.proposal)
        assertEquals(listOf(booking), current.entries.map { it.event })
    }

    @Test
    fun selectedDayReviewJoinsRecordedEvidenceOnlyToMatchingRoomSelection() {
        val (snapshot, batch) = callerFixture()
        val workspace = CalendarWorkspace(
            snapshot.trip, CalendarSnapshot(snapshot.revision, emptyList()), emptyList()
        )
        fun review(
            data: CalendarWorkspace = workspace,
            timeline: TripTimelineSnapshot? = snapshot,
            zone: ZoneId? = context.zone,
            selectedTripId: String = snapshot.trip.id,
            date: LocalDate = context.date,
        ) = selectedTripParisDayReview(selectedTripId, data, date, zone, timeline, batch, now)

        val ready = review()
        assertEquals(SelectedTripDay(snapshot.trip.title, context.date), ready.day)
        assertEquals(listOf("Jardin Nelson Mandela", "Tuileries"),
            (ready.presentation as ItineraryPresentation.Ready).stops.map { it.name })

        val missing = ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING)
        assertEquals(missing, review(zone = null).presentation)
        assertEquals(missing, review(zone = ZoneOffset.UTC).presentation)
        assertEquals(missing, review(timeline = null).presentation)
        assertEquals(missing, review(timeline = snapshot.copy(revision = snapshot.revision + 1)).presentation)
        assertEquals(missing, review(timeline = snapshot.copy(trip = snapshot.trip.copy(title = "Other"))).presentation)
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.CURRENT_DAY_MISSING),
            review(selectedTripId = "other-trip").presentation)
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.UNSUPPORTED_DAY),
            review(date = context.date.plusDays(1)).presentation)
    }

    private fun callerFixture(): Pair<TripTimelineSnapshot, ReviewedParisEvidenceBatch> {
        val first = ParisVisitEvidence(context.date, "nelson:walk-in", nelson.placeId,
            interval("08:00", "18:00"), interval("08:00", "18:00"),
            URI("https://www.paris.fr/lieux/jardin-nelson-mandela-1765"), collected)
        val day = TripTimelineSnapshot(Trip(context.tripId, "Paris", "Paris", context.date, context.date),
            context.revision, emptyList())
        return day to ReviewedParisEvidenceBatch(
            context, ProposalAnchor(nelson.placeId, interval("09:00", "10:00").start),
            ProposalAnchor(tuileries.placeId, interval("12:00", "13:00").start), emptyMap(),
            listOf(ReviewedParisVisit(first, interval("09:00", "10:00"), "Jardin Nelson Mandela"),
                ReviewedParisVisit(visit, interval("11:00", "12:00"), "Tuileries")),
            listOf(recordedWalk())
        )
    }

    private fun recordedWalk(): ParisWalkEvidence {
        val adapter = IgnWalkingRouteAdapter(Clock.fixed(collected, ZoneOffset.UTC), IgnRouteRequestGate()) {
            assertEquals(request, it)
            // Reduced geometry fixture: actual first/last provider positions and two observed links.
            IgnRouteHttpResponse(200, """
                {"resource":"bdtopo-osrm","resourceVersion":"2026-12-09","profile":"pedestrian",
                 "crs":"EPSG:4326","distanceUnit":"meter","timeUnit":"second","distance":1081.1,
                 "duration":1075.3,"geometry":{"type":"LineString","coordinates":[
                 [2.342493,48.862278],[2.342488,48.862269],[2.330249,48.864192],[2.330172,48.864217]]}}
            """.trimIndent())
        }
        return ParisWalkEvidence(nelson, tuileries, adapter.route(nelson.point, tuileries.point), request,
            interval("09:00", "12:00"), true)
    }

    private fun interval(from: String, to: String) =
        ItineraryTimeWindow(Instant.parse("2026-12-10T$from:00Z"), Instant.parse("2026-12-10T$to:00Z"))
}
