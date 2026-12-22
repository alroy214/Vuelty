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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.ZoneId

internal sealed interface TripDayClockLoad {
    data object Loading : TripDayClockLoad
    data object Unavailable : TripDayClockLoad
    data class Current(val confirmed: ZoneId?) : TripDayClockLoad
}

@Composable
internal fun TripDayClockDialog(
    request: TripDayClockRequest, load: TripDayClockLoad, current: Boolean,
    onDismiss: () -> Unit, onSave: (ZoneId) -> Unit,
) {
    val existing = (load as? TripDayClockLoad.Current)?.confirmed
    var query by remember(request, load) { mutableStateOf("") }
    var selected by remember(request, load) { mutableStateOf(existing) }
    val zone = selected
    val offsets = remember(request.date, zone) { zone?.let { tripDayClockOffsets(request.date, it) } }
    val labels = rememberCalendarDisplayDates()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.trip_day_clock_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(labels.longDay(request.date), style = MaterialTheme.typography.titleSmall)
                when {
                    !current || load == TripDayClockLoad.Unavailable ->
                        Text(stringResource(R.string.trip_day_clock_stale))
                    load == TripDayClockLoad.Loading -> Text(stringResource(R.string.trip_day_clock_loading))
                    else -> {
                        Text(stringResource(R.string.trip_day_clock_description))
                        if (zone == null) {
                            Text(stringResource(R.string.trip_day_clock_no_selection))
                        } else {
                            Text(stringResource(R.string.trip_day_clock_chosen, zone.id),
                                style = MaterialTheme.typography.titleSmall)
                            when {
                                offsets == null -> Text(stringResource(R.string.trip_day_clock_unavailable_date))
                                offsets.start == offsets.end -> Text(stringResource(R.string.trip_day_clock_one_offset,
                                    displayTripDayOffset(offsets.start)))
                                else -> Text(stringResource(R.string.trip_day_clock_two_offsets,
                                    displayTripDayOffset(offsets.start), displayTripDayOffset(offsets.end)))
                            }
                        }
                        OutlinedTextField(query, { if (it.length <= 128) query = it },
                            modifier = Modifier.fillMaxWidth().testTag("trip-day-clock-query"),
                            singleLine = true, label = { Text(stringResource(R.string.trip_day_clock_search)) })
                        val matches = remember(query) { findTripDayZones(query) }
                        if (query.trim().length >= 2 && matches.isEmpty()) {
                            Text(stringResource(R.string.trip_day_clock_no_matches))
                        }
                        matches.forEach { id ->
                            OutlinedButton(onClick = { selected = ConfirmedDayZone.parse(id) },
                                modifier = Modifier.fillMaxWidth().testTag("trip-day-clock-option-$id")) {
                                Text(id)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = current && load is TripDayClockLoad.Current && zone != null && offsets != null &&
                zone != existing,
                onClick = {
                    if (current && load is TripDayClockLoad.Current && zone != null && offsets != null && zone != existing) {
                        onSave(zone)
                    }
                },
                modifier = Modifier.testTag("trip-day-clock-save")) {
                Text(stringResource(R.string.trip_day_clock_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("trip-day-clock-cancel")) {
            Text(stringResource(android.R.string.cancel))
        } },
    )
}
