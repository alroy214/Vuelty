package com.vuelty.travel

import java.time.LocalDate
import java.time.ZoneId

/** Coordinates or display locations are not identifiers; map endpoints using verified place evidence. */
internal data class ScheduledPlaceIds(val arrival: String, val departure: String = arrival)

internal data class ScopedDayInputs(
    val context: DayPreviewContext,
    val start: ProposalAnchor,
    val end: ProposalAnchor,
    val existingPlaces: Map<String, ScheduledPlaceIds>,
    val activities: List<ProposalActivity>,
    val routes: List<ProposalRouteEvidence>
)

internal sealed interface TripDayProposal {
    data class Preview(val preview: RevisionBoundDayPreview) : TripDayProposal
    data object MissingSnapshot : TripDayProposal
    data object UnsupportedDay : TripDayProposal
    data object ChangedScope : TripDayProposal
    data class ExistingTimingUnverified(val eventIds: List<String>) : TripDayProposal
    data class ExistingPlacesUnverified(val eventIds: List<String>) : TripDayProposal
}

/**
 * Joins provider evidence with one atomic Room snapshot, without editing or ignoring existing
 * calendar events. The caller must read against a newly selected/current context before display.
 */
internal fun previewTripDay(
    timeline: TripTimelineSnapshot?,
    date: LocalDate,
    zone: ZoneId,
    inputs: ScopedDayInputs
): TripDayProposal {
    if (timeline == null) return TripDayProposal.MissingSnapshot
    val trip = timeline.trip
    if (trip.demo || date !in trip.start..trip.end) return TripDayProposal.UnsupportedDay

    val context = DayPreviewContext(trip.id, timeline.revision, date, zone)
    if (inputs.context != context) return TripDayProposal.ChangedScope
    if (inputs.start.at >= inputs.end.at) {
        return TripDayProposal.Preview(RevisionBoundDayPreview.create(context, FeasibleDayProposal.InvalidContext))
    }

    val horizon = ItineraryTimeWindow(inputs.start.at, inputs.end.at)
    val known = mutableListOf<Pair<Event, ItineraryTimeWindow>>()
    val uncertain = mutableListOf<String>()
    for ((event, timing) in timeline.entries) {
        when (timing) {
            is TravelIntervalStorage.Read.Resolved -> {
                val interval = ItineraryTimeWindow(timing.interval.start.instant, timing.interval.end.instant)
                if (interval.overlaps(horizon)) known += event to interval
            }
            TravelIntervalStorage.Read.Legacy, TravelIntervalStorage.Read.Invalid -> {
                // No offset may be inferred. With no valid interval, even an earlier event
                // could touch the requested date, e.g. an overnight or cross-zone booking.
                // The civil event start can differ from the planning zone by up to two dates.
                val lastPossibleStartDate = date.plusDays(2)
                if (event.date <= lastPossibleStartDate) uncertain += event.id
            }
        }
    }
    if (uncertain.isNotEmpty()) return TripDayProposal.ExistingTimingUnverified(uncertain.distinct().sorted())
    val missingPlaces = known.mapNotNull { (event, _) ->
        val places = inputs.existingPlaces[event.id]
        event.id.takeIf { places == null || places.arrival.isBlank() || places.departure.isBlank() }
    }
    if (missingPlaces.isNotEmpty()) return TripDayProposal.ExistingPlacesUnverified(missingPlaces.distinct().sorted())

    val fixed = known.map { (event, interval) ->
        val places = inputs.existingPlaces.getValue(event.id)
        ProposalFixedBooking(FixedBookingWindow(event.id, interval), places.arrival, places.departure)
    }
    val tripWindow = ItineraryTimeWindow(
        trip.start.atStartOfDay(zone).toInstant(),
        trip.end.plusDays(1).atStartOfDay(zone).toInstant()
    )
    val result = proposeFeasibleDay(date, zone, tripWindow, inputs.start, inputs.end, fixed, inputs.activities, inputs.routes)
    return TripDayProposal.Preview(RevisionBoundDayPreview.create(context, result))
}
