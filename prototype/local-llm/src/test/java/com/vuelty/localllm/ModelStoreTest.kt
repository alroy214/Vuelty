package com.vuelty.localllm

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val good = "fake weight fixture".toByteArray()
    private fun fixture(): ModelStore {
        val digest = MessageDigest.getInstance("SHA-256").digest(good)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return ModelStore(temp.newFolder(), ModelSpec(good.size.toLong(), digest))
    }

    @Test fun verifiedBytesAreInstalled() {
        val store = fixture()
        assertFalse(store.available())
        store.install(ByteArrayInputStream(good))
        assertTrue(store.available())
        assertArrayEquals(good, store.installed.readBytes())
    }

    @Test fun invalidOrInterruptedImportNeverReplacesInstalledModel() {
        val store = fixture()
        store.install(ByteArrayInputStream(good))
        for (bad in listOf(ByteArray(0), ByteArray(good.size + 1), ByteArray(good.size))) {
            assertThrows(IllegalArgumentException::class.java) { store.install(ByteArrayInputStream(bad)) }
        }
        assertThrows(IllegalStateException::class.java) {
            store.install(ByteArrayInputStream(good)) { error("interrupt fixture") }
        }
        assertArrayEquals(good, store.installed.readBytes())
        assertEquals(listOf(store.installed.name), checkNotNull(store.installed.parentFile?.list()).toList())
    }
}
