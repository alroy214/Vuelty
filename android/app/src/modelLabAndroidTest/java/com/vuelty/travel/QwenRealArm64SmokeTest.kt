package com.vuelty.travel

import android.Manifest
import android.app.Instrumentation
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QwenRealArm64SmokeTest {
    @Test fun pinnedQwenAnswersOneFixedPromptOffline() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Explicit physical-device lab run required", arguments.getString("vueltyQwenRealSmoke") == "true")
        assertTrue("An ARM64 device is required", "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS)
        val context = instrumentation.targetContext
        requireOffline(instrumentation)
        val modelDir = File(context.noBackupFilesDir, "travel-assistant-models")
        val cache = File(context.cacheDir, "qwen-offline-smoke")
        assertTrue("Download and verify the pinned model in the lab before running", QwenModelDownload.storeIn(modelDir).available())
        val accepted = QwenOfflineSmoke.run(modelDir, cache)
        requireOffline(instrumentation)
        assertTrue("The native model did not return the fixed diagnostic word", accepted)
        val local = LocalTravelAssistant(QwenModelDownload.storeIn(modelDir),
            File(context.cacheDir, "qwen-travel-assistant"), qwenContext = true)
        val reply = local.ask("Suggest one indoor travel activity for a rainy afternoon.")
        requireOffline(instrumentation)
        assertTrue("The real Ask provider returned no offline answer", reply.isNotBlank())
    }

    @Suppress("DEPRECATION") // Snapshot every network: a non-default route is also disqualifying.
    private fun requireOffline(instrumentation: Instrumentation) {
        val context = instrumentation.targetContext
        assertTrue("Airplane mode must remain on during the offline proof",
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
        assertTrue("The offline proof requires Android 10 or newer", Build.VERSION.SDK_INT >= 29)
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            val connectivity = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
            assertTrue("Disconnect every device network before the offline proof", connectivity.activeNetwork == null)
            assertTrue("An internet-capable network was still connected",
                connectivity.allNetworks.none {
                    connectivity.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                })
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }
}
