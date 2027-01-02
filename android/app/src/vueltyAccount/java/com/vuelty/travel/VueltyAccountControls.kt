package com.vuelty.travel

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val ACCOUNT_APP_NAME = "vuelty-firstparty-account"
private const val ACCOUNT_API_KEY = "AIzaSyCAOI85DDWCeZt_I_EZh-ecJLSGriWWHBs"
private const val ACCOUNT_WEB_CLIENT = "303301780465-6thbuqbg0q307dvaq52tq6b70r31l5mf.apps.googleusercontent.com"

/** Only the exact reviewed signed package admits this named app. No default Firebase project. */
@Suppress("DEPRECATION")
private fun accountAuth(context: Context): FirebaseAuth? = runCatching {
    val pm = context.packageManager
    val info = pm.getPackageInfo(context.packageName, if (Build.VERSION.SDK_INT >= 28)
        PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
    val cert = (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures)
        ?.singleOrNull()?.toByteArray() ?: return null
    fun digest(algorithm: String): String = MessageDigest.getInstance(algorithm)
        .digest(cert).joinToString("") { "%02x".format(it.toInt() and 255) }
    if (!VueltyAccountIdentityProof.installed(context.packageName, digest("SHA-1"), digest("SHA-256"))) return null
    val app = FirebaseApp.getApps(context).singleOrNull { it.name == ACCOUNT_APP_NAME }
        ?: FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
            .setProjectId(VueltyAccountIdentityProof.project)
            .setApplicationId(VueltyAccountIdentityProof.androidApp)
            .setGcmSenderId(VueltyAccountIdentityProof.sender)
            .setApiKey(ACCOUNT_API_KEY).build(), ACCOUNT_APP_NAME)
    val options = app.options
    if (app.name != ACCOUNT_APP_NAME ||
        options.projectId != VueltyAccountIdentityProof.project ||
        options.applicationId != VueltyAccountIdentityProof.androidApp ||
        options.gcmSenderId != VueltyAccountIdentityProof.sender ||
        options.apiKey != ACCOUNT_API_KEY) return null
    FirebaseAuth.getInstance(app)
}.getOrNull()

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Main-thread process singleton for the named SDK instance. No trip or Firestore access.
 * A stale picker/exchange cannot publish identity or overlap another exchange. */
private class AccountController(val auth: FirebaseAuth) {
    var status by mutableStateOf(Status.CHECKING)
        private set
    enum class Status { CHECKING, GUEST, PICKER, EXCHANGING, SIGNED_IN, CLEARING, CLEAR_FAILED, ERROR }
    private var generation = 0L
    private var signedUser: FirebaseUser? = null
    private var exchangePending = false
    private var abandoned = false
    private var pickerOwner: Any? = null

    init {
        auth.addAuthStateListener {
            if (status == Status.SIGNED_IN && auth.currentUser !== signedUser) {
                generation++
                signedUser = null
                auth.signOut()
                status = Status.ERROR
            }
        }
        val existing = auth.currentUser
        if (existing == null) status = Status.GUEST else verify(existing, generation)
    }

