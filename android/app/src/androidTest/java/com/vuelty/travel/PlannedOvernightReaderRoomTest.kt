package com.vuelty.travel

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlannedOvernightReaderRoomTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun overnightHistoryInterleavesWithOrdinaryChangesWithoutLosingMarker() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            val trip = Trip(title = "Synthetic", destinations = "Spain and Portugal",
                start = LocalDate.parse("2026-12-15"), end = LocalDate.parse("2026-12-17"))
            val row = EventRow(trip.id, "fixture", "Ordinary", "2026-12-15", "23:00", "01:00",
                Category.OTHER.name, "Original place", "Original notes", false)
            val stored = TripRow(trip.id, trip.title, trip.destinations, trip.start.toString(), trip.end.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false)
            dao.create(stored, listOf(row), emptyList())
            val key = plannedOvernightKey(trip.id, row.id)
            dao.putMeta(MetaRow(key, "1|2026-12-16"))
            dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, trip.start), "Europe/Madrid"))
            dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, trip.start.plusDays(1)), "Europe/Lisbon"))
            dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, trip.end), "Europe/Lisbon"))
            val repository = TripRepository(dao)
            val event = dao.readWorkspace(trip.id).calendar.events.single()
            val review = checkNotNull(repository.overnightReview(trip.id, event, 0))
            val input = OvernightTimingFields("22:15", trip.end.toString(), "01:20")
            val checked = checkNotNull(repository.overnightTimingDraft(trip.id, event, 0, review, input))
            val change = checkNotNull(checked.change)
            assertEquals(OvernightDraftConflict.NoKnownOverlap, checked.conflict)
            assertEquals(stored, change.trip)
            assertEquals(row, change.before.row)
            assertEquals("1|2026-12-16", change.before.marker)
            assertEquals(row.copy(start = "22:15", end = "01:20"), change.after.row)
            assertEquals("1|2026-12-17", change.after.marker)
            val undo = checkNotNull(change.inverse())
            assertEquals(1L, undo.trip.revision)
            assertEquals(change.after, undo.before)
            assertEquals(change.before, undo.after)
            assertEquals(row, dao.event(trip.id, row.id))
            assertEquals("1|2026-12-16", dao.meta(key))
            assertEquals(0L, dao.trip(trip.id)?.revision)

            dao.putMeta(MetaRow(key, "1|2026-12-17"))
            assertTrue(!repository.commitOvernightTiming(change))
            assertEquals(row, dao.event(trip.id, row.id))
            assertEquals(0L, dao.trip(trip.id)?.revision)
            dao.putMeta(MetaRow(key, change.before.marker))

            val store = CalendarStore(repository.calendar(trip.id), { snapshot, authorized ->
                repository.persist(trip.id, snapshot, authorized)
            })
            assertTrue(repository.applyOvernightTiming(store, change) is CalendarResult.Applied)
            assertEquals(change.after.row, dao.event(trip.id, row.id))
            assertEquals(change.after.marker, dao.meta(key))
            assertEquals(1L, store.snapshot.revision)
            assertTrue(!repository.commitOvernightTiming(change))
            assertTrue(store.apply(CalendarChangeSet(1, deletes = setOf(row.id))) is CalendarResult.Rejected)
            val ordinary = Event(title = "Unrelated", date = trip.start, start = LocalTime.NOON,
                end = LocalTime.of(13, 0), category = Category.OTHER)
            assertTrue(store.apply(CalendarChangeSet(1, upserts = listOf(ordinary))) is CalendarResult.Applied)
            assertEquals(change.after.marker, dao.meta(key))
            assertTrue(store.undo(1) is CalendarResult.Rejected)
            assertTrue(store.undo(2) is CalendarResult.Applied)
            assertNull(dao.event(trip.id, ordinary.id))
            assertTrue(store.undo(3) is CalendarResult.Applied)
            assertEquals(row, dao.event(trip.id, row.id))
            assertEquals(change.before.marker, dao.meta(key))
            assertTrue(store.redo(4) is CalendarResult.Applied)
            assertTrue(store.redo(5) is CalendarResult.Applied)
            assertNotNull(dao.event(trip.id, ordinary.id))
            assertEquals(change.after.row, dao.event(trip.id, row.id))
            assertEquals(change.after.marker, dao.meta(key))
            assertEquals(store.snapshot.events.toSet(), repository.calendar(trip.id).events.toSet())
            assertEquals(6L, dao.trip(trip.id)?.revision)

            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) } }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("calendar-view-mode").fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithTag("calendar-view-mode").performClick()
                compose.onNodeWithTag("calendar-view-day").performClick()
                compose.onNodeWithContentDescription("Next dates").performClick()
                val continuation = "overnight-continuation-${row.id}"
                compose.waitUntil(10_000) { compose.onAllNodesWithTag(continuation).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag(continuation).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("planned-overnight-edit-draft").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("planned-overnight-edit-draft").performClick()
                compose.onNodeWithTag("overnight-draft-save").assertDoesNotExist()
                compose.onNodeWithTag("overnight-draft-end-date").performScrollTo().performTextReplacement("2026-12-16")
                compose.onNodeWithTag("overnight-draft-end").performScrollTo().performTextReplacement("01:40")
                compose.onNodeWithTag("overnight-draft-check").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("overnight-draft-save").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("overnight-draft-save").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("planned-overnight-timing-draft").fetchSemanticsNodes().isEmpty()
                        && dao.trip(trip.id)?.revision == 7L
                }
                assertEquals("1|2026-12-16", dao.meta(key))
                assertEquals("01:40", dao.event(trip.id, row.id)?.end)
                compose.onNodeWithContentDescription("Undo").performClick()
                compose.onNodeWithText("Undo").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("Undo last change?").fetchSemanticsNodes().isEmpty()
                        && dao.trip(trip.id)?.revision == 8L
                }
                assertEquals(change.after.marker, dao.meta(key))
                assertEquals(change.after.row, dao.event(trip.id, row.id))
                compose.onNodeWithContentDescription("Redo").performClick()
                compose.onNodeWithText("Redo").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("Redo last change?").fetchSemanticsNodes().isEmpty()
                        && dao.trip(trip.id)?.revision == 9L
                }
            }
            assertEquals("01:40", repository.calendar(trip.id).events.first { it.id == row.id }.end.toString())
            assertEquals("1|2026-12-16", dao.meta(key))
        } finally {
            db.close()
        }
    }

    @Test fun explicitMarkerIsReadAtExactRevisionAndNeverInferredForLegacyOrProtectedRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, TravelDatabase::class.java).build()
        try {
            val dao = db.travelDao()
            val date = LocalDate.parse("2026-12-15")
            val next = date.plusDays(1)
            val trip = Trip(title = "Synthetic trip", destinations = "Madrid", start = date, end = next)
            val row = EventRow(trip.id, "ordinary", "Fictional plan", date.toString(), "23:00",
                "01:00", Category.OTHER.name, "", "", false)
            val protected = row.copy(id = "protected", locked = true)
            dao.create(TripRow(trip.id, trip.title, trip.destinations, date.toString(), next.toString(),
                trip.travelers, trip.budget, trip.currency, trip.interests, trip.pace, false),
                listOf(row, protected), emptyList())
            fun mark(id: String, value: String) = dao.putMeta(MetaRow(plannedOvernightKey(trip.id, id), value))
            assertEquals(PlannedOvernightRead.Legacy, dao.readPlannedOvernight(trip.id, row.id, 0))
            assertNull(dao.readPlannedOvernight(trip.id, row.id, 1))
            assertNotNull(dao.readIcsExportRows(trip.id))
            val repository = TripRepository(dao)
            fun export() = checkNotNull(repository.tripIcsExport(trip.id, Instant.parse("2026-12-15T12:00:00Z")))
            dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, date), "Europe/Madrid"))
            mark(row.id, "2|2026-12-16")
            assertEquals(0, export().included)
            assertEquals(PlannedOvernightRead.Unsupported, dao.readPlannedOvernight(trip.id, row.id, 0))
            mark(row.id, "1|2026-12-16")
            assertEquals(0, export().included) // The end date has no confirmed zone yet.
            val ordinary = checkNotNull(dao.readWorkspace(trip.id).calendar.events.find { it.id == row.id })
            val partial = checkNotNull(repository.overnightReview(trip.id, ordinary, 0))
            assertEquals(setOf(date), partial.zones.keys)
            assertNull(partial.interval)
            assertNull(repository.overnightReview(trip.id, ordinary, 1))
            assertNull(repository.overnightReview(trip.id, ordinary.copy(title = "Changed"), 0))
            mark(protected.id, "1|2026-12-16")
            dao.putMeta(MetaRow(ConfirmedDayZone.key(trip.id, next), "Europe/Lisbon"))
            val review = checkNotNull(repository.overnightReview(trip.id, ordinary, 0))
            val fields = OvernightTimingFields("23:00", next.toString(), "01:15")
            val checked = checkNotNull(repository.overnightTimingDraft(trip.id, ordinary, 0, review, fields))
            assertEquals(Instant.parse("2026-12-16T01:15:00Z"), checked.timing.end.instant)
            assertEquals(OvernightDraftConflict.Unresolved, checked.conflict)
            assertNull(checked.change)
            assertNull(repository.overnightTimingDraft(trip.id, ordinary, 0, partial, fields))
            assertNull(repository.overnightTimingDraft(trip.id, ordinary, 0, review, fields.copy(endDate = date.toString())))
            assertNull(repository.overnightTimingDraft(trip.id, ordinary, 1, review, fields))
            assertNull(repository.tripBackup(trip.id))
            val draft = export()
            assertEquals(1, draft.included)
            assertEquals(1, draft.skipped)
            assertTrue(draft.bytes.toString(Charsets.UTF_8).contains(
                "DTSTART:20261215T220000Z\r\nDTEND:20261216T010000Z"
            ))
            assertEquals(PlannedOvernightRead.Explicit(date.atTime(LocalTime.of(23, 0)), next.atTime(LocalTime.of(1, 0))),
                dao.readPlannedOvernight(trip.id, row.id, 0))
            assertEquals(PlannedOvernightRead.Unsupported, dao.readPlannedOvernight(trip.id, protected.id, 0))
            val workspace = dao.readWorkspace(trip.id)
            val occupancy = checkNotNull(workspace.plannedOvernight)
            assertEquals(0L, occupancy.revision)
            assertEquals(setOf(row.id, protected.id), workspace.calendar.events.map { it.id }.toSet())
            assertEquals(2, workspace.calendar.events.size)
            assertEquals(PlannedOvernightRead.Explicit(next.atStartOfDay(), next.atTime(1, 0)),
                occupancy.continuationOn(row.id, next, expectedRevision = 0))
            assertNull(occupancy.continuationOn(row.id, date, expectedRevision = 0))
            assertNull(occupancy.continuationOn(row.id, next, expectedRevision = 1))
            assertNull(occupancy.continuationOn(protected.id, next, expectedRevision = 0))
            assertEquals(PlannedOvernightRead.Unsupported, occupancy.markedEvents[protected.id])
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        MaterialTheme { TripCalendar(activity, repository, trip, onTrips = {}) }
                    }
                }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("calendar-view-mode").fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithTag("calendar-view-mode").performClick()
                compose.onNodeWithTag("calendar-view-day").performClick()
                val tag = "overnight-continuation-${row.id}"
                compose.onNodeWithTag(tag).assertDoesNotExist()
                compose.onNodeWithContentDescription("Next dates").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag(tag).assertIsDisplayed()
                compose.onNodeWithText("Continues from previous day: Fictional plan · 00:00–01:00")
                    .assertIsDisplayed()
                compose.onNodeWithTag("overnight-continuation-${protected.id}").assertDoesNotExist()
                compose.onNodeWithTag(tag).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("planned-overnight-end").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("planned-overnight-start").assertTextContains("Europe/Madrid (UTC+01:00)", substring = true)
                compose.onNodeWithTag("planned-overnight-end").assertTextContains("Europe/Lisbon (UTC+00:00)", substring = true)
                compose.onNodeWithTag("calendar-event-edit").assertDoesNotExist()
                compose.onNodeWithText("Delete").assertDoesNotExist()
                compose.onNodeWithTag("planned-overnight-edit-draft").performClick()
                compose.onNodeWithTag("overnight-draft-end").performScrollTo().performTextReplacement("01:15")
                compose.onNodeWithTag("overnight-draft-check").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("overnight-draft-result").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("overnight-draft-warning").assertIsDisplayed()
                compose.onNodeWithText("Save event").assertDoesNotExist()
                compose.onNodeWithTag("overnight-draft-close").performClick()
                compose.onNodeWithTag("overnight-draft-discard-confirmation").assertIsDisplayed()
                compose.onNodeWithTag("overnight-draft-keep-editing").performClick()
                compose.onNodeWithTag("overnight-draft-end").assertTextContains("01:15")
                compose.onNodeWithTag("overnight-draft-warning").performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("overnight-draft-close").performClick()
                compose.onNodeWithTag("overnight-draft-discard").performClick()
                compose.onNodeWithTag("planned-overnight-close").performClick()

                compose.onNodeWithTag("calendar-view-mode").performClick()
                compose.onNodeWithTag("calendar-view-agenda").performClick()
                val weekTag = "week-overnight-$next-${row.id}"
                compose.onNodeWithTag("calendar-week-agenda").performScrollToNode(hasTestTag(weekTag))
                compose.onNodeWithTag(weekTag).assertIsDisplayed()
                compose.onNodeWithText("Continues from previous day: Fictional plan · 00:00–01:00")
                    .assertIsDisplayed()
                compose.onNodeWithTag("week-overnight-$next-${protected.id}").assertDoesNotExist()
                compose.onNodeWithTag(weekTag).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("planned-overnight-end").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("planned-overnight-end").assertTextContains("Europe/Lisbon", substring = true)
                compose.onNodeWithTag("planned-overnight-close").performClick()
            }
            assertEquals(row, dao.event(trip.id, row.id))
            assertEquals(protected, dao.event(trip.id, protected.id))
            assertEquals(0L, dao.trip(trip.id)?.revision)
        } finally {
            db.close()
        }
    }
}
