package com.vuelty.travel

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal enum class DiscoveryListingStatus { Scheduled, Cancelled, Full, Postponed, Unknown }
internal enum class DiscoveryReservation { Required, NotStated }
internal enum class DiscoveryAvailability { NotVerified }

internal data class DiscoveryOccurrenceKey(
    val occurrenceId: String,
    val venueId: String,
    val localDate: LocalDate,
    val zone: ZoneId,
)

internal data class PublicDiscoveryListing(
    val key: DiscoveryOccurrenceKey,
    val observedAt: Instant,
    val start: LocalTime?,
    val end: LocalTime?,
    val status: DiscoveryListingStatus,
)

internal data class ConfirmedDiscoverySchedule(
    val key: DiscoveryOccurrenceKey,
    val observedAt: Instant,
    val doorsOpen: LocalTime,
    val visitEndsBy: LocalTime,
    val reservation: DiscoveryReservation,
    val ticketCutoff: LocalTime? = null,
)

/** Published timing is evidence for browsing, not permission to book or a capacity check. */
internal data class ReadOnlyDiscoveryOccurrence(
    val key: DiscoveryOccurrenceKey,
    val startsAt: Instant,
    val endsAt: Instant,
    val ticketCutoff: Instant?,
    val reservation: DiscoveryReservation,
) {
    val availability = DiscoveryAvailability.NotVerified
}

/**
 * Match one dated listing to independently checked publisher/venue evidence for the
 * exact occurrence. The caller supplies the freshness window; neither source alone
 * is enough. No networking, calendar mutation, route or availability inference.
 */
internal fun qualifyDiscoveryOccurrence(
    listing: PublicDiscoveryListing,
    schedule: ConfirmedDiscoverySchedule,
    selectedDate: LocalDate,
    zone: ZoneId,
    earliestObservation: Instant,
    checkedAt: Instant,
): ReadOnlyDiscoveryOccurrence? {
    val key = listing.key
    if (key != schedule.key || key.localDate != selectedDate || key.zone != zone) return null
    if (key.occurrenceId.isBlank() || key.venueId.isBlank()) return null
    if (earliestObservation > checkedAt || listing.observedAt !in earliestObservation..checkedAt ||
        schedule.observedAt !in earliestObservation..checkedAt
    ) return null
    if (listing.status != DiscoveryListingStatus.Scheduled) return null
    val listedStart = listing.start ?: return null
    val listedEnd = listing.end ?: return null
    // The source adapter must reject any placeholders specific to its own feed before
    // constructing this model, rather than treating midnight as all-day across providers.
    if (listedStart >= listedEnd || schedule.doorsOpen >= schedule.visitEndsBy) return null
    val localStart = maxOf(listedStart, schedule.doorsOpen)
    val localEnd = minOf(listedEnd, schedule.visitEndsBy)
    if (localStart >= localEnd) return null
    val start = unambiguousDiscoveryTime(selectedDate, localStart, zone) ?: return null
    val end = unambiguousDiscoveryTime(selectedDate, localEnd, zone) ?: return null
    // Reject a window straddling a civil clock change rather than silently changing duration.
    if (Duration.between(start, end) != Duration.between(localStart, localEnd)) return null
    val cutoff = schedule.ticketCutoff?.let {
        if (it < schedule.doorsOpen || it > schedule.visitEndsBy) return null
        unambiguousDiscoveryTime(selectedDate, it, zone) ?: return null
    }
    if (cutoff != null && cutoff <= start) return null
    return ReadOnlyDiscoveryOccurrence(key, start, end, cutoff, schedule.reservation)
}

private fun unambiguousDiscoveryTime(date: LocalDate, time: LocalTime, zone: ZoneId): Instant? {
    val local = date.atTime(time)
    return zone.rules.getValidOffsets(local).singleOrNull()?.let(local::toInstant)
}
