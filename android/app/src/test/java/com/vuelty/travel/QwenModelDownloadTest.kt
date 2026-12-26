package com.vuelty.travel

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QwenModelDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun verifiedCdnRouteOnly() {
        val valid = "https://us.aws.cdn.hf.co/xet-bridge-us/model?opaque=1"
        assertEquals(valid, QwenModelDownload.permittedRedirect(valid).toString())
        for (uri in listOf(null, "http://us.aws.cdn.hf.co/xet-bridge-us/model",
            "https://us.aws.cdn.hf.co.other.test/xet-bridge-us/model",
            "https://name@us.aws.cdn.hf.co/xet-bridge-us/model",
            "https://us.aws.cdn.hf.co:444/xet-bridge-us/model",
            "https://us.aws.cdn.hf.co/xet-bridge-us/model#fragment",
        )) assertThrows(IOException::class.java) { QwenModelDownload.permittedRedirect(uri) }
    }

    @Test fun finiteDiagnosticsDoNotExposeExceptionBodiesAndPreserveCancellation() {
        val phase = TransferProofPhase.QWEN_CDN_CONNECT
        val secret = "https://example.invalid/private?secret=synthetic"
        val failures = listOf(
            java.net.UnknownHostException(secret) to TransferProofReason.DNS,
            java.net.SocketTimeoutException(secret) to TransferProofReason.TIMEOUT,
            javax.net.ssl.SSLException(secret) to TransferProofReason.TLS,
            IOException(secret) to TransferProofReason.IO,
            SecurityException(secret) to TransferProofReason.SECURITY,
            IllegalArgumentException(secret) to TransferProofReason.INVALID,
            IllegalStateException(secret) to TransferProofReason.STATE,
        )
        failures.forEach { (error, reason) ->
            val failure = transferFailure(phase, error)
            assertEquals(phase, failure.phase)
            assertEquals(reason, failure.reason)
            assertEquals("phase=QWEN_CDN_CONNECT reason=$reason", transferProofLine(failure))
            assertEquals(null, failure.cause)
        }
        val known = httpTransferFailure(TransferProofPhase.PREVIEW_HTTP, 429)
        assertEquals(TransferProofReason.HTTP_RATE_LIMIT, known.reason)
        assertEquals(TransferProofReason.HTTP_AUTH, httpTransferFailure(TransferProofPhase.QWEN_ORIGIN_HTTP, 403).reason)
        assertEquals(TransferProofReason.HTTP_NOT_FOUND, httpTransferFailure(TransferProofPhase.QWEN_CDN_HTTP, 404).reason)
        assertEquals(TransferProofReason.HTTP_SERVER, httpTransferFailure(TransferProofPhase.PREVIEW_HTTP, 502).reason)
        assertEquals(TransferProofReason.HTTP_OTHER, httpTransferFailure(TransferProofPhase.PREVIEW_HTTP, 400).reason)
        assertEquals(known, transferFailure(TransferProofPhase.PREVIEW_IDENTITY, known))
        val cancelled = java.util.concurrent.CancellationException(secret)
        assertEquals(cancelled, assertThrows(java.util.concurrent.CancellationException::class.java) {
            transferFailure(phase, cancelled)
        })
    }

    @Test fun storagePhasesDistinguishReadVerificationAndPublishWithoutChangingIntegrity() {
        val spec = ModelSpec(3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val model = ModelStore(folder.root, spec, QwenModelDownload.fileName)
        val phases = mutableListOf<TransferProofPhase>()
        model.installObserved("abc".byteInputStream(), {}, {}) { phases += it }
        assertEquals(TransferProofPhase.QWEN_PUBLISH, phases.last())
        assertEquals("abc", model.installed.readText())
        phases.clear()
        val bad = assertThrows(IllegalArgumentException::class.java) {
            model.installObserved("abd".byteInputStream(), {}, {}) { phases += it }
        }
        assertEquals(TransferProofPhase.QWEN_VERIFY, phases.last())
        assertEquals(TransferProofReason.INVALID, transferFailure(phases.last(), bad).reason)
        assertEquals("abc", model.installed.readText())
        phases.clear()
        val brokenInput = object : java.io.InputStream() {
            override fun read(): Int = throw IOException("synthetic private path")
        }
        assertThrows(IOException::class.java) {
            model.installObserved(brokenInput, {}, {}) { phases += it }
        }
        assertEquals(TransferProofPhase.QWEN_BODY_READ, phases.last())
        assertEquals("abc", model.installed.readText())
        assertEquals(listOf(model.installed.name), folder.root.list()?.toList())
    }

    @Test fun verifiedForUseRejectsSameSizeCorruptionAndHonorsCancellation() {
        val spec = ModelSpec(3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val qwen = ModelStore(folder.root, spec, QwenModelDownload.fileName)
        assertThrows(IllegalStateException::class.java) { qwen.verifiedForUse() }
        qwen.install("abc".byteInputStream())
        assertEquals(qwen.installed, qwen.verifiedForUse())
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            qwen.verifiedForUse { throw java.util.concurrent.CancellationException() }
        }
        qwen.installed.writeText("abd")
        assertEquals(true, qwen.available())
        assertThrows(IllegalStateException::class.java) { qwen.verifiedForUse() }
    }

    @Test fun modelSlotsAreSeparateAndUnverifiedBytesAreNotSaved() {
        val privateDir = folder.root
        val gemma = ModelStore(privateDir)
        val qwen = QwenModelDownload.storeIn(privateDir)
        gemma.installed.writeText("sentinel")
        assertThrows(IllegalArgumentException::class.java) { qwen.install(byteArrayOf(1, 2, 3).inputStream()) }
        assertEquals("sentinel", gemma.installed.readText())
        assertEquals(false, qwen.available())
        assertEquals(listOf(gemma.installed.name), privateDir.list()?.toList())
    }
}
