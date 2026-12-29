package com.vuelty.travel

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import com.vuelty.travel.TripSyncExtras.Kind
import com.vuelty.travel.TripSyncExtras.Row

class TripSyncExtrasTest {
    private val trip = "trip-synthetic"
    private fun stay(id: String = "stay-1", scenario: String = "ALL",
        checkIn: String = "2031-06-01", checkOut: String = "2031-06-03",
        status: String = "PLAN") = Row(Kind.STAY, trip, id, mapOf(
        "check_in" to checkIn,"check_out" to checkOut,"city" to "City","area" to "Area",
        "scenario" to scenario,"status" to status),1,false)
    private fun budget() = Row(Kind.BUDGET,trip,"budget-1",mapOf(
        "category" to "FOOD","title" to "Daily food","quantity" to "4",
        "unit_price" to "12.50","currency" to "EUR","exchange_rate_ils" to "4.100",
        "actual_amount" to "","status" to "ESTIMATE"),1,false)
    private fun check(id: String = "check-1", scenario: String = "ALL") =
        Row(Kind.CHECK,trip,id,mapOf("title" to "Prepare","status" to "OPEN",
            "scenario" to scenario,"due_date" to "","notes" to ""),1,false)
    private fun snapshot(stays: List<Row> = emptyList(), checklist: List<Row> = emptyList()) =
        TripSyncExtras.Snapshot(trip, LocalDate.parse("2031-06-01"), LocalDate.parse("2031-06-10"),
            stays,listOf(budget()),checklist)
    private fun Row.edit(vararg edits: Pair<String,String>) = copy(fields=fields+edits)
    private fun decoded(row: Row) = TripSyncExtras.decode(row.kind,row.kind.headers,
        listOf(TripSyncExtras.encode(row))).single()
    private fun merge(b: Row, l: Row, r: Row) =
        TripSyncExtras.merge(b.kind,trip,listOf(b),listOf(l),listOf(r))

    @Test fun headersAndRoundTrip() {
        assertEquals(listOf("schema_version","trip_uid","stay_uid","check_in","check_out","city",
            "area","scenario","status","revision","deleted"),Kind.STAY.headers)
        assertEquals(stay(),decoded(stay()))
        assertEquals(check(),decoded(check()))
        val normalized=decoded(budget())
        assertEquals("12.5",normalized.fields["unit_price"])
        assertEquals("4.1",normalized.fields["exchange_rate_ils"])
        assertEquals("",normalized.fields["actual_amount"])
        assertEquals(normalized,decoded(normalized))
    }

    @Test fun rejectsInvalidDatesAndStatuses() {
        assertThrows(RuntimeException::class.java) { decoded(stay(checkOut="2031-06-01")) }
        assertThrows(RuntimeException::class.java) { decoded(stay(checkIn="2031-02-30")) }
        assertThrows(RuntimeException::class.java) { decoded(stay(status="BOOK_NOW")) }
        assertThrows(RuntimeException::class.java) { decoded(check().edit("status" to "NOPE")) }
        assertThrows(RuntimeException::class.java) { decoded(check().edit("due_date" to "tomorrow")) }
        assertThrows(RuntimeException::class.java) { TripSyncExtras.validate(snapshot(listOf(stay(checkOut="2031-06-30")))) }
    }

    @Test fun validatesExactMoneyCurrencyAndNullableFields() {
        val b=budget()
        assertEquals("",decoded(b.edit("exchange_rate_ils" to "")).fields["exchange_rate_ils"])
        assertEquals("13.25",decoded(b.edit("actual_amount" to "13.2500","status" to "ACTUAL")).fields["actual_amount"])
        for (change in listOf("currency" to "XYZ","quantity" to "-1","unit_price" to "1E2",
            "exchange_rate_ils" to "0","actual_amount" to "-0.1","status" to "ACTUAL")) {
            assertThrows(RuntimeException::class.java) { decoded(b.edit(change)) }
        }
    }

    @Test fun mutuallyExclusiveAlternativesAndReviewOverlap() {
        val a=stay("a","ALT_A"); val b=stay("b","ALT_B")
        val common=stay("common","ALL","2031-06-03","2031-06-04")
        val s=TripSyncExtras.validate(snapshot(listOf(a,b,common),
            listOf(check("ca","ALT_A"),check("cb","ALT_B"),check("cc"))))
        assertEquals(setOf("a","common"),s.activeStays("ALT_A").map(Row::uid).toSet())
        assertEquals(setOf("b","common"),s.activeStays("ALT_B").map(Row::uid).toSet())
        assertEquals(setOf("ca","cc"),s.activeChecklist("ALT_A").map(Row::uid).toSet())
        assertTrue(TripSyncExtras.overlappingStays(s,"ALT_A").isEmpty())
        assertEquals(listOf("a" to "common"),TripSyncExtras.overlappingStays(
            snapshot(listOf(a,b,common.edit("check_in" to "2031-06-02"))),"ALT_A"))
        assertEquals(3,s.stays.size)
    }

    @Test fun disjointChangesMergeAndDuplicateNoop() {
        val x=check()
        val y=x.edit("title" to "Updated").copy(revision=2)
        val z=x.edit("notes" to "New note").copy(revision=2)
        val p=merge(x,y,z)
        assertFalse(p.needsReview)
        assertEquals(setOf(x.uid),p.localWrites)
        assertEquals(setOf(x.uid),p.remoteWrites)
        val merged=p.rows.single()
        assertEquals(3L,merged.revision)
        assertEquals("Updated",merged.fields["title"])
        assertEquals("New note",merged.fields["notes"])
        val again=merge(merged,merged,merged.copy(revision=4))
        assertFalse(again.needsReview)
        assertTrue(again.localWrites.isEmpty() && again.remoteWrites.isEmpty())
    }

