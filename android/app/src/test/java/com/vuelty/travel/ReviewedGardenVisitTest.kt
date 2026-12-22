package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewedGardenVisitTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val checked = Instant.parse("2026-12-11T09:00:00Z")
    private val now = checked.plusSeconds(10)
    private val context = DayPreviewContext("test-trip", 5, day, parisReviewZone)
    private val start = checked.plusSeconds(300).atZone(parisReviewZone)
    private val stop = DayPreviewActivity(
        parisGardenOccurrenceId, parisGardenPlaceId, parisGardenSource.toString(), start,
        start.plusMinutes(30), ProposalAdmission.WALK_IN_NOT_GUARANTEED,
    )
    private fun ready(vararg activities: DayPreviewActivity) =
        ItineraryPresentation.Ready(context, activities.map { ItineraryPresentation.Stop("Garden", it) })

    @Test fun producesOneFrozenExistingFormatEventWithExplicitSourceAndTiming() {
        val approved = ReviewedGardenVisit.from(ready(stop), checked, now)
        assertNotNull(approved)
        assertEquals(context, approved!!.day)
        assertEquals(reviewedGardenEventId(day), approved.event.id)
        assertEquals(checked.plusSeconds(300), approved.timing.start.instant)
        assertEquals(TravelIntervalStorage.Read.Resolved(approved.timing),
            TravelIntervalStorage.decode(TravelIntervalStorage.encode(approved.timing)))
        assertTrue(approved.event.notes.contains(parisGardenSource.toString()))
        assertTrue(!approved.event.locked)
    }

    @Test fun rejectsStaleOrNoLongerFutureApprovalAndUntrustedSources() {
        assertNull(ReviewedGardenVisit.from(ready(stop), checked, start.toInstant()))
        assertNull(ReviewedGardenVisit.from(ready(stop), checked, checked.minusSeconds(1)))
        assertNull(ReviewedGardenVisit.from(ready(stop.copy(sourceRef = "https://www.paris.fr/wrong")), checked, now))
        assertNull(ReviewedGardenVisit.from(ready(stop.copy(placeId = "wrong")), checked, now))
        assertNull(ReviewedGardenVisit.from(ready(stop.copy(endsAt = start.plusMinutes(20))), checked, now))
        assertNull(ReviewedGardenVisit.from(ready(stop, stop), checked, now))
    }

    @Test fun historicalNotesPreserveTheOriginalTimeAndSourceAcrossRepeatedEdits() {
        val approval = ReviewedGardenVisit.from(ready(stop), checked, now)!!
        val first = historicalReviewedGardenNotes(approval.event)!!
        assertTrue(first.startsWith(approval.event.notes))
        assertTrue(first.contains("Original reviewed slot: 2026-12-11, 10:05–10:35"))
        assertTrue(first.endsWith("The original source does not verify the edited time."))
        val edited = approval.event.copy(start = java.time.LocalTime.NOON, notes = first)
        assertEquals(first, historicalReviewedGardenNotes(edited))
        assertNull(historicalReviewedGardenNotes(edited.copy(date = day.plusDays(1))))
        assertNull(historicalReviewedGardenNotes(edited.copy(locked = true)))
    }

    @Test fun localTimeEditDoesNotGuessAnAmbiguousParisOffset() {
        val repeated = LocalDate.of(2026, 10, 25)
        val skipped = LocalDate.of(2026, 3, 29)
        val ambiguous = java.time.LocalTime.of(2, 15)
        val end = java.time.LocalTime.of(3, 30)
        assertNull(resolveReviewedGardenEdit(repeated, ambiguous, end))
        assertNull(resolveReviewedGardenEdit(skipped, ambiguous, end))
        assertNull(resolveReviewedGardenEdit(day, end, ambiguous))
    }
}
