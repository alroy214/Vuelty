package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VueltyNormalAtomCandidatesTest {
    private val repo = "https://github.com/alroy214/Vuelty/releases"
    private fun entry(tag: String, title: String) = """
        <entry><id>tag:github.com,2008:Repository/1489374075/$tag</id>
        <updated>2026-12-26T09:25:12+02:00</updated>
        <link rel="alternate" type="text/html" href="$repo/tag/$tag"/>
        <title>$title</title><content type="html">&lt;p&gt;Official modern Vuelty Preview.&lt;/p&gt;</content>
        <author><name>github-actions[bot]</name></author></entry>
    """.trimIndent()
    private fun feed(vararg entries: String) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:media="http://search.yahoo.com/mrss/">
        <id>tag:github.com,2008:$repo</id>
        <link type="text/html" rel="alternate" href="$repo"/>
        <link type="application/atom+xml" rel="self" href="$repo.atom"/>
        <title>Release notes from Vuelty</title>
        <updated>2026-12-26T08:43:31+02:00</updated>
        ${entries.joinToString("\n")}
        </feed>
    """.trimIndent().trimStart()
    private val normal = entry("main-preview-1221", "Vuelty Preview 0.3.0 (1221, normal)")
    private fun parse(xml: String, installed: Long = 1220) = VueltyNormalAtomCandidates.parse(installed, xml.encodeToByteArray())

    @Test fun actualPublicShapeAcceptsExactNewerNormalOnly() {
        val ai = entry("main-preview-ai-9999", "Vuelty Preview 0.3.0 (9999, ai)")
        val engine = entry("engine-preview-2", "Vuelty optional engine Preview 2")
        val older = entry("main-preview-1219", "Vuelty Preview 0.3.0 (1219, normal)")
        val result = parse(feed(ai, engine, older, normal))
        assertEquals(1221L, result?.candidate?.build)
        assertEquals("0.3.0", result?.candidate?.version)
        assertEquals("Vuelty-Preview-v0.3.0-build-1221.apk", result?.candidate?.apkName)
        assertEquals(repo + "/download/main-preview-1221/", result?.candidate?.assetRoot)
        assertEquals(VueltyNormalAtomCandidates.Feed(null), parse(feed(ai, engine, normal), 1221)); assertNull(parse(feed(ai, engine), 1221))
    }
    @Test fun malformedDuplicateMismatchedWrongRepoAreRejected() {
        assertNull(parse(feed(normal, normal)))
        assertNull(parse(feed(normal.replace("(1221, normal)", "(1222, normal)"))))
        assertNull(parse(feed(normal.replace("Repository/1489374075", "Repository/999"))))
        assertNull(parse(feed(normal.replace(repo + "/tag/", "https://evil.invalid/tag/"))))
        assertNull(parse(feed(normal.replace("(1221, normal)", "(1221, ai)"))))
        assertNull(parse(feed(normal).replace("/releases.atom", "/other.atom")))
    }
    @Test fun xmlAttacksAndBoundsFailClosed() {
        val attack = "<!DOCTYPE feed [<!ENTITY xxe SYSTEM 'file:///secret'>]>"
        assertNull(parse(feed(normal).replace("<feed", attack + "<feed")))
        assertNull(parse(feed(normal).replace("Official modern", "&xxe;")))
        assertNull(parse(feed(normal).replace("<entry>", "<entry>" + "<x>".repeat(17) + "</x>".repeat(17))))
        assertNull(parse(feed(normal).replace("Official modern", "x".repeat(70_000))))
        assertNull(parse(feed(*Array(21) { normal })))
        assertNull(parse(feed(normal).replace("http://www.w3.org/2005/Atom", "http://evil.invalid")))
    }
    @Test fun candidateEligibilityIsNormalManualAuthorizationFailureOnly() {
        val signer = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa"
        val installed = VueltyApkIdentity("com.vuelty.travel.preview", "0.3.0-preview", 1223, setOf(signer))
        fun eligible(code: Int, identity: VueltyApkIdentity = installed, runtime: VueltyPreviewRuntime = VueltyPreviewRuntime.Normal) =
            VueltyPreviewDiscovery.atomEligible(identity, runtime, code)
        assertEquals(true, eligible(401))
        assertEquals(true, eligible(403))
        for (code in listOf(200, 302, 404, 429, 500)) assertEquals(false, eligible(code))
        assertEquals(false, eligible(403, runtime = VueltyPreviewRuntime.Ai))
        assertEquals(false, eligible(403, installed.copy(runtime = VueltyPreviewRuntime.Ai)))
        assertEquals(false, eligible(403, installed.copy(signerDigests = setOf("0".repeat(64)))))
    }
    @Test fun candidateHasExactAssetUrlsAndPrimaryStillRejectsUnknownLengths() {
        val candidate = requireNotNull(parse(feed(normal))?.candidate)
        val offer = VueltyPreviewDiscovery.atomOffer(candidate)
        assertEquals(true, offer.atomCandidate)
        assertEquals(0L, offer.apk.size)
        assertEquals(0L, offer.checksums.size)
        assertEquals(candidate.assetRoot + candidate.apkName, VueltyPreviewDownloads.startUri(offer, offer.apk).toString())
        assertEquals(candidate.assetRoot + "SHA256SUMS.txt", VueltyPreviewDownloads.startUri(offer, offer.checksums).toString())
        val primary = offer.copy(atomCandidate = false)
        assertEquals(true, runCatching { VueltyPreviewDownloads.startUri(primary, primary.apk) }.isFailure)
        val forged = offer.copy(apk = offer.apk.copy(downloadUrl = "https://evil.invalid/file.apk"))
        assertEquals(true, runCatching { VueltyPreviewDownloads.startUri(forged, forged.apk) }.isFailure)
        assertNull(VueltyPreviewDownloads.assetRedirect("https://evil.invalid/github-production-release-asset-123/file"))
        assertNull(VueltyPreviewDownloads.assetRedirect("http://release-assets.githubusercontent.com/github-production-release-asset-123/file"))
        assertEquals("https://release-assets.githubusercontent.com/github-production-release-asset-123/file", VueltyPreviewDownloads.assetRedirect("https://release-assets.githubusercontent.com/github-production-release-asset-123/file").toString())
    }
}
