package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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

    @Test fun automaticCheckboxIsExplicitPersistentAndDoesNotRequestPermission() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var previous = false
            var permission = 0
            scenario.onActivity { activity ->
                previous = VueltyAutomaticUpdates.enabled(activity)
                VueltyAutomaticUpdates.setEnabled(activity, false)
                permission = activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                activity.setContent { MaterialTheme { AutomaticUpdateCheckbox() } }
            }
            val checkbox = compose.onNode(hasTestTag("automatic-update-check") and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            try {
                checkbox.assertIsDisplayed().assertIsOff().performClick()
                checkbox.assertIsOn()
                scenario.onActivity { activity ->
                    assertEquals(true, VueltyAutomaticUpdates.enabled(activity))
                    assertEquals(permission, activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
                    val manager = activity.getSystemService(android.app.NotificationManager::class.java)
                    assertEquals(activity.getString(R.string.system_updates_category),
                        manager?.getNotificationChannel(VueltyAutomaticUpdates.channelId)?.name?.toString())
                }
                scenario.recreate()
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { AutomaticUpdateCheckbox() } }
                }
                checkbox.assertIsOn().performClick()
                checkbox.assertIsOff()
                scenario.onActivity { activity ->
                    assertEquals(false, VueltyAutomaticUpdates.enabled(activity))
                    assertEquals(permission, activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
                }
            } finally {
                scenario.onActivity { VueltyAutomaticUpdates.setEnabled(it, previous) }
            }
        }
    }

    @Test fun explicitAiCardDoesNotCheckOrDownloadBeforeUserTaps() {
        val checks = AtomicInteger()
        val downloads = AtomicInteger()
        val asset = VueltyReleaseAsset("fixture", "https://example.invalid", 8_000_000)
        val offer = VueltyPreviewOffer(400, "1.2.3", asset, asset, runtime = VueltyPreviewRuntime.Ai)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent { MaterialTheme {
                    VueltyPreviewCheckCard(supported = true, explicitEngineInstall = true,
                        download = { _, _, _ -> downloads.incrementAndGet(); error("Unexpected download") }) {
                        checks.incrementAndGet()
                        offer
                    }
                } }
            }
            compose.onNodeWithTag("preview-update-check").assertIsDisplayed()
            compose.onNodeWithTag("automatic-update-check").assertDoesNotExist()
            assertEquals(0, checks.get())
            assertEquals(0, downloads.get())
            compose.onNodeWithTag("preview-update-check").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("preview-update-download").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, checks.get())
            assertEquals(0, downloads.get())
        }
    }

    @Test fun failedDownloadShowsFixedStageWithoutExceptionDetailOrInstaller() {
        val asset = VueltyReleaseAsset("fixture", "https://example.invalid", 10)
        val offer = VueltyPreviewOffer(400, "1.2.3", asset, asset)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { MaterialTheme {
                VueltyPreviewCheckCard(supported = true, download = { _, _, _ ->
                    throw VueltyUpdateFailure(VueltyUpdateStage.ChecksumRedirect, java.io.IOException("private URL"))
                }, install = { error("Unverified APK must not reach installer") }) { offer }
            } } }
            compose.onNodeWithTag("preview-update-check").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("preview-update-download").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("preview-update-download").performClick()
            lateinit var message: String
            scenario.onActivity { message = it.getString(R.string.preview_update_checksum_fetch_failed) }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(message).assertIsDisplayed()
            compose.onNodeWithText("CHECKSUM_REDIRECT", substring = true).assertDoesNotExist()
            compose.onNodeWithTag("preview-update-copy-details").performClick()
            scenario.onActivity { activity ->
                val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
                assertEquals("CHECKSUM_REDIRECT", clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
            }
            compose.onNodeWithText("private URL", substring = true).assertDoesNotExist()
            compose.onNodeWithTag("preview-update-install").assertDoesNotExist()
        }
    }

    @Test fun installerHandoffCanBeRetriedWithTheSameVerifiedFileAfterCancel() {
        val requests = AtomicInteger()
        val installerOpens = AtomicInteger()
        var fixture: File? = null
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                val asset = VueltyReleaseAsset("test", "https://example.invalid", 10)
                val offer = VueltyPreviewOffer(400, "1.2.3", asset, asset)
                scenario.onActivity { activity ->
                    val apk = File(activity.cacheDir, "update-card-handoff-retry-proof.apk")
                    fixture = apk
                    activity.setContent {
                        MaterialTheme {
                            VueltyPreviewCheckCard(
                                supported = true,
                                download = { _, checkActive, _ ->
                                    checkActive()
                                    requests.incrementAndGet()
                                    apk.apply { writeText("fixture") }
                                },
                                install = {
                                    assertEquals(apk, it)
                                    assertEquals(true, it.isFile)
                                    installerOpens.incrementAndGet()
                                    R.string.preview_update_installer_opened
                                },
                            ) { offer }
                        }
                    }
                }
                compose.onNodeWithTag("preview-update-check").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("preview-update-download").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("preview-update-download").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("preview-update-install").fetchSemanticsNodes().isNotEmpty()
                }
                val install = compose.onNodeWithTag("preview-update-install")
                assertEquals(0, installerOpens.get())
                install.performClick()
                assertEquals(1, installerOpens.get())
                install.assertIsDisplayed().performClick()
                assertEquals(2, installerOpens.get())
                assertEquals(1, requests.get())
            }
            // Closing our screen must not invalidate a handed-off content URI.
            assertEquals(true, fixture?.isFile)
        } finally {
            fixture?.delete()
        }
    }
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
            lateinit var permissionMessage: String
            val asset = VueltyReleaseAsset("test", "https://example.invalid", 10)
            val offer = VueltyPreviewOffer(400, "1.2.3", asset, asset, "Notes <b>plain</b>")
            scenario.onActivity { activity ->
                verified = activity.getString(R.string.preview_update_verified)
                permissionMessage = activity.getString(R.string.preview_update_install_permission)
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
            compose.waitUntil(10_000) { compose.onAllNodesWithText(permissionMessage).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(permissionMessage).assertIsDisplayed()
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
                android.util.Log.i("VueltyUpdaterQa","WAIT_OFFER_START")
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("preview-update-download").fetchSemanticsNodes().isNotEmpty()
                }
                android.util.Log.i("VueltyUpdaterQa","WAIT_OFFER_DONE")
                compose.onNodeWithTag("preview-update-download").performClick()
                android.util.Log.i("VueltyUpdaterQa","WAIT_TRANSFER_START")
                compose.waitUntil(10_000) { entered.get() == 1 }
                android.util.Log.i("VueltyUpdaterQa","WAIT_TRANSFER_DONE")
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


    @Test fun startedDownloadSurvivesSettingsAndActivityRecreationWithoutInstalling() {
        val requests = AtomicInteger()
        val installs = AtomicInteger()
        val finishDownload = CountDownLatch(1)
        val settingsOpen = mutableStateOf(true)
        val asset = VueltyReleaseAsset("test", "https://example.invalid", 10)
        val offer = VueltyPreviewOffer(400, "1.2.3", asset, asset)
        var staged: File? = null
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                staged = File(activity.cacheDir, "hosted-preview-proof.apk")
            }
            fun mount() = scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        VueltyPreviewUpdateHost {
                            if (settingsOpen.value) {
                                VueltyPreviewCheckCard(supported = true, download = { selected, checkActive, progress ->
                                    checkActive()
                                    assertEquals(offer, selected)
                                    requests.incrementAndGet()
                                    progress(5)
                                    check(finishDownload.await(30, TimeUnit.SECONDS))
                                    checkActive()
                                    requireNotNull(staged).apply { writeText("fixture") }
                                }, install = {
                                    installs.incrementAndGet()
                                    R.string.preview_update_install_permission
                                }) { offer }
                            }
                        }
                    }
                }
            }
            mount()
            fun awaitTag(tag: String) {
                compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            }
            try {
                compose.onNodeWithTag("preview-update-check").performClick()
                awaitTag("preview-update-download")
                compose.onNodeWithTag("preview-update-download").performClick()
                awaitTag("preview-update-progress")
                compose.waitUntil(10_000) { requests.get() == 1 }
                compose.runOnIdle { settingsOpen.value = false }
                compose.onNodeWithTag("preview-update-card").assertDoesNotExist()
                compose.runOnIdle { settingsOpen.value = true }
                awaitTag("preview-update-progress")
                scenario.recreate()
                mount()
                awaitTag("preview-update-progress")
                compose.onNodeWithTag("preview-update-install").assertDoesNotExist()
                compose.onNodeWithTag("preview-update-download").assertDoesNotExist()
                assertEquals(1, requests.get())
            } finally {
                finishDownload.countDown()
            }
            awaitTag("preview-update-install")
            assertEquals(1, requests.get())
            assertEquals(0, installs.get())
            assertEquals(true, staged?.isFile)
        }
        assertEquals(false, staged?.exists())
    }

}
