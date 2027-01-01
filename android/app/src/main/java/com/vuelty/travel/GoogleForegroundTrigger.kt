package com.vuelty.travel

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Observable eligibility only: no provider, timer, network or background worker. */
internal data class GoogleForegroundEnvironment(
    val tripUid:String?,val resumed:Boolean,val validatedNetwork:Boolean,val manualOwner:Boolean
) {
    val eligible get()=tripUid!=null&&resumed&&validatedNetwork&&!manualOwner
}
internal data class GoogleForegroundTicket(val tripUid:String,val provider:GoogleForegroundProvider,val serial:Long)
internal data class GoogleForegroundTransition(
    val environment:GoogleForegroundEnvironment=GoogleForegroundEnvironment(null,false,false,false),
    val serial:Long=0,
    val drive:GoogleForegroundTicket?=null,
    val calendar:GoogleForegroundTicket?=null,
) {
    fun ticket(provider:GoogleForegroundProvider)=if(provider==GoogleForegroundProvider.DRIVE)drive else calendar
    /** Only meaningful eligible entry, active trip, and validated network change. Manual ownership
     * consumes the coincident edge; a dialog dismissal alone must not relaunch a provider check. */
    fun observe(next:GoogleForegroundEnvironment):GoogleForegroundTransition {
        if(next==environment)return this
        if(!next.eligible)return copy(environment=next,drive=null,calendar=null)
        val edge=!environment.manualOwner&&(!environment.eligible||
            environment.tripUid!=next.tripUid||environment.validatedNetwork!=next.validatedNetwork)
        if(!edge)return copy(environment=next)
        val id=checkNotNull(next.tripUid);val nextSerial=Math.addExact(serial,1L)
        return GoogleForegroundTransition(next,nextSerial,
            GoogleForegroundTicket(id,GoogleForegroundProvider.DRIVE,nextSerial),
            GoogleForegroundTicket(id,GoogleForegroundProvider.CALENDAR,nextSerial))
    }
    fun cancel(provider:GoogleForegroundProvider):GoogleForegroundTransition =
        if(provider==GoogleForegroundProvider.DRIVE)copy(drive=null)else copy(calendar=null)
    fun retry(provider:GoogleForegroundProvider):GoogleForegroundTransition {
        if(!environment.eligible)return this
        val nextSerial=Math.addExact(serial,1L)
        val attempt=GoogleForegroundTicket(checkNotNull(environment.tripUid),provider,nextSerial)
        return if(provider==GoogleForegroundProvider.DRIVE)copy(serial=nextSerial,drive=attempt)
            else copy(serial=nextSerial,calendar=attempt)
    }
}


/** Distinct local observation lifetime, not a provider ticket. Manual dismissal can resume a
 * Room-only observer without creating a provider retry/eligibility edge. Tokens cannot revive
 * after offline/pause/manual/trip ABA, even if the environment is subsequently identical. */
internal class GoogleForegroundLocalObservationGate {
    private var environment: GoogleForegroundEnvironment? = null
    @Volatile private var current: Any? = null
    // Owner thread only; current(token) can be checked from IO.
    fun observe(next: GoogleForegroundEnvironment): Any? {
        if (environment != next) {
            environment = next
            current = if (next.eligible) Any() else null
        }
        return current
    }
    fun current(token: Any): Boolean = current === token
}

/** Local workbook edits survive offline/online transitions; no provider ticket is issued.
 * Manual, paused, disposed and trip transitions retire the exact observation token. */
internal class GoogleWorkbookLocalObservationGate {
    private var selectedTrip:String?=null
    @Volatile private var current:Any?=null
    fun observe(next:GoogleForegroundEnvironment):Any? {
        val trip=next.tripUid?.takeIf{next.resumed&&!next.manualOwner}
        if(trip!=selectedTrip){
            selectedTrip=trip
            current=trip?.let{Any()}
        }
        return current
    }
    fun current(token:Any)=current===token
}

internal enum class GoogleForegroundAuthDisposition { STOP, RECONNECT, AUTHORIZED }
internal fun foregroundAuthDisposition(active:Boolean,hasResolution:Boolean,scopes:List<String>,
    expected:String,hasServerCode:Boolean):GoogleForegroundAuthDisposition=when {
    !active->GoogleForegroundAuthDisposition.STOP
    hasResolution||hasServerCode||scopes!=listOf(expected)->GoogleForegroundAuthDisposition.RECONNECT
    else->GoogleForegroundAuthDisposition.AUTHORIZED
}

/** Process-wide serialized foreground reads only. A stale ticket never enters the next provider. */
internal object GoogleForegroundReadArbiter {
    private val mutex=Mutex()
    suspend fun <T> read(current:()->Boolean,action:suspend ()->T):T?=mutex.withLock{
        if(!current())null else action().takeIf{current()}
    }
    /** Manual ownership waits for an already canceled check and holds the shared lane until its
     * dialog/session work has actually disposed, not merely until the dialog appears. */
    suspend fun acquireManual(owner:Any)=mutex.lock(owner)
    fun releaseManual(owner:Any){if(mutex.holdsLock(owner))mutex.unlock(owner)}
}
