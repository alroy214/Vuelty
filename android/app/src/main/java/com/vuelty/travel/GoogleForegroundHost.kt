package com.vuelty.travel

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import java.util.concurrent.atomic.AtomicReference

internal class GoogleForegroundController(private val tripUid:String) {
    private var state by mutableStateOf(GoogleForegroundTransition())
    @Volatile private var latest=GoogleForegroundTransition()
    var localRefresh by mutableLongStateOf(0L);private set
    var calendarOpen by mutableStateOf(false);private set
    private var manualToken:Any?=null
    private var manualTransferred=false
    private val localObservation=GoogleForegroundLocalObservationGate()
    private var localObservationToken by mutableStateOf<Any?>(null)
    private fun publish(next:GoogleForegroundTransition){
        localObservationToken=localObservation.observe(next.environment)
        latest=next;state=next
    }
    fun localObservationToken():Any?=localObservationToken
    fun currentLocalObservation(token:Any):Boolean=localObservation.current(token)
    fun observe(resumed:Boolean,network:Boolean){
        publish(state.observe(GoogleForegroundEnvironment(tripUid,resumed,network,state.environment.manualOwner)))
    }
    fun network(network:Boolean)=observe(state.environment.resumed,network)
    fun retry(provider:GoogleForegroundProvider)=publish(state.retry(provider))
    fun cancel(provider:GoogleForegroundProvider)=publish(state.cancel(provider))
    fun ticket(provider:GoogleForegroundProvider)=state.ticket(provider)
    fun current(ticket:GoogleForegroundTicket):Boolean =
        latest.environment.eligible&&latest.ticket(ticket.provider)==ticket
    fun requestCalendarOpen(){calendarOpen=true}
    fun consumeCalendarOpen(){calendarOpen=false}
    fun beginManual():Boolean {
        if(state.environment.manualOwner)return false
        manualToken=Any();manualTransferred=false
        publish(state.observe(state.environment.copy(manualOwner=true)));return true
    }
    suspend fun awaitManual(){
        val token=checkNotNull(manualToken)
        GoogleForegroundReadArbiter.acquireManual(token)
        if(manualToken!==token){GoogleForegroundReadArbiter.releaseManual(token);error("Manual connection closed")}
    }
    fun transferManualToDialog(){if(manualToken!=null)manualTransferred=true}
    fun releaseUnclaimedManual(){if(!manualTransferred)endManual()}
    fun endManual(){
        val token=manualToken?:return
        manualToken=null;manualTransferred=false
        GoogleForegroundReadArbiter.releaseManual(token)
        publish(state.observe(state.environment.copy(manualOwner=false)))
        localRefresh++
    }
    fun invalidate(){publish(state.observe(GoogleForegroundEnvironment(tripUid,false,false,state.environment.manualOwner)))}
}

private fun validated(context:Context):Boolean=try{
    if(context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE)!=PackageManager.PERMISSION_GRANTED)false
    else {
        val manager=context.getSystemService(ConnectivityManager::class.java)
        val caps=manager?.let { m->m.activeNetwork?.let(m::getNetworkCapabilities) }
        caps?.let{it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)}==true
    }
}catch(_:RuntimeException){false}

/** Default network edges only. No network request, timer, polling, permission or retry. */
private fun networkEdges(context:Context)=callbackFlow {
    val manager=context.getSystemService(ConnectivityManager::class.java)
    if(manager==null||context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE)!=PackageManager.PERMISSION_GRANTED){
        close();return@callbackFlow
    }
    val last=AtomicReference<Boolean?>(null)
    fun report(){
        val value=validated(context)
        if(last.getAndSet(value)!=value&&trySend(value).isFailure)close()
    }
    val callback=object:ConnectivityManager.NetworkCallback(){
        override fun onAvailable(network:Network)=report()
        override fun onLost(network:Network)=report()
        override fun onCapabilitiesChanged(network:Network,capabilities:NetworkCapabilities)=report()
    }
    try{manager.registerDefaultNetworkCallback(callback)}catch(_:RuntimeException){close();return@callbackFlow}
    report()
    awaitClose{runCatching{manager.unregisterNetworkCallback(callback)}}
}.buffer(64)

@Composable internal fun rememberGoogleForegroundController(tripUid:String)=remember(tripUid){GoogleForegroundController(tripUid)}

@Composable internal fun GoogleForegroundLifecycle(context:Context,controller:GoogleForegroundController,enabled:Boolean){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller,lifecycle,enabled){
        if(!enabled)return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            controller.observe(true,false)
            try{networkEdges(context.applicationContext).collect{controller.network(it)}}
            finally{controller.invalidate()}
        }
    }
    DisposableEffect(controller,enabled){onDispose{controller.invalidate()}}
}

