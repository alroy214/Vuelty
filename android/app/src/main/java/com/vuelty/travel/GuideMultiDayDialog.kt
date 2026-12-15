package com.vuelty.travel

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.time.LocalDate

private data class MultiDayInput(
    val title: String = "", val earliest: String = "", val length: String = "",
    val second: String = "", val secondLength: String = "", val buffer: String = "",
) {
    fun visit(date: LocalDate): GuideWeekVisit? {
        if (title.isEmpty()) return null
        val timing = guideActivityTiming(earliest, length, true) as? GuideActivityTiming.FreeSlot ?: return null
        if (second.isEmpty()) return GuideWeekVisit(title, date, timing)
        val duration = secondLength.toLongOrNull()?.takeIf { it in 1..1439 && secondLength.all(Char::isDigit) } ?: return null
        val travel = guideTravelBuffer(buffer) ?: return null
        if (buffer.isEmpty()) return null
        return GuideWeekVisit(title, date, timing, second = GuideDayActivity(second, duration), travelBuffer = travel)
    }
}

private data class GuideCandidatePicker(val date: LocalDate, val second: Boolean)

@Composable
internal fun GuideMultiDayDialog(
    page: TravelGuidePage, candidates: List<String>, days: List<LocalDate>,
    onDismiss: () -> Unit, onReview: (GuideWeekSelection) -> Unit,
) {
    val dates = days.distinct().sorted()
    if (dates.size !in 3..7) return
    var selectedDay by remember(dates) { mutableStateOf(dates.first()) }
    var inputs by remember(dates) { mutableStateOf(emptyMap<LocalDate, MultiDayInput>()) }
    var picker by remember { mutableStateOf<GuideCandidatePicker?>(null) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val renderedDay = selectedDay
    val selected = inputs[renderedDay] ?: MultiDayInput()
    val visits = dates.mapNotNull { inputs[it]?.visit(it) }
    val complete = visits.isNotEmpty() && visits.size == inputs.values.count { it.title.isNotBlank() }
    fun edit(day: LocalDate, transform: (MultiDayInput) -> MultiDayInput) {
        inputs = inputs + (day to transform(inputs[day] ?: MultiDayInput()))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Choose activities and days")
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    dates.forEach { date ->
                        FilterChip(selected = date == renderedDay, onClick = {
                            picker = null
                            focus.clearFocus()
                            keyboard?.hide()
                            selectedDay = date
                        },
                            label = { Text(date.toString()) }, modifier = Modifier.testTag("guide-multi-date-$date"))
                    }
                }
            }
        },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Choose one or two listed activities per day, enter durations and earliest start, and choose a travel allowance if there are two. Leaving a day empty is fine. Guide hours, admission, prices and travel times are not checked.")
                Box {
                    Column {
                        TextButton(onClick = { picker = GuideCandidatePicker(renderedDay, second = false) }, modifier = Modifier.testTag("guide-multi-select")) {
                            Text(selected.title.ifBlank { "Choose activity" })
                        }
                        if (selected.title.isNotBlank()) {
                            TextButton(onClick = { picker = GuideCandidatePicker(renderedDay, second = true) }, modifier = Modifier.testTag("guide-multi-second")) {
                                Text(selected.second.ifBlank { "Choose a second activity" })
                            }
                        }
                    }
                    val request = picker?.takeIf { it.date == renderedDay }
                    if (request != null) DropdownMenu(expanded = true, onDismissRequest = {
                        if (picker == request) picker = null
                    }) {
                        candidates.forEach { candidate ->
                            val used = inputs.any { (date, input) ->
                                ((date != request.date || request.second) && input.title.equals(candidate, ignoreCase = true)) ||
                                    ((date != request.date || !request.second) && input.second.equals(candidate, ignoreCase = true))
                            }
                            DropdownMenuItem(text = { Text(candidate) }, enabled = !used,
                                modifier = Modifier.testTag("guide-multi-candidate-$candidate"), onClick = {
                                if (picker == request && selectedDay == request.date) {
                                    edit(request.date) {
                                        if (request.second) it.copy(second = candidate) else it.copy(title = candidate)
                                    }
                                    picker = null
                                }
                            })
                        }
                    }
                }
                key(renderedDay) {
                    if (selected.title.isNotBlank()) {
                        OutlinedTextField(selected.earliest, { value ->
                            if (selectedDay == renderedDay && value.length <= 5) edit(renderedDay) { it.copy(earliest = value) }
                        },
                            label = { Text("Earliest start (HH:MM)") }, singleLine = true, modifier = Modifier.testTag("guide-multi-start"))
                        OutlinedTextField(selected.length, { value ->
                            if (selectedDay == renderedDay && value.length <= 4) edit(renderedDay) { it.copy(length = value) }
                        },
                            label = { Text("Duration in minutes") }, singleLine = true, modifier = Modifier.testTag("guide-multi-duration"))
                        if (selected.second.isNotBlank()) {
                            OutlinedTextField(selected.secondLength, { value ->
                                if (selectedDay == renderedDay && value.length <= 4) edit(renderedDay) { it.copy(secondLength = value) }
                            },
                                label = { Text("Second activity duration in minutes") }, singleLine = true,
                                modifier = Modifier.testTag("guide-multi-second-duration"))
                            OutlinedTextField(selected.buffer, { value ->
                                if (selectedDay == renderedDay && value.length <= 3) edit(renderedDay) { it.copy(buffer = value) }
                            },
                                label = { Text("Your travel allowance in minutes (0–180)") }, singleLine = true,
                                modifier = Modifier.testTag("guide-multi-pair-buffer"))
                            TextButton(onClick = { edit(renderedDay) { it.copy(second = "", secondLength = "", buffer = "") } }) {
                                Text("Remove second activity")
                            }
                        }
                        TextButton(onClick = { inputs = inputs - renderedDay }) { Text("Leave this day empty") }
                    }
                }
                Text("${visits.size} days ready for review")
            }
        },
        confirmButton = { TextButton(enabled = complete, onClick = { onReview(GuideWeekSelection(page, visits)) }) { Text("Review selected days") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
