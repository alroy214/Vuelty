package com.vuelty.travel

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.AccountPicker
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal fun exactCalendarAuthorizationRequest(account:Account):AuthorizationRequest=
    AuthorizationRequest.builder().setAccount(account)
        .setRequestedScopes(listOf(Scope(VUELTY_GOOGLE_CALENDAR_SCOPE)))
        .setOptOutIncludingGrantedScopes(true).build()

private data class GoogleCalendarReview(val account: Account, val choice: GoogleCalendarConnectionChoice,
    val retained:GoogleRememberedAccount.Lease?=null,val prior:GoogleCalendarBinding?=null)

// Release-only: explicit receipt-bound create and read-only notices; no legacy callbacks or background sync.
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun GoogleCalendarConnectEntry(
    workspace: CalendarWorkspace, saving: Boolean = false,
    readDayZones: (Set<LocalDate>, Long) -> Map<LocalDate, ZoneId> = { _, _ -> emptyMap() },
    onApply: (GoogleCalendarInboundApproval) -> Unit = {},
    readOutboundVisit: (GoogleCalendarOutboundReview) -> GoogleCalendarVisit? = { null },
    foreground: GoogleForegroundController? = null,
) {
    var open by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf(false) }
    var manualAdmission by remember{mutableStateOf(false)}
    val entryScope=rememberCoroutineScope()
    fun openDialog(){
        if(open||opening)return
        if(foreground==null||!BuildConfig.GOOGLE_CALENDAR_PREVIEW_ENABLED){open=true;return}
        if(!foreground.beginManual())return
        manualAdmission=true;opening=true
        entryScope.launch(start=CoroutineStart.UNDISPATCHED) {
            try{foreground.awaitManual();open=true}
            catch(c:CancellationException){foreground.endManual();manualAdmission=false;throw c}
            catch(_:Exception){foreground.endManual();manualAdmission=false}
            finally{opening=false}
        }
    }
    DisposableEffect(foreground){onDispose{if(manualAdmission)foreground?.releaseUnclaimedManual()}}
    val requested=foreground?.calendarOpen==true
    LaunchedEffect(requested){if(requested){foreground?.consumeCalendarOpen();openDialog()}}
    OutlinedButton(onClick = { openDialog() },
        modifier = Modifier.padding(horizontal = 12.dp).testTag("google-calendar-setup")) {
        Text(stringResource(R.string.google_calendar_title))
    }
    if (!open) return
    if (!BuildConfig.GOOGLE_CALENDAR_PREVIEW_ENABLED) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.google_calendar_title)) },
            text = { Text(stringResource(R.string.google_calendar_setup_missing)) },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.ok)) } },
        )
        return
    }
    DisposableEffect(open){if(manualAdmission)foreground?.transferManualToDialog();onDispose{}}
    GoogleCalendarConnectDialog(workspace,saving,onDismiss={open=false},onSessionDisposed={
        if(manualAdmission){foreground?.endManual();manualAdmission=false}
    })
}

