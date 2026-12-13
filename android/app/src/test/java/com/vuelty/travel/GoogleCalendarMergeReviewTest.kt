package com.vuelty.travel

import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleCalendarMergeReviewTest {
    private val day = LocalDate.parse("2026-12-14")
    private val tripId = "fixture-trip"
    private fun event(id: String, title: String, start: String, end: String?, locked: Boolean = false) =
        Event(id, title, day, LocalTime.parse(start), end?.let(LocalTime::parse), Category.SIGHTSEEING, locked = locked)

    @Test
    fun reviewRetainsProtectedAndLinkedRowsAndSkipsUnsupportedEventsWithoutMutatingCalendar() {
        val protected = event("train", "Protected train", "13:30", "14:30", locked = true)
        val kept = event("local-museum", "Already local", "16:00", "16:45")
        val saved = listOf(protected, kept)
        val payload = listOf(
            remote("safe", "Temple", "14:30", "15:00"),
            remote("overlap", "Blocked", "14:00", "14:45"),
            remote(stableVueltyGoogleEventId(tripId, kept.id), "Google renamed local", "11:00", "11:45"),
            remote("duplicate", "Already local", "16:00", "16:45"),
            remote("tombstone", null, null, null).copy(cancelled = true),
            remote("recurring", "Repeats", "20:00", "21:00").copy(recurring = true),
            remote("all-day", "All day", null, null),
            remote("interrupted", "One clock missing", "21:00", null),
            remote("outside", "Outside", "10:00", "11:00", "2026-12-28"),
        )
        val draft = previewGoogleCalendarMerge(GoogleCalendarReviewSnapshot.empty().merge(full(payload)), tripId,
            day..day.plusDays(1), saved)
        assertEquals(listOf("Temple"), draft.additions.map { it.title })
        assertEquals("+09:00", draft.additions.single().start.offset.id)
        assertEquals(mapOf(GoogleCalendarHold.OVERLAP to 1, GoogleCalendarHold.EXISTING to 2,
            GoogleCalendarHold.CANCELLED to 1, GoogleCalendarHold.AMBIGUOUS_TIME to 3), draft.held)
        assertEquals(listOf(protected, kept), saved)
    }

    @Test
    fun incrementalChangesMergeForReviewAndFullRefreshDiscardsOnlyTheRemoteSnapshot() {
        val first = remote("a", "Lake", "08:30", "09:30")
        val second = remote("b", "Town", "12:30", "13:30")
        val full = GoogleCalendarReviewSnapshot.empty().merge(full(listOf(first, second)))
        val delta = full.merge(GoogleCalendarChanges(listOf(first.copy(cancelled = true)), false, "cursor2"))
        val reviewed = previewGoogleCalendarMerge(delta, tripId, day..day, emptyList())
        assertEquals(listOf("Town"), reviewed.additions.map { it.title })
        assertEquals(1, reviewed.held[GoogleCalendarHold.CANCELLED])
        val reset = delta.merge(full(listOf(first.copy(title = "Lake reopened"))))
        assertEquals(listOf("Lake reopened"), previewGoogleCalendarMerge(reset, tripId, day..day, emptyList())
            .additions.map { it.title })
        assertEquals(listOf("Lake", "Town"), previewGoogleCalendarMerge(full, tripId, day..day, emptyList())
            .additions.map { it.title })
    }

    @Test
    fun mutuallyOverlappingProposalsAndAnUnclearLocalEndAreNeverTreatedAsFree() {
        val snapshot = GoogleCalendarReviewSnapshot.empty().merge(full(listOf(
            remote("left", "One", "08:00", "09:00"), remote("right", "Two", "08:30", "09:30"))))
        val conflicts = previewGoogleCalendarMerge(snapshot, tripId, day..day, emptyList())
        assertEquals(0, conflicts.totalAdditions)
        assertEquals(2, conflicts.held[GoogleCalendarHold.OVERLAP])
        val local = event("unknown", "Booking with no end", "06:00", null, locked = true)
        assertEquals(0, previewGoogleCalendarMerge(snapshot, tripId, day..day, listOf(local)).totalAdditions)
    }

    @Test
    fun failedStagingNeverAdvancesTheProviderCursorOrWritesEvents() {
        val requests = mutableListOf<GoogleCalendarRequest>()
        val queue = ArrayDeque(listOf(calendar("fixture@group.calendar.google.com"),
            calendarToken("old"), calendarToken("discard"), calendarToken("new")))
        val session = VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),
            "fixture-token", GoogleCalendarTransport { request, _ -> requests += request; queue.removeFirst() })
        session.createCalendarAfterApproval(true)
        assertEquals("old", session.readChangesAfterApproval(true).cursor)
        assertThrows(IOException::class.java) {
            session.readChangesAfterApproval(true) { throw IOException("review could not stage") }
        }
        assertEquals("new", session.readChangesAfterApproval(true).cursor)
        assertTrue(requests.drop(1).all { it.method == GoogleCalendarMethod.GET })
        assertTrue(requests.last().uri.rawQuery.contains("syncToken=old"))
        assertTrue(requests.last().uri.rawQuery.contains("recurringEventId"))
        assertFalse(requests.any { it.uri.toString().contains("calendarList") || it.uri.toString().contains("primary") })
    }

    private fun remote(id: String, title: String?, start: String?, end: String?, date: String = day.toString()) =
        GoogleCalendarChange(id, false, null, title, start?.let { "${date}T$it:00+09:00" },
            end?.let { "${date}T$it:00+09:00" })

    private fun full(entries: List<GoogleCalendarChange>) = GoogleCalendarChanges(entries, true, "cursor1")
    private fun calendar(id: String) = GoogleCalendarResponse(200, JSONObject().put("id", id))
    private fun calendarToken(token: String) = GoogleCalendarResponse(200, JSONObject().put("nextSyncToken", token))
}
