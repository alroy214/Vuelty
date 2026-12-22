package com.vuelty.travel

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QwenRealAndroidDownloadTest {
    @get:Rule val compose = createComposeRule()

    @Test fun explicitLabButtonTransfersAndStoresThePinnedModel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Explicit connected-device download proof required",
            args.getString("vueltyQwenRealDownload") == "true")
        assertTrue("An ARM64 lab device is required", "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS)

        val modelDir = File(instrumentation.targetContext.noBackupFilesDir, "travel-assistant-models")
        val model = QwenModelDownload.storeIn(modelDir)
        assertFalse("Use a dedicated lab install that does not yet have the Qwen file. No file is removed by this test.",
            model.installed.exists())

        fun present(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        compose.setContent { MaterialTheme { LocalTravelModelEntry() } }
        compose.onNodeWithTag("local-travel-model-open").performClick()
        compose.waitUntil(10_000) { present("qwen-download") }
        assertFalse("Opening the model panel must not stage the artifact", model.installed.exists())
        compose.onNodeWithTag("qwen-download").performClick()
        compose.waitUntil(31L * 60_000) { present("qwen-staged") || present("qwen-error") }
        assertTrue("The real transfer did not reach the verified saved state", present("qwen-staged"))
        assertFalse("The real transfer reported an error", present("qwen-error"))
        runBlocking {
            assertTrue("The stored file did not match the pinned Qwen artifact",
                QwenModelDownload.verifiedForInference(modelDir) == model.installed)
        }
        // Keep the verified file for the separately authorized offline inference proof.
    }
}
