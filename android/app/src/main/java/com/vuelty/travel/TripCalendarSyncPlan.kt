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
    NOT_SCHEDULED, STATUS_TRANSITION, UNRESOLVED_TIMING, PROTECTED, TOMBSTONE, BASE_REQUIRED, REMOTE_MISSING, REMOTE_CHANGED,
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

/** Identity of a native Google event, proposed on first import and persisted only together with an
 * explicitly reviewed local row. Never infer a link from a title or reuse one across trip/accounts. */
internal data class TripCalendarImportedLink(val binding: TripCalendarSyncBinding, val localEventUid: String,
    val remoteEventId: String) {
    init {
        require(validRemoteId(remoteEventId) && !isVueltyGoogleLinkMarker(remoteEventId))
        require(localEventUid == importedLocalUid(binding, remoteEventId))
    }
    fun matches(active: TripCalendarSyncBinding, localUid: String) = binding == active && localEventUid == localUid
}

/** Merge decision bound to exact event, persisted base and remote read. Protected/destructive actions
 * and candidate-to-scheduled transitions additionally need separate explicit review; ordinary
 * automatic reconciliation never grants them. A persisted imported link is mandatory for Google-origin
 * rows and must be loaded atomically from canonical state, not manufactured from an inbound guess. */
internal data class TripCalendarMergeDecision(val event: TripCalendarSyncEvent, val expectedRemoteEtag: String?,
    val protectedApproved: Boolean = false, val deletionApproved: Boolean = false,
    val baseEvent: TripCalendarSyncEvent? = null, val statusTransitionApproved: Boolean = false,
    val importedLink: TripCalendarImportedLink? = null)

internal enum class TripCalendarInboundKind { LINKED_REVIEW, NEW_EVENT_REVIEW, CANCELLATION_REVIEW,
    INVALID_OR_FOREIGN, NO_CHANGE }
