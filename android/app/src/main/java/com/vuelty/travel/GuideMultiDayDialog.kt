package com.vuelty.travel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.time.LocalDate

private data class MultiDayInput(val title: String = "", val earliest: String = "", val length: String = "") {
    fun visit(date: LocalDate): GuideWeekVisit? =
        if (title.isEmpty()) null else
            (guideActivityTiming(earliest, length, true) as? GuideActivityTiming.FreeSlot)?.let { GuideWeekVisit(title, date, it) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuideMultiDayDialog(
    page: TravelGuidePage, candidates: List<String>, days: List<LocalDate>,
    onDismiss: () -> Unit, onReview: (GuideWeekSelection) -> Unit,
) {
    val dates = days.distinct().sorted()
    if (dates.size !in 3..7) return
    var selectedDay by remember(dates) { mutableStateOf(dates.first()) }
    var inputs by remember(dates) { mutableStateOf(emptyMap<LocalDate, MultiDayInput>()) }
    var showCandidates by remember { mutableStateOf(false) }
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
                Text("Choose at most one listed activity per day and enter its duration and earliest start. Leaving a day empty is fine. Guide hours, admission, prices and travel times are not checked.")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    dates.forEach { date ->
                        FilterChip(selected = date == selectedDay, onClick = { selectedDay = date; showCandidates = false },
                            label = { Text(date.toString()) }, modifier = Modifier.testTag("guide-multi-date-$date"))
                    }
                }
                Box {
                    TextButton(onClick = { showCandidates = true }, modifier = Modifier.testTag("guide-multi-select")) {
                        Text(selected.title.ifBlank { "Choose activity" })
                    }
                    DropdownMenu(expanded = showCandidates, onDismissRequest = { showCandidates = false }) {
                        candidates.forEach { candidate ->
                            val used = inputs.any { (date, input) -> date != selectedDay && input.title.equals(candidate, ignoreCase = true) }
                            DropdownMenuItem(text = { Text(candidate) }, enabled = !used,
                                modifier = Modifier.testTag("guide-multi-candidate-$candidate"), onClick = {
                                update(selected.copy(title = candidate))
                                showCandidates = false
                            })
                        }
                    }
                }
                if (selected.title.isNotBlank()) {
                    OutlinedTextField(selected.earliest, { if (it.length <= 5) update(selected.copy(earliest = it)) },
                        label = { Text("Earliest start (HH:MM)") }, singleLine = true, modifier = Modifier.testTag("guide-multi-start"))
                    OutlinedTextField(selected.length, { if (it.length <= 4) update(selected.copy(length = it)) },
                        label = { Text("Duration in minutes") }, singleLine = true, modifier = Modifier.testTag("guide-multi-duration"))
                    TextButton(onClick = { inputs = inputs - selectedDay }) { Text("Leave this day empty") }
                }
                Text("${visits.size} days ready for review")
            }
        },
        confirmButton = { TextButton(enabled = complete, onClick = { onReview(GuideWeekSelection(page, visits)) }) { Text("Review selected days") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
