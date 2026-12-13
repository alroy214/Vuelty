package com.vuelty.travel

import java.time.Instant

/** A half-open instant window; conversion from local times must be explicit at the boundary. */
internal data class ItineraryTimeWindow(val start: Instant, val endExclusive: Instant) {
    init {
        require(start < endExclusive) { "An itinerary time window must have positive duration" }
    }
    fun contains(other: ItineraryTimeWindow): Boolean =
        start <= other.start && other.endExclusive <= endExclusive
    fun overlaps(other: ItineraryTimeWindow): Boolean =
        start < other.endExclusive && other.start < endExclusive
}

internal data class FixedBookingWindow(val eventId: String, val window: ItineraryTimeWindow) {
    init {
        require(eventId.isNotBlank()) { "A fixed booking needs an existing event ID" }
    }
}

internal sealed interface CandidateOpeningHours {
    /** Covers the planning horizon; an empty list means known closed, not missing data. */
    data class Known(val openWindows: List<ItineraryTimeWindow>) : CandidateOpeningHours
    data object Unknown : CandidateOpeningHours
}

internal enum class OpeningHoursFit { OPEN_THROUGHOUT, NOT_OPEN_THROUGHOUT, UNKNOWN }

internal data class ItineraryTimingAssessment(
    val outsideTrip: Boolean,
    val conflictingBookingIds: List<String>,
    val openingHours: OpeningHoursFit
) {
    /** Timing only, not a verdict on transfers, cost, provenance or admission. */
    val passesTimingChecks: Boolean
        get() = !outsideTrip && conflictingBookingIds.isEmpty() &&
            openingHours == OpeningHoursFit.OPEN_THROUGHOUT
}

/** Checks supplied times without moving protected bookings or filling in missing facts. */
internal fun assessItineraryTiming(
    candidate: ItineraryTimeWindow,
    trip: ItineraryTimeWindow,
    fixedBookings: List<FixedBookingWindow>,
    hours: CandidateOpeningHours
): ItineraryTimingAssessment = ItineraryTimingAssessment(
    outsideTrip = !trip.contains(candidate),
    conflictingBookingIds = fixedBookings.asSequence()
        .filter { it.window.overlaps(candidate) }
        .map { it.eventId }
        .distinct()
        .sorted()
        .toList(),
    openingHours = when (hours) {
        CandidateOpeningHours.Unknown -> OpeningHoursFit.UNKNOWN
        is CandidateOpeningHours.Known -> if (covers(candidate, hours.openWindows)) {
            OpeningHoursFit.OPEN_THROUGHOUT
        } else {
            OpeningHoursFit.NOT_OPEN_THROUGHOUT
        }
    }
)

private fun covers(candidate: ItineraryTimeWindow, windows: List<ItineraryTimeWindow>): Boolean {
    var coveredThrough = candidate.start
    for (window in windows.sortedBy { it.start }) {
        if (window.endExclusive <= coveredThrough) continue
        if (window.start > coveredThrough) return false
        coveredThrough = window.endExclusive
        if (coveredThrough >= candidate.endExclusive) return true
    }
    return false
}
