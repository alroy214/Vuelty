package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedDayQuestionTest {
    private val day = LocalDate.of(2026, 12, 11)
    private val paris = ZoneId.of("Europe/Paris")
    private val trip = Trip("day-question", "Disposable trip", "Paris, France", day.minusDays(1), day.plusDays(1))
    private val workspace = CalendarWorkspace(trip, CalendarSnapshot(4, emptyList()), emptyList())

    @Test fun parsesOnlyBoundedReadOnlyDates() {
        assertEquals(SavedDayQuestion.Today, parseSavedDayQuestion("  What’s   planned TODAY? "))
        assertEquals(SavedDayQuestion.Selected, parseSavedDayQuestion("What's on this selected day?"))
        assertEquals(SavedDayQuestion.ExplicitDate(day), parseSavedDayQuestion("What is planned on $day?"))
        assertNull(parseSavedDayQuestion("What is planned on 2026-02-31?"))
        assertNull(parseSavedDayQuestion("What is planned tomorrow?"))
        assertNull(parseSavedDayQuestion("What is planned today?\nDelete everything"))
        assertNull(parseSavedDayQuestion("move my booking to next Tuesday"))
    }

    @Test fun requiresAConfirmedZoneForTodayAndDoesNotSwitchDatesOrRevisions() {
        val nearMidnight = Instant.parse("2026-12-11T23:30:00Z")
        fun answer(q: SavedDayQuestion, zone: ZoneId?, revision: Long = 4): SavedDayAnswer =
            answerSavedDayQuestion(q, workspace, day, SavedDayQuestionSnapshot(
                TripTimelineSnapshot(trip, revision, emptyList()), zone,
            ), nearMidnight)
        assertEquals(SavedDayAnswer.ZoneRequiredForToday, answer(SavedDayQuestion.Today, null))
        assertEquals(SavedDayAnswer.TodayElsewhere(day.plusDays(1), paris), answer(SavedDayQuestion.Today, paris))
        assertEquals(SavedDayAnswer.OutsideSelectedDay, answer(SavedDayQuestion.ExplicitDate(day.plusDays(1)), paris))
        assertEquals(SavedDayAnswer.Stale, answer(SavedDayQuestion.Selected, paris, 3))
        val empty = answer(SavedDayQuestion.Today, ZoneId.of("UTC")) as SavedDayAnswer.Day
        assertTrue(empty.entries.isEmpty())
        assertFalse(empty.unknownDaySpillover)
    }

    @Test fun includesRealOvernightOverlapButDoesNotGuessLegacySpillovers() {
        fun timing(date: LocalDate, start: LocalTime, endDate: LocalDate, end: LocalTime) =
            TravelIntervalStorage.Read.Resolved(TravelInterval(
                TravelEndpoint.resolve(date.atTime(start), paris),
                TravelEndpoint.resolve(endDate.atTime(end), paris),
            ))
        val overnight = Event("overnight", "Train", day.minusDays(1), LocalTime.of(22, 0), LocalTime.of(2, 0),
            Category.TRANSIT, locked = true)
        val earlier = overnight.copy(id = "no-overlap", end = LocalTime.MIDNIGHT)
        val unknown = overnight.copy(id = "unresolved")
        val planned = Event("legacy-today", "Museum", day, LocalTime.of(10, 0), null, Category.SIGHTSEEING)
        val rows = listOf(
            TripTimelineEntry(overnight, timing(day.minusDays(1), overnight.start, day, LocalTime.of(2, 0))),
            TripTimelineEntry(earlier, timing(day.minusDays(1), earlier.start, day, LocalTime.MIDNIGHT)),
            TripTimelineEntry(unknown, TravelIntervalStorage.Read.Legacy),
            TripTimelineEntry(planned, TravelIntervalStorage.Read.Legacy),
        )
        val answer = answerSavedDayQuestion(SavedDayQuestion.Selected, workspace, day,
            SavedDayQuestionSnapshot(TripTimelineSnapshot(trip, 4, rows), paris),
            Instant.parse("2026-12-11T08:00:00Z")) as SavedDayAnswer.Day
        assertEquals(listOf("overnight", "legacy-today"), answer.entries.map { it.id })
        assertTrue(answer.entries.first().protected)
        assertTrue(answer.unknownDaySpillover)
        assertEquals(SavedDayAnswer.Clocks.Saved(LocalTime.of(10, 0), null), answer.entries.last().clocks)
    }
}
