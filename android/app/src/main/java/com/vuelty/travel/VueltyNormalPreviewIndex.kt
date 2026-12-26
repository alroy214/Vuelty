package com.vuelty.travel

/** Offline contract only. No caller, networking, publisher, trust policy or install action is enabled here. */
internal object VueltyNormalPreviewIndex {
    const val proposedPath = "preview-release-feed/normal-preview-index-v1.json"
    private const val maxBytes = 64 * 1024
    private const val maxAgeSeconds = 7L * 24 * 60 * 60
    private const val futureSkewSeconds = 300L
    private const val origin = "https://github.com/alroy214/Vuelty/releases/download/"
    private val digest = Regex("[a-f0-9]{64}")
    private val sourceSha = Regex("[a-f0-9]{40}")
    private val version = Regex("""(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})""")
    private val integer = Regex("[1-9][0-9]{0,10}")
    private val quoted = Regex("\"[A-Za-z0-9:/._-]{1,200}\"")
    private val fields = listOf("schema", "repository", "channel", "generatedAt", "source", "build", "version",
        "versionCode", "tag", "apkName", "apkUrl", "apkBytes", "apkSha256", "checksumsName", "checksumsUrl",
        "checksumsBytes", "checksumsSha256")

    internal data class Receipt(val source: String, val offer: VueltyPreviewOffer,
        val apkDigest: String, val checksumAssetDigest: String)
    internal sealed interface Result {
        data object Unavailable : Result
        data object Current : Result
        data class Newer(val receipt: Receipt) : Result
    }

    /** Future fallback is allowed only once by the caller, after a finite Normal discovery failure. */
    fun eligibleFailure(installed: VueltyApkIdentity, failure: TransferProofFailure): Boolean {
        if (!normalIdentity(installed)) return false
        return when (failure.phase) {
            TransferProofPhase.PREVIEW_HTTP -> failure.reason in setOf(TransferProofReason.HTTP_UNAUTHORIZED,
                TransferProofReason.HTTP_FORBIDDEN, TransferProofReason.HTTP_QUOTA_EXHAUSTED, TransferProofReason.HTTP_RATE_LIMIT)
            TransferProofPhase.PREVIEW_CONNECT ->
                failure.reason in setOf(TransferProofReason.DNS, TransferProofReason.TIMEOUT, TransferProofReason.IO)
            TransferProofPhase.PREVIEW_BODY, TransferProofPhase.PREVIEW_DEADLINE ->
                failure.reason == TransferProofReason.TIMEOUT // BODY IO may mean malformed/oversized input.
            else -> false
        }
    }

    private fun normalIdentity(installed: VueltyApkIdentity) =
        installed.applicationId == "com.vuelty.travel.preview" && installed.runtime == VueltyPreviewRuntime.Normal &&
            installed.versionCode in 4L..1_000_000_002L && installed.signerDigests.isNotEmpty() &&
            installed.signerDigests.all(digest::matches)

    /** One exact canonical ASCII JSON object, fixed ordered keys, no whitespace/escapes/unknown/duplicate keys.
     * An optional single LF is permitted. The protected publisher must serialize this exact contract.
     */
    private fun wire(payload: ByteArray): Map<String, String>? {
        if (payload.isEmpty() || payload.size > maxBytes || payload.any { it.toInt() !in 32..126 && it.toInt() != 10 }) return null
        val text = payload.decodeToString().removeSuffix("\n")
        if (!text.startsWith('{') || !text.endsWith('}')) return null
        val pieces = text.drop(1).dropLast(1).split(',')
        if (pieces.size != fields.size) return null
        val result = linkedMapOf<String, String>()
        for ((key, piece) in fields.zip(pieces)) {
            val prefix = "\"$key\":"
            if (!piece.startsWith(prefix)) return null
            val value = piece.removePrefix(prefix)
            if (integer.matches(value)) result[key] = value
            else if (quoted.matches(value)) result[key] = value.removeSurrounding("\"")
            else return null
        }
        // Schema types are canonical too; numeric strings or unquoted text are rejected.
        val numeric = setOf("schema", "generatedAt", "build", "versionCode", "apkBytes", "checksumsBytes")
        for ((key, piece) in fields.zip(pieces)) {
            val value = piece.removePrefix("\"$key\":")
            if ((key in numeric) != integer.matches(value)) return null
        }
        return result
    }

    fun parse(installed: VueltyApkIdentity, payload: ByteArray?, nowEpochSeconds: Long): Result {
        if (!normalIdentity(installed) || nowEpochSeconds !in 1..99_999_999_999L) return Result.Unavailable
        val row = payload?.let(::wire) ?: return Result.Unavailable
        if (row["schema"] != "1" || row["repository"] != "alroy214/Vuelty" || row["channel"] != "normal") return Result.Unavailable
        val generated = row.getValue("generatedAt").toLong()
        if (generated < nowEpochSeconds - maxAgeSeconds || generated > nowEpochSeconds + futureSkewSeconds) return Result.Unavailable
        val build = row.getValue("build").toLong()
        if (build !in 1..999_999_999L || row.getValue("versionCode").toLong() != build + 3L) return Result.Unavailable
        val v = row.getValue("version")
        val sha = row.getValue("source")
        val apkSha = row.getValue("apkSha256")
        val sumSha = row.getValue("checksumsSha256")
        if (!version.matches(v) || !sourceSha.matches(sha) || !digest.matches(apkSha) || !digest.matches(sumSha) || apkSha == sumSha)
            return Result.Unavailable
        val tag = VueltyPreviewRuntime.Normal.tag(build)
        val apk = VueltyPreviewRuntime.Normal.apkName(v, build)
        val sum = "SHA256SUMS.txt"
        val apkBytes = row.getValue("apkBytes").toLong()
        val sumBytes = row.getValue("checksumsBytes").toLong()
        if (row["tag"] != tag || row["apkName"] != apk || row["checksumsName"] != sum ||
            row["apkUrl"] != "$origin$tag/$apk" || row["checksumsUrl"] != "$origin$tag/$sum" ||
            apkBytes !in 1L..128L * 1024 * 1024 || sumBytes !in 1L..8192L) return Result.Unavailable
        if (build + 3L < installed.versionCode) return Result.Unavailable
        if (build + 3L == installed.versionCode)
            return if (installed.versionName == "$v-preview") Result.Current else Result.Unavailable
        val entry = VueltyReleaseEntry(tag, false, true, listOf(VueltyReleaseAsset(apk, row.getValue("apkUrl"), apkBytes),
            VueltyReleaseAsset(sum, row.getValue("checksumsUrl"), sumBytes)))
        val offer = VueltyPreviewFeed.next(listOf(entry), installed.versionCode - 3L) ?: return Result.Unavailable
        return Result.Newer(Receipt(sha, offer, apkSha, sumSha))
    }

    /** Pure future download boundary. Values must be independently computed over downloaded bytes.
     * An index is metadata, not signer proof; existing verified candidate identity is still mandatory.
     */
    fun matchesDownloaded(receipt: Receipt, installed: VueltyApkIdentity, candidate: VueltyApkIdentity,
        explicitlyApproved: Boolean, apkSha: String, checksumAssetSha: String, checksumFile: String): Boolean =
        explicitlyApproved && normalIdentity(installed) && receipt.offer.runtime == VueltyPreviewRuntime.Normal &&
            apkSha == receipt.apkDigest && checksumAssetSha == receipt.checksumAssetDigest &&
            VueltyPreviewIntegrity.checksum(receipt.offer, checksumFile) == receipt.apkDigest &&
            VueltyPreviewIntegrity.matches(receipt.offer, installed, candidate)
}
