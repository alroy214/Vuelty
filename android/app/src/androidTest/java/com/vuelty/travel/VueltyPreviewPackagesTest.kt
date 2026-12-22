package com.vuelty.travel

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VueltyPreviewPackagesTest {
    @Test fun readsTheRealAndroidPackageAndArchiveIdentity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val packages = VueltyPreviewPackages(context)
        val installed = packages.installed()
        assertEquals(context.packageName, installed.applicationId)
        assertEquals(if (BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE) VueltyPreviewRuntime.Ai else VueltyPreviewRuntime.Normal,
            installed.runtime)
        assertTrue(installed.signerDigests.isNotEmpty())
        assertEquals(installed, packages.archive(File(context.applicationInfo.sourceDir)))
        val invalid = File.createTempFile("not-an-apk-", ".apk", context.cacheDir)
        try {
            invalid.writeText("Synthetic non-APK")
            assertNull(packages.archive(invalid))
        } finally {
            invalid.delete()
        }
    }
}
