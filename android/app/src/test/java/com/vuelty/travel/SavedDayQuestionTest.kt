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

    @Test fun findsFirstGapAfterOvernightAndOverlappingSavedEvents() {
        val entries = listOf(
            resolved("protected-overnight", day.minusDays(1), "21:00", day, "09:30"),
            resolved("overlapping", day, "09:25", day, "10:15"),
            resolved("next", day, "10:45", day, "11:00"),
        )
        val answer = availability("Do I have 30 minutes free after 09:00?", entries) as SavedDayAvailability.Slot
        assertEquals(LocalTime.of(10, 15), answer.start.toLocalTime())
        assertEquals(LocalTime.of(10, 45), answer.end.toLocalTime())
        assertEquals(day, answer.start.toLocalDate())
    }

    @Test fun refusesMissingZoneUnknownTimingPastStartAndOvernightGap() {
        val unknown = resolved("unknown", day.minusDays(1), "21:00", day, "09:30")
            .copy(timing = TravelIntervalStorage.Read.Legacy)
        val query = "Do I have 30 minutes free after 09:00?"
        assertEquals(SavedDayAvailability.MissingZone, availability(query, zone = null))
        assertEquals(SavedDayAvailability.UnknownEventTiming, availability(query, listOf(unknown)))
        assertEquals(SavedDayAvailability.PastStart, availability(query, now = Instant.parse("2026-12-11T08:00:01Z")))
        assertEquals(SavedDayAvailability.NoSlot(30), availability("Do I have 30 minutes free after 23:45?"))
        assertEquals(SavedDayAvailability.NoSlot(30), availability(query, listOf(
            resolved("all-day", day, "09:00", day.plusDays(1), "01:00"),
        )))
    }

    @Test fun rejectsInvalidDurationBadClocksAndNonexistentOrRepeatedLocalTime() {
        assertNull(parseSavedDayQuestion("Do I have 181 minutes free after 09:00?"))
        assertNull(parseSavedDayQuestion("Do I have 30 minutes free after 24:00?"))
        assertNull(parseSavedDayQuestion("Do I have 30 minutes free after 09:00 tomorrow?"))
        val query = parseSavedDayQuestion("Do I have 30 minutes free after 02:30?") as SavedDayQuestion.FreeAfter
        val snapshot = SavedDayQuestionSnapshot(TripTimelineSnapshot(trip, 4, emptyList()), paris)
        for (transition in listOf(LocalDate.of(2026, 3, 29), LocalDate.of(2026, 10, 25))) {
            assertEquals(SavedDayAvailability.AmbiguousStart, findSavedDayAvailability(
                query, transition, snapshot, Instant.EPOCH,
            ))
        }
    }

    private fun availability(
        text: String,
        entries: List<TripTimelineEntry> = emptyList(),
        zone: ZoneId? = paris,
        now: Instant = Instant.parse("2026-12-11T07:00:00Z"),
    ): SavedDayAvailability {
        val query = requireNotNull(parseSavedDayQuestion(text))
        val snapshot = SavedDayQuestionSnapshot(TripTimelineSnapshot(trip, 4, entries), zone)
        return (answerSavedDayQuestion(query, workspace, day, snapshot, now) as SavedDayAnswer.Availability).result
    }

    private fun resolved(id: String, date: LocalDate, start: String, endDate: LocalDate, end: String): TripTimelineEntry {
        val startTime = LocalTime.parse(start)
        val endTime = LocalTime.parse(end)
        return TripTimelineEntry(
            Event(id, id, date, startTime, endTime, Category.TRANSIT, locked = true),
            TravelIntervalStorage.Read.Resolved(TravelInterval(
                TravelEndpoint.resolve(date.atTime(startTime), paris),
                TravelEndpoint.resolve(endDate.atTime(endTime), paris),
            )),
        )
    }
}
