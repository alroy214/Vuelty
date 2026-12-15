package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GuidePaceCompare(
    current: GuideDayOrderDraft,
    repository: TripRepository,
    workspace: CalendarWorkspace,
    now: () -> Instant,
    enabled: Boolean,
    originalFresh: (Instant) -> Boolean,
    onChoose: (GuideDayOrderDraft) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var open by remember(current) { mutableStateOf(false) }
    var busy by remember(current) { mutableStateOf(false) }
    var inputs by remember(current) { mutableStateOf(GuidePace.entries.associateWith { it.minimumRest.toString() }) }
    var comparison by remember(current, workspace.calendar.revision) { mutableStateOf<GuidePaceComparison?>(null) }
    TextButton(enabled = enabled, onClick = { open = true }) { Text("Compare pace") }
    if (!open) return
    val minutes = inputs.mapValues { (_, text) ->
        text.toLongOrNull()?.takeIf { it in 0..180 && text.all(Char::isDigit) }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text("Compare pace") },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Same activities and order. Your travel buffer stays at ${current.order.travelBufferMinutes} min. Minimum rest adds separate time. Opening hours, admission, prices and travel times are not checked.")
                for (pace in GuidePace.entries) {
                    OutlinedTextField(inputs.getValue(pace), { value ->
                        if (value.length <= 3) { inputs = inputs + (pace to value); comparison = null }
                    }, enabled = !busy, singleLine = true, label = { Text("${pace.name}: minimum rest in minutes") })
                    val option = (comparison as? GuidePaceComparison.Ready)?.options?.singleOrNull { it.pace == pace }
                    if (option != null) {
                        val draft = option.draft
                        if (draft == null) Text("Doesn’t fit in the saved calendar.")
                        else {
                            val first = draft.changes.first().after
                            val second = draft.changes.last().after
                            val gap = Duration.between(
                                draft.starts.getValue(first.title).plusSeconds(draft.order.first.minutes * 60),
                                draft.starts.getValue(second.title),
                            ).toMinutes()
                            Text("${first.start}–${first.end} · ${second.start}–${second.end}. Elapsed gap: $gap min; not all of it is free time.")
                            TextButton(enabled = !busy && enabled, onClick = {
                                val instant = now()
                                if (!originalFresh(instant) || draft.changes.any { it.revision != workspace.calendar.revision } ||
                                    draft.starts.values.any { it <= instant }
                                ) comparison = GuidePaceComparison.Stale
                                else { open = false; onChoose(draft) }
                            }) { Text("Review ${pace.name.lowercase()}") }
                        }
                    }
                }
                when (comparison) {
                    GuidePaceComparison.ConfirmDayZone -> Text("Confirm this day’s local time zone in the calendar first.")
                    GuidePaceComparison.Stale -> Text("The calendar changed or this review expired. Make a new draft.")
                    else -> Unit
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && enabled && minutes.values.none { it == null }, onClick = {
                busy = true
                comparison = null
                scope.launch {
                    try {
                        comparison = withContext(Dispatchers.IO) {
                            val instant = now()
                            if (!originalFresh(instant)) GuidePaceComparison.Stale
                            else compareGuidePaces(current, minutes.mapValues { checkNotNull(it.value) }, workspace,
                                repository.savedDayQuestionSnapshot(workspace.trip.id, current.order.date, workspace.calendar.revision), instant)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        comparison = GuidePaceComparison.Stale
                    } finally {
                        busy = false
                    }
                }
            }) { Text("Compare") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("Close") } },
    )
}
