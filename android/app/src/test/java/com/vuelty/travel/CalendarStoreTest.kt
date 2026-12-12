package com.vuelty.travel
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class CalendarStoreTest {
    private fun event(id: String, hour: Int, locked: Boolean = false) = Event(id,id,LocalDate.of(2026,12,9),LocalTime.of(hour,0),LocalTime.of(hour+1,0),Category.TRANSIT,notes="preserve",locked=locked)
    @Test fun rejectsStaleChangesAndPreservesOtherFields() {
        val a=event("a",10);val b=event("b",12)
        val store=CalendarStore(CalendarSnapshot(0,listOf(a,b)),{ _, _ -> true })
        assertTrue(store.apply(CalendarChangeSet(0,listOf(a.copy(title="new")))) is CalendarResult.Applied)
        assertEquals(b,store.snapshot.events[1]);assertEquals(a.notes,store.snapshot.events[0].notes)
        assertTrue(store.apply(CalendarChangeSet(0,deletes=setOf("b"))) is CalendarResult.Rejected)
        assertEquals(1L,store.snapshot.revision)
    }
    @Test fun rejectsWholeBatchOnOverlapOrDuplicate() {
        val a=event("a",10);val b=event("b",12)
        val store=CalendarStore(CalendarSnapshot(0,listOf(a,b)),{ _, _ -> true })
        assertTrue(store.apply(CalendarChangeSet(0,listOf(a.copy(title="changed"),event("c",12)))) is CalendarResult.Rejected)
        assertEquals(listOf(a,b),store.snapshot.events)
        assertTrue(store.apply(CalendarChangeSet(0,listOf(a.copy(id="duplicate")))) is CalendarResult.Rejected)
    }
    @Test fun protectedDeleteRequiresAuthorizationAndRedoDoesToo() {
        val a=event("a",10,true)
        val store=CalendarStore(CalendarSnapshot(0,listOf(a)),{ _, _ -> true })
        assertTrue(store.apply(CalendarChangeSet(0,deletes=setOf("a"))) is CalendarResult.Rejected)
        assertTrue(store.apply(CalendarChangeSet(0,deletes=setOf("a"),authorizedProtectedIds=setOf("a"))) is CalendarResult.Applied)
        assertTrue(store.undo(1) is CalendarResult.Applied)
        assertTrue(store.redo(2) is CalendarResult.Rejected)
        assertTrue(store.redo(2,true) is CalendarResult.Applied)
        assertTrue(store.snapshot.events.isEmpty())
    }
    @Test fun forwardsOnlyApprovedIdsThatActuallyChangeIncludingHistory() {
        val a = event("a", 10, true)
        val b = event("b", 12, true)
        val recorded = mutableListOf<Set<String>>()
        val store = CalendarStore(CalendarSnapshot(0, listOf(a, b)), { _, ids ->
            recorded.add(ids)
            true
        })
        val changed = a.copy(title = "Updated")
        assertTrue(store.apply(CalendarChangeSet(0, listOf(changed), authorizedProtectedIds = setOf("b"))) is CalendarResult.Rejected)
        assertTrue(recorded.isEmpty())
        assertTrue(store.apply(CalendarChangeSet(0, listOf(changed), authorizedProtectedIds = setOf("a", "b"))) is CalendarResult.Applied)
        assertTrue(store.undo(1) is CalendarResult.Rejected)
        assertTrue(store.undo(1, true) is CalendarResult.Applied)
        assertTrue(store.redo(2, true) is CalendarResult.Applied)
        assertEquals(listOf(setOf("a"), setOf("a"), setOf("a")), recorded)
        assertEquals(b, store.snapshot.events[1])
    }
    @Test fun failedPersistenceDoesNotCommitOrRecordHistory() {
        val a=event("a",10);val store=CalendarStore(CalendarSnapshot(0,listOf(a)),{ _, _ -> false })
        assertTrue(store.apply(CalendarChangeSet(0,listOf(a.copy(title="new")))) is CalendarResult.Rejected)
        assertEquals(CalendarSnapshot(0,listOf(a)),store.snapshot);assertFalse(store.canUndo)
    }
    @Test fun boundedUndoRedoAndNewChangeInvalidatesRedo() {
        val a=event("a",10);val store=CalendarStore(CalendarSnapshot(0,listOf(a)),{ _, _ -> true },2)
        repeat(3){i->assertTrue(store.apply(CalendarChangeSet(i.toLong(),listOf(a.copy(title="change "+i)))) is CalendarResult.Applied)}
        assertTrue(store.undo(3) is CalendarResult.Applied);assertTrue(store.undo(4) is CalendarResult.Applied);assertFalse(store.canUndo)
        assertTrue(store.redo(5) is CalendarResult.Applied)
        assertTrue(store.apply(CalendarChangeSet(6,listOf(a.copy(title="new")))) is CalendarResult.Applied);assertFalse(store.canRedo)
    }

    @Test fun aDayZoneMetadataRevisionKeepsUndoAndRejectsEventChanges() {
        val booking = event("protected", 10, true)
        val item = event("editable", 12)
        val store = CalendarStore(CalendarSnapshot(0, listOf(booking, item)), { _, _ -> true })
        val renamed = item.copy(title = "Updated")
        assertTrue(store.apply(CalendarChangeSet(0, listOf(renamed))) is CalendarResult.Applied)
        assertFalse(store.acceptMetadataRevision(CalendarSnapshot(2, listOf(renamed))))
        assertFalse(store.acceptMetadataRevision(CalendarSnapshot(3, listOf(booking, renamed))))
        assertTrue(store.acceptMetadataRevision(CalendarSnapshot(2, listOf(booking, renamed))))
        assertTrue(store.canUndo)
        assertTrue(store.undo(2) is CalendarResult.Applied)
        assertEquals(listOf(booking, item), store.snapshot.events)
        assertTrue(store.canRedo)
        assertTrue(store.redo(3) is CalendarResult.Applied)
        assertEquals(listOf(booking, renamed), store.snapshot.events)
    }
}
