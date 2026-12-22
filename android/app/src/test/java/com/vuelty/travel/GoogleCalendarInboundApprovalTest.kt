package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class GoogleCalendarInboundApprovalTest {
    private val date = LocalDate.parse("2026-12-14")
    private val savedTrip = Trip(title = "Test", destinations = "Kyoto, Japan", start = date, end = date)
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val source = "app-only@group.calendar.google.com"
    private val visit = GoogleCalendarProposedAddition("google-id", "Visit",
        OffsetDateTime.parse("2026-12-14T14:00+09:00"), OffsetDateTime.parse("2026-12-14T15:00+09:00"), source)
    private val workspace = CalendarWorkspace(savedTrip, CalendarSnapshot(3, emptyList()), emptyList())

    @Test fun confirmedClockAndCalendarScopedIdentityAreRequired() {
        assertNull(googleInboundEvent(visit, null))
        assertNull(googleInboundEvent(visit, ZoneId.of("UTC")))
        assertNull(googleInboundEvent(visit.copy(sourceCalendarId = "primary"), tokyo))
        assertNull(googleInboundEvent(visit.copy(sourceCalendarId = null), tokyo))
        val ny = ZoneId.of("America/New_York")
        val folded = visit.copy(start = OffsetDateTime.parse("2026-11-01T01:30-04:00"),
            end = OffsetDateTime.parse("2026-11-01T01:45-04:00"))
        assertNull(googleInboundEvent(folded, ny))
        val plan = prepareGoogleCalendarInbound(workspace, listOf(visit), mapOf(date to tokyo))!!
        assertEquals(3L, plan.revision)
        assertEquals(stableGoogleInboundId(source, visit.remoteId), plan.events.single().id)
        assertNotEquals(plan.events.single().id, stableGoogleInboundId("other@group.calendar.google.com", visit.remoteId))
    }

    @Test fun replayMixedCalendarsAndUncertainProtectedIntervalsAreRefused() {
        val matching = googleInboundEvent(visit, tokyo)!!
        val duplicate = workspace.copy(calendar = CalendarSnapshot(4, listOf(matching.copy(title = "Edited locally"))))
        assertNull(prepareGoogleCalendarInbound(duplicate, listOf(visit), mapOf(date to tokyo)))
        val ambiguousBooking = Event("booking", "Booking", date, LocalTime.NOON, null, Category.TRANSIT, locked = true)
        val blocked = workspace.copy(calendar = CalendarSnapshot(3, listOf(ambiguousBooking)))
        assertNull(prepareGoogleCalendarInbound(blocked, listOf(visit), mapOf(date to tokyo)))
        val second = visit.copy(remoteId = "other", sourceCalendarId = "other@group.calendar.google.com")
        assertNull(prepareGoogleCalendarInbound(workspace, listOf(visit, second), mapOf(date to tokyo)))
        val incoming = GoogleCalendarChange(visit.remoteId, false, null, "Edited in Google",
            visit.start.toString(), visit.end.toString())
        val remote = GoogleCalendarReviewSnapshot.empty().merge(GoogleCalendarChanges(listOf(incoming), true, "x", source))
        val review = previewGoogleCalendarMerge(remote, savedTrip.id, date..date, duplicate.calendar.events)
        assertEquals(0, review.totalAdditions)
        assertEquals(1, review.held[GoogleCalendarHold.EXISTING])
    }
}
