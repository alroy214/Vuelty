package com.vuelty.travel

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun GoogleCalendarMergePreviewContent(preview: GoogleCalendarMergePreview) {
    Text(stringResource(R.string.google_calendar_review_title), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.google_calendar_review_no_writes))
    if (preview.totalAdditions == 0) {
        Text(stringResource(R.string.google_calendar_review_no_additions))
    } else {
        Text(stringResource(R.string.google_calendar_review_clock))
        if (preview.totalAdditions > preview.additions.size) {
            Text(stringResource(R.string.google_calendar_review_count, preview.additions.size, preview.totalAdditions))
        }
        preview.additions.forEach {
            Text(it.title, style = MaterialTheme.typography.labelLarge)
            Text(stringResource(R.string.google_calendar_review_slot,
                it.start.toLocalDate().toString(), it.start.toLocalTime().toString(),
                it.end.toLocalTime().toString(), if (it.start.offset.id == "Z") "UTC" else "UTC${it.start.offset.id}"))
        }
    }
    for ((reason, count) in preview.held) {
        Text(stringResource(when (reason) {
            GoogleCalendarHold.EXISTING -> R.string.google_calendar_review_existing
            GoogleCalendarHold.CANCELLED -> R.string.google_calendar_review_cancellations
            GoogleCalendarHold.OVERLAP -> R.string.google_calendar_review_overlaps
            GoogleCalendarHold.AMBIGUOUS_TIME -> R.string.google_calendar_review_unsupported
        }, count))
    }
}
