package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VueltyPreviewFeedTest {
    private fun release(build: Long, runtime: VueltyPreviewRuntime = VueltyPreviewRuntime.Normal): VueltyReleaseEntry {
        val tag = runtime.tag(build)
        val base = "https://github.com/alroy214/Vuelty/releases/download/$tag/"
        val apk = runtime.apkName("0.3.0", build)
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

    @Test fun engineOffersAreExplicitAndNeverReplaceTheNormalFeed() {
        val normal = release(151)
        val ai = release(160, VueltyPreviewRuntime.Ai)
        val both = listOf(normal, ai)
        assertEquals(151L, VueltyPreviewFeed.next(both, 150)?.build)
        assertNull(VueltyPreviewFeed.next(listOf(ai), 150))
        assertEquals(VueltyPreviewRuntime.Ai, VueltyPreviewFeed.next(both, 150, VueltyPreviewRuntime.Ai)?.runtime)
        assertNull(VueltyPreviewFeed.next(both, 160, VueltyPreviewRuntime.Ai))
        assertNull(VueltyPreviewFeed.next(listOf(normal), 150, VueltyPreviewRuntime.Ai))
        assertNull(VueltyPreviewFeed.next(listOf(ai.copy(assets = normal.assets)), 150, VueltyPreviewRuntime.Ai))
        assertNull(VueltyPreviewFeed.next(listOf(ai.copy(draft = true)), 150, VueltyPreviewRuntime.Ai))
        assertNull(VueltyPreviewFeed.next(listOf(ai, ai), 150, VueltyPreviewRuntime.Ai))
        assertNull(VueltyPreviewFeed.next(listOf(normal.copy(assets = normal.assets + ai.assets[0])), 150))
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

    @Test fun installedLabelUsesActualCanonicalBuildAndRuntimeWithoutChangingOffers() {
        val official=setOf(EngineCompanionTrust.OFFICIAL_SIGNER)
        val normal=VueltyApkIdentity("com.vuelty.travel.preview", "0.3.0-preview", 1220L, official, VueltyPreviewRuntime.Normal)
        assertEquals(InstalledPreviewDisplay(1217L,VueltyPreviewRuntime.Normal), installedPreviewDisplay(normal))
        val ai=normal.copy(versionCode=1217L,runtime=VueltyPreviewRuntime.Ai)
        assertEquals(InstalledPreviewDisplay(1214L,VueltyPreviewRuntime.Ai),installedPreviewDisplay(ai))
        for (bad in listOf(normal.copy(applicationId="com.vuelty.travel"), normal.copy(versionName="0.3.0"),
            normal.copy(versionCode=3L), normal.copy(versionCode=1_000_000_003L),
            normal.copy(signerDigests=setOf("a".repeat(64))),normal.copy(signerDigests=emptySet()))) {
            assertNull(installedPreviewDisplay(bad))
        }
        // Identifying the bundle is presentation only: an AI install still gets no normal offer.
        assertNull(VueltyPreviewFeed.next(listOf(release(1217)),1214,VueltyPreviewRuntime.Ai))
    }

    private fun eligibility(flags: Int) = VueltyAutomaticPreviewEligibility(
        enabled = flags and 1 != 0,
        foreground = flags and 2 != 0,
        validatedNetwork = flags and 4 != 0,
        notificationsAllowed = flags and 8 != 0,
        updateCategoryAllowed = flags and 16 != 0,
    )

    @Test fun automaticChecksDoNotDiscoverUnlessEveryGateIsOpen() {
        for (flags in 0..31) {
            var calls = 0
            val result = automaticPreviewOffer({ eligibility(flags) }) {
                calls++
                VueltyPreviewFeed.next(listOf(release(151)), 150)
            }
            assertEquals(if (flags == 31) 1 else 0, calls)
            if (flags == 31) assertEquals(151L, result?.build) else assertNull(result)
        }
    }

    @Test fun automaticOfferIsDiscardedIfConsentOrConnectivityChangesWhileChecking() {
        for (bit in listOf(1, 2, 4, 8, 16)) {
            var flags = 31
            val result = automaticPreviewOffer({ eligibility(flags) }) {
                flags = flags xor bit
                VueltyPreviewFeed.next(listOf(release(151)), 150)
            }
            assertNull(result)
        }
    }
}
