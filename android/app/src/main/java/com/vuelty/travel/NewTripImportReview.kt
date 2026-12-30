package com.vuelty.travel

/** Immutable review descriptor. The DAO reconstructs it under the same transaction
 * before inserting anything; UI must display the exact source and projection. */
internal data class NewTripImportReview(
    val binding: TripSyncIntegration.Binding,
    val remote: TripSyncIntegration.Remote,
    internal val anchor: TripSyncAnchor,
    internal val draft: TripSyncDraftReview,
    val projection: TripSyncCanonicalReview.Ready
) {
    val approvalKey: String get() = projection.approvalKey
}
