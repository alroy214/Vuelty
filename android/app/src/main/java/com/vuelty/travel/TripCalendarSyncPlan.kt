package com.vuelty.travel

import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Pure proposal layer for a single app-created calendar. No HTTP, storage, OAuth or UI effects. */
internal data class TripCalendarSyncBinding(val tripUid: String, val accountKey: String, val calendarId: String) {
    init {
        require(syncKey(tripUid) && Regex("[0-9a-f]{64}").matches(accountKey))
        require(validVueltyCalendarId(calendarId))
    }
}

/** Active binding and exact single scope must come from verified consent + calendar GET readback. */
internal data class TripCalendarAccess(val stored: TripCalendarSyncBinding, val verified: TripCalendarSyncBinding,
    val grantedScopes: Set<String>) {
    fun validFor(tripUid: String) = stored == verified && stored.tripUid == tripUid &&
        grantedScopes == setOf(VUELTY_GOOGLE_CALENDAR_SCOPE)
}

internal data class TripCalendarSyncEndpoint(val date: LocalDate, val time: LocalTime?, val zone: ZoneId?,
    val offset: ZoneOffset?) {
    fun resolved(): OffsetDateTime? {
        val clock = time ?: return null
        val iana = zone ?: return null
        val exactOffset = offset ?: return null
        val civil = date.atTime(clock)
        return OffsetDateTime.of(civil, exactOffset).takeIf {
            iana.id in ZoneId.getAvailableZoneIds() && exactOffset in iana.rules.getValidOffsets(civil) &&
                exactOffset.totalSeconds % 60 == 0 && clock.second == 0 && clock.nano == 0 && date.year in 1..9999
        }
    }
}

/** Neutral interchange DTO. Map from validated workbook/Room state, not from display strings. */
internal data class TripCalendarSyncEvent(val tripUid: String, val eventUid: String, val title: String,
    val start: TripCalendarSyncEndpoint, val end: TripCalendarSyncEndpoint?, val category: Category,
    val colorHex: String, val city: String, val location: String, val notes: String,
    val status: String, val timePrecision: String, val scenario: String, val includeDefault: Boolean,
    val revision: Long, val activityType: String, val locked: Boolean, val deleted: Boolean)

internal data class TripCalendarLabel(val id: String, val name: String, val backgroundColor: String) {
    init {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false))
        require(name.length <= 50 && Regex("#[0-9a-fA-F]{6}").matches(backgroundColor))
    }
    fun json(): Map<String, String> = mapOf("id" to id, "name" to name, "backgroundColor" to backgroundColor)
}

internal data class TripCalendarLabelRead(val calendarId: String, val etag: String?, val labels: List<TripCalendarLabel>)
internal enum class TripCalendarHttpMethod { GET, POST, PATCH, DELETE }
internal data class TripCalendarRequestPlan(val method: TripCalendarHttpMethod, val path: String,
    val headers: Map<String, String> = emptyMap(), val body: Map<String, Any> = emptyMap())

internal enum class TripCalendarReviewReason { ACCESS_MISMATCH, INVALID_ROW, UNSELECTED_SCENARIO,
    NOT_SCHEDULED, UNRESOLVED_TIMING, PROTECTED, TOMBSTONE, REMOTE_MISSING, REMOTE_CHANGED,
    REMOTE_IDENTITY, LABEL_CONFLICT, LABEL_LIMIT, LABELS_NOT_VERIFIED, STALE_LOCAL, EXTERNAL_EVENT }

internal sealed interface TripCalendarPlan {
    data object NoOp : TripCalendarPlan
    data class Review(val reason: TripCalendarReviewReason) : TripCalendarPlan
    data class Request(val request: TripCalendarRequestPlan) : TripCalendarPlan
}

/** Verified exact event GET, not absence from a partial list. Normalize remote projection first. */
internal sealed interface TripCalendarEventRead {
    val calendarId: String
    val eventId: String
    data class Absent(override val calendarId: String, override val eventId: String) : TripCalendarEventRead
    data class Present(override val calendarId: String, override val eventId: String, val etag: String?,
        val marker: String?, val cancelled: Boolean, val hasAttendees: Boolean, val recurring: Boolean,
        val defaultEvent: Boolean, val projectedFields: Map<String, Any>) : TripCalendarEventRead
}

