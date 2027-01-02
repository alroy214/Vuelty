package com.vuelty.travel

import org.junit.Assert.*
import org.junit.Test

class TripWorkbookReconciliationTest {
    private val source=TripWorkbookXlsx.decodeUnbound(XlsxLiteralWorkbookFixture.syntheticFormulaFreeWorkbook())
    private val check=source.extras.checklist.single()
    private val budget=source.extras.budget.single().copy(uid=check.uid)
    private val book=source.copy(extras=source.extras.copy(budget=listOf(budget)))
    private val prior=GoogleTripReadContract.Binding("a".repeat(64),"fixture-file",GoogleTripReadContract.Mime.CSV,
        "selected",book.core.trip.tripUid,"7",null,"b".repeat(64))
    private val base=TripWorkbookCausalReplay.Context(TripBudgetActualReview.Context(prior.canonicalBinding(),17,12,
        TripSyncPersistence.payloadHash(TripSyncPersistence.encode(book)),"d".repeat(64),prior.observedVersion(),prior.accountKey,book),
        "e".repeat(64),12)
    private val ck=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.CHECK,check.uid)
    private val bk=TripWorkbookCausalReplay.RowKey(TripSyncExtras.Kind.BUDGET,budget.uid)
    private val first=(TripWorkbookCausalReplay.review(base,emptyList(),ck,TripWorkbookCausalReplay.Change.Checklist(true)) as TripWorkbookCausalReplay.Review.Ready).operation
    private val second=(TripWorkbookCausalReplay.review(base.copy(currentRevision=13),listOf(first),bk,
        TripWorkbookCausalReplay.Change.BudgetActual("12.34")) as TripWorkbookCausalReplay.Review.Ready).operation
    private val history=listOf(first,second)
    private val context=base.copy(currentRevision=14)
    private val next=prior.copy(version="8",contentSha256="c".repeat(64))
    private fun fresh(w:TripSyncIntegration.Workbook=book,b:GoogleTripReadContract.Binding=next)=GoogleTripReadContract.Snapshot(b,w)
    private fun review(s:GoogleTripReadContract.Snapshot)=TripWorkbookReconciliation.review(context,history,prior,s)
    @Test fun mixedLocalAndDisjointRemoteTitlePreservedWithNoWriteAuthority(){
        val remote=book.copy(core=book.core.copy(trip=book.core.trip.copy(title="Changed trip")))
        val snap=fresh(remote)
        val plan=(review(snap) as TripWorkbookReconciliation.Review.Ready).plan
        assertEquals(setOf(ck,bk),plan.touched);assertEquals(setOf(ck,bk),plan.pending)
        assertEquals("Changed trip",plan.proposal.merged.core.trip.title)
        assertEquals("DONE",plan.proposal.merged.extras.checklist.single().fields["status"])
        assertEquals("12.34",plan.proposal.merged.extras.budget.single().fields["actual_amount"])
        assertEquals(remote.extras.stays,plan.proposal.merged.extras.stays)
        assertTrue(plan.proposal.needsLocalWrite);assertTrue(plan.needsRemoteWrite)
        assertTrue(TripWorkbookReconciliation.matchesApproval(context,history,prior,snap,plan,plan.approvalKey))
        assertFalse(TripWorkbookReconciliation.matchesApproval(context,history,prior,fresh(remote,next.copy(version="9")),plan,plan.approvalKey))
        assertFalse(TripWorkbookReconciliation.matchesApproval(context.copy(currentRevision=15),history,prior,snap,plan,plan.approvalKey))
        assertFalse(TripWorkbookReconciliation.matchesApproval(context,history,prior,snap,plan,"wrong"))
    }
    @Test fun sameTouchedRowChangedEvenDisjointFieldOrRevisionHolds(){
        listOf(check.copy(fields=check.fields+("status" to "DONE"),revision=check.revision+1),check.copy(revision=check.revision+1)).forEach{row->
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.REMOTE_TOUCHED_ROW),
                review(fresh(book.copy(extras=book.extras.copy(checklist=listOf(row))))))
        }
        val changed=budget.copy(fields=budget.fields+("title" to "External change"),revision=budget.revision+1)
        assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.REMOTE_TOUCHED_ROW),
            review(fresh(book.copy(extras=book.extras.copy(budget=listOf(changed))))))
    }
    @Test fun deletionOrMissingRemoteRowNeverImplicitlyAdopted(){
        listOf(emptyList(),listOf(check.copy(deleted=true))).forEach{rows->
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.REMOTE_DELETION),
                review(fresh(book.copy(extras=book.extras.copy(checklist=rows)))))
        }
    }
    @Test fun exactAccountFileMimeNonceVersionAndHistory(){
        listOf(next.copy(accountKey="f".repeat(64)),next.copy(fileId="other"),next.copy(selectionNonce="other"),
            next.copy(mime=GoogleTripReadContract.Mime.XLSX)).forEach{binding->
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.WRONG_SOURCE),review(fresh(b=binding)))
        }
        assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.NOT_NEWER),review(fresh(b=prior)))
        assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.HISTORY_HELD),
            TripWorkbookReconciliation.review(context,listOf(second,first),prior,fresh()))
        assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.INVALID_BASE),
            TripWorkbookReconciliation.review(context.copy(original=context.original.copy(baselinePayloadHash="0".repeat(64))),history,prior,fresh()))
    }
    @Test fun disjointRemoteExtrasAndEventPreserveBothSides(){
        val stay=book.extras.stays.single().let{it.copy(fields=it.fields+("area" to "Changed area"),revision=it.revision+1)}
        val event=book.core.events.single().let{it.copy(title="Changed visit",revision=it.revision+1)}
        val additional=check.copy(uid="remote-check",fields=check.fields+("title" to "New remote item"))
        val remote=book.copy(core=book.core.copy(events=listOf(event)),
            extras=book.extras.copy(stays=listOf(stay),checklist=listOf(check,additional)))
        val plan=(review(fresh(remote)) as TripWorkbookReconciliation.Review.Ready).plan
        assertEquals(setOf(ck,bk),plan.touched)
        assertEquals(setOf(ck,bk),plan.pending)
        assertEquals(listOf(stay),plan.proposal.merged.extras.stays)
        assertEquals(listOf(event),plan.proposal.merged.core.events)
        assertEquals(additional,plan.proposal.merged.extras.checklist.single{it.uid==additional.uid})
        assertEquals("DONE",plan.proposal.merged.extras.checklist.single{it.uid==check.uid}.fields["status"])
        assertEquals("12.34",plan.proposal.merged.extras.budget.single().fields["actual_amount"])
        assertTrue(plan.proposal.needsLocalWrite);assertTrue(plan.needsRemoteWrite)
    }
    @Test fun deletionOfUntouchedStayOrEventHoldsEntirePlan(){
        val stay=book.extras.stays.single()
        val event=book.core.events.single()
        listOf(
            book.copy(extras=book.extras.copy(stays=emptyList())),
            book.copy(extras=book.extras.copy(stays=listOf(stay.copy(deleted=true,revision=stay.revision+1)))),
            book.copy(core=book.core.copy(events=emptyList())),
            book.copy(core=book.core.copy(events=listOf(event.copy(deleted=true,revision=event.revision+1))))
        ).forEach{remote->
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.REMOTE_DELETION),review(fresh(remote)))
        }
    }
    @Test fun freshSameVersionPayloadOrTokenCannotReuseApproval(){
        val snap=fresh()
        val plan=(review(snap) as TripWorkbookReconciliation.Review.Ready).plan
        val changed=book.copy(core=book.core.copy(trip=book.core.trip.copy(title="External title")))
        val changes=listOf(fresh(changed),fresh(b=next.copy(contentSha256="f".repeat(64))),
            fresh(b=next.copy(headRevision="another-head")))
        changes.forEach{candidate->
            assertFalse(TripWorkbookReconciliation.matchesApproval(context,history,prior,candidate,plan,plan.approvalKey))
            val different=(review(candidate) as TripWorkbookReconciliation.Review.Ready).plan
            assertNotEquals(plan.approvalKey,different.approvalKey)
        }
        // A changed token or payload cannot even qualify as newer when the provider version did not advance.
        listOf(fresh(changed,prior),fresh(b=prior.copy(contentSha256="f".repeat(64))),
            fresh(b=prior.copy(headRevision="another-head"))).forEach{candidate->
            assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.NOT_NEWER),review(candidate))
        }
    }
    @Test fun scenarioSwitchHoldsEvenWhenNoTouchedRowChanged(){
        val alternate=book.copy(core=book.core.copy(trip=book.core.trip.copy(selectedScenario="ALT")))
        assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.SCENARIO_CHANGED),review(fresh(alternate)))
    }
    @Test fun fullyRevertedMixedHistoryIsNotClearedOrApprovedByNoChange(){
        val recorded=budget.copy(fields=budget.fields+mapOf("status" to "ACTUAL","actual_amount" to "9"))
        val original=book.copy(extras=book.extras.copy(budget=listOf(recorded)))
        var c=base.copy(original=base.original.copy(workbook=original,
            baselinePayloadHash=TripSyncPersistence.payloadHash(TripSyncPersistence.encode(original))))
        var operations=emptyList<TripWorkbookCausalReplay.Operation>()
        listOf(ck to TripWorkbookCausalReplay.Change.Checklist(true),
            bk to TripWorkbookCausalReplay.Change.BudgetActual("10.50"),
            ck to TripWorkbookCausalReplay.Change.Checklist(false),
            bk to TripWorkbookCausalReplay.Change.BudgetActual("9.000")).forEach{(row,change)->
            val ready=TripWorkbookCausalReplay.review(c,operations,row,change) as TripWorkbookCausalReplay.Review.Ready
            operations=operations+ready.operation
            c=c.copy(currentRevision=c.currentRevision+1)
        }
        val view=checkNotNull(TripWorkbookCausalReplay.view(c,operations))
        assertTrue(view.pending.isEmpty());assertTrue(view.hasUnreconciledHistory);assertEquals(4,view.operationCount)
        assertEquals(TripWorkbookReconciliation.Review.Held(TripWorkbookReconciliation.Reason.HISTORY_REVERSED),
            TripWorkbookReconciliation.review(c,operations,prior,fresh(original)))
        assertEquals(view,TripWorkbookCausalReplay.view(c,operations))
        assertNull(TripWorkbookCausalReplay.view(c,emptyList()))
    }
}
