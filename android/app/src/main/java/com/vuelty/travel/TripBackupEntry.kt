package com.vuelty.travel

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TripBackupEntry(tripId: String?, repository: TripRepository, onRestored: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(tripId) { mutableStateOf(false) }
    var status by remember(tripId) { mutableStateOf<String?>(null) }
    var reviewExport by remember(tripId) { mutableStateOf(false) }
    var pending by remember(tripId) { mutableStateOf<ByteArray?>(null) }
    var preview by remember(tripId) { mutableStateOf<TripBackupV1?>(null) }
    var reviewRestore by remember(tripId) { mutableStateOf<TripBackupV1?>(null) }

    fun work(error: String, action: suspend () -> Unit) {
        status = null
        busy = true
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = error
            } finally {
                busy = false
            }
        }
    }

    val writer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val bytes = pending
        pending = null
        val uri = response.data?.data
        if (response.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        if (uri?.scheme == "content" && bytes != null) {
            work("Could not save this backup. The chosen location may contain a partial file.") {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    output.use { it.write(bytes) }
                }
                status = "Trip backup saved."
            }
        } else {
            status = "No backup was written. Choose a save location again."
        }
    }
    val reader = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val uri = response.data?.data
        if (response.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        if (uri?.scheme == "content") {
            work("Could not read this backup. It may be damaged, too large, or use an unsupported version.") {
                preview = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                    input.use(TripBackupCodec::decode)
                }
            }
        } else {
            status = "No readable backup was selected. Choose a local backup file again."
        }
    }
    if (tripId != null) {
        TextButton(enabled = !busy && pending == null, onClick = { reviewExport = true }) { Text("Save trip backup") }
    }
    TextButton(enabled = !busy && pending == null, onClick = {
        status = null
        try {
            reader.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "application/octet-stream"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            })
        } catch (failure: android.content.ActivityNotFoundException) {
            status = "No local file picker is available."
        }
    }) { Text("Preview trip backup") }
    status?.let { Text(it) }
    if (reviewExport && tripId != null) {
        AlertDialog(
            onDismissRequest = { reviewExport = false },
            title = { Text("Save this trip’s backup") },
            text = { Text("Includes trip name, destinations, dates and calendar plan titles, categories and times. Does not include stays, locations, private notes, tickets or account data. The file is not encrypted.") },
            confirmButton = {
                TextButton(onClick = {
                    reviewExport = false
                    work("Could not prepare or choose a location for this backup.") {
                        pending = withContext(Dispatchers.IO) {
                            TripBackupCodec.encode(repository.tripBackup(tripId) ?: throw IOException())
                        }
                        try {
                            writer.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                type = "application/octet-stream"
                                addCategory(Intent.CATEGORY_OPENABLE)
                                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                                putExtra(Intent.EXTRA_TITLE, "Vuelty-trip.vueltybackup")
                            })
                        } catch (failure: Exception) {
                            pending = null
                            throw failure
                        }
                    }
                }) { Text("Choose save location") }
            },
            dismissButton = { TextButton(onClick = { reviewExport = false }) { Text("Cancel") } },
        )
    }
    preview?.let { backup ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Trip backup preview") },
            text = {
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text(backup.title)
                    Text(backup.destinations)
                    Text("${backup.start} – ${backup.end}")
                    Text("Calendar plans: ${backup.events.size}. Without a verified time zone: ${backup.events.count { it.timing == null }}.")
                    Text("No changes were made. Private notes, tickets, stays, locations and account data are not in this backup.")
                    backup.events.take(20).forEach { Text("${it.date} ${it.start} · ${it.title}") }
                    if (backup.events.size > 20) Text("Showing the first 20 plans.")
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { preview = null; reviewRestore = backup }) { Text("Review restore") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Close preview") } },
        )
    }
    reviewRestore?.let { backup ->
        AlertDialog(
            onDismissRequest = { if (!busy) reviewRestore = null },
            title = { Text("Restore as a new trip?") },
            text = {
                Text("Creates a separate trip with ${backup.events.size} local plans. Existing trips and bookings stay unchanged. These plans are not booking confirmations. Unverified times stay unverified. Private notes and tickets are not restored.")
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    reviewRestore = null
                    work("Could not restore the backup. Existing trips and bookings were not changed.") {
                        withContext(Dispatchers.IO) { repository.restoreTripBackup(backup) }
                        status = "Restored as a new trip. Find it under Your trips."
                        onRestored()
                    }
                }) { Text("Create new trip") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { reviewRestore = null }) { Text("Cancel") } },
        )
    }
}
