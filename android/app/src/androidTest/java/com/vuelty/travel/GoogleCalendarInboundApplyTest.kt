package com.vuelty.travel

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GoogleCalendarInboundApplyTest {
    @get:Rule val compose = createComposeRule()

    private val day = LocalDate.parse("2026-12-14")
    private val zone = ZoneId.of("Asia/Tokyo")
    private val source = "fixture-calendar@group.calendar.google.com"
    private val trip = Trip(title = "Synthetic Kyoto trip", destinations = "Kyoto, Japan", start = day, end = day.plusDays(1))
    private val booking = EventRow(trip.id, "protected", "Protected train", day.toString(), "11:00", "12:00",
        Category.TRANSIT.name, "", "fixed booking", true)

    @Test
    fun explicitSelectionThenApplyPersistsOnlyApprovedVisitAndCancelDoesNotWrite() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "google-inbound-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, TravelDatabase::class.java, name).build()
        val approved = candidate("allowed", day)
        val otherDay = candidate("no-clock", day.plusDays(1))
        val preview = GoogleCalendarMergePreview(listOf(approved, otherDay), 2, emptyMap())
        try {
            withDb(open()) { db ->
                val dao = db.travelDao()
                seed(dao)
                val repo = TripRepository(dao)
                val model = CalendarViewModel(trip.id, repo)
                compose.setContent {
                    val current by model.state.collectAsState()
                    var show by remember { mutableStateOf(true) }
                    LaunchedEffect(Unit) { model.load() }
                    MaterialTheme {
                        Column {
                            if (show) {
                                current.workspace?.let { workspace ->
                                    GoogleCalendarInboundSelection(preview, workspace, mapOf(day to zone),
                                        enabled = !current.busy) { approval ->
                                        model.applyGoogleCalendarInbound(approval) { next ->
                                            repo.persistGoogleCalendarInbound(approval, next)
                                        }
                                    }
                                }
                                TextButton(onClick = { show = false }) { Text("Close fixture review") }
                            } else TextButton(onClick = { show = true }) { Text("Reopen fixture review") }
                        }
                    }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("google-inbound-apply").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("google-inbound-apply").assertIsNotEnabled()
                compose.onNodeWithTag("google-inbound-option-no-clock").assertIsNotEnabled()
                compose.onNodeWithTag("google-inbound-option-allowed").performClick()
                assertEquals(listOf(booking), dao.events(trip.id))
                assertEquals(1L, dao.trip(trip.id)?.revision)
                compose.onNodeWithText("Close fixture review").performClick()
                assertEquals(listOf(booking), dao.events(trip.id))
                compose.onNodeWithText("Reopen fixture review").performClick()
                compose.onNodeWithTag("google-inbound-apply").assertIsNotEnabled()
                compose.onNodeWithTag("google-inbound-option-allowed").performClick()
                compose.onNodeWithTag("google-inbound-apply").performClick()
                compose.waitUntil(10_000) { dao.trip(trip.id)?.revision == 2L }
                assertEquals(booking, dao.event(trip.id, booking.id))
                assertEquals(2, dao.events(trip.id).size)
            }
            withDb(open()) { db ->
                val rows = db.travelDao().events(trip.id)
                assertEquals(booking, rows.first())
                val saved = rows.single { it.id == stableGoogleInboundId(source, "allowed") }
                assertEquals(day.toString(), saved.date)
                assertEquals("14:00", saved.start)
                assertEquals("14:45", saved.end)
                assertFalse(saved.locked)
                assertTrue(saved.location.isEmpty() && saved.notes.isEmpty())
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun roomRejectsStaleAndProtectedEditsEvenIfClientSendsForgedSnapshot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withDb(Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()) { db ->
            val dao = db.travelDao()
            seed(dao)
            val repo = TripRepository(dao)
            val workspace = repo.workspace(trip.id)
            val clock = mapOf(day to zone)
            val accepted = prepareGoogleCalendarInbound(workspace, listOf(candidate("same-id", day)), clock)!!
            val protected = workspace.calendar.events.single()
            val forged = CalendarSnapshot(2, listOf(protected.copy(title = "Unexpected overwrite")) + accepted.events)
            assertFalse(repo.persistGoogleCalendarInbound(accepted, forged))
            assertEquals(listOf(booking), dao.events(trip.id))
            assertTrue(repo.setConfirmedDayZone(trip.id, day, 1, "Pacific/Honolulu"))
            assertFalse(repo.persistGoogleCalendarInbound(accepted, CalendarSnapshot(2, workspace.calendar.events + accepted.events)))
            assertEquals(listOf(booking), dao.events(trip.id))
            assertNull(prepareGoogleCalendarInbound(repo.workspace(trip.id), listOf(candidate("same-id", day)),
                mapOf(day to ZoneId.of("Pacific/Honolulu"))))
            val other = trip.copy(id = "separate-trip", title = "Separate trip")
            assertTrue(repo.create(other))
            assertTrue(dao.events(other.id).isEmpty())
        }
    }

    private inline fun <T> withDb(db: TravelDatabase, block: (TravelDatabase) -> T): T =
        try { block(db) } finally { db.close() }

    private fun seed(dao: TravelDao) {
        dao.create(TripRow(trip.id, trip.title, trip.destinations, day.toString(), trip.end.toString(),
            trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false), listOf(booking), emptyList())
        assertTrue(TripRepository(dao).setConfirmedDayZone(trip.id, day, 0, zone.id))
    }

    private fun candidate(id: String, date: LocalDate) = GoogleCalendarProposedAddition(id, "Visit $id",
        OffsetDateTime.parse("${date}T14:00+09:00"), OffsetDateTime.parse("${date}T14:45+09:00"), source)
}
