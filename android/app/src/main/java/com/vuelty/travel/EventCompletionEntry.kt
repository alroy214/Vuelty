package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun EventCompletionEntry(repository: TripRepository, tripId: String, event: Event, revision: Long) {
    val scope = rememberCoroutineScope()
    var record by remember(repository, tripId, event, revision) { mutableStateOf<EventCompletion?>(null) }
    var original by remember(repository, tripId, event, revision) { mutableStateOf<EventCompletion?>(null) }
    var ready by remember(repository, tripId, event, revision) { mutableStateOf(false) }
    var editing by remember(repository, tripId, event, revision) { mutableStateOf(false) }
    var busy by remember(repository, tripId, event, revision) { mutableStateOf(false) }
    var failure by remember(repository, tripId, event, revision) { mutableStateOf(false) }
    var startText by remember(repository, tripId, event, revision) { mutableStateOf("") }
    var endText by remember(repository, tripId, event, revision) { mutableStateOf("") }
    var startDateText by remember(repository, tripId, event, revision) { mutableStateOf("") }
    var endDateText by remember(repository, tripId, event, revision) { mutableStateOf("") }
    LaunchedEffect(repository, tripId, event, revision) {
        try {
            val records = withContext(Dispatchers.IO) {
                repository.originalLocalSchedule(tripId, event.id, revision) to
                    repository.eventCompletion(tripId, event.id, revision)
            }
            original = records.first
            record = records.second
            ready = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = true
        }
    }
    val previous = record
    original?.let { prior ->
        Text(stringResource(R.string.event_completion_original, prior.scheduledDate, prior.scheduledStart,
            prior.scheduledEnd ?: stringResource(R.string.event_completion_unknown)),
            Modifier.testTag("event-original-schedule"))
    }
    if (previous != null) {
        Text(stringResource(R.string.event_completion_recorded), Modifier.testTag("event-completion-saved"))
        Text(stringResource(R.string.event_completion_planned, previous.scheduledDate, previous.scheduledStart,
            previous.scheduledEnd ?: stringResource(R.string.event_completion_unknown)))
        Text(if (previous.actualStart == null) stringResource(R.string.event_completion_no_clocks)
            else {
                val first = previous.actualStartDate ?: previous.scheduledDate
                val last = previous.actualEndDate ?: previous.scheduledDate
                if (first == last) stringResource(R.string.event_completion_actual_same, first, previous.actualStart, previous.actualEnd?.toString().orEmpty())
                else stringResource(R.string.event_completion_actual_dates, first, previous.actualStart, last, previous.actualEnd?.toString().orEmpty())
            })
    }
    if (!editing && failure) Text(stringResource(R.string.event_completion_read_error))
    if (ready) TextButton(onClick = {
        startText = previous?.actualStart?.toString().orEmpty()
        endText = previous?.actualEnd?.toString().orEmpty()
        startDateText = (previous?.actualStartDate ?: previous?.scheduledDate ?: event.date).toString()
        endDateText = (previous?.actualEndDate ?: previous?.scheduledDate ?: event.date).toString()
        failure = false
        editing = true
    }, modifier = Modifier.testTag("event-completion-open")) {
        Text(if (previous == null) stringResource(R.string.event_completion_open) else stringResource(R.string.event_completion_edit))
    }
    if (!editing) return
    val planned = previous ?: EventCompletion.fromPlanned(event)
    val a = parseActualClock(startText)
    val b = parseActualClock(endText)
    val firstDate = parseActualDate(startDateText)
    val lastDate = parseActualDate(endDateText)
    val noClocks = startText.isEmpty() && endText.isEmpty()
    val valid = noClocks || (a != null && b != null && firstDate != null && lastDate != null &&
        validActualInterval(firstDate, a, lastDate, b))
    fun persist(next: EventCompletion?) {
        busy = true
        failure = false
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    repository.saveEventCompletion(tripId, event, revision, previous, next)
                }
                if (saved) { record = next; editing = false }
                else failure = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = true
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) editing = false },
        title = { Text(stringResource(R.string.event_completion_open)) },
        text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.event_completion_help))
                OutlinedTextField(startDateText, { if (it.length <= 10) startDateText = it }, singleLine = true,
                    enabled = !busy, label = { Text(stringResource(R.string.event_completion_start_date)) },
                    modifier = Modifier.testTag("event-actual-start-date"))
                OutlinedTextField(startText, { if (it.length <= 5) startText = it }, singleLine = true,
                    enabled = !busy, label = { Text(stringResource(R.string.event_completion_start)) }, modifier = Modifier.testTag("event-actual-start"))
                OutlinedTextField(endDateText, { if (it.length <= 10) endDateText = it }, singleLine = true,
                    enabled = !busy, label = { Text(stringResource(R.string.event_completion_end_date)) },
                    modifier = Modifier.testTag("event-actual-end-date"))
                OutlinedTextField(endText, { if (it.length <= 5) endText = it }, singleLine = true,
                    enabled = !busy, label = { Text(stringResource(R.string.event_completion_end)) }, modifier = Modifier.testTag("event-actual-end"))
                if (!valid) Text(stringResource(R.string.event_completion_invalid))
                if (previous != null) TextButton(enabled = !busy, onClick = { persist(null) }) { Text(stringResource(R.string.event_completion_clear)) }
                if (failure) Text(stringResource(R.string.event_completion_save_error))
            }
        },
        confirmButton = {
            TextButton(enabled = valid && !busy, onClick = { if (!busy && valid) persist(planned.copy(actualStart = a, actualEnd = b,
                    actualStartDate = firstDate?.takeUnless { noClocks },
                    actualEndDate = lastDate?.takeUnless { noClocks })) }) {
                Text(stringResource(R.string.event_completion_save))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { editing = false }) { Text(stringResource(R.string.event_completion_cancel)) } },
    )
}
