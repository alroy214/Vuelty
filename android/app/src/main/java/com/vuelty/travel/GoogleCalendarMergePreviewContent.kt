package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun GoogleCalendarMergePreviewContent(
    preview: GoogleCalendarMergePreview,
    selection: (@Composable (GoogleCalendarProposedAddition) -> Unit)? = null,
) {
    Text(stringResource(R.string.google_calendar_review_title), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(if (selection == null) R.string.google_calendar_review_no_writes
        else R.string.google_calendar_apply_intro))
    if (preview.totalAdditions == 0) {
        Text(stringResource(R.string.google_calendar_review_no_additions))
    } else {
        Text(stringResource(R.string.google_calendar_review_clock))
        if (preview.totalAdditions > preview.additions.size) {
            Text(stringResource(R.string.google_calendar_review_count, preview.additions.size, preview.totalAdditions))
        }
        preview.additions.forEach {
            if (selection == null) GoogleAdditionLabel(it) else selection(it)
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

@Composable
private fun GoogleAdditionLabel(item: GoogleCalendarProposedAddition) {
    Text(item.title, style = MaterialTheme.typography.labelLarge)
    Text(stringResource(R.string.google_calendar_review_slot,
        item.start.toLocalDate().toString(), item.start.toLocalTime().toString(),
        item.end.toLocalTime().toString(), if (item.start.offset.id == "Z") "UTC" else "UTC${item.start.offset.id}"))
}

@Composable
internal fun GoogleCalendarInboundSelection(
    preview: GoogleCalendarMergePreview, workspace: CalendarWorkspace, zones: Map<LocalDate, ZoneId>,
    enabled: Boolean, onApply: (GoogleCalendarInboundApproval) -> Unit,
) {
    var selected by remember(preview, workspace.trip.id, workspace.calendar.revision, zones) { mutableStateOf(setOf<String>()) }
    val approval = remember(selected, preview, workspace, zones) {
        prepareGoogleCalendarInbound(workspace, preview.additions.filter { it.remoteId in selected }, zones)
    }
    GoogleCalendarMergePreviewContent(preview) { item ->
        val zone = zones[item.start.toLocalDate()]
        val eligible = googleInboundEvent(item, zone) != null
        Row {
            Checkbox(checked = item.remoteId in selected, enabled = enabled && eligible,
                onCheckedChange = { checked ->
                    selected = if (checked) selected + item.remoteId else selected - item.remoteId
                }, modifier = Modifier.testTag("google-inbound-option-${item.remoteId}"))
            Column {
                GoogleAdditionLabel(item)
                Text(if (eligible) stringResource(R.string.google_calendar_apply_confirmed_clock, checkNotNull(zone).id)
                    else stringResource(R.string.google_calendar_apply_unconfirmed_clock))
            }
        }
    }
    if (preview.totalAdditions > 0) {
        TextButton(enabled = enabled && approval != null, onClick = {
            if (enabled && approval != null && selected.isNotEmpty()) {
                selected = emptySet()
                onApply(approval)
            }
        }, modifier = Modifier.testTag("google-inbound-apply")) {
            Text(stringResource(R.string.google_calendar_apply_action))
        }
    }
}
