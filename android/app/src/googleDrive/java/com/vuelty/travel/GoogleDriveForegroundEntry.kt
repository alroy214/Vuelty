package com.vuelty.travel

import android.accounts.Account
import android.content.Context
import androidx.compose.runtime.*
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal sealed interface RetainedDriveRead {
    data class Checked(val result:GoogleTripLinkedRefresh.Read):RetainedDriveRead
    data object Reconnect:RetainedDriveRead
    data object Unavailable:RetainedDriveRead
}

/** Fresh exact authorization of a previously selected workbook only. No automatic resolution UI,
 * picker, token persistence or provider write. This also supports fresh readback on explicit apply. */
internal suspend fun readRetainedGoogleTrip(context:Context,coordinator:GoogleTripLinkedRefresh,
    expected:GoogleTripReadContract.Binding,lease:GoogleRememberedAccount.Lease,
    continueRead:()->Boolean):RetainedDriveRead {
    val job=currentCoroutineContext()
    fun current()=job.isActive&&continueRead()
    fun bound()=current()&&coordinator.localEvidence(expected.tripUid)==GoogleTripBindingStore.LocalEvidence.Matched(expected)
    if(!withContext(Dispatchers.IO){bound()})return RetainedDriveRead.Unavailable
    val request=GoogleTripPickerAuthorization.beginRetained(Account(lease.account,"com.google"),expected,::bound)
    try{
        val result=withContext(Dispatchers.Main.immediate){
            suspendCancellableCoroutine<AuthorizationResult?>{continuation->
                continuation.invokeOnCancellation{request.cancel()}
                if(!continuation.isActive||!job.isActive)return@suspendCancellableCoroutine
                try{
                    Identity.getAuthorizationClient(context).authorize(request.request())
                        .addOnSuccessListener{if(continuation.isActive)continuation.resume(it)}
                        .addOnFailureListener{if(continuation.isActive)continuation.resume(null)}
                        .addOnCanceledListener{if(continuation.isActive)continuation.resume(null)}
                }catch(_:Exception){if(continuation.isActive)continuation.resume(null)}
            }
        }?:return RetainedDriveRead.Reconnect
        when(foregroundAuthDisposition(withContext(Dispatchers.IO){bound()},result.hasResolution(),
            result.grantedScopes.orEmpty(),GoogleTripReadContract.SCOPE,!result.serverAuthCode.isNullOrEmpty())){
            GoogleForegroundAuthDisposition.STOP->return RetainedDriveRead.Unavailable
            GoogleForegroundAuthDisposition.RECONNECT->return RetainedDriveRead.Reconnect
            GoogleForegroundAuthDisposition.AUTHORIZED->Unit
        }
        return withContext(Dispatchers.IO){
            if(!bound())RetainedDriveRead.Unavailable
            else {
                val port=request.complete(result)
                val read=try{coordinator.readAfterExplicitAuthorization(expected,port)}finally{port.close()}
                if(bound())RetainedDriveRead.Checked(read)else RetainedDriveRead.Unavailable
            }
        }
    }catch(c:CancellationException){throw c}
     catch(_:Exception){return RetainedDriveRead.Unavailable}
    finally{request.cancel()}
}

private data class DriveForegroundRoute(val binding:GoogleTripReadContract.Binding,val route:GoogleRememberedRoute,
    val lease:GoogleRememberedAccount.Lease?,val access:GoogleForegroundPermission.Access?,val forgetFailed:Boolean,val eligible:Boolean,
    val trip:TripRow,val origin:TripGoogleForegroundOrigin?)

internal fun googleDriveForegroundSupported()=true

