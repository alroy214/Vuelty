package com.vuelty.travel

import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TripTicketStoresTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun listsAndReopensOnlyCompletedDocumentsForTheSelectedTrip() {
        val root = temporary.newFolder("local")
        val stores = TripTicketStores(root)
        val bytes = "%PDF-1.7\nfixture".toByteArray()
        val ticket = stores.forTrip("../example").importSelected(bytes.inputStream())
        val second = stores.forTrip("example")
        assertTrue(second.list().isEmpty())
        assertThrows(FileNotFoundException::class.java) { second.open(ticket) }
        val file = root.walkTopDown().single { it.isFile }
        assertTrue(file.canonicalPath.startsWith(root.canonicalPath + File.separator))
        File(file.parentFile, "ticket-pending.partial").writeText("pending")
        File(file.parentFile, "1-1-1-1-1.pdf").writeText("not an attachment")
        val reopened = TripTicketStores(root).forTrip("../example")
        assertEquals(listOf(ticket), reopened.list())
        assertArrayEquals(bytes, reopened.open(ticket).use { it.readBytes() })
    }
    @Test fun tripCleanupLeavesOtherTripsIntact() {
        val stores = TripTicketStores(temporary.newFolder())
        val bytes = "%PDF-1.7\nfixture".toByteArray()
        val a = stores.forTrip("a")
        val b = stores.forTrip("b")
        val c = stores.forTrip("c")
        a.importSelected(bytes.inputStream())
        val kept = b.importSelected(bytes.inputStream())
        c.importSelected(bytes.inputStream())
        assertTrue(stores.removeTrip("a"))
        stores.removeOrphans(listOf("b"))
        assertTrue(a.list().isEmpty())
        assertTrue(c.list().isEmpty())
        assertArrayEquals(bytes, b.open(kept).use { it.readBytes() })
    }
}
