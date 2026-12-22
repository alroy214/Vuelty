package com.vuelty.travel

import java.net.URI

/** Independently reviewed visit source, not a scheduled stop. */
internal data class SourcedVisit(val name: String, val source: URI)

/** The caller supplies a current snapshot independently of the request that built the proposal. */
internal sealed interface ItineraryPreviewRequest {
    val requested: DayPreviewContext

    data class Loading(override val requested: DayPreviewContext) : ItineraryPreviewRequest
    data class Complete(
        override val requested: DayPreviewContext,
        val proposal: TripDayProposal,
        val activityNames: Map<String, String> = emptyMap(),
        val sourcedVisits: List<SourcedVisit> = emptyList(),
    ) : ItineraryPreviewRequest
}

internal sealed interface ItineraryPresentation {
    data object Loading : ItineraryPresentation
    data object Stale : ItineraryPresentation
    data class Unavailable(
        val reason: Reason,
        val sourcedVisits: List<SourcedVisit> = emptyList(),
    ) : ItineraryPresentation
    data class Ready(
        val day: DayPreviewContext,
        val stops: List<Stop>,
    ) : ItineraryPresentation

    data class Stop(
        val name: String?,
        val activity: DayPreviewActivity,
    )

    enum class Reason {
        CURRENT_DAY_MISSING, EVIDENCE_MISSING, UNSUPPORTED_DAY, BOOKING_TIME_UNKNOWN,
        DAY_ZONE_MISSING, LOCAL_READ_FAILED,
        BOOKING_PLACE_UNKNOWN, ROUTE_UNKNOWN, NO_VERIFIED_ACTIVITIES
    }
}

internal fun presentDayItinerary(
    current: DayPreviewContext?,
    request: ItineraryPreviewRequest?,
): ItineraryPresentation {
    fun unavailable(reason: ItineraryPresentation.Reason) = ItineraryPresentation.Unavailable(reason)

    if (current == null) return unavailable(ItineraryPresentation.Reason.CURRENT_DAY_MISSING)
    if (request == null) return unavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING)
    if (current != request.requested) return ItineraryPresentation.Stale
    if (request is ItineraryPreviewRequest.Loading) return ItineraryPresentation.Loading
    val complete = request as ItineraryPreviewRequest.Complete
    return when (val result = complete.proposal) {
        TripDayProposal.MissingSnapshot -> unavailable(ItineraryPresentation.Reason.CURRENT_DAY_MISSING)
        TripDayProposal.UnsupportedDay -> unavailable(ItineraryPresentation.Reason.UNSUPPORTED_DAY)
        TripDayProposal.ChangedScope -> ItineraryPresentation.Stale
        is TripDayProposal.ExistingTimingUnverified -> unavailable(ItineraryPresentation.Reason.BOOKING_TIME_UNKNOWN)
        is TripDayProposal.ExistingPlacesUnverified -> unavailable(ItineraryPresentation.Reason.BOOKING_PLACE_UNKNOWN)
        is TripDayProposal.Preview -> when (val preview = result.preview.read(current)) {
            DayPreviewState.ScopeChanged, DayPreviewState.StaleRevision, DayPreviewState.WrongTrip ->
                ItineraryPresentation.Stale
            DayPreviewState.TripSnapshotMissing -> unavailable(ItineraryPresentation.Reason.CURRENT_DAY_MISSING)
            DayPreviewState.InvalidContext -> unavailable(ItineraryPresentation.Reason.UNSUPPORTED_DAY)
            DayPreviewState.PlannerInformationMissing -> unavailable(ItineraryPresentation.Reason.EVIDENCE_MISSING)
            DayPreviewState.TransferUnknown -> ItineraryPresentation.Unavailable(
                ItineraryPresentation.Reason.ROUTE_UNKNOWN, complete.sourcedVisits,
            )
            DayPreviewState.NoVerifiedActivities -> unavailable(ItineraryPresentation.Reason.NO_VERIFIED_ACTIVITIES)
            is DayPreviewState.Ready -> ItineraryPresentation.Ready(
                preview.context,
                preview.activities.map { activity ->
                    ItineraryPresentation.Stop(
                        complete.activityNames[activity.occurrenceId]?.trim()?.takeIf(String::isNotEmpty),
                        activity
                    )
                },
            )
        }
    }
}
