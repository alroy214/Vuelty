package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewedNantesGardenSlotTest {
    private val day = DayPreviewContext("nantes", 7, LocalDate.of(2026, 12, 13), nantesGardenZone)
    private val start = day.date.atTime(10, 0).atZone(day.zone)
    private val gap = SavedDayAvailability.Slot(30, start, start.plusMinutes(30))
    private val hours = NantesGardenHours(LocalTime.of(8, 30), LocalTime.of(18, 0))
    private val checked = Instant.parse("2026-12-12T23:00:00Z")

    @Test
    fun approvalBindsTripRevisionDateZoneAndEvidenceLifetime() {
        val frozen = checkNotNull(ReviewedNantesGardenSlot.freeze(day, gap, hours, checked))
        assertTrue(frozen.stillMatches(day, checked.plusSeconds(599)))
        assertFalse(frozen.stillMatches(day, checked.plusSeconds(600)))
        assertFalse(frozen.stillMatches(day, checked.minusSeconds(1)))
        assertFalse(frozen.stillMatches(day.copy(revision = 8), checked))
        assertFalse(frozen.stillMatches(day.copy(tripId = "other"), checked))
        assertFalse(frozen.stillMatches(day.copy(date = day.date.plusDays(1)), checked))
        assertFalse(frozen.stillMatches(day.copy(zone = java.time.ZoneOffset.UTC), checked))
    }

    @Test
    fun windowStartingEarlierThanExpiryInvalidatesTheApproval() {
        val nearStart = start.toInstant().minusSeconds(60)
        val frozen = checkNotNull(ReviewedNantesGardenSlot.freeze(day, gap, hours, nearStart))
        assertTrue(frozen.stillMatches(day, start.toInstant().minusSeconds(1)))
        assertFalse(frozen.stillMatches(day, start.toInstant()))
        assertNull(ReviewedNantesGardenSlot.freeze(day, gap, hours, start.toInstant()))
        assertNull(ReviewedNantesGardenSlot.freeze(day, gap.copy(end = start.plusMinutes(29)), hours, nearStart))
    }

}
