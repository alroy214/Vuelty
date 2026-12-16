package com.vuelty.travel

import java.time.Instant

internal enum class GuidePace(val minimumRest: Long) {
    Relaxed(45), Balanced(25), Intensive(10),
}

internal sealed interface GuidePaceComparison {
    data object Stale : GuidePaceComparison
    data object ConfirmDayZone : GuidePaceComparison
    data class Ready(val options: List<GuidePaceOption>) : GuidePaceComparison
}

internal data class GuidePaceOption(val pace: GuidePace, val draft: GuideDayOrderDraft?)

internal fun compareGuidePaces(
    current: GuideDayOrderDraft,
    rest: Map<GuidePace, Long>,
    workspace: CalendarWorkspace,
    snapshot: SavedDayQuestionSnapshot?,
    now: Instant,
): GuidePaceComparison {
    val revision = workspace.calendar.revision
    if (snapshot == null || snapshot.timeline.trip != workspace.trip || snapshot.timeline.revision != revision ||
        !current.isFresh(now) || current.changes.size != 2 ||
        current.changes.any { it.revision != revision || it.before != null } ||
        rest.keys != GuidePace.entries.toSet() || rest.values.any { it !in 0..180 }
    ) return GuidePaceComparison.Stale
    val zone = snapshot.confirmedZone ?: return GuidePaceComparison.ConfirmDayZone
    return GuidePaceComparison.Ready(GuidePace.entries.map { pace ->
        val fitted = fitGuideDayOrder(current.order.copy(restMinutes = rest.getValue(pace)), workspace, snapshot, now, zone)
        val staged = fitted.takeIf { it.changes.size == 2 }?.let { fit ->
            fit.copy(changes = fit.changes.zip(current.changes).map { (change, original) ->
                change.copy(after = change.after.copy(id = original.after.id))
            })
        }
        GuidePaceOption(pace, staged)
    })
}
