package com.vuelty.travel

import java.security.MessageDigest
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

internal const val GOOGLE_CONFLICT_VISIBLE_LIMIT = 10

internal enum class GoogleLinkedConflictKind { DIFFERENT, CANCELLED }

internal data class GoogleLinkedConflict(
    val kind: GoogleLinkedConflictKind,
    val local: Event,
    val localZone: ZoneId?,
    val remoteTitle: String?,
    val remoteStart: OffsetDateTime?,
    val remoteEnd: OffsetDateTime?,
    val localFingerprint: String,
    val remoteFingerprint: String,
)

internal data class GoogleLinkedConflictReview(
    val tripId: String, val revision: Long, val conflicts: List<GoogleLinkedConflict>,
    val totalConflicts: Int, val unresolved: Int,
) {
    fun isCurrent(workspace: CalendarWorkspace): Boolean =
        workspace.trip.id == tripId && workspace.calendar.revision == revision
}

internal fun googleCalendarLinkedDates(
    snapshot: GoogleCalendarReviewSnapshot, workspace: CalendarWorkspace,
): Set<LocalDate> = linkedOrdinaryRows(snapshot, workspace).mapTo(linkedSetOf()) { it.first.date }

internal fun reviewGoogleLinkedConflicts(
    snapshot: GoogleCalendarReviewSnapshot, workspace: CalendarWorkspace, zones: Map<LocalDate, ZoneId>,
): GoogleLinkedConflictReview {
    var unresolved = 0
    val changed = linkedOrdinaryRows(snapshot, workspace).mapNotNull { (local, remote) ->
        val zone = zones[local.date]
        if (remote.cancelled) {
            return@mapNotNull GoogleLinkedConflict(GoogleLinkedConflictKind.CANCELLED, local, zone,
                null, null, null, conflictFingerprint(local.title, local.date, local.start, local.end, zone?.id),
                conflictFingerprint("cancelled", remote.id))
        }
        val name = remote.title?.trim()?.takeIf { it.isNotBlank() && it.length <= 160 && it.none(Char::isISOControl) }
        val start = parseConflictTime(remote.start)
        val end = parseConflictTime(remote.end)
        val localEnd = local.end
        if (remote.recurring || name == null || start == null || end == null || !end.isAfter(start) ||
            zone == null || localEnd == null || localEnd <= local.start) {
            unresolved++
            return@mapNotNull null
        }
        val localStartClock = local.date.atTime(local.start)
        val localEndClock = local.date.atTime(localEnd)
        val localStartOffset = zone.rules.getValidOffsets(localStartClock).singleOrNull()
        val localEndOffset = zone.rules.getValidOffsets(localEndClock).singleOrNull()
        if (localStartOffset == null || localEndOffset == null) {
            unresolved++
            return@mapNotNull null
        }
        val localHash = conflictFingerprint(local.title.trim(), localStartClock.toInstant(localStartOffset),
            localEndClock.toInstant(localEndOffset))
        val cloudHash = conflictFingerprint(name, start.toInstant(), end.toInstant())
        if (localHash == cloudHash) return@mapNotNull null
        GoogleLinkedConflict(GoogleLinkedConflictKind.DIFFERENT, local, zone, name, start, end, localHash, cloudHash)
    }.sortedWith(compareBy({ it.local.date }, { it.local.start }, { it.local.title }))
    return GoogleLinkedConflictReview(workspace.trip.id, workspace.calendar.revision,
        changed.take(GOOGLE_CONFLICT_VISIBLE_LIMIT), changed.size, unresolved)
}

private fun linkedOrdinaryRows(
    snapshot: GoogleCalendarReviewSnapshot, workspace: CalendarWorkspace,
): List<Pair<Event, GoogleCalendarChange>> {
    val origin = snapshot.sourceCalendarId?.takeIf(::validVueltyCalendarId) ?: return emptyList()
    if (workspace.trip.demo) return emptyList()
    val ordinary = workspace.calendar.events.filter { event ->
        !event.locked && event.category != Category.STAY && event.category != Category.TRANSIT &&
            event.id !in workspace.eventsWithTimingRecord && event.date in workspace.trip.start..workspace.trip.end
    }
    val inbound = ordinary.filter { it.id.startsWith(GOOGLE_INBOUND_ID_PREFIX) }.associateBy(Event::id)
    val outbound = ordinary.filterNot { it.id.startsWith(GOOGLE_INBOUND_ID_PREFIX) }.associateBy {
        stableVueltyGoogleEventId(workspace.trip.id, it.id)
    }
    return snapshot.entries.values.mapNotNull { remote ->
        val local = inbound[stableGoogleInboundId(origin, remote.id)] ?: outbound[remote.id]?.takeIf {
            remote.vueltyMarker == remote.id && isVueltyGoogleLinkMarker(remote.id)
        }
        local?.let { it to remote }
    }
}

private fun parseConflictTime(value: String?) =
    value?.takeIf { it.length in 16..40 }?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }

private fun conflictFingerprint(vararg values: Any?): String {
    val material = values.joinToString("") {
        val value = it?.toString().orEmpty()
        "${value.length}:$value"
    }
    return MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
