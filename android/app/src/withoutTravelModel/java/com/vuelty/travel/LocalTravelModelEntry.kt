package com.vuelty.travel

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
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
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Default APK: separate model file management; standalone engine is not released yet. */
@Composable
internal fun LocalTravelModelEntry() {
    val context = LocalContext.current
    if (BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE || context.packageName != "com.vuelty.travel.preview") return
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("local-ai-install-engine")) {
        Text(stringResource(R.string.local_model_open))
    }
    if (!expanded) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth().testTag("independent-engine-state")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.optional_engine_card_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if ("arm64-v8a" !in Build.SUPPORTED_ABIS) R.string.local_model_device else R.string.optional_engine_not_released))
                // Never offer the old monolithic AI APK as an independent engine.
                // A real separate signed release is required before adding an install action.
            }
        }
        IndependentQwenCard(context.noBackupFilesDir)
    }
}

@Composable
private fun IndependentQwenCard(privateRoot: File) {
    val scope = rememberCoroutineScope()
    val directory = remember(privateRoot) { File(privateRoot,"travel-assistant-models") }
    var state by remember(directory) { mutableStateOf<ModelFileState>(ModelFileState.Checking) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    val transferred = remember { MutableStateFlow(0L) }
    val bytes by transferred.collectAsState()
    suspend fun refresh() = withContext(Dispatchers.IO) {
        val path = EngineSelectedModelCaller.selectedPath(privateRoot,EngineCompanionBinding.Model.QWEN)
        if (!Files.exists(path.toPath(),LinkOption.NOFOLLOW_LINKS)) ModelFileState.Missing
        else if (!Files.isRegularFile(path.toPath(),LinkOption.NOFOLLOW_LINKS) || path.length() != QwenModelDownload.modelBytes) ModelFileState.Invalid
        else ModelFileState.Saved
    }
    LaunchedEffect(directory) { state = try { refresh() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { ModelFileState.Invalid } }
    Card(Modifier.fillMaxWidth().testTag("independent-qwen-model")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.local_model_qwen_size), style = MaterialTheme.typography.titleMedium)
            if (state == ModelFileState.Checking) Text(stringResource(R.string.optional_model_checking))
            if (state == ModelFileState.Saved && !busy) Text(stringResource(R.string.optional_model_saved), Modifier.testTag("qwen-staged"))
            if (state == ModelFileState.Invalid) Text(stringResource(R.string.optional_model_invalid))
            if (failed) Text(stringResource(R.string.local_model_qwen_error), Modifier.testTag("qwen-error"))
            if (busy && downloadJob != null) {
                val percent = (100 * bytes.coerceIn(0,QwenModelDownload.modelBytes) / QwenModelDownload.modelBytes).toInt().coerceAtMost(99)
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().testTag("qwen-progress"))
                Text(stringResource(R.string.local_model_qwen_progress,percent))
                TextButton(onClick = { downloadJob?.cancel() }, modifier = Modifier.testTag("qwen-cancel")) { Text(stringResource(R.string.local_model_qwen_cancel)) }
            }
            if (!busy && state == ModelFileState.Missing) Button(onClick = {
                busy = true; failed = false; transferred.value = 0L
                downloadJob = scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            // Same canonical app-private target used by the existing ModelStore.
                            EngineSelectedModelCaller.selectedPath(privateRoot,EngineCompanionBinding.Model.QWEN)
                            val running = currentCoroutineContext()
                            QwenModelDownload.download(directory,{ running.ensureActive() }) { transferred.value = it }
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failed = true }
                    finally {
                        // A successful download was verified by ModelStore before its atomic move.
                        state = withContext(NonCancellable) { try { refresh() } catch (_: Exception) { ModelFileState.Invalid } }
                        downloadJob = null; busy = false
                    }
                }
            }, modifier = Modifier.testTag("qwen-download")) { Text(stringResource(R.string.local_model_qwen_download)) }
            if (!busy && state == ModelFileState.Saved) TextButton(onClick = { confirmRemove = true }, modifier = Modifier.testTag("qwen-remove")) {
                Text(stringResource(R.string.local_model_qwen_remove))
            }
        }
    }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text(stringResource(R.string.local_model_qwen_remove)) },
        text = { Text(stringResource(R.string.optional_model_remove_confirm)) },
        confirmButton = { TextButton(onClick = {
            confirmRemove = false; busy = true; failed = false
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val path = EngineSelectedModelCaller.selectedPath(privateRoot,EngineCompanionBinding.Model.QWEN)
                        check(Files.isRegularFile(path.toPath(),LinkOption.NOFOLLOW_LINKS))
                        Files.delete(path.toPath())
                    }
                    state = ModelFileState.Missing
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { failed = true }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.local_model_qwen_remove)) } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}

private enum class ModelFileState { Checking, Missing, Saved, Invalid }

@Composable
internal fun rememberLocalTravelAsk(): suspend (String) -> LocalAskResult = {
    LocalAskResult.Unavailable(R.string.local_model_unavailable_build)
}
