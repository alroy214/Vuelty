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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicLong

private data class CalendarForegroundRoute(val binding:GoogleCalendarBinding,val route:GoogleRememberedRoute,
    val lease:GoogleRememberedAccount.Lease,val access:GoogleForegroundPermission.Access?,val forgetFailed:Boolean,val trip:TripRow,val origin:TripGoogleForegroundOrigin?,
    val writerScope:GoogleCalendarForegroundWritePermission.Scope?,val writerAccess:GoogleCalendarForegroundWritePermission.Access?,
    val writerEnrollment:GoogleCalendarForegroundWritePermission.Enrollment?,val writerForgetFailed:Boolean)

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

/** Never opens Google resolution or selects a new account. The existing selected app-created
 * Calendar scope is requested exactly as for retained reading, only after writer admission. */
private suspend fun authorizeForegroundWriter(context:Context,account:String,active:()->Boolean):ForegroundCalendarWriterAuthorization? {
    val job=currentCoroutineContext()
    return withContext(Dispatchers.Main.immediate){
        suspendCancellableCoroutine<ForegroundCalendarWriterAuthorization?>{continuation->
            if(!continuation.isActive||!job.isActive||!active()){
                if(continuation.isActive)continuation.resume(null);return@suspendCancellableCoroutine
            }
            try{
                val request=exactCalendarAuthorizationRequest(Account(account,"com.google"))
                Identity.getAuthorizationClient(context).authorize(request)
                    .addOnSuccessListener{result->
                        if(continuation.isActive)continuation.resume(if(job.isActive&&active())
                            ForegroundCalendarWriterAuthorization(result.grantedScopes.orEmpty(),result.accessToken.orEmpty(),
                                result.hasResolution(),!result.serverAuthCode.isNullOrEmpty()) else null)
                    }
                    .addOnFailureListener{if(continuation.isActive)continuation.resume(null)}
                    .addOnCanceledListener{if(continuation.isActive)continuation.resume(null)}
            }catch(_:Exception){if(continuation.isActive)continuation.resume(null)}
        }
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
    val writerPermission=remember(routes,permission,store){GoogleCalendarForegroundWritePermission(routes,permission,store::verifiedBinding)}
    val writerEpoch=remember(tripUid){AtomicLong(0L)}
    val writerAdmission=remember(tripUid){GoogleCalendarWriterAdmission()}
    var writerStatus by remember(tripUid){mutableStateOf(GoogleCalendarWriterStatus.READY)}
    var changingWriter by remember(tripUid){mutableStateOf(false)}
    var explicitWriterLease by remember(tripUid){mutableStateOf<String?>(null)}
    DisposableEffect(writerEpoch){onDispose{writerEpoch.incrementAndGet()}}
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
        val writerScope=if(origin!=null&&access!=null)GoogleCalendarForegroundWritePermission.Scope(
            TripCalendarSyncBinding(tripUid,binding.accountKey,checkNotNull(binding.calendarId)),origin,access) else null
        val writerAccess=writerScope?.let{writerPermission.load(it){true}}
        val writerForgetFailed=writerScope?.let(writerPermission::disablePending)==true
        val enrollment=if(writerForgetFailed||writerAccess!=null)null else
            writerScope?.let{writerPermission.beginExplicitEnrollment(it){true}}
        CalendarForegroundRoute(binding,key,lease,access,
            origin!=null&&permission.disablePending(key,lease,GoogleForegroundProvider.CALENDAR,origin),trip,origin,
            writerScope,writerAccess,enrollment,writerForgetFailed)
    }.getOrNull()}
    val refresh=controller.localRefresh
    var loadedRefresh by remember(tripUid){mutableStateOf<Long?>(null)}
    LaunchedEffect(tripUid,refresh){route=loadRoute();loadedRefresh=refresh}
    val selected=route
    // Capture under the still-owned manual arbiter, before controller publishes the resumed
    // local observation token. This is Room and selected consent evidence only, no provider I/O.
    DisposableEffect(controller,selected?.writerAccess?.lease?.generation){
        val registration=if(selected?.writerAccess!=null)controller.registerWriterManualBoundary{active->
            val fresh=loadRoute()?.writerAccess
            if(fresh==null||!active())null else withContext(Dispatchers.IO){
                captureNativeCalendarWriterManualBoundary(TravelDatabase.get(context.applicationContext),
                    writerPermission,fresh,active)
            }
        } else null
        onDispose{if(registration!=null)controller.unregisterWriterManualBoundary(registration)}
    }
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
    // Writer has a separate consent lease and exact committed candidate stream. Never key the
    // worker on a count. The common lifecycle/manual token stops authorizing immediately;
    // the epoch additionally cancels revoke before the asynchronous durable forget.
    val writeAccess=localRoute?.takeIf{!changingWriter&&!it.writerForgetFailed}?.writerAccess
    LaunchedEffect(writeAccess,localToken,refresh){
        val picked=writeAccess?:return@LaunchedEffect
        val token=localToken?:return@LaunchedEffect
        val job=currentCoroutineContext()
        val epoch=writerEpoch.get()
        val generation=picked.lease.generation
        fun active()=job.isActive&&writerEpoch.get()==epoch&&controller.currentLocalObservation(token)
        if(writerAdmission.held(generation)){writerStatus=GoogleCalendarWriterStatus.REVIEW;return@LaunchedEffect}
        writerStatus=GoogleCalendarWriterStatus.READY
        // A real foreground/network edge or fresh explicit approval can drain an existing
        // queued local edit. Manual dialog dismissal alone cannot trigger a provider action.
        val allowInitial=ticket!=null||explicitWriterLease==generation
        if(explicitWriterLease==generation)explicitWriterLease=null
        try{
            val db=withContext(Dispatchers.IO){TravelDatabase.get(context.applicationContext)}
            // The boundary was captured before the controller released the manual arbiter,
            // including all established row fingerprints (even while a notice was staged).
            // No late IO baseline, and no receipt/checkpoint/unrelated trip-revision wake.
            val initialBoundary=if(allowInitial)null else controller.writerManualBoundary
            if(!allowInitial&&initialBoundary?.let{it.binding==picked.scope.binding&&it.origin==picked.scope.origin&&
                    it.writerGeneration==generation}!=true){
                writerStatus=GoogleCalendarWriterStatus.UNAVAILABLE;return@LaunchedEffect
            }
            val boundary=MutableStateFlow(initialBoundary)
            RoomTripCalendarLocalOutbox(db).observeWriter(writerPermission,picked,boundary,::active).collect{candidate->
                if(candidate==null||!active()||writerAdmission.held(generation))return@collect
                // The exact local selector has already excluded suppressed old candidates
                // before deterministic ordering. Reject a stale emission when a successful
                // update has changed the boundary; the local StateFlow reselects immediately.
                if(candidate.manualBoundary!=boundary.value)return@collect
                if(!writerAdmission.begin(generation))return@collect
                var allowNext=false
                try{
                    writerStatus=GoogleCalendarWriterStatus.SENDING
                    val result=sendNativeCalendarForegroundUpdate(db,store,writerPermission,picked,candidate,::active,
                        authorize={authorizeForegroundWriter(context,picked.scope.read.parentLease.account){
                            writerPermission.transactionWitness(picked,::active)
                        }})
                    // A lifecycle/permission stop may resume only on a later eligible edge.
                    // A reserved PATCH is durably held by Room; if receipt committed the old
                    // candidate no longer exists. Only an untransmitted edit can be selected again.
                    allowNext=!active()||result==GoogleCalendarWriterStatus.READY||result==GoogleCalendarWriterStatus.STALE
                    // A later deliberate edit back to the boundary value still counts after
                    // a successful, readback-verified update of this same event.
                    if(result==GoogleCalendarWriterStatus.READY)boundary.value=boundary.value?.let{
                        writerBoundaryAfterVerifiedSave(it,candidate)}
                    if(active())writerStatus=if(result==GoogleCalendarWriterStatus.STALE)GoogleCalendarWriterStatus.READY else result
                }catch(c:CancellationException){allowNext=true;throw c}
                finally{writerAdmission.complete(generation,allowNext)}
            }
        }catch(c:CancellationException){throw c}
        catch(_:Exception){if(active())writerStatus=GoogleCalendarWriterStatus.UNAVAILABLE}
        finally{
            if(writerEpoch.get()==epoch&&writerStatus==GoogleCalendarWriterStatus.SENDING)
                writerStatus=GoogleCalendarWriterStatus.REVIEW
        }
    }
    val row=selected?:return null
    return GoogleForegroundCard(GoogleForegroundProvider.CALENDAR,row.access!=null,working||changing||changingWriter||writerStatus==GoogleCalendarWriterStatus.SENDING,row.forgetFailed,status,
        toggle={on->
            if(!changing&&!changingWriter){
                if(!on){writerEpoch.incrementAndGet();controller.cancel(GoogleForegroundProvider.CALENDAR)}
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
        localOutboxStatus=localStatus.value.takeIf{localRoute!=null&&localToken!=null},
        writer=row.writerScope?.let{selectedScope->
            GoogleCalendarForegroundWriterCard(row.writerAccess!=null,
                row.lease.account,row.writerEnrollment!=null&&localToken!=null&&loadedRefresh==refresh&&!changing,
                changingWriter||changing,row.writerForgetFailed,writerStatus,
                toggle={on->
                    val token=controller.localObservationToken()
                    if(!changing&&!changingWriter&&(!on||token!=null)){
                        val epoch=writerEpoch.incrementAndGet()
                        changingWriter=true
                        scope.launch{
                            try{
                                val job=currentCoroutineContext()
                                fun active()=job.isActive&&writerEpoch.get()==epoch&&
                                    token!=null&&controller.currentLocalObservation(token)
                                val ok=withContext(Dispatchers.IO){
                                    if(on)row.writerEnrollment?.let{writerPermission.enabledAfterExplicitApproval(it,::active,::active)}==true
                                    else writerPermission.disable(selectedScope)
                                }
                                route=loadRoute()
                                // Ambiguous enrollment cannot grant an immediate write in this
                                // lifetime. Do not revoke a possibly newer enrollment using an
                                // old callback; hold only the exact same selected read lineage.
                                if(on&&!ok)route?.writerAccess?.takeIf{
                                    it.scope.binding==selectedScope.binding&&it.scope.origin==selectedScope.origin&&
                                        it.scope.read.parentLease.generation==selectedScope.read.parentLease.generation&&
                                        it.scope.read.permissionLease.generation==selectedScope.read.permissionLease.generation
                                }?.let{writerAdmission.hold(it.lease.generation)}
                                explicitWriterLease=if(on&&ok)route?.writerAccess?.lease?.generation else null
                                writerStatus=if(ok)GoogleCalendarWriterStatus.READY else GoogleCalendarWriterStatus.UNAVAILABLE
                            }finally{changingWriter=false}
                        }
                    }
                })
        })
}
