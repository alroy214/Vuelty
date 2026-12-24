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
        val limit = System.nanoTime() + TimeUnit.MINUTES.toNanos(30)
        fun checkActive() {
            checkCancelled()
            if (System.nanoTime() - limit >= 0) throw IOException("Model download timed out")
        }

        checkActive()
        if ((!privateDir.isDirectory && !privateDir.mkdirs()) || privateDir.usableSpace < modelBytes) {
            throw IOException("Insufficient private storage for the model")
        }

        var next = URI(source)
        repeat(2) { hop ->
            checkActive()
            val connection = next.toURL().openConnection() as HttpsURLConnection
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        if (hop != 0) throw IOException("Unexpected second model redirect")
                        next = permittedRedirect(connection.getHeaderField("Location"))
                    }
                    200 -> {
                        val transferEncoding = connection.contentEncoding
                        if (connection.contentLengthLong != spec.bytes ||
                            (transferEncoding != null && !transferEncoding.equals("identity", ignoreCase = true))
                        ) throw IOException("Model transfer did not match the pinned size")
                        connection.inputStream.use { storeIn(privateDir).install(it, onProgress, ::checkActive) }
                        return
                    }
                    else -> throw IOException("Model source is unavailable (${connection.responseCode})")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("The model download did not finish")
    }
}
