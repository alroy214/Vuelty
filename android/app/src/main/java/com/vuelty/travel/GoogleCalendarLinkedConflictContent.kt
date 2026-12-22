package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.time.OffsetDateTime

@Composable
internal fun GoogleCalendarLinkedConflictContent(review: GoogleLinkedConflictReview, workspace: CalendarWorkspace) {
    if (review.totalConflicts == 0 && review.unresolved == 0) return
    Text(stringResource(R.string.google_calendar_conflicts_title), style = MaterialTheme.typography.titleSmall)
    if (!review.isCurrent(workspace)) {
        Text(stringResource(R.string.google_calendar_conflicts_stale))
        return
    }
    Text(stringResource(R.string.google_calendar_conflicts_read_only))
    if (review.totalConflicts > review.conflicts.size) {
        Text(stringResource(R.string.google_calendar_conflicts_count, review.conflicts.size, review.totalConflicts))
    }
    review.conflicts.forEach { conflict ->
        val local = conflict.local
        Text(local.title, style = MaterialTheme.typography.labelLarge)
        val localTime = "${local.date} · ${local.start}–${local.end ?: "?"}"
        Text(stringResource(R.string.google_calendar_conflicts_local, localTime,
            conflict.localZone?.id ?: stringResource(R.string.google_calendar_conflicts_clock_unknown)))
        if (conflict.kind == GoogleLinkedConflictKind.CANCELLED) {
            Text(stringResource(R.string.google_calendar_conflicts_cancelled))
        } else {
            Text(stringResource(R.string.google_calendar_conflicts_remote, checkNotNull(conflict.remoteTitle),
                conflictTime(checkNotNull(conflict.remoteStart)), conflictTime(checkNotNull(conflict.remoteEnd))))
        }
    }
    if (review.unresolved > 0) {
        Text(stringResource(R.string.google_calendar_conflicts_unresolved, review.unresolved))
    }
}

private fun conflictTime(time: OffsetDateTime): String =
    "${time.toLocalDate()} ${time.toLocalTime()} (${displayTripDayOffset(time.offset)})"
