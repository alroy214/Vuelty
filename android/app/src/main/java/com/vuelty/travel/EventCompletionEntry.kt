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
        Text("Earliest known schedule: ${prior.scheduledDate} · ${prior.scheduledStart}–${prior.scheduledEnd ?: "Unknown end"}",
            Modifier.testTag("event-original-schedule"))
    }
    if (previous != null) {
        Text("Marked complete on this device", Modifier.testTag("event-completion-saved"))
        Text("Scheduled when recorded: ${previous.scheduledDate} · ${previous.scheduledStart}–${previous.scheduledEnd ?: "Unknown end"}")
        Text(if (previous.actualStart == null) "No actual times entered."
            else {
                val first = previous.actualStartDate ?: previous.scheduledDate
                val last = previous.actualEndDate ?: previous.scheduledDate
                if (first == last) "Actual times entered for ${first}: ${previous.actualStart}–${previous.actualEnd}"
                else "Actual times entered: ${first} ${previous.actualStart} → ${last} ${previous.actualEnd}"
            })
    }
    if (!editing && failure) Text("Could not read or update completion. Close and reopen the event to review.")
    if (ready) TextButton(onClick = {
        startText = previous?.actualStart?.toString().orEmpty()
        endText = previous?.actualEnd?.toString().orEmpty()
        startDateText = (previous?.actualStartDate ?: previous?.scheduledDate ?: event.date).toString()
        endDateText = (previous?.actualEndDate ?: previous?.scheduledDate ?: event.date).toString()
        failure = false
        editing = true
    }, modifier = Modifier.testTag("event-completion-open")) {
        Text(if (previous == null) "Record completion" else "Edit completion")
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
        title = { Text("Record completion") },
        text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                Text("Actual times are optional local times. Change either date if needed; no time zone is assigned. Leave both times blank to mark completed without recording times. Your schedule and bookings won’t change.")
                OutlinedTextField(startDateText, { if (it.length <= 10) startDateText = it }, singleLine = true,
                    enabled = !busy, label = { Text("Actual start date (YYYY-MM-DD)") },
                    modifier = Modifier.testTag("event-actual-start-date"))
                OutlinedTextField(startText, { if (it.length <= 5) startText = it }, singleLine = true,
                    enabled = !busy, label = { Text("Actual start (HH:MM)") }, modifier = Modifier.testTag("event-actual-start"))
                OutlinedTextField(endDateText, { if (it.length <= 10) endDateText = it }, singleLine = true,
                    enabled = !busy, label = { Text("Actual end date (YYYY-MM-DD)") },
                    modifier = Modifier.testTag("event-actual-end-date"))
                OutlinedTextField(endText, { if (it.length <= 5) endText = it }, singleLine = true,
                    enabled = !busy, label = { Text("Actual end (HH:MM)") }, modifier = Modifier.testTag("event-actual-end"))
                if (!valid) Text("Enter valid dates and both times, with end after start, or leave both times blank.")
                if (previous != null) TextButton(enabled = !busy, onClick = { persist(null) }) { Text("Clear completion") }
                if (failure) Text("Completion was not saved. The schedule may have changed; close and reopen this event.")
            }
        },
        confirmButton = {
            TextButton(enabled = valid && !busy, onClick = { if (!busy && valid) persist(planned.copy(actualStart = a, actualEnd = b,
                    actualStartDate = firstDate?.takeUnless { noClocks },
                    actualEndDate = lastDate?.takeUnless { noClocks })) }) {
                Text("Save completion")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { editing = false }) { Text("Cancel") } },
    )
}
