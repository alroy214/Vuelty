package com.vuelty.travel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray

/** Only a previously verified non-secret binding can define the remembered account route. */
internal class GoogleRememberedRoute private constructor(internal val aad: ByteArray) {
    internal val key: String = MessageDigest.getInstance("SHA-256").digest(aad)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    /** Identity check only; it never establishes that a Calendar was actually verified. */
    internal fun matchesCalendarIdentity(accountKey:String,calendarId:String):Boolean =
        aad.contentEquals(JSONArray(listOf("vuelty-account-route/1","calendar",accountKey,calendarId))
            .toString().toByteArray(Charsets.UTF_8))
    companion object {
        fun drive(binding: GoogleTripReadContract.Binding) = GoogleRememberedRoute(
            JSONArray(listOf("vuelty-account-route/1", "drive", binding.accountKey, binding.fileId,
                binding.mime.name, binding.tripUid, binding.selectionNonce)).toString().toByteArray(Charsets.UTF_8))
        /** Separate per-trip opt-in; account-global Calendar routing is never global read approval. */
        internal fun foreground(parent:GoogleRememberedRoute,lease:GoogleRememberedAccount.Lease,
            provider:GoogleForegroundProvider,tripUid:String,tripGeneration:String):GoogleRememberedRoute {
            require(Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(tripUid)&&
                validTripGoogleForegroundGeneration(tripGeneration))
            return GoogleRememberedRoute(JSONArray(listOf("vuelty-foreground-read/1",parent.key,lease.generation,
                provider.name,tripUid,tripGeneration)).toString().toByteArray(Charsets.UTF_8))
        }
        /** Separate purpose and generation for an explicitly enabled Calendar ordinary PLAN
         * update. Disabling/re-enrolling the parent or read child cannot revive this route. */
        internal fun calendarPlanUpdate(parent:GoogleRememberedRoute,parentLease:GoogleRememberedAccount.Lease,
            readChild:GoogleRememberedRoute,readLease:GoogleRememberedAccount.Lease,
            tripUid:String,tripGeneration:String):GoogleRememberedRoute {
            require(Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(tripUid)&&
                validTripGoogleForegroundGeneration(tripGeneration))
            return GoogleRememberedRoute(JSONArray(listOf("vuelty-foreground-calendar-plan-update/1",
                parent.key,parentLease.generation,readChild.key,readLease.generation,tripUid,tripGeneration))
                .toString().toByteArray(Charsets.UTF_8))
        }
        fun calendar(binding: GoogleCalendarBinding): GoogleRememberedRoute {
            check(binding.verifiedAtEpochMillis != null && binding.etag?.let(::validVueltyCalendarEtag) == true)
            return GoogleRememberedRoute(JSONArray(listOf("vuelty-account-route/1", "calendar", binding.accountKey,
                checkNotNull(binding.calendarId))).toString().toByteArray(Charsets.UTF_8))
        }
    }
}

