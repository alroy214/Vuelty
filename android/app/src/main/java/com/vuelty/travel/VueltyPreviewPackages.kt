package com.vuelty.travel

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Reads Android's current signers, not historical certificates in the signing lineage. */
internal class VueltyPreviewPackages(private val context: Context) {
    private val manager = context.packageManager

    @Suppress("DEPRECATION")
    fun installed(): VueltyApkIdentity =
        identity(manager.getPackageInfo(context.packageName, signingFlags()))
            ?: throw IOException("Installed Preview signing identity unavailable")

    @Suppress("DEPRECATION")
    fun archive(apk: File, requireExplicitNormal: Boolean = false): VueltyApkIdentity? {
        if (!apk.isFile) return null
        val info = manager.getPackageArchiveInfo(apk.absolutePath, signingFlags()) ?: return null
        return identity(info, requireExplicitNormal)
    }

    /** Blocking. Caller must publish busy state and call only after the user's explicit download tap. */
    fun verifyDownloaded(
        offer: VueltyPreviewOffer,
        privateCache: File,
        checkActive: () -> Unit = {},
        onBytesWritten: (Long) -> Unit = {},
        requestedRuntime: VueltyPreviewRuntime? = null,
    ): File {
        val current = updateStage(VueltyUpdateStage.InstalledIdentity) { installed() }
        if (current.applicationId != "com.vuelty.travel.preview") {
            throw VueltyUpdateFailure(VueltyUpdateStage.PackageMismatch)
        }
        if (offer.runtime != (requestedRuntime ?: current.runtime)) {
            throw VueltyUpdateFailure(VueltyUpdateStage.ArchiveIdentity)
        }
        val apk = VueltyPreviewDownloads.stage(offer, privateCache, checkActive, onBytesWritten)
        var verified = false
        try {
            checkActive()
            val candidate = updateStage(VueltyUpdateStage.ArchiveIdentity) {
                archive(apk, requireExplicitNormal = offer.atomCandidate) ?: throw IOException("Preview archive unavailable")
            }
            val latest = updateStage(VueltyUpdateStage.InstalledIdentity) { installed() }
            if (offer.runtime != (requestedRuntime ?: latest.runtime)) {
                throw VueltyUpdateFailure(VueltyUpdateStage.ArchiveIdentity)
            }
            VueltyPreviewIntegrity.mismatch(offer, latest, candidate)?.let { throw VueltyUpdateFailure(it) }
            checkActive()
            verified = true
            return apk
        } finally {
            if (!verified) apk.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun signingFlags(): Int = if (Build.VERSION.SDK_INT >= 28) {
        PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA
    } else {
        PackageManager.GET_SIGNATURES or PackageManager.GET_META_DATA
    }

    @Suppress("DEPRECATION")
    private fun identity(info: PackageInfo, requireExplicitNormal: Boolean = false): VueltyApkIdentity? {
        val name = info.versionName ?: return null
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        if (signatures.isNullOrEmpty() || code <= 0) return null
        val signerDigests = signatures.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") {
                "%02x".format(it.toInt() and 0xff)
            }
        }.toSet()
        val marker = info.applicationInfo?.metaData?.get("com.vuelty.travel.LOCAL_TRAVEL_ENGINE")
        if (requireExplicitNormal && marker != "normal") return null
        val runtime = when (marker) {
            null, "normal" -> VueltyPreviewRuntime.Normal
            "ai" -> VueltyPreviewRuntime.Ai
            else -> return null
        }
        return VueltyApkIdentity(info.packageName, name, code, signerDigests, runtime)
    }
}
