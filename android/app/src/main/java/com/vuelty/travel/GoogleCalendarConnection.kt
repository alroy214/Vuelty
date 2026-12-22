package com.vuelty.travel

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

internal data class GoogleCalendarBinding(val accountKey: String, val calendarId: String?) {
    init {
        require(Regex("[0-9a-f]{64}").matches(accountKey))
        require(calendarId == null || validVueltyCalendarId(calendarId))
    }
}

internal interface GoogleCalendarBindingStore {
    fun load(): GoogleCalendarBinding?
    fun save(binding: GoogleCalendarBinding)
}

/** Device-only. Never store the email, access token, or Google event contents in this file. */
internal class DeviceGoogleCalendarBindingStore(directory: File) : GoogleCalendarBindingStore {
    private val file = AtomicFile(File(directory, "google-calendar-binding-v1.json"))

    override fun load(): GoogleCalendarBinding? {
        val raw = try {
            file.openRead().use { input ->
                val buffer = ByteArray(1025)
                var size = 0
                while (size < buffer.size) {
                    val count = input.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    size += count
                }
                if (size > 1024) throw IOException("Calendar binding too large")
                buffer.decodeToString(0, size)
            }
        } catch (missing: FileNotFoundException) {
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw missing
            return null
        }
        val state = JSONObject(raw)
        check(state.getInt("version") == 1 && state.has("calendarId"))
        return GoogleCalendarBinding(state.getString("accountKey"),
            if (state.isNull("calendarId")) null else state.getString("calendarId"))
    }

    override fun save(binding: GoogleCalendarBinding) {
        val bytes = JSONObject().put("version", 1).put("accountKey", binding.accountKey)
            .put("calendarId", binding.calendarId ?: JSONObject.NULL).toString().toByteArray()
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }
}

internal enum class GoogleCalendarConnectionChoice { CREATE, RECONNECT, DIFFERENT_ACCOUNT, CREATION_UNCERTAIN }

internal class GoogleCalendarConnectionCoordinator(private val store: GoogleCalendarBindingStore) {
    /** Account name comes only from Android's Google account picker; preserve its exact identity. */
    fun choice(account: String): GoogleCalendarConnectionChoice = synchronized(lock) {
        decide(accountKey(account), store.load())
    }

    fun connectAfterApproval(
        account: String, approvedChoice: GoogleCalendarConnectionChoice, session: VueltyGoogleCalendarSession,
    ): Unit = synchronized(lock) {
        val key = accountKey(account)
        val previous = store.load()
        val actual = decide(key, previous)
        check(actual == approvedChoice) { "Connection approval changed" }
        when (actual) {
            GoogleCalendarConnectionChoice.CREATE -> {
                // There is no provably idempotent calendars.insert. If process/network dies after
                // sending, keep the marker; don't offer creation retry against an unknown result.
                val pending = GoogleCalendarBinding(key, null)
                store.save(pending)
                check(store.load() == pending)
                val id = session.createCalendarAfterApproval(true)
                try {
                    store.save(GoogleCalendarBinding(key, id))
                    check(store.load() == GoogleCalendarBinding(key, id))
                } catch (failure: Exception) {
                    session.disconnect()
                    throw failure
                }
            }
            GoogleCalendarConnectionChoice.RECONNECT ->
                session.reconnectAfterApproval(checkNotNull(previous?.calendarId), true)
            else -> error("Calendar connection was refused")
        }
    }

    internal fun boundDestination(account: String, session: VueltyGoogleCalendarSession): GoogleCalendarBoundDestination? =
        synchronized(lock) {
            val binding = store.load() ?: return@synchronized null
            val key = accountKey(account)
            val id = binding.calendarId ?: return@synchronized null
            if (binding.accountKey != key || session.verifiedCalendarId() != id) return@synchronized null
            GoogleCalendarBoundDestination(key, id, session)
        }

    private fun decide(key: String, previous: GoogleCalendarBinding?) = when {
        previous == null -> GoogleCalendarConnectionChoice.CREATE
        previous.accountKey != key -> GoogleCalendarConnectionChoice.DIFFERENT_ACCOUNT
        previous.calendarId == null -> GoogleCalendarConnectionChoice.CREATION_UNCERTAIN
        else -> GoogleCalendarConnectionChoice.RECONNECT
    }

    companion object {
        private val lock = Any()
        internal fun accountKey(account: String): String {
            require(account.length in 1..320 && account.none { it.isWhitespace() || it.isISOControl() })
            return MessageDigest.getInstance("SHA-256").digest(("vuelty-google-account-v1:" + account).toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
