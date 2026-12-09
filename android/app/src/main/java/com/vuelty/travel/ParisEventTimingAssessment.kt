package com.vuelty.travel

import java.time.Instant
import java.time.ZoneId

internal sealed interface ParisEventTimingAssessment {
    data class Checked(val timing: ItineraryTimingAssessment) : ParisEventTimingAssessment
    data object NeedsReview : ParisEventTimingAssessment
    data object InvalidMetadata : ParisEventTimingAssessment
    data object AlreadyStarted : ParisEventTimingAssessment
}

internal data class AssessedParisEvent(
    val occurrence: ParisEventOccurrence,
    val retrievedAt: Instant,
    val attribution: String,
    val assessment: ParisEventTimingAssessment
)

private val parisZone = ZoneId.of("Europe/Paris")

/** Read-only check of provider candidates, not a conversion to itinerary events. */
internal fun assessParisEventPage(
    page: ParisEventPage,
    trip: ItineraryTimeWindow,
    fixedBookings: List<FixedBookingWindow>,
    at: Instant
): List<AssessedParisEvent> = page.occurrences.map { occurrence ->
    AssessedParisEvent(occurrence, page.retrievedAt, ParisEventFeed.attribution, when {
        occurrence.sourceId.isBlank() || occurrence.title.isBlank() ||
            occurrence.link.scheme != "https" || occurrence.link.host !in setOf("paris.fr", "www.paris.fr") ||
            occurrence.link.userInfo != null || occurrence.link.port != -1 ||
            occurrence.latitude !in -90.0..90.0 || occurrence.longitude !in -180.0..180.0 ||
            (occurrence.latitude == 0.0 && occurrence.longitude == 0.0) ||
            !occurrence.rawEnd.isAfter(occurrence.rawStart) -> ParisEventTimingAssessment.InvalidMetadata
        else -> when (val timing = occurrence.timing) {
            is ParisEventTiming.NeedsReview -> ParisEventTimingAssessment.NeedsReview
            is ParisEventTiming.Confirmed -> when {
                timing.window.start != occurrence.rawStart.toInstant() ||
                    timing.window.endExclusive != occurrence.rawEnd.toInstant() ||
                    listOf(occurrence.rawStart, occurrence.rawEnd).any {
                        it.offset !in parisZone.rules.getValidOffsets(it.toLocalDateTime())
                    } -> ParisEventTimingAssessment.InvalidMetadata
                timing.window.start < at -> ParisEventTimingAssessment.AlreadyStarted
                else -> ParisEventTimingAssessment.Checked(
                    assessItineraryTiming(
                        timing.window, trip, fixedBookings,
                        // An event occurrence says nothing about general venue opening hours.
                        CandidateOpeningHours.Unknown
                    )
                )
            }
        }
    })
}