/** The routing name is not an OAuth token. Never log or back it up. Epoch invalidates pending UI callbacks. */
internal class GoogleRememberedAccount private constructor(
    private val directory: File,
    private val encryptionKey: (GoogleRememberedRoute,Boolean) -> SecretKey?,
    private val revokeKey: (GoogleRememberedRoute) -> Boolean,
    private val invalidateFile: (AtomicFile) -> Boolean,
) {
    internal class Lease internal constructor(internal val account: String, internal val generation: String, internal val epoch: Long) {
        override fun toString() = "Remembered Google account"
    }
    internal data class Enrollment internal constructor(internal val key: String, internal val epoch: Long)
    private fun file(route: GoogleRememberedRoute) = AtomicFile(File(directory, "google-route-${route.key}.bin"))
    private fun validName(name: String) = name.length in 1..320 && name.none { it.isWhitespace() || it.isISOControl() }

    private fun read(route: GoogleRememberedRoute): Lease? {
        val bytes = try { file(route).openRead().use { input ->
            val buffer = ByteArray(2049)
            var offset = 0
            while (offset < buffer.size) {
                val count = input.read(buffer, offset, buffer.size-offset)
                if (count < 0) break
                check(count > 0); offset += count
            }
            check(offset in 30..2048); buffer.copyOf(offset)
        } } catch (_: FileNotFoundException) { return null }
        check(bytes[0] == 1.toByte())
        val key = checkNotNull(encryptionKey(route,false))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
        cipher.updateAAD(route.aad)
        val clear = cipher.doFinal(bytes.copyOfRange(13, bytes.size))
        try {
            val value = clear.toString(Charsets.UTF_8).split('\n', limit=2)
            check(value.size == 2 && UUID.fromString(value[0]).toString() == value[0] && validName(value[1]))
            return Lease(value[1], value[0], epochs[route.key] ?: 0L)
        } finally { clear.fill(0) }
    }

    fun load(route: GoogleRememberedRoute): Lease? = synchronized(lock) {
        if(route.key in blockedRoutes)null else runCatching { read(route) }.getOrNull()
    }
    fun current(route: GoogleRememberedRoute, lease: Lease): Boolean = synchronized(lock) {
        load(route)?.let { it.account == lease.account && it.generation == lease.generation && it.epoch==lease.epoch } == true
    }
    /** Process-local revocation witness only. Full encrypted route validation must precede use;
     * epoch cannot prove permission or survive a process restart as authority. No I/O or lock. */
    internal fun unchangedEpoch(route:GoogleRememberedRoute,lease:Lease):Boolean =
        route.key !in changingRoutes && (epochs[route.key]?:0L)==lease.epoch &&
            route.key !in changingRoutes && (epochs[route.key]?:0L)==lease.epoch
    /** Local-only transaction: the user may forget before or after it, never during its authorized commit.
     * Do not call any provider or other remembered route within this callback. */
    fun <T> whileCurrent(route:GoogleRememberedRoute,lease:Lease,action:()->T):T?=synchronized(lock) {
        if(!current(route,lease))null else action()
    }
    fun forgetPending(route:GoogleRememberedRoute):Boolean=synchronized(lock){route.key in blockedRoutes}
    fun beginExplicitEnrollment(route: GoogleRememberedRoute): Enrollment = synchronized(lock) {
        Enrollment(route.key, epochs[route.key] ?: 0L)
    }

    /** Caller must have just verified the same account and exact binding and explicit Keep connected. */
    fun remember(route: GoogleRememberedRoute, enrollment: Enrollment, name: String, stillApproved: () -> Boolean): Boolean =
        synchronized(lock) {
            if (route.key in blockedRoutes || enrollment.key != route.key || enrollment.epoch != (epochs[route.key] ?: 0L) ||
                !validName(name) || !stillApproved()) return@synchronized false
            changingRoutes.add(route.key)
            // Invalidate the prior witness before any encryption/file transition. Even a
            // durable write followed by failed verification must never restore the old epoch.
            epochs[route.key] = enrollment.epoch + 1
            try { runCatching {
                val key = checkNotNull(encryptionKey(route,true))
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                check(cipher.iv.size == 12); cipher.updateAAD(route.aad)
                val generation = UUID.randomUUID().toString()
                val clear = "$generation\n$name".toByteArray(Charsets.UTF_8)
                val encrypted = try { cipher.doFinal(clear) } finally { clear.fill(0) }
                val bytes = byteArrayOf(1) + cipher.iv + encrypted
                check(bytes.size <= 2048)
                check(stillApproved())
                val target = file(route); val output = target.startWrite()
                try { output.write(bytes); target.finishWrite(output) }
                catch (failure: Exception) { target.failWrite(output); throw failure }
                check(read(route)?.generation == generation)
                true
            }.getOrDefault(false) } finally { changingRoutes.remove(route.key) }
        }

    /** No calendar/event/remote-file receipt is erased; this only disables remembered authorization. */
    fun forget(route: GoogleRememberedRoute): Boolean = synchronized(lock) {
        epochs[route.key] = (epochs[route.key] ?: 0L)+1
        blockedRoutes.add(route.key)
        // Independently retire the per-route key and poison the old AtomicFile. Either durable proof
        // suffices; if both fail, no retained use/enrollment in this process, and UI must retry.
        val keyGone=runCatching { revokeKey(route) }.getOrDefault(false)
        val fileGone=runCatching { invalidateFile(file(route)) }.getOrDefault(false)
        if(keyGone||fileGone){blockedRoutes.remove(route.key);true}else false
    }

    companion object {
        private val lock=Any()
        private val epochs=ConcurrentHashMap<String,Long>()
        private val changingRoutes=ConcurrentHashMap.newKeySet<String>()
        private val blockedRoutes=mutableSetOf<String>()
        private const val PREFIX="vuelty-remembered-google-account-v1-"
        private fun alias(route:GoogleRememberedRoute)=PREFIX+route.key
        private fun key(route:GoogleRememberedRoute,create: Boolean): SecretKey? {
            val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing=store.getKey(alias(route),null)
            if(existing!=null)return existing as SecretKey
            if(!create)return null
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias(route),KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).setRandomizedEncryptionRequired(true).build())
                generateKey()
            }
        }
        private fun revoke(route:GoogleRememberedRoute):Boolean {
            val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            store.deleteEntry(alias(route))
            return !store.containsAlias(alias(route))
        }
        /** Atomic durable invalid sentinel, not a best-effort delete that can resurrect a backup. */
        private fun invalidate(target:AtomicFile):Boolean {
            val output=target.startWrite()
            try{output.write(0);target.finishWrite(output)}
            catch(failure:Exception){target.failWrite(output);throw failure}
            return target.openRead().use { it.read()==0&&it.read()==-1 }
        }
        fun forApp(context: Context): GoogleRememberedAccount =
            GoogleRememberedAccount(context.applicationContext.noBackupFilesDir,::key,::revoke,::invalidate)
        internal fun fixture(directory:File,key:(Boolean)->SecretKey?)=
            fixtureRevocation(directory,key,{false},::invalidate)
        internal fun fixtureRevocation(directory:File,key:(Boolean)->SecretKey?,revoke:(GoogleRememberedRoute)->Boolean,
            invalidateFile:(AtomicFile)->Boolean)=GoogleRememberedAccount(directory,{_,create->key(create)},revoke,invalidateFile)
    }
}
