package com.vuelty.travel

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class IcsPickerTicket(workspace: CalendarWorkspace) {
    private val trip = workspace.trip
    private val revision = workspace.calendar.revision

    fun matches(workspace: CalendarWorkspace): Boolean =
        trip == workspace.trip && revision == workspace.calendar.revision
}

@Composable
internal fun BookingTextPreview(
    workspace: CalendarWorkspace, saving: Boolean, scrollContent: Boolean = true,
    onApproved: (ApprovedBookingImport) -> Unit,
) {
    val trip = workspace.trip
    // Neither pasted text nor edits are retained after leaving Import or put into saved instance state.
    var pasted by remember(trip.id) { mutableStateOf("") }
    var fields by remember(trip.id) { mutableStateOf<BookingTextFields?>(null) }
    var badFormat by remember(trip.id) { mutableStateOf(false) }
    var pending by remember(trip.id) { mutableStateOf<ApprovedBookingImport?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember(trip.id) { mutableStateOf(UnverifiedBookingSource.PASTED_TEXT) }
    val latestWorkspace by rememberUpdatedState(workspace)
    var waitingForIcs by remember(trip.id) { mutableStateOf<IcsPickerTicket?>(null) }
    var readingIcs by remember(trip.id) { mutableStateOf<IcsPickerTicket?>(null) }
    var icsProblem by remember(trip.id) { mutableStateOf<IcsPreviewProblem?>(null) }
    var icsSelectionStale by remember(trip.id) { mutableStateOf(false) }
    val pickerBusy = waitingForIcs != null || readingIcs != null
    val pickIcs = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val ticket = waitingForIcs
        waitingForIcs = null
        if (result.resultCode == Activity.RESULT_OK && readingIcs == null && !trip.demo) {
            val uri = result.data?.data
            if (ticket == null || !ticket.matches(latestWorkspace)) {
                // Picker returns may outlive their initiating composition (including Activity recreation).
                icsSelectionStale = true
            } else if (uri == null || uri.scheme != "content") {
                icsProblem = IcsPreviewProblem.UNREADABLE
            } else {
                readingIcs = ticket
                icsProblem = null
                scope.launch {
                    val imported = try {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openInputStream(uri)?.use(::readSingleIcsPreviewResult)
                                ?: IcsPreviewRead.Rejected(IcsPreviewProblem.UNREADABLE)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        IcsPreviewRead.Rejected(IcsPreviewProblem.UNREADABLE)
                    }
                    if (readingIcs !== ticket) return@launch
                    readingIcs = null
                    if (!ticket.matches(latestWorkspace)) {
                        icsSelectionStale = true
                        return@launch
                    }
                    when (imported) {
                        is IcsPreviewRead.Rejected -> icsProblem = imported.problem
                        is IcsPreviewRead.Ready -> {
                            pasted = ""
                            badFormat = false
                            fields = imported.fields
                            source = UnverifiedBookingSource.LOCAL_ICS
                        }
                    }
                }
            }
        }
    }
    // The Tools tab owns its one vertical scroll; standalone previews retain theirs.
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxWidth().then(if (scrollContent) Modifier.verticalScroll(scroll) else Modifier).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.booking_text_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.booking_text_privacy))
        if (trip.demo) {
            Text(stringResource(R.string.booking_text_sample_trip))
            return@Column
        }
        val draftFields = fields
        if (draftFields == null) {
            TextButton(enabled = !saving && !pickerBusy, onClick = {
                // The ticket is deliberately not stored in saved instance state.
                if (waitingForIcs != null || readingIcs != null) return@TextButton
                waitingForIcs = IcsPickerTicket(workspace)
                icsSelectionStale = false
                keyboard?.hide()
                icsProblem = null
                try {
                    pickIcs.launch(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true))
                } catch (_: ActivityNotFoundException) {
                    waitingForIcs = null
                    icsProblem = IcsPreviewProblem.NO_PICKER
                } catch (_: SecurityException) {
                    waitingForIcs = null
                    icsProblem = IcsPreviewProblem.NO_PICKER
                }
            }) { Text(stringResource(if (icsProblem == null && !icsSelectionStale)
                R.string.booking_ics_pick else R.string.booking_ics_retry)) }
            if (readingIcs != null) Text(stringResource(R.string.booking_ics_reading))
            if (icsSelectionStale) Text(stringResource(R.string.booking_ics_stale), color = MaterialTheme.colorScheme.error)
            icsProblem?.let { problem ->
                Text(stringResource(problem.message()), color = MaterialTheme.colorScheme.error)
            }
            Text(stringResource(R.string.booking_text_template, trip.start.toString()),
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                pasted, { updated ->
                    if (updated.length <= MAX_BOOKING_TEXT_LENGTH) {
                        pasted = updated
                        badFormat = false
                    }
                },
                enabled = !pickerBusy,
                label = { Text(stringResource(R.string.booking_text_input)) },
                modifier = Modifier.fillMaxWidth().testTag("booking-text-input"),
                minLines = 4, maxLines = 8,
            )
            TextButton(enabled = pasted.isNotBlank() && !pickerBusy, onClick = {
                source = UnverifiedBookingSource.PASTED_TEXT
                keyboard?.hide()
                fields = parseBookingTextFields(pasted)
                badFormat = fields == null
            }) { Text(stringResource(R.string.booking_text_preview)) }
            if (badFormat) Text(stringResource(R.string.booking_text_bad_format), color = MaterialTheme.colorScheme.error)
        } else {
            Text(stringResource(source.label()),
                style = MaterialTheme.typography.titleSmall)
            BookingPreviewField(draftFields.title, R.string.booking_text_field_title, "booking-draft-title") {
                fields = draftFields.copy(title = it)
            }
            BookingPreviewField(draftFields.date, R.string.booking_text_field_date, "booking-draft-date") {
                fields = draftFields.copy(date = it)
            }
            BookingPreviewField(draftFields.start, R.string.booking_text_field_start, "booking-draft-start") {
                fields = draftFields.copy(start = it)
            }
            BookingPreviewField(draftFields.end, R.string.booking_text_field_end, "booking-draft-end") {
                fields = draftFields.copy(end = it)
            }
            BookingPreviewField(draftFields.zone, R.string.booking_text_field_zone, "booking-draft-zone") {
                fields = draftFields.copy(zone = it)
            }
            when (val preview = remember(draftFields, trip) { validateBookingTextFields(draftFields, trip) }) {
                is BookingTextValidation.Invalid -> Text(
                    stringResource(preview.issue.message()), color = MaterialTheme.colorScheme.error,
                )
                is BookingTextValidation.Ready -> {
                    Text(stringResource(if (source == UnverifiedBookingSource.LOCAL_ICS)
                        R.string.booking_ics_review_copy else R.string.booking_text_valid_preview))
                    val conflict = when {
                        preview.draft.possibleDuplicate(workspace.calendar.events) -> R.string.booking_text_duplicate
                        else -> when (workspace.bookingSchedule?.conflict(preview.draft)) {
                            BookingScheduleConflict.OVERLAP -> R.string.booking_text_schedule_overlap
                            BookingScheduleConflict.UNKNOWN_TIMING -> R.string.booking_text_schedule_unknown
                            null -> null
                        }
                    }
                    if (conflict != null) {
                        Text(stringResource(conflict), color = MaterialTheme.colorScheme.error)
                    } else {
                        TextButton(enabled = !saving, onClick = {
                            keyboard?.hide()
                            pending = ApprovedBookingImport.freeze(workspace, preview.draft, source)
                        }) { Text(stringResource(R.string.booking_text_review_add)) }
                    }
                }
            }
            TextButton(onClick = { fields = null; source = UnverifiedBookingSource.PASTED_TEXT }) {
                Text(stringResource(if (source == UnverifiedBookingSource.LOCAL_ICS)
                    R.string.booking_ics_back else R.string.booking_text_back))
            }
        }
        TextButton(enabled = !pickerBusy && (pasted.isNotEmpty() || fields != null), onClick = {
            keyboard?.hide()
            fields = null
            pasted = ""
            badFormat = false
            source = UnverifiedBookingSource.PASTED_TEXT
            icsProblem = null
            icsSelectionStale = false
        }) { Text(stringResource(R.string.booking_text_discard)) }
    }
    pending?.let { approval ->
        val stale = approval.trip != workspace.trip || approval.revision != workspace.calendar.revision
        val draft = approval.draft
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.booking_text_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (stale) stringResource(R.string.booking_text_confirm_stale) else stringResource(
                        R.string.booking_text_confirm_details, approval.trip.title, draft.title, draft.date.toString(),
                        draft.timing.start.localTime.toLocalTime().toString(),
                        draft.timing.end.localTime.toLocalTime().toString(), draft.timing.start.zone.id,
                    ))
                    if (!stale) Text(stringResource(approval.source.label()))
                }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text(stringResource(R.string.booking_text_confirm_cancel)) }
            },
            confirmButton = {
                TextButton(enabled = !stale && !saving, onClick = {
                    pending = null
                    onApproved(approval)
                }) { Text(stringResource(R.string.booking_text_confirm_add)) }
            },
        )
    }
}

