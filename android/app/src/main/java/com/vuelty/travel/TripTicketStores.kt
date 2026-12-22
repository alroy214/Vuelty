package com.vuelty.travel

import java.io.File
import java.security.MessageDigest

/** One private offline attachment directory per trip; supplied root must be excluded from Android backup. */
internal class TripTicketStores(noBackupRoot: File) {
    private val walletRoot = File(noBackupRoot, "travel-wallet-v1")

    fun forTrip(tripId: String): OfflineTicketStore = OfflineTicketStore(File(walletRoot, key(tripId)))

    fun notesForTrip(tripId: String): OfflineTripNotesStore = OfflineTripNotesStore(File(walletRoot, key(tripId)))

    fun removeTrip(tripId: String): Boolean = File(walletRoot, key(tripId)).deleteRecursively()

    // A failed disk cleanup can be retried after the next successful authoritative trip list read.
    fun removeOrphans(liveTripIds: Collection<String>) {
        val liveKeys = liveTripIds.mapTo(mutableSetOf(), ::key)
        walletRoot.listFiles()?.forEach {
            if (it.name.matches(Regex("[0-9a-f]{64}")) && it.name !in liveKeys) it.deleteRecursively()
        }
    }

    private fun key(tripId: String): String {
        require(tripId.isNotBlank())
        // Trip IDs from imported data must never be interpreted as path segments.
        return MessageDigest.getInstance("SHA-256").digest(tripId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
