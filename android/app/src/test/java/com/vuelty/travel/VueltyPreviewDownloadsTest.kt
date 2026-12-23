package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class VueltyPreviewDownloadsTest {
    private val prefix = "https://github.com/alroy214/Vuelty/releases/download/main-preview-309/"
    private val apk = VueltyReleaseAsset(
        "Vuelty-Preview-v0.3.0-build-309.apk", prefix + "Vuelty-Preview-v0.3.0-build-309.apk", 1024,
    )
    private val manifest = VueltyReleaseAsset("SHA256SUMS.txt", prefix + "SHA256SUMS.txt", 128)
    private val offer = VueltyPreviewOffer(309, "0.3.0", apk, manifest)

    @Test fun acceptsOnlyTheExactMainPreviewAssetAtTheCanonicalOrigin() {
        assertEquals(apk.downloadUrl, VueltyPreviewDownloads.startUri(offer, apk).toString())
        assertEquals(manifest.downloadUrl, VueltyPreviewDownloads.startUri(offer, manifest).toString())
        val wrongRepo = apk.copy(downloadUrl = apk.downloadUrl.replace("/alroy214/", "/other/"))
        val tooBig = manifest.copy(size = 8193)
        assertThrows(IllegalArgumentException::class.java) {
            VueltyPreviewDownloads.startUri(offer.copy(apk = wrongRepo), wrongRepo)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VueltyPreviewDownloads.startUri(offer.copy(checksums = tooBig), tooBig)
        }
    }

    @Test fun aiAssetsCannotSubstituteNormalAssetsOrUseAnotherTag() {
        val runtime = VueltyPreviewRuntime.Ai
        val base = "https://github.com/alroy214/Vuelty/releases/download/" + runtime.tag(310) + "/"
        val name = runtime.apkName("0.3.0", 310)
        val asset = VueltyReleaseAsset(name, base + name, 4096)
        val checksum = VueltyReleaseAsset("SHA256SUMS.txt", base + "SHA256SUMS.txt", 128)
        val ai = VueltyPreviewOffer(310, "0.3.0", asset, checksum, runtime = runtime)
        assertEquals(asset.downloadUrl, VueltyPreviewDownloads.startUri(ai, asset).toString())
        assertEquals(checksum.downloadUrl, VueltyPreviewDownloads.startUri(ai, checksum).toString())
        assertThrows(IllegalArgumentException::class.java) {
            VueltyPreviewDownloads.startUri(ai.copy(runtime = VueltyPreviewRuntime.Normal), asset)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VueltyPreviewDownloads.startUri(ai.copy(checksums = manifest), manifest)
        }
    }

    @Test fun permitsOnlyAReleaseAssetRedirectOnTheExactHttpsHost() {
        val host = "release-assets.githubusercontent.com"
        val path = "/github-production-release-asset-2e65be/123/example?opaque=example"
        assertEquals("https://$host$path", VueltyPreviewDownloads.assetRedirect("https://$host$path").toString())
        val slashPath = "/github-production-release-asset/123/example?opaque=example"
        assertEquals(
            "https://$host$slashPath",
            VueltyPreviewDownloads.assetRedirect("https://$host$slashPath").toString(),
        )
        listOf(
            "http://$host$slashPath", "https://$host.evil.example$slashPath", "https://evil.example@$host$slashPath",
            "https://$host:443$slashPath", "https://$host$slashPath#fragment", "https://$host/github-production-release-asset/",
            "https://$host/github-production-release-asset", "https://$host/github-production-release-assets/123/example",
            "https://$host/github-production-release-asset%2F123/example", "https://$host/github-production-release-asset/../example",
            "https://$host/github-production-release-asset/123/%2e%2e", "https://$host/github-production-release-asset//example",
            "http://$host$path", "https://$host.evil.example$path", "https://$host@evil.example$path",
            "https://evil.example@$host$path", "https://$host:8443$path", "//$host$path",
            "https://$host$path#fragment", "https://$host/not-a-release", "https://$host",
        ).forEach { assertNull(VueltyPreviewDownloads.assetRedirect(it)) }
    }
}