@Composable internal fun rememberGoogleDriveForeground(context:Context,repository:TripRepository,tripUid:String,
    enabled:Boolean,controller:GoogleForegroundController,onUpdated:()->Unit):GoogleForegroundCard? {
    if(!enabled)return null
    val scope=rememberCoroutineScope()
    val routes=remember(context){GoogleRememberedAccount.forApp(context)}
    val permissions=remember(routes,context){GoogleForegroundPermission(routes){uid->
        TravelDatabase.get(context.applicationContext).travelDao().googleForegroundOrigin(uid)}}
    val bindingStore=remember(context){GoogleTripBindingStore.forApp(context)}
    val coordinator=remember(repository,bindingStore){GoogleTripLinkedRefresh(repository,bindingStore)}
    var route by remember(tripUid){mutableStateOf<DriveForegroundRoute?>(null)}
    var status by remember(tripUid){mutableStateOf(GoogleForegroundStatus.READY)}
    var working by remember(tripUid){mutableStateOf(false)}
    var changing by remember(tripUid){mutableStateOf(false)}
    var manual by remember(tripUid){mutableStateOf<GoogleTripReadContract.Binding?>(null)}
    val latestUpdated by rememberUpdatedState(onUpdated)
    suspend fun loadRoute():DriveForegroundRoute?=withContext(Dispatchers.IO){
        val dao=TravelDatabase.get(context.applicationContext).travelDao()
        val trip=dao.trip(tripUid)?.takeUnless{it.demo}?:return@withContext null
        val origin=dao.googleForegroundOrigin(tripUid)
        val evidence=coordinator.localEvidence(tripUid)
        val matched=evidence as? GoogleTripBindingStore.LocalEvidence.Matched
        // Unmatched storage is only useful to disable an earlier explicit opt-in, never to authorize.
        val binding=matched?.binding?:runCatching{bindingStore.lookup(tripUid)}.getOrNull()?:return@withContext null
        val key=GoogleRememberedRoute.drive(binding);val lease=routes.load(key)
        val access=lease?.let{permissions.load(key,it,GoogleForegroundProvider.DRIVE,tripUid)}
        if(access!=null&&access.tripGeneration!=origin?.generation)return@withContext null
        DriveForegroundRoute(binding,key,lease,access,
            lease!=null&&origin!=null&&permissions.disablePending(key,lease,GoogleForegroundProvider.DRIVE,origin),matched!=null,trip,origin)
    }
    val refresh=controller.localRefresh
    LaunchedEffect(tripUid,refresh){route=loadRoute()}
    val currentRoute=route
    val ticket=controller.ticket(GoogleForegroundProvider.DRIVE)
    // No check on a route/revision load alone: changing the actual opt-in explicitly requests one retry.
    val access=currentRoute?.access
    LaunchedEffect(ticket,access?.permissionLease?.generation){
        if(ticket==null||access==null||currentRoute==null||!currentRoute.eligible||!controller.current(ticket))return@LaunchedEffect
        working=true;status=GoogleForegroundStatus.CHECKING
        try{
            fun active()=controller.current(ticket)
            val result=GoogleForegroundReadArbiter.read(::active){
                readRetainedGoogleTrip(context,coordinator,currentRoute.binding,access.parentLease){
                    active()&&permissions.current(access)
                }
            }
            if(active()&&result!=null&&withContext(Dispatchers.IO){permissions.current(access)}){
                status=when(result){
                    RetainedDriveRead.Reconnect->GoogleForegroundStatus.RECONNECT
                    RetainedDriveRead.Unavailable->GoogleForegroundStatus.UNAVAILABLE
                    is RetainedDriveRead.Checked->when(result.result){
                        GoogleTripLinkedRefresh.Read.Unchanged->GoogleForegroundStatus.UNCHANGED
                        is GoogleTripLinkedRefresh.Read.Review->GoogleForegroundStatus.CHANGES
                        GoogleTripLinkedRefresh.Read.WaitingRemote->GoogleForegroundStatus.WAITING
                        else->GoogleForegroundStatus.UNAVAILABLE
                    }
                }
            }
        }finally{working=false}
    }
    // This observer is strictly local: the remembered read-only opt-in and exact selected
    // incarnation scope only admission. Dirty canonical rows never become provider authority.
    val observationToken=controller.workbookLocalObservationToken()
    var localWorkbookStatus by remember(tripUid,access,observationToken,currentRoute?.binding,changing){
        mutableStateOf<TripWorkbookLocalOutboxStatus?>(null)
    }
    LaunchedEffect(access,observationToken,currentRoute?.binding,changing){
        localWorkbookStatus=null
        val selected=currentRoute?:return@LaunchedEffect
        val permit=access?:return@LaunchedEffect
        val token=observationToken?:return@LaunchedEffect
        val origin=selected.origin?:return@LaunchedEffect
        if(changing||selected.forgetFailed)return@LaunchedEffect
        val db=TravelDatabase.get(context.applicationContext)
        fun current()=controller.currentWorkbookLocalObservation(token)&&
            permissions.current(permit)&&runCatching{bindingStore.lookup(tripUid)==selected.binding}.getOrDefault(false)
        try{
            db.invalidationTracker.createFlow("trips","events","stays","metadata","trip_google_foreground_origin",
                "trip_sync_canonical","trip_sync_canonical_rows","trip_sync_journal")
                .map{
                    if(!current())TripWorkbookLocalOutboxStatus.Unavailable
                    else db.travelDao().readWorkbookLocalOutbox(selected.binding,origin).takeIf{current()}
                        ?:TripWorkbookLocalOutboxStatus.Unavailable
                }.distinctUntilChanged().flowOn(Dispatchers.IO).buffer(0).collect { value ->
                    localWorkbookStatus=if(withContext(Dispatchers.IO){current()})value else null
                }
        }finally{localWorkbookStatus=null}
    }
    fun open(){
        val chosen=route?:return
        if(!controller.beginManual())return
        scope.launch(start=CoroutineStart.UNDISPATCHED){
            try {
                controller.awaitManual()
                val fresh=loadRoute()
                if(fresh==null||!fresh.eligible||fresh.binding!=chosen.binding){controller.endManual();return@launch}
                manual=fresh.binding
            }catch(c:CancellationException){controller.endManual();throw c}
             catch(_:Exception){controller.endManual()}
        }
    }
    DisposableEffect(controller){onDispose{controller.releaseUnclaimedManual()}}
    manual?.let{binding->
        DisposableEffect(binding){controller.transferManualToDialog();onDispose{}}
        GoogleTripLinkedRefreshEntry(context,repository,binding,enabled=true,onFinished={
            manual=null
        },onUpdated={manual=null;latestUpdated()},onDisposed={controller.endManual()})
    }
    val selected=currentRoute?:return null
    return GoogleForegroundCard(GoogleForegroundProvider.DRIVE,selected.access!=null,working||changing,
        selected.forgetFailed,if(selected.access!=null&&localWorkbookStatus!=TripWorkbookLocalOutboxStatus.Unchanged)
            GoogleForegroundStatus.WAITING
            else if(selected.eligible)status else GoogleForegroundStatus.WAITING,toggle={on->
            val lease=selected.lease
            if(on&&!selected.eligible){status=GoogleForegroundStatus.WAITING}
            else if(lease==null){if(on)open()}else if(!changing){
                if(!on)controller.cancel(GoogleForegroundProvider.DRIVE)
                changing=true
                scope.launch {
                    try{
                        val ok=withContext(Dispatchers.IO){
                            if(on) {
                                val origin=TravelDatabase.get(context.applicationContext).travelDao().googleForegroundOriginAfterApproval(selected.trip)
                                origin!=null&&permissions.enabledAfterExplicitApproval(selected.route,lease,GoogleForegroundProvider.DRIVE,origin){true}
                            }else selected.origin?.let{permissions.disable(selected.route,lease,GoogleForegroundProvider.DRIVE,it)}?:true
                        }
                        route=loadRoute()
                        if(ok&&on)controller.retry(GoogleForegroundProvider.DRIVE)
                        if(!ok)status=GoogleForegroundStatus.UNAVAILABLE
                    }finally{changing=false}
                }
            }
        },retry={controller.retry(GoogleForegroundProvider.DRIVE)},open=::open,
        workbookLocalStatus=localWorkbookStatus)
}
