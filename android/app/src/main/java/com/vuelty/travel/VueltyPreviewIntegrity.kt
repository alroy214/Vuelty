package com.vuelty.travel

internal data class VueltyApkIdentity(
    val applicationId: String,
    val versionName: String,
    val versionCode: Long,
    val signerDigests: Set<String>,
    val runtime: VueltyPreviewRuntime = VueltyPreviewRuntime.Normal,
)

/** Mirrors the publisher contract in #37; never installs or reads packages itself. */
internal object VueltyPreviewIntegrity {
    private const val applicationId = "com.vuelty.travel.preview"
    private const val versionCodeOffset = 3L
    private val digest = Regex("[a-f0-9]{64}")

    fun checksum(offer: VueltyPreviewOffer, contents: String): String? {
        if (contents.length > 8192) return null
        val line = contents.removeSuffix("\n").removeSuffix("\r")
        val suffix = "  " + offer.apk.name
        if (line.length != 64 + suffix.length || !line.endsWith(suffix)) return null
        return line.take(64).takeIf(digest::matches)
    }

    fun matches(
        offer: VueltyPreviewOffer,
        installed: VueltyApkIdentity,
        candidate: VueltyApkIdentity,
    ): Boolean = mismatch(offer, installed, candidate) == null

    /** Same fail-closed checks in stable order, with no underlying identity values exposed. */
    fun mismatch(offer: VueltyPreviewOffer, installed: VueltyApkIdentity, candidate: VueltyApkIdentity): VueltyUpdateStage? = when {
        installed.applicationId != applicationId || candidate.applicationId != installed.applicationId ->
            VueltyUpdateStage.PackageMismatch
        candidate.runtime != offer.runtime -> VueltyUpdateStage.ArchiveIdentity
        candidate.versionName != offer.version + "-preview" ||
            candidate.versionCode != offer.build + versionCodeOffset || candidate.versionCode <= installed.versionCode ->
            VueltyUpdateStage.VersionMismatch
        installed.signerDigests.isEmpty() || !installed.signerDigests.all(digest::matches) ||
            candidate.signerDigests != installed.signerDigests -> VueltyUpdateStage.SignerMismatch
        else -> null
    }
}
