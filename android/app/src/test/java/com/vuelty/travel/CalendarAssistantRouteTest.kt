package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarAssistantRouteTest {
    private val day = LocalDate.of(2026, 12, 12)
    private val now = Instant.parse("2026-12-12T08:00:00Z")
    private val trip = Trip(title = "Paris", destinations = "Paris, France", start = day, end = day)
    private fun time(value: String) = LocalTime.parse(value)
    private fun stop(id: String, name: String, start: String, end: String) =
        Event(id, name, day, time(start), time(end), Category.SIGHTSEEING)
    private val first = stop("1", "Jardin Nelson Mandela", "10:00", "10:30")
    private val second = stop("2", "Jardin des Tuileries", "10:40", "11:10")
    private fun workspace(vararg events: Event) = CalendarWorkspace(trip, CalendarSnapshot(7, events.toList()), emptyList())

    @Test fun recognizesOnlyUnambiguousCalendarDatesForReadOnlyRoute() {
        assertEquals(day, explicitSavedRouteDate("Show my saved route for 2026-12-12"))
        assertEquals(day, explicitSavedRouteDate("מה המסלול ליום 2026-12-12?"))
        assertNull(explicitSavedRouteDate("Show my route for 12/12/2026"))
        assertNull(explicitSavedRouteDate("Show my route for 2026-02-30"))
        assertNull(explicitSavedRouteDate("Replan my route for 2026-12-12"))
        assertEquals(day, explicitSavedRouteDate("Show my saved route for 2026-12-12."))
        assertTrue(hasInvalidSavedRouteDate("Show my route for 12/12/2026"))
        assertTrue(hasInvalidSavedRouteDate("מה המסלול ליום 2026-02-30?"))
        assertFalse(hasInvalidSavedRouteDate("Replan my route for 12/12/2026"))
        assertFalse(hasInvalidSavedRouteDate("Show my saved route for 2026-12-12."))
    }

    @Test fun recognizesNaturalRouteQuestionsWithoutTreatingReplansAsReadOnly() {
        listOf("What's my route?", "What’s the saved route for this day?", "WHAT IS OUR ROUTE?",
            "מה המסלול שלי?", "מה המסלול ליום שנבחר?", "Review the selected route").forEach { question ->
            assertTrue(question, isSavedRouteQuestion(question))
        }
        listOf("What's my route tomorrow?", "What's the route to the pier?", "Change my route",
            "Replan my route", "What is our route?\n", "מה המסלול מחר?").forEach { question ->
            assertFalse(question, isSavedRouteQuestion(question))
        }
    }

    @Test fun simultaneousKnownStartsFlagOverlapRegardlessOfWhichStopSortsFirst() {
        val exact = first.copy(id = "m", location = "Venue")
        for (openId in listOf("a", "z")) {
            val open = second.copy(id = openId, start = exact.start, end = null, location = "Meet here")
            val stops = savedAssistantRoute(workspace(open, exact), day).stops
            assertEquals(AssistantSavedLeg.ScheduleOverlap, stops.last().fromPrevious)
            assertEquals(stops.first().event, stops.last().overlappingEvent)
            assertNull(stops.last().scheduledGapMinutes)
        }
    }

    @Test fun flagsAnOrdinaryAppointmentKnownToStartWithinAnExactStopButNotAtItsEnd() {
        val exact = first.copy(location = "Venue")
        val appointment = second.copy(id = "ordinary", category = Category.OTHER, location = "",
            start = time("10:10"), end = null)
        val data = workspace(exact, appointment)
        val stop = savedAssistantRoute(data, day).stops.single()
        assertEquals(AssistantSavedLeg.ScheduleOverlap, stop.fromPrevious)
        assertEquals(appointment, stop.overlappingEvent)
        assertNull(stop.scheduledGapMinutes)
        for (outside in listOf(appointment.copy(start = time("10:30")), appointment.copy(start = time("09:59")))) {
            val clear = savedAssistantRoute(workspace(exact, outside), day).stops.single()
            assertNull(clear.overlappingEvent)
        }
        val imported = data.copy(eventsWithTimingRecord = setOf(appointment.id))
        assertTrue(savedAssistantRoute(imported, day).stops.none { it.overlappingEvent != null })
    }

    @Test fun reportsOnlySavedClockGapNotDirectionsOrCalendarChanges() {
        val prior = first.copy(location = "First place")
        val next = second.copy(location = "Next place", locked = true)
        val data = workspace(next, prior)
        val itinerary = savedAssistantRoute(data, day).stops
        assertNull(itinerary.first().scheduledGapMinutes)
        assertEquals(AssistantSavedLeg.DirectionsMissing, itinerary.last().fromPrevious)
        assertEquals(10, itinerary.last().scheduledGapMinutes)
        assertEquals(true, itinerary.last().protected)
        assertEquals(listOf(next, prior), data.calendar.events)
        val consecutive = savedAssistantRoute(workspace(prior, next.copy(start = time("10:30"))), day)
        assertEquals(0, consecutive.stops.last().scheduledGapMinutes)
    }

    @Test fun omitsGapWhenTimeOrPlaceIsUnclear() {
        val prior = first.copy(location = "First place")
        val next = second.copy(location = "Next place")
        val uncertainTimes = listOf(null, time("09:50"), time("10:00"))
        uncertainTimes.forEach { end ->
            val stop = savedAssistantRoute(workspace(prior.copy(end = end), next), day).stops.last()
            assertEquals(AssistantSavedLeg.TimeUnclear, stop.fromPrevious)
            assertNull(stop.scheduledGapMinutes)
        }
        val missingPlace = savedAssistantRoute(workspace(prior, next.copy(location = "")), day).stops.last()
        assertEquals(AssistantSavedLeg.LocationMissing, missingPlace.fromPrevious)
        assertNull(missingPlace.scheduledGapMinutes)
    }

    @Test fun flagsAppointmentsInsideTheScheduledGapButNotTouchingItsEdges() {
        val prior = first.copy(end = time("10:30"), location = "First venue")
        val next = second.copy(start = time("10:55"), location = "Second venue")
        val appointment = first.copy(id = "gap-appointment", category = Category.OTHER, location = "",
            start = time("10:35"), end = time("10:45"), locked = false)
        fun flag(event: Event) = savedAssistantRoute(workspace(prior, next, event), day)
            .stops.last().gapIncludesAppointment
        assertTrue(flag(appointment))
        assertEquals(false, flag(appointment.copy(start = time("10:20"), end = time("10:30"))))
        assertEquals(false, flag(appointment.copy(start = time("10:55"), end = time("11:00"))))
    }

    @Test fun anEarlierAppointmentWithoutAnEndMakesTheScheduledGapUncertain() {
        val prior = first.copy(location = "First venue")
        val next = second.copy(location = "Second venue", start = time("10:55"))
        val unclear = first.copy(id = "appointment", category = Category.OTHER,
            start = time("10:35"), end = null)
        val result = savedAssistantRoute(workspace(prior, next, unclear), day).stops.last()
        assertEquals(25, result.scheduledGapMinutes)
        assertFalse(result.gapIncludesAppointment)
        assertTrue(result.gapIncludesUncertainAppointment)
        val later = unclear.copy(start = time("10:55"))
        assertFalse(savedAssistantRoute(workspace(prior, next, later), day)
            .stops.last().gapIncludesUncertainAppointment)
    }

    @Test fun precedingRouteStopsCanOccupyTheNextGapToo() {
        val prior = first.copy(location = "First venue")
        val next = second.copy(location = "Second venue", start = time("10:55"))
        val earlier = first.copy(id = "earlier", location = "Earlier venue", start = time("09:15"), end = null)
        fun last(end: LocalTime?) = savedAssistantRoute(workspace(earlier.copy(end = end), prior, next), day)
            .stops.last()
        assertEquals(25, last(null).scheduledGapMinutes)
        assertTrue(last(null).gapIncludesUncertainAppointment)
        assertTrue(last(time("10:40")).gapIncludesAppointment)
        assertFalse(last(time("10:30")).gapIncludesAppointment)
        assertFalse(last(time("10:30")).gapIncludesUncertainAppointment)
    }

    @Test fun displaysAnEndOnlyForAnUnambiguousSameDayRange() {
        val noEnd = second.copy(end = null)
        val stops = savedAssistantRoute(workspace(first, noEnd), day).stops
        assertEquals(first.end, stops.first().displayEnd)
        assertNull(stops.last().displayEnd)
        assertNull(savedAssistantRoute(workspace(first.copy(end = first.start)), day).stops.single().displayEnd)
        val recordedTime = workspace(first).copy(eventsWithTimingRecord = setOf(first.id))
        val travelStop = savedAssistantRoute(recordedTime, day).stops.single()
        assertNull(travelStop.displayEnd)
        assertTrue(travelStop.hasTravelTiming)
        assertFalse(stops.first().hasTravelTiming)
    }

    @Test fun distinguishesSavedScheduleOverlapFromMissingDirections() {
        val prior = first.copy(end = time("11:00"), locked = true)
        val next = second.copy(locked = true)
        val data = workspace(prior, next)
        val stop = savedAssistantRoute(data, day).stops.last()
        assertEquals(AssistantSavedLeg.ScheduleOverlap, stop.fromPrevious)
        assertNull(stop.scheduledGapMinutes)
        assertTrue(stop.protected)
        assertEquals(listOf(prior, next), data.calendar.events)
        val uncertain = data.copy(eventsWithTimingRecord = setOf(prior.id),
            calendar = data.calendar.copy(events = listOf(prior.copy(location = "First venue"),
                next.copy(location = "Second venue"))))
        assertEquals(AssistantSavedLeg.TimeUnclear, savedAssistantRoute(uncertain, day).stops.last().fromPrevious)
    }

    @Test fun ordinaryAppointmentCanConflictWithTheFirstStopWithoutBecomingAStop() {
        val appointment = stop("appointment", "Local appointment", "10:15", "10:25")
            .copy(category = Category.OTHER)
        val data = workspace(first, second, appointment)
        val dayRoute = savedAssistantRoute(data, day)
        assertEquals(listOf(first, second), dayRoute.stops.map { it.event })
        assertEquals(AssistantSavedLeg.ScheduleOverlap, dayRoute.stops.first().fromPrevious)
        assertEquals(appointment, dayRoute.stops.first().overlappingEvent)
        assertNull(savedAssistantRoute(data.copy(eventsWithTimingRecord = setOf(appointment.id)), day)
            .stops.first().overlappingEvent)
    }

    @Test fun exactAppointmentCanConflictWithAStopThatHasOnlyAKnownStart() {
        val parked = first.copy(location = "First venue")
        val appointment = first.copy(id = "appointment", title = "Existing appointment", category = Category.OTHER,
            start = time("10:45"), end = time("11:00"))
        val untimedEnd = second.copy(start = time("10:50"), end = null, location = "Second venue")
        val data = workspace(parked, appointment, untimedEnd)
        val conflict = savedAssistantRoute(data, day).stops.last()
        assertEquals(AssistantSavedLeg.ScheduleOverlap, conflict.fromPrevious)
        assertEquals(appointment, conflict.overlappingEvent)
        assertNull(conflict.displayEnd)
        assertNull(conflict.scheduledGapMinutes)
        assertEquals(listOf(parked, appointment, untimedEnd), data.calendar.events)

        val boundary = workspace(parked, appointment, untimedEnd.copy(start = time("11:00")))
        assertNull(savedAssistantRoute(boundary, day).stops.last().overlappingEvent)
        listOf(appointment.id, untimedEnd.id).forEach { id ->
            assertNull(savedAssistantRoute(data.copy(eventsWithTimingRecord = setOf(id)), day)
                .stops.last().overlappingEvent)
        }
    }

    @Test fun recognizesOnlyUnambiguousSupportedAnchors() {
        val data = workspace(first, second)
        assertEquals(ParisWalkTarget.TUILERIES, assistantParisPair(data, day)?.target)
        assertNull(assistantParisPair(data.copy(trip = trip.copy(destinations = "Paris, Texas")), day))
        assertNull(assistantParisPair(workspace(first, second, second.copy(id = "twin")), day))
    }

    @Test fun usesExplicitLocationsAndDoesNotRouteByAConflictingTitle() {
        val firstWithLocation = first.copy(title = "Morning visit", location = "  jardin nelson mandela  ")
        val secondWithLocation = second.copy(title = "Afternoon visit", location = "Jardin des Tuileries")
        assertEquals(ParisWalkTarget.TUILERIES,
            assistantParisPair(workspace(firstWithLocation, secondWithLocation), day)?.target)

        assertNull(assistantParisPair(workspace(first.copy(location = "Gare du Nord"), second), day))
        assertNull(assistantParisPair(workspace(first, second.copy(location = "Gare du Nord")), day))
        assertEquals(ParisWalkTarget.MONCEAU,
            assistantParisPair(workspace(first, second.copy(location = "Parc Monceau")), day)?.target)
    }

    @Test fun proposesTimeForSecondStopWithoutChangingFirst() {
        val data = workspace(first, second)
        val proposal = fitAssistantRoute(checkNotNull(assistantParisPair(data, day)), data,
            parisReviewZone, now, 18) as AssistantRouteFit.Proposed
        assertEquals(second, proposal.change.before)
        assertEquals(second.copy(start = time("10:48"), end = time("11:18")), proposal.change.after)
        assertEquals(listOf(first, second), data.calendar.events)
    }

    @Test fun clearWalkingWindowDoesNotMakeConflictingVisitsFeasible() {
        val later = second.copy(start = time("11:00"), end = time("11:30"))
        val pair = AssistantParisPair(first, later, ParisWalkTarget.TUILERIES)
        val overlapsArrivalVisit = stop("3", "Protected booking", "11:10", "11:25").copy(locked = true)
        val overlapsDepartureVisit = stop("4", "Protected booking", "10:10", "10:20").copy(locked = true)
        val touchesVisitEnd = stop("5", "Later booking", "11:30", "12:00").copy(locked = true)

        assertEquals(AssistantRouteFit.NoSafeMove,
            fitAssistantRoute(pair, workspace(first, later, overlapsArrivalVisit), parisReviewZone, now, 18))
        assertEquals(AssistantRouteFit.NoSafeMove,
            fitAssistantRoute(pair, workspace(first, later, overlapsDepartureVisit), parisReviewZone, now, 18))
        assertEquals(AssistantRouteFit.ExistingSchedule,
            fitAssistantRoute(pair, workspace(first, later, touchesVisitEnd), parisReviewZone, now, 18))
    }

    @Test fun neverMovesLockedStopsOrFitsWalkThroughAnotherBooking() {
        val locked = workspace(first, second.copy(locked = true))
        assertEquals(AssistantRouteFit.NoSafeMove,
            fitAssistantRoute(checkNotNull(assistantParisPair(locked, day)), locked, parisReviewZone, now, 18))
        val other = stop("3", "Existing timed plan", "10:36", "10:39").copy(locked = true)
        val busy = workspace(first, second, other)
        assertEquals(AssistantRouteFit.NoSafeMove,
            fitAssistantRoute(checkNotNull(assistantParisPair(busy, day)), busy, parisReviewZone, now, 18))
    }
}
