package com.vuelty.travel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OfflineTripNotesEntry(tripId: String) {
    val context = LocalContext.current
    val store = remember(context, tripId) { TripTicketStores(context.noBackupFilesDir).notesForTrip(tripId) }
    val scope = rememberCoroutineScope()
    var open by remember(tripId) { mutableStateOf(false) }
    var busy by remember(tripId) { mutableStateOf(false) }
    var loaded by remember(tripId) { mutableStateOf(false) }
    var error by remember(tripId) { mutableStateOf<String?>(null) }
    var notes by remember(tripId) { mutableStateOf(OfflineTripNotes()) }
    TextButton(onClick = {
        open = true
        busy = true
        loaded = false
        error = null
        scope.launch {
            try {
                notes = withContext(Dispatchers.IO) { store.read() }
                loaded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = "Could not read the saved notes."
            } finally {
                busy = false
            }
        }
    }) { Text("Offline notes") }
    if (!open) return
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text("Private trip notes") },
        text = {
            Column(
                Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Enter your own details. These notes stay on this device and aren’t included in backups or calendar exports.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (loaded) {
                    OutlinedTextField(notes.address, { notes = notes.copy(address = it) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 4,
                        label = { Text("Address in the local language") })
                    OutlinedTextField(notes.emergencyContact, { notes = notes.copy(emergencyContact = it) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 4,
                        label = { Text("Emergency contact") })
                    OutlinedTextField(notes.insurance, { notes = notes.copy(insurance = it) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 4,
                        label = { Text("Insurance details") })
                    if (!notes.valid) Text("Use up to 1,000 characters in each field.", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = loaded && notes.valid && !busy, onClick = {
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
                        error = "Could not save the notes."
                    } finally {
                        busy = false
                    }
                }
            }) { Text("Save notes") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { open = false }) { Text("Cancel") } },
    )
}
