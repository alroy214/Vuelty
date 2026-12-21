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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import java.util.Locale
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Composable
internal fun OfflineTripWalletEntry(tripId: String, locale: Locale) {
    val context = LocalContext.current
    val store = remember(context, tripId) { TripTicketStores(context.noBackupFilesDir).forTrip(tripId) }
    val scope = rememberCoroutineScope()
    var wallet by rememberSaveable(tripId) { mutableStateOf(false) }
    val mutationLock = remember(tripId) { Mutex() }
    var workCount by remember(tripId) { mutableIntStateOf(0) }
    val busy = workCount != 0
    var error by remember(tripId) { mutableStateOf<WalletText?>(null) }
    var tickets by remember(tripId) { mutableStateOf(emptyList<OfflineTicketStore.Ticket>()) }
    var viewingId by rememberSaveable(tripId) { mutableStateOf<String?>(null) }
    var viewingPage by rememberSaveable(tripId) { mutableIntStateOf(0) }
    val viewing = tickets.firstOrNull { it.id.toString() == viewingId }

    fun closeViewer() {
        viewingId = null
        viewingPage = 0
    }
    var removing by remember(tripId) { mutableStateOf<OfflineTicketStore.Ticket?>(null) }

    fun refresh(change: () -> Unit = {}) {
        workCount++
        scope.launch {
            try {
                mutationLock.withLock {
                    error = null
                    tickets = withContext(Dispatchers.IO) { change(); store.list() }
                    if (viewingId != null && tickets.none { it.id.toString() == viewingId }) closeViewer()
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (viewingId != null && viewing == null) closeViewer()
                error = when ((failure as? OfflineTicketStore.Rejected)?.reason) {
                    OfflineTicketStore.Rejection.Unsupported -> WalletText.UNSUPPORTED
                    OfflineTicketStore.Rejection.TooLarge -> WalletText.TOO_LARGE
                    null -> WalletText.ACCESS_ERROR
                }
            } finally {
                workCount--
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) refresh { importChosenTripTicket(context, tripId, uri) }
    }
    LaunchedEffect(wallet) {
        if (wallet) refresh()
    }
    Row {
        TextButton(onClick = { wallet = true }) { Text(context.getString(WalletText.TITLE.resource(locale))) }
        OfflineTripNotesEntry(tripId, locale)
    }
    if (wallet && viewingId == null && removing == null) {
        AlertDialog(
            onDismissRequest = { if (!busy) wallet = false },
            title = { Text(context.getString(WalletText.TITLE.resource(locale))) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(context.getString(WalletText.HINT.resource(locale)))
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(context.getString(it.resource(locale)), color = MaterialTheme.colorScheme.error) }
                    if (!busy && tickets.isEmpty()) Text(context.getString(WalletText.EMPTY.resource(locale)))
                    tickets.forEachIndexed { index, ticket ->
                        val label = context.getString(WalletText.ROW.resource(locale), index + 1, ticket.kind.name)
                        val viewLabel = context.getString(WalletText.VIEW_TICKET.resource(locale), label)
                        val removeLabel = context.getString(WalletText.REMOVE_TICKET.resource(locale), label)
                        ListItem(
                            headlineContent = { Text(label) },
                            trailingContent = {
                                Row {
                                    TextButton(
                                        enabled = !busy,
                                        onClick = { viewingPage = 0; viewingId = ticket.id.toString() },
                                        modifier = Modifier.semantics { contentDescription = viewLabel },
                                    ) { Text(context.getString(WalletText.VIEW.resource(locale))) }
                                    TextButton(
                                        enabled = !busy,
                                        onClick = { removing = ticket },
                                        modifier = Modifier.semantics { contentDescription = removeLabel },
                                    ) { Text(context.getString(WalletText.REMOVE.resource(locale))) }
                                }
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    picker.launch(arrayOf("application/pdf", "image/png", "image/jpeg"))
                }) { Text(context.getString(WalletText.CHOOSE.resource(locale))) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { wallet = false }) { Text(context.getString(WalletText.CLOSE.resource(locale))) } },
        )
    }
    removing?.let { ticket ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(context.getString(WalletText.REMOVE_TITLE.resource(locale))) },
            text = {
                Column {
                    val index = tickets.indexOf(ticket)
                    if (index >= 0) Text(context.getString(WalletText.ROW.resource(locale), index + 1, ticket.kind.name))
                    Text(context.getString(WalletText.REMOVE_DETAIL.resource(locale)))
                }
            },
            confirmButton = {
                TextButton(onClick = { removing = null; refresh { store.remove(ticket) } }) { Text(context.getString(WalletText.REMOVE.resource(locale))) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(context.getString(WalletText.CANCEL.resource(locale))) } },
        )
    }
    viewing?.let { ticket ->
        key(ticket) {
            OfflineTicketViewer(store, ticket, locale, viewingPage, { viewingPage = it }, ::closeViewer)
        }
    }
}

