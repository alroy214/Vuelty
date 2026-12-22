package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** A deterministic shortlist from the already-open guide, never a search or relevance ranking. */
internal fun firstGuideDaySuggestions(listings: List<String>): List<String> =
    listings.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(2)

internal fun guideTravelBuffer(raw: String): Long? = if (raw.isBlank()) 0 else
    raw.trim().takeIf { it.matches(Regex("[0-9]{1,3}")) }?.toLongOrNull()?.takeIf { it in 0..180 }

internal data class GuideDayActivity(val title: String, val minutes: Long)
internal data class GuideDayOrder(
    val page: TravelGuidePage, val date: LocalDate, val notBefore: LocalTime,
    val first: GuideDayActivity, val second: GuideDayActivity, val travelBufferMinutes: Long = 0,
    val restMinutes: Long = 0,
) {
    fun reversed() = copy(first = second, second = first)
}

internal data class GuideDayOrderDraft(
    val order: GuideDayOrder, val changes: List<AssistantChange>, val zone: ZoneId,
    val starts: Map<String, Instant>, val checkedAt: Instant,
) {
    fun isFresh(now: Instant): Boolean = now >= checkedAt && now < checkedAt.plusSeconds(600)
}

internal fun fitGuideDayOrder(
    order: GuideDayOrder,
    workspace: CalendarWorkspace,
    snapshot: SavedDayQuestionSnapshot,
    now: Instant,
    zone: ZoneId,
): GuideDayOrderDraft {
    val empty = GuideDayOrderDraft(order, emptyList(), zone, emptyMap(), now)
    if (snapshot.timeline.trip != workspace.trip || snapshot.timeline.revision != workspace.calendar.revision) return empty
    val localNow = now.atZone(zone)
    if (order.date < localNow.toLocalDate()) return empty
    val earliest = if (order.date == localNow.toLocalDate())
        localNow.plusMinutes(1).takeIf { it.toLocalDate() == order.date }
            ?.toLocalTime()?.withSecond(0)?.withNano(0) ?: LocalTime.MAX
    else LocalTime.MIDNIGHT
    val changes = assistantGuidePair(order.page, order.first.title, order.second.title,
        maxOf(order.notBefore, earliest), order.first.minutes, order.second.minutes, workspace, order.date,
        order.travelBufferMinutes, order.restMinutes)
    val visits = listOf(order.first, order.second)
    if (changes.size != visits.size ||
        changes.zip(visits).any { (change, visit) ->
            !assistantBreakFitsClock(change.after, snapshot, zone, now, visit.minutes)
        }
    ) return empty
    val second = changes.last().after
    val reserved = order.travelBufferMinutes + order.restMinutes
    if (reserved > 0 && !assistantBreakFitsClock(
            second.copy(start = second.start.minusMinutes(reserved)), snapshot, zone, now,
            order.second.minutes + reserved,
        )
    ) return empty
    val starts = changes.associate { change ->
        val event = change.after
        event.title to event.date.atTime(event.start).atZone(zone).toInstant()
    }
    return empty.copy(changes = changes, starts = starts)
}

internal data class GuideDayBreak(val change: AssistantChange, val startsAt: Instant)

internal fun fitGuideDayBreak(
    draft: GuideDayOrderDraft,
    title: String,
    minutes: Long,
    workspace: CalendarWorkspace,
    snapshot: SavedDayQuestionSnapshot,
    now: Instant,
): GuideDayBreak? {
    if (minutes !in 5..180 || !draft.isFresh(now) || draft.changes.size != 2 ||
        snapshot.timeline.trip != workspace.trip || snapshot.timeline.revision != workspace.calendar.revision ||
        draft.changes.any { it.revision != workspace.calendar.revision }
    ) return null
    val anchor = draft.changes.last().after
    val end = anchor.end ?: return null
    val occupied = workspace.copy(calendar = workspace.calendar.copy(
        events = workspace.calendar.events + draft.changes.map { it.after },
    ))
    val request = AssistantHorizonRequest.Break(anchor.date, minutes, end)
    val candidate = assistantBreak(request, occupied, title, end) as? CalendarAssistantDraft.Ready ?: return null
    val event = candidate.change.after
    if (!assistantBreakFitsClock(event, snapshot, draft.zone, now, minutes)) return null
    return GuideDayBreak(candidate.change, event.date.atTime(event.start).atZone(draft.zone).toInstant())
}
