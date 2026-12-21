package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VueltyPreviewCheckCardTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun onlyChecksAfterAnExplicitTapAndRendersTheResult() {
        val requests = AtomicInteger()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var empty: String
            scenario.onActivity { activity ->
                empty = activity.getString(R.string.preview_update_none)
                activity.setContent {
                    MaterialTheme {
                        VueltyPreviewCheckCard(supported = true) {
                            requests.incrementAndGet()
                            null
                        }
                    }
                }
            }
            compose.onNodeWithTag("preview-update-check").assertIsDisplayed()
            assertEquals(0, requests.get())
            compose.onNodeWithTag("preview-update-check").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(empty).assertIsDisplayed()
            assertEquals(1, requests.get())
        }
    }
    @Test fun offerDoesNotDownloadUntilTappedAndPrivateFileIsClearedOnClose() {
        val requests = AtomicInteger()
        var file: File? = null
        val installations = AtomicInteger()
        val resumeDownload = CountDownLatch(1)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            lateinit var verified: String
            val asset = VueltyReleaseAsset("test", "https://example.invalid", 10)
            val offer = VueltyPreviewOffer(400, "1.2.3", asset, asset, "Notes <b>plain</b>")
            scenario.onActivity { activity ->
                verified = activity.getString(R.string.preview_update_verified)
                file = File(activity.cacheDir, "update-card-proof.apk")
                activity.setContent {
                    MaterialTheme {
                        VueltyPreviewCheckCard(
                            supported = true,
                            download = { selected, checkActive, reportBytes ->
                                checkActive()
                                assertEquals(offer, selected)
                                requests.incrementAndGet()
                                reportBytes(5)
                                check(resumeDownload.await(15, TimeUnit.SECONDS))
                                checkActive()
                                requireNotNull(file).apply { writeText("fixture") }
                            },
                            install = {
                                assertEquals(file, it)
                                installations.incrementAndGet()
                                R.string.preview_update_install_permission
                            },
                        ) { offer }
                    }
                }
            }
            compose.onNodeWithTag("preview-update-check").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("preview-update-download").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Notes <b>plain</b>").assertIsDisplayed()
            assertEquals(0, requests.get())
            try {
                compose.onNodeWithTag("preview-update-download").performClick()
                val half = hasTestTag("preview-update-progress") and SemanticsMatcher.expectValue(
                    SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.5f, 0f..1f),
                )
                compose.waitUntil(10_000) { compose.onAllNodes(half).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(half).assertIsDisplayed()
                compose.onNodeWithTag("preview-update-install").assertDoesNotExist()
            } finally {
                resumeDownload.countDown()
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(verified).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, requests.get())
            assertEquals(true, file?.isFile)
            assertEquals(0, installations.get())
            compose.onNodeWithTag("preview-update-install").performClick()
            compose.runOnIdle { assertEquals(1, installations.get()) }
            assertEquals(true, file?.isFile)
        }
        assertEquals(false, file?.exists())
    }
    @Test fun cancellingADownloadRestoresTheOfferWithoutStagingOrInstalling() {
        val entered = AtomicInteger()
        val completed = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val writes = AtomicInteger()
        val installs = AtomicInteger()
        val asset = VueltyReleaseAsset("test", "https://example.invalid", 10)
        val offer = VueltyPreviewOffer(400, "1.2.3", asset, asset)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        VueltyPreviewCheckCard(
                            supported = true,
                            download = { _, checkActive, _ ->
                                val file = File(activity.cacheDir, "cancelled-preview-proof.apk")
                                try {
                                    entered.incrementAndGet()
                                    check(unblock.await(15, TimeUnit.SECONDS))
                                    checkActive()
                                    writes.incrementAndGet()
                                    file.apply { writeText("fixture") }
                                } finally {
                                    completed.countDown()
                                }
                            },
                            install = {
                                installs.incrementAndGet()
                                R.string.preview_update_installer_opened
                            },
                        ) { offer }
                    }
                }
            }
            try {
                compose.onNodeWithTag("preview-update-check").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("preview-update-download").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("preview-update-download").performClick()
                compose.waitUntil(10_000) { entered.get() == 1 }
                compose.onNodeWithTag("preview-update-cancel-download").performClick()
                compose.onNodeWithTag("preview-update-download").assertIsDisplayed()
                compose.onNodeWithTag("preview-update-install").assertDoesNotExist()
            } finally {
                unblock.countDown()
            }
            assertEquals(true, completed.await(10, TimeUnit.SECONDS))
            compose.waitForIdle()
            compose.onNodeWithTag("preview-update-install").assertDoesNotExist()
            assertEquals(0, writes.get())
            assertEquals(0, installs.get())
        }
    }

}
