package com.vuelty.travel

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleCalendarReviewCheckpointTest {
    private val account = "fixture@example.invalid"
    private val calendar = "separate-test@group.calendar.google.com"
    private class Binding : GoogleCalendarBindingStore {
        var stored: GoogleCalendarBinding? = null
        override fun load() = stored
        override fun save(binding: GoogleCalendarBinding) { stored = binding }
    }
    private class Cache : GoogleCalendarReviewCheckpointStore {
        var value: GoogleCalendarReviewCheckpoint? = null
        var writeFails = false
        var reads = 0
        override fun load(binding: String): GoogleCalendarReviewCheckpoint? {
            reads++
            return value?.takeIf { it.binding == binding }
        }
        override fun save(checkpoint: GoogleCalendarReviewCheckpoint) {
            if (writeFails) throw IOException("fixture full disk")
            value = checkpoint
        }
        override fun clear(binding: String) { if (value?.binding == binding) value = null }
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
    private fun opened(wire: Wire, disk: Binding): Pair<GoogleCalendarConnectionCoordinator, VueltyGoogleCalendarSession> {
        val owner = GoogleCalendarConnectionCoordinator(disk)
        val session = wire.session()
        owner.connectAfterApproval(account, owner.choice(account), session)
        return owner to session
    }
    private fun identity() = GoogleCalendarResponse(200, JSONObject().put("id", calendar))
    private fun response(cursor: String, vararg ids: String) = GoogleCalendarResponse(200,
        JSONObject().put("nextSyncToken", cursor).put("items", JSONArray(ids.map { id ->
            JSONObject().put("id", id).put("summary", "Fixture $id")
        })))

    @Test
    fun reconnectUsesPriorCursorAndKeepsPreviouslyReviewedItemsUntilA410FullReset() {
        val binding = Binding()
        val cache = Cache()
        val first = Wire(identity(), response("cursor-1", "one"))
        val (owner, session) = opened(first, binding)
        assertEquals(setOf("one"), refreshGoogleCalendarReview(true, account, session, owner, cache).entries.keys)
        session.disconnect()
        val restart = Wire(identity(), response("cursor-2", "two"), GoogleCalendarResponse(410), response("cursor-3", "new"))
        val (freshOwner, freshSession) = opened(restart, binding)
        assertEquals(1, restart.calls.size)
        assertThrows(IllegalStateException::class.java) {
            refreshGoogleCalendarReview(false, account, freshSession, freshOwner, cache)
        }
        assertEquals(1, restart.calls.size)
        assertEquals(setOf("one", "two"),
            refreshGoogleCalendarReview(true, account, freshSession, freshOwner, cache).entries.keys)
        assertTrue(restart.calls[1].uri.rawQuery.contains("syncToken=cursor-1"))
        assertEquals(setOf("new"), refreshGoogleCalendarReview(true, account, freshSession, freshOwner, cache).entries.keys)
        assertTrue(restart.calls[2].uri.rawQuery.contains("syncToken=cursor-2"))
        assertFalse(restart.calls[3].uri.rawQuery.contains("syncToken"))
        assertEquals("cursor-3", cache.value?.cursor)
        assertTrue(restart.calls.all { it.method == GoogleCalendarMethod.GET })
    }

    @Test
    fun failureToStageOrSaveKeepsTheLastCompletePairAndNeverSkipsTheDelta() {
        val cache = Cache()
        val wire = Wire(identity(), response("old", "one"), response("skip-stage", "two"),
            response("skip-disk", "two"), response("new", "two"))
        val (owner, session) = opened(wire, Binding())
        refreshGoogleCalendarReview(true, account, session, owner, cache)
        val original = cache.value
        assertThrows(IOException::class.java) {
            refreshGoogleCalendarReview(true, account, session, owner, cache) { throw IOException("fixture stage failed") }
        }
        assertEquals(original, cache.value)
        cache.writeFails = true
        assertThrows(IOException::class.java) { refreshGoogleCalendarReview(true, account, session, owner, cache) }
        assertEquals(original, cache.value)
        cache.writeFails = false
        assertEquals(setOf("one", "two"), refreshGoogleCalendarReview(true, account, session, owner, cache).entries.keys)
        assertTrue(wire.calls.drop(2).all { it.uri.rawQuery.contains("syncToken=old") })
        assertEquals("new", cache.value?.cursor)
    }

    @Test
    fun wrongAccountDoesNotReadCacheAndRevokedAccessPurgesEvenAfterAFormerReview() {
        val cache = Cache()
        val wire = Wire(identity(), response("cursor", "one"), GoogleCalendarResponse(403))
        val (owner, session) = opened(wire, Binding())
        val bound = owner.boundDestination(account, session)!!
        val id = googleCalendarReviewKey(bound)
        assertNotEquals(id, googleCalendarReviewKey(bound.copy(calendarId = "different@group.calendar.google.com")))
        assertNotEquals(id, googleCalendarReviewKey(bound.copy(accountKey = GoogleCalendarConnectionCoordinator.accountKey("b"))))
        refreshGoogleCalendarReview(true, account, session, owner, cache)
        val reads = cache.reads
        assertThrows(GoogleCalendarReviewAccessLost::class.java) {
            refreshGoogleCalendarReview(true, "someone-else@example.invalid", session, owner, cache)
        }
        assertEquals(reads, cache.reads)
        assertEquals(2, wire.calls.size)
        assertNotNull(cache.value)
        assertThrows(GoogleCalendarReviewAccessLost::class.java) {
            refreshGoogleCalendarReview(true, account, session, owner, cache)
        }
        assertNull(cache.value)
        assertNull(owner.boundDestination(account, session))
    }
}
