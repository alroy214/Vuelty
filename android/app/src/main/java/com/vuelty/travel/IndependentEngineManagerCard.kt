package com.vuelty.travel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class EngineCardState { CHECKING, UNSUPPORTED, NOT_RELEASED, DOWNLOAD_AVAILABLE, READY_TO_INSTALL, INSTALLED_VERIFIED, INVALID_STAGED, BLOCKED;
    fun canDownload() = this == DOWNLOAD_AVAILABLE
    fun canInstall() = this == READY_TO_INSTALL
}

/** Pure projection for the independent engine; never infers installation from bytes or download success. */
internal fun engineCardState(supported: Boolean, official: Boolean, installedVerified: Boolean,
                             mayStage: Boolean, stagedVerified: Boolean, pathExists: Boolean): EngineCardState = when {
    !supported -> EngineCardState.UNSUPPORTED
    !official -> EngineCardState.NOT_RELEASED
    installedVerified -> EngineCardState.INSTALLED_VERIFIED
    !mayStage -> EngineCardState.BLOCKED
    stagedVerified -> EngineCardState.READY_TO_INSTALL
    pathExists -> EngineCardState.INVALID_STAGED
    else -> EngineCardState.DOWNLOAD_AVAILABLE
}
internal fun engineDownloadPercent(bytes: Long, total: Long): Int =
    if (total <= 0 || total > 128L * 1024 * 1024) 0 else (100 * bytes.coerceIn(0,total) / total).toInt().coerceAtMost(99)

/** Read-only inspection; does not trigger a download, install or inference. Worker only. */
private fun inspectEngine(context: Context): EngineCardState {
    val supported = Build.VERSION.SDK_INT >= 30 && EngineCompanionTrust.supportsAbi(Build.SUPPORTED_ABIS)
    if (!supported) return EngineCardState.UNSUPPORTED
    val record = EngineCompanionDistribution.officialRecord()
    if (!EngineCompanionDistribution.samePin(record, EngineCompanionTrust.officialRelease()) || record == null)
        return EngineCardState.NOT_RELEASED
    val installed = EngineCompanionPackageEvidence.availability(context) == EngineCompanionTrust.Availability.HANDSHAKE_ELIGIBLE
    if (installed) return EngineCardState.INSTALLED_VERIFIED
    if (!EngineCompanionDistribution.baseCanStage(context,true)) return EngineCardState.BLOCKED
    if (EngineCompanionDistribution.verifyStaged(context,true)) return EngineCardState.READY_TO_INSTALL
    val path = EngineCompanionDistribution.expectedStagedPath(context.cacheDir, record)
    return engineCardState(true,true,false,true,false,Files.exists(path.toPath(),LinkOption.NOFOLLOW_LINKS))
}

@Composable
internal fun IndependentEngineManagerCard() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val transferred = remember { MutableStateFlow(0L) }
    val bytes by transferred.collectAsState()
    var state by remember { mutableStateOf(EngineCardState.CHECKING) }
    var busy by remember { mutableStateOf(false) }
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    var error by remember { mutableStateOf(false) }
    var permissionNeeded by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableStateOf(0) }
    val record = EngineCompanionDistribution.officialRecord()
    val total = record?.bytes ?: 0L

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (!busy) state = EngineCardState.CHECKING
                refreshTick++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); signal?.cancel() }
    }
    LaunchedEffect(context, refreshTick, busy) {
        if (!busy) {
            state = EngineCardState.CHECKING
            state = try { withContext(Dispatchers.IO) { inspectEngine(context) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { EngineCardState.BLOCKED }
            if (permissionNeeded && state == EngineCardState.READY_TO_INSTALL) {
                permissionNeeded = !context.packageManager.canRequestPackageInstalls()
            } else if (state != EngineCardState.READY_TO_INSTALL) permissionNeeded = false
        }
    }
    Card(Modifier.fillMaxWidth().testTag("independent-engine-state")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.optional_engine_card_title), style = MaterialTheme.typography.titleMedium)
            val message = when (state) {
                EngineCardState.CHECKING -> R.string.optional_engine_checking
                EngineCardState.UNSUPPORTED -> R.string.local_model_device
                EngineCardState.NOT_RELEASED -> R.string.optional_engine_not_released
                EngineCardState.DOWNLOAD_AVAILABLE -> R.string.optional_engine_available
                EngineCardState.READY_TO_INSTALL -> R.string.optional_engine_ready
                EngineCardState.INSTALLED_VERIFIED -> R.string.optional_engine_installed
                EngineCardState.INVALID_STAGED -> R.string.optional_engine_invalid
                EngineCardState.BLOCKED -> R.string.optional_engine_blocked
            }
            Text(stringResource(message), Modifier.testTag("independent-engine-" + state.name.lowercase(java.util.Locale.ROOT)))
            if (error) Text(stringResource(R.string.optional_engine_error), Modifier.testTag("engine-error"))
            if (signal != null && busy) {
                val percent = engineDownloadPercent(bytes,total)
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().testTag("engine-progress"))
                Text(stringResource(R.string.optional_engine_progress,percent))
                TextButton(onClick = { signal?.cancel() }, modifier = Modifier.testTag("engine-cancel")) { Text(stringResource(android.R.string.cancel)) }
            }
            if (!busy && state.canDownload() && total > 0) Button(onClick = {
                busy = true; error = false; permissionNeeded = false; transferred.value = 0L
                val own = CancellationSignal(); signal = own
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) { EngineCompanionDownload.stage(context,true,own) { transferred.value = it } }
                        error = result == EngineCompanionDownload.Result.FAILED || result == EngineCompanionDownload.Result.UNAVAILABLE
                    } catch (cancelled: CancellationException) { own.cancel(); throw cancelled }
                    catch (_: Exception) { error = true }
                    finally { signal = null; state = EngineCardState.CHECKING; busy = false }
                }
            }, modifier = Modifier.testTag("engine-download")) {
                Text(stringResource(R.string.optional_engine_download,Formatter.formatShortFileSize(context,total)))
            }
            if (!busy && state.canInstall()) {
                Button(onClick = {
                    busy = true; error = false; permissionNeeded = false
                    scope.launch {
                        try {
                            if (!context.packageManager.canRequestPackageInstalls()) permissionNeeded = true
                            else {
                                val intent = withContext(Dispatchers.IO) { EngineCompanionInstallProvider.prepare(context,true) }
                                // Only this separate tap can open Android installer; download completion never launches it.
                                if (intent == null) error = true else context.startActivity(intent)
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = true }
                        finally { state = EngineCardState.CHECKING; busy = false }
                    }
                }, modifier = Modifier.testTag("engine-install")) { Text(stringResource(R.string.optional_engine_install)) }
                if (permissionNeeded) TextButton(onClick = {
                    try { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.fromParts("package",context.packageName,null))) }
                    catch (_: Exception) { error = true }
                }, modifier = Modifier.testTag("engine-install-permission")) { Text(stringResource(R.string.optional_engine_permission)) }
            }
        }
    }
}
