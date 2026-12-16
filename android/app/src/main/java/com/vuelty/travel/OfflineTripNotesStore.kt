package com.vuelty.travel

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal data class OfflineTripNotes(
    val address: String = "",
    val emergencyContact: String = "",
    val insurance: String = "",
) {
    val empty: Boolean get() = address.isBlank() && emergencyContact.isBlank() && insurance.isBlank()
    val valid: Boolean get() = listOf(address, emergencyContact, insurance).all { it.length <= MAX_LENGTH }

    companion object { const val MAX_LENGTH = 1000 }
}

/** Private trip directory only. No calendar, sync, or export readers reference this store. */
internal class OfflineTripNotesStore(private val directory: File) {
    private val file = File(directory, "private-notes-v1")

    fun read(): OfflineTripNotes {
        if (!file.exists()) return OfflineTripNotes()
        return DataInputStream(file.inputStream().buffered()).use {
            require(it.readInt() == 1) { "Unsupported note version" }
            val notes = OfflineTripNotes(it.readUTF(), it.readUTF(), it.readUTF())
            require(notes.valid && it.read() == -1) { "Invalid offline notes" }
            notes
        }
    }

    fun save(notes: OfflineTripNotes) {
        require(notes.valid) { "Offline note exceeds the limit" }
        if (notes.empty) {
            Files.deleteIfExists(file.toPath())
            return
        }
        Files.createDirectories(directory.toPath())
        val temp = Files.createTempFile(directory.toPath(), "private-notes-", ".pending")
        try {
            DataOutputStream(Files.newOutputStream(temp).buffered()).use {
                it.writeInt(1)
                it.writeUTF(notes.address)
                it.writeUTF(notes.emergencyContact)
                it.writeUTF(notes.insurance)
            }
            Files.move(temp, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