    private fun verify(user: FirebaseUser, expected: Long) {
        user.getIdToken(false).addOnCompleteListener { task ->
            if (generation != expected) return@addOnCompleteListener
            if (auth.currentUser !== user) {
                fail()
                return@addOnCompleteListener
            }
            if (task.isSuccessful && VueltyAccountIdentityProof.matches(user.uid, task.result.claims)) {
                signedUser = user
                pickerOwner = null
                status = Status.SIGNED_IN
            } else fail()
        }
    }
    private fun fail() {
        generation++
        pickerOwner = null
        signedUser = null
        auth.signOut()
        status = Status.ERROR
    }
    fun cancel(owner: Any) {
        if (pickerOwner !== owner) return
        pickerOwner = null
        generation++
        if (exchangePending) {
            abandoned = true
            status = Status.CLEARING
        } else {
            auth.signOut()
            signedUser = null
            status = Status.GUEST
        }
    }
    suspend fun signIn(activity: Activity, owner: Any) {
        if (status !in setOf(Status.GUEST, Status.ERROR) || exchangePending || auth.currentUser != null) return
        val attempt = ++generation
        pickerOwner = owner
        status = Status.PICKER
        try {
            val credential = CredentialManager.create(activity).getCredential(
                activity, GetCredentialRequest.Builder().addCredentialOption(
                    GetSignInWithGoogleOption.Builder(ACCOUNT_WEB_CLIENT).build(),
                ).build(),
            ).credential
            if (attempt != generation || pickerOwner !== owner || activity.isFinishing || activity.isDestroyed) {
                cancel(owner)
                return
            }
            if (credential !is CustomCredential ||
                credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                fail()
                return
            }
            val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
            status = Status.EXCHANGING
            exchangePending = true
            abandoned = false
            auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                .addOnCompleteListener { result ->
                    exchangePending = false
                    if (abandoned || generation != attempt || pickerOwner !== owner) {
                        abandoned = false
                        auth.signOut()
                        status = Status.GUEST
                    } else if (result.isSuccessful) {
                        val user = auth.currentUser
                        if (user == null || result.result.user !== user) fail()
                        else verify(user, attempt)
                    } else fail()
                }
        } catch (cancelled: CancellationException) {
            cancel(owner)
            throw cancelled
        } catch (_: Exception) {
            if (attempt == generation) {
                exchangePending = false
                fail()
            }
        }
    }
    suspend fun signOut(context: Context) {
        if (exchangePending || status !in setOf(Status.SIGNED_IN, Status.CLEAR_FAILED)) return
        generation++
        signedUser = null
        pickerOwner = null
        status = Status.CLEARING
        auth.signOut()
        try {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
            status = if (auth.currentUser == null) Status.GUEST else Status.CLEAR_FAILED
        } catch (cancelled: CancellationException) {
            status = Status.CLEAR_FAILED
            throw cancelled
        } catch (_: Exception) { status = Status.CLEAR_FAILED }
    }
}

private var controller: AccountController? = null
private fun controllerFor(context: Context): AccountController? {
    val existing = controller
    if (existing != null) return existing
    return accountAuth(context.applicationContext)?.let { AccountController(it).also { value -> controller = value } }
}

@Composable
internal fun VueltyAccountControls() {
    val context = LocalContext.current
    val activity = context.activity()
    val owner = remember { Any() }
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf<AccountController?>(null) }
    LaunchedEffect(Unit) { account = controllerFor(context) }
    DisposableEffect(owner, account) {
        val current = account
        onDispose { current?.cancel(owner) }
    }
    val current = account
    if (current == null || activity == null) {
        Text(stringResource(R.string.vuelty_account_unavailable))
    } else {
        when (current.status) {
            AccountController.Status.GUEST, AccountController.Status.ERROR -> {
                Text(stringResource(R.string.vuelty_account_guest))
                if (current.status == AccountController.Status.ERROR)
                    Text(stringResource(R.string.vuelty_account_failed))
                Button(onClick = { scope.launch { current.signIn(activity, owner) } }) {
                    Text(stringResource(R.string.vuelty_account_sign_in))
                }
            }
            AccountController.Status.CLEAR_FAILED -> {
                Text(stringResource(R.string.vuelty_account_failed))
                Button(onClick = { scope.launch { current.signOut(context.applicationContext) } }) {
                    Text(stringResource(R.string.vuelty_account_sign_out))
                }
            }
            AccountController.Status.SIGNED_IN -> {
                Text(stringResource(R.string.vuelty_account_signed_in))
                Button(onClick = { scope.launch { current.signOut(context.applicationContext) } }) {
                    Text(stringResource(R.string.vuelty_account_sign_out))
                }
            }
            else -> Text(stringResource(R.string.vuelty_account_working))
        }
    }
}
