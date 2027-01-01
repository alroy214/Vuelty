package com.vuelty.travel

import java.io.IOException

/** Explicit, ordinary PLAN-only create/update. A known receipt is never overwritten from a
 * different Google version or changed projection. No delete or automatic replay. */
internal object TripCalendarOrdinaryMutation {
    fun apply(ownership:GoogleCalendarBinding,access:TripCalendarAccess,approval:TripCalendarCreateApproval,
        expected:TripCalendarMutationSnapshot,observed:TripCalendarEventRead,labels:TripCalendarLabelRead,
        store:RoomTripCalendarMutationStore,port:TripCalendarMutationPort,continueReview:()->Boolean,
        holdUnacknowledged:Boolean=false):TripCalendarMutationResult {
        val b=approval.binding;val event=approval.event
        if(expected.pending)return TripCalendarMutationResult.PENDING
        val scenario=expected.selectedScenario?:return TripCalendarMutationResult.REVIEW
        val remoteId=stableVueltyGoogleEventId(b.tripUid,event.eventUid)
        if(!access.validFor(b.tripUid)||access.stored!=b||ownership!=approval.ownership||
            expected.ownership!=ownership||expected.access!=access||expected.current!=event||
            expected.localRevisionKey!=approval.localRevisionKey||expected.receipt!=approval.previous||
            observed.calendarId!=b.calendarId||observed.eventId!=remoteId||
            TripCalendarSyncPlan.planLabels(access,labels)!=TripCalendarPlan.NoOp||
            TripCalendarSyncPlan.ordinaryPlanCreateRequest(b,event,scenario)==null)return TripCalendarMutationResult.REVIEW
        val prior=expected.receipt
        if(prior==null){
            if(observed !is TripCalendarEventRead.Absent)return TripCalendarMutationResult.CONFLICT
        }else{
            val same=observed as? TripCalendarEventRead.Present?:return TripCalendarMutationResult.CONFLICT
            val base=TripCalendarSyncPlan.ordinaryPlanCreateRequest(b,prior.base,scenario)
                ?:return TripCalendarMutationResult.REVIEW
            if(same.etag!=prior.etag||same.marker!=remoteId||same.cancelled||same.hasAttendees||same.recurring||
                !same.defaultEvent||same.projectedFields!=base.body-"id")return TripCalendarMutationResult.CONFLICT
            if(prior.base==event)return if(store.confirmUnchanged(b,remoteId,expected))TripCalendarMutationResult.NO_CHANGE
                else TripCalendarMutationResult.PENDING
        }
        val request=TripCalendarSyncPlan.ordinaryPlanRequest(b,event,prior,scenario)
            ?:return TripCalendarMutationResult.REVIEW
        val intent=TripCalendarMutationIntent(b,event,remoteId,prior,request,ownership,access,scenario)
        if(!continueReview())return TripCalendarMutationResult.REVIEW
        if(!store.reserveWithReview(intent,expected,continueReview)) {
            // Writer can be denied at admission without creating a durable pending record.
            // If reservation did commit but authority stopped before wire, keep it held.
            return if(holdUnacknowledged&&!store.snapshot(b,remoteId).pending)TripCalendarMutationResult.REVIEW
                else TripCalendarMutationResult.PENDING
        }
        if(!continueReview())return TripCalendarMutationResult.PENDING
        val reply=try{port.exchange(intent)}catch(_:IOException){null}
        if(!continueReview()||holdUnacknowledged&&reply==null)return TripCalendarMutationResult.PENDING
        if(reply?.status==409||reply?.status==412)return TripCalendarMutationResult.CONFLICT
        if(reply!=null&&(reply.status !in 200..299||reply.eventId!=remoteId||reply.marker!=remoteId||
                reply.etag?.let(::validVueltyCalendarEtag)!=true||reply.etag==prior?.etag))return TripCalendarMutationResult.PENDING
        val get=TripCalendarCreateWire.readEvent(b,remoteId)
        val read=try{port.readExact(intent,get,1_048_576) as? TripCalendarEventRead.Present}catch(_:IOException){null}
            ?:return TripCalendarMutationResult.PENDING
        if(!continueReview())return TripCalendarMutationResult.PENDING
        val tag=read.etag?.takeIf(::validVueltyCalendarEtag)?:return TripCalendarMutationResult.PENDING
        if(read.calendarId!=b.calendarId||read.eventId!=remoteId||read.marker!=remoteId||read.cancelled||
            read.hasAttendees||read.recurring||!read.defaultEvent||read.projectedFields["status"]!="tentative"||
            read.projectedFields!=request.body-"id"||tag==prior?.etag||reply!=null&&reply.etag!=tag)
            return TripCalendarMutationResult.PENDING
        if(!continueReview())return TripCalendarMutationResult.PENDING
        return if(store.commitWithReview(intent,expected,TripCalendarEventReceipt(b,event,remoteId,tag),continueReview))TripCalendarMutationResult.SAVED
            else TripCalendarMutationResult.PENDING
    }
}

