package com.vuelty.travel

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

internal data class GoogleCalendarBinding(
    val accountKey: String, val calendarId: String?,
    val etag: String? = null, val verifiedAtEpochMillis: Long? = null,
) {
    init {
        require(Regex("[0-9a-f]{64}").matches(accountKey))
        require(calendarId == null || validVueltyCalendarId(calendarId))
        require((etag == null) == (verifiedAtEpochMillis == null))
        if (etag != null) {
            require(calendarId != null && validVueltyCalendarEtag(etag))
            require(verifiedAtEpochMillis != null && verifiedAtEpochMillis > 0)
        }
    }
}

/** Additive v1 fields preserve older installed bindings and the uncertain-create marker. */
internal fun encodeGoogleCalendarBinding(binding: GoogleCalendarBinding): String = JSONObject()
    .put("version", 1).put("accountKey", binding.accountKey)
    .put("calendarId", binding.calendarId ?: JSONObject.NULL)
    .put("etag", binding.etag ?: JSONObject.NULL)
    .put("verifiedAtEpochMillis", binding.verifiedAtEpochMillis ?: JSONObject.NULL).toString()

internal fun decodeGoogleCalendarBinding(raw: String): GoogleCalendarBinding {
    val state = JSONObject(raw)
    check(state.getInt("version") == 1 && state.has("calendarId"))
    check(state.has("etag") == state.has("verifiedAtEpochMillis"))
    val etag = when (val value = state.opt("etag")) {
        null, JSONObject.NULL -> null
        is String -> value
        else -> error("Invalid calendar receipt ETag")
    }
    val verifiedAt = when (val value = state.opt("verifiedAtEpochMillis")) {
        null, JSONObject.NULL -> null
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid calendar receipt time")
    }
    return GoogleCalendarBinding(state.getString("accountKey"),
        if (state.isNull("calendarId")) null else state.getString("calendarId"), etag, verifiedAt)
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
                val buffer = ByteArray(2049)
                var size = 0
                while (size < buffer.size) {
                    val count = input.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    size += count
                }
                if (size > 2048) throw IOException("Calendar binding too large")
                buffer.decodeToString(0, size)
            }
        } catch (missing: FileNotFoundException) {
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw missing
            return null
        }
        return decodeGoogleCalendarBinding(raw)
    }

    override fun save(binding: GoogleCalendarBinding) {
        val bytes = encodeGoogleCalendarBinding(binding).toByteArray(Charsets.UTF_8)
        check(bytes.size <= 2048)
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
                check(session.permitsExplicitMutation()) { "Foreground Calendar session is read-only" }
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

    /** Release-only connection receipt. Persist the pending marker before POST and the returned
     * ID before GET, so even a failed verification never causes a second remote creation. */
    internal fun connectAfterApprovalWithReceipt(
        account: String, approvedChoice: GoogleCalendarConnectionChoice, session: VueltyGoogleCalendarSession,
        now: () -> Long = System::currentTimeMillis,
    ): GoogleCalendarBinding = synchronized(lock) {
        val key = accountKey(account)
        val previous = store.load()
        val actual = decide(key, previous)
        check(actual == approvedChoice) { "Connection approval changed" }
        check(session.verifiedCalendarId() == null) { "Freshly consented session required" }
        try {
            val id = when (actual) {
                GoogleCalendarConnectionChoice.CREATE -> {
                    check(session.permitsExplicitMutation()) { "Foreground Calendar session is read-only" }
                    val pending = GoogleCalendarBinding(key, null)
                    store.save(pending)
                    check(store.load() == pending)
                    val created = session.createCalendarWithCategoryLabelsAfterApproval(true)
                    val known = GoogleCalendarBinding(key, created)
                    store.save(known)
                    check(store.load() == known)
                    created
                }
                GoogleCalendarConnectionChoice.RECONNECT -> checkNotNull(previous?.calendarId)
                else -> error("Calendar connection was refused")
            }
            val etag = session.verifyCalendarReceiptAfterApproval(id, true)
            val receipt = GoogleCalendarBinding(key, id, etag, now())
            store.save(receipt)
            check(store.load() == receipt) { "Calendar receipt did not persist" }
            session.recordEventAuthorityReceipt(receipt)
            receipt
        } catch (failure: Exception) {
            session.disconnect()
            throw failure
        }
    }

    /** Local only; no account chooser, no provider access. An uncertain calendar never qualifies. */
    internal fun verifiedBinding():GoogleCalendarBinding? = synchronized(lock) {
        store.load()?.takeIf { it.calendarId!=null && it.verifiedAtEpochMillis!=null &&
            it.etag?.let(::validVueltyCalendarEtag)==true }
    }

    internal fun <T> withVerifiedBinding(expected:GoogleCalendarBinding,action:()->T):T?=synchronized(lock){
        if(verifiedBinding()!=expected)null else action()
    }

    /** Reconnect only. No code path to calendars.insert, even when GET is absent or revoked. */
    internal fun reconnectRetained(account:String,expected:GoogleCalendarBinding,session:VueltyGoogleCalendarSession,
        stillApproved:()->Boolean,now:()->Long=System::currentTimeMillis):GoogleCalendarBinding = synchronized(lock) {
        check(stillApproved()&&verifiedBinding()==expected&&expected.accountKey==accountKey(account))
        val id=checkNotNull(expected.calendarId)
        check(session.verifiedCalendarId()==null)
        try {
            val etag=session.verifyCalendarReceiptAfterApproval(id,true)
            check(stillApproved()&&verifiedBinding()==expected)
            val receipt=GoogleCalendarBinding(expected.accountKey,id,etag,now())
            store.save(receipt)
            check(store.load()==receipt&&stillApproved())
            session.recordEventAuthorityReceipt(receipt)
            receipt
        }catch(failure:Exception){session.disconnect();throw failure}
    }

    internal fun boundDestination(account: String, session: VueltyGoogleCalendarSession): GoogleCalendarBoundDestination? =
        synchronized(lock) {
            val binding = store.load() ?: return@synchronized null
            val key = accountKey(account)
            val id = binding.calendarId ?: return@synchronized null
            if (binding.accountKey != key || session.verifiedCalendarId() != id) return@synchronized null
            GoogleCalendarBoundDestination(key, id, session)
        }

    /** Same lock ordering as connect; the session monitor prevents concurrent disconnect. */
    internal fun <T> withEventAuthority(account:String, session:VueltyGoogleCalendarSession,
        binding:TripCalendarSyncBinding, action:(GoogleCalendarBinding,TripCalendarAccess)->T):T? = synchronized(lock) {
        val receipt=store.load() ?:return@synchronized null
        if(receipt.accountKey!=accountKey(account) || receipt.accountKey!=binding.accountKey ||
            receipt.calendarId!=binding.calendarId || receipt.verifiedAtEpochMillis==null ||
            receipt.etag?.let(::validVueltyCalendarEtag)!=true)return@synchronized null
        session.withEventAuthorityReceipt(receipt) {
            action(receipt,TripCalendarAccess(binding,binding,setOf(VUELTY_GOOGLE_CALENDAR_SCOPE)))
        }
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
