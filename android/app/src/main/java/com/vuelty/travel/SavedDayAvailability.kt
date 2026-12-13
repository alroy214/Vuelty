package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

private val freeAfterQuestion = Regex("""do i have (\d{1,3}) minutes free after (\d{2}:\d{2})""")

internal fun parseFreeAfterQuestion(canonical: String): SavedDayQuestion.FreeAfter? {
    val match = freeAfterQuestion.matchEntire(canonical) ?: return null
    val minutes = match.groupValues[1].toInt().takeIf { it in 5..180 } ?: return null
    val time = runCatching { LocalTime.parse(match.groupValues[2]) }.getOrNull() ?: return null
    return SavedDayQuestion.FreeAfter(minutes, time)
}

internal sealed interface SavedDayAvailability {
    data object MissingZone : SavedDayAvailability
    data object AmbiguousStart : SavedDayAvailability
    data object PastStart : SavedDayAvailability
    data object UnknownEventTiming : SavedDayAvailability
    data class NoSlot(val minutes: Int) : SavedDayAvailability
    data class Slot(val minutes: Int, val start: ZonedDateTime, val end: ZonedDateTime) : SavedDayAvailability
}

/** Finds an elapsed-duration gap in saved events, not provider availability or travel feasibility. */
internal fun findSavedDayAvailability(
    question: SavedDayQuestion.FreeAfter,
    day: LocalDate,
    snapshot: SavedDayQuestionSnapshot,
    now: Instant,
): SavedDayAvailability {
    val zone = snapshot.confirmedZone ?: return SavedDayAvailability.MissingZone
    val localStart = day.atTime(question.start)
    val offset = zone.rules.getValidOffsets(localStart).singleOrNull() ?: return SavedDayAvailability.AmbiguousStart
    val start = localStart.toInstant(offset)
    if (start < now) return SavedDayAvailability.PastStart
    val end = day.plusDays(1).atStartOfDay(zone).toInstant()
    val seconds = question.minutes * 60L
    if (start.plusSeconds(seconds) > end) return SavedDayAvailability.NoSlot(question.minutes)

    val overlapping = mutableListOf<TravelInterval>()
    for ((event, timing) in snapshot.timeline.entries) {
        if (timing is TravelIntervalStorage.Read.Resolved) {
            val interval = timing.interval
            if (interval.start.instant < end && interval.end.instant > start) overlapping += interval
        } else if (event.date <= day.plusDays(2)) {
            // Nearby civil dates may differ by time zone; older unresolved entries may still cross into this day.
            return SavedDayAvailability.UnknownEventTiming
        }
    }
    fun slot(from: Instant) = SavedDayAvailability.Slot(
        question.minutes, from.atZone(zone), from.plusSeconds(seconds).atZone(zone),
    )
    var next = start
    for (interval in overlapping.sortedBy { it.start.instant }) {
        if (next.plusSeconds(seconds) <= interval.start.instant) return slot(next)
        next = maxOf(next, interval.end.instant)
        if (next.plusSeconds(seconds) > end) return SavedDayAvailability.NoSlot(question.minutes)
    }
    return slot(next)
}
