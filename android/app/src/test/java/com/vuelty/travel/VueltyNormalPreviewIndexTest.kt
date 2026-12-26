package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class VueltyNormalPreviewIndexTest {
    private val now = 1_800_000_000L
    private val signer = "a".repeat(64)
    private val apkSha = "b".repeat(64)
    private val sumSha = "c".repeat(64)
    private val installed = VueltyApkIdentity("com.vuelty.travel.preview", "0.3.0-preview", 1223, setOf(signer))
    private val candidate = installed.copy(versionCode = 1224)
    private val unavailable = VueltyNormalPreviewIndex.Result.Unavailable

    private fun row(build: Long = 1221, generatedAt: Long = now): String {
        val versionCode = build + 3
        val tag = "main-preview-$build"
        val name = "Vuelty-Preview-v0.3.0-build-$build.apk"
        val root = "https://github.com/alroy214/Vuelty/releases/download/$tag"
        val source = "d".repeat(40)
        return """{"schema":1,"repository":"alroy214/Vuelty","channel":"normal","generatedAt":$generatedAt,"source":"$source","build":$build,"version":"0.3.0","versionCode":$versionCode,"tag":"$tag","apkName":"$name","apkUrl":"$root/$name","apkBytes":8499151,"apkSha256":"$apkSha","checksumsName":"SHA256SUMS.txt","checksumsUrl":"$root/SHA256SUMS.txt","checksumsBytes":108,"checksumsSha256":"$sumSha"}"""
    }
    private fun parse(text: String?, identity: VueltyApkIdentity = installed) =
        VueltyNormalPreviewIndex.parse(identity, text?.encodeToByteArray(), now)

    @Test fun exactNormalHttpEvidenceDoesNotExposeHeadersOrChangeOtherScopes() {
        fun reason(code: Int, remaining: String? = null) = normalPreviewHttpFailure(code, remaining).reason
        assertEquals(TransferProofReason.HTTP_UNAUTHORIZED, reason(401))
        assertEquals(TransferProofReason.HTTP_FORBIDDEN, reason(403))
        assertEquals(TransferProofReason.HTTP_QUOTA_EXHAUSTED, reason(403, "0"))
        for (raw in listOf("00", "0\n", "-0", "", "private/token", "1"))
            assertEquals(TransferProofReason.HTTP_FORBIDDEN, reason(403, raw))
        assertEquals(TransferProofReason.HTTP_RATE_LIMIT, reason(429, "private"))
        assertEquals(TransferProofReason.HTTP_AUTH, httpTransferFailure(TransferProofPhase.QWEN_ORIGIN_HTTP, 403).reason)
        assertEquals("phase=PREVIEW_HTTP reason=HTTP_FORBIDDEN", transferProofLine(normalPreviewHttpFailure(403, "private")))
    }

    @Test fun onlyFiniteNormalFailuresCanOfferFutureFallback() {
        for (code in listOf(401, 403, 429)) assertTrue(VueltyNormalPreviewIndex.eligibleFailure(installed, normalPreviewHttpFailure(code)))
        for (code in listOf(200, 302, 404, 500)) assertFalse(VueltyNormalPreviewIndex.eligibleFailure(installed, normalPreviewHttpFailure(code)))
        for (reason in listOf(TransferProofReason.DNS, TransferProofReason.IO, TransferProofReason.TIMEOUT))
            assertTrue(VueltyNormalPreviewIndex.eligibleFailure(installed, TransferProofFailure(TransferProofPhase.PREVIEW_CONNECT, reason)))
        for (phase in listOf(TransferProofPhase.PREVIEW_JSON, TransferProofPhase.PREVIEW_MIME, TransferProofPhase.PREVIEW_IDENTITY))
            assertFalse(VueltyNormalPreviewIndex.eligibleFailure(installed, TransferProofFailure(phase, TransferProofReason.IO)))
        assertFalse(VueltyNormalPreviewIndex.eligibleFailure(installed, TransferProofFailure(TransferProofPhase.PREVIEW_CONNECT, TransferProofReason.TLS)))
        assertFalse(VueltyNormalPreviewIndex.eligibleFailure(installed, TransferProofFailure(TransferProofPhase.PREVIEW_BODY, TransferProofReason.IO)))
        assertTrue(VueltyNormalPreviewIndex.eligibleFailure(installed, TransferProofFailure(TransferProofPhase.PREVIEW_BODY, TransferProofReason.TIMEOUT)))
        assertFalse(VueltyNormalPreviewIndex.eligibleFailure(installed.copy(runtime = VueltyPreviewRuntime.Ai), normalPreviewHttpFailure(403)))
    }

    @Test fun exactCanonicalFreshIndexUsesExistingOfferPolicy() {
        val fresh = parse(row()) as VueltyNormalPreviewIndex.Result.Newer
        assertEquals(1221L, fresh.receipt.offer.build)
        assertEquals(apkSha, fresh.receipt.apkDigest)
        assertEquals(sumSha, fresh.receipt.checksumAssetDigest)
        assertEquals(fresh, parse(row() + "\n"))
        assertEquals(VueltyNormalPreviewIndex.Result.Current, parse(row(build = 1220)))
        assertEquals(unavailable, parse(row(build = 1219)))
        assertEquals(unavailable, parse(row(build = 1220), installed.copy(versionName = "0.3.1-preview")))
        assertEquals(unavailable, parse(null))
        assertEquals(unavailable, parse(row(generatedAt = now - 604801)))
        assertEquals(unavailable, parse(row(generatedAt = now + 301)))
        assertEquals(unavailable, parse(row(), installed.copy(signerDigests = emptySet())))
        assertEquals(unavailable, parse(row(), installed.copy(runtime = VueltyPreviewRuntime.Ai)))
    }

    @Test fun rejectAmbiguousMalformedOrTamperedIndex() {
        val good = row()
        val invalid = listOf(
            good.replace("\"schema\":1", "\"schema\":\"1\""),
            good.replace("\"schema\":1", "\"schema\":1,\"schema\":1"),
            good.replace("\"schema\":1", "\"unexpected\":1"),
            good.replace("alroy214/Vuelty", "someone/Vuelty"),
            good.replace("\"channel\":\"normal\"", "\"channel\":\"ai\""),
            good.replace("\"versionCode\":1224", "\"versionCode\":1225"),
            good.replace("main-preview-1221", "main-preview-ai-1221"),
            good.replace("https://github.com", "https://example.invalid"),
            good.replace("https://github.com", "http://github.com"),
            good.replace("8499151", "134217729"),
            good.replace("\"checksumsBytes\":108", "\"checksumsBytes\":8193"),
            good.replace(apkSha, sumSha),
            good.replace(apkSha, "z".repeat(64)),
            good.replace("\"source\":\"", "\"source\":\"x"),
            good.replace("\"schema\":1", "\"schema\": 1"),
            good + "\n\n", good + "x", "x".repeat(65537))
        for (bad in invalid) assertEquals(unavailable, parse(bad))
        assertEquals(unavailable, VueltyNormalPreviewIndex.parse(installed, byteArrayOf(0xC0.toByte()), now))
    }

    @Test fun resolvedFallbackRetainsExactDownloadReceiptAndUnavailableStillThrows() {
        val failure = normalPreviewHttpFailure(403)
        val fresh = parse(row()) as VueltyNormalPreviewIndex.Result.Newer
        val existing = fresh.receipt.offer
        val bytes = (apkSha + " ".repeat(2) + existing.apk.name + "\n").encodeToByteArray()
        val measured = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val fallback = fresh.copy(receipt = fresh.receipt.copy(checksumAssetDigest = measured))
        val resolved = VueltyPreviewDiscovery.resolveFallbackResult(failure, fallback)!!
        assertEquals(VueltyPreviewFallbackIntegrity(apkSha, measured), resolved.fallbackIntegrity)
        assertEquals(apkSha, VueltyPreviewDownloads.checksumForOffer(existing, bytes)) // Primary unchanged.
        assertEquals(apkSha, VueltyPreviewDownloads.checksumForOffer(resolved, bytes))
        assertNull(VueltyPreviewDownloads.checksumForOffer(resolved.copy(fallbackIntegrity = VueltyPreviewFallbackIntegrity(apkSha, sumSha)), bytes))
        assertNull(VueltyPreviewDownloads.checksumForOffer(resolved.copy(fallbackIntegrity = VueltyPreviewFallbackIntegrity(sumSha, measured)), bytes))
        assertNull(VueltyPreviewDiscovery.resolveFallbackResult(failure, VueltyNormalPreviewIndex.Result.Current))
        try {
            VueltyPreviewDiscovery.resolveFallbackResult(failure, unavailable)
            fail("Unavailable is not current")
        } catch (observed: TransferProofFailure) { assertSame(failure, observed) }
    }

    @Test fun indexNeverSubstitutesForConsentChecksumOrAndroidIdentity() {
        val receipt = (parse(row()) as VueltyNormalPreviewIndex.Result.Newer).receipt
        val checksumLine = apkSha + " ".repeat(2) + receipt.offer.apk.name + "\n"
        fun matches(approved: Boolean = true, apk: String = apkSha, sum: String = sumSha,
            line: String = checksumLine, identity: VueltyApkIdentity = candidate) =
            VueltyNormalPreviewIndex.matchesDownloaded(receipt, installed, identity, approved, apk, sum, line)
        assertTrue(matches())
        assertFalse(matches(approved = false))
        assertFalse(matches(apk = sumSha))
        assertFalse(matches(sum = apkSha))
        assertFalse(matches(line = sumSha + " ".repeat(2) + receipt.offer.apk.name))
        assertFalse(matches(line = apkSha + " " + receipt.offer.apk.name + "\n"))
        assertFalse(matches(identity = candidate.copy(applicationId = "other.package")))
        assertFalse(matches(identity = candidate.copy(runtime = VueltyPreviewRuntime.Ai)))
        assertFalse(matches(identity = candidate.copy(versionCode = 1223)))
        assertFalse(matches(identity = candidate.copy(signerDigests = setOf("e".repeat(64)))))
    }
}
