package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookingTextDraftTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val trip = Trip("import-preview", "Fixture trip", "Paris, France", day.minusYears(1), day.plusYears(1))
    private val input = "Title: Train: A to B\nDate: $day\nStart: 10:00\nEnd: 11:00\nZone: Europe/Paris"
    private val fields = BookingTextFields("Train: A to B", day.toString(), "10:00", "11:00", "Europe/Paris")

    @Test fun oneBlockPreservesExplicitZoneAndNeverGuessesExtraFields() {
        assertEquals(fields, parseBookingTextFields(input.replace("\n", "\r\n")))
        val ready = validateBookingTextFields(fields, trip) as BookingTextValidation.Ready
        assertEquals(Instant.parse("2026-12-11T09:00:00Z"), ready.draft.timing.start.instant)
        assertEquals(Instant.parse("2026-12-11T10:00:00Z"), ready.draft.timing.end.instant)
        assertEquals("Europe/Paris", ready.draft.timing.end.zone.id)
        assertNull(parseBookingTextFields("Train to Vienna tomorrow at 14:00"))
        assertNull(parseBookingTextFields(input.replace("Start: 10:00", "End: 10:00")))
        assertNull(parseBookingTextFields(input.replace("Zone: Europe/Paris", "Unknown: Europe/Paris")))
        assertNull(parseBookingTextFields(input.substringBefore("\nZone")))
        assertNull(parseBookingTextFields("$input\n$input"))
        assertNotNull(parseBookingTextFields(input.lineSequence().toList().reversed().joinToString("\n")))
    }

    @Test fun rejectsAmbiguousClocksMissingZoneAndDatesOutsideTrip() {
        fun rejected(edit: BookingTextFields, issue: BookingTextIssue) =
            assertEquals(BookingTextValidation.Invalid(issue), validateBookingTextFields(edit, trip))
        rejected(fields.copy(date = "tomorrow"), BookingTextIssue.DATE)
        rejected(fields.copy(date = "2026-02-30"), BookingTextIssue.DATE)
        rejected(fields.copy(date = "2024-01-01"), BookingTextIssue.OUTSIDE_TRIP)
        rejected(fields.copy(zone = "CET"), BookingTextIssue.ZONE)
        rejected(fields.copy(zone = "+01:00"), BookingTextIssue.ZONE)
        rejected(fields.copy(start = "23:00", end = "03:00"), BookingTextIssue.CLOCKS)
        rejected(fields.copy(end = "24:00"), BookingTextIssue.CLOCKS)
        rejected(fields.copy(date = "2026-03-29", start = "02:30", end = "03:30"), BookingTextIssue.DST)
        rejected(fields.copy(date = "2026-10-25", start = "01:30", end = "02:30"), BookingTextIssue.DST)
    }

    @Test fun bookingScheduleDistinguishesOverlapTouchingIntervalsAndUnknownTiming() {
        fun draft(start: String, end: String): BookingTextDraft =
            (validateBookingTextFields(fields.copy(start = start, end = end), trip) as BookingTextValidation.Ready).draft
        val saved = draft("10:00", "11:00")
        val known = BookingScheduleRead(listOf(day to saved.timing))
        val sameSnapshot = BookingScheduleRead(listOf(day to draft("10:00", "11:00").timing))
        assertEquals(known, sameSnapshot)
        assertEquals(known.hashCode(), sameSnapshot.hashCode())
        assertFalse(known == BookingScheduleRead(listOf(day to null)))
        assertEquals(BookingScheduleConflict.OVERLAP, known.conflict(draft("10:30", "11:30")))
        assertNull(known.conflict(draft("11:00", "12:00")))
        val unknown = BookingScheduleRead(listOf(day to null))
        assertEquals(BookingScheduleConflict.UNKNOWN_TIMING, unknown.conflict(saved))
        assertNull(BookingScheduleRead(listOf(day.plusDays(3) to null)).conflict(saved))
    }

    @Test fun duplicateWarningRecognizesCopiedAccentsAndNonBreakingSpacesOnlyForComparison() {
        val copied = "Tren\u00A0Me\u0301rida"
        val draft = (validateBookingTextFields(fields.copy(title = copied), trip) as BookingTextValidation.Ready).draft
        val existing = Event("id", "Tren Mérida", day, LocalTime.of(10, 0), null, Category.TRANSIT)
        assertEquals(copied, draft.title)
        assertTrue(draft.possibleDuplicate(listOf(existing)))
        assertFalse(draft.possibleDuplicate(listOf(existing.copy(title = "Tren Merida"))))
        assertFalse(draft.possibleDuplicate(listOf(existing.copy(start = LocalTime.of(10, 1)))))
    }

    @Test fun duplicateWarningUsesTheSavedTitleDateAndStartConservatively() {
        val draft = (validateBookingTextFields(fields, trip) as BookingTextValidation.Ready).draft
        val matching = Event("id", "Train:  a to B", day, LocalTime.of(10, 0), null, Category.TRANSIT)
        assertTrue(draft.possibleDuplicate(listOf(matching)))
        assertFalse(draft.possibleDuplicate(listOf(matching.copy(date = day.plusDays(1)))))
        assertFalse(draft.possibleDuplicate(listOf(matching.copy(title = "Different train"))))
    }
}
