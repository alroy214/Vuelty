package com.vuelty.travel
import android.content.Context
import androidx.compose.runtime.Composable
@Suppress("UNUSED_PARAMETER")
internal fun googleCalendarForegroundSupported()=false

@Composable internal fun rememberGoogleCalendarForeground(context:Context,tripUid:String,enabled:Boolean,
    controller:GoogleForegroundController):GoogleForegroundCard?=null
