package com.vuelty.travel

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

/** Fixed public Vuelty release feed. No auth, downloads, or install. */
internal object VueltyPreviewDiscovery {
    private const val feed = "https://api.github.com/repos/alroy214/Vuelty/releases?per_page=20"
    private const val maxBytes = 2 * 1024 * 1024
    private const val versionCodeOffset = 3L
    // Source integration only. Enable only after protected publisher/public readback and exact Normal host review.
    private const val normalIndexActivationEnabled = false

    private val checkLock = ReentrantLock()

    fun find(installed: VueltyApkIdentity, runtime: VueltyPreviewRuntime = installed.runtime): VueltyPreviewOffer? =
        checkLock.withLock { findUnlocked(installed, runtime) }

    /** Automatic discovery uses only the installed runtime and never starts a duplicate check. */
    fun findAutomatically(
        installed: VueltyApkIdentity,
        eligibility: () -> VueltyAutomaticPreviewEligibility,
    ): VueltyPreviewOffer? {
        if (!eligibility().permitsCheck() || !checkLock.tryLock()) return null
        try {
            return automaticPreviewOffer(eligibility) {
                findUnlocked(installed, installed.runtime,
                    stillEligible = { eligibility().permitsCheck() },
                    fallbackEligible = { eligibility().permitsCheck() })
            }
        } finally {
            checkLock.unlock()
        }
    }

    private fun findUnlocked(
        installed: VueltyApkIdentity,
        runtime: VueltyPreviewRuntime,
        stillEligible: () -> Boolean = { true },
        fallbackEligible: () -> Boolean = { false },
    ): VueltyPreviewOffer? {
        val start = System.nanoTime()
        return try {
            findPrimary(installed, runtime, stillEligible, start)
        } catch (failure: TransferProofFailure) {
            if (!normalIndexActivationEnabled || runtime != VueltyPreviewRuntime.Normal ||
                !fallbackEligible() || !stillEligible()) throw failure
            val result = VueltyNormalPreviewFallbackAttempt(start, publisherContractEnabled = normalIndexActivationEnabled)
                .fetchAfterFailure(installed, failure) { stillEligible() && fallbackEligible() }
            resolveFallbackResult(failure, result)
        }
    }

    /** Future manual caller must supply its existing explicit-check lifecycle and validated-network fence. */
    internal fun findWithFallbackEligibility(installed: VueltyApkIdentity, runtime: VueltyPreviewRuntime,
        fallbackEligible: () -> Boolean): VueltyPreviewOffer? =
        checkLock.withLock { findUnlocked(installed, runtime, fallbackEligible = fallbackEligible) }

    internal fun resolveFallbackResult(failure: TransferProofFailure, result: VueltyNormalPreviewIndex.Result): VueltyPreviewOffer? =
        when (result) {
            VueltyNormalPreviewIndex.Result.Unavailable -> throw failure
            VueltyNormalPreviewIndex.Result.Current -> null
            is VueltyNormalPreviewIndex.Result.Newer -> result.receipt.offer.copy(fallbackIntegrity =
                VueltyPreviewFallbackIntegrity(result.receipt.apkDigest, result.receipt.checksumAssetDigest))
        }

    private fun findPrimary(installed: VueltyApkIdentity, runtime: VueltyPreviewRuntime,
        stillEligible: () -> Boolean, start: Long): VueltyPreviewOffer? {
        if (installed.applicationId != "com.vuelty.travel.preview" ||
            installed.versionCode <= versionCodeOffset || installed.signerDigests.isEmpty()
        ) return null
        if (!stillEligible()) return null
        var phase = TransferProofPhase.PREVIEW_CONNECT
        val conn = try {
            URI.create(feed).toURL().openConnection() as HttpsURLConnection
        } catch (failure: Exception) {
            throw transferFailure(phase, failure)
        }
        try {
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (!stillEligible()) return null
            val code = conn.responseCode
            if (code != 200) {
                throw if (installed.runtime == VueltyPreviewRuntime.Normal && runtime == VueltyPreviewRuntime.Normal)
                    normalPreviewHttpFailure(code, if (code == 403) conn.getHeaderField("X-RateLimit-Remaining") else null)
                else httpTransferFailure(TransferProofPhase.PREVIEW_HTTP, code)
            }
            phase = TransferProofPhase.PREVIEW_MIME
            val mime = conn.contentType?.substringBefore(';')?.trim()
            if (mime != "application/json" && mime != "application/vnd.github+json") {
                throw IOException("Unexpected Preview release feed")
            }
            phase = TransferProofPhase.PREVIEW_BODY
            val bytes = ByteArrayOutputStream()
            conn.inputStream.use { stream ->
                val chunk = ByteArray(8192)
                while (true) {
                    if (!stillEligible()) return null
                    if (System.nanoTime() - start > 25_000_000_000L) throw TransferProofFailure(TransferProofPhase.PREVIEW_DEADLINE, TransferProofReason.TIMEOUT)
                    val count = stream.read(chunk)
                    if (count < 0) break
                    if (count == 0 || bytes.size() + count > maxBytes) throw IOException("Invalid Preview feed size")
                    bytes.write(chunk, 0, count)
                }
            }
            if (!stillEligible()) return null
            phase = TransferProofPhase.PREVIEW_JSON
            return select(installed, bytes.toByteArray().decodeToString(throwOnInvalidSequence = true), runtime)
        } catch (failure: Exception) {
            throw transferFailure(phase, failure)
        } finally {
            conn.disconnect()
        }
    }

    internal fun select(installed: VueltyApkIdentity, payload: String,
        runtime: VueltyPreviewRuntime = installed.runtime,
    ): VueltyPreviewOffer? {
        if (payload.length > maxBytes || installed.applicationId != "com.vuelty.travel.preview") return null
        val feedEntries = JSONArray(payload)
        if (feedEntries.length() > 20) return null
        val entries = (0 until feedEntries.length()).mapNotNull { index ->
            val item = feedEntries.optJSONObject(index) ?: return@mapNotNull null
            val draft = item.opt("draft") as? Boolean ?: return@mapNotNull null
            val prerelease = item.opt("prerelease") as? Boolean ?: return@mapNotNull null
            val tag = item.opt("tag_name") as? String ?: return@mapNotNull null
            val assets = item.optJSONArray("assets") ?: return@mapNotNull null
            if (assets.length() > 20) return@mapNotNull null
            val parsed = (0 until assets.length()).map { indexInRelease ->
                asset(assets.optJSONObject(indexInRelease)) ?: return@mapNotNull null
            }
            VueltyReleaseEntry(tag, draft, prerelease, parsed, notes(item.opt("body")))
        }
        return VueltyPreviewFeed.next(entries, installed.versionCode - versionCodeOffset, runtime)
    }

    private fun notes(wire: Any?): String? {
        val raw = wire as? String ?: return null
        return raw.take(1200).map { char ->
            when {
                char == '\r' -> ' '
                char == '\n' || char == '\t' -> char
                char.isISOControl() || Character.getType(char) == Character.FORMAT.toInt() -> ' '
                else -> char
            }
        }.joinToString("").trim().ifEmpty { null }
    }

    private fun asset(wire: JSONObject?): VueltyReleaseAsset? {
        if (wire == null) return null
        val name = wire.opt("name") as? String ?: return null
        val url = wire.opt("browser_download_url") as? String ?: return null
        val size = when (val count = wire.opt("size")) {
            is Int -> count.toLong()
            is Long -> count
            else -> return null
        }
        return VueltyReleaseAsset(name, url, size)
    }
}
