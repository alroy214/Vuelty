package com.vuelty.travel

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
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

private data class GoogleCalendarReview(val account: Account, val choice: GoogleCalendarConnectionChoice)

@Composable
internal fun GoogleCalendarConnectEntry() {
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
    GoogleCalendarConnectDialog(onDismiss = { open = false })
}

@Composable
private fun GoogleCalendarConnectDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    val store = remember(context) {
        GoogleCalendarConnectionCoordinator(DeviceGoogleCalendarBindingStore(context.applicationContext.noBackupFilesDir))
    }
    val task = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<GoogleCalendarReview?>(null) }
    var pending by remember { mutableStateOf<GoogleCalendarReview?>(null) }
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
    val proposal = review
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.google_calendar_title)) },
        text = { Text(when {
            proposal != null -> stringResource(
                if (proposal.choice == GoogleCalendarConnectionChoice.CREATE) R.string.google_calendar_create_review
                    else R.string.google_calendar_reconnect_review, proposal.account.name)
            busy -> stringResource(R.string.google_calendar_connecting)
            message != 0 -> stringResource(message)
            else -> stringResource(R.string.google_calendar_intro)
        }) },
        confirmButton = {
            when {
                proposal != null -> TextButton(onClick = { requestConsent(proposal) }) {
                    Text(stringResource(R.string.google_calendar_continue))
                }
                session != null -> TextButton(onClick = {
                    session?.disconnect()
                    session = null
                    message = R.string.google_calendar_disconnected
                }) { Text(stringResource(R.string.google_calendar_disconnect)) }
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
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) {
            Text(stringResource(android.R.string.cancel))
        } },
    )
}
