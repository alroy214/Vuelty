package com.vuelty.travel

import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.StandardCopyOption
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Explicit optional companion download only. No install, activation, model transport or release discovery. */
internal object EngineCompanionDownload {
    enum class Result { STAGED, ALREADY_STAGED, UNAVAILABLE, INVALID_EXISTING, CANCELLED, FAILED }
    // Fixed diagnostic vocabulary only; no exception message, URI, file path or response body.
    internal enum class Phase { BASE_GATE, STAGE_PATH, STAGE_STORAGE, ASSET_URI, CONNECT_RESPONSE, HTTP_RESPONSE,
        REDIRECT, RESPONSE_HEADERS, BODY_OPEN, TEMP_PATH, TEMP_CREATE, BODY_READ, BODY_WRITE,
        BODY_LENGTH_DIGEST, FSYNC, READ_ONLY, SLOT_ACQUIRE, ARCHIVE_QUALIFICATION, PUBLISH_MOVE, CLEANUP }
    internal enum class FailureKind { REJECTED, CANCELLED, DEADLINE, DNS, CONNECTION, SOCKET_TIMEOUT,
        TLS, HTTP_PROTOCOL, FILESYSTEM, SECURITY, IO, OTHER }
    internal enum class TransferEvidence { NO_BYTES, FIRST_BYTES, ALL_BYTES, DIGEST_VERIFIED, ARCHIVE_VERIFIED, FINAL_PUBLISHED }
    private class Cancelled : IOException()
    private class DeadlineExceeded : IOException()

    internal fun failureKind(error: Exception): FailureKind = when (error) {
        is Cancelled -> FailureKind.CANCELLED
        is DeadlineExceeded -> FailureKind.DEADLINE
        is java.net.UnknownHostException -> FailureKind.DNS
        is java.net.ConnectException -> FailureKind.CONNECTION
        is java.net.SocketTimeoutException -> FailureKind.SOCKET_TIMEOUT
        is javax.net.ssl.SSLException -> FailureKind.TLS
        is java.net.ProtocolException -> FailureKind.HTTP_PROTOCOL
        is java.nio.file.FileSystemException -> FailureKind.FILESYSTEM
        is SecurityException -> FailureKind.SECURITY
        is IOException -> FailureKind.IO
        else -> FailureKind.OTHER
    }

    private fun recordFailure(phase: Phase, kind: FailureKind, evidence: TransferEvidence = TransferEvidence.NO_BYTES) {
        Log.w("VueltyEngineDownload", "phase=${phase.name} category=${kind.name} evidence=${evidence.name}")
    }

