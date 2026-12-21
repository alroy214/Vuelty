package com.vuelty.travel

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
        assertTrue("Turn on airplane mode before the offline proof",
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1)
        val modelDir = File(context.noBackupFilesDir, "travel-assistant-models")
        val cache = File(context.cacheDir, "qwen-offline-smoke")
        assertTrue("Download and verify the pinned model in the lab before running", QwenModelDownload.storeIn(modelDir).available())
        assertTrue("The native model did not return the fixed diagnostic word", QwenOfflineSmoke.run(modelDir, cache))
    }
}
