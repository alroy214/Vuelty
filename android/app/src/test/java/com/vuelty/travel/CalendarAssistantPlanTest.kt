package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarAssistantPlanTest {
    private val day = LocalDate.of(2026, 12, 9)
    private val trip = Trip(title = "Trip", destinations = "Nantes, France", start = day, end = day)
    private fun time(value: String) = LocalTime.parse(value)
    private fun event(id: String, title: String, start: String, end: String?, locked: Boolean = false) =
        Event(id, title, day, time(start), end?.let(::time), Category.OTHER, locked = locked)
    private fun workspace(vararg events: Event, timed: Set<String> = emptySet()) =
        CalendarWorkspace(trip, CalendarSnapshot(4, events.toList()), emptyList(), timed)
    private fun draft(prompt: String, workspace: CalendarWorkspace) =
        assistantChange(checkNotNull(calendarAssistantIntent(prompt)), workspace, day)

    @Test fun automaticDaySuggestionsUseOnlyTwoDistinctLoadedListingsInSourceOrder() {
        assertEquals(listOf("Clock Tower", "Port"),
            firstGuideDaySuggestions(listOf("Clock Tower", " clock tower ", "Port", "Another listing")))
        assertEquals(listOf("Clock Tower"), firstGuideDaySuggestions(listOf("Clock Tower", "Clock tower")))
        assertEquals(emptyList<String>(), firstGuideDaySuggestions(emptyList()))
    }

    @Test fun preservesAnExplicitDayWindowWithoutInventingADurationOrDate() {
        assertEquals(GuideDayWindowRequest.Window(time("14:00"), null),
            guideDayWindowRequest("Plan my day after 14:00"))
        assertEquals(GuideDayWindowRequest.Window(time("09:30"), 45L),
            guideDayWindowRequest("Plan the selected day after 9:30 for 45 minutes per activity."))
        assertEquals(GuideDayWindowRequest.Window(time("14:15"), 25L),
            guideDayWindowRequest("תכנן לי את היום אחרי 14:15 למשך 25 דקות לפעילות"))
        assertEquals(GuideDayWindowRequest.Invalid, guideDayWindowRequest("Plan my day after 25:00"))
        assertEquals(GuideDayWindowRequest.Invalid, guideDayWindowRequest("Plan my day after lunch"))
        assertEquals(GuideDayWindowRequest.Invalid,
            guideDayWindowRequest("Plan my day after 14:00 for 0 minutes per activity"))
        assertNull(guideDayWindowRequest("Plan my week"))
    }

    @Test fun recognizesDayPlanningAndTimeEditsInEnglishAndHebrew() {
        assertEquals(CalendarAssistantIntent.Plan, calendarAssistantIntent("plan my day"))
        assertEquals(CalendarAssistantIntent.Plan, calendarAssistantIntent("תכנן לי את היום"))
        val add = CalendarAssistantIntent.Add("קפה", time("14:00"), time("14:45"))
        assertEquals(add, calendarAssistantIntent("תוסיף קפה ב־14:00 עד 14:45"))
        assertEquals(CalendarAssistantIntent.Move("coffee", time("15:00")), calendarAssistantIntent("Move coffee to 15:00"))
        assertNull(calendarAssistantIntent("Add coffee at 25:00"))
        assertNull(calendarAssistantIntent("delete the booking"))
    }

    @Test fun producesRevisionBoundDraftsAndPreservesOriginalEventFields() {
        val old = event("stop", "Coffee", "12:00", "12:45").copy(location = "Cafe", notes = "Reservation not needed")
        val move = draft("move coffee to 14:00", workspace(old)) as CalendarAssistantDraft.Ready
        assertEquals(4L, move.change.revision)
        assertEquals(old, move.change.before)
        assertEquals(old.copy(start = time("14:00"), end = time("14:45")), move.change.after)
        val add = draft("add Market at 17:00", workspace(old)) as CalendarAssistantDraft.Ready
        assertEquals(null, add.change.before)
        assertEquals(time("17:30"), add.change.after.end)
        assertEquals(day, add.change.after.date)
    }

    @Test fun rejectsProtectedZonedConflictingMissingAndAmbiguousEdits() {
        val protected = event("booking", "Train", "10:00", "11:00", true)
        val old = event("stop", "Coffee", "12:00", "12:45")
        assertEquals(CalendarAssistantDraft.Rejected.Protected, draft("move Train to 09:00", workspace(protected)))
        assertEquals(CalendarAssistantDraft.Rejected.Protected, draft("move coffee to 09:00", workspace(old, timed = setOf("stop"))))
        assertEquals(CalendarAssistantDraft.Rejected.Ambiguous, draft("move coffee to 09:00", workspace(old,
            old.copy(id = "repeat", start = time("17:00"), end = time("17:30")))))
        assertEquals(CalendarAssistantDraft.Rejected.NoRoom, draft("add Market at 10:30", workspace(protected)))
        assertEquals(CalendarAssistantDraft.Rejected.NoRoom, draft("add Market at 23:45", workspace()))
        assertEquals(CalendarAssistantDraft.Rejected.NotFound, draft("move Market to 10:30", workspace()))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming, draft("add Market at 15:00",
            workspace(event("unknown", "Unknown window", "12:00", null))))
    }

    @Test fun plansAroundActualEventsWithoutClippingTheCalendar() {
        val windows = assistantWindows(day, listOf(event("booking", "Train", "10:00", "11:00", true)))
        assertEquals(listOf(AssistantWindow(LocalTime.MIDNIGHT, time("10:00")), AssistantWindow(time("11:00"), null)), windows)
        val unknown = assistantWindows(day, listOf(event("incomplete", "Train", "10:00", null, true)))
        assertEquals(listOf(AssistantWindow(LocalTime.MIDNIGHT, time("10:00"))), unknown)
    }

    @Test fun findsARevisionBoundGuideSlotOnlyInsideFreeCalendarTime() {
        val page = TravelGuidePage("Nantes", null, "Nantes")
        val timing = checkNotNull(guideActivityTiming("10:15", "45", findFreeSlot = true))
        val booking = event("train", "Train", "10:00", "11:00", true)
        val next = event("meal", "Lunch", "12:00", "13:00")
        val draft = assistantGuideActivity(page, "Castle visit", timing, workspace(booking, next), day)
            as CalendarAssistantDraft.Ready
        assertEquals(4L, draft.change.revision)
        assertNull(draft.change.before)
        assertEquals(day, draft.change.after.date)
        assertEquals(time("11:00"), draft.change.after.start)
        assertEquals(time("11:45"), draft.change.after.end)
        assertEquals(Category.SIGHTSEEING, draft.change.after.category)
        assertEquals(true, draft.change.after.notes.contains("travel unverified"))
    }

    @Test fun refusesUnknownOrZonedTimingAndMidnightOverflowForGuideSlots() {
        val page = TravelGuidePage("Nantes", null, "Nantes")
        val unknown = event("train", "Train", "10:00", null, true)
        val timing = checkNotNull(guideActivityTiming("10:15", "45", findFreeSlot = true))
        assertNull(guideActivityTiming("09:00", "0", findFreeSlot = true))
        assertNull(guideActivityTiming("09:00", "1440", findFreeSlot = true))
        assertNull(guideActivityTiming("09:00", "10:00", findFreeSlot = true))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming,
            assistantGuideActivity(page, "Castle visit", timing, workspace(unknown), day))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming,
            assistantGuideActivity(page, "Castle visit", timing, workspace(unknown.copy(date = day.minusDays(1))), day))
        assertEquals(CalendarAssistantDraft.Rejected.UnclearTiming,
            assistantGuideActivity(page, "Castle visit", timing, workspace(timed = setOf("train")), day))
        assertEquals(CalendarAssistantDraft.Rejected.NoRoom,
            assistantGuideActivity(page, "Castle visit", GuideActivityTiming.FreeSlot(time("23:30"), 45),
                workspace(), day))
    }
}
