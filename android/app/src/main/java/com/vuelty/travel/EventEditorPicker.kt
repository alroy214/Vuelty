package com.vuelty.travel

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

internal enum class EventPickerField { DATE, START, END }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EventEditorPicker(
    field: EventPickerField,
    fieldLabel: String,
    draftDate: String,
    fallbackDate: LocalDate,
    draftStart: String,
    draftEnd: String,
    fallbackStart: LocalTime,
    dates: ClosedRange<LocalDate>,
    onDismiss: () -> Unit,
    onDate: (LocalDate) -> Unit,
    onTime: (LocalTime) -> Unit,
) {
    key(field) {
        if (field == EventPickerField.DATE) {
            val seed = (parseEventDate(draftDate) ?: fallbackDate).coerceIn(dates.start, dates.endInclusive)
            val allowed = remember(dates) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) = utcDate(utcTimeMillis) in dates
                    override fun isSelectableYear(year: Int) = year in dates.start.year..dates.endInclusive.year
                }
            }
            val state = rememberDatePickerState(
                initialSelectedDateMillis = seed.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                yearRange = dates.start.year..dates.endInclusive.year,
                selectableDates = allowed,
            )
            val candidate = state.selectedDateMillis?.let(::utcDate)?.takeIf { it in dates }
            DatePickerDialog(
                onDismissRequest = onDismiss,
                confirmButton = {
                    TextButton(onClick = { candidate?.let(onDate) }, enabled = candidate != null,
                        modifier = Modifier.testTag("event-picker-accept")) { Text(stringResource(android.R.string.ok)) }
                },
                dismissButton = { EventPickerCancel(onDismiss) },
            ) {
                DatePicker(state, modifier = Modifier.testTag("event-picker-date"), title = { Text(fieldLabel, Modifier.padding(24.dp)) }, showModeToggle = false)
            }
        } else {
            val seed = if (field == EventPickerField.END) parseEventTime(draftEnd) else null
            val initial = seed ?: parseEventTime(draftStart) ?: fallbackStart
            val state = rememberTimePickerState(initial.hour, initial.minute,
                is24Hour = DateFormat.is24HourFormat(LocalContext.current))
            var useKeyboard by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(fieldLabel) },
                text = {
                    Box(Modifier.testTag("event-picker-time")) {
                        if (useKeyboard) TimeInput(state) else TimePicker(state)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onTime(LocalTime.of(state.hour, state.minute)) },
                        modifier = Modifier.testTag("event-picker-accept")) { Text(stringResource(android.R.string.ok)) }
                },
                dismissButton = {
                    androidx.compose.foundation.layout.Row {
                        TextButton(onClick = { useKeyboard = !useKeyboard },
                            modifier = Modifier.testTag("event-picker-time-mode")) {
                            Text(stringResource(if (useKeyboard) R.string.event_picker_clock else R.string.event_picker_keyboard))
                        }
                        EventPickerCancel(onDismiss)
                    }
                },
            )
        }
    }
}

@Composable
private fun EventPickerCancel(onDismiss: () -> Unit) {
    TextButton(onClick = onDismiss, modifier = Modifier.testTag("event-picker-cancel")) {
        Text(stringResource(android.R.string.cancel))
    }
}

private fun utcDate(value: Long): LocalDate =
    Instant.ofEpochMilli(value).atOffset(ZoneOffset.UTC).toLocalDate()

private fun parseEventDate(raw: String): LocalDate? = runCatching { LocalDate.parse(raw) }.getOrNull()
private fun parseEventTime(raw: String): LocalTime? = runCatching { LocalTime.parse(raw) }.getOrNull()
