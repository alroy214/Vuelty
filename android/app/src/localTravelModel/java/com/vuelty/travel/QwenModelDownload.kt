package com.vuelty.travel

import android.util.Log
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class QwenDownloadStage {
    STORAGE, SOURCE_RESPONSE, CDN_RESPONSE, REDIRECT, HTTP_STATUS,
    CONTENT_LENGTH, CONTENT_ENCODING, STREAM_OPEN, STREAM_AND_STORE, DEADLINE, UNFINISHED,
}

/** Fixed names only; never include exception text, URL, headers, paths or user content. */
internal class QwenDownloadDiagnostic {
    var stage = QwenDownloadStage.STORAGE
    var status: Int? = null

    fun run(report: (String) -> Unit, action: () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val kind = when (failure) {
                is SocketTimeoutException -> "TIMEOUT"
                is IOException -> "IO"
                is IllegalArgumentException -> "INVALID"
                is IllegalStateException -> "STATE"
                else -> "OTHER"
            }
            val httpStatus = status?.takeIf { it in 100..599 }?.toString() ?: "NONE"
            report("stage=${stage.name} status=$httpStatus kind=$kind")
            throw failure
        }
    }
}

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
        val diagnostic = QwenDownloadDiagnostic()
        diagnostic.run({ Log.w("VueltyQwenDownload", it) }) {
            downloadChecked(privateDir, checkCancelled, onProgress, diagnostic)
        }
    }

    private fun downloadChecked(
        privateDir: File,
        checkCancelled: () -> Unit,
        onProgress: (Long) -> Unit,
        diagnostic: QwenDownloadDiagnostic,
    ) {
        val limit = System.nanoTime() + TimeUnit.MINUTES.toNanos(30)
        fun checkActive() {
            checkCancelled()
            if (System.nanoTime() - limit >= 0) {
                diagnostic.stage = QwenDownloadStage.DEADLINE
                throw IOException("Model download timed out")
            }
        }

        checkActive()
        if ((!privateDir.isDirectory && !privateDir.mkdirs()) || privateDir.usableSpace < modelBytes) {
            throw IOException("Insufficient private storage for the model")
        }

        var next = URI(source)
        repeat(2) { hop ->
            checkActive()
            diagnostic.stage = if (hop == 0) QwenDownloadStage.SOURCE_RESPONSE else QwenDownloadStage.CDN_RESPONSE
            diagnostic.status = null
            val connection = next.toURL().openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                val response = connection.responseCode
                diagnostic.status = response
                when (response) {
                    301, 302, 303, 307, 308 -> {
                        diagnostic.stage = QwenDownloadStage.REDIRECT
                        if (hop != 0) throw IOException("Unexpected second model redirect")
                        next = permittedRedirect(connection.getHeaderField("Location"))
                    }
                    200 -> {
                        diagnostic.stage = QwenDownloadStage.CONTENT_ENCODING
                        val transferEncoding = connection.contentEncoding
                        diagnostic.stage = QwenDownloadStage.CONTENT_LENGTH
                        if (connection.contentLengthLong != spec.bytes) {
                            throw IOException("Model transfer did not match the pinned size")
                        }
                        diagnostic.stage = QwenDownloadStage.CONTENT_ENCODING
                        if (transferEncoding != null && !transferEncoding.equals("identity", ignoreCase = true)) {
                            throw IOException("Model transfer did not match the pinned size")
                        }
                        diagnostic.stage = QwenDownloadStage.STREAM_OPEN
                        connection.inputStream.use {
                            diagnostic.stage = QwenDownloadStage.STREAM_AND_STORE
                            storeIn(privateDir).install(it, onProgress, ::checkActive)
                        }
                        return
                    }
                    else -> {
                        diagnostic.stage = QwenDownloadStage.HTTP_STATUS
                        throw IOException("Model source is unavailable ($response)")
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        diagnostic.stage = QwenDownloadStage.UNFINISHED
        throw IOException("The model download did not finish")
    }
}
