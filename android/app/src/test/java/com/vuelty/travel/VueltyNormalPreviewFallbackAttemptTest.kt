package com.vuelty.travel

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class VueltyNormalPreviewFallbackAttemptTest {
    private val epoch = 1_800_000_000L
    private val endpoint = VueltyNormalPreviewFallbackAttempt.endpoint
    private val installed = VueltyApkIdentity("com.vuelty.travel.preview", "0.3.0-preview", 1223, setOf("a".repeat(64)))
    private val unavailable = VueltyNormalPreviewIndex.Result.Unavailable
    private val failure = normalPreviewHttpFailure(403)

    private fun payload(generated: Long = epoch, build: Long = 1221): ByteArray {
        val code = build + 3
        val tag = "main-preview-$build"
        val apk = "Vuelty-Preview-v0.3.0-build-$build.apk"
        val root = "https://github.com/alroy214/Vuelty/releases/download/$tag"
        val source = "b".repeat(40)
        val digest = "c".repeat(64)
        val sumDigest = "d".repeat(64)
        return """{"schema":1,"repository":"alroy214/Vuelty","channel":"normal","generatedAt":$generated,"source":"$source","build":$build,"version":"0.3.0","versionCode":$code,"tag":"$tag","apkName":"$apk","apkUrl":"$root/$apk","apkBytes":8499151,"apkSha256":"$digest","checksumsName":"SHA256SUMS.txt","checksumsUrl":"$root/SHA256SUMS.txt","checksumsBytes":108,"checksumsSha256":"$sumDigest"}""".encodeToByteArray()
    }

    private class FakeHttps(url: URL, val body: ByteArray, val code: Int = 200,
        val mime: String = "text/plain; charset=utf-8", val length: String? = null,
        val encoding: String? = null, val input: (() -> InputStream)? = null) : HttpsURLConnection(url) {
        var responses = 0
        var openedBody = 0
        var disconnected = false
        override fun getResponseCode(): Int { responses++; return code }
        override fun getContentType(): String = mime
        override fun getHeaderField(name: String): String? = when (name) {
            "Content-Length" -> length
            "Content-Encoding" -> encoding
            else -> null
        }
        override fun getInputStream(): InputStream { openedBody++; return input?.invoke() ?: ByteArrayInputStream(body) }
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "test-only"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    private fun attempt(open: (URL) -> HttpsURLConnection, enabled: Boolean = true,
        clock: () -> Long = { 1_000_000_000L }) =
        VueltyNormalPreviewFallbackAttempt(0, enabled, clock, { epoch }, open)

    @Test fun exactSingleMetadataFetchDoesNotAcceptRedirectOrCredentials() {
        val body = payload()
        val conn = FakeHttps(URL(endpoint), body, length = body.size.toString())
        var opened = 0
        val a = attempt({ url -> assertEquals(endpoint, url.toExternalForm()); opened++; conn })
        val result = a.fetchAfterFailure(installed, failure) { true }
        assertTrue(result is VueltyNormalPreviewIndex.Result.Newer)
        assertEquals(1, opened)
        assertEquals(1, conn.responses)
        assertEquals(1, conn.openedBody)
        assertEquals("GET", conn.requestMethod)
        assertFalse(conn.instanceFollowRedirects)
        assertFalse(conn.useCaches)
        assertEquals(10000, conn.connectTimeout)
        assertEquals(10000, conn.readTimeout)
        assertNull(conn.getRequestProperty("Authorization"))
        assertEquals("identity", conn.getRequestProperty("Accept-Encoding"))
        assertTrue(conn.disconnected)
        assertEquals(unavailable, a.fetchAfterFailure(installed, failure) { true })
        assertEquals(1, opened)
    }

    @Test fun defaultDisabledAndFailedEligibilityNeverOpenSocket() {
        val noOpen: (URL) -> HttpsURLConnection = { throw AssertionError("unexpected socket") }
        assertEquals(unavailable, VueltyNormalPreviewFallbackAttempt(0, nanoTime = { 0 }, open = noOpen)
            .fetchAfterFailure(installed, failure) { true })
        assertEquals(unavailable, attempt(noOpen).fetchAfterFailure(installed, failure) { false })
        assertEquals(unavailable, attempt(noOpen).fetchAfterFailure(installed.copy(runtime = VueltyPreviewRuntime.Ai), failure) { true })
        assertEquals(unavailable, attempt(noOpen).fetchAfterFailure(installed, normalPreviewHttpFailure(404)) { true })
        assertEquals(unavailable, attempt(noOpen).fetchAfterFailure(installed, TransferProofFailure(TransferProofPhase.PREVIEW_CONNECT, TransferProofReason.TLS)) { true })
        assertEquals(unavailable, attempt(noOpen, clock = { 25_000_000_000L }).fetchAfterFailure(installed, failure) { true })
        assertEquals(unavailable, attempt(noOpen, clock = { -1 }).fetchAfterFailure(installed, failure) { true })
    }

    @Test fun redirectsOtherHostsBadMimeEncodingAndLengthsFailClosed() {
        val body = payload()
        val rejectsBeforeBody = listOf(
            FakeHttps(URL("https://example.invalid/normal-preview-index-v1.json"), body),
            FakeHttps(URL(endpoint), body, code = 302), FakeHttps(URL(endpoint), body, code = 403),
            FakeHttps(URL(endpoint), body, code = 429), FakeHttps(URL(endpoint), body, code = 404),
            FakeHttps(URL(endpoint), body, mime = "text/html"),
            FakeHttps(URL(endpoint), body, encoding = "gzip"),
            FakeHttps(URL(endpoint), body, length = "65537"),
            FakeHttps(URL(endpoint), body, length = "0"), FakeHttps(URL(endpoint), body, length = "private"))
        for (conn in rejectsBeforeBody) {
            assertEquals(unavailable, attempt({ conn }).fetchAfterFailure(installed, failure) { true })
            assertEquals(0, conn.openedBody)
            assertTrue(conn.disconnected)
        }
        for (conn in listOf(FakeHttps(URL(endpoint), body, length = "1"),
            FakeHttps(URL(endpoint), ByteArray(65537) { 65 }),
            FakeHttps(URL(endpoint), payload(epoch - 604801)), FakeHttps(URL(endpoint), payload(build = 1219)))) {
            assertEquals(unavailable, attempt({ conn }).fetchAfterFailure(installed, failure) { true })
            assertTrue(conn.disconnected)
        }
    }

    @Test fun cancellationRevocationAndSharedDeadlineDiscardAnyLateResult() {
        var eligible = true
        val revoked = FakeHttps(URL(endpoint), payload(), input = { eligible = false; ByteArrayInputStream(payload()) })
        assertEquals(unavailable, attempt({ revoked }).fetchAfterFailure(installed, failure) { eligible })
        assertTrue(revoked.disconnected)
        var nanos = 24_000_000_000L
        val late = FakeHttps(URL(endpoint), payload(), input = { nanos = 25_000_000_000L; ByteArrayInputStream(payload()) })
        assertEquals(unavailable, attempt({ late }, clock = { nanos }).fetchAfterFailure(installed, failure) { true })
        assertEquals(1000, late.readTimeout)
        assertTrue(late.disconnected)
        val cancelled = FakeHttps(URL(endpoint), payload(), input = { throw CancellationException("discard") })
        try {
            attempt({ cancelled }).fetchAfterFailure(installed, failure) { true }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { assertTrue(cancelled.disconnected) }
    }
}
