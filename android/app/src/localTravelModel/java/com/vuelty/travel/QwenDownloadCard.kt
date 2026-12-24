package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Model files only; this panel never sees a question, account, trip or search setting. */
@Composable
internal fun QwenDownloadCard(
    available: () -> Boolean,
    fetch: (() -> Unit, (Long) -> Unit) -> Unit,
    remove: () -> Unit,
    onBusyChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var staged by remember { mutableStateOf(available()) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    SideEffect { onBusyChanged(busy) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    val bytes = remember { MutableStateFlow(0L) }
    val copied by bytes.collectAsState()
    val percent = (100 * copied.coerceIn(0, QwenModelDownload.modelBytes) / QwenModelDownload.modelBytes).toInt().coerceAtMost(99)

    Column {
        Text(stringResource(R.string.local_model_qwen_size))
        if (staged) Text(stringResource(R.string.local_model_qwen_staged), Modifier.testTag("qwen-staged"))
        if (failed) Text(stringResource(R.string.local_model_qwen_error), Modifier.testTag("qwen-error"))
        if (busy && downloadJob != null) {
            LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.testTag("qwen-progress"))
            Text(stringResource(R.string.local_model_qwen_progress, percent))
            TextButton(onClick = { downloadJob?.cancel() }, modifier = Modifier.testTag("qwen-cancel")) {
                Text(stringResource(R.string.local_model_qwen_cancel))
            }
        }
        if (!busy && !staged) Button(
            modifier = Modifier.testTag("qwen-download"),
            onClick = {
                if (!busy) {
                    busy = true
                    failed = false
                    bytes.value = 0
                    downloadJob = scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                val running = currentCoroutineContext()
                                fetch({ running.ensureActive() }) { bytes.value = it }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            staged = available()
                            busy = false
                            downloadJob = null
                        }
                    }
                }
            },
        ) { Text(stringResource(R.string.local_model_qwen_download)) }

        if (!busy && staged) TextButton(
            modifier = Modifier.testTag("qwen-remove"),
            onClick = {
                if (!busy) {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { remove() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            staged = available()
                            busy = false
                        }
                    }
                }
            },
        ) { Text(stringResource(R.string.local_model_qwen_remove)) }
    }
}
