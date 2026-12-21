package com.vuelty.travel

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Writes only to a caller-supplied app-private cache; never starts the installer. */
internal object VueltyStagedPreview {
    private const val maxBytes = 128L * 1024 * 1024
    private val digestFormat = Regex("[a-f0-9]{64}")

    fun stage(
        input: InputStream,
        cache: File,
        expectedBytes: Long,
        expectedSha: String,
        checkpoint: () -> Unit = {},
        onBytesWritten: (Long) -> Unit = {},
    ): File {
        require(expectedBytes in 1L..maxBytes && digestFormat.matches(expectedSha))
        require(cache.isDirectory)
        val file = File.createTempFile("vuelty-preview-", ".apk", cache)
        var complete = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.outputStream().buffered().use { output ->
                val buffer = ByteArray(32 * 1024)
                var left = expectedBytes
                while (left > 0) {
                    checkpoint()
                    val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (count <= 0) throw IOException("Incomplete preview")
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                    left -= count
                    onBytesWritten(expectedBytes - left)
                }
                checkpoint()
                if (input.read() != -1) throw IOException("Unexpected preview length")
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (hex != expectedSha) throw IOException("Incorrect preview checksum")
            complete = true
            return file
        } finally {
            if (!complete) file.delete()
        }
    }
}
