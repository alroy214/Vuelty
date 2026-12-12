package com.vuelty.travel

import java.net.URI
import java.time.Instant
import java.time.LocalDate

internal data class AssistantWeekActivity(
    val key: String,
    val published: URI,
    val change: AssistantChange,
    val startsAt: Instant,
)

internal data class AssistantWeekActivities(
    val days: List<AssistantDayGrid>,
    val options: List<AssistantWeekActivity>,
    val supported: Boolean,
    val missingLocalTime: Boolean,
    val checkedAt: Instant,
) {
    fun isFresh(now: Instant): Boolean = now >= checkedAt && now < checkedAt.plusSeconds(600)
}

internal fun buildAssistantWeekActivities(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    first: LocalDate,
    runtime: NantesPreviewRuntime,
    sourceEnabled: Boolean,
): AssistantWeekActivities {
    val checked = runtime.now()
    val days = assistantWeek(workspace, first)
    val supported = sourceEnabled && !workspace.trip.demo &&
        workspace.trip.destinations.trim().equals("Nantes, France", ignoreCase = true)
    if (!supported || days.isEmpty()) return AssistantWeekActivities(days, emptyList(), supported, false, checked)
    val source = runtime.forSingleWeekCheck()
    val used = NantesCandidate.entries.filterTo(mutableSetOf()) { candidate ->
        workspace.calendar.events.any { it.title.equals(candidate.label, ignoreCase = true) }
    }
    val proposals = mutableListOf<AssistantWeekActivity>()
    var missingLocalTime = false
    val revision = workspace.calendar.revision
    for ((date) in days) {
        if (!canPlanNantesActivity(date, checked) || used.size == NantesCandidate.entries.size) continue
        val current = repository.savedDayQuestionSnapshot(workspace.trip.id, date, revision)
            ?.takeIf { it.timeline.trip == workspace.trip }
            ?: return AssistantWeekActivities(days, emptyList(), true, false, checked)
        // A fresh empty calendar has no event clocks to interpret. Use the verified venue's
        // local time for the proposed visit only, without writing or inferring a trip zone.
        val snapshot = if (current.confirmedZone == null && current.timeline.entries.isEmpty())
            current.copy(confirmedZone = nantesGardenZone)
        else current
        if (snapshot.confirmedZone != nantesGardenZone) {
            missingLocalTime = true
            continue
        }
        val hours = listOfNotNull(
            if (NantesCandidate.Botanical !in used)
                source.readGardenHours(date)?.let { NantesCandidateHours(NantesCandidate.Botanical, it) } else null,
            if (NantesCandidate.Moat !in used)
                source.readMoatGardenHours(date)?.let { NantesCandidateHours(NantesCandidate.Moat, it) } else null,
        )
        val option = nantesDayOptions(date, snapshot, runtime.now(), hours).firstOrNull() ?: continue
        val candidate = option.candidate
        val slot = option.slot
        val after = Event(title = candidate.label, date = date, start = slot.start.toLocalTime(),
            end = slot.end.toLocalTime(), category = Category.SIGHTSEEING, location = "${candidate.label}, Nantes",
            notes = "Published grounds hours checked $checked. No reservation or live admission guarantee.\nSource: ${candidate.published}")
        if (validate(after, workspace.calendar.events) != null) continue
        used.add(candidate)
        proposals.add(AssistantWeekActivity(candidate.name, candidate.published, AssistantChange(null, after, revision),
            slot.start.toInstant()))
    }
    val result = AssistantWeekActivities(days, proposals, true, missingLocalTime, checked)
    val now = runtime.now()
    if (!result.isFresh(now) || repository.workspace(workspace.trip.id).calendar.revision != revision) {
        return result.copy(options = emptyList())
    }
    return result.copy(options = result.options.filter { it.startsAt > now })
}
