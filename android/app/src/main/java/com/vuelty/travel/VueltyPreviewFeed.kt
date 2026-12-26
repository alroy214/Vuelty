package com.vuelty.travel

internal data class VueltyReleaseAsset(val name: String, val downloadUrl: String, val size: Long)

internal data class VueltyReleaseEntry(
    val tag: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<VueltyReleaseAsset>,
    val notes: String? = null,
)

internal enum class VueltyPreviewRuntime(val tagPrefix: String, val apkPrefix: String) {
    Normal("main-preview-", "Vuelty-Preview"),
    Ai("main-preview-ai-", "Vuelty-Preview-AI");

    fun tag(build: Long) = tagPrefix + build
    fun apkName(version: String, build: Long) = "$apkPrefix-v$version-build-$build.apk"
}

internal data class VueltyPreviewFallbackIntegrity(val apkSha256: String, val checksumAssetSha256: String)

internal data class VueltyPreviewOffer(
    val build: Long,
    val version: String,
    val apk: VueltyReleaseAsset,
    val checksums: VueltyReleaseAsset,
    val notes: String? = null,
    val runtime: VueltyPreviewRuntime = VueltyPreviewRuntime.Normal,
    val fallbackIntegrity: VueltyPreviewFallbackIntegrity? = null,
)

/** Feed selection only. Android still has to validate installed package, version and signer. */
internal object VueltyPreviewFeed {
    private const val origin = "https://github.com/alroy214/Vuelty/releases/download/"
    private val buildPattern = Regex("[1-9][0-9]{0,8}")
    private val versionPattern = Regex("""(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})\.(?:0|[1-9][0-9]{0,5})""")

    fun next(
        entries: List<VueltyReleaseEntry>, installedBuild: Long,
        runtime: VueltyPreviewRuntime = VueltyPreviewRuntime.Normal,
    ): VueltyPreviewOffer? {
        if (installedBuild < 1 || entries.size > 100) return null
        val offers = entries.mapNotNull { offer(it, runtime) }.filter { it.build > installedBuild }
        val latest = offers.maxOfOrNull { it.build } ?: return null
        return offers.singleOrNull { it.build == latest }
    }

    private fun offer(entry: VueltyReleaseEntry, runtime: VueltyPreviewRuntime): VueltyPreviewOffer? {
        if (entry.draft || !entry.prerelease || entry.assets.size > 20) return null
        if (!entry.tag.startsWith(runtime.tagPrefix)) return null
        val rawBuild = entry.tag.removePrefix(runtime.tagPrefix)
        if (!buildPattern.matches(rawBuild)) return null
        val build = rawBuild.toLong()
        val app = entry.assets.singleOrNull { it.name.endsWith(".apk", ignoreCase = true) } ?: return null
        val version = app.name.removePrefix(runtime.apkPrefix + "-v").removeSuffix("-build-$build.apk")
        if (!versionPattern.matches(version) || app.name != runtime.apkName(version, build)) return null
        val checksums = entry.assets.singleOrNull { it.name == "SHA256SUMS.txt" } ?: return null
        val prefix = origin + entry.tag + "/"
        if (app.downloadUrl != prefix + app.name || checksums.downloadUrl != prefix + checksums.name) return null
        if (app.size !in 1L..(128L * 1024 * 1024) || checksums.size !in 1L..8192L) return null
        return VueltyPreviewOffer(build, version, app, checksums, entry.notes, runtime)
    }
}

/** A passive foreground check never requests network or notification permissions. */
internal data class VueltyAutomaticPreviewEligibility(
    val enabled: Boolean,
    val foreground: Boolean,
    val validatedNetwork: Boolean,
    val notificationsAllowed: Boolean,
    val updateCategoryAllowed: Boolean,
) {
    fun permitsCheck() = enabled && foreground && validatedNetwork &&
        notificationsAllowed && updateCategoryAllowed
}

/** Recheck eligibility after discovery so a revoked permission cannot yield a stale offer. */
internal fun <T : Any> automaticPreviewOffer(
    eligibility: () -> VueltyAutomaticPreviewEligibility,
    discover: () -> T?,
): T? {
    if (!eligibility().permitsCheck()) return null
    return discover()?.takeIf { eligibility().permitsCheck() }
}
