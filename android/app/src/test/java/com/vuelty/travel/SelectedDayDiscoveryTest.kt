package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedDayDiscoveryTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val zone = ZoneId.of("Europe/Paris")
    private val now = Instant.parse("2026-12-11T09:00:00Z")
    private val scope = DayPreviewContext("trip", 7L, day, zone)
    private fun event(id: String, startDelta: Long, endDelta: Long) = TitledDiscoveryOccurrence(
        id, ReadOnlyDiscoveryOccurrence(DiscoveryOccurrenceKey(id, "fixture-venue", day, zone),
            now.plusSeconds(startDelta), now.plusSeconds(endDelta), null, DiscoveryReservation.NotStated),
    )

    @Test fun absentExpiredAndIncorrectScopesAreCompletelyHidden() {
        val batch = SelectedDayDiscoveryInput(scope, now.minusSeconds(30), now.plusSeconds(60), listOf(event("one", 300, 600)))
        assertTrue(selectVisibleDiscovery(null, scope, now).isEmpty())
        assertTrue(selectVisibleDiscovery(batch, null, now).isEmpty())
        assertTrue(selectVisibleDiscovery(batch, scope.copy(tripId = "other"), now).isEmpty())
        assertTrue(selectVisibleDiscovery(batch, scope.copy(revision = 8), now).isEmpty())
        assertTrue(selectVisibleDiscovery(batch, scope, batch.expiresAt).isEmpty())
        assertTrue(selectVisibleDiscovery(batch, scope, batch.checkedAt.minusSeconds(1)).isEmpty())
        assertTrue(selectVisibleDiscovery(batch.copy(expiresAt = now.plusSeconds(90_000)), scope, now).isEmpty())
    }

    @Test fun filtersEndedAndContradictoryEventsBeforeStableTimeOrdering() {
        val early = event("early", 60, 300)
        val later = event("later", 500, 900)
        val disputed = event("duplicated", 60, 540)
        val batch = SelectedDayDiscoveryInput(scope, now.minusSeconds(30), now.plusSeconds(60), listOf(
            later, disputed, early, event("ended", -800, 0), disputed.copy(title = "Different title"),
            early.copy(title = "Another day", occurrence = early.occurrence.copy(key = early.occurrence.key.copy(
                localDate = day.plusDays(1)))),
        ))
        assertEquals(listOf(early, later), selectVisibleDiscovery(batch, scope, now))
    }
}