    @Synchronized
    fun stage(context: Context?, explicitDownloadClick: Boolean, cancellation: CancellationSignal,
              onBytes: (Long) -> Unit = {}): Result {
        val record = EngineCompanionDistribution.officialRecord()
        val pin = EngineCompanionTrust.officialRelease()
        // Reject before filesystem, cancellation callback or network when no official offer or click.
        if (!explicitDownloadClick || context == null || !EngineCompanionDistribution.samePin(record, pin)
            || Build.VERSION.SDK_INT < 30 || Looper.myLooper() == Looper.getMainLooper()) return Result.UNAVAILABLE
        if (record == null || !EngineCompanionDistribution.baseCanStage(context, true)) {
            recordFailure(Phase.BASE_GATE, FailureKind.REJECTED)
            return Result.UNAVAILABLE
        }
        if (cancellation.isCanceled) return Result.CANCELLED
        var phase = Phase.STAGE_PATH
        var evidence = TransferEvidence.NO_BYTES
        val mark: (Phase) -> Unit = { next ->
            phase = next
            when (next) {
                Phase.FSYNC -> evidence = TransferEvidence.DIGEST_VERIFIED
                Phase.PUBLISH_MOVE -> evidence = TransferEvidence.ARCHIVE_VERIFIED
                Phase.CLEANUP -> evidence = TransferEvidence.FINAL_PUBLISHED
                else -> Unit
            }
        }
        val trackBytes: (Long) -> Unit = { transferred ->
            evidence = if (transferred == record.bytes) TransferEvidence.ALL_BYTES else TransferEvidence.FIRST_BYTES
            onBytes(transferred)
        }
        val started = SystemClock.elapsedRealtime()
        val checkpoint = {
            if (cancellation.isCanceled) throw Cancelled()
            if (SystemClock.elapsedRealtime() - started >= 600_000L) throw DeadlineExceeded()
        }
        return try {
            checkpoint()
            val target = EngineCompanionDistribution.expectedStagedPath(context.cacheDir, record)
            if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return if (EngineCompanionDistribution.verifyStaged(context, true)) Result.ALREADY_STAGED else Result.INVALID_EXISTING
            }
            mark(Phase.STAGE_STORAGE)
            if (!EngineCompanionDistribution.isNewSlotTarget(target)) throw IOException("Unexpected engine stage")
            val slot = target.parentFile ?: throw IOException("Missing private stage slot")
            val directory = slot.parentFile ?: throw IOException("Missing private stage")
            if (Files.exists(slot.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("Occupied engine stage slot")
            if (!Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(directory.toPath())
            if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) || directory != directory.canonicalFile
                || target != EngineCompanionDistribution.expectedStagedPath(context.cacheDir, record)
                || directory.usableSpace < record.bytes) {
                recordFailure(phase, FailureKind.REJECTED, evidence)
                return Result.FAILED
            }
            readAsset(record, checkpoint, mark) { body ->
                stageVerified(body, target, record, checkpoint, trackBytes, { temp ->
                    EngineCompanionDistribution.baseCanStage(context, true)
                        && EngineCompanionDistribution.verifyFreshTemporary(context, true, temp)
                }, mark)
            }
            Result.STAGED
        } catch (error: Cancelled) {
            recordFailure(phase, failureKind(error), evidence); Result.CANCELLED
        } catch (error: Exception) {
            recordFailure(phase, if (cancellation.isCanceled) FailureKind.CANCELLED else failureKind(error), evidence)
            if (cancellation.isCanceled) Result.CANCELLED else Result.FAILED
        }
    }

    /** Reuse the existing exact HTTPS GitHub release CDN families, never a second redirect. */
    internal fun redirect(location: String?): URI? {
        val uri = VueltyPreviewDownloads.assetRedirect(location) ?: return null
        val path = uri.rawPath ?: return null
        if (path.split('/').drop(1).any { it.isEmpty() || it == "." || it == ".." || '%' in it || '\\' in it }) return null
        return uri
    }

