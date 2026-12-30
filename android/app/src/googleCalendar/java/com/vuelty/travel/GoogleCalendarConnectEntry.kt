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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

private data class GoogleCalendarReview(val account: Account, val choice: GoogleCalendarConnectionChoice)

@Composable
internal fun GoogleCalendarConnectEntry(
    workspace: CalendarWorkspace, saving: Boolean = false,
    readDayZones: (Set<LocalDate>, Long) -> Map<LocalDate, ZoneId> = { _, _ -> emptyMap() },
    onApply: (GoogleCalendarInboundApproval) -> Unit = {},
    readOutboundVisit: (GoogleCalendarOutboundReview) -> GoogleCalendarVisit? = { null },
    foreground: GoogleForegroundController? = null,
) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true },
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
    GoogleCalendarConnectDialog(workspace, saving, readDayZones, onApply, readOutboundVisit, onDismiss = { open = false })
}

@Composable
private fun GoogleCalendarConnectDialog(
    workspace: CalendarWorkspace, saving: Boolean,
    readDayZones: (Set<LocalDate>, Long) -> Map<LocalDate, ZoneId>,
    onApply: (GoogleCalendarInboundApproval) -> Unit,
    readOutboundVisit: (GoogleCalendarOutboundReview) -> GoogleCalendarVisit?, onDismiss: () -> Unit,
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
    var busy by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<GoogleCalendarReview?>(null) }
    var pending by remember { mutableStateOf<GoogleCalendarReview?>(null) }
    var outboundOpen by remember { mutableStateOf(false) }
    var outboundReview by remember { mutableStateOf<GoogleCalendarOutboundReview?>(null) }
    var outboundBusy by remember { mutableStateOf(false) }
    var outboundMessage by remember { mutableIntStateOf(0) }
    var linkedConflictReview by remember { mutableStateOf<GoogleLinkedConflictReview?>(null) }
    var currentRemote by remember { mutableStateOf<GoogleCalendarReviewSnapshot?>(null) }
    var clocks by remember { mutableStateOf<Map<LocalDate, ZoneId>>(emptyMap()) }
    var clockRevision by remember { mutableLongStateOf(-1L) }
    var reading by remember { mutableStateOf(false) }
    var readFailed by remember { mutableStateOf(false) }
    var confirmedAccount by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<VueltyGoogleCalendarSession?>(null) }
    var message by remember { mutableIntStateOf(0) }
    val installedSession = rememberUpdatedState(session)
    var validCallback by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        onDispose {
            validCallback = false
            installedSession.value?.disconnect()
        }
    }

    fun completeConsent(result: AuthorizationResult) {
        val approval = pending ?: return
        pending = null
        task.launch {
            val candidate = runCatching {
                VueltyGoogleCalendarSession.fromGoogleConsent(result.grantedScopes.orEmpty().toSet(),
                    result.accessToken.orEmpty())
            }.getOrNull()
            if (candidate == null) {
                busy = false
                message = R.string.google_calendar_consent_failed
                return@launch
            }
            var retain = false
            try {
                withContext(Dispatchers.IO) { store.connectAfterApproval(approval.account.name, approval.choice, candidate) }
                if (!validCallback) return@launch
                confirmedAccount = approval.account.name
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
        if (busy || review != approval) return
        review = null
        pending = approval
        busy = true
        try {
            val request = AuthorizationRequest.builder().setAccount(approval.account)
                .setRequestedScopes(listOf(Scope(VUELTY_GOOGLE_CALENDAR_SCOPE)))
                .setOptOutIncludingGrantedScopes(true)
                .build()
            client.authorize(request)
                .addOnSuccessListener { result ->
                    if (!validCallback || pending != approval) return@addOnSuccessListener
                    val resolution = result.pendingIntent
                    if (result.hasResolution() && resolution != null) {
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
    fun forgetConnectedReview(result: Int) {
        session = null
        confirmedAccount = null
        currentRemote = null
        linkedConflictReview = null
        clocks = emptyMap()
        clockRevision = -1L
        readFailed = false
        message = result
    }

    fun disconnectHere() {
        if (busy || reading || saving || outboundBusy) return
        val current = session ?: return
        val account = confirmedAccount ?: return
        reading = true
        task.launch {
            try {
                withContext(Dispatchers.IO) { disconnectGoogleCalendarReview(account, current, store, checkpointStore) }
                if (validCallback && session === current) forgetConnectedReview(R.string.google_calendar_disconnected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (validCallback && session === current) forgetConnectedReview(R.string.google_calendar_disconnect_cache_failed)
            } finally {
                reading = false
            }
        }
    }

    // Release opt-in intentionally permits only account/calendar connection.
    // Event ownership and conflict durability must be proven before enabling sync.
    fun reviewChanges() {
        if (!BuildConfig.DEBUG) return
        if (busy || reading || saving) return
        val live = session ?: return
        val account = confirmedAccount ?: return
        val reviewedWorkspace = workspace
        val reviewedCalendar = reviewedWorkspace.calendar
        reading = true
        readFailed = false
        task.launch {
            try {
                val (merged, dayZones, linked) = withContext(Dispatchers.IO) {
                    var zones = emptyMap<LocalDate, ZoneId>()
                    var conflictReview: GoogleLinkedConflictReview? = null
                    val result = refreshGoogleCalendarReview(true, account, live, store, checkpointStore) { remote ->
                        val proposal = previewGoogleCalendarMerge(remote, reviewedWorkspace.trip.id,
                            reviewedWorkspace.trip.start..reviewedWorkspace.trip.end, reviewedCalendar.events)
                        val dates = proposal.additions.mapTo(linkedSetOf()) { add -> add.start.toLocalDate() }
                        dates += googleCalendarLinkedDates(remote, reviewedWorkspace)
                        zones = readDayZones(dates, reviewedCalendar.revision)
                        conflictReview = reviewGoogleLinkedConflicts(remote, reviewedWorkspace, zones)
                    }
                    Triple(result, zones, checkNotNull(conflictReview))
                }
                if (validCallback && session === live) {
                    currentRemote = merged
                    clocks = dayZones
                    linkedConflictReview = linked
                    clockRevision = reviewedCalendar.revision
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GoogleCalendarReviewAccessLost) {
                if (validCallback && session === live) {
                    live.disconnect()
                    forgetConnectedReview(R.string.google_calendar_review_access_lost)
                }
            } catch (_: Exception) {
                if (validCallback && session === live) readFailed = true
            } finally {
                reading = false
            }
        }
    }

    fun stageOutbound(event: Event) {
        if (!BuildConfig.DEBUG) return
        if (busy || reading || saving || outboundBusy) return
        val account = confirmedAccount ?: return
        val live = session ?: return
        val reviewed = workspace
        outboundBusy = true
        outboundMessage = 0
        task.launch {
            try {
                val staged = withContext(Dispatchers.IO) {
                    val destination = store.boundDestination(account, live) ?: return@withContext null
                    val zone = readDayZones(setOf(event.date), reviewed.calendar.revision)[event.date]
                    prepareGoogleCalendarOutbound(reviewed, event, zone, destination)
                }
                if (validCallback && session === live) {
                    outboundReview = staged
                    if (staged == null) outboundMessage = R.string.google_calendar_outbound_clock_required
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                outboundMessage = R.string.google_calendar_outbound_stale
            } finally {
                outboundBusy = false
            }
        }
    }
    fun sendOutbound(reviewed: GoogleCalendarOutboundReview) {
        if (!BuildConfig.DEBUG) return
        if (outboundBusy || outboundReview !== reviewed || workspace.trip != reviewed.trip ||
            workspace.calendar.revision != reviewed.revision) return
        val account = confirmedAccount ?: return
        val live = session ?: return
        outboundBusy = true
        outboundMessage = 0
        task.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    sendGoogleCalendarOutbound(reviewed, true, account, live, store, readOutboundVisit)
                }
                if (validCallback && session === live) {
                    outboundReview = null
                    outboundMessage = when (result) {
                        GoogleCalendarOutboundResult.SENT -> R.string.google_calendar_outbound_sent
                        GoogleCalendarOutboundResult.ALREADY_SENT -> R.string.google_calendar_outbound_already_sent
                        GoogleCalendarOutboundResult.CLOUD_CONFLICT -> R.string.google_calendar_outbound_conflict
                        GoogleCalendarOutboundResult.CONNECTION_CHANGED -> R.string.google_calendar_outbound_connection_changed
                        else -> R.string.google_calendar_outbound_stale
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (validCallback && session === live) {
                    outboundReview = null
                    outboundMessage = R.string.google_calendar_outbound_unknown
                }
            } finally {
                outboundBusy = false
            }
        }
    }

    val localCalendar = workspace.calendar
    val remote = currentRemote
    val preview = remember(remote, workspace.trip, localCalendar) {
        remote?.let { previewGoogleCalendarMerge(it, workspace.trip.id, workspace.trip.start..workspace.trip.end,
            localCalendar.events) }
    }
    val proposal = review
    AlertDialog(
        onDismissRequest = { if (!busy && !reading && !saving && !outboundBusy) onDismiss() },
        title = { Text(stringResource(R.string.google_calendar_title)) },
        text = {
            if (session != null) {
                Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.google_calendar_review_account, confirmedAccount.orEmpty()))
                    if (!BuildConfig.DEBUG) {
                        Text(stringResource(R.string.google_calendar_connected))
                        TextButton(enabled = !reading && !saving, onClick = ::disconnectHere) {
                            Text(stringResource(R.string.google_calendar_disconnect))
                        }
                    } else if (outboundOpen) {
                        val staged = outboundReview
                        if (staged != null) {
                            GoogleCalendarOutboundConfirmation(staged, confirmedAccount.orEmpty(),
                                enabled = !outboundBusy && staged.trip == workspace.trip &&
                                    staged.revision == workspace.calendar.revision,
                                onCancel = { outboundReview = null }, onSend = { sendOutbound(staged) },
                                allowCancel = !outboundBusy)
                            if (staged.trip != workspace.trip || staged.revision != workspace.calendar.revision)
                                Text(stringResource(R.string.google_calendar_outbound_stale))
                        } else {
                            Text(stringResource(R.string.google_calendar_outbound_choose))
                            val eligible = remember(workspace) {
                                workspace.calendar.events.filter { isGoogleOutboundEligible(workspace, it) }
                                    .sortedWith(compareBy({ it.date }, { it.start }, { it.title }))
                            }
                            if (eligible.isEmpty()) Text(stringResource(R.string.google_calendar_outbound_no_events))
                            if (eligible.size > GOOGLE_OUTBOUND_VISIBLE_LIMIT)
                                Text(stringResource(R.string.google_calendar_outbound_limit, GOOGLE_OUTBOUND_VISIBLE_LIMIT))
                            eligible.take(GOOGLE_OUTBOUND_VISIBLE_LIMIT).forEach { event ->
                                TextButton(enabled = !outboundBusy, onClick = { stageOutbound(event) }) {
                                    Text(stringResource(R.string.google_calendar_outbound_option,
                                        event.date.toString(), event.start.toString(), event.title))
                                }
                            }
                        }
                        if (outboundBusy) Text(stringResource(R.string.google_calendar_outbound_working))
                        if (outboundMessage != 0) Text(stringResource(outboundMessage))
                        TextButton(enabled = !outboundBusy, onClick = {
                            outboundOpen = false
                            outboundReview = null
                            outboundMessage = 0
                        }) { Text(stringResource(R.string.google_calendar_outbound_back)) }
                    } else {
                        Text(stringResource(R.string.google_calendar_connected))
                        TextButton(enabled = !reading && !saving, onClick = { if (BuildConfig.DEBUG) outboundOpen = true }) {
                            Text(stringResource(R.string.google_calendar_outbound_entry))
                        }
                        if (reading) Text(stringResource(R.string.google_calendar_review_loading))
                        if (readFailed) Text(stringResource(R.string.google_calendar_review_failed))
                        linkedConflictReview?.let { GoogleCalendarLinkedConflictContent(it, workspace) }
                        preview?.let {
                            GoogleCalendarInboundSelection(it, workspace,
                                if (clockRevision == localCalendar.revision) clocks else emptyMap(),
                                enabled = !saving && !reading && clockRevision == localCalendar.revision,
                                onApply = { approval -> if (BuildConfig.DEBUG) onApply(approval) })
                            if (clockRevision != localCalendar.revision)
                                Text(stringResource(R.string.google_calendar_apply_stale))
                        }
                        TextButton(enabled = !reading && !saving, onClick = ::disconnectHere) {
                            Text(stringResource(R.string.google_calendar_disconnect))
                        }
                    }
                }
            } else Text(when {
                proposal != null -> stringResource(
                    if (proposal.choice == GoogleCalendarConnectionChoice.CREATE) R.string.google_calendar_create_review
                        else R.string.google_calendar_reconnect_review, proposal.account.name)
                busy -> stringResource(R.string.google_calendar_connecting)
                message != 0 -> stringResource(message)
                else -> stringResource(R.string.google_calendar_intro)
            })
        },
        confirmButton = {
            when {
                proposal != null -> TextButton(onClick = { requestConsent(proposal) }) {
                    Text(stringResource(R.string.google_calendar_continue))
                }
                session != null && !BuildConfig.DEBUG -> Unit
                session != null && outboundOpen -> Unit
                session != null -> TextButton(enabled = !reading && !saving, onClick = ::reviewChanges) {
                    Text(stringResource(if (preview == null) R.string.google_calendar_review_action
                        else R.string.google_calendar_review_refresh))
                }
                else -> TextButton(enabled = !busy, onClick = {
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
        dismissButton = { TextButton(enabled = !busy && !reading && !saving && !outboundBusy, onClick = onDismiss) {
            Text(stringResource(android.R.string.cancel))
        } },
    )
}
