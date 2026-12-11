package com.vuelty.travel

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.LocalTime

/** No date, location, booking, source from the original review, or other event can be changed here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReviewedVisitTimeEditor(
    event: Event, busy: Boolean, onClose: () -> Unit, save: (LocalTime, LocalTime) -> Unit,
) {
    var start by remember(event.id) { mutableStateOf(event.start.toString()) }
    var end by remember(event.id) { mutableStateOf(event.end?.toString().orEmpty()) }
    var invalid by remember(event.id) { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = { if (!busy) onClose() }) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.itinerary_edit_saved_visit), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.itinerary_edit_saved_visit_explanation, event.date.toString()))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(start, { start = it; invalid = false }, label = {
                    Text(stringResource(R.string.itinerary_edit_saved_visit_start))
                }, modifier = Modifier.weight(1f).testTag("reviewed-visit-start"), singleLine = true, enabled = !busy)
                OutlinedTextField(end, { end = it; invalid = false }, label = {
                    Text(stringResource(R.string.itinerary_edit_saved_visit_end))
                }, modifier = Modifier.weight(1f).testTag("reviewed-visit-end"), singleLine = true, enabled = !busy)
            }
            if (invalid) {
                Text(stringResource(R.string.itinerary_edit_saved_visit_error), color = MaterialTheme.colorScheme.error)
            }
            Row {
                Button(enabled = !busy, onClick = {
                    val first = runCatching { LocalTime.parse(start.trim()) }.getOrNull()
                    val last = runCatching { LocalTime.parse(end.trim()) }.getOrNull()
                    if (first != null && last != null && resolveReviewedGardenEdit(event.date, first, last) != null) {
                        save(first, last)
                    } else invalid = true
                }) { Text(stringResource(R.string.itinerary_edit_saved_visit_save)) }
                TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(R.string.itinerary_approve_cancel)) }
            }
        }
    }
}
