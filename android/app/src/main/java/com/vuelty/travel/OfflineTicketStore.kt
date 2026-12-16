package com.vuelty.travel

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

/** Local-only storage. The app must supply a subdirectory of Context.noBackupFilesDir. */
internal class OfflineTicketStore(
    private val directory: File,
    private val maxBytes: Int = 8 * 1024 * 1024,
) {
    init {
        require(maxBytes > 0)
    }

    data class Ticket(val id: UUID, val kind: Kind)

    enum class Rejection { Unsupported, TooLarge }

    class Rejected(val reason: Rejection) : IllegalArgumentException()

    enum class Kind(val suffix: String, val signature: ByteArray) {
        PDF("pdf", "%PDF-".toByteArray(Charsets.US_ASCII)),
        PNG("png", byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)),
        JPEG("jpg", byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())),
    }

    /** Copies explicitly chosen input; does not retain its URI, display name, or inferred content. */
    fun importSelected(input: InputStream): Ticket {
        var staged: Path? = null
        try {
            val ticket = input.use { source ->
                val header = ByteArray(9)
                var length = 0
                while (length < header.size) {
                    val next = source.read()
                    if (next == -1) break
                    header[length++] = next.toByte()
                }
                val kind = Kind.entries.firstOrNull { candidate ->
                    length > candidate.signature.size &&
                        candidate.signature.indices.all { header[it] == candidate.signature[it] }
                } ?: throw Rejected(Rejection.Unsupported)
                if (length > maxBytes) throw Rejected(Rejection.TooLarge)
                Files.createDirectories(directory.toPath())
                val temp = Files.createTempFile(directory.toPath(), "ticket-", ".partial")
                staged = temp
                Files.newOutputStream(temp).use { destination ->
                    destination.write(header, 0, length)
                    val buffer = ByteArray(8192)
                    var total = length.toLong()
                    while (true) {
                        val count = source.read(buffer)
                        if (count == -1) break
                        if (count == 0) throw IOException("Ticket provider returned no bytes")
                        total += count
                        if (total > maxBytes) throw Rejected(Rejection.TooLarge)
                        destination.write(buffer, 0, count)
                    }
                }
                Ticket(UUID.randomUUID(), kind)
            }
            Files.move(checkNotNull(staged), file(ticket).toPath(), ATOMIC_MOVE)
            return ticket
        } finally {
            staged?.let(Files::deleteIfExists)
        }
    }

    fun open(ticket: Ticket): InputStream = file(ticket).inputStream()

    /** Only completed, store-generated attachment names are listed. */
    fun list(): List<Ticket> {
        if (!directory.exists()) return emptyList()
        return Files.newDirectoryStream(directory.toPath()).use { files ->
            files.mapNotNull { path ->
                if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
                val name = path.fileName.toString()
                val kind = Kind.entries.firstOrNull { name.endsWith(".${it.suffix}") } ?: return@mapNotNull null
                val rawId = name.substringBeforeLast('.')
                val id = runCatching { UUID.fromString(rawId) }.getOrNull()
                if (id?.toString() == rawId) Ticket(id, kind) else null
            }.sortedBy { it.id }
        }
    }

    fun remove(ticket: Ticket): Boolean = Files.deleteIfExists(file(ticket).toPath())

    internal fun localFile(ticket: Ticket): File = file(ticket)

    private fun file(ticket: Ticket): File = File(directory, "${ticket.id}.${ticket.kind.suffix}")
}
