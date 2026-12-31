package com.vuelty.travel
import android.content.Context
import androidx.compose.runtime.Composable
@Suppress("UNUSED_PARAMETER")
internal fun googleDriveForegroundSupported()=false

@Composable internal fun rememberGoogleDriveForeground(context:Context,repository:TripRepository,tripUid:String,
    enabled:Boolean,controller:GoogleForegroundController,onUpdated:()->Unit):GoogleForegroundCard?=null
