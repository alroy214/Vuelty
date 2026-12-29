package com.vuelty.travel

import androidx.compose.runtime.Composable

/** Unmounted shared review UI. Actual owner screen must supply the one current
 * read-only linked refresh plan, cancel handler and apply callback. No network
 * or repository mutation occurs while this composable is displayed. */
@Composable
internal fun GoogleTripLinkedRefreshReview(plan:GoogleTripLinkedRefresh.Read.Review,enabled:Boolean,busy:Boolean,
    onApprove:(String)->Unit,onCancel:()->Unit){
    NewTripImportReviewDialog(plan.local.review,enabled,busy,
        onConfirm={if(enabled&&!busy)onApprove(plan.local.review.approvalKey)},
        onCancel={if(!busy)onCancel()},refresh=true)
}