/** Merge decision bound to exact event data/revision and remote read. Protected/destructive actions
 * additionally need separate explicit review; an ordinary automatic reconciliation never grants these. */
internal data class TripCalendarMergeDecision(val event: TripCalendarSyncEvent, val expectedRemoteEtag: String?,
    val protectedApproved: Boolean = false, val deletionApproved: Boolean = false)

internal enum class TripCalendarInboundKind { LINKED_REVIEW, NEW_EVENT_REVIEW, CANCELLATION_REVIEW,
    INVALID_OR_FOREIGN, NO_CHANGE }
internal data class TripCalendarInboundReview(val kind: TripCalendarInboundKind, val googleEventId: String,
    val stableLocalCandidate: String? = null)

internal object TripCalendarSyncPlan {
    /** Same enum and light palette as VueltyAppearance; linked workbook must validate the same color. */
    fun categoryColor(category: Category): String = when (category) {
        Category.STAY -> "#6154A9"
        Category.TRANSIT -> "#1E63A3"
        Category.SIGHTSEEING -> "#086E66"
        Category.FOOD -> "#984E12"
        Category.SOCIAL -> "#98446E"
        Category.OTHER -> "#4B6669"
    }

    fun labels(tripUid: String): List<TripCalendarLabel> {
        require(syncKey(tripUid))
        return Category.entries.map { category -> TripCalendarLabel(
            UUID.nameUUIDFromBytes(("vuelty-trip-label-v1:" + tripUid + ":" + category.name).toByteArray(Charsets.UTF_8)).toString(),
            category.name, categoryColor(category)) }
    }

    /** Labels are a replacement array in Google's API: preserve unrelated entries and never overwrite
     * a user's changed label or attempt a conditional write with no verified ETag. */
    fun planLabels(access: TripCalendarAccess, observed: TripCalendarLabelRead): TripCalendarPlan {
        if (!access.validFor(access.stored.tripUid) || observed.calendarId != access.stored.calendarId) return review(TripCalendarReviewReason.ACCESS_MISMATCH)
        val expected = labels(access.stored.tripUid)
        if (observed.labels.map { it.id }.distinct().size != observed.labels.size) return review(TripCalendarReviewReason.LABEL_CONFLICT)
        if (expected.any { e -> observed.labels.any { it.id == e.id && !sameLabel(it, e) } }) return review(TripCalendarReviewReason.LABEL_CONFLICT)
        val merged = observed.labels + expected.filter { e -> observed.labels.none { it.id == e.id } }
        if (merged.size > 200) return review(TripCalendarReviewReason.LABEL_LIMIT)
        if (merged.size == observed.labels.size) return TripCalendarPlan.NoOp
        val etag = observed.etag?.takeIf(::validEtag) ?: return review(TripCalendarReviewReason.REMOTE_CHANGED)
        return request(TripCalendarHttpMethod.PATCH, calendarPath(access.stored), mapOf("If-Match" to etag),
            mapOf("labelProperties" to mapOf("eventLabels" to merged.map { it.json() })))
    }