/** Explicit selected-plan entry. Prior projection and labels freshly re-read before reservation.
 * On uncertainty keep durable intent and previous receipt; no replay and no fallback. */
internal class RoomTripCalendarPlanRuntime(private val db:TravelDatabase,
    private val coordinator:GoogleCalendarConnectionCoordinator,private val account:String,
    private val session:VueltyGoogleCalendarSession){
    /** Only GET requests after explicit approval. Absence, old prior, or ambiguous content
     * never clear the pending journal and never cause another mutation. */
    fun recoverAfterApproval(approval:TripCalendarCreateApproval,continueReview:()->Boolean):TripCalendarMutationResult=
        coordinator.withEventAuthority(account,session,approval.binding){receipt,access->
            if(!session.permitsExplicitMutation()||!continueReview()||approval.ownership!=receipt)return@withEventAuthority TripCalendarMutationResult.REVIEW
            val b=approval.binding;val event=approval.event
            val id=stableVueltyGoogleEventId(b.tripUid,event.eventUid)
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val expected=store.recoverySnapshot(approval)?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            val scenario=expected.selectedScenario?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            val desired=TripCalendarSyncPlan.ordinaryPlanRequest(b,event,approval.previous,scenario)
                ?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            if(!continueReview())return@withEventAuthority TripCalendarMutationResult.PENDING
            val labels=try{TripCalendarCreateWire.decodeLabels(session.mirrorRead(receipt,b,event,
                TripCalendarCreateWire.readLabels(b),continueReview),b,receipt)}catch(_:IOException){null}
                ?:return@withEventAuthority TripCalendarMutationResult.PENDING
            if(TripCalendarSyncPlan.planLabels(access,labels)!=TripCalendarPlan.NoOp||!continueReview()||
                store.recoverySnapshot(approval)!=expected)return@withEventAuthority TripCalendarMutationResult.PENDING
            val read=try{TripCalendarCreateWire.decodeEvent(session.mirrorRead(receipt,b,event,
                TripCalendarCreateWire.readEvent(b,id),continueReview),b,id,desired) as? TripCalendarEventRead.Present}
                catch(_:IOException){null}?:return@withEventAuthority TripCalendarMutationResult.PENDING
            val tag=read.etag?.takeIf(::validVueltyCalendarEtag)?:return@withEventAuthority TripCalendarMutationResult.PENDING
            if(!continueReview()||read.calendarId!=b.calendarId||read.eventId!=id||read.marker!=id||read.cancelled||
                read.hasAttendees||read.recurring||!read.defaultEvent||read.projectedFields["status"]!="tentative"||
                read.projectedFields!=desired.body-"id"||tag==approval.previous?.etag)
                return@withEventAuthority TripCalendarMutationResult.PENDING
            if(store.completeRecovery(approval,expected,TripCalendarEventReceipt(b,event,id,tag),continueReview))
                TripCalendarMutationResult.SAVED else TripCalendarMutationResult.PENDING
        }?:TripCalendarMutationResult.REVIEW

    fun saveAfterApproval(approval:TripCalendarCreateApproval,continueReview:()->Boolean):TripCalendarMutationResult =
        if(!session.permitsExplicitMutation())TripCalendarMutationResult.REVIEW
        else savePlan(approval,continueReview,false)

    /** Only an already connected separately consented, candidate-bound PATCH session. The caller
     * cannot supply manual approval or select a POST. No automatic recovery/retry. Must be called
     * under the existing arbiter; no production caller is installed in this source slice. */
    internal fun saveForegroundUpdate(candidate:NativeCalendarForegroundUpdateCandidate):TripCalendarMutationResult {
        if(session.foregroundCandidate()!=candidate||!session.foregroundTransactionWitness())
            return TripCalendarMutationResult.REVIEW
        val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
        val approval=store.foregroundUpdateApproval(candidate)?:return TripCalendarMutationResult.REVIEW
        return savePlan(approval,session::foregroundTransactionWitness,true)
    }

    private fun savePlan(approval:TripCalendarCreateApproval,continueReview:()->Boolean,
        foreground:Boolean):TripCalendarMutationResult =
        coordinator.withEventAuthority(account,session,approval.binding){receipt,access->
            if(receipt!=approval.ownership||!continueReview()||
                (foreground&&(session.foregroundCandidate()==null||approval.previous==null))||
                (!foreground&&!session.permitsExplicitMutation()))return@withEventAuthority TripCalendarMutationResult.REVIEW
            val b=approval.binding;val event=approval.event
            val id=stableVueltyGoogleEventId(b.tripUid,event.eventUid)
            val store=RoomTripCalendarMutationStore(db,coordinator,account,session)
            val expected=store.snapshot(b,id)
            if(expected.pending)return@withEventAuthority TripCalendarMutationResult.PENDING
            val scenario=expected.selectedScenario?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            if(expected.current!=event||expected.ownership!=receipt||expected.access!=access||
                expected.localRevisionKey!=approval.localRevisionKey||expected.receipt!=approval.previous)
                return@withEventAuthority TripCalendarMutationResult.REVIEW
            val desired=TripCalendarSyncPlan.ordinaryPlanCreateRequest(b,event,scenario)
                ?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            val prior=expected.receipt
            val base=if(prior==null)desired else TripCalendarSyncPlan.ordinaryPlanCreateRequest(b,prior.base,scenario)
                ?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            if(prior?.base!=event&&TripCalendarSyncPlan.ordinaryPlanRequest(b,event,prior,scenario)==null)
                return@withEventAuthority TripCalendarMutationResult.REVIEW
            if(!continueReview())return@withEventAuthority TripCalendarMutationResult.REVIEW
            val labels=try{TripCalendarCreateWire.decodeLabels(session.mirrorRead(receipt,b,event,
                TripCalendarCreateWire.readLabels(b),continueReview),b,receipt)}catch(_:IOException){null}
                ?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            if(!continueReview())return@withEventAuthority TripCalendarMutationResult.REVIEW
            val get=TripCalendarCreateWire.readEvent(b,id)
            val observed=try{TripCalendarCreateWire.decodeEvent(session.mirrorRead(receipt,b,event,get,continueReview),b,id,base)}
                catch(_:IOException){null}?:return@withEventAuthority TripCalendarMutationResult.REVIEW
            if(!continueReview())return@withEventAuthority TripCalendarMutationResult.REVIEW
            val port=object:TripCalendarMutationPort{
                override fun exchange(intent:TripCalendarMutationIntent)=
                    TripCalendarCreateWire.reply(session.planWrite(coordinator,account,intent,expected,store,continueReview))
                override fun readExact(intent:TripCalendarMutationIntent,request:TripCalendarRequestPlan,
                    maxResponseBytes:Int):TripCalendarEventRead? {
                    if(!continueReview()||request!=get||maxResponseBytes!=1_048_576||!store.confirmReservedForWire(intent,expected))return null
                    return TripCalendarCreateWire.decodeEvent(session.mirrorRead(receipt,b,event,get,continueReview),b,id,desired)
                }
            }
            TripCalendarOrdinaryMutation.apply(receipt,access,approval,expected,observed,labels,store,port,continueReview,
                holdUnacknowledged=foreground)
        }?:TripCalendarMutationResult.REVIEW
}
