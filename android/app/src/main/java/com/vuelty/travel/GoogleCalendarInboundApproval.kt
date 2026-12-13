package com.vuelty.travel

import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId

class GoogleCalendarInboundApproval internal constructor(
    internal val trip: Trip,
    internal val revision: Long,
    internal val selections: List<GoogleCalendarProposedAddition>,
    internal val dayZones: Map<LocalDate, ZoneId>,
    internal val events: List<Event>,
)

internal const val GOOGLE_INBOUND_ID_PREFIX = "google-inbound-v1-"

internal fun stableGoogleInboundId(calendarId: String, eventId: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("${calendarId.length}:$calendarId$eventId".toByteArray(Charsets.UTF_8))
    return GOOGLE_INBOUND_ID_PREFIX + digest.joinToString("") { "%02x".format(it.toInt() and 255) }
}

/** Reject clock ambiguity rather than converting, setting a zone, or guessing device time. */
internal fun googleInboundEvent(candidate: GoogleCalendarProposedAddition, zone: ZoneId?): Event? {
    val origin = candidate.sourceCalendarId?.takeIf(::validVueltyCalendarId) ?: return null
    if (candidate.remoteId.isBlank() || candidate.remoteId.length > 1024 || zone == null ||
        candidate.title.isBlank() || candidate.title.length > 160 || candidate.title.any(Char::isISOControl)) return null
    val start = candidate.start
    val end = candidate.end
    if (start.toLocalDate() != end.toLocalDate() || start.offset != end.offset || end <= start ||
        start.second != 0 || end.second != 0 || start.nano != 0 || end.nano != 0 ||
        zone.rules.getValidOffsets(start.toLocalDateTime()).singleOrNull() != start.offset ||
        zone.rules.getValidOffsets(end.toLocalDateTime()).singleOrNull() != end.offset) return null
    return Event(stableGoogleInboundId(origin, candidate.remoteId), candidate.title,
        start.toLocalDate(), start.toLocalTime(), end.toLocalTime(), Category.OTHER)
}

internal fun prepareGoogleCalendarInbound(
    workspace: CalendarWorkspace, selected: List<GoogleCalendarProposedAddition>, zones: Map<LocalDate, ZoneId>,
): GoogleCalendarInboundApproval? {
    val saved = workspace.calendar.events
    if (workspace.trip.demo || workspace.calendar.revision !in 0 until Long.MAX_VALUE ||
        selected.isEmpty() || selected.size > GOOGLE_REVIEW_VISIBLE_LIMIT ||
        selected.map { it.sourceCalendarId }.distinct().size != 1) return null
    val dayZones = selected.map { it.start.toLocalDate() }.distinct().associateWith { date ->
        if (date !in workspace.trip.start..workspace.trip.end) return null
        zones[date] ?: return null
    }
    val candidates = selected.map { googleInboundEvent(it, dayZones[it.start.toLocalDate()]) ?: return null }
    if (candidates.map { it.id }.distinct().size != candidates.size ||
        candidates.any { addition -> saved.any { it.id == addition.id || (it.date == addition.date && it.end == null) } ||
            validate(addition, saved + candidates) != null }) return null
    return GoogleCalendarInboundApproval(workspace.trip, workspace.calendar.revision, selected.toList(), dayZones, candidates)
}