internal enum class GoogleForegroundStatus {
    READY,CHECKING,UNCHANGED,CHANGES,RECONNECT,WAITING,UNAVAILABLE
}
internal data class GoogleForegroundCard(
    val provider:GoogleForegroundProvider,val optedIn:Boolean,val working:Boolean,val forgetFailed:Boolean,
    val status:GoogleForegroundStatus,val toggle:(Boolean)->Unit,val retry:()->Unit,val open:()->Unit,
    val localOutboxStatus:TripCalendarLocalOutboxStatus?=null,
){
    val localAttention:GoogleForegroundLocalAttention? get() =
        if(provider==GoogleForegroundProvider.CALENDAR&&optedIn&&!forgetFailed)
            googleForegroundLocalAttention(localOutboxStatus) else null
    val needsAttention:Boolean get()=optedIn&&(localAttention!=null||
        status in setOf(GoogleForegroundStatus.CHANGES,GoogleForegroundStatus.RECONNECT,GoogleForegroundStatus.WAITING))
    val reviewAvailable:Boolean get()=status==GoogleForegroundStatus.CHANGES||localAttention!=null
}

internal enum class GoogleForegroundLocalAttention { CHANGES, PENDING, INBOUND, HELD }

/** No local status is a provider success, approval, action or connection error. */
internal fun googleForegroundLocalAttention(status:TripCalendarLocalOutboxStatus?):GoogleForegroundLocalAttention? =
    when(status){
        is TripCalendarLocalOutboxStatus.ChangesToReview->GoogleForegroundLocalAttention.CHANGES
        is TripCalendarLocalOutboxStatus.Held->when(status.reason){
            TripCalendarLocalOutboxStatus.Reason.PENDING_MUTATION->GoogleForegroundLocalAttention.PENDING
            TripCalendarLocalOutboxStatus.Reason.INBOUND_REVIEW->GoogleForegroundLocalAttention.INBOUND
            else->GoogleForegroundLocalAttention.HELD
        }
        else->null
    }
@Composable internal fun GoogleForegroundStatusCard(card:GoogleForegroundCard?){
    if(card==null)return
    ElevatedCard(Modifier.fillMaxWidth().padding(vertical=4.dp)){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(stringResource(if(card.provider==GoogleForegroundProvider.DRIVE)R.string.google_foreground_drive else R.string.google_foreground_calendar))
            if(card.forgetFailed){
                Text(stringResource(R.string.google_foreground_disable_failed))
                TextButton(enabled=!card.working,onClick={card.toggle(false)}){Text(stringResource(R.string.google_route_retry_forget))}
            }else {
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(stringResource(R.string.google_foreground_opt_in),Modifier.weight(1f))
                    Switch(checked=card.optedIn,enabled=card.optedIn||!card.working,onCheckedChange=card.toggle)
                }
                Text(stringResource(when(card.status){
                    GoogleForegroundStatus.READY->R.string.google_foreground_ready
                    GoogleForegroundStatus.CHECKING->R.string.google_foreground_checking
                    GoogleForegroundStatus.UNCHANGED->if(card.provider==GoogleForegroundProvider.CALENDAR)R.string.google_foreground_calendar_remote_unchanged else R.string.google_foreground_unchanged
                    GoogleForegroundStatus.CHANGES->R.string.google_foreground_changes
                    GoogleForegroundStatus.RECONNECT->R.string.google_route_reconnect_required
                    GoogleForegroundStatus.WAITING->R.string.google_foreground_waiting
                    GoogleForegroundStatus.UNAVAILABLE->R.string.google_foreground_unavailable
                }))
                card.localAttention?.let{attention->
                    Text(stringResource(when(attention){
                        GoogleForegroundLocalAttention.CHANGES->R.string.google_foreground_local_changes
                        GoogleForegroundLocalAttention.PENDING->R.string.google_foreground_local_pending
                        GoogleForegroundLocalAttention.INBOUND->R.string.google_foreground_local_inbound
                        GoogleForegroundLocalAttention.HELD->R.string.google_foreground_local_held
                    }))
                }
                Row{
                    if(card.optedIn)TextButton(enabled=!card.working,onClick=card.retry){Text(stringResource(R.string.google_foreground_retry))}
                    TextButton(enabled=!card.working,onClick=card.open){Text(stringResource(if(card.reviewAvailable)R.string.google_foreground_review else R.string.google_foreground_open))}
                }
            }
        }
    }
}
