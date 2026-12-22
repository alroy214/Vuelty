package com.vuelty.travel
import androidx.compose.runtime.Composable

@Composable
internal fun LocalTravelModelEntry() = Unit

@Composable
internal fun rememberLocalTravelAsk(): suspend (String) -> LocalAskResult = {
    LocalAskResult.Unavailable(R.string.local_model_unavailable_build)
}
