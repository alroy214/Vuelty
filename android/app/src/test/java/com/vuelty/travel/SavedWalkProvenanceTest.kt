package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedWalkProvenanceTest {
    private val day = LocalDate.of(2026, 12, 15)
    private val ids = reviewedParisWalkPairIds(day)
    private fun event(part: String, start: String, end: String, category: Category) =
        Event(ids.single { it.endsWith(":$part") }, part, day, LocalTime.parse(start), LocalTime.parse(end), category)
    private val first = event("NELSON", "10:00", "10:30", Category.SIGHTSEEING)
    private val walk = event("WALK", "10:30", "11:15", Category.TRANSIT).copy(notes =
        "Reviewed walking plan (Paris time). No booking or live access guarantee.\n" +
            "IGN pedestrian estimate checked 2026-12-15T08:30:00Z. Graph: 2026-12-12. 3400.0 m, 2400.0 s.\n" +
            "Source: ${pinnedMonceauWalkRequest()}")
    private val last = event("MONCEAU", "11:15", "12:00", Category.SIGHTSEEING)

    @Test fun acceptsOnlyTheStoredForwardBlockAndReportsItsOriginalDates() {
        assertEquals(HistoricalSavedWalk(Instant.parse("2026-12-15T08:30:00Z"), LocalDate.of(2026, 12, 12)),
            historicalSavedWalk(day, first, walk, last, ids))
        assertNull(historicalSavedWalk(day, last, walk, first, ids))
        assertNull(historicalSavedWalk(day, first, walk, last.copy(start = LocalTime.NOON), ids))
        assertNull(historicalSavedWalk(day, first, walk, last, setOf(walk.id)))
    }

    @Test fun rejectsMalformedMismatchedAndUnpinnedSavedEvidence() {
        val bad = listOf(
            walk.notes.replace("data.geopf.fr", "other.example"),
            walk.notes.replace("2026-12-12", "2026-12-04"),
            walk.notes.replace("2026-12-15T08:30:00Z", "2026-12-14T08:30:00Z"),
            walk.notes.replace("2026-12-15T08:30:00Z", "2026-12-15T13:30:00Z"),
            walk.notes + "\nAn appended line",
            walk.notes.replace("2400.0 s", "NaN s"),
        )
        bad.forEach { assertNull(historicalSavedWalk(day, first, walk.copy(notes = it), last, ids)) }
    }
}