@Composable
private fun GoogleCalendarConnectDialog(
    workspace: CalendarWorkspace, saving: Boolean, onDismiss: () -> Unit, onSessionDisposed:()->Unit,
) {
    val context = LocalContext.current
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    val store = remember(context) {
        GoogleCalendarConnectionCoordinator(DeviceGoogleCalendarBindingStore(context.applicationContext.noBackupFilesDir))
    }
    val checkpointStore = remember(context) {
        DeviceGoogleCalendarReviewCheckpointStore(context.applicationContext.noBackupFilesDir)
    }
    val task = rememberCoroutineScope()
    val routes=remember(context){GoogleRememberedAccount.forApp(context)}
    var retainedBinding by remember { mutableStateOf<GoogleCalendarBinding?>(null) }
    var remembered by remember { mutableStateOf<GoogleRememberedAccount.Lease?>(null) }
    var routeReady by remember { mutableStateOf(false) }
    var forgetFailed by remember { mutableStateOf(false) }
    val alive=remember { AtomicBoolean(true) }
    LaunchedEffect(Unit) {
        val saved=withContext(Dispatchers.IO){runCatching {
            val binding=store.verifiedBinding()
            binding to binding?.let { routes.load(GoogleRememberedRoute.calendar(it)) }
        }.getOrNull()}
        retainedBinding=saved?.first;remembered=saved?.second
        forgetFailed=saved?.first?.let { routes.forgetPending(GoogleRememberedRoute.calendar(it)) }==true
        routeReady=true
    }
    var busy by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<GoogleCalendarReview?>(null) }
    var pending by remember { mutableStateOf<GoogleCalendarReview?>(null) }
    var disconnecting by remember { mutableStateOf(false) }
    var confirmedAccount by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<VueltyGoogleCalendarSession?>(null) }
    var ownership by remember { mutableStateOf<GoogleCalendarBinding?>(null) }
    var choices by remember { mutableStateOf<TripCalendarCreateChoices?>(null) }
    var selected by remember { mutableStateOf<TripCalendarCreateApproval?>(null) }
    var reviewedRevision by remember { mutableStateOf<Long?>(null) }
    var inboundNotices by remember { mutableStateOf<TripCalendarInboundPending?>(null) }
    val currentWorkspace by rememberUpdatedState(workspace)
    var message by remember { mutableIntStateOf(0) }
    val installedSession = rememberUpdatedState(session)
    var validCallback by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        onDispose {
            validCallback = false
            alive.set(false)
            // Release the shared manual lane only after the dialog's coroutine and any in-flight session work have ended.
            val current=installedSession.value
            fun releaseAfterWork(){
                CoroutineScope(Dispatchers.IO).launch{
                    try{current?.disconnect()}finally{withContext(Dispatchers.Main.immediate){onSessionDisposed()}}
                }
            }
            val job=task.coroutineContext[kotlinx.coroutines.Job]
            if(job==null)releaseAfterWork() else job.invokeOnCompletion{releaseAfterWork()}
        }
    }

    LaunchedEffect(workspace.trip.id,workspace.calendar.revision) {
        selected=null;choices=null;reviewedRevision=null;inboundNotices=null
    }

    fun completeConsent(result: AuthorizationResult) {
        val approval = pending ?: return
        pending = null
        task.launch {
            val retained=approval.retained;val prior=approval.prior
            val route=prior?.let { GoogleRememberedRoute.calendar(it) }
            fun stillApproved()=alive.get()&&route!=null&&retained!=null&&routes.current(route,retained)
            val candidate=withContext(Dispatchers.IO){runCatching {
                require(!result.hasResolution()&&result.serverAuthCode.isNullOrEmpty()&&
                    result.grantedScopes.orEmpty()==listOf(VUELTY_GOOGLE_CALENDAR_SCOPE))
                if(retained!=null)VueltyGoogleCalendarSession.fromRetainedConsent(result.grantedScopes.orEmpty().toSet(),
                    result.accessToken.orEmpty(),::stillApproved)
                else VueltyGoogleCalendarSession.fromGoogleConsent(result.grantedScopes.orEmpty().toSet(),
                    result.accessToken.orEmpty())
            }.getOrNull()}
            if (candidate == null) {
                busy = false
                message = R.string.google_calendar_consent_failed
                return@launch
            }
            var retain = false
            try {
                val receipt = withContext(Dispatchers.IO) {
                    if(retained!=null)store.reconnectRetained(approval.account.name,checkNotNull(prior),candidate,::stillApproved)
                    else store.connectAfterApprovalWithReceipt(approval.account.name, approval.choice, candidate)
                }
                if (!validCallback) return@launch
                confirmedAccount = approval.account.name
                ownership = receipt
                retainedBinding=receipt
                session = candidate
                retain = true
                message = R.string.google_calendar_connected
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = R.string.google_calendar_connect_failed
            } finally {
                busy = false
                if (!retain) candidate.disconnect()
            }
        }
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { outcome ->
        val data = outcome.data
        if (outcome.resultCode != Activity.RESULT_OK || data == null) {
            pending = null
            busy = false
            message = R.string.google_calendar_consent_failed
        } else {
            val result = runCatching { client.getAuthorizationResultFromIntent(data) }.getOrNull()
            if (result == null || result.hasResolution()) {
                pending = null
                busy = false
                message = R.string.google_calendar_consent_failed
            } else completeConsent(result)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { outcome ->
        val data = outcome.data
        val name = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        val type = data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
        if (outcome.resultCode == Activity.RESULT_OK && !name.isNullOrBlank() && type == "com.google") {
            busy = true
            task.launch {
                try {
                    val choice = withContext(Dispatchers.IO) { store.choice(name) }
                    when (choice) {
                        GoogleCalendarConnectionChoice.DIFFERENT_ACCOUNT -> message = R.string.google_calendar_wrong_account
                        GoogleCalendarConnectionChoice.CREATION_UNCERTAIN -> message = R.string.google_calendar_uncertain
                        else -> review = GoogleCalendarReview(Account(name, type), choice)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    message = R.string.google_calendar_connect_failed
                } finally {
                    busy = false
                }
            }
        } else {
            busy = false
            message = R.string.google_calendar_consent_failed
        }
    }
    fun requestConsent(approval: GoogleCalendarReview) {
        if (busy || review != approval || forgetFailed) return
        review = null
        pending = approval
        busy = true
        try {
            val request = exactCalendarAuthorizationRequest(approval.account)
            client.authorize(request)
                .addOnSuccessListener { result ->
                    if (!validCallback || pending != approval) return@addOnSuccessListener
                    val resolution = result.pendingIntent
                    if(result.hasResolution()&&approval.retained!=null){
                        pending=null;busy=false;message=R.string.google_route_reconnect_required
                    } else if (result.hasResolution() && resolution != null) {
                        try {
                            consent.launch(IntentSenderRequest.Builder(resolution.intentSender).build())
                        } catch (_: Exception) {
                            pending = null
                            busy = false
                            message = R.string.google_calendar_consent_failed
                        }
                    } else if (result.hasResolution()) {
                        pending = null
                        busy = false
                        message = R.string.google_calendar_consent_failed
                    } else completeConsent(result)
                }
                .addOnFailureListener {
                    if (validCallback && pending == approval) {
                        pending = null
                        busy = false
                        message = R.string.google_calendar_consent_failed
                    }
                }
        } catch (_: Exception) {
            pending = null
            busy = false
            message = R.string.google_calendar_consent_failed
        }
    }
    fun forgetConnection(result: Int) {
        session = null
        confirmedAccount = null
        ownership = null; choices = null; selected = null; reviewedRevision = null; inboundNotices=null
        message = result
    }

    fun rememberConnected(){
        val receipt=ownership?:return;val current=session?:return;val name=confirmedAccount?:return
        if(busy||disconnecting||saving||forgetFailed)return
        val route=GoogleRememberedRoute.calendar(receipt)
        val enrollment=routes.beginExplicitEnrollment(route)
        busy=true
        task.launch {
            try{
                val stored=withContext(Dispatchers.IO){store.withVerifiedBinding(receipt) {
                    routes.remember(route,enrollment,name){
                        alive.get()&&receipt.accountKey==GoogleCalendarConnectionCoordinator.accountKey(name)
                    }
                }==true}
                if(validCallback&&session===current&&ownership==receipt){
                    val loaded=if(stored)withContext(Dispatchers.IO){routes.load(route)}else null
                    if(validCallback&&session===current&&ownership==receipt){
                        remembered=loaded
                        message=if(loaded!=null)R.string.google_route_remembered else R.string.google_route_save_failed
                    }
                }
            }finally{busy=false}
        }
    }
    fun reconnectRemembered(){
        val lease=remembered?:return;val prior=retainedBinding?:return
        if(busy||disconnecting||saving||forgetFailed)return
        busy=true
        task.launch {
            try{
                val valid=withContext(Dispatchers.IO){store.verifiedBinding()==prior&&
                    prior.accountKey==GoogleCalendarConnectionCoordinator.accountKey(lease.account)&&
                    routes.current(GoogleRememberedRoute.calendar(prior),lease)}
                if(!validCallback)return@launch
                if(!valid){message=R.string.google_route_reconnect_required;return@launch}
                val approval=GoogleCalendarReview(Account(lease.account,"com.google"),GoogleCalendarConnectionChoice.RECONNECT,lease,prior)
                review=approval;busy=false;requestConsent(approval)
            }catch(c:CancellationException){throw c}
             catch(_:Exception){if(validCallback)message=R.string.google_route_reconnect_required}
            finally{if(pending==null)busy=false}
        }
    }
    fun forgetRemembered(){
        val prior=retainedBinding?:return
        if(busy||disconnecting||session!=null)return
        busy=true
        task.launch {
            try{
                val gone=withContext(Dispatchers.IO){routes.forget(GoogleRememberedRoute.calendar(prior))}
                if(validCallback){
                    forgetFailed=!gone
                    if(gone)remembered=null
                    message=if(gone)R.string.google_calendar_disconnected else R.string.google_route_forget_failed
                }
            }finally{busy=false}
        }
    }
    fun disconnectHere() {
        if (busy || disconnecting || saving) return
        val current = session ?: return
        val account = confirmedAccount ?: return
        disconnecting = true
        task.launch {
            try {
                withContext(Dispatchers.IO) {
                    val prior=retainedBinding
                    val gone=prior==null||routes.forget(GoogleRememberedRoute.calendar(prior))
                    disconnectGoogleCalendarReview(account, current, store, checkpointStore)
                    check(gone)
                }
                remembered=null;forgetFailed=false
                if (validCallback && session === current) forgetConnection(R.string.google_calendar_disconnected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if(validCallback&&session===current){
                    forgetFailed=retainedBinding?.let { routes.forgetPending(GoogleRememberedRoute.calendar(it)) }==true
                    forgetConnection(if(forgetFailed)R.string.google_route_forget_failed else R.string.google_calendar_disconnect_cache_failed)
                }
            } finally {
                disconnecting = false
            }
        }
    }


    fun sameWorkspace(tripId:String, revision:Long) = currentWorkspace.trip.id==tripId && currentWorkspace.calendar.revision==revision
    fun chooseEvents() {
        if(busy||disconnecting||saving)return
        val current=session?:return;val account=confirmedAccount?:return;val receipt=ownership?:return
        val calendarId=receipt.calendarId?:return
        val tripId=currentWorkspace.trip.id;val revision=currentWorkspace.calendar.revision
        val binding=TripCalendarSyncBinding(tripId,receipt.accountKey,calendarId)
        busy=true;selected=null;choices=null;reviewedRevision=null;inboundNotices=null;message=0
        task.launch {
            try {
                val result=withContext(Dispatchers.IO) {
                    RoomTripCalendarCreateRuntime(TravelDatabase.get(context.applicationContext),store,account,current)
                        .reviewChoices(binding,revision,receipt)
                }
                if(validCallback&&session===current&&ownership==receipt&&sameWorkspace(tripId,revision)) {
                    choices=result;reviewedRevision=revision
                }
            } catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){if(validCallback&&session===current&&ownership==receipt&&sameWorkspace(tripId,revision))choices=TripCalendarCreateChoices.Unavailable}
            finally {busy=false}
        }
    }

    fun reviewGoogleChanges(){
        if(busy||disconnecting||saving)return
        val current=session?:return;val account=confirmedAccount?:return;val receipt=ownership?:return
        val calendarId=receipt.calendarId?:return
        val tripId=currentWorkspace.trip.id;val revision=currentWorkspace.calendar.revision
        val binding=TripCalendarSyncBinding(tripId,receipt.accountKey,calendarId)
        busy=true;selected=null;choices=null;reviewedRevision=null;inboundNotices=null;message=0
        task.launch {
            try {
                val result=withContext(Dispatchers.IO){
                    val reviewJob=kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                    RoomTripCalendarInboundRuntime(TravelDatabase.get(context.applicationContext),store,account,current)
                        .refreshAfterApproval(binding,revision,receipt,approved=true,continueReview={reviewJob?.isActive==true})
                }
                if(validCallback&&session===current&&ownership==receipt&&sameWorkspace(tripId,revision)){
                    when(result){
                        is TripCalendarInboundRefresh.Notices -> inboundNotices=result.pending
                        TripCalendarInboundRefresh.Unchanged -> message=R.string.google_calendar_inbound_unchanged
                        TripCalendarInboundRefresh.Unavailable -> message=R.string.google_calendar_inbound_unavailable
                    }
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(validCallback&&session===current&&ownership==receipt&&sameWorkspace(tripId,revision))
                    message=R.string.google_calendar_inbound_unavailable
            }finally{busy=false}
        }
    }

    fun addSelected(approval:TripCalendarCreateApproval) {
        if(busy||disconnecting||saving||selected!=approval)return
        val current=session?:return;val account=confirmedAccount?:return;val receipt=ownership?:return
        val revision=reviewedRevision?:return
        if(receipt!=approval.ownership||!sameWorkspace(approval.binding.tripUid,revision)) {
            selected=null;choices=null;reviewedRevision=null;message=R.string.google_calendar_event_review_again;return
        }
        // One explicit action; no automatic retry. The actual durable CAS is inside the runtime.
        busy=true;selected=null;choices=null;reviewedRevision=null;inboundNotices=null;message=0
        task.launch {
            try {
                val result=withContext(Dispatchers.IO) {
                    val reviewJob=kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                    RoomTripCalendarCreateRuntime(TravelDatabase.get(context.applicationContext),store,account,current)
                        .createAfterApproval(approval,continueReview={reviewJob?.isActive==true})
                }
                if(validCallback&&session===current&&ownership==receipt&&sameWorkspace(approval.binding.tripUid,revision)) {
                    message=when(result) {
                        TripCalendarMutationResult.SAVED,TripCalendarMutationResult.NO_CHANGE -> if(approval.recoveryKey!=null)R.string.google_calendar_recovery_verified else if(approval.previous!=null)R.string.google_calendar_plan_updated else R.string.google_calendar_event_added
                        TripCalendarMutationResult.PENDING -> R.string.google_calendar_event_waiting
                        TripCalendarMutationResult.CONFLICT -> R.string.google_calendar_event_conflict
                        TripCalendarMutationResult.REVIEW -> R.string.google_calendar_event_review_again
                    }
                }
            } catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){if(validCallback&&session===current&&ownership==receipt&&sameWorkspace(approval.binding.tripUid,revision))message=R.string.google_calendar_event_waiting}
            finally {busy=false}
        }
    }

    val proposal = review
    AlertDialog(
        onDismissRequest = { if (!busy && !disconnecting && !saving) onDismiss() },
        title = { Text(stringResource(R.string.google_calendar_title)) },
        text = {
            if (session != null) {
                LazyColumn(Modifier.heightIn(max=390.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    val selection=selected
                    if(selection!=null) {
                        item {
                            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {

                                if(selection.event.status=="PLAN")Text(stringResource(R.string.google_calendar_plan_tentative))
                                if(selection.recoveryKey!=null)Text(stringResource(R.string.google_calendar_recovery_intro))
                                selection.previous?.let { previous ->
                                    Text(stringResource(R.string.google_calendar_plan_previous))
                                    Text(previous.base.title)
                                    Text(stringResource(when(previous.base.category){
                                        Category.STAY -> R.string.trip_calendar_category_stay
                                        Category.TRANSIT -> R.string.trip_calendar_category_transit
                                        Category.SIGHTSEEING -> R.string.trip_calendar_category_sightseeing
                                        Category.FOOD -> R.string.trip_calendar_category_food
                                        Category.SOCIAL -> R.string.trip_calendar_category_social
                                        Category.OTHER -> R.string.trip_calendar_category_other
                                    }))
                                    CalendarMirrorEndpoint(previous.base.start,R.string.google_calendar_event_starts)
                                    previous.base.end?.let { CalendarMirrorEndpoint(it,R.string.google_calendar_event_ends) }
                                    if(previous.base.city.isNotBlank()&&previous.base.city!=previous.base.location)Text(previous.base.city)
                                    if(previous.base.location.isNotBlank())Text(stringResource(R.string.google_calendar_event_location,previous.base.location))
                                    if(previous.base.notes.isNotBlank())Text(stringResource(R.string.google_calendar_event_notes,previous.base.notes))
                                    Text(stringResource(if(selection.recoveryKey!=null)R.string.google_calendar_recovery_intended else R.string.google_calendar_plan_new))
                                }
                                Text(selection.event.title)
                                Text(stringResource(when(selection.event.category) {
                                    Category.STAY -> R.string.trip_calendar_category_stay
                                    Category.TRANSIT -> R.string.trip_calendar_category_transit
                                    Category.SIGHTSEEING -> R.string.trip_calendar_category_sightseeing
                                    Category.FOOD -> R.string.trip_calendar_category_food
                                    Category.SOCIAL -> R.string.trip_calendar_category_social
                                    Category.OTHER -> R.string.trip_calendar_category_other
                                }))
                                CalendarMirrorEndpoint(selection.event.start,R.string.google_calendar_event_starts)
                                selection.event.end?.let { CalendarMirrorEndpoint(it,R.string.google_calendar_event_ends) }
                                if(selection.event.city.isNotBlank()&&selection.event.city!=selection.event.location)Text(selection.event.city)
                                if(selection.event.location.isNotBlank())Text(stringResource(R.string.google_calendar_event_location,selection.event.location))
                                if(selection.event.notes.isNotBlank())Text(stringResource(R.string.google_calendar_event_notes,selection.event.notes))
                                Text(stringResource(R.string.google_calendar_event_destination,confirmedAccount.orEmpty()))
                            }
                        }
                    } else {
                        item { Text(stringResource(R.string.google_calendar_review_account,confirmedAccount.orEmpty())) }
                        item { Text(stringResource(R.string.google_calendar_connected)) }
                        val statusMessage=message
                        if(statusMessage!=0&&statusMessage!=R.string.google_calendar_connected)item { Text(stringResource(statusMessage)) }
                        if(busy)item { Text(stringResource(R.string.google_calendar_event_working)) }

                        val notices=inboundNotices
                        if(notices!=null){
                            item { Text(stringResource(if(notices.staleLocal)R.string.google_calendar_inbound_stale else R.string.google_calendar_inbound_notice)) }
                            items(notices.notices,key={"google-inbound:"+it.eventUid}) { notice->
                                val local=workspace.calendar.events.singleOrNull { it.id==notice.eventUid }
                                Column(Modifier.fillMaxWidth().padding(horizontal=12.dp)){
                                    Text(local?.title?:stringResource(R.string.google_calendar_inbound_missing))
                                    Text(stringResource(when(notice.kind){
                                        TripCalendarInboundNoticeKind.CHANGED -> R.string.google_calendar_inbound_changed
                                        TripCalendarInboundNoticeKind.CANCELLED -> R.string.google_calendar_inbound_cancelled
                                        TripCalendarInboundNoticeKind.IDENTITY_CONFLICT -> R.string.google_calendar_inbound_conflict
                                    }))
                                }
                            }
                        }
                        item { TextButton(enabled=!busy&&!disconnecting&&!saving,onClick=::reviewGoogleChanges,
                            modifier=Modifier.testTag("google-calendar-review-inbound")) {
                            Text(stringResource(R.string.google_calendar_inbound_review))
                        } }

                        when(val available=choices) {
                            TripCalendarCreateChoices.Unavailable -> item { Text(stringResource(R.string.google_calendar_event_review_again)) }
                            TripCalendarCreateChoices.WorkbookPending -> item { Text(stringResource(R.string.google_calendar_workbook_pending)) }
                            is TripCalendarCreateChoices.Available -> {
                                if(available.rows.isEmpty())item { Text(stringResource(R.string.google_calendar_event_empty)) }
                                items(available.rows,key={it.event.eventUid}) { choice ->
                                    val approval=choice.approval
                                    val detail=when(choice.state) {
                                        TripCalendarCreateChoiceState.READY,TripCalendarCreateChoiceState.UPDATE_READY -> null
                                        TripCalendarCreateChoiceState.ALREADY_ADDED -> R.string.google_calendar_event_already_added
                                        TripCalendarCreateChoiceState.WAITING -> R.string.google_calendar_event_waiting
                                        TripCalendarCreateChoiceState.UNAVAILABLE -> R.string.google_calendar_event_review_again
                                    }
                                    if(approval!=null)TextButton(enabled=!busy&&!disconnecting&&!saving,
                                        modifier=Modifier.fillMaxWidth().testTag("google-calendar-select-event"),onClick={
                                            if(reviewedRevision==currentWorkspace.calendar.revision&&approval.binding.tripUid==currentWorkspace.trip.id)selected=approval
                                        }){Column(Modifier.fillMaxWidth()){
                                            Text(choice.event.title)
                                            if(approval.recoveryKey!=null)Text(stringResource(R.string.google_calendar_recovery_action))
                                            if(choice.event.status=="PLAN")Text(stringResource(R.string.google_calendar_plan_planned))
                                            CalendarMirrorEndpoint(choice.event.start,R.string.google_calendar_event_starts)
                                        }}
                                    else Column(Modifier.fillMaxWidth().padding(horizontal=12.dp)) {
                                        Text(choice.event.title)
                                        CalendarMirrorEndpoint(choice.event.start,R.string.google_calendar_event_starts)
                                        if(detail!=null)Text(stringResource(detail))
                                    }
                                }
                            }
                            null -> Unit
                        }
                        item { TextButton(enabled=!busy&&!disconnecting&&!saving,onClick=::chooseEvents,
                            modifier=Modifier.testTag("google-calendar-choose-event")) {
                            Text(stringResource(if(choices==null)R.string.google_calendar_event_choose else R.string.google_calendar_event_refresh))
                        } }
                        if(remembered==null)item { TextButton(enabled=!busy&&!disconnecting&&!saving,onClick=::rememberConnected) {
                            Text(stringResource(R.string.google_route_keep_connected))
                        } }
                        else item { Text(stringResource(R.string.google_route_remembered)) }
                        item { TextButton(enabled=!busy&&!disconnecting&&!saving,onClick=::disconnectHere) {
                            Text(stringResource(R.string.google_calendar_disconnect))
                        } }
                    }
                }
            } else Column {
                Text(when {
                proposal != null -> stringResource(
                    if (proposal.choice == GoogleCalendarConnectionChoice.CREATE) R.string.google_calendar_create_review
                    else R.string.google_calendar_reconnect_review, proposal.account.name)
                busy -> stringResource(R.string.google_calendar_connecting)
                forgetFailed -> stringResource(R.string.google_route_forget_failed)
                message != 0 -> stringResource(message)
                remembered!=null -> stringResource(R.string.google_route_remembered)
                else -> stringResource(R.string.google_calendar_intro)
                })
                if(proposal==null&&(remembered!=null||forgetFailed)&&!busy) {
                    TextButton(onClick=::forgetRemembered){Text(stringResource(if(forgetFailed)R.string.google_route_retry_forget else R.string.google_route_forget))}
                }
            }
        },
        confirmButton = {
            when {
                forgetFailed -> Unit
                proposal != null -> TextButton(onClick = { requestConsent(proposal) }) {
                    Text(stringResource(R.string.google_calendar_continue))
                }
                session != null && selected != null -> {
                    val approved=checkNotNull(selected)
                    TextButton(enabled=!busy&&!disconnecting&&!saving,onClick={addSelected(approved)},
                        modifier=Modifier.testTag("google-calendar-confirm-event")) {
                        Text(stringResource(if(approved.recoveryKey!=null)R.string.google_calendar_recovery_action else if(approved.previous!=null)R.string.google_calendar_plan_update else R.string.google_calendar_event_add))
                    }
                }
                session != null -> Unit
                remembered!=null&&message!=R.string.google_route_reconnect_required&&message!=R.string.google_calendar_connect_failed ->
                    TextButton(enabled=!busy&&routeReady,onClick=::reconnectRemembered){Text(stringResource(R.string.google_route_resume))}
                else -> TextButton(enabled = !busy&&routeReady, onClick = {
                    message = 0
                    busy = true
                    try {
                        picker.launch(AccountPicker.newChooseAccountIntent(AccountPicker.AccountChooserOptions.Builder()
                            .setAllowableAccountsTypes(listOf("com.google")).setAlwaysShowAccountPicker(true).build()))
                    } catch (_: Exception) {
                        busy = false
                        message = R.string.google_calendar_consent_failed
                    }
                }) { Text(stringResource(R.string.google_calendar_choose_account)) }
            }
        },
        dismissButton = { TextButton(enabled = !busy && !disconnecting && !saving, onClick = { if(selected!=null)selected=null else onDismiss() }) {
            Text(stringResource(android.R.string.cancel))
        } },
    )
}

@Composable
private fun CalendarMirrorEndpoint(point:TripCalendarSyncEndpoint,label:Int) {
    val locale=LocalConfiguration.current.locales[0]
    val date=point.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    val clock=point.time?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)).orEmpty()
    val zone=listOfNotNull(point.zone?.id,point.offset?.id).joinToString(" ")
    Text(stringResource(label,date,clock,zone))
}