    private fun readAsset(record: EngineCompanionDistribution.Record, checkpoint: () -> Unit,
                          mark: (Phase) -> Unit, consume: (InputStream) -> Unit) {
        mark(Phase.ASSET_URI)
        var target = record.assetUri()
        if (!record.acceptsAsset(target.toASCIIString())) throw IOException("Unexpected engine asset")
        repeat(2) { hop ->
            mark(Phase.CONNECT_RESPONSE)
            checkpoint()
            val connection = target.toURL().openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                // Public asset only; no credentials, cookies or custom auth headers are added or forwarded.
                val status = connection.responseCode
                mark(Phase.HTTP_RESPONSE)
                when (status) {
                    200 -> {
                        mark(Phase.RESPONSE_HEADERS)
                        checkpoint()
                        val encoding = connection.getHeaderField("Content-Encoding")
                        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) throw IOException("Engine encoding")
                        val length = connection.getHeaderField("Content-Length")
                        if (length != null && length.toLongOrNull() != record.bytes) throw IOException("Engine length")
                        mark(Phase.BODY_OPEN)
                        connection.inputStream.use(consume)
                        return
                    }
                    301, 302, 303, 307, 308 -> {
                        mark(Phase.REDIRECT)
                        if (hop != 0) throw IOException("Unexpected engine redirect")
                        target = redirect(connection.getHeaderField("Location")) ?: throw IOException("Unexpected engine origin")
                    }
                    else -> throw IOException("Engine unavailable")
                }
            } finally { connection.disconnect() }
        }
        throw IOException("Engine download incomplete")
    }

    /** Pure host-testable writer. Never changes an existing target, including an installer-open inode. */
    internal fun stageVerified(body: InputStream, target: File, record: EngineCompanionDistribution.Record,
                               checkpoint: () -> Unit, onBytes: (Long) -> Unit, qualify: (File) -> Boolean,
                               mark: (Phase) -> Unit = {}) {
        mark(Phase.TEMP_PATH)
        val slot = target.parentFile ?: throw IOException("Missing stage slot")
        val directory = slot.parentFile ?: throw IOException("Missing stage")
        if (target.name != record.assetName || !EngineCompanionDistribution.isNewSlotTarget(target)
            || target != target.canonicalFile || slot != slot.canonicalFile || directory != directory.canonicalFile
            || !Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)
            || Files.exists(slot.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("Unexpected engine stage")
        checkpoint()
        val temporary = File(directory, "engine-stage-" + UUID.randomUUID().toString().replace("-", "") + ".apk")
        var ownsTemporary = false
        var ownsSlot = false
        var ownedSlotKey: Any? = null
        var published = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            mark(Phase.TEMP_CREATE)
            FileChannel.open(temporary.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS).use { channel ->
                ownsTemporary = true
                val chunk = ByteArray(64 * 1024)
                while (total < record.bytes) {
                    mark(Phase.BODY_READ)
                    checkpoint()
                    val count = body.read(chunk, 0, minOf(chunk.size.toLong(), record.bytes-total).toInt())
                    if (count <= 0) throw IOException("Incomplete engine APK")
                    digest.update(chunk,0,count)
                    mark(Phase.BODY_WRITE)
                    val buffer = ByteBuffer.wrap(chunk,0,count)
                    while (buffer.hasRemaining()) { if (channel.write(buffer) <= 0) throw IOException("Engine stage write") }
                    total += count
                    onBytes(total)
                }
                mark(Phase.BODY_LENGTH_DIGEST)
                checkpoint()
                if (body.read() != -1 || !EngineCompanionInstallProvider.digestMatches(digest.digest(), record.pin.apkSha256))
                    throw IOException("Engine APK digest or length mismatch")
                mark(Phase.FSYNC)
                channel.force(true)
            }
            mark(Phase.READ_ONLY)
            if (!temporary.setReadOnly() || !EngineCompanionDistribution.isFreshTemporary(target,temporary))
                throw IOException("Engine archive qualification failed")
            checkpoint()
            mark(Phase.SLOT_ACQUIRE)
            // Acquire an absent slot atomically. Never reuse a pre-existing directory, even if empty.
            Files.createDirectory(slot.toPath())
            ownsSlot = true
            ownedSlotKey = Files.readAttributes(slot.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
            mark(Phase.ARCHIVE_QUALIFICATION)
            if (!qualify(temporary)) throw IOException("Engine archive qualification failed")
            checkpoint()
            // Sole stage writer is synchronized. The slot directory was exclusively created by this
            // operation and no other app UID can enter the private cache. Do not rename over an
            // existing target; Linux ATOMIC_MOVE alone is not a no-replace primitive.
            mark(Phase.PUBLISH_MOVE)
            if (slot != slot.canonicalFile || target != target.canonicalFile
                || !Files.isDirectory(slot.toPath(), LinkOption.NOFOLLOW_LINKS)
                || ownedSlotKey == null || ownedSlotKey != Files.readAttributes(slot.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
                || Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)
                || !EngineCompanionDistribution.isFreshTemporary(target, temporary)) throw IOException("Unexpected engine stage slot")
            Files.newDirectoryStream(slot.toPath()).use { if (it.iterator().hasNext()) throw IOException("Occupied engine stage slot") }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            published = true
            ownsTemporary = false
            mark(Phase.CLEANUP)
        } finally {
            if (ownsTemporary) {
                Files.deleteIfExists(temporary.toPath())
            }
            if (ownsSlot && !published && ownedSlotKey != null && Files.isDirectory(slot.toPath(), LinkOption.NOFOLLOW_LINKS)
                && ownedSlotKey == Files.readAttributes(slot.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()) {
                // Only our unchanged empty slot; preserve any unexpected entry and never recurse.
                try { Files.deleteIfExists(slot.toPath()) } catch (_: DirectoryNotEmptyException) { }
            }
        }
    }
}
