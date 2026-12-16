package com.vuelty.travel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OfflineTripWalletEntry(tripId: String) {
    val context = LocalContext.current
    val store = remember(context, tripId) { TripTicketStores(context.noBackupFilesDir).forTrip(tripId) }
    val scope = rememberCoroutineScope()
    var wallet by remember(tripId) { mutableStateOf(false) }
    var busy by remember(tripId) { mutableStateOf(false) }
    var error by remember(tripId) { mutableStateOf<String?>(null) }
    var tickets by remember(tripId) { mutableStateOf(emptyList<OfflineTicketStore.Ticket>()) }
    var viewing by remember(tripId) { mutableStateOf<OfflineTicketStore.Ticket?>(null) }
    var removing by remember(tripId) { mutableStateOf<OfflineTicketStore.Ticket?>(null) }

    fun refresh(change: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                tickets = withContext(Dispatchers.IO) { change(); store.list() }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                error = when ((failure as? OfflineTicketStore.Rejected)?.reason) {
                    OfflineTicketStore.Rejection.Unsupported -> "Choose a PDF, PNG, or JPEG that opens on this device."
                    OfflineTicketStore.Rejection.TooLarge -> "This file is over 8 MiB. Choose a smaller copy."
                    null -> "Could not access offline tickets. Your original files have not changed."
                }
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) refresh { importChosenTripTicket(context, tripId, uri) }
    }
    Row {
        TextButton(onClick = { wallet = true; refresh() }) { Text("Offline tickets") }
        OfflineTripNotesEntry(tripId)
    }
    if (wallet && viewing == null && removing == null) {
        AlertDialog(
            onDismissRequest = { if (!busy) wallet = false },
            title = { Text("Offline tickets") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text("Choose a PDF or image to keep a private copy on this device.")
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!busy && tickets.isEmpty()) Text("No tickets saved for this trip.")
                    tickets.forEachIndexed { index, ticket ->
                        ListItem(
                            headlineContent = { Text("Ticket ${index + 1} · ${ticket.kind.name}") },
                            trailingContent = {
                                Row {
                                    TextButton(enabled = !busy, onClick = { viewing = ticket }) { Text("View") }
                                    TextButton(enabled = !busy, onClick = { removing = ticket }) { Text("Remove") }
                                }
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    picker.launch(arrayOf("application/pdf", "image/png", "image/jpeg"))
                }) { Text("Choose file") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { wallet = false }) { Text("Close") } },
        )
    }
    removing?.let { ticket ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove offline copy?") },
            text = { Text("The original file and your booking won’t change.") },
            confirmButton = {
                TextButton(onClick = { removing = null; refresh { store.remove(ticket) } }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
    viewing?.let { ticket ->
        key(ticket) { OfflineTicketViewer(store, ticket, onClose = { viewing = null }) }
    }
}

private data class TicketPage(val bitmap: Bitmap, val pages: Int)

@Composable
private fun OfflineTicketViewer(store: OfflineTicketStore, ticket: OfflineTicketStore.Ticket, onClose: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    var result by remember(store, ticket, page) { mutableStateOf<Result<TicketPage>?>(null) }
    LaunchedEffect(store, ticket, page) {
        result = try {
            Result.success(withContext(Dispatchers.IO) { readTicketPage(store, ticket, page) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    val image = result?.getOrNull()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Offline ticket") },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                when {
                    image != null -> {
                        Image(image.bitmap.asImageBitmap(), "Ticket page ${page + 1}", Modifier.fillMaxWidth())
                        if (image.pages > 1) {
                            Text("Page ${page + 1} of ${image.pages}", style = MaterialTheme.typography.bodyMedium)
                            Row {
                                TextButton(enabled = page > 0, onClick = { page-- }) { Text("Previous") }
                                TextButton(enabled = page + 1 < image.pages, onClick = { page++ }) { Text("Next") }
                            }
                        }
                    }
                    result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> Text("This ticket could not be opened.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

private fun readTicketPage(store: OfflineTicketStore, ticket: OfflineTicketStore.Ticket, page: Int): TicketPage {
    if (ticket.kind == OfflineTicketStore.Kind.PDF) {
        val descriptor = ParcelFileDescriptor.open(store.localFile(ticket), ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (failure: Exception) {
            descriptor.close()
            throw failure
        }
        return renderer.use {
            it.openPage(page).use { source ->
                val scale = minOf(1.5, 1600.0 / maxOf(source.width, source.height))
                val bitmap = Bitmap.createBitmap(
                    (source.width * scale).roundToInt().coerceAtLeast(1),
                    (source.height * scale).roundToInt().coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
                bitmap.eraseColor(Color.WHITE)
                source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                TicketPage(bitmap, it.pageCount)
            }
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    store.open(ticket).use { BitmapFactory.decodeStream(it, null, options) }
    require(options.outWidth > 0 && options.outHeight > 0)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1600) options.inSampleSize *= 2
    val bitmap = store.open(ticket).use { BitmapFactory.decodeStream(it, null, options) }
    return TicketPage(requireNotNull(bitmap), 1)
}
