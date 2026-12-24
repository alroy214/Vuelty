package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QwenDownloadCardTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    @Test fun explicitDownloadCancelsReportsFailureAndSavesVerifiedFixture() {
        val file = byteArrayOf(97, 98, 99)
        val spec = ModelSpec(3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val store = ModelStore(folder.root, spec, QwenModelDownload.fileName)
        val calls = AtomicInteger(0)
        val working = AtomicBoolean(false)
        compose.setContent {
            MaterialTheme {
                QwenDownloadCard(available = store::available, fetch = { cancelled, progress ->
                    when (calls.incrementAndGet()) {
                        1 -> {
                            progress(100_000_000)
                            while (true) {
                                cancelled()
                                Thread.sleep(25)
                            }
                        }
                        2 -> store.install(byteArrayOf(0, 0, 0).inputStream(), progress, cancelled)
                        else -> store.install(file.inputStream(), progress, cancelled)
                    }
                }, remove = { check(store.installed.delete()) }, onBusyChanged = working::set)
            }
        }
        fun await(tag: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        await("qwen-download")
        assertEquals(0, calls.get())
        compose.onNodeWithTag("qwen-download").performClick()
        await("qwen-cancel")
        compose.waitUntil(10_000) { calls.get() == 1 }
        await("qwen-progress")
        compose.waitUntil(10_000) { working.get() }
        compose.onNodeWithTag("qwen-cancel").performClick()
        await("qwen-download")
        compose.waitUntil(10_000) { !working.get() }
        compose.onNodeWithTag("qwen-error").assertDoesNotExist()
        assertEquals(false, store.available())

        compose.onNodeWithTag("qwen-download").performClick()
        await("qwen-error")
        assertEquals(false, store.available())

        compose.onNodeWithTag("qwen-download").performClick()
        await("qwen-staged")
        compose.onNodeWithTag("qwen-error").assertDoesNotExist()
        assertEquals(3, calls.get())
        assertEquals(listOf<Byte>(97, 98, 99), store.installed.readBytes().toList())

        compose.onNodeWithTag("qwen-remove").performClick()
        await("qwen-download")
        assertEquals(false, store.available())
        assertEquals(emptyList<String>(), folder.root.list()?.toList())
    }
    @Test fun modelManagementStartsClosedAndReopensExplicitly() {
        compose.setContent {
            MaterialTheme {
                // The entry emits a button and expanded content as siblings, as in the Ask column.
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    LocalTravelModelEntry()
                }
            }
        }
        compose.onNodeWithTag("local-travel-model-panel").assertDoesNotExist()
        compose.onNodeWithTag("ask-model-management").assertDoesNotExist()
        compose.onNodeWithTag("local-travel-model-open").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("local-travel-model-panel").assertExists()
        compose.onNodeWithTag("ask-model-management").assertExists()
        compose.onNodeWithTag("local-travel-model-open").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("local-travel-model-panel").assertDoesNotExist()
        compose.onNodeWithTag("ask-model-management").assertDoesNotExist()
    }
}
