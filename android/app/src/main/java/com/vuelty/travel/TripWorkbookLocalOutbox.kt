package com.vuelty.travel

/** Derived from the durable committed canonical baseline and current local rows.
 * A fingerprint is for local review/deduplication only. No transport or approval is implied. */
internal sealed interface TripWorkbookLocalOutboxStatus {
    data object Unavailable : TripWorkbookLocalOutboxStatus
    data object Unchanged : TripWorkbookLocalOutboxStatus
    data object HeldForReview : TripWorkbookLocalOutboxStatus
    data class Pending(val operationId:String,val baseHash:String,val localHash:String,
        val observedVersion:String) : TripWorkbookLocalOutboxStatus
}

internal fun workbookLocalOutboxIdentity(state:TripSyncCanonicalState,binding:GoogleTripReadContract.Binding,
    origin:TripGoogleForegroundOrigin,context:TripSyncCanonicalContext?):TripWorkbookLocalOutboxStatus {
    val selected=binding.canonicalBinding()
    if(origin.tripId!=binding.tripUid||!validTripGoogleForegroundGeneration(origin.generation)||
        state.tripId!=binding.tripUid||state.selectedFileId!=selected.selectedFileId||
        state.format!=selected.format.name||state.selectionNonce!=selected.selectionNonce||
        state.remoteVersion!=binding.observedVersion())return TripWorkbookLocalOutboxStatus.Unavailable
    if(state.state!=TripSyncCanonical.LOCAL_ONLY||state.needsRemoteWrite||context==null||
        context.priorKey!=TripSyncCanonical.priorKey(state))return TripWorkbookLocalOutboxStatus.HeldForReview
    if(context.localPayloadHash==state.payloadHash)return TripWorkbookLocalOutboxStatus.Unchanged
    val id=TripSyncPersistence.digest(listOf("workbook-local-review/1",origin.tripId,origin.generation,
        binding.observedVersion(),context.priorKey,state.payloadHash,context.localPayloadHash))
    return TripWorkbookLocalOutboxStatus.Pending(id,state.payloadHash,context.localPayloadHash,binding.observedVersion())
}
