package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class ProposalAnchor(val placeId: String, val at: Instant)

internal data class ProposalFixedBooking(
    val booking: FixedBookingWindow,
    val placeId: String,
    val departurePlaceId: String = placeId
)

internal enum class ProposalAdmission { AVAILABILITY_VERIFIED, WALK_IN_NOT_GUARANTEED }

internal data class ProposalActivity(
    val occurrenceId: String,
    val placeId: String,
    val window: ItineraryTimeWindow,
    val sourceRef: String,
    val openingHours: CandidateOpeningHours,
    /** Null means unverified; an empty list means no availability. */
    val availableWindows: List<ItineraryTimeWindow>?,
    /** Walk-in windows mean ordinary entry is allowed, not that a place is reserved. */
    val admission: ProposalAdmission = ProposalAdmission.AVAILABILITY_VERIFIED
)

internal data class ProposalRouteEvidence(
    val from: String,
    val to: String,
    val travelDuration: Duration,
    val validDuring: ItineraryTimeWindow,
    val sourceRef: String
)

internal sealed interface FeasibleDayProposal {
    data class Proposed(
        val activities: List<ProposalActivity>,
        /** Ordered evidence for the whole proposal, including links to fixed bookings. */
        val connections: List<ProposalRouteEvidence>
    ) : FeasibleDayProposal

    data object NoFeasibleActivities : FeasibleDayProposal
    data object UnverifiedConnection : FeasibleDayProposal
    data object InvalidContext : FeasibleDayProposal
}

/**
 * Suggests from supplied options without shifting a start, inserting a travel event or writing a booking.
 * Greedy earliest finish with stable ties; intentionally not a global itinerary optimizer.
 */
internal fun proposeFeasibleDay(
    date: LocalDate,
    zone: ZoneId,
    trip: ItineraryTimeWindow,
    start: ProposalAnchor,
    end: ProposalAnchor,
    fixed: List<ProposalFixedBooking>,
    activities: List<ProposalActivity>,
    routes: List<ProposalRouteEvidence>
): FeasibleDayProposal {
    val dayStart = date.atStartOfDay(zone).toInstant()
    val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
    if (start.placeId.isBlank() || end.placeId.isBlank() || start.at >= end.at ||
        start.at < dayStart || end.at > dayEnd || start.at < trip.start || end.at > trip.endExclusive ||
        activities.map { it.occurrenceId }.distinct().size != activities.size
    ) return FeasibleDayProposal.InvalidContext

    val horizon = ItineraryTimeWindow(start.at, end.at)
    val protected = fixed.filter { it.booking.window.overlaps(horizon) }.sortedBy { it.booking.window.start }
    if (protected.any { it.placeId.isBlank() || it.departurePlaceId.isBlank() || !horizon.contains(it.booking.window) } ||
        protected.map { it.booking.eventId }.distinct().size != protected.size ||
        protected.zipWithNext().any { (earlier, later) ->
            earlier.booking.window.overlaps(later.booking.window)
        }
    ) return FeasibleDayProposal.InvalidContext

    val occupied = protected.map { it.booking }
    val candidates = activities.filter { activity ->
        activity.occurrenceId.isNotBlank() && activity.placeId.isNotBlank() && activity.sourceRef.isNotBlank() &&
            assessItineraryTiming(activity.window, horizon, occupied, activity.openingHours).passesTimingChecks &&
            activity.availableWindows?.any { it.contains(activity.window) } == true
    }.sortedWith(compareBy({ it.window.endExclusive }, { it.window.start }, { it.occurrenceId }))

    val routesByEndpoints = routes.filter {
        it.from.isNotBlank() && it.to.isNotBlank() && it.sourceRef.isNotBlank() &&
            !it.travelDuration.isNegative && (!it.travelDuration.isZero || it.from == it.to)
    }.groupBy { it.from to it.to }.mapValues { (_, evidence) ->
        evidence.sortedWith(compareBy({ it.travelDuration }, { it.sourceRef }, { it.validDuring.start },
            { it.validDuring.endExclusive }))
    }

    fun connection(from: ProposalAnchor, to: ProposalAnchor): ProposalRouteEvidence? {
        if (to.at < from.at) return null
        val gap = Duration.between(from.at, to.at)
        return routesByEndpoints[from.placeId to to.placeId]?.firstOrNull {
            it.travelDuration <= gap &&
                from.at >= it.validDuring.start && from.at < it.validDuring.endExclusive &&
                to.at <= it.validDuring.endExclusive
        }
    }

    val selected = mutableListOf<ProposalActivity>()
    val connections = mutableListOf<ProposalRouteEvidence>()
    var current = start

    fun proposeBefore(next: ProposalAnchor): Boolean {
        for (candidate in candidates) {
            if (candidate.window.start < current.at || candidate.window.endExclusive > next.at) continue
            val arrival = ProposalAnchor(candidate.placeId, candidate.window.start)
            val departure = ProposalAnchor(candidate.placeId, candidate.window.endExclusive)
            val inbound = connection(current, arrival) ?: continue
            if (connection(departure, next) == null) continue
            selected += candidate
            connections += inbound
            current = departure
        }
        val outbound = connection(current, next) ?: return false
        connections += outbound
        return true
    }

    for (fixedBooking in protected) {
        val window = fixedBooking.booking.window
        if (!proposeBefore(ProposalAnchor(fixedBooking.placeId, window.start))) {
            return FeasibleDayProposal.UnverifiedConnection
        }
        current = ProposalAnchor(fixedBooking.departurePlaceId, window.endExclusive)
    }
    if (!proposeBefore(end)) return FeasibleDayProposal.UnverifiedConnection
    return if (selected.isEmpty()) FeasibleDayProposal.NoFeasibleActivities
    else FeasibleDayProposal.Proposed(selected.toList(), connections.toList())
}
