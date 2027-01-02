package com.vuelty.travel

import java.nio.charset.CharacterCodingException

/** Inert, read-only proposal. Neither a provider grant nor a Room/outbox commit.
 * The caller must supply the actual prior binding and newly authorized, bracketed read;
 * a future Room adapter must independently reconstruct and re-review before any effect. */
internal object TripWorkbookReconciliation {
    enum class Reason { INVALID_BASE, WRONG_SOURCE, NOT_NEWER, HISTORY_HELD, REMOTE_TOUCHED_ROW,
        REMOTE_DELETION, SCENARIO_CHANGED, MERGE_HELD, HISTORY_REVERSED }
    sealed interface Review {
        data class Held(val reason:Reason):Review
        data class Ready(val plan:Plan):Review
    }
    data class Plan internal constructor(val proposal:TripSyncIntegration.Proposal,
        val touched:Set<TripWorkbookCausalReplay.RowKey>,val pending:Set<TripWorkbookCausalReplay.RowKey>,
        val lastOperationKey:String,val approvalKey:String) {
        // No transport or persistence API, even when the reviewed merge requires a remote write.
        val needsRemoteWrite get()=proposal.needsRemoteWrite
    }
    private fun payload(book:TripSyncIntegration.Workbook)=TripSyncPersistence.payloadHash(TripSyncPersistence.encode(book))
    private fun sameSource(a:GoogleTripReadContract.Binding,b:GoogleTripReadContract.Binding)=
        a.accountKey==b.accountKey&&a.fileId==b.fileId&&a.mime==b.mime&&a.selectionNonce==b.selectionNonce&&a.tripUid==b.tripUid
    fun review(context:TripWorkbookCausalReplay.Context,history:List<TripWorkbookCausalReplay.Operation>,
        prior:GoogleTripReadContract.Binding,fresh:GoogleTripReadContract.Snapshot):Review {
        return try {
        val original=context.original;val base=original.workbook
        fun held(reason:Reason)=Review.Held(reason)
        if(original.binding!=prior.canonicalBinding()||original.accountKey!=prior.accountKey||
            original.remoteVersion!=prior.observedVersion()||original.baselinePayloadHash!=payload(base))return held(Reason.INVALID_BASE)
        if(!sameSource(prior,fresh.binding)||fresh.workbook.core.trip.tripUid!=prior.tripUid)return held(Reason.WRONG_SOURCE)
        if(fresh.binding.version.toLong()<=prior.version.toLong())return held(Reason.NOT_NEWER)
        val view=TripWorkbookCausalReplay.view(context,history)?:return held(Reason.HISTORY_HELD)
        if(history.isEmpty()||view.lastOperationKey==null)return held(Reason.HISTORY_HELD)
        // Validate exact canonical representation, not just the remote version token.
        val freshEvidence=TripBudgetActualReview.capture(original.copy(remoteVersion=fresh.binding.observedVersion(),workbook=fresh.workbook))
            ?:return held(Reason.MERGE_HELD)
        val touched=history.mapTo(linkedSetOf()){it.row}
        if(base.core.trip.selectedScenario!=fresh.workbook.core.trip.selectedScenario)return held(Reason.SCENARIO_CHANGED)
        // Even a semantically reverted local row has causal history. Any changed remote cells
        // (including revision or same final value) on a touched row require a separate review.
        for(key in touched){
            val before=base.extras.rows(key.kind).singleOrNull{it.uid==key.uid}?:return held(Reason.HISTORY_HELD)
            val current=fresh.workbook.extras.rows(key.kind).singleOrNull{it.uid==key.uid}
            if(current==null||current.deleted)return held(Reason.REMOTE_DELETION)
            if(current!=before)return held(Reason.REMOTE_TOUCHED_ROW)
        }
        // Do not authorize a deletion as an incidental part of this narrow mixed-edit plan.
        for(kind in TripSyncExtras.Kind.entries){
            val remote=fresh.workbook.extras.rows(kind).associateBy{it.uid}
            if(base.extras.rows(kind).any{!it.deleted&&(remote[it.uid]==null||remote[it.uid]?.deleted==true)})return held(Reason.REMOTE_DELETION)
        }
        val remoteEvents=fresh.workbook.core.events.associateBy{it.eventUid}
        if(base.core.events.any{!it.deleted&&(remoteEvents[it.eventUid]==null||remoteEvents[it.eventUid]?.deleted==true)})return held(Reason.REMOTE_DELETION)
        val binding=original.binding
        val merged=TripSyncIntegration.review(binding,context.currentRevision,TripSyncIntegration.Base(binding,base),
            TripSyncIntegration.Local(context.currentRevision,view.workbook),fresh.remote())
        val proposal=when(merged){
            is TripSyncIntegration.Review.Required->merged.proposal
            is TripSyncIntegration.Review.NoChange->return held(Reason.HISTORY_REVERSED)
            is TripSyncIntegration.Review.Blocked->return held(Reason.MERGE_HELD)
        }
        val key=TripSyncPersistence.digest(listOf("mixed-workbook-reconciliation/1",original.binding.tripUid,
            original.incarnation.toString(),original.anchorHash,original.baselinePayloadHash,context.canonicalKey,
            prior.accountKey,prior.observedVersion(),fresh.binding.observedVersion(),freshEvidence.workbookHash,
            context.currentRevision.toString(),view.lastOperationKey,proposal.reviewKey))
        Review.Ready(Plan(proposal,touched,view.pending,view.lastOperationKey,key))
    }catch(_:RuntimeException){Review.Held(Reason.MERGE_HELD)}catch(_:CharacterCodingException){Review.Held(Reason.MERGE_HELD)}
    }
    /** Reconstruct current proposal for an exact approval comparison only; no effects or clearing history. */
    fun matchesApproval(context:TripWorkbookCausalReplay.Context,history:List<TripWorkbookCausalReplay.Operation>,
        prior:GoogleTripReadContract.Binding,fresh:GoogleTripReadContract.Snapshot,reviewed:Plan,key:String):Boolean =
        key==reviewed.approvalKey&&(review(context,history,prior,fresh) as? Review.Ready)?.plan==reviewed
}
