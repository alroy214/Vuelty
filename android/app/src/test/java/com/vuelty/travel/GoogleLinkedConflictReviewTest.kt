package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleLinkedConflictReviewTest {
    private val day = LocalDate.parse("2026-12-14")
    private val zone = ZoneId.of("Asia/Tokyo")
    private val origin = "fixture-source@group.calendar.google.com"
    private val trip = Trip(title = "Synthetic trip", destinations = "Kyoto, Japan", start = day, end = day)
    private val ordinary = Event("ordinary", "Museum", day, LocalTime.of(14, 0), LocalTime.of(14, 45), Category.SIGHTSEEING)
    private val id = stableVueltyGoogleEventId(trip.id, ordinary.id)

    @Test
    fun toleratedOffsetFormattingIsNotAChangeButDifferentInstantsNeedCurrentReview() {
        val workspace = workspace(ordinary)
        val same = read(ordinary, "05:00Z", "05:45Z")
        assertTrue(reviewGoogleLinkedConflicts(full(same), workspace, mapOf(day to zone)).conflicts.isEmpty())
        val moved = read(ordinary, "06:00Z", "06:45Z")
        val review = reviewGoogleLinkedConflicts(full(moved), workspace, mapOf(day to zone))
        val conflict = review.conflicts.single()
        assertEquals(GoogleLinkedConflictKind.DIFFERENT, conflict.kind)
        assertEquals("2026-12-14T06:00Z", conflict.remoteStart!!.toString())
        assertEquals(64, conflict.localFingerprint.length)
        assertNotEquals(conflict.localFingerprint, conflict.remoteFingerprint)
        assertTrue(review.isCurrent(workspace))
        assertFalse(review.isCurrent(workspace.copy(calendar = workspace.calendar.copy(revision = 8L))))
        assertFalse(review.isCurrent(workspace.copy(trip = trip.copy(id = "other"))))
        assertEquals(listOf(ordinary), workspace.calendar.events)
    }

    @Test
    fun onlySameCalendarVerifiedTombstoneIsShownAndProtectedRowsAreNeverConflicts() {
        val workspace = workspace(ordinary)
        val cancelled = GoogleCalendarChange(id, true, null, null, null, null)
        assertTrue(reviewGoogleLinkedConflicts(full(cancelled), workspace, emptyMap()).conflicts.isEmpty())
        val before = full(read(ordinary, "14:00+09:00", "14:45+09:00"))
        val linked = before.merge(GoogleCalendarChanges(listOf(cancelled), false, "next", origin))
        val review = reviewGoogleLinkedConflicts(linked, workspace, emptyMap())
        assertEquals(GoogleLinkedConflictKind.CANCELLED, review.conflicts.single().kind)
        assertTrue(reviewGoogleLinkedConflicts(linked, workspace(ordinary.copy(locked = true)), emptyMap()).conflicts.isEmpty())
        assertTrue(reviewGoogleLinkedConflicts(linked, workspace.copy(eventsWithTimingRecord = setOf(ordinary.id)),
            emptyMap()).conflicts.isEmpty())
        val elsewhere = before.merge(GoogleCalendarChanges(listOf(cancelled), true, "elsewhere", "other@group.calendar.google.com"))
        assertTrue(reviewGoogleLinkedConflicts(elsewhere, workspace, emptyMap()).conflicts.isEmpty())
        val missing = before.merge(GoogleCalendarChanges(emptyList(), true, "gone", origin))
        assertTrue(reviewGoogleLinkedConflicts(missing, workspace, emptyMap()).conflicts.isEmpty())
    }

    @Test
    fun realProviderMarkerParsingIsNarrowAndImportedLinksNeedTheSameOriginAndClock() {
        val requests = mutableListOf<GoogleCalendarRequest>()
        val payloads = ArrayDeque(listOf(
            JSONObject().put("id", origin),
            JSONObject().put("nextSyncToken", "cursor").put("items", JSONArray()
                .put(JSONObject().put("id", id).put("status", "confirmed")
                    .put("extendedProperties", JSONObject().put("private", JSONObject().put("vueltyEvent", id))))
                .put(JSONObject().put("id", "wrong").put("extendedProperties", JSONObject().put("private",
                    JSONObject().put("vueltyEvent", id))))),
        ))
        val session = VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE), "fixture-token",
            GoogleCalendarTransport { request, _ -> requests += request; GoogleCalendarResponse(200, payloads.removeFirst()) })
        session.createCalendarAfterApproval(true)
        val rows = session.readChangesAfterApproval(true).entries
        assertEquals(id, rows.first().vueltyMarker)
        assertNull(rows.last().vueltyMarker)
        assertTrue(requests.last().uri.rawQuery.contains("extendedProperties(private/vueltyEvent)"))
        assertFalse(requests.last().uri.rawQuery.contains("attendees"))

        val local = ordinary.copy(id = stableGoogleInboundId(origin, "incoming"), category = Category.OTHER)
        val remote = GoogleCalendarChange("incoming", false, null, "Moved museum",
            "${day}T14:15+09:00", "${day}T15:00+09:00")
        val draft = full(remote)
        assertEquals(setOf(day), googleCalendarLinkedDates(draft, workspace(local)))
        assertEquals(1, reviewGoogleLinkedConflicts(draft, workspace(local), emptyMap()).unresolved)
        assertEquals("Moved museum", reviewGoogleLinkedConflicts(draft, workspace(local),
            mapOf(day to zone)).conflicts.single().remoteTitle)
        assertTrue(googleCalendarLinkedDates(draft, workspace(local.copy(id =
            stableGoogleInboundId("other@group.calendar.google.com", "incoming")))).isEmpty())
    }

    private fun workspace(event: Event) = CalendarWorkspace(trip, CalendarSnapshot(7L, listOf(event)), emptyList())
    private fun full(row: GoogleCalendarChange) =
        GoogleCalendarReviewSnapshot.empty().merge(GoogleCalendarChanges(listOf(row), true, "initial", origin))
    private fun read(event: Event, start: String, end: String) =
        GoogleCalendarChange(id, false, null, event.title, "${day}T$start", "${day}T$end", vueltyMarker = id)
}
