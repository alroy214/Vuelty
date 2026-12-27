package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Display only a canonical installed official Preview identity; never use this for eligibility. */
internal data class InstalledPreviewDisplay(val build: Long, val runtime: VueltyPreviewRuntime)
internal fun installedPreviewDisplay(identity: VueltyApkIdentity): InstalledPreviewDisplay? {
    if (!EngineCompanionTrust.officialBase(identity.applicationId, identity.signerDigests) ||
        !Regex("(?:0|[1-9][0-9]{0,5})\\.(?:0|[1-9][0-9]{0,5})\\.(?:0|[1-9][0-9]{0,5})-preview").matches(identity.versionName)) return null
    // Canonical official publisher uses Android versionCode = public Preview build + 3.
    val build = identity.versionCode - 3L
    return if (build in 1L..999_999_999L) InstalledPreviewDisplay(build, identity.runtime) else null
}

private sealed interface PreviewCheckStatus {
    data object Idle : PreviewCheckStatus
    data object Checking : PreviewCheckStatus
    data object NoOffer : PreviewCheckStatus
    data object Unavailable : PreviewCheckStatus
    data class Downloading(val offer: VueltyPreviewOffer, val progress: MutableStateFlow<Int>) : PreviewCheckStatus
    data class Ready(val offer: VueltyPreviewOffer) : PreviewCheckStatus
    data class DownloadFailed(val offer: VueltyPreviewOffer, val stage: VueltyUpdateStage? = null) : PreviewCheckStatus
    data class Available(val offer: VueltyPreviewOffer) : PreviewCheckStatus
}

private fun VueltyUpdateStage.messageResource(): Int = when (this) {
    VueltyUpdateStage.ChecksumUrl, VueltyUpdateStage.ChecksumTransport, VueltyUpdateStage.ChecksumRedirect ->
        R.string.preview_update_checksum_fetch_failed
    VueltyUpdateStage.ChecksumManifest -> R.string.preview_update_checksum_invalid
    VueltyUpdateStage.ApkUrl, VueltyUpdateStage.ApkTransport, VueltyUpdateStage.ApkRedirect, VueltyUpdateStage.ApkLength,
    VueltyUpdateStage.Timeout ->
        R.string.preview_update_file_failed
    VueltyUpdateStage.ApkDigest -> R.string.preview_update_digest_failed
    VueltyUpdateStage.CacheWrite -> R.string.preview_update_cache_failed
    VueltyUpdateStage.InstalledIdentity, VueltyUpdateStage.ArchiveIdentity, VueltyUpdateStage.PackageMismatch ->
        R.string.preview_update_identity_failed
    VueltyUpdateStage.VersionMismatch -> R.string.preview_update_version_failed
    VueltyUpdateStage.SignerMismatch -> R.string.preview_update_signer_failed
}

private class PreviewUpdateSession(val scope: CoroutineScope) {
    val status = mutableStateOf<PreviewCheckStatus>(PreviewCheckStatus.Idle)
    val installerMessage = mutableStateOf<Int?>(null)
    val staged = arrayOfNulls<File>(1)
    var downloadJob: Job? = null
    var handedToInstaller = false

    fun clearStaged() {
        // The stock installer can still have a read grant. Keep the verified
        // cache file for its existing expiry window rather than racing its read.
        if (!handedToInstaller) staged[0]?.delete()
        staged[0] = null
        handedToInstaller = false
    }

    fun dispose() {
        downloadJob?.cancel()
        clearStaged()
    }
}

private val LocalPreviewUpdateSession = staticCompositionLocalOf<PreviewUpdateSession?> { null }

@Composable
private fun rememberPreviewUpdateSession(key: Any): PreviewUpdateSession {
    val scope = rememberCoroutineScope()
    val session = remember(key, scope) { PreviewUpdateSession(scope) }
    DisposableEffect(session) {
        onDispose { session.dispose() }
    }
    return session
}

internal class VueltyPreviewUpdateViewModel : ViewModel() {
    private val session = PreviewUpdateSession(viewModelScope)

    @Composable
    fun Provide(content: @Composable () -> Unit) {
        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(context, lifecycle) {
            VueltyAutomaticUpdates.observe(context, lifecycle) { offer ->
                // Never replace an explicit check, download, failure or verified installer handoff.
                when (val current = session.status.value) {
                    PreviewCheckStatus.Idle, PreviewCheckStatus.NoOffer, PreviewCheckStatus.Unavailable ->
                        session.status.value = PreviewCheckStatus.Available(offer)
                    is PreviewCheckStatus.Available -> {
                        if (current.offer.runtime == offer.runtime && offer.build > current.offer.build) {
                            session.status.value = PreviewCheckStatus.Available(offer)
                        }
                        Unit
                    }
                    else -> Unit
                }
            }
        }
        CompositionLocalProvider(LocalPreviewUpdateSession provides session, content = content)
    }

    override fun onCleared() {
        session.dispose()
        super.onCleared()
    }
}

