package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class OvernightTimingFields(val start: String, val endDate: String, val end: String)

internal fun parseOvernightTiming(input: OvernightTimingFields, date: LocalDate): PlannedOvernightRead.Explicit? {
    if (!clockPattern.matches(input.start) || !clockPattern.matches(input.end) ||
        !datePattern.matches(input.endDate)) return null
    return runCatching {
        val endDate = LocalDate.parse(input.endDate)
        require(endDate > date && endDate.year in 1..9999)
        PlannedOvernightRead.Explicit(date.atTime(LocalTime.parse(input.start)),
            endDate.atTime(LocalTime.parse(input.end)))
    }.getOrNull()
}

private val clockPattern = Regex("[0-9]{2}:[0-9]{2}")
private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

enum class OvernightDraftConflict { NoKnownOverlap, Conflict, Unresolved }

class PlannedOvernightTimingDraft internal constructor(
    internal val timing: TravelInterval,
    internal val conflict: OvernightDraftConflict,
    internal val change: OvernightTimingChange?,
)

@Composable
internal fun PlannedOvernightTimingDraftDialog(
    repository: TripRepository, tripId: String, event: Event, revision: Long,
    original: PlannedOvernightReview, locale: Locale, saving: Boolean,
    save: (OvernightTimingChange) -> Unit, close: () -> Unit,
) {
    val marker = original.marker
    val clock = remember { DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT) }
    val initial = remember(marker) {
        OvernightTimingFields(clock.format(marker.start), marker.endExclusive.toLocalDate().toString(),
            clock.format(marker.endExclusive))
    }
    var input by remember { mutableStateOf(initial) }
    var confirmDiscard by remember { mutableStateOf(false) }
    fun requestClose() {
        if (saving) return
        if (input != initial) confirmDiscard = true else close()
    }
    var request by remember { mutableStateOf<OvernightTimingFields?>(null) }
    var result by remember { mutableStateOf<PlannedOvernightTimingDraft?>(null) }
    var finished by remember { mutableStateOf(false) }
    fun change(next: OvernightTimingFields) {
        if (saving) return
        input = next
        request = null
        result = null
        finished = false
    }
    LaunchedEffect(request) {
        val requested = request ?: return@LaunchedEffect
        result = try {
            withContext(Dispatchers.IO) { repository.overnightTimingDraft(tripId, event, revision, original, requested) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        finished = true
    }
    if (confirmDiscard) {
        AlertDialog(
            modifier = Modifier.testTag("overnight-draft-discard-confirmation"),
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.overnight_draft_discard_title)) },
            text = { Text(stringResource(R.string.overnight_draft_discard_detail)) },
            confirmButton = {
                TextButton(onClick = close, modifier = Modifier.testTag("overnight-draft-discard")) {
                    Text(stringResource(R.string.overnight_draft_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }, modifier = Modifier.testTag("overnight-draft-keep-editing")) {
                    Text(stringResource(R.string.overnight_draft_keep_editing))
                }
            },
        )
        return
    }
    AlertDialog(
        modifier = Modifier.testTag("planned-overnight-timing-draft"),
        title = { Text(stringResource(R.string.overnight_draft_title)) },
        onDismissRequest = ::requestClose,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.overnight_draft_fixed_start, marker.start.toLocalDate().toString()))
                DraftField(input.start, R.string.overnight_draft_start, "overnight-draft-start") {
                    change(input.copy(start = it))
                }
                DraftField(input.endDate, R.string.overnight_draft_end_date, "overnight-draft-end-date") {
                    change(input.copy(endDate = it))
                }
                DraftField(input.end, R.string.overnight_draft_end, "overnight-draft-end") {
                    change(input.copy(end = it))
                }
                if (request != null && !finished) Text(stringResource(R.string.overnight_review_loading))
                if (finished && result == null) {
                    Text(stringResource(R.string.overnight_draft_invalid),
                        modifier = Modifier.testTag("overnight-draft-invalid"))
                }
                result?.let { OvernightTimingDraftResult(it, locale) }
                if (saving) Text(stringResource(R.string.overnight_review_loading))
            }
        },
        confirmButton = {
            val prepared = result?.change?.takeIf { finished && request == input }
            if (prepared != null) {
                TextButton(enabled = !saving, onClick = { save(prepared) },
                    modifier = Modifier.testTag("overnight-draft-save")) {
                    Text(stringResource(R.string.overnight_draft_save))
                }
            } else TextButton(
                enabled = request == null && !saving,
                onClick = { request = input },
                modifier = Modifier.testTag("overnight-draft-check"),
            ) { Text(stringResource(R.string.overnight_draft_check)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = ::requestClose, modifier = Modifier.testTag("overnight-draft-close")) {
                Text(stringResource(R.string.overnight_review_close))
            }
        },
    )
}

@Composable
private fun DraftField(value: String, label: Int, tag: String, change: (String) -> Unit) {
    OutlinedTextField(value, onValueChange = { if (it.length <= 10) change(it) },
        label = { Text(stringResource(label)) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(tag))
}

@Composable
private fun OvernightTimingDraftResult(result: PlannedOvernightTimingDraft, locale: Locale) {
    val format = remember(locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
    }
    fun label(endpoint: TravelEndpoint) = endpoint.localTime.format(format) +
        " · " + endpoint.zone.id + " (" + endpoint.offset.id + ")"
    Column(Modifier.testTag("overnight-draft-result")) {
        Text(label(result.timing.start))
        Text(label(result.timing.end))
        val warning = when (result.conflict) {
            OvernightDraftConflict.Conflict -> R.string.overnight_draft_overlap
            OvernightDraftConflict.Unresolved -> R.string.overnight_draft_unknown_conflicts
            OvernightDraftConflict.NoKnownOverlap -> null
        }
        warning?.let { Text(stringResource(it), modifier = Modifier.testTag("overnight-draft-warning")) }
    }
}
