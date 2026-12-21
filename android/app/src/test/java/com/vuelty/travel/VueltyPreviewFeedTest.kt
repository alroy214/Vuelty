package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VueltyPreviewFeedTest {
    private fun release(build: Long): VueltyReleaseEntry {
        val tag = "main-preview-$build"
        val base = "https://github.com/alroy214/Vuelty/releases/download/$tag/"
        val apk = "Vuelty-Preview-v0.3.0-build-$build.apk"
        return VueltyReleaseEntry(
            tag, false, true,
            listOf(VueltyReleaseAsset(apk, base + apk, 19_500_000), VueltyReleaseAsset("SHA256SUMS.txt", base + "SHA256SUMS.txt", 120)),
        )
    }

    @Test fun picksOnlyANewerMainPreview() {
        val old = release(141)
        val current = release(142)
        val draft = release(143).copy(draft = true)
        val stable = release(144).copy(prerelease = false)
        val pullRequest = release(145).copy(tag = "pr-209-preview-145")
        assertEquals(142L, VueltyPreviewFeed.next(listOf(draft, stable, old, current, pullRequest), 141)?.build)
        assertNull(VueltyPreviewFeed.next(listOf(old, current, draft, stable, pullRequest), 142))
    }

    @Test fun rejectsAnAmbiguousOrSubstitutedDownload() {
        val current = release(142)
        assertNull(VueltyPreviewFeed.next(listOf(current, current), 141))
        assertNull(VueltyPreviewFeed.next(listOf(current.copy(assets = current.assets.take(1))), 141))
        val wrongUrl = current.assets[0].copy(downloadUrl = current.assets[0].downloadUrl + "?download=1")
        assertNull(VueltyPreviewFeed.next(listOf(current.copy(assets = listOf(wrongUrl, current.assets[1]))), 141))
        assertNull(VueltyPreviewFeed.next(listOf(current.copy(assets = release(143).assets)), 141))
        assertNull(VueltyPreviewFeed.next(listOf(current.copy(assets = current.assets + current.assets[0])), 141))
    }
}
