package com.vuelty.travel

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException

/** Fixed stage/category only: never include a URL, path, response body, exception message or stack. */
internal enum class TransferProofPhase {
    QWEN_PRESENCE, QWEN_STORAGE, QWEN_ORIGIN_CONNECT, QWEN_CDN_CONNECT,
    QWEN_ORIGIN_HTTP, QWEN_CDN_HTTP, QWEN_REDIRECT, QWEN_HEADERS,
    QWEN_STAGE, QWEN_BODY_READ, QWEN_BODY_WRITE, QWEN_VERIFY, QWEN_PUBLISH, QWEN_DEADLINE,
    PREVIEW_IDENTITY, PREVIEW_CONNECT, PREVIEW_HTTP, PREVIEW_MIME,
    PREVIEW_BODY, PREVIEW_JSON, PREVIEW_DEADLINE,
}

internal enum class TransferProofReason {
    DNS, TIMEOUT, TLS, IO, SECURITY, INVALID, STATE, OTHER,
    HTTP_AUTH, HTTP_RATE_LIMIT, HTTP_NOT_FOUND, HTTP_SERVER, HTTP_OTHER,
    HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_QUOTA_EXHAUSTED,
}

internal class TransferProofFailure(val phase: TransferProofPhase, val reason: TransferProofReason) :
    IOException("$phase $reason")

internal fun transferFailure(phase: TransferProofPhase, cause: Exception): TransferProofFailure {
    if (cause is CancellationException) throw cause
    if (cause is TransferProofFailure) return cause
    val reason = when (cause) {
        is UnknownHostException -> TransferProofReason.DNS
        is SocketTimeoutException -> TransferProofReason.TIMEOUT
        is SSLException -> TransferProofReason.TLS
        is SecurityException -> TransferProofReason.SECURITY
        is IllegalArgumentException -> TransferProofReason.INVALID
        is IllegalStateException -> TransferProofReason.STATE
        is IOException -> TransferProofReason.IO
        else -> TransferProofReason.OTHER
    }
    return TransferProofFailure(phase, reason)
}

internal fun httpTransferFailure(phase: TransferProofPhase, code: Int) = TransferProofFailure(phase, when (code) {
    401, 403 -> TransferProofReason.HTTP_AUTH
    429 -> TransferProofReason.HTTP_RATE_LIMIT
    404 -> TransferProofReason.HTTP_NOT_FOUND
    in 500..599 -> TransferProofReason.HTTP_SERVER
    else -> TransferProofReason.HTTP_OTHER
})

/** Normal-only anonymous feed evidence. A zero quota header is a hint, not a quota attribution. */
internal fun normalPreviewHttpFailure(code: Int, remaining: String? = null): TransferProofFailure =
    when (code) {
        401 -> TransferProofFailure(TransferProofPhase.PREVIEW_HTTP, TransferProofReason.HTTP_UNAUTHORIZED)
        403 -> TransferProofFailure(TransferProofPhase.PREVIEW_HTTP,
            if (remaining == "0") TransferProofReason.HTTP_QUOTA_EXHAUSTED else TransferProofReason.HTTP_FORBIDDEN)
        else -> httpTransferFailure(TransferProofPhase.PREVIEW_HTTP, code)
    }

internal fun transferProofLine(failure: TransferProofFailure): String =
    "phase=${failure.phase.name} reason=${failure.reason.name}"

internal fun logTransferProof(phase: TransferProofPhase, error: Exception) {
    android.util.Log.i("VueltyTransferProof", transferProofLine(transferFailure(phase, error)))
}
