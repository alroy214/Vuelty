package com.vuelty.travel

import android.app.Activity
import android.content.Intent
import androidx.annotation.StringRes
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TripBackupEntry(
    tripId: String?, repository: TripRepository, onRestored: () -> Unit, enabled: Boolean = true,
    onWorkingChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(tripId) { mutableStateOf(false) }
    var status by remember(tripId) { mutableStateOf<Int?>(null) }
    var reviewExport by remember(tripId) { mutableStateOf(false) }
    var pending by remember(tripId) { mutableStateOf<ByteArray?>(null) }
    var preview by remember(tripId) { mutableStateOf<TripBackupV1?>(null) }
    var reviewRestore by remember(tripId) { mutableStateOf<TripBackupV1?>(null) }

    fun work(@StringRes error: Int, action: suspend () -> Unit) {
        status = null
        busy = true
        onWorkingChanged(true)
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status = error
            } finally {
                busy = false
                onWorkingChanged(false)
            }
        }
    }

    val writer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val bytes = pending
        pending = null
        val uri = response.data?.data
        if (response.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        if (uri?.scheme == "content" && bytes != null) {
            work(R.string.trip_backup_write_failed) {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    output.use { it.write(bytes) }
                }
                status = R.string.trip_backup_saved
            }
        } else {
            status = R.string.trip_backup_not_written
        }
    }
    val reader = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val uri = response.data?.data
        if (response.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        if (uri?.scheme == "content") {
            work(R.string.trip_backup_read_failed) {
                preview = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                    input.use(TripBackupCodec::decode)
                }
            }
        } else {
            status = R.string.trip_backup_not_selected
        }
    }
    if (tripId != null) {
        TextButton(enabled = enabled && !busy && pending == null, onClick = { reviewExport = true }) { Text(stringResource(R.string.trip_backup_save)) }
    }
    TextButton(enabled = enabled && !busy && pending == null, onClick = {
        status = null
        try {
            reader.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "application/octet-stream"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            })
        } catch (failure: android.content.ActivityNotFoundException) {
            status = R.string.trip_backup_no_picker
        }
    }) { Text(stringResource(R.string.trip_backup_preview)) }
    status?.let { Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    if (reviewExport && tripId != null) {
        AlertDialog(
            onDismissRequest = { reviewExport = false },
            title = { Text(stringResource(R.string.trip_backup_export_title)) },
            text = { Text(stringResource(R.string.trip_backup_export_disclosure)) },
            confirmButton = {
                TextButton(onClick = {
                    reviewExport = false
                    work(R.string.trip_backup_prepare_failed) {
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
                }) { Text(stringResource(R.string.trip_backup_choose_location)) }
            },
            dismissButton = { TextButton(onClick = { reviewExport = false }) { Text(stringResource(R.string.trip_backup_cancel)) } },
        )
    }
    preview?.let { backup ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(stringResource(R.string.trip_backup_preview_title)) },
            text = {
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text(backup.title)
                    Text(backup.destinations)
                    Text("${backup.start} – ${backup.end}")
                    Text(stringResource(R.string.trip_backup_plan_counts, backup.events.size, backup.events.count { it.timing == null }))
                    Text(stringResource(R.string.trip_backup_preview_disclosure))
                    backup.events.take(20).forEach { Text("${it.date} ${it.start} · ${it.title}") }
                    if (backup.events.size > 20) Text(stringResource(R.string.trip_backup_first_twenty))
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { preview = null; reviewRestore = backup }) { Text(stringResource(R.string.trip_backup_review_restore)) }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text(stringResource(R.string.trip_backup_close_preview)) } },
        )
    }
    reviewRestore?.let { backup ->
        AlertDialog(
            onDismissRequest = { if (!busy) reviewRestore = null },
            title = { Text(stringResource(R.string.trip_backup_restore_title)) },
            text = {
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.trip_backup_restore_disclosure, backup.events.size))
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    reviewRestore = null
                    work(R.string.trip_backup_restore_failed) {
                        withContext(Dispatchers.IO) { repository.restoreTripBackup(backup) }
                        status = R.string.trip_backup_restored
                        onRestored()
                    }
                }) { Text(stringResource(R.string.trip_backup_create)) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { reviewRestore = null }) { Text(stringResource(R.string.trip_backup_cancel)) } },
        )
    }
}
