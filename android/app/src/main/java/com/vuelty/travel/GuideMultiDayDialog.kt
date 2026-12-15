package com.vuelty.travel

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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

@Composable
internal fun GuideMultiDayDialog(
    page: TravelGuidePage, candidates: List<String>, days: List<LocalDate>,
    onDismiss: () -> Unit, onReview: (GuideWeekSelection) -> Unit,
) {
    val dates = days.distinct().sorted()
    if (dates.size !in 3..7) return
    var selectedDay by remember(dates) { mutableStateOf(dates.first()) }
    var inputs by remember(dates) { mutableStateOf(emptyMap<LocalDate, MultiDayInput>()) }
    var chooseSlot by remember { mutableIntStateOf(0) }
    val selected = inputs[selectedDay] ?: MultiDayInput()
    val visits = dates.mapNotNull { inputs[it]?.visit(it) }
    val complete = visits.isNotEmpty() && visits.size == inputs.values.count { it.title.isNotBlank() }
    fun update(input: MultiDayInput) { inputs = inputs + (selectedDay to input) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose activities and days") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Choose one or two listed activities per day, enter durations and earliest start, and choose a travel allowance if there are two. Leaving a day empty is fine. Guide hours, admission, prices and travel times are not checked.")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    dates.forEach { date ->
                        FilterChip(selected = date == selectedDay, onClick = { selectedDay = date; chooseSlot = 0 },
                            label = { Text(date.toString()) }, modifier = Modifier.testTag("guide-multi-date-$date"))
                    }
                }
                Box {
                    Column {
                        TextButton(onClick = { chooseSlot = 1 }, modifier = Modifier.testTag("guide-multi-select")) {
                            Text(selected.title.ifBlank { "Choose activity" })
                        }
                        if (selected.title.isNotBlank()) {
                            TextButton(onClick = { chooseSlot = 2 }, modifier = Modifier.testTag("guide-multi-second")) {
                                Text(selected.second.ifBlank { "Choose a second activity" })
                            }
                        }
                    }
                    DropdownMenu(expanded = chooseSlot != 0, onDismissRequest = { chooseSlot = 0 }) {
                        candidates.forEach { candidate ->
                            val used = inputs.any { (date, input) ->
                                (date != selectedDay || chooseSlot != 1) && input.title.equals(candidate, ignoreCase = true) ||
                                    (date != selectedDay || chooseSlot != 2) && input.second.equals(candidate, ignoreCase = true)
                            }
                            DropdownMenuItem(text = { Text(candidate) }, enabled = !used,
                                modifier = Modifier.testTag("guide-multi-candidate-$candidate"), onClick = {
                                update(if (chooseSlot == 2) selected.copy(second = candidate) else selected.copy(title = candidate))
                                chooseSlot = 0
                            })
                        }
                    }
                }
                if (selected.title.isNotBlank()) {
                    OutlinedTextField(selected.earliest, { if (it.length <= 5) update(selected.copy(earliest = it)) },
                        label = { Text("Earliest start (HH:MM)") }, singleLine = true, modifier = Modifier.testTag("guide-multi-start"))
                    OutlinedTextField(selected.length, { if (it.length <= 4) update(selected.copy(length = it)) },
                        label = { Text("Duration in minutes") }, singleLine = true, modifier = Modifier.testTag("guide-multi-duration"))
                    if (selected.second.isNotBlank()) {
                        OutlinedTextField(selected.secondLength, { if (it.length <= 4) update(selected.copy(secondLength = it)) },
                            label = { Text("Second activity duration in minutes") }, singleLine = true,
                            modifier = Modifier.testTag("guide-multi-second-duration"))
                        OutlinedTextField(selected.buffer, { if (it.length <= 3) update(selected.copy(buffer = it)) },
                            label = { Text("Your travel allowance in minutes (0–180)") }, singleLine = true,
                            modifier = Modifier.testTag("guide-multi-pair-buffer"))
                        TextButton(onClick = { update(selected.copy(second = "", secondLength = "", buffer = "")) }) {
                            Text("Remove second activity")
                        }
                    }
                    TextButton(onClick = { inputs = inputs - selectedDay }) { Text("Leave this day empty") }
                }
                Text("${visits.size} days ready for review")
            }
        },
        confirmButton = { TextButton(enabled = complete, onClick = { onReview(GuideWeekSelection(page, visits)) }) { Text("Review selected days") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
