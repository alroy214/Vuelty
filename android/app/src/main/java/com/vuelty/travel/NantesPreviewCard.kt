package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NantesPreviewCard(
    scope: DayPreviewContext?,
    destination: String,
    runtime: NantesPreviewRuntime = LocalNantesPreviewRuntime.current,
) {
    if (scope == null) return
    var batch by remember(runtime, scope, destination) { mutableStateOf<SelectedDayDiscoveryInput?>(null) }
    var attempted by remember(runtime, scope, destination) { mutableStateOf(false) }
    var checking by remember(runtime, scope, destination) { mutableStateOf(false) }
    val coroutine = rememberCoroutineScope()
    val visible = rememberVisibleDiscovery(batch, scope, runtime.now)
    if (!runtime.canCheck(scope, destination)) return
    Column {
        OutlinedButton(enabled = !checking, onClick = {
            if (!checking && runtime.canCheck(scope, destination)) {
                checking = true
                attempted = true
                batch = null
                coroutine.launch {
                    try {
                        batch = withContext(Dispatchers.IO) { runtime.check(scope, destination) }
                    } finally {
                        checking = false
                    }
                }
            }
        }) {
            Text(stringResource(if (checking) R.string.discovery_nantes_checking else R.string.discovery_nantes_check))
        }
        if (attempted && !checking && visible.isEmpty()) Text(stringResource(R.string.discovery_nantes_unverified))
        SelectedDayDiscoveryCard(visible)
    }
}
