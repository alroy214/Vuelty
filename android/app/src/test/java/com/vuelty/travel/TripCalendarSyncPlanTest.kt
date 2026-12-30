package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class TripCalendarSyncPlanTest {
    private val binding = TripCalendarSyncBinding("fixture-trip", "a".repeat(64), "fixture@group.calendar.google.com")
    private val access = TripCalendarAccess(binding, binding, setOf(VUELTY_GOOGLE_CALENDAR_SCOPE))
    private val labels = TripCalendarLabelRead(binding.calendarId, "\"labels1\"", TripCalendarSyncPlan.labels(binding.tripUid))
    private fun endpoint(day: String, time: String, zone: String, offset: String) = TripCalendarSyncEndpoint(
        LocalDate.parse(day), LocalTime.parse(time), ZoneId.of(zone), ZoneOffset.of(offset))
    private fun event(category: Category = Category.TRANSIT) = TripCalendarSyncEvent(binding.tripUid, "fixture-e1", "Synthetic journey",
        endpoint("2030-01-02", "23:30", "Europe/Paris", "+01:00"),
        endpoint("2030-01-03", "01:15", "Europe/London", "+00:00"), category,
        TripCalendarSyncPlan.categoryColor(category), "Synthetic city", "Synthetic location", "Synthetic notes",
        "PLAN", "PROPOSED", "ALL", true, 1L, "synthetic", locked = false, deleted = false)
    private fun eventId(event: TripCalendarSyncEvent) = stableVueltyGoogleEventId(event.tripUid, event.eventUid)
    private fun absent(event: TripCalendarSyncEvent) = TripCalendarEventRead.Absent(binding.calendarId, eventId(event))
    private fun request(plan: TripCalendarPlan) = (plan as TripCalendarPlan.Request).request
    private fun plan(e: TripCalendarSyncEvent, remote: TripCalendarEventRead = absent(e),
        decision: TripCalendarMergeDecision = TripCalendarMergeDecision(e, null),
        labelRead: TripCalendarLabelRead = labels, active: TripCalendarAccess = access, scenario: String = "route-a") =
        TripCalendarSyncPlan.planEvent(active, scenario, e, decision, remote, labelRead)
    private fun present(e: TripCalendarSyncEvent): TripCalendarEventRead.Present = TripCalendarEventRead.Present(
        binding.calendarId, eventId(e), "\"v1\"", eventId(e), cancelled = false, hasAttendees = false, recurring = false,
        defaultEvent = true, projectedFields = request(plan(e)).body - "id")

    @Test fun categoryLabelsExactPaletteStableAndDistinct() {
        assertEquals(listOf("#6154A9", "#1E63A3", "#086E66", "#984E12", "#98446E", "#4B6669"),
            listOf(Category.STAY, Category.TRANSIT, Category.SIGHTSEEING, Category.FOOD, Category.SOCIAL, Category.OTHER)
                .map(TripCalendarSyncPlan::categoryColor))
        assertEquals(6, labels.labels.size)
        assertEquals(6, labels.labels.map { UUID.fromString(it.id) }.distinct().size)
        assertEquals(labels.labels, TripCalendarSyncPlan.labels(binding.tripUid))
        assertEquals(labels.labels, TripCalendarSyncPlan.labels("another-trip"))
        Category.entries.forEach { category ->
            val body = request(plan(event(category))).body
            assertEquals(labels.labels.single { it.name == category.name }.id, body["eventLabelId"])
            assertFalse(body.containsKey("colorId"))
        }
    }

    @Test fun labelsPreserveExistingArrayAndRequireExactEtag() {
        val unrelated = TripCalendarLabel("22222222-3333-4444-5555-666666666666", "Other label", "#123456")
        val observed = labels.copy(labels = listOf(unrelated))
        val patch = request(TripCalendarSyncPlan.planLabels(access, observed))
        assertEquals(TripCalendarHttpMethod.PATCH, patch.method)
        assertEquals(observed.etag, patch.headers["If-Match"])
        val props = patch.body["labelProperties"] as Map<*, *>
        val values = props["eventLabels"] as List<*>
        assertEquals(7, values.size)
        assertTrue(values.contains(unrelated.json()))
        assertEquals(TripCalendarPlan.NoOp, TripCalendarSyncPlan.planLabels(access, labels))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_CHANGED),
            TripCalendarSyncPlan.planLabels(access, observed.copy(etag = null)))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.LABEL_CONFLICT),
            TripCalendarSyncPlan.planLabels(access, labels.copy(labels = listOf(labels.labels.first().copy(backgroundColor = "#000001")))))
    }

    @Test fun crossZoneAndMidnightPreserveCivilEndpointsAndMetadata() {
        val e = event()
        val r = request(plan(e))
        assertEquals(TripCalendarHttpMethod.POST, r.method)
        assertTrue(r.path.endsWith("?eventLabelVersion=1&sendUpdates=none"))
        assertEquals(eventId(e), r.body["id"])
        assertEquals(mapOf("dateTime" to "2030-01-02T23:30:00+01:00", "timeZone" to "Europe/Paris"), r.body["start"])
        assertEquals(mapOf("dateTime" to "2030-01-03T01:15:00Z", "timeZone" to "Europe/London"), r.body["end"])
        assertEquals(e.notes, r.body["description"])
        assertEquals(e.location, r.body["location"])
        val props = (r.body["extendedProperties"] as Map<*, *>)["private"] as Map<*, *>
        assertEquals(e.category.name, props["vueltyCategory"])
        assertEquals(e.revision.toString(), props["vueltyRevision"])
        assertEquals(e.status, props["vueltyState"])
        assertEquals(e.timePrecision, props["vueltyPrecision"])
        assertNull(r.body["attendees"])
        assertNull(r.body["conferenceData"])
    }

    @Test fun noGuessingUnresolvedOrInvalidClockAndNoUnselectedDeletion() {
        val e = event()
        val unresolved = e.copy(start = e.start.copy(offset = null))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.UNRESOLVED_TIMING), plan(unresolved))
        val gap = endpoint("2027-03-28", "02:30", "Europe/Paris", "+01:00")
        assertNull(gap.resolved())
        val overlap = endpoint("2027-10-31", "02:30", "Europe/Paris", "+01:00")
        assertNotNull(overlap.resolved())
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.UNSELECTED_SCENARIO), plan(e.copy(scenario = "route-b")))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.NOT_SCHEDULED), plan(e.copy(includeDefault = false)))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.LABELS_NOT_VERIFIED), plan(e, labelRead = labels.copy(labels = emptyList())))
    }

    @Test fun exactReplayNoOpAndChangedEventUsesConditionalPatch() {
        val base = event()
        val remote = present(base)
        assertEquals(TripCalendarPlan.NoOp, plan(base, remote))
        val edited = base.copy(title = "Synthetic edit", revision = 2L)
        assertEquals(eventId(base), eventId(edited))
        val patch = request(plan(edited, remote, TripCalendarMergeDecision(edited, remote.etag, baseEvent = base)))
        assertEquals(TripCalendarHttpMethod.PATCH, patch.method)
        assertEquals(remote.etag, patch.headers["If-Match"])
        assertEquals(edited.title, patch.body["summary"])
        assertFalse(patch.body.containsKey("id"))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_CHANGED),
            plan(edited, remote.copy(etag = "\"v2\""), TripCalendarMergeDecision(edited, remote.etag, baseEvent = base)))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_MISSING),
            plan(edited, absent(edited), TripCalendarMergeDecision(edited, remote.etag, baseEvent = base)))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.STALE_LOCAL), plan(edited, remote, TripCalendarMergeDecision(base, remote.etag)))
    }

    @Test fun protectedAndTombstonesNeverSilentlyChange() {
        val e = event().copy(locked = true, status = "CONFIRMED", timePrecision = "CONFIRMED")
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED), plan(e))
        assertEquals(TripCalendarHttpMethod.POST, request(plan(e, decision = TripCalendarMergeDecision(e, null, protectedApproved = true))).method)
        val base = event()
        val tombstone = base.copy(deleted = true)
        val remote = present(base)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.TOMBSTONE), plan(tombstone, remote))
        val d = request(plan(tombstone, remote, TripCalendarMergeDecision(tombstone, remote.etag, deletionApproved = true, baseEvent = base)))
        assertEquals(TripCalendarHttpMethod.DELETE, d.method)
        assertEquals(remote.etag, d.headers["If-Match"])
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED),
            plan(e.copy(deleted = true), present(base), TripCalendarMergeDecision(e.copy(deleted = true), remote.etag, true, true, baseEvent = e)))
    }

    @Test fun refuseWrongScopeWrongCalendarAndForeignEvent() {
        val e = event()
        val remote = present(e)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.ACCESS_MISMATCH), plan(e,
            active = access.copy(grantedScopes = access.grantedScopes + "other-scope")))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.ACCESS_MISMATCH), plan(e,
            active = access.copy(verified = binding.copy(accountKey = "b".repeat(64)))))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.ACCESS_MISMATCH), plan(e, remote.copy(calendarId = "other@group.calendar.google.com")))
        listOf(remote.copy(marker = null), remote.copy(hasAttendees = true), remote.copy(recurring = true), remote.copy(defaultEvent = false))
            .forEach { assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_IDENTITY), plan(e, it)) }
    }

    @Test fun incrementalTokensOpaqueEncodedAndIncomingRequiresReview() {
        val list = request(TripCalendarSyncPlan.listChanges(access, "cursor+/?", "page ?"))
        assertEquals(TripCalendarHttpMethod.GET, list.method)
        assertTrue(list.path.contains("showDeleted=true"))
        assertTrue(list.path.contains("syncToken=cursor%2B%2F%3F"))
        assertTrue(list.path.contains("pageToken=page%20%3F"))
        assertFalse(list.path.contains("timeMin="))
        val e = event(); val remote = present(e)
        assertEquals(TripCalendarInboundKind.LINKED_REVIEW, TripCalendarSyncPlan.inbound(access, remote, e.eventUid, false).kind)
        assertEquals(TripCalendarInboundKind.NO_CHANGE, TripCalendarSyncPlan.inbound(access, remote, e.eventUid, true).kind)
        assertEquals(TripCalendarInboundKind.CANCELLATION_REVIEW,
            TripCalendarSyncPlan.inbound(access, remote.copy(cancelled = true, marker = null), e.eventUid, false).kind)
        val userCreated = remote.copy(eventId = "fixture-google-user-event", marker = null)
        val first = TripCalendarSyncPlan.inbound(access, userCreated, null, false)
        assertEquals(TripCalendarInboundKind.NEW_EVENT_REVIEW, first.kind)
        assertEquals(first, TripCalendarSyncPlan.inbound(access, userCreated, null, false))
        assertEquals(TripCalendarInboundKind.INVALID_OR_FOREIGN, TripCalendarSyncPlan.inbound(access, remote, null, false).kind)
    }

    @Test fun acceptedNativeIdMappingSurvivesRepeatedReadsAndNeverCreatesDuplicate() {
        val base = event()
        val native = present(base).copy(eventId = "native-google-fixture", marker = null, projectedFields = mapOf("summary" to "Synthetic native event"))
        val proposal = TripCalendarSyncPlan.inbound(access, native, null, false)
        assertEquals(TripCalendarInboundKind.NEW_EVENT_REVIEW, proposal.kind)
        val link = checkNotNull(proposal.proposedImportedLink)
        assertEquals(proposal.stableLocalCandidate, link.localEventUid)
        assertEquals(native.eventId, link.remoteEventId)
        assertEquals(binding, link.binding)
        assertEquals(proposal, TripCalendarSyncPlan.inbound(access, native, null, false))
        val imported = base.copy(eventUid = link.localEventUid)
        // After explicit review, the persistence layer saves this link atomically with its new local row.
        val linkedRead = TripCalendarSyncPlan.inbound(access, native, null, true, link)
        assertEquals(TripCalendarInboundKind.NO_CHANGE, linkedRead.kind)
        assertEquals(imported.eventUid, linkedRead.stableLocalCandidate)
        assertNull(linkedRead.proposedImportedLink)
        assertEquals(TripCalendarInboundKind.LINKED_REVIEW, TripCalendarSyncPlan.inbound(access, native, imported.eventUid, false, link).kind)
        assertEquals(TripCalendarInboundKind.INVALID_OR_FOREIGN, TripCalendarSyncPlan.inbound(access, native, imported.eventUid, false).kind)
        val decision = TripCalendarMergeDecision(imported, native.etag, baseEvent = imported, importedLink = link)
        val patch = request(plan(imported, native, decision))
        assertEquals(TripCalendarHttpMethod.PATCH, patch.method)
        assertTrue(patch.path.endsWith("/native-google-fixture?eventLabelVersion=1&sendUpdates=none"))
        assertEquals(native.etag, patch.headers["If-Match"])
        assertFalse(patch.body.containsKey("id"))
        val expectedMarker = eventId(imported)
        val privateProps = (patch.body["extendedProperties"] as Map<*, *>)["private"] as Map<*, *>
        assertEquals(expectedMarker, privateProps["vueltyEvent"])
        val stamped = native.copy(marker = expectedMarker, projectedFields = patch.body)
        assertEquals(TripCalendarPlan.NoOp, plan(imported, stamped, decision))
        assertEquals(TripCalendarInboundKind.NO_CHANGE, TripCalendarSyncPlan.inbound(access, stamped, imported.eventUid, true, link).kind)
        assertEquals(TripCalendarInboundKind.CANCELLATION_REVIEW,
            TripCalendarSyncPlan.inbound(access, native.copy(cancelled = true), imported.eventUid, false, link).kind)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_MISSING), plan(imported,
            TripCalendarEventRead.Absent(binding.calendarId, native.eventId), decision.copy(expectedRemoteEtag = null)))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_IDENTITY), plan(imported, native, decision.copy(importedLink = null)))
        val wrongAccount = binding.copy(accountKey = "b".repeat(64))
        val foreign = checkNotNull(TripCalendarSyncPlan.inbound(TripCalendarAccess(wrongAccount, wrongAccount, access.grantedScopes), native, null, false).proposedImportedLink)
        assertNotEquals(link.localEventUid, foreign.localEventUid)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_IDENTITY), plan(imported, native, decision.copy(importedLink = foreign)))
        assertEquals(TripCalendarInboundKind.INVALID_OR_FOREIGN, TripCalendarSyncPlan.inbound(access, native, imported.eventUid, false, foreign).kind)
        assertEquals(TripCalendarInboundKind.INVALID_OR_FOREIGN, TripCalendarSyncPlan.inbound(access, native.copy(eventId = "../foreign"), null, false).kind)
        assertThrows(IllegalArgumentException::class.java) { TripCalendarImportedLink(binding, "gcal-forged", native.eventId) }
    }

    @Test fun candidatesNeedCanonicalReviewedStatusTransitionRegardlessOfDefaultPreference() {
        for (status in listOf("CANDIDATE", "CONDITIONAL")) {
            val candidate = event().copy(status = status, includeDefault = true)
            assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.NOT_SCHEDULED), plan(candidate))
            assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.NOT_SCHEDULED),
                plan(candidate, decision = TripCalendarMergeDecision(candidate, null, statusTransitionApproved = true)))
            val scheduled = candidate.copy(status = "PLAN", revision = 2L)
            val decision = TripCalendarMergeDecision(scheduled, null, baseEvent = candidate)
            assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.STATUS_TRANSITION), plan(scheduled, decision = decision))
            assertEquals(TripCalendarHttpMethod.POST, request(plan(scheduled, decision = decision.copy(statusTransitionApproved = true))).method)
        }
    }

    @Test fun confirmedUnlockedRowsNeedProtectionApprovalEvenOnStatusDowngradeOrDeletion() {
        val confirmed = event().copy(status = "CONFIRMED", timePrecision = "CONFIRMED", locked = false)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED), plan(confirmed))
        val create = request(plan(confirmed, decision = TripCalendarMergeDecision(confirmed, null, protectedApproved = true)))
        val remote = present(event()).copy(projectedFields = create.body - "id")
        // No change may be echoed without protected approval, but equal confirmed copies are no-ops.
        assertEquals(TripCalendarPlan.NoOp, plan(confirmed, remote))
        val changed = confirmed.copy(title = "Synthetic replacement", revision = 2L)
        val d = TripCalendarMergeDecision(changed, remote.etag, baseEvent = confirmed)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED), plan(changed, remote, d))
        assertEquals(TripCalendarHttpMethod.PATCH, request(plan(changed, remote, d.copy(protectedApproved = true))).method)
        val downgraded = changed.copy(status = "PLAN")
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED), plan(downgraded, remote, d.copy(event = downgraded)))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED),
            plan(downgraded, remote, d.copy(event = downgraded, baseEvent = event())))
        val tombstone = confirmed.copy(deleted = true, revision = 2L)
        val delete = TripCalendarMergeDecision(tombstone, remote.etag, deletionApproved = true, baseEvent = confirmed)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED), plan(tombstone, remote, delete))
        assertEquals(TripCalendarHttpMethod.DELETE, request(plan(tombstone, remote, delete.copy(protectedApproved = true))).method)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.BASE_REQUIRED),
            plan(tombstone, remote, delete.copy(protectedApproved = true, baseEvent = null)))
    }

    private inner class ReceiptStore : TripCalendarMutationStore {
        var saved: TripCalendarEventReceipt? = null
        var pending: TripCalendarMutationIntent? = null
        var failCommit = false
        var current: TripCalendarSyncEvent? = null
        var own: GoogleCalendarBinding? = ownership()
        var active: TripCalendarAccess? = access
        var scenario: String? = "route-a"
        var beforeReserve: (() -> Unit)? = null
        var beforeCommit: (() -> Unit)? = null
        override fun snapshot(binding: TripCalendarSyncBinding, remoteId: String) =
            TripCalendarMutationSnapshot(pending != null, saved, current, own, active, scenario)
        override fun confirmUnchanged(binding: TripCalendarSyncBinding, remoteId: String, expected: TripCalendarMutationSnapshot) =
            !expected.pending && snapshot(binding, remoteId) == expected
        override fun reserve(intent: TripCalendarMutationIntent, expected: TripCalendarMutationSnapshot): Boolean {
            beforeReserve?.invoke()
            if (pending != null || snapshot(intent.binding, intent.remoteId) != expected) return false
            pending = intent
            return true
        }
        override fun commit(intent: TripCalendarMutationIntent, expected: TripCalendarMutationSnapshot, receipt: TripCalendarEventReceipt): Boolean {
            beforeCommit?.invoke()
            if (failCommit || pending != intent || snapshot(intent.binding, intent.remoteId).copy(pending = false) != expected) return false
            saved = receipt
            pending = null
            return true
        }
    }
    private class MutationPort(var reply: TripCalendarMutationReply) : TripCalendarMutationPort {
        val sent = mutableListOf<TripCalendarRequestPlan>()
        val reads = mutableListOf<TripCalendarRequestPlan>()
        var lostAck = false
        var overrideRead: ((TripCalendarEventRead.Present) -> TripCalendarEventRead?)? = null
        override fun exchange(intent: TripCalendarMutationIntent): TripCalendarMutationReply {
            sent += intent.request
            if (lostAck) throw java.io.IOException("fixture lost ack")
            return reply
        }
        override fun readExact(intent: TripCalendarMutationIntent, get: TripCalendarRequestPlan, maxResponseBytes: Int): TripCalendarEventRead? {
            reads += get
            assertEquals(TripCalendarHttpMethod.GET, get.method)
            assertEquals(1_048_576, maxResponseBytes)
            assertTrue(get.path.startsWith("/calendar/v3/calendars/"))
            assertTrue(get.path.contains("/events/") && get.path.contains(intent.remoteId))
            assertTrue(get.headers.isEmpty() && get.body.isEmpty())
            assertFalse(get.path.contains("eventLabelVersion"))
            val observed = TripCalendarEventRead.Present(intent.binding.calendarId, intent.remoteId, reply.etag,
                intent.remoteId, false, false, false, true, intent.request.body - "id")
            val reader = overrideRead
            return if (reader != null) reader(observed) else observed
        }
    }
    private fun ownership() = GoogleCalendarBinding(binding.accountKey, binding.calendarId, "\"calendar1\"", 100L)
    private fun confirmed() = event().copy(status = "CONFIRMED", timePrecision = "CONFIRMED")
    private fun mutate(e: TripCalendarSyncEvent, store: ReceiptStore, port: MutationPort,
        remote: TripCalendarEventRead = absent(e), decision: TripCalendarMergeDecision = TripCalendarMergeDecision(e, null, protectedApproved = true),
        selected: TripCalendarSyncEvent? = e, verified: GoogleCalendarBinding = ownership(), setCurrent: Boolean = true): TripCalendarMutationResult {
        if (setCurrent) store.current = e
        return TripCalendarReceiptMutation.apply(ownership(), verified, access, "route-a", e, selected, decision, remote, labels, store, port)
    }

    @Test fun receiptMutationCreateReplayAndExactConditionalPatch() {
        val e = confirmed(); val id = eventId(e)
        val store = ReceiptStore(); val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
        assertEquals(TripCalendarMutationResult.SAVED, mutate(e, store, port))
        val first = checkNotNull(store.saved)
        assertEquals(id, first.remoteId)
        val remote = TripCalendarEventRead.Present(binding.calendarId, id, first.etag, id, false, false, false, true,
            port.sent.single().body - "id")
        val same = TripCalendarMergeDecision(e, first.etag, protectedApproved = true, baseEvent = e)
        assertEquals(TripCalendarMutationResult.NO_CHANGE, mutate(e, store, port, remote, same))
        val edit = e.copy(title = "Synthetic confirmed edit", revision = 2L)
        val decision = same.copy(event = edit)
        port.reply = TripCalendarMutationReply(200, id, "\"v2\"", id)
        assertEquals(TripCalendarMutationResult.SAVED, mutate(edit, store, port, remote, decision))
        assertEquals(listOf(TripCalendarHttpMethod.POST, TripCalendarHttpMethod.PATCH), port.sent.map { it.method })
        assertEquals(mapOf("If-Match" to first.etag), port.sent.last().headers)
        assertEquals(edit, store.saved!!.base)
        assertEquals(2, port.reads.size)
    }

    @Test fun receiptMutationConflictAndUncertainResponseCannotOverwriteOrRetry() {
        val e = confirmed(); val id = eventId(e)
        for (status in listOf(409, 412, 503, 200)) {
            val store = ReceiptStore()
            val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
            assertEquals(TripCalendarMutationResult.SAVED, mutate(e, store, port))
            val first = store.saved!!
            val remote = TripCalendarEventRead.Present(binding.calendarId, id, first.etag, id, false, false, false, true,
                port.sent.single().body - "id")
            val edit = e.copy(title = "Synthetic newer", revision = 2L)
            val decision = TripCalendarMergeDecision(edit, first.etag, protectedApproved = true, baseEvent = e)
            port.reply = TripCalendarMutationReply(status, id, "*", id)
            assertEquals(if (status == 409 || status == 412) TripCalendarMutationResult.CONFLICT else TripCalendarMutationResult.PENDING,
                mutate(edit, store, port, remote, decision))
            assertEquals(first, store.saved)
            assertNotNull(store.pending)
            val old = TripCalendarMergeDecision(e, first.etag, protectedApproved = true, baseEvent = e)
            assertEquals(TripCalendarMutationResult.PENDING, mutate(e, store, port, remote, old))
            assertEquals(TripCalendarMutationResult.PENDING, mutate(edit, store, port, remote, decision))
            assertEquals(2, port.sent.size)
        }
    }

    @Test fun receiptMutationRejectsUnapprovedForeignCandidateLockAndDeletionBeforePort() {
        val e = confirmed(); val id = eventId(e)
        val store = ReceiptStore(); val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
        assertEquals(TripCalendarMutationResult.REVIEW, mutate(e, store, port, selected = null))
        assertEquals(TripCalendarMutationResult.REVIEW, mutate(e, store, port, verified = ownership().copy(accountKey = "b".repeat(64))))
        assertEquals(TripCalendarMutationResult.REVIEW, mutate(e, store, port, remote = absent(e).copy(calendarId = "other@group.calendar.google.com")))
        for (row in listOf(e.copy(status = "CANDIDATE"), e.copy(deleted = true), e.copy(timePrecision = "PROPOSED")))
            assertEquals(TripCalendarMutationResult.REVIEW, mutate(row, store, port))
        assertTrue(port.sent.isEmpty())
    }

    @Test fun confirmedLockedMirrorIsCreateOnlyAndNeverPatches() {
        val e=confirmed().copy(locked=true); val id=eventId(e)
        val store=ReceiptStore(); val port=MutationPort(TripCalendarMutationReply(200,id,"\"v1\"",id))
        assertEquals(TripCalendarMutationResult.SAVED,mutate(e,store,port))
        val same=TripCalendarMergeDecision(e,"\"v1\"",protectedApproved=true,baseEvent=e)
        val remote=TripCalendarEventRead.Present(binding.calendarId,id,"\"v1\"",id,false,false,false,true,port.sent.single().body-"id")
        assertEquals(TripCalendarMutationResult.NO_CHANGE,mutate(e,store,port,remote,same))
        val changed=e.copy(title="Protected change",revision=e.revision+1)
        assertEquals(TripCalendarMutationResult.REVIEW,mutate(changed,store,port,remote,same.copy(event=changed)))
        assertEquals(1,port.sent.size)
    }

    @Test fun receiptMutationMissingCommitRetainsPendingAndNoDuplicate() {
        val e = confirmed(); val id = eventId(e)
        val store = ReceiptStore().apply { failCommit = true }
        val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
        assertEquals(TripCalendarMutationResult.PENDING, mutate(e, store, port))
        assertEquals(TripCalendarMutationResult.PENDING, mutate(e, store, port))
        assertNull(store.saved); assertNotNull(store.pending); assertEquals(1, port.sent.size)
    }

    @Test fun plannerRejectsAmbiguousMultiEtagInBothLabelAndEventConditionalWrites() {
        val e = event(); val old = present(e); val changed = e.copy(title = "Synthetic edit", revision = 2L)
        val malformed = "\"one\",\"two\""
        val decision = TripCalendarMergeDecision(changed, malformed, baseEvent = e)
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_CHANGED), plan(changed, old.copy(etag = malformed), decision))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_CHANGED),
            TripCalendarSyncPlan.planLabels(access, labels.copy(etag = malformed, labels = emptyList())))
    }

    @Test fun receiptMutationCasRejectsChangedDurableLocalOrAuthorityBeforeWire() {
        val e = confirmed(); val id = eventId(e)
        for (change in listOf<(ReceiptStore) -> Unit>({ it.current = e.copy(revision = 2L) },
                { it.own = ownership().copy(verifiedAtEpochMillis = 101L) }, { it.scenario = "other" })) {
            val store = ReceiptStore(); val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
            store.beforeReserve = { change(store) }
            assertEquals(TripCalendarMutationResult.PENDING, mutate(e, store, port))
            assertTrue(port.sent.isEmpty()); assertNull(store.saved)
        }
        val stale = ReceiptStore().apply { current = e.copy(revision = 2L) }
        val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
        assertEquals(TripCalendarMutationResult.REVIEW, mutate(e, stale, port, setCurrent = false))
        assertTrue(port.sent.isEmpty())
        // An exact user-reviewed revision must still match after the read stage, before even reserving.
        val reviewed=ReceiptStore().apply { current=e }
        val approvedSnapshot=reviewed.snapshot(binding,id).copy(localRevisionKey="stale-revision")
        val blocked=MutationPort(TripCalendarMutationReply(200,id,"\"v1\"",id))
        assertEquals(TripCalendarMutationResult.REVIEW,TripCalendarReceiptMutation.apply(ownership(),ownership(),access,
            "route-a",e,e,TripCalendarMergeDecision(e,null,protectedApproved=true),absent(e),labels,reviewed,blocked,
            requiredSnapshot=approvedSnapshot))
        assertNull(reviewed.pending);assertTrue(blocked.sent.isEmpty())
    }

    @Test fun receiptMutationCommitCasHoldsPendingWhenLocalRevisionChanges() {
        val e = confirmed(); val id = eventId(e)
        val store = ReceiptStore(); val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
        store.beforeCommit = { store.current = e.copy(revision = 2L) }
        assertEquals(TripCalendarMutationResult.PENDING, mutate(e, store, port))
        assertEquals(1, port.sent.size); assertEquals(1, port.reads.size)
        assertNull(store.saved); assertNotNull(store.pending)
    }

    @Test fun receiptMutationFreshReadbackRejectsMismatchIncludingLostAckWithoutSecondWrite() {
        val e = confirmed(); val id = eventId(e)
        val mismatches = listOf<(TripCalendarEventRead.Present) -> TripCalendarEventRead?> (
            { it.copy(projectedFields = it.projectedFields + ("summary" to "Different")) },
            { it.copy(calendarId = "other@group.calendar.google.com") }, { it.copy(etag = "*") },
            { it.copy(etag = "\"different\"") }, { it.copy(eventId = "other-event") },
            { null }, { TripCalendarEventRead.Absent(it.calendarId, it.eventId) },
            { it.copy(marker = "foreign") }, { it.copy(hasAttendees = true) }, { it.copy(recurring = true) },
            { it.copy(cancelled = true) }, { it.copy(defaultEvent = false) },
            { it.copy(projectedFields = it.projectedFields + ("status" to "tentative")) })
        for ((index, mismatch) in mismatches.withIndex()) {
            val store = ReceiptStore(); val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
            port.overrideRead = mismatch; port.lostAck = index == 0
            assertEquals(TripCalendarMutationResult.PENDING, mutate(e, store, port))
            assertEquals(TripCalendarMutationResult.PENDING, mutate(e, store, port))
            assertEquals(1, port.sent.size); assertEquals(1, port.reads.size)
            assertNull(store.saved); assertNotNull(store.pending)
        }
    }
    @Test fun receiptMutationLostAckExactReadbackCommitsOnceWithoutSecondWrite() {
        val e = confirmed(); val id = eventId(e)
        val store = ReceiptStore(); val port = MutationPort(TripCalendarMutationReply(200, id, "\"v1\"", id))
        port.lostAck = true
        assertEquals(TripCalendarMutationResult.SAVED, mutate(e, store, port))
        val first = checkNotNull(store.saved)
        assertEquals(id, first.remoteId)
        assertEquals("\"v1\"", first.etag)
        val remote = TripCalendarEventRead.Present(binding.calendarId, id, first.etag, id, false, false, false, true,
            port.sent.single().body - "id")
        val decision = TripCalendarMergeDecision(e, first.etag, protectedApproved = true, baseEvent = e)
        assertEquals(TripCalendarMutationResult.NO_CHANGE, mutate(e, store, port, remote, decision))
        assertEquals(1, port.sent.size); assertEquals(1, port.reads.size); assertNull(store.pending)
    }

    @Test fun explicitConfirmedMirrorCreatePreservesLockAndRejectsAllUnconfirmedRows() {
        val unlocked=event().copy(status="CONFIRMED",timePrecision="CONFIRMED",locked=false)
        for(row in listOf(unlocked,unlocked.copy(locked=true))) {
            val request=checkNotNull(TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,row))
            assertEquals(TripCalendarHttpMethod.POST,request.method)
            assertEquals(eventId(row),request.body["id"])
            assertTrue(TripCalendarSyncPlan.isExactConfirmedMirrorCreate(binding,row,request))
            val fields=(request.body["extendedProperties"] as Map<*,*>)["private"] as Map<*,*>
            assertEquals(row.locked.toString(),fields["vueltyLocked"])
            assertFalse(TripCalendarSyncPlan.isExactConfirmedMirrorCreate(binding,row,request.copy(method=TripCalendarHttpMethod.PATCH)))
        }
        for(status in listOf("PLAN","CANDIDATE","CONDITIONAL"))
            assertNull(TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,unlocked.copy(status=status)))
        assertNull(TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,unlocked.copy(timePrecision="PROPOSED")))
        assertNull(TripCalendarSyncPlan.confirmedMirrorCreateRequest(binding,unlocked.copy(deleted=true)))
    }
}
