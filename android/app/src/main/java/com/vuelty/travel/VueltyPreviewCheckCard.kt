package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface PreviewCheckStatus {
    data object Idle : PreviewCheckStatus
    data object Checking : PreviewCheckStatus
    data object NoOffer : PreviewCheckStatus
    data object Unavailable : PreviewCheckStatus
    data class Available(val offer: VueltyPreviewOffer) : PreviewCheckStatus
}

@Composable
internal fun VueltyPreviewCheckCard(supported: Boolean, lookup: () -> VueltyPreviewOffer?) {
    val scope = rememberCoroutineScope()
    var status by remember(supported) { mutableStateOf<PreviewCheckStatus>(PreviewCheckStatus.Idle) }
    OutlinedCard(Modifier.fillMaxWidth().testTag("preview-update-card")) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(R.string.preview_update_title), style = MaterialTheme.typography.titleSmall)
            val result = when (val current = status) {
                PreviewCheckStatus.Idle -> if (supported) null else stringResource(R.string.preview_update_unsupported)
                PreviewCheckStatus.Checking -> stringResource(R.string.preview_update_checking)
                PreviewCheckStatus.NoOffer -> stringResource(R.string.preview_update_none)
                PreviewCheckStatus.Unavailable -> stringResource(R.string.preview_update_error)
                is PreviewCheckStatus.Available -> stringResource(R.string.preview_update_found, current.offer.version)
            }
            if (result != null) {
                Text(result, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (supported) {
                TextButton(
                    modifier = Modifier.testTag("preview-update-check"),
                    enabled = status != PreviewCheckStatus.Checking,
                    onClick = {
                        if (status != PreviewCheckStatus.Checking) {
                            status = PreviewCheckStatus.Checking
                            scope.launch {
                                status = try {
                                    val offer = withContext(Dispatchers.IO) { lookup() }
                                    if (offer == null) PreviewCheckStatus.NoOffer else PreviewCheckStatus.Available(offer)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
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
