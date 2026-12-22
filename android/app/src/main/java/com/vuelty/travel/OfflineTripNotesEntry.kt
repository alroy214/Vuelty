package com.vuelty.travel

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OfflineTripNotesEntry(tripId: String, locale: Locale) {
    val context = LocalContext.current
    val strings = remember(context, locale) {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        context.createConfigurationContext(configuration)
    }
    val store = remember(context, tripId) { TripTicketStores(context.noBackupFilesDir).notesForTrip(tripId) }
    val scope = rememberCoroutineScope()
    var open by remember(tripId) { mutableStateOf(false) }
    var busy by remember(tripId) { mutableStateOf(false) }
    var loaded by remember(tripId) { mutableStateOf(false) }
    var editing by remember(tripId) { mutableStateOf(false) }
    var error by remember(tripId) { mutableStateOf<Int?>(null) }
    var notes by remember(tripId) { mutableStateOf(OfflineTripNotes()) }
    fun readNotes() {
        if (busy) return
        busy = true
        loaded = false
        error = null
        scope.launch {
            try {
                notes = withContext(Dispatchers.IO) { store.read() }
                editing = notes.empty
                loaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = R.string.offline_notes_read_error
            } finally {
                busy = false
            }
        }
    }
    TextButton(onClick = { open = true; readNotes() }) { Text(strings.getString(R.string.offline_notes_open)) }
    if (!open) return
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text(strings.getString(R.string.offline_notes_title)) },
        text = {
            Column(
                Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!loaded || editing) Text(strings.getString(R.string.offline_notes_hint))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let {
                    Text(
                        strings.getString(it),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (loaded && !editing) {
                    OfflineTripNoteReference(strings.getString(R.string.offline_notes_address), notes.address)
                    OfflineTripNoteReference(strings.getString(R.string.offline_notes_contact), notes.emergencyContact)
                    OfflineTripNoteReference(strings.getString(R.string.offline_notes_insurance), notes.insurance)
                }
                if (loaded && editing) {
                    OutlinedTextField(notes.address, { notes = notes.copy(address = it) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 4,
                        label = { Text(strings.getString(R.string.offline_notes_address)) })
                    OutlinedTextField(notes.emergencyContact, { notes = notes.copy(emergencyContact = it) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 4,
                        label = { Text(strings.getString(R.string.offline_notes_contact)) })
                    OutlinedTextField(notes.insurance, { notes = notes.copy(insurance = it) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 4,
                        label = { Text(strings.getString(R.string.offline_notes_insurance)) })
                    if (!notes.valid) Text(strings.getString(R.string.offline_notes_length), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (error == R.string.offline_notes_read_error) {
                TextButton(onClick = { readNotes() }) { Text(strings.getString(R.string.offline_notes_retry)) }
            } else if (loaded && !editing) {
                TextButton(onClick = { editing = true }) { Text(strings.getString(R.string.offline_notes_edit)) }
            } else TextButton(enabled = loaded && notes.valid && !busy, onClick = {
                val chosen = notes
                busy = true
                error = null
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { store.save(chosen) }
                        open = false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        error = R.string.offline_notes_save_error
                    } finally {
                        busy = false
                    }
                }
            }) { Text(strings.getString(R.string.offline_notes_save)) }
        },
        dismissButton = {
            val label = if (loaded && !editing) R.string.offline_notes_close else R.string.offline_notes_cancel
            TextButton(enabled = !busy, onClick = { open = false }) { Text(strings.getString(label)) }
        },
    )
}

@Composable
private fun OfflineTripNoteReference(label: String, value: String) {
    if (value.isBlank()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
    }
}
