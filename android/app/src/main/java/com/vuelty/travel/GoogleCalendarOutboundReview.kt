package com.vuelty.travel

import java.time.ZoneId

internal const val GOOGLE_OUTBOUND_VISIBLE_LIMIT = 20

internal data class GoogleCalendarBoundDestination(
    val accountKey: String, val calendarId: String, val session: VueltyGoogleCalendarSession,
)

class GoogleCalendarOutboundReview internal constructor(
    internal val trip: Trip,
    internal val revision: Long,
    internal val event: Event,
    internal val zone: ZoneId,
    internal val destination: GoogleCalendarBoundDestination,
)

internal enum class GoogleCalendarOutboundResult {
    DECLINED, CONNECTION_CHANGED, STALE, SENT, ALREADY_SENT, CLOUD_CONFLICT,
}

internal fun isGoogleOutboundEligible(workspace: CalendarWorkspace, event: Event): Boolean =
    !workspace.trip.demo && event.date in workspace.trip.start..workspace.trip.end &&
        event.category == Category.SIGHTSEEING && !event.locked && event.end != null &&
        !event.id.startsWith(GOOGLE_INBOUND_ID_PREFIX) && event.id !in workspace.eventsWithTimingRecord &&
        workspace.calendar.events.any { it == event }

internal fun prepareGoogleCalendarOutbound(
    workspace: CalendarWorkspace, event: Event, zone: ZoneId?, destination: GoogleCalendarBoundDestination,
): GoogleCalendarOutboundReview? {
    if (zone == null || !validVueltyCalendarId(destination.calendarId) || !isGoogleOutboundEligible(workspace, event) ||
        previewVisit(workspace.trip.id, workspace.calendar.revision, event, zone) == null) return null
    return GoogleCalendarOutboundReview(workspace.trip, workspace.calendar.revision, event, zone, destination)
}

/** No mutation of local data, no remote updates/deletes, and no network request on a declined approval. */
internal fun sendGoogleCalendarOutbound(
    review: GoogleCalendarOutboundReview, approved: Boolean, account: String, session: VueltyGoogleCalendarSession,
    connection: GoogleCalendarConnectionCoordinator, readFreshVisit: (GoogleCalendarOutboundReview) -> GoogleCalendarVisit?,
): GoogleCalendarOutboundResult {
    if (!approved) return GoogleCalendarOutboundResult.DECLINED
    if (connection.boundDestination(account, session) != review.destination)
        return GoogleCalendarOutboundResult.CONNECTION_CHANGED
    val fresh = readFreshVisit(review) ?: return GoogleCalendarOutboundResult.STALE
    val expected = previewVisit(review.trip.id, review.revision, review.event, review.zone)
        ?: return GoogleCalendarOutboundResult.STALE
    if (!fresh.matchesApprovedVisit(expected)) return GoogleCalendarOutboundResult.STALE
    // The repository creates the visit only after checking the exact row and confirmed day zone
    // at the reviewed revision. No data is queued for a later background upload.
    return when (session.publishAfterApproval(fresh, review.revision)) {
        GoogleCalendarPublish.INSERTED -> GoogleCalendarOutboundResult.SENT
        GoogleCalendarPublish.ALREADY_PRESENT -> GoogleCalendarOutboundResult.ALREADY_SENT
        GoogleCalendarPublish.CONFLICT -> GoogleCalendarOutboundResult.CLOUD_CONFLICT
        GoogleCalendarPublish.STALE -> GoogleCalendarOutboundResult.STALE
    }
}

private fun previewVisit(tripId: String, revision: Long, event: Event, zone: ZoneId) = GoogleCalendarVisit.approved(
    EventRow(tripId, event.id, event.title, event.date.toString(), event.start.toString(), event.end?.toString(),
        event.category.name, "", "", event.locked), revision, zone, true)
