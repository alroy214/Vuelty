package com.vuelty.travel

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal const val GOOGLE_REVIEW_CACHE_MAX_ROWS = 1200
private const val GOOGLE_REVIEW_CACHE_MAX_BYTES = 524_288
private val googleReviewLock = Any()

internal data class GoogleCalendarReviewCheckpoint(
    val binding: String, val cursor: String, val entries: List<GoogleCalendarChange>,
) {
    init {
        require(Regex("[0-9a-f]{64}").matches(binding))
        require(cursor.length in 1..8192 && cursor.none(Char::isISOControl))
        require(entries.size <= GOOGLE_REVIEW_CACHE_MAX_ROWS && entries.map { it.id }.toSet().size == entries.size)
    }

    fun snapshot(sourceId: String) = GoogleCalendarReviewSnapshot.empty().merge(
        GoogleCalendarChanges(entries, true, cursor, sourceId))
}

internal interface GoogleCalendarReviewCheckpointStore {
    fun load(binding: String): GoogleCalendarReviewCheckpoint?
    fun save(checkpoint: GoogleCalendarReviewCheckpoint)
    fun clear(binding: String)
}

/** Exactly one app-private snapshot; no OAuth token, account email, raw calendar ID, or backup. */
internal class DeviceGoogleCalendarReviewCheckpointStore(directory: File) : GoogleCalendarReviewCheckpointStore {
    private val file = AtomicFile(File(directory, "google-calendar-review-v1.json"))

    override fun load(binding: String): GoogleCalendarReviewCheckpoint? =
        read()?.takeIf { it.binding == binding }

    override fun save(checkpoint: GoogleCalendarReviewCheckpoint) {
        val entries = JSONArray()
        checkpoint.entries.forEach { item ->
            entries.put(JSONObject().put("id", item.id).put("cancelled", item.cancelled)
                .put("title", item.title ?: JSONObject.NULL).put("start", item.start ?: JSONObject.NULL)
                .put("end", item.end ?: JSONObject.NULL).put("recurring", item.recurring)
                .put("vueltyMarker", item.vueltyMarker ?: JSONObject.NULL))
        }
        val bytes = JSONObject().put("version", 2).put("binding", checkpoint.binding)
            .put("cursor", checkpoint.cursor).put("items", entries).toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > GOOGLE_REVIEW_CACHE_MAX_BYTES) throw IOException("Calendar review cache too large")
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (failure: Exception) {
            file.failWrite(out)
            throw failure
        }
        if (read() != checkpoint) throw IOException("Calendar review checkpoint was not saved")
    }

    override fun clear(binding: String) {
        val saved = read()
        if (saved != null && saved.binding != binding) return
        file.delete()
        if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists() ||
            File(file.baseFile.path + ".new").exists()) throw IOException("Could not remove the calendar review cache")
    }

    private fun read(): GoogleCalendarReviewCheckpoint? {
        val content = try {
            file.openRead().use { input ->
                val bytes = ByteArray(GOOGLE_REVIEW_CACHE_MAX_BYTES + 1)
                var total = 0
                while (total < bytes.size) {
                    val count = input.read(bytes, total, bytes.size - total)
                    if (count < 0) break
                    total += count
                }
                if (total > GOOGLE_REVIEW_CACHE_MAX_BYTES) return null
                bytes.decodeToString(0, total)
            }
        } catch (_: FileNotFoundException) {
            return null
        }
        return runCatching {
            val state = JSONObject(content)
            // A different events.list projection needs a new initial full list before using a cursor.
            check(state.getInt("version") == 2)
            val items = state.getJSONArray("items")
            check(items.length() <= GOOGLE_REVIEW_CACHE_MAX_ROWS)
            val rows = List(items.length()) { index ->
                val row = items.getJSONObject(index)
                val id = row.getString("id")
                require(id.length in 1..1024)
                GoogleCalendarChange(id, row.getBoolean("cancelled"), null, row.text("title"),
                    row.text("start"), row.text("end"), row.getBoolean("recurring"),
                    row.text("vueltyMarker")?.takeIf { it == id && isVueltyGoogleLinkMarker(it) })
            }
            GoogleCalendarReviewCheckpoint(state.getString("binding"), state.getString("cursor"), rows)
        }.getOrNull()
    }
}

internal class GoogleCalendarReviewAccessLost : IOException("Google Calendar access needs reconnection")

/**
 * An explicit refresh is the only cache read path. Fresh Google authorization and the local
 * account/calendar binding are checked before opening the file. Never advances one without the other.
 */
internal fun refreshGoogleCalendarReview(
    approved: Boolean, account: String, session: VueltyGoogleCalendarSession,
    binding: GoogleCalendarConnectionCoordinator, store: GoogleCalendarReviewCheckpointStore,
    stage: (GoogleCalendarReviewSnapshot) -> Unit = {},
): GoogleCalendarReviewSnapshot = synchronized(googleReviewLock) {
    check(approved) { "Review needs approval" }
    val destination = binding.boundDestination(account, session) ?: throw GoogleCalendarReviewAccessLost()
    val key = googleCalendarReviewKey(destination)
    val saved = store.load(key)?.takeIf { it.binding == key }
    val previous = saved?.snapshot(destination.calendarId) ?: GoogleCalendarReviewSnapshot.empty()
    session.resumeReviewFrom(saved?.cursor)
    var current: GoogleCalendarReviewSnapshot? = null
    try {
        session.readChangesAfterApproval(true) { remote ->
            if (remote.sourceCalendarId != destination.calendarId) throw GoogleCalendarReviewAccessLost()
            val rows = previous.merge(remote).entries.values.map { item ->
                item.copy(etag = null, title = item.title?.trim()?.takeIf { it.length <= 160 },
                    start = item.start?.takeIf { it.length <= 40 }, end = item.end?.takeIf { it.length <= 40 },
                    vueltyMarker = item.vueltyMarker?.takeIf { it == item.id && isVueltyGoogleLinkMarker(it) })
            }
            val checkpoint = GoogleCalendarReviewCheckpoint(key, remote.cursor, rows)
            val merged = checkpoint.snapshot(destination.calendarId)
            stage(merged)
            store.save(checkpoint)
            current = merged
        }
    } catch (failure: GoogleCalendarFailure) {
        if (failure.status !in setOf(401, 403, 404, 410)) throw failure
        runCatching { store.clear(key) }
        session.disconnect()
        throw GoogleCalendarReviewAccessLost()
    }
    checkNotNull(current)
}

internal fun disconnectGoogleCalendarReview(
    account: String, session: VueltyGoogleCalendarSession, binding: GoogleCalendarConnectionCoordinator,
    store: GoogleCalendarReviewCheckpointStore,
): Unit = synchronized(googleReviewLock) {
    try {
        binding.boundDestination(account, session)?.let { store.clear(googleCalendarReviewKey(it)) }
    } finally {
        session.disconnect()
    }
}

internal fun googleCalendarReviewKey(destination: GoogleCalendarBoundDestination): String =
    MessageDigest.getInstance("SHA-256")
        .digest(("vuelty-review-v1:" + destination.accountKey + ":" + destination.calendarId).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

private fun JSONObject.text(field: String) = if (isNull(field)) null else getString(field)
