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

    private val checkLock = ReentrantLock()

    fun find(installed: VueltyApkIdentity, runtime: VueltyPreviewRuntime = installed.runtime): VueltyPreviewOffer? =
        checkLock.withLock { findUnlocked(installed, runtime, allowAtomCandidate = true) }

    /** Automatic discovery uses only the installed runtime and never starts a duplicate check. */
    fun findAutomatically(
        installed: VueltyApkIdentity,
        eligibility: () -> VueltyAutomaticPreviewEligibility,
    ): VueltyPreviewOffer? {
        if (!eligibility().permitsCheck() || !checkLock.tryLock()) return null
        try {
            return automaticPreviewOffer(eligibility) {
                findUnlocked(installed, installed.runtime) { eligibility().permitsCheck() }
            }
        } finally {
            checkLock.unlock()
        }
    }

    private fun findUnlocked(
        installed: VueltyApkIdentity,
        runtime: VueltyPreviewRuntime,
        allowAtomCandidate: Boolean = false,
        stillEligible: () -> Boolean = { true },
    ): VueltyPreviewOffer? {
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
        val start = System.nanoTime()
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
                val failure = httpTransferFailure(TransferProofPhase.PREVIEW_HTTP, code)
                if (allowAtomCandidate && atomEligible(installed, runtime, code) && stillEligible()) {
                    conn.disconnect()
                    // Candidate discovery never downloads a release asset. Keep passive checks unchanged.
                    val candidate = try {
                        VueltyNormalAtomCandidates.fetch(installed.versionCode - versionCodeOffset, stillEligible)
                    } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    if (candidate != null && stillEligible()) return candidate.candidate?.let { atomOffer(it) }
                }
                throw failure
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

    internal fun atomEligible(installed: VueltyApkIdentity, runtime: VueltyPreviewRuntime, code: Int): Boolean =
        code in setOf(401, 403) && installed.applicationId == "com.vuelty.travel.preview" &&
            installed.runtime == VueltyPreviewRuntime.Normal && runtime == VueltyPreviewRuntime.Normal &&
            installed.versionCode in 4L..1_000_000_002L &&
            EngineCompanionTrust.officialBase(installed.applicationId, installed.signerDigests)

    internal fun atomOffer(candidate: VueltyNormalAtomCandidates.Candidate): VueltyPreviewOffer = VueltyPreviewOffer(
        candidate.build, candidate.version,
        VueltyReleaseAsset(candidate.apkName, candidate.assetRoot + candidate.apkName, 0),
        VueltyReleaseAsset("SHA256SUMS.txt", candidate.assetRoot + "SHA256SUMS.txt", 0),
        runtime = VueltyPreviewRuntime.Normal, atomCandidate = true,
    )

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
