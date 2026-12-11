package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

internal sealed interface SavedDayQuestion {
    data class FreeAfter(val minutes: Int, val start: LocalTime) : SavedDayQuestion
    data object Selected : SavedDayQuestion
    data object Today : SavedDayQuestion
    data class ExplicitDate(val date: LocalDate) : SavedDayQuestion
}

private val explicitDayQuestion = Regex("""what is planned on (\d{4}-\d{2}-\d{2})""")
internal const val MAX_SAVED_DAY_QUESTION_LENGTH = 120

/** A deliberately small, offline grammar for read-only calendar questions. */
internal fun parseSavedDayQuestion(text: String): SavedDayQuestion? {
    if (text.length !in 1..MAX_SAVED_DAY_QUESTION_LENGTH || text.any { it.isISOControl() }) return null
    val canonical = text.trim().lowercase(Locale.ROOT).replace('’', '\'')
        .replace(Regex(" +"), " ").removeSuffix("?").trimEnd()
        .replace("what's ", "what is ").replace("what is on ", "what is planned on ")
    return when (canonical) {
        "what is planned on the selected day", "what is planned on this selected day",
        "what is planned on the selected date", "what is planned on this selected date" -> SavedDayQuestion.Selected
        "what is planned today" -> SavedDayQuestion.Today
        else -> parseFreeAfterQuestion(canonical) ?: explicitDayQuestion.matchEntire(canonical)?.groupValues?.get(1)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { SavedDayQuestion.ExplicitDate(it) }
    }
}

internal data class SavedDayQuestionSnapshot(val timeline: TripTimelineSnapshot, val confirmedZone: ZoneId?)

internal sealed interface SavedDayAnswer {
    data object Unsupported : SavedDayAnswer
    data object Stale : SavedDayAnswer
    data object ReadFailed : SavedDayAnswer
    data object OutsideSelectedDay : SavedDayAnswer
    data class Availability(val result: SavedDayAvailability) : SavedDayAnswer
    data object ZoneRequiredForToday : SavedDayAnswer
    data class TodayElsewhere(val date: LocalDate, val zone: ZoneId) : SavedDayAnswer
    data class Day(
        val date: LocalDate, val zone: ZoneId?, val entries: List<Entry>, val unknownDaySpillover: Boolean,
    ) : SavedDayAnswer
    data class Entry(val id: String, val title: String, val protected: Boolean, val clocks: Clocks)
    sealed interface Clocks {
        data class Resolved(val start: ZonedDateTime, val end: ZonedDateTime) : Clocks
        data class Saved(val start: LocalTime, val end: LocalTime?) : Clocks
    }
}

internal fun answerSavedDayQuestion(
    question: SavedDayQuestion,
    workspace: CalendarWorkspace,
    selectedDay: LocalDate,
    snapshot: SavedDayQuestionSnapshot,
    now: Instant,
): SavedDayAnswer {
    val trip = workspace.trip
    if (trip.demo || selectedDay !in trip.start..trip.end ||
        snapshot.timeline.trip != trip || snapshot.timeline.revision != workspace.calendar.revision
    ) return SavedDayAnswer.Stale
    val zone = snapshot.confirmedZone
    when (question) {
        is SavedDayQuestion.FreeAfter -> return SavedDayAnswer.Availability(
            findSavedDayAvailability(question, selectedDay, snapshot, now),
        )
        SavedDayQuestion.Selected -> Unit
        is SavedDayQuestion.ExplicitDate ->
            if (question.date != selectedDay) return SavedDayAnswer.OutsideSelectedDay
        SavedDayQuestion.Today -> {
            if (zone == null) return SavedDayAnswer.ZoneRequiredForToday
            val today = now.atZone(zone).toLocalDate()
            if (today != selectedDay) return SavedDayAnswer.TodayElsewhere(today, zone)
        }
    }
    val dayStart = zone?.let { selectedDay.atStartOfDay(it).toInstant() }
    val dayEnd = zone?.let { selectedDay.plusDays(1).atStartOfDay(it).toInstant() }
    val rows = snapshot.timeline.entries.mapNotNull { (event, timing) ->
        val clocks = if (timing is TravelIntervalStorage.Read.Resolved &&
            zone != null && dayStart != null && dayEnd != null
        ) {
            val interval = timing.interval
            if (interval.start.instant >= dayEnd || interval.end.instant <= dayStart) return@mapNotNull null
            SavedDayAnswer.Clocks.Resolved(interval.start.instant.atZone(zone), interval.end.instant.atZone(zone))
        } else {
            if (event.date != selectedDay) return@mapNotNull null
            SavedDayAnswer.Clocks.Saved(event.start, event.end)
        }
        SavedDayAnswer.Entry(event.id, event.title, event.locked, clocks)
    }.sortedWith(compareBy<SavedDayAnswer.Entry> {
        when (val clocks = it.clocks) {
            is SavedDayAnswer.Clocks.Resolved -> if (clocks.start.toLocalDate() < selectedDay)
                LocalTime.MIDNIGHT else clocks.start.toLocalTime()
            is SavedDayAnswer.Clocks.Saved -> clocks.start
        }
    }.thenBy { it.id })
    // Legacy/invalid rows on nearby dates cannot prove no overlap across the selected day's boundary.
    val unknownSpillover = zone == null || snapshot.timeline.entries.any {
        it.event.date != selectedDay && it.event.date <= selectedDay.plusDays(2) &&
            it.timing !is TravelIntervalStorage.Read.Resolved
    }
    return SavedDayAnswer.Day(selectedDay, zone, rows, unknownSpillover)
}
