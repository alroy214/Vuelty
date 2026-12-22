package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideActivityDraftTest {
    private val day = LocalDate.of(2027, 1, 15)
    private val trip = Trip(title = "Disposable", destinations = "Tel Aviv, Israel", start = day, end = day)
    private val page = TravelGuidePage("Tel Aviv/Jaffa", null, "Tel_Aviv/Jaffa")
    private val booking = Event(id = "keep", title = "Train", date = day, start = LocalTime.of(9, 0),
        end = LocalTime.of(10, 0), category = Category.TRANSIT, locked = true)
    private val workspace = CalendarWorkspace(trip, CalendarSnapshot(7, listOf(booking)), emptyList())

    private fun draft(start: String, end: String, current: CalendarWorkspace = workspace, date: LocalDate = day) =
        guideActivityTiming(start, end, findFreeSlot = false)
            ?.let { assistantGuideActivity(page, "Jaffa Clock Tower", it, current, date) }
            ?: CalendarAssistantDraft.Rejected.NoRoom

    @Test fun dateAndMinuteRangeAreExplicitAndGuideIsNotAReservation() {
        val result = draft("10:00", "10:45") as CalendarAssistantDraft.Ready
        assertEquals(7L, result.change.revision)
        assertNull(result.change.before)
        assertEquals(day, result.change.after.date)
        assertEquals(LocalTime.of(10, 0), result.change.after.start)
        assertEquals(LocalTime.of(10, 45), result.change.after.end)
        assertTrue(result.change.after.notes.contains("Wikivoyage"))
        assertFalse(result.change.after.locked)
        assertEquals(listOf(booking), workspace.calendar.events)
    }

    @Test fun failsClosedForMissingTimeOvernightProtectedOverlapOrUnmappedTiming() {
        assertNull(guideActivityTiming("", "10:00", findFreeSlot = false))
        assertNull(guideActivityTiming("9:00", "10:00", findFreeSlot = false))
        assertNull(guideActivityTiming("23:45", "00:15", findFreeSlot = false))
        assertEquals(CalendarAssistantDraft.Rejected.NoRoom, draft("09:15", "09:30"))
        assertEquals(CalendarAssistantDraft.Rejected.NoRoom, draft("10:00", "10:15", date = day.plusDays(1)))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming,
            draft("10:00", "10:15", workspace.copy(eventsWithTimingRecord = setOf(booking.id))))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming, draft("10:00", "10:15",
            workspace.copy(calendar = CalendarSnapshot(7, listOf(booking.copy(end = null))))))
    }
    @Test fun exactGuideVisitCannotOverlapAKnownOvernightContinuation() {
        val previous = day.minusDays(1)
        val overnight = Event(id = "overnight", title = "Evening plan", date = previous,
            start = LocalTime.of(23, 0), end = LocalTime.of(1, 0), category = Category.OTHER)
        val interval = PlannedOvernightRead.Explicit(previous.atTime(23, 0), day.atTime(1, 0))
        val current = workspace.copy(trip = trip.copy(start = previous),
            calendar = CalendarSnapshot(7, listOf(overnight, booking)),
            plannedOvernight = PlannedOvernightOccupancy(7, mapOf(overnight.id to interval)))
        assertEquals(CalendarAssistantDraft.Rejected.NoRoom, draft("00:30", "00:45", current))
        assertTrue(draft("01:00", "01:30", current) is CalendarAssistantDraft.Ready)
        assertEquals(listOf(overnight, booking), current.calendar.events)
    }

    @Test fun exactGuideVisitDoesNotTrustUnknownOrStaleOvernightTiming() {
        val previous = day.minusDays(1)
        val overnight = Event(id = "prior", title = "Evening plan", date = previous,
            start = LocalTime.of(23, 0), end = LocalTime.of(23, 30), category = Category.OTHER)
        val current = workspace.copy(trip = trip.copy(start = previous),
            calendar = CalendarSnapshot(7, listOf(overnight, booking)))
        val unknown = PlannedOvernightOccupancy(7, mapOf(overnight.id to PlannedOvernightRead.Unsupported))
        val stale = PlannedOvernightOccupancy(6, mapOf(overnight.id to
            PlannedOvernightRead.Explicit(previous.atTime(23, 0), day.atTime(1, 0))))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming,
            draft("00:30", "00:45", current.copy(plannedOvernight = unknown)))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming,
            draft("00:30", "00:45", current.copy(plannedOvernight = stale)))
        assertTrue(draft("00:30", "00:45", current) is CalendarAssistantDraft.Ready)
        assertEquals(listOf(overnight, booking), current.calendar.events)
    }
}