@Composable
private fun BookingPreviewField(value: String, label: Int, tag: String, edit: (String) -> Unit) {
    OutlinedTextField(
        value, { if (it.length <= MAX_BOOKING_TEXT_LENGTH) edit(it) },
        label = { Text(stringResource(label)) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

private fun BookingTextIssue.message(): Int = when (this) {
    BookingTextIssue.TITLE -> R.string.booking_text_bad_title
    BookingTextIssue.DATE -> R.string.booking_text_bad_date
    BookingTextIssue.OUTSIDE_TRIP -> R.string.booking_text_bad_trip
    BookingTextIssue.CLOCKS -> R.string.booking_text_bad_time
    BookingTextIssue.ZONE -> R.string.booking_text_bad_zone
    BookingTextIssue.DST -> R.string.booking_text_bad_dst
}

private fun UnverifiedBookingSource.label(): Int = when (this) {
    UnverifiedBookingSource.PASTED_TEXT -> R.string.booking_text_source
    UnverifiedBookingSource.LOCAL_ICS -> R.string.booking_ics_source
}

private fun IcsPreviewProblem.message(): Int = when (this) {
    IcsPreviewProblem.SIZE -> R.string.booking_ics_size
    IcsPreviewProblem.CALENDAR_SHAPE -> R.string.booking_ics_unsupported
    IcsPreviewProblem.RECURRENCE_OR_MULTIPLE -> R.string.booking_ics_recurring
    IcsPreviewProblem.EVENT_TIME -> R.string.booking_ics_event_time
    IcsPreviewProblem.UNREADABLE -> R.string.booking_ics_unreadable
    IcsPreviewProblem.NO_PICKER -> R.string.booking_ics_no_picker
}
