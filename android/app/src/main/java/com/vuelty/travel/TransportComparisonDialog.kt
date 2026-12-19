package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

/** A temporary calculator. The only callback is dismiss; it has no repository dependency. */
@Composable
internal fun TransportComparisonDialog(date: LocalDate, onDismiss: () -> Unit) {
    var origin by remember(date) { mutableStateOf("") }
    var destination by remember(date) { mutableStateOf("") }
    var originZone by remember(date) { mutableStateOf<ZoneId?>(null) }
    var destinationZone by remember(date) { mutableStateOf<ZoneId?>(null) }
    var zonePicker by remember(date) { mutableStateOf<Boolean?>(null) }
    var picker by remember(date) { mutableStateOf<Pair<TransportClockField, EventPickerField>?>(null) }
    val optionLabels = remember(date) { mutableStateListOf("", "") }
    val optionNames = optionLabels.mapIndexed { index, value ->
        if (value.isBlank()) stringResource(R.string.transport_compare_option, index + 1)
        else stringResource(R.string.transport_option_named, index + 1, android.text.BidiFormatter.getInstance().unicodeWrap(value.trim()))
    }
    val hasNames = optionLabels.any { it.isNotBlank() }
    val clocks = remember(date) {
        mutableStateListOf(
            ManualClockDraft(date = date), ManualClockDraft(),
            ManualClockDraft(date = date), ManualClockDraft(),
        )
    }
    val labels = rememberCalendarDisplayDates()
    val dateLabel = labels.longDay(date)
    val locale = LocalConfiguration.current.locales[0]
    val timeFormat = remember(locale) { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale) }
    val review = reviewTransportInputs(origin, destination, originZone, destinationZone, date,
        TransportOptionInput(clocks[0].resolvedInput(), clocks[1].resolvedInput()),
        TransportOptionInput(clocks[2].resolvedInput(), clocks[3].resolvedInput()))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.transport_compare_title)) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).testTag("transport-compare-form"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.transport_compare_description))
                Text(stringResource(R.string.transport_compare_departure_day, dateLabel))
                OutlinedTextField(origin, { if (it.length <= 100) origin = it }, Modifier.fillMaxWidth().testTag("transport-compare-origin"),
                    label = { Text(stringResource(R.string.transport_compare_origin)) }, singleLine = true)
                OutlinedButton(onClick = { zonePicker = true }, Modifier.fillMaxWidth().testTag("transport-compare-origin-zone")) {
                    Text(stringResource(R.string.transport_compare_origin_zone, originZone?.id ?: stringResource(R.string.transport_compare_choose)))
                }
                OutlinedTextField(destination, { if (it.length <= 100) destination = it }, Modifier.fillMaxWidth().testTag("transport-compare-destination"),
                    label = { Text(stringResource(R.string.transport_compare_destination)) }, singleLine = true)
                OutlinedButton(onClick = { zonePicker = false }, Modifier.fillMaxWidth().testTag("transport-compare-destination-zone")) {
                    Text(stringResource(R.string.transport_compare_destination_zone, destinationZone?.id ?: stringResource(R.string.transport_compare_choose)))
                }
                TransportClockField.entries.forEachIndexed { index, field ->
                    if (index % 2 == 0) {
                        val option = index / 2
                        Text(optionNames[option], style = MaterialTheme.typography.titleSmall)
                        OutlinedTextField(optionLabels[option], { value ->
                            if (value.length <= 40 && value.none { it.isISOControl() ||
                                it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) optionLabels[option] = value
                        }, Modifier.fillMaxWidth().testTag("transport-option-name-$option"),
                            label = { Text(stringResource(R.string.transport_option_name)) }, singleLine = true)
                    }
                    Text(transportClockLabel(field))
                    val clock = clocks[index]
                    if (index % 2 != 0) {
                        OutlinedButton(onClick = { picker = field to EventPickerField.DATE },
                            Modifier.fillMaxWidth().testTag("transport-compare-date-$index")) {
                            Text(clock.date?.let { labels.longDay(it) } ?: stringResource(R.string.transport_compare_choose_date))
                        }
                    }
                    OutlinedButton(onClick = { picker = field to EventPickerField.START },
                        Modifier.fillMaxWidth().testTag("transport-compare-time-$index")) {
                        Text(clock.time?.format(timeFormat) ?: stringResource(R.string.transport_compare_choose_time))
                    }
                    if (review is TransportComparisonReview.OffsetRequired && review.field == field) {
                        Text(stringResource(R.string.transport_compare_offset_required))
                        review.offsets.forEach { offset ->
                            OutlinedButton(onClick = { clocks[index] = clock.copy(offset = offset) },
                                Modifier.fillMaxWidth().testTag("transport-compare-offset-$index-${offset.id}")) {
                                Text(displayTripDayOffset(offset))
                            }
                        }
                    }
                    val chosen = clock.offset
                    if (chosen != null) {
                        TextButton(onClick = { clocks[index] = clock.copy(offset = null) }) {
                            Text(stringResource(R.string.transport_compare_change_offset, displayTripDayOffset(chosen)))
                        }
                    }
                    if (review is TransportComparisonReview.InvalidClock && review.field == field) {
                        Text(stringResource(R.string.transport_compare_invalid), color = MaterialTheme.colorScheme.error)
                    }
                }
                when (review) {
                    TransportComparisonReview.NotComparable -> Text(stringResource(R.string.transport_compare_not_comparable),
                        color = MaterialTheme.colorScheme.error)
                    is TransportComparisonReview.Ready -> {
                        val result = review.comparison
                        Text(if (hasNames) stringResource(R.string.transport_option_named_duration,
                            optionNames[0], durationLabel(result.first), optionNames[1], durationLabel(result.second))
                        else stringResource(R.string.transport_compare_result, durationLabel(result.first), durationLabel(result.second)),
                            Modifier.testTag("transport-compare-result"), style = MaterialTheme.typography.titleSmall)
                        val shorter = result.shorterOption
                        Text(if (shorter == null) stringResource(R.string.transport_compare_tie) else
                            if (hasNames) stringResource(R.string.transport_option_named_shorter, optionNames[shorter - 1], durationLabel(result.difference))
                            else stringResource(R.string.transport_compare_shorter, shorter, durationLabel(result.difference)),
                            Modifier.testTag("transport-compare-shorter"))
                    }
                    else -> Unit
                }
                TransportFares(date, optionNames)
                TransportQuoteDates(date, optionNames)
                TransportCancellationNotes(date, optionNames)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("transport-compare-close")) {
                Text(stringResource(R.string.transport_compare_close))
            }
        },
    )
    zonePicker?.let { isOrigin ->
        TransportZonePicker(isOrigin, onDismiss = { zonePicker = null }) { selected ->
            if (isOrigin && selected != originZone) {
                originZone = selected
                clocks[0] = clocks[0].copy(offset = null)
                clocks[2] = clocks[2].copy(offset = null)
            }
            if (!isOrigin && selected != destinationZone) {
                destinationZone = selected
                clocks[1] = clocks[1].copy(offset = null)
                clocks[3] = clocks[3].copy(offset = null)
            }
            zonePicker = null
        }
    }
    picker?.let { (field, mode) ->
        val index = field.ordinal
        val current = clocks[index]
        EventEditorPicker(
            field = mode, fieldLabel = transportClockLabel(field),
            draftDate = current.date?.toString().orEmpty(), fallbackDate = date,
            draftStart = current.time?.toString().orEmpty(), draftEnd = "", fallbackStart = LocalTime.NOON,
            dates = date.minusDays(1)..date.plusDays(8),
            onDismiss = { picker = null },
            onDate = { clocks[index] = current.withDate(it); picker = null },
            onTime = { clocks[index] = current.withTime(it); picker = null },
        )
    }
}

