package com.vuelty.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineTripNotesStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun typedUnicodeNotesStayScopedAndAreNotListedAsTickets() {
        val root = temp.newFolder()
        val stores = TripTicketStores(root)
        val notes = OfflineTripNotes("架空通り\nכניסה א׳", "Fixture contact", "Fixture policy only")
        stores.notesForTrip("trip-a").save(notes)
        val reopened = TripTicketStores(root)
        assertEquals(notes, reopened.notesForTrip("trip-a").read())
        assertTrue(reopened.notesForTrip("trip-b").read().empty)
        assertTrue(reopened.forTrip("trip-a").list().isEmpty())
        assertTrue(reopened.removeTrip("trip-a"))
        assertTrue(reopened.notesForTrip("trip-a").read().empty)
    }

    @Test fun invalidReplacementKeepsPreviousNotesAndExplicitBlankSaveClearsThem() {
        val store = TripTicketStores(temp.newFolder()).notesForTrip("trip")
        val previous = OfflineTripNotes(insurance = "Fixture policy")
        store.save(previous)
        assertThrows(IllegalArgumentException::class.java) {
            store.save(OfflineTripNotes(address = "x".repeat(OfflineTripNotes.MAX_LENGTH + 1)))
        }
        assertEquals(previous, store.read())
        store.save(OfflineTripNotes())
        assertTrue(store.read().empty)
    }
}
