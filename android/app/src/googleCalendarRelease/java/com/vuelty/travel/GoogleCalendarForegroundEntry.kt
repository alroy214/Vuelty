package com.vuelty.travel

import android.accounts.Account
import android.content.Context
import androidx.compose.runtime.*
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlin.coroutines.resume

private data class CalendarForegroundRoute(val binding:GoogleCalendarBinding,val route:GoogleRememberedRoute,
    val lease:GoogleRememberedAccount.Lease,val access:GoogleForegroundPermission.Access?,val forgetFailed:Boolean,val trip:TripRow,val origin:TripGoogleForegroundOrigin?)

/** Existing app-created calendar only. Never opens a resolution, selects a different account or creates a calendar. */
private suspend fun readForegroundCalendar(context:Context,store:GoogleCalendarConnectionCoordinator,
    permission:GoogleForegroundPermission,access:GoogleForegroundPermission.Access,
    continueRead:()->Boolean):GoogleForegroundStatus {
    val job=currentCoroutineContext()
    fun allowed()=job.isActive&&continueRead()&&permission.current(access)
    val prior=withContext(Dispatchers.IO){
        if(!allowed())null else store.verifiedBinding()?.takeIf{
            it.accountKey==GoogleCalendarConnectionCoordinator.accountKey(access.parentLease.account)&&
                GoogleRememberedRoute.calendar(it).key==access.parent.key
        }
    }?:return GoogleForegroundStatus.UNAVAILABLE
    val db=withContext(Dispatchers.IO){TravelDatabase.get(context.applicationContext)}
    val revision=withContext(Dispatchers.IO){
        if(!allowed())null else db.travelDao().readSyncAnchor(access.tripUid)?.trip?.revision
    }?:return GoogleForegroundStatus.UNAVAILABLE
    val result=withContext(Dispatchers.Main.immediate){
        suspendCancellableCoroutine<AuthorizationResult?>{continuation->
            if(!continuation.isActive||!job.isActive||!continueRead()){if(continuation.isActive)continuation.resume(null);return@suspendCancellableCoroutine}
            try{
                val request=exactCalendarAuthorizationRequest(Account(access.parentLease.account,"com.google"))
                Identity.getAuthorizationClient(context).authorize(request)
                    .addOnSuccessListener{if(continuation.isActive)continuation.resume(it)}
                    .addOnFailureListener{if(continuation.isActive)continuation.resume(null)}
                    .addOnCanceledListener{if(continuation.isActive)continuation.resume(null)}
            }catch(_:Exception){if(continuation.isActive)continuation.resume(null)}
        }
    }?:return GoogleForegroundStatus.RECONNECT
    when(foregroundAuthDisposition(withContext(Dispatchers.IO){allowed()},result.hasResolution(),
        result.grantedScopes.orEmpty(),VUELTY_GOOGLE_CALENDAR_SCOPE,!result.serverAuthCode.isNullOrEmpty())){
        GoogleForegroundAuthDisposition.STOP->return GoogleForegroundStatus.UNAVAILABLE
        GoogleForegroundAuthDisposition.RECONNECT->return GoogleForegroundStatus.RECONNECT
        GoogleForegroundAuthDisposition.AUTHORIZED->Unit
    }
    return withContext(Dispatchers.IO){
        if(!allowed()||store.verifiedBinding()!=prior)return@withContext GoogleForegroundStatus.UNAVAILABLE
        val session=VueltyGoogleCalendarSession.fromForegroundReadConsent(result.grantedScopes.orEmpty().toSet(),
            result.accessToken.orEmpty(),::allowed)
        try{
            val receipt=store.reconnectRetained(access.parentLease.account,prior,session,::allowed)
            val binding=TripCalendarSyncBinding(access.tripUid,receipt.accountKey,checkNotNull(receipt.calendarId))
            when(RoomTripCalendarInboundRuntime(db,store,access.parentLease.account,session)
                .refreshAfterApproval(binding,revision,receipt,approved=true,continueReview=::allowed)){
                is TripCalendarInboundRefresh.Notices->GoogleForegroundStatus.CHANGES
                TripCalendarInboundRefresh.Unchanged->GoogleForegroundStatus.UNCHANGED
                TripCalendarInboundRefresh.Unavailable->GoogleForegroundStatus.WAITING
            }
        }finally{session.disconnect()}
    }
}

internal fun googleCalendarForegroundSupported()=BuildConfig.GOOGLE_CALENDAR_PREVIEW_ENABLED

