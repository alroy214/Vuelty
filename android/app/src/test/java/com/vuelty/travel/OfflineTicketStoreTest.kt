package com.vuelty.travel

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineTicketStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun reopensCopiedBytesWithoutAccessToOriginalAndRemovesOnlySelectedTicket() {
        val directory = temporary.newFolder()
        val store = OfflineTicketStore(directory)
        val png = OfflineTicketStore.Kind.PNG.signature + byteArrayOf(1)
        val pdf = "%PDF-1.7\nfixture".toByteArray()
        val a = store.importSelected(ByteArrayInputStream(png))
        val b = store.importSelected(ByteArrayInputStream(pdf))
        val reopened = OfflineTicketStore(directory)
        assertEquals(OfflineTicketStore.Kind.PNG, a.kind)
        assertArrayEquals(png, reopened.open(a).use(InputStream::readBytes))
        assertTrue(reopened.remove(a))
        assertFalse(reopened.remove(a))
        assertArrayEquals(pdf, reopened.open(b).use(InputStream::readBytes))
    }

    @Test fun rejectsUnsupportedTruncatedAndOversizeInputsWithoutLeavingFiles() {
        val directory = temporary.newFolder()
        val store = OfflineTicketStore(directory, maxBytes = 16)
        listOf("<html>bad".toByteArray(), "%PDF-".toByteArray()).forEach {
            val failure = assertThrows(OfflineTicketStore.Rejected::class.java) {
                store.importSelected(ByteArrayInputStream(it))
            }
            assertEquals(OfflineTicketStore.Rejection.Unsupported, failure.reason)
        }
        val tooLarge = assertThrows(OfflineTicketStore.Rejected::class.java) {
            store.importSelected(ByteArrayInputStream("%PDF-1.7".toByteArray() + ByteArray(9)))
        }
        assertEquals(OfflineTicketStore.Rejection.TooLarge, tooLarge.reason)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun failedProviderReadClosesInputAndLeavesNoPartialCopy() {
        val directory = temporary.newFolder()
        val prefix = "%PDF-1.7\n".toByteArray()
        var offset = 0
        var closed = false
        val failing = object : InputStream() {
            override fun read(): Int = if (offset < prefix.size) prefix[offset++].toInt() else throw IOException()
            override fun close() { closed = true }
        }
        assertThrows(IOException::class.java) { OfflineTicketStore(directory).importSelected(failing) }
        assertTrue(closed)
        assertTrue(directory.listFiles()!!.isEmpty())
    }
}
