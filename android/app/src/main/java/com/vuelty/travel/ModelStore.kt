package com.vuelty.travel

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class ModelSpec(val bytes: Long, val sha256: String) {
    companion object {
        val gemma = ModelSpec(
            584_417_280L,
            "1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be",
        )
    }
}

internal class ModelStore(
    private val dir: File,
    private val spec: ModelSpec = ModelSpec.gemma,
    fileName: String = "gemma3-1b-it-int4.litertlm",
) {
    val installed = File(dir, fileName)
    fun available(): Boolean = installed.isFile && installed.length() == spec.bytes

    // Only for an explicit inference request, on a worker thread. A size-only
    // presence check is not enough after a file has been sitting in storage.
    fun verifiedForUse(checkCancelled: () -> Unit = {}): File {
        check(Files.isRegularFile(installed.toPath(), LinkOption.NOFOLLOW_LINKS) && available()) {
            "The saved model is missing or invalid."
        }
        val hash = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        installed.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkCancelled()
                val n = input.read(buffer)
                if (n < 0) break
                copied += n
                check(copied <= spec.bytes) { "Unexpected model size." }
                hash.update(buffer, 0, n)
            }
        }
        val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        check(copied == spec.bytes && digest == spec.sha256) { "The saved model did not match the pinned release." }
        checkCancelled()
        return installed
    }

    // Read only the document the user selected, into private storage. Never pass
    // unverified bytes to the native runtime or overwrite a verified model on failure.
    fun install(input: InputStream, onProgress: (Long) -> Unit = {}, checkCancelled: () -> Unit = {}) {
        installObserved(input, onProgress, checkCancelled) {}
    }

    internal fun installObserved(input: InputStream, onProgress: (Long) -> Unit, checkCancelled: () -> Unit, phase: (TransferProofPhase) -> Unit) {
        phase(TransferProofPhase.QWEN_STAGE)
        check(dir.isDirectory || dir.mkdirs())
        val stage = File.createTempFile("model-", ".part", dir)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            phase(TransferProofPhase.QWEN_BODY_WRITE)
            stage.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled()
                    phase(TransferProofPhase.QWEN_BODY_READ)
                    val n = input.read(buffer)
                    if (n < 0) {
                        phase(TransferProofPhase.QWEN_BODY_WRITE)
                        break
                    }
                    copied += n
                    require(copied <= spec.bytes) { "Unexpected model size." }
                    hash.update(buffer, 0, n)
                    phase(TransferProofPhase.QWEN_BODY_WRITE)
                    output.write(buffer, 0, n)
                    onProgress(copied)
                }
            }
            phase(TransferProofPhase.QWEN_VERIFY)
            val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(copied == spec.bytes && digest == spec.sha256) { "Model did not match the pinned release." }
            checkCancelled()
            phase(TransferProofPhase.QWEN_PUBLISH)
            Files.move(stage.toPath(), installed.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            stage.delete()
        }
    }
}
