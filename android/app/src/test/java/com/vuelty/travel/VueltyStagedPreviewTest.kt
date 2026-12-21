package com.vuelty.travel

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VueltyStagedPreviewTest {
    @get:Rule val temporary = TemporaryFolder()
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun returnsOnlyTheVerifiedBytes() {
        val payload = "abc".toByteArray()
        val progress = mutableListOf<Long>()
        val staged = VueltyStagedPreview.stage(payload.inputStream(), temporary.root, 3, hash, onBytesWritten = { progress.add(it) })
        assertEquals(listOf(3L), progress)
        assertArrayEquals(payload, staged.readBytes())
    }

    @Test fun removesFilesForShortLongOrWrongPayloads() {
        for (bad in listOf("ab", "abcd", "abd")) {
            val failure = runCatching {
                VueltyStagedPreview.stage(bad.byteInputStream(), temporary.root, 3, hash)
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(temporary.root.listFiles()?.isEmpty() == true)
        }
    }
}