    @Test fun overlappingFieldsAndAtomicBudgetGroupRequireReview() {
        val x=stay()
        assertEquals("OVERLAPPING_EDIT",merge(x,x.edit("check_in" to "2031-06-02"),
            x.edit("check_out" to "2031-06-04")).conflicts.single().reason)
        val b=budget()
        assertEquals("OVERLAPPING_EDIT",merge(b,b.edit("currency" to "USD"),
            b.edit("actual_amount" to "12")).conflicts.single().reason)
    }

    @Test fun noMissingDeleteAndExplicitTombstonesRemainReview() {
        val x=check()
        val missing=TripSyncExtras.merge(Kind.CHECK,trip,listOf(x),emptyList(),listOf(x))
        assertEquals("MISSING_ROW",missing.conflicts.single().reason)
        assertTrue(missing.localWrites.isEmpty() && missing.remoteWrites.isEmpty())
        val deleted=x.copy(deleted=true,revision=2)
        val p=merge(x,deleted,x)
        assertEquals("PROTECTED_OR_TOMBSTONE",p.conflicts.single().reason)
        assertEquals(deleted,p.conflicts.single().local)
        val confirmed=stay(status="CONFIRMED")
        assertTrue(merge(confirmed,confirmed.edit("area" to "Other"),confirmed).needsReview)
        assertFalse(merge(deleted,deleted,deleted).needsReview)
    }

    @Test fun newStableIdAndStaleRevisionChecks() {
        val x=check()
        val p=TripSyncExtras.merge(Kind.CHECK,trip,emptyList(),listOf(x),emptyList())
        assertEquals(setOf(x.uid),p.remoteWrites)
        assertEquals(x,p.rows.single())
        assertEquals("ID_COLLISION",TripSyncExtras.merge(Kind.CHECK,trip,emptyList(),
            listOf(x),listOf(x.edit("title" to "Collision"))).conflicts.single().reason)
        assertEquals("STALE_REVISION",merge(x,x.copy(revision=0),x).conflicts.single().reason)
    }

    @Test fun rejectsUnknownColumnsDuplicatesAndForeignTrip() {
        val x=check()
        assertThrows(RuntimeException::class.java) { TripSyncExtras.decode(Kind.CHECK,
            Kind.CHECK.headers+"unexpected",listOf(TripSyncExtras.encode(x)+"anything")) }
        assertThrows(RuntimeException::class.java) { TripSyncExtras.decode(Kind.CHECK,Kind.CHECK.headers,
            List(2) { TripSyncExtras.encode(x) }) }
        assertThrows(RuntimeException::class.java) { TripSyncExtras.validate(
            snapshot(checklist=listOf(x.copy(tripUid="foreign")))) }
    }

    @Test fun disjointValidTableInputsCannotExceedRowBounds() {
        val l=List(260) { check("l-$it") }
        val r=List(260) { check("r-$it") }
        val p=TripSyncExtras.merge(Kind.CHECK,trip,emptyList(),l,r)
        assertEquals("WORKBOOK_LIMIT",p.blockReason)
        assertEquals(520,p.conflicts.size)
        assertTrue(p.rows.isEmpty() && p.localWrites.isEmpty() && p.remoteWrites.isEmpty())
    }

    @Test fun crossTableUnionCannotExceedAggregateRows() {
        val b=snapshot().copy(budget=emptyList())
        val l=b.copy(checklist=List(260) { check("l-$it") })
        val r=b.copy(budget=List(260) { budget().copy(uid="r-$it") })
        val p=TripSyncExtras.mergeWorkbook(b,l,r,b.first,b.last,"ALL")
        assertEquals("WORKBOOK_LIMIT",p.blockReason)
        assertFalse(p.canApply)
        assertTrue(p.tables.values.all { it.rows.isEmpty() && it.localWrites.isEmpty() && it.remoteWrites.isEmpty() })
    }

    @Test fun crossTableUnionCannotExceedAggregateEncodedChars() {
        val b=snapshot().copy(budget=emptyList())
        val notes="x".repeat(8192)
        val text="y".repeat(8192)
        val l=b.copy(checklist=List(130) { check("l-$it").edit("notes" to notes) })
        val r=b.copy(budget=List(130) { budget().copy(uid="r-$it").edit("title" to text) })
        val p=TripSyncExtras.mergeWorkbook(b,l,r,b.first,b.last,"ALL")
        assertEquals("WORKBOOK_LIMIT",p.blockReason)
        assertFalse(p.canApply)
        assertTrue(p.tables.values.all { it.localWrites.isEmpty() && it.remoteWrites.isEmpty() })
    }

    @Test fun selectedStayOverlapBlocksWholeWorkbookWrites() {
        val b=snapshot().copy(budget=emptyList())
        val l=b.copy(stays=listOf(stay("left","ALT_A")),checklist=listOf(check()))
        val r=b.copy(stays=listOf(stay("right","ALL")))
        val p=TripSyncExtras.mergeWorkbook(b,l,r,b.first,b.last,"ALT_A")
        assertEquals("OVERLAPPING_STAYS",p.blockReason)
        assertEquals(listOf("left" to "right"),p.stayOverlaps)
        assertFalse(p.canApply)
        assertTrue(p.tables.values.all { it.localWrites.isEmpty() && it.remoteWrites.isEmpty() })
        val alternative=TripSyncExtras.mergeWorkbook(b,l,r,b.first,b.last,"ALT_B")
        assertTrue(alternative.canApply)
        assertEquals(2,alternative.tables.getValue(Kind.STAY).rows.size)
    }
}
