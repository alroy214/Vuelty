package com.vuelty.travel

import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VueltyGoogleCalendarTest {
    private val trip = EventRow("private-trip", "local-event", "Museum visit", "2026-12-14", "14:00",
        "14:45", Category.SIGHTSEEING.name, "private location", "personal notes", false)
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private class Wire(vararg inputs: GoogleCalendarResponse) : GoogleCalendarTransport {
        val requests = mutableListOf<GoogleCalendarRequest>()
        private val responses = ArrayDeque(inputs.toList())
        override fun exchange(request: GoogleCalendarRequest, accessToken: String): GoogleCalendarResponse {
            assertEquals("fixture-token", accessToken)
            assertEquals("www.googleapis.com", request.uri.host)
            requests += request
            return responses.removeFirst()
        }
    }

    private fun session(wire: Wire) =
        VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE), "fixture-token", wire)

    @Test
    fun consentDeniesBroaderGrantsAndCalendarCreationRequiresExplicitApproval() {
        val wire = Wire(ok(JSONObject().put("id", "vuelty@group.calendar.google.com")))
        assertThrows(IllegalArgumentException::class.java) {
            VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE, "calendar"),
                "fixture-token", wire)
        }
        val client = session(wire)
        assertThrows(IllegalStateException::class.java) { client.createCalendarAfterApproval(false) }
        assertThrows(IllegalStateException::class.java) { client.readChangesAfterApproval(true) }
        assertTrue(wire.requests.isEmpty())
        client.createCalendarAfterApproval(true)
        client.createCalendarAfterApproval(true)
        assertEquals(1, wire.requests.size)
        assertEquals("/calendar/v3/calendars", wire.requests.single().uri.path)
        assertEquals(setOf("summary"), wire.requests.single().body!!.keys().asSequence().toSet())
        client.disconnect()
        assertThrows(IllegalStateException::class.java) { client.readChangesAfterApproval(true) }
        assertEquals(1, wire.requests.size)
    }

    @Test
    fun staleAndProtectedEventsAreNeverExportedStableCopiesDeduplicateWithoutInvites() {
        val visit = GoogleCalendarVisit.approved(trip, 8, tokyo, selected = true)!!
        assertTrue(Regex("[0-9a-v]{5,1024}").matches(visit.id))
        assertEquals(visit.id, GoogleCalendarVisit.approved(trip.copy(start = "13:45"), 9, tokyo, true)!!.id)
        assertNotEquals(visit.id, GoogleCalendarVisit.approved(trip.copy(tripId = "other-trip"), 8, tokyo, true)!!.id)
        assertNull(GoogleCalendarVisit.approved(trip.copy(locked = true), 8, tokyo, true))
        assertNull(GoogleCalendarVisit.approved(trip.copy(travelTiming = "reservation"), 8, tokyo, true))
        assertNull(GoogleCalendarVisit.approved(trip, 8, null, true))
        assertNull(GoogleCalendarVisit.approved(trip, 8, tokyo, false))
        val ny = ZoneId.of("America/New_York")
        assertNull(GoogleCalendarVisit.approved(trip.copy(date = "2026-03-08", start = "02:30"), 8, ny, true))
        assertNull(GoogleCalendarVisit.approved(trip.copy(date = "2026-11-01", start = "01:30"), 8, ny, true))
        val wire = Wire(
            ok(JSONObject().put("id", "created-cal@group.calendar.google.com")),
            ok(visit.json()), GoogleCalendarResponse(409), ok(visit.json()),
            GoogleCalendarResponse(409), ok(visit.json().put("summary", "Edited in Google")),
        )
        val client = session(wire)
        client.createCalendarAfterApproval(true)
        assertEquals(GoogleCalendarPublish.STALE, client.publishAfterApproval(visit, 9))
        assertEquals(1, wire.requests.size)
        assertEquals(GoogleCalendarPublish.INSERTED, client.publishAfterApproval(visit, 8))
        assertEquals(GoogleCalendarPublish.ALREADY_PRESENT, client.publishAfterApproval(visit, 8))
        assertEquals(GoogleCalendarPublish.CONFLICT, client.publishAfterApproval(visit, 8))
        val insert = wire.requests[1]
        assertEquals("/calendar/v3/calendars/created-cal@group.calendar.google.com/events", insert.uri.path)
        assertEquals("sendUpdates=none&fields=id", insert.uri.query)
        assertEquals("fields=id,status,summary,start(dateTime),end(dateTime),extendedProperties(private)",
            wire.requests.last().uri.query)
        assertEquals(setOf("id", "summary", "start", "end", "extendedProperties"), insert.body!!.keys().asSequence().toSet())
        assertEquals("2026-12-14T14:00:00+09:00", insert.body!!.getJSONObject("start").getString("dateTime"))
        assertFalse(wire.requests.any { it.uri.toString().contains("primary") || it.uri.toString().contains("calendarList") })
        assertEquals(GoogleCalendarMethod.GET, wire.requests.last().method)
    }

    @Test
    fun checkpointIsConsistentAcrossPagesAndExpiredTokenRefreshesOnlyCloudState() {
        fun entry(id: String, status: String) = JSONObject().put("id", id).put("status", status)
        val wire = Wire(ok(JSONObject().put("id", "owned-calendar@group.calendar.google.com")),
            ok(JSONObject().put("items", JSONArray().put(entry("one", "confirmed"))).put("nextPageToken", "p/2")),
            ok(JSONObject().put("nextSyncToken", "s+1")),
            ok(JSONObject().put("items", JSONArray().put(entry("one", "cancelled"))).put("nextPageToken", "p=2")),
            ok(JSONObject().put("nextSyncToken", "s=2")), GoogleCalendarResponse(410),
            ok(JSONObject().put("items", JSONArray().put(entry("two", "confirmed"))).put("nextSyncToken", "s3")))
        val client = session(wire)
        client.createCalendarAfterApproval(true)
        assertThrows(IllegalStateException::class.java) { client.readChangesAfterApproval(false) }
        val first = client.readChangesAfterApproval(true)
        assertTrue(first.fullSnapshot)
        assertEquals("one", first.entries.single().id)
        val delta = client.readChangesAfterApproval(true)
        assertFalse(delta.fullSnapshot)
        assertTrue(delta.entries.single().cancelled)
        val replaced = client.readChangesAfterApproval(true)
        assertTrue(replaced.fullSnapshot)
        assertEquals("two", replaced.entries.single().id)
        val queries = wire.requests.drop(1).map { it.uri.rawQuery }
        assertTrue(queries[1].contains("pageToken=p%2F2"))
        assertTrue(queries[2].contains("syncToken=s%2B1"))
        assertTrue(queries[3].contains("syncToken=s%2B1&pageToken=p%3D2"))
        assertTrue(queries[4].contains("syncToken=s%3D2"))
        assertFalse(queries[5].contains("syncToken"))
        assertTrue(wire.requests.drop(1).all { it.method == GoogleCalendarMethod.GET })
    }

    @Test
    fun incompleteSyncDoesNotAdvanceCursorAndAmbiguousCreateDoesNotDuplicateCalendars() {
        val failed = Wire(GoogleCalendarResponse(503))
        val possibleCreate = session(failed)
        assertThrows(GoogleCalendarFailure::class.java) { possibleCreate.createCalendarAfterApproval(true) }
        assertThrows(IllegalStateException::class.java) { possibleCreate.createCalendarAfterApproval(true) }
        assertEquals(1, failed.requests.size)
        val wire = Wire(ok(JSONObject().put("id", "owned-calendar@group.calendar.google.com")), ok(JSONObject().put("nextSyncToken", "old")),
            ok(JSONObject().put("nextPageToken", "partial")), GoogleCalendarResponse(503),
            ok(JSONObject().put("nextSyncToken", "new")))
        val client = session(wire)
        client.createCalendarAfterApproval(true)
        client.readChangesAfterApproval(true)
        assertThrows(GoogleCalendarFailure::class.java) { client.readChangesAfterApproval(true) }
        client.readChangesAfterApproval(true)
        assertTrue(wire.requests.last().uri.rawQuery.contains("syncToken=old"))
    }

    private fun ok(body: JSONObject) = GoogleCalendarResponse(200, body)

    @Test fun automaticForegroundCalendarSessionIsGetOnlyButManualRetainedConsentRemainsExplicit(){
        val calendar="read-fixture@group.calendar.google.com"
        val wire=Wire(ok(JSONObject().put("id",calendar)))
        var current=true
        val read=VueltyGoogleCalendarSession.fromForegroundReadConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),
            "fixture-token",{current},wire)
        assertFalse(read.permitsExplicitMutation())
        assertThrows(IllegalArgumentException::class.java){
            VueltyGoogleCalendarSession.fromForegroundReadConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE,"calendar"),
                "fixture-token",{true},wire)
        }
        assertThrows(IllegalStateException::class.java){read.createCalendarAfterApproval(true)}
        assertThrows(IllegalStateException::class.java){read.createCalendarWithCategoryLabelsAfterApproval(true)}
        assertTrue(wire.requests.isEmpty())
        read.reconnectAfterApproval(calendar,true)
        val visit=checkNotNull(GoogleCalendarVisit.approved(trip,8,tokyo,true))
        assertThrows(IllegalStateException::class.java){read.publishAfterApproval(visit,8)}
        assertEquals(listOf(GoogleCalendarMethod.GET),wire.requests.map{it.method})
        current=false
        assertThrows(IllegalStateException::class.java){read.readChangesAfterApproval(true)}
        assertEquals(1,wire.requests.size)
        read.disconnect()
        val manualWire=Wire(ok(JSONObject().put("id",calendar)),ok(visit.json()))
        val manual=VueltyGoogleCalendarSession.fromRetainedConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),
            "fixture-token",{true},manualWire)
        assertTrue(manual.permitsExplicitMutation())
        manual.reconnectAfterApproval(calendar,true)
        assertEquals(GoogleCalendarPublish.INSERTED,manual.publishAfterApproval(visit,8))
        assertEquals(listOf(GoogleCalendarMethod.GET,GoogleCalendarMethod.POST),manualWire.requests.map{it.method})
        manual.disconnect()
    }

}
