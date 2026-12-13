package com.vuelty.travel

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleCalendarConnectionCoordinatorTest {
    private val account = "fixture@example.invalid"
    private val created = "fixture-created@group.calendar.google.com"
    private class Memory : GoogleCalendarBindingStore {
        var saved: GoogleCalendarBinding? = null
        var dropsWrites = false
        override fun load() = saved
        override fun save(binding: GoogleCalendarBinding) { if (!dropsWrites) saved = binding }
    }
    private class Fixture(vararg replies: GoogleCalendarResponse) : GoogleCalendarTransport {
        val calls = mutableListOf<GoogleCalendarRequest>()
        val responses = ArrayDeque(replies.toList())
        override fun exchange(request: GoogleCalendarRequest, accessToken: String): GoogleCalendarResponse {
            calls += request
            return responses.removeFirst()
        }
        fun session() = VueltyGoogleCalendarSession.fromGoogleConsent(
            setOf(VUELTY_GOOGLE_CALENDAR_SCOPE), "fixture-token", this)
    }
    private fun calendar(id: String) = GoogleCalendarResponse(200, JSONObject().put("id", id))

    @Test
    fun processReopensSameAccountAndExistingCalendarWithoutCreatingOrListingOtherCalendars() {
        val disk = Memory()
        val setup = GoogleCalendarConnectionCoordinator(disk)
        val fixture = Fixture(calendar(created), calendar(created))
        assertEquals(GoogleCalendarConnectionChoice.CREATE, setup.choice(account))
        val live = fixture.session()
        setup.connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, live)
        assertEquals(created, disk.load()!!.calendarId)
        assertFalse(disk.load().toString().contains(account))
        live.disconnect()
        val restart = GoogleCalendarConnectionCoordinator(disk)
        assertEquals(GoogleCalendarConnectionChoice.DIFFERENT_ACCOUNT, restart.choice("other@example.invalid"))
        assertThrows(IllegalStateException::class.java) {
            restart.connectAfterApproval("other@example.invalid", GoogleCalendarConnectionChoice.RECONNECT, fixture.session())
        }
        assertEquals(1, fixture.calls.size)
        assertEquals(GoogleCalendarConnectionChoice.RECONNECT, restart.choice(account))
        restart.connectAfterApproval(account, GoogleCalendarConnectionChoice.RECONNECT, fixture.session())
        assertEquals(listOf(GoogleCalendarMethod.POST, GoogleCalendarMethod.GET), fixture.calls.map { it.method })
        assertEquals("/calendar/v3/calendars/$created", fixture.calls[1].uri.path)
        assertEquals("fields=id", fixture.calls[1].uri.query)
    }

    @Test
    fun ambiguousRemoteFailureSurvivesRestartAndDoesNotAllowDuplicateCreate() {
        val disk = Memory()
        val fixture = Fixture(GoogleCalendarResponse(503))
        assertThrows(GoogleCalendarFailure::class.java) {
            GoogleCalendarConnectionCoordinator(disk)
                .connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertNull(disk.load()!!.calendarId)
        val restart = GoogleCalendarConnectionCoordinator(disk)
        assertEquals(GoogleCalendarConnectionChoice.CREATION_UNCERTAIN, restart.choice(account))
        assertThrows(IllegalStateException::class.java) {
            restart.connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertEquals(1, fixture.calls.size)
    }

    @Test
    fun failureToPersistCreationMarkerPreventsAnyRemoteWrite() {
        val disk = Memory().apply { dropsWrites = true }
        val fixture = Fixture()
        assertThrows(IllegalStateException::class.java) {
            GoogleCalendarConnectionCoordinator(disk)
                .connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, fixture.session())
        }
        assertTrue(fixture.calls.isEmpty())
    }

    @Test
    fun unexpectedCalendarIdentityNeverRebindsOrFallsBackToCreating() {
        val disk = Memory().apply {
            save(GoogleCalendarBinding(GoogleCalendarConnectionCoordinator.accountKey(account), created))
        }
        val fixture = Fixture(calendar("other@group.calendar.google.com"))
        assertThrows(java.io.IOException::class.java) {
            GoogleCalendarConnectionCoordinator(disk)
                .connectAfterApproval(account, GoogleCalendarConnectionChoice.RECONNECT, fixture.session())
        }
        assertEquals(created, disk.load()!!.calendarId)
        assertFalse(validVueltyCalendarId("primary"))
        assertEquals(listOf(GoogleCalendarMethod.GET), fixture.calls.map { it.method })
    }
}