@Composable
private fun TransportQuoteDates(date: LocalDate, optionNames: List<String>) {
    var expanded by remember(date) { mutableStateOf(false) }
    val enteredDates = remember(date) { mutableStateListOf("", "") }
    val dates = rememberCalendarDisplayDates()
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("transport-quote-dates-toggle")) {
        val label = if (expanded) R.string.transport_quote_dates_hide else R.string.transport_quote_dates_add
        Text(stringResource(label))
    }
    if (!expanded) return

    Text(stringResource(R.string.transport_quote_dates_hint))
    enteredDates.forEachIndexed { index, value ->
        val parsed = remember(value) {
            if (value.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) {
                runCatching { LocalDate.parse(value) }.getOrNull()?.takeIf { it.year > 0 }
            } else null
        }
        val invalid = value.isNotEmpty() && parsed == null
        OutlinedTextField(
            value = value,
            onValueChange = { if (it.length <= 10) enteredDates[index] = it },
            modifier = Modifier.fillMaxWidth().testTag("transport-quote-date-$index"),
            label = { Text(stringResource(R.string.transport_quote_date_option, optionNames[index])) },
            placeholder = { Text("YYYY-MM-DD") },
            singleLine = true,
            isError = invalid,
        )
        val status = when {
            invalid -> stringResource(R.string.transport_quote_date_invalid)
            parsed == null -> stringResource(R.string.transport_quote_date_unknown)
            else -> stringResource(R.string.transport_quote_date_entered, dates.longDay(parsed))
        }
        Text(status, Modifier.testTag("transport-quote-date-status-$index"))
    }
}

