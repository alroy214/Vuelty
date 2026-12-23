package com.vuelty.travel

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

internal object VueltyPreviewInstaller {
    private const val previewId = "com.vuelty.travel.preview"
    private const val directory = "verified-preview-updates"
    private val apkName = Regex("vuelty-preview-[0-9-]+\\.apk")

    /** Only the verified staging subdirectory can be shared, with a read-only URI grant. */
    fun staging(context: Context): File = updateStage(VueltyUpdateStage.CacheWrite) {
        if (context.packageName != previewId) throw VueltyUpdateFailure(VueltyUpdateStage.PackageMismatch)
        val dir = File(context.cacheDir, directory)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cache unavailable")
        val cutoff = System.currentTimeMillis() - 86_400_000L
        dir.listFiles()?.filter { it.isFile && apkName.matches(it.name) && it.lastModified() < cutoff }
            ?.forEach { it.delete() }
        dir
    }

    fun open(context: Context, apk: File): Int {
        if (context.packageName != previewId || !apkName.matches(apk.name) || !apk.isFile) {
            return R.string.preview_update_install_error
        }
        return try {
            if (apk.canonicalFile.parentFile != File(context.cacheDir, directory).canonicalFile) {
                return R.string.preview_update_install_error
            }
            if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", context.packageName, null)))
                return R.string.preview_update_install_permission
            }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".preview.updates", apk)
            val installer = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            installer.clipData = ClipData.newRawUri("Vuelty Preview", uri)
            context.startActivity(installer)
            R.string.preview_update_installer_opened
        } catch (_: ActivityNotFoundException) {
            R.string.preview_update_install_error
        } catch (_: SecurityException) {
            R.string.preview_update_install_error
        } catch (_: IllegalArgumentException) {
            R.string.preview_update_install_error
        } catch (_: IOException) {
            R.string.preview_update_install_error
        }
    }
}

class VueltyPreviewUpdateProvider : FileProvider()
