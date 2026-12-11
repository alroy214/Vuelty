package com.vuelty.travel

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialParisGardenHoursTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val now = Instant.parse("2026-12-11T09:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val rows = "Lundi Mardi Mercredi Jeudi Vendredi Samedi Dimanche".split(" ")
        .joinToString("") { "<dt>$it</dt><dd>24/24&nbsp;h</dd>" }
    private fun page(
        alerts: String = "",
        periods: String = "<option>Du 25/10/2026 au 28/02/2027</option>",
        schedule: String = rows,
    ) = "<h1>Jardin Nelson Mandela</h1><p>$alerts</p><h2>Horaires</h2>" +
        "<div>Du 25/10/2026 au 28/02/2027</div><select>$periods</select>" +
        "<dl>$schedule</dl><a>Tableau des horaires des parcs, jardins et bois</a>"

    @Test fun datedHoursForExactDayPassAndDocumentScopedPartialNoticeDoesNotHidePaths() {
        val result = OfficialParisGardenHours(clock) {
            page("L’aire de jeux des petits sera fermée pour travaux du 14 au 18 décembre inclus.")
        }.read(day)
        assertNotNull(result)
        assertEquals("2026-12-10T23:00:00Z", result!!.opening.start.toString())
    }

    @Test fun wholeGardenOrAmbiguousClosureDoesNotBecomeEvidence() {
        for (notice in listOf("Jardin fermé le 11 décembre", "Travaux exceptionnels", "Accès suspendu")) {
            assertNull(OfficialParisGardenHours(clock) { page(notice) }.read(day))
        }
    }

    @Test fun partialOrChangedOpeningTableAndConflictingPeriodsAreRejected() {
        assertNull(OfficialParisGardenHours(clock) { page(schedule = rows.replaceFirst("24/24", "9h-18h")) }.read(day))
        assertNull(OfficialParisGardenHours(clock) { page(
            periods = "<option>Du 01/12/2026 au 31/12/2026</option>", schedule = rows + rows,
        ) }.read(day))
        assertNull(OfficialParisGardenHours(clock) { page(schedule = rows + "<dl>extra hours</dl>") }.read(day))
    }

    @Test fun futureOrPastDaysDoNotContactTheProvider() {
        val client = OfficialParisGardenHours(clock) { error("must not request") }
        assertNull(client.read(day.plusDays(1)))
        assertNull(client.read(day.minusDays(1)))
    }

    @Test fun actualSelectedRevisionUsesOnlySamePlaceWithoutInventingATransfer() {
        val hours = OfficialParisGardenHours(clock) { page() }.read(day)!!
        val trip = Trip("selected", "Paris visit", "Paris", day, day)
        val snapshot = TripTimelineSnapshot(trip, 4, emptyList())
        val context = DayPreviewContext(trip.id, 4, day, parisReviewZone)
        val batch = parisGardenEvidence(hours, context, now, "Garden paths")!!
        assertTrue(batch.walks.isEmpty())
        assertEquals(batch.start.placeId, batch.end.placeId)
        val workspace = CalendarWorkspace(trip, CalendarSnapshot(4, emptyList()), emptyList())
        val actual = selectedTripParisDayReview(trip.id, workspace, day, parisReviewZone, snapshot, batch, now)
        assertTrue(actual.presentation is ItineraryPresentation.Ready)
        val blocked = selectedTripParisDayReview(
            trip.id, workspace.copy(calendar = CalendarSnapshot(5, emptyList())),
            day, parisReviewZone, snapshot, batch, now,
        )
        assertTrue(blocked.presentation !is ItineraryPresentation.Ready)
        assertNull(parisGardenEvidence(hours, context, now.plusSeconds(601), "Garden paths"))
    }

    @Test fun unknownCalendarTimingStillBlocksProposal() {
        val hours = OfficialParisGardenHours(clock) { page() }.read(day)!!
        val trip = Trip("selected", "Paris visit", "Paris", day, day)
        val event = Event(title = "Existing plan", date = day, start = java.time.LocalTime.NOON,
            end = null, category = Category.OTHER, locked = true)
        val snapshot = TripTimelineSnapshot(trip, 4, listOf(TripTimelineEntry(event, TravelIntervalStorage.Read.Legacy)))
        val context = DayPreviewContext(trip.id, 4, day, parisReviewZone)
        val batch = parisGardenEvidence(hours, context, now, "Garden paths")!!
        val workspace = CalendarWorkspace(trip, CalendarSnapshot(4, listOf(event)), emptyList())
        val actual = selectedTripParisDayReview(trip.id, workspace, day, parisReviewZone, snapshot, batch, now)
        assertEquals(ItineraryPresentation.Unavailable(ItineraryPresentation.Reason.BOOKING_TIME_UNKNOWN), actual.presentation)
    }

    @Test fun selectedDurationChangesRealProposalAndLongerVisitCanBeBlocked() {
        val hours = OfficialParisGardenHours(clock) { page() }.read(day)!!
        val trip = Trip("selected", "Paris visit", "Paris", day, day)
        val context = DayPreviewContext(trip.id, 4, day, parisReviewZone)
        val event = Event(title = "Confirmed stop", date = day, start = java.time.LocalTime.of(10, 40),
            end = java.time.LocalTime.of(11, 0), category = Category.OTHER, locked = true)
        val interval = TravelInterval(
            TravelEndpoint.resolve(day.atTime(event.start), parisReviewZone),
            TravelEndpoint.resolve(day.atTime(event.end!!), parisReviewZone),
        )
        val snapshot = TripTimelineSnapshot(trip, 4, listOf(
            TripTimelineEntry(event, TravelIntervalStorage.Read.Resolved(interval)),
        ))
        val workspace = CalendarWorkspace(trip, CalendarSnapshot(4, listOf(event)), emptyList())
        fun read(length: ParisGardenVisitLength): ItineraryPresentation {
            val batch = parisGardenEvidence(hours, context, now, "Garden paths", length)!!
            return selectedTripParisDayReview(trip.id, workspace, day, parisReviewZone, snapshot, batch, now).presentation
        }
        val shorter = read(ParisGardenVisitLength.SHORT) as ItineraryPresentation.Ready
        val standard = read(ParisGardenVisitLength.STANDARD) as ItineraryPresentation.Ready
        val shortVisit = ReviewedGardenVisit.from(shorter, now, now)!!
        val standardVisit = ReviewedGardenVisit.from(standard, now, now)!!
        assertEquals(shortVisit.timing.start, standardVisit.timing.start)
        assertEquals(15L, shortVisit.timing.duration.toMinutes())
        assertEquals(30L, standardVisit.timing.duration.toMinutes())
        assertTrue(read(ParisGardenVisitLength.EXTENDED) !is ItineraryPresentation.Ready)
        assertEquals(listOf(event), workspace.calendar.events)
        val clipped = hours.copy(opening = ItineraryTimeWindow(hours.opening.start, interval.start.instant))
        assertNull(parisGardenEvidence(clipped, context, now, "Garden paths", ParisGardenVisitLength.EXTENDED))
    }

    @Test fun gardenVisitNeverSlidesOutsideTheExplicitGap() {
        val hours = OfficialParisGardenHours(clock) { page() }.read(day)!!
        val context = DayPreviewContext("selected", 4, day, parisReviewZone)
        val exact = ItineraryTimeWindow(now.plusSeconds(900), now.plusSeconds(2700))
        val fit = parisGardenEvidence(hours, context, now, "Garden paths", within = exact)!!
        assertEquals(exact, fit.visits.single().proposedWindow)
        val tooEarly = ItineraryTimeWindow(now, now.plusSeconds(1800))
        assertNull(parisGardenEvidence(hours, context, now, "Garden paths", within = tooEarly))
        val tooShort = ItineraryTimeWindow(exact.start, exact.endExclusive.minusSeconds(1))
        assertNull(parisGardenEvidence(hours, context, now, "Garden paths", within = tooShort))
    }

    @Test fun signedOffPilotScopeRequiresExplicitFranceAndMatchingDay() {
        val trip = Trip("selected", "Paris in title alone is not sufficient", "Paris, France", day, day.plusDays(1))
        assertEquals(ParisTripEvidenceScope.ELIGIBLE, parisTripEvidenceScope(trip, day, now))
        assertEquals(ParisTripEvidenceScope.ELIGIBLE,
            parisTripEvidenceScope(trip.copy(destinations = "  PARIS FRANCE "), day, now))
        for (destination in listOf("Paris", "Paris, Texas", "Madrid", "London / Paris, France", "")) {
            assertEquals(ParisTripEvidenceScope.UNSUPPORTED_DESTINATION,
                parisTripEvidenceScope(trip.copy(destinations = destination), day, now))
        }
        assertEquals(ParisTripEvidenceScope.UNSUPPORTED_DESTINATION,
            parisTripEvidenceScope(trip.copy(demo = true), day, now))
        assertEquals(ParisTripEvidenceScope.UNSUPPORTED_DAY, parisTripEvidenceScope(trip, day.plusDays(1), now))
        assertEquals(ParisTripEvidenceScope.UNSUPPORTED_DAY,
            parisTripEvidenceScope(trip.copy(start = day.plusDays(1)), day, now))
    }
}
