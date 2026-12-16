package com.vuelty.travel

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TripIcsExportEntry(tripId: String, repository: TripRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember(tripId) { mutableStateOf<TripIcsDraft?>(null) }
    var pending by remember(tripId) { mutableStateOf<TripIcsDraft?>(null) }
    var status by remember(tripId) { mutableStateOf<String?>(null) }
    var busy by remember(tripId) { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reply ->
        val draft = pending
        pending = null
        val uri = reply.data?.data
        if (reply.resultCode == Activity.RESULT_OK && uri?.scheme == "content" && draft != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: throw IOException("Unable to open save location")
                        output.use { it.write(draft.bytes) }
                    }
                    status = "Calendar file saved."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    status = "Could not save the calendar file. The selected location may contain a partial file."
                } finally {
                    busy = false
                }
            }
        }
    }
    TextButton(enabled = !busy && pending == null, onClick = {
        status = null
        busy = true
        scope.launch {
            try {
                preview = withContext(Dispatchers.IO) { repository.tripIcsExport(tripId, Instant.now()) }
                if (preview == null) status = "Could not read this trip."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = "Could not prepare this trip’s calendar."
            } finally {
                busy = false
            }
        }
    }) { Text("Export calendar (.ics)") }
    status?.let { Text(it) }
    preview?.let { draft ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Export this trip’s calendar") },
            text = {
                Text("Events to export: ${draft.included}. Events skipped because their timing is incomplete or unverified: ${draft.skipped}. Only event titles and times are included. No wallet files or notes are exported.")
            },
            confirmButton = {
                TextButton(enabled = draft.included > 0, onClick = {
                    preview = null
                    pending = draft
                    try {
                        picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "text/calendar"
                            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            putExtra(Intent.EXTRA_TITLE, "Vuelty-trip.ics")
                        })
                    } catch (failure: android.content.ActivityNotFoundException) {
                        pending = null
                        status = "No local file picker is available."
                    }
                }) { Text("Choose save location") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Cancel") } },
        )
    }
}
