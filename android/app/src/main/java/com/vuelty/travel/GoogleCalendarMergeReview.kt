package com.vuelty.travel

import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime

internal const val GOOGLE_REVIEW_VISIBLE_LIMIT = 20

/** In-memory view for one authenticated and bound calendar, not a local calendar mutation. */
internal class GoogleCalendarReviewSnapshot private constructor(
    internal val entries: Map<String, GoogleCalendarChange>,
    internal val sourceCalendarId: String?,
) {
    fun merge(changes: GoogleCalendarChanges): GoogleCalendarReviewSnapshot {
        val origin = changes.sourceCalendarId
        if (!changes.fullSnapshot && origin != sourceCalendarId) throw IOException("Calendar changed during review")
        val all = if (changes.fullSnapshot) linkedMapOf() else LinkedHashMap(entries)
        changes.entries.forEach { row ->
            // A Google cancellation may have only ID and status. Reuse a prior verified marker
            // only for this same event in the same authorized calendar.
            val prior = if (origin == sourceCalendarId) entries[row.id]?.vueltyMarker else null
            all[row.id] = if (row.cancelled && row.vueltyMarker == null && prior != null && prior == row.id && isVueltyGoogleLinkMarker(prior))
                row.copy(vueltyMarker = prior) else row
        }
        if (all.size > GOOGLE_REVIEW_CACHE_MAX_ROWS) throw IOException("Too many entries to review safely")
        return GoogleCalendarReviewSnapshot(all, origin)
    }
    companion object {
        fun empty() = GoogleCalendarReviewSnapshot(emptyMap(), null)
    }
}

internal enum class GoogleCalendarHold { EXISTING, CANCELLED, OVERLAP, AMBIGUOUS_TIME }

internal data class GoogleCalendarProposedAddition(
    val remoteId: String, val title: String, val start: OffsetDateTime, val end: OffsetDateTime,
    internal val sourceCalendarId: String? = null,
)
internal data class GoogleCalendarMergePreview(
    val additions: List<GoogleCalendarProposedAddition>, val totalAdditions: Int,
    val held: Map<GoogleCalendarHold, Int>,
)

/** Never auto-convert the Google clock, apply remote deletes or overwrite local bookings. */
internal fun previewGoogleCalendarMerge(
    snapshot: GoogleCalendarReviewSnapshot, tripId: String, dates: ClosedRange<LocalDate>, events: List<Event>,
): GoogleCalendarMergePreview {
    val localInboundIds = events.mapTo(hashSetOf()) { it.id }
    val localIds = events.mapTo(hashSetOf()) { stableVueltyGoogleEventId(tripId, it.id) }
    val held = mutableMapOf<GoogleCalendarHold, Int>()
    fun hold(reason: GoogleCalendarHold) { held[reason] = (held[reason] ?: 0) + 1 }
    val possible = snapshot.entries.values.mapNotNull { event ->
        val start = parseGoogleReviewTime(event.start)
        val end = parseGoogleReviewTime(event.end)
        // Explicitly linked updates and tombstones are never proposals to edit or remove.
        if (event.id in localIds || snapshot.sourceCalendarId?.let { stableGoogleInboundId(it, event.id) in localInboundIds } == true) {
            hold(if (event.cancelled) GoogleCalendarHold.CANCELLED else GoogleCalendarHold.EXISTING)
            return@mapNotNull null
        }
        if (start != null && start.toLocalDate() !in dates) return@mapNotNull null
        if (event.cancelled) {
            hold(GoogleCalendarHold.CANCELLED)
            return@mapNotNull null
        }
        val title = event.title?.trim()?.takeIf { it.isNotBlank() && it.length <= 160 && it.none(Char::isISOControl) }
        if (event.recurring || start == null || end == null || title == null ||
            start.offset != end.offset || start.toLocalDate() != end.toLocalDate() ||
            end <= start || start.second != 0 || end.second != 0 || start.nano != 0 || end.nano != 0) {
            hold(GoogleCalendarHold.AMBIGUOUS_TIME)
            return@mapNotNull null
        }
        val time = start.toLocalTime()
        val endTime = end.toLocalTime()
        val sameDate = events.filter { it.date == start.toLocalDate() }
        if (sameDate.any { it.start == time && it.title.trim().equals(title, ignoreCase = true) }) {
            hold(GoogleCalendarHold.EXISTING)
            return@mapNotNull null
        }
        if (sameDate.any { local -> local.end == null || overlaps(time, endTime, local.start, local.end) }) {
            hold(GoogleCalendarHold.OVERLAP)
            return@mapNotNull null
        }
        GoogleCalendarProposedAddition(event.id, title, start, end, snapshot.sourceCalendarId)
    }
    val additions = possible.filter { candidate ->
        val conflict = possible.any { other ->
            other.remoteId != candidate.remoteId && other.start.toLocalDate() == candidate.start.toLocalDate() &&
                overlaps(candidate.start.toLocalTime(), candidate.end.toLocalTime(),
                    other.start.toLocalTime(), other.end.toLocalTime())
        }
        if (conflict) hold(GoogleCalendarHold.OVERLAP)
        !conflict
    }.sortedWith(compareBy({ it.start.toLocalDate() }, { it.start.toLocalTime() }, { it.title }))
    return GoogleCalendarMergePreview(additions.take(GOOGLE_REVIEW_VISIBLE_LIMIT), additions.size, held.toMap())
}

private fun parseGoogleReviewTime(value: String?) =
    value?.takeIf { it.length in 16..40 }?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }

private fun overlaps(a: LocalTime, b: LocalTime, c: LocalTime, d: LocalTime) = a < d && c < b
