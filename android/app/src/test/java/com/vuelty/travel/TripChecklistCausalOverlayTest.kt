package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class TripChecklistCausalOverlayTest {
    private fun row(id:String,status:String="OPEN",scenario:String="ALL",deleted:Boolean=false,revision:Long=2)=
        TripSyncExtras.Row(TripSyncExtras.Kind.CHECK,"trip",id,mapOf(
            "title" to "הכנה $id","status" to status,"scenario" to scenario,"due_date" to "2032-06-01",
            "notes" to "Literal, notes\n=not a formula"),revision,deleted)
    private val rows=listOf(row("a"),row("b"),row("other",scenario="ALT"),row("blocked",status="BLOCKED"),row("deleted",deleted=true))
    private val ctx=TripChecklistCausalOverlay.Context("trip",7,"a".repeat(64),"b".repeat(64),
        "c".repeat(64),"remote-v1","file","nonce","PLAN-A",10,10,rows)
    @Test fun explicitCompletionPreservesAllCellsAndRejectsReplayAfterRevisionOrOriginChanges(){
        val plan=TripChecklistCausalOverlay.review(ctx,emptyList(),"a",true) as TripChecklistCausalOverlay.Review.Ready
        assertNull(TripChecklistCausalOverlay.authorize(ctx,emptyList(),"a",true,plan,"wrong"))
        assertEquals(plan.operation,TripChecklistCausalOverlay.authorize(ctx,emptyList(),"a",true,plan,plan.approvalKey))
        assertNull(TripChecklistCausalOverlay.authorize(ctx.copy(incarnation=8),emptyList(),"a",true,plan,plan.approvalKey))
        val advanced=ctx.copy(currentRevision=11);val log=listOf(plan.operation)
        val view=checkNotNull(TripChecklistCausalOverlay.view(advanced,log))
        assertEquals(setOf("a"),view.pendingIds)
        assertEquals(rows.first().copy(fields=rows.first().fields+("status" to "DONE"),revision=3),view.rows.first())
        assertEquals(rows.drop(1),view.rows.drop(1))
        assertNull(TripChecklistCausalOverlay.authorize(advanced,log,"a",true,plan,plan.approvalKey))
        assertEquals(TripChecklistCausalOverlay.Review.NoChange,TripChecklistCausalOverlay.review(advanced,log,"a",true))
    }
    @Test fun independentEditsAndReversalRetainCompleteHistoryWithoutClaimingRemoteCommit(){
        val a=TripChecklistCausalOverlay.review(ctx,emptyList(),"a",true) as TripChecklistCausalOverlay.Review.Ready
        val one=ctx.copy(currentRevision=11)
        val b=TripChecklistCausalOverlay.review(one,listOf(a.operation),"b",true) as TripChecklistCausalOverlay.Review.Ready
        val two=ctx.copy(currentRevision=12);val log=listOf(a.operation,b.operation)
        assertEquals(setOf("a","b"),TripChecklistCausalOverlay.view(two,log)?.pendingIds)
        val reverse=TripChecklistCausalOverlay.review(two,log,"a",false) as TripChecklistCausalOverlay.Review.Ready
        val three=ctx.copy(currentRevision=13);val history=log+reverse.operation
        assertEquals(setOf("b"),TripChecklistCausalOverlay.view(three,history)?.pendingIds)
        assertEquals(a.operation.operationKey,b.operation.previousOperationKey)
        assertEquals(b.operation.operationKey,reverse.operation.previousOperationKey)
        assertNull(TripChecklistCausalOverlay.view(three,history.drop(1)))
        assertNull(TripChecklistCausalOverlay.view(three,history.reversed()))
        assertNull(TripChecklistCausalOverlay.view(three,history.toMutableList().also{it[1]=it[1].copy(operationKey="f".repeat(64))}))
    }
    @Test fun staleBaseRouteRevisionForeignScenarioBlockedDeletedAndOverflowFailClosed(){
        assertEquals(TripChecklistCausalOverlay.Review.Held,TripChecklistCausalOverlay.review(ctx,emptyList(),"other",true))
        assertEquals(TripChecklistCausalOverlay.Review.Held,TripChecklistCausalOverlay.review(ctx,emptyList(),"blocked",true))
        assertEquals(TripChecklistCausalOverlay.Review.Held,TripChecklistCausalOverlay.review(ctx,emptyList(),"deleted",true))
        assertEquals(TripChecklistCausalOverlay.Review.Held,TripChecklistCausalOverlay.review(ctx,emptyList(),"missing",true))
        val a=TripChecklistCausalOverlay.review(ctx,emptyList(),"a",true) as TripChecklistCausalOverlay.Review.Ready
        val one=ctx.copy(currentRevision=11)
        assertNull(TripChecklistCausalOverlay.view(one.copy(basePayloadHash="d".repeat(64)),listOf(a.operation)))
        assertNull(TripChecklistCausalOverlay.view(one.copy(anchorHash="d".repeat(64)),listOf(a.operation)))
        assertNull(TripChecklistCausalOverlay.view(one.copy(remoteVersion="remote-v2"),listOf(a.operation)))
        assertNull(TripChecklistCausalOverlay.view(one.copy(selectedFileId="other-file"),listOf(a.operation)))
        assertNull(TripChecklistCausalOverlay.view(one.copy(selectionNonce="other-nonce"),listOf(a.operation)))
        assertNull(TripChecklistCausalOverlay.view(one.copy(selectedScenario="ALT"),listOf(a.operation)))
        assertNull(TripChecklistCausalOverlay.view(one.copy(incarnation=8),listOf(a.operation)))
        assertNull(TripChecklistCausalOverlay.view(one.copy(currentRevision=12),listOf(a.operation)))
        val max=ctx.copy(committedRevision=Long.MAX_VALUE,currentRevision=Long.MAX_VALUE)
        assertEquals(TripChecklistCausalOverlay.Review.Held,TripChecklistCausalOverlay.review(max,emptyList(),"a",true))
        val exhausted=ctx.copy(baseRows=listOf(row("a",revision=Long.MAX_VALUE)))
        assertEquals(TripChecklistCausalOverlay.Review.Held,TripChecklistCausalOverlay.review(exhausted,emptyList(),"a",true))
    }
}