private enum class WalletText(private val english: Int, private val hebrew: Int, private val spanish: Int) {
    TITLE(R.string.offline_ticket_title, R.string.offline_ticket_title_hebrew, R.string.offline_ticket_title_spanish),
    HINT(R.string.offline_ticket_hint, R.string.offline_ticket_hint_hebrew, R.string.offline_ticket_hint_spanish),
    EMPTY(R.string.offline_ticket_empty, R.string.offline_ticket_empty_hebrew, R.string.offline_ticket_empty_spanish),
    VIEW(R.string.offline_ticket_view, R.string.offline_ticket_view_hebrew, R.string.offline_ticket_view_spanish),
    REMOVE(R.string.offline_ticket_remove, R.string.offline_ticket_remove_hebrew, R.string.offline_ticket_remove_spanish),
    VIEW_TICKET(R.string.offline_ticket_view_ticket, R.string.offline_ticket_view_ticket_hebrew, R.string.offline_ticket_view_ticket_spanish),
    REMOVE_TICKET(R.string.offline_ticket_remove_ticket, R.string.offline_ticket_remove_ticket_hebrew, R.string.offline_ticket_remove_ticket_spanish),
    CHOOSE(R.string.offline_ticket_choose, R.string.offline_ticket_choose_hebrew, R.string.offline_ticket_choose_spanish),
    CLOSE(R.string.offline_ticket_close, R.string.offline_ticket_close_hebrew, R.string.offline_ticket_close_spanish),
    REMOVE_TITLE(R.string.offline_ticket_remove_title, R.string.offline_ticket_remove_title_hebrew, R.string.offline_ticket_remove_title_spanish),
    REMOVE_DETAIL(R.string.offline_ticket_remove_detail, R.string.offline_ticket_remove_detail_hebrew, R.string.offline_ticket_remove_detail_spanish),
    CANCEL(R.string.offline_ticket_cancel, R.string.offline_ticket_cancel_hebrew, R.string.offline_ticket_cancel_spanish),
    VIEWER(R.string.offline_ticket_viewer, R.string.offline_ticket_viewer_hebrew, R.string.offline_ticket_viewer_spanish),
    PREVIOUS(R.string.offline_ticket_previous, R.string.offline_ticket_previous_hebrew, R.string.offline_ticket_previous_spanish),
    NEXT(R.string.offline_ticket_next, R.string.offline_ticket_next_hebrew, R.string.offline_ticket_next_spanish),
    CANNOT_OPEN(R.string.offline_ticket_cannot_open, R.string.offline_ticket_cannot_open_hebrew, R.string.offline_ticket_cannot_open_spanish),
    UNSUPPORTED(R.string.offline_ticket_unsupported, R.string.offline_ticket_unsupported_hebrew, R.string.offline_ticket_unsupported_spanish),
    TOO_LARGE(R.string.offline_ticket_too_large, R.string.offline_ticket_too_large_hebrew, R.string.offline_ticket_too_large_spanish),
    ACCESS_ERROR(R.string.offline_ticket_access_error, R.string.offline_ticket_access_error_hebrew, R.string.offline_ticket_access_error_spanish),
    ROW(R.string.offline_ticket_row, R.string.offline_ticket_row_hebrew, R.string.offline_ticket_row_spanish),
    PAGE_DESC(R.string.offline_ticket_page_desc, R.string.offline_ticket_page_desc_hebrew, R.string.offline_ticket_page_desc_spanish),
    PAGE(R.string.offline_ticket_page, R.string.offline_ticket_page_hebrew, R.string.offline_ticket_page_spanish),
    ;

    fun resource(locale: Locale): Int = when (locale.language) {
        "he", "iw" -> hebrew
        "es" -> spanish
        else -> english
    }
}

private data class TicketPage(val bitmap: Bitmap, val pages: Int)

@Composable
private fun OfflineTicketViewer(store: OfflineTicketStore, ticket: OfflineTicketStore.Ticket, locale: Locale, page: Int, onPage: (Int) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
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
        title = { Text(context.getString(WalletText.VIEWER.resource(locale))) },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                when {
                    image != null -> {
                        Image(image.bitmap.asImageBitmap(), context.getString(WalletText.PAGE_DESC.resource(locale), page + 1), Modifier.fillMaxWidth())
                        if (image.pages > 1) {
                            Text(context.getString(WalletText.PAGE.resource(locale), page + 1, image.pages), style = MaterialTheme.typography.bodyMedium)
                            Row {
                                TextButton(enabled = page > 0, onClick = { onPage(page - 1) }) { Text(context.getString(WalletText.PREVIOUS.resource(locale))) }
                                TextButton(enabled = page + 1 < image.pages, onClick = { onPage(page + 1) }) { Text(context.getString(WalletText.NEXT.resource(locale))) }
                            }
                        }
                    }
                    result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> Text(
                        context.getString(WalletText.CANNOT_OPEN.resource(locale)),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(context.getString(WalletText.CLOSE.resource(locale))) } },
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
