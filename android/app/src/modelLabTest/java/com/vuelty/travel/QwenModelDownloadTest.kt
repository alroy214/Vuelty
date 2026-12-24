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

    @Test fun diagnosticsReportFixedStageAndStatusButNeverExceptionText() {
        val reports = mutableListOf<String>()
        val diagnostic = QwenDownloadDiagnostic().apply {
            stage = QwenDownloadStage.CDN_RESPONSE
            status = 503
        }
        val original = java.net.SocketTimeoutException("opaque synthetic URL or path")
        val thrown = assertThrows(java.net.SocketTimeoutException::class.java) {
            diagnostic.run({ reports.add(it) }) { throw original }
        }
        assertEquals(original, thrown)
        assertEquals(listOf("stage=CDN_RESPONSE status=503 kind=TIMEOUT"), reports)
    }

    @Test fun diagnosticsPreserveCancellationAndSuccessWithoutFailureLog() {
        val reports = mutableListOf<String>()
        val diagnostic = QwenDownloadDiagnostic()
        diagnostic.run({ reports.add(it) }) { }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            diagnostic.run({ reports.add(it) }) { throw java.util.concurrent.CancellationException() }
        }
        assertEquals(emptyList<String>(), reports)
        diagnostic.status = -1
        assertThrows(IOException::class.java) {
            diagnostic.run({ reports.add(it) }) { throw IOException("synthetic private detail") }
        }
        assertEquals(listOf("stage=STORAGE status=NONE kind=IO"), reports)
    }
}
