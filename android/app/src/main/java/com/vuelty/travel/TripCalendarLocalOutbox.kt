package com.vuelty.travel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** A local observation, never an approval, request, remote status or retry instruction. */
internal sealed interface TripCalendarLocalOutboxStatus {
    data object Unavailable : TripCalendarLocalOutboxStatus
    data object NoEstablishedMirrors : TripCalendarLocalOutboxStatus
    data object NoLocalChanges : TripCalendarLocalOutboxStatus
    data class ChangesToReview(val count: Int) : TripCalendarLocalOutboxStatus
    data class Held(val reason: Reason) : TripCalendarLocalOutboxStatus
    enum class Reason { PENDING_MUTATION, INBOUND_REVIEW, INVALID_EVIDENCE, SOURCE_CHANGED, ROW_UNAVAILABLE }
}

/** Scoped local Room observation only. Caller must verify current existing read permission and
 * selected account/calendar, and collect only in its active trip lifecycle. No session/token,
 * transport, intent, event payload, write operation, timer or scheduler is exposed. A previously
 * emitted status is not authority: UI must discard it when the supplied scope ceases to be current. */
internal class RoomTripCalendarLocalOutbox(private val db: TravelDatabase) {
    fun read(binding: TripCalendarSyncBinding, expectedOrigin: TripGoogleForegroundOrigin,
        stillSelected: () -> Boolean): TripCalendarLocalOutboxStatus =
        readLocalCalendarOutbox(db, binding, expectedOrigin, stillSelected)

    /** Room invalidations only; a receipt/notice can change without advancing trip revision.
     * Recompute the exact selected scope and emit distinct statuses, including on initial collection.
     * Other trips cannot create a candidate; there is no provider call even on invalidation. */
    fun observe(binding: TripCalendarSyncBinding, expectedOrigin: TripGoogleForegroundOrigin,
        stillSelected: () -> Boolean): Flow<TripCalendarLocalOutboxStatus> =
        changes()
            .map { read(binding, expectedOrigin, stillSelected) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
            .buffer(0)

    /** Writer-specific exact committed candidate observation; a same-count edit still changes
     * its identity/revision and can be admitted only after a fresh runtime recheck. */
    fun observeWriter(permission:GoogleCalendarForegroundWritePermission,
        access:GoogleCalendarForegroundWritePermission.Access,
        boundaries:Flow<NativeCalendarWriterManualBoundary?> = flowOf(null),active:()->Boolean):Flow<NativeCalendarForegroundUpdateCandidate?> =
        changes().combine(boundaries){_,boundary->selectNativeCalendarForegroundUpdate(db,permission,access,boundary,active)}
            .distinctUntilChanged().flowOn(Dispatchers.IO).buffer(0)

    private fun changes()=db.invalidationTracker.createFlow("trips", "events", "stays", "metadata",
            "trip_google_foreground_origin", "trip_calendar_native_origin",
            "trip_calendar_event_journal", "trip_calendar_inbound_checkpoint",
            "trip_calendar_retired_scope", "trip_sync_canonical", "trip_sync_journal")
}
