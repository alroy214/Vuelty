package com.vuelty.travel

import java.time.Instant

/** Already reviewed source material supplied for exactly one selected trip revision and day. */
internal data class ReviewedParisEvidenceBatch(
    val scope: DayPreviewContext,
    val start: ProposalAnchor,
    val end: ProposalAnchor,
    val existingPlaces: Map<String, ScheduledPlaceIds>,
    val visits: List<ReviewedParisVisit>,
    val walks: List<ParisWalkEvidence>
)

internal data class ReviewedParisVisit(
    val evidence: ParisVisitEvidence,
    val proposedWindow: ItineraryTimeWindow,
    val displayName: String?
)

/**
 * Read-only join. No network, bundled or invented evidence, implied reservation, or calendar mutation.
 * An absent, stale, oversized or internally inconsistent batch must not become a proposal.
 */
internal fun reviewParisDayRequest(
    current: TripTimelineSnapshot?,
    scope: DayPreviewContext,
    batch: ReviewedParisEvidenceBatch?,
    now: Instant
): ItineraryPreviewRequest.Complete? {
    if (current == null || batch == null || batch.scope != scope ||
        current.trip.id != scope.tripId || current.revision != scope.revision ||
        current.trip.demo || scope.date !in current.trip.start..current.trip.end ||
        batch.start.at < now || batch.start.at >= batch.end.at ||
        batch.visits.isEmpty() || batch.visits.size > 24 || batch.walks.size > 48 ||
        batch.existingPlaces.size > 48
    ) return null

    val accepted = batch.visits.map { visit ->
        val checked = visit.evidence.plannerVisit(scope, visit.proposedWindow, now) ?: return null
        visit to checked
    }
    if (accepted.map { it.second.input.occurrenceId }.distinct().size != accepted.size) return null
    // An unreviewed transfer contributes no route evidence. It does not invalidate
    // independently checked visit sources or authorize a connection of its own.
    val walks = batch.walks.mapNotNull { it.plannerWalk(scope, now)?.input }
    val stay = accepted.mapNotNull { (_, checked) -> checked.reviewedStay(now) }
    val inputs = ScopedDayInputs(scope, batch.start, batch.end, batch.existingPlaces.toMap(),
        accepted.map { it.second.input }, walks + stay)
    val names = accepted.mapNotNull { (candidate, checked) ->
        candidate.displayName?.trim()?.takeIf { name ->
            name.isNotEmpty() && name.length <= 120 && name.none { it.isISOControl() }
        }
            ?.let { checked.input.occurrenceId to it }
    }.toMap()
    val visitSources = accepted.mapNotNull { (_, checked) ->
        names[checked.input.occurrenceId]?.let { SourcedVisit(it, checked.provenance.officialSource) }
    }.distinct().sortedBy(SourcedVisit::name)
    return ItineraryPreviewRequest.Complete(
        scope, previewTripDay(current, scope.date, scope.zone, inputs), names, visitSources,
    )
}
