package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal data class GuideWeekVisit(val title: String, val date: LocalDate, val timing: GuideActivityTiming.FreeSlot)
internal data class GuideWeekSelection(val page: TravelGuidePage, val visits: List<GuideWeekVisit>)
internal data class GuideWeekOption(
    val change: AssistantChange, val startsAt: Instant, val zone: ZoneId,
    val page: TravelGuidePage, val visit: GuideWeekVisit,
)
internal data class GuideWeekDraft(val options: List<GuideWeekOption>, val checkedAt: Instant) {
    fun isFresh(now: Instant): Boolean = now >= checkedAt && now < checkedAt.plusSeconds(600)
}

/** Only fit the two explicitly selected activities on their two chosen calendar days. */
internal fun assistantGuideWeek(
    selection: GuideWeekSelection,
    allowedDays: Set<LocalDate>,
    workspace: CalendarWorkspace,
    selectedDay: LocalDate,
    now: Instant,
    deviceZone: ZoneId,
    read: (LocalDate) -> SavedDayQuestionSnapshot?,
): GuideWeekDraft {
    val empty = GuideWeekDraft(emptyList(), now)
    val visits = selection.visits
    if (visits.size != 2 || visits.map { it.date }.toSet().size != 2 ||
        visits.any { it.date !in allowedDays } || visits[0].title.equals(visits[1].title, ignoreCase = true)
    ) return empty
    fun readExact(date: LocalDate) = read(date)?.takeIf {
        it.timeline.trip == workspace.trip && it.timeline.revision == workspace.calendar.revision
    }
    val reference = readExact(selectedDay) ?: return empty
    val options = visits.sortedBy { it.date }.map { visit ->
        val snapshot = if (visit.date == selectedDay) reference else readExact(visit.date) ?: return empty
        val zone = snapshot.confirmedZone ?: reference.confirmedZone ?: deviceZone
        fitGuideWeekVisit(selection.page, visit, workspace, snapshot, zone, now) ?: return empty
    }
    return GuideWeekDraft(options, now)
}

internal sealed interface GuideWeekRefit {
    data class Ready(val option: GuideWeekOption) : GuideWeekRefit
    data object Stale : GuideWeekRefit
    data object NoRoom : GuideWeekRefit
}

internal fun refitGuideWeekOption(
    draft: GuideWeekDraft,
    option: GuideWeekOption,
    notBefore: LocalTime,
    workspace: CalendarWorkspace,
    snapshot: SavedDayQuestionSnapshot?,
    now: Instant,
): GuideWeekRefit {
    if (!draft.isFresh(now) || option.change.revision != workspace.calendar.revision ||
        snapshot == null || snapshot.timeline.trip != workspace.trip ||
        snapshot.timeline.revision != option.change.revision
    ) return GuideWeekRefit.Stale
    val visit = option.visit.copy(timing = option.visit.timing.copy(notBefore = notBefore))
    val replacement = fitGuideWeekVisit(option.page, visit, workspace, snapshot, option.zone, now)
        ?: return GuideWeekRefit.NoRoom
    return GuideWeekRefit.Ready(replacement.copy(change = replacement.change.copy(
        after = replacement.change.after.copy(id = option.change.after.id),
    )))
}

private fun fitGuideWeekVisit(
    page: TravelGuidePage,
    visit: GuideWeekVisit,
    workspace: CalendarWorkspace,
    snapshot: SavedDayQuestionSnapshot,
    zone: ZoneId,
    now: Instant,
): GuideWeekOption? {
    val localNow = now.atZone(zone)
    if (visit.date < localNow.toLocalDate()) return null
    val earliest = if (visit.date == localNow.toLocalDate())
        localNow.plusMinutes(1).takeIf { it.toLocalDate() == visit.date }
            ?.toLocalTime()?.withSecond(0)?.withNano(0) ?: LocalTime.MAX
    else LocalTime.MIDNIGHT
    val timing = visit.timing.copy(notBefore = maxOf(earliest, visit.timing.notBefore))
    val draft = assistantGuideActivity(page, visit.title, timing, workspace, visit.date)
        as? CalendarAssistantDraft.Ready ?: return null
    val event = draft.change.after
    if (!assistantBreakFitsClock(event, snapshot, zone, now, timing.minutes)) return null
    return GuideWeekOption(draft.change, event.date.atTime(event.start).atZone(zone).toInstant(), zone, page, visit)
}