@Composable
private fun TransportCancellationNotes(date: LocalDate, optionNames: List<String>) {
    var expanded by remember(date) { mutableStateOf(false) }
    val notes = remember(date) { mutableStateListOf("", "") }
    OutlinedButton(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth().testTag("transport-cancellation-toggle"),
    ) {
        Text(stringResource(if (expanded) R.string.transport_cancellation_hide else R.string.transport_cancellation_add))
    }
    if (!expanded) return
    Text(stringResource(R.string.transport_cancellation_hint))
    notes.forEachIndexed { index, note ->
        OutlinedTextField(
            value = note,
            onValueChange = { value ->
                if (value.length <= 250 && value.none { it.isISOControl() ||
                        it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) notes[index] = value
            },
            modifier = Modifier.fillMaxWidth().testTag("transport-cancellation-$index"),
            label = { Text(stringResource(R.string.transport_cancellation_option, optionNames[index])) },
            placeholder = { Text(stringResource(R.string.transport_cancellation_unknown)) },
            maxLines = 3,
        )
    }
}

@Composable
private fun TransportFares(date: LocalDate, optionNames: List<String>) {
    var expanded by remember(date) { mutableStateOf(false) }
    var currency by remember(date) { mutableStateOf("") }
    var travelers by remember(date) { mutableStateOf("") }
    var first by remember(date) { mutableStateOf("") }
    var second by remember(date) { mutableStateOf("") }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("transport-fares-toggle")) {
        Text(stringResource(if (expanded) R.string.transport_fares_hide else R.string.transport_fares_add))
    }
    if (!expanded) return
    Text(stringResource(R.string.transport_fares_hint))
    OutlinedTextField(currency, { if (it.length <= 3) currency = it }, Modifier.fillMaxWidth().testTag("transport-fares-currency"),
        label = { Text(stringResource(R.string.transport_fares_currency)) }, singleLine = true)
    OutlinedTextField(travelers, { if (it.length <= 3) travelers = it }, Modifier.fillMaxWidth().testTag("transport-fares-travelers"),
        label = { Text(stringResource(R.string.transport_fares_travelers)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    listOf(first, second).forEachIndexed { index, total ->
        OutlinedTextField(total, {
            if (it.length <= 16) { if (index == 0) first = it else second = it }
        }, Modifier.fillMaxWidth().testTag("transport-fares-total-$index"),
            label = { Text(stringResource(R.string.transport_option_named_fare, optionNames[index])) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
    val locale = LocalConfiguration.current.locales[0]
    val fares = remember(currency, travelers, first, second) { compareManualTransportFares(currency, travelers, first, second) }
    if (fares != null) {
        val formatter = remember(locale, fares.currency) {
            NumberFormat.getNumberInstance(locale).apply {
                minimumFractionDigits = fares.currency.defaultFractionDigits
                maximumFractionDigits = fares.currency.defaultFractionDigits
            }
        }
        val code = fares.currency.currencyCode
        Text(stringResource(R.string.transport_option_named_fares, code, optionNames[0], formatter.format(fares.first), optionNames[1], formatter.format(fares.second)),
            Modifier.testTag("transport-fares-result"))
        val cheaper = fares.cheaperOption
        Text(
            if (cheaper == null) stringResource(R.string.transport_fares_group_tie)
            else stringResource(R.string.transport_fares_group_cheaper, optionNames[cheaper - 1],
                formatter.format(fares.groupDifference), code),
            Modifier.testTag("transport-fares-group-result"),
        )
    } else if (listOf(currency, travelers, first, second).all { it.isNotBlank() }) {
        Text(stringResource(R.string.transport_fares_invalid), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun TransportZonePicker(isOrigin: Boolean, onDismiss: () -> Unit, onSelect: (ZoneId) -> Unit) {
    var search by remember(isOrigin) { mutableStateOf("") }
    val matches = remember(search) { findTripDayZones(search) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isOrigin) R.string.transport_compare_origin_zone_title else R.string.transport_compare_destination_zone_title)) },
        text = {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(search, { if (it.length <= 128) search = it }, Modifier.fillMaxWidth().testTag("transport-compare-zone-search"),
                    label = { Text(stringResource(R.string.trip_day_clock_search)) }, singleLine = true)
                if (search.trim().length >= 2 && matches.isEmpty()) Text(stringResource(R.string.trip_day_clock_no_matches))
                matches.forEach { id ->
                    OutlinedButton(onClick = { ConfirmedDayZone.parse(id)?.let(onSelect) },
                        Modifier.fillMaxWidth().testTag("transport-compare-zone-$id")) { Text(id) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun transportClockLabel(field: TransportClockField) = stringResource(
    when (field) {
        TransportClockField.FirstDeparture, TransportClockField.SecondDeparture -> R.string.transport_compare_departure
        TransportClockField.FirstArrival, TransportClockField.SecondArrival -> R.string.transport_compare_arrival
    },
)

@Composable
private fun durationLabel(value: Duration): String =
    stringResource(R.string.transport_compare_duration, value.toHours(), value.toMinutes() % 60)
