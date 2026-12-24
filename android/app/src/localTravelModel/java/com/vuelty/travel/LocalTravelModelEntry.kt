package com.vuelty.travel

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The main Ask input shares the verified, opt-in offline model; no trip or network access. */
@Composable
internal fun rememberLocalTravelAsk(): suspend (String) -> LocalAskResult {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        suspend fun respond(question: String): LocalAskResult = withContext(Dispatchers.IO) {
            if ("arm64-v8a" !in Build.SUPPORTED_ABIS) {
                return@withContext LocalAskResult.Unavailable(R.string.local_model_device)
            }
            val modelDir = File(context.noBackupFilesDir, "travel-assistant-models")
            val qwen = QwenModelDownload.storeIn(modelDir)
            val gemma = ModelStore(modelDir)
            val useQwen = qwen.available()
            val selected = if (useQwen) qwen else gemma
            if (!selected.available()) {
                return@withContext LocalAskResult.Unavailable(R.string.local_model_unavailable_download)
            }
            val cache = File(context.cacheDir, if (useQwen) "qwen-travel-assistant" else "travel-assistant-model")
            LocalAskResult.Answer(LocalTravelAssistant(selected, cache, useQwen).ask(question))
        }
        ::respond
    }
}

/** No trip, calendar, or account reference crosses into this Preview-only panel. */
@Composable
internal fun LocalTravelModelEntry() {
    var expanded by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    TextButton(
        onClick = { expanded = !expanded }, enabled = !working,
        modifier = Modifier.testTag("local-travel-model-open"),
    ) { Text(stringResource(if (expanded) R.string.local_model_close else R.string.local_model_open)) }
    if (expanded) LocalTravelModelPanel { working = it }
}

@Composable
private fun LocalTravelModelPanel(onWorkingChanged: (Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { ModelStore(File(context.noBackupFilesDir, "travel-assistant-models")) }
    val cache = remember(context) { File(context.cacheDir, "travel-assistant-model") }
    val assistant = remember(store, cache) { LocalTravelAssistant(store, cache) }
    val supportsModel = remember { "arm64-v8a" in Build.SUPPORTED_ABIS }
    var installed by remember(store) { mutableStateOf(store.available()) }
    var busy by remember { mutableStateOf(false) }
    var qwenBusy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var publicDestination by remember { mutableStateOf("") }
    var online by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var grounded by remember { mutableStateOf<GroundedTravelResult?>(null) }
    var searchFailure by remember { mutableStateOf(false) }

    androidx.compose.runtime.SideEffect { onWorkingChanged(busy || qwenBusy) }

    fun task(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } catch (_: LinkageError) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content" && supportsModel) task {
            withContext(Dispatchers.IO) {
                val running = currentCoroutineContext()
                checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    store.install(input) { running.ensureActive() }
                }
            }
            installed = store.available()
        }
    }
    val approvedDestination = approvedOnlineDestination(online, publicDestination)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("local-travel-model-panel")) {
        OutlinedTextField(query, { if (it.length <= 600) query = it }, enabled = !busy,
            label = { Text(stringResource(R.string.local_model_question)) }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = online, onCheckedChange = { online = it }, enabled = !busy,
                modifier = Modifier.testTag("local-travel-model-online"))
            Text(stringResource(R.string.local_model_online))
        }
        if (online) OutlinedTextField(publicDestination, { if (it.length <= 80) publicDestination = it },
            enabled = !busy, label = { Text(stringResource(R.string.local_model_destination)) },
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("local-travel-model-public-destination"))
        Button(enabled = supportsModel && installed && query.isNotBlank() && !busy && (!online || approvedDestination != null),
            onClick = {
                val question = query.trim()
                val destination = approvedDestination
                answer = null
                grounded = null
                searchFailure = false
                task {
                    if (destination == null || !assistant.requestsSearch(question)) {
                        answer = assistant.ask(question)
                    } else {
                        // No query text, notes, or calendar input is passed to the retriever.
                        val retrieved = try {
                            WikivoyageSearch().find(destination)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }
                        val result = assistant.grounded().rank(destination, question, retrieved)
                        if (result.sources.isEmpty()) {
                            searchFailure = true
                            answer = assistant.ask(question)
                        } else grounded = result
                    }
                }
            }) { Text(stringResource(R.string.local_model_send)) }
        if (busy) Text(stringResource(R.string.local_model_busy))
        if (failed) Text(stringResource(R.string.local_model_error))
        if (searchFailure) Text(stringResource(R.string.local_model_search_error))
        answer?.let { Text(it) }
        grounded?.let { result ->
            result.modelNote?.let { note ->
                Text(stringResource(R.string.local_model_note, note.text, note.citedSources.first().title))
            }
            Text(stringResource(R.string.local_model_sources), style = MaterialTheme.typography.labelLarge)
            for (source in result.sources) {
                TextButton(onClick = {
                    try { uriHandler.openUri(source.canonicalUrl) } catch (_: IllegalArgumentException) { failed = true }
                }) { Text(source.title) }
                Text(source.excerpt, style = MaterialTheme.typography.bodySmall)
            }
        }
        AskModelManagementSection {
            Text(stringResource(R.string.local_model_privacy), style = MaterialTheme.typography.bodySmall)
            if (!supportsModel) Text(stringResource(R.string.local_model_device))
            if (supportsModel) {
                val qwenDir = remember(context) { File(context.noBackupFilesDir, "travel-assistant-models") }
                val qwen = remember(qwenDir) { QwenModelDownload.storeIn(qwenDir) }
                QwenDownloadCard(
                    available = qwen::available,
                    fetch = { check, progress -> QwenModelDownload.download(qwenDir, check, progress) },
                    remove = { check(!qwen.installed.exists() || qwen.installed.delete()) },
                    onBusyChanged = { qwenBusy = it },
                )
            }
            if (!installed && supportsModel) {
                Text(stringResource(R.string.local_model_import_hint))
                TextButton(
                    enabled = !busy,
                    modifier = Modifier.testTag("local-travel-model-official-source"),
                    onClick = {
                        try {
                            uriHandler.openUri("https://huggingface.co/litert-community/Gemma3-1B-IT")
                        } catch (_: IllegalArgumentException) {
                            failed = true
                        }
                    },
                ) { Text(stringResource(R.string.local_model_official_source)) }
            }
            Button(enabled = supportsModel && !busy, onClick = { picker.launch(arrayOf("*/*")) }) {
                Text(stringResource(R.string.local_model_import))
            }
            if (installed) TextButton(enabled = !busy, onClick = { task {
                withContext(Dispatchers.IO) {
                    check(!store.installed.exists() || store.installed.delete())
                    check(cache.deleteRecursively())
                }
                installed = store.available()
                answer = null
                grounded = null
            } }) { Text(stringResource(R.string.local_model_remove)) }
        }
    }
}
/** Presentation only: the existing model operations remain in their original owner. */
@Composable
internal fun AskModelManagementSection(content: @Composable () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().testTag("ask-model-management")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.local_model_open), style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
