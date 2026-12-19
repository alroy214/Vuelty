package com.vuelty.travel

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal data class GuideWeekVisit(
    val title: String, val date: LocalDate, val timing: GuideActivityTiming.FreeSlot, val cachedListingAt: Instant? = null,
)
internal data class GuideWeekSelection(val page: TravelGuidePage, val visits: List<GuideWeekVisit>)
internal data class GuideWeekOption(
    val change: AssistantChange, val startsAt: Instant, val zone: ZoneId,
    val page: TravelGuidePage, val visit: GuideWeekVisit,
)
internal data class GuideWeekDraft(
    val options: List<GuideWeekOption>, val checkedAt: Instant, val requestedFloor: LocalTime? = null,
    val unplanned: List<GuideUnplannedDay> = emptyList(),
    val multiDay: Boolean = false,
    val stale: Boolean = false,
) {
    fun isFresh(now: Instant): Boolean = now >= checkedAt && now < checkedAt.plusSeconds(600)
}

/** Only fit the two explicitly selected activities on their two chosen calendar days. */
internal fun assistantGuideWeek(
    selection: GuideWeekSelection,
    allowedDays: Set<LocalDate>,
    workspace: CalendarWorkspace,
    selectedDay: LocalDate,
    now: Instant,
    deviceZone: ZoneId?,
    floor: LocalTime? = null,
    read: (LocalDate) -> SavedDayQuestionSnapshot?,
): GuideWeekDraft {
    val empty = GuideWeekDraft(emptyList(), now, floor)
    val visits = selection.visits
    if (visits.size != 2 || visits.map { it.date }.toSet().size != 2 ||
        visits.any { it.date !in allowedDays || (floor != null && it.timing.notBefore < floor) } || visits[0].title.equals(visits[1].title, ignoreCase = true)
    ) return empty
    fun readExact(date: LocalDate) = read(date)?.takeIf {
        it.timeline.trip == workspace.trip && it.timeline.revision == workspace.calendar.revision
    }
    val reference = readExact(selectedDay) ?: return empty
    val options = visits.sortedBy { it.date }.map { visit ->
        val snapshot = if (visit.date == selectedDay) reference else readExact(visit.date) ?: return empty
        val zone = snapshot.confirmedZone ?: (if (deviceZone != null) reference.confirmedZone ?: deviceZone else null)
            ?: return empty
        fitGuideWeekVisit(selection.page, visit, workspace, snapshot, zone, now) ?: return empty
    }
    return GuideWeekDraft(options, now, floor)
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
    if (draft.requestedFloor?.let { notBefore < it } == true) return GuideWeekRefit.NoRoom
    val visit = option.visit.copy(timing = option.visit.timing.copy(notBefore = notBefore))
    val replacement = fitGuideWeekVisit(option.page, visit, workspace, snapshot, option.zone, now)
        ?: return GuideWeekRefit.NoRoom
    return GuideWeekRefit.Ready(replacement.copy(change = replacement.change.copy(
        after = replacement.change.after.copy(id = option.change.after.id),
    )))
}

internal sealed interface GuideWeekSwap {
    data class Ready(val options: List<GuideWeekOption>) : GuideWeekSwap
    data object Stale : GuideWeekSwap
    data object NoRoom : GuideWeekSwap
}

/** Swap the two draft dates together. The visits keep their own duration, preferred time, and identity. */
internal fun swapGuideWeekVisits(
    draft: GuideWeekDraft,
    options: List<GuideWeekOption>,
    workspace: CalendarWorkspace,
    now: Instant,
    read: (LocalDate) -> SavedDayQuestionSnapshot?,
): GuideWeekSwap {
    val dates = options.map { it.visit.date }
    val revision = workspace.calendar.revision
    if (!draft.isFresh(now) || options.size != 2 || dates.toSet().size != 2 ||
        dates.toSet() != draft.options.map { it.visit.date }.toSet() ||
        options.map { it.change.after.id }.toSet() != draft.options.map { it.change.after.id }.toSet() ||
        options.any { it.change.revision != revision || it.visit.date != it.change.after.date }
    ) return GuideWeekSwap.Stale
    val snapshots = dates.map { date ->
        read(date)?.takeIf { it.timeline.trip == workspace.trip && it.timeline.revision == revision }
            ?: return GuideWeekSwap.Stale
    }
    val replacements = options.mapIndexed { index, option ->
        val target = 1 - index
        val snapshot = snapshots[target]
        val visit = option.visit.copy(date = dates[target])
        val replacement = fitGuideWeekVisit(option.page, visit, workspace, snapshot,
            snapshot.confirmedZone ?: options[target].zone, now) ?: return GuideWeekSwap.NoRoom
        replacement.copy(change = replacement.change.copy(
            after = replacement.change.after.copy(id = option.change.after.id),
        ))
    }
    return GuideWeekSwap.Ready(replacements.sortedBy { it.visit.date })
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
    val change = visit.cachedListingAt?.let { fetched ->
        draft.change.copy(after = event.copy(notes = event.notes + "\nSaved guide listing from $fetched. Not refreshed online."))
    } ?: draft.change
    return GuideWeekOption(change, event.date.atTime(event.start).atZone(zone).toInstant(), zone, page, visit)
}

internal data class GuideUnplannedDay(
    val date: LocalDate, val reason: GuideUnplannedReason, val selectedListing: String? = null,
)
internal enum class GuideUnplannedReason { NotSelected, ConfirmZone, NoFit }

internal fun assistantGuideMultiDay(
    selection: GuideWeekSelection,
    days: List<LocalDate>,
    workspace: CalendarWorkspace,
    now: Instant,
    read: (LocalDate) -> SavedDayQuestionSnapshot?,
): GuideWeekDraft {
    val empty = GuideWeekDraft(emptyList(), now, multiDay = true, stale = true)
    if (days.size !in 1..7 || days != days.distinct().sorted() || days.any { it !in workspace.trip.start..workspace.trip.end } ||
        selection.visits.isEmpty() || selection.visits.size > days.size ||
        selection.visits.map { it.date }.distinct().size != selection.visits.size ||
        selection.visits.map { it.title.trim().lowercase(java.util.Locale.ROOT) }.distinct().size != selection.visits.size ||
        selection.visits.any { it.date !in days }
    ) return empty
    val visits = selection.visits.associateBy { it.date }
    val options = mutableListOf<GuideWeekOption>()
    val skipped = mutableListOf<GuideUnplannedDay>()
    for (date in days) {
        val visit = visits[date]
        if (visit == null) {
            skipped += GuideUnplannedDay(date, GuideUnplannedReason.NotSelected)
            continue
        }
        val snapshot = read(date) ?: return empty
        if (snapshot.timeline.trip != workspace.trip || snapshot.timeline.revision != workspace.calendar.revision) return empty
        val zone = snapshot.confirmedZone
        val option = zone?.let { fitGuideWeekVisit(selection.page, visit, workspace, snapshot, it, now) }
        if (option != null) options += option
        else skipped += GuideUnplannedDay(date, if (zone == null) GuideUnplannedReason.ConfirmZone else GuideUnplannedReason.NoFit, visit.title)
    }
    return GuideWeekDraft(options, now, unplanned = skipped, multiDay = true)
}