    /** Unresolved clocks or inactive alternatives never become guessed all-day events or implicit deletions. */
    fun planEvent(access: TripCalendarAccess, selectedScenario: String, current: TripCalendarSyncEvent,
        decision: TripCalendarMergeDecision, observed: TripCalendarEventRead, observedLabels: TripCalendarLabelRead): TripCalendarPlan {
        if (!access.validFor(current.tripUid) || observed.calendarId != access.stored.calendarId ||
            observedLabels.calendarId != access.stored.calendarId) return review(TripCalendarReviewReason.ACCESS_MISMATCH)
        if (current != decision.event) return review(TripCalendarReviewReason.STALE_LOCAL)
        if (!validRow(current) || !syncKey(selectedScenario)) return review(TripCalendarReviewReason.INVALID_ROW)
        val id = stableVueltyGoogleEventId(current.tripUid, current.eventUid)
        if (observed.eventId != id) return review(TripCalendarReviewReason.REMOTE_IDENTITY)
        val path = eventsPath(access.stored)
        val present = observed as? TripCalendarEventRead.Present
        if (present != null && (present.marker != id || present.hasAttendees || present.recurring || !present.defaultEvent))
            return review(TripCalendarReviewReason.REMOTE_IDENTITY)
        if (current.deleted) {
            if (!decision.deletionApproved) return review(TripCalendarReviewReason.TOMBSTONE)
            if (current.locked) return review(TripCalendarReviewReason.PROTECTED)
            if (present == null || present.cancelled) return review(TripCalendarReviewReason.REMOTE_MISSING)
            val tag = matchingEtag(decision, present) ?: return review(TripCalendarReviewReason.REMOTE_CHANGED)
            return request(TripCalendarHttpMethod.DELETE, "$path/$id?sendUpdates=none", mapOf("If-Match" to tag))
        }
        if (current.scenario != "ALL" && current.scenario != selectedScenario) return review(TripCalendarReviewReason.UNSELECTED_SCENARIO)
        if (!current.includeDefault && current.status != "CONFIRMED") return review(TripCalendarReviewReason.NOT_SCHEDULED)
        val start = current.start.resolved() ?: return review(TripCalendarReviewReason.UNRESOLVED_TIMING)
        val end = current.end?.resolved() ?: return review(TripCalendarReviewReason.UNRESOLVED_TIMING)
        if (!end.toInstant().isAfter(start.toInstant())) return review(TripCalendarReviewReason.INVALID_ROW)
        val label = labels(current.tripUid).single { it.name == current.category.name }
        if (observedLabels.labels.count { sameLabel(it, label) } != 1 || observedLabels.labels.count { it.id == label.id } != 1)
            return review(TripCalendarReviewReason.LABELS_NOT_VERIFIED)
        val desired = eventFields(current, id, label.id, start, end)
        if (present != null && !present.cancelled && present.projectedFields == desired) return TripCalendarPlan.NoOp
        if (current.locked && !decision.protectedApproved) return review(TripCalendarReviewReason.PROTECTED)
        if (present == null) {
            if (decision.expectedRemoteEtag != null) return review(TripCalendarReviewReason.REMOTE_MISSING)
            return request(TripCalendarHttpMethod.POST, "$path?eventLabelVersion=1&sendUpdates=none", body = desired + ("id" to id))
        }
        if (present.cancelled) return review(TripCalendarReviewReason.REMOTE_CHANGED)
        val tag = matchingEtag(decision, present) ?: return review(TripCalendarReviewReason.REMOTE_CHANGED)
        return request(TripCalendarHttpMethod.PATCH, "$path/$id?eventLabelVersion=1&sendUpdates=none", mapOf("If-Match" to tag), desired)
    }

    /** Only an exact bound ordinary event is eligible for reconciliation; user-created events are
     * review candidates, with repeatable identity, never unconditionally inserted into Room. */
    fun inbound(access: TripCalendarAccess, observed: TripCalendarEventRead.Present,
        knownEventUid: String?, sameAsBase: Boolean): TripCalendarInboundReview {
        fun result(kind: TripCalendarInboundKind, candidate: String? = null) = TripCalendarInboundReview(kind, observed.eventId, candidate)
        if (!access.validFor(access.stored.tripUid) || observed.calendarId != access.stored.calendarId ||
            !validRemoteId(observed.eventId) || observed.hasAttendees || observed.recurring || !observed.defaultEvent)
            return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
        if (knownEventUid != null) {
            if (!syncKey(knownEventUid)) return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
            val expected = stableVueltyGoogleEventId(access.stored.tripUid, knownEventUid)
            if (observed.eventId != expected || observed.marker != expected && !observed.cancelled)
                return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
            return result(if (observed.cancelled) TripCalendarInboundKind.CANCELLATION_REVIEW
                else if (sameAsBase) TripCalendarInboundKind.NO_CHANGE else TripCalendarInboundKind.LINKED_REVIEW, knownEventUid)
        }
        if (observed.marker != null || isVueltyGoogleLinkMarker(observed.eventId) || observed.cancelled)
            return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
        // The real import must persist a reversible Google-id <-> local-id link atomically with the row.
        return result(TripCalendarInboundKind.NEW_EVENT_REVIEW,
            "gcal-" + UUID.nameUUIDFromBytes((access.stored.calendarId + "\u0000" + observed.eventId).toByteArray(Charsets.UTF_8)))
    }

