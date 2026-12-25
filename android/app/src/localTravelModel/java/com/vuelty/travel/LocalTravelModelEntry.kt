package com.vuelty.travel

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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

/** Explicitly confirmed public city only; never derive it from a trip or prompt. */
internal fun legacyPublicDestination(value: String): String? =
    approvedOnlineDestination(true, value).takeIf { "arm64-v8a" in Build.SUPPORTED_ABIS }

/** The existing embedded Gemma grounding path, now using the single Ask composer. */
@Composable
internal fun rememberLegacyGroundedAsk(): suspend (String, String) -> LocalAskResult {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        suspend fun respond(raw: String, enteredCity: String): LocalAskResult = withContext(Dispatchers.IO) {
            val question = raw.trim()
            val city = legacyPublicDestination(enteredCity)
                ?: return@withContext LocalAskResult.Unavailable(R.string.local_model_unavailable_build)
            if (question.isEmpty() || question.length > 180)
                return@withContext LocalAskResult.Unavailable(R.string.local_model_error)
            val store = ModelStore(File(context.noBackupFilesDir, "travel-assistant-models"))
            if (!store.available()) return@withContext LocalAskResult.Unavailable(R.string.local_model_unavailable_download)
            val assistant = LocalTravelAssistant(store, File(context.cacheDir, "travel-assistant-model"))
            if (!assistant.requestsSearch(question)) return@withContext LocalAskResult.Answer(assistant.ask(question))
            val retrieved = try {
                WikivoyageSearch().find(city) // Only explicitly selected public city crosses the network.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            val result = assistant.grounded().rank(city, question, retrieved)
            if (result.sources.isEmpty()) LocalAskResult.Answer(assistant.ask(question), searchUnavailable = true)
            else LocalAskResult.Grounded(
                result.sources.map { LocalAskSource(it.title, it.excerpt, it.canonicalUrl) },
                result.modelNote?.let { context.getString(R.string.local_model_note, it.text, it.citedSources.first().title) },
            )
        }
        ::respond
    }
}

/** Model management only; no prompt, online switch or Send action in Settings. */
@Composable
internal fun LocalTravelModelEntry() {
    val context = LocalContext.current.applicationContext
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { ModelStore(File(context.noBackupFilesDir, "travel-assistant-models")) }
    val cache = remember(context) { File(context.cacheDir, "travel-assistant-model") }
    val supportsModel = remember { "arm64-v8a" in Build.SUPPORTED_ABIS }
    var installed by remember(store) { mutableStateOf(store.available()) }
    var busy by remember { mutableStateOf(false) }
    var qwenBusy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun task(action: suspend () -> Unit) {
        if (busy || qwenBusy) return
        busy = true
        failed = false
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            catch (_: LinkageError) { failed = true }
            finally { busy = false }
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
    AskModelManagementSection {
        if (!supportsModel) Text(stringResource(R.string.local_model_device))
        if (failed) Text(stringResource(R.string.local_model_error))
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
            TextButton(enabled = !busy && !qwenBusy,
                modifier = Modifier.testTag("local-travel-model-official-source"),
                onClick = {
                    try { uriHandler.openUri("https://huggingface.co/litert-community/Gemma3-1B-IT") }
                    catch (_: IllegalArgumentException) { failed = true }
                }) { Text(stringResource(R.string.local_model_official_source)) }
        }
        Button(enabled = supportsModel && !busy && !qwenBusy, onClick = { picker.launch(arrayOf("*/*")) }) {
            Text(stringResource(R.string.local_model_import))
        }
        if (installed) TextButton(enabled = !busy && !qwenBusy, onClick = { task {
            withContext(Dispatchers.IO) {
                check(!store.installed.exists() || store.installed.delete())
                check(cache.deleteRecursively())
            }
            installed = store.available()
        } }) { Text(stringResource(R.string.local_model_remove)) }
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
