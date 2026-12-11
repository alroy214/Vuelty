package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_ANSWER_ROWS = 24

@Composable
internal fun SavedDayQuestionCard(
    repository: TripRepository, workspace: CalendarWorkspace, selectedDay: LocalDate, now: () -> Instant,
    freeWindowContent: (@Composable (SavedDayAvailability.Slot) -> Unit)? = null,
) {
    val tripId = workspace.trip.id
    val revision = workspace.calendar.revision
    var expanded by remember(tripId, selectedDay, revision) { mutableStateOf(false) }
    var input by remember(tripId, selectedDay, revision) { mutableStateOf("") }
    var answer by remember(tripId, selectedDay, revision) { mutableStateOf<SavedDayAnswer?>(null) }
    var loading by remember(tripId, selectedDay, revision) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    fun submit() {
        if (loading || input.isBlank()) return
        keyboard?.hide()
        val question = parseSavedDayQuestion(input)
        if (question == null) {
            answer = SavedDayAnswer.Unsupported
            return
        }
        answer = null
        loading = true
        scope.launch {
            try {
                answer = withContext(Dispatchers.IO) {
                    val snapshot = repository.savedDayQuestionSnapshot(tripId, selectedDay, revision)
                        ?: return@withContext SavedDayAnswer.Stale
                    answerSavedDayQuestion(question, workspace, selectedDay, snapshot, now())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                answer = SavedDayAnswer.ReadFailed
            } finally {
                loading = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = !loading, onClick = {
            expanded = !expanded
            if (!expanded) {
                input = ""
                answer = null
            }
        }) { Text(stringResource(if (expanded) R.string.itinerary_ask_hide else R.string.itinerary_ask_open)) }
        if (expanded) {
            Text(stringResource(R.string.itinerary_ask_examples), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = input,
                onValueChange = { updated ->
                    if (updated.length <= MAX_SAVED_DAY_QUESTION_LENGTH) {
                        input = updated
                        answer = null
                    }
                },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth().testTag("saved-day-question-input"),
                label = { Text(stringResource(R.string.itinerary_ask_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
            )
            TextButton(enabled = !loading && input.isNotBlank(), onClick = ::submit) {
                Text(stringResource(R.string.itinerary_ask_submit))
            }
            if (loading) Text(stringResource(R.string.itinerary_ask_reading))
            answer?.let { SavedDayQuestionResult(it) }
            ((answer as? SavedDayAnswer.Availability)?.result as? SavedDayAvailability.Slot)?.let { slot ->
                androidx.compose.runtime.key(slot) { freeWindowContent?.invoke(slot) }
            }
        }
    }
}

@Composable
private fun SavedDayQuestionResult(answer: SavedDayAnswer) {
    when (answer) {
        SavedDayAnswer.Unsupported -> Text(stringResource(R.string.itinerary_ask_unsupported))
        SavedDayAnswer.Stale -> Text(stringResource(R.string.itinerary_preview_stale))
        SavedDayAnswer.ReadFailed -> Text(stringResource(R.string.itinerary_preview_local_read_failed))
        SavedDayAnswer.OutsideSelectedDay -> Text(stringResource(R.string.itinerary_ask_outside_selected))
        SavedDayAnswer.ZoneRequiredForToday -> Text(stringResource(R.string.itinerary_ask_needs_zone))
        is SavedDayAnswer.Availability -> SavedDayAvailabilityResult(answer.result)
        is SavedDayAnswer.TodayElsewhere -> Text(stringResource(
            R.string.itinerary_ask_today_elsewhere, answer.date.toString(), answer.zone.id,
        ))
        is SavedDayAnswer.Day -> {
            val zone = answer.zone
            Text(if (zone == null) stringResource(R.string.itinerary_ask_saved_date, answer.date.toString())
                else stringResource(R.string.itinerary_ask_confirmed_date, answer.date.toString(), zone.id),
                style = MaterialTheme.typography.titleSmall)
            if (answer.entries.isEmpty()) Text(stringResource(R.string.itinerary_ask_empty))
            if (answer.unknownDaySpillover) Text(stringResource(
                if (zone == null) R.string.itinerary_ask_date_only else R.string.itinerary_ask_unknown_overlap,
            ), style = MaterialTheme.typography.bodySmall)
            if (answer.entries.isNotEmpty()) {
                Text(stringResource(R.string.itinerary_ask_local_status), style = MaterialTheme.typography.bodySmall)
                answer.entries.take(MAX_ANSWER_ROWS).forEach { entry ->
                    val status = stringResource(if (entry.protected)
                        R.string.itinerary_ask_protected else R.string.itinerary_ask_planned)
                    Text(stringResource(R.string.itinerary_ask_entry, entry.title, status))
                    val clock = DateTimeFormatter.ofPattern("HH:mm")
                    val range = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm XXX")
                    Text(when (val time = entry.clocks) {
                        is SavedDayAnswer.Clocks.Resolved -> stringResource(
                            R.string.itinerary_preview_time_range, time.start.format(range), time.end.format(range),
                        )
                        is SavedDayAnswer.Clocks.Saved -> if (time.end == null) stringResource(
                            R.string.itinerary_ask_start_only, time.start.format(clock),
                        ) else stringResource(
                            R.string.itinerary_ask_saved_clocks, time.start.format(clock), time.end.format(clock),
                        )
                    }, style = MaterialTheme.typography.bodySmall)
                }
                if (answer.entries.size > MAX_ANSWER_ROWS) Text(stringResource(
                    R.string.itinerary_ask_truncated, MAX_ANSWER_ROWS, answer.entries.size,
                ))
            }
        }
    }
}

@Composable
private fun SavedDayAvailabilityResult(result: SavedDayAvailability) {
    Text(when (result) {
        SavedDayAvailability.MissingZone -> stringResource(R.string.itinerary_ask_free_needs_zone)
        SavedDayAvailability.AmbiguousStart -> stringResource(R.string.itinerary_ask_free_ambiguous_start)
        SavedDayAvailability.PastStart -> stringResource(R.string.itinerary_ask_free_past_start)
        SavedDayAvailability.UnknownEventTiming -> stringResource(R.string.itinerary_ask_free_unknown_timing)
        is SavedDayAvailability.NoSlot -> stringResource(R.string.itinerary_ask_free_no_slot, result.minutes)
        is SavedDayAvailability.Slot -> {
            val clock = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm XXX")
            stringResource(
                R.string.itinerary_ask_free_slot, result.minutes,
                result.start.format(clock), result.end.format(clock), result.start.zone.id,
            )
        }
    })
}
