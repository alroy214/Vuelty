package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException

/** Unmounted candidate transport: NO production caller, TLS allowlist change or publisher exists yet. */
internal class VueltyNormalPreviewFallbackAttempt(
    private val primaryStartedNanos: Long,
    private val publisherContractEnabled: Boolean = false,
    private val nanoTime: () -> Long = System::nanoTime,
    private val epochSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    companion object {
        // One immutable URL, never a feed-provided destination or a redirect.
        const val endpoint = "https://raw.githubusercontent.com/alroy214/Vuelty/preview-release-feed/normal-preview-index-v1.json"
        private const val totalBudgetNanos = 25_000_000_000L
        private const val maxBytes = 64 * 1024
        private const val socketTimeoutMillis = 10_000L
    }

    private val used = AtomicBoolean(false)
    private val unavailable = VueltyNormalPreviewIndex.Result.Unavailable

    private fun remainingMillis(): Int {
        val elapsed = nanoTime() - primaryStartedNanos
        if (elapsed < 0 || elapsed >= totalBudgetNanos) return 0
        return minOf((totalBudgetNanos - elapsed) / 1_000_000L, socketTimeoutMillis).toInt()
    }

    /** A fresh attempt belongs to one failed primary discovery, never to a timer or an APK action.
     * The future caller must retain the original foreground/eligibility fence and pass its primary start time.
     * Late blocking socket results are discarded; no hard cancellation of a blocked platform socket is claimed.
     * A disabled, denied, failed or completed attempt cannot be reused.
     */
    fun fetchAfterFailure(installed: VueltyApkIdentity, primaryFailure: TransferProofFailure,
        stillEligible: () -> Boolean): VueltyNormalPreviewIndex.Result {
        if (!used.compareAndSet(false, true) || !publisherContractEnabled ||
            !VueltyNormalPreviewIndex.eligibleFailure(installed, primaryFailure)) return unavailable
        var connection: HttpsURLConnection? = null
        try {
            if (!stillEligible() || remainingMillis() == 0) return unavailable
            val conn = open(URI.create(endpoint).toURL())
            connection = conn
            if (conn.url.toExternalForm() != endpoint || !stillEligible()) return unavailable
            val timeout = remainingMillis()
            if (timeout == 0) return unavailable
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = timeout
            conn.readTimeout = timeout
            conn.setRequestProperty("Accept", "application/json, text/plain")
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (!stillEligible() || remainingMillis() == 0) return unavailable
            if (conn.responseCode != 200 || !stillEligible() || remainingMillis() == 0) return unavailable
            val mime = conn.contentType?.substringBefore(';')?.trim()
            if (mime != "application/json" && mime != "text/plain") return unavailable
            val encoding = conn.getHeaderField("Content-Encoding")
            if (encoding != null && encoding != "identity") return unavailable
            val rawLength = conn.getHeaderField("Content-Length")
            val declared = if (rawLength == null) null else {
                if (!Regex("[1-9][0-9]{0,5}").matches(rawLength)) return unavailable
                rawLength.toInt().takeIf { it <= maxBytes } ?: return unavailable
            }
            val bytes = ByteArrayOutputStream()
            conn.inputStream.use { stream ->
                val chunk = ByteArray(4096)
                while (true) {
                    if (!stillEligible() || remainingMillis() == 0) return unavailable
                    val count = stream.read(chunk)
                    if (!stillEligible() || remainingMillis() == 0) return unavailable
                    if (count < 0) break
                    if (count == 0 || count > maxBytes - bytes.size()) return unavailable
                    bytes.write(chunk, 0, count)
                }
            }
            if (declared != null && declared != bytes.size()) return unavailable
            if (!stillEligible() || remainingMillis() == 0) return unavailable
            val result = VueltyNormalPreviewIndex.parse(installed, bytes.toByteArray(), epochSeconds())
            return if (stillEligible() && remainingMillis() != 0) result else unavailable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No raw response, URL, exception or header is logged or surfaced.
            return unavailable
        } finally {
            connection?.disconnect()
        }
    }
}
