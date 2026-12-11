package com.vuelty.travel

import android.app.Activity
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

@Composable
internal fun BookingTextPreview(
    workspace: CalendarWorkspace, saving: Boolean, onApproved: (ApprovedBookingText) -> Unit,
) {
    val trip = workspace.trip
    // Neither pasted text nor edits are retained after leaving Import or put into saved instance state.
    var pasted by remember(trip.id) { mutableStateOf("") }
    var fields by remember(trip.id) { mutableStateOf<BookingTextFields?>(null) }
    var badFormat by remember(trip.id) { mutableStateOf(false) }
    var pending by remember(trip.id) { mutableStateOf<ApprovedBookingText?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var previewFromIcs by remember(trip.id) { mutableStateOf(false) }
    var readingIcs by remember(trip.id) { mutableStateOf(false) }
    var invalidIcs by remember(trip.id) { mutableStateOf(false) }
    val pickIcs = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri?.scheme == "content" && !readingIcs && !trip.demo) {
            readingIcs = true
            invalidIcs = false
            scope.launch {
                val imported = try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use(::readSingleIcsPreview)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } finally {
                    readingIcs = false
                }
                if (imported == null) invalidIcs = true
                else {
                    pasted = ""
                    badFormat = false
                    fields = imported
                    previewFromIcs = true
                }
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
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
            TextButton(enabled = !saving && !readingIcs, onClick = {
                keyboard?.hide()
                pickIcs.launch(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true))
            }) { Text(stringResource(R.string.booking_ics_pick)) }
            if (readingIcs) Text(stringResource(R.string.booking_ics_reading))
            if (invalidIcs) Text(stringResource(R.string.booking_ics_unsupported), color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.booking_text_template, trip.start.toString()),
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                pasted, { updated ->
                    if (updated.length <= MAX_BOOKING_TEXT_LENGTH) {
                        pasted = updated
                        badFormat = false
                    }
                },
                enabled = !readingIcs,
                label = { Text(stringResource(R.string.booking_text_input)) },
                modifier = Modifier.fillMaxWidth().testTag("booking-text-input"),
                minLines = 4, maxLines = 8,
            )
            TextButton(enabled = pasted.isNotBlank() && !readingIcs, onClick = {
                previewFromIcs = false
                keyboard?.hide()
                fields = parseBookingTextFields(pasted)
                badFormat = fields == null
            }) { Text(stringResource(R.string.booking_text_preview)) }
            if (badFormat) Text(stringResource(R.string.booking_text_bad_format), color = MaterialTheme.colorScheme.error)
        } else {
            Text(stringResource(if (previewFromIcs) R.string.booking_ics_source else R.string.booking_text_source),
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
                    Text(stringResource(if (previewFromIcs) R.string.booking_ics_preview_only
                        else R.string.booking_text_valid_preview))
                    if (preview.draft.possibleDuplicate(workspace.calendar.events)) {
                        Text(stringResource(R.string.booking_text_duplicate), color = MaterialTheme.colorScheme.error)
                    } else if (!previewFromIcs) {
                        TextButton(enabled = !saving, onClick = {
                            keyboard?.hide()
                            pending = ApprovedBookingText.freeze(workspace, preview.draft)
                        }) { Text(stringResource(R.string.booking_text_review_add)) }
                    }
                }
            }
            TextButton(onClick = { fields = null; previewFromIcs = false }) {
                Text(stringResource(if (previewFromIcs) R.string.booking_ics_back else R.string.booking_text_back))
            }
        }
        TextButton(enabled = pasted.isNotEmpty() || fields != null, onClick = {
            keyboard?.hide()
            fields = null
            pasted = ""
            badFormat = false
            previewFromIcs = false
            invalidIcs = false
        }) { Text(stringResource(R.string.booking_text_discard)) }
    }
    pending?.let { approval ->
        val stale = approval.trip != workspace.trip || approval.revision != workspace.calendar.revision
        val draft = approval.draft
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.booking_text_confirm_title)) },
            text = {
                Text(if (stale) stringResource(R.string.booking_text_confirm_stale) else stringResource(
                    R.string.booking_text_confirm_details, approval.trip.title, draft.title, draft.date.toString(),
                    draft.timing.start.localTime.toLocalTime().toString(),
                    draft.timing.end.localTime.toLocalTime().toString(), draft.timing.start.zone.id,
                ))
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