    /** Pure list request; caller must verify all pages and persist the nextSyncToken atomically.
     * On 410 clear only provider cache, relist, and reconcile; missing entries are not deletions. */
    fun listChanges(access: TripCalendarAccess, syncToken: String?, pageToken: String?): TripCalendarPlan {
        if (!access.validFor(access.stored.tripUid)) return review(TripCalendarReviewReason.ACCESS_MISMATCH)
        if (listOfNotNull(syncToken, pageToken).any { it.isBlank() || it.length > 4096 || it.any(Char::isISOControl) })
            return review(TripCalendarReviewReason.INVALID_ROW)
        val query = "?showDeleted=true&singleEvents=false&maxResults=100&fields=" + segment(
            "items(id,etag,status,summary,start,end,location,description,eventLabelId,eventType,attendees,recurrence,recurringEventId,extendedProperties(private)),nextPageToken,nextSyncToken") +
            (syncToken?.let { "&syncToken=" + segment(it) } ?: "") + (pageToken?.let { "&pageToken=" + segment(it) } ?: "")
        return request(TripCalendarHttpMethod.GET, eventsPath(access.stored) + query)
    }

    private fun eventFields(e: TripCalendarSyncEvent, id: String, label: String, start: OffsetDateTime, end: OffsetDateTime): Map<String, Any> {
        fun endpoint(t: OffsetDateTime, zone: ZoneId?) = mapOf("dateTime" to DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(t), "timeZone" to checkNotNull(zone).id)
        return mapOf("summary" to e.title, "start" to endpoint(start, e.start.zone), "end" to endpoint(end, e.end?.zone),
            "location" to e.location, "description" to e.notes, "eventLabelId" to label,
            "status" to if (e.status == "CONFIRMED") "confirmed" else "tentative",
            "extendedProperties" to mapOf("private" to mapOf("vueltyEvent" to id, "vueltyCategory" to e.category.name,
                "vueltyColor" to e.colorHex, "vueltyCity" to e.city, "vueltyState" to e.status, "vueltyPrecision" to e.timePrecision,
                "vueltyScenario" to e.scenario, "vueltyIncludeDefault" to e.includeDefault.toString(), "vueltyRevision" to e.revision.toString(),
                "vueltyActivity" to e.activityType, "vueltyLocked" to e.locked.toString())))
    }

    private fun validRow(e: TripCalendarSyncEvent) = syncKey(e.tripUid) && syncKey(e.eventUid) && syncKey(e.scenario) &&
        e.title.isNotBlank() && bounded(e.title, 512) && bounded(e.city, 256) && bounded(e.location, 1024) && bounded(e.notes, 4096) &&
        bounded(e.activityType, 128) && e.status in setOf("CONFIRMED", "PLAN", "CANDIDATE", "CONDITIONAL") &&
        e.timePrecision in setOf("CONFIRMED", "PROPOSED", "CANDIDATE") && e.revision >= 0 && e.colorHex == categoryColor(e.category) &&
        (!e.locked || e.status == "CONFIRMED" && e.timePrecision == "CONFIRMED")
    private fun matchingEtag(decision: TripCalendarMergeDecision, read: TripCalendarEventRead.Present): String? =
        read.etag?.takeIf { validEtag(it) && it == decision.expectedRemoteEtag }
    private fun sameLabel(a: TripCalendarLabel, b: TripCalendarLabel) = a.id == b.id && a.name == b.name && a.backgroundColor.equals(b.backgroundColor, ignoreCase = true)
    private fun calendarPath(binding: TripCalendarSyncBinding) = "/calendar/v3/calendars/" + segment(binding.calendarId)
    private fun eventsPath(binding: TripCalendarSyncBinding) = calendarPath(binding) + "/events"
    private fun request(method: TripCalendarHttpMethod, path: String, headers: Map<String, String> = emptyMap(),
        body: Map<String, Any> = emptyMap()) = TripCalendarPlan.Request(TripCalendarRequestPlan(method, path, headers, body))
    private fun review(reason: TripCalendarReviewReason) = TripCalendarPlan.Review(reason)
}

private fun syncKey(value: String) = Regex("[A-Za-z0-9][A-Za-z0-9_.:@-]{0,127}").matches(value)
private fun validEtag(value: String) = value.length in 3..256 && value.first() == '"' && value.last() == '"' && value.none(Char::isISOControl)
private fun validRemoteId(value: String) = value.isNotBlank() && value.length <= 1024 && value.none { it.isISOControl() || it.isWhitespace() }
private fun bounded(value: String, size: Int) = value.length <= size && value.none { it.isISOControl() && it != '\n' && it != '\t' }
private fun segment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