/** Retain an explicit download across Settings and configuration changes, not Activity finish. */
@Composable
internal fun VueltyPreviewUpdateHost(content: @Composable () -> Unit) {
    val owner: VueltyPreviewUpdateViewModel = viewModel()
    owner.Provide(content)
}

@Composable
internal fun VueltyPreviewCheckCard(
    supported: Boolean,
    download: ((VueltyPreviewOffer, () -> Unit, (Long) -> Unit) -> File)? = null,
    install: ((File) -> Int)? = null,
    explicitEngineInstall: Boolean = false,
    lookup: () -> VueltyPreviewOffer?,
) {
    val context = LocalContext.current
    var installedDisplay by remember(context, supported, explicitEngineInstall) { mutableStateOf<InstalledPreviewDisplay?>(null) }
    var installedDisplayChecked by remember(context, supported, explicitEngineInstall) { mutableStateOf(false) }
    LaunchedEffect(context, supported, explicitEngineInstall) {
        if (supported && !explicitEngineInstall) {
            installedDisplay = try {
                withContext(Dispatchers.IO) { installedPreviewDisplay(VueltyPreviewPackages(context.applicationContext).installed()) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            installedDisplayChecked = true
        }
    }
    val session = if (explicitEngineInstall) rememberPreviewUpdateSession("explicit-ai-engine:$supported")
    else LocalPreviewUpdateSession.current ?: rememberPreviewUpdateSession(supported)
    val scope = session.scope
    var status by session.status
    var installerMessage by session.installerMessage
    val staged = session.staged
    val available = when (val current = status) {
        is PreviewCheckStatus.Available -> current.offer
        is PreviewCheckStatus.DownloadFailed -> current.offer
        else -> null
    }
    OutlinedCard(Modifier.fillMaxWidth().testTag("preview-update-card")) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(if (explicitEngineInstall) R.string.local_model_engine_title else R.string.preview_update_title),
                style = MaterialTheme.typography.titleSmall)
            if (supported && !explicitEngineInstall && installedDisplayChecked) {
                val info = installedDisplay
                val label = if (info == null) stringResource(R.string.preview_update_installed_unknown) else {
                    val variant = stringResource(if (info.runtime == VueltyPreviewRuntime.Normal) R.string.preview_update_variant_normal else R.string.preview_update_variant_ai)
                    // Isolate the numeric build for RTL; the surrounding text follows app locale.
                    stringResource(R.string.preview_update_installed_build, "\u2066${info.build}\u2069", variant)
                }
                Text(label, Modifier.testTag("preview-update-installed-build"), style = MaterialTheme.typography.bodySmall)
            }
            if (supported && !explicitEngineInstall && VueltyAutomaticUpdates.supported(context)) {
                AutomaticUpdateCheckbox()
            }
            val result = when (val current = status) {
                PreviewCheckStatus.Idle -> if (supported) null else stringResource(R.string.preview_update_unsupported)
                PreviewCheckStatus.Checking -> stringResource(R.string.preview_update_checking)
                PreviewCheckStatus.NoOffer -> stringResource(if (explicitEngineInstall) R.string.local_model_engine_no_offer else R.string.preview_update_none)
                PreviewCheckStatus.Unavailable -> stringResource(R.string.preview_update_error)
                is PreviewCheckStatus.Downloading -> stringResource(R.string.preview_update_downloading)
                is PreviewCheckStatus.Ready -> stringResource(R.string.preview_update_verified)
                is PreviewCheckStatus.DownloadFailed -> stringResource(current.stage?.messageResource() ?: R.string.preview_update_download_error)
                is PreviewCheckStatus.Available -> if (current.offer.atomCandidate) {
                    val version = "\u2066" + current.offer.version + "\u2069"
                    when (context.resources.configuration.locales[0].language) {
                        "he", "iw" -> "גרסת ניסיון זמינה לבדיקה: $version. תאומת לאחר ההורדה."
                        "es" -> "Posible actualización $version. Se verificará tras la descarga."
                        else -> "Update candidate $version. Verified after download."
                    }
                } else stringResource(R.string.preview_update_found, current.offer.version)
            }
            if (result != null) {
                Text(result, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (explicitEngineInstall && available != null) {
                Text(stringResource(R.string.local_model_engine_size, (available.apk.size + 1_048_575) / 1_048_576))
            }
            (status as? PreviewCheckStatus.DownloadFailed)?.stage?.let { stage ->
                TextButton(modifier = Modifier.testTag("preview-update-copy-details"), onClick = {
                    context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                        android.content.ClipData.newPlainText("Vuelty update", stage.code)
                    )
                }) { Text(stringResource(R.string.preview_update_copy_details)) }
            }
            available?.notes?.let { notes ->
                Text(
                    notes,
                    Modifier.testTag("preview-update-notes"),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (supported && download != null && available != null) {
                TextButton(
                    modifier = Modifier.testTag("preview-update-download"),
                    onClick = {
                        if (status is PreviewCheckStatus.Available || status is PreviewCheckStatus.DownloadFailed) {
                            val progress = MutableStateFlow(0)
                            status = PreviewCheckStatus.Downloading(available, progress)
                            session.downloadJob = scope.launch {
                                var pending: File? = null
                                try {
                                    val verified = withContext(Dispatchers.IO) {
                                        download(available, { ensureActive() }) { written ->
                                            if (!available.atomCandidate) progress.value = (100 * written / available.apk.size).toInt().coerceIn(0, 99)
                                        }.also { pending = it }
                                    }
                                    staged[0] = verified
                                    pending = null
                                    status = PreviewCheckStatus.Ready(available)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    ensureActive()
                                    status = PreviewCheckStatus.DownloadFailed(available, (error as? VueltyUpdateFailure)?.stage)
                                } finally {
                                    pending?.delete()
                                }
                            }
                        }
                    },
                ) { Text(stringResource(R.string.preview_update_download)) }
            }
            if (supported && install != null && status is PreviewCheckStatus.Ready) {
                installerMessage?.let { Text(stringResource(it)) }
                TextButton(modifier = Modifier.testTag("preview-update-install"), onClick = {
                    val apk = staged[0]
                    if (apk != null) {
                        val result = install(apk)
                        installerMessage = result
                        if (result == R.string.preview_update_installer_opened) {
                            // Opening the installer is not confirmation that the user installed it.
                            // Keep the explicit button so a cancellation can be retried without download.
                            session.handedToInstaller = true
                        }
                    }
                }) { Text(stringResource(R.string.preview_update_install)) }
            }
            val loading = status as? PreviewCheckStatus.Downloading
            if (loading != null) {
                val progress by loading.progress.collectAsState()
                val meter = Modifier.fillMaxWidth().testTag("preview-update-progress")
                if (progress == 0) {
                    LinearProgressIndicator(meter)
                } else {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = meter)
                }
                TextButton(
                    modifier = Modifier.testTag("preview-update-cancel-download"),
                    onClick = {
                        val current = status as? PreviewCheckStatus.Downloading
                        if (current != null) {
                            session.downloadJob?.cancel()
                            status = PreviewCheckStatus.Available(current.offer)
                        }
                    },
                ) { Text(stringResource(R.string.preview_update_cancel)) }
            }
            if (supported) {
                TextButton(
                    modifier = Modifier.testTag("preview-update-check"),
                    enabled = status != PreviewCheckStatus.Checking && status !is PreviewCheckStatus.Downloading,
                    onClick = {
                        if (status != PreviewCheckStatus.Checking && status !is PreviewCheckStatus.Downloading) {
                            installerMessage = null
                            session.clearStaged()
                            status = PreviewCheckStatus.Checking
                            scope.launch {
                                status = try {
                                    val offer = withContext(Dispatchers.IO) { lookup() }
                                    if (offer == null) PreviewCheckStatus.NoOffer else PreviewCheckStatus.Available(offer)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    logTransferProof(TransferProofPhase.PREVIEW_IDENTITY, failure)
                                    PreviewCheckStatus.Unavailable
                                }
                            }
                        }
                    },
                ) { Text(stringResource(R.string.preview_update_check)) }
            }
        }
    }
}
@Composable
internal fun AutomaticUpdateCheckbox() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var checked by remember(context) { mutableStateOf(VueltyAutomaticUpdates.enabled(context)) }
    var canNotify by remember(context) { mutableStateOf(VueltyAutomaticUpdates.canNotify(context)) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                checked = VueltyAutomaticUpdates.enabled(context)
                canNotify = VueltyAutomaticUpdates.canNotify(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Row(
        modifier = Modifier.fillMaxWidth().testTag("automatic-update-check").toggleable(
            value = checked, role = Role.Checkbox, onValueChange = { next ->
                VueltyAutomaticUpdates.setEnabled(context, next)
                checked = next
                canNotify = VueltyAutomaticUpdates.canNotify(context)
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(stringResource(R.string.automatic_update_check))
    }
    if (checked && !canNotify) {
        TextButton(onClick = {
            try { context.startActivity(VueltyAutomaticUpdates.notificationSettings(context)) }
            catch (_: RuntimeException) { }
        }) { Text(stringResource(R.string.automatic_update_settings)) }
    }
}

/** Only shown after the user taps the system notification, never as a foreground popup. */
@Composable
internal fun VueltySystemUpdateDialog(dismiss: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val packages = remember(appContext) { VueltyPreviewPackages(appContext) }
    AlertDialog(
        onDismissRequest = dismiss,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                VueltyPreviewCheckCard(
                    supported = context.packageName == "com.vuelty.travel.preview",
                    download = { offer, checkActive, progress ->
                        packages.verifyDownloaded(offer, VueltyPreviewInstaller.staging(appContext), checkActive, progress)
                    },
                    install = { VueltyPreviewInstaller.open(context, it) },
                ) { VueltyPreviewDiscovery.find(packages.installed()) }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.appearance_done)) } },
    )
}
