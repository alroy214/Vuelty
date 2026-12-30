package com.vuelty.travel

/** Local create-only coordinator. Never calls OAuth or writes back to Google.
 * The source snapshot is immutable and was explicitly selected; the review key is
 * reconstructed under the repository transaction before local mutation. */
internal class GoogleTripDriveImport(private val repo:TripRepository,private val store:()->GoogleTripBindingStore){
    data class Review(val snapshot:GoogleTripReadContract.Snapshot,val local:NewTripImportReview)
    enum class Result { LINKED_LOCAL, SAVED_LOCAL_RECONNECT_REQUIRED, REFUSED }

    fun prepare(port:GoogleTripReadContract.SelectedFilePort):Review?=
        prepareSnapshot(GoogleTripReadContract.read(port))

    internal fun prepareSnapshot(snapshot:GoogleTripReadContract.Snapshot):Review?=
        repo.prepareNewTripImport(snapshot.binding.canonicalBinding(),snapshot.remote())?.let { Review(snapshot,it) }

    fun commit(review:Review,approvedKey:String):Result {
        if(approvedKey!=review.local.approvalKey||
            review.local.binding!=review.snapshot.binding.canonicalBinding()||review.local.remote!=review.snapshot.remote())
            return Result.REFUSED
        val committed=repo.commitReviewedNewTripImport(review.local.binding,review.local.remote,approvedKey)
        if(committed!=TripSyncCanonicalResult.COMMITTED)return Result.REFUSED
        // Room is already committed. Never rerun create to recover ancillary storage.
        val saved=try{store().recordAfterLocalCommit(null,review.snapshot,repo)}catch(_:Exception){null}
        return if(saved==GoogleTripBindingStore.Save.SAVED||saved==GoogleTripBindingStore.Save.ALREADY_SAVED)
            Result.LINKED_LOCAL else Result.SAVED_LOCAL_RECONNECT_REQUIRED
    }
}
