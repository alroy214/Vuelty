package com.vuelty.travel

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Capture [revision] from the same trip/calendar snapshot used to build the proposal. */
internal data class DayPreviewContext(
    val tripId: String,
    val revision: Long,
    val date: LocalDate,
    val zone: ZoneId
) {
    init {
        require(tripId.isNotBlank() && revision >= 0)
    }
}

internal data class DayPreviewActivity(
    val occurrenceId: String,
    val placeId: String,
    val sourceRef: String,
    val startsAt: ZonedDateTime,
    val endsAt: ZonedDateTime,
    val admission: ProposalAdmission
)

internal sealed interface DayPreviewState {
    data class Ready(
        val context: DayPreviewContext,
        val activities: List<DayPreviewActivity>,
        /** Evidence only. The planner has not selected actual transfer departure or arrival times. */
        val connections: List<ProposalRouteEvidence>
    ) : DayPreviewState

    data object TripSnapshotMissing : DayPreviewState
    data object PlannerInformationMissing : DayPreviewState
    data object WrongTrip : DayPreviewState
    data object StaleRevision : DayPreviewState
    data object ScopeChanged : DayPreviewState
    data object InvalidContext : DayPreviewState
    data object TransferUnknown : DayPreviewState

    /** The planner found nothing it could verify; it cannot distinguish unknown from infeasible. */
    data object NoVerifiedActivities : DayPreviewState
}

/** Presentation boundary only. No calendar edits, approval tokens, network calls, or stored changes. */
internal class RevisionBoundDayPreview private constructor(
    private val builtFor: DayPreviewContext,
    private val state: DayPreviewState
) {
    fun read(current: DayPreviewContext?): DayPreviewState = when {
        current == null -> DayPreviewState.TripSnapshotMissing
        current.tripId != builtFor.tripId -> DayPreviewState.WrongTrip
        current.revision != builtFor.revision -> DayPreviewState.StaleRevision
        current.date != builtFor.date || current.zone != builtFor.zone -> DayPreviewState.ScopeChanged
        else -> state
    }

    companion object {
        fun create(context: DayPreviewContext, result: FeasibleDayProposal?) = RevisionBoundDayPreview(
            context, when (result) {
                null -> DayPreviewState.PlannerInformationMissing
                FeasibleDayProposal.InvalidContext -> DayPreviewState.InvalidContext
                FeasibleDayProposal.UnverifiedConnection -> DayPreviewState.TransferUnknown
                FeasibleDayProposal.NoFeasibleActivities -> DayPreviewState.NoVerifiedActivities
                is FeasibleDayProposal.Proposed -> ready(context, result)
            }
        )

        private fun ready(context: DayPreviewContext, proposal: FeasibleDayProposal.Proposed): DayPreviewState {
            if (proposal.activities.isEmpty() || proposal.connections.isEmpty() ||
                proposal.activities.any { it.sourceRef.isBlank() || it.occurrenceId.isBlank() || it.placeId.isBlank() } ||
                proposal.connections.any { it.sourceRef.isBlank() }
            ) return DayPreviewState.PlannerInformationMissing

            val start = context.date.atStartOfDay(context.zone).toInstant()
            val end = context.date.plusDays(1).atStartOfDay(context.zone).toInstant()
            if (proposal.activities.any { it.window.start < start || it.window.endExclusive > end }) {
                return DayPreviewState.InvalidContext
            }

            return DayPreviewState.Ready(
                context,
                proposal.activities.map { activity ->
                    DayPreviewActivity(
                        activity.occurrenceId,
                        activity.placeId,
                        activity.sourceRef,
                        activity.window.start.atZone(context.zone),
                        activity.window.endExclusive.atZone(context.zone),
                        activity.admission
                    )
                },
                proposal.connections.toList()
            )
        }
    }
}
