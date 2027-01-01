package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class TripWorkbookCausalReplayTest {
    private val source=TripWorkbookXlsx.decodeUnbound(XlsxLiteralWorkbookFixture.syntheticFormulaFreeWorkbook())
    private val check=source.extras.checklist.single()
    private val budget=source.extras.budget.single().copy(uid=check.uid)
    private val book=source.copy(extras=source.extras.copy(budget=listOf(budget)))
    private val ck=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,check.uid)
    private val bk=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.BUDGET,budget.uid)
    private val binding=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.CSV,
        "selected",book.core.trip.tripUid,"version-1",null,"b".repeat(64))
    private fun context(w:TripSyncIntegration.Workbook=book)=TripWorkbookCausalReplay.Context(
        TripBudgetActualReview.Context(binding.canonicalBinding(),17,12,"c".repeat(64),"d".repeat(64),
            binding.observedVersion(),binding.accountKey,w),"e".repeat(64),12)
    private fun ready(c:TripWorkbookCausalReplay.Context,h:List<TripWorkbookCausalReplay.Operation>,
        row:TripWorkbookCausalReplay.RowKey,change:TripWorkbookCausalReplay.Change)=
        TripWorkbookCausalReplay.review(c,h,row,change) as TripWorkbookCausalReplay.Review.Ready
    private fun on(done:Boolean)=TripWorkbookCausalReplay.Change.Checklist(done)
    private fun actual(amount:String)=TripWorkbookCausalReplay.Change.BudgetActual(amount)
    private fun advance(c:TripWorkbookCausalReplay.Context)=c.copy(currentRevision=c.currentRevision+1)

    @Test fun sameUidDifferentKindsShareOneRevisionAndRejectStaleCrossKindApproval(){
        val c=context();val empty=emptyList<TripWorkbookCausalReplay.Operation>()
        val oldBudget=ready(c,empty,bk,actual("12.34"))
        val first=ready(c,empty,ck,on(true))
        assertEquals(first.operation,TripWorkbookCausalReplay.authorize(c,empty,ck,on(true),first,first.approvalKey))
        val c1=advance(c);val h1=listOf(first.operation)
        assertNull(TripWorkbookCausalReplay.authorize(c1,h1,bk,actual("12.34"),oldBudget,oldBudget.approvalKey))
        val intermediate=checkNotNull(TripWorkbookCausalReplay.view(c1,h1))
        assertEquals(setOf(ck),intermediate.pending)
        assertEquals("DONE",intermediate.workbook.extras.checklist.single().fields["status"])
        assertEquals(book.extras.budget,intermediate.workbook.extras.budget)
        val second=ready(c1,h1,bk,actual("12.3400"))
        assertEquals(second.operation,TripWorkbookCausalReplay.authorize(c1,h1,bk,actual("12.34"),second,second.approvalKey))
        assertEquals(first.operation.operationKey,second.operation.previousOperationKey)
        assertEquals(first.operation.editedWorkbookHash,second.operation.previousWorkbookHash)
        assertEquals(13L,first.operation.revision);assertEquals(14L,second.operation.revision)
        val c2=advance(c1);val h2=h1+second.operation
        val view=checkNotNull(TripWorkbookCausalReplay.view(c2,h2))
        assertEquals(setOf(ck,bk),view.pending);assertEquals(2,view.operationCount);assertTrue(view.hasUnreconciledHistory)
        val wantCheck=check.copy(fields=check.fields+("status" to "DONE"),revision=check.revision+1)
        val wantBudget=budget.copy(fields=budget.fields+mapOf("status" to "ACTUAL","actual_amount" to "12.34"),revision=budget.revision+1)
        assertEquals(book.copy(extras=book.extras.copy(checklist=listOf(wantCheck),budget=listOf(wantBudget))),view.workbook)
        assertEquals(TripWorkbookCausalReplay.Review.NoChange,TripWorkbookCausalReplay.review(c2,h2,bk,actual("12.340")))
        assertNull(TripWorkbookCausalReplay.authorize(c2,h2,ck,on(true),first,first.approvalKey))
    }
    @Test fun mixedReversalRestoresSemanticValuesButKeepsCompleteHistory(){
        val recorded=budget.copy(fields=budget.fields+mapOf("status" to "ACTUAL","actual_amount" to "9"))
        val original=book.copy(extras=book.extras.copy(budget=listOf(recorded)))
        var c=context(original);var history=emptyList<TripWorkbookCausalReplay.Operation>()
        listOf(ck to on(true),bk to actual("10.50"),ck to on(false),bk to actual("9.000")).forEach{(row,change)->
            val plan=ready(c,history,row,change)
            history=history+checkNotNull(TripWorkbookCausalReplay.authorize(c,history,row,change,plan,plan.approvalKey))
            c=advance(c)
        }
        val reopened=checkNotNull(TripWorkbookCausalReplay.view(c.copy(original=c.original.copy(workbook=TripSyncCsv.decode(TripSyncCsv.encode(original)))),history.toList()))
        assertTrue(reopened.pending.isEmpty());assertTrue(reopened.hasUnreconciledHistory);assertEquals(4,reopened.operationCount)
        assertEquals(listOf(13L,14L,15L,16L),history.map{it.revision})
        assertEquals(original.extras.checklist.single().copy(revision=check.revision+2),reopened.workbook.extras.checklist.single())
        assertEquals(recorded.copy(revision=recorded.revision+2),reopened.workbook.extras.budget.single())
        assertEquals(original.core,reopened.workbook.core);assertEquals(original.extras.stays,reopened.workbook.extras.stays)
        assertNull(TripWorkbookCausalReplay.view(c,emptyList())) // reversal isn't reconciliation
    }
    @Test fun tamperedOrIncompleteHistoryAndChangedAccountRouteIncarnationHoldWithoutReplay(){
        val c=context();val h1=listOf(ready(c,emptyList(),ck,on(true)).operation);val c1=advance(c)
        val second=ready(c1,h1,bk,actual("12.34"));val c2=advance(c1);val h=h1+second.operation
        val a=h.first();val b=h.last()
        val changedCell=b.editedCells.toMutableList().also{it[TripSyncExtras.Kind.BUDGET.headers.indexOf("title")]="tampered"}
        val bad=listOf(listOf(a),listOf(b,a),listOf(a,a),listOf(a,b.copy(previousOperationKey=null)),
            listOf(a,b.copy(operationKey="0".repeat(64))),listOf(a,b.copy(editedCells=changedCell)),
            listOf(a,b.copy(previousCells=changedCell)),listOf(a,b.copy(originalCells=changedCell)),
            listOf(a,b.copy(row=ck)),listOf(a,b.copy(change=actual("12.3400"))),
            listOf(a,b.copy(previousWorkbookHash="0".repeat(64))),listOf(a,b.copy(revision=15)))
        bad.forEach{assertNull(TripWorkbookCausalReplay.view(c2,it))}
        val old=c2.original
        val changedBook=book.copy(extras=book.extras.copy(stays=book.extras.stays.map{it.copy(fields=it.fields+("area" to "Changed"))}))
        val changes=listOf(c2.copy(currentRevision=15),c2.copy(canonicalKey="0".repeat(64)),
            c2.copy(original=old.copy(accountKey="f".repeat(64))),c2.copy(original=old.copy(accountKey=null)),
            c2.copy(original=old.copy(incarnation=18)),c2.copy(original=old.copy(anchorHash="0".repeat(64))),
            c2.copy(original=old.copy(baselinePayloadHash="0".repeat(64))),c2.copy(original=old.copy(remoteVersion="v2")),
            c2.copy(original=old.copy(binding=old.binding.copy(selectionNonce="different"))),
            c2.copy(original=old.copy(binding=old.binding.copy(selectedFileId="other"))),c2.copy(original=old.copy(workbook=changedBook)))
        changes.forEach{assertNull(TripWorkbookCausalReplay.view(it,h))
            assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(it,h,ck,on(false)))}
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(c2,h,ck,actual("1")))
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(c2,h,bk,on(false)))
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(c2,h,bk,actual("-1")))
        val alternate=book.copy(extras=book.extras.copy(checklist=listOf(check.copy(fields=check.fields+("scenario" to "ALT")))))
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(context(alternate),emptyList(),ck,on(true)))
        val reviewing=book.copy(extras=book.extras.copy(budget=listOf(budget.copy(fields=budget.fields+("status" to "REVIEW")))))
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(context(reviewing),emptyList(),bk,actual("1")))
        val exhausted=c.copy(original=c.original.copy(revision=Long.MAX_VALUE),currentRevision=Long.MAX_VALUE)
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(exhausted,emptyList(),bk,actual("1")))
        val tooMany=List(TripChecklistCausalOverlay.MAX_OPERATIONS+1){a}
        assertNull(TripWorkbookCausalReplay.view(c.copy(currentRevision=c.currentRevision+tooMany.size),tooMany))
        val dead=book.copy(extras=book.extras.copy(checklist=listOf(check.copy(deleted=true))))
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(context(dead),emptyList(),ck,on(true)))
        assertEquals(TripWorkbookCausalReplay.Review.Held,TripWorkbookCausalReplay.review(c,emptyList(),
            TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.STAY,book.extras.stays.single().uid),on(true)))
        assertNotNull(TripWorkbookCausalReplay.view(c2,h)) // corrupt attempts have no mutation
    }
}
