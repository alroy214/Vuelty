package com.vuelty.travel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** No provider polling, picker, token persistence, or background owner. The release entry supplies
 * only the existing exact-account, noninteractive authorization request. */
internal class ForegroundCalendarWriterAuthorization(
    val scopes:List<String>,val token:String,val hasResolution:Boolean,val hasServerCode:Boolean,
)
internal enum class GoogleCalendarWriterStatus { READY,SENDING,REVIEW,RECONNECT,UNAVAILABLE,STALE }

/** One admission at a time per exact writer consent generation. A failed or uncertain attempt
 * never auto-retries during this lifetime, even when Room invalidates. Lifecycle cancellation
 * can release admission only for a later eligible edge; the durable mutation journal independently
 * prevents a reserved/transmitted intent replay across pauses and restarts. */
internal class GoogleCalendarWriterAdmission {
    private var generation:String?=null
    private var attempted=false
    private var held=false
    fun begin(leaseGeneration:String):Boolean {
        if(generation!=leaseGeneration){generation=leaseGeneration;attempted=false;held=false}
        if(attempted||held)return false
        attempted=true
        return true
    }
    fun complete(leaseGeneration:String,allowNext:Boolean){
        if(generation!=leaseGeneration||!attempted)return
        attempted=false
        if(!allowNext)held=true
    }
    fun hold(leaseGeneration:String){
        generation=leaseGeneration;attempted=false;held=true
    }
    fun held(leaseGeneration:String)=generation==leaseGeneration&&held
}

internal fun writerCandidateAfterManualBoundary(candidate:NativeCalendarForegroundUpdateCandidate,
    boundary:NativeCalendarWriterManualBoundary,writerGeneration:String):Boolean =
    boundary.binding==candidate.binding&&boundary.origin==candidate.origin&&
        boundary.writerGeneration==writerGeneration&&boundary.eventKeys[candidate.remoteId]?.let{it!=candidate.eventProjectionKey}==true

/** Call only after the real runtime returns SAVED. Updating the local boundary reselects
 * eligible queued rows without another provider ticket. */
internal fun writerBoundaryAfterVerifiedSave(boundary:NativeCalendarWriterManualBoundary,
    candidate:NativeCalendarForegroundUpdateCandidate):NativeCalendarWriterManualBoundary {
    check(candidate.manualBoundary==boundary&&writerCandidateAfterManualBoundary(candidate,boundary,boundary.writerGeneration))
    return boundary.copy(eventKeys=boundary.eventKeys+(candidate.remoteId to candidate.eventProjectionKey))
}

/** Production bridge also exercised using synthetic authorization/transport. This performs no
 * operation unless the exact committed candidate is still selected after entering the same
 * process-wide automatic/manual arbiter, and again after noninteractive authorization. */
internal suspend fun sendNativeCalendarForegroundUpdate(db:TravelDatabase,
    coordinator:GoogleCalendarConnectionCoordinator,permission:GoogleCalendarForegroundWritePermission,
    access:GoogleCalendarForegroundWritePermission.Access,candidate:NativeCalendarForegroundUpdateCandidate,
    active:()->Boolean, authorize:suspend ()->ForegroundCalendarWriterAuthorization?,
    transport:GoogleCalendarTransport?=null):GoogleCalendarWriterStatus {
    val job=currentCoroutineContext()
    fun life()=job.isActive&&active()
    fun allowed()=life()&&permission.current(access,::life)
    fun selected()=selectNativeCalendarForegroundUpdate(db,permission,access,candidate.manualBoundary,::life)==candidate
    return try {
        GoogleForegroundReadArbiter.read(::life){
            if(!withContext(Dispatchers.IO){allowed()})return@read GoogleCalendarWriterStatus.UNAVAILABLE
            if(!withContext(Dispatchers.IO){selected()})return@read GoogleCalendarWriterStatus.STALE
            if(!permission.transactionWitness(access,::life))return@read GoogleCalendarWriterStatus.UNAVAILABLE
            val auth=authorize()?:return@read GoogleCalendarWriterStatus.RECONNECT
            when(foregroundAuthDisposition(withContext(Dispatchers.IO){allowed()},auth.hasResolution,
                auth.scopes,VUELTY_GOOGLE_CALENDAR_SCOPE,auth.hasServerCode)){
                GoogleForegroundAuthDisposition.STOP->return@read GoogleCalendarWriterStatus.UNAVAILABLE
                GoogleForegroundAuthDisposition.RECONNECT->return@read GoogleCalendarWriterStatus.RECONNECT
                GoogleForegroundAuthDisposition.AUTHORIZED->Unit
            }
            withContext(Dispatchers.IO){
                if(!allowed())return@withContext GoogleCalendarWriterStatus.UNAVAILABLE
                if(!selected())return@withContext GoogleCalendarWriterStatus.STALE
                val prior=coordinator.verifiedBinding()?.takeIf{
                    it.accountKey==candidate.binding.accountKey&&it.calendarId==candidate.binding.calendarId
                }?:return@withContext GoogleCalendarWriterStatus.UNAVAILABLE
                val account=access.scope.read.parentLease.account
                val session=if(transport==null)VueltyGoogleCalendarSession.fromForegroundWriterConsent(
                    auth.scopes.toSet(),auth.token,permission,access,candidate,::life)
                else VueltyGoogleCalendarSession.fromForegroundWriterConsent(auth.scopes.toSet(),auth.token,
                    permission,access,candidate,::life,transport)
                try{
                    coordinator.reconnectRetained(account,prior,session,::allowed)
                    if(!allowed()||!selected())return@withContext GoogleCalendarWriterStatus.UNAVAILABLE
                    when(RoomTripCalendarPlanRuntime(db,coordinator,account,session).saveForegroundUpdate(candidate)){
                        TripCalendarMutationResult.SAVED->GoogleCalendarWriterStatus.READY
                        else->GoogleCalendarWriterStatus.REVIEW
                    }
                }finally{session.disconnect()}
            }
        }?:GoogleCalendarWriterStatus.UNAVAILABLE
    }catch(c:CancellationException){throw c}
    catch(_:Exception){GoogleCalendarWriterStatus.REVIEW}
}
