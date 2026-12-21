package com.vuelty.travel

internal data class VueltyReleaseAsset(val name: String, val downloadUrl: String, val size: Long)

internal data class VueltyReleaseEntry(
    val tag: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<VueltyReleaseAsset>,
    val notes: String? = null,
)

internal data class VueltyPreviewOffer(
    val build: Long,
    val version: String,
    val apk: VueltyReleaseAsset,
    val checksums: VueltyReleaseAsset,
    val notes: String? = null,
)

/** Feed selection only. Android still has to validate installed package, version and signer. */
internal object VueltyPreviewFeed {
    private const val origin = "https://github.com/alroy214/Vuelty/releases/download/"
    private val tag = Regex("""main-preview-([1-9][0-9]{0,8})""")
    private val apk = Regex("""Vuelty-Preview-v((?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5}))-build-([1-9][0-9]{0,8})\.apk""")

    fun next(entries: List<VueltyReleaseEntry>, installedBuild: Long): VueltyPreviewOffer? {
        if (installedBuild < 1 || entries.size > 100) return null
        val offers = entries.mapNotNull(::offer).filter { it.build > installedBuild }
        val latest = offers.maxOfOrNull { it.build } ?: return null
        return offers.singleOrNull { it.build == latest }
    }

    private fun offer(entry: VueltyReleaseEntry): VueltyPreviewOffer? {
        if (entry.draft || !entry.prerelease || entry.assets.size > 20) return null
        val build = tag.matchEntire(entry.tag)?.groupValues?.get(1)?.toLong() ?: return null
        val app = entry.assets.singleOrNull { it.name.endsWith(".apk", ignoreCase = true) } ?: return null
        val match = apk.matchEntire(app.name) ?: return null
        if (match.groupValues[2].toLong() != build) return null
        val checksums = entry.assets.singleOrNull { it.name == "SHA256SUMS.txt" } ?: return null
        val prefix = origin + entry.tag + "/"
        if (app.downloadUrl != prefix + app.name || checksums.downloadUrl != prefix + checksums.name) return null
        if (app.size !in 1L..(128L * 1024 * 1024) || checksums.size !in 1L..8192L) return null
        return VueltyPreviewOffer(build, match.groupValues[1], app, checksums, entry.notes)
    }
}
