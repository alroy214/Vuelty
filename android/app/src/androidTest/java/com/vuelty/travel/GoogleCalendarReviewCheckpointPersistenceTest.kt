package com.vuelty.travel

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleCalendarReviewCheckpointPersistenceTest {
    @Test
    fun oversizedSnapshotDoesNotEraseLastCompleteDiskCheckpoint() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, UUID.randomUUID().toString()).apply { check(mkdir()) }
        val key = "a".repeat(64)
        val store = DeviceGoogleCalendarReviewCheckpointStore(directory)
        val previous = GoogleCalendarReviewCheckpoint(key, "old", listOf(
            GoogleCalendarChange("one", false, null, "Original", null, null)))
        try {
            store.save(previous)
            val tooLarge = List(GOOGLE_REVIEW_CACHE_MAX_ROWS) { index ->
                GoogleCalendarChange(index.toString().padEnd(1024, 'a'), false, null, "Filtered", null, null)
            }
            try {
                store.save(GoogleCalendarReviewCheckpoint(key, "new", tooLarge))
                fail("Expected bounded save to fail")
            } catch (_: java.io.IOException) {
                // The previously committed pair must survive an incomplete replacement.
            }
            assertEquals(previous, DeviceGoogleCalendarReviewCheckpointStore(directory).load(key))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun realAtomicFileResumesAcrossReconnectionAndIsPurgedByExplicitDisconnect() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, UUID.randomUUID().toString()).apply { check(mkdir()) }
        val account = "checkpoint-identity@example.invalid"
        val calendar = "checkpoint-calendar@group.calendar.google.com"
        val token = "checkpoint-oauth-fixture"
        val sent = mutableListOf<GoogleCalendarRequest>()
        val payloads = ArrayDeque(listOf(
            JSONObject().put("id", calendar),
            JSONObject().put("nextSyncToken", "snapshot-a").put("items",
                JSONArray().put(JSONObject().put("id", "one").put("summary", "Museum"))),
            JSONObject().put("id", calendar),
            JSONObject().put("nextSyncToken", "snapshot-b").put("items",
                JSONArray().put(JSONObject().put("id", "two").put("summary", "Park"))),
        ))
        fun session() = VueltyGoogleCalendarSession.fromGoogleConsent(setOf(VUELTY_GOOGLE_CALENDAR_SCOPE),
            token, GoogleCalendarTransport { request, _ -> sent += request; GoogleCalendarResponse(200, payloads.removeFirst()) })
        fun owner() = GoogleCalendarConnectionCoordinator(DeviceGoogleCalendarBindingStore(directory))
        fun cache() = DeviceGoogleCalendarReviewCheckpointStore(directory)
        try {
            val firstOwner = owner()
            val first = session()
            firstOwner.connectAfterApproval(account, GoogleCalendarConnectionChoice.CREATE, first)
            assertEquals(setOf("one"), refreshGoogleCalendarReview(true, account, first, firstOwner, cache()).entries.keys)
            val checkpointFile = File(directory, "google-calendar-review-v1.json")
            val raw = checkpointFile.readText()
            assertTrue(raw.contains("snapshot-a"))
            assertFalse(raw.contains(account) || raw.contains(token) || raw.contains(calendar))
            first.disconnect()
            val new = session()
            val newOwner = owner()
            newOwner.connectAfterApproval(account, GoogleCalendarConnectionChoice.RECONNECT, new)
            assertEquals(3, sent.size)
            val destination = newOwner.boundDestination(account, new)!!
            assertNull(cache().load("0".repeat(64)))
            assertEquals("snapshot-a", cache().load(googleCalendarReviewKey(destination))?.cursor)
            assertEquals(setOf("one", "two"), refreshGoogleCalendarReview(true, account, new, newOwner, cache()).entries.keys)
            assertTrue(sent.last().uri.rawQuery.contains("syncToken=snapshot-a"))
            disconnectGoogleCalendarReview(account, new, newOwner, cache())
            assertFalse(checkpointFile.exists())
            assertNull(newOwner.boundDestination(account, new))
            assertEquals(4, sent.size)
        } finally {
            directory.deleteRecursively()
        }
    }
}
