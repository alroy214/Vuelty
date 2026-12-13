package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveryOccurrenceTest {
    private val date = LocalDate.of(2026, 12, 13)
    private val zone = ZoneId.of("Europe/Paris")
    private val now = Instant.parse("2026-12-12T00:00:00Z")
    private val oldest = now.minusSeconds(86_400)
    private val key = DiscoveryOccurrenceKey("fixture-1", "museum-A", date, zone)
    private val listing = PublicDiscoveryListing(
        key, now, LocalTime.of(11, 0), LocalTime.of(19, 0), DiscoveryListingStatus.Scheduled,
    )
    private val publisher = ConfirmedDiscoverySchedule(
        key, now, LocalTime.of(11, 0), LocalTime.of(18, 45), DiscoveryReservation.Required,
    )

    private fun qualify(
        rows: PublicDiscoveryListing = listing,
        verified: ConfirmedDiscoverySchedule = publisher,
        day: LocalDate = date,
    ) = qualifyDiscoveryOccurrence(rows, verified, day, zone, oldest, now)

    @Test fun clipsPublishedWindowAndKeepsCapacityUnknownWithRequiredReservation() {
        val result = requireNotNull(qualify())
        assertEquals(Instant.parse("2026-12-13T10:00:00Z"), result.startsAt)
        assertEquals(Instant.parse("2026-12-13T17:45:00Z"), result.endsAt)
        assertEquals(DiscoveryAvailability.NotVerified, result.availability)
        assertEquals(DiscoveryReservation.Required, result.reservation)
        assertNull(result.ticketCutoff)
    }

    @Test fun rejectsChangedOccurrenceVenueDateAndZone() {
        assertNull(qualify(verified = publisher.copy(key = key.copy(venueId = "museum-B"))))
        assertNull(qualify(verified = publisher.copy(key = key.copy(occurrenceId = "fixture-2"))))
        assertNull(qualify(verified = publisher.copy(key = key.copy(zone = ZoneId.of("UTC")))))
        assertNull(qualify(day = date.plusDays(1)))
    }

    @Test fun refusesStaleFutureMissingAndNonScheduledEvidence() {
        assertNull(qualify(rows = listing.copy(observedAt = oldest.minusNanos(1))))
        assertNull(qualify(verified = publisher.copy(observedAt = now.plusNanos(1))))
        assertNull(qualify(rows = listing.copy(end = null)))
        for (status in DiscoveryListingStatus.entries - DiscoveryListingStatus.Scheduled) {
            assertNull(qualify(rows = listing.copy(status = status)))
        }
    }

    @Test fun keepsTicketCutoffSeparateFromEndOfVisit() {
        val cutoff = LocalTime.of(17, 30)
        val result = requireNotNull(qualify(verified = publisher.copy(ticketCutoff = cutoff)))
        assertEquals(Instant.parse("2026-12-13T16:30:00Z"), result.ticketCutoff)
        assertEquals(Instant.parse("2026-12-13T17:45:00Z"), result.endsAt)
        assertNull(qualify(listing.copy(start = cutoff), publisher.copy(ticketCutoff = cutoff)))
        assertNull(qualify(verified = publisher.copy(doorsOpen = LocalTime.of(19, 0))))
    }

    @Test fun refusesNonexistentAmbiguousOrDiscontinuousLocalVisit() {
        for (day in listOf(LocalDate.of(2027, 3, 28), LocalDate.of(2027, 10, 31))) {
            val changed = key.copy(localDate = day)
            val rows = listing.copy(key = changed, start = LocalTime.of(1, 30), end = LocalTime.of(4, 0))
            val verified = publisher.copy(key = changed, doorsOpen = LocalTime.of(1, 30))
            assertNull(qualify(rows, verified, day))
            assertNull(qualify(rows.copy(start = LocalTime.of(2, 30)), verified, day))
        }
    }
}