internal data class TripCalendarInboundReview(val kind: TripCalendarInboundKind, val googleEventId: String,
    val stableLocalCandidate: String? = null, val proposedImportedLink: TripCalendarImportedLink? = null)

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
        return calendarCategoryLabels()
    }

    /** One dedicated Vuelty travel calendar shares its six category labels across all trips. */
    internal fun calendarCategoryLabels(): List<TripCalendarLabel> {
        return Category.entries.map { category -> TripCalendarLabel(
            UUID.nameUUIDFromBytes(("vuelty-calendar-category-label-v1:" + category.name).toByteArray(Charsets.UTF_8)).toString(),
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

    /** Unresolved clocks, unscheduled candidates and inactive alternatives never become guessed events or implicit deletions. */
    fun planEvent(access: TripCalendarAccess, selectedScenario: String, current: TripCalendarSyncEvent,
        decision: TripCalendarMergeDecision, observed: TripCalendarEventRead, observedLabels: TripCalendarLabelRead): TripCalendarPlan {
        if (!access.validFor(current.tripUid) || observed.calendarId != access.stored.calendarId ||
            observedLabels.calendarId != access.stored.calendarId) return review(TripCalendarReviewReason.ACCESS_MISMATCH)
        if (current != decision.event) return review(TripCalendarReviewReason.STALE_LOCAL)
        if (!validRow(current) || !syncKey(selectedScenario)) return review(TripCalendarReviewReason.INVALID_ROW)
        val prior = decision.baseEvent
        if (prior != null && (!validRow(prior) || prior.tripUid != current.tripUid || prior.eventUid != current.eventUid ||
                prior.revision > current.revision)) return review(TripCalendarReviewReason.STALE_LOCAL)
        if (prior?.deleted == true && !current.deleted) return review(TripCalendarReviewReason.TOMBSTONE)
        val marker = stableVueltyGoogleEventId(current.tripUid, current.eventUid)
        val imported = decision.importedLink
        if (imported != null && !imported.matches(access.stored, current.eventUid) ||
            imported == null && current.eventUid.startsWith("gcal-")) return review(TripCalendarReviewReason.REMOTE_IDENTITY)
        val remoteId = imported?.remoteEventId ?: marker
        if (observed.eventId != remoteId) return review(TripCalendarReviewReason.REMOTE_IDENTITY)
        val path = eventsPath(access.stored)
        val eventPath = path + "/" + segment(remoteId)
        val present = observed as? TripCalendarEventRead.Present
        if (present != null && ((present.marker != marker && !(imported != null && present.marker == null)) ||
                present.hasAttendees || present.recurring || !present.defaultEvent)) return review(TripCalendarReviewReason.REMOTE_IDENTITY)
        // The projection may be older than local state. Protect both versions and any recognized
        // provider-side Vuelty protection metadata; a status downgrade cannot remove this guard.
        val remotePrivate = ((present?.projectedFields?.get("extendedProperties") as? Map<*, *>)?.get("private") as? Map<*, *>)
        val locked = current.locked || prior?.locked == true || remotePrivate?.get("vueltyLocked") == "true"
        val needsProtection = locked || current.status == "CONFIRMED" || prior?.status == "CONFIRMED" || remotePrivate?.get("vueltyState") == "CONFIRMED"
        if (current.deleted) {
            if (!decision.deletionApproved) return review(TripCalendarReviewReason.TOMBSTONE)
            if (locked || needsProtection && !decision.protectedApproved) return review(TripCalendarReviewReason.PROTECTED)
            if (present == null || present.cancelled) return review(TripCalendarReviewReason.REMOTE_MISSING)
            if (prior == null) return review(TripCalendarReviewReason.BASE_REQUIRED)
            val tag = matchingEtag(decision, present) ?: return review(TripCalendarReviewReason.REMOTE_CHANGED)
            return request(TripCalendarHttpMethod.DELETE, eventPath + "?sendUpdates=none", mapOf("If-Match" to tag))
        }
        if (current.scenario != "ALL" && current.scenario != selectedScenario) return review(TripCalendarReviewReason.UNSELECTED_SCENARIO)
        // includeDefault describes a candidate preference, not a scheduled event or user approval.
        if (current.status !in setOf("PLAN", "CONFIRMED") || !current.includeDefault && current.status != "CONFIRMED")
            return review(TripCalendarReviewReason.NOT_SCHEDULED)
        if ((prior?.status == "CANDIDATE" || prior?.status == "CONDITIONAL" || remotePrivate?.get("vueltyState") == "CANDIDATE" || remotePrivate?.get("vueltyState") == "CONDITIONAL") &&
            !decision.statusTransitionApproved) return review(TripCalendarReviewReason.STATUS_TRANSITION)
        val start = current.start.resolved() ?: return review(TripCalendarReviewReason.UNRESOLVED_TIMING)
        val end = current.end?.resolved() ?: return review(TripCalendarReviewReason.UNRESOLVED_TIMING)
        if (!end.toInstant().isAfter(start.toInstant())) return review(TripCalendarReviewReason.INVALID_ROW)
        val label = labels(current.tripUid).single { it.name == current.category.name }
        if (observedLabels.labels.count { sameLabel(it, label) } != 1 || observedLabels.labels.count { it.id == label.id } != 1)
            return review(TripCalendarReviewReason.LABELS_NOT_VERIFIED)
        val desired = eventFields(current, marker, label.id, start, end)
        if (present != null && !present.cancelled && present.projectedFields == desired) return TripCalendarPlan.NoOp
        if (needsProtection && !decision.protectedApproved) return review(TripCalendarReviewReason.PROTECTED)
        if (present == null) {
            // A native Google row already exists by definition of its accepted link. A missing GET
            // result is a reconciliation conflict, never create another event under a derived id.
            if (imported != null || decision.expectedRemoteEtag != null) return review(TripCalendarReviewReason.REMOTE_MISSING)
            return request(TripCalendarHttpMethod.POST, path + "?eventLabelVersion=1&sendUpdates=none", body = desired + ("id" to marker))
        }
        if (present.cancelled) return review(TripCalendarReviewReason.REMOTE_CHANGED)
        if (prior == null) return review(TripCalendarReviewReason.BASE_REQUIRED)
        val tag = matchingEtag(decision, present) ?: return review(TripCalendarReviewReason.REMOTE_CHANGED)
        return request(TripCalendarHttpMethod.PATCH, eventPath + "?eventLabelVersion=1&sendUpdates=none", mapOf("If-Match" to tag), desired)
    }

    /** Native Google-created rows are proposed once by stable identity. When their explicitly
     * accepted link is present, repeated reads resolve to the SAME local event, even before marker
     * stamping. The merge layer still reviews cancellation/protected changes; nothing writes here. */
    fun inbound(access: TripCalendarAccess, observed: TripCalendarEventRead.Present,
        knownEventUid: String?, sameAsBase: Boolean, importedLink: TripCalendarImportedLink? = null): TripCalendarInboundReview {
        fun result(kind: TripCalendarInboundKind, candidate: String? = null, proposedLink: TripCalendarImportedLink? = null) =
            TripCalendarInboundReview(kind, observed.eventId, candidate, proposedLink)
        if (!access.validFor(access.stored.tripUid) || observed.calendarId != access.stored.calendarId ||
            !validRemoteId(observed.eventId) || observed.hasAttendees || observed.recurring || !observed.defaultEvent)
            return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
        val localUid = knownEventUid ?: importedLink?.localEventUid
        if (localUid != null) {
            if (!syncKey(localUid) || importedLink != null && !importedLink.matches(access.stored, localUid) ||
                importedLink == null && localUid.startsWith("gcal-")) return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
            val marker = stableVueltyGoogleEventId(access.stored.tripUid, localUid)
            val expectedRemoteId = importedLink?.remoteEventId ?: marker
            if (observed.eventId != expectedRemoteId ||
                observed.marker != marker && !(observed.marker == null && (observed.cancelled || importedLink != null)))
                return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
            return result(if (observed.cancelled) TripCalendarInboundKind.CANCELLATION_REVIEW
                else if (sameAsBase) TripCalendarInboundKind.NO_CHANGE else TripCalendarInboundKind.LINKED_REVIEW, localUid)
        }
        if (observed.marker != null || isVueltyGoogleLinkMarker(observed.eventId) || observed.cancelled)
            return result(TripCalendarInboundKind.INVALID_OR_FOREIGN)
        val link = TripCalendarImportedLink(access.stored, importedLocalUid(access.stored, observed.eventId), observed.eventId)
        return result(TripCalendarInboundKind.NEW_EVENT_REVIEW, link.localEventUid, link)
    }

    /** Pure list request; caller must verify all pages and persist the nextSyncToken atomically.
     * On 410 clear only provider cache, relist, and reconcile; missing entries are not deletions. */
    fun listChanges(access: TripCalendarAccess, syncToken: String?, pageToken: String?): TripCalendarPlan {
        if (!access.validFor(access.stored.tripUid)) return review(TripCalendarReviewReason.ACCESS_MISMATCH)
        if (listOfNotNull(syncToken, pageToken).any { it.isBlank() || it.length > 4096 || it.any(Char::isISOControl) })
            return review(TripCalendarReviewReason.INVALID_ROW)
        val query = "?showDeleted=true&singleEvents=false&maxResults=100&fields=" + segment(
            "items(id,etag,status),nextPageToken,nextSyncToken") +
            (syncToken?.let { "&syncToken=" + segment(it) } ?: "") + (pageToken?.let { "&pageToken=" + segment(it) } ?: "")
        return request(TripCalendarHttpMethod.GET, eventsPath(access.stored) + query)
    }

    /** Local request-shape guard for the durable create-only adapter. This proves no remote label/readback. */
    internal fun isExactConfirmedMirrorCreate(binding:TripCalendarSyncBinding,event:TripCalendarSyncEvent,request:TripCalendarRequestPlan):Boolean =
        confirmedMirrorCreateRequest(binding,event)==request

    internal fun confirmedMirrorCreateRequest(binding:TripCalendarSyncBinding,event:TripCalendarSyncEvent):TripCalendarRequestPlan? {
        if(binding.tripUid!=event.tripUid || !validRow(event) || event.deleted || event.status!="CONFIRMED" || event.timePrecision!="CONFIRMED" || event.eventUid.startsWith("gcal-"))return null
        val start=event.start.resolved()?:return null;val end=event.end?.resolved()?:return null
        if(!end.toInstant().isAfter(start.toInstant()))return null
        val marker=stableVueltyGoogleEventId(event.tripUid,event.eventUid)
        val label=labels(event.tripUid).single { it.name==event.category.name }
        return TripCalendarRequestPlan(TripCalendarHttpMethod.POST,eventsPath(binding)+"?eventLabelVersion=1&sendUpdates=none",
            body=eventFields(event,marker,label.id,start,end)+("id" to marker))
    }


    /** Only explicit ordinary planned rows may establish an editable mirror. */
    internal fun ordinaryPlanCreateRequest(binding:TripCalendarSyncBinding,event:TripCalendarSyncEvent,
        selectedScenario:String):TripCalendarRequestPlan? {
        if(binding.tripUid!=event.tripUid||!validRow(event)||!syncKey(selectedScenario)||
            event.status!="PLAN"||event.timePrecision !in setOf("CONFIRMED","PROPOSED")||event.locked||
            event.deleted||!event.includeDefault||event.eventUid.startsWith("gcal-")||
            (event.scenario!="ALL"&&event.scenario!=selectedScenario))return null
        val start=event.start.resolved()?:return null;val end=event.end?.resolved()?:return null
        if(!end.toInstant().isAfter(start.toInstant()))return null
        val marker=stableVueltyGoogleEventId(event.tripUid,event.eventUid)
        val label=labels(event.tripUid).single{it.name==event.category.name}
        return TripCalendarRequestPlan(TripCalendarHttpMethod.POST,eventsPath(binding)+"?eventLabelVersion=1&sendUpdates=none",
            body=eventFields(event,marker,label.id,start,end)+("id" to marker))
    }
    /** Durable receipt validation is about the recorded row, not a future scenario selection. */
    internal fun receiptMirrorCreateRequest(binding:TripCalendarSyncBinding,event:TripCalendarSyncEvent):TripCalendarRequestPlan? =
        confirmedMirrorCreateRequest(binding,event)?:ordinaryPlanCreateRequest(binding,event,event.scenario)

    /** No downgrade, adoption, unselected scenario or protected PATCH. Exact prior strong tag. */
    internal fun ordinaryPlanRequest(binding:TripCalendarSyncBinding,event:TripCalendarSyncEvent,
        previous:TripCalendarEventReceipt?,selectedScenario:String):TripCalendarRequestPlan? {
        val desired=ordinaryPlanCreateRequest(binding,event,selectedScenario)?:return null
        if(previous==null)return desired
        if(previous.binding!=binding||previous.remoteId!=stableVueltyGoogleEventId(binding.tripUid,event.eventUid)||
            previous.base.eventUid!=event.eventUid||previous.base.revision>=event.revision||
            !validVueltyCalendarEtag(previous.etag)||
            ordinaryPlanCreateRequest(binding,previous.base,selectedScenario)==null)return null
        return TripCalendarRequestPlan(TripCalendarHttpMethod.PATCH,eventsPath(binding)+"/"+segment(previous.remoteId)+
            "?eventLabelVersion=1&sendUpdates=none",mapOf("If-Match" to previous.etag),desired.body-"id")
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
private fun validEtag(value: String) = validVueltyCalendarEtag(value)
private fun validRemoteId(value: String) = Regex("[A-Za-z0-9_-]{1,1024}").matches(value)
private fun importedLocalUid(binding: TripCalendarSyncBinding, remoteId: String) = "gcal-" + UUID.nameUUIDFromBytes(
    listOf(binding.tripUid, binding.accountKey, binding.calendarId, remoteId).joinToString("\u0000").toByteArray(Charsets.UTF_8))
private fun bounded(value: String, size: Int) = value.length <= size && value.none { it.isISOControl() && it != '\n' && it != '\t' }
private fun segment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
/** Receipt-bound event mutations: intentionally not wired into UI, scheduler or provider transport.
 * Only an account/calendar ownership readback and exact user-approved confirmed native Vuelty row can
 * reach the port. The future durable store must atomically compare/reserve and commit each event. */
internal data class TripCalendarEventReceipt(val binding: TripCalendarSyncBinding,
    val base: TripCalendarSyncEvent, val remoteId: String, val etag: String) {
    init {
        require(base.tripUid == binding.tripUid && remoteId == stableVueltyGoogleEventId(base.tripUid, base.eventUid))
        require(validVueltyCalendarEtag(etag))
    }
}
internal data class TripCalendarMutationIntent(val binding: TripCalendarSyncBinding,
    val event: TripCalendarSyncEvent, val remoteId: String, val previous: TripCalendarEventReceipt?,
    val request: TripCalendarRequestPlan, val ownership: GoogleCalendarBinding,
    val access: TripCalendarAccess, val selectedScenario: String)
/** One atomic durable lookup; not an Android storage implementation. */
internal data class TripCalendarMutationSnapshot(val pending: Boolean, val receipt: TripCalendarEventReceipt?,
    val current: TripCalendarSyncEvent?, val ownership: GoogleCalendarBinding?, val access: TripCalendarAccess?,
    val selectedScenario: String?, val localRevisionKey: String? = null,val sourceMode:String?=null)
internal interface TripCalendarMutationStore {
    fun snapshot(binding: TripCalendarSyncBinding, remoteId: String): TripCalendarMutationSnapshot
    /** Recheck atomically before reporting no change; any pending or changed local/authority state fails. */
    fun confirmUnchanged(binding: TripCalendarSyncBinding, remoteId: String, expected: TripCalendarMutationSnapshot): Boolean
    /** Atomic CAS of full expected snapshot including local row/revision, ownership, access, scenario,
     * receipt and absence of pending; exclusively reserve immediately before wire. */
    fun reserve(intent: TripCalendarMutationIntent, expected: TripCalendarMutationSnapshot): Boolean
    /** CAS exact reservation and same durable local row/revision/ownership/access/scenario and receipt.
     * Any change leaves pending unresolved and must not replace the previous receipt. */
    fun commit(intent: TripCalendarMutationIntent, expected: TripCalendarMutationSnapshot, receipt: TripCalendarEventReceipt): Boolean
}
internal data class TripCalendarMutationReply(val status: Int, val eventId: String?, val etag: String?, val marker: String?)
internal interface TripCalendarMutationPort {
    /** Only the exact reservation and verified consent; no fallback or retry. */
    fun exchange(intent: TripCalendarMutationIntent): TripCalendarMutationReply
    /** One fresh authenticated exact event GET using the same reservation/session. Enforce byte/time
     * bounds, exact path, no redirects/cache/listing, normalize only expected fields and fail closed. */
    fun readExact(intent: TripCalendarMutationIntent, get: TripCalendarRequestPlan,
        maxResponseBytes: Int): TripCalendarEventRead?
}
internal enum class TripCalendarMutationResult { NO_CHANGE, REVIEW, PENDING, CONFLICT, SAVED }
internal object TripCalendarReceiptMutation {
    /** No deletion, label mutation, or imported-event write permitted in this first stage. */
    fun apply(storedOwnership: GoogleCalendarBinding, verifiedOwnership: GoogleCalendarBinding,
        access: TripCalendarAccess, selectedScenario: String, current: TripCalendarSyncEvent,
        explicitlyApproved: TripCalendarSyncEvent?, decision: TripCalendarMergeDecision,
        observed: TripCalendarEventRead, labels: TripCalendarLabelRead,
        store: TripCalendarMutationStore, port: TripCalendarMutationPort,
        requiredSnapshot: TripCalendarMutationSnapshot? = null): TripCalendarMutationResult {
        val binding = access.stored
        if (storedOwnership != verifiedOwnership || storedOwnership.accountKey != binding.accountKey ||
            storedOwnership.calendarId != binding.calendarId || storedOwnership.verifiedAtEpochMillis == null ||
            storedOwnership.etag?.let(::validVueltyCalendarEtag) != true || !access.validFor(current.tripUid) ||
            explicitlyApproved != current || decision.event != current || !decision.protectedApproved ||
            current.status != "CONFIRMED" || current.timePrecision != "CONFIRMED" || current.deleted ||
            current.eventUid.startsWith("gcal-") || decision.importedLink != null)
            return TripCalendarMutationResult.REVIEW
        val remoteId = stableVueltyGoogleEventId(current.tripUid, current.eventUid)
        val snapshot = store.snapshot(binding, remoteId)
        if (snapshot.pending) return TripCalendarMutationResult.PENDING
        if (requiredSnapshot != null && snapshot != requiredSnapshot) return TripCalendarMutationResult.REVIEW
        if (snapshot.current != current || snapshot.ownership != storedOwnership || snapshot.access != access ||
            snapshot.selectedScenario != selectedScenario) return TripCalendarMutationResult.REVIEW
        val prior = snapshot.receipt
        if (prior != null && (prior.binding != binding || prior.remoteId != remoteId ||
                prior.base != decision.baseEvent || prior.etag != decision.expectedRemoteEtag))
            return TripCalendarMutationResult.REVIEW
        if (prior == null && (observed !is TripCalendarEventRead.Absent || decision.baseEvent != null ||
                decision.expectedRemoteEtag != null)) return TripCalendarMutationResult.REVIEW
        if (prior != null && (observed !is TripCalendarEventRead.Present || observed.etag != prior.etag ||
                !validVueltyCalendarEtag(prior.etag))) return TripCalendarMutationResult.CONFLICT
        val plan = TripCalendarSyncPlan.planEvent(access, selectedScenario, current, decision, observed, labels)
        if (plan == TripCalendarPlan.NoOp) {
            if (prior?.base != current) return TripCalendarMutationResult.REVIEW
            return if (store.confirmUnchanged(binding, remoteId, snapshot)) TripCalendarMutationResult.NO_CHANGE
                else TripCalendarMutationResult.PENDING
        }
        val request = (plan as? TripCalendarPlan.Request)?.request ?: return TripCalendarMutationResult.REVIEW
        // The confirmed locked source may be mirrored once, but not changed or deleted.
        if (current.locked && request.method != TripCalendarHttpMethod.POST) return TripCalendarMutationResult.REVIEW
        if (request.method == TripCalendarHttpMethod.POST) {
            if (prior != null || request.headers.isNotEmpty() || request.body["id"] != remoteId)
                return TripCalendarMutationResult.REVIEW
        } else if (request.method == TripCalendarHttpMethod.PATCH) {
            if (prior == null || request.headers != mapOf("If-Match" to prior.etag))
                return TripCalendarMutationResult.REVIEW
        } else return TripCalendarMutationResult.REVIEW
        val intent = TripCalendarMutationIntent(binding, current, remoteId, prior, request, storedOwnership, access, selectedScenario)
        if (!store.reserve(intent, snapshot)) return TripCalendarMutationResult.PENDING
        // Lost acknowledgement permits one exact GET, never a second mutation.
        val reply = try { port.exchange(intent) } catch (_: java.io.IOException) { null }
        if (reply?.status == 409 || reply?.status == 412) return TripCalendarMutationResult.CONFLICT
        if (reply != null && (reply.status !in 200..299 || reply.eventId != remoteId || reply.marker != remoteId ||
                reply.etag?.let(::validVueltyCalendarEtag) != true)) return TripCalendarMutationResult.PENDING
        val get = TripCalendarRequestPlan(TripCalendarHttpMethod.GET,
            "/calendar/v3/calendars/" + segment(binding.calendarId) + "/events/" + segment(remoteId) +
                "?fields=" + segment("id,etag,status,summary,start,end,location,description,eventLabelId,eventType,attendees,recurrence,recurringEventId,extendedProperties(private)"))
        val read = try { port.readExact(intent, get, 1_048_576) as? TripCalendarEventRead.Present }
            catch (_: java.io.IOException) { null } ?: return TripCalendarMutationResult.PENDING
        val etag = read.etag?.takeIf(::validVueltyCalendarEtag) ?: return TripCalendarMutationResult.PENDING
        if (read.calendarId != binding.calendarId || read.eventId != remoteId || read.marker != remoteId ||
            read.cancelled || read.hasAttendees || read.recurring || !read.defaultEvent ||
            read.projectedFields["status"] != "confirmed" || read.projectedFields != request.body - "id" ||
            reply != null && reply.etag != etag) return TripCalendarMutationResult.PENDING
        val saved = TripCalendarEventReceipt(binding, current, remoteId, etag)
        return if (store.commit(intent, snapshot, saved)) TripCalendarMutationResult.SAVED else TripCalendarMutationResult.PENDING
    }
}
