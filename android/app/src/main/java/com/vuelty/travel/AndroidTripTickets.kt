package com.vuelty.travel

import android.content.Context
import android.net.Uri
import java.io.FileNotFoundException

/** Call from a background dispatcher, only with a URI returned by the user's document picker. */
internal fun importChosenTripTicket(context: Context, tripId: String, uri: Uri): OfflineTicketStore.Ticket {
    require(uri.scheme == "content")
    val store = TripTicketStores(context.noBackupFilesDir).forTrip(tripId)
    val stream = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Ticket unavailable")
    // Copy now; no persistable URI permission or provider reference is retained.
    return store.importSelected(stream)
}
