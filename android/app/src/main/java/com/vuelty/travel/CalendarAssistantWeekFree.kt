package com.vuelty.travel

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal data class AssistantWeekFreeRequest(val minutes: Long, val nextWeek: Boolean, val after: LocalTime)

private val weekFree = Regex(
    """^(?:please )?(?:find|show)(?: me)? ([0-9]{1,3}) (?:minutes?|mins?) free (this|next) week(?: after ((?:[01]?[0-9]|2[0-3]):[0-5][0-9]))?[.?!]?$""",
    RegexOption.IGNORE_CASE,
)

internal fun parseAssistantWeekFree(raw: String): AssistantWeekFreeRequest? {
    if (raw.length > 180 || raw.any(Char::isISOControl)) return null
    val match = weekFree.matchEntire(raw.trim()) ?: return null
    val minutes = match.groupValues[1].toLong().takeIf { it in 5..180 } ?: return null
    val after = match.groupValues[3].takeIf(String::isNotEmpty)
        ?.let { LocalTime.parse(it.padStart(5, '0')) } ?: LocalTime.MIDNIGHT
    return AssistantWeekFreeRequest(minutes, match.groupValues[2].equals("next", true), after)
}

internal data class AssistantWeekFreeDay(
    val date: LocalDate,
    val zone: ZoneId,
    val usesDeviceClock: Boolean,
    val slot: Pair<LocalTime, LocalTime>?,
)

/** Read-only calendar availability; never calls a provider or marks an appointment as movable. */
internal fun makeAssistantWeekFree(
    request: AssistantWeekFreeRequest,
    workspace: CalendarWorkspace,
    selected: LocalDate,
    now: Instant,
    deviceZone: ZoneId,
    readDay: (LocalDate) -> SavedDayQuestionSnapshot?,
): List<AssistantWeekFreeDay>? {
    fun read(day: LocalDate) = readDay(day)?.takeIf {
        it.timeline.trip == workspace.trip && it.timeline.revision == workspace.calendar.revision
    }
    val selectedDay = read(selected) ?: return null
    val reference = selectedDay.confirmedZone ?: deviceZone
    val monday = now.atZone(reference).toLocalDate().with(DayOfWeek.MONDAY)
        .plusWeeks(if (request.nextWeek) 1 else 0)
    val result = mutableListOf<AssistantWeekFreeDay>()
    for (index in 0L..6L) {
        val day = monday.plusDays(index)
        if (day !in workspace.trip.start..workspace.trip.end) continue
        val saved = if (day == selected) selectedDay else read(day) ?: return null
        val explicitZone = saved.confirmedZone ?: selectedDay.confirmedZone
        val zone = explicitZone ?: deviceZone
        val localNow = now.atZone(zone)
        if (day < localNow.toLocalDate()) continue
        val earliest = if (day == localNow.toLocalDate())
            localNow.plusMinutes(1).takeIf { it.toLocalDate() == day }?.toLocalTime()
                ?.withSecond(0)?.withNano(0) ?: LocalTime.MAX
        else LocalTime.MIDNIGHT
        val draft = assistantBreak(AssistantHorizonRequest.Break(day, request.minutes, request.after),
            workspace, "Free calendar time", earliest)
        val slot = (draft as? CalendarAssistantDraft.Ready)?.change?.after?.let { event ->
            if (assistantBreakFitsClock(event, saved, zone, now, request.minutes)) {
                event.start to checkNotNull(event.end)
            } else null
        }
        result.add(AssistantWeekFreeDay(day, zone, explicitZone == null, slot))
    }
    return result
}
