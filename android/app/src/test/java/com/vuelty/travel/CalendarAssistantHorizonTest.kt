package com.vuelty.travel

import java.time.Instant
import java.time.ZoneId
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarAssistantHorizonTest {
    private val today = LocalDate.of(2026, 12, 12)
    private val selected = today.plusDays(2)
    private val trip = Trip(title = "Trip", destinations = "Nantes, France", start = today, end = today.plusDays(35))
    private fun time(value: String) = LocalTime.parse(value)
    private fun workspace(vararg events: Event) =
        CalendarWorkspace(trip, CalendarSnapshot(8, events.toList()), emptyList())
    private fun event(id: String, title: String, start: String, end: String, category: Category = Category.OTHER) =
        Event(id, title, today, time(start), time(end), category)

    @Test fun understandsRangeRelativeDatesAndCommonFreeText() {
        assertEquals(AssistantHorizonRequest.Week(selected), assistantHorizonRequest("אפשר לתכנן לי את השבוע?", selected, today))
        assertEquals(AssistantHorizonRequest.Day(today.plusDays(1)), assistantHorizonRequest("please plan tomorrow", selected, today))
        assertEquals(AssistantHorizonRequest.Break(today.plusMonths(1), 30, null),
            assistantHorizonRequest("תוסיף לי הפסקה בעוד חודש", selected, today))
        assertEquals(AssistantHorizonRequest.Break(today.plusDays(1), 20, null),
            assistantHorizonRequest("Can you add me a 20-minute break tomorrow?", selected, today))
        assertEquals(AssistantHorizonRequest.Replan(today, true), assistantHorizonRequest("לתכנן את המסלול מחדש היום", selected, today))
        assertEquals(AssistantHorizonRequest.ClarifyDate, assistantHorizonRequest("add a break today or in a month", selected, today))
        assertNull(assistantHorizonRequest("Add coffee at 14:00", selected, today))
    }

    @Test fun interpretsLodgingInDestinationTimeAndRejectsAmbiguousNights() {
        val nantesToday = today.plusDays(1)
        assertEquals(AssistantHorizonRequest.Stay(nantesToday),
            assistantHorizonRequest("איפה לישון הלילה?", selected, today, nantesToday))
        assertEquals(AssistantHorizonRequest.Stay(nantesToday.plusDays(1)),
            assistantHorizonRequest("Find a hotel tomorrow", selected, today, nantesToday))
        assertEquals(AssistantHorizonRequest.Stay(selected),
            assistantHorizonRequest("Where can I sleep?", selected, today))
        assertEquals(AssistantHorizonRequest.ClarifyDate,
            assistantHorizonRequest("Find a hotel tonight or tomorrow", selected, today))
        assertEquals(AssistantHorizonRequest.ClarifyDate,
            assistantHorizonRequest("Find a hotel for next week", selected, today))
        assertNull(assistantHorizonRequest("Add Hotel Paris at 14:00", selected, today))
    }

    @Test fun interpretsActivityWeekRequestsWithoutStartingInThePast() {
        assertEquals(AssistantHorizonRequest.Week(today, activities = true),
            assistantHorizonRequest("fill my week with activities", selected.minusDays(4), today))
        assertEquals(AssistantHorizonRequest.Week(today.plusWeeks(1), activities = true),
            assistantHorizonRequest("fill next week with activities", selected, today))
        assertEquals(AssistantHorizonRequest.Week(selected, activities = true),
            assistantHorizonRequest("תמלא לי את השבוע בפעילויות", selected, today))
    }

    @Test fun distinguishesPlanningFromReadingTheWeek() {
        val past = today.minusDays(3)
        assertEquals(AssistantHorizonRequest.Week(today),
            assistantHorizonRequest("plan my week", past, today))
        assertEquals(AssistantHorizonRequest.Week(today),
            assistantHorizonRequest("What should I do this week?", past, today))
        assertEquals(AssistantHorizonRequest.Week(past, activities = false),
            assistantHorizonRequest("Show my week", past, today))
    }

    @Test fun pausesAfterABookingAndNeverWritesByItself() {
        val fixed = event("train", "Train", "10:00", "11:00", Category.TRANSIT).copy(locked = true)
        val read = workspace(fixed)
        val proposal = assistantBreak(AssistantHorizonRequest.Break(today, 20, time("10:45")),
            read, "Break", time("09:00")) as CalendarAssistantDraft.Ready
        assertEquals(time("11:00"), proposal.change.after.start)
        assertEquals(time("11:20"), proposal.change.after.end)
        assertEquals(listOf(fixed), read.calendar.events)
        assertEquals(8L, proposal.change.revision)
    }

    @Test fun rejectsRepeatedClockHoursAndAbsoluteTravelOverlap() {
        val berlin = ZoneId.of("Europe/Berlin")
        val clockChange = LocalDate.of(2026, 10, 25)
        val repeated = event("break", "Break", "02:15", "02:45").copy(date = clockChange)
        assertFalse(assistantBreakFitsClock(repeated,
            SavedDayQuestionSnapshot(TripTimelineSnapshot(trip, 8L, emptyList()), berlin),
            berlin, Instant.EPOCH, 30L))

        val booking = event("train", "Train", "10:00", "11:00", Category.TRANSIT).copy(locked = true)
        val euroClock = TravelIntervalStorage.decode("1|${today}T10:00|Europe/London|Z|${today}T11:00|Europe/London|Z")
        val snapshot = SavedDayQuestionSnapshot(
            TripTimelineSnapshot(trip, 8L, listOf(TripTimelineEntry(booking, euroClock))), berlin)
        val startInTravel = event("break", "Break", "11:00", "11:30")
        val startAfter = event("break", "Break", "12:00", "12:30")
        assertFalse(assistantBreakFitsClock(startInTravel, snapshot, berlin, Instant.EPOCH, 30L))
        assertTrue(assistantBreakFitsClock(startAfter, snapshot, berlin, Instant.EPOCH, 30L))
    }

    @Test fun clipsOnlyToTripBoundsAndMovesOnlyFlexibleItems() {
        val anchor = event("train", "Train", "10:00", "11:00", Category.TRANSIT)
        val open = event("coffee", "Coffee", "13:00", "13:30")
        val moved = assistantReplan(workspace(anchor, open), today, time("09:00"))
        assertEquals(listOf("coffee"), moved.map { it.after.id })
        assertEquals(time("11:00"), moved.single().after.start)
        val week = assistantWeek(workspace(), today.minusDays(2))
        assertEquals((0L..4L).map(today::plusDays), week.map { it.day })
    }
}
