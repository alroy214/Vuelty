package com.vuelty.travel

import kotlinx.coroutines.CancellationException

/** Result of the read-only transactional preview. WaitingRemote means a remote write would
 * be needed or already pending. This slice never stages one or claims remote convergence. */
internal sealed interface TripLinkedRefreshPreview {
    data object Blocked:TripLinkedRefreshPreview
    data object WaitingRemote:TripLinkedRefreshPreview
    data object Unchanged:TripLinkedRefreshPreview
    data class Ready(val review:NewTripImportReview,val previous:TripSyncIntegration.Workbook):TripLinkedRefreshPreview
}

/** Unmounted linked-file refresh coordinator. Existing exact local link only; caller must
 * reauthorize the prior account and file explicitly using the Google Picker before read.
 * A missing/orphan/stale binding needs separate recovery, never a new trip import. */
internal class GoogleTripLinkedRefresh(private val repo:TripRepository,private val store:GoogleTripBindingStore){
    sealed interface Read {
        data object Unavailable:Read
        data object Blocked:Read
        data object WaitingRemote:Read
        data object Unchanged:Read
        data class Review(val expected:GoogleTripReadContract.Binding,val snapshot:GoogleTripReadContract.Snapshot,
            val local:TripLinkedRefreshPreview.Ready):Read
    }
    enum class Commit { UPDATED_LOCAL, UPDATED_LOCAL_RECONNECT_REQUIRED, REFUSED }

    fun localEvidence(tripUid:String)=store.localEvidence(tripUid,repo)

    private fun stillMatched(expected:GoogleTripReadContract.Binding):Boolean=
        localEvidence(expected.tripUid)==GoogleTripBindingStore.LocalEvidence.Matched(expected)

    fun readAfterExplicitAuthorization(expected:GoogleTripReadContract.Binding,
        port:GoogleTripReadContract.SelectedFilePort):Read {
        val evidence=localEvidence(expected.tripUid)
        if(evidence!=GoogleTripBindingStore.LocalEvidence.Matched(expected)){
            runCatching { port.close() }
            return if(evidence==GoogleTripBindingStore.LocalEvidence.WaitingRemote)Read.WaitingRemote else Read.Blocked
        }
        val snapshot=try{GoogleTripReadContract.read(port,expected)}
            catch(c:CancellationException){throw c}
            catch(_:Exception){return Read.Unavailable}
        return planSnapshot(expected,snapshot)
    }

    /** Synthetic fixtures only or a snapshot produced by the exact selected port above. */
    internal fun planSnapshot(expected:GoogleTripReadContract.Binding,snapshot:GoogleTripReadContract.Snapshot):Read{
        val next=snapshot.binding
        val evidence=localEvidence(expected.tripUid)
        if(evidence==GoogleTripBindingStore.LocalEvidence.WaitingRemote)return Read.WaitingRemote
        if(evidence!=GoogleTripBindingStore.LocalEvidence.Matched(expected)||next.accountKey!=expected.accountKey||
            next.canonicalBinding()!=expected.canonicalBinding()||
            next.version.toLong()<expected.version.toLong()||
            (next.version==expected.version&&(next.headRevision!=expected.headRevision||next.contentSha256!=expected.contentSha256)))
            return Read.Blocked
        return when(val preview=repo.prepareLinkedTripRefresh(expected.canonicalBinding(),expected.observedVersion(),snapshot.remote())){
            TripLinkedRefreshPreview.Blocked->Read.Blocked
            TripLinkedRefreshPreview.WaitingRemote->Read.WaitingRemote
            // No hidden journal/binding advance. A changed provider version without canonical
            // changes needs a separately reviewed metadata-only checkpoint transaction.
            TripLinkedRefreshPreview.Unchanged->Read.Unchanged
            is TripLinkedRefreshPreview.Ready->Read.Review(expected,snapshot,preview)
        }
    }

    fun apply(review:Read.Review,approvedKey:String):Commit {
        val expected=review.expected
        if(approvedKey!=review.local.review.approvalKey||!stillMatched(expected)||
            planSnapshot(expected,review.snapshot)!=review)return Commit.REFUSED
        val result=repo.commitReviewedLinkedTripRefresh(expected.canonicalBinding(),expected.observedVersion(),
            review.snapshot.remote(),approvedKey)
        if(result!=TripSyncCanonicalResult.COMMITTED)return Commit.REFUSED
        val linked=try{store.recordAfterLocalCommit(expected,review.snapshot,repo)}catch(_:Exception){null}
        return if(linked==GoogleTripBindingStore.Save.SAVED||linked==GoogleTripBindingStore.Save.ALREADY_SAVED)
            Commit.UPDATED_LOCAL else Commit.UPDATED_LOCAL_RECONNECT_REQUIRED
    }
}