@Composable internal fun rememberGoogleCalendarForeground(context:Context,tripUid:String,enabled:Boolean,
    controller:GoogleForegroundController):GoogleForegroundCard? {
    if(!enabled||!BuildConfig.GOOGLE_CALENDAR_PREVIEW_ENABLED)return null
    val scope=rememberCoroutineScope()
    val routes=remember(context){GoogleRememberedAccount.forApp(context)}
    val permission=remember(routes,context){GoogleForegroundPermission(routes){uid->
        TravelDatabase.get(context.applicationContext).travelDao().googleForegroundOrigin(uid)}}
    val store=remember(context){GoogleCalendarConnectionCoordinator(DeviceGoogleCalendarBindingStore(context.applicationContext.noBackupFilesDir))}
    var route by remember(tripUid){mutableStateOf<CalendarForegroundRoute?>(null)}
    var status by remember(tripUid){mutableStateOf(GoogleForegroundStatus.READY)}
    var working by remember(tripUid){mutableStateOf(false)}
    var changing by remember(tripUid){mutableStateOf(false)}
    suspend fun loadRoute():CalendarForegroundRoute?=withContext(Dispatchers.IO){runCatching{
        val dao=TravelDatabase.get(context.applicationContext).travelDao()
        val trip=dao.trip(tripUid)?.takeUnless{it.demo}?:return@runCatching null
        val origin=dao.googleForegroundOrigin(tripUid)
        val binding=store.verifiedBinding()?:return@runCatching null
        val key=GoogleRememberedRoute.calendar(binding);val lease=routes.load(key)?:return@runCatching null
        val access=permission.load(key,lease,GoogleForegroundProvider.CALENDAR,tripUid)
        if(access!=null&&access.tripGeneration!=origin?.generation)return@runCatching null
        CalendarForegroundRoute(binding,key,lease,access,
            origin!=null&&permission.disablePending(key,lease,GoogleForegroundProvider.CALENDAR,origin),trip,origin)
    }.getOrNull()}
    val refresh=controller.localRefresh
    var loadedRefresh by remember(tripUid){mutableStateOf<Long?>(null)}
    LaunchedEffect(tripUid,refresh){route=loadRoute();loadedRefresh=refresh}
    val selected=route
    val ticket=controller.ticket(GoogleForegroundProvider.CALENDAR)
    val access=selected?.access
    LaunchedEffect(ticket,access?.permissionLease?.generation){
        if(ticket==null||access==null||!controller.current(ticket))return@LaunchedEffect
        working=true;status=GoogleForegroundStatus.CHECKING
        try{
            fun active()=controller.current(ticket)
            val result=GoogleForegroundReadArbiter.read(::active){
                readForegroundCalendar(context,store,permission,access,::active)
            }
            if(active()&&result!=null&&withContext(Dispatchers.IO){permission.current(access)})status=result
        }catch(c:CancellationException){throw c}
         catch(_:Exception){if(controller.current(ticket))status=GoogleForegroundStatus.UNAVAILABLE}
        finally{working=false}
    }
    // Local observation has its own lifetime and never calls readForegroundCalendar, retry,
    // authorize or the existing mutation/recovery runtime. It also resumes after manual dismissal
    // without manufacturing a provider ticket. A fresh state cell clears old values immediately.
    val localToken=controller.localObservationToken()
    val localRoute=selected?.takeIf{loadedRefresh==refresh&&!changing&&!it.forgetFailed&&it.access!=null}
    val localStatus=remember(tripUid,localRoute,localToken,refresh){
        mutableStateOf<TripCalendarLocalOutboxStatus?>(null)
    }
    LaunchedEffect(localRoute,localToken,refresh){
        val picked=localRoute?:return@LaunchedEffect
        val localAccess=picked.access?:return@LaunchedEffect
        val origin=picked.origin?:return@LaunchedEffect
        val token=localToken?:return@LaunchedEffect
        val calendarId=picked.binding.calendarId?:return@LaunchedEffect
        val binding=TripCalendarSyncBinding(tripUid,picked.binding.accountKey,calendarId)
        val job=currentCoroutineContext()
        // Exact selected existing read-only route; receipt ETag/time may refresh for the same
        // account/calendar, but parent/child lease generations and trip incarnation may not change.
        // All disk and keystore checks run on IO, not under the Room observation transaction.
        fun stillSelected()=calendarLocalObservationCurrent(binding,origin,picked.route,picked.lease,
            localAccess,permission,store::verifiedBinding){
            job.isActive&&controller.currentLocalObservation(token)
        }
        try{
            val db=withContext(Dispatchers.IO){TravelDatabase.get(context.applicationContext)}
            RoomTripCalendarLocalOutbox(db).observe(binding,origin,::stillSelected).collect{value->
                localStatus.value=if(withContext(Dispatchers.IO){stillSelected()}&&
                    controller.currentLocalObservation(token)&&value!=TripCalendarLocalOutboxStatus.Unavailable)value else null
            }
        }catch(c:CancellationException){throw c}
        catch(_:Exception){localStatus.value=null}
        finally{localStatus.value=null}
    }
    val row=selected?:return null
    return GoogleForegroundCard(GoogleForegroundProvider.CALENDAR,row.access!=null,working||changing,row.forgetFailed,status,
        toggle={on->
            if(!changing){
                if(!on)controller.cancel(GoogleForegroundProvider.CALENDAR)
                changing=true
                scope.launch{
                    try{
                        val ok=withContext(Dispatchers.IO){
                            if(on) {
                                val origin=TravelDatabase.get(context.applicationContext).travelDao().googleForegroundOriginAfterApproval(row.trip)
                                origin!=null&&permission.enabledAfterExplicitApproval(row.route,row.lease,GoogleForegroundProvider.CALENDAR,origin){true}
                            }else row.origin?.let{permission.disable(row.route,row.lease,GoogleForegroundProvider.CALENDAR,it)}?:true
                        }
                        route=loadRoute()
                        if(ok&&on)controller.retry(GoogleForegroundProvider.CALENDAR)
                        if(!ok)status=GoogleForegroundStatus.UNAVAILABLE
                    }finally{changing=false}
                }
            }
        },retry={controller.retry(GoogleForegroundProvider.CALENDAR)},open=controller::requestCalendarOpen,
        localOutboxStatus=localStatus.value.takeIf{localRoute!=null&&localToken!=null})
}
