package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ParisTwoStopFeasibilityTest {
    private val date = LocalDate.of(2026, 12, 11)
    private val checked = Instant.parse("2026-12-11T09:00:00Z")
    private val scope = DayPreviewContext("test-trip", 5, date, parisReviewZone)
    private val start = checked.plusSeconds(300).atZone(parisReviewZone)
    private val visit = ReviewedGardenVisit.from(
        ItineraryPresentation.Ready(scope, listOf(ItineraryPresentation.Stop("Garden", DayPreviewActivity(
            parisGardenOccurrenceId, parisGardenPlaceId, parisGardenSource.toString(), start, start.plusMinutes(30),
            ProposalAdmission.WALK_IN_NOT_GUARANTEED,
        )))), checked, checked,
    )!!
    private val route = ParisDirectedWalkReview(scope, checked, 1081.1, 1075.3, date.minusDays(1),
        java.net.URI("https://data.geopf.fr/navigation/itineraire"))
    private val html = """
        <h2>Informations pratiques</h2>
        <p>Les horaires du jardin des Tuileries changent selon les saisons.</p>
        <h3>Jardin des Tuileries</h3>
        <span>7h30</span> à <span>19h30</span><p>Janvier, février, mars, novembre, décembre</p>
        <span>7h00</span> à <span>21h00</span><p>Avril, mai, septembre, octobre</p>
        <span>7h00</span> à <span>23h00</span><p>Juin, Juillet, Août</p>
        <h3>Tarifs d'entrée</h3>
        <p>Évacuation du jardin : 30 min avant la fermeture</p>
        <p>À l’entrée rue de Rivoli, face à la rue du 29 juillet.</p>
        <h2>Activités pour les enfants</h2>
    """.trimIndent()
    private val hours = parseTuileriesSeasonalHours(html, date, checked)!!
    private val trip = Trip(id = "test-trip", title = "Disposable", destinations = "Paris", start = date, end = date)

    private fun check(entries: List<TripTimelineEntry> = emptyList(), clock: Instant = checked,
        selected: DayPreviewContext = scope, opening: TuileriesSeasonalHours = hours,
        evidence: ParisDirectedWalkReview = route,
    ) = provisionalTwoStopFeasibility(selected, TripTimelineSnapshot(trip, 5, entries), visit, evidence, opening, clock)

    @Test fun includesFullRoundingUpOfIgnWalkAndBothVisitWindows() {
        val result = check()!!
        assertEquals("2026-12-11T09:35:00Z", result.walk.start.toString())
        assertEquals("2026-12-11T09:53:00Z", result.secondVisit.start.toString())
        assertEquals("2026-12-11T10:23:00Z", result.secondVisit.endExclusive.toString())
        assertEquals(start.toInstant(), result.expiresAt)
    }

    @Test fun rejectsBookingWhichTouchesOnlyTheTransferButAllowsAdjacency() {
        val event = Event(id = "bound", title = "Synthetic booking", date = date,
            start = LocalTime.of(10, 37), end = LocalTime.of(10, 50), category = Category.SIGHTSEEING, locked = true)
        fun window(from: LocalTime, to: LocalTime) = TravelIntervalStorage.Read.Resolved(TravelInterval(
            TravelEndpoint.resolve(date.atTime(from), parisReviewZone),
            TravelEndpoint.resolve(date.atTime(to), parisReviewZone),
        ))
        assertNull(check(listOf(TripTimelineEntry(event, window(event.start, event.end!!)))))
        assertNull(check(listOf(TripTimelineEntry(event, TravelIntervalStorage.Read.Legacy))))
        assertNotNull(check(listOf(TripTimelineEntry(event, window(LocalTime.of(11, 23), LocalTime.NOON)))))
    }

    @Test fun rejectsWrongDayStaleScopeWrongRouteAndUnfitGroundsWindow() {
        assertNull(check(clock = start.toInstant()))
        assertNull(check(selected = scope.copy(revision = 6)))
        assertNull(check(evidence = route.copy(scope = scope.copy(date = date.plusDays(1)))))
        assertNull(check(opening = hours.copy(date = date.plusDays(1))))
        assertNull(check(opening = hours.copy(groundsWindow = ItineraryTimeWindow(
            hours.groundsWindow.start, Instant.parse("2026-12-11T10:22:59Z"),
        ))))
    }

    @Test fun readsCurrentPublishedSeasonButRejectsChangedMissingOrAmbiguousData() {
        assertEquals("2026-12-11T06:30:00Z", hours.groundsWindow.start.toString())
        assertEquals("2026-12-11T18:00:00Z", hours.groundsWindow.endExclusive.toString())
        assertNull(parseTuileriesSeasonalHours(html, date.plusDays(1), checked))
        assertNull(parseTuileriesSeasonalHours(html.replace("30 min", "45 min"), date, checked))
        assertNull(parseTuileriesSeasonalHours(html.replace("19h30", "19h00"), date, checked))
        assertNull(parseTuileriesSeasonalHours(html.replace("Tarifs d'entrée", "Fermeture exceptionnelle"), date, checked))
    }

    @Test fun monceauUsesFiftyFiveMinutesAndCutoffBeforeTheLastGate() {
        val monceauRoute = route.copy(durationSeconds = 3276.6, target = ParisWalkTarget.MONCEAU)
        val at = Instant.parse("2026-12-11T11:15:00Z")
        val city = PublishedMonceauHours(date, checked, ItineraryTimeWindow(hours.groundsWindow.start, at))
        val calendar = TripTimelineSnapshot(trip, 5, emptyList())
        val withinCutoff = monceauTwoStopFeasibility(scope, calendar, visit, monceauRoute, city, checked)!!
        assertEquals("2026-12-11T10:30:00Z", withinCutoff.secondVisit.start.toString())
        assertEquals("2026-12-11T11:00:00Z", withinCutoff.secondVisit.endExclusive.toString())
        assertNull(monceauTwoStopFeasibility(scope, calendar, visit, monceauRoute,
            city.copy(opening = ItineraryTimeWindow(city.opening.start, at.minusSeconds(1))), checked))
        assertNull(monceauTwoStopFeasibility(scope, calendar, visit, route, city, checked))
        assertNull(monceauTwoStopFeasibility(scope, calendar, visit, monceauRoute,
            city.copy(checkedAt = checked.minusSeconds(600)), checked))
    }
}
