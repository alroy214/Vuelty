package com.vuelty.travel

import java.time.Duration
import java.time.Instant

private val nantesWitnessLifetime = Duration.ofMinutes(15)

/** Join the selected, stored trip day to two separately acquired pieces of public evidence. */
internal fun prepareNantesSelectedDayDiscovery(
    scope: DayPreviewContext,
    storedDestination: String,
    listingBody: String,
    listingObservedAt: Instant,
    listingVenue: String,
    publisher: ConfirmedDiscoverySchedule,
    now: Instant,
): SelectedDayDiscoveryInput? {
    if (!storedDestination.trim().equals("Nantes, France", ignoreCase = true) ||
        publisher.key.localDate != scope.date || publisher.key.zone != scope.zone
    ) return null
    val earliest = now.minus(nantesWitnessLifetime)
    val oldest = minOf(listingObservedAt, publisher.observedAt)
    if (oldest <= earliest) return null
    val listing = NantesDiscoveryFeed.parse(listingBody, publisher.key, listingVenue, listingObservedAt)
        ?: return null
    val occurrence = qualifyDiscoveryOccurrence(
        listing.listing, publisher, scope.date, scope.zone, earliest, now,
    ) ?: return null
    if (occurrence.endsAt <= now || listing.title.length > 120) return null
    return SelectedDayDiscoveryInput(
        scope, now, oldest.plus(nantesWitnessLifetime), listOf(TitledDiscoveryOccurrence(listing.title, occurrence)),
    )
}
