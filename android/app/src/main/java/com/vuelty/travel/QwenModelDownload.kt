package com.vuelty.travel

import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Fixed, anonymous artifact transport for the optional lab. Not called automatically. */
internal object QwenModelDownload {
    const val fileName = "qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm"
    private const val revision = "6aa2daf8aba4aa456797fb8040b36a3948bcfda7"
    const val source = "https://huggingface.co/litert-community/Qwen3-0.6B-int4/resolve/$revision/$fileName"
    const val modelBytes = 347_251_840L
    private val spec = ModelSpec(
        modelBytes,
        "2df6821ec12702dafd33915e7a1a1adc7c4b053f3672fd9555dfaf3a114c4139",
    )

    fun storeIn(privateDir: File): ModelStore = ModelStore(privateDir, spec, fileName)

    // For a future explicit start, immediately before constructing the native
    // engine; this never starts inference or touches network/storage at startup.
    suspend fun verifiedForInference(privateDir: File): File = withContext(Dispatchers.IO) {
        val running = currentCoroutineContext()
        storeIn(privateDir).verifiedForUse { running.ensureActive() }
    }

    internal fun permittedRedirect(location: String?): URI {
        val uri = try {
            URI(requireNotNull(location))
        } catch (_: Exception) {
            throw IOException("Model source returned an invalid redirect")
        }
        if (uri.scheme != "https" || uri.host != "us.aws.cdn.hf.co" ||
            uri.rawUserInfo != null || uri.rawFragment != null || uri.port !in listOf(-1, 443)
        ) throw IOException("Model source returned an unexpected CDN")
        return uri
    }

    fun download(privateDir: File, checkCancelled: () -> Unit, onProgress: (Long) -> Unit) {
        var phase = TransferProofPhase.QWEN_STORAGE
        try {
            downloadObserved(privateDir, checkCancelled, onProgress) { phase = it }
        } catch (failure: Exception) {
            throw transferFailure(phase, failure)
        }
    }

    private fun downloadObserved(privateDir: File, checkCancelled: () -> Unit, onProgress: (Long) -> Unit, phase: (TransferProofPhase) -> Unit) {
        val limit = System.nanoTime() + TimeUnit.MINUTES.toNanos(30)
        fun checkActive() {
            checkCancelled()
            if (System.nanoTime() - limit >= 0) throw TransferProofFailure(TransferProofPhase.QWEN_DEADLINE, TransferProofReason.TIMEOUT)
        }

        checkActive()
        if ((!privateDir.isDirectory && !privateDir.mkdirs()) || privateDir.usableSpace < modelBytes) {
            throw IOException("Insufficient private storage for the model")
        }

        var next = URI(source)
        repeat(2) { hop ->
            checkActive()
            phase(if (hop == 0) TransferProofPhase.QWEN_ORIGIN_CONNECT else TransferProofPhase.QWEN_CDN_CONNECT)
            val connection = next.toURL().openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                val code = connection.responseCode
                when (code) {
                    301, 302, 303, 307, 308 -> {
                        phase(TransferProofPhase.QWEN_REDIRECT)
                        if (hop != 0) throw IOException("Unexpected second model redirect")
                        next = permittedRedirect(connection.getHeaderField("Location"))
                    }
                    200 -> {
                        phase(TransferProofPhase.QWEN_HEADERS)
                        val transferEncoding = connection.contentEncoding
                        if (connection.contentLengthLong != spec.bytes ||
                            (transferEncoding != null && !transferEncoding.equals("identity", ignoreCase = true))
                        ) throw IOException("Model transfer did not match the pinned size")
                        phase(TransferProofPhase.QWEN_BODY_READ)
                        connection.inputStream.use { storeIn(privateDir).installObserved(it, onProgress, ::checkActive, phase) }
                        return
                    }
                    else -> throw httpTransferFailure(
                        if (hop == 0) TransferProofPhase.QWEN_ORIGIN_HTTP else TransferProofPhase.QWEN_CDN_HTTP, code,
                    )
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("The model download did not finish")
    }
}
