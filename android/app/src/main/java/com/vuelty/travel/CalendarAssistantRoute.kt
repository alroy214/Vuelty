package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.ceil

internal data class AssistantParisPair(val first: Event, val second: Event, val target: ParisWalkTarget)

internal sealed interface AssistantRouteFit {
    data object ExistingSchedule : AssistantRouteFit
    data object NoSafeMove : AssistantRouteFit
    data class Proposed(val change: AssistantChange) : AssistantRouteFit
}

internal data class AssistantCheckedRoute(
    val pair: AssistantParisPair, val evidence: ParisDirectedWalkReview, val minutes: Int, val fit: AssistantRouteFit,
)

private fun matchesPlace(event: Event, name: String): Boolean =
    event.title.trim().equals(name, ignoreCase = true) || event.location.trim().equals(name, ignoreCase = true)

internal fun assistantParisPair(workspace: CalendarWorkspace, date: LocalDate): AssistantParisPair? {
    if (workspace.trip.demo || !workspace.trip.destinations.trim().equals("Paris, France", ignoreCase = true) ||
        date !in workspace.trip.start..workspace.trip.end
    ) return null
    val stops = workspace.calendar.events.filter { it.date == date && it.category == Category.SIGHTSEEING }
    val first = stops.singleOrNull { matchesPlace(it, "Jardin Nelson Mandela") } ?: return null
    val second = stops.singleOrNull {
        matchesPlace(it, "Jardin des Tuileries") || matchesPlace(it, "Parc Monceau")
    } ?: return null
    val target = if (matchesPlace(second, "Parc Monceau")) ParisWalkTarget.MONCEAU else ParisWalkTarget.TUILERIES
    return AssistantParisPair(first, second, target)
}

internal fun fitAssistantRoute(
    pair: AssistantParisPair,
    workspace: CalendarWorkspace,
    zone: ZoneId,
    now: Instant,
    minutes: Int,
): AssistantRouteFit {
    if (zone != parisReviewZone || minutes !in 1..75) return AssistantRouteFit.NoSafeMove
    val firstEnd = pair.first.end?.takeIf { it > pair.first.start } ?: return AssistantRouteFit.NoSafeMove
    val secondEnd = pair.second.end?.takeIf { it > pair.second.start } ?: return AssistantRouteFit.NoSafeMove
    val date = pair.first.date
    if (date != pair.second.date || now.atZone(zone).toLocalDate() != date) return AssistantRouteFit.NoSafeMove
    val depart = date.atTime(firstEnd)
    val localNow = now.atZone(zone).toLocalDateTime()
    val walkStart = maxOf(depart, localNow.plusSeconds(59).truncatedTo(ChronoUnit.MINUTES))
    val arrival = walkStart.plusMinutes(minutes.toLong())
    if (arrival.toLocalDate() != date) return AssistantRouteFit.NoSafeMove
    val other = workspace.calendar.events.filter { it.date == date && it.id != pair.first.id && it.id != pair.second.id }
    // Explicit time-zone records may represent overnight or remote events; don't infer availability.
    if (workspace.eventsWithTimingRecord.isNotEmpty() ||
        other.any { event ->
            val end = event.end?.takeIf { it > event.start } ?: return@any true
            event.start < arrival.toLocalTime() && walkStart.toLocalTime() < end
        }
    ) return AssistantRouteFit.NoSafeMove
    if (pair.second.start >= arrival.toLocalTime()) return AssistantRouteFit.ExistingSchedule
    if (pair.second.locked) return AssistantRouteFit.NoSafeMove
    val end = arrival.plusNanos(ChronoUnit.NANOS.between(pair.second.start, secondEnd))
    if (end.toLocalDate() != date) return AssistantRouteFit.NoSafeMove
    val updated = pair.second.copy(start = arrival.toLocalTime(), end = end.toLocalTime())
    if (validate(updated, other + pair.first) != null) return AssistantRouteFit.NoSafeMove
    return AssistantRouteFit.Proposed(AssistantChange(pair.second, updated, workspace.calendar.revision))
}

internal fun readCalendarAssistantRoute(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    date: LocalDate,
    clock: () -> Instant,
    sources: ParisWalkReviewSources,
): AssistantCheckedRoute? {
    val pair = assistantParisPair(workspace, date) ?: return null
    val rev = workspace.calendar.revision
    val before = repository.savedDayQuestionSnapshot(workspace.trip.id, date, rev) ?: return null
    if (before.confirmedZone != parisReviewZone || before.timeline.trip != workspace.trip) return null
    val context = DayPreviewContext(workspace.trip.id, rev, date, parisReviewZone)
    val result = readSelectedWalk(repository, workspace, context, clock) { scope, now ->
        readParisDirectedWalk(scope, now, pair.target, sources.route)
    } ?: return null
    if (before != repository.savedDayQuestionSnapshot(workspace.trip.id, date, rev)) return null
    val minutes = ceil(result.durationSeconds / 60).toInt()
    return AssistantCheckedRoute(pair, result, minutes, fitAssistantRoute(pair, workspace, context.zone, clock(), minutes))
}
