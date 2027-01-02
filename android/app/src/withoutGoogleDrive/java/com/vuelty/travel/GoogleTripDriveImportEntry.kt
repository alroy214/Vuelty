package com.vuelty.travel

import android.content.Context
import androidx.compose.runtime.Composable

/** Debug-only integration candidate: no release UI, dependency or auth activation. */
internal fun googleTripDriveImportAvailable(): Boolean = false

@Composable
internal fun GoogleTripDriveImportEntry(context:Context,repository:TripRepository,enabled:Boolean,
    onWorkingChanged:(Boolean)->Unit,onImported:(String)->Unit) = Unit
