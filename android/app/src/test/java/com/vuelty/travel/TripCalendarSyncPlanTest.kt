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
        assertTrue(TripCalendarSyncPlan.labels("another-trip").none { label -> labels.labels.any { it.id == label.id } })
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
        val patch = request(plan(edited, remote, TripCalendarMergeDecision(edited, remote.etag)))
        assertEquals(TripCalendarHttpMethod.PATCH, patch.method)
        assertEquals(remote.etag, patch.headers["If-Match"])
        assertEquals(edited.title, patch.body["summary"])
        assertFalse(patch.body.containsKey("id"))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_CHANGED),
            plan(edited, remote.copy(etag = "\"v2\""), TripCalendarMergeDecision(edited, remote.etag)))
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.REMOTE_MISSING),
            plan(edited, absent(edited), TripCalendarMergeDecision(edited, remote.etag)))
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
        val d = request(plan(tombstone, remote, TripCalendarMergeDecision(tombstone, remote.etag, deletionApproved = true)))
        assertEquals(TripCalendarHttpMethod.DELETE, d.method)
        assertEquals(remote.etag, d.headers["If-Match"])
        assertEquals(TripCalendarPlan.Review(TripCalendarReviewReason.PROTECTED),
            plan(e.copy(deleted = true), present(base), TripCalendarMergeDecision(e.copy(deleted = true), remote.etag, true, true)))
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
}
