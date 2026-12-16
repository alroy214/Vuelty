package com.vuelty.travel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
    val displayDates = rememberCalendarDisplayDates()
    val copy = guideMultiCopy(displayDates.locale.language)
    val dates = days.distinct().sorted()
    if (dates.size !in 3..7) return
    var selectedDay by remember(dates) { mutableStateOf(dates.first()) }
    var inputs by remember(dates) { mutableStateOf(emptyMap<LocalDate, MultiDayInput>()) }
    var showCandidates by remember { mutableStateOf(false) }
    val selected = inputs[selectedDay] ?: MultiDayInput()
    val chooseActivity = stringResource(copy.chooseActivity)
    val visits = dates.mapNotNull { inputs[it]?.visit(it) }
    val firstIncomplete = dates.firstOrNull { date ->
        inputs[date]?.let { it.title.isNotBlank() && it.visit(date) == null } == true
    }
    val complete = visits.isNotEmpty() && firstIncomplete == null
    fun update(input: MultiDayInput) { inputs = inputs + (selectedDay to input) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(copy.title)) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(copy.help))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    dates.forEach { date ->
                        FilterChip(selected = date == selectedDay, onClick = { selectedDay = date; showCandidates = false },
                            label = { Text(displayDates.shortDay(date)) }, modifier = Modifier.testTag("guide-multi-date-$date"))
                    }
                }
                Box {
                    TextButton(onClick = { showCandidates = true }, modifier = Modifier.testTag("guide-multi-select")) {
                        Text(selected.title.ifBlank { chooseActivity })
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
                        label = { Text(stringResource(copy.earliest)) }, singleLine = true, modifier = Modifier.testTag("guide-multi-start"))
                    OutlinedTextField(selected.length, { if (it.length <= 4) update(selected.copy(length = it)) },
                        label = { Text(stringResource(copy.duration)) }, singleLine = true, modifier = Modifier.testTag("guide-multi-duration"))
                    TextButton(onClick = { inputs = inputs - selectedDay }) { Text(stringResource(copy.leaveEmpty)) }
                }
                Text(pluralStringResource(copy.ready, visits.size, visits.size))
                val incomplete = firstIncomplete
                if (incomplete != null) {
                    TextButton(
                        onClick = { selectedDay = incomplete; showCandidates = false },
                        modifier = Modifier.testTag("guide-multi-fix-incomplete"),
                    ) {
                        Text(stringResource(copy.incomplete, displayDates.shortDay(incomplete)))
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = complete, onClick = { onReview(GuideWeekSelection(page, visits)) }) { Text(stringResource(copy.review)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

private data class GuideMultiCopy(
    val title: Int,
    val help: Int,
    val chooseActivity: Int,
    val earliest: Int,
    val duration: Int,
    val leaveEmpty: Int,
    val review: Int,
    val incomplete: Int,
    val ready: Int,
)

private fun guideMultiCopy(language: String): GuideMultiCopy =
    when (language) {
        "he", "iw" -> GuideMultiCopy(
            R.string.guide_multi_title_he,
            R.string.guide_multi_help_he,
            R.string.guide_multi_choose_activity_he,
            R.string.guide_multi_earliest_he,
            R.string.guide_multi_duration_he,
            R.string.guide_multi_leave_empty_he,
            R.string.guide_multi_review_he,
            R.string.guide_multi_incomplete_he,
            R.plurals.guide_multi_ready_he,
        )
        "es" -> GuideMultiCopy(
            R.string.guide_multi_title_es,
            R.string.guide_multi_help_es,
            R.string.guide_multi_choose_activity_es,
            R.string.guide_multi_earliest_es,
            R.string.guide_multi_duration_es,
            R.string.guide_multi_leave_empty_es,
            R.string.guide_multi_review_es,
            R.string.guide_multi_incomplete_es,
            R.plurals.guide_multi_ready_es,
        )
        else -> GuideMultiCopy(
            R.string.guide_multi_title,
            R.string.guide_multi_help,
            R.string.guide_multi_choose_activity,
            R.string.guide_multi_earliest,
            R.string.guide_multi_duration,
            R.string.guide_multi_leave_empty,
            R.string.guide_multi_review,
            R.string.guide_multi_incomplete,
            R.plurals.guide_multi_ready,
        )
    }
