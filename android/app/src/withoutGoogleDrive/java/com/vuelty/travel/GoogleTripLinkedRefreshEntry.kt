package com.vuelty.travel

import android.content.Context
import androidx.compose.runtime.Composable

/** Normal signed and Stable remain without Google linked refresh UI. */
@Composable
internal fun GoogleTripLinkedRefreshOption(context:Context,repository:TripRepository,tripUid:String,
    enabled:Boolean,onSelect:(GoogleTripReadContract.Binding)->Unit,onSelectMixed:(GoogleTripMixedReconciliation.Ticket)->Unit)=Unit
@Composable
internal fun GoogleTripLinkedRefreshEntry(context:Context,repository:TripRepository,binding:GoogleTripReadContract.Binding,
    enabled:Boolean,onFinished:()->Unit,onUpdated:(String)->Unit,onDisposed:()->Unit={},mixedReviewTicket:GoogleTripMixedReconciliation.Ticket?=null)=Unit
