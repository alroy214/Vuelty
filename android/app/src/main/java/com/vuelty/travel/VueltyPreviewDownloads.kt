package com.vuelty.travel

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException

/** Fixed, non-secret diagnostic codes; never display exception bodies or redirect URLs. */
internal enum class VueltyUpdateStage(val code: String) {
    ChecksumUrl("CHECKSUM_URL"), ChecksumTransport("CHECKSUM_TRANSPORT"),
    ChecksumRedirect("CHECKSUM_REDIRECT"), ChecksumManifest("CHECKSUM_MANIFEST"),
    ApkUrl("APK_URL"), ApkTransport("APK_TRANSPORT"), ApkRedirect("APK_REDIRECT"),
    ApkLength("APK_LENGTH"), ApkDigest("APK_DIGEST"), CacheWrite("CACHE_WRITE"),
    Timeout("TIMEOUT"),
    InstalledIdentity("INSTALLED_IDENTITY"), ArchiveIdentity("ARCHIVE_IDENTITY"),
    PackageMismatch("APK_PACKAGE"), VersionMismatch("APK_VERSION"), SignerMismatch("APK_SIGNER"),
}

internal class VueltyUpdateFailure(val stage: VueltyUpdateStage, cause: Throwable? = null) :
    IOException(stage.code, cause)

internal inline fun <T> updateStage(stage: VueltyUpdateStage, action: () -> T): T = try {
    action()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (known: VueltyUpdateFailure) {
    throw known
} catch (failure: Exception) {
    throw VueltyUpdateFailure(stage, failure)
}

/** Blocking transport for an explicit Preview download. Call off the main thread. */
internal object VueltyPreviewDownloads {
    private const val origin = "https://github.com/alroy214/Vuelty/releases/download/"
    private const val assetHost = "release-assets.githubusercontent.com"
    private val version = Regex("[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}")

    // The result is staged only. The caller must verify Android APK identity before offering install.
    fun stage(
        offer: VueltyPreviewOffer,
        privateCache: File,
        checkActive: () -> Unit = {},
        onBytesWritten: (Long) -> Unit = {},
    ): File {
        val started = System.nanoTime()
        val checkpoint = {
            checkActive()
            if (System.nanoTime() - started >= 600_000_000_000L) throw VueltyUpdateFailure(VueltyUpdateStage.Timeout)
        }
        val checksumUri = updateStage(VueltyUpdateStage.ChecksumUrl) { startUri(offer, offer.checksums) }
        val apkUri = updateStage(VueltyUpdateStage.ApkUrl) { startUri(offer, offer.apk) }
        val checksum = updateStage(VueltyUpdateStage.ChecksumTransport) {
            readAsset(checksumUri, offer.checksums.size, 8192L, checkpoint, VueltyUpdateStage.ChecksumRedirect) { body, size ->
                val bytes = ByteArray(size.toInt())
                var offset = 0
                while (offset < bytes.size) {
                    checkpoint()
                    val count = body.read(bytes, offset, bytes.size - offset)
                    if (count <= 0) throw IOException("Incomplete checksum manifest")
                    offset += count
                }
                checkpoint()
                if (body.read() != -1) throw IOException("Unexpected checksum manifest size")
                updateStage(VueltyUpdateStage.ChecksumManifest) {
                    VueltyPreviewIntegrity.checksum(offer, bytes.toString(Charsets.US_ASCII))
                        ?: throw IOException("Invalid checksum manifest")
                }
            }
        }
        return updateStage(VueltyUpdateStage.ApkTransport) {
            readAsset(apkUri, offer.apk.size, 128L * 1024 * 1024, checkpoint, VueltyUpdateStage.ApkRedirect) { body, size ->
                VueltyStagedPreview.stage(body, privateCache, size, checksum, checkpoint, onBytesWritten)
            }
        }
    }

    internal fun startUri(offer: VueltyPreviewOffer, asset: VueltyReleaseAsset): URI {
        require(offer.build in 1L..999999999L && version.matches(offer.version))
        val name = when (asset) {
            offer.checksums -> {
                require(if (offer.atomCandidate) offer.runtime == VueltyPreviewRuntime.Normal && asset.size == 0L else asset.size in 1L..8192L)
                "SHA256SUMS.txt"
            }
            offer.apk -> {
                require(if (offer.atomCandidate) offer.runtime == VueltyPreviewRuntime.Normal && asset.size == 0L else asset.size in 1L..(128L * 1024 * 1024))
                offer.runtime.apkName(offer.version, offer.build)
            }
            else -> throw IllegalArgumentException("Unknown Preview asset")
        }
        val expected = origin + offer.runtime.tag(offer.build) + "/" + name
        require(asset.name == name && asset.downloadUrl == expected)
        return URI(expected)
    }

    internal fun assetRedirect(location: String?): URI? {
        if (location == null || location.length > 8192) return null
        val target = runCatching { URI(location) }.getOrNull() ?: return null
        return target.takeIf {
            it.scheme == "https" && it.rawAuthority == assetHost &&
                it.rawFragment == null && releaseAssetPath(it.rawPath)
        }
    }

    private fun releaseAssetPath(path: String): Boolean {
        if (path.startsWith("/github-production-release-asset-")) return true
        val prefix = "/github-production-release-asset/"
        return path.startsWith(prefix) && path.length > prefix.length &&
            path.removePrefix(prefix).split('/').all { segment ->
                segment.isNotEmpty() && segment != "." && segment != ".." && '%' !in segment
            }
    }

    private fun <T> readAsset(start: URI, expectedSize: Long, maximumSize: Long, checkpoint: () -> Unit,
        redirectStage: VueltyUpdateStage, consume: (InputStream, Long) -> T,
    ): T {
        var target = start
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
                when (connection.responseCode) {
                    200 -> {
                        checkpoint()
                        val encoding = connection.getHeaderField("Content-Encoding")
                        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
                            throw IOException("Unexpected Preview content encoding")
                        }
                        val declared = connection.getHeaderField("Content-Length")
                        val size = if (expectedSize == 0L) {
                            // Atom only: discover the bounded exact length at the explicit download tap.
                            val candidateLength = declared?.toLongOrNull() ?: throw IOException("Missing Preview content length")
                            if (candidateLength !in 1L..maximumSize) throw IOException("Invalid Preview content length")
                            candidateLength
                        } else {
                            if (declared != null && declared.toLongOrNull() != expectedSize) throw IOException("Unexpected Preview content length")
                            expectedSize
                        }
                        return connection.inputStream.use { consume(it, size) }
                    }
                    301, 302, 303, 307, 308 -> {
                        if (hop != 0) throw VueltyUpdateFailure(redirectStage)
                        target = assetRedirect(connection.getHeaderField("Location"))
                            ?: throw VueltyUpdateFailure(redirectStage)
                    }
                    else -> throw IOException("Preview asset not available")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Preview download did not complete")
    }
}
