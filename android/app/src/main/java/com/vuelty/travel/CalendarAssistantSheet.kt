package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface AssistantAnswer {
    data object None : AssistantAnswer
    data object Unsupported : AssistantAnswer
    data object Planning : AssistantAnswer
    data class Plan(val options: List<NantesDayOption>, val needsZone: Boolean) : AssistantAnswer
    data class Draft(val value: CalendarAssistantDraft) : AssistantAnswer
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalendarAssistantSheet(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    nantes: NantesPreviewRuntime,
    sourceEnabled: Boolean,
    onClose: () -> Unit,
    onApply: (AssistantChange) -> Unit,
) {
    var input by remember(workspace.trip.id, day) { mutableStateOf("") }
    var answer by remember(workspace.trip.id, workspace.calendar.revision, day) {
        mutableStateOf<AssistantAnswer>(AssistantAnswer.None)
    }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit(raw: String) {
        if (raw.isBlank() || answer == AssistantAnswer.Planning) return
        keyboard?.hide()
        when (val intent = calendarAssistantIntent(raw)) {
            CalendarAssistantIntent.Plan -> {
                answer = AssistantAnswer.Planning
                scope.launch {
                    answer = try {
                        withContext(Dispatchers.IO) { makeAssistantPlan(repository, workspace, day, nantes, sourceEnabled) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        AssistantAnswer.Plan(emptyList(), false)
                    }
                }
            }
            null -> answer = AssistantAnswer.Unsupported
            else -> answer = AssistantAnswer.Draft(assistantChange(intent, workspace, day))
        }
    }
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)
                .padding(bottom = 24.dp).testTag("calendar-assistant-sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.calendar_assistant_open), style = MaterialTheme.typography.titleLarge)
                    Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
                        style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.calendar_assistant_close)) }
            }
            val asking = answer == AssistantAnswer.Planning
            OutlinedTextField(
                input, { if (it.length <= 180 && !asking) { input = it; answer = AssistantAnswer.None } },
                enabled = !asking, singleLine = true,
                label = { Text(stringResource(R.string.calendar_assistant_input)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit(input) }),
                modifier = Modifier.fillMaxWidth().testTag("calendar-assistant-input"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = input.isNotBlank() && !asking, onClick = { submit(input) }) {
                    Text(stringResource(R.string.calendar_assistant_send))
                }
                val plan = stringResource(R.string.calendar_assistant_plan)
                TextButton(enabled = !asking, onClick = { input = plan; submit("plan my day") }) {
                    Text(plan)
                }
            }
            when (val result = answer) {
                AssistantAnswer.None, AssistantAnswer.Unsupported ->
                    Text(stringResource(R.string.calendar_assistant_examples))
                AssistantAnswer.Planning -> Text(stringResource(R.string.itinerary_preview_loading))
                is AssistantAnswer.Plan -> AssistantPlanSummary(workspace, day, result)
                is AssistantAnswer.Draft -> AssistantDraftReview(result.value, onApply) { answer = AssistantAnswer.None }
            }
        }
    }
}

private fun makeAssistantPlan(
    repository: TripRepository,
    workspace: CalendarWorkspace,
    day: LocalDate,
    nantes: NantesPreviewRuntime,
    sourceEnabled: Boolean,
): AssistantAnswer.Plan {
    if (!sourceEnabled || !workspace.trip.destinations.trim().equals("Nantes, France", ignoreCase = true) ||
        !canPlanNantesActivity(day, nantes.now())
    ) return AssistantAnswer.Plan(emptyList(), false)
    val snapshot = repository.savedDayQuestionSnapshot(workspace.trip.id, day, workspace.calendar.revision)
        ?: return AssistantAnswer.Plan(emptyList(), false)
    if (snapshot.confirmedZone == null) return AssistantAnswer.Plan(emptyList(), true)
    if (snapshot.confirmedZone != nantesGardenZone) return AssistantAnswer.Plan(emptyList(), false)
    val context = DayPreviewContext(workspace.trip.id, workspace.calendar.revision, day, nantesGardenZone)
    val options = loadNantesDayOptions(repository, context, workspace.trip, nantes) as? NantesAutoState.Options
    return AssistantAnswer.Plan(options?.options.orEmpty(), false)
}

@Composable
private fun AssistantPlanSummary(workspace: CalendarWorkspace, day: LocalDate, plan: AssistantAnswer.Plan) {
    val events = workspace.calendar.events.filter { it.date == day }
    if (events.isEmpty()) Text(stringResource(R.string.calendar_assistant_empty))
    else Text(stringResource(R.string.calendar_assistant_events, events.size, events.count(Event::locked)))
    when {
        plan.options.isNotEmpty() -> {
            Text(stringResource(R.string.calendar_assistant_found))
            plan.options.forEach {
                Text(stringResource(R.string.nantes_auto_day_option, it.candidate.label,
                    it.slot.start.toLocalTime().toString(), it.slot.end.toLocalTime().toString()))
            }
            Text(stringResource(R.string.nantes_auto_day_note))
        }
        plan.needsZone -> Text(stringResource(R.string.calendar_assistant_needs_time))
        else -> Text(stringResource(R.string.calendar_assistant_no_activity))
    }
    if (workspace.eventsWithTimingRecord.isEmpty()) {
        val windows = assistantWindows(day, events)
        if (windows.isNotEmpty()) Text(stringResource(R.string.calendar_assistant_windows))
        windows.forEach {
            Text(stringResource(R.string.calendar_assistant_window, it.from.toString(),
                it.until?.toString() ?: "24:00"))
        }
    }
    Text(stringResource(R.string.calendar_assistant_no_changes))
}

@Composable
private fun AssistantDraftReview(
    draft: CalendarAssistantDraft,
    onApply: (AssistantChange) -> Unit,
    onDiscard: () -> Unit,
) {
    when (draft) {
        is CalendarAssistantDraft.Rejected -> Text(stringResource(when (draft) {
            CalendarAssistantDraft.Rejected.NotFound -> R.string.calendar_assistant_not_found
            CalendarAssistantDraft.Rejected.Ambiguous -> R.string.calendar_assistant_ambiguous
            CalendarAssistantDraft.Rejected.Protected -> R.string.calendar_assistant_protected
            CalendarAssistantDraft.Rejected.NoRoom -> R.string.calendar_assistant_conflict
            CalendarAssistantDraft.Rejected.UnclearTiming -> R.string.calendar_assistant_unclear
        }))
        is CalendarAssistantDraft.Ready -> {
            val change = draft.change
            Text(stringResource(R.string.calendar_assistant_review), style = MaterialTheme.typography.titleMedium)
            change.before?.let {
                Text(stringResource(R.string.calendar_assistant_before, it.title, it.start.toString(), it.end.toString()))
            }
            val after = change.after
            Text(stringResource(R.string.calendar_assistant_after, after.title, after.start.toString(), after.end.toString()))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDiscard) { Text(stringResource(R.string.calendar_assistant_discard)) }
                Button(onClick = { onApply(change) }) { Text(stringResource(R.string.calendar_assistant_apply)) }
            }
        }
    }
}
