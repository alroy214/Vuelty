package com.vuelty.travel

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleCalendarOutboundTest {
    private val date = LocalDate.parse("2026-12-14")
    private val trip = Trip(title = "Fixture trip", destinations = "Kyoto, Japan", start = date, end = date)
    private val zone = ZoneId.of("Asia/Tokyo")
    private val account = "one@example.invalid"
    private val event = Event("local-visit", "Temple", date, LocalTime.of(14, 0), LocalTime.of(14, 45),
        Category.SIGHTSEEING, "private location", "private notes")
    private val workspace = CalendarWorkspace(trip, CalendarSnapshot(4, listOf(event)), emptyList())
    private val calendarId = "bound-calendar@group.calendar.google.com"
    private class Store : GoogleCalendarBindingStore {
        var value: GoogleCalendarBinding? = null
        override fun load() = value
        override fun save(binding: GoogleCalendarBinding) { value = binding }
    }
    private class Wire(vararg replies: GoogleCalendarResponse) : GoogleCalendarTransport {
        val calls = mutableListOf<GoogleCalendarRequest>()
        private val queue = ArrayDeque(replies.toList())
        override fun exchange(request: GoogleCalendarRequest, accessToken: String): GoogleCalendarResponse {
            calls += request
            return queue.removeFirst()
        }
        fun session() = VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE), "fixture-token", this)
    }
    private fun bound(wire: Wire): Pair<VueltyGoogleCalendarSession, GoogleCalendarConnectionCoordinator> {
        val session = wire.session()
        val coordinator = GoogleCalendarConnectionCoordinator(Store())
        coordinator.connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, session)
        return session to coordinator
    }
    private fun visit(eventId: String = event.id, title: String = event.title) = GoogleCalendarVisit.approved(
        EventRow(trip.id, eventId, title, date.toString(), "14:00", "14:45",
            event.category.name, "PRIVATE PLACE", "PRIVATE NOTE", false), 4, zone, true)!!
    private fun calendar() = GoogleCalendarResponse(200, JSONObject().put("id", calendarId))
    private fun okVisit(visit: GoogleCalendarVisit) = GoogleCalendarResponse(200, visit.json())

    @Test fun declinedAndWrongAccountOrSessionAreRejectedBeforeReadingOrSending() {
        val wire = Wire(calendar())
        val (live, binding) = bound(wire)
        val reviewed = prepareGoogleCalendarOutbound(workspace, event, zone, binding.boundDestination(account, live)!!)!!
        assertEquals(GoogleCalendarOutboundResult.DECLINED,
            sendGoogleCalendarOutbound(reviewed, false, account, live, binding) { error("no read on decline") })
        assertEquals(GoogleCalendarOutboundResult.CONNECTION_CHANGED,
            sendGoogleCalendarOutbound(reviewed, true, "different@example.invalid", live, binding) { error("wrong account") })
        val secondWire = Wire(calendar())
        val secondSession = secondWire.session()
        secondSession.reconnectAfterApproval(calendarId, true)
        assertEquals(GoogleCalendarOutboundResult.CONNECTION_CHANGED,
            sendGoogleCalendarOutbound(reviewed, true, account, secondSession, binding) { error("different session") })
        assertEquals(1, wire.calls.size)
        assertEquals(1, secondWire.calls.size)
        assertEquals(GoogleCalendarOutboundResult.STALE,
            sendGoogleCalendarOutbound(reviewed, true, account, live, binding) { null })
        assertEquals(GoogleCalendarOutboundResult.STALE,
            sendGoogleCalendarOutbound(reviewed, true, account, live, binding) { visit("different-visit") })
        assertEquals(GoogleCalendarOutboundResult.STALE,
            sendGoogleCalendarOutbound(reviewed, true, account, live, binding) { visit(title = "Changed since review") })
        assertEquals(1, wire.calls.size)
    }

    @Test fun explicitUploadAndReplayUseOneSecondaryCalendarAndNeverOverwriteOrSendInvitations() {
        val sending = visit()
        val wire = Wire(calendar(), okVisit(sending), GoogleCalendarResponse(409), okVisit(sending),
            GoogleCalendarResponse(409), GoogleCalendarResponse(200, sending.json().put("summary", "Google edited")))
        val (live, binding) = bound(wire)
        val reviewed = prepareGoogleCalendarOutbound(workspace, event, zone, binding.boundDestination(account, live)!!)!!
        assertEquals(GoogleCalendarOutboundResult.SENT, sendGoogleCalendarOutbound(reviewed, true, account, live, binding) { sending })
        assertEquals(GoogleCalendarOutboundResult.ALREADY_SENT, sendGoogleCalendarOutbound(reviewed, true, account, live, binding) { sending })
        assertEquals(GoogleCalendarOutboundResult.CLOUD_CONFLICT, sendGoogleCalendarOutbound(reviewed, true, account, live, binding) { sending })
        val posts = wire.calls.drop(1).filter { it.method == GoogleCalendarMethod.POST }
        assertEquals(3, posts.size)
        assertEquals(1, posts.map { it.body!!.getString("id") }.distinct().size)
        assertTrue(posts.all { it.uri.path == "/calendar/v3/calendars/$calendarId/events" &&
            it.uri.query == "sendUpdates=none&fields=id" &&
            it.body!!.keys().asSequence().toSet() == setOf("id", "summary", "start", "end", "extendedProperties") })
        assertTrue(wire.calls.none { it.uri.toString().contains("calendarList") || it.uri.toString().contains("primary") })
    }

    @Test fun protectedImportedUnconfirmedAndTimedBookingRowsCannotBeStaged() {
        val wire = Wire(calendar())
        val (live, binding) = bound(wire)
        val destination = binding.boundDestination(account, live)!!
        assertNull(prepareGoogleCalendarOutbound(workspace, event, null, destination))
        assertNull(prepareGoogleCalendarOutbound(workspace.copy(eventsWithTimingRecord = setOf(event.id)),
            event, zone, destination))
        val blocked = listOf(event.copy(locked = true), event.copy(id = GOOGLE_INBOUND_ID_PREFIX + "fixture"),
            event.copy(category = Category.TRANSIT), event.copy(end = null))
        for (row in blocked) assertNull(prepareGoogleCalendarOutbound(
            workspace.copy(calendar = CalendarSnapshot(4, listOf(row))), row, zone, destination))
        assertEquals(1, wire.calls.size)
    }
}
