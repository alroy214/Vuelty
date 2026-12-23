package com.vuelty.travel

import android.os.Build
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

/** Engine-free Preview can explicitly request a signed full APK, never load native code dynamically. */
@Composable
internal fun LocalTravelModelEntry() {
    val context = LocalContext.current
    if (BuildConfig.LOCAL_TRAVEL_ENGINE_AVAILABLE || context.packageName != "com.vuelty.travel.preview") return
    if ("arm64-v8a" !in Build.SUPPORTED_ABIS) {
        Text(stringResource(R.string.local_model_device))
        return
    }
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("local-ai-install-engine")) {
        Text(stringResource(R.string.local_model_engine_title))
    }
    if (expanded) {
        val appContext = context.applicationContext
        val packages = remember(appContext) { VueltyPreviewPackages(appContext) }
        Text(stringResource(R.string.local_model_engine_hint))
        VueltyPreviewCheckCard(
            supported = true,
            download = { offer, checkActive, progress ->
                packages.verifyDownloaded(offer, VueltyPreviewInstaller.staging(appContext), checkActive, progress,
                    requestedRuntime = VueltyPreviewRuntime.Ai)
            },
            install = { VueltyPreviewInstaller.open(context, it) },
            explicitEngineInstall = true,
        ) { VueltyPreviewDiscovery.find(packages.installed(), VueltyPreviewRuntime.Ai) }
    }
}

@Composable
internal fun rememberLocalTravelAsk(): suspend (String) -> LocalAskResult = {
    LocalAskResult.Unavailable(R.string.local_model_unavailable_build)
}
