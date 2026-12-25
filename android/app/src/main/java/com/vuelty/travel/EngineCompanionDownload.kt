package com.vuelty.travel

import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Explicit optional companion download only. No install, activation, model transport or release discovery. */
internal object EngineCompanionDownload {
    enum class Result { STAGED, ALREADY_STAGED, UNAVAILABLE, INVALID_EXISTING, CANCELLED, FAILED }
    private class Cancelled : IOException()

    @Synchronized
    fun stage(context: Context?, explicitDownloadClick: Boolean, cancellation: CancellationSignal,
              onBytes: (Long) -> Unit = {}): Result {
        val record = EngineCompanionDistribution.officialRecord()
        val pin = EngineCompanionTrust.officialRelease()
        // Reject before filesystem, cancellation callback or network when no official offer or click.
        if (!explicitDownloadClick || context == null || !EngineCompanionDistribution.samePin(record, pin)
            || Build.VERSION.SDK_INT < 30 || Looper.myLooper() == Looper.getMainLooper()) return Result.UNAVAILABLE
        if (record == null || !EngineCompanionDistribution.baseCanStage(context, true)) return Result.UNAVAILABLE
        if (cancellation.isCanceled) return Result.CANCELLED
        val started = SystemClock.elapsedRealtime()
        val checkpoint = {
            if (cancellation.isCanceled) throw Cancelled()
            if (SystemClock.elapsedRealtime() - started >= 600_000L) throw IOException("Engine timeout")
        }
        return try {
            checkpoint()
            val target = EngineCompanionDistribution.expectedStagedPath(context.cacheDir, record)
            val directory = target.parentFile ?: throw IOException("Missing private stage")
            if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return if (EngineCompanionDistribution.verifyStaged(context, true)) Result.ALREADY_STAGED else Result.INVALID_EXISTING
            }
            if (!Files.exists(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(directory.toPath())
            if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) || directory != directory.canonicalFile
                || target != EngineCompanionDistribution.expectedStagedPath(context.cacheDir, record)
                || directory.usableSpace < record.bytes) return Result.FAILED
            readAsset(record, checkpoint) { body ->
                stageVerified(body, target, record, checkpoint, onBytes) { temp ->
                    EngineCompanionDistribution.baseCanStage(context, true)
                        && EngineCompanionDistribution.verifyFreshTemporary(context, true, temp)
                }
            }
            Result.STAGED
        } catch (_: Cancelled) { Result.CANCELLED }
          catch (_: Exception) { if (cancellation.isCanceled) Result.CANCELLED else Result.FAILED }
    }

    /** Reuse the existing exact HTTPS GitHub release CDN families, never a second redirect. */
    internal fun redirect(location: String?): URI? {
        val uri = VueltyPreviewDownloads.assetRedirect(location) ?: return null
        val path = uri.rawPath ?: return null
        if (path.split('/').drop(1).any { it.isEmpty() || it == "." || it == ".." || '%' in it || '\\' in it }) return null
        return uri
    }

    private fun readAsset(record: EngineCompanionDistribution.Record, checkpoint: () -> Unit,
                          consume: (InputStream) -> Unit) {
        var target = record.assetUri()
        if (!record.acceptsAsset(target.toASCIIString())) throw IOException("Unexpected engine asset")
        repeat(2) { hop ->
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
                when (connection.responseCode) {
                    200 -> {
                        checkpoint()
                        val encoding = connection.getHeaderField("Content-Encoding")
                        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) throw IOException("Engine encoding")
                        val length = connection.getHeaderField("Content-Length")
                        if (length != null && length.toLongOrNull() != record.bytes) throw IOException("Engine length")
                        connection.inputStream.use(consume)
                        return
                    }
                    301, 302, 303, 307, 308 -> {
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
                               checkpoint: () -> Unit, onBytes: (Long) -> Unit, qualify: (File) -> Boolean) {
        val directory = target.parentFile ?: throw IOException("Missing stage")
        if (target.name != record.assetName || target != target.canonicalFile || directory != directory.canonicalFile
            || !Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)
            || Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("Unexpected engine stage")
        checkpoint()
        val temporary = File(directory, "engine-stage-" + UUID.randomUUID().toString().replace("-", "") + ".apk")
        var ownsTemporary = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            FileChannel.open(temporary.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS).use { channel ->
                ownsTemporary = true
                val chunk = ByteArray(64 * 1024)
                while (total < record.bytes) {
                    checkpoint()
                    val count = body.read(chunk, 0, minOf(chunk.size.toLong(), record.bytes-total).toInt())
                    if (count <= 0) throw IOException("Incomplete engine APK")
                    digest.update(chunk,0,count)
                    val buffer = ByteBuffer.wrap(chunk,0,count)
                    while (buffer.hasRemaining()) { if (channel.write(buffer) <= 0) throw IOException("Engine stage write") }
                    total += count
                    onBytes(total)
                }
                checkpoint()
                if (body.read() != -1 || !EngineCompanionInstallProvider.digestMatches(digest.digest(), record.pin.apkSha256))
                    throw IOException("Engine APK digest or length mismatch")
                channel.force(true)
            }
            if (!temporary.setReadOnly() || !EngineCompanionDistribution.isFreshTemporary(target,temporary)
                || !qualify(temporary)) throw IOException("Engine archive qualification failed")
            checkpoint()
            // Atomic no-clobber publication: only this new same-filesystem inode gains final name.
            // No replace, truncate or reopen-for-write; concurrent existing final causes failure.
            Files.createLink(target.toPath(), temporary.toPath())
        } finally {
            if (ownsTemporary) Files.deleteIfExists(temporary.toPath())
        }
    }
}
